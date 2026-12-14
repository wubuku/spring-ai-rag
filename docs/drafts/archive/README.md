# Historical Plan And Implementation Archive

> [English](README.md) | [中文](README-zh-CN.md)

This directory preserves completed, cancelled, or superseded plans, progress
ledgers, and point-in-time research. They support design provenance,
implementation history, and audit evidence. **They are not kept current with
the code and are not a default reading path for Agents.**

## When To Read It

- Investigating why a current design took its present form.
- Tracing a historical migration, acceptance run, or risk decision.
- Following an explicit pointer from an evergreen document to historical evidence.

For daily work, start with code, migrations, `docs/project-context*`, the
relevant evergreen guide/reference, `docs/TODO*`, and the
[current active plans under `docs/drafts/`](../README.md).

## Archival Rules

- Preserve the original filename, date, and context. Only repair relative links
  broken by the directory move.
- Do not continuously update versions, line numbers, test counts, or claims of
  current status in archived files.
- If a still-valid fact matters to daily development, extract it into a
  bilingual evergreen document instead of reviving the historical draft.
- New archived files use a `YYYY-MM-DD_` prefix. Related plan/progress files
  retain a recognizable shared topic name.

## Main Historical Topics

- 2026-12-15 WebUI visual redesign migration:
  [Stitch implementation, real-browser UX acceptance, and test-drift repairs](2026-12-15_WEBUI_REDESIGN_MIGRATION_PLAN.md).
  Stable navigation, mobile-card, and focus rules were extracted into the WebUI design language
  and project context. External Chat/Embedding provider limits remain point-in-time evidence.

- Batches archived on 2026-11-04 (plan and progress kept together):
  [Client SDK, structured evidence, and recovery](2026-10-16_CLIENT_SDK_EVIDENCE_READINESS_PLAN.md) ·
  [Client API real end-to-end and evidence](2026-11-04_NEXT_BATCH_CLIENT_API_E2E_EVIDENCE_PLAN.md) ·
  [Client contract governance, data lifecycle, and reliability](2026-11-04_NEXT_BATCH_CLIENT_GOVERNANCE_RELIABILITY_PLAN.md) ·
  [QA workbench and PDF](2026-11-04_NEXT_BATCH_QA_WORKBENCH_PDF_PLAN.md) ·
  [API compatibility, runtime evidence, and per-request trace](2026-11-04_NEXT_BATCH_API_EVIDENCE_TRACE_PLAN.md) ·
  [LLM budget and data governance](2026-11-04_LLM_BUDGET_AND_DATA_GOVERNANCE_PLAN.md) ·
  [WebUI unified design language](2026-11-04_WEBUI_UNIFIED_DESIGN_LANGUAGE_PLAN.md).

- Upstream failure classification, budgeted retries, Client recovery, and same-call diagnostics:
  [plan](2026-10-18_UPSTREAM_CLIENT_RECOVERY_PLAN.md) and
  [implementation, API/SDK/two-node/dev acceptance, and real-model quality limits](2026-10-18_UPSTREAM_CLIENT_RECOVERY_PROGRESS.md)
  (Chinese).

- Evidence snapshots and online capacity isolation:
  [plan](2026-10-18_EVIDENCE_SNAPSHOTS_ADMISSION_PLAN.md) ·
  [implementation, external Client contracts, real models, and development-stack acceptance](2026-10-18_EVIDENCE_SNAPSHOTS_ADMISSION_PROGRESS.md) (Chinese).

- Bounded Collection-coverage retrieval:
  [plan](2026-10-17_NEXT_BATCH_COLLECTION_COVERAGE_PLAN.md) and
  [implementation plus external Client API/SDK/live-retrieval acceptance](2026-10-17_NEXT_BATCH_COLLECTION_COVERAGE_PROGRESS.md).
- OpenAI compatibility and API keys: `2026-07-21_OPENAI_*`,
  `2026-08-14_API_KEY_*`
- Official Python/Node SDK external-client HTTP acceptance and complete Starter Bean Graph:
  `2026-10-16_NEXT_BATCH_OPENAI_SDK_STARTER_P0_*`
- Collections, retrieval scope, and Embedding Profiles:
  `2026-08-15_COLLECTION_*`, `2026-08-15_EMBEDDING_*`,
  `2026-08-16_MULTI_COLLECTION_*`
- JSONB, external-document synchronization, and file traceability:
  `2026-08-15_JSONB_*`, `2026-08-16_EXTERNAL_DOCUMENT_*`,
  `2026-08-16_FILE_RAG_*`
- Chat, WebUI, and later feature batches: `2026-08-17_*`, `2026-08-18_*`
- Document-lifecycle implementation ledger:
  `2026-08-19_DOCUMENT_LIFECYCLE_IMPLEMENTATION_PROGRESS.md`
- WeKnora first-batch document-processing stages and recovery:
  `2026-10-14_WEKNORA_FIRST_BATCH_DOCUMENT_PROCESSING_*`
- WeKnora second-batch citation protocol and streaming safety:
  `2026-10-14_WEKNORA_SECOND_BATCH_CITATION_STREAMING_*`
- Second-batch supplemental real-LLM acceptance:
  [M3/BGE-M3, SSE, and idempotent replay evidence](2026-10-14_CITATION_STREAMING_REAL_LLM_ACCEPTANCE.md)
  (Chinese)
- Third-batch chunking correctness, Profile, and read-only diagnostics:
  [plan](2026-10-14_CHUNKING_QUALITY_IMPLEMENTATION_PLAN.md) and
  [implementation/acceptance](2026-10-14_CHUNKING_QUALITY_IMPLEMENTATION_PROGRESS.md)
  (Chinese)
- Default features and automatic upgrades across the first three batches:
  [plan](2026-10-14_DEFAULT_FEATURES_AUTO_UPGRADE_PLAN.md) and
  [regression, migration, dev.sh, and real-model acceptance](2026-10-14_DEFAULT_FEATURES_AUTO_UPGRADE_PROGRESS.md)
  (Chinese)
- Unattended chunking upgrades after provider outages:
  [plan](2026-10-14_CHUNKING_UPGRADE_RECOVERY_PLAN.md) and
  [recovery, shared quotas, migrations, and real-model acceptance](2026-10-14_CHUNKING_UPGRADE_RECOVERY_PROGRESS.md)
  (Chinese)
- KNOWLEDGE Chat post-retrieval evidence assembly and completeness regression:
  [plan](2026-10-14_RETRIEVAL_CONTEXT_ASSEMBLY_PLAN.md) and
  [implementation, regression, and real-model acceptance](2026-10-14_RETRIEVAL_CONTEXT_ASSEMBLY_PROGRESS.md)
  (Chinese)
- API Route Policy declarations, real Spring MVC mapping self-check, and
  default denial for undeclared routes:
  [plan](2026-10-15_ROUTE_POLICY_SELF_CHECK_PLAN.md) and
  [implementation, regression, and startup acceptance](2026-10-15_ROUTE_POLICY_SELF_CHECK_PROGRESS.md)
- Client Consumer Contract Kit versioned external-client contracts, JSON/SSE
  consumer regression, OpenAPI additive-only validation, and real HTTP black-box
  acceptance:
  [plan](2026-10-16_CLIENT_CONSUMER_CONTRACT_KIT_PLAN.md) and
  [implementation, regression, and release acceptance](2026-10-16_CLIENT_CONSUMER_CONTRACT_KIT_PROGRESS.md)
  (Chinese)
- Local keyword/vector derivation decoupling:
  `2026-08-19_KEYWORD_VECTOR_DECOUPLING_*`
- External-document relocation and derivation-integrity repair:
  `2026-08-21_NEXT_HIGH_VALUE_FEATURES_*`
- Historical external Client integration-boundary plan:
  `2026-08-21_EXTERNAL_CLIENT_INTEGRATION_BOUNDARY_*`
- Managed API principal hardening and the superseded token-usage ledger:
  `2026-08-23_MANAGED_API_PRINCIPAL_HARDENING_*`,
  `2026-08-23_TOKEN_USAGE_LEDGER_*`
- Stopped implementation candidate for per-invocation LLM usage and configured
  cost observability:
  `2026-08-25_LLM_INVOCATION_USAGE_LEDGER_IMPLEMENTATION_CANDIDATE.md`
- Weighted RRF retrieval fusion and bounded rerank candidate pools:
  `2026-08-23_WEIGHTED_RRF_RETRIEVAL_*`,
  `2026-08-23_NEXT_HIGH_VALUE_FEATURES_*`
- KNOWLEDGE multi-query expansion budget and bounded fan-out:
  `2026-08-24_KNOWLEDGE_QUERY_EXPANSION_BUDGET_*`
- KNOWLEDGE multi-query evidence joining, heuristic CJK lexical reranking,
  title-aware relevance, and Latin/digit boundaries:
  `2026-08-24_KNOWLEDGE_EVIDENCE_JOINER_*`,
  `2026-08-24_HEURISTIC_CJK_RERANK_*`,
  `2026-08-24_TITLE_AWARE_HEURISTIC_RERANK_*`,
  `2026-08-24_BOUNDARY_AWARE_HEURISTIC_RERANK_*`
- Chat static resource knowledge, runtime Skills, allowlisted HTTP tools, and
  tool-aware memory: `2026-08-25_CHAT_RESOURCE_SKILL_MEMORY_EVOLUTION_*`
- External-projection identity bounds, full-data-plane ACL contracts,
  provider-failure preservation, and reproducible release manifests:
  `2026-08-25_EXTERNAL_PROJECTION_CONTRACT_CLOSURE_*`
- Operation-scoped `RAG_READ` / `RAG_WRITE` principal policy and central
  data-plane enforcement:
  `2026-08-26_OPERATION_SCOPED_API_CAPABILITIES_*`
- Business-binding capability profiles, generic Client lifecycle acceptance,
  and real-provider release closure:
  `2026-08-26_BUSINESS_BINDING_CAPABILITY_PROFILES_*`
- Managed-principal idempotent provisioning and runtime capability discovery:
  `2026-08-26_MANAGED_PROVISIONING_CAPABILITY_DISCOVERY_*`
- Durable Sync Run item receipts, status filtering, and stable terminal-run
  cursor traversal: `2026-08-26_SYNC_RUN_ITEM_RECEIPTS_*`
- External-integration runtime-limit discovery, data-plane operation rollups,
  and privacy-safe operability queries:
  `2026-08-27_EXTERNAL_INTEGRATION_OPERABILITY_*`
- Guarded Collection purge, permanent key tombstones, referenced-content
  cleanup, and event-driven embedding wake-up:
  `2026-08-28_COLLECTION_PURGE_AND_RETIREMENT_*`
- Managed API principal expiry warning, after-commit reconciliation, phase
  escalation, and notification claims:
  `2026-08-27_MANAGED_API_PRINCIPAL_EXPIRY_ALERTS_*`
- WebUI-wide work-context continuity, file discoverability, shared Dialog, and
  Files-workspace convergence: `2026-08-28_NEXT_HIGH_VALUE_FEATURES_*`

This list is only an aid for historical discovery. It does not state current
priority or capability status.
