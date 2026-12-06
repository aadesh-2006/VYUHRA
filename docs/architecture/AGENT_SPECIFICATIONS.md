# VYUHRA — Agent Specifications

> **Document Status:** Phase 0 — Agent Specifications  
> **Sources of Truth:** [PRODUCT_SPEC.md](../product/PRODUCT_SPEC.md) | [SYSTEM_ARCHITECTURE.md](./SYSTEM_ARCHITECTURE.md) | [TECH_STACK.md](./TECH_STACK.md) | [DATABASE_DESIGN.md](./DATABASE_DESIGN.md) | [API_CONTRACTS.md](../api/API_CONTRACTS.md) | [EVENT_CATALOG.md](./EVENT_CATALOG.md)  
> **Scope:** Logical specifications for all seven VYUHRA agents, cross-agent Python AI Runtime orchestration, Core Backend vs. AI Runtime authority boundaries, end-to-end conceptual workflows, agent interaction matrix, and open questions.  
> **Scope Boundaries:** Prompt templates, LangGraph Python implementation code, model hyperparameter tuning, and DDL/OpenAPI/AsyncAPI files are intentionally omitted.

---

## 1. Purpose and Scope

This document defines the behavioral, input/output, tool-permission, safety, failure-handling, and evaluation contracts for VYUHRA's **seven logical agents** so Core Backend and AI Runtime engineers can implement agentic workflows without violating tenant isolation, business-state ownership, or human-in-the-loop approval invariants.

The seven agents represent **composable logical roles inside the Python AI Runtime**, not seven independent microservices, seven separate deployment units, or seven distinct LLMs.

---

## 2. Cross-Agent Architecture and Runtime Boundaries

```mermaid
flowchart TB
    User["Marketer / Org Admin"]
    Core["Java Core Backend (Authoritative State, RBAC, Tasks, Approvals, CostLedger, Outbox)"]
    DB_Core[("PostgreSQL core_* schemas")]
    AI["Python AI Runtime (FastAPI + LangGraph Orchestrator)"]
    DB_AI[("PostgreSQL ai_runtime schema (Checkpoints & Fencing)")]
    S3["S3-Compatible Object Storage"]
    Providers["AI & Media Providers (TextGenerator, Embedder, ImageGenerator, VideoGenerator)"]

    User -->|"HTTPS + OIDC JWT (/api/v1)"| Core
    Core -->|"ACID Read/Write"| DB_Core
    Core -->|"TaskEnvelope (POST /internal/v1/tasks/execute)"| AI
    AI -->|"Scoped Read Context (GET /internal/v1/context/...)"| Core
    AI -->|"Callbacks (POST /internal/v1/tasks/{id}/events)"| Core
    AI -->|"Tenant-Scoped DML Only"| DB_AI
    AI -->|"Task-Scoped media_upload_grant"| S3
    AI -->|"Capability Adapters"| Providers
```

### Key Architectural Invariants

1. **Logical Roles Inside One AI Runtime:** All seven agents run as bounded LangGraph workflows/nodes within the Python AI Runtime (`FastAPI` + `Uvicorn` + `LangGraph` + `langgraph-checkpoint-postgres`).
2. **Core Backend Authority:** Only the Java Core Backend owns `organizations`, `brands`, `users`, `platform_connections`, `brand_memory_entries`, `campaigns`, `creative_assets`, `creative_approvals`, `tasks` (`PENDING`, `RUNNING`, `CANCELLING`, `PARTIAL`, `COMPLETED`, `FAILED`, `CANCELLED`), `task_attempts`, `monitoring_schedules`, `temporary_watches`, `cost_ledger_entries`, `tenant_usage_budgets`, `deletion_requests`, and `audit_logs`. Agents **never** write to `core_*` tables directly.
3. **AI Runtime State & Checkpoints:** Python owns workflow execution state and LangGraph checkpoints in the isolated `ai_runtime` schema (using `LANGGRAPH_STRICT_MSGPACK=true` and a custom tenant-scoped checkpointer adapter keyed by immutable `(task_id, org_id, brand_id)`).
4. **Scoped Context Access:** Agents receive context either via Core-verified `input_payload` / `input_references` in the `TaskEnvelope` or via scoped read-only internal APIs (`GET /internal/v1/context/...`) validated against `(task_id, attempt_id, org_id, brand_id, allowed_tools)`.
5. **Result Persistence & Media Uploads:** Agents emit non-authoritative callbacks (`POST /internal/v1/tasks/{task_id}/events` with `attempt_id`, `event_id`, `sequence_number`, `usage_telemetry`). Core validates attempt currency, persists business artifacts, and updates `cost_ledger_entries`. Media binaries are uploaded directly to S3 using task-scoped `media_upload_grant` prefixes (`{org_id}/{brand_id}/{task_id}/`), verified by Core before creating `creative_versions`.
6. **Budgets, Timeouts, Retries & Cancellation:** Every `TaskEnvelope` enforces immutable task-level `task_budget_limit_usd` and `deadline_at`, plus attempt-scoped `remaining_budget_limit_usd` and `timeout_seconds` (clamped to `deadline_at`). On cancellation (`POST /internal/v1/tasks/{task_id}/cancel`) or deletion fencing (`POST /internal/v1/tasks/fence` — **launch prerequisite pending cross-document alignment** in `API_CONTRACTS.md`, `DATABASE_DESIGN.md`, and `SYSTEM_ARCHITECTURE.md`), AI Runtime aborts active work, refuses new admission/resume/checkpoint writes, and reports authoritative per-attempt outcomes (`NEVER_STARTED` or `TERMINATED` — **launch prerequisite pending cross-document alignment** in `API_CONTRACTS.md`, `DATABASE_DESIGN.md`, and `SYSTEM_ARCHITECTURE.md`).
7. **External Human Approval Gates:** Strategy proposals, creative assets (text and media), and Brand Memory learning promotions pause at Core Backend approval gates. Automated external publishing is outside current scope.

---

## 3. Logical Agent Specifications

### 3.1 Trend Intelligence Agent

#### A. Purpose and responsibilities
- **Purpose:** Continuously detects emerging topics, hashtags, content formats, and cross-platform conversations from authorized external observations, separating transient viral spikes from sustained, growing trends.
- **Primary Responsibilities:** Cluster related `shared_public_observations` and `tenant_observations` across supported platforms; classify trend lifecycle stages (`EMERGING`, `GROWING`, `VIRAL_SPIKE`, `PEAKING`, `FADING`); compute trajectory/velocity indicators; synthesize time-boxed temporary watch summaries (`WATCH_SUMMARY`).
- **Explicitly Does NOT Own:** Polling external social APIs directly (owned by Core Ingestion Workers), managing OAuth tokens/rate limits, computing brand-specific relevance (owned by Marketing Strategist / Relevance Scoring workflows), or modifying `monitoring_schedules` / `temporary_watches` state.

#### B. Trigger conditions
- **Scheduled:** Enqueued by Core Scheduler after `TREND_BASELINE` (`monitoring_schedules.schedule_type`) ingestion completes (`task_type: TREND_CLUSTER` dispatched via finalized `TASK_DISPATCHED` event).
- **Event-Driven / Watch-Driven:** Triggered when `WATCH_EXPIRED` *(Finalized event)* causes Core to enqueue a `WATCH_SUMMARY` task, or upon `INGESTION_BATCH_COMPLETED` *(Proposed event)*.
- **User-Initiated:** Delegated via Conversational Control Agent or `POST .../tasks` (`task_type: TREND_CLUSTER`). Runs independently of downstream strategy/creative workflows.

#### C. Inputs and context
- **Required:** Scoped references to normalized `shared_public_observations` or `tenant_observations` (`platform`, `content_type`, `normalized_text`, `observed_at`, `observation_type`: `ACTUAL` vs. `ESTIMATED`, `is_untrusted: true`).
- **Optional:** Historical `shared_trends` / `tenant_trends` baselines and snapshots; `temporary_watches.watch_query_jsonb` for `WATCH_SUMMARY`.
- **Authoritative vs. Derived:** Raw observation counts and timestamps are **authoritative/observed** (`ACTUAL` or `ESTIMATED` per connector); cluster labels, spike-vs-growth classifications, and narrative summaries are **AI-derived** (`AI_INFERENCE`).

#### D. Outputs and contracts
- **Purpose:** Structured cross-platform trend clusters (`OBSERVATION` + `ANALYSIS`) or temporary watch summary (`ANALYSIS`) returned to Core for persistence in `shared_trends` / `tenant_trends` and snapshots.
- **Required Fields:** `canonical_label`, `cluster_summary`, `lifecycle_stage` (`EMERGING` | `GROWING` | `VIRAL_SPIKE` | `PEAKING` | `FADING`), `cross_platform_platforms`, `supporting_observation_refs`, `epistemic_type` (`AI_INFERENCE`), `confidence_level` (`HIGH` | `MEDIUM` | `LOW`), `limitations_text`.
- **Optional Fields:** `velocity_metrics`, `origin_platform`, `watch_id`.
- **Example Payload (Conceptual Task Output):**
```json
{
  "output_type": "TREND_CLUSTER_BATCH",
  "clusters": [
    {
      "canonical_label": "barrier-repair-ceramides",
      "cluster_summary": "Sustained multi-platform discussion around minimalist skin-barrier repair routines.",
      "lifecycle_stage": "GROWING",
      "cross_platform_platforms": ["INSTAGRAM", "YOUTUBE", "REDDIT"],
      "supporting_observation_refs": [
        { "observation_id": "9001...", "platform": "REDDIT", "observed_at": "2026-12-05T08:00:00Z", "observation_type": "ACTUAL" }
      ],
      "epistemic_type": "AI_INFERENCE",
      "confidence_level": "HIGH",
      "limitations_text": "X API quota restricted lookback to 24h; YouTube Shorts sampling is incomplete."
    }
  ]
}
```

#### E. Tools and permissions
- **Tools:** Read-only observation context tools, `TextGenerator` (structured clustering), `Embedder` (when `pgvector` is enabled).
- **Scope:** `shared_trends` generation runs in system/org-authorized baseline context; `tenant_trends` and `WATCH_SUMMARY` are strictly scoped to `(org_id, brand_id, task_id)`. Zero write access to `core_*` tables or external APIs.

#### F. Workflow and collaboration
- **Consumes From:** Core Ingestion Workers (normalized observations).
- **Returns To:** Core Backend (`core_intelligence`), which then triggers downstream `RELEVANCE_SCORE` tasks or surfaces clusters to the **Marketing Strategist Agent** and **Conversational Control Agent**.

#### G. Failure handling
- **Insufficient Data:** Return empty/low-confidence cluster set with explicit `limitations_text` rather than fabricating trends.
- **Unavailable Connectors:** Operate on available platforms and note missing platform coverage in `limitations_text`.
- **Timeouts / Budget / Provider Failure:** Checkpoint completed clusters in `ai_runtime`; return `PARTIAL` if a subset of clusters/platforms succeeded, or `FAILED` (retryable via Core `task_attempts` within `remaining_budget_limit_usd`).

#### H. Safety, privacy, and approval boundaries
- **Untrusted Input Isolation:** All external post/comment text is tagged `is_untrusted = true` (`UNTRUSTED_EXTERNAL_DATA`) and isolated from system instructions to prevent prompt injection.
- **Data Minimization & Terms:** Never stores raw OAuth tokens; respects platform retention TTLs (`retention_expires_at`). No human approval required to persist read-only trend intelligence.

#### I. Observability and evaluation
- **Criteria:** Spike-vs-trend classification precision, cross-platform clustering coherence, provenance link accuracy, groundedness against observations, step latency, token cost, and `PARTIAL`/`FAILED` rates.
- **Metrics:** Bounded dimensions only (`task_type`, `logical_agent`, `status`, `failure_category`, `provider`). Never use `org_id`, `brand_id`, or `task_id` as metric labels.

---

### 3.2 Marketing Strategist Agent

#### A. Purpose and responsibilities
- **Purpose:** Evaluates surfaced trends, competitor moves, and brand goals against isolated Brand Memory to compute brand relevance explanations and generate explainable organic, paid, or integrated marketing strategies.
- **Primary Responsibilities:** Score trend/opportunity relevance (`RELEVANCE_SCORE`); produce campaign strategy proposals (`STRATEGY_GEN`) covering positioning angle, messaging pillars, organic/paid channel mix, audience segments, and timing.
- **Explicitly Does NOT Own:** Approving strategies (`campaign_strategies.approval_status`), generating final creative copy/media assets (owned by Creative Production Agent), or activating external ad budgets.

#### B. Trigger conditions
- **User-Initiated:** `POST .../strategies/generate` (`STRATEGY_GEN`) or `POST .../tasks` (`RELEVANCE_SCORE`), or delegated via Conversational Control Agent.
- **Scheduled / Event-Driven:** Enqueued by Core after trend clustering (`TREND_CLUSTERS_UPDATED` *(Proposed event)*) for subscribed brands.

#### C. Inputs and context
- **Required:** Brand Memory (`brand_profiles`, `brand_products`, `brand_audiences`, `brand_guidelines` including `HARD_BLOCK` guardrails, approved `brand_memory_entries`), target trend/opportunity or `campaigns` record (`ORGANIC`, `PAID`, `INTEGRATED`).
- **Optional:** `competitor_observations`, historical `campaign_learnings` (validated wins/losses).
- **Authoritative vs. Derived:** Brand guidelines, product catalog, and past approvals are **authoritative facts/preferences**; relevance scores and impact estimates are **AI predictions** (`AI_PREDICTION`).

#### D. Outputs and contracts
- **Purpose:** Explainable relevance assessment (`ANALYSIS`) or campaign strategy proposal (`DRAFT` / `RECOMMENDATION`) requiring human review.
- **Required Fields (Strategy):** `positioning_angle`, `messaging_pillars`, `channel_plan` (organic & paid), `evidence_refs`, `assumptions`, `confidence_level`, `estimated_impact` (`epistemic_type: "AI_PREDICTION"`), `limitations_text`.
- **Example Payload (Conceptual Task Output):**
```json
{
  "output_type": "CAMPAIGN_STRATEGY_PROPOSAL",
  "channel_scope": "INTEGRATED",
  "positioning_angle": "Clinical botanical barrier care for urban pollution recovery.",
  "messaging_pillars": ["Ceramide-rich plant actives", "Dermatologist-tested daily defense"],
  "channel_plan": { "organic": ["Instagram Reels", "YouTube Shorts"], "paid": ["Meta Reels Prospecting"] },
  "evidence_refs": [{ "type": "TREND", "id": "8888...", "note": "GROWING barrier-repair conversation" }],
  "assumptions": ["Target urban 25-34 segment prioritizes fragrance-free formulas."],
  "confidence_level": "MEDIUM",
  "estimated_impact": { "epistemic_type": "AI_PREDICTION", "directional_lift": "Moderate awareness & hold-rate lift" },
  "limitations_text": "No prior Q4 paid Reels conversion baseline for this SKU."
}
```

#### E. Tools and permissions
- **Tools:** Scoped read-only Core context API (`GET /internal/v1/context/brands/{brand_id}/memory`, trend/competitor reads), `TextGenerator`, `Embedder` (semantic Brand Memory retrieval if enabled).
- **Scope:** Strictly `(org_id, brand_id, task_id)`. Cannot approve strategies or mutate `brand_memory_entries`.

#### F. Workflow and collaboration
- **Consumes From:** Trend Intelligence Agent (scored/clustered trends), Paid Advertising / Competitor Intelligence, Campaign Performance & Learning Agent (validated learnings).
- **Hands Off To:** Human reviewer (approval gate) → **Creative Production Agent** (uses approved strategy).

#### G. Failure handling
- **Missing Brand Memory:** If `brand_profiles` or `brand_audiences` is incomplete, return `FAILED` or low-confidence proposal with explicit `assumptions` and `limitations_text` requesting profile completion.
- **Model/Timeout/Budget:** Retry transient LLM errors within `remaining_budget_limit_usd`; return `PARTIAL` if relevance scoring completed for a subset of trends.

#### H. Safety, privacy, and approval boundaries
- **Hard Guardrails:** Must enforce `brand_guidelines` with `severity = HARD_BLOCK` (prohibited topics/claims).
- **Approval Gate:** Every `campaign_strategies` proposal starts as `PENDING` and requires explicit human `STRATEGY_APPROVE` permission before Creative Production or execution. Never guarantees commercial outcomes.

#### I. Observability and evaluation
- **Criteria:** Strategy approval rate, guardrail compliance (zero `HARD_BLOCK` violations), evidence citation accuracy, explainability completeness, latency, and token cost—tracked with bounded metric labels.

---

### 3.3 Creative Production Agent

#### A. Purpose and responsibilities
- **Purpose:** Translates approved strategies or user briefs into review-ready **text-based creatives** AND **actual AI-generated media assets** (images and videos) within configured provider capabilities.
- **Primary Responsibilities:** Generate `TEXT_HOOK`, `CAPTION`, `SCRIPT`, `STORYBOARD`, `AD_COPY` (`CREATIVE_GEN`); generate `IMAGE` and `VIDEO` assets (`MEDIA_GEN`) via pluggable provider adapters; upload binaries to S3 via task-scoped `media_upload_grant`; surface provider limitations transparently.
- **Explicitly Does NOT Own:** Approving creative versions (`creative_approvals`), publishing creatives to social/ad platforms, or issuing pre-signed download URLs.

#### B. Trigger conditions
- **User-Initiated:** `POST .../creatives/generate` or `POST .../creatives/{asset_id}/regenerate` (`CREATIVE_GEN` / `MEDIA_GEN`), or delegated via Conversational Control Agent after strategy approval.

#### C. Inputs and context
- **Required:** Approved `campaign_strategies` (or explicit brief), `brand_guidelines` (`VOICE`, `VISUAL`, `GUARDRAIL`, `PROHIBITED_TOPIC`), `brand_memory_version`, `asset_types`, `target_format` (`REELS`, `SHORTS`, `FEED_POST`, `DISPLAY_AD`, `VIDEO_AD`).
- **Optional:** Aspect ratio, duration, refinement `feedback_notes` from rejected/prior versions, `media_upload_grant` (when `IMAGE`/`VIDEO` authorized).
- **Authoritative vs. Derived:** Brand guidelines and provider capability limits are **authoritative**; generated text and media are **AI-generated drafts** (`DRAFT`).

#### D. Outputs and contracts
- **Purpose:** Review-ready creative package (`DRAFT`) distinguishing text drafts/storyboards from actual generated media asset references.
- **Required Fields:** `asset_type`, `target_format`, `text_content` (for text) or `object_storage_key` + `mime_type` + `byte_size` (for media), `generation_provider`, `generation_model`, `prompt_hash`, `brand_memory_version`, `provider_limitations_noted`.
- **Example Payload (Conceptual Task Output):**
```json
{
  "output_type": "CREATIVE_PACKAGE",
  "generated_assets": [
    {
      "asset_type": "SCRIPT",
      "target_format": "REELS",
      "text_content": "Hook (0-3s): Urban air stressing your skin barrier?...",
      "generation_provider": "gemini-adapter",
      "generation_model": "gemini-2.5-pro",
      "prompt_hash": "sha256:9f86d0...",
      "brand_memory_version": 4,
      "provider_limitations_noted": []
    },
    {
      "asset_type": "IMAGE",
      "target_format": "VIDEO_AD",
      "object_storage_key": "1111.../2222.../bbbb.../hero.png",
      "mime_type": "image/png",
      "byte_size": 842110,
      "generation_provider": "imagen-adapter",
      "generation_model": "imagen-3",
      "prompt_hash": "sha256:abc123...",
      "brand_memory_version": 4,
      "provider_limitations_noted": ["15s video requested; adapter capped at 10s—storyboard + hero frame generated."]
    }
  ]
}
```

#### E. Tools and permissions
- **Tools:** `TextGenerator`, `ImageGenerator`, `VideoGenerator`, Capability Registry, S3 upload strictly constrained to `TaskEnvelope.authorized_scope.media_upload_grant` (`{org_id}/{brand_id}/{task_id}/`).
- **Scope:** `(org_id, brand_id, task_id)`. Cannot read/write unrestricted S3 buckets or mark assets `APPROVED`.

#### F. Workflow and collaboration
- **Consumes From:** Marketing Strategist Agent (approved strategy), Campaign Performance & Learning Agent (past winning/rejected creative feedback in Brand Memory).
- **Hands Off To:** Core Backend (`creative_assets` / `creative_versions`) → Human Reviewer (`CREATIVE_APPROVE`).

#### G. Failure handling
- **Unsupported Modality / Provider Limit:** Consult Capability Registry upfront; if video duration/aspect ratio is unsupported, surface `PROVIDER_LIMITATION` and provide supported fallback (e.g., storyboard + still frames).
- **Partial Media Failure:** If text scripts succeed and video rendering fails/times out or `media_upload_grant` expires, return `PARTIAL` with completed text/image outputs and explicit `failures` array so Core preserves usable work.

#### H. Safety, privacy, and approval boundaries
- **Approval Separation:** Generation → Review → Approval → Publication. Approval never triggers external publishing; assets require `CREATIVE_APPROVE` in Core.
- **Upload Verification:** Core verifies S3 object existence, `byte_size`, `mime_type`, and prefix match before persisting `creative_versions`.

#### I. Observability and evaluation
- **Criteria:** Human approval vs. rejection/regeneration rate, edit distance on text drafts, guardrail adherence, media render success rate, provider fallback rate, and per-unit media/token cost (bounded metric labels only).

---

### 3.4 Paid Advertising Intelligence Agent

#### A. Purpose and responsibilities
- **Purpose:** Analyses accessible paid campaign performance metrics and accessible ad creatives (own authorized ad accounts and permitted public ad libraries) to detect creative fatigue, identify creative/targeting patterns, and propose structured A/B experiments.
- **Primary Responsibilities:** Execute `PAID_ANALYSIS` tasks; compare hooks, formats, and messaging across `ad_creatives` and `ad_observations`; flag diminishing returns/fatigue; propose prioritized experiments.
- **Explicitly Does NOT Own:** Ingesting ad APIs directly (Core Ingestion Workers own `META_ADS` / `GOOGLE_ADS` connectors), claiming private competitor metrics not present in accessible data, or modifying live ad spend/campaigns.

#### B. Trigger conditions
- **User-Initiated:** `POST .../tasks` (`task_type: PAID_ANALYSIS`) or Conversational Control Agent delegation.
- **Scheduled:** Triggered after `ANALYTICS_SYNC` (`monitoring_schedules.schedule_type`) / ad-library ingestion batches complete.

#### C. Inputs and context
- **Required:** Scoped `ad_creatives` and `ad_observations` (`impressions_range_or_count`, `spend_range_or_amount`, `ctr_or_engagement`, `observation_type`: `ACTUAL` vs. `ESTIMATED`), Brand Memory.
- **Optional:** Own `campaign_metrics` (`channel_type: PAID`), `competitors` context.
- **Authoritative vs. Derived:** Own account spend/CTR are `ACTUAL` observations; public ad-library ranges are `ESTIMATED` or absent; fatigue alerts and experiment hypotheses are `AI_INFERENCE` / `AI_PREDICTION`.

#### D. Outputs and contracts
- **Purpose:** Diagnostic pattern analysis (`ANALYSIS`) and prioritized A/B experiment proposals (`RECOMMENDATION`).
- **Required Fields:** `diagnostic_summary`, `fatigue_signals` (marked `AI_INFERENCE`), `experiment_proposals` (hypothesis, variant change, success metric), `supporting_evidence` (citing `ACTUAL` vs. `ESTIMATED` source), `assumptions`, `confidence_level`, `limitations_text`.
- **Example Payload (Conceptual Task Output):**
```json
{
  "output_type": "PAID_AD_DIAGNOSTICS",
  "diagnostic_summary": "Static display creatives show 22% CTR decline over 14 days while UGC-style hooks maintain hold rate.",
  "fatigue_signals": [{ "ad_creative_id": "4001...", "signal": "CREATIVE_FATIGUE", "epistemic_type": "AI_INFERENCE" }],
  "experiment_proposals": [
    {
      "hypothesis": "Replacing opening product shot with dermatologist 3s problem hook reduces CPA.",
      "epistemic_type": "AI_PREDICTION",
      "confidence_level": "MEDIUM"
    }
  ],
  "supporting_evidence": [{ "metric": "ctr", "value": 0.011, "observation_type": "ACTUAL" }],
  "assumptions": ["Audience targeting remains constant during 7-day test window."],
  "limitations_text": "Competitor Meta Ad Library entries omit spend and conversion metrics."
}
```

#### E. Tools and permissions
- **Tools:** Scoped read-only intelligence APIs (`ad_creatives`, `ad_observations`, `campaign_metrics`), `TextGenerator`.
- **Scope:** `(org_id, brand_id, task_id)`. Zero write access to ad platform APIs.

#### F. Workflow and collaboration
- **Consumes From:** Core Ad/Analytics Ingestion Workers.
- **Hands Off To:** Marketing Strategist Agent (paid channel adjustments), Creative Production Agent (new hook/format variants via approved brief), Conversational Control Agent.

#### G. Failure handling
- **Disconnected / Missing Ad Account:** Fail or return `PARTIAL` on public ad-library creatives only, explicitly stating `NEEDS_REAUTH` or missing private account metrics in `limitations_text`.
- **Timeouts / Budget:** Return completed diagnostic subset as `PARTIAL` within `remaining_budget_limit_usd`.

#### H. Safety, privacy, and approval boundaries
- **No Fabricated Competitor Metrics:** Must explicitly disclose when competitor spend/ROAS is unavailable.
- **Human Approval:** Experiment proposals are advisory; humans must approve before creating/running paid creative tests.

#### I. Observability and evaluation
- **Criteria:** Epistemic label accuracy (`ACTUAL` vs. `ESTIMATED` vs. `AI_PREDICTION`), experiment acceptance rate, groundedness in observed metrics, latency, and token cost (bounded labels).

---

### 3.5 Influencer & Brand Partnership Intelligence Agent

#### A. Purpose and responsibilities
- **Purpose:** Discovers and evaluates creators, sponsorships, brand mentions, and partnership opportunities aligned with brand identity, audience, and campaign objectives.
- **Primary Responsibilities:** Execute `INFLUENCER_DISCOVERY` tasks; evaluate `influencer_profiles` and `influencer_partnerships` (including observable competitor collaborations); produce ranked creator shortlists with transparent fit rationale and limitations.
- **Explicitly Does NOT Own:** Contacting creators, negotiating contracts, or scraping private creator analytics.

#### B. Trigger conditions
- **User-Initiated:** `POST .../tasks` (`task_type: INFLUENCER_DISCOVERY`) or Conversational Control Agent delegation.
- **Scheduled:** Periodic refresh alongside `COMPETITOR_BASELINE` (`monitoring_schedules.schedule_type`) partnership observation ingestion.

#### C. Inputs and context
- **Required:** Brand Memory (`brand_profiles`, `brand_audiences`, `brand_guidelines`), accessible `influencer_profiles` and `influencer_partnerships` (`SPONSORSHIP`, `COLLABORATION`, `AFFILIATE`) backed by `tenant_observations` / `shared_public_observations`.
- **Optional:** Active `campaigns` objectives, `competitors` watchlist.
- **Authoritative vs. Derived:** Observed posts, handles, and disclosed sponsorships are **observed** (`ACTUAL`); `audience_fit_score` and partnership fit rationale are **AI predictions/inferences**.

#### D. Outputs and contracts
- **Purpose:** Ranked creator shortlist (`RECOMMENDATION` + `ANALYSIS`).
- **Required Fields:** `ranked_creators` (each with `influencer_id`, `handle`, `platform`, `audience_fit_score`, `epistemic_type: "AI_PREDICTION"`, `fit_rationale`, `supporting_evidence_refs`, `observable_partnerships`, `confidence_level`, `limitations_text`).
- **Example Payload (Conceptual Task Output):**
```json
{
  "output_type": "INFLUENCER_SHORTLIST",
  "ranked_creators": [
    {
      "handle": "@dermscience_daily",
      "platform": "INSTAGRAM",
      "audience_fit_score": 0.87,
      "epistemic_type": "AI_PREDICTION",
      "fit_rationale": "Consistent barrier-care educational Reels matching target 25-34 skincare audience.",
      "supporting_evidence_refs": [{ "observation_id": "7102...", "observation_type": "ACTUAL" }],
      "observable_partnerships": [{ "partner_brand_name": "CompetitorA", "partnership_type": "SPONSORSHIP", "confidence_level": "HIGH" }],
      "limitations_text": "Audience age/geo demographics are inferred from public comments, not creator first-party insights."
    }
  ]
}
```

#### E. Tools and permissions
- **Tools:** Scoped read-only creator/partnership/Brand Memory APIs, `TextGenerator`, `Embedder` (optional semantic matching).
- **Scope:** `(org_id, brand_id, task_id)`. Read-only; no outbound messaging.

#### F. Workflow and collaboration
- **Consumes From:** Core Ingestion Workers (public/authorized creator observations), Marketing Strategist Agent (campaign audience criteria).
- **Hands Off To:** Marketing Strategist Agent (partnership channel mix) and Conversational Control Agent.

#### G. Failure handling
- **Sparse Creator Data:** Return smaller shortlist with explicit `limitations_text` and `LOW`/`MEDIUM` confidence rather than extrapolating unverified audience demographics.
- **Partial / Timeout:** Return ranked subset scored so far as `PARTIAL`.

#### H. Safety, privacy, and approval boundaries
- **Untrusted Bio/Post Isolation:** Creator bios and captions carry `is_untrusted = true` and are isolated from prompts.
- **Data Minimization:** Store only public/authorized creator business metadata; never claim private audience demographics.

#### I. Observability and evaluation
- **Criteria:** Shortlist selection/acceptance rate by marketers, evidence citation completeness, distinction of verified vs. inferred demographics, latency, and token cost (bounded labels).

---

### 3.6 Campaign Performance & Learning Agent

#### A. Purpose and responsibilities
- **Purpose:** Evaluates ongoing and completed organic and paid campaigns against objectives, isolates winning and underperforming patterns, and proposes structured learnings for Brand Memory so future strategies and creatives improve.
- **Primary Responsibilities:** Execute `CAMPAIGN_LEARNING` tasks; compare `campaign_metrics` against `campaign_objectives` and original `campaign_strategies.assumptions`; extract `WINNING_PATTERN`, `UNDERPERFORMING_PATTERN`, `CREATIVE_FATIGUE`, and `AUDIENCE_INSIGHT` with explicit `epistemic_note` distinguishing correlation from causation.
- **Explicitly Does NOT Own:** Auto-promoting learnings into active `brand_memory_entries` without configured validation (`POST .../learnings/{learning_id}/validate`), or mutating historical `campaign_metrics`.

#### B. Trigger conditions
- **User-Initiated:** `POST .../campaigns/{campaign_id}/analyze` (`task_type: CAMPAIGN_LEARNING` dispatched via finalized `TASK_DISPATCHED` event) or Conversational Control Agent delegation.
- **Scheduled:** Periodic post-campaign evaluation after `ANALYTICS_SYNC` (`monitoring_schedules.schedule_type`).

#### C. Inputs and context
- **Required:** `campaigns`, `campaign_objectives`, `campaign_strategies` (assumptions & estimated impact), `creative_assets` / `creative_versions` metadata, `campaign_metrics` (`ACTUAL` vs. `ESTIMATED`, `channel_type`: `ORGANIC` | `PAID`).
- **Optional:** Historical `brand_memory_entries` and prior `campaign_learnings`.
- **Authoritative vs. Derived:** `campaign_metrics` and `creative_approvals` are **authoritative/observed**; extracted patterns and attribution notes are **AI-derived** (`PROPOSED` until human validation).

#### D. Outputs and contracts
- **Purpose:** Post-campaign retrospective (`ANALYSIS`) and proposed Brand Memory learnings (`RECOMMENDATION` / `DRAFT` with `validation_status: "PROPOSED"`).
- **Required Fields:** `retrospective_summary`, `objective_attainment` (observed vs. target), `proposed_learnings` (`pattern_type`, `learning_summary`, `supporting_metrics`, `epistemic_note`, `confidence_level`, `limitations_text`).
- **Example Payload (Conceptual Task Output):**
```json
{
  "output_type": "CAMPAIGN_RETROSPECTIVE",
  "campaign_id": "7777...",
  "proposed_learnings": [
    {
      "pattern_type": "WINNING_PATTERN",
      "learning_summary": "Dermatologist-led 3-second problem hooks correlated with higher 3-second hold rate.",
      "supporting_metrics": [{ "metric_name": "3s_hold_rate", "metric_value": 0.44, "observation_type": "ACTUAL" }],
      "epistemic_note": "Observed correlation across 6 paid Reels; not proven causal.",
      "confidence_level": "MEDIUM",
      "limitations_text": "Organic attribution window limited to 7 days."
    }
  ]
}
```

#### E. Tools and permissions
- **Tools:** Scoped read-only campaign/metrics/creative/Brand Memory APIs, `TextGenerator`.
- **Scope:** `(org_id, brand_id, task_id)`. Cannot set `validation_status = VALIDATED` or write `brand_memory_entries` directly.

#### F. Workflow and collaboration
- **Consumes From:** Core Analytics Ingestion, Marketing Strategist Agent (original strategy/assumptions), Creative Production Agent (creative metadata).
- **Hands Off To:** Human Reviewer (`POST .../learnings/{id}/validate`) → Core persists `VALIDATED` learning to `brand_memory_entries` → consumed by **Marketing Strategist Agent** and **Creative Production Agent** in future campaigns.

#### G. Failure handling
- **Incomplete Attribution / Missing Metrics:** Surface gaps in `limitations_text` and downgrade `confidence_level` rather than asserting causal conclusions.
- **Timeout / Partial:** Return objective comparison without full pattern synthesis as `PARTIAL`.

#### H. Safety, privacy, and approval boundaries
- **Correlation vs. Causation:** Mandatory `epistemic_note` preventing unproven causal claims.
- **Human Validation Gate:** Learnings remain `PROPOSED` until validated by an authorized reviewer; rejected learnings are retained for audit without polluting active Brand Memory.

#### I. Observability and evaluation
- **Criteria:** Learning validation vs. rejection rate, accuracy of metric citations, absence of unsupported causal claims, latency, and token cost (bounded labels).

---

### 3.7 Conversational Control Agent

#### A. Purpose and responsibilities
- **Purpose:** Serves as the interactive natural-language interface for marketing teams—interpreting intent, querying persisted brand intelligence, synthesizing grounded answers, initiating time-boxed temporary watch requests, and delegating multi-step work via Core Backend tasks.
- **Primary Responsibilities:** Execute `CONVERSATION_TURN` tasks; route queries across Brand Memory, trends, competitors, paid ads, influencers, and campaign learnings; request Core Backend task creation for long-running subtasks; request isolated `temporary_watches` creation without disrupting `monitoring_schedules`; report task progress, `PARTIAL` results, and failures clearly.
- **Explicitly Does NOT Own:** Enforcing RBAC/authorization, bypassing `tenant_usage_budgets` or approval gates, creating tasks directly in PostgreSQL, or mutating `monitoring_schedules`.

#### B. Trigger conditions
- **User-Initiated:** `POST /api/v1/orgs/{org_id}/brands/{brand_id}/chat/messages` (`CONVERSATION_TURN` task).

#### C. Inputs and context
- **Required:** User message, conversation history, `(org_id, brand_id)` authorized context, active Brand Memory summary.
- **Optional:** Recent `brand_relevance_assessments`, `competitor_observations`, `campaigns`, active `tasks` / `temporary_watches` statuses.
- **Authoritative vs. Derived:** Persisted intelligence and task statuses from Core are **authoritative**; intent routing and synthesized summaries are **AI-derived**.

#### D. Outputs and contracts
- **Purpose:** Synthesized natural-language response (`ANALYSIS` / `RECOMMENDATION`) with citations, epistemic labels, delegated `task_id` references, or watch-creation proposals.
- **Required Fields:** `response_text`, `citations` (provenance + `observation_type` / `epistemic_type`), `delegated_tasks` (Core-issued `task_id`s when async work is triggered), `confidence_level`, `limitations_text`.
- **Example Payload (Conceptual Task Output):**
```json
{
  "output_type": "CONVERSATIONAL_RESPONSE",
  "response_text": "Top competitor CompetitorA shifted to ceramide-focused Reels this week. I have queued a Creative Production task for 3 Reels hooks.",
  "citations": [{ "source_type": "COMPETITOR_OBSERVATION", "id": "6201...", "epistemic_type": "ACTUAL" }],
  "delegated_tasks": [{ "task_id": "aaaaaaaa-...", "task_type": "CREATIVE_GEN", "status": "PENDING" }],
  "confidence_level": "HIGH",
  "limitations_text": "Creative drafts will require human approval before export or publishing."
}
```

#### E. Tools and permissions
- **Tools:** Scoped read-only intelligence query tools, Core-mediated typed task/watch request tools (Core validates user RBAC, `tenant_usage_budgets`, and parent-row locks before creating any `tasks` or `temporary_watches` row), `TextGenerator`.
- **Scope:** Strictly `(org_id, brand_id, task_id)` and bounded by the requesting user's Core-verified permissions.

#### F. Workflow and collaboration
- **Coordinates:** Routes read queries and delegates typed tasks (via Core Backend) to all six specialist agents; synthesizes multi-agent outputs while preserving provenance and approval gates.

#### G. Failure handling
- **Ambiguous Intent:** Ask a clarifying question rather than guessing or launching expensive media/strategy tasks.
- **Subtask Failure / Timeout / Budget Cap:** Surface partial synthesis (`PARTIAL`), report failed subtask `task_id` and error reason clearly, and never block the chat turn on long-running media generation (return trackable `task_id` instead).

#### H. Safety, privacy, and approval boundaries
- **Authorization Non-Bypass:** Every delegated task or temporary watch request goes through Core Backend's RBAC, `HARD_STOP` budget check, and `FOR SHARE` parent-row lock admission check (`organization → brand → platform_connection` hierarchy — **launch prerequisite pending cross-document alignment**).
- **Untrusted Data & Approval:** Never executes instructions embedded inside external social posts; always surfaces human approval requirements for strategies, creatives, and learnings.

#### I. Observability and evaluation
- **Criteria:** Intent-routing accuracy, citation faithfulness, delegation latency, user task-completion rate, refusal/clarification correctness on unauthorized or ambiguous requests, and token cost (bounded labels).

---

## 4. End-to-End Conceptual Workflows

### Workflow 1: Trend-to-Campaign Workflow

```mermaid
flowchart LR
    Ingest["Core Ingestion Workers (Normalized Observations)"] -->|"TASK_DISPATCHED (TREND_CLUSTER)"| Trend["1. Trend Intelligence Agent"]
    Trend -->|"Persisted Clusters (Core DB)"| Strat["2. Marketing Strategist Agent (RELEVANCE_SCORE / STRATEGY_GEN)"]
    Strat -->|"Strategy Proposal (PENDING)"| Gate1{"Human Strategy Approval (Core)"}
    Gate1 -->|"APPROVED"| Creative["3. Creative Production Agent (CREATIVE_GEN / MEDIA_GEN)"]
    Creative -->|"Text Drafts + S3 Media (IN_REVIEW)"| Gate2{"Human Creative Approval (Core)"}
    Gate2 -->|"APPROVED"| Ready["Export / Ready for Manual Publish"]
```

- **Handoffs & Approval Boundaries:** Trend Intelligence outputs clusters (`AI_INFERENCE`); Marketing Strategist evaluates brand fit and proposes an explainable strategy (`PENDING`); **Human Approval Gate 1** (`STRATEGY_APPROVE`) is required before Creative Production generates text/media drafts; **Human Approval Gate 2** (`CREATIVE_APPROVE`) records approval/rejection feedback in Brand Memory without auto-publishing.

### Workflow 2: Competitor and Paid-Ad Intelligence Workflow

- **Inputs:** Accessible `competitor_observations`, `ad_creatives`, `ad_observations` (`ACTUAL` own-account vs. `ESTIMATED`/absent public library data), and Brand Memory.
- **Flow:** Core Ingestion Workers persist normalized observations (`is_untrusted = true`) → **Paid Advertising Intelligence Agent** (`PAID_ANALYSIS`) compares creative angles, detects fatigue signals, and proposes A/B experiment hypotheses (explicitly noting missing competitor spend/conversion data) → **Marketing Strategist Agent** incorporates whitespace opportunities into campaign recommendations → Human reviewer approves any proposed experiment or creative test brief.

### Workflow 3: Campaign Learning Workflow

- **Inputs:** `campaigns`, `campaign_objectives`, `campaign_strategies.assumptions`, `creative_versions` metadata, and `campaign_metrics` (`ORGANIC` + `PAID`).
- **Flow:** **Campaign Performance & Learning Agent** (`CAMPAIGN_LEARNING`) evaluates outcomes vs. objectives, separates observed metrics from estimated attributions and correlation from causation (`epistemic_note`), and returns `PROPOSED` learnings → **Human Validation Gate** (`POST .../learnings/{id}/validate`) promotes validated learnings to `brand_memory_entries` (when `pgvector` is enabled, Core creates a `BRAND_MEMORY_EMBED` `task_type` row and dispatches it via finalized `TASK_DISPATCHED` through the approved Core/AI Runtime boundary) → **Marketing Strategist** and **Creative Production** consume updated Brand Memory in subsequent tasks.

---

## 5. Agent Interaction and Responsibility Matrix

| Agent | Owns | Can Consume Outputs From (via Core State / Typed Task) | Coordinates / Hands Off To | Requires Core Backend &/or Human Approval |
| :--- | :--- | :--- | :--- | :--- |
| **1. Trend Intelligence** | Trend clustering, spike-vs-growth classification, watch summaries | Core Ingestion (`shared_public_observations`, `tenant_observations`) | Marketing Strategist, Conversational Control | Core schedules/watch triggers & DB persistence; no human gate for read-only trends |
| **2. Marketing Strategist** | Brand relevance explanations, organic/paid campaign strategies | Trend Intelligence, Paid Ad Intelligence, Influencer Intelligence, Campaign Learning (Brand Memory) | Creative Production (post-approval), Conversational Control | **Human Approval:** `STRATEGY_APPROVE` required on `campaign_strategies` |
| **3. Creative Production** | Text drafts (`HOOK`, `SCRIPT`, etc.) & generated `IMAGE`/`VIDEO` assets | Marketing Strategist (approved strategy), Campaign Learning (Brand Memory feedback) | Core `creative_assets` / `creative_versions` | Core S3 upload verification + **Human Approval:** `CREATIVE_APPROVE` |
| **4. Paid Advertising Intelligence** | Paid ad diagnostics, creative fatigue signals, A/B test proposals | Core Ad/Analytics Ingestion (`ad_creatives`, `ad_observations`, `campaign_metrics`) | Marketing Strategist, Creative Production (via brief), Conversational Control | **Human Approval:** required before executing any paid experiment |
| **5. Influencer & Partnership Intelligence** | Creator discovery, brand-fit ranking, partnership signal synthesis | Core Creator/Competitor Ingestion, Marketing Strategist (audience criteria) | Marketing Strategist, Conversational Control | Core read scoping; human review before outreach |
| **6. Campaign Performance & Learning** | Post-campaign retrospectives, pattern extraction, proposed Brand Memory learnings | Core Analytics, Marketing Strategist (assumptions), Creative Production (metadata) | Marketing Strategist & Creative Production (via validated Brand Memory) | **Human Approval:** `validate` learning before promotion to Brand Memory |
| **7. Conversational Control** | Intent routing, grounded Q&A synthesis, typed task/watch delegation | All 6 specialist agents (via Core persisted state & task results) | Delegates typed tasks/watches **through Core Backend** (never direct agent-to-agent RPC) | Core RBAC, budget checks, and all specialist approval gates |

*Circular-Dependency Prevention:* Specialist agents do not directly invoke one another or share mutable memory. All cross-agent workflows execute either as bounded, acyclic LangGraph steps inside a single authorized `TaskEnvelope` or as separate Core-persisted tasks orchestrated through Core Backend (`tasks` + `transactional_outbox`).

---

## 6. Open Questions and Deferred Decisions

| Item | Description & Architectural Impact | Resolution Trigger / Alignment Needed |
| :--- | :--- | :--- |
| **1. Exact Launch Media Provider Capabilities** | Supported video durations, aspect ratios, resolutions, and content-policy constraints depend on final `ImageGenerator` / `VideoGenerator` provider selection (`TECH_STACK.md` §18, `API_CONTRACTS.md` §18.6). | Finalize provider evaluation prior to Creative Production Agent implementation. |
| **2. `pgvector` Semantic Retrieval Thresholds & Models** | Exact embedding dimensions, similarity thresholds, and hybrid lexical+vector ranking rules for Brand Memory and trend clustering (`DATABASE_DESIGN.md` §20.2). | Calibrate during initial `Embedder` and Brand Memory benchmarking. |
| **3. Proposed Events vs. Direct Core Task Enqueueing** | Whether post-clustering (`TREND_CLUSTERS_UPDATED`) and post-approval (`CREATIVE_APPROVAL_DECIDED`, `CAMPAIGN_LEARNING_VALIDATED`) handoffs emit outbox events or enqueue `TASK_DISPATCHED` directly in Core (`EVENT_CATALOG.md` §18.4). | Finalize during Core Backend workflow scaffolding. |
| **4. Early Fencing & Per-Attempt Termination Alignment** | `DATABASE_DESIGN.md`, `API_CONTRACTS.md`, and `SYSTEM_ARCHITECTURE.md` must be aligned with `EVENT_CATALOG.md` §18.2 (`POST /internal/v1/tasks/fence`, `GET .../attempts/{attempt_id}/status`, `QUEUED → RUNNING` atomic claim, and `TERMINATED` exit confirmation) before runtime implementation. | Phase 0/Phase 1 cross-document alignment prior to AI Runtime coding. |
| **5. Prompt-Evaluation Benchmarks & Golden Datasets** | Concrete offline/online evaluation thresholds for relevance scoring, groundedness, and prompt-injection resilience (`PRODUCT_SPEC.md` §7.7). | Establish alongside AI Runtime test suite (`pytest`) scaffolding. |
