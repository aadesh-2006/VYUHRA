# VYUHRA — API Contracts

> **Document Status:** Phase 0 — API Contracts  
> **Sources of Truth:** [PRODUCT_SPEC.md](../product/PRODUCT_SPEC.md) | [SYSTEM_ARCHITECTURE.md](../architecture/SYSTEM_ARCHITECTURE.md) | [TECH_STACK.md](../architecture/TECH_STACK.md) | [DATABASE_DESIGN.md](../architecture/DATABASE_DESIGN.md)  
> **Scope:** REST/JSON API contracts between the React Web Application and Java Spring Boot Core Backend (`/api/v1`), and internal service-to-service contracts between the Core Backend and Python FastAPI AI Runtime (`/internal/v1`), including authentication, authorization, error format, asynchronous task/attempt lifecycle, media uploads/downloads, connector/provider abstractions, idempotency, rate limiting, and representative examples.  
> **Scope Boundaries:** OpenAPI YAML/JSON specs, executable controller/router code, and `EVENT_CATALOG.md` event schemas are intentionally omitted from this document.

---

## 1. Purpose and Scope

This document defines the authoritative API contracts for VYUHRA so frontend, Core Backend, and AI Runtime engineers can implement integrations without inventing resource ownership, authorization rules, request semantics, or error behavior.

- **Covered Boundaries:**
  - **Public Application API (`Frontend → Core Backend`):** External HTTPS REST/JSON APIs under `/api/v1` serving the React SPA.
  - **Internal Dispatch API (`Core Backend → AI Runtime`):** Private service-to-service APIs under `/internal/v1` for dispatching authenticated Task Envelopes and signalling cancellation or checkpoint purges.
  - **Internal Reporting & Context API (`AI Runtime → Core Backend`):** Private service-to-service APIs under `/internal/v1` for fetching scoped read-only context and reporting execution progress, partial/final results, and usage telemetry.
- **Out of Scope:** Direct frontend access to PostgreSQL, Redis, S3 buckets, external social/ad APIs, or the AI Runtime (all strictly prohibited); executable OpenAPI files; database DDL; automated external social/ad publishing services (not in current implementation scope).

---

## 2. API Design Principles

1. **RESTful Resource-Oriented JSON:** Resources represent clear business nouns (`organizations`, `brands`, `campaigns`, `creatives`, `tasks`, `watches`) with explicit action sub-resources where state transitions carry business semantics (`/approve`, `/reject`, `/cancel`, `/disconnect`).
2. **Stateless Request Handling:** Every public and internal HTTP request carries full authentication and trace context; no server-side sticky sessions.
3. **Explicit Ownership & Tenant Isolation:** Core Backend derives identity from OIDC JWTs and enforces `(org_id, brand_id)` authorization on every call. Frontend-supplied tenant or role fields are never trusted as proof of authorization.
4. **Command vs. Query Separation:** Long-running AI, ingestion, and media-generation commands return `202 Accepted` with a trackable `task_id`; queries read persisted state from Core schemas.
5. **Idempotency for Mutating & Async Commands:** Commands that create tasks, approvals, watches, deletions, or report AI attempt events require `Idempotency-Key` headers or payload keys to support safe at-least-once retries.
6. **Backward-Compatible Evolution:** Additive JSON fields are non-breaking; breaking changes require a new API major version (`/api/v2` or `/internal/v2`).

---

## 3. API Surfaces and Trust Boundaries

```mermaid
flowchart LR
    Web["React Web App (Untrusted Client)"]
    Core["Java Core Backend (/api/v1 & /internal/v1)"]
    AI["Python AI Runtime (/internal/v1)"]
    DB["PostgreSQL (core_* & ai_runtime)"]
    S3["S3-Compatible Object Storage"]
    Ext["External Platforms & AI/Media Providers"]

    Web -->|"Surface A: Public HTTPS + OIDC JWT (/api/v1)"| Core
    Core -->|"Surface B: Private mTLS/Signed Token (/internal/v1)"| AI
    AI -->|"Surface C: Private mTLS/Signed Token (/internal/v1)"| Core
    Core -->|"Read/Write core_*"| DB
    AI -->|"DML-only ai_runtime (Tenant-Scoped)"| DB
    Core -->|"Signed Upload/Download URLs"| S3
    AI -->|"Task-Scoped Media Write"| S3
    Core -->|"Connector Adapters"| Ext
    AI -->|"LLM/Image/Video Adapters"| Ext
```

- **Surface A (`Frontend → Core Backend`):** Public application API (`/api/v1`). Authenticated via user OIDC JWT. Exposes business resources, intelligence feeds, creative review, and async task tracking.
- **Surface B (`Core Backend → AI Runtime`):** Private internal API (`/internal/v1`). Authenticated via service-to-service credentials (mTLS / signed internal service JWT). Dispatches immutable, tenant-scoped `TaskEnvelope` payloads and cancellation/purge signals.
- **Surface C (`AI Runtime → Core Backend`):** Private internal API (`/internal/v1`). Authenticated via service-to-service credentials. Allows AI Runtime to read task-authorized context (e.g., Brand Memory snapshots) and report execution progress, results, failures, and usage estimates. AI Runtime **cannot** directly mutate business approvals, task lifecycle, or `CostLedger`.

---

## 4. API Versioning and Common Conventions

- **Base Paths:** `/api/v1` (public application API); `/internal/v1` (Core ↔ AI Runtime private APIs).
- **HTTP Methods:** `GET` (safe/idempotent read), `POST` (create or trigger async command/action), `PUT` (full replacement of singleton configuration resources such as `brand_profiles`), `PATCH` (partial update of mutable fields), `DELETE` (revoke or remove resource/grant).
- **Content Types:** Canonical `application/json; charset=utf-8` for all JSON requests, responses, and error payloads across both public (`/api/v1`) and internal (`/internal/v1`) APIs. Binary media never flows through JSON payloads.
- **Identifiers:** UUIDv4/UUIDv7 strings (`"550e8400-e29b-41d4-a716-446655440000"`).
- **Timestamps:** ISO-8601 UTC strings with `Z` suffix (`"2026-12-05T09:15:32Z"`).
- **Enums:** `UPPER_SNAKE_CASE` strings (e.g., `PENDING`, `RUNNING`, `CANCELLING`, `PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`).
- **Null vs. Omitted:** Optional absent scalar fields may be `null` or omitted consistently per endpoint; empty collections return `[]`, never `null`.
- **No Unnecessary Wrappers:** Single-resource responses return the resource object directly; list responses return `{ "items": [...], "pagination": { ... } }`.
- **Correlation & Tracing:** Every request and response carries `X-Correlation-Id` and W3C `traceparent` headers.

---

## 5. Authentication and Authorization

- **Frontend → Core Backend:**
  - Expects `Authorization: Bearer <OIDC_JWT>`.
  - Core Backend validates JWT signature, issuer, audience, and expiration against the configured OIDC Identity Provider.
  - Core resolves `external_subject_id` (`sub`) → internal `users.id`, checks `organization_memberships` (`status = 'ACTIVE'`) for the requested `org_id`, and checks `brand_access_grants` (when brand-scoped) and role permissions (`system_roles` / `organization_roles`).
  - **Critical Tenant-Isolation Rule:** Core **never** trusts `org_id`, `brand_id`, `user_id`, or role claims supplied in request bodies/headers as proof of authorization. Every path/query tenant ID is verified against Core-owned membership and grant tables.
  - **401 vs. 403 vs. 404:** Missing/invalid/expired JWT → `401 Unauthorized`. Valid user lacking permission within an org they belong to → `403 Forbidden`. Cross-org or unauthorized brand resource IDs → `404 Not Found` (concealing resource existence across tenant boundaries).
- **Core Backend ↔ AI Runtime (Service-to-Service):**
  - Private network isolation + mutual TLS (mTLS) and/or short-lived signed internal service tokens (`X-Service-Auth`).
  - **AI Runtime Scope Rule:** AI Runtime receives its authorized scope exclusively from the signed `TaskEnvelope` (`task_id`, `attempt_id`, `org_id`, `brand_id`, `authorized_scope`, `execution_limits`). It must **never** infer tenant authorization from client parameters or LangGraph `thread_id`.
- **Credential Rotation:** OIDC JWKS keys and internal service signing keys support overlapping key IDs (`kid`) for zero-downtime rotation.

---

## 6. Common Request and Response Conventions

- **Standard Headers:**
  - `Authorization: Bearer <token>` (public) / `X-Service-Auth: <token>` (internal)
  - `X-Correlation-Id: <uuid>` (generated by edge/Core if omitted by client)
  - `traceparent: <w3c-trace>`
  - `Idempotency-Key: <uuid-or-client-key>` (required on `POST` task/command, approval, deletion, and internal callback endpoints)
  - `If-Match: "<version>"` (optimistic concurrency on mutable resources such as `brand_profiles`, `campaigns`, `creative_assets`, validated against the resource's integer `version` / `ETag` header)
- **Pagination:**
  - **Cursor-based (`?cursor=<opaque>&limit=25`, max `100`):** Mandatory for continuously changing datasets (`observations`, `trends`, `intelligence/feed`, `campaigns`, `tasks`, `audit-logs`, `chat/messages`). Uses **stable deterministic keyset ordering** (e.g., `(created_at DESC, id DESC)` or `(assessed_at DESC, id DESC)`) encoded in an opaque cursor so concurrent writes do not skip or duplicate items. Response includes `"pagination": { "next_cursor": "...", "has_more": true }`.
  - **Offset-based (`?page=1&size=25`):** Acceptable for small, bounded configuration lists (`brands`, `memberships`, `monitoring-schedules`, `competitors`).
- **Filtering, Sorting & Search:** Explicit allowlisted query parameters (`?status=APPROVED&sort=-created_at&q=skincare`). Unrecognized sort fields return `400 Bad Request`.
- **Field Naming:** `snake_case` across all JSON request and response payloads for consistency across Java, Python, and PostgreSQL mappings.
- **Payload Limits:** Standard JSON request body limit (configurable policy, e.g., `1 MB`); binary uploads bypass JSON APIs and use pre-signed object storage URLs.

---

## 7. Standard Error Contract

All non-2xx responses from Core Backend and AI Runtime use `Content-Type: application/json; charset=utf-8` with a unified JSON error schema:

```json
{
  "error": {
    "code": "VALIDATION_ERROR",
    "message": "One or more request fields failed validation.",
    "http_status": 422,
    "correlation_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
    "retryable": false,
    "details": [
      { "field": "expires_at", "issue": "must be in the future and within max watch window" }
    ],
    "context": {}
  }
}
```

| HTTP Status | Meaning & Behavior |
| :--- | :--- |
| `400` | Malformed JSON, invalid UUID/timestamp format, or unsupported sort/filter parameter. |
| `401` | Missing, expired, or invalid authentication token. |
| `403` | Authenticated user lacks required role/permission for the operation in their organization/brand. |
| `404` | Resource does not exist or is concealed to prevent cross-tenant existence leakage. |
| `409` | Business state conflict (e.g., approving a superseded version, stale/out-of-order attempt callback, or `Idempotency-Key` reused with a different payload). |
| `412` | `Precondition Failed` — `If-Match` ETag/version does not match the current mutable resource version. |
| `413` | Request body or declared upload size exceeds configured maximum. |
| `422` | Syntactically valid JSON that violates domain rules (e.g., invalid task transition, unsupported media format requested). |
| `429` | User, tenant, or external-provider rate limit / budget cap reached (`Retry-After` header included when applicable). |
| `500` | Unexpected internal error. Stack traces, SQL, secrets, and tenant data are **never** exposed. |
| `502 / 503 / 504` | Upstream external platform, AI provider, or internal AI Runtime unavailable or timed out (`retryable: true`). |

---

## 8. Core Business Resource Contracts

All brand-scoped endpoints live under `/api/v1/orgs/{org_id}/brands/{brand_id}/...` (or `/api/v1/orgs/{org_id}/...` for org-wide resources). Core verifies membership and brand access on every call.

### A. Organizations and Memberships
- `POST /api/v1/orgs` — Create organization (initial onboarding; creator receives initial `ACTIVE` `ORG_ADMIN` membership).
  - Request fields: `name` (required, trimmed, non-blank, max 255 chars), `slug` (optional; if omitted, derived in lowercase kebab-case from `name`; if supplied, trimmed, lowercased, max 128 chars, validated against `^[a-z0-9]+(?:-[a-z0-9]+)*$`).
  - Returns `201 Created` with `{ id, name, slug, status, created_at }` (`status` initialized to `ACTIVE`).
  - Errors: `400` (`INVALID_REQUEST` / `MALFORMED_REQUEST`), `401` (`UNAUTHORIZED`), `403` (`USER_NOT_PROVISIONED` / `USER_DISABLED`), `409` (`ORG_SLUG_CONFLICT` when the normalized slug already exists), `422` (`VALIDATION_ERROR` for invalid `name`, invalid supplied `slug`, or empty derived `slug`).
- `GET /api/v1/orgs/{org_id}` — Fetch organization metadata and status (`ACTIVE`, `SUSPENDED`, `OFFBOARDING`).
  - Requires a valid authenticated JWT, an `ACTIVE` provisioned user, and an `ACTIVE` membership in `{org_id}`.
  - Returns `200 OK` with `{ id, name, slug, status, created_at }`, including when `status` is `SUSPENDED` or `OFFBOARDING`.
  - Returns `404 NOT_FOUND` for nonexistent organizations as well as callers with no membership or `INVITED`/`REVOKED` memberships (preventing cross-tenant existence leakage); returns `400 INVALID_REQUEST` for malformed `{org_id}` UUIDs.
- `GET /api/v1/orgs/{org_id}/memberships` — List memberships (`system_role_id` / `org_role_id`, `status`).
  - Only `ACTIVE` `ORG_ADMIN` members can list memberships (`404 NOT_FOUND` for non-members; `403 FORBIDDEN` for non-admin active members).
  - Bounded offset pagination: `?page=1&size=50` (default `page=1`, `size=50`, max `size=100`), deterministic ordering `(created_at ASC, id ASC)`.
  - Returns `{ items: [{ id, org_id, user_id, email, display_name, status, system_role_id, system_role_name, org_role_id, org_role_name, created_at, updated_at }], page, size, total_elements, total_pages }`. Never exposes `email_hash`, `external_issuer`, or `external_subject_id`.
- `POST /api/v1/orgs/{org_id}/invitations` — Invite an existing provisioned `ACTIVE` user with `system_role_id` XOR `org_role_id` (validated against `organization_roles` for `org_id`).
  - Only `ACTIVE` `ORG_ADMIN` members can invite. Rejects unprovisioned (`422 INVITEE_NOT_PROVISIONED`), disabled (`422 INVITEE_DISABLED`), or ambiguous multi-account (`409 INVITEE_EMAIL_AMBIGUOUS`) invitees, existing `ACTIVE` memberships (`409 MEMBERSHIP_ALREADY_ACTIVE`), and duplicate unexpired `PENDING` invitations (`409 INVITATION_ALREADY_PENDING`).
  - Creates a `PENDING` invitation (7-day expiry) and an `INVITED` membership (reusing any existing `REVOKED` or expired `INVITED` membership row). Records `INVITATION_CREATED` audit event without raw email or `email_hash`.
  - **Note:** Email/notification delivery is not yet implemented; invitations are created in persisted state only.
- `GET /api/v1/me/invitations` — List the authenticated `ACTIVE` caller's unexpired `PENDING` invitations across organizations, matched via keyed HMAC-SHA-256 of the caller's provisioned database email (never trusting a request user ID or unverified JWT email claim). Never exposes `email_hash`.
- `POST /api/v1/orgs/{org_id}/invitations/{invitation_id}/accept` — Accept a `PENDING`, unexpired invitation for the authenticated `ACTIVE` user whose provisioned database email matches `email_hash`.
  - Acquires an organization-level pessimistic write lock (`FOR UPDATE`), transitions membership `INVITED` → `ACTIVE` and invitation `PENDING` → `ACCEPTED`, and records `INVITATION_ACCEPTED` audit event. Returns `404 NOT_FOUND` if missing or addressed to another user; `409` (`INVITATION_NOT_PENDING`, `INVITATION_EXPIRED`, `MEMBERSHIP_STATE_CONFLICT`) on invalid state transitions.
- `PATCH /api/v1/orgs/{org_id}/memberships/{membership_id}` — Partial update of role (`system_role_id` XOR `org_role_id`) or revocation (`status: "REVOKED"`).
  - Only `ACTIVE` `ORG_ADMIN` members can mutate memberships; acquires organization-level `FOR UPDATE` lock and prevents revoking or demoting the last `ACTIVE` `ORG_ADMIN` (`409 LAST_ORG_ADMIN_PROTECTED`).
  - Rejects arbitrary status transitions (`422 VALIDATION_ERROR`) and modifications to already-`REVOKED` memberships (`409 MEMBERSHIP_REVOKED`, must be re-invited). Revoking an `INVITED` membership also transitions its `PENDING` invitation to `REVOKED`. Records `MEMBERSHIP_ROLE_UPDATED` or `MEMBERSHIP_REVOKED` audit event.

### B. Brands and Brand Configuration
- `POST /api/v1/orgs/{org_id}/brands` — Create brand (`DRAFT` → `ACTIVE`) within an existing authorized organization.
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}` — Get brand profile, products, audiences, and guidelines (returns `ETag`).
- `PUT /api/v1/orgs/{org_id}/brands/{brand_id}/profile` — Full replacement of the singleton `brand_profiles` resource (`If-Match` required). When `pgvector` is enabled, Core enqueues an async `BRAND_MEMORY_EMBED` task and returns `embedding_task_id` in the response so the client can track indexing status.
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/products` & `PATCH .../products/{product_id}` — Create or partially update individual products.
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/audiences` & `PATCH .../audiences/{audience_id}` — Create or partially update target audiences.
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/guidelines` & `PATCH .../guidelines/{guideline_id}` — Create or partially update brand guidelines (`HARD_BLOCK` / `ADVISORY`).
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/access-grants` — List brand-level access grants.
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/access-grants` — Grant brand access (`membership_id`, `brand_system_role_id` XOR `brand_org_role_id`).
- `DELETE /api/v1/orgs/{org_id}/brands/{brand_id}/access-grants/{grant_id}` — Revoke a specific brand access grant.

### C. Brand Memory
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/memory` — Cursor-paginated retrieval of `brand_memory_entries` (`memory_type`: `FACTUAL_BRAND_INFO`, `USER_PREFERENCE`, `VALIDATED_LEARNING`, `AI_INFERENCE`; `epistemic_status`; `approval_status`), with optional semantic query `?q=...`.
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/memory/{entry_id}/review` — Approve, reject, or correct a proposed memory/learning entry (`Idempotency-Key` supported). If approved and `pgvector` is enabled, Core enqueues a `BRAND_MEMORY_EMBED` task and returns `embedding_task_id`.

### D. Platform Connections (OAuth Authorization Flow)
1. **Initiation:** `POST /api/v1/orgs/{org_id}/brands/{brand_id}/connections/initiate` — Authenticated user requests connection (`platform`: `YOUTUBE`, `REDDIT`, `INSTAGRAM`, `X`, `META_ADS`, `GOOGLE_ADS`; `requested_scopes`).
2. **State & PKCE:** Core generates a cryptographically random, single-use `state` token (bound to `(org_id, brand_id, membership_id, platform, expires_at)`) and PKCE `code_verifier`/`code_challenge` where supported by the provider, returning `{ "authorization_url": "...", "expires_at": "..." }` (no internal secrets or `code_verifier` exposed).
3. **Provider Callback (Backend):** Provider redirects browser to Core's registered callback `GET /api/v1/connections/oauth/callback?code=...&state=...`.
4. **Validation & Exchange:** Core validates `state` (unexpired, single-use replay protection, matching authenticated user/tenant), exchanges `code` (+ `code_verifier`) directly with the provider via the backend connector adapter, encrypts tokens with AEAD/KMS (`key_version`), and persists `platform_connections`.
5. **Safe Frontend Redirect:** Core redirects the user's browser back to the React SPA with a safe outcome query (`?connection_id=...&status=ACTIVE` or `?error_code=...`)—never exposing provider tokens or authorization codes. Provider-specific OAuth differences remain behind connector adapters.
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/connections` — List connections, granted scopes, `status` (`ACTIVE`, `NEEDS_REAUTH`, `RATE_LIMITED`, `DISCONNECTED`), and `last_successful_poll_at`.
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/connections/{connection_id}/disconnect` — Revoke/purge credentials and enqueue `CONNECTION_DISCONNECTED` / `CONNECTION_DATA_PURGE` (`Idempotency-Key` required).

### E. Intelligence and Observations
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/intelligence/feed` — Cursor-paginated `brand_relevance_assessments` linking `shared_trends` or `tenant_trends`, with `relevance_score`, `epistemic_type` (`AI_PREDICTION`), `explanation_text`, `supporting_evidence`, `assumptions`, `confidence_level`, `limitations_text`, and observation freshness timestamps.
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/trends/{trend_id}` — Detailed trend view with `snapshots` (`ACTUAL` vs. `ESTIMATED`) and cross-platform `observation` provenance (`is_untrusted: true`).
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/competitors` & `.../influencers` & `.../ad-creatives` — Query competitor observations, ranked influencer shortlists (with fit rationale and data limitations), and accessible ad creative observations.

### F. Monitoring (Scheduled & Temporary Watches)
- `GET / POST / PATCH /api/v1/orgs/{org_id}/brands/{brand_id}/monitoring-schedules` — Configure baseline recurring monitoring (`TREND_BASELINE`, `COMPETITOR_BASELINE`, `ANALYTICS_SYNC`) and view run history.
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/watches` — Create an isolated, time-boxed `TemporaryWatch` (`expires_at`, query, platforms; `Idempotency-Key` required). Never interrupts or modifies `monitoring_schedules`.
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/watches/{watch_id}` & `POST .../cancel` — Inspect watch status (`ACTIVE`, `EXPIRED`, `CANCELLED`), collected observations, and final summary task, or cancel early.

### G. Marketing Strategy
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/strategies/generate` — Async command (`202 Accepted`, `Idempotency-Key` required) dispatching the Marketing Strategist Agent for organic, paid, or integrated strategy generation.
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/strategies/{strategy_id}` — Retrieve strategy with `positioning_angle`, `messaging_pillars`, `channel_plan` (organic & paid), `evidence_refs`, `assumptions`, `confidence_level`, `estimated_impact` (`AI_PREDICTION`), `limitations_text`, and `approval_status`.
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/strategies/{strategy_id}/approve` & `.../reject` — Human approval/rejection of a proposed strategy (`Idempotency-Key` required).

### H. Campaigns
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/campaigns` — Create campaign (`ORGANIC`, `PAID`, `INTEGRATED`) with objectives and target audiences.
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/campaigns` — Cursor-paginated list of brand campaigns.
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/campaigns/{campaign_id}` — Retrieve campaign details, objectives, audiences, and linked strategy (`ETag` returned).
- `PATCH /api/v1/orgs/{org_id}/brands/{brand_id}/campaigns/{campaign_id}` — Partial update of mutable campaign fields (`If-Match` required).

### I. Creative Production
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/creatives/generate` — Async command (`202 Accepted`, `Idempotency-Key` required) dispatching the Creative Production Agent for **text-based creatives** (`TEXT_HOOK`, `CAPTION`, `SCRIPT`, `STORYBOARD`, `AD_COPY`) and/or **actual media assets** (`IMAGE`, `VIDEO`). Responses explicitly distinguish generated media assets from textual storyboards/instructions and surface provider capability limitations.
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/creatives/{asset_id}` — Retrieve asset metadata, `creative_versions` (provider, model, `prompt_hash`, `brand_memory_version`, `provider_limitations_noted`), and short-lived pre-signed download URLs for media (`ETag` returned).
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/creatives/{asset_id}/regenerate` — Request a new version with human refinement instructions (`202 Accepted`, `Idempotency-Key` required).

### J. Approvals and Publishing Separation
- **Four Distinct Lifecycle Stages:** `Generation` → `Human Review` → `Approval / Rejection` → `External Publication`.
- **Approval Does Not Equal Publication:** Approving a strategy, creative version, or learning records an explicit human decision; it never triggers silent external publication. Per `PRODUCT_SPEC.md`, automated external social/ad publishing endpoints are **outside the current implementation scope**—approved assets are downloaded/exported via pre-signed URLs for manual publishing (or held ready for future authorized publishing integrations, which will strictly require an `APPROVED` record).
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/approvals/pending` — List strategies, creative versions, and proposed learnings awaiting human review.
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/creatives/{asset_id}/versions/{version_id}/approve` & `.../reject` — Record human approval/rejection (`If-Match` + `Idempotency-Key` required) with feedback stored in Brand Memory.

### K. Campaign Performance and Learning
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/campaigns/{campaign_id}/performance` — Time-series and objective comparisons (`ACTUAL` vs. `ESTIMATED` metrics).
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/campaigns/{campaign_id}/analyze` — Async command (`202 Accepted`, `Idempotency-Key` required) invoking the Campaign Performance & Learning Agent.
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/learnings` — Retrieve extracted patterns (with `epistemic_note` distinguishing correlation from causation).
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/learnings/{learning_id}/validate` & `.../reject` — Validate or reject a proposed learning for promotion to Brand Memory (`Idempotency-Key` required).

### L. Tasks and Conversational Control
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/chat/messages` — Submit natural-language instruction to the Conversational Control Agent; returns synchronous grounded answer or `202 Accepted` with delegated `task_id` references.
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/tasks` — Submit explicit async intelligence/analysis task (`Idempotency-Key` required).
- `GET /api/v1/orgs/{org_id}/brands/{brand_id}/tasks/{task_id}` & `GET .../tasks` — Retrieve task status, active attempt metadata, progress, partial/final results, failure details, and history.
- `POST /api/v1/orgs/{org_id}/brands/{brand_id}/tasks/{task_id}/cancel` — Request task cancellation (`PENDING`/`RUNNING` → `CANCELLING` → `CANCELLED`).

### M. Cost and Usage
- `GET /api/v1/orgs/{org_id}/usage` & `GET /api/v1/orgs/{org_id}/brands/{brand_id}/usage` — Expose authoritative `CostLedger` summaries (`ESTIMATED` vs. `RECONCILED` USD) and `tenant_usage_budgets` status (`HARD_STOP` / `WARN_ONLY`) to authorized roles.

### N. Audit and Deletion
- `GET /api/v1/orgs/{org_id}/audit-logs` — Cursor-paginated immutable audit trail for authorized org admins.
- `POST /api/v1/orgs/{org_id}/deletions` — Initiate `ORGANIZATION`, `BRAND`, or `CONNECTION` deletion (`deletion_requests`, `Idempotency-Key` required).
- `GET /api/v1/orgs/{org_id}/deletions/{deletion_id}` — Track deletion status (`PENDING`, `IN_PROGRESS`, `COMPLETED`, `FAILED`) and failure visibility.

---

## 9. Asynchronous Task Contract

### Authoritative Lifecycle States

VYUHRA enforces the exact seven states from `DATABASE_DESIGN.md` (no additional states):

- `PENDING`: Task accepted and committed in Core DB + outbox, awaiting AI Runtime pickup.
- `RUNNING`: AI Runtime has acknowledged the active `attempt_id` and is executing.
- `CANCELLING`: User/system requested cancellation while `PENDING` or `RUNNING`; Core has signalled AI Runtime to abort.
- `PARTIAL`: Workflow completed with usable partial outputs (e.g., text drafts succeeded, video generation timed out) plus explicit failure/limitation metadata.
- `COMPLETED`: All requested outputs succeeded and were persisted by Core.
- `FAILED`: Execution failed without usable outputs (or exceeded retry/budget limits).
- `CANCELLED`: Cancellation completed cleanly.

**Valid Transitions:** `PENDING → RUNNING | CANCELLING | CANCELLED | FAILED`; `RUNNING → CANCELLING | PARTIAL | COMPLETED | FAILED`; `CANCELLING → CANCELLED | PARTIAL | COMPLETED | FAILED`. Terminal states (`PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`) are immutable.

### Cancellation vs. Completion Races, Polling & Partial Results

- **Cancellation vs. Completion Race:** If AI Runtime completes an attempt (`COMPLETED`/`PARTIAL`) before processing `/cancel` while the task is `CANCELLING`, Core deterministically resolves the race: if valid outputs were delivered and verified before cancellation finalized, Core may transition `CANCELLING → COMPLETED | PARTIAL` (preserving completed work) or `CANCELLING → CANCELLED` if aborted cleanly; any subsequent callbacks for a terminal task are rejected with `409 Conflict`.
- **Sync vs. Async & Polling:** Fast reads and approvals are synchronous; multi-step AI, ingestion, and media tasks return `202 Accepted`. The React SPA uses **TanStack Query** polling on `GET .../tasks/{task_id}` (e.g., 2–3s backoff interval while `PENDING`/`RUNNING`/`CANCELLING`, stopping on terminal states). **SSE and WebSockets are intentionally deferred** to avoid stateful connection complexity at launch.
- **Duplicate Submissions & Partial Results:** Duplicate `POST` requests with the same `Idempotency-Key` and identical payload return the existing `task_id` (`200`/`202`). `PARTIAL` tasks return all completed artifact references alongside a `partial_failures` array explaining what failed and why.

---

## 10. Core Backend ↔ AI Runtime Contracts

### Execution-Attempt Identity, Deduplication & Out-of-Order Callback Handling

Because Core uses `task_attempts` and at-least-once outbox delivery:
- Core is exclusively authoritative for creating and authorizing `task_attempts` (`attempt_id`, `attempt_number`, `status = STARTED`).
- **Duplicate Dispatches:** AI Runtime deduplicates `(task_id, attempt_id)` on `POST /internal/v1/tasks/execute`.
- **Callback Deduplication vs. State-Transition Ordering:** Every callback to `POST /internal/v1/tasks/{task_id}/events` includes `attempt_id`, `attempt_number`, `event_id` (unique callback ID), `sequence_number` (monotonically increasing per attempt), and `Idempotency-Key`. Core separates deduplication from ordering using **idempotent event persistence + ordered state transitions**:
  1. **Deduplication:** Core deduplicates exact replays by `(task_id, attempt_id, event_id)` (and `Idempotency-Key`), returning `200 OK` without duplicating artifacts or `CostLedger` charges.
  2. **Stale/Superseded Attempts:** Callbacks referencing a stale or superseded `attempt_id` are rejected with `409 Conflict` and never mutate task state or `CostLedger`.
  3. **Out-of-Order Artifact & Usage Preservation:** Valid callbacks from the active attempt are idempotently persisted to the attempt's event log regardless of arrival order, ensuring valid artifacts and usage telemetry are **never** silently discarded if an earlier `PROGRESS` event arrives after a later event.
  4. **Ordered State Transitions & Sequence Gaps:** `tasks.status` and `task_attempts.status` advance **only** when `sequence_number` increases monotonically (`sequence_number > last_applied_sequence`) and the transition is valid in the 7-state machine. If a terminal event (`COMPLETED`/`PARTIAL`/`FAILED`) arrives with a missing prior sequence number (gap), Core persists the terminal outputs/usage, logs the sequence gap for observability, and applies the terminal transition if all required terminal outputs are present.
  5. **Conflicting Sequence Numbers:** If a callback claims an already-seen `sequence_number` with a **different** `event_id` or payload hash for the same `(task_id, attempt_id)`, Core rejects it with `409 Conflict` and raises a protocol integrity alert.

### Task-Level vs. Attempt-Level Authorization & Canonical Task Envelope (`POST /internal/v1/tasks/execute`)

- **Immutable Across Retries (Task-Level):** `schema_version`, `task_id`, `org_id`, `brand_id`, `task_type`, `logical_agent`, `authorized_scope.allowed_tools`, `authorized_scope.resource_refs`, `input_payload` / `input_references`, **`task_budget_limit_usd`** (the original authorized maximum budget for the entire task), and overall **`deadline_at`**. A retry **must never** increase permissions, expand resource scope, or reset/increase `task_budget_limit_usd`.
- **Attempt-Specific (May Change on Retry):** `attempt_id`, `attempt_number`, `idempotency_key` (new dispatch attempt key), `correlation_id` / `traceparent` (retry dispatch trace), `authorized_scope.media_upload_grant` (refreshed pre-signed grant for the same immutable `{org_id}/{brand_id}/{task_id}/` prefix if expired), **`remaining_budget_limit_usd`** (recalculated by Core for each attempt by subtracting usage already recorded in `CostLedger` across prior attempts from `task_budget_limit_usd`), and `execution_limits.timeout_seconds` (clamped to the task-wide `deadline_at`). AI Runtime must **not** independently determine or alter the authoritative remaining balance.

| Field | Requirement | Description |
| :--- | :--- | :--- |
| `schema_version` | **Mandatory** | Contract version (e.g., `"1.0"`). |
| `task_id` | **Mandatory** | Authoritative Core `tasks.id` (UUID). |
| `attempt_id`, `attempt_number` | **Mandatory** | Authoritative `task_attempts.id` and 1-based attempt counter. |
| `org_id` | **Mandatory** | Immutable organization UUID. |
| `brand_id` | **Conditional** | Immutable brand UUID (mandatory for all brand-scoped tasks; `null` only if org-level). |
| `task_type`, `logical_agent` | **Mandatory** | Authoritative task type and target logical agent role. |
| `authorized_scope` | **Mandatory** | `allowed_tools`, `resource_refs`, and conditional `media_upload_grant` (presigned prefix-scoped grant when media generation is authorized). |
| `input_payload` / `input_references` | **Mandatory** | Task parameters and Core-verified resource references. |
| `execution_limits` | **Mandatory** | `max_steps`, `timeout_seconds` (attempt-scoped, clamped to `deadline_at`), `deadline_at` (task-wide UTC), `task_budget_limit_usd` (immutable task-wide max), and `remaining_budget_limit_usd` (Core-calculated remaining balance for this attempt). |
| `correlation_id`, `traceparent` | **Mandatory** | End-to-end distributed trace identifiers. |
| `idempotency_key` | **Mandatory** | Dispatch attempt idempotency key. |

- **Cancellation Before vs. After Dispatch:**
  - **Before Dispatch (`PENDING` with no `attempt_id`):** Core atomically transitions `tasks.status` `PENDING → CANCELLED` in PostgreSQL, marks any pending `transactional_outbox` dispatch row cancelled/superseded, and **does not** call `POST /internal/v1/tasks/{task_id}/cancel` (no nonexistent `attempt_id` is required).
  - **After Dispatch (`PENDING` already dispatched or `RUNNING` with active `attempt_id`):** Core transitions `tasks.status → CANCELLING` and calls `POST /internal/v1/tasks/{task_id}/cancel` (carrying `attempt_id`, `org_id`, `brand_id`) so AI Runtime aborts in-flight model calls.
- **Deletion-Scope Cleanup (`ORGANIZATION`, `BRAND`, `CONNECTION`):**
  - **`ORGANIZATION` Deletion (`brand_id IS NULL`):** Core invokes `POST /internal/v1/checkpoints/purge` (`deletion_scope: "ORGANIZATION"`, `org_id`, `brand_id: null`) to purge all `ai_runtime` checkpoints for `org_id`, alongside S3 media deletion.
  - **`BRAND` Deletion (`brand_id NOT NULL`):** Core invokes `POST /internal/v1/checkpoints/purge` (`deletion_scope: "BRAND"`, `org_id`, `brand_id`, optional `task_ids`) to purge `ai_runtime` checkpoints for `(org_id, brand_id)`, alongside S3 media deletion.
  - **`CONNECTION` Deletion (`brand_id NOT NULL`, `connection_id NOT NULL`):** Because workflow checkpoints may retain processed or derived information obtained through a platform connection, Core performs both data and checkpoint cleanup:
    1. Core Ingestion/Cleanup Workers purge `platform_connections.encrypted_credentials`, halt `ingestion_cursors`, transition `platform_connections.status = 'DISCONNECTED'`, and delete platform-cached `tenant_observations` for `(org_id, brand_id, connection_id)` (`CONNECTION_DISCONNECTED` / `CONNECTION_DATA_PURGE`).
    2. **Identifying Affected Tasks:** Because `DATABASE_DESIGN.md` does not currently define a dedicated `tasks.connection_id` FK column, Core provisionally identifies active and historical `tasks` associated with `connection_id` from persisted task input/context references (`transactional_outbox.payload_jsonb` / dispatched `TaskEnvelope` `resource_refs` / `input_references`). However, an unbounded JSONB scan is **not** an acceptable permanent production solution: a **durable indexed task-to-connection association** (`task_resource_links` or nullable `source_connection_id` on `tasks` in `DATABASE_DESIGN.md`, tracked in Section 18) or an explicitly validated equivalent is a **launch prerequisite** for reliable connection-scoped deletion. **Core must not mark `CONNECTION` deletion `COMPLETED` until it has reliably identified every affected active and historical task.**
    3. Active affected tasks are cancelled (directly `PENDING → CANCELLED` if not yet dispatched, or `→ CANCELLING` via `/cancel` if an `attempt_id` exists), and further context reads or workflow resumptions for the deleted connection are blocked.
    4. Core invokes `POST /internal/v1/checkpoints/purge` with `deletion_scope: "CONNECTION"`, `org_id`, `brand_id`, `connection_id`, and the explicit `task_ids` list so AI Runtime purges `ai_runtime` checkpoints for all affected tasks.

### Checkpoint Purge Contract (`POST /internal/v1/checkpoints/purge`)

- **Request Fields:**
  - `deletion_id` (UUID, **Mandatory** — idempotency key bound to the canonical request payload hash covering `deletion_scope`, `org_id`, `brand_id`, `connection_id`, and the exact `task_ids` set).
  - `deletion_scope` (**Mandatory** enum: `ORGANIZATION`, `BRAND`, `CONNECTION`).
  - `org_id` (UUID, **Mandatory**).
  - `brand_id` (UUID, **Conditional** — must be `null` for `ORGANIZATION`; **mandatory non-null** for `BRAND` and `CONNECTION`).
  - `connection_id` (UUID, **Conditional** — **mandatory non-null** only for `CONNECTION`; must be `null`/omitted for `ORGANIZATION` and `BRAND`).
  - `task_ids` (Array of UUIDs, **Conditional** — optional for `ORGANIZATION`/`BRAND`; **mandatory** for `CONNECTION`. Omitting `task_ids` on `CONNECTION` returns `422 Unprocessable Entity`. An empty array `[]` on `CONNECTION` is a safe no-op returning `deleted_count: 0`—an empty or omitted list **never** triggers an unbounded `CONNECTION` purge).
  - `deletion_manifest` (Signed object, **Conditional** — **mandatory** for `CONNECTION` scope). Contains `algorithm`, `key_id`, `claims` (`iss`, `aud`, `deletion_id`, `deletion_scope`, `org_id`, `brand_id`, `connection_id`, `task_ids`, `iat`, `exp`), and `signature`.
- **Cryptographic Verification & Canonicalization of `deletion_manifest`:**
  1. **Signed Claims:** `iss` (Core service identity), `aud` (intended AI Runtime service), `deletion_id`, `deletion_scope`, `org_id`, `brand_id`, `connection_id`, `task_ids`, `iat` (issued-at UTC), and `exp` (expiration UTC).
  2. **Canonicalization, Strict Parsing & Trusted Key/Algorithm Pinning:** `task_ids` are canonicalized as lowercase UUID strings sorted lexicographically with **duplicate rejection** (any duplicate `task_id` in the request or manifest fails validation with `422 Unprocessable Entity`). AI Runtime must apply **strict JSON parsing** to `claims`—rejecting duplicate JSON object keys and malformed or ambiguous representations before signature verification. Core signs a deterministic canonical JSON representation (sorted keys, UTF-8, no insignificant whitespace) of `claims`. The trusted key registry binds each allowlisted `key_id` to **exactly one permitted signing algorithm and public key** (plus key validity window). AI Runtime must derive the expected algorithm from the trusted registry rather than trusting the manifest's `algorithm` field, and reject any manifest whose declared `algorithm` differs from the registered algorithm for that `key_id`, or whose `key_id` is unknown, revoked, or outside its validity period.
  3. **Claim-to-Request Binding:** AI Runtime compares **every** signed claim (`iss`, `aud`, `deletion_id`, `deletion_scope`, `org_id`, `brand_id`, `connection_id`, and canonicalized `task_ids`) against the expected service identities and actual request fields. A valid signature alone is insufficient if any claim differs; mismatches fail closed without deleting any checkpoints.
  4. **Expiry & Refresh on Retry:** AI Runtime rejects expired (`now >= exp`) or not-yet-valid (`now < iat`) manifests. If a manifest expires during a retry, Core may issue a refreshed manifest (new `iat`, `exp`, `signature`) for the **same immutable deletion scope and `task_ids` set**, but must **never** expand or alter the original purge request.
- **Idempotency & Payload-Hash Binding (`deletion_id`):**
  - The canonical payload hash for `deletion_id` is computed over the immutable deletion parameters (`deletion_scope`, `org_id`, `brand_id`, `connection_id`, and canonicalized `task_ids`), excluding transient manifest timestamps (`iat`/`exp`) and `signature` so refreshed manifests on retry remain valid.
  - Replaying the same `deletion_id` with the **same** canonical payload hash returns the stored or current operation result (`200 OK`).
  - Reusing the same `deletion_id` with a **different** payload hash or `task_ids` set returns **`409 Conflict`**—never reusing a previous result for a different purge request.
- **Fail-Closed Validation & Missing-Checkpoint Semantics:**
  - At task execution start, AI Runtime persists the immutable `(org_id, brand_id)` and `authorized_scope.resource_refs` (including `connection_ids` where applicable) from the signed `TaskEnvelope` into `ai_runtime` checkpoint metadata.
  - Before deleting **any** checkpoint in the requested set, AI Runtime validates `X-Service-Auth`, scope-field invariants, the Core-signed `deletion_manifest` (for `CONNECTION`), and evaluates every `task_id` in `task_ids` under four explicit rules:
    1. **No checkpoint + valid Core-signed `deletion_manifest` binding:** (e.g., `PENDING` task cancelled before dispatch, task that never required AI Runtime execution, or historical checkpoint already deleted) — treat the task as verified and already absent; increment `already_absent_count` and do **not** reject it.
    2. **Existing checkpoint + matching trusted association** (checkpoint metadata `(org_id, brand_id, connection_id)` and `deletion_manifest` both match): eligible for deletion; increment `deleted_count` upon removal.
    3. **Existing checkpoint + missing, unverifiable, or mismatched association:** Reject the task (`rejected_task_ids`, increment `rejected_count`) and do **not** delete its checkpoint.
    4. **No checkpoint + missing or unverifiable Core-signed `deletion_manifest`:** Reject the task (`rejected_task_ids`, increment `rejected_count`). **Absence of a checkpoint alone must never establish ownership.**
  - **Fail-Closed Behavior:** If any task is rejected (`rejected_count > 0`), AI Runtime fails validation (`422 Unprocessable Entity` / `status: "VALIDATION_FAILED"` with `rejected_task_ids`) **without partially deleting any checkpoints in the requested set**. `rejected_count > 0` can **never** result in `status: "COMPLETED"`, and Core cannot mark `deletion_requests` `COMPLETED` while any required task remains unverified, rejected, or unpurged.
- **Partial Failures After Validation:**
  - If validation passes and deletion begins, any transient failure on a subset of tasks returns `status: "PARTIAL_FAILURE"` (`retryable_failure_count > 0`) with `failed_task_ids`. On retry with the same `deletion_id` and payload hash, already-deleted checkpoints are counted as `already_absent_count` (never recreated), remaining `failed_task_ids` are retried, and **Core does not mark `deletion_requests` `COMPLETED` until all required purges succeed**.
- **Response Fields:** `deletion_id`, `deletion_scope`, `status` (`COMPLETED` | `VALIDATION_FAILED` | `PARTIAL_FAILURE`), `deleted_count`, `already_absent_count`, `rejected_count`, `rejected_task_ids`, `retryable_failure_count`, `failed_task_ids`.

### AI Runtime → Core (`GET /internal/v1/context/...` & `POST /internal/v1/tasks/{task_id}/events`)

- **Context Retrieval Authorization (`GET /internal/v1/context/brands/{brand_id}/memory`):** Caller must supply `X-Service-Auth`, `task_id`, and `attempt_id`. Core validates: (1) task exists, (2) `(org_id, brand_id)` matches task ownership, (3) `attempt_id` is active and non-cancelled, (4) `allowed_tools` permits the context read, and (5) requested resource belongs to `(org_id, brand_id)`. Caller-supplied `org_id`, `brand_id`, or LangGraph `thread_id` **never** grant authorization.
- **Usage Telemetry & Cost Boundary:** AI Runtime reports raw usage (`LLM_TOKENS`, `EMBEDDING_TOKENS`, `IMAGE_UNIT`, `VIDEO_SECONDS`) and `estimated_cost_usd` (`accounting_status: ESTIMATED`). Core validates `(task_id, attempt_id, event_id)`, deduplicates, writes `cost_ledger_entries`, and enforces `task_budget_limit_usd` / recalculates `remaining_budget_limit_usd` for any subsequent retry attempt. Estimates remain `ESTIMATED` until reconciled against trusted provider billing data (`RECONCILED`). AI Runtime cannot alter `CostLedger` or budgets.

---

## 11. File and Media Asset Contracts

1. **Upload Initiation (`POST /api/v1/orgs/{org_id}/brands/{brand_id}/assets/upload-init`):** User declares `file_name`, `mime_type`, `byte_size`, and `asset_purpose`. Core validates tenant access, allowed MIME types (e.g., PNG/JPEG/WEBP/MP4), and max size limits, returning a short-lived pre-signed upload URL.
2. **Upload Completion (`POST .../assets/upload-complete`):** Client confirms upload; Core verifies object existence, actual byte size, content type, and async malware/content scan status before marking the asset `ACTIVE`.
3. **AI-Generated Media Writes & Ownership Verification:**
   - AI Runtime receives a narrow, task-scoped pre-signed upload grant inside `TaskEnvelope.authorized_scope.media_upload_grant` (scoped to `{org_id}/{brand_id}/{task_id}/`)—never unrestricted bucket credentials.
   - **An AI callback or object key alone never establishes ownership or authorization.** Before accepting an AI-generated asset reference (`object_storage_key`) from a callback, Core must verify: (a) the key matches the task's granted `{org_id}/{brand_id}/{task_id}/` prefix, (b) the object exists in S3-compatible storage, and (c) actual `byte_size`, `mime_type`, and applicable content/malware validation checks pass.
   - **Expired Grants, Incomplete Uploads & Validation Failures:** If an upload grant expires before upload, AI Runtime fails the media step (`PARTIAL`/`FAILED`), and Core issues a fresh grant on a retry attempt if eligible. If an object is missing, incomplete, or fails validation, Core rejects the asset reference (recording the modality failure on the task without creating an `ACTIVE` `creative_versions` record) and schedules cleanup of any invalid/orphaned S3 object.
4. **Authorized Downloads:** `object_storage_key` is organizational naming only, **never** authorization. Core checks `(org_id, brand_id)` RBAC before issuing short-lived pre-signed `GET` URLs (e.g., 5–15 minute TTL).

---

## 12. Connector and External Provider Contracts

- **External Platform Connectors (Core Ingestion Workers):**
  - Standardized internal adapter interface supporting `authorize()`, `poll_incremental(cursor)`, `normalize()`, `check_health()`, and `revoke_and_purge()`.
  - Tracks `rate_limit_remaining`, `retry_after`, `last_successful_poll_at`, and `observation_type` (`ACTUAL` vs. `ESTIMATED`).
  - Explicitly surfaces platform-specific permissions and limitations; revoked OAuth tokens transition `platform_connections.status` to `NEEDS_REAUTH` without silent retries.
- **AI & Media Provider Abstractions (AI Runtime):**
  - Distinct capability interfaces: `TextGenerator`, `Embedder`, `ImageGenerator`, `VideoGenerator`.
  - A **Capability Registry** exposes supported aspect ratios, max video durations, resolutions, and content-policy constraints per provider. Unsupported requests return structured limitation metadata rather than faking capability or assuming one model supports all modalities.

---

## 13. Idempotency, Retries, and Concurrency

- **Operations Requiring `Idempotency-Key`:** `POST .../tasks`, `POST .../watches`, `POST .../strategies/generate`, `POST .../creatives/generate`, `POST .../creatives/{asset_id}/regenerate`, `POST .../campaigns/{campaign_id}/analyze`, `POST .../memory/{entry_id}/review`, `POST .../strategies/{strategy_id}/approve|reject`, `POST .../creatives/{asset_id}/versions/{version_id}/approve|reject`, `POST .../learnings/{learning_id}/validate|reject`, `POST .../connections/{connection_id}/disconnect`, `POST .../deletions`, and internal callbacks (`POST /internal/v1/tasks/{task_id}/events`).
- **Keyed Replay Behavior & Retention:** Identical key + identical payload hash returns the original response (`200`/`201`/`202`); identical key + different payload hash returns `409 Conflict`. Public API idempotency records are retained for a configurable window (e.g., 24 hours); internal task/attempt callback keys are retained for the lifetime of the task/attempt.
- **Naturally Idempotent & Single-Use Operations:**
  - **OAuth Initiation (`POST .../connections/initiate`):** Safe to retry; generates a fresh single-use `state` + PKCE `code_verifier` without mutating `platform_connections`.
  - **OAuth Callback (`GET /api/v1/connections/oauth/callback`):** Single-use `state` validation guarantees an authorization code **cannot be exchanged twice**; replaying a consumed `state` fails closed (`409 Conflict` / safe error redirect) without re-exchanging the code.
  - **Task & Temporary-Watch Cancellation (`POST .../tasks/{id}/cancel`, `POST .../watches/{id}/cancel`):** Naturally idempotent—if already `CANCELLING`/`CANCELLED` (or terminal/expired), repeated cancel requests return `200 OK` with current state (`202` on initial transition).
  - **Asset Upload Initiation & Completion (`POST .../assets/upload-init`, `.../upload-complete`):** `upload-init` is safe to retry (returns a fresh pre-signed URL or existing pending grant when `Idempotency-Key` is supplied); `upload-complete` is naturally idempotent once `ACTIVE` (returning `200 OK` without duplicating records).
  - **Core → AI Runtime Dispatch (`POST /internal/v1/tasks/execute`):** Deduplicated by `(task_id, attempt_id)` on AI Runtime.
- **Optimistic Concurrency:** Mutable resources (`brand_profiles`, `campaigns`, `creative_assets`) carry an integer `version` returned in `ETag` and validated via `If-Match` (mismatch returns `412 Precondition Failed`).
- **At-Least-Once Semantics:** Consistent with `transactional_outbox`, both Core → AI Runtime dispatch and AI Runtime → Core callbacks are **at-least-once**; duplicate deliveries are safely deduplicated without double-charging `CostLedger` or duplicating creatives.

---

## 14. Rate Limiting and Resource Protection

- **Layers:**
  1. Per-user and per-organization API request rate limits (returning `429` with `Retry-After`).
  2. Per-brand concurrent task and temporary watch quotas.
  3. Tenant/brand AI execution and media-generation USD budgets (`tenant_usage_budgets`: `HARD_STOP` rejects new tasks with `429`/`422`; `WARN_ONLY` logs alert).
  4. External platform API quota protection (adaptive polling backoff).
- **Configurable Thresholds:** Exact numeric RPS, concurrency, and upload-size caps are **configurable policy parameters** to be calibrated via load testing and provider agreements—not hardcoded guesses.

---

## 15. Security, Privacy, and Data Governance

- **Tenant & Resource Authorization:** Derived exclusively from OIDC JWT + `organization_memberships` + `brand_access_grants` in Core Backend.
- **Credential & PII Protection:** Platform OAuth tokens are AEAD-encrypted at rest and never returned via API; error responses never leak stack traces, SQL, or tokens; PII in logs is masked.
- **Untrusted External Content:** All ingested social/ad content carries `is_untrusted: true` and is structurally isolated from AI system prompts.
- **Audit & Deletion Propagation:** Approvals, role changes, and deletion requests record immutable `audit_logs`; deletions propagate asynchronously to `ai_runtime` checkpoints and S3 Object Storage via `transactional_outbox`.

---

## 16. API Contract Examples

### 1. Create an Organization and Onboard a Brand

**1a. Create Organization:**
```http
POST /api/v1/orgs
Authorization: Bearer <oidc_jwt>
X-Correlation-Id: c0a80101-0000-4000-8000-000000000001
Content-Type: application/json

{ "name": "Luminary Brands Group", "slug": "luminary-brands" }
```
```json
// 201 Created
{
  "id": "11111111-1111-4111-8111-111111111111",
  "name": "Luminary Brands Group",
  "slug": "luminary-brands",
  "status": "ACTIVE",
  "created_at": "2026-12-05T09:15:00Z"
}
```

**1b. Onboard Brand within the Organization:**
```http
POST /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands
Authorization: Bearer <oidc_jwt>
X-Correlation-Id: c0a80101-0000-4000-8000-000000000002
Content-Type: application/json

{
  "name": "Aura Botanics",
  "industry": "Skincare",
  "primary_locale": "en-US",
  "positioning_statement": "Clean, dermatologist-tested botanical skincare for urban skin."
}
```
```json
// 201 Created
{
  "id": "22222222-2222-4222-8222-222222222222",
  "org_id": "11111111-1111-4111-8111-111111111111",
  "name": "Aura Botanics",
  "status": "DRAFT",
  "created_at": "2026-12-05T09:15:32Z"
}
```

### 2. Initiate and Inspect a Platform Connection
```http
POST /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands/22222222-2222-4222-8222-222222222222/connections/initiate
Authorization: Bearer <oidc_jwt>
Content-Type: application/json

{ "platform": "YOUTUBE", "requested_scopes": ["youtube.readonly", "yt-analytics.readonly"] }
```
```json
// 200 OK
{
  "authorization_url": "https://accounts.google.com/o/oauth2/v2/auth?response_type=code&code_challenge=...&state=st_8f92a1",
  "expires_at": "2026-12-05T09:25:32Z"
}
```

### 3. Create a Scheduled Monitoring Configuration
```http
POST /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands/22222222-2222-4222-8222-222222222222/monitoring-schedules
Authorization: Bearer <oidc_jwt>
Content-Type: application/json

{ "schedule_type": "TREND_BASELINE", "cron_or_interval": "PT4H", "is_enabled": true }
```
```json
// 201 Created
{
  "id": "44444444-4444-4444-8444-444444444444",
  "schedule_type": "TREND_BASELINE",
  "cron_or_interval": "PT4H",
  "is_enabled": true,
  "next_run_at": "2026-12-05T13:15:32Z"
}
```

### 4. Create a Temporary Watch
```http
POST /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands/22222222-2222-4222-8222-222222222222/watches
Authorization: Bearer <oidc_jwt>
Idempotency-Key: watch-launch-72h
Content-Type: application/json

{
  "query": { "keywords": ["#AuraLaunch", "Aura Botanics"] },
  "platforms": ["REDDIT", "X", "YOUTUBE"],
  "expires_at": "2026-12-08T09:15:32Z",
  "poll_interval_minutes": 30
}
```
```json
// 201 Created
{
  "id": "55555555-5555-4555-8555-555555555555",
  "status": "ACTIVE",
  "starts_at": "2026-12-05T09:15:32Z",
  "expires_at": "2026-12-08T09:15:32Z",
  "baseline_schedules_affected": false
}
```

### 5. Submit an Asynchronous Trend-Intelligence Task
```http
POST /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands/22222222-2222-4222-8222-222222222222/tasks
Authorization: Bearer <oidc_jwt>
Idempotency-Key: task-trend-001
Content-Type: application/json

{ "task_type": "RELEVANCE_SCORE", "input": { "lookback_hours": 48 } }
```
```json
// 202 Accepted
{
  "task_id": "66666666-6666-4666-8666-666666666666",
  "status": "PENDING",
  "created_at": "2026-12-05T09:15:32Z"
}
```

### 6. Retrieve Task Progress and Results
```http
GET /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands/22222222-2222-4222-8222-222222222222/tasks/66666666-6666-4666-8666-666666666666
Authorization: Bearer <oidc_jwt>
```
```json
// 200 OK
{
  "task_id": "66666666-6666-4666-8666-666666666666",
  "status": "COMPLETED",
  "active_attempt_number": 1,
  "progress_percent": 100,
  "result_summary": { "assessed_trends": 14, "high_relevance_count": 3 },
  "cost_summary": { "estimated_cost_usd": 0.04, "accounting_status": "ESTIMATED" },
  "completed_at": "2026-12-05T09:16:05Z"
}
```

### 7. Request a Marketing Strategy
```http
POST /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands/22222222-2222-4222-8222-222222222222/strategies/generate
Authorization: Bearer <oidc_jwt>
Idempotency-Key: strat-001
Content-Type: application/json

{
  "campaign_id": "77777777-7777-4777-8777-777777777777",
  "channel_scope": "INTEGRATED",
  "opportunity_trend_id": "88888888-8888-4888-8888-888888888888"
}
```
```json
// 202 Accepted
{ "task_id": "99999999-9999-4999-8999-999999999999", "status": "PENDING" }
```

### 8. Request Text Creative Generation
```http
POST /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands/22222222-2222-4222-8222-222222222222/creatives/generate
Authorization: Bearer <oidc_jwt>
Idempotency-Key: creative-text-001
Content-Type: application/json

{
  "strategy_id": "33333333-3333-4333-8333-333333333333",
  "asset_types": ["TEXT_HOOK", "SCRIPT", "CAPTION"],
  "target_format": "REELS"
}
```
```json
// 202 Accepted
{ "task_id": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "status": "PENDING" }
```

### 9. Request Image or Video Asset Generation
```http
POST /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands/22222222-2222-4222-8222-222222222222/creatives/generate
Authorization: Bearer <oidc_jwt>
Idempotency-Key: creative-media-001
Content-Type: application/json

{
  "strategy_id": "33333333-3333-4333-8333-333333333333",
  "asset_types": ["IMAGE", "VIDEO"],
  "target_format": "VIDEO_AD",
  "aspect_ratio": "9:16",
  "duration_seconds": 15
}
```
```json
// 202 Accepted
{
  "task_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
  "status": "PENDING",
  "provider_capability_notes": ["Video generation bounded to max 10s by configured adapter; storyboard fallback enabled if exceeded."]
}
```

### 10. Approve or Reject a Creative
```http
POST /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands/22222222-2222-4222-8222-222222222222/creatives/cccccccc-cccc-4ccc-8ccc-cccccccccccc/versions/dddddddd-dddd-4ddd-8ddd-dddddddddddd/approve
Authorization: Bearer <oidc_jwt>
If-Match: "1"
Idempotency-Key: approve-ver-dddd
Content-Type: application/json

{ "feedback_notes": "Approved for Reels; strong opening hook aligned with brand tone." }
```
```json
// 200 OK
{
  "approval_id": "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee",
  "decision": "APPROVED",
  "asset_status": "APPROVED",
  "published": false,
  "decided_at": "2026-12-05T09:20:00Z"
}
```

### 11. Retrieve Campaign Performance and Learning
```http
GET /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands/22222222-2222-4222-8222-222222222222/learnings?campaign_id=77777777-7777-4777-8777-777777777777
Authorization: Bearer <oidc_jwt>
```
```json
// 200 OK
{
  "items": [
    {
      "id": "ffffffff-ffff-4fff-8fff-ffffffffffff",
      "pattern_type": "WINNING_PATTERN",
      "learning_summary": "Dermatologist-led 3-second problem hooks correlated with higher 3-second hold rate.",
      "epistemic_note": "Observed correlation across 6 paid Reels; not proven causal.",
      "confidence_level": "MEDIUM",
      "validation_status": "PROPOSED"
    }
  ],
  "pagination": { "next_cursor": null, "has_more": false }
}
```

### 12. Cancel a Running Task
```http
POST /api/v1/orgs/11111111-1111-4111-8111-111111111111/brands/22222222-2222-4222-8222-222222222222/tasks/bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb/cancel
Authorization: Bearer <oidc_jwt>
```
```json
// 202 Accepted
{ "task_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "status": "CANCELLING" }
```

### 13. Request a Brand or Organization Deletion
```http
POST /api/v1/orgs/11111111-1111-4111-8111-111111111111/deletions
Authorization: Bearer <oidc_jwt>
Idempotency-Key: del-brand-2222
Content-Type: application/json

{ "deletion_scope": "BRAND", "brand_id": "22222222-2222-4222-8222-222222222222" }
```
```json
// 202 Accepted
{
  "deletion_id": "12121212-1212-4121-8121-121212121212",
  "deletion_scope": "BRAND",
  "status": "PENDING"
}
```

### 14. Core Dispatching an Authenticated Task to AI Runtime (Canonical Envelope)
```http
POST /internal/v1/tasks/execute
X-Service-Auth: <signed_internal_service_token>
X-Correlation-Id: 9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d
traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01
Content-Type: application/json

{
  "schema_version": "1.0",
  "task_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
  "attempt_id": "a1a1a1a1-a1a1-4a1a-8a1a-a1a1a1a1a1a1",
  "attempt_number": 1,
  "org_id": "11111111-1111-4111-8111-111111111111",
  "brand_id": "22222222-2222-4222-8222-222222222222",
  "task_type": "MEDIA_GEN",
  "logical_agent": "CREATIVE_PRODUCTION",
  "correlation_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
  "idempotency_key": "idem-bbbb-attempt-1",
  "authorized_scope": {
    "allowed_tools": ["READ_BRAND_MEMORY", "GENERATE_TEXT", "GENERATE_IMAGE"],
    "resource_refs": { "strategy_id": "33333333-3333-4333-8333-333333333333" },
    "media_upload_grant": {
      "bucket": "vyuhra-media-prod",
      "key_prefix": "11111111-1111-4111-8111-111111111111/22222222-2222-4222-8222-222222222222/bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb/",
      "presigned_post_policy": "...",
      "expires_at": "2026-12-05T09:45:32Z"
    }
  },
  "execution_limits": {
    "max_steps": 10,
    "timeout_seconds": 300,
    "deadline_at": "2026-12-05T09:21:00Z",
    "task_budget_limit_usd": 2.00,
    "remaining_budget_limit_usd": 2.00
  },
  "input_payload": { "asset_types": ["IMAGE", "VIDEO"], "target_format": "VIDEO_AD" }
}
```
```json
// 202 Accepted
{
  "task_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
  "attempt_id": "a1a1a1a1-a1a1-4a1a-8a1a-a1a1a1a1a1a1",
  "accepted_at": "2026-12-05T09:16:00Z"
}
```

### 15. AI Runtime Reporting Progress, Partial Completion, Failure, and Usage to Core
```http
POST /internal/v1/tasks/bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb/events
X-Service-Auth: <signed_internal_service_token>
Idempotency-Key: cb-bbbb-attempt1-seq3
Content-Type: application/json

{
  "attempt_id": "a1a1a1a1-a1a1-4a1a-8a1a-a1a1a1a1a1a1",
  "attempt_number": 1,
  "event_id": "e3e3e3e3-e3e3-4e3e-8e3e-e3e3e3e3e3e3",
  "sequence_number": 3,
  "org_id": "11111111-1111-4111-8111-111111111111",
  "brand_id": "22222222-2222-4222-8222-222222222222",
  "report_type": "PARTIAL",
  "outputs": {
    "generated_assets": [
      {
        "asset_type": "IMAGE",
        "object_storage_key": "11111111-1111-4111-8111-111111111111/22222222-2222-4222-8222-222222222222/bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb/hero.png",
        "provider": "imagen-adapter",
        "model_id": "imagen-3",
        "prompt_hash": "sha256:abc123..."
      }
    ]
  },
  "failures": [
    { "modality": "VIDEO", "code": "PROVIDER_LIMITATION", "message": "15s video exceeds configured 10s provider maximum." }
  ],
  "usage_telemetry": [
    {
      "modality": "IMAGE_UNIT",
      "input_units": 1,
      "output_units": 1,
      "estimated_cost_usd": 0.04,
      "accounting_status": "ESTIMATED"
    }
  ]
}
```
```json
// 200 OK (Core validated attempt, deduplicated event_id, persisted outputs & estimated CostLedger entry)
{
  "task_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
  "attempt_id": "a1a1a1a1-a1a1-4a1a-8a1a-a1a1a1a1a1a1",
  "authoritative_task_status": "PARTIAL",
  "event_recorded": true
}
```

### 16. Core Invoking Connection-Scoped Checkpoint Purge on AI Runtime
```http
POST /internal/v1/checkpoints/purge
X-Service-Auth: <signed_internal_service_token>
X-Correlation-Id: 9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb99
Idempotency-Key: del-conn-98989898
Content-Type: application/json

{
  "deletion_id": "98989898-9898-4989-8989-989898989898",
  "deletion_scope": "CONNECTION",
  "org_id": "11111111-1111-4111-8111-111111111111",
  "brand_id": "22222222-2222-4222-8222-222222222222",
  "connection_id": "78787878-7878-4787-8787-787878787878",
  "task_ids": ["bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"],
  "deletion_manifest": {
    "algorithm": "Ed25519",
    "key_id": "core-internal-2026-12",
    "claims": {
      "iss": "vyuhra-core-backend",
      "aud": "vyuhra-ai-runtime",
      "deletion_id": "98989898-9898-4989-8989-989898989898",
      "deletion_scope": "CONNECTION",
      "org_id": "11111111-1111-4111-8111-111111111111",
      "brand_id": "22222222-2222-4222-8222-222222222222",
      "connection_id": "78787878-7878-4787-8787-787878787878",
      "task_ids": ["bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"],
      "iat": "2026-12-05T17:40:00Z",
      "exp": "2026-12-05T17:55:00Z"
    },
    "signature": "<ed25519_signature_over_canonical_claims>"
  }
}
```
```json
// 200 OK
{
  "deletion_id": "98989898-9898-4989-8989-989898989898",
  "deletion_scope": "CONNECTION",
  "status": "COMPLETED",
  "deleted_count": 1,
  "already_absent_count": 0,
  "rejected_count": 0,
  "rejected_task_ids": [],
  "retryable_failure_count": 0,
  "failed_task_ids": []
}
```

---

## 17. OpenAPI and Contract Governance

- **Machine-Readable Format:** Both public (`/api/v1`) and internal (`/internal/v1`) APIs will be specified in **OpenAPI 3.1** YAML files (Core Backend generated/validated via SpringDoc; AI Runtime via FastAPI's native OpenAPI schema).
- **Versioning & Breaking Changes:** Additive optional fields and new endpoints are backward-compatible. Removing fields, changing types, or altering enum semantics requires a major version bump (`/api/v2`, `/internal/v2`) with a deprecation window.
- **Contract Testing & Alignment:** GitHub Actions CI runs automated schema-compatibility checks comparing Core Backend's dispatched `TaskEnvelope` / expected `TaskResult` against AI Runtime's Pydantic v2 / OpenAPI schemas, and generates/validates TypeScript types for the React frontend.

---

## 18. Open Questions and Decisions

| Open Question | Impact | Evidence / Process Needed to Resolve |
| :--- | :--- | :--- |
| **1. Identity Provider (IdP) Selection** | Determines JWT claims mapping (`sub`, `org_id` hints vs. Core lookup) and OIDC JWKS endpoint config. | Security/architecture decision (`DECISIONS.md`). |
| **2. Core ↔ AI Runtime Internal Transport** | REST + async callback vs. gRPC for high-frequency internal calls. | Latency/payload benchmarks during initial scaffolding. |
| **3. Polling vs. SSE for Task Updates** | Polling is baseline; SSE would require connection-state management at the edge/Core. | UX responsiveness feedback once real AI task latencies are measured. |
| **4. Exact Rate Limits, Idempotency TTL & Upload Caps** | Governs `429` / `413` thresholds and `Idempotency-Key` retention windows. | Load testing and S3/provider cost modeling. |
| **5. External Connector Specifics** | Exact OAuth scopes, PKCE support, webhook availability, and retention TTLs for YouTube, Reddit, Instagram, X, and Ad Libraries. | Approved developer portal agreements per platform. |
| **6. Media Provider Capabilities** | Exact supported resolutions, aspect ratios, and max video durations. | Evaluation of launch image/video provider APIs. |
| **7. Public API Gateway Topology** | Whether rate limiting, WAF, and JWT pre-validation sit in a dedicated API Gateway or Spring Cloud Gateway / ingress. | Deployment architecture and cloud target selection. |
| **8. Task-to-Connection Persisted Association (Launch Prerequisite)** | Reliable `CONNECTION` deletion requires identifying all active and historical affected tasks without unbounded JSONB scans; Core cannot mark `CONNECTION` deletion `COMPLETED` until all affected tasks are identified. | Explicit schema addition (`task_resource_links` or nullable `source_connection_id` on `tasks`) in `DATABASE_DESIGN.md` prior to launch. |
