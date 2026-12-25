# VYUHRA — Database Design

> **Document Status:** Phase 0 — Database Design  
> **Sources of Truth:** [PRODUCT_SPEC.md](../product/PRODUCT_SPEC.md) | [SYSTEM_ARCHITECTURE.md](./SYSTEM_ARCHITECTURE.md) | [TECH_STACK.md](./TECH_STACK.md)  
> **Scope:** Logical and physical PostgreSQL database design, schema ownership boundaries, multi-tenant composite-key isolation, entity catalogue, indexing strategy, transactional outbox, authoritative cost ledger, isolated `ai_runtime` checkpoint persistence, retention/compliance, and backup/migration strategy.  
> **Scope Boundaries:** Executable SQL DDL/Flyway scripts are intentionally omitted; REST/RPC payloads belong in `API_CONTRACTS.md`; event schemas belong in `EVENT_CATALOG.md`.

---

## 1. Database Architecture Overview

**PostgreSQL** is VYUHRA's primary ACID system of record. All authoritative business entities, multi-tenant permissions, Brand Memory, normalized external observations, campaign strategies, creative metadata, task lifecycles, transactional outbox records, and authoritative cost accounting reside in **Core-owned PostgreSQL schemas** managed exclusively by the Java Core Backend.

### Core Schemas vs. Isolated `ai_runtime` Schema

- **Core-Owned Schemas (`core_*`):** Managed by the Core Backend via **Flyway** migrations. The Core Backend database role is the sole writer and reader of these schemas.
- **AI Runtime Schema (`ai_runtime`):** Provisioned via a **controlled setup/migration process** (separate from the normal AI Runtime database role) for LangGraph workflow checkpoints. The normal AI Runtime database role holds **DML-only privileges** (`SELECT`, `INSERT`, `UPDATE`, `DELETE`) restricted **exclusively** to `ai_runtime` and has **zero privileges** (no `SELECT`, `INSERT`, `UPDATE`, `DELETE`, `USAGE`, or `CREATE`) on any `core_*` schema.
- **Media Binaries:** Large media binaries (generated images, videos, storyboards, uploaded brand assets) are stored in **S3-compatible Object Storage**, never in PostgreSQL. PostgreSQL stores only immutable object references and authorization metadata.

```mermaid
flowchart TB
    Core["Core Backend (Java / Spring Boot)"]
    AIRuntime["AI Runtime (Python / FastAPI + LangGraph)"]
    CoreRole["DB Role: core_app (Read/Write core_* schemas)"]
    AIRole["DB Role: ai_runtime_app (DML-only on ai_runtime; ZERO access to core_*)"]

    subgraph PG["PostgreSQL (+ conditional pgvector)"]
        CoreSchemas["Core Business Schemas (core_identity, core_brand, core_integrations, core_intelligence, core_campaigns, core_execution)"]
        AISchema["Isolated Checkpoint Schema (ai_runtime)"]
    end

    Core -->|"Flyway + JPA/JDBC"| CoreRole
    CoreRole --> CoreSchemas
    AIRuntime -->|"Controlled Repository Adapter"| AIRole
    AIRole --> AISchema
```

---

## 2. Schema and Ownership Strategy

VYUHRA organizes PostgreSQL into **six Core-owned logical schemas** and **one AI Runtime-owned schema**—avoiding a separate schema per logical agent.

| Schema | Owner | Responsibility |
| :--- | :--- | :--- |
| **`core_identity`** | Core Backend | Users, organizations, memberships, roles, permissions, brand-level access grants, and invitations. |
| **`core_brand`** | Core Backend | Brands, profiles, products/services, target audiences, tone/communication guidelines, guardrails, Brand Memory entries, and conditional `pgvector` Brand Memory embeddings. |
| **`core_integrations`** | Core Backend | Platform connections (YouTube, Reddit, Instagram, X, Ad APIs), encrypted OAuth credentials, granted scopes, ingestion cursors, and normalized external observations with provenance. |
| **`core_intelligence`** | Core Backend | Topics/trends, trend snapshots, cross-platform clusters, conditional `pgvector` trend embeddings, brand relevance assessments, competitors, influencer profiles, partnerships, and ad creative/metric observations. |
| **`core_campaigns`** | Core Backend | Organic/paid campaigns, objectives/KPIs, strategies (evidence, assumptions, confidence, limitations), creative assets/versions, human approvals, campaign metrics, and validated learnings. |
| **`core_execution`** | Core Backend | Authoritative tasks (`PENDING`..`CANCELLED`), task attempts, baseline schedules, temporary watches, transactional outbox, authoritative cost ledger, tenant usage budgets, and audit logs. |
| **`ai_runtime`** | AI Runtime (Controlled Provisioning) | LangGraph workflow checkpoints and intermediate execution state, strictly scoped to `task_id`, `org_id`, and `brand_id`. |

### Consolidated Entity Catalogue

| Entity / Table | Schema | Primary Key | Tenant Ownership | Key Foreign Keys / Uniqueness | Lifecycle / Status Field |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `users` | `core_identity` | `id` (UUID) | Global identity | Unique `external_subject_id` | `status` (`ACTIVE`, `DISABLED`) |
| `organizations` | `core_identity` | `id` (UUID) | Primary tenant root | Unique `slug` | `status` (`ACTIVE`, `SUSPENDED`, `OFFBOARDING`) |
| `system_roles`, `permissions` | `core_identity` | `id` (UUID) | Global system-defined | Unique `name` / permission key | — |
| `organization_roles` | `core_identity` | `id` (UUID) | `org_id` | FK `org_id` → `organizations.id`; Unique `(org_id, id)`, `(org_id, name)` | — |
| `organization_memberships` | `core_identity` | `id` (UUID) | `org_id` | FK `org_id`, `user_id`; Nullable FK `system_role_id` XOR composite FK `(org_id, org_role_id)` → `organization_roles(org_id, id)`; Unique `(org_id, id)`, `(org_id, user_id)`, `(org_id, id, user_id)` | `status` (`ACTIVE`, `INVITED`, `REVOKED`) |
| `brand_access_grants` | `core_identity` | `id` (UUID) | `(org_id, brand_id)` | Composite FKs `(org_id, brand_id)` → `brands(org_id, id)`, `(org_id, membership_id)` → `organization_memberships(org_id, id)`; Nullable `brand_system_role_id` XOR composite `(org_id, brand_org_role_id)` | — |
| `organization_invitations` | `core_identity` | `id` (UUID) | `org_id` | FK `org_id`; `system_role_id` XOR composite `(org_id, org_role_id)`; Composite FK `(org_id, invited_by_membership_id, invited_by_user_id)` → `organization_memberships(org_id, id, user_id)` | `status` (`PENDING`, `ACCEPTED`, `EXPIRED`, `REVOKED`) |
| `brands` | `core_brand` | `id` (UUID) | `org_id` | FK `org_id`; Unique `(org_id, id)` | `status` (`DRAFT`, `ACTIVE`, `ARCHIVED`) |
| `brand_profiles`, `brand_products`, `brand_audiences`, `brand_guidelines` | `core_brand` | `id` (UUID) | `(org_id, brand_id)` | Composite FK `(org_id, brand_id)` → `brands(org_id, id)`; `brand_audiences` Unique `(org_id, brand_id, id)` | `status` / `severity` |
| `brand_memory_entries` | `core_brand` | `id` (UUID) | `(org_id, brand_id)` | Composite FK `(org_id, brand_id)` → `brands(org_id, id)`; Unique `(org_id, brand_id, id)` | `approval_status` (`PENDING_REVIEW`, `APPROVED`, `REJECTED`, `SUPERSEDED`) |
| `brand_memory_embeddings` *(Conditional)* | `core_brand` | `id` (UUID) | `(org_id, brand_id)` | Composite FK `(org_id, brand_id, memory_entry_id)` → `brand_memory_entries(org_id, brand_id, id)` | — |
| `platform_connections` | `core_integrations` | `id` (UUID) | `(org_id, brand_id)` | Composite FK `(org_id, brand_id)` → `brands(org_id, id)`; Unique `(org_id, brand_id, id)` | `status` (`ACTIVE`, `NEEDS_REAUTH`, `RATE_LIMITED`, `DISCONNECTED`) |
| `ingestion_cursors` | `core_integrations` | `id` (UUID) | `(org_id, brand_id)` | Composite FK `(org_id, brand_id, connection_id)` → `platform_connections(org_id, brand_id, id)` | — |
| `shared_public_observations` | `core_integrations` | `id` (UUID) | Global public baseline (no `org_id`/`brand_id`) | Unique `(platform, external_id, content_type)` | `is_untrusted = true` |
| `tenant_observations` | `core_integrations` | `id` (UUID) | `(org_id, brand_id)` | Composite FK `(org_id, brand_id)` → `brands(org_id, id)`; Nullable FKs `connection_id` (composite), `shared_observation_id`; Unique `(org_id, brand_id, id)`, `(org_id, brand_id, platform, external_id, content_type)` | `is_untrusted = true` |
| `shared_trends`, `shared_trend_snapshots`, `shared_trend_observation_links` | `core_intelligence` | `id` (UUID) | Global public baseline (no `org_id`/`brand_id`) | FK `shared_trend_id` → `shared_trends(id)`, `shared_observation_id` → `shared_public_observations(id)` | `lifecycle_stage` |
| `tenant_trends`, `tenant_trend_snapshots`, `tenant_trend_observation_links` | `core_intelligence` | `id` (UUID) | `(org_id, brand_id)` | Composite FK `(org_id, brand_id)` → `brands(org_id, id)`; Child composite FKs → `tenant_trends(org_id, brand_id, id)`, `tenant_observations(org_id, brand_id, id)` | `lifecycle_stage` |
| `shared_trend_embeddings`, `tenant_trend_embeddings` *(Conditional)* | `core_intelligence` | `id` (UUID) | Global vs. `(org_id, brand_id)` | `shared_trend_id` FK vs. composite FK `(org_id, brand_id, tenant_trend_id)` | — |
| `brand_relevance_assessments` | `core_intelligence` | `id` (UUID) | `(org_id, brand_id)` | Composite FKs → `brands(org_id, id)`, `tasks(org_id, brand_id, id)`; `shared_trend_id` XOR composite `(org_id, brand_id, tenant_trend_id)` | `confidence_level` |
| `competitors`, `competitor_observations` | `core_intelligence` | `id` (UUID) | `(org_id, brand_id)` | Composite FKs → `brands`, `competitors(org_id, brand_id, id)`; `tenant_observation_id` (composite FK) XOR `shared_observation_id` | `status` (`ACTIVE`, `PAUSED`) |
| `influencer_profiles`, `influencer_partnerships` | `core_intelligence` | `id` (UUID) | `(org_id, brand_id)` | Composite FKs → `brands`, `influencer_profiles(org_id, brand_id, id)`, nullable `competitors(org_id, brand_id, id)`; `tenant_observation_id` XOR `shared_observation_id` | `confidence_level` |
| `ad_creatives`, `ad_observations` | `core_intelligence` | `id` (UUID) | `(org_id, brand_id)` | Composite FKs → `brands`, nullable `competitors(org_id, brand_id, id)`, `ad_creatives(org_id, brand_id, id)`; `tenant_observation_id` XOR `shared_observation_id` | `observation_type` (`ACTUAL`, `ESTIMATED`) |
| `campaigns` | `core_campaigns` | `id` (UUID) | `(org_id, brand_id)` | Composite FK `(org_id, brand_id)` → `brands(org_id, id)`; Unique `(org_id, brand_id, id)` | `status` (`DRAFT`, `PROPOSED`, `APPROVED`, `ACTIVE`, `COMPLETED`, `ARCHIVED`) |
| `campaign_objectives`, `campaign_audiences`, `campaign_strategies` | `core_campaigns` | `id` (UUID) | `(org_id, brand_id)` | Composite FKs → `campaigns(org_id, brand_id, id)`, `brand_audiences(org_id, brand_id, id)`, `tasks(org_id, brand_id, id)` | `approval_status` (`PENDING`, `APPROVED`, `REJECTED`, `SUPERSEDED`) |
| `creative_assets`, `creative_versions`, `creative_approvals` | `core_campaigns` | `id` (UUID) | `(org_id, brand_id)` | Composite FKs → `brands`, `campaigns`, `creative_assets(org_id, brand_id, id)`, `creative_versions(org_id, brand_id, asset_id, id)`, `tasks`; `creative_approvals` composite FK `(org_id, reviewer_membership_id, reviewer_user_id)` → `organization_memberships(org_id, id, user_id)` | `status` (`DRAFT`, `IN_REVIEW`, `APPROVED`, `REJECTED`, `SUPERSEDED`) |
| `campaign_metrics`, `campaign_learnings` | `core_campaigns` | `id` (UUID) | `(org_id, brand_id)` | Composite FKs → `campaigns`, nullable `creative_assets`, nullable `brand_memory_entries`, nullable `(org_id, validated_by_membership_id, validated_by_user_id)` → `organization_memberships(org_id, id, user_id)` | `validation_status` (`PROPOSED`, `VALIDATED`, `REJECTED`) |
| `tasks` | `core_execution` | `id` (UUID) | `(org_id, brand_id)` | Composite FK `(org_id, brand_id)` → `brands(org_id, id)`, nullable `(org_id, requested_by_membership_id, requested_by_user_id)` → `organization_memberships(org_id, id, user_id)`; Unique `(org_id, brand_id, id)`, `(org_id, brand_id, idempotency_key)` | `status` (`PENDING`, `RUNNING`, `CANCELLING`, `PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`) |
| `task_attempts` | `core_execution` | `id` (UUID) | `(org_id, brand_id)` | Composite FK `(org_id, brand_id, task_id)` → `tasks(org_id, brand_id, id)` | `status` (`STARTED`, `SUCCEEDED`, `TIMED_OUT`, `FAILED`) |
| `monitoring_schedules` | `core_execution` | `id` (UUID) | `(org_id, brand_id)` | Composite FK `(org_id, brand_id)` → `brands(org_id, id)` | `is_enabled` |
| `temporary_watches` | `core_execution` | `id` (UUID) | `(org_id, brand_id)` | Composite FKs `(org_id, brand_id)` → `brands`, nullable `(org_id, brand_id, summary_task_id)` → `tasks`, `(org_id, created_by_membership_id, created_by_user_id)` → `organization_memberships(org_id, id, user_id)` | `status` (`ACTIVE`, `EXPIRED`, `CANCELLED`) |
| `transactional_outbox` | `core_execution` | `id` (UUID) | `org_id` (required), `brand_id` (nullable for org-wide) | FK `org_id` → `organizations.id`; Nullable composite FK `(org_id, brand_id)` → `brands(org_id, id)`; Polymorphic `(aggregate_type, aggregate_id)` validated by Core; Unique `idempotency_key` | `status` (`PENDING`, `IN_FLIGHT`, `PUBLISHED`, `DEAD_LETTERED`) |
| `cost_ledger_entries`, `tenant_usage_budgets` | `core_execution` | `id` (UUID) | `(org_id, brand_id)` or `org_id` (org cap) | Composite FK `(org_id, brand_id, task_id)` → `tasks`; Unique `(task_id, idempotency_key)` | `accounting_status` (`ESTIMATED`, `RECONCILED`) |
| `deletion_requests`, `audit_logs` | `core_execution` | `id` (UUID) | `org_id` (required), `brand_id` (nullable only for `ORGANIZATION` scope) | FK `org_id` → `organizations.id`; Nullable composite FKs `(org_id, brand_id)` → `brands(org_id, id)`, `(org_id, brand_id, connection_id)` → `platform_connections(org_id, brand_id, id)`; `CHECK` binding `deletion_scope` to `brand_id`/`connection_id`; Nullable `(org_id, actor_membership_id, actor_user_id)` → `organization_memberships(org_id, id, user_id)` | `status` (`PENDING`, `IN_PROGRESS`, `COMPLETED`, `FAILED`) |
| `workflow_checkpoints`, `checkpoint_blobs`, `checkpoint_writes` | `ai_runtime` | `(task_id, org_id, brand_id, ...)` | `(org_id, brand_id, task_id)` | Enforced via adapter + RLS; zero `core_*` FKs/access | — |

---

## 3. Multi-Tenant Data Model

VYUHRA enforces a strict two-level tenant hierarchy: **Organization → Brand**.

### Composite-Key Cross-Tenant Prevention

Storing `org_id` and `brand_id` columns alone is insufficient if foreign keys reference only a single surrogate `id`. To prevent cross-tenant references at the database constraint level:

1. **Parent Composite Unique Keys:** Every parent entity in the tenant hierarchy declares a composite unique key alongside its surrogate `id` PK: `brands(org_id, id)`, `organization_memberships(org_id, id)` and `organization_memberships(org_id, id, user_id)`, `organization_roles(org_id, id)`, `brand_audiences(org_id, brand_id, id)`, `brand_memory_entries(org_id, brand_id, id)`, `platform_connections(org_id, brand_id, id)`, `tenant_observations(org_id, brand_id, id)`, `tenant_trends(org_id, brand_id, id)`, `competitors(org_id, brand_id, id)`, `influencer_profiles(org_id, brand_id, id)`, `ad_creatives(org_id, brand_id, id)`, `campaigns(org_id, brand_id, id)`, `creative_assets(org_id, brand_id, id)`, `creative_versions(org_id, brand_id, asset_id, id)`, and `tasks(org_id, brand_id, id)`.
2. **Mandatory Child Composite Foreign Keys:** Every child entity carries `(org_id, brand_id)` (and parent entity IDs) and declares matching composite FKs. Nullable child FKs (such as `campaign_metrics.creative_asset_id`, `campaign_learnings.promoted_memory_entry_id`, `temporary_watches.summary_task_id`, and `ad_creatives.competitor_id`) still declare composite FKs—under PostgreSQL `MATCH SIMPLE`, the constraint permits `NULL` when the optional reference is absent, and strictly enforces matching `(org_id, brand_id, <parent_id>)` whenever non-null.
3. **Organization-Wide vs. Genuinely Global Records:** Organization-wide records (`organization_memberships`, `organization_invitations`, `organization_roles`, org-level `tenant_usage_budgets`, org-wide `transactional_outbox` / `deletion_requests` / `audit_logs` where `brand_id IS NULL`) carry `org_id` (`NOT NULL`, FK → `organizations.id`) and omit `brand_id` by design, using a nullable composite FK `(org_id, brand_id)` → `brands(org_id, id)` when `brand_id` is optionally present. Genuinely global/shared records (`shared_public_observations`, `shared_trends`, `system_roles`) contain **zero** tenant-confidential data.
4. **Polymorphic Exception (`transactional_outbox`):** `transactional_outbox.aggregate_type + aggregate_id` is intentionally polymorphic across `TASK`, `CAMPAIGN`, `WATCH`, and `CONNECTION`, so a single-table SQL FK is not applicable. Core Backend validates that `aggregate_id` belongs to `(org_id, brand_id)` before inserting the outbox row in the same ACID transaction, and consumers re-verify `(org_id, brand_id)` ownership on load.

**Result:** Cross-tenant relational references are prevented by database constraints across all direct parent-child relationships, reinforced by Core Backend authorization checks on polymorphic and actor references.

```mermaid
erDiagram
    organizations ||--o{ brands : "owns (org_id)"
    organizations ||--o{ organization_memberships : "has"
    users ||--o{ organization_memberships : "belongs to"
    brands ||--o{ brand_memory_entries : "scopes (org_id, brand_id)"
    brands ||--o{ platform_connections : "scopes (org_id, brand_id)"
    brands ||--o{ campaigns : "scopes (org_id, brand_id)"
    brands ||--o{ tasks : "scopes (org_id, brand_id)"
    campaigns ||--o{ campaign_strategies : "scopes (org_id, brand_id, campaign_id)"
    campaigns ||--o{ creative_assets : "scopes (org_id, brand_id, campaign_id)"
    creative_assets ||--o{ creative_versions : "versions"
    creative_versions ||--o{ creative_approvals : "reviewed via"
    tasks ||--o{ task_attempts : "attempts (org_id, brand_id, task_id)"
    tasks ||--o{ cost_ledger_entries : "charges (org_id, brand_id, task_id)"
```

---

## 4. Identity, Organizations and Memberships

Authentication is delegated to an external/managed OIDC Identity Provider (finalized via the security decision process); PostgreSQL stores authoritative identity mapping, organization membership, and authorization state:

- **`users` (`core_identity`):** `id` (UUID PK), `external_issuer` (VARCHAR 512, `NOT NULL`), `external_subject_id` (VARCHAR 255, `NOT NULL`), unique `(external_issuer, external_subject_id)`, `email`, `display_name`, `status` (`ACTIVE`, `DISABLED`), `created_at`, `updated_at`.
- **`organizations` (`core_identity`):** `id` (UUID PK), `name`, `slug` (unique), `status` (`ACTIVE`, `SUSPENDED`, `OFFBOARDING`), `created_at`, `updated_at`.
- **`system_roles`, `organization_roles`, and `permissions` (`core_identity`):**
  To eliminate the `MATCH SIMPLE` bypass where a nullable `role_org_id` could allow a single-column `role_id` FK to reference another organization's custom role, system roles and organization-defined roles are separated into distinct tables:
  - **`system_roles`:** Global system-defined roles (`id` PK, unique `name`, e.g., `ORG_ADMIN`, `BRAND_MANAGER`, `STRATEGIST`, `REVIEWER`, `ANALYST`, `VIEWER`).
  - **`organization_roles`:** Organization-defined custom roles (`id` PK, `org_id` `NOT NULL` FK → `organizations.id`, unique `(org_id, id)`, unique `(org_id, name)`).
  - **`permissions`:** Granular permissions (`BRAND_CREATE`, `STRATEGY_APPROVE`, `CREATIVE_APPROVE`, `WATCH_CREATE`, `CONNECTION_MANAGE`) mapped to system and organization roles.
- **`organization_memberships` (`core_identity`):** `id` (PK), `org_id` (`NOT NULL` FK → `organizations.id`), `user_id` (`NOT NULL` FK → `users.id`), `system_role_id` (nullable FK → `system_roles.id`), `org_role_id` (nullable), `status` (`ACTIVE`, `INVITED`, `REVOKED`), unique `(org_id, id)`, `(org_id, user_id)`, and `(org_id, id, user_id)`.
  - **Database-Enforced Role Isolation:** `CHECK ((system_role_id IS NOT NULL) <> (org_role_id IS NOT NULL))` ensures exactly one role is assigned. Because `org_id` is `NOT NULL`, the composite FK `(org_id, org_role_id)` → `organization_roles(org_id, id)` is **always** enforced whenever `org_role_id` is non-null—making it structurally impossible for an organization to assign another organization's custom role.
  - **Membership Preservation:** Revoked memberships transition to `status = 'REVOKED'` rather than being deleted, preserving historical approval and audit foreign keys.
- **`brand_access_grants` (`core_identity`):** Optional brand-level scoping (`org_id`, `brand_id`, `membership_id`, `brand_system_role_id`, `brand_org_role_id`) with composite FKs `(org_id, brand_id)` → `brands(org_id, id)`, `(org_id, membership_id)` → `organization_memberships(org_id, id)`, nullable `brand_system_role_id` → `system_roles(id)`, nullable composite `(org_id, brand_org_role_id)` → `organization_roles(org_id, id)`, and `CHECK ((brand_system_role_id IS NOT NULL) <> (brand_org_role_id IS NOT NULL))`.
- **`organization_invitations` (`core_identity`):** `id`, `org_id` (`NOT NULL` FK → `organizations.id`), `email_hash` (keyed HMAC-SHA-256), `system_role_id` (nullable FK → `system_roles.id`), `org_role_id` (nullable), enforcing the identical `CHECK ((system_role_id IS NOT NULL) <> (org_role_id IS NOT NULL))` + composite FK `(org_id, org_role_id)` → `organization_roles(org_id, id)` + partial unique index `uq_org_invitations_pending_email` on `(org_id, email_hash) WHERE status = 'PENDING'`, plus `invited_by_membership_id`, `invited_by_user_id` (composite FK `(org_id, invited_by_membership_id, invited_by_user_id)` → `organization_memberships(org_id, id, user_id)`), `expires_at`, `status` (`PENDING`, `ACCEPTED`, `EXPIRED`, `REVOKED`).
- **Structural Actor Association vs. Runtime Authorization vs. Audit Preservation:**
  1. **Structural Identity Association:** Organization-scoped human-actor tables (`creative_approvals`, `campaign_learnings`, `audit_logs`, `tasks`, `temporary_watches`, `organization_invitations`, `deletion_requests`) reference `(org_id, <actor>_membership_id, <actor>_user_id)` via a composite FK to `organization_memberships(org_id, id, user_id)`, guaranteeing the actor belongs to `org_id` and that the membership and user match. (Automated/scheduled rows on `tasks`, `audit_logs`, `campaign_learnings`, and `deletion_requests` keep both membership and user columns nullable with `CHECK ((membership_id IS NULL) = (user_id IS NULL))` rather than inventing a synthetic human actor.)
  2. **Authorization at Action Time:** Core Backend verifies at action time that the authenticated OIDC user's membership has `status = 'ACTIVE'`, holds required `brand_access_grants` (when brand-scoped), and has the required permission.
  3. **Historical Audit Preservation:** Keeping revoked memberships with `status = 'REVOKED'` alongside immutable `actor_subject_snapshot` in `audit_logs` ensures historical approvals and audit trails remain valid and traceable even after a user leaves an organization.

---

## 5. Brand and Brand Memory

Brand Memory is strictly brand-isolated and explicitly distinguishes **factual brand data**, **user-provided preferences**, **validated campaign learnings**, and **AI-generated inferences**:

- **`brands` (`core_brand`):** `id` (PK), `org_id` (FK → `organizations.id`), `name`, `industry`, `primary_locale`, `status` (`DRAFT`, `ACTIVE`, `ARCHIVED`), unique `(org_id, id)`.
- **`brand_profiles` (`core_brand`):** `(org_id, brand_id)` composite FK → `brands`, `positioning_statement`, `value_proposition`, `voice_tone_summary`, `version`, `updated_at`.
- **`brand_products` (`core_brand`):** `id`, `org_id`, `brand_id`, `name`, `category`, `description`, `target_positioning`, `status`.
- **`brand_audiences` (`core_brand`):** `id`, `org_id`, `brand_id`, `persona_name`, `demographics_jsonb` (flexible segment attributes), `pain_points`, `channels`.
- **`brand_guidelines` (`core_brand`):** `id`, `org_id`, `brand_id`, `guideline_type` (`VOICE`, `VISUAL`, `GUARDRAIL`, `PROHIBITED_TOPIC`), `rule_text`, `severity` (`HARD_BLOCK`, `ADVISORY`).
- **`brand_memory_entries` (`core_brand`):** `id`, `org_id`, `brand_id`, `memory_type` (`FACTUAL_BRAND_INFO`, `USER_PREFERENCE`, `VALIDATED_LEARNING`, `AI_INFERENCE`), `epistemic_status` (`FACT`, `PREFERENCE`, `AI_INFERENCE`), `content`, `source_ref_type`, `source_ref_id`, `approval_status` (`PENDING_REVIEW`, `APPROVED`, `REJECTED`, `SUPERSEDED`), `created_at`.
- **`brand_memory_embeddings` (`core_brand`, Conditional `pgvector`):** `id`, `org_id`, `brand_id`, `memory_entry_id` (composite FK `(org_id, brand_id, memory_entry_id)` → `brand_memory_entries`), `embedding_model`, `embedding_vector` (`vector(N)`), `created_at`. Only populated when `pgvector` semantic retrieval is enabled.

---

## 6. Platform Integrations and External Data

- **`platform_connections` (`core_integrations`):** `id`, `org_id`, `brand_id` (composite FK `(org_id, brand_id)` → `brands(org_id, id)`), `platform` (`YOUTUBE`, `REDDIT`, `INSTAGRAM`, `X`, `META_ADS`, `GOOGLE_ADS`), `external_account_id`, `auth_type` (`OAUTH2`, `API_KEY`), `encrypted_credentials` (envelope/AEAD-encrypted ciphertext; **never plaintext**), `key_version` (supporting managed secret/KMS key rotation without downtime), `granted_scopes` (array/JSONB), `status` (`ACTIVE`, `NEEDS_REAUTH`, `RATE_LIMITED`, `DISCONNECTED`), `token_expires_at`, `last_successful_poll_at`, unique `(org_id, brand_id, id)`.
- **`ingestion_cursors` (`core_integrations`):** `id`, `org_id`, `brand_id`, `connection_id` (composite FK `(org_id, brand_id, connection_id)` → `platform_connections(org_id, brand_id, id)`), `source_stream_key`, `cursor_token`, `high_water_mark_at`, `updated_at`.
- **Separation of Shared Public vs. Tenant-Owned Observations:**
  To eliminate nullable `org_id`/`brand_id` ambiguity and prevent global uniqueness constraints from coupling tenants, VYUHRA separates shared public-baseline observations from tenant-owned observations:
  - **`shared_public_observations` (`core_integrations`):** Stores **only** non-confidential public-platform observations collected from unauthenticated/public endpoints (zero tenant OAuth tokens, zero private metrics). Columns: `id` (PK), `platform`, `external_id`, `source_url`, `content_type` (`POST`, `COMMENT`, `VIDEO`, `SHORT`, `REEL`, `AD_CREATIVE`, `CREATOR_PROFILE`), `author_external_id`, `normalized_text`, `raw_metadata_jsonb`, `dedup_hash`, `observation_type` (`ACTUAL`, `ESTIMATED`), `is_untrusted` (`true`), `observed_at`, `collected_at`, `retention_expires_at`. Unique `(platform, external_id, content_type)`.
  - **`tenant_observations` (`core_integrations`):** Stores **all** observations collected via a brand's authorized `platform_connections`, competitor watches, or `temporary_watches`. Mandatory `org_id` and `brand_id` (`NOT NULL`), composite FK `(org_id, brand_id)` → `brands(org_id, id)`, nullable composite FK `(org_id, brand_id, connection_id)` → `platform_connections(org_id, brand_id, id)`, nullable FK `shared_observation_id` → `shared_public_observations(id)`, unique `(org_id, brand_id, id)`, and **tenant-scoped** uniqueness `(org_id, brand_id, platform, external_id, content_type)` so independent brands can ingest the same external post without coupling or collisions.

---

## 7. Intelligence, Trends and Relevance

Explicitly separates **actual observations**, **estimated metrics**, and **AI-generated predictions**, and isolates shared baseline trends from tenant-specific trends:

- **Shared Baseline Trends (`core_intelligence`):**
  - **`shared_trends`:** Global public trend clusters derived strictly from `shared_public_observations` (`id`, `canonical_label`, `cluster_summary`, `lifecycle_stage` (`EMERGING`, `GROWING`, `VIRAL_SPIKE`, `PEAKING`, `FADING`), `cross_platform_platforms`, `first_observed_at`, `last_observed_at`, `epistemic_type` (`AI_INFERENCE`)). Contains zero tenant data.
  - **`shared_trend_snapshots`:** Time-series points (`id`, `shared_trend_id` FK → `shared_trends.id`, `snapshot_at`, `mention_velocity`, `engagement_volume`, `observation_type` (`ACTUAL` vs. `ESTIMATED`)).
  - **`shared_trend_observation_links`:** Maps `shared_trend_id` → `shared_trends(id)` and `shared_observation_id` → `shared_public_observations(id)`.
  - **`shared_trend_embeddings` *(Conditional `pgvector`)*:** `id`, `shared_trend_id` (FK → `shared_trends.id`), `embedding_model`, `embedding_vector`.
- **Tenant-Scoped Trends (`core_intelligence`):**
  - **`tenant_trends`:** Brand-specific trend clusters (e.g., from temporary watches or workspace-specific observations) with mandatory `(org_id, brand_id)` composite FK → `brands(org_id, id)` and unique `(org_id, brand_id, id)`.
  - **`tenant_trend_snapshots` & `tenant_trend_observation_links` & `tenant_trend_embeddings` *(Conditional `pgvector`)*:** All carry `(org_id, brand_id)` and enforce composite FKs `(org_id, brand_id, tenant_trend_id)` → `tenant_trends(org_id, brand_id, id)` and `(org_id, brand_id, tenant_observation_id)` → `tenant_observations(org_id, brand_id, id)`.
- **`brand_relevance_assessments` (`core_intelligence`):** `id`, `org_id`, `brand_id` (composite FK → `brands(org_id, id)`), `shared_trend_id` (nullable FK → `shared_trends.id`), `tenant_trend_id` (nullable composite FK `(org_id, brand_id, tenant_trend_id)` → `tenant_trends(org_id, brand_id, id)`), `CHECK ((shared_trend_id IS NOT NULL) <> (tenant_trend_id IS NOT NULL))`, `task_id` (composite FK `(org_id, brand_id, task_id)` → `tasks(org_id, brand_id, id)`), `relevance_score`, `epistemic_type` (`AI_PREDICTION`), `explanation_text`, `supporting_evidence_jsonb`, `assumptions_jsonb`, `confidence_level` (`HIGH`, `MEDIUM`, `LOW`), `limitations_text`, `assessed_at`.

---

## 8. Campaigns and Marketing Strategy

Supports **organic**, **paid**, and **integrated** campaigns as first-class entities:

- **`campaigns` (`core_campaigns`):** `id`, `org_id`, `brand_id` (composite FK `(org_id, brand_id)` → `brands(org_id, id)`), `name`, `channel_scope` (`ORGANIC`, `PAID`, `INTEGRATED`), `status` (`DRAFT`, `PROPOSED`, `APPROVED`, `ACTIVE`, `COMPLETED`, `ARCHIVED`), `start_date`, `end_date`, unique `(org_id, brand_id, id)`.
- **`campaign_objectives` (`core_campaigns`):** `id`, `org_id`, `brand_id`, `campaign_id` (composite FK `(org_id, brand_id, campaign_id)` → `campaigns(org_id, brand_id, id)`), `kpi_name`, `target_value`, `unit`, `timeframe`.
- **`campaign_audiences` (`core_campaigns`):** `id`, `org_id`, `brand_id`, `campaign_id` (composite FK → `campaigns(org_id, brand_id, id)`), `audience_id` (composite FK `(org_id, brand_id, audience_id)` → `brand_audiences(org_id, brand_id, id)`), `targeting_notes`.
- **`campaign_strategies` (`core_campaigns`):** `id`, `org_id`, `brand_id`, `campaign_id` (composite FK → `campaigns(org_id, brand_id, id)`), `version`, `positioning_angle`, `messaging_pillars_jsonb`, `channel_plan_jsonb` (organic & paid mix), `evidence_refs_jsonb`, `assumptions_jsonb`, `confidence_level`, `estimated_impact_jsonb` (explicitly marked `AI_PREDICTION`), `limitations_text`, `approval_status` (`PENDING`, `APPROVED`, `REJECTED`, `SUPERSEDED`), `generated_by_task_id` (composite FK `(org_id, brand_id, generated_by_task_id)` → `tasks(org_id, brand_id, id)`).

---

## 9. Creative Production and Asset Management

Supports both **text-based creatives** and **actual AI-generated image/video assets** with mandatory human approval:

- **`creative_assets` (`core_campaigns`):** `id`, `org_id`, `brand_id` (composite FK → `brands(org_id, id)`), `campaign_id` (nullable composite FK `(org_id, brand_id, campaign_id)` → `campaigns(org_id, brand_id, id)`), `asset_type` (`TEXT_HOOK`, `CAPTION`, `SCRIPT`, `STORYBOARD`, `AD_COPY`, `IMAGE`, `VIDEO`), `target_format` (`REELS`, `SHORTS`, `FEED_POST`, `DISPLAY_AD`, `VIDEO_AD`), `title`, `current_version_id`, `status` (`DRAFT`, `IN_REVIEW`, `APPROVED`, `REJECTED`, `SUPERSEDED`), unique `(org_id, brand_id, id)`.
- **`creative_versions` (`core_campaigns`):** `id`, `org_id`, `brand_id`, `asset_id` (composite FK `(org_id, brand_id, asset_id)` → `creative_assets(org_id, brand_id, id)`), `version_number`, `text_content` (for text assets), `object_storage_bucket`, `object_storage_key` (naming convention `{org_id}/{brand_id}/...`; **not** an authorization mechanism), `mime_type`, `byte_size`, `generation_provider`, `generation_model`, `prompt_hash`, `brand_memory_version`, `provider_limitations_noted`, `generated_by_task_id` (composite FK `(org_id, brand_id, generated_by_task_id)` → `tasks(org_id, brand_id, id)`), `created_at`, unique `(org_id, brand_id, asset_id, id)`.
  - **Access Rule:** Core Backend authorizes every download/preview against `(org_id, brand_id)` RBAC before issuing short-lived pre-signed URLs.
- **`creative_approvals` (`core_campaigns`):** `id`, `org_id`, `brand_id`, `asset_id`, `version_id` (composite FK `(org_id, brand_id, asset_id, version_id)` → `creative_versions(org_id, brand_id, asset_id, id)`), `decision` (`APPROVED`, `REJECTED`, `CHANGES_REQUESTED`), `reviewer_membership_id`, `reviewer_user_id` (`NOT NULL`, composite FK `(org_id, reviewer_membership_id, reviewer_user_id)` → `organization_memberships(org_id, id, user_id)`; Core verifies active membership, brand access, and `CREATIVE_APPROVE` permission at decision time), `feedback_notes`, `decided_at`.

---

## 10. Influencer, Competitor and Advertising Intelligence

Avoids duplicating raw observations by referencing `tenant_observation_id` (composite FK `(org_id, brand_id, tenant_observation_id)` → `tenant_observations(org_id, brand_id, id)`) XOR `shared_observation_id` (FK → `shared_public_observations.id`) with `CHECK ((tenant_observation_id IS NOT NULL) <> (shared_observation_id IS NOT NULL))`:

- **`competitors` (`core_intelligence`):** `id`, `org_id`, `brand_id` (composite FK → `brands(org_id, id)`), `competitor_name`, `primary_domain`, `tracked_handles_jsonb`, `status` (`ACTIVE`, `PAUSED`), unique `(org_id, brand_id, id)`.
- **`competitor_observations` (`core_intelligence`):** `id`, `org_id`, `brand_id`, `competitor_id` (composite FK `(org_id, brand_id, competitor_id)` → `competitors(org_id, brand_id, id)`), `tenant_observation_id` XOR `shared_observation_id`, `detected_theme`, `creative_pattern`, `messaging_shift_note`, `observed_at`.
- **`influencer_profiles` (`core_intelligence`):** `id`, `org_id`, `brand_id` (composite FK → `brands(org_id, id)`), `platform`, `external_creator_id`, `handle`, `display_name`, `content_style_summary`, `audience_fit_score` (`AI_PREDICTION`), `fit_rationale`, `limitations_text`, `last_updated_at`, unique `(org_id, brand_id, id)`.
- **`influencer_partnerships` (`core_intelligence`):** `id`, `org_id`, `brand_id`, `influencer_id` (composite FK `(org_id, brand_id, influencer_id)` → `influencer_profiles(org_id, brand_id, id)`), `partner_brand_name`, `competitor_id` (nullable composite FK `(org_id, brand_id, competitor_id)` → `competitors(org_id, brand_id, id)`), `tenant_observation_id` XOR `shared_observation_id`, `partnership_type` (`SPONSORSHIP`, `COLLABORATION`, `AFFILIATE`), `confidence_level`, `observed_at`.
- **`ad_creatives` (`core_intelligence`):** `id`, `org_id`, `brand_id` (composite FK → `brands(org_id, id)`), `platform`, `external_ad_id`, `advertiser_name`, `competitor_id` (nullable composite FK `(org_id, brand_id, competitor_id)` → `competitors(org_id, brand_id, id)`), `tenant_observation_id` XOR `shared_observation_id`, `format`, `creative_angle_summary`, `first_seen_at`, `last_seen_at`, unique `(org_id, brand_id, id)`.
- **`ad_observations` (`core_intelligence`):** `id`, `org_id`, `brand_id`, `ad_creative_id` (composite FK `(org_id, brand_id, ad_creative_id)` → `ad_creatives(org_id, brand_id, id)`), `snapshot_at`, `impressions_range_or_count`, `spend_range_or_amount`, `ctr_or_engagement`, `observation_type` (`ACTUAL` vs. `ESTIMATED`), `fatigue_signal` (`AI_INFERENCE`).

---

## 11. Campaign Performance and Learning

Distinguishes observed metrics from estimated attributions and AI-synthesized correlations (never claiming unproven causation):

- **`campaign_metrics` (`core_campaigns`):** `id`, `org_id`, `brand_id`, `campaign_id` (composite FK `(org_id, brand_id, campaign_id)` → `campaigns(org_id, brand_id, id)`), `creative_asset_id` (nullable composite FK `(org_id, brand_id, creative_asset_id)` → `creative_assets(org_id, brand_id, id)`), `platform`, `channel_type` (`ORGANIC`, `PAID`), `metric_date`, `metric_name`, `metric_value`, `target_value` (nullable), `observation_type` (`ACTUAL`, `ESTIMATED`), `attribution_source`, `collected_at`.
- **`campaign_learnings` (`core_campaigns`):** `id`, `org_id`, `brand_id`, `campaign_id` (composite FK `(org_id, brand_id, campaign_id)` → `campaigns(org_id, brand_id, id)`), `learning_summary`, `pattern_type` (`WINNING_PATTERN`, `UNDERPERFORMING_PATTERN`, `CREATIVE_FATIGUE`, `AUDIENCE_INSIGHT`), `supporting_metrics_jsonb`, `epistemic_note` (explicitly distinguishes observed correlation from causal proof), `confidence_level`, `validation_status` (`PROPOSED`, `VALIDATED`, `REJECTED`), `validated_by_membership_id`, `validated_by_user_id` (both nullable while `PROPOSED`, composite FK `(org_id, validated_by_membership_id, validated_by_user_id)` → `organization_memberships(org_id, id, user_id)` with `CHECK ((validated_by_membership_id IS NULL) = (validated_by_user_id IS NULL))`; Core verifies active membership and permission at validation time), `promoted_memory_entry_id` (nullable composite FK `(org_id, brand_id, promoted_memory_entry_id)` → `brand_memory_entries(org_id, brand_id, id)`), `created_at`.

---

## 12. Task, Scheduling and Temporary Watch Model

Preserves the exact authoritative lifecycle: `PENDING`, `RUNNING`, `CANCELLING`, `PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`.

- **`tasks` (`core_execution`):** `id` (PK), `org_id`, `brand_id` (composite FK → `brands(org_id, id)`), `task_type` (`BRAND_MEMORY_EMBED`, `TREND_CLUSTER`, `RELEVANCE_SCORE`, `CONVERSATION_TURN`, `STRATEGY_GEN`, `CREATIVE_GEN`, `MEDIA_GEN`, `PAID_ANALYSIS`, `INFLUENCER_DISCOVERY`, `CAMPAIGN_LEARNING`, `WATCH_SUMMARY`), `status` (`PENDING`, `RUNNING`, `CANCELLING`, `PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`), `priority`, `idempotency_key` (unique per `(org_id, brand_id, idempotency_key)`), `correlation_id`, `requested_by_membership_id`, `requested_by_user_id` (both explicitly nullable for scheduled/system-created tasks; composite FK `(org_id, requested_by_membership_id, requested_by_user_id)` → `organization_memberships(org_id, id, user_id)` with `CHECK ((requested_by_membership_id IS NULL) = (requested_by_user_id IS NULL))`), `budget_limit_usd`, `timeout_seconds`, `cancellation_requested_at`, `partial_failure_details_jsonb`, `created_at`, `updated_at`, `completed_at`, unique `(org_id, brand_id, id)`.
- **`task_attempts` (`core_execution`):** `id`, `org_id`, `brand_id`, `task_id` (composite FK `(org_id, brand_id, task_id)` → `tasks(org_id, brand_id, id)`), `attempt_number`, `worker_id`, `status` (`STARTED`, `SUCCEEDED`, `TIMED_OUT`, `FAILED`), `error_code`, `error_message`, `started_at`, `ended_at`.
- **`monitoring_schedules` (`core_execution`):** `id`, `org_id`, `brand_id` (composite FK → `brands(org_id, id)`), `schedule_type` (`TREND_BASELINE`, `COMPETITOR_BASELINE`, `ANALYTICS_SYNC`), `cron_or_interval`, `is_enabled`, `next_run_at`, `last_run_at`, `locked_by`, `locked_until`.
- **`temporary_watches` (`core_execution`):** `id`, `org_id`, `brand_id` (composite FK → `brands(org_id, id)`), `watch_query_jsonb` (topic/hashtag/competitor), `platforms_jsonb`, `status` (`ACTIVE`, `EXPIRED`, `CANCELLED`), `starts_at`, `expires_at` (hard expiration), `poll_interval_minutes`, `isolated_quota_limit`, `summary_task_id` (nullable composite FK `(org_id, brand_id, summary_task_id)` → `tasks(org_id, brand_id, id)`), `created_by_membership_id`, `created_by_user_id` (`NOT NULL`, composite FK `(org_id, created_by_membership_id, created_by_user_id)` → `organization_memberships(org_id, id, user_id)`).
  - **Independence:** `temporary_watches` and `monitoring_schedules` use separate tables, separate polling cursors, and separate quota allocations so temporary watches never disrupt baseline monitoring.

---

## 13. Transactional Outbox and Asynchronous Processing

- **`transactional_outbox` (`core_execution`):**
  - `id` (PK), `org_id` (`NOT NULL` FK → `organizations.id`), `brand_id` (nullable for organization-wide events), `aggregate_type` (`TASK`, `CAMPAIGN`, `WATCH`, `CONNECTION`, `DELETION`, `ORGANIZATION`), `aggregate_id`, `event_type`, `schema_version`, `payload_jsonb`, `correlation_id`, `causation_id`, `idempotency_key` (unique), `status` (`PENDING`, `IN_FLIGHT`, `PUBLISHED`, `DEAD_LETTERED`), `delivery_attempts`, `next_retry_at`, `locked_by`, `locked_until`, `dead_letter_reason`, `published_at`, `created_at`.
  - **Organization-Wide vs. Brand-Scoped Events:**
    - `org_id` is always required (`organizations.id`). A nullable composite FK `(org_id, brand_id)` → `brands(org_id, id)` enforces brand ownership whenever `brand_id` is present, while permitting `brand_id IS NULL` for organization-wide events.
    - **Organization-Wide Events (`brand_id IS NULL` required):** `ORG_OFFBOARDING_DELETION`, `ORG_MEDIA_PURGE`, `ORG_CHECKPOINT_PURGE`, and `ORG_BUDGET_ALERT`.
    - **Brand-Scoped Events (`brand_id IS NOT NULL` required):** `TASK_DISPATCHED`, `CAMPAIGN_APPROVED`, `WATCH_EXPIRED`, `BRAND_DELETION`, `CONNECTION_DISCONNECTED`, and `CONNECTION_DATA_PURGE` (because `platform_connections` are brand-owned).
    - Core validates `(aggregate_type, event_type, brand_id)` scope at insertion, and consumers revalidate `(org_id, brand_id)` ownership and scope before acting.
- **Atomicity & Delivery Semantics:**
  - Core Backend commits business state changes and inserts the `transactional_outbox` row within the **same PostgreSQL ACID transaction**.
  - **At-Least-Once Delivery:** Outbox workers provide **at-least-once** delivery, not exactly-once business execution. Consumers and internal endpoints must be idempotent and deduplicate via `idempotency_key`.
  - **Expired `IN_FLIGHT` Lease Recovery:** When a worker crashes mid-delivery, its `IN_FLIGHT` row's lease (`locked_until`) expires. Recovery/polling workers query `status = 'IN_FLIGHT' AND locked_until < NOW()` using `FOR UPDATE SKIP LOCKED`, increment `delivery_attempts`, and either schedule `next_retry_at` with bounded exponential backoff (resetting to `PENDING`) or transition exhausted rows to `DEAD_LETTERED`.
  - No Kafka infrastructure is required at baseline.

---

## 14. Cost Ledger and Usage Accounting

Core Backend is the **sole authoritative owner** of tenant cost accounting and budget enforcement:

- **`cost_ledger_entries` (`core_execution`):** `id`, `org_id`, `brand_id`, `task_id` (composite FK → `tasks`), `provider`, `model_id`, `usage_modality` (`LLM_TOKENS`, `EMBEDDING_TOKENS`, `IMAGE_UNIT`, `VIDEO_SECONDS`), `input_units`, `output_units`, `estimated_cost_usd`, `reconciled_cost_usd` (nullable), `accounting_status` (`ESTIMATED`, `RECONCILED`), `idempotency_key` (unique per `(task_id, idempotency_key)`), `recorded_at`.
- **`tenant_usage_budgets` (`core_execution`):** `id`, `org_id`, `brand_id` (nullable for org-wide cap), `period_start`, `period_end`, `max_budget_usd`, `consumed_estimated_usd`, `enforcement_mode` (`HARD_STOP`, `WARN_ONLY`).
- **Boundary:** AI Runtime reports per-invocation telemetry and cost estimates in `TaskResult`; Core Backend validates idempotency and writes authoritative `cost_ledger_entries`.

---

## 15. AI Runtime Checkpoint Persistence (`ai_runtime` Schema)

The `ai_runtime` schema stores **only** LangGraph workflow execution checkpoints and intermediate state—completely separate from Core-owned `tasks` lifecycle and business tables:

- **`workflow_checkpoints`, `checkpoint_blobs`, `checkpoint_writes` (`ai_runtime`):** Persist serialized graph checkpoints, blobs, and pending writes keyed by `(task_id, org_id, brand_id, thread_id, checkpoint_ns, checkpoint_id)`.
- **Standard LangGraph vs. VYUHRA Tenant-Safe Persistence:**
  1. **Standard LangGraph Behavior:** Standard `langgraph-checkpoint-postgres` natively keys checkpoints by `(thread_id, checkpoint_ns, checkpoint_id)` and does **not** automatically understand or enforce VYUHRA's `task_id`, `org_id`, and `brand_id` columns.
  2. **VYUHRA Custom Tenant-Scoped Adapter:** VYUHRA wraps/extends the checkpointer schema behind a **custom tenant-scoped persistence adapter** in Python. Every checkpoint read, write, list, delete, and resume is authorized against the immutable `task_id`, `org_id`, and `brand_id` from an authenticated, Core-signed Task Envelope. LangGraph's `thread_id` alone is **never** treated as tenant authorization, and cross-organization or cross-brand workflow resume is impossible.
  3. **Controlled Provisioning & Role Isolation:** `ai_runtime` DDL/migrations run under a separate privileged provisioning role (`migrator_role`); the normal `ai_runtime_app` role holds DML-only permissions on `ai_runtime` and **zero privileges** (`SELECT`, `INSERT`, `UPDATE`, `DELETE`, `USAGE`) on any `core_*` schema. PostgreSQL Row-Level Security (RLS) provides defense in depth.

---

## 16. Indexing and Query Strategy

Every index is justified by a concrete query pattern:

- **Primary & Composite Foreign Keys:** B-tree indexes on all PKs and composite `(org_id, brand_id, ...)` FKs to support fast tenant-scoped joins and cascade checks.
- **Intelligence Feed Queries (`brand_relevance_assessments`):** Composite index `(org_id, brand_id, assessed_at DESC, relevance_score DESC)` for brand intelligence feed pagination.
- **Observation Deduplication & Freshness (`shared_public_observations`, `tenant_observations`):** Unique `(platform, external_id, content_type)` on `shared_public_observations`; unique `(org_id, brand_id, platform, external_id, content_type)` and composite `(org_id, brand_id, collected_at DESC)` on `tenant_observations` for tenant-isolated deduplication, freshness checks, and retention cleanup.
- **Outbox & Worker Polling (`transactional_outbox`, `monitoring_schedules`, `temporary_watches`):**
  - Partial B-tree index `WHERE status = 'PENDING'` on `(next_retry_at, created_at)` for claiming newly pending and retry-due outbox rows via `SKIP LOCKED`.
  - Partial B-tree index `WHERE status = 'IN_FLIGHT'` on `(locked_until)` for efficient recovery of expired in-flight worker leases.
  - Partial index `WHERE status = 'ACTIVE'` on `temporary_watches(expires_at)` for expiration sweeps.
- **Time-Series Partitioning (Conditional):** `tenant_observations`, `shared_public_observations`, and `campaign_metrics` are candidates for monthly range partitioning by `collected_at` / `metric_date` only if table growth degrades vacuum/query performance.
- **`pgvector` Indexing (Conditional):** HNSW or IVFFlat indexes on `brand_memory_embeddings`, `shared_trend_embeddings`, and `tenant_trend_embeddings` only when `pgvector` is enabled and corpus size warrants approximate nearest neighbor search.
- **Query Monitoring:** Track slow queries via `pg_stat_statements` and OpenTelemetry DB span timings.

---

## 17. Data Retention, Deletion and Compliance

- **Platform Retention TTLs:** `retention_expires_at` on `shared_public_observations` and `tenant_observations` enforces platform-specific cache-expiration windows via scheduled cleanup jobs.
- **Integration Disconnection & Credential Rotation:** Disconnecting a `platform_connections` record revokes/purges `encrypted_credentials`, halts associated cursors, and flags platform-cached `tenant_observations` for deletion per platform policy. Encryption keys use a managed secret/KMS key-wrapping approach with `key_version` tracking for zero-downtime key rotation.
- **Core-Initiated Checkpoint, Media & Connection Deletion (`deletion_requests`):** Core Backend never grants AI Runtime access to `core_*` schemas. `deletion_requests` (`org_id` `NOT NULL` FK → `organizations.id`, `brand_id` nullable with composite FK `(org_id, brand_id)` → `brands(org_id, id)`, `connection_id` nullable with composite FK `(org_id, brand_id, connection_id)` → `platform_connections(org_id, brand_id, id)`, `deletion_scope` `NOT NULL` (`ORGANIZATION`, `BRAND`, `CONNECTION`), `requested_by_membership_id`/`requested_by_user_id` nullable for TTL-driven cleanup) enforces scope structurally via `CHECK ((deletion_scope = 'ORGANIZATION' AND brand_id IS NULL AND connection_id IS NULL) OR (deletion_scope = 'BRAND' AND brand_id IS NOT NULL AND connection_id IS NULL) OR (deletion_scope = 'CONNECTION' AND brand_id IS NOT NULL AND connection_id IS NOT NULL))`, with Core validating scope and ownership before insertion:
  - **`ORGANIZATION` (`brand_id IS NULL`):** Enqueues `ORG_OFFBOARDING_DELETION`, `ORG_CHECKPOINT_PURGE`, and `ORG_MEDIA_PURGE`.
  - **`BRAND` (`brand_id IS NOT NULL`):** Enqueues `BRAND_DELETION` (coordinating brand data, `ai_runtime` checkpoint purge, and S3 media purge for `(org_id, brand_id)`).
  - **`CONNECTION` (`brand_id IS NOT NULL`, `connection_id IS NOT NULL`):** Enqueues `CONNECTION_DISCONNECTED` / `CONNECTION_DATA_PURGE` (because `platform_connections` are brand-owned).
  - Authorized workers delete S3 objects and invoke AI Runtime's scoped purge endpoint, retrying failed cleanups and surfacing exhausted failures (`DEAD_LETTERED` / `FAILED`) rather than ignoring them silently.
- **Audit Retention:** `audit_logs` and reconciled `cost_ledger_entries` follow organization/compliance retention rules (pseudonymizing user PII on user deletion while preserving financial/audit integrity).
- **Backup & Restore:** Point-in-time recovery (PITR) backups include both Core schemas and `ai_runtime`, with post-restore replay of the immutable `deletion_requests` / tombstone log before reopening traffic so legitimately deleted tenant data is never resurrected.

---

## 18. Security and Tenant Isolation

- **Least-Privilege Roles:** `core_app` (Core Backend only), `ai_runtime_app` (`ai_runtime` DML only, zero `core_*` access), `migrator_role` (controlled Flyway / `ai_runtime` provisioning only).
- **Authorization Derivation:** `org_id` and `brand_id` are **never** trusted from raw user input; Core Backend derives and validates them from the authenticated OIDC JWT + `organization_memberships` + `brand_access_grants`.
- **Defense in Depth:** Composite FKs prevent cross-tenant relational links; mandatory `(org_id, brand_id)` repository predicates enforce query scoping; PostgreSQL RLS provides an additional database-level safety net (note: **RLS alone does not guarantee security**—application authz, credential isolation, and signed URLs are equally mandatory).
- **IDOR & Object Storage:** Direct object keys (`{org_id}/{brand_id}/...`) are never exposed as public URLs; Core Backend authorizes every read before issuing short-lived pre-signed URLs.
- **Automated Isolation Tests:** Integration test suites verify cross-org/cross-brand queries, `ai_runtime` role denial on `core_*` schemas, and checkpoint isolation fail closed.

---

## 19. Migration and Backup Strategy

- **Core Migrations:** Managed exclusively via **Flyway** in the Core Backend repository; backward-compatible expand/contract migrations prevent downtime during rolling deploys.
- **`ai_runtime` Provisioning:** Managed via a dedicated, controlled provisioning script/job separate from `ai_runtime_app` startup permissions.
- **Backup & Recovery:** Automated daily snapshots + WAL archiving (PITR) for PostgreSQL, synchronized with Object Storage versioning/lifecycle policies. Recovery runbooks validate both schema sets and outbox idempotency after restore.

---

## 20. Risks, Trade-offs, and Open Decisions

### Key Risks & Trade-offs
1. **Composite FK Verbosity:** Carrying `(org_id, brand_id)` across child tables increases column/index footprint, traded off for ironclad database-level cross-tenant integrity.
2. **PostgreSQL Outbox Polling Load:** High polling frequency at scale can add DB CPU load; mitigate via partial indexes and adaptive backoff before considering Kafka.
3. **`pgvector` Memory Footprint:** HNSW indexes require sufficient RAM; `pgvector` remains conditional until semantic retrieval volume justifies it.

### Open Decisions (Deferred to Implementation / Follow-up Specs)
1. **Exact PostgreSQL RLS Policy Definitions:** Whether RLS uses session variables (`SET LOCAL app.org_id`) across all Core tables and `ai_runtime` tables, and connection-pool reset guarantees.
2. **Exact `pgvector` Adoption Thresholds & Dimensions:** Final embedding model dimensions and index type (HNSW vs. IVFFlat).
3. **Platform-Specific Retention Windows:** Exact TTLs per platform (YouTube, Reddit, Instagram, X, Ad Libraries) based on approved developer agreements.
4. **Table Partitioning Cutover:** Concrete row-count/size threshold for partitioning `tenant_observations`, `shared_public_observations`, and `campaign_metrics`.
5. **Checkpoint & Media Retention Policy:** TTL for completed/cancelled `ai_runtime` checkpoints and rejected/superseded `creative_versions` in Object Storage.
