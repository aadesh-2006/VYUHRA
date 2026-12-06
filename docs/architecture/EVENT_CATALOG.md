# VYUHRA — Event Catalog

> **Document Status:** Phase 0 — Event Catalog  
> **Sources of Truth:** [PRODUCT_SPEC.md](../product/PRODUCT_SPEC.md) | [SYSTEM_ARCHITECTURE.md](./SYSTEM_ARCHITECTURE.md) | [TECH_STACK.md](./TECH_STACK.md) | [DATABASE_DESIGN.md](./DATABASE_DESIGN.md) | [API_CONTRACTS.md](../api/API_CONTRACTS.md)  
> **Scope:** Authoritative event-driven architecture, canonical outbox event envelope, distinction between commands, events, and internal callbacks, finalized and proposed event inventory across all 10 VYUHRA domains, payload schemas, exhaustive tenant-scope rules, ordering, idempotency, transactional outbox mechanics, retry/DLQ policies, replay/retention, security, observability, lifecycle diagrams, and open decisions.  
> **Scope Boundaries:** Executable AsyncAPI/JSON Schema files, Spring Boot outbox code, Kafka broker configuration (deferred), and database DDL/Flyway scripts are intentionally omitted.

---

## 1. Purpose and Scope of the Event Catalog

This document defines the asynchronous event contracts and outbox-driven messaging semantics for **VYUHRA** so backend, AI Runtime, and worker engineers can implement asynchronous workflows without inventing event names, ownership rules, delivery guarantees, or tenant-isolation boundaries.

- **In Scope:**
  - All asynchronous domain and execution events persisted in Core Backend's `core_execution.transactional_outbox` table.
  - The boundary between synchronous/asynchronous API commands, transactional outbox events, and AI Runtime internal callbacks.
  - Finalized events explicitly established in `DATABASE_DESIGN.md` and `API_CONTRACTS.md`, as well as clearly labeled **Proposed** events derived from approved workflows in `PRODUCT_SPEC.md` and `SYSTEM_ARCHITECTURE.md`.
- **Out of Scope:**
  - Direct frontend event streaming (SSE/WebSockets are deferred; the React SPA uses TanStack Query polling on `GET .../tasks/{task_id}`).
  - Apache Kafka topic/partition design (Kafka is **deferred**; PostgreSQL `transactional_outbox` + `SKIP LOCKED` is the baseline).
  - Automated external social/ad publishing webhooks or outbound publishing events (outside current implementation scope).

---

## 2. Event-Driven Architecture Overview

VYUHRA uses a **PostgreSQL-first, transactional outbox architecture** owned exclusively by the **Java Core Backend**. Business state transitions and outbox event insertions commit atomically in the same ACID PostgreSQL transaction, eliminating dual-write inconsistencies between database state and asynchronous dispatch.

```mermaid
flowchart LR
    CoreAPI["Core Backend API / Services"]
    PG[("PostgreSQL (core_* schemas + core_execution.transactional_outbox)")]
    OutboxWorker["Core Outbox & Cleanup Workers (SKIP LOCKED)"]
    AIRuntime["Python AI Runtime (/internal/v1)"]
    MediaStore["S3-Compatible Object Storage"]
    Obs["Observability (OpenTelemetry)"]

    CoreAPI -->|"1. ACID TX: Mutate State + Insert Outbox Row"| PG
    OutboxWorker -->|"2. Claim PENDING / Expired IN_FLIGHT"| PG
    OutboxWorker -->|"3. At-Least-Once Dispatch (/tasks/execute, /cancel, /checkpoints/purge)"| AIRuntime
    OutboxWorker -->|"3b. Tenant-Scoped S3 Purge"| MediaStore
    AIRuntime -->|"4. Idempotent Internal Callback (/internal/v1/tasks/{id}/events)"| CoreAPI
    OutboxWorker -.->|"5. Mark PUBLISHED or DEAD_LETTERED"| PG
    CoreAPI -.->|"Traces & Metrics"| Obs
    OutboxWorker -.->|"Traces & Metrics"| Obs
    AIRuntime -.->|"Traces & Metrics"| Obs
```

### Core Architectural Principles Preserved

1. **Core Backend Owns the Outbox:** Only the Core Backend writes to `core_execution.transactional_outbox`. The Python AI Runtime has **zero** database privileges on `core_*` schemas and never publishes outbox events directly.
2. **PostgreSQL Baseline (No Kafka at Launch):** `transactional_outbox` with `FOR UPDATE SKIP LOCKED` polling provides reliable asynchronous dispatch without Kafka operational overhead.
3. **At-Least-Once Delivery:** Outbox workers guarantee at-least-once delivery, not exactly-once execution. Every consumer and internal endpoint must be idempotent.
4. **No Silent Data Loss:** Exhausted retries transition to `DEAD_LETTERED` with diagnostic metadata for operator inspection and replay.

---

## 3. Commands vs. Events vs. Internal Callbacks

VYUHRA strictly separates three asynchronous interaction primitives across its dual-runtime boundary:

| Primitive | Direction | Semantics & Intent | Persistence & Transport | Examples |
| :--- | :--- | :--- | :--- | :--- |
| **Command** | Client → Core (`POST /api/v1/...`) or Core → AI Runtime (`POST /internal/v1/...`) | Imperative instruction to perform an action; may be rejected (`4xx`) or accepted (`202 Accepted`). | HTTP REST/JSON with `Idempotency-Key`; Core persists `tasks` or `deletion_requests` + outbox row. | `POST .../strategies/generate`, `POST /internal/v1/tasks/execute`, `POST /internal/v1/checkpoints/purge` |
| **Domain / Outbox Event** | Core Backend → Core Workers / Internal Dispatchers | Immutable record of a committed Core state transition or scheduled trigger requiring reliable async downstream work. | `core_execution.transactional_outbox` (`PENDING` → `IN_FLIGHT` → `PUBLISHED` \| `DEAD_LETTERED`). | `TASK_DISPATCHED`, `CAMPAIGN_APPROVED`, `WATCH_EXPIRED`, `CONNECTION_DATA_PURGE` |
| **Internal Callback** | AI Runtime → Core (`POST /internal/v1/tasks/{task_id}/events`) | Non-authoritative execution telemetry, progress, partial/final outputs, and usage estimates reported by AI Runtime for a specific `(task_id, attempt_id)`. | HTTP REST/JSON with `X-Service-Auth`, `event_id`, `sequence_number`, `Idempotency-Key`. Core validates and updates `tasks`, `task_attempts`, and `cost_ledger_entries`. | `PROGRESS`, `PARTIAL`, `COMPLETED`, `FAILED` task-attempt callbacks |

> **Boundary Rule:** An AI Runtime callback is **never** authoritative by itself. Core Backend owns the `tasks` state machine (`PENDING`, `RUNNING`, `CANCELLING`, `PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`), validates `(task_id, attempt_id)` ownership and sequence monotonicity, rejects stale attempt callbacks (`409 Conflict`), and persists any resulting business state or outbox event in a Core ACID transaction.

---

## 4. Canonical Event Envelope and Mandatory / Conditional Fields

Every row in `core_execution.transactional_outbox` and every serialized event dispatched to an internal consumer conforms to the canonical envelope aligned with `DATABASE_DESIGN.md` (§13):

| Field | Type | Requirement | Description |
| :--- | :--- | :--- | :--- |
| `event_id` | UUID | **Mandatory** | Unique event identifier (`transactional_outbox.id`). |
| `event_type` | String (`UPPER_SNAKE_CASE`) | **Mandatory** | Canonical event name (e.g., `TASK_DISPATCHED`, `ORG_CHECKPOINT_PURGE`). |
| `schema_version` | String (`"major.minor"`) | **Mandatory** | Payload schema version (baseline `"1.0"`). |
| `org_id` | UUID | **Mandatory** | Authoritative organization UUID (`organizations.id`). Never null. |
| `brand_id` | UUID \| `null` | **Conditional** | Authoritative brand UUID (`brands(org_id, id)`). **Mandatory non-null** for brand-scoped events; **must be `null`** for organization-wide events. |
| `aggregate_type` | Enum | **Mandatory** | Owning aggregate type strictly matching `DATABASE_DESIGN.md` (§13): `TASK`, `CAMPAIGN`, `WATCH`, `CONNECTION`, `DELETION`, `ORGANIZATION`. |
| `aggregate_id` | UUID | **Mandatory** | Primary key of the owning aggregate within `(org_id, brand_id)`. |
| `idempotency_key` | String | **Mandatory** | Globally unique deduplication key (`transactional_outbox.idempotency_key`). |
| `correlation_id` | UUID | **Mandatory** | End-to-end request/workflow correlation identifier. |
| `causation_id` | UUID \| `null` | **Conditional** | ID of the upstream command, task, or event that directly caused this event (`null` for root triggers). |
| `occurred_at` | ISO-8601 UTC (`Z`) | **Mandatory** | Timestamp when the Core transaction created the event (`transactional_outbox.created_at`). |
| `payload` | JSON Object | **Mandatory** | Event-specific structured data (`transactional_outbox.payload_jsonb`), free of raw credentials and unnecessary PII. |

---

## 5. Event Naming Conventions and Versioning Strategy

### Naming Conventions

- **Format:** `<DOMAIN_OR_AGGREGATE>_<PAST_TENSE_ACTION_OR_STATE>` in `UPPER_SNAKE_CASE` (matching `DATABASE_DESIGN.md` §13: `TASK_DISPATCHED`, `CAMPAIGN_APPROVED`, `WATCH_EXPIRED`, `CONNECTION_DISCONNECTED`).
- **Action-Oriented Cleanup Events:** Deletion/purge work items use explicit noun-action naming established in `DATABASE_DESIGN.md` (`ORG_OFFBOARDING_DELETION`, `ORG_CHECKPOINT_PURGE`, `ORG_MEDIA_PURGE`, `BRAND_DELETION`, `CONNECTION_DATA_PURGE`).
- **No Generic Names:** Avoid ambiguous names like `ENTITY_UPDATED` or `JOB_DONE`.

### Versioning Strategy (`schema_version`)

- **Semantic Versioning (`"1.0"`, `"1.1"`, `"2.0"`):**
  - **Minor Bump (`1.0` → `1.1`):** Backward-compatible additive optional fields in `payload`. Existing consumers must ignore unknown fields.
  - **Major Bump (`1.x` → `2.0`):** Breaking changes (removing/renaming required fields, changing field types, or altering enum/state semantics).
- **Coexistence Window:** During a major-version transition, Core Backend either dual-emits or supports version-aware consumer deserializers until all `PENDING`/`IN_FLIGHT` outbox rows of the prior version drain.

---

## 6. Event Producer and Consumer Responsibilities

### Producer Responsibilities (Core Backend Only)

1. **Atomic Persistence:** Insert into `transactional_outbox` in the **exact same ACID transaction** as the business state mutation.
2. **Scope Validation:** Validate `(aggregate_type, event_type, brand_id)` invariants before insertion (e.g., reject `brand_id IS NOT NULL` on organization-wide events, and reject `brand_id IS NULL` on brand-scoped events).
3. **Payload Minimization:** Never serialize OAuth tokens, API keys, raw `encrypted_credentials`, or unnecessary user PII into `payload_jsonb`.
4. **Deterministic Idempotency Key:** Construct `idempotency_key` deterministically from the business operation (e.g., `task-dispatch:{task_id}:attempt:{attempt_number}` or `deletion:{deletion_id}:checkpoint-purge`).

### Consumer Responsibilities (Core Workers & Internal Targets)

1. **Re-Verify Tenant & Aggregate Ownership:** Consumers must never blindly trust `payload` fields; Core workers re-verify `(org_id, brand_id, aggregate_id)` and current authoritative business state against Core tables, and AI Runtime verifies `X-Service-Auth` + signed `TaskEnvelope` / `deletion_manifest`.
2. **Idempotent Execution:** Deduplicate by `idempotency_key` (or `(task_id, attempt_id)` / `deletion_id`) so redeliveries produce zero duplicate side effects or `CostLedger` double-charges.
3. **Fail Closed on Scope Mismatch:** Reject mismatched `(org_id, brand_id)` or invalid manifest bindings without mutating state.
4. **Explicit Outcome Reporting:** Return deterministic success, retryable transient failure, or non-retryable validation failure so the outbox worker transitions rows accurately.

---

## 7. Complete Event Inventory, Grouped by Domain

> **Status Legend:**  
> - **Finalized:** Explicitly defined or mandated in `DATABASE_DESIGN.md` and/or `API_CONTRACTS.md`.  
> - **Proposed:** Derived from approved workflows in `PRODUCT_SPEC.md` and `SYSTEM_ARCHITECTURE.md`; not yet finalized in an approved API/DB contract.  
> - **Emission:** **Mandatory** (always emitted on the state transition) vs. **Conditional** (emitted only when a feature/threshold applies, e.g., `pgvector` enabled or budget threshold crossed).

### Domain 1: Organization, Membership & Brand Lifecycle

| Event Name | Status | Emission | Producer | Consumers | Aggregate (`type` / `id`) | Tenant Scope | Idempotency Key | Ordering | Failure & Retry |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `ORG_BUDGET_ALERT` | **Proposed** | Conditional (threshold / cap hit) | Core Backend (`CostLedger` service) | Org Notification / Audit Handler | `ORGANIZATION` / `org_id` | `org_id` (required), `brand_id: null` | `budget-alert:{org_id}:{budget_id}:{period_start}:{threshold}` | No strict ordering required; deduplicated per threshold | Retryable; alert delivery failure must not roll back `CostLedger` |

*Notes:*
- Organization creation, membership role updates, and invitations execute synchronously in `core_identity` + `audit_logs` and do not require outbox events at launch.
- When `pgvector` is enabled and a brand profile or Brand Memory update requires asynchronous embedding (`PUT .../profile` or `POST .../memory/{entry_id}/review`), Core creates the `BRAND_MEMORY_EMBED` `tasks` row and `TASK_DISPATCHED` outbox record in the same transaction rather than emitting a separate `BRAND_PROFILE_UPDATED` event.

### Domain 2: Platform Connections & Ingestion

| Event Name | Status | Emission | Producer | Consumers | Aggregate (`type` / `id`) | Tenant Scope | Idempotency Key | Ordering | Failure & Retry |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `CONNECTION_DISCONNECTED` | **Finalized** | Mandatory | Core Backend (Connections service) | Core Cleanup & Ingestion Halt Workers | `CONNECTION` / `connection_id` | `org_id`, `brand_id` (required) | `conn-disconnect:{connection_id}:{disconnected_at_epoch}` | Emitted in same TX as `platform_connections.status = 'DISCONNECTED'`; `CONNECTION_DATA_PURGE` does not rely on arrival order | Retryable; halts `ingestion_cursors` and purges `encrypted_credentials` |
| `CONNECTION_REAUTH_REQUIRED` | **Proposed** | Conditional (OAuth revoked / expired) | Core Ingestion Worker | Core Alert / Workspace Notification | `CONNECTION` / `connection_id` | `org_id`, `brand_id` (required) | `conn-reauth:{connection_id}:{status_transition_id}` | Unordered across workers; consumer checks current `platform_connections.status` | Retryable; must not trigger infinite OAuth refresh loops |
| `INGESTION_BATCH_COMPLETED` | **Proposed** | Conditional (new observations persisted) | Core Ingestion Worker | Core Intelligence Orchestrator (`TREND_CLUSTER` / `RELEVANCE_SCORE`) | `CONNECTION` / `connection_id` | `org_id`, `brand_id` (required) | `ingest-batch:{connection_id}:{batch_id}` | Unordered across batches; downstream task creation deduplicated by batch ID | Retryable; ingestion worker checks authoritative connection status before persisting observations |

### Domain 3: Trend & Intelligence Processing

| Event Name | Status | Emission | Producer | Consumers | Aggregate (`type` / `id`) | Tenant Scope | Idempotency Key | Ordering | Failure & Retry |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `TREND_CLUSTERS_UPDATED` | **Proposed** | Conditional (new/updated clusters persisted) | Core Backend (upon `TREND_CLUSTER` completion) | Core Relevance Orchestrator (enqueues `RELEVANCE_SCORE` per subscribed brand) | `TASK` / `task_id` | `org_id` (required), `brand_id` (`null` if system/org-level `TREND_CLUSTER`, non-null if brand-scoped) | `trend-clusters:{task_id}` | Unordered; downstream `RELEVANCE_SCORE` tasks carry own `idempotency_key` | Retryable |

### Domain 4: Brand Relevance & Strategy Generation

| Event Name | Status | Emission | Producer | Consumers | Aggregate (`type` / `id`) | Tenant Scope | Idempotency Key | Ordering | Failure & Retry |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `BRAND_RELEVANCE_SCORED` | **Proposed** | Conditional (high-relevance items surfaced) | Core Backend (upon `RELEVANCE_SCORE` completion) | Brand Intelligence Feed Notifier | `TASK` / `task_id` | `org_id`, `brand_id` (required) | `relevance-scored:{task_id}` | Unordered; feed remains queryable from PostgreSQL | Retryable |
| `STRATEGY_APPROVED` | **Proposed** | Mandatory (on human approval) | Core Backend (Strategy Approval) | Audit / Downstream Creative Readiness Hook | `CAMPAIGN` / `campaign_id` | `org_id`, `brand_id` (required) | `strategy-approve:{strategy_id}:v{version}` | Unordered; consumer checks authoritative `campaign_strategies.approval_status` | Retryable; never auto-triggers external publishing |

### Domain 5: AI Task Dispatch, Execution, Progress, Completion, Cancellation & Failure

| Event Name | Status | Emission | Producer | Consumers | Aggregate (`type` / `id`) | Tenant Scope | Idempotency Key | Ordering | Failure & Retry |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `TASK_DISPATCHED` | **Finalized** | Mandatory (on task/attempt enqueue) | Core Backend (Task service) | Core Outbox Dispatcher → AI Runtime (`POST /internal/v1/tasks/execute`) | `TASK` / `task_id` | `org_id` (required), `brand_id` (mandatory for brand tasks; `null` only if org-level) | `task-dispatch:{task_id}:attempt:{attempt_number}` | Unordered across tasks; dispatcher checks task is not `CANCELLING`/`CANCELLED` before dispatch | Bounded exponential backoff; exhausted retries mark attempt `FAILED` and `DEAD_LETTERED` |
| `TASK_CANCELLATION_REQUESTED` | **Proposed** | Conditional (only when task has active `attempt_id`) | Core Backend (Task cancel service) | Core Outbox Dispatcher → AI Runtime (`POST /internal/v1/tasks/{task_id}/cancel`) | `TASK` / `task_id` | `org_id` (required), `brand_id` (mandatory for brand tasks; `null` only if org-level) | `task-cancel:{task_id}:attempt:{attempt_id}` | Unordered; `/cancel` ack alone does not prove termination | Retryable until AI Runtime acknowledges or Core confirms terminal task state |
| `TASK_TERMINAL_STATE_REACHED` | **Proposed** | Mandatory (emitted once when Core commits `PARTIAL`, `COMPLETED`, `FAILED`, or `CANCELLED`) | Core Backend (Task state machine) | Watch Summary Coordinator / User Notification Handler / Deletion Coordinator | `TASK` / `task_id` | `org_id` (required), `brand_id` (mandatory for brand tasks; `null` only if org-level) | `task-terminal:{task_id}:{final_status}` | Emitted once per task upon immutable terminal transition (`PARTIAL` \| `COMPLETED` \| `FAILED` \| `CANCELLED`) | Retryable; safe to replay |

*Note:* AI Runtime progress, partial-output (`report_type: "PARTIAL"`), completion, and failure reports (`POST /internal/v1/tasks/{task_id}/events`) are non-authoritative **Internal Callbacks** (§3), deduplicated by `(task_id, attempt_id, event_id)` with monotonic `sequence_number` validation per `(task_id, attempt_id)`.

### Domain 6: Creative Generation, Media Assets & Approvals

| Event Name | Status | Emission | Producer | Consumers | Aggregate (`type` / `id`) | Tenant Scope | Idempotency Key | Ordering | Failure & Retry |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `CREATIVE_APPROVAL_DECIDED` | **Proposed** | Mandatory (on `APPROVED`, `REJECTED`, `CHANGES_REQUESTED` for campaign-linked creatives) | Core Backend (Creative Approval) | Brand Memory Recorder (writes feedback; creates `BRAND_MEMORY_EMBED` task + `TASK_DISPATCHED` if `pgvector` enabled) | `CAMPAIGN` / `campaign_id` | `org_id`, `brand_id` (required) | `creative-approval:{approval_id}` | Unordered; payload includes `approval_id`, `asset_id`, `version_id` | Retryable; never auto-publishes externally |
| `MEDIA_ASSET_ORPHAN_CLEANUP` | **Proposed** | Conditional (failed upload/validation) | Core Backend (Media verification) | Core S3 Cleanup Worker | `TASK` / `task_id` | `org_id`, `brand_id` (required) | `media-cleanup:{task_id}:{object_key_hash}` | Unordered | Retryable; S3 `DELETE` is naturally idempotent |

### Domain 7: Competitor, Influencer & Advertising Intelligence

| Event Name | Status | Emission | Producer | Consumers | Aggregate (`type` / `id`) | Tenant Scope | Idempotency Key | Ordering | Failure & Retry |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `COMPETITOR_OBSERVATION_DETECTED` | **Proposed** | Conditional (new competitor/ad signal produced by an analysis task) | Core Backend (upon analysis task completion) | Brand Intelligence Feed / Alerting | `TASK` / `task_id` | `org_id`, `brand_id` (required) | `comp-obs:{task_id}:{competitor_id}:{observation_id}` | Unordered; payload carries `competitor_id`, `observation_id`, and source refs | Retryable; ingestion-discovered signals enqueue an analysis task via `TASK_DISPATCHED` rather than emitting an ambiguous event |

### Domain 8: Campaign Performance & Learning

| Event Name | Status | Emission | Producer | Consumers | Aggregate (`type` / `id`) | Tenant Scope | Idempotency Key | Ordering | Failure & Retry |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `CAMPAIGN_APPROVED` | **Finalized** | Mandatory (on campaign approval) | Core Backend (Campaign service) | Creative Readiness / Analytics Sync Scheduler | `CAMPAIGN` / `campaign_id` | `org_id`, `brand_id` (required) | `campaign-approve:{campaign_id}` | Unordered; consumer verifies authoritative `campaigns.status` | Retryable; approval does not trigger external ad spend |
| `CAMPAIGN_LEARNING_VALIDATED` | **Proposed** | Mandatory (on `PROPOSED → VALIDATED`) | Core Backend (Learning service) | Brand Memory Promotion & Embedding Orchestrator | `CAMPAIGN` / `campaign_id` | `org_id`, `brand_id` (required) | `learning-validate:{learning_id}` | Unordered | Retryable; promotes validated learning to `brand_memory_entries` |

### Domain 9: Temporary Watches & Scheduled Monitoring

| Event Name | Status | Emission | Producer | Consumers | Aggregate (`type` / `id`) | Tenant Scope | Idempotency Key | Ordering | Failure & Retry |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `WATCH_EXPIRED` | **Finalized** | Mandatory (when `expires_at <= NOW()`) | Core Scheduler / Watch Sweeper | Core Task Creator (enqueues `WATCH_SUMMARY` task) & User Notifier | `WATCH` / `watch_id` | `org_id`, `brand_id` (required) | `watch-expire:{watch_id}` | Emitted once per watch; halts further watch polls without affecting `monitoring_schedules` | Retryable |

### Domain 10: Deletion, Disconnection & Tenant-Data Cleanup

| Event Name | Status | Emission | Producer | Consumers | Aggregate (`type` / `id`) | Tenant Scope | Idempotency Key | Ordering | Failure & Retry |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `ORG_OFFBOARDING_DELETION` | **Finalized** | Mandatory (`deletion_scope = ORGANIZATION`) | Core Backend (Deletion service) | Core Offboarding Coordinator | `DELETION` / `deletion_id` | `org_id` (required), `brand_id: null` | `del-org:{deletion_id}` | Coordinator enforces task termination before checkpoint/media purge | Retryable; `deletion_requests` stays `IN_PROGRESS` until all child purges succeed; fails closed |
| `ORG_CHECKPOINT_PURGE` | **Finalized** | Mandatory (`deletion_scope = ORGANIZATION`) | Core Backend (Deletion service) | Core Purge Worker → AI Runtime (`POST /internal/v1/checkpoints/purge`) | `DELETION` / `deletion_id` | `org_id` (required), `brand_id: null` | `del-org-ckpt:{deletion_id}` | Must only execute after active org tasks are confirmed terminated; must succeed before `deletion_requests = COMPLETED` | Retryable on `PARTIAL_FAILURE`; fails closed on `422` or AI Runtime unavailability |
| `ORG_MEDIA_PURGE` | **Finalized** | Mandatory (`deletion_scope = ORGANIZATION`) | Core Backend (Deletion service) | Core S3 Purge Worker | `DELETION` / `deletion_id` | `org_id` (required), `brand_id: null` | `del-org-media:{deletion_id}` | Must succeed before `deletion_requests = COMPLETED` | Retryable; S3 prefix deletion paginated and idempotent |
| `BRAND_DELETION` | **Finalized** | Mandatory (`deletion_scope = BRAND`) | Core Backend (Deletion service) | Core Brand Purge Coordinator (DB + task cancel/verify + S3 + AI Runtime `/checkpoints/purge`) | `DELETION` / `deletion_id` | `org_id`, `brand_id` (required) | `del-brand:{deletion_id}` | Coordinator discovers & cancels active brand tasks and verifies terminal state **before** checkpoint/media purge | Retryable; keeps `deletion_requests = IN_PROGRESS` and fails closed if AI Runtime is unavailable or termination unverified |
| `CONNECTION_DATA_PURGE` | **Finalized** | Mandatory (`deletion_scope = CONNECTION`) | Core Backend (Deletion service) | Core Connection Purge Coordinator (credentials/cursors/observations + task discovery + `/cancel` + termination verification + `/checkpoints/purge` with signed `deletion_manifest`) | `DELETION` / `deletion_id` | `org_id`, `brand_id` (required; `connection_id` in payload) | `del-conn:{deletion_id}` | Coordinator enforces: 1. Discover all affected tasks; 2. Cancel active tasks & verify terminal state; 3. Purge observations & checkpoints | **Launch Prerequisite (§18):** Reliable indexed task discovery required before marking `COMPLETED`. Fails closed on `rejected_count > 0` or unverified termination |

---

## 8. Event Payload Schemas and Representative Examples

### Example 1: `TASK_DISPATCHED` (`schema_version: "1.0"`, Finalized)

```json
{
  "event_id": "0193a1b2-7c00-7000-8000-000000000101",
  "event_type": "TASK_DISPATCHED",
  "schema_version": "1.0",
  "org_id": "11111111-1111-4111-8111-111111111111",
  "brand_id": "22222222-2222-4222-8222-222222222222",
  "aggregate_type": "TASK",
  "aggregate_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
  "idempotency_key": "task-dispatch:bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb:attempt:1",
  "correlation_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
  "causation_id": "33333333-3333-4333-8333-333333333333",
  "occurred_at": "2026-12-05T09:15:32Z",
  "payload": {
    "task_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
    "attempt_id": "a1a1a1a1-a1a1-4a1a-8a1a-a1a1a1a1a1a1",
    "attempt_number": 1,
    "task_type": "MEDIA_GEN",
    "logical_agent": "CREATIVE_PRODUCTION",
    "deadline_at": "2026-12-05T09:21:00Z",
    "task_budget_limit_usd": 2.00,
    "remaining_budget_limit_usd": 2.00
  }
}
```

### Example 2: `CONNECTION_DATA_PURGE` (`schema_version: "1.0"`, Finalized)

```json
{
  "event_id": "0193a1b2-7c00-7000-8000-000000000202",
  "event_type": "CONNECTION_DATA_PURGE",
  "schema_version": "1.0",
  "org_id": "11111111-1111-4111-8111-111111111111",
  "brand_id": "22222222-2222-4222-8222-222222222222",
  "aggregate_type": "DELETION",
  "aggregate_id": "98989898-9898-4989-8989-989898989898",
  "idempotency_key": "del-conn:98989898-9898-4989-8989-989898989898",
  "correlation_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb99",
  "causation_id": null,
  "occurred_at": "2026-12-05T17:40:00Z",
  "payload": {
    "deletion_id": "98989898-9898-4989-8989-989898989898",
    "deletion_scope": "CONNECTION",
    "connection_id": "78787878-7878-4787-8787-787878787878",
    "platform": "YOUTUBE",
    "purge_targets": ["CREDENTIALS", "CURSORS", "TENANT_OBSERVATIONS", "AI_CHECKPOINTS"]
  }
}
```

### Example 3: `WATCH_EXPIRED` (`schema_version: "1.0"`, Finalized)

```json
{
  "event_id": "0193a1b2-7c00-7000-8000-000000000303",
  "event_type": "WATCH_EXPIRED",
  "schema_version": "1.0",
  "org_id": "11111111-1111-4111-8111-111111111111",
  "brand_id": "22222222-2222-4222-8222-222222222222",
  "aggregate_type": "WATCH",
  "aggregate_id": "55555555-5555-4555-8555-555555555555",
  "idempotency_key": "watch-expire:55555555-5555-4555-8555-555555555555",
  "correlation_id": "c0a80101-0000-4000-8000-000000000555",
  "causation_id": null,
  "occurred_at": "2026-12-08T09:15:32Z",
  "payload": {
    "watch_id": "55555555-5555-4555-8555-555555555555",
    "expired_at": "2026-12-08T09:15:32Z",
    "trigger_summary_task": true
  }
}
```

### Example 4: `ORG_BUDGET_ALERT` (`schema_version: "1.0"`, Proposed)

```json
{
  "event_id": "0193a1b2-7c00-7000-8000-000000000404",
  "event_type": "ORG_BUDGET_ALERT",
  "schema_version": "1.0",
  "org_id": "11111111-1111-4111-8111-111111111111",
  "brand_id": null,
  "aggregate_type": "ORGANIZATION",
  "aggregate_id": "11111111-1111-4111-8111-111111111111",
  "idempotency_key": "budget-alert:11111111-1111-4111-8111-111111111111:2026-12:80pct",
  "correlation_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
  "causation_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
  "occurred_at": "2026-12-05T09:16:05Z",
  "payload": {
    "budget_id": "abababab-abab-4bab-8bab-abababababab",
    "period_start": "2026-12-01T00:00:00Z",
    "period_end": "2027-01-01T00:00:00Z",
    "threshold_percent": 80,
    "consumed_estimated_usd": 400.00,
    "max_budget_usd": 500.00,
    "enforcement_mode": "HARD_STOP"
  }
}
```

---

## 9. Tenant and Brand Isolation Rules

1. **Trusted Origin Only:** Tenant identity (`org_id`, `brand_id`) is established by Core Backend from verified OIDC JWT + `organization_memberships` + `brand_access_grants` (or authoritative Core state) at event creation time—never copied blindly from untrusted client payloads.
2. **Database-Level Outbox Constraints:** `transactional_outbox.org_id` is `NOT NULL` (FK → `organizations.id`), and `brand_id` is governed by the nullable composite FK `(org_id, brand_id)` → `brands(org_id, id)`.
3. **Consumer Re-Verification:** Core consumers re-verify `(org_id, brand_id, aggregate_id)` ownership in PostgreSQL before acting. AI Runtime receives tenant scope exclusively through signed `TaskEnvelope` or signed `deletion_manifest` (`X-Service-Auth`), never through raw event payloads.

### Exhaustive Tenant-Scope Matrix (All Section 7 Events)

| Event Name | Status | `org_id` | `brand_id` Rule | `aggregate_type` |
| :--- | :--- | :--- | :--- | :--- |
| `ORG_BUDGET_ALERT` | Proposed | **Required (`NOT NULL`)** | **Must be `NULL`** (organization-wide budget) | `ORGANIZATION` |
| `CONNECTION_DISCONNECTED` | Finalized | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (brand-owned connection) | `CONNECTION` |
| `CONNECTION_REAUTH_REQUIRED` | Proposed | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (brand-owned connection) | `CONNECTION` |
| `INGESTION_BATCH_COMPLETED` | Proposed | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (brand-owned connection) | `CONNECTION` |
| `TREND_CLUSTERS_UPDATED` | Proposed | **Required (`NOT NULL`)** | **Conditional** (`NULL` if system/org-level `TREND_CLUSTER`; `NON-NULL` if brand-scoped) | `TASK` |
| `BRAND_RELEVANCE_SCORED` | Proposed | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (brand-scoped assessment) | `TASK` |
| `STRATEGY_APPROVED` | Proposed | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (brand-owned campaign) | `CAMPAIGN` |
| `TASK_DISPATCHED` | Finalized | **Required (`NOT NULL`)** | **Conditional** (`NON-NULL` for brand tasks; `NULL` only if org-level) | `TASK` |
| `TASK_CANCELLATION_REQUESTED` | Proposed | **Required (`NOT NULL`)** | **Conditional** (`NON-NULL` for brand tasks; `NULL` only if org-level) | `TASK` |
| `TASK_TERMINAL_STATE_REACHED` | Proposed | **Required (`NOT NULL`)** | **Conditional** (`NON-NULL` for brand tasks; `NULL` only if org-level) | `TASK` |
| `CREATIVE_APPROVAL_DECIDED` | Proposed | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (brand-owned campaign/creative) | `CAMPAIGN` |
| `MEDIA_ASSET_ORPHAN_CLEANUP` | Proposed | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (brand-scoped task media prefix) | `TASK` |
| `COMPETITOR_OBSERVATION_DETECTED` | Proposed | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (brand-scoped competitor/task) | `TASK` |
| `CAMPAIGN_APPROVED` | Finalized | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (brand-owned campaign) | `CAMPAIGN` |
| `CAMPAIGN_LEARNING_VALIDATED` | Proposed | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (brand-owned campaign) | `CAMPAIGN` |
| `WATCH_EXPIRED` | Finalized | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (brand-owned watch) | `WATCH` |
| `ORG_OFFBOARDING_DELETION` | Finalized | **Required (`NOT NULL`)** | **Must be `NULL`** (`ORGANIZATION` deletion scope) | `DELETION` |
| `ORG_CHECKPOINT_PURGE` | Finalized | **Required (`NOT NULL`)** | **Must be `NULL`** (`ORGANIZATION` deletion scope) | `DELETION` |
| `ORG_MEDIA_PURGE` | Finalized | **Required (`NOT NULL`)** | **Must be `NULL`** (`ORGANIZATION` deletion scope) | `DELETION` |
| `BRAND_DELETION` | Finalized | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (`BRAND` deletion scope) | `DELETION` |
| `CONNECTION_DATA_PURGE` | Finalized | **Required (`NOT NULL`)** | **Must be `NON-NULL`** (`CONNECTION` deletion scope) | `DELETION` |

---

## 10. Event Ordering and Consistency Guarantees

- **No Global or Strict Aggregate FIFO Ordering:** VYUHRA does **not** guarantee global ordering or strict per-aggregate FIFO delivery across concurrent `SKIP LOCKED` workers, lease expirations, or retries.
- **Atomic Task Admission vs. Deletion Initiation (PostgreSQL Parent-Row Locking Invariant — Launch Prerequisite):**
  - An ordinary `READ COMMITTED` pre-lock admission check is **insufficient**: a task-creation transaction could read `ACTIVE`, while a concurrent deletion transaction commits `DISCONNECTED`/`ARCHIVED`/`OFFBOARDING` and the deletion coordinator runs discovery before the task transaction commits.
  - To eliminate this race across **organization offboarding**, **brand deletion**, **connection disconnection/deletion**, and **all task/watch/execution-creating operations**, Core must serialize admission and deletion initiation using a strict lock hierarchy (**`organization → brand → platform connection`**):
    - **Task Creation Transaction:** Within the same ACID transaction that inserts `tasks` and `TASK_DISPATCHED`, acquire `FOR SHARE` locks on the applicable ancestor rows in hierarchy order (`organization` → `brand` → `platform_connection`, acquiring only applicable ancestors when brand/connection is absent); verify every applicable resource is `ACTIVE` and not undergoing deletion/disconnection; insert `tasks`, its resource association(s), and `TASK_DISPATCHED`; then commit while holding locks until transaction end.
    - **Deletion / Disconnection Initiation Transaction:** Within the same ACID transaction that transitions resource state and inserts `deletion_requests` + deletion outbox event(s), acquire:
      - *Organization offboarding:* `FOR UPDATE` on `organizations`.
      - *Brand deletion:* `FOR SHARE` on `organizations`, then `FOR UPDATE` on `brands`.
      - *Connection disconnection/deletion:* `FOR SHARE` on `organizations`, then `FOR SHARE` on `brands`, then `FOR UPDATE` on `platform_connections`.
      Validate current state, transition the target resource (`OFFBOARDING` / `ARCHIVED` / `DISCONNECTED`), insert `deletion_requests` and outbox event(s), and commit.
    - **Correctness & Deadlock Handling:** Because `FOR UPDATE` conflicts with `FOR SHARE`, any task-creation transaction that acquired `FOR SHARE` first must commit before deletion initiation can acquire `FOR UPDATE` (making its task visible to post-commit discovery); conversely, if deletion initiation acquires `FOR UPDATE` first, concurrent task creation waits and then observes the non-`ACTIVE` state and aborts. Consistent hierarchy ordering prevents cycles, with normal transaction retry handling rare deadlocks.
    - **Post-Commit Discovery:** The deletion coordinator must perform task discovery **after** the deletion-initiation transaction commits, using a fresh database statement/snapshot so every pre-deletion task is visible. Discovery must explicitly include **all** affected tasks across `PENDING`, `RUNNING`, `CANCELLING`, and historical terminal states—an empty active/running-task list must never be treated as proof that no `PENDING` tasks exist.
  - **Ingestion Guard:** Ingestion workers must also check authoritative `platform_connections.status`, `brands.status`, and `organizations.status` before persisting newly fetched observations; once disconnected or deleting, no new ingestion is accepted.
- **Deletion Coordinator Sequencing, Early Task Fencing & Pending-Task Suppression (Launch Prerequisite):**
  - `CONNECTION_DATA_PURGE`, `BRAND_DELETION`, and `ORG_OFFBOARDING_DELETION` are **coordinator workflows** that do not assume prior delivery of another event (e.g., `CONNECTION_DISCONNECTED`).
  - **Why Early Fencing Is Required:** Core's pre-dispatch outbox eligibility check and the HTTP `POST /internal/v1/tasks/execute` network call are **not** atomic. An outbox worker may pass its Core eligibility check immediately before deletion commits and then deliver `POST /internal/v1/tasks/execute` after deletion has started. Therefore, AI Runtime must establish a durable deletion fence **immediately after post-commit discovery**, prior to `PENDING`-task suppression and prior to checkpoint deletion.
  - **Distinct Early Fence Operation (`POST /internal/v1/tasks/fence`):** Core invokes a distinct internal fencing operation (`POST /internal/v1/tasks/fence`)—separate from `POST /internal/v1/checkpoints/purge`—authenticated and bound to the immutable deletion scope, tenant identifiers (`org_id`, `brand_id`, and `connection_id` when applicable), and discovered `task_ids` using the Core-signed `deletion_manifest` security model. AI Runtime must durably persist a tenant-scoped deletion tombstone (`task_id`, `org_id`, `brand_id`) for every discovered task (including `PENDING`, `RUNNING`, `CANCELLING`, and historical terminal tasks) and return, for every discovered task, a consistent per-task result from the same synchronization mechanism used by execution admission:
    - `task_id`
    - Whether an execution attempt had already been admitted before the fence won synchronization.
    - The corresponding admitted `attempt_id` values (and runtime execution identifiers if required).
    - Whether each admitted attempt is queued/not yet started or already running, where that distinction is available.
    An attempt admitted before the fence must not disappear from the response merely because its first callback has not yet updated Core from `PENDING` to `RUNNING`. Retries must return equivalent durable fencing/admission information (or provide an idempotent retrieval path) without losing the admitted-attempt set after the first fence response. If AI Runtime cannot establish or verify the complete admitted-attempt set, fencing must not report successful completion.
  - **Atomic Serialization Between Execution Admission and Deletion Fencing:**
    - `POST /internal/v1/tasks/fence` and execution admission/resume (`POST /internal/v1/tasks/execute`) must serialize against one another using the **same per-task synchronization mechanism**:
      - **Admission wins first:** If execution admission completes before fencing, the execution is treated as an already-admitted active execution (reported in the fence response even if Core still sees `PENDING`) and must be handled by the cancellation workflow and terminal-state verification.
      - **Fencing wins first:** If deletion fencing completes first, any later or delayed `POST /internal/v1/tasks/execute` request must be rejected without starting execution, resuming a workflow, or creating checkpoints—even if its `TaskEnvelope` was valid when originally issued.
    - A task-level deletion tombstone is **permanent** for that deleted task identity: a worker restart, retry, previously valid `TaskEnvelope`, delayed `TASK_DISPATCHED` delivery, or higher attempt/fencing generation can never override or clear a deletion tombstone.
  - **Task Classification & Core State Handling After Early Fencing:**
    - **`PENDING` with no admitted attempt:** Core may transition directly `PENDING → CANCELLED` and suppress its still-`PENDING` `TASK_DISPATCHED` outbox row as a superseded/no-op (`PUBLISHED`).
    - **`PENDING` with an admitted attempt:** Core must **not** transition directly to `CANCELLED`. Core transitions `PENDING → CANCELLING` (valid transition when AI Runtime confirms an admitted attempt before the first `RUNNING` callback arrives), requests cancellation for every admitted attempt, and waits for authoritative Core terminal-state verification.
    - **`RUNNING` / `CANCELLING` with admitted attempts:** Request cancellation for every admitted attempt and verify the resulting Core terminal state.
    - **Already-terminal tasks (`PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`):** Preserve their terminal state; they still require deletion fencing and checkpoint cleanup.
  - **Cancellation Scope Across All Admitted Executions (Explicitly Attempt-Scoped):**
    - The coordinator must track the complete set of admitted `(task_id, attempt_id)` pairs returned by AI Runtime's fencing response and request cancellation for **every** admitted `attempt_id`, regardless of whether Core currently records the task as `PENDING`, `RUNNING`, `CANCELLING`, or even already terminal (e.g., when a newer attempt completed the Core task while an older admitted attempt is still running).
    - `POST /internal/v1/tasks/{task_id}/cancel` must unambiguously support cancelling each specific admitted `attempt_id` (via explicit `attempt_id` / `attempt_ids` in the request payload or an attempt-scoped operation), so multiple admitted attempts on one task can be cancelled individually and idempotently. Repeated cancellation requests for a `(task_id, attempt_id)` are idempotent.
    - Cancellation must handle both (a) **queued/not-yet-started** admitted attempts (atomically transitioning them to a durable never-started/cancelled state under per-attempt synchronization before execution can begin) and (b) **already-running** attempts (requesting the execution to stop).
    - Cancellation acknowledgements (`202 Accepted`) are not proof of process termination, and blocking checkpoint writes does not automatically stop an already-admitted process or its other execution activity.
  - **Atomic `QUEUED → RUNNING` Worker Start Invariant (Closing the `QUEUED → RUNNING` Race):**
    - Every AI Runtime worker must atomically transition an attempt from `QUEUED` to `RUNNING` under the **same per-attempt synchronization mechanism** used by execution admission, deletion fencing, and cancellation **before** any task execution code begins. A worker must never start execution based on a previously read or cached `QUEUED` state.
    - The synchronization winner determines **exactly one** valid outcome, with zero window where an attempt can be reported `NEVER_STARTED` while execution can still start:
      - **Cancellation/fencing wins first:** The attempt transitions durably to `NEVER_STARTED`, and all workers must reject any subsequent execution-start attempt. Worker restart, retry, delayed queue delivery, or stale worker state can never override `NEVER_STARTED` or a deletion tombstone.
      - **Worker start wins first:** The attempt transitions durably to `RUNNING` and **must** undergo actual execution termination verification; it can never be reported as `NEVER_STARTED`.
  - **Authoritative Per-Attempt Termination & `TERMINATED` Definition (Launch Prerequisite):**
    - AI Runtime must durably record attempt lifecycle state in `ai_runtime` (surviving worker restarts and retries) and establish one of two definitive outcomes for every admitted `(task_id, attempt_id)`:
      1. **`NEVER_STARTED`:** The queued attempt was atomically fenced/cancelled under per-attempt synchronization before any execution code began and is durably prevented from starting.
      2. **`TERMINATED`:** The specific attempt's execution has **actually ended** (its runtime execution has definitively exited/stopped) and cannot continue executing task work.
    - **Prohibited Termination Proofs:** The durable attempt record must **not** be marked `TERMINATED` merely because cancellation was requested (`202 Accepted`), a worker lease expired, a worker stopped reporting heartbeats, a Core callback was received, Core task status became terminal, or checkpoint writes were blocked.
    - **Stale-Worker Prevention:** Because every worker claim/start must atomically transition `QUEUED → RUNNING` under per-attempt synchronization, a restarted, delayed, or stale worker can never start or restart an attempt recorded as `NEVER_STARTED` or `TERMINATED`. Only confirmed exit of the active attempt execution may record `TERMINATED` (unresolved runtime-specific execution-exit mechanics remain a launch prerequisite in §18).
  - **Authoritative Attempt-Verification Contract (`GET /internal/v1/tasks/{task_id}/attempts/{attempt_id}/status`):**
    - **Method & Path:** Internal read endpoint `GET /internal/v1/tasks/{task_id}/attempts/{attempt_id}/status`.
    - **Enforceable Tenant Authorization & Ownership Validation:**
      - AI Runtime must validate the authenticated Core service identity (`X-Service-Auth`). A shared service credential alone does **not** establish tenant-specific authorization.
      - The request must carry a trusted, Core-established tenant authorization context (cryptographically integrity-protected claims for `org_id`, `brand_id`, and `task_id` inside the short-lived signed `X-Service-Auth` token or an accompanying Core-signed authorization/deletion context). Caller-supplied, unsigned tenant IDs must **never** establish authorization.
      - AI Runtime derives the attempt's actual `(org_id, brand_id)` from its persisted `ai_runtime` records, compares it against that trusted authorization context, and verifies that `attempt_id` belongs to `task_id` and that both belong to the authorized `(org_id, brand_id)`. Cross-tenant access fails closed (`404 Not Found` for cross-tenant concealment or `403 Forbidden` on unauthorized scope).
    - **Read Consistency & Recovery:** Returns the **durable, committed** lifecycle state from `ai_runtime` for the exact `(task_id, attempt_id)` pair—never stale in-memory worker state, and never inferring a terminal result from lease expiry, heartbeat absence, cancellation acknowledgement, Core task status, or checkpoint-write rejection. Supports repeated polling and recovery across AI Runtime worker and Core coordinator restarts.
    - **Concrete Response Contract (`200 OK`):**
      ```json
      {
        "task_id": "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
        "attempt_id": "a1a1a1a1-a1a1-4a1a-8a1a-a1a1a1a1a1a1",
        "org_id": "11111111-1111-4111-8111-111111111111",
        "brand_id": "22222222-2222-4222-8222-222222222222",
        "attempt_status": "TERMINATED",
        "is_terminal_for_deletion": true,
        "updated_at": "2026-12-05T17:41:12Z"
      }
      ```
    - **Established `attempt_status` Values (Only `NEVER_STARTED` and `TERMINATED` Permit Deletion to Proceed):**
      - `QUEUED` (`is_terminal_for_deletion: false`): Admitted by AI Runtime and awaiting atomic worker claim (`QUEUED → RUNNING`).
      - `RUNNING` (`is_terminal_for_deletion: false`): Worker atomically claimed/started execution; execution is active.
      - `CANCELLING` (`is_terminal_for_deletion: false`): Cancellation was requested for a running attempt, and execution exit is not yet confirmed.
      - `NEVER_STARTED` (`is_terminal_for_deletion: true`): Atomically fenced/cancelled before execution began and durably prevented from starting.
      - `TERMINATED` (`is_terminal_for_deletion: true`): Execution has actually exited/stopped and cannot continue task work.
    - **Coordinator Response Validation (Before Accepting `200 OK` as Evidence):**
      - Core must verify that: (1) `task_id` matches the requested task, (2) `attempt_id` matches the requested attempt, (3) `org_id` and `brand_id` match the authoritative Core task ownership and the immutable deletion scope, (4) `attempt_status` is one of the five defined statuses, and (5) `is_terminal_for_deletion` is consistent (`true` **only** for `NEVER_STARTED` or `TERMINATED`; `false` for `QUEUED`, `RUNNING`, `CANCELLING`).
      - Missing fields, mismatched identifiers or tenant scope, unknown statuses, or contradictory `is_terminal_for_deletion` flags are treated as **invalid/unverified evidence**—never permitting checkpoint purge or deletion completion.
    - **HTTP Error & Invalid-Response Classification (Fail Closed):**
      - `401` / `403`: Authentication or authorization failure (non-retryable); fail closed and transition immediately to `DEAD_LETTERED` for operator investigation. Never interpret as termination evidence.
      - `404`: Missing/unknown task or attempt (or not yet durably available); fail closed and retry with bounded exponential backoff and jitter, then transition to `DEAD_LETTERED` if unresolved after `max_delivery_attempts`. Never interpret as termination evidence.
      - `429`, `5xx`, `503`, `504`, network timeout: Transient failure; retry with bounded exponential backoff and jitter, then transition to `DEAD_LETTERED` after `max_delivery_attempts`.
      - Malformed or contradictory `200 OK` response: Invalid/unverified evidence; fail closed (`IN_PROGRESS`), retry with bounded backoff up to `max_delivery_attempts`, and transition to `DEAD_LETTERED` with an operational alert if persistent. Never treat as a terminal outcome.
  - **Four Distinct Guarantees Required Before Deletion Completion:**
    1. **Task fencing:** No new execution admission or workflow resume (`POST /internal/v1/tasks/fence`).
    2. **Per-attempt termination:** Every previously admitted `(task_id, attempt_id)` execution is authoritatively confirmed `NEVER_STARTED` or `TERMINATED` via `GET /internal/v1/tasks/{task_id}/attempts/{attempt_id}/status`.
    3. **Core task terminal state:** Authoritative business lifecycle completion (`CANCELLED`, `COMPLETED`, `PARTIAL`, or `FAILED`).
    4. **Checkpoint purge:** Persisted AI execution state is deleted (`POST /internal/v1/checkpoints/purge`) while permanent tombstones remain.
  - **Authoritative 9-Step Deletion Coordinator Sequence:**
    1. Deletion initiation commits the target resource's non-active state (`OFFBOARDING` / `ARCHIVED` / `DISCONNECTED`) and inserts `deletion_requests` + deletion outbox event(s) under the parent-row locking invariant.
    2. Coordinator performs fresh post-commit discovery of **all** affected tasks (`PENDING`, `RUNNING`, `CANCELLING`, and historical terminal tasks).
    3. AI Runtime durably fences every discovered task (`POST /internal/v1/tasks/fence`) and returns the complete set of `(task_id, attempt_id)` pairs admitted before fencing.
    4. Coordinator classifies discovered tasks using both Core task state and the authoritative admitted-attempt set returned by AI Runtime.
    5. Core directly transitions only `PENDING` tasks with **no** admitted attempts to `CANCELLED` and suppresses their still-`PENDING` `TASK_DISPATCHED` outbox rows (`PUBLISHED`). `PENDING` tasks **with** admitted attempts transition to `CANCELLING`.
    6. Coordinator requests attempt-scoped cancellation for **every** admitted `(task_id, attempt_id)`—including attempts whose Core task was `PENDING` or already terminal—covering both queued/not-yet-started and already-running attempts.
    7. Coordinator polls `GET /internal/v1/tasks/{task_id}/attempts/{attempt_id}/status` and Core task state to verify **both** separate guarantees: (a) every admitted `(task_id, attempt_id)` is confirmed `NEVER_STARTED` or `TERMINATED`, **and** (b) every discovered task has reached an authoritative Core terminal state (`CANCELLED`, `COMPLETED`, `PARTIAL`, or `FAILED`).
    8. Only after all per-attempt verification and Core task-terminal confirmations succeed, AI Runtime deletes existing checkpoints (`POST /internal/v1/checkpoints/purge`) for the immutable deletion scope while retaining durable deletion tombstones.
    9. Core marks `deletion_requests.status = 'COMPLETED'` **only** after fencing, per-attempt termination, Core terminal states, and checkpoint purge are all confirmed.
  - **Fail-Closed Guarantee:** If admitted-attempt information, any individual attempt's termination/never-started outcome (missing, unknown, or contradictory), Core terminal state, AI Runtime fencing, or checkpoint purge cannot be confirmed, Core must fail closed (`IN_PROGRESS`, retry/backoff or `DEAD_LETTERED`)—never treating Core status changes, task-level terminal states, or `PUBLISHED` outbox rows alone as proof that older admitted attempts have stopped.
  - **Durable AI Runtime Checkpoint & Mutation Gate:**
    1. Each execution attempt carries an authorized `attempt_id` and fencing generation/token.
    2. The tenant-scoped checkpoint adapter validates the task's deletion tombstone and attempt generation on **every checkpoint mutation** (create, update, write, and resume-related persistence). Higher attempt/fencing generations supersede older attempts, while a task-level deletion tombstone rejects all attempts permanently.
    3. Fencing/purge participates in the same per-task synchronization mechanism as checkpoint mutations, waits for already-running checkpoint mutations to finish or abort, and retains tombstones across retries, worker restarts, and after checkpoint deletion so delayed or partitioned workers can never recreate deleted data.
- **Task State Machine & Callback Sequence Validation:**
  - Core owns the exact 7-state lifecycle: `PENDING`, `RUNNING`, `CANCELLING` (non-terminal), and terminal states `PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`. No additional task states exist.
  - `PENDING → CANCELLING` is a valid transition when AI Runtime's fencing response confirms that an execution attempt was admitted before Core received the first `RUNNING` callback.
  - `PARTIAL` is a **terminal** task status when execution ends with usable but incomplete output; Core distinguishes an AI Runtime `PARTIAL` callback (`report_type: "PARTIAL"`) from Core's authoritative transition of `tasks.status` to `PARTIAL`.
  - `TASK_TERMINAL_STATE_REACHED` is emitted **once**, only when Core commits a terminal state (`PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`).
  - Core enforces callback `sequence_number` monotonicity per `(task_id, attempt_id)`. Stale `attempt_id` callbacks are rejected (`409 Conflict`) and never mutate task state.

---

## 11. Idempotency and Duplicate Delivery Handling

Because outbox delivery is **at-least-once**, every hop enforces deterministic deduplication:

- **Outbox Insertion:** `transactional_outbox.idempotency_key` has a `UNIQUE` constraint, preventing duplicate outbox rows for the same business event.
- **Core → AI Runtime (`POST /internal/v1/tasks/execute`):** Deduplicated by `(task_id, attempt_id)`. Replaying the same attempt returns `202 Accepted` without spawning a second LangGraph execution; attempt fencing ensures a higher `attempt_id`/fencing generation supersedes stale attempts, while a permanent task deletion tombstone rejects all attempts.
- **Core → AI Runtime (`POST /internal/v1/tasks/fence` & `POST /internal/v1/checkpoints/purge`):** Idempotent and deduplicated by `deletion_id` bound to the canonical payload hash (`deletion_scope`, `org_id`, `brand_id`, `connection_id`, canonicalized `task_ids`) with Core-signed `deletion_manifest`. Task fencing in `ai_runtime` is idempotent and tenant-scoped (`task_id`, `org_id`, `brand_id`): retries preserve existing deletion tombstones, return equivalent durable admitted-attempt information without losing the admitted-attempt set, never reopen execution admission, and never recreate purged checkpoints. Same `deletion_id` + different hash returns `409 Conflict`.
- **Core → AI Runtime (`POST /internal/v1/tasks/{task_id}/cancel` & `GET .../attempts/{attempt_id}/status`):** Cancel is attempt-scoped (`attempt_id` / `attempt_ids`) and idempotent; repeated cancellation requests for `(task_id, attempt_id)` return current state without error, and a queued attempt cancelled before start remains durably `NEVER_STARTED`. `GET /internal/v1/tasks/{task_id}/attempts/{attempt_id}/status` is read-only, idempotent, and safe for repeated polling across worker and coordinator restarts.
- **AI Runtime → Core (`POST /internal/v1/tasks/{task_id}/events`):** Deduplicated by `(task_id, attempt_id, event_id)` and `Idempotency-Key`, preventing duplicate `creative_versions` or double-charged `cost_ledger_entries`.
- **S3 Object Purge:** Naturally idempotent (`already_absent` objects succeed cleanly).

---

## 12. Outbox Publishing and Transaction Boundaries

1. **Single ACID Transaction (With Hierarchy Locking):** Core Backend acquires the required parent-row locks (`organization → brand → platform_connection`, §10), validates resource state, mutates authoritative business tables (`tasks`, `campaigns`, `temporary_watches`, `deletion_requests`, `platform_connections`), and inserts the `transactional_outbox` row (`status = 'PENDING'`) in one PostgreSQL transaction.
2. **No Network I/O Inside DB Transactions:** Outbox workers never hold a database transaction open while calling AI Runtime, S3, or external APIs.
3. **Two-Phase Claim & Lease (`SKIP LOCKED`):**
   - Worker claims due rows (`status = 'PENDING' AND (next_retry_at IS NULL OR next_retry_at <= NOW())`) with `FOR UPDATE SKIP LOCKED`, updates `status = 'IN_FLIGHT'`, sets `locked_by` and `locked_until = NOW() + lease_duration`, and commits.
   - **Pre-Dispatch Eligibility Verification (Optimization & Defense-in-Depth):** Immediately before dispatching `TASK_DISPATCHED` to AI Runtime, Core's outbox worker verifies in PostgreSQL that (a) the task is still eligible under its authoritative lifecycle state (`tasks.status = 'PENDING'` or the active non-terminal attempt—not `CANCELLING`, `CANCELLED`, `COMPLETED`, `PARTIAL`, `FAILED`, or deletion-blocked), and (b) all referenced resources (`organizations`, `brands`, and any `platform_connections`) remain `ACTIVE` and not disconnecting/deleting. If ineligible, the worker **must not** call AI Runtime and transitions the outbox row to `PUBLISHED` (`published_at = NOW()`) as a superseded/no-op delivery under the existing outbox status contract. **Correctness Boundary:** Because the DB check and HTTP dispatch are not atomic, this check is an optimization and defense-in-depth—not the final correctness boundary. The durable AI Runtime fence (`POST /internal/v1/tasks/fence`) is the boundary that rejects an in-flight dispatch arriving after fencing, while any dispatch admitted before fencing enters active cancellation and Core terminal-state verification.
   - For deletion coordinators, the worker executes the 9-step coordinator sequence (§10): post-commit discovery, early `POST /internal/v1/tasks/fence` returning all admitted `(task_id, attempt_id)` pairs, classification (`PENDING` without admitted attempts → `CANCELLED` + outbox suppression; `PENDING` with admitted attempts → `CANCELLING`), attempt-scoped cancellation for every admitted `attempt_id`, verification of **both** authoritative per-attempt termination (`NEVER_STARTED` or `TERMINATED` via `GET /internal/v1/tasks/{task_id}/attempts/{attempt_id}/status`) and Core task terminal states, and `POST /internal/v1/checkpoints/purge` before transitioning the outbox row to `PUBLISHED`.

---

## 13. Retry Policies, Backoff and Dead-Letter Handling

- **Transient Failures & Unverified Outcomes (Retryable):** Network timeouts, `429`, `5xx` (`502`, `503`, `504`), `PARTIAL_FAILURE` on `/checkpoints/purge`, AI Runtime unavailability, incomplete/unverified admitted-attempt sets on `/tasks/fence`, `404` (missing/unknown or not-yet-durable task/attempt) or non-terminal (`QUEUED`/`RUNNING`/`CANCELLING`) or malformed/contradictory `200 OK` responses on `GET /internal/v1/tasks/{task_id}/attempts/{attempt_id}/status`, tasks not yet confirmed in a Core terminal state, or any task whose AI Runtime fence cannot be confirmed increment `delivery_attempts`, reset `status = 'PENDING'`, and set `next_retry_at` using **bounded exponential backoff with jitter**, transitioning to **`DEAD_LETTERED`** if unresolved after `max_delivery_attempts`. For deletion coordinators, `deletion_requests.status` remains `IN_PROGRESS` (never `COMPLETED`)—failing closed until AI Runtime fencing, attempt-scoped cancellation, authoritative per-attempt termination, Core terminal states, and checkpoint purge are all verified.
- **Expired Lease Recovery:** If a worker crashes mid-flight, recovery workers poll `status = 'IN_FLIGHT' AND locked_until < NOW()` using `FOR UPDATE SKIP LOCKED`, increment `delivery_attempts`, and either reschedule (`PENDING`) or dead-letter.
- **Non-Retryable Failures (Immediate `DEAD_LETTERED`):** `400`, `401`, `403` (authentication or tenant-authorization failure), `422` (`VALIDATION_FAILED` on purge, missing `task_ids`, mismatched manifest), or exhausted `max_delivery_attempts` transition the row immediately to **`DEAD_LETTERED`** with `dead_letter_reason` populated and emit an operational alert for operator investigation. Never interpret `401`, `403`, `404`, timeouts, `5xx`, or malformed `200 OK` responses as termination evidence.
- **No Silent Drops:** `DEAD_LETTERED` events remain queryable in `transactional_outbox` for operator diagnosis and controlled replay.

---

## 14. Replay, Recovery and Event Retention

- **Dead-Letter Replay:** After fixing the root cause (e.g., refreshed `deletion_manifest`, restored AI Runtime availability), operators/admin tooling reset `DEAD_LETTERED` rows to `PENDING` (`delivery_attempts = 0`, `next_retry_at = NOW()`), preserving the original `idempotency_key` and payload. Resetting a dead-lettered row **never** bypasses downstream idempotency checks (`(task_id, attempt_id)`, `deletion_id` + payload hash, or Core state-transition guards) and never repeats already-completed side effects.
- **PITR & Deletion Tombstone Replay:** Per `DATABASE_DESIGN.md` (§17), after PostgreSQL Point-in-Time Recovery, Core replays the immutable `deletion_requests` log before reopening traffic so deleted tenant/connection data and checkpoints are never resurrected.
- **Retention & Archival:** `PUBLISHED` outbox rows are retained for an operational audit/troubleshooting window (configurable policy, e.g., 30 days) before archival/pruning; `DEAD_LETTERED` rows are never auto-pruned while unresolved.

---

## 15. Security, Sensitive Data and Payload Minimization

1. **Zero Credentials in Events:** OAuth access/refresh tokens, API keys, `encrypted_credentials`, and pre-signed S3 `PUT`/`GET` URLs **must never** be stored in `transactional_outbox.payload_jsonb` (upload grants are generated on demand at dispatch time inside the `TaskEnvelope`).
2. **Untrusted Content Isolation:** Outbox events never embed raw untrusted external social post bodies; they carry `task_id`, `observation_id`, or `connection_id` references so AI Runtime fetches sanitized, `is_untrusted = true` context via scoped Core APIs.
3. **Cryptographic Deletion Authorization & Durable Fencing:** `CONNECTION_DATA_PURGE` workers must generate a Core-signed `deletion_manifest` (`Ed25519` / allowlisted `key_id` pinned to a single algorithm) when calling `POST /internal/v1/checkpoints/purge`. AI Runtime enforces tenant-scoped (`task_id`, `org_id`, `brand_id`) task fencing and attempt-generation validation on every checkpoint mutation so stale, cancelled, or deleted-task executions cannot recreate purged state.
4. **PII Minimization:** Event payloads carry opaque UUIDs (`org_id`, `brand_id`, `task_id`), never user emails or plaintext names unless strictly required and redacted in logs.

---

## 16. Observability, Correlation and Tracing

- **Trace Propagation:** Every outbox row persists `correlation_id` and `causation_id`. Workers inject `X-Correlation-Id` and W3C `traceparent` headers on every downstream internal HTTP call (`POST /internal/v1/tasks/execute`, `/tasks/fence`, `/cancel`, `GET .../attempts/{attempt_id}/status`, `/checkpoints/purge`).
- **Key Outbox Metrics (OpenTelemetry — Bounded Cardinality Only):**
  - Metrics **must not** include `org_id`, `brand_id`, `event_id`, `task_id`, or `aggregate_id` as labels.
  - Use bounded dimensions (`event_type`, `status`, `consumer`, `failure_category`):
    - `outbox.pending.count` (by `event_type`, `status`) and `outbox.oldest_pending.age_seconds` (by `event_type`).
    - `outbox.inflight.expired_leases.count` (by `event_type`, `consumer`).
    - `outbox.delivery.attempts` and `outbox.dead_lettered.count` (by `event_type`, `consumer`, `failure_category`).
    - `outbox.deletion.unverified_attempts.count` (by `event_type`, `failure_category`).
- **Structured Logs & Traces:** Access-controlled JSON logs and distributed traces include `event_id`, `event_type`, `org_id`, `brand_id`, `aggregate_type`, `aggregate_id`, `attempt_id`, `attempt_outcome`, `correlation_id`, and `delivery_attempts`, with PII and secrets redacted.

---

## 17. Event Lifecycle Diagrams for Important Workflows

### Lifecycle 1: Task Dispatch, Execution, Callback & Terminal State Transition

```mermaid
sequenceDiagram
    participant CoreAPI as Core Backend
    participant Outbox as PostgreSQL transactional_outbox
    participant Worker as Outbox Worker
    participant AI as AI Runtime
    participant Ckpt as ai_runtime State & Fence

    CoreAPI->>Outbox: ACID TX (FOR SHARE org->brand->conn): Insert task (PENDING) + attempt 1 + TASK_DISPATCHED
    Worker->>Outbox: Claim TASK_DISPATCHED (SKIP LOCKED -> IN_FLIGHT)
    Worker->>CoreAPI: Pre-dispatch eligibility check (defense-in-depth: task & resources ACTIVE)
    alt Task cancelled/terminal or resource ineligible
        Worker->>Outbox: Skip AI Runtime call; mark TASK_DISPATCHED = PUBLISHED (superseded/no-op)
    else Passed pre-dispatch check (dispatch may race with concurrent deletion)
        Worker->>AI: POST /internal/v1/tasks/execute (TaskEnvelope + attempt_id + fencing_generation)
        AI->>Ckpt: Serialize per-task: check durable deletion tombstone & fencing_generation
        alt Fence won race (task already fenced) or stale generation
            Ckpt-->>AI: Rejected (fenced / stale)
            AI-->>Worker: Reject execution/resume (do not start or create checkpoints)
        else Admission won race (not fenced and current generation)
            Ckpt-->>AI: Durably record admitted attempt_id (QUEUED; Core may still show PENDING)
            AI-->>Worker: 202 Accepted
            Worker->>Outbox: Mark TASK_DISPATCHED = PUBLISHED
            AI->>Ckpt: Worker claim/start: atomic QUEUED -> RUNNING under per-attempt sync (before any execution code)
            alt Cancellation/fencing won race (attempt already NEVER_STARTED or fenced)
                Ckpt-->>AI: Rejected (NEVER_STARTED; worker must not execute)
            else Worker start won race (durably RUNNING)
                Ckpt-->>AI: Transitioned to RUNNING (must undergo real termination verification)
                AI->>Ckpt: Write checkpoint (authorized only if task not fenced AND fencing_generation == current)
                Ckpt-->>AI: Accepted (or Rejected if task fenced / stale attempt)
                AI->>CoreAPI: POST /internal/v1/tasks/{id}/events (attempt_id=1, seq=1, PROGRESS)
                CoreAPI-->>AI: 200 OK (Core validates attempt_id & seq)
                AI->>CoreAPI: POST /internal/v1/tasks/{id}/events (attempt_id=1, seq=2, report_type=PARTIAL + usage)
                CoreAPI->>Outbox: ACID TX: Persist outputs + CostLedger + Task=PARTIAL (terminal) + TASK_TERMINAL_STATE_REACHED (once)
                CoreAPI-->>AI: 200 OK (stale/subsequent callbacks rejected 409)
                AI->>Ckpt: Record attempt_id = TERMINATED only after execution has actually exited
                Note over Ckpt: Older admitted attempts remain tracked individually until definitively TERMINATED
            end
        end
    end
```

### Lifecycle 2: Connection-Scoped Deletion, Cancellation Verification & Checkpoint Purge

```mermaid
sequenceDiagram
    participant User as Org Admin
    participant Core as Core Backend
    participant Outbox as transactional_outbox
    participant Coordinator as Deletion Coordinator
    participant AI as AI Runtime
    participant Ckpt as ai_runtime State & Fence

    User->>Core: POST /api/v1/orgs/{org}/deletions (CONNECTION)
    Core->>Outbox: ACID TX (FOR SHARE org->brand, FOR UPDATE conn): conn=DISCONNECTED + deletion_requests=PENDING + CONNECTION_DISCONNECTED + CONNECTION_DATA_PURGE
    Note over Core: Concurrent/subsequent task creation waits on lock, observes DISCONNECTED, and aborts
    Coordinator->>Core: Ensure credentials purged, cursors halted, tenant_observations deleted
    Coordinator->>Core: Post-commit discovery of ALL affected tasks (PENDING, RUNNING, CANCELLING, historical)
    Coordinator->>AI: 1. Early fence: POST /internal/v1/tasks/fence (all discovered task_ids + signed deletion_manifest)
    AI->>Ckpt: Serialize per-task against admission/writes -> persist tombstones & read all admitted (task_id, attempt_id)
    alt AI Runtime unavailable or fencing/admitted-attempt set unverified
        Coordinator->>Core: Keep deletion_requests=IN_PROGRESS, retry/backoff or DEAD_LETTERED (fail closed)
    else All discovered tasks durably fenced
        AI-->>Coordinator: 200 OK (fenced + complete admitted (task_id, attempt_id) set & queued/running status)
        Coordinator->>Core: PENDING with no admitted attempts -> CANCELLED + suppress still-PENDING TASK_DISPATCHED as no-op
        Coordinator->>Core: PENDING with admitted attempts -> CANCELLING
        Coordinator->>AI: 2. Attempt-scoped cancel for EVERY admitted (task_id, attempt_id) (queued -> NEVER_STARTED; running -> stop)
        AI-->>Coordinator: 202 Accepted (ack only; NOT proof of termination)
        Coordinator->>AI: 3a. Poll GET /internal/v1/tasks/{id}/attempts/{attempt_id}/status for EVERY admitted attempt
        AI-->>Coordinator: Status: QUEUED|RUNNING|CANCELLING (non-terminal) OR NEVER_STARTED|TERMINATED (terminal)
        Coordinator->>Core: 3b. Verify Core terminal state for ALL discovered tasks (CANCELLED|COMPLETED|PARTIAL|FAILED)
        alt Any attempt non-terminal/unverified OR any Core task non-terminal
            Coordinator->>Core: Keep deletion_requests=IN_PROGRESS, retry/backoff or DEAD_LETTERED (fail closed)
        else All attempts NEVER_STARTED|TERMINATED AND all Core tasks terminal
            Coordinator->>AI: 4. POST /internal/v1/checkpoints/purge (task_ids + signed deletion_manifest)
            AI->>Ckpt: Delete existing checkpoints (durable tombstones retained)
            AI-->>Coordinator: 200 OK (status: COMPLETED, deleted_count, already_absent_count)
            Coordinator->>Core: Mark deletion_requests = COMPLETED
            Coordinator->>Outbox: Mark CONNECTION_DATA_PURGE = PUBLISHED
        end
    end
```

---

## 18. Open Decisions, Risks and Future Evolution

| Item | Type | Description & Impact | Resolution Trigger / Next Step |
| :--- | :--- | :--- | :--- |
| **1. Task-to-Connection Persisted Association (Launch Prerequisite)** | Open Requirement | Reliable `CONNECTION_DATA_PURGE` requires identifying all active and historical affected tasks without unbounded JSONB scans (`API_CONTRACTS.md` §18.8). | Add `task_resource_links` or nullable `source_connection_id` to `tasks` in `DATABASE_DESIGN.md` before launch. |
| **2. Durable AI Runtime Early Task Fencing, Per-Attempt Lifecycle & Verification (Launch Prerequisite)** | Open Requirement | Neither `DATABASE_DESIGN.md`, `API_CONTRACTS.md`, nor `SYSTEM_ARCHITECTURE.md` yet specifies `POST /internal/v1/tasks/fence` (returning per-task admitted `attempt_id`s), `GET /internal/v1/tasks/{task_id}/attempts/{attempt_id}/status`, durable `ai_runtime` task-fencing tombstones and per-attempt lifecycle state (`QUEUED` / `RUNNING` / `CANCELLING` / `NEVER_STARTED` / `TERMINATED`), atomic `QUEUED → RUNNING` worker claim/start synchronization, runtime execution-exit confirmation mechanics for `TERMINATED`, attempt-scoped `/cancel`, atomic per-task serialization between fencing and `/tasks/execute`, or attempt-generation validation on every checkpoint mutation. | Align `DATABASE_DESIGN.md` (`ai_runtime` fencing tombstones & per-attempt lifecycle persistence), `API_CONTRACTS.md` (`POST /internal/v1/tasks/fence`, `GET .../attempts/{attempt_id}/status`, attempt-scoped `/cancel`, `PENDING → CANCELLING`, fencing generation in `TaskEnvelope`, and `/checkpoints/purge`), and `SYSTEM_ARCHITECTURE.md` before implementation. |
| **3. Parent-Row Locking Invariant for Admission vs. Deletion (Launch Prerequisite)** | Open Requirement | Without consistent `FOR SHARE` (task creation) / `FOR UPDATE` (deletion initiation) hierarchy locking (`organization → brand → platform_connection`), concurrent task creation under `READ COMMITTED` could escape deletion discovery. | Align `DATABASE_DESIGN.md` and `API_CONTRACTS.md` transactional admission rules before implementation. |
| **4. Proposed Events vs. Direct Task Enqueueing** | Open Decision | Proposed events (`TREND_CLUSTERS_UPDATED`, `BRAND_RELEVANCE_SCORED`, `STRATEGY_APPROVED`, `CREATIVE_APPROVAL_DECIDED`, `CAMPAIGN_LEARNING_VALIDATED`, `COMPETITOR_OBSERVATION_DETECTED`, `ORG_BUDGET_ALERT`) can be adopted as outbox events using existing aggregate types (`TASK`, `CAMPAIGN`, `ORGANIZATION`) or handled via direct `TASK` + `TASK_DISPATCHED` creation in the same Core transaction. | Finalize per workflow based on fan-out needs during implementation. |
| **5. Outbox Polling Load vs. Apache Kafka** | Risk / Evolution | High-frequency polling on PostgreSQL `transactional_outbox` can add CPU load at high event rates. | Mitigate with partial indexes and adaptive polling; adopt Kafka only when PostgreSQL polling saturates or multi-consumer replay is required (`TECH_STACK.md` §17). |
| **6. Dead-Letter Alerting & Replay Tooling** | Operational Risk | Exhausted `DEAD_LETTERED` events (especially `ORG_*`, `BRAND_DELETION`, `CONNECTION_DATA_PURGE`) block compliance deletion completion. | Define operator runbook and automated alerting SLOs before production launch. |
