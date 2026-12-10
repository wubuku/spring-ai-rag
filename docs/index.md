# Documentation Index

> 📖 [English](index.md) · 📖 [中文](index-zh-CN.md)

> Navigation hub for `spring-ai-rag`. Read this page first, then drill down by task — avoid loading every detail at once.

**One-liner**: A production-grade **AI Digital Twin & Enterprise RAG** framework built on Spring AI and PostgreSQL (`pgvector` + `pg_jieba`) — **model-agnostic · domain-decoupled · componentized**.
**Version**: `1.0.0` · **Default port**: `8081` · **Primary profile**: `postgresql`

---

## 1. Where to start

| Who you are / what you need | Read first | Then |
|----------------------------|------------|------|
| New to the project | [README.md](../README.md) | [getting-started.md](getting-started.md) |
| **Build, deploy, and verify an AI Digital Twin & multi-agent advisor (3-min quickstart)** | [Digital Twin Cookbook](digital-twin-cookbook.md) | [OpenAI compatibility readiness](openai-compatibility-readiness.md), [MCP Server](mcp-server.md) |
| **Build a self-contained `pgvector + pg_jieba` PostgreSQL 16 Docker image (incl. Mainland-China mirrors)** | [PostgreSQL + pgvector + pg_jieba Guide](../docker/postgres-pgvector-jieba.md) | [PostgreSQL extensions](postgresql-extensions.md), [China network guide](china-network-guide.md) |
| Run the service locally | [getting-started.md](getting-started.md) | [developer-reference.md](developer-reference.md), `.env.example` |
| Change core architecture / pipeline | [architecture.md](architecture.md) | [IMPLEMENTATION_COMPARISON.md](IMPLEMENTATION_COMPARISON.md) |
| Understand Chat memory, context budgets, RAG, and tool calling | [Chat Memory, RAG, And Tool Calling](chat-memory-rag-tool-calling.md) | [Architecture](architecture.md), [Configuration](configuration.md) |
| Connect an external agent / MCP client | [MCP Server](mcp-server.md) | [Configuration](configuration.md), [verification baseline §10](verification-baseline.md) |
| Change configuration | [configuration.md](configuration.md) | `spring-ai-rag-core/src/main/resources/application.yml` |
| Decide when a wrong configuration should fail, and with what message | [Configuration failure matrix](config-validation.md) | [Configuration](configuration.md), [Troubleshooting](troubleshooting.md) |
| Back up data and rehearse isolated recovery | [Backup And Restore](backup-restore.md) | [Testing Guide](testing-guide.md) |
| Delete documents/collections/sessions, or decide orphans and retention | [Deletion Semantics and Data Retention](deletion-and-retention.md) | [Testing guide](testing-guide.md), [Configuration](configuration.md#permanent-collection-purge-and-retirement) |
| Review data-plane authorization, file ownership and tenant isolation | [Security Boundaries and Tenant Isolation](security-boundary.md) | [REST API: Authentication](rest-api.md#authentication), [Testing Guide](testing-guide.md) |
| Understand or modify multi-tenancy (SINGLE/STRICT, RLS/GUC, table/route/job invariants) | [Architecture §9 Multi-tenancy](architecture.md#9-multi-tenancy-isolation-architecture-wp2wp10), [Multi-tenancy configuration](configuration.md#multi-tenancy-configuration-wp5) | [Verification baseline §9.1](verification-baseline.md#91-multi-tenancy-conclusions-2026-11-14), [table catalog](drafts/MULTI_TENANCY_TABLE_CATALOG.md), [progress ledger](drafts/MULTI_TENANCY_IMPLEMENTATION_PROGRESS.md) |
| Onboard human web users with SSO (host-layer OIDC BFF + `TenantResolver` bridge) | [Host-layer OIDC SSO](sso-oidc.md) | [Multi-tenancy configuration](configuration.md#multi-tenancy-configuration-wp5), [REST API: Authentication](rest-api.md#authentication) |
| Repeated real QA, two nodes and recovery gates | [Quality And Production Acceptance](quality-production-acceptance.md) | [Backup And Restore](backup-restore.md) |
| Integrate / debug HTTP APIs | [rest-api.md](rest-api.md) | Swagger: `/swagger-ui.html` |
| Prevent breaking HTTP contract changes | [API Compatibility Gate](api-compatibility.md) | Baseline `testdata/api-contract/openapi-baseline.json` |
| Connect a backend business service to the RAG data plane (N:1 shared collections, `hnsw.iterative_scan`, upsert `contentHash`, non-`ACTIVE` tenant `403`, `429 Retry-After`, and `SINGLE`/`STRICT` contract parity) | [Business Service Integration Guide](business-client-integration.md) | [REST API: Authentication](rest-api.md#authentication), [one-command acceptance](developer-reference.md#business-service-integration-readiness-verification), [active plans & STRICT provisioning](drafts/README.md) |
| Run versioned consumer contract acceptance and JSON/SSE client regression | [Client Consumer Contract Kit](client-contract-kit.md) | [Testing Guide: Client API](testing-guide.md#client-consumer-contract-kit) |
| Onboard an external Python/Node client to the OpenAI compatibility preview | [Client SDK Quickstart](client-sdk-quickstart.md) | [REST API: OpenAI compatibility preview](rest-api.md#openai-chat-completions-compatibility-preview) |
| Understand Files, PDF import, and Add to RAG | [File management and PDF-to-RAG workflow](file-management-and-pdf-rag.md) | [REST API: PDF and file artifacts](rest-api.md#pdf-and-file-artifact-apis) |
| Choose Collection retrieval scope for an external client | [REST API: External-client best practices](rest-api.md#external-client-best-practices) | [Deferred coverage-mode TODO](TODO.md#each_collection-retrieval-coverage-mode) |
| Synchronize external documents / content sources | [External Document Sync Client Guide](external-document-sync-client-guide.md) | [REST API contract](rest-api.md#external-documents-idempotent-synchronization), [one-command lifecycle verification](developer-reference.md#document-lifecycle-verification) |
| Review current future work / TODO | [TODO.md](TODO.md) | [Chinese TODO](TODO-zh-CN.md) |
| Assess current OpenAI Chat Completions compatibility, evidence, and improvement priorities | [OpenAI compatibility readiness and codebase context](openai-compatibility-readiness.md) | [REST API contract](rest-api.md#openai-chat-completions-compatibility-preview), [configuration reference](configuration.md) |
| Expose RAG as an OpenAI-compatible LLM provider (`/v1/chat/completions`, `LENIENT`, `ignore-client-tools`, live token streaming) | [REST API: OpenAI compatibility preview](rest-api.md#openai-chat-completions-compatibility-preview) | [Configuration: OpenAI server compatibility](configuration.md#openai-chat-completions-server-compatibility), [OpenAI compatibility readiness](openai-compatibility-readiness.md) |
| Plan embedding-model / vector migration | [Project context](project-context.md) | [Architecture](architecture.md) |
| Use JSONB structured-record retrieval | [REST API: JSONB Payload Retrieval](rest-api.md#json-structured-records--jsonb-payload-retrieval) | [External Document Sync Client Guide](external-document-sync-client-guide.md) |
| Run durable embedding jobs / quality regression | [Developer reference](developer-reference.md) | [Testing guide](testing-guide.md) |
| Govern or modify WebUI horizontal alignment | [WebUI horizontal-alignment guidelines](webui-alignment-guidelines.md) | [Testing guide](testing-guide.md) |
| Add a token, icon, or shared UI primitive, or trip the design-system gate | [WebUI design language](webui-design-language.md) | [Testing guide](testing-guide.md), `spring-ai-rag-webui/scripts/check-design-system.mjs` |
| Run the accessibility/responsive baseline, or trip axe, keyboard, or viewport specs | [WebUI accessibility and responsive baseline](webui-accessibility.md) | [WebUI design language](webui-design-language.md), `spring-ai-rag-webui/e2e/` |
| Domain customization | [extension-guide.md](extension-guide.md) | `demos/demo-domain-extension` |
| Write / run tests | [testing-guide.md](testing-guide.md) | [developer-reference.md](developer-reference.md) E2E section |
| Confirm supported PostgreSQL / pgvector versions and upgrade targets | [PostgreSQL support matrix](postgres-support-matrix.md) | [Testing guide](testing-guide.md), `scripts/verify-postgres-version-matrix.sh` |
| Answer “what has this repo actually proven?”, see current conclusions and known gaps, or triage a red gate | [Verification Baseline](verification-baseline.md) ([Chinese](verification-baseline-zh-CN.md)) | [scripts/gate-registry.mjs](../scripts/gate-registry.mjs), `.github/workflows/`, [quality-defaults.md](quality-defaults.md) |
| Plan, implement, accept, and deliver substantial work | [Planning, Implementation, And Acceptance Workflow](delivery-workflow.md) | [Current active plans](drafts/README.md), [Testing guide](testing-guide.md) |
| Production deploy | [DEPLOYMENT.md](DEPLOYMENT.md) | `docker/`, `k8s/` |
| Run multiple replicas / understand cross-instance semantics | [Multi-instance semantics](multi-instance-semantics.md) | [DEPLOYMENT.md](DEPLOYMENT.md), [Testing guide](testing-guide.md) |
| Troubleshooting | [troubleshooting.md](troubleshooting.md) | [Observability runbook](observability-runbook.md), “Common pitfalls” below |
| Agent / Claude collaboration | [AGENTS.md](../AGENTS.md) → this page | [project-context.md](project-context.md), [developer-reference.md](developer-reference.md) |
| Use grok-4.5 with Claude Code | [claude-grok-proxy.md](claude-grok-proxy.md) | `scripts/run-claude-grok.sh` |

Chinese counterparts use the same basename with a `-zh-CN` suffix where available.

---

## 2. Documentation map

### Product & getting started

| Doc | Description |
|-----|-------------|
| [README.md](../README.md) / [README-zh-CN.md](../README-zh-CN.md) | Project front door, features, quick start |
| [getting-started.md](getting-started.md) | First RAG Q&A from zero |
| [CONTRIBUTING.md](../CONTRIBUTING.md) | Contribution workflow |
| [CHANGELOG.md](../CHANGELOG.md) | Release notes |

### Design & implementation

| Doc | Description |
|-----|-------------|
| [architecture.md](architecture.md) | Modules, runtime model routing, three Chat modes, dual memory, domain extension |
| [chat-memory-rag-tool-calling.md](chat-memory-rag-tool-calling.md) / [中文](chat-memory-rag-tool-calling-zh-CN.md) | Current Spring AI Chat Memory, Modular RAG, and Tool Calling boundaries, gaps, and direction |
| [mcp-server.md](mcp-server.md) / [中文](mcp-server-zh-CN.md) | Streamable HTTP `/mcp`: read-only tools, per-call ACL, configuration, and real verification evidence |
| [project-context.md](project-context.md) | Stable modules, runtime behavior, security boundaries, and 1.0 baseline |
| [file-management-and-pdf-rag.md](file-management-and-pdf-rag.md) | Files versus Documents, PDF conversion artifacts, Add to RAG, and current lifecycle boundaries |
| [deletion-and-retention.md](deletion-and-retention.md) | Permanent/soft delete semantics, orphan definition, concurrent deletion, retention cleanup, and decision record |
| [rest-api.md](rest-api.md#external-documents-idempotent-synchronization) § External Documents — Idempotent Synchronization | External-client upsert, CAS, deletion/recovery, and synchronization best practices |
| [external-document-sync-client-guide.md](external-document-sync-client-guide.md) | External-client triple identity, incremental CRUD, retry/checkpoint, and search-readiness guidance |
| [business-client-integration.md](business-client-integration.md) / [中文](business-client-integration-zh-CN.md) | Credentials, binding, JSON Records, rotation, upgrades, and the contract gate for backend business services |
| [TODO.md](TODO.md) / [TODO-zh-CN.md](TODO-zh-CN.md) | Current follow-up work outside the public API and its revisit criteria |
| [extension-guide.md](extension-guide.md) | `DomainRagExtension` development |
| [IMPLEMENTATION_COMPARISON.md](IMPLEMENTATION_COMPARISON.md) | Comparison with reference projects; phase status |
| [hybrid-search-enhancement-plan.md](hybrid-search-enhancement-plan.md) | Hybrid search plan (may lag code) |
| [multi-model-enhancement-plan.md](multi-model-enhancement-plan.md) | Multi-model plan |
| [multi-model-external-config.md](multi-model-external-config.md) | External `models.json` config |
| [OpenAI compatibility readiness and codebase context](openai-compatibility-readiness.md) | Disabled-by-default preview, protocol matrix, code navigation, verification evidence, Starter boundary, and improvement priorities |
| [WebUI horizontal-alignment guidelines](webui-alignment-guidelines.md) / [中文](webui-alignment-guidelines-zh-CN.md) | WebUI defaults, justified centering exceptions, the `alignment-policy` gate, and verification commands |
| [WebUI design language](webui-design-language.md) / [中文](webui-design-language-zh-CN.md) | Token single source, icon rules, shared primitive contracts, the ten design-system gate violations, and why the gate must be able to fail |
| [WebUI accessibility and responsive baseline](webui-accessibility.md) / [中文](webui-accessibility-zh-CN.md) | axe WCAG 2.1 AA baseline, keyboard access, 375/768/1440 layout assertions, reduced motion, and screen-reader labels |
| [Current active plans](drafts/README.md) | Lists only work still being prepared or implemented; multi-tenancy was completed 2026-11-14 (WP1-WP12). Current conclusions and unverified items are in [verification baseline section 9.1](verification-baseline.md#91-multi-tenancy-conclusions-2026-11-14); design and red/green evidence is in the [progress ledger](drafts/MULTI_TENANCY_IMPLEMENTATION_PROGRESS.md), [implementation plan](drafts/MULTI_TENANCY_IMPLEMENTATION_PLAN.md), and [external reference lessons](drafts/MULTI_TENANCY_EXTERNAL_LESSONS.md) (Chinese). Code and evergreen docs remain authoritative |
| [Historical plan and implementation archive](drafts/archive/README.md) | Design and verification provenance only; not a default reading path for Agents |

### Config, API, data

| Doc | Description |
|-----|-------------|
| [configuration.md](configuration.md) | Configuration reference |
| [config-validation.md](config-validation.md) | Failure timing, message, and silent-degradation inventory per configuration class |
| [rest-api.md](rest-api.md) | REST API reference |
| [SSE-PROTOCOL.md](SSE-PROTOCOL.md) | Streaming protocol & heartbeat |
| [api-versioning.md](api-versioning.md) | `/api/v1` versioning |
| [postgresql-extensions.md](postgresql-extensions.md) | pgvector / pg_trgm / pg_jieba |
| [PostgreSQL + pgvector + pg_jieba Docker Guide](../docker/postgres-pgvector-jieba.md) / [中文](../docker/postgres-pgvector-jieba-zh-CN.md) | Self-contained multi-stage Dockerfile, one-click build script, and Mainland-China Docker Hub bypass guide |
| [pgvector-index-comparison.md](pgvector-index-comparison.md) | HNSW vs IVFFlat, etc. |

### Quality, ops, troubleshooting

| Doc | Description |
|-----|-------------|
| [testing-guide.md](testing-guide.md) | Unit / integration / E2E / coverage |
| [verification-baseline.md](verification-baseline.md) / [Chinese](verification-baseline-zh-CN.md) | Verification baseline: what each layer of gates proves, measured durations, dependencies, current conclusions, known gaps, and where to look first when red |
| [budget-settlement-safety.md](budget-settlement-safety.md) / [Chinese](budget-settlement-safety-zh-CN.md) | LLM budget settlement safety: no TTL refunds, late usage, cost caps, and client acceptance |
| [candidate-isolation-answer-contract.md](candidate-isolation-answer-contract.md) / [Chinese](candidate-isolation-answer-contract-zh-CN.md) | Candidate isolation, stage deadlines, optional answer contracts, and field diagnostics |
| [upstream-client-recovery.md](upstream-client-recovery.md) / [Chinese](upstream-client-recovery-zh-CN.md) | Upstream failures and recovery: classification, retry decisions, and client outcomes |
| [trustworthy-evaluation-admission.md](trustworthy-evaluation-admission.md) / [Chinese](trustworthy-evaluation-admission-zh-CN.md) | Trustworthy assertions, active diagnostics, and offline quality admission |
| [capacity-and-scale.md](capacity-and-scale.md) / [Chinese](capacity-and-scale-zh-CN.md) | Degradation curve at scale, N+1/full-scan fixes, and capacity boundaries |
| [mutation-testing.md](mutation-testing.md) / [Chinese](mutation-testing-zh-CN.md) | Mutation-testing record: surviving mutants and hollow-test risk in critical packages |
| [supply-chain-security.md](supply-chain-security.md) / [Chinese](supply-chain-security-zh-CN.md) | Dependency scan results, version overrides, and majors deliberately not taken |
| [developer-reference.md](developer-reference.md) | Copyable build, start, database, model, E2E, and release commands |
| [quality-defaults.md](quality-defaults.md) | Production retrieval defaults and goldenset measurement |
| [release-checklist.md](release-checklist.md) | 1.0 release gates and artifact checklist |
| [china-network-guide.md](china-network-guide.md) | Mainland China Docker / Maven / npm / Playwright network pitfalls |
| [troubleshooting.md](troubleshooting.md) | Symptom-based troubleshooting |
| [observability-runbook.md](observability-runbook.md) / [Chinese](observability-runbook-zh-CN.md) | Which metrics and log fields to check first (traceId, failure classes, async and scheduled context) |
| [DEPLOYMENT.md](DEPLOYMENT.md) | Deployment |
| [multi-instance-semantics.md](multi-instance-semantics.md) | Which state is shared when replicas use one PostgreSQL, which is process-local, and the deployment guard |
| `docs/prometheus/`, `docs/grafana/` | Metrics & dashboards |

### Agent / project collaboration

| Doc | Size policy | Description |
|-----|-------------|-------------|
| [CLAUDE.md](../CLAUDE.md) | **Very short** | Claude Code local start & hard tips |
| [claude-grok-proxy.md](claude-grok-proxy.md) | Guide | Minimum `run-claude-grok.sh` setup, overrides, and troubleshooting |
| [AGENTS.md](../AGENTS.md) | **Short** | Agent hub: principles + rules + map |
| [project-context.md](project-context.md) | Evergreen | Stable project knowledge for contributors and Agents |
| [developer-reference.md](developer-reference.md) | Reference | Build, runtime, model, E2E, and release commands |
| [delivery-workflow.md](delivery-workflow.md) / [中文](delivery-workflow-zh-CN.md) | Evergreen | Self-contained planning, resumable progress, acceptance gates, convergence reviews, and Git delivery |
| [.agents/skills/project-docs/](../.agents/skills/project-docs/SKILL.md) | Skill | Documentation-system workflow |
| [.agents/skills/pm-24x7/](../.agents/skills/pm-24x7/SKILL.md) | Skill | Optional always-on OpenClaw project-manager workflow |

OpenClaw local state such as `TOOLS.md`, `MEMORY.md`, `memory/`, and `HEARTBEAT.md` is intentionally gitignored and is not part of the project documentation system. Local state may link to these evergreen documents.
---

## 3. Code entry points

| Path | Purpose |
|------|---------|
| `spring-ai-rag-api/` | DTOs, SPI (`DomainRagExtension`, etc.) |
| `spring-ai-rag-core/` | Implementation + runnable `SpringAiRagApplication` |
| `spring-ai-rag-core/.../chat/`, `.../rag/` | Mode-aware Chat execution, Modular RAG, and Tool Calling |
| `spring-ai-rag-core/.../tenant/` | Multi-tenancy core: `TenantConfiguration`, `TenantContextFilter`, `TenantGucDataSource`, `TenantRlsVerifier`, `TenantTableCatalog`, `TenantEndpointDeclarationCatalog`, `TenantJobDispatcher` |
| `spring-ai-rag-core/.../config/RagProperties.java` | `rag.*` binding |
| `spring-ai-rag-core/src/main/resources/application.yml` | Main config (port 8081) |
| `spring-ai-rag-core/src/main/resources/db/migration/` | Flyway **V1..latest** |
| `spring-ai-rag-starter/` | Auto-config `GeneralRagAutoConfiguration` |
| `spring-ai-rag-documents/` | Chunking / cleaning / deterministic parsers |
| `spring-ai-rag-converter-docling/` | Optional Docling OCR converter plugin |
| `spring-ai-rag-cli/` | `rag-sync` CLI (`push` / `export` / `apply`) |
| `spring-ai-rag-webui/` | React admin UI + Digital Twin Workbench + `widget.js` |
| `spring-ai-rag-operator-console/` | Multi-tenant platform operator console |
| `docker/` | Digital Twin compose, all-in-one & `pg_jieba` Dockerfiles |
| `demos/` | basic / component / domain / multi-model |
| `scripts/` | Startup, E2E, OpenAI/jobs/JSONB, document-relocation, derivation-integrity, retrieval diagnostics/filters, embedding operations, managed quality, goldenset, and quality-regression verification |

---

## 4. Common pitfalls

Details: [troubleshooting.md](troubleshooting.md), [developer-reference.md](developer-reference.md).

1. **Do not put `/v1` on OpenAI / Embedding `base-url`**  
   Spring AI appends `/v1/chat/completions` or `/v1/embeddings`; a trailing `/v1` becomes `/v1/v1/...` → 401/404.
2. **Local runs need** `SPRING_PROFILES_ACTIVE=postgresql` (see `.env` / `CLAUDE.md`).
3. **Default HTTP port is 8081** for local, Docker, and Helm deployments.
4. **Vector dimension 1024** must match BGE-M3 / `VECTOR(1024)`; changing models means changing the DB too.
5. **WebUI** is a separate `npm` build, or copy into `spring-ai-rag-core/src/main/resources/static/webui/`.
6. **Tests equal production code**: `mvn test` must pass; run E2E after meaningful changes ([testing-guide.md](testing-guide.md)).
7. **Docker pulls time out in mainland China**: use `scripts/docker-build-local.sh`; do not hard-code a regional mirror in the Dockerfile ([china-network-guide.md](china-network-guide.md)).

---

## 5. External reference repos (local paths)

For design comparison only — not part of this repository:

| Path | Use |
|------|-----|
| `../spring-ai-skills-demo` | Spring AI ChatClient / Advisor / VectorStore |
| `../taisan/MaxKB4j` | Pipeline pattern, model abstraction |
| `../RuiChuangQi-AI/src/dermai-rag-service` | Hybrid search / rewrite / rerank origin |

Conclusions: [IMPLEMENTATION_COMPARISON.md](IMPLEMENTATION_COMPARISON.md).

---

## 6. Maintenance rules

- **Keep entry docs short**: `CLAUDE.md` and `AGENTS.md` hold hard tips + links only; sink stable context into `project-context*` and commands into `developer-reference*`.
- **Keep local state local**: OpenClaw state files are gitignored and may reference project docs, never the reverse.
- **Docs follow code**: config → `configuration*`; API → `rest-api*`; design → `architecture*`. **Keep EN/ZH pairs in sync** when both exist.
- **Plan docs** (`*-plan.md`, `drafts/`) may lag; prefer current code and
  evergreen reference/guides. Use `IMPLEMENTATION_COMPARISON.md` only as
  supplementary status and historical comparison.
- **Never commit secrets**; keys live only in `.env` (gitignored).
