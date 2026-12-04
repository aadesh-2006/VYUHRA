# VYUHRA — Technology Stack

> **Document Status:** Phase 0 — Technology Stack  
> **Sources of Truth:** [PRODUCT_SPEC.md](../product/PRODUCT_SPEC.md) | [SYSTEM_ARCHITECTURE.md](./SYSTEM_ARCHITECTURE.md)  
> **Scope:** Concrete, technically justified technology selections across Frontend, Core Backend, AI Runtime, Data Persistence, Caching, Async Messaging, AI/Media Providers, Object Storage, External Connectors, Observability, CI/CD, Testing, Security, Compatibility Policy, and Deferred Technologies.  
> **Scope Boundaries:** Relational/vector schemas belong in `DATABASE_DESIGN.md`; REST/RPC payloads belong in `API_CONTRACTS.md`; event schemas belong in `EVENT_CATALOG.md`; detailed agent prompts/graphs belong in `AGENT_SPECIFICATIONS.md`.

---

## 1. Technology Stack Overview

VYUHRA implements a **dual-runtime modular architecture** pairing a **Java / Spring Boot Core Backend** (authoritative business state, multi-tenancy, approvals, task lifecycle, cost ledger) with a **Python / FastAPI AI Runtime** (agentic orchestration, LLM/embedding workflows, and image/video generation), backed by **PostgreSQL** (with `pgvector` adopted conditionally when semantic retrieval justifies it), **S3-compatible Object Storage**, and a **React + TypeScript** web application.

### Summary Table

| Technology / Component | Selected Choice | Purpose | Status | Reason for Selection |
| :--- | :--- | :--- | :--- | :--- |
| **Frontend Framework** | React + TypeScript | Interactive marketing & advertising workspace SPA | **Baseline** | Mature ecosystem, strong static typing for complex creative/analytics UIs |
| **Frontend Build Tooling** | Vite | Fast local dev server and production bundling | **Baseline** | Zero-config TypeScript/React support, fast HMR, minimal overhead |
| **Frontend Routing** | React Router | Client-side multi-brand/workflow navigation | **Baseline** | Standard, well-supported routing for React SPAs |
| **Server-State Management** | TanStack Query | Caching, polling, and async task status synchronization | **Baseline** | Eliminates manual fetch boilerplate; native polling/invalidation for async AI tasks |
| **Client UI State** | React Context + Zustand (minimal) | Transient UI state (active brand context, editor/chat state) | **Conditional** | React Context suffices initially; Zustand added only if complex cross-panel state emerges |
| **UI Component & Styling** | Tailwind CSS + Radix Primitives / shadcn/ui | Accessible, consistent UI components | **Baseline** | High velocity, accessible primitives without heavy runtime CSS-in-JS |
| **Forms & Validation** | React Hook Form + Zod | Brand onboarding, campaign briefs, and approval forms | **Baseline** | Performant form handling with schema-based TypeScript validation |
| **Core Backend Runtime** | Java (LTS) + Spring Boot | Authoritative business logic, RBAC, approvals, cost ledger | **Baseline** | Strong typing, mature transaction management, enterprise security |
| **Core Build Tool** | Maven | Deterministic dependency & build lifecycle | **Baseline** | Predictable CI/Docker builds, universal Spring Boot support |
| **Core DB Access & Migrations** | Spring Data JPA + Flyway | Authoritative persistence and versioned Core schema migrations | **Baseline** | Clean domain persistence with strict, auditable schema migrations |
| **AI Runtime Framework** | Python + FastAPI (Uvicorn) | Separately deployable AI execution service & worker API | **Baseline** | Async-native Python API with first-class Pydantic validation and OpenAPI |
| **Python Package Manager** | `uv` | Fast, reproducible Python dependency & lockfile management | **Baseline** | Deterministic lockfiles, rapid container builds, replaces fragmented pip/venv tooling |
| **Agent Orchestration** | LangGraph + `langgraph-checkpoint-postgres` | Stateful, bounded multi-step workflows across 7 logical agents | **Baseline** | Explicit state-machine/DAG control, native PostgreSQL checkpointing |
| **Primary Database** | PostgreSQL | Authoritative system of record, outbox, and `ai_runtime` schema | **Baseline** | ACID transactions, `SKIP LOCKED` queues, schema isolation, RLS support |
| **Semantic Vector Search** | `pgvector` (PostgreSQL extension) | Brand Memory retrieval & cross-platform topic clustering | **Conditional** | Adopted when semantic retrieval/clustering requirements justify it; keeps tenant isolation transactional without a separate vector DB |
| **Cache & Rate-Limit Counters** | Redis | Distributed external API rate-limit counters & hot caching | **Conditional** | Justified for high-churn rate-limit coordination; not a primary data store |
| **Async / Event Processing** | PostgreSQL Transactional Outbox + `SKIP LOCKED` | Reliable async task dispatch, schedules, and temporary watches | **Baseline** | Atomic state + job enqueueing without premature broker infrastructure |
| **Distributed Event Broker** | Apache Kafka | High-throughput event streaming | **Deferred** | Unnecessary complexity at launch; adopt only if PostgreSQL polling saturates |
| **Initial LLM & Embeddings** | Gemini (`google-genai` SDK) via Abstraction | Text reasoning, structured outputs, relevance scoring, embeddings | **Baseline** | Strong multimodal reasoning & structured output behind a vendor-neutral interface |
| **Image & Video Generation** | Pluggable Media Provider Adapters | Actual AI-generated image & video creative assets | **Baseline** | Supports real asset production; capabilities & limits vary by provider |
| **Media & Object Storage** | S3-Compatible Storage (AWS S3 / MinIO) | Durable storage for generated images, videos, and brand assets | **Baseline** | Keeps large binaries out of PostgreSQL; supports tenant-scoped signed URLs |
| **Observability Standard** | OpenTelemetry (Logs, Metrics, Traces) | End-to-end correlation (`correlation_id`, `task_id`) across Java & Python | **Baseline** | Vendor-neutral instrumentation unifying Java and Python telemetry |
| **Local Dev & CI/CD** | Docker + Docker Compose + GitHub Actions | Reproducible local stack and automated build/test pipelines | **Baseline** | Standardizes Java + Python + Postgres + MinIO local parity and CI |
| **Container Orchestration** | Kubernetes | Multi-region / complex cluster scheduling | **Deferred** | Overkill for initial deployment; start with managed containers |
| **Dedicated Vector Database** | Qdrant / Pinecone / Managed Vector Store | Large-scale ANN vector search | **Deferred** | Adopt only if `pgvector` latency/scale limits are reached in production |

---

## 2. Technology Selection Principles

1. **Architecture First:** Every technology choice directly implements a boundary or requirement in [SYSTEM_ARCHITECTURE.md](./SYSTEM_ARCHITECTURE.md) and [PRODUCT_SPEC.md](../product/PRODUCT_SPEC.md).
2. **Boring, Proven Foundations:** Prefer mature, well-supported technologies (PostgreSQL, Spring Boot, React, FastAPI) over experimental tools.
3. **Explicit Distinction of Baseline vs. Conditional vs. Deferred:** Avoid day-one infrastructure bloat (e.g., Kafka, Kubernetes, standalone vector DBs) unless justified by concrete workload triggers.
4. **No Magic Guarantees:** No framework or database automatically solves multi-tenancy, security, reliability, or AI accuracy; those require explicit architectural enforcement and testing.
5. **Reversibility via Abstractions:** External social/ad APIs, LLM providers, and image/video generators sit behind explicit internal interfaces so vendor changes do not leak into core business logic.

---

## 3. Frontend Stack

- **Core:** **React + TypeScript** built with **Vite**. TypeScript enforces compile-time safety across complex domain models (epistemic tags: `ACTUAL` vs. `ESTIMATED` vs. `PREDICTED`, creative packages, and campaign analytics).
- **Routing:** **React Router** for organization/brand-scoped routes (`/brands/:brandId/trends`, `/campaigns`, `/creatives`, `/chat`).
- **Server-State Management:** **TanStack Query** manages API caching, background refetching, and polling of long-running AI/media tasks across the full authoritative lifecycle (`PENDING`, `RUNNING`, `CANCELLING`, `PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`).
- **Client-State Management:** **React Context** for active organization/brand selection and theme/session state. **Zustand** is designated **Conditional**—introduced only if complex multi-panel creative editing or chat-workspace state outgrows Context.
- **UI & Forms:** **Tailwind CSS** paired with accessible **Radix Primitives / shadcn/ui** components, plus **React Hook Form + Zod** for type-safe form validation (brand onboarding, temporary watch windows, creative approval feedback).
- **Avoided Bloat:** No Redux, no GraphQL client, and no heavy runtime CSS-in-JS frameworks.

---

## 4. Core Backend Stack

- **Runtime & Framework:** **Java (LTS) + Spring Boot** using **Maven** for deterministic builds and dependency management.
- **API & Validation:** **Spring Web (REST)** with **Jakarta Bean Validation** for strict request validation and standardized error responses.
- **Security & Authorization:** **Spring Security** acting as an OAuth2/JWT Resource Server, enforcing organization-level and brand-level RBAC on every endpoint before any Core state mutation or AI task dispatch.
- **Persistence & Migrations:** **Spring Data JPA** (with targeted JDBC/native queries where complex analytical or `SKIP LOCKED` queries require it) and **Flyway** for versioned, auditable migrations of Core-owned PostgreSQL schemas.
- **Authoritative Ownership Enforcement:**
  - The Core Backend exclusively owns `Organization`, `Brand`, `User`, `Role`, `PlatformConnection`, `BrandMemory`, `Campaign`, `CreativeAsset`, `Task` (`PENDING`, `RUNNING`, `CANCELLING`, `PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`), `Schedule`, `TemporaryWatch`, `CostLedger`, and `AuditLog`.
  - Only the Core Backend can create, authorize, or cancel tasks, persist human approvals, and update the authoritative `CostLedger`.

---

## 5. AI Runtime Stack

- **Runtime & API:** **Python + FastAPI** served via **Uvicorn** (and background worker processes). FastAPI provides async I/O for concurrent provider calls and native **Pydantic v2** schema validation.
- **Dependency Management:** **`uv`** for fast, deterministic lockfile resolution (`uv.lock`) and reproducible container builds.
- **Workflow Orchestration:** **LangGraph** (with `langgraph-checkpoint-postgres` and `psycopg` 3) orchestrates bounded, stateful workflows across the seven logical agents (sequential/parallel steps, step caps, timeouts, and partial-completion handling).
  - **Deserialization Safety:** Strict serialization mode (`LANGGRAPH_STRICT_MSGPACK=true`) or an explicit safe serializer allowlist must be enforced on checkpoint deserialization. This protects deserialization safety only and does **not** provide tenant isolation.
  - **Tenant-Scoped Checkpoint Boundary:** Every checkpoint read, write, list, delete, or resume must be authorized against the immutable `task_id`, `org_id`, and `brand_id` in the authenticated Task Envelope. LangGraph's `thread_id` must **not** be treated as sufficient tenant authorization by itself. All checkpoint access must pass through a controlled adapter/repository boundary that enforces tenant scope before invoking checkpointer operations, with PostgreSQL Row-Level Security (RLS) as defense in depth (policies finalized in `DATABASE_DESIGN.md`).
- **Structured Outputs & Tooling:** Pydantic v2 schemas enforce structured JSON outputs from LLMs (e.g., relevance scores with evidence, assumptions, confidence, and limitations). Logical agents only access read-only intelligence tools and Core internal read APIs—never external publishing APIs.
- **Strict Database Boundary & Provisioning:** The `ai_runtime` schema and LangGraph checkpointer tables must be provisioned through a controlled migration/setup process. The normal AI Runtime database role must **not** be granted schema-creation or migration privileges; it is restricted exclusively to the `ai_runtime` schema with only the runtime DML permissions required, and has **zero privileges** to read or write Core-owned business schemas.

---

## 6. Database and Persistence

- **Primary Source of Truth:** **PostgreSQL** serves as the single ACID transactional store for Core business state, normalized external observations, provenance metadata, transactional outbox/job tables, and the isolated `ai_runtime` checkpoint schema.
- **`pgvector` Evaluation (Conditional):** Adopted inside PostgreSQL when semantic retrieval or cross-platform topic clustering requirements justify it (e.g., Brand Memory guidelines/learnings matching). Keeping vectors in PostgreSQL ensures tenant isolation (`org_id`, `brand_id`) and Brand Memory updates remain transactionally consistent without dual-write synchronization bugs.
- **Schema Separation & Migration Strategy:**
  - **Core Schemas:** Managed exclusively by Core Backend via **Flyway**.
  - **`ai_runtime` Schema:** Provisioned via a controlled migration/setup process (separate from the runtime AI role, which holds no DDL/migration privileges) for LangGraph checkpoints (`AsyncPostgresSaver`), isolated from Core tables at the PostgreSQL role/permission level and reinforced by tenant-scoped repository boundaries and RLS (deferred to `DATABASE_DESIGN.md`).
  - Detailed table definitions, indexes, and Row-Level Security (RLS) policies are deferred to `DATABASE_DESIGN.md`.

---

## 7. Caching and Coordination

- **PostgreSQL-First Rule:** Durable job queues, task state, schedules, and Brand Memory belong in PostgreSQL—not Redis.
- **Redis (Conditional):** Justified specifically for:
  1. **Distributed Rate-Limit Counters:** Coordinating external platform API quota budgets across multiple ingestion workers.
  2. **Ephemeral Coordination Locks & Hot Read Caches:** Short-lived TTL caches for frequently accessed, non-authoritative feed summaries if database read load warrants it.
- Redis is **not** required for core correctness at low/single-instance scale and must never store authoritative state.

---

## 8. Asynchronous Processing and Messaging

- **Baseline Mechanism:** **PostgreSQL Transactional Outbox + `SKIP LOCKED` Worker Polling** (in Core Backend) for reliable async dispatch of ingestion polls, temporary watches, AI workflows, and media generation jobs. Business state transitions and task enqueueing commit in the same database transaction.
- **Reliability & Versioning Strategy:**
  - **Idempotency:** Every dispatched task/event carries an `idempotency_key` to prevent duplicate campaign/creative creation or double-counted learnings on retry.
  - **Retries & Dead-Letter Handling:** Bounded exponential backoff with jitter; exhausted jobs transition to a Dead-Letter state with diagnostic metadata.
  - **Event Versioning:** Task envelopes and internal events include an explicit `schema_version` field for backward-compatible evolution.
- **Apache Kafka (Deferred):** Kafka is **not** a day-one dependency. It should be introduced only when event throughput, multi-consumer fan-out, or log-replay requirements exceed what PostgreSQL outbox/job polling can sustain without degrading OLTP latency.

---

## 9. AI Models and Provider Integrations

- **Initial LLM & Embedding Provider:** **Google Gemini** via the official **`google-genai` Python SDK**, wrapped behind VYUHRA's internal `TextGenerator` and `Embedder` provider interfaces.
- **Provider Abstraction & Alternative Providers:** Agent and workflow code depends only on internal capability interfaces (`TextGenerator`, `Embedder`, `ImageGenerator`, `VideoGenerator`), enabling alternative providers (e.g., OpenAI, Anthropic, or specialized media APIs) to be plugged in via adapters without rewriting agent logic.
- **Structured Output, Timeouts & Fallbacks:**
  - All reasoning calls request schema-constrained structured outputs validated by Pydantic v2.
  - Every provider call enforces explicit timeouts, bounded retries, and policy-driven fallback to secondary configured models where available.
- **Actual Image & Video Generation:**
  - Supported through dedicated `ImageGenerator` and `VideoGenerator` provider adapters (e.g., Imagen / Veo or specialized third-party media generation APIs as configured).
  - **Explicit Provider Limitations:** Gemini text/multimodal models do **not** natively satisfy every image or video production requirement. A capability registry declares supported modalities, aspect ratios, durations, and resolutions; unsupported requests are surfaced transparently with supported alternatives (e.g., storyboard + still frames).
- **Cost & Evaluation:** AI Runtime captures per-call token counts, image counts, and video-second units as execution cost estimates and returns them to Core Backend's authoritative `CostLedger`. AI outputs are logged with provenance for evaluation against human approval/rejection signals.

---

## 10. Media and Object Storage

- **Storage Choice:** **S3-Compatible Object Storage** (AWS S3 or equivalent managed cloud object store in production; **MinIO** in local Docker Compose).
- **Ownership & Security:**
  - Large media binaries (generated images, videos, storyboards, uploaded brand assets) are **never** stored in PostgreSQL.
  - Object keys such as `{org_id}/{brand_id}/...` are an organizational naming convention only, **not** an authorization mechanism.
  - The AI Runtime must **not** receive unrestricted bucket access; it receives narrowly scoped write authorization from the Core Backend for the specific tenant, brand, and task before uploading generated media, returning immutable storage references and metadata to the Core Backend.
  - Core Backend owns the `CreativeAsset` metadata record, authorizes every read against organization and brand access controls, and only then issues short-lived **pre-signed URLs** to the Web Application.

---

## 11. External Platform Connectors

- **Supported Scope:** Bounded connector adapters inside Core Ingestion Workers for **YouTube** (YouTube Data API), **Reddit** (Reddit Data API), **Instagram** (Instagram Graph API), **X** (X API), and authorized **Ad Libraries / Ad Accounts**.
- **Operational Constraints:**
  - **Official APIs Only:** No scraping of private, gated, or unauthorized endpoints. VYUHRA never promises unrestricted access to any platform.
  - **Auth & Least Privilege:** OAuth2 tokens and API keys are encrypted at rest in Core Backend and scoped strictly to user-granted permissions.
  - **Rate Limits & Quotas:** Token-bucket rate limiting and adaptive polling respect platform quotas and `Retry-After` headers.
  - **Retention & Deletion Compliance:** Connectors enforce platform-mandated cache TTLs and cascade deletion hooks when a brand disconnects an integration or requests offboarding.

---

## 12. Observability and Monitoring

- **Unified Standard:** **OpenTelemetry (OTel)** across both the Java Core Backend (OTel Java Agent / Micrometer OTel bridge) and Python AI Runtime (OTel Python SDK).
- **Correlation:** Every HTTP request, scheduled poll, temporary watch, and AI task propagates a `correlation_id` and `task_id` via W3C Trace Context headers.
- **Telemetry Stack:**
  - **Structured Logging:** JSON logs with `correlation_id`, `task_id`, `org_id`, `brand_id` (scrubbed of PII and secrets).
  - **Metrics & Tracing:** OTel Collector exporting to standard backends (e.g., Prometheus/Grafana for metrics, Tempo/Jaeger or managed APM for traces).
  - **Task & Cost Observability:** Tracks queue depth, connector health/freshness, provider latency, fallback rates, and token/media usage per tenant.

---

## 13. Infrastructure and Deployment

- **Local Development:** **Docker + Docker Compose** running PostgreSQL (`pgvector`), Redis (when enabled), MinIO (S3-compatible), Core Backend, AI Runtime, and React dev server for full local parity.
- **CI/CD:** **GitHub Actions** running linting, unit/integration tests, contract checks, container builds, and security/dependency scans on every pull request.
- **Initial Deployment Strategy:** Managed container runtime (e.g., cloud container service / PaaS) running stateless Web App (CDN/static), Core Backend + Workers, and AI Runtime + Workers, paired with managed PostgreSQL (`pgvector`), managed Object Storage, and managed Redis (if enabled). **Kubernetes is explicitly deferred** until multi-service operational scale justifies cluster management overhead.

---

## 14. Testing and Quality Engineering

- **Core Backend (Java):** **JUnit 5**, **Spring Boot Test**, and **Testcontainers** (real PostgreSQL + `pgvector`) for repository, migration, RBAC, outbox, and API tests.
- **AI Runtime (Python):** **Pytest**, **`pytest-asyncio`**, and **Testcontainers** (testing `ai_runtime` schema checkpointing and mocked/recorded provider responses).
- **Frontend (React):** **Vitest + React Testing Library** for unit/component tests; **Playwright** for critical end-to-end user flows (onboarding, strategy/creative approval, conversational delegation).
- **Contract Testing:** Shared **OpenAPI** schema validation (and consumer-driven contract checks) between Core Backend and AI Runtime for `TaskEnvelope` and `TaskResult` payloads.
- **Tenant-Isolation & Security Testing:** Automated integration tests verifying that cross-org/cross-brand queries, checkpoint reads, signed media URLs, and RBAC bypass attempts fail closed, plus prompt-injection boundary tests for `UNTRUSTED_EXTERNAL_DATA`.

---

## 15. Security and Secrets Management

- **Authentication & RBAC:** OAuth2/OIDC + JWT validated by Spring Security; organization and brand-level authorization enforced on every Core Backend request.
- **Secrets Management:** Platform OAuth tokens, AI provider keys, and DB credentials are injected via environment/secrets manager (never committed to Git or exposed to the frontend). External user OAuth tokens are encrypted at rest in Core Backend.
- **Service-to-Service Auth:** Core Backend ↔ AI Runtime internal endpoints use signed internal tokens / mTLS and private network isolation.
- **Untrusted Input & Prompt-Injection Defense:** External social content is tagged `UNTRUSTED_EXTERNAL_DATA` and structurally isolated from system prompts; AI agents have no write tools for external publishing.
- **Database Role Isolation:** The AI Runtime PostgreSQL role has privileges **only** on the `ai_runtime` schema and zero access to Core business schemas.

---

## 16. Technology Compatibility and Version Policy

Rather than hardcoding unverified patch numbers, VYUHRA enforces the following **verified compatibility policy**:

- **Java & Spring Boot:** Target an active **Java LTS** release (minimum Java 17 LTS as required by Spring Boot 3.x/4.x; see [Spring Boot System Requirements](https://docs.spring.io/spring-boot/reference/getting-started/system-requirements.html)).
- **Python & AI Ecosystem:** Target an active supported **Python 3.x** release compatible with `google-genai` ([Gemini API Libraries](https://ai.google.dev/gemini-api/docs/libraries)) and `langgraph-checkpoint-postgres` ([LangGraph Postgres Checkpointer](https://langchain-ai.github.io/langgraph/reference/checkpoints/)).
- **Frontend:** Active **Node.js LTS** with React + TypeScript + Vite ([Vite Guide](https://vite.dev/guide/), [TanStack Query Docs](https://tanstack.com/query/latest/docs/framework/react/overview)).
- **PostgreSQL & `pgvector`:** Active supported **PostgreSQL** major version with matching `pgvector` extension ([pgvector Repository](https://github.com/pgvector/pgvector)).
- **Pinning & Updates:** Exact versions are pinned via `pom.xml`, `uv.lock`, and `package-lock.json` at project scaffolding, with automated security updates via Dependabot/Renovate.

---

## 17. Deferred Technologies and Adoption Criteria

| Deferred Technology | Current Alternative | Concrete Adoption Trigger |
| :--- | :--- | :--- |
| **Apache Kafka** | PostgreSQL Transactional Outbox + `SKIP LOCKED` | Event/job throughput saturates PostgreSQL polling or requires multi-consumer event replay at scale. |
| **Dedicated Vector DB (Qdrant/Pinecone)** | PostgreSQL + `pgvector` | Vector corpus size or ANN query latency exceeds PostgreSQL indexing/memory capacity. |
| **Kubernetes** | Managed Container Service + Docker Compose locally | Fleet size, custom GPU/worker scheduling, or multi-region compliance requires full cluster orchestration. |
| **Microservices per Logical Agent** | 7 logical roles inside Python AI Runtime | One agent's compute/scaling profile diverges so sharply that independent deployment is operationally required. |
| **GraphQL / BFF Layer** | Spring Boot REST + TanStack Query | Client data-fetching patterns require complex multi-entity aggregation beyond REST endpoints. |

---

## 18. Risks, Trade-offs, and Open Decisions

### Key Risks & Trade-offs
1. **Dual-Runtime Operational Overhead:** Maintaining both Java and Python builds/deployments adds CI and observability surface area, traded off against clean domain authority and Python AI ecosystem velocity.
2. **External API Volatility:** YouTube, Reddit, Instagram, and X regularly revise API tiers, rate limits, and terms; connector abstractions mitigate code churn, not business/API access risk.
3. **Media Generation Maturity & Cost:** AI video and image generation APIs have evolving capabilities, latency, and per-asset costs; strict task budgets and transparent limitation surfacing are essential.
4. **`pgvector` Scaling Ceiling:** Convenient for transactional multi-tenant consistency initially, but requires index tuning and monitoring as Brand Memory and trend embeddings grow.

### Open Decisions (Deferred to Subsequent Phase 0 Docs)
1. **Exact Image & Video Generation Providers:** Final selection of launch image/video APIs based on quality benchmarks, cost, and commercial licensing.
2. **Identity Provider (IdP):** Managed OIDC provider (e.g., Auth0, Keycloak, Cognito) vs. Spring Authorization Server. This remains open and will be settled through the security/architecture decision process (e.g., `DECISIONS.md`), while `API_CONTRACTS.md` documents the resulting authentication claims and service interfaces.
3. **PostgreSQL Row-Level Security (RLS) Scope:** Exact RLS policies for Core schemas and `ai_runtime` checkpoints. *(To be finalized in `DATABASE_DESIGN.md`)*
4. **Core ↔ AI Runtime Internal Transport:** Synchronous REST + async callback vs. gRPC for task dispatch. *(To be finalized in `API_CONTRACTS.md`)*
