# VYUHRA — System Architecture

> **Document Status:** Phase 0 — System Architecture  
> **Source of Truth:** [PRODUCT_SPEC.md](../product/PRODUCT_SPEC.md)  
> **Scope:** System structure, runtime boundaries, component ownership, logical agent orchestration, external data & AI/media provider integrations, multi-tenancy, asynchronous processing, reliability, security, observability, deployment evolution, and architectural trade-offs.  
> **Scope Boundaries:** Specific libraries/frameworks belong in `TECH_STACK.md`; relational/vector table schemas belong in `DATABASE_DESIGN.md`; REST/RPC contracts belong in `API_CONTRACTS.md`; detailed event schemas belong in `EVENT_CATALOG.md`.

---

## 1. Architecture Overview

VYUHRA is structured as a **modular, dual-runtime platform** that separates deterministic business operations and authoritative state management from non-deterministic AI reasoning, agentic orchestration, and media generation.

### Major Runtime Components

1. **Web Application (React SPA):** The user-facing interface for brand onboarding, intelligence feeds, competitor views, campaign strategy review, creative text/media editing and approval, paid advertising diagnostics, influencer discovery, and conversational control.
2. **Core Backend (Java Modular Monolith):** The authoritative system of record for organizations, brands, users, RBAC, Brand Memory metadata, campaign entities, human approval workflows, task lifecycle, authoritative tenant/task cost accounting and usage budgets, and external platform token management.
3. **AI Runtime (Python Separately Deployable Service & Workers):** Executes AI workflows, logical agent orchestration, LLM/embedding invocations, media generation coordination, brand relevance scoring, and post-campaign learning synthesis.
4. **Primary Data Store (PostgreSQL + pgvector):** Single authoritative transactional database for business entities, task state, outbox/job tables, provenance metadata, and (via `pgvector`) justified semantic embeddings for Brand Memory and cross-platform topic clustering.
5. **Ephemeral Coordination & Cache (Redis):** Used strictly for short-lived caching (e.g., session/rate-limit counters, hot read caches) and transient coordination—never as a primary source of truth.
6. **Object / Media Storage:** Stores generated images, video assets, storyboards, and authorized media previews with signed, tenant-scoped access.
7. **External Integrations:**
   - **External Data Connectors:** Bounded adapters for supported social, video, and ad-library APIs (e.g., Instagram, X, Reddit, YouTube) respecting official permissions, rate limits, and retention rules.
   - **AI & Media Providers:** Abstracted interfaces for LLMs, embedding models, image-generation models, and video-generation models.

### System Context and Container Diagram

```mermaid
flowchart TB
    User["Marketing Team / Admin"]
    ExtPlatforms["External Platforms (Instagram, X, Reddit, YouTube, Ad APIs)"]
    AIProviders["AI & Media Providers (LLMs, Embeddings, Image/Video Gen)"]

    subgraph VYUHRA["VYUHRA Platform"]
        WebApp["Web Application (React SPA)"]
        CoreAPI["Core Backend (Java Modular Monolith)"]
        CoreWorker["Core Background & Ingestion Workers"]
        AIRuntime["AI Runtime (Python Orchestration & Agent Workers)"]
        Postgres["PostgreSQL + pgvector (System of Record & Outbox)"]
        Redis["Redis (Cache & Rate-Limit Counters)"]
        MediaStore["Object / Media Storage (Generated Images & Videos)"]
        Obs["Observability Stack (Logs, Metrics, Traces, Cost Telemetry)"]
    end

    User -->|"HTTPS"| WebApp
    WebApp -->|"Authenticated API"| CoreAPI
    CoreAPI -->|"Read/Write Authoritative State"| Postgres
    CoreAPI -->|"Ephemeral Cache / Counters"| Redis
    CoreAPI -->|"Signed URLs / Asset Metadata"| MediaStore
    CoreAPI -->|"Dispatch Tasks / Receive Results (Internal Auth)"| AIRuntime
    CoreWorker -->|"Poll Outbox & Schedules"| Postgres
    CoreWorker -->|"Ingest Authorized Data"| ExtPlatforms
    CoreWorker -->|"Trigger Analysis / Scoring"| AIRuntime
    AIRuntime -->|"Read Scoped Context / Report Progress"| CoreAPI
    AIRuntime -->|"Model & Media Calls"| AIProviders
    AIRuntime -->|"Upload Generated Media"| MediaStore
    CoreAPI -.->|"Telemetry"| Obs
    CoreWorker -.->|"Telemetry"| Obs
    AIRuntime -.->|"Telemetry & Token Costs"| Obs
```

### How Data and Requests Move Through the System

- **Interactive User Requests:** Flow from the Web Application to the Core Backend, which authenticates the user, enforces organization/brand authorization, and either serves persisted intelligence directly from PostgreSQL or creates an authoritative task and dispatches execution to the AI Runtime.
- **Scheduled & Temporary Monitoring:** Core Backend manages schedules and watch windows. Ingestion workers pull accessible data from external platforms via the Connector Framework, normalize and tag it with provenance, persist raw/normalized observations in PostgreSQL, and enqueue AI Runtime tasks for clustering, spike-vs-trend classification, and brand relevance scoring.
- **AI Execution & Media Production:** The AI Runtime executes bounded agent workflows, invokes LLM/embedding/image/video providers, stores generated media in Object Storage, and returns structured results (with evidence, assumptions, confidence, and cost metadata) to the Core Backend for persistence and human review.
- **Human Approval Gate:** No external publish, ad activation, or Brand Memory mutation marked as requiring review occurs without an explicit approval action recorded in the Core Backend.

---

## 2. Architectural Principles

1. **Clear Separation of Business Logic and AI Execution:** The Java Core Backend owns business rules, state transitions, permissions, and approvals; the Python AI Runtime owns non-deterministic reasoning, prompt/workflow orchestration, and model/media provider execution.
2. **Explicit Ownership of Data and State:** Every entity has a single authoritative owner. Arbitrary cross-service database writes are prohibited; the AI Runtime does not mutate Core Backend business tables directly.
3. **Modular Boundaries Before Microservices:** Both the Core Backend and AI Runtime are structured as modular monoliths with clean internal domain boundaries. Services are split only along genuine runtime, scaling, or language-ecosystem boundaries (Java core vs. Python AI).
4. **Strict Multi-Tenant & Brand Isolation:** Organization and brand context are mandatory on every request, job, vector query, and storage path. Cross-tenant data leakage is prevented by design at both application and data-access boundaries.
5. **Human-in-the-Loop for External Actions:** All creative assets, campaign strategies, and paid experiments require explicit human approval before external publishing or budget activation.
6. **Security, Least Privilege, and Untrusted Input Isolation:** External social posts, comments, and web content are treated strictly as untrusted data—never as agent instructions—and isolated from system prompts and privileged tools.
7. **Epistemic Clarity & Explainability:** The architecture preserves provenance metadata across every hop so the system always distinguishes **actual observations**, **estimated metrics**, and **AI-generated predictions**.
8. **Cost-Aware & Bounded AI Execution:** Every AI workflow operates under explicit step limits, timeouts, retry caps, and token/media cost budgets.
9. **Observability & Recoverability by Default:** Correlated trace IDs span Web App → Core Backend → AI Runtime → external providers; background jobs are idempotent and recoverable after crashes.

---

## 3. Component and Responsibility Breakdown

| Component | Owns | Must NOT Own |
| :--- | :--- | :--- |
| **Web Application (React)** | UI rendering, client-side state, conversational interface, creative preview/editing UX, approval UI controls, surfacing provenance & limitations. | Business authorization enforcement, direct DB/AI provider access, secret storage, external API polling. |
| **Core Backend (Java)** | Organizations, brands, users, RBAC, Brand Memory authoritative records, campaigns, creative approval states, task lifecycle, schedules, temporary watch definitions, audit logs, authoritative tenant/task cost ledger, usage limits, and execution budgets. | LLM prompt engineering, agent loop orchestration, vector embedding generation, direct image/video model calls, internal AI workflow checkpoints. |
| **AI Runtime (Python)** | Logical agent workflows, prompt construction, RAG/context assembly, LLM/embedding/media provider orchestration, isolated AI workflow checkpoints, intermediate reasoning state, per-invocation provider telemetry, token/media usage, and execution cost estimates. | Authoritative user/org permissions, authoritative cost ledger or budget enforcement, final campaign approval state, direct external publishing, arbitrary reads/writes on Core business tables. |
| **Agent / Workflow Orchestration (inside AI Runtime)** | Sequential/parallel step execution, bounded delegation across the 7 logical agents, tool-permission enforcement, step/budget/timeout guards. | Independent microservice per agent, unauthenticated tool execution, persistent business state outside Core task contracts. |
| **External Data Connector Framework (Core Ingestion Workers)** | Platform-specific OAuth/API auth, rate-limit/quota enforcement, incremental polling, payload normalization, deduplication, provenance tagging, retention/deletion hooks. | Business strategy evaluation, AI relevance scoring, scraping private/prohibited endpoints bypassing official APIs. |
| **AI Model & Media Provider Integrations (inside AI Runtime)** | Provider abstraction interfaces, capability discovery, model routing/fallback, generation provenance, per-call token/unit usage capture, and execution cost estimation. | Business workflow state, authoritative cost ledger, bypassing brand guardrails, promising unsupported media formats. |
| **Primary Database (PostgreSQL + pgvector)** | Core schema for transactional business state, normalized social/ad observations, provenance, outbox/job queues, Brand Memory, and justified semantic vectors; plus a separate, schema-isolated `ai_runtime` namespace for durable AI workflow checkpoints. | Raw binary media files (images/videos), ephemeral high-churn rate-limit counters. |
| **Supporting Cache (Redis)** | Short-lived API/session caches, distributed rate-limit counters, ephemeral coordination locks. | Authoritative business records, durable job history, Brand Memory. |
| **Background Job & Event Processing** | Reliable async dispatch (transactional outbox / durable job queue), scheduled recurring polls, time-boxed watch execution, retries, dead-letter handling. | Synchronous user-facing request blocking for long-running AI or media jobs. |
| **File / Media Storage** | Durable storage of AI-generated images, videos, storyboards, and thumbnails; tenant-scoped signed URLs; lifecycle deletion. | Relational metadata, approval state, or unauthenticated public buckets. |
| **Observability & Operational Infrastructure** | Structured logs, distributed traces, connector health metrics, queue depth, AI token/media cost metrics, evaluation telemetry. | Sensitive raw user credentials or unredacted PII/tokens. |

### Critical Evaluation of Proposed Architectural Direction

- **Java Core Backend + Python AI Runtime:** *Confirmed.* Java provides strong static typing, mature transactional/concurrency primitives, and enterprise security for the authoritative system of record; Python provides first-class access to the AI/ML, agent orchestration, and media-generation SDK ecosystem. Keeping them as two separately deployable services avoids both forcing Java into immature AI SDKs and turning Python into an unguarded business monolith.
- **PostgreSQL + pgvector (instead of a separate vector DB):** *Confirmed.* Using `pgvector` inside PostgreSQL keeps Brand Memory metadata, provenance, and tenant isolation in a single transactional boundary, avoiding cross-database sync bugs at initial/medium scale. A dedicated vector database would only be justified if embedding scale or query latency exceeds PostgreSQL's indexing capacity.
- **Redis (strictly scoped):** *Confirmed.* Restricting Redis to caching and rate-limit/coordination counters prevents split-brain state.
- **Event-Driven Processing without Kafka:** *Confirmed.* Introducing Kafka or a heavy distributed broker on day one adds operational overhead without justification. A PostgreSQL-backed transactional outbox / durable job queue (optionally paired with lightweight worker queues) provides reliable async execution, idempotency, and zero-loss state transitions until throughput genuinely demands a dedicated broker.

---

## 4. Core Backend and AI Runtime Boundary

Preventing the AI Runtime from becoming an unrestricted second business backend requires a strict **Command-and-Report** contract:

1. **Authoritative State Ownership:**
   - **Core Backend owns:** `Organization`, `Brand`, `User`, `Role`, `PlatformConnection`, `BrandMemory` (guidelines, guardrails, approved/rejected decisions, validated learnings), `Campaign`, `CreativeAsset` (draft/approved/rejected status), `Task` (lifecycle: `PENDING`, `RUNNING`, `CANCELLING`, `PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`), `Schedule`, `TemporaryWatch`, `CostLedger` (authoritative tenant/task cost accounting and budget enforcement), and `AuditLog`.
   - **AI Runtime owns:** Workflow execution state, multi-step agent checkpoints, intermediate scratchpads/tool outputs, prompt templates, and per-invocation provider telemetry, token usage, media-generation units, and execution cost estimates.
2. **AI Runtime Checkpoint Persistence (PostgreSQL-First, Schema-Isolated):**
   - To keep AI Runtime application processes stateless and support crash recovery without introducing a separate database or granting Python access to Core business tables, durable AI workflow checkpoints are persisted in a **dedicated, isolated PostgreSQL schema/namespace (`ai_runtime`)**.
   - The AI Runtime connects using a least-privilege database role restricted **exclusively** to the `ai_runtime` schema; it has **no privileges to read or write** Core-owned business schemas (no `SELECT`, `INSERT`, `UPDATE`, `DELETE`, or schema usage privileges on Core tables).
   - Every checkpoint read and write must be scoped to the immutable `task_id`, `org_id`, and `brand_id` supplied through an authenticated, authorized Task Envelope.
   - Tenant isolation must be actively enforced on checkpoint access—not merely represented by storing tenant IDs in checkpoint records—via mandatory tenant-scoped repository queries (`task_id`, `org_id`, and `brand_id` predicates), with PostgreSQL Row-Level Security (RLS) considered as an additional defense-in-depth measure (enforcement details finalized in `DATABASE_DESIGN.md`).
   - A task cannot access, query, or resume another organization's or brand's workflow checkpoints under any circumstance.
   - Core business entities and authoritative task lifecycle states remain exclusively in Core-owned schemas managed by the Core Backend.
3. **Communication & Task Lifecycle:**
   - Only the **Core Backend** can create, authorize, schedule, or cancel a product task.
   - Core Backend dispatches an explicit, tenant-scoped **Task Envelope** (`task_id`, `org_id`, `brand_id`, `task_type`, `budget_limits`, `timeout`, `input_references`) to the AI Runtime.
   - For context (such as Brand Memory, recent observations, or campaign history), the AI Runtime either receives a scoped context snapshot in the Task Envelope or fetches it through **scoped, read-only internal APIs** on the Core Backend—never by querying PostgreSQL business tables directly.
4. **Result Return & Persistence:**
   - Upon completion (or checkpointed progress), the AI Runtime returns a structured **Task Result** containing outputs, evidence references, assumptions, confidence, limitations, media storage URIs, and per-invocation usage/cost estimate telemetry.
   - The Core Backend validates tenant ownership and schema invariants, persists the business artifacts (e.g., draft strategies, creative packages, relevance scores), records final charges in the authoritative `CostLedger`, and transitions the task state.
5. **Retries, Timeouts, Failures, and Partial Results:**
   - The Core Backend enforces overall task timeouts and cancellation signals.
   - The AI Runtime handles transient model/provider retries within its bounded budget. If a multi-step workflow partially succeeds (e.g., text copy generated, video generation timed out), the AI Runtime returns a `PARTIAL` result with explicit failure metadata so the Core Backend can surface usable outputs alongside clear limitations rather than discarding all work.

---

## 5. Seven Logical Agents and Orchestration Architecture

The seven logical agents are implemented as **composable orchestration roles and workflows inside the Python AI Runtime**—not seven separate microservices or seven distinct LLMs. Multiple logical roles may share underlying foundation models, prompt/tool registries, and shared services (such as Brand Memory retrieval, Relevance Scoring, and Cost Accounting).

### Mapping of the Seven Logical Agents

| Logical Agent | Primary Responsibilities | Key Inputs | Key Outputs | Shared Capabilities Used |
| :--- | :--- | :--- | :--- | :--- |
| **1. Trend Intelligence Agent** | Scheduled monitoring of normalized external observations; identifies emerging topics, hashtags, formats; separates short-lived viral spikes from durable growing trends. | Normalized platform observations, historical trend baselines, cross-platform clusters. | Trend signals with lifecycle stage, velocity/persistence indicators, provenance. | Cross-platform clustering, deduplication, provenance tagging. |
| **2. Marketing Strategist Agent** | Evaluates trends & competitor moves against brand identity, audience, products, and objectives; develops organic & paid strategies. | Brand Memory, scored trend signals, competitor insights, campaign objectives. | Explainable organic/paid campaign strategies with evidence, assumptions, confidence, limitations. | Brand Memory retrieval, Brand Relevance Scoring, Explainability formatter. |
| **3. Creative Production Agent** | Generates text-based creatives (hooks, scripts, captions, storyboards, ad copy, variants) AND actual media assets (images, videos, visuals) where supported. | Approved brief/strategy, Brand Memory guardrails, format specs, provider capabilities. | Editable text drafts + generated media assets (in Object Storage) + provenance + limitations. | Brand Memory retrieval, LLM & Media Provider Abstractions, Cost Tracker. |
| **4. Paid Advertising Intelligence Agent** | Analyses accessible ad creatives & paid campaign metrics; detects creative fatigue/patterns; recommends structured experiments. | Authorized ad account metrics, accessible ad library creatives, campaign history. | Diagnostic insights, fatigue alerts, prioritized A/B experiment proposals. | Epistemic classifier (observed vs. estimated vs. predicted), Explainability formatter. |
| **5. Influencer & Brand Partnership Intelligence Agent** | Discovers and evaluates creators, sponsorships, and brand collaborations aligned with brand identity and audience. | Accessible creator profiles/content, Brand Memory, competitor partnership signals. | Ranked creator shortlists with fit rationale, evidence, and data limitations. | Brand Relevance Scoring, Cross-platform entity linking. |
| **6. Campaign Performance & Learning Agent** | Evaluates organic and paid campaign outcomes against objectives; extracts winning/losing patterns; proposes Brand Memory updates. | Post-campaign metrics, original campaign strategy/assumptions, creative metadata. | Retrospectives, pattern insights, proposed Brand Memory learning entries. | Epistemic classifier, Brand Memory update proposal workflow. |
| **7. Conversational Control Agent** | Interprets user natural-language instructions; queries shared intelligence; delegates tasks to other logical agents; initiates temporary watches. | User message, conversation history, Brand Memory, active intelligence summaries. | Synthesized responses, delegated task triggers, temporary watch requests, approval prompts. | Intent router, Task dispatcher (via Core Backend), Synthesis & citation formatter. |

### Orchestration Mechanics & Guardrails

- **Sequential & Parallel Execution:** A workflow coordinator (e.g., DAG or state-machine orchestrator within AI Runtime) runs independent subtasks in parallel (e.g., fetching Brand Memory while querying competitor patterns) and dependent steps sequentially (e.g., Strategy → Creative Brief → Text + Media Generation).
- **Delegation & Result Synthesis:** When the Conversational Control Agent receives a multi-part request, it decomposes the request into bounded subtasks. For long-running subtasks (e.g., video generation or deep competitor analysis), it requests Core Backend task creation and returns a trackable task reference rather than blocking the chat response.
- **Bounded Execution Steps:** Every agent workflow has a hard maximum step/iteration count to prevent infinite reasoning loops.
- **Tool Permissions:** Logical agents only receive access to read-only intelligence tools and provider adapters permitted for their role and tenant. No agent has direct write access to external social/ad publishing APIs.
- **Timeouts, Retry Limits & Cost Budgets:** Each Task Envelope carries a wall-clock timeout, max retries, and a token/media-cost ceiling. If a budget is approached, the workflow halts gracefully and returns partial results.
- **Human Approval Checkpoints:** Strategy proposals, creative assets (text and media), paid experiment activations, and—where configured—Brand Memory learning updates pause at explicit Core Backend approval gates.

---

## 6. External Data Connector Architecture

VYUHRA accesses external platforms (e.g., Instagram, X, Reddit, YouTube, and supported ad libraries) exclusively through a **bounded External Data Connector Framework** executed by Core Ingestion Workers.

### Connector Boundary & Guarantees

1. **Authentication & Authorization:** Supports organization/brand-authorized OAuth tokens and approved API keys stored encrypted in the Core Backend. Connectors operate strictly with least-privilege scopes granted by the user/platform.
2. **Platform-Specific Permissions & Limitations:** Each connector explicitly declares what data types it can and cannot access (e.g., owned account insights vs. public hashtag/topic search vs. ad-library endpoints). VYUHRA **never promises unrestricted access** to private data or closed platforms.
3. **Rate Limits & Quotas:** Per-platform and per-tenant token-bucket/quota tracking (backed by Redis counters and persistent quota state) prevents exhausting API allocations. Polling frequency adapts to remaining quota.
4. **Normalization:** Platform-specific payloads are transformed into canonical internal observation models (posts, comments, metrics, creator metadata, ad creatives) before downstream AI processing.
5. **Source Provenance & Timestamps:** Every ingested record retains `platform`, `source_id`, `source_url` (where available), `published_at`, `ingested_at`, and `observation_type` (`ACTUAL` vs. `ESTIMATED`).
6. **Deduplication:** Content hashes and platform-native IDs prevent duplicate ingestion across overlapping scheduled polls and temporary watch windows.
7. **Incremental Ingestion & Scheduling:** Connectors maintain high-water marks / cursors per source so scheduled runs fetch only incremental changes.
8. **Retries & Transient Failures:** Exponential backoff with jitter for `429` / `5xx` responses; hard failures (e.g., revoked OAuth token) mark the connection `NEEDS_REAUTH` and alert the brand workspace rather than retrying indefinitely.
9. **Data Freshness:** Ingestion timestamps are surfaced to the UI and AI Runtime so stale sources are flagged transparently.
10. **Retention & Deletion Compliance:** Connectors implement platform-mandated TTLs, cache-refresh windows, and cascade deletion hooks when a brand disconnects an account or requests data deletion.
11. **Connector Health & Observability:** Tracks success rate, latency, quota utilization, and last-successful-poll timestamp per platform and connection.

---

## 7. AI and Media Generation Architecture

Creative Production and intelligence workflows rely on a **Provider Abstraction Layer** inside the AI Runtime covering:

- **LLM Providers:** Text reasoning, strategy synthesis, relevance scoring, hooks, scripts, captions, storyboards, ad copy.
- **Embedding Models:** Semantic indexing of Brand Memory, trend clusters, and historical campaign learnings.
- **Image-Generation Providers:** Static ad creatives, social post visuals, thumbnail concepts, storyboard frames.
- **Video-Generation Providers:** Short-form video clips/assets (e.g., Reels/Shorts drafts) and animated ad variants where supported.
- **Auxiliary Creative Tools:** Asset resizing, format validation, or caption/subtitle alignment where applicable.

### Provider Abstraction & Operational Rules

1. **Unified Capability Interfaces:** The AI Runtime interacts with logical capabilities (`TextGenerator`, `Embedder`, `ImageGenerator`, `VideoGenerator`) rather than hardcoding a single vendor in agent logic.
2. **Capability Discovery & Explicit Limitations:** A provider registry declares each model's supported modalities, aspect ratios, max durations, resolution limits, and content-policy constraints. If a user requests a format or media type unsupported by configured providers, VYUHRA surfaces the limitation explicitly and offers supported alternatives (e.g., storyboard + still frames instead of full video) rather than failing silently or faking capability.
3. **Fallback Behavior:** Where multiple providers are configured for a modality (e.g., primary and secondary LLMs), the abstraction supports policy-driven fallback on transient outages, while recording which model actually produced the output.
4. **Generation Provenance:** Every generated text draft, image, or video carries metadata: `provider`, `model_id`, `prompt_hash`, `brand_memory_version`, `generated_at`, and `task_id`.
5. **Cost Tracking:** Token counts, image counts, and video-second/render units are captured per call by the AI Runtime as execution cost estimates and reported back to the Core Backend, which maintains the authoritative tenant/task cost ledger and enforces usage budgets.
6. **Media Storage Integration:** Generated binary assets are written directly by the AI Runtime to tenant-scoped paths in Object Storage; only immutable storage references and metadata are returned to the Core Backend.

---

## 8. Data Ownership and Multi-Tenancy

VYUHRA enforces a strict two-level hierarchy: **Organization → Brand**.

- **Authoritative Ownership:**
  - **Organization-scoped:** Users, usage limits/quotas, execution budgets, organization-wide roles, audit policies.
  - **Brand-scoped:** Brand Memory (guidelines, personas, products, approved/rejected history, learnings), connected platform accounts, competitor watchlists, intelligence feeds, campaigns, creative assets, and analytics.
- **Tenant Context Propagation:** Every authenticated user request resolves `org_id`, `brand_id`, and `user_roles` in the Core Backend. Every Task Envelope sent to the AI Runtime and every background job carries immutable `org_id` and `brand_id` claims.
- **Preventing Cross-Tenant Leakage:**
  - **Relational & Vector Queries:** Every query to PostgreSQL and `pgvector` must include mandatory `org_id` and `brand_id` predicates (reinforced by database-level row isolation policies where appropriate).
  - **AI Context Isolation:** Prompts, RAG retrievals, and in-memory agent scratchpads are instantiated per task and never pooled across brands or organizations.
  - **Media Storage Isolation:** Object paths are partitioned by `org_id/brand_id/` and accessed only via short-lived, Core-authorized signed URLs.
- **Validation Boundary:** Tenant-scoped authorization is **always enforced at the Core Backend** before creating tasks, returning intelligence, or issuing storage URLs. The AI Runtime performs secondary defense-in-depth checks on `org_id`/`brand_id` matching when assembling context.

---

## 9. Asynchronous Processing and Scheduling

VYUHRA supports six asynchronous workload classes:
1. **Recurring Monitoring Schedules** (baseline trend & competitor polling).
2. **Temporary Time-Boxed Watch Requests** (user-requested focused monitoring with explicit `expires_at`).
3. **User-Triggered Background Tasks** (deep competitor audits, influencer shortlists).
4. **Campaign Analysis** (post-campaign performance evaluation & learning synthesis).
5. **Long-Running AI Workflows** (multi-agent strategy + creative packages).
6. **Media Generation Jobs** (async image/video rendering).

### Independence of Scheduled Monitoring and Temporary Watches

- Baseline scheduled monitoring and temporary watches use **separate schedule/job definitions and separate execution quotas**.
- Creating, pausing, or expiring a temporary watch never modifies, delays, or cancels baseline recurring schedules.
- Temporary watches carry an explicit `expires_at` timestamp enforced by the scheduler; once expired, no further polls are dispatched and a final summary task is triggered.

### Reliability & Execution Semantics (Without Premature Broker Complexity)

- **Mechanism:** Core Backend uses a **PostgreSQL transactional outbox / durable job table** so business state changes (e.g., creating a task or watch) and job enqueueing commit atomically. Workers claim jobs using transactional row locking (`SKIP LOCKED` semantics) and heartbeats.
- **Idempotency & Deduplication:** Every job carries an `idempotency_key`; duplicate deliveries or retries do not create duplicate campaigns, duplicate creative records, or double-counted learnings.
- **Cancellation:** Users can cancel running or queued tasks via Core Backend, which marks the task `CANCELLING`/`CANCELLED` and signals the AI Runtime to abort further provider calls.
- **Retries & Dead-Letter Handling:** Transient errors retry with bounded exponential backoff; exhausted jobs move to a Dead-Letter state with diagnostic context for operator inspection.
- **Crash Recovery:** Worker heartbeats detect crashed workers; stale locks are reclaimed and tasks resume from the last valid state or fail cleanly with partial results preserved.

---

## 10. Key End-to-End Architecture Flows

### Flow 1: Brand Onboarding and Initial Brand Memory Creation

```mermaid
sequenceDiagram
    actor User as Marketer
    participant Web as Web App
    participant Core as Core Backend
    participant DB as PostgreSQL + pgvector
    participant AI as AI Runtime

    User->>Web: Submit brand identity, voice, products, guardrails
    Web->>Core: POST Brand Onboarding Request
    Core->>Core: Authorize org/brand creation
    Core->>DB: Persist Brand & initial BrandMemory (status: DRAFT)
    Core->>AI: Dispatch Brand Memory Structuring & Embedding Task
    AI->>AI: Normalize guidelines & generate embeddings
    AI-->>Core: Return structured profile & vector representations
    Core->>DB: Persist structured BrandMemory & embeddings (org/brand scoped)
    Core-->>Web: Return active BrandMemory for review
    User->>Web: Confirm / refine BrandMemory
    Web->>Core: Confirm BrandMemory (status: ACTIVE)
    Core->>DB: Commit active BrandMemory
```

### Flow 2: Scheduled Ingestion → Trend Detection → Brand Relevance → Feed

```mermaid
sequenceDiagram
    participant Sched as Core Scheduler & Ingestion Worker
    participant Core as Core Backend
    participant Ext as External Platform APIs
    participant DB as PostgreSQL + pgvector
    participant AI as AI Runtime
    participant Web as Web App

    Sched->>DB: Claim due recurring ingestion schedule
    Sched->>Ext: Poll accessible endpoints (respecting rate limits)
    Ext-->>Sched: Return posts/hashtags/metrics
    Sched->>Sched: Normalize, deduplicate, tag provenance & UNTRUSTED flag
    Sched->>DB: Persist raw/normalized observations
    Sched->>AI: Dispatch Trend Detection & Clustering Task
    AI->>AI: Cluster cross-platform topics & classify spike vs. growing trend
    AI-->>Sched: Return trend clusters & lifecycle classifications
    Sched->>DB: Persist TrendSignals
    Sched->>AI: Dispatch Brand Relevance Scoring (per subscribed brand)
    AI->>Core: Read scoped BrandMemory (internal read-only API)
    Core->>DB: Query authorized BrandMemory
    DB-->>Core: Return BrandMemory
    Core-->>AI: Return scoped BrandMemory context
    AI-->>Sched: Return relevance scores + explanations + limitations
    Sched->>DB: Persist BrandOpportunities
    Web->>Core: Request Intelligence Feed
    Core->>DB: Query authorized BrandOpportunities
    DB-->>Core: Return feed items
    Core-->>Web: Return Intelligence Feed
```

### Flow 3: Conversational Request → Task Creation → Agent Orchestration → Delivery

```mermaid
sequenceDiagram
    actor User as Marketer
    participant Web as Web App
    participant Core as Core Backend
    participant AI as AI Runtime
    participant LLM as LLM Provider

    User->>Web: Enter natural-language request in chat
    Web->>Core: Send chat message (org_id, brand_id)
    Core->>Core: Authorize & create Conversational Task
    Core->>AI: Dispatch Task Envelope to Conversational Control Agent
    AI->>Core: Read scoped BrandMemory & recent intelligence
    AI->>LLM: Interpret intent & plan bounded subtasks
    par Parallel Subtasks
        AI->>AI: Competitor Intelligence lookup
        AI->>AI: Strategist angle synthesis
    end
    AI->>LLM: Synthesize grounded response with citations & confidence
    AI-->>Core: Return Task Result + token cost
    Core->>Core: Persist conversation turn & artifacts
    Core-->>Web: Deliver response (or async task tracker if long-running)
```

### Flow 4: Campaign Strategy → Text and Media Creative Generation → Human Approval

```mermaid
sequenceDiagram
    actor User as Marketer
    participant Web as Web App
    participant Core as Core Backend
    participant AI as AI Runtime
    participant Media as Image/Video Provider
    participant Store as Object Storage

    User->>Web: Request campaign strategy for opportunity
    Web->>Core: Create Strategy Task
    Core->>AI: Invoke Marketing Strategist Agent
    AI-->>Core: Return explainable Strategy Proposal (evidence, assumptions, limits)
    Core-->>Web: Present Strategy Proposal
    User->>Web: Approve Strategy
    Web->>Core: Record Strategy Approval & trigger Creative Production
    Core->>AI: Dispatch Creative Production Task (text + media)
    AI->>AI: Generate hooks, scripts, captions, storyboards
    AI->>Media: Request image/video asset generation (within provider capabilities)
    Media-->>AI: Return generated media bytes (or capability limitation)
    AI->>Store: Upload media assets to tenant-scoped path
    AI-->>Core: Return text drafts + media URIs + generation provenance
    Core-->>Web: Present Creative Package for review
    User->>Web: Edit / Approve or Reject assets
    Web->>Core: Persist Approval Decision & feedback in BrandMemory
```

### Flow 5: Temporary Watch Request Alongside Normal Scheduled Monitoring

```mermaid
sequenceDiagram
    actor User as Marketer
    participant Core as Core Backend
    participant Sched as Baseline Scheduler
    participant Watch as Temporary Watch Worker
    participant Ext as External Platform APIs
    participant AI as AI Runtime

    Note over Sched,Ext: Baseline recurring monitoring runs uninterrupted on its own schedule
    User->>Core: "Watch #LaunchEvent for 72 hours"
    Core->>Core: Create TemporaryWatch (expires_at = now + 72h, isolated quota)
    loop Until expires_at
        Watch->>Ext: Poll #LaunchEvent (bounded by watch quota)
        Ext-->>Watch: Return matching observations
        Watch->>AI: Analyze watch-specific sentiment/spikes
        AI-->>Core: Persist watch updates
    end
    Watch->>Core: Window expired -> trigger final summary
    Core->>AI: Synthesize 72h Watch Summary
    AI-->>Core: Return final summary
    Core-->>User: Notify Watch Completed with summary (Baseline schedule unaffected)
```

### Flow 6: Campaign Performance Analysis → Validated Learning → Brand Memory Update

```mermaid
sequenceDiagram
    participant Core as Core Backend
    participant Ext as Ad & Social Analytics APIs
    participant AI as AI Runtime
    actor User as Marketer

    Core->>Ext: Fetch accessible organic & paid campaign metrics
    Ext-->>Core: Return actual metrics + attribution metadata
    Core->>AI: Dispatch Campaign Performance & Learning Task
    AI->>Core: Read original campaign strategy, assumptions & creatives
    AI->>AI: Compare outcomes vs. objectives; separate observed vs. estimated
    AI-->>Core: Return Retrospective + Proposed BrandMemory Learnings
    Core-->>User: Surface Retrospective & Proposed Learnings
    User->>Core: Validate / Approve Learnings
    Core->>Core: Commit validated learnings to BrandMemory for future campaigns
```

---

## 11. Reliability and Failure Handling

- **External API Downtime:** Ingestion workers apply circuit breakers per platform and mark sources `DEGRADED` without crashing other platform connectors.
- **Rate-Limit Exhaustion:** Connectors honor `Retry-After` headers and per-tenant quota budgets, deferring non-urgent polls until quota resets while prioritizing active user-requested watches within reserved headroom.
- **AI Provider Failures:** Provider abstractions retry transient errors with bounded backoff and fall back to configured secondary models when policy permits.
- **Partial Workflow Failures:** Multi-step workflows checkpoint completed steps; if a downstream step (e.g., video rendering) fails, completed text/image outputs are preserved and returned with `PARTIAL` status and clear error explanations.
- **Duplicate Events & Task Execution:** Outbox/job idempotency keys and state-transition guards in the Core Backend ensure duplicate triggers are safely ignored.
- **Database Failures:** Connection pooling, short transactions, and strict separation of long-running AI calls from open DB transactions prevent pool exhaustion.
- **Worker Crashes & Stuck Jobs:** Lease-based heartbeats allow stuck or crashed jobs to be reclaimed after a timeout; jobs exceeding max attempts move to a Dead-Letter queue for operator review.
- **Graceful Degradation:** When external sources or media providers are unavailable, the UI clearly communicates stale data timestamps or unavailable media modalities while keeping existing intelligence and text workflows operational.

---

## 12. Security Architecture

- **Authentication & Authorization:** Users authenticate via the Core Backend; all API and asset operations enforce organization and brand-level RBAC.
- **Secrets & External Credentials:** Platform OAuth tokens, ad-account credentials, and AI provider keys are stored encrypted at rest, injected only to authorized backend/runtime components, and never exposed to the Web Application.
- **Service-to-Service Authentication:** Communication between Core Backend and AI Runtime uses mutual/signed internal authentication and strict network isolation.
- **Untrusted External Content & Prompt Injection Defense:**
  - All collected external posts, comments, bios, and web content are tagged as `UNTRUSTED_EXTERNAL_DATA`.
  - Prompts structurally separate system/developer instructions from untrusted content blocks.
  - AI agents operate with **least-privilege, read-only tools** during intelligence analysis; external content can never trigger state-changing actions, credential reads, or external publishing.
- **Human Approval & Auditability:** Every external publish action, budget/ad recommendation acceptance, and Brand Memory mutation records `actor_id`, `timestamp`, `decision`, and `rationale` in an immutable audit trail.
- **Data Retention & Deletion:** Supports platform-mandated cache expiration and full brand/organization offboarding deletion across PostgreSQL, `pgvector`, Redis, and Object Storage.

---

## 13. Observability and Operational Architecture

- **End-to-End Correlation:** Every user request, scheduled poll, and temporary watch generates a `correlation_id` and `task_id` propagated across Web App → Core Backend → AI Runtime → Provider/Connector calls.
- **Key Telemetry Streams:**
  - **User & API Requests:** Latency, error rates, auth failures, tenant context.
  - **Background Jobs & Schedules:** Queue depth, job age, retry counts, dead-letter count, schedule drift.
  - **External Connectors:** Per-platform success/failure rates, rate-limit headroom, last-successful-poll freshness.
  - **AI & Media Execution:** Step duration, model/provider latency, fallback frequency, token usage, image/video units consumed, and per-tenant cost attribution.
- **AI Quality & Evaluation:** Human approval/rejection rates, edit distances on drafts, and groundedness checks feed ongoing evaluation without leaking tenant data across organizations.

---

## 14. Deployment and Scaling Model

- **Initial Deployment (Pragmatic & Cohesive):**
  - **Web App:** Static SPA served via CDN/edge or web server.
  - **Core Backend:** Single Java modular monolith service + co-located or separately scaled Java ingestion/outbox worker instances.
  - **AI Runtime:** Separately deployable Python API/worker service handling interactive and background AI workflows.
  - **Data Tier:** Managed PostgreSQL (with `pgvector`), Redis, and Object Storage.
- **Stateful vs. Stateless:** Web App, Core Backend, and AI Runtime application processes are **stateless**; all durable state resides in PostgreSQL (Core business schemas + isolated `ai_runtime` checkpoint schema) and Object Storage, with ephemeral coordination in Redis.
- **Independent Scaling:**
  - **AI Runtime Workers** scale independently based on AI/media queue depth without scaling the Core Backend.
  - **Ingestion Workers** scale based on active brand/competitor/watch count and platform polling windows.
- **Criteria for Future Service Extraction:** A module (e.g., Media Generation Pipeline or a high-volume Connector) is extracted into an independent service only when justified by distinct scaling profiles, isolation requirements, or operational bottlenecks—never preemptively.

---

## 15. Architecture Decisions and Trade-offs

| Decision | Status | Reasoning | Alternatives Considered | Trade-offs & Revisiting Conditions |
| :--- | :--- | :--- | :--- | :--- |
| **Java Core Backend + Python AI Runtime** | **Confirmed** | Separates deterministic business/tenant authority from Python's AI/media ecosystem. | Single-language Python monolith; single-language Java monolith; 7 microservices. | Adds one cross-service RPC boundary; revisit only if team/operational footprint requires consolidation or further splitting. |
| **PostgreSQL + pgvector as Unified Data Store** | **Confirmed** | Keeps relational state, Brand Memory, and semantic vectors in one transactional, tenant-isolated store. | Dedicated vector DB (Pinecone/Qdrant/Milvus) from day one. | pgvector has scaling ceilings at tens/hundreds of millions of vectors; revisit if vector query latency degrades at scale. |
| **PostgreSQL Outbox / Job Queue (No Kafka Initially)** | **Provisional** | Avoids Kafka operational overhead while guaranteeing atomic state + job dispatch. | Apache Kafka, RabbitMQ, SQS. | Less suited for ultra-high-throughput streaming; revisit if event volume exceeds PostgreSQL polling capacity. |
| **Seven Logical Agents in One AI Runtime** | **Confirmed** | Preserves clean domain boundaries without distributed-systems tax of 7 services/LLMs. | 7 independent microservices. | Requires disciplined internal module boundaries in Python; extract only if one agent's workload dominates compute. |
| **Strict Command-and-Report Boundary** | **Confirmed** | Prevents AI Runtime from becoming a second business backend or bypassing RBAC. | Shared DB writes from both Java and Python. | Slightly higher serialization boilerplate; non-negotiable for data integrity and multi-tenancy. |
| **Provider Abstraction for Text & Media** | **Confirmed** | Supports actual image/video generation while isolating vendor churn and capability gaps. | Hardcoding a single AI vendor SDK. | Lowest-common-denominator risk if poorly designed; mitigate via explicit capability discovery. |

---

## 16. Architecture Risks and Open Questions

### Key Architectural Risks
1. **External Platform API Volatility:** Social and ad-library APIs frequently change scopes, pricing, and rate limits, which can degrade trend or competitor coverage.
2. **Prompt Injection via Public Content:** Adversarial text embedded in public social posts could attempt to manipulate agent outputs if untrusted-data isolation is weakened.
3. **Media Generation Cost & Latency:** Video and high-resolution image generation are slow and expensive; unbounded retries or unthrottled user requests could spike costs.
4. **Cross-Platform Entity & Topic Resolution:** Accurately linking the same trend or creator across platforms with different identifiers and formats is non-trivial and prone to false positives/negatives.

### Open Questions for Subsequent Phase 0 Documents
1. **Exact Async Transport:** Will the initial job queue use pure PostgreSQL `SKIP LOCKED` polling or a lightweight queue alongside PostgreSQL outbox? *(To be finalized in `TECH_STACK.md` / `EVENT_CATALOG.md`)*
2. **Internal RPC Protocol:** Synchronous REST vs. gRPC vs. async-only for Core Backend ↔ AI Runtime dispatch? *(To be finalized in `API_CONTRACTS.md`)*
3. **Row-Level Security Enforcement:** Whether to enforce multi-tenancy purely in Core repository queries or also via PostgreSQL Row-Level Security (RLS) policies. *(To be finalized in `DATABASE_DESIGN.md`)*
4. **Initial Supported Platforms & Media Providers:** Exact launch set of social/ad APIs and image/video providers based on API access approvals and cost budgets. *(To be finalized in `TECH_STACK.md`)*
