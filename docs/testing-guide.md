# Testing Guide

[Budget settlement acceptance](budget-settlement-safety.md#4-verification-entry-points):
real PostgreSQL migration/concurrency and `python3 scripts/verify-budget-settlement-e2e.py` for four protocols,
in-flight TTL and crash recovery. Controlled providers do not replace real Embedding/LLM, SDK and dev.sh acceptance.

See [candidate isolation, stage deadlines, contracts, and field-level diagnostic acceptance](candidate-isolation-answer-contract.md#5-acceptance).
Controlled providers verify application behavior, not real model quality; retain API/PostgreSQL/SDK/real-model/dev.sh gates.

Additive capabilities: [trustworthy assertions, active diagnostics and offline quality admission](trustworthy-evaluation-admission.md); existing API contracts and ordinary Chat evaluation costs are unchanged.

## Repeated Real Quality And Two-Node Recovery

Run the two Python self-tests, then `python3 scripts/verify-quality-production-e2e.py` for repeated24-case
positive/negative gates, cross-node consistency/fairness/lease takeover and post-backup deletion/revocation/erasure gates.
After explicit payment authorization and private model environment injection, run
`python3 scripts/verify-quality-real-e2e.py --ack-paid-models --embedding-profiles profile_a,profile_b,profile_c`:
two providers each run 24 cases×3 rounds for three profiles (two different models at one dimension and one at another),
plus real Client JSON/SSE/SDK and HTTP rerank checks. Ordinary Chat does not start evaluation.
See [Quality And Production Acceptance](quality-production-acceptance.md) for commands, attribution, costs and trust boundaries.
Existing three-case smoke and single-node recovery entrypoints are unchanged; controlled success is not real-model quality.

Temporary nodes with different default-provider configurations must not share the database of an active
evaluation: every application instance may claim pending Evaluation tasks, and shutting down a temporary
node interrupts tasks it owns. Wait for evaluation completion or use an isolated database for extra diagnostics.
Retain orchestration-induced interruption records; do not attribute them to model quality or overwrite prior results.

## Dependency Resilience, Mixed Faults And Real Restore

Run `python3 scripts/verify-upstream-recovery-e2e.py` first to verify legacy envelopes, additive classification,
call counts, failed replay, Python/Node SDK recovery decisions and reservation release over real HTTP/PostgreSQL.
Refusals must be normal results; partial streams must not masquerade as complete answers. Controlled faults
do not replace repeated real embedding/LLM quality runs. See [Upstream Failures and Client Recovery](upstream-client-recovery.md).

```bash
mvn clean compile test-compile
python3 scripts/test-support/rag-backup-self-test.py
python3 scripts/verify-dependency-recovery-e2e.py
python3 scripts/verify-model-fallback-e2e.py
```

`verify-model-fallback-e2e.py` runs a real process with a two-provider
`models.json` and verifies primary/fallback routing: upstream 500 and timeout
switch to the fallback, 401/404 do not switch silently, candidate and token
budgets both prevent a fallback call, usage/cost land on the correct `model_ref`
and `purpose` at each model's own price, and logs separate the primary failure
from the fallback success. Evidence lives in `.verification/model-fallback/`;
Docker and Maven are required, so it is not part of the default fast gate.

This gate starts the actual service and its own pgvector container, covering embedding/rerank slow responses,
429/503/disconnects, capacity isolation, mixed Search/Native/OpenAI JSON/SSE/import/explicit QA, hard-restart lease
takeover, graceful restart, actual dump/restore, all-table equality, original bytes/vectors/permissions/deletions/API
and corrupt/nonempty/same-source negatives. Controlled upstreams are not real-model quality evidence: still run
the real BGE-M3/LLM, SDK and API-contract gates below. Private artifacts under `.verification/dependency-recovery/`
include fixture business data and must not be committed.

For optional longer load, `scripts/k6-load-test.js` adds `K6_PROFILE=reliability`, requiring `K6_DOCUMENT_ID`
to select an embedded disposable fixture. It creates/deletes no caller data; supply `API_KEY` securely via environment.
`RELIABILITY_P95_MS` defaults to 30000, `RELIABILITY_P99_MS` to 60000, `RELIABILITY_MIN_SUCCESS_RATE` to 0.5,
and `K6_OPENAI_MODEL` to rag-default. `RELIABILITY_VUS` defaults to 8 and `RELIABILITY_DURATION` to 30s.
Set `DEPENDENCY_RECOVERY_K6_IMAGE` (for example `grafana/k6:0.57.0`) on the isolated gate above to additionally
run a 2-VU/12s k6 gate requiring 100% normal-load success and exporting `k6-summary.json`.
The separate controlled-concurrency phase verifies higher-capacity pressure. Successful latency, success ratio, explicit 429 and unexpected errors are separate
metrics; empty Search is not success and real LLM calls do not inherit a universal 500ms gate.
See [Backup And Restore](backup-restore.md) for operational boundaries.

## Evidence Snapshot and Admission Acceptance

- `./scripts/verify-gated-it.sh UnassignedDocumentChatFencePostgresIntegrationTest`: real V1–V65 migrations,
  revision/hash/disable/delete/generation/chunker races and commit fencing, keyword SQL, and rejection of
  cross-revision neighbor expansion even when anchor text stays unchanged.
- `AdmissionServiceTest`, `AdmissionWebConfigTest`, `EvidenceSnapshotTest`, and
  `ChatExecutionServiceEvidenceSafetyIntegrationTest`: concurrency limits, background isolation, idempotent
  release, rejection before budgeting, JSON/stream unsuccessful commits, and history compatibility.
  `PerformanceConfigTest` covers four workers plus 64 queued tasks and explicit saturation rejection.
- Start the controlled provider with
  `python3 scripts/test-support/evidence-admission-provider-stub.py --port 18186`.
  On a disposable backend only, route test model `fixture/controlled` to `http://127.0.0.1:18186`,
  make it the default Chat model, configure KNOWLEDGE alias `rag-default` and PLAIN alias `rag-plain`,
  set `rag.admission.max-model-calls=1` and `rag.admission.max-requests>=2`, and disable model retries
  and query rewriting; set `rag.chat.knowledge.max-retrieval-queries=1` so query expansion cannot reach the provider
  before retrieval. See the [external model registry](multi-model-external-config.md) for its format.
  Set `EVIDENCE_ADMISSION_BASE_URL`, `EVIDENCE_ADMISSION_STUB_URL`, and `EVIDENCE_ADMISSION_API_KEY`
  for that backend, then run `python3 scripts/verify-evidence-admission-e2e.py`.
  It checks Native/OpenAI 429 with Retry-After, no rejected provider call, unaffected health/Search,
  recovery after release, JSON/SSE conflicts during generation, absent successful history, and fixture cleanup.
- To isolate HTTP request limits, configure a disposable backend with `rag.admission.max-requests=1`
  and `rag.admission.max-model-calls>=2`, then run the same script with
  `EVIDENCE_ADMISSION_REQUEST_LIMIT_ONLY=1`. It covers versioned Native routes, the legacy Chat alias,
  Search, OpenAI, health/model-discovery bypass, and JSON/SSE release and recovery.
  Do not share the work database between real Evaluation acceptance and a controlled-provider server:
  another worker may claim the run, invalidating its attribution to the intended real model service.

Controlled providers prove fault timing and protocol behavior, not real model quality. Separately run
`scripts/real-llm-e2e-smoke.sh` with real BGE-M3 and LLMs, managed QA, and SDK live acceptance;
run report-based gates only after the full `mvn test`. Operate only owned services, ports, and disposable
databases; never stop another project's process to free a port.

> 📖 [English](testing-guide.md) · 📖 [中文](testing-guide-zh-CN.md)

> Spring AI RAG project philosophy on testing: "Tests are production code" — write tests alongside code, `mvn test` must pass before considering work done.

> **Standing rules** (project requirement — do not weaken):  
> - Production code and tests are written together and treated equally  
> - Work is “done” only when `mvn test` fully passes  
> - After REST endpoint changes, run E2E (`scripts/e2e-test.sh`)  
> - After WebUI changes, run Playwright (`scripts/webui-e2e-test.js` / `npm run test:e2e`)  
> - After meaningful improvements: restart the service → confirm `http://localhost:8081` is up → run regression  

For native Chat citation/streaming changes, the regression also covers
request-local `sourceHandle`/legacy `citationId` aliases, deterministic SSE
`sequence` ordering, keyed replay de-duplication, and OpenAI-compatible stream
isolation. Focused evidence includes `CitationRegistryTest`,
`RagChatControllerStreamEventTypesTest`, `RagChatControllerNativeSnapshotTest`,
and `spring-ai-rag-webui/src/hooks/useSSE.test.ts`.

Doc hub: [index.md](index.md) · Commands: [developer-reference.md](developer-reference.md) · Plan-to-delivery workflow: [delivery-workflow.md](delivery-workflow.md)

## Testing Pyramid

```
    ┌──────────┐
    │  E2E Tests │  scripts/e2e-test.sh
    ├──────────┤
    │ Integration │  @SpringBootTest
    ├──────────┤
    │   Unit     │  JUnit 5 + Mockito
    └──────────┘
```

## Quick Start

```bash
# Run all unit + integration tests
set -a; source .env; set +a; mvn test

# Test only a specific module
mvn test -pl spring-ai-rag-core

# Run a specific test class
mvn test -pl spring-ai-rag-core -Dtest=RagDocumentControllerTest

# Skip tests during build
mvn clean package -DskipTests
```

## Foundation Acceptance: Clean Cold Start, Flyway Upgrade Paths, Concurrency And Idempotency, Backup/Restore, And API Compatibility

Each item has a repeatable entry point; run at least one after changing builds,
migrations, concurrency paths, backup tooling, or HTTP contracts.

| Item | Command | Coverage |
|------|---------|----------|
| Clean-environment cold start | `./scripts/verify-clean-clone.sh` | clone into a temp dir → temp DB → `.env`(mock) → `mvn -B -DskipTests install` → demo health → collection → documents → embed → search → chat; auto-cleanup |
| Flyway dual paths | `./scripts/verify-flyway-schema-paths.sh` | empty→latest vs empty→V30→latest produce byte-identical schema; early data survives; re-running migrate on the latest DB preserves data |
| Concurrency and idempotency | `./scripts/verify-concurrency-idempotency.py` | parallel create of one collectionKey; parallel update/delete and interleaved reads of one document; parallel same-name uploads with and without an Idempotency-Key; different-key isolation; parallel same/different-revision external upserts; parallel ASYNC reindex coalescing; keyset streaming export under concurrent writes; parallel quota consumption; parallel JSON upsert of one external identity; asserts no duplicate rows, no lost updates, no 5xx except 409/429, and no missed/duplicated export rows, and checks unique constraints/conditional writes. Runs three times by default as the stability gate. Registry: `scripts/testdata/write-endpoints.json` |
| SSE concurrency resource boundaries | `./scripts/verify-sse-concurrency.py --burst 20` | real PostgreSQL + Spring Boot + mock: 16 per key / 64 globally, request 17 gets HTTP 429 `TOO_MANY_REQUESTS` without queueing, exactly 2 heartbeat threads at peak plus RSS delta, admission lease reclaimed after client disconnect and upstream idle timeout; `Last-Event-ID` resume and malformed-cursor replay; `SseEmitter` and thread prefixes do not accumulate after two bursts; refuses `--burst > 64` |
| Concurrency latency baseline and regression gate | `./scripts/run-concurrency-benchmark.py`; `./scripts/verify-performance-baseline.py --run --profile quick` | real PostgreSQL + mock at concurrency 1/8/32 for vector/hybrid search, document create, upload parse, embedding pipeline and export: throughput plus p50/p95/p99 against `scripts/testdata/performance-baseline.json`; p95 ≤ 2.5×, p99 ≤ 3×, throughput ≥ 0.3×, with wide absolute caps |
| Slow SQL and query plans | `./scripts/verify-query-plans.py --docker` | disposable pgvector container with `pg_stat_statements`: top SQL after 40 retrieval rounds + 10 exports; asserts `vector_ann` uses HNSW and `rag_embeddings` is not Seq Scanned, and export/title keyword paths hit their indexes |
| Long soak | `./scripts/run-bounded-soak.py --minutes 12 --pid <pid> --dsn <dsn>` | 12-minute mixed load sampling threads/heap/RSS/FDs/DB connections/GC every 15 s; first/last-quarter median gate (1.5× + absolute cap), monotonic growth fails; nightly runs the 10-minute short form |
| Backup/restore drill | `./scripts/verify-backup-restore-drill.py` | seed real data → quiesce → `rag-backup.py backup` → verify → restore into a fresh DB → compare every table's row count/digest, Flyway continuity and HNSW `EXPLAIN` → health+search+chat on the restored DB; concurrent-write native snapshot proves no torn rows |
| Deletion integrity audit | `./scripts/verify-deletion-integrity.py` | delete documents/Collection/files/import batch/evaluation/feedback → whole-database orphan scan → same-id/idempotency rebuild → batch failure rollback → stats and capacity counters return to normal |
| Multi-instance two processes | `./scripts/verify-multi-instance-e2e.py` | two real processes (18086/18087 by default) on one PostgreSQL: concurrent Flyway startup applies migrations once; keyed SSE resume with `Last-Event-ID` across instances with no duplicates or gaps, unkeyed stream starts a fresh full turn; same idempotency key concurrently produces one side effect; two workers consume one job batch without double writes and takeover after SIGKILL once the lease expires; writes on A immediately visible on B, revoked credentials rejected immediately; shared rate limits not multiplied by replicas |
| Security boundary full-entry regression | `./scripts/verify-security-boundary.py` | real PostgreSQL + mock provider: restricted NORMAL key cannot cross Collections or principals across search/chat/collections/upload/PDF-to-RAG/files tree·raw·preview/evaluation/feedback; path traversal rejected; root keeps the global view |
| Browser security headers and injection surface | `./scripts/verify-browser-security-headers-e2e.py` | real process + real Chromium: CSP/nosniff/Referrer-Policy/X-Frame-Options/Permissions-Policy on `/webui/`, API, SSE, and error responses; no HSTS over HTTP and HSTS with `X-Forwarded-Proto: https`; page load, chat SSE, upload, search, and export remain usable under CSP; inline `<script>` and `onclick` injections are rejected and raise `securitypolicyviolation`; model output containing `<script>` renders as text |
| Resource saturation and degradation | `./scripts/verify-resource-saturation-e2e.py` | disposable pgvector container + real process: pool exhaustion → 503 `DATABASE_UNAVAILABLE` + `Retry-After: 5` (bounded queueing, not a hang), slow query → 504 `DATABASE_TIMEOUT`, database stop/start recovers to 200 without a restart, no connection leak, health DOWN→UP |
| Upload and storage boundaries | `./scripts/verify-upload-boundaries-e2e.py` | real process: per-file/whole-request oversize → 413 `PAYLOAD_TOO_LARGE` (rejected while parsing), concurrent and aborted uploads leave no temp files, unwritable multipart directory → 503 `UPLOAD_STORAGE_UNAVAILABLE`, PDF over-limit 400 before reading plus `pdf-import-*` cleanup on failure |
| Time-zone and locale independence | `./scripts/verify-timezone-consistency-e2e.py` | boots one real process on the same temp DB with `TZ=Asia/Shanghai`, `UTC`, then `America/New_York`: DB/API timestamps are UTC, `exportedAt` carries `Z`, date parameters accept `Z`/`+00:00`, TTL cutoff equals UTC now-30d, log timestamps carry an explicit offset, health UP; cron `zone` and DST day arithmetic are covered by `TimeZoneEnvironmentPostProcessorTest` |
| Collection export round-trip | `./scripts/verify-collection-export-roundtrip-e2e.py` | real process + deterministic mock vectors: export 3 documents → import into a new Collection → `embed-vector-reembed` → identical document count/externalId/title/content/metadata/size, chunk fingerprint, 1024-d vector fingerprint, and top-k/scores for the same query; also asserts export JSON contains no chunks/vectors (not a recoverable backup) |
| API compatibility | `node scripts/verify-openapi-breaking-change.mjs --self-test`; `./scripts/verify-api-compatibility.sh` | removed operation/field/response, type change, newly required, removed enum value are breaking; added optional fields are not; baseline is `testdata/api-contract/openapi-baseline.json` |
| Build reproducibility | `./mvnw -v` (pinned 3.9.14), `mvn -o -B -DskipTests compile`, `cd spring-ai-rag-webui && npm ci --dry-run` | wrapper version, offline build, lockfile consistency |

The cold-start script uses the bundled mock provider (`scripts/run-mock-llm.sh`); it
proves the pipeline runs, not real-model answer quality. With the mock you need
`RAG_RETRIEVAL_MIN_SCORE=0` and an Embedding Profile matching the V25 seed, otherwise
the Active Collection rejects writes because its profile has no runtime configuration.

Verification scripts resolve database connection settings in this order: **process
environment → workspace `.env` → script default**. CI does a clean checkout with no
`.env`, so `POSTGRES_HOST/PORT/USER/PASSWORD` must arrive through the job environment.
Treating the presence of `.env` as a precondition silently collapses those variables to
their defaults — the nightly soak once failed startup with
`SCRAM-based authentication, but no password was provided` for exactly that reason.
The precedence is pinned by `scripts/test-support/local-stack-env-self-test.py`, which
runs with `scripts/verify-project-tests.sh` in the PR fast layer.

The saturation script starts its own disposable `pgvector/pgvector:pg16` container on a
random port and explicitly overrides the LocalStack connection settings, so its
database stop/start drill never touches the day-to-day database referenced by `.env`.
The upload script uses only a `rag_upload_*` temporary database and a controlled
multipart temp directory, and cleans both up.

The Flyway script only creates/drops `rag_flyway_*` temporary databases; the early
version defaults to V30 and can be changed with `--early`. Before comparison it ignores
comments, `SET`, owner/ACL, and `\restrict` lines.

The concurrency/idempotency script creates only `rag_concurrency_*` temporary databases
on port 18086 and drops them on exit. It drives real PostgreSQL with concurrent HTTP
requests and never relies on pessimistic locks. The backup/restore drill creates
`rag_backup_drill_*` and `*_restore` databases; `--keep` retains the scene for debugging.
When the client major version is newer than the server (for example client 17 against
server 16), `rag-backup.py` falls back to plain-SQL restore and strips the unsupported
`SET transaction_timeout` and `\restrict` directives; matching majors keep native
`pg_restore`.

### Concurrency and idempotency semantics (real PostgreSQL)

`verify-concurrency-idempotency.py --repeat 3` runs three rounds as the stability gate
(the script defaults to one round);
`EmbeddingJobsPostgresIntegrationTest` exercises job leases and preemption over multiple
real PostgreSQL connections. Pessimistic locks are forbidden: coordination relies only on
unique constraints, conditional writes/CAS, version columns, and bounded retries.

| Scenario | Normalized outcome | Conflict boundary |
|----------|--------------------|-------------------|
| Parallel create of one collectionKey | the unique constraint allows one row and exactly one 2xx | the rest get 409 `DUPLICATE_RESOURCE` |
| Parallel PATCH of one document with expectedDocumentRevision | exactly one success, revision advances by 1, final content equals the winner | the rest get 409 `CONCURRENT_MODIFICATION` (optimistic lock at write time) or `DOCUMENT_REVISION_CONFLICT` (check fails after reading a newer revision); the client re-reads and retries |
| Delete interleaved with reads / repeated deletes | delete succeeds once; reads see only 200/404 with no torn 200 content; a read after delete is 404 | repeated deletes get 404/409; never 5xx |
| Parallel upload with the same Idempotency-Key | converges to one documentId and one idempotency record | 409 while the same key is in progress |
| Parallel upload without a key | each request is an independent document and all 8 writes persist | upload uses `DeduplicationScope.NONE` by design; callers must send an idempotency key if they need deduplication |
| Different Idempotency-Keys in parallel | each key converges to its own document with no cross-talk; serial replay returns `REPLAYED` | same key with a different payload gets 409 `DOCUMENT_REVISION_CONFLICT` (the current contract does not distinguish key reuse) |
| Parallel reindex of one document | active jobs coalesce into one generation; chunks/vectors exist once under their unique constraints | a request arriving after a terminal job legitimately starts a new generation |
| Parallel same-revision external upsert | one row and one history version; repeated requests stay `UNCHANGED` | — |
| Parallel different-revision external upsert with expectedSourceRevision | converges on one candidate; the first committer wins and the final state matches it exactly | every request for the other candidate gets 409 `DOCUMENT_REVISION_CONFLICT` |
| Keyset streaming export under concurrent writes | every returned row appears once; row count equals the snapshot count; rows that exist at request start and are not deleted during traversal are never missed | the export count is a request-start snapshot, not a transaction snapshot: concurrently deleted rows may be absent and concurrently inserted rows usually do not appear because of keyset order and the count cap |

Known boundaries:

- External upserts without `expectedSourceRevision` have no CAS protection and concurrent
  writes are last-write-wins in commit order; pass the expected revision when deterministic
  convergence is required.
- The business unique key of a Collection is `collectionKey`
  (`uk_rag_collection_collection_key`); `name` is not unique, so same-name collections
  with different keys may coexist.
- Collection write-version CAS uses 16 bounded retries; extreme contention beyond that
  still returns 409 `CONCURRENT_MODIFICATION` and the client retries.
- Embedding job lease expiry/preemption is covered on real PostgreSQL by
  `EmbeddingJobsPostgresIntegrationTest#expiredLeaseCannotHeartbeatOrWriteAfterAnotherExecutionReclaimsJob`
  and related tests: a stale execution cannot commit, the reclaiming execution ends
  `SUCCEEDED`, and vector rows are not duplicated.
- Graceful shutdown recovery is covered by
  `EmbeddingJobsPostgresIntegrationTest#gracefulShutdownRequeuesOwnedLastAttemptForImmediateTakeover`:
  the stopping worker's active job returns to `QUEUED`, its interrupted attempt is returned,
  and a replacement can claim it without waiting for the 120-second lease to expire.

The Maven Wrapper keeps the official `distributionUrl`; in restricted networks override
it per run with `MVNW_REPOURL=https://maven.aliyun.com/repository/public ./mvnw ...`
instead of hardcoding a regional mirror. `mvn -o` proves an offline build after dependencies
were warmed once online; it is not a zero-cache offline install. The WebUI lockfile is
fixed by `package-lock.json` (lockfileVersion 3) plus `packageManager: npm@10.9.2`.

## Client API, Evidence Safety, And Trace Acceptance

This batch is accepted primarily through the external Client API; a passing
WebUI suite cannot replace these checks. Start with the static contract helper
and deterministic evidence-safety regression:

```bash
node scripts/lib/api-contract-check.mjs --self-test
mvn -pl spring-ai-rag-core -am \
  -Dtest=com.springairag.core.chat.ChatExecutionServiceEvidenceSafetyIntegrationTest,com.springairag.core.evaluation.EvidenceAssessmentEvaluatorTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

After the service is running, execute the versioned OpenAPI/black-box contract
gate. It checks paths/methods, request/response fields, error envelopes,
`X-Trace-Id`, and retrieval-trace query correlation. Set `API_CONTRACT_RUN_LIVE=1`
with a query and key to add real Search/Chat smoke:

```bash
API_CONTRACT_BASE_URL=http://127.0.0.1:8081 \
  ./scripts/verify-api-compatibility.sh
API_CONTRACT_RUN_LIVE=1 \
API_CONTRACT_API_KEY="$RAG_ROOT_API_KEY" \
API_CONTRACT_QUERY='RAG' \
  ./scripts/verify-api-compatibility.sh
```

The regression must cover Native Chat JSON/SSE, OpenAI-compatible JSON/SSE,
Search, error responses, ACL isolation, idempotent replay,
`evidenceAssessment`, safe-answer non-leakage, and the distinct semantics of
`X-Trace-Id` versus `X-RAG-Retrieval-Trace-Id`. Successful `scripts/dev.sh`
startup plus external-client black-box checks are stronger completion evidence
than a working WebUI page.

Asynchronous Collection Purge also has a model-free black-box against a running service. The service
must use a disposable PostgreSQL database with Collection Purge enabled and an environment Root API
Key configured. Optionally provide a second authorized admin API key to verify owner isolation; the
script creates and retires only one uniquely named empty Collection.

```bash
BASE_URL=http://127.0.0.1:8081 \
RAG_ROOT_API_KEY="$RAG_ROOT_API_KEY" \
OTHER_ADMIN_API_KEY="${OTHER_ADMIN_API_KEY:-}" \
  ./scripts/async-collection-purge-http-smoke.sh
```

It exercises async preview, legacy synchronous-apply rejection, `202`/`Location`/`Retry-After`,
idempotent replay and conflict, worker completion, and durable status/result reads over real HTTP.
When `OTHER_ADMIN_API_KEY` is set, it also asserts foreign-owner reads return 404. This smoke does not
replace real-model, Native/OpenAI JSON/SSE, full error-matrix, or PostgreSQL multi-instance recovery
acceptance, and must never target a production service containing caller data.

The same lifecycle has an isolated random-port HTTP + Testcontainers PostgreSQL integration test:
`./scripts/verify-gated-it.sh CollectionPurgeHttpPostgresIntegrationTest`; its switch is
`-Dcollection-purge-http.it.enabled=true`. The full gated suite also runs it.

Deletion semantics and orphan criteria have an isolated PostgreSQL suite:
`./scripts/verify-gated-it.sh DeletionConsistencyPostgresIntegrationTest`, gated by
`-Ddeletion-consistency.it.enabled=true`. It covers chunks/vectors/versions/references/
idempotency consistency after permanent delete, session-delete references, no retrieval
hits after deletion, and concurrent delete-vs-retrieval / purge-vs-import end states with
no orphans or deadlocks. Semantics and the retention decision live in
[Deletion Semantics and Data Retention](deletion-and-retention.md).

Retrieval correctness is verified by an isolated PostgreSQL suite driven by deterministic
fake embeddings:

`./scripts/verify-gated-it.sh RetrievalCorrectnessPostgresIntegrationTest`, gated by
`-Dretrieval-correctness.it.enabled=true` and also run by the nightly full gated layer. It
does not depend on real model quality and covers collection/metadata/tag/`documentId`
intersection with `minScore`, weighted RRF over the real `pg_trgm` keyword channel plus
single-sided/empty degradation, zero-weight channel semantics, vector fallback when the
keyword index fails, heuristic/HTTP rerank degradation with provenance preserved, citations
that only reference actually recalled chunks and never cross collections, no citations after
deletion, and deterministic repeated searches.

## One-command Documentation Verification

`scripts/verify-project-docs.sh` codifies the project-documentation checklist: OpenClaw local-state isolation, `.agents/skills/` trackability, relative links, EN/ZH heading structure, entry size limits, fixed project conventions, documented commands, shell syntax, whitespace, and added-line secret scanning.

```bash
./scripts/verify-project-docs.sh
```

The default release verification also runs this gate.

### Docs-code truth reconciliation

Beyond formatting and links, `scripts/verify-docs-code-truth.mjs` reconciles every fact
copied into the docs with its source: Flyway version range, default/dev-stack/real-E2E
ports, default profile, embedding dimensions, `scripts/*` and `npm run *` references,
`/api/v1/rag/...` endpoint fragments, `rag.*` config keys, and module directories.
It runs as part of `scripts/verify-project-docs.sh`, and its self-test proves each rule
rejects drift as well as passing a clean tree.

```bash
node scripts/verify-docs-code-truth.mjs
node scripts/verify-docs-code-truth.mjs --self-test
```

## One-command Release Verification

`scripts/verify-release.sh` codifies the 1.0 release gates, including embedded-WebUI reference, file-existence, and Git-trackability checks. Per-step stdout/stderr, a status table, and a Markdown summary are written to `target/release-verification/<run-id>/`:

```bash
# Default: static checks, Maven, WebUI, Playwright, Helm, Docker
./scripts/verify-release.sh

# Reuse an existing node_modules directory
./scripts/verify-release.sh --skip-npm-ci

# Add HTTP E2E and goldenset against a running PostgreSQL-profile service
BASE_URL=http://127.0.0.1:8081 \
  ./scripts/verify-release.sh --with-runtime-e2e --with-goldenset

# Add versioned live retrieval regression against a running service
BASE_URL=http://127.0.0.1:18081 \
  ./scripts/verify-release.sh --with-quality-regression

# Check current and compatible successful embedding statuses without a server
./scripts/run-retrieval-regression.sh --self-test

# The real-LLM server normally runs on 18081 via start-real-e2e-server.sh
./scripts/verify-release.sh --with-real-llm

# Complete local gate: start a PostgreSQL-profile server, run HTTP E2E,
# goldenset, quality regression, and real-LLM smoke, archive logs, then stop it
./scripts/verify-release.sh --with-local-runtime
```

`--with-local-runtime` requires PostgreSQL/pgvector plus working database, embedding, and chat-LLM settings in `.env`. It exclusively owns port `18081` by default and fails when the port is occupied, so it never reuses or kills an unrelated service. Override the port with `RUNTIME_SERVER_PORT`. On success, failure, or interruption, the script archives its logs and stops the service it started.

The service-first focused gate for this batch is:

```bash
./scripts/verify-next-high-value-features.sh
```

It covers the `KNOWLEDGE_QA` deterministic hard gate, legacy suite-definition compatibility,
owner ACL, PDF resource budgets, document-processing compilation, WebUI type/i18n/design checks,
Vitest, production build, documentation checks, and concurrency-lock rules. It does not call a
real model automatically. Real `KNOWLEDGE` evaluation runs only when an Evaluation Run is
explicitly started; provider-backed acceptance should start the server with
`scripts/start-real-e2e-server.sh` and then run the relevant smoke.

The release script can include the same gate:

```bash
./scripts/verify-release.sh --with-next-high-value
```

Docker uses a mainland-China mirror first and falls back to official sources. See the [mainland China network guide](china-network-guide.md). External-service failures must remain failed or explicitly skipped; they must not be reported as a release pass.

When the user permits real LLM acceptance, first pass the related Mock unit and
integration tests plus Mock Playwright, then run the real smoke. Do not use
high-latency real calls as a substitute for basic path coverage. Watch or poll
service logs during the run so authentication, model-name, rate-limit, timeout,
and response-protocol errors are detected early. A non-`main` worktree uses
isolated `BACKEND_PORT` and `FRONTEND_PORT` values plus a disposable test
database; prefer `scripts/dev.sh`, which loads `.env`, for the joint stack.
The real smoke requires the complete `RAG_EMBEDDING_*` contract and rejects
retired `RAG_EMBEDDING_URL`/`SILICONFLOW_*` names. If the local `.env` points
`MODELS_CONFIG_FILE` at an old registry, remember that the registry fully
overrides YAML and can route Chat to a different provider; verify the effective
model through logs and `/api/v1/rag/models`, or explicitly disable that file for
a direct-provider smoke.

Every real smoke that starts Spring/Flyway must explicitly inject a disposable or dedicated
`SPRING_DATASOURCE_URL`; setting only `POSTGRES_DATABASE` is insufficient. The launcher performs a
read-only `current_database()` assertion before migrations, repeats it after readiness, and verifies
the JDBC target in the startup log. It refuses the shared default database `spring_ai_rag_dev`, an
identity mismatch, or a mismatched logged target. This hard gate prevents `.env`'s
`SPRING_DATASOURCE_URL` from redirecting a test intended for another database.

## CI Layers: PR Fast Layer And Nightly Long-Running Layer

Test capability is a mechanism only when every change runs it. This repository
splits verification into two layers; the boundary lives in the workflows instead
of in someone's memory:

| Layer | Trigger | Workflow | Includes | Excludes |
|-------|---------|----------|----------|----------|
| PR fast | push to `main`/`develop`, PR to `main`; a newer commit cancels the stale run | `.github/workflows/ci.yml` | `mvn test` (including `OpenApiContractTest` and `WebUiRouteContract`), `verify-project-tests.sh`, `verify-project-docs.sh`, Flyway migration inventory, WebUI lint/unit/coverage thresholds/build/mock E2E | gated PostgreSQL, real models, goldenset, soak, `*-real.spec.ts` |
| Long-running | daily 18:00 UTC (02:00 Asia/Shanghai) and manual `workflow_dispatch` | `.github/workflows/nightly.yml` | gated PostgreSQL (33 suites), upstream/embedding failure modes (controlled provider + isolated PG, no real models), crash consistency (real `SIGKILL`) and the endpoint behaviour runtime matrix (controlled provider + isolated PG), real LLM smoke + goldenset + retrieval regression (MiniMax), real LongCat smoke + failure semantics/budgets (`real-llm-longcat`), concurrency latency baseline and query-plan gates, bounded soak with thread/heap/connection/FD trends, real WebUI specs that need no manual fixtures, and the packaged WebUI suite (18081, missing chunk/reconnect/CSP) | `alerts-real` (needs preset alert/delivery IDs) and `rerank-document-diversity-real` (needs a rerank fixture) |

The PR layer is bounded by job-level `timeout-minutes` (backend 45, webui 30).
Gated IT takes about 9–19 minutes locally; keeping it in the PR layer would push
feedback past twenty minutes, so it runs only in nightly. Each nightly job has
its own timeout (90/60/60/60/75/30/75/75 minutes) and they do not block each other.

The failure-modes job runs `python3 scripts/verify-upstream-recovery-e2e.py`
(chat 500/429/timeout/connection drop/malformed response/SSE truncation, history
residue, metrics and logs) and `python3 scripts/verify-embedding-failure-e2e.py`
(upload/import/retrieval degradation, bounded calls, no half-written vectors).
Both bring their own isolated PostgreSQL container and controlled provider, so
they need no real-model secrets and stay out of the PR layer.

The resilience job runs two scripts:

- `python3 scripts/verify-crash-consistency-e2e.py`: real PostgreSQL + mock
  provider + `SIGKILL`, four scenarios — an embedding job killed mid-flight, a
  batch upload killed mid-flight, a chat SSE stream killed mid-flight, and an
  idempotent chat request killed mid-flight. Each asserts eventual convergence:
  no job stuck in `INDEXING`/`PROCESSING`, an expired lease handed to a restarted
  instance, `chunk_count` equal to the vector row count, retries that never stay
  409, and no half-written history message. The observable convergence bounds
  are in the script header: **embedding 60 s** (30 s lease + 10 s scan + 20 s
  margin) and **chat session/idempotency 45 s** (30 s lease + 15 s retry margin).
- `python3 scripts/verify-endpoint-behavior-e2e.py`: runs the matrix against a
  real process — 195 endpoints × unauthenticated 401, invalid parameter 400,
  missing resource 404 (or a documented exception the matrix states a reason
  for), plus 21 success probes (JSON / SSE / multipart / the `/v1`
  OpenAI-compatible surface). The static half,
  `node scripts/verify-endpoint-behavior-matrix.mjs`, runs in the PR layer
  (`verify-project-tests.sh`); a newly documented endpoint with no matrix entry
  fails immediately.

Both scripts carry their own isolated PostgreSQL and controlled provider, so
neither needs a secret.

### Real-Model Failure, Budget and Provider Neutrality

`python3 scripts/verify-real-llm-failure-e2e.py` is the **real-call** layer: it
stays out of the PR fast layer and runs only with `REAL_LLM_FAILURE_E2E=1` or
`--run`; otherwise it prints `SKIP` and exits 0. Secrets come only from `.env`,
and the script never prints keys or `Authorization`; logs keep only paths,
statuses and the first 200 bytes of an upstream error body. It starts an
isolated instance through `scripts/start-real-e2e-server.sh` on a random
20000–29999 port and creates its own one-off database, so it never touches
8081/18081.

Coverage:

- Real non-stream chat, SSE (non-empty content plus an `evidenceAssessment`
  terminal event) and AGENT tool calling with cited sources.
- Measured `base-url` composition: `https://api.longcat.chat/openai` becomes
  `/openai/v1/chat/completions`; configuration must still omit `/v1`.
- Fault injection still forwards real upstream requests: a local fault proxy
  injects 429/5xx/timeout/truncation into the real chain and asserts HTTP status,
  `X-RAG-Failure-Class`, `failureDetails`, `Retry-After` and bounded retries.
  It also checks that a client abort leaves no dangling turn and that an
  upstream SSE disconnect ends with an error terminal event.
- Budgets: shrinking `RAG_CHAT_CONTEXT_FALLBACKCONTEXTWINDOW` to 7000 triggers
  `CHAT_CONTEXT_BUDGET_EXCEEDED` (the request body caps at 10,000 characters, and
  9,600 CJK characters are about 6.4k tokens, which exceeds the window after the
  output reserve and safety margin); `RAG_CHAT_EXECUTION_MAXMODELCALLS=1` plus
  AGENT triggers `CHAT_BUDGET_EXHAUSTED`. Both must carry a diagnostic message
  and never degrade to an empty answer.
- Provider neutrality: the same HTTP requests run against LongCat and MiniMax;
  only configuration changes, not business code.

LongCat baseline (2026-11-05, `LongCat-2.5`): non-stream, SSE and AGENT citations
all passed; one 429 retried and succeeded in about 4 s; a persistent 429 returned
429 with `Retry-After` after 2 attempts; 503/500 mapped to 503; a read timeout
(20 s read, 2 attempts) mapped to 504 after about 41 s; a connection reset mapped
to 503; an SSE truncation produced an error terminal event in about 8 s. Failure
responses also carry a masked, truncated `failureDetails.upstreamMessage` (for
example MiniMax's quota-exhaustion reason), so "rate limit", "quota exhausted"
and "bad credentials" are not collapsed into one generic 429. See
[upstream-client-recovery.md](upstream-client-recovery.md#upstream-failure-http-contract-measured-with-real-longcat-calls)
for the failure-class and HTTP contract.

Flyway **application** is verified in nightly's gated PostgreSQL, where Spring Boot
actually starts and runs the migrations. The PR layer only checks the migration
inventory (naming, duplicate versions), because `mvn test` starts no database and
querying `flyway_schema_history` in an empty database only produces false alarms.

The backend checkout uses `fetch-depth: 0`, and on PRs `DOCS_DIFF_BASE` is set to
`origin/<base>`; Git whitespace and the added-line secret scan therefore inspect
the PR's real added lines instead of the empty diff of a clean checkout (locally,
without that variable, they still scan the working tree).

### Failure Diagnostics

- `.github/scripts/ci-summary.mjs` reads surefire/failsafe XML, Playwright JSON
  and JaCoCo XML and writes "module / suite / failing case / first error line"
  to the Step Summary. Missing reports only produce a note; they never turn a
  green job red.
- Under `CI`, the Playwright config enables the `github` reporter (failures are
  annotated on the PR file line) and always writes `test-results/results.json`
  for the summary. **Mock E2E, the PR layer and the nightly real-model specs all
  run `--retries=0`**: the first failure is the failure, and `flaky` is no longer
  treated as acceptable background noise. WebKit used to hang on its first
  navigation after roughly the 58th BrowserContext in one browser process; the
  root cause is process-level, not an assertion, and it is now removed by
  sharding WebKit into separate projects that restart the browser (see
  "WebKit sharding"). The `openProtectedPage` page-swap retry and the CI
  `retries` setting are gone. The OpenAI-compatible JSON and native SSE
  assertions in the real-model smoke each get one bounded retry — that is
  model-refusal/network non-determinism, not test infrastructure.
- Artifacts are retained for 14–30 days: `backend-test-results`,
  `backend-gate-logs`, `jacoco-reports`, `webui-playwright-report`,
  `nightly-gated-it`, `nightly-failure-modes`, `nightly-resilience`,
  `nightly-real-llm`, `nightly-real-llm-longcat`, `nightly-soak`,
  `nightly-webui-real`.
  Download with `gh run list --workflow=nightly.yml` and
  `gh run download <run-id>`.

### Nightly Failure Notification (Issue Automation)

A red nightly run only shows up on the Actions page, which nobody checks daily.
The `report` job runs after the seven check jobs (`if: always()`) and folds the
result into a single tracking issue with a fixed title:

- The title is always `[Nightly] Long-running layer failing`. A failing run only
  **updates** that issue's body and appends one comment; it never opens a new
  issue per day.
- The body contains the run link, the failed/passed job list, and the tails of
  key logs from each failing job's artifacts (`summary.md`, `webui-summary.md`,
  `model-usage.md`, smoke/goldenset/regression/soak logs), so triage can start
  without downloading artifacts.
- The next all-green run comments on that issue and closes it. When no tracking
  issue is open, a green run does nothing.
- Only `schedule` runs touch issues. A manual `workflow_dispatch` merely writes a
  notice to the Step Summary, so debugging cannot open an issue by accident.
- If the reporting script itself fails, the `report` job still creates/updates
  the issue as a failure (with a minimal fallback body), so a broken reporter
  never becomes a missing notification.
- Real rehearsal: `gh workflow run nightly.yml -f debug_report_failure=true`
  runs only the `report` job, skips all check jobs (no model calls), and
  exercises the real create/update/comment path under the title
  `[TEST] Nightly issue automation debug`. Close that TEST issue afterwards.
  The switch never touches the real tracker, and a plain manual dispatch still
  leaves issues alone.

### Cost Guard (Real-Model Job)

The `real-llm` job's backend serves only this run (port 18081, stopped right
after), so the `COUNT` of `/actuator/metrics/http.server.requests` is a
reasonable proxy for the run's request volume. After the checks,
`.github/scripts/nightly-model-usage.mjs` runs:

- Hard cap of **300 backend HTTP requests per run** (`NIGHTLY_MAX_REQUESTS`,
  including startup health polling). Exceeding it is `exit 1` and a red job.
- If the metric cannot be read (endpoint unavailable or metric missing), the
  job also exits 1 and states why. "Cannot verify the cap" is not a pass.
- The usage table (total requests, `rag.requests.total`, `rag.llm.tokens.total`)
  goes to the Step Summary and to `.verification/nightly/model-usage.md` inside
  the artifact; the tracking issue body includes it too.
- Retries themselves are bounded: the smoke JSON assertion retries at most once,
  and nightly real WebUI specs do not retry at all (five `--retries=0` baseline
  rounds passed all 25 cases on the first attempt; if the model really rewrites a
  fact the gate must turn red instead of recording it as flaky). The workflow
  never re-runs a job automatically, and job-level `timeout-minutes` is the
  outer bound.

### WebKit sharding (long-suite reliability)

Symptom: in the three-engine Mock E2E, one `responsive.spec.ts` case on WebKit
timed out in `goto` (`Test timeout of 45000ms exceeded`) and passed when re-run.
Five `--retries=0` baseline rounds quantified it:

| Engine | Case executions | Failures | Position |
| --- | --- | --- | --- |
| Chromium | 825 | 0 | — |
| Firefox | 305 | 0 | — |
| WebKit (old single project) | 305 | 1 (1 of 5 rounds) | 58th context, `api-keys` at 375px |

The root cause is WebKit browser-process context accumulation: after roughly 58
`BrowserContext`s inside one `project`, that process's first navigation hangs
permanently. Retrying the same page still hangs; a fresh page recovers. Chromium
and Firefox never show it, so it is neither an application defect nor an
assertion problem. Any page-swap retry or CI `retries` only turns red into green.

Fix (executable isolation, not a documented exemption): WebKit is split into five
Playwright projects (`webkit-accessibility-keyboard`,
`webkit-responsive-375/768/1440/network`). Switching projects makes Playwright
rebuild the worker and close/reopen the browser process — an effective forced
restart — so no shard exceeds 19 contexts (about one third of the observed
threshold) while assertion count and coverage (61 cases) stay identical.

Re-verification: five consecutive
`npx playwright test --config playwright.preview.config.ts --retries=0` rounds
after the fix, each with 287 cases, `unexpected=0`, `flaky=0`.

### Coverage Trend

Module-level JaCoCo line/branch coverage is written to the Step Summary, uploaded
as an artifact, and kept in Codecov. **No hard threshold is enforced**: the
repository has no traceable coverage baseline, and an invented floor would fire
on a refactor instead of a regression. The existing Vitest coverage thresholds
stay unchanged.

### Mutation Testing (Test Effectiveness)

Coverage proves code was executed; mutation testing proves assertions actually bite.
See the [mutation-testing record](mutation-testing.md) ([Chinese](mutation-testing-zh-CN.md))
for PIT results on critical decision packages, surviving-mutant categories, and
deliberately untested items. It is not part of `mvn test` and requires JDK 21:

```bash
JAVA_HOME=<jdk21> mvn -pl spring-ai-rag-core -Pmutation \
  test-compile org.pitest:pitest-maven:1.17.2:mutationCoverage
```

### Visual Regression (Playwright Screenshot Baselines)

Semantic E2E only proves elements exist and copy matches; changing design tokens,
spacing, or layout will not turn any assertion red. `spring-ai-rag-webui/e2e/visual.spec.ts`
captures two baselines each — desktop (1440×900) and mobile (390×844), ten images total —
for Dashboard / Documents / Chat / Collections / Files, Chromium only:

```bash
./scripts/verify-visual-regression.sh
```

Comparison policy: a per-pixel color tolerance of `threshold=0.2` absorbs font
anti-aliasing, while `maxDiffPixelRatio=0.0015` caps the number of differing pixels
(about 1,900 at 1440×900). Anti-aliasing noise passes, but a 100×20 control shift
fails. Baselines are platform-specific files (`*-chromium-darwin.png` /
`*-chromium-linux.png`) because Chromium renders fonts and scrollbars differently
per OS; CI runs the pinned official image `mcr.microsoft.com/playwright:v1.59.1-noble`
that matches `@playwright/test`, so Linux baselines come from the same renderer.
This suite is not part of `npm run test:e2e:mock`; both CI and local runs invoke
`scripts/verify-visual-regression.sh` separately (equivalent to
`npx playwright test --config playwright.visual.config.ts <spec>`).

Update procedure (only when the visual change is intended):

1. On macOS: `npm run test:visual -- --update-snapshots` regenerates darwin baselines.
2. Regenerate Linux baselines inside the official image (do not reuse macOS images):
   ```bash
   docker run --rm -v "$PWD:/work" -w /work -e HOME=/root -e CI=1 \
     mcr.microsoft.com/playwright:v1.59.1-noble \
     sh -c "npm ci --no-audit --no-fund && npm run test:visual -- --update-snapshots"
   ```
3. Review every `*-diff.png` and `test-results/` entry to confirm only expected changes.
4. Run `npm run test:visual` twice without `--update-snapshots` to confirm no flake.
5. Commit the baselines together with the change.

Screenshot data all comes from `e2e/api-mocks.ts`. Before adding a page baseline,
make sure the mocks contain no runtime timestamps or other non-deterministic fields
(`health.timestamp` is already a constant).

### Local Reproduction And GitHub-Only Differences

```bash
# PR backend
mvn test -B && ./scripts/verify-project-tests.sh && ./scripts/verify-project-docs.sh

# PR WebUI
cd spring-ai-rag-webui
npm ci && npm run lint && npm run test:run && npm run test:coverage && npm run build
npm run test:e2e:mock

# Nightly gated IT
./scripts/verify-gated-it.sh

# Nightly crash consistency and endpoint behaviour runtime matrix
# (isolated PG + mock provider)
python3 scripts/verify-crash-consistency-e2e.py
python3 scripts/verify-endpoint-behavior-e2e.py
```

Real-model and real-WebUI commands are in
[developer-reference.md](developer-reference.md)'s "CI Layers" section. Actions
files themselves can only be syntax-checked locally; their helper scripts have
self-tests:

```bash
ruby -ryaml -e 'ARGV.each { |f| YAML.load_file(f) }' .github/workflows/*.yml
node .github/scripts/nightly-issue.mjs --self-test
node .github/scripts/nightly-model-usage.mjs --self-test
```

`--self-test` does not touch the network; it only exercises the aggregation and
decision logic. Issue create/update/close paths can be exercised with a mocked
`github` object; real API calls happen only in nightly's `report` job.

Secret injection, service containers, cache hits and artifact upload are
GitHub-environment only; reproduce step by step with the commands above and do
not infer a green CI from "the YAML parses". If nightly has no
`MINIMAX_API_KEY` (or `SPRING_AI_MINIMAX_API_KEY`), `RAG_EMBEDDING_API_KEY` and
`RAG_ROOT_API_KEY`, the real-model, soak and real-WebUI jobs fail explicitly and
name the missing secret instead of skipping silently. Purposes, rotation and
temporary disablement are covered in the next section.

### Repository Secrets Runbook

The real-model and real-WebUI layers depend on three repository secrets:

| Secret | Purpose | When missing |
|--------|---------|--------------|
| `SPRING_AI_MINIMAX_API_KEY` (legacy alias `MINIMAX_API_KEY`) | Chat model for real-llm and webui-real | The `Verify required secrets` step fails and names it |
| `RAG_EMBEDDING_API_KEY` | Embedding model for real-llm and webui-real | Same as above |
| `RAG_ROOT_API_KEY` | Auth header for soak / real WebUI scripts | webui generates one temporarily; soak still fails |

**Baseline fact**: the repository originally had no Actions secrets
(`gh api repos/<owner>/<repo>/actions/secrets` returned `total_count: 0`). These
three were configured later for the real-model nightly for the first time
(2026-11-03). Adding a secret never writes it into a repository file; `.env`
remains local-only.

Rotate without echoing values (pipe the new value from `.env` or a password
manager through stdin):

```bash
gh secret set SPRING_AI_MINIMAX_API_KEY --repo <owner>/<repo> < /path/to/minimax.key
gh secret set RAG_EMBEDDING_API_KEY --repo <owner>/<repo> < /path/to/embedding.key
gh secret set RAG_ROOT_API_KEY --repo <owner>/<repo> < /path/to/root.key
```

The next nightly picks up the new values; `gh workflow run nightly.yml` verifies
immediately (a manual run never opens or closes the tracking issue).

Temporary disablement (pick one):

- Delete the secret: `gh secret delete <NAME> --repo <owner>/<repo>`. Nightly
  then fails by design and names the missing secret instead of skipping.
- Comment out the `schedule` block in `nightly.yml`, keeping
  `workflow_dispatch` for manual runs.
- Change the `cron` (UTC), e.g. weekly with `0 18 * * 0`.

Cost note: as long as a secret exists, nightly makes real paid calls. To stop
paid calls entirely, disable the schedule or delete the secret; ignoring the
notifications saves nothing.

### Schedule Timezone (cron Is UTC)

`cron: '0 18 * * *'` in `nightly.yml` is **UTC**, not Asia/Shanghai:
18:00 UTC is 02:00 the next day in Beijing. GitHub's cron never reads the
repository or runner timezone; mainland China has no DST, so no seasonal
adjustment is needed. If this moves to a maintainer in a DST timezone, recompute
in UTC instead of copying a local wall-clock time. GitHub schedule triggers are
commonly delayed by minutes to tens of minutes, so this is not a precise alarm;
use `gh workflow run nightly.yml` when you need an immediate run.


### WebUI `-real` End-to-End Runbook

Report Chat acceptance in three layers instead of inferring business correctness from one browser pass rate:

- `lifecycle:` checks SSE termination, normal rendering, persisted history and reload, not factual accuracy.
- `positive-answer:` strictly checks the public observatory's opening time, real tool calls, sources and
  retrieval diagnostics. Questions do not contain the answer or request verification codes/passwords.
  Refusal cannot pass this layer; an Agent failure does not skip KNOWLEDGE.
- `refusal-handling:` run `python3 scripts/verify-chat-outcomes-e2e.py` against owned PostgreSQL, a real
  backend and Vite proxy. Text/structured/filtered refusal must use HTTP200, one done and no error, no extra
  calls, recoverable history, a working same-session follow-up, and settled budget/usage. The controlled
  provider proves handling, not real-model content quality.

Only this runner supplies the loopback control address for `chat-outcomes-real.spec.ts`; it never injects
faults into ordinary services or real providers. `verify-dev-lifecycle-e2e.py --ack-paid-models` separately
runs real Embedding/LLM and the three split cases. Both runners disable Playwright automatic retries and
retain first failures. Keep `verify-upstream-recovery-e2e.py` for errors/timeouts/SDKs and
`verify-quality-production-e2e.py` for two-node refusal/recovery.

Except for that controlled refusal gate, `spring-ai-rag-webui/e2e/*-real.spec.ts` requires a full dev stack and real
credentials; plain Mock Playwright (`npm run test:e2e` without a `-real`
filter) never executes them. Verified startup and requirements:

```bash
# 1. Start the full dev stack (loads .env; backend 18082, frontend 15173)
#    Background shells need node on PATH (nvm users: source ~/.nvm/nvm.sh)
./scripts/dev.sh start

# 2. Run -real specs with real credentials
set -a; source .env; set +a
cd spring-ai-rag-webui
BASE_URL=http://127.0.0.1:15173 \
RAG_ROOT_API_KEY="$RAG_ROOT_API_KEY" \
npx playwright test e2e/api-key-real.spec.ts
```

Per-spec extra requirements (verified 2026-09-06):

| Spec | Extra requirements | Verified |
|------|--------------------|----------|
| `api-key-real` | `RAG_ROOT_API_KEY` (or `REAL_E2E_API_KEY`) | passes |
| `alerts-real` | also `ALERT_DELIVERY_EXPECTED_ALERT_ID` and `ALERT_DELIVERY_EXPECTED_DELIVERY_ID` (ids of a pre-created alert/delivery) | fails without preset ids |
| `chat-real` | real Embedding/LLM; Agent additionally needs an available tool-calling model in `/models` | three independent cases: lifecycle, Agent positive answer, KNOWLEDGE positive answer; refusal is not positive success |
| `chat-outcomes-real` | owned controlled stack from `verify-chat-outcomes-e2e.py` only | three refusal-handling cases, separate from real-model positive quality |
| `files-real` | real Embedding + Chat LLM; KNOWLEDGE generation must finish within `rag.timeout.chat-ask-ms` (default 120s) | passes (with a slow local provider, relax via `RAG_TIMEOUT_CHATASKMS=300000` in `.env`) |
| `rerank-document-diversity-real` | also `RERANK_DIVERSITY_FIXTURE_FILE` pointing at a fixture | fails without fixture |

### Packaged WebUI real suite (`webui-*-real.spec.ts`)

`playwright.real.config.ts` targets a real PostgreSQL/provider plus the WebUI packaged on the
backend classpath. It never runs by default and requires `REAL_WEBUI_E2E=1`; nightly's
`webui-real-packaged` job enables it. This layer is separate from the dev-stack `-real` specs
above: the latter exercise the dev server, while this one exercises the shipped shape,
including the missing-lazy-chunk case after a release.

```bash
set -a; source .env; set +a
SERVER_PORT=18081 \
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/rag_webui_real \
LLM_PROVIDER=openai RAG_SECURITY_ENABLED=true MODELS_CONFIG_FILE=none \
  ./scripts/start-real-e2e-server.sh

cd spring-ai-rag-webui
npm run test:e2e:real           # full Chromium suite
# One main journey each on Firefox / WebKit (separate projects, workers=1)
npx playwright test --config=playwright.real.config.ts \
  --project=firefox-real-main --project=webkit-real-main
```

Rebuild and restart the backend after frontend changes: `npm run build` then
`mvn -pl spring-ai-rag-core -Pwebui generate-resources`. `WebUiConfig` caches the index at
startup; swapping the build without a restart leaves an old index pointing at missing chunks.

| Spec | Real coverage | Main assertions |
|------|---------------|-----------------|
| `webui-journey-real` | upload PDF → parse → Embedding `COMPLETED` → retrieval hit → real-model SSE answer → citation | codename appears in the chunk/answer/preview; citation opens the `previewDocumentId` dialog; same journey on Firefox/WebKit |
| `webui-failures-real` | 401/403/404/422/429/503/504 + corrupt PDF | each class renders localized copy from `X-RAG-Failure-Class`, never a raw status code; 401 returns to unlock with an expired-session notice; 422 gives explicit parse-failure copy |
| `webui-reconnect-real` | reverse proxy closes the connection after the first `content` frame | the second `POST /chat/stream` carries `Last-Event-ID`; the resumed turn persists a non-empty answer visible in the UI |
| `webui-pagination-real` | real offset/limit paging over 21 rows | 20 rows then 1; all 21 unique titles with no duplicates or gaps |
| `webui-stale-chunk-real` | remove a lazy chunk from the packaged build to simulate a release | an old tab's 404 immediately shows the refresh banner and button |
| `webui-csp-real` | Dark/Light/System themes across routes | zero CSP violations, console errors and pageerrors; axe reports no serious/critical on chat/documents |

Differences from the mock specs:

- Mock specs use `page.route` fixtures; the real suite uses PostgreSQL/providers, and
  `e2e/support/real-proxy.ts` injects HTTP failures and stream cuts on a real network, so it
  covers axios-retry, SSE parsing and history persistence.
- Real citation titles may be display names such as "PDF Import + UUID", which differ from the
  documents list title; citations open the preview by `documentId`, never by title filtering.
- Failure copy must read `X-RAG-Failure-Class`. A 5xx first consumes four axios-retry attempts;
  the final error must retain its class, otherwise the page falls back to "load failed + raw detail".

Known instability and mitigations:

- **WebKit context leak**: it hangs after roughly 58 contexts. The real matrix gives WebKit a
  single main journey in its own project with `workers=1` and `fullyParallel=false`; never merge
  it into the Chromium suite.
- **Semantic-cache replay**: the same question can hit the cache and emit only one `done` frame,
  bypassing the mid-stream cut. The reconnect case uses a unique codename per run, and the proxy
  cuts only after seeing the first `content` frame.
- **5xx retry latency**: 503/504 copy appears after about 15 seconds (3 axios retries + 1 React
  Query retry). Wait up to 90 seconds for the final state rather than the first packet.
- **Reverse-proxy same-origin checks**: rewrite `Origin`/`Referer` to the upstream origin; otherwise
  the real server treats proxied POSTs as cross-site and returns 403.
- Processes are cleaned up only on ports this suite started (18081 and its dedicated database);
  the start script refuses an occupied port and never kills someone else's process.


The `chat-real` Agent positive case asks the model to call `searchKnowledge`
once with a single query. A real model can still issue more calls to the same
tool than `rag.chat.agent.max-tool-calls-per-name` (default 3) in one turn;
the request then returns `422 CHAT_BUDGET_EXHAUSTED` before the SSE stream
starts. That is model nondeterminism, not a retrieval regression. The failure
message now includes the response body; raise the tool budget instead of
relaxing the status-code assertion.

Do not edit served source files while the dev server is running: HMR and
full-page reloads detach elements under running Playwright tests.
Prefer the production-build preview server for the Mock suite (no file
watching, immune to edits, and it surfaces production defects that dev-mode
timing can mask):

```bash
cd spring-ai-rag-webui
npm run test:e2e:mock   # build + vite preview (15174) + all non -real specs
```
The mock suite's `e2e/failure-modes.spec.ts` guards failure presentation: when
`/chat`, `/search`, `/embed` or upload receives `DEPENDENCY_UNAVAILABLE`,
`RATE_LIMITED`, `TIMEOUT` or a mid-stream SSE truncation / `done.status=incomplete`,
the WebUI must show readable copy, offer a retry entry, leave loading, and never
report a soft failure (HTTP 200 + `status=FAILED`) as success.
The standalone accessibility and responsive baseline (axe WCAG 2.1 AA, keyboard,
375/768/1440, reduced motion) lives in `e2e/accessibility.spec.ts`,
`e2e/keyboard.spec.ts`, `e2e/responsive.spec.ts` and `e2e/reduced-motion.spec.ts`;
see [WebUI accessibility and responsive baseline](webui-accessibility.md).
The root
cause investigation lives in the hardening loop ledger, Batches 23/25
([drafts/HARDENING_LOOP_PLAN.md](drafts/HARDENING_LOOP_PLAN.md)).
To configure a tool-calling model for `chat-real`, prefer the external
`models.json` mechanism (`MODELS_CONFIG_FILE`, keep the path gitignored);
see [multi-model external config](multi-model-external-config.md) for the
skeleton. Three verified pitfalls:

1. JSON field names are **camelCase** (`chatModel` / `toolCalling`); writing
   `chat-model` silently no-ops and falls back to the legacy default model.
2. Restart the dev stack afterwards (`./scripts/dev.sh --stop &&
   ./scripts/dev.sh start`) and confirm via `GET /api/v1/rag/models` that the
   target model reports `available: true` with
   `capabilities.toolCalling: true`.
3. `LLM_PROVIDER` / `SPRING_AI_*_CHAT_OPTIONS_MODEL` do not identify the final
   routed model: the external registry replaces YAML, while disabling it may
   restore a different default. Real acceptance must check both `/models` and
   response `resolvedModel`. `MODEL_CAPABILITY_UNSUPPORTED` can reject AGENT
   before any provider call; that rejection is neither a provider failure nor
   successful real-AGENT verification.



### Durable Model-Invocation Usage Ledger Gate

Run the focused and full non-provider acceptance gate:

```bash
LLM_USAGE_LEDGER_VERIFY_RUN_ID=usage-ledger-gate \
./scripts/verify-llm-usage-ledger.sh
```

It requires focused attribution/recorder/API tests, an isolated PostgreSQL
database migrated from V1 through V53, `mvn clean compile test-compile`, the
full Maven suite, WebUI typecheck/Vitest/build/alignment, the durable-usage
Mock Playwright flow, the lock gate, the documentation gate, and
`git diff --check`. The browser phase proves the `/api/v1/rag/usage` response
and Metrics DOM using requests, JSON, and accessible DOM state; screenshots are
not correctness evidence.

After the Mock and disposable-PostgreSQL phases pass, real-provider acceptance
must use an isolated service and database. Cover at least one PLAIN request,
one KNOWLEDGE request that exercises query transformation/expansion and the
final answer, one AGENT request with a bounded tool loop, a fallback or
provider-failure path, a summary-compaction path, a keyed replay, and a
read-only usage query. Observe service logs during each phase. Verify from
the response JSON/SSE and read-only database aggregates that provider
invocation count, purpose/mode attribution, terminal outcomes, replay
non-duplication, and usage aggregation agree. Do not record prompts, answers,
tool arguments/results, credentials, or exception bodies in evidence.

## Test Categories

### Chunking Correctness And Read-Only Preview Gate

```bash
./scripts/verify-chunking-quality.sh
```

Run the recovery suite with `./scripts/verify-gated-it.sh ChunkingUpgradePostgresIntegrationTest`.
This equivalent direct command explicitly enables its gate for test discovery
and a verifiable developer entry point:

```bash
TESTCONTAINERS_RYUK_DISABLED=true TESTCONTAINERS_PG_IMAGE=pgvector/pgvector:pg16 \
mvn test -pl spring-ai-rag-core -am -Dchunking-upgrade.it.enabled=true \
  -Dtest=ChunkingUpgradePostgresIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false
```

Covers source conservation, payload caps, offsets/Unicode, sibling headings,
invalid tables, long-table headers, code/formula protection, fixed-seed tests,
Profile/version, JSON_RECORD compatibility, preview pagination/400/403/404,
RAG_READ, and PostgreSQL chunk persistence/profile switches/explicit rebuilding.
Release also requires full `mvn test` and `verify-gated-it.sh`. The new profile is
enabled by default, including automatic upgrades. Run
`verify-gated-it.sh ChunkingUpgradePostgresIntegrationTest` for old-data migration,
search continuity, failure preservation, lease/CAS concurrency and automatic rollback.
V63 coverage adds historical failure migration, durable cooldown after three
transient attempts, same-source/target recovery after restart, low-frequency
rejection/unknown retries, permanent vector-validation termination, cross-instance
hour quotas, budget deferral, and fair scanning. Tests advance time fields only
in disposable databases; production cooldown defaults are unchanged and manual
SQL is not a normal recovery requirement. Focused unit tests include
`EmbeddingFailureClassifierTest`, `RagChunkUpgradeRecoveryPropertiesTest`, and
`ChunkingUpgradeMetricsTest`.
Use an isolated database/port for real
Embedding/Chat retrieval and citation checks, comparing preview/index chunks.
Subjective answer quality does not replace deterministic coverage assertions or
fixed-fixture retrieval results.

### IME interaction regression

WebUI tests for action-triggering inputs must cover the IME boundary as a
behavioral contract:

- composition-phase Enter does not submit, search, save, or navigate;
- `isComposing` and legacy `keyCode === 229` paths are covered where the
  handler owns keyboard behavior;
- URL updates and debounced option requests do not run for intermediate
  composition values;
- `compositionend` commits the final value at most once;
- the next ordinary Enter still performs the normal action.

Use Testing Library DOM assertions and Playwright accessible DOM/request
assertions. Do not use screenshots as proof of this behavior. The shared
implementation is `src/utils/ime.ts` and `src/components/ImeSafeForm/`.

### Unit Tests (JUnit 5 + Mockito)

**Goal**: Verify logic of individual classes/methods without external service dependencies.

**Naming convention**: `{ClassName}Test.java`

**Location**: Each module's `src/test/java/`

**Example**:
```java
@SpringBootTest
@AutoConfigureMockMvc
class RagDocumentControllerTest {

    @MockBean
    private RagDocumentService ragDocumentService;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void shouldReturnDocumentById() throws Exception {
        when(ragDocumentService.findById(1L)).thenReturn(Optional.of(doc));

        mockMvc.perform(get("/api/v1/rag/documents/1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.title").value("Test"));
    }
}
```

**Mock guidelines**:
- Use `@MockBean` for Spring context integration
- Service layer can use `@Mock` + `@ExtendWith(MockitoExtension.class)` for pure unit tests
- Use `@DataJpaTest` for database-related slice tests

### API Route Policy Self-Check Regression

The route-policy focused regression has two layers:

- `ApiRoutePolicyRegistryTest` verifies class-level defaults, method-level `READ`
  overrides, `MANAGEMENT`, missing declarations, and conflicting-policy startup
  failures;
- `ApiCapabilityFilterRoutePolicyTest` verifies `403 ROUTE_NOT_DECLARED` for an
  unregistered route reached by a database NORMAL key, the OpenAI-compatible error
  body, `RAG_READ` for read-only POST routes, and the existing management-route
  capability bypass.

Run:

```bash
mvn -pl spring-ai-rag-core -am \
  -Dtest=ApiRoutePolicyRegistryTest,ApiCapabilityFilterRoutePolicyTest,ApiCapabilityFilterTest,ApiCapabilityFilterCapabilityClassificationTest,ApiCapabilityFilterClassifierTailTest,RagWebSecurityConfigurationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

Servlet startup reads the real `RequestMappingHandlerMapping`, so a complete
startup is also part of the self-check: a missing protected-route declaration or
policy conflict must fail before readiness. `./scripts/dev.sh` must at least
prove PostgreSQL-profile backend readiness, WebUI startup output, and cleanup on
stop. This capability adds no Flyway migration and does not replace focused
tests or startup evidence with a first manual request.

### The consumer direction of the route contract

Alongside its long-standing **producer-direction** assertions (does this schema
exist, is this required path documented), `OpenApiContractTest` carries two
**consumer-direction** nested classes: each reads the routes a consumer wrote down
and reconciles them against the **runtime spec**. There are two consumers, the
direction is the same, and both ask about existence:

- `WebUiRouteContract` — every route the WebUI calls has to be one the server
  mounts. Established in Batch 932 (it found eleven unrouted calls), extended in
  Batch 933 to the `fetch` form (three call sites it had been unable to see at
  all), now covering 106 call sites.
- `DocumentedRouteContract` — every endpoint `docs/rest-api{,-zh-CN}.md` names in
  a **heading** has to be one the server mounts, plus the two languages naming
  the same set. Established in Batch 934.

**Why only that one direction.** The reverse — whether every endpoint the server
mounts is written down in the docs — is deliberately **not** checked, and the
reason is that `rest-api.md` never promised to be exhaustive: it points at
`/swagger-ui.html` for the full list and is a reference with editorial judgement
in it. Measured, the server has roughly 177 mappings and the document names 112
in headings. An allowlist of the 65 in between would be a baseline that is not a
check, which this repository has already declined to build twice since Batch 924.
The other side is the worse one: an endpoint the document promises and the server
404s will be built against by somebody who read it.

Both checks carry a **floor assertion** (90 WebUI call sites, 100 documented
endpoints), because a scanner that has stopped matching anything reports a clean
sweep over an empty set. Their **known limits** are written into the test headers.

### Integration Tests (@SpringBootTest)

**Goal**: Verify component collaboration with real Spring context.

**Naming convention**: `{ClassName}IntegrationTest.java`

**Key annotations**:
```java
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers   // if PostgreSQL is needed
class RagChatControllerIntegrationTest {
    // Test complete RAG Pipeline: query → rewrite → retrieval → rerank → LLM
}
```

### E2E Tests (Shell + curl)

**Goal**: Verify HTTP endpoint full链路 (real service running).

**Script**: `scripts/e2e-test.sh`

**Usage**:
```bash
# Start the service
export $(cat .env | grep -v '^#' | xargs) && bash scripts/start-server.sh

# Run E2E tests in another terminal
export $(cat .env | grep -v '^#' | xargs) && bash scripts/e2e-test.sh
```

E2E test coverage:
1. `GET /api/v1/rag/health` — Health check
2. `POST /api/v1/rag/collections` plus by-key get/update/list/delete — Collection Key lifecycle
3. `POST /api/v1/rag/documents` — Create document
4. `GET /api/v1/rag/documents/{id}` — Get document (with document metadata)
5. `GET /api/v1/rag/documents` — Document list (pagination)
6. `POST /api/v1/rag/documents/{id}/embed` — Generate embedding vectors
7. `GET /api/v1/rag/search` — Direct retrieval
8. `POST /api/v1/rag/chat/ask` — RAG Q&A
9. `POST /api/v1/rag/chat/stream` — Streaming response (SSE)
10. `GET /api/v1/rag/chat/history/{sessionId}` — Conversation history
11. `DELETE /api/v1/rag/documents/{id}` — Delete document + verify 404

The script generates a unique visible-ASCII `collectionKey` for each run and
uses by-key Collection routes plus `collectionKey(s)` on ingestion and
retrieval requests. This prevents repeat runs from colliding with the global
unique constraint.

For the JSONB structured-record live HTTP acceptance flow, use:

```bash
BASE_URL=http://127.0.0.1:18081 \
RAG_API_KEY="$RAG_ROOT_API_KEY" \
./scripts/jsonb-records-e2e.sh
```

It covers JSON-record upsert, collection-scoped search, detail, payload-only
updates, `retrievalText` updates, clone/export/import, and allow/deny behavior
with a temporary restricted API key. It needs a real embedding provider; if no
root credential is available, use `--skip-acl` explicitly and record the skip.
The script does not call a Chat LLM and does not print API keys or complete
payloads.

### Error Contract And Scheduled-Job Live Acceptance

A static census only answers "did the code deviate"; the two scripts below send
requests to a live process and check what clients actually receive.

**Unified error contract** (temporary PostgreSQL + mock LLM + demo, ports
18091/18092):

```bash
python3 scripts/verify-error-response-contract-e2e.py
```

It constructs 401 (filter short circuit), 400 (malformed JSON), 404 (undeclared
route), 409 (idempotency fingerprint conflict), 429 (rate-limit short circuit),
504 (upstream timeout), 500 (upstream 500), the container-level `/error`, plus
OpenAI-compatibility 401 and 5xx. Every exit asserts HTTP status, all 11 native
fields, `application/problem+json`, `X-RAG-Failure-Class` equal to the body's
`failureClass`, body `traceId` equal to `X-Trace-Id`, and that a 5xx body
contains no stack frame, internal fully qualified class name or source location.

**Real scheduled execution** (three ports 18093–18095, short-cycle configuration):

```bash
python3 scripts/verify-scheduled-jobs-e2e.py
```

With `--rag.data-governance.cleanup-cron=*/2 * * * * *` and a one-second
rate-limit bucket cleanup it verifies: the cron fires ≥4 times in 12 seconds
(6 measured) with the `completed` count growing; expired bucket rows are deleted
within 0.34 seconds and again on the next round (0.93 seconds); two instances
sharing one database delete only expired rows, keep fresh rows and log no
duplicate-cleanup errors; and after a restart the schedule resumes with ≥2 runs
in 6 seconds (3 measured). `ScheduledWorkerRegistrationTest` censuses every
`@Scheduled` worker from source and rejects `@ConditionalOnBean` plus
out-of-plan default-disabled workers, so a worker bean cannot silently disappear
again.

### External Document Synchronization Acceptance Gate

The ordinary external-document path has service, MockMvc, OpenAPI, migration,
and live HTTP coverage. Run the live flow against a PostgreSQL-profile server:

```bash
BASE_URL=http://127.0.0.1:18081 \
RAG_API_KEY="$RAG_ROOT_API_KEY" \
./scripts/external-documents-e2e.sh
```

It covers stable identity, exact replay, source-revision CAS, same-revision
conflict, batch isolation, lookup by external identity, tombstone deletion and
replay, restoration, and embedding freshness. The default run requires a
working embedding provider for the content-changing update. Use
`EXTERNAL_DOCUMENT_E2E_EMBED=false` only for an explicitly documented provider
outage; that run validates persistence and no-embedding status but does not
count as the completed embedding acceptance gate.

The migration matrix normally uses Testcontainers:

```bash
mvn -pl spring-ai-rag-core \
  -Dtest=ExternalDocumentSyncPostgresIntegrationTest \
  -Dexternal-document.it.enabled=true \
  test
```

If Docker is unavailable, provide a dedicated disposable PostgreSQL database
through `EXTERNAL_DOCUMENT_IT_JDBC_URL`, `EXTERNAL_DOCUMENT_IT_USERNAME`, and
`EXTERNAL_DOCUMENT_IT_PASSWORD`, and explicitly set
`EXTERNAL_DOCUMENT_IT_CLEAN_CONFIRM=YES`. The test calls `Flyway.clean()`
repeatedly; never point these variables at a development or production
database.

### Business Service Integration Readiness Gate

```bash
./scripts/verify-business-client-readiness.sh
```

This gate joins business-credential provisioning, current-principal
introspection, and the JSON Record data plane into one real contract. It
covers:

- root plus restricted/unrestricted database principals, read-only query and
  read/write dispatcher profiles, header/Bearer authentication, and rejection
  of a valid query credential;
- `/auth/me` role, exact capabilities, access mode, complete key allow-list,
  no-store, and secret absence;
- Collection-key 1/128 success and 129/blank/control/non-ASCII rejection,
  external-identity and revision bounds, bidirectional cross-Collection ACLs,
  and full-data-plane anti-enumeration;
- JSON Record exact replay, CAS, payload containment, tombstone/restore, and
  no re-embedding for payload-only changes;
- capability protocol `1.1`, non-default JSON batch limits, real `400`
  enforcement at those limits, and the optional operation-observability flag;
- `ASYNC` durable-job convergence through the real Spring AI embedding HTTP
  path;
- deterministic provider `503` convergence to a `FAILED` job while preserving
  the committed Record identity, revision, payload, enabled state, and
  document revision;
- shown-once credentials, rotation, old-key invalidation, and revocation;
- a read-only query principal can lookup/search, while upsert/delete return
  `403` and leave Record revision/state unchanged; the read/write dispatcher
  and rotation preserve full capabilities;
- a representative tenant/shared topology binds one read-only query principal
  to exactly two Collections, keeps tenant and shared dispatchers mutually
  isolated, rejects a third tenant, searches the two payload scopes
  independently, merges results deterministically, strips private
  transport/credential material from projections, rebuilds a client-safe DTO,
  and preserves both bindings through query-credential rotation;
- generic client record-mutation envelopes are compiled into stable hashed
  external identities, opaque revisions, retrieval text, and allow-listed JSON
  payloads before exercising `TENANT_PRIVATE` CAS update, tombstone, restore,
  and post-rotation tombstone plus `SHARED_CATALOG` publish/revoke; raw
  `privateAttachment`, URLs, and internal record/event/fingerprint fields never
  enter the RAG projection;
- a deterministic regression test plus rapid update/delete in the real
  envelope lifecycle cover the optimistic-lock race between asynchronous
  embedding completion and an external mutation, proving that the service
  retries in fresh bounded transactions instead of reporting ordinary
  business-CAS conflict for internal derivation contention;
- self operation/status/Collection observability, cross-principal and
  cross-Collection denial, bounded latency summaries, and restart persistence;
- PostgreSQL facts through Flyway V55, zero plaintext credentials, a succeeded
  embedding job, and integration-operation rollups;
- WebUI typecheck, Vitest, production build, core Mock Playwright, and real
  API-key Playwright.

In addition to the business-client contract, the real HTTP phase runs the
deployed binding preflight as a black-box client: successful `READ_ONLY` and
`READ_WRITE` profiles, capability-profile mismatch failure, exact allow-list
failure, runtime minimum-limit/feature requirements, Bearer canary mutation
success, and provider-failure cleanup with a final tombstone. The preflight
report is checked for schema validity and absence of credentials, URLs,
Collection keys, external IDs, and payloads.

Enable the clean-tree gate
for a final candidate commit:

```bash
BUSINESS_CLIENT_REQUIRE_CLEAN_GIT=true \
./scripts/verify-business-client-readiness.sh
```

When a client repository can export real mutation envelopes, point
`BUSINESS_CLIENT_CLIENT_ENVELOPE_DIR` to their directory. It must contain
`private-lifecycle-v1.json` through `private-lifecycle-v5.json` plus
`shared-lifecycle-v1.json` and `shared-lifecycle-v2.json`. The gate sends only
compiled safe projections to RAG and does not put the raw envelopes, private
transport references, or the fixture path in the release manifest. With no
directory configured, the script generates self-contained generic example
fixtures; their envelope protocol is not a server-side RAG API contract.

Every run writes `release-manifest.json` in the evidence directory. It records
PASS/FAIL, verification phase, full Git SHA, initial tree state,
project/OpenAPI versions, API base path, latest Flyway migration, passed
steps, PostgreSQL image, HTTP-check count, the verified
`["READ_ONLY","READ_WRITE"]` profiles, and observed JSON batch item/payload
limits plus operation-observability state. Runtime facts not reached are JSON
`null`; the manifest stores no credential, URL, payload, external ID, or
private path.

Focused real-phase rerun:

```bash
BUSINESS_CLIENT_VERIFY_PHASE=real \
./scripts/verify-business-client-readiness.sh
```

All PostgreSQL databases, ports, and credentials are isolated and disposable.
Private files use mode `0600`, exit traps clean resources, and evidence stores
neither raw secrets nor complete business payloads. Frontend assertions use
DOM state, network requests/responses, and JSON, never screenshots as
correctness evidence. The script includes `mvn clean`, so run it serially with
other Maven processes that share the worktree's `target/` directories.

See the [Business Service Integration Guide](business-client-integration.md)
for integration semantics.

### Multi-Tenant Three-Role Real STRICT Gate

```bash
./scripts/verify-multi-tenant-mvp-e2e.sh
```

The disposable script creates PostgreSQL 16 + pgvector, the `rag_migrator`
role, and a `rag_app NOSUPERUSER NOBYPASSRLS` role; applies V1–V89 migrations
and the active-profile partial HNSW preparation; then starts a STRICT backend,
the real operator console, and the customer WebUI against a mock upstream.
Defaults are ports `18094`/`15174`, with automatic fallback when occupied.
Logs, Playwright output, and database facts go to
`.verification/multi-tenant-mvp-e2e/<run>/`; traps reclaim processes and the
container.

The flow covers:

- operator creation of `acme`/`beta`, `ADMIN` and `NORMAL` keys, acme-owned
  Collection creation, and rejection of cross-tenant reads;
- tenant-admin landing on `/dashboard` with own-tenant key management, while a
  tenant user lands on `/chat` and sees business navigation only;
- rejection of tenant credentials by the operator console, and ROOT access to
  real STRICT compliance and tenant data;
- day/month quota updates taking effect through `/tenant/quota`, plus `403` for
  NORMAL calls to `/api-keys` and `/operator/**`;
- suspension returning `403 TENANT_SUSPENDED` from `/collections`,
  `/v1/chat/completions`, and `/auth/me`, with `200` restored after resume and
  audit rows ordered strictly by `seq DESC`.

Single-tenant zero regression remains independently proven by the
[business-service readiness gate](#business-service-integration-readiness-gate).
`verify-multi-tenant-mvp-e2e.sh` is registered as a manual long-running gate;
PR checks use `mvn test`, frontend mocks, and static gates, while nightly may
invoke it explicitly.

<a id="document-lifecycle-verification"></a>

### Document CRUD And Derived-Index Lifecycle Gate

```bash
./scripts/verify-document-lifecycle.sh
```

The script serially runs:

1. the no-pessimistic-lock static gate;
2. focused local CRUD, external TEXT/JSON, Collection/PDF/batch entry-point,
   and generation-job tests;
3. V39-to-V45, triple-identity, freshness, local-generation/vector-generation
   fencing, transaction
   rollback, and hard-delete cascade acceptance on disposable PostgreSQL, with
   Surefire XML parsing that requires `skipped=0`;
4. reference-client HTTP retry, CAS, checkpoint resume, and secret-not-at-rest
   tests;
5. `mvn clean compile test-compile` and the full backend suite;
6. WebUI Vitest, production build, alignment, and Documents Mock Playwright;
7. bilingual project-documentation and `git diff --check` gates.

The focused V42/V51 Sync Run HTTP contract can also be run independently:

```bash
./scripts/verify-document-sync-runs.sh
```

It migrates an empty disposable database through V52, enables authentication,
creates restricted read/write and read-only principals, and exercises Sync Run
begin, batch idempotency, exact failed replay, preview/complete tombstoning,
namespace and Collection ACLs, anti-enumeration, durable item receipts, status
filtering, `limit=1` cursor pagination, active/terminal traversal semantics,
`Cache-Control: no-store`, sensitive-error masking, and the
no-pessimistic-lock gate. Evidence is written under
`.verification/document-sync-runs/<run-id>/summary.md` without credentials,
cursors, external IDs, or business payloads.

The focused PostgreSQL service test can also use an explicitly disposable
local database:

```bash
DOCUMENT_SYNC_RUNS_IT_JDBC_URL=jdbc:postgresql://127.0.0.1:5432/<disposable-db> \
DOCUMENT_SYNC_RUNS_IT_USERNAME=postgres \
DOCUMENT_SYNC_RUNS_IT_PASSWORD= \
DOCUMENT_SYNC_RUNS_IT_CLEAN_CONFIRM=YES \
mvn -pl spring-ai-rag-core -am \
  -Ddocument-sync-runs.it.enabled=true \
  -Dtest=DocumentSyncRunsPostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

The test repeatedly calls `Flyway.clean()` and must never target development
or production.

### Local Keyword / Vector Decoupling Gate

```bash
KEYWORD_VECTOR_VERIFY_RUN_ID=full-gate-4 \
KEYWORD_VECTOR_PLAYWRIGHT_PORT=4191 \
./scripts/verify-keyword-vector-decoupling.sh
```

This focused one-command gate migrates an isolated PostgreSQL database through
V43, runs the local-chunk lifecycle and English/Chinese/trigram full-text
integration tests, requires `skipped=0`, runs
`mvn clean compile test-compile`, and verifies the WebUI with TypeScript,
Vitest, production build, alignment, and no-screenshot Mock Playwright. It
also runs the pessimistic-lock static gate and writes evidence under
`.verification/keyword-vector-decoupling/<run-id>/`.

PostgreSQL selection is: explicit `DOCUMENT_LIFECYCLE_IT_JDBC_URL`, a
disposable database created from current-shell/`.env` `POSTGRES_*`, then a
pgvector container started directly by the Docker CLI. A caller-provided JDBC
URL must identify a disposable database. Mock Playwright uses DOM, network, and
test assertions only; screenshots are disabled. Evidence is written under
`.verification/document-data-plane/<run-id>/summary.md`.

### Document Relocation And Derivation Integrity Gates

```bash
./scripts/verify-document-relocation.sh
./scripts/verify-derivation-integrity.sh
```

The relocation gate covers V44, dual-Collection ACL, exact idempotent replay,
active Sync Run fencing, permanent retired-address protection, and the shared
TEXT/JSON data-plane semantics. The derivation gate covers V45, strict physical
freshness, paged and aggregate diagnostics, preview tokens/fingerprints,
short-transaction repair-item leases, and vector repair that queues provider
work only when still required. Both require `skipped=0` for PostgreSQL tests,
then run backend compilation, the frontend build, and Mock Playwright based on
DOM, network, and API assertions; screenshots are not acceptance evidence.

To reuse a disposable database, set `NEXT_HIGH_VALUE_IT_JDBC_URL`,
`NEXT_HIGH_VALUE_IT_USERNAME`, and `NEXT_HIGH_VALUE_IT_PASSWORD`, together with
`NEXT_HIGH_VALUE_IT_CLEAN_CONFIRM=YES`. The gate repeatedly calls
`Flyway.clean()` and must never target development or production.

## Coverage

JaCoCo is integrated into all modules:

```bash
# Generate coverage report
mvn clean test jacoco:report

# Report location
# spring-ai-rag-core/target/site/jacoco/index.html
# spring-ai-rag-api/target/site/jacoco/index.html
# spring-ai-rag-documents/target/site/jacoco/index.html
# spring-ai-rag-starter/target/site/jacoco/index.html
```

**Coverage targets**:
- Instruction coverage ≥ 90%
- Branch coverage ≥ 75%

**View coverage**:
```bash
# Quick view (terminal output)
mvn jacoco:check

# Merge multi-module reports
mvn jacoco:report-aggregate
```

## Test Database

Unit tests use mocks or H2-compatible paths. Embedding Profile migration and lock
contention have explicit PostgreSQL integration tests. `EmbeddingProfilePostgresIntegrationTest`
covers fresh/V66 upgrades, fixed vector columns, Profile indexes, atomic replacement,
and retrieval freshness; `EmbeddingProfileMigrationLockPostgresIntegrationTest`
proves V67/V68 roll back completely on lock timeout and can retry after the lock is
released. Both use isolated pgvector Testcontainers:

```bash
./scripts/verify-gated-it.sh EmbeddingProfilePostgresIntegrationTest,EmbeddingProfileMigrationLockPostgresIntegrationTest
```

To rerun only the migration-lock suite, enable its gate explicitly:

```bash
mvn test -pl spring-ai-rag-core -am \
  -Dembedding-profile-migration.it.enabled=true \
  -Dtest=EmbeddingProfileMigrationLockPostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

The explicit PostgreSQL command below remains available to rerun only the base Profile suite.

```bash
mvn -pl spring-ai-rag-core \
  -Dembedding-profile.it.enabled=true \
  -Dtest=EmbeddingProfilePostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  test
```

This suite is now gated like its twenty-two siblings and starts its own
pgvector container, so it needs nothing but a Docker daemon. It used to have no
switch at all and to require `-Drag.it.jdbc-url`, a property no script in the
repository sets — seven tests that could not run in any automated path.

To point it at a database you already have:

```bash
EMBEDDING_PROFILE_IT_CLEAN_CONFIRM=YES \
mvn -pl spring-ai-rag-core \
  -Dembedding-profile.it.enabled=true \
  -Dtest=EmbeddingProfilePostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Drag.it.jdbc-url=jdbc:postgresql://127.0.0.1:35267/embedding_profile_test \
  -Drag.it.username=postgres \
  -Drag.it.password=postgres \
  test
```

The confirmation is required because the suite runs `flyway.clean()` against
whatever URL you hand it, which drops every object in that schema.
`scripts/verify-external-db-safety.mjs` enforces the same rule for every suite
that accepts an external database.

### Collection Key Acceptance Gate

Collection identity has focused DTO, resolver, ACL, service, controller,
MockMvc, OpenAPI, and PostgreSQL coverage. The real PostgreSQL/Testcontainers
test executes V27/V28 and verifies legacy backfill collision avoidance,
1/128-character boundaries, visible-ASCII checks, case sensitivity, soft-delete
reservation, SQL-level immutability, and concurrent uniqueness:

```bash
TESTCONTAINERS_RYUK_DISABLED=true \
mvn -pl spring-ai-rag-core -am \
  -Dapi.version=1.40 \
  -Dcollection-key.it.enabled=true \
  -Dtest=CollectionKeyPostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  test
```

Before runtime acceptance, run the compile and focused integration gates
serially:

```bash
mvn clean compile test-compile

mvn -pl spring-ai-rag-core -am \
  -Dtest='*Collection*,*ApiKey*,OpenApiContractTest,RagControllerIntegrationTest,RagSearchControllerTest,RagChatControllerTest,PdfImportControllerTest' \
  -Dsurefire.failIfNoSpecifiedTests=false \
  test
```

WebUI acceptance requires `npm run test:run`, `npm run build`, and the Mock API
Playwright suite. Runtime smoke should then create a unique key and cover
create, by-key get/update, clone with a new target key, export/import with a new
key, soft delete, restore, duplicate conflict, and document/search/chat key
inputs.

### Collection Provisioning Idempotency Acceptance Gate

```bash
./scripts/verify-collection-provisioning.sh
```

The seven-stage gate first runs focused owner, fingerprint, configuration,
service, controller, capability, OpenAPI, and WebUI retry tests. It then
migrates disposable PostgreSQL through V52 and requires all nine integration
tests to execute with `skipped=0`. The final HTTP phase starts two real backend
instances on one database and proves first create, cross-instance and
post-restart replay, canonical request equivalence, semantic conflict, owner
isolation, restricted ACL rejection, soft-deleted current-state replay,
exactly one create audit, and `503` fail-closed behavior when the ledger is
unavailable. Database assertions confirm V52, expected ledger/Collection
counts, and no plaintext credential.

Rerun only the disposable dual-instance HTTP phase with:

```bash
COLLECTION_PROVISIONING_VERIFY_PHASE=http \
./scripts/verify-collection-provisioning.sh
```

WebUI coverage asserts through request interception that one user submission
uses one UUID across Axios retries and a later submission uses a different
UUID. No screenshot is used as acceptance evidence.

### Guarded Collection Purge And Retirement Acceptance Gate

```bash
./scripts/verify-collection-purge.sh
```

This nine-stage gate runs the no-pessimistic-lock check, focused
purge/Collection/feedback/audit/OpenAI-scope tests, the real PostgreSQL
V1-V61 purge matrix, `mvn clean compile test-compile`, full WebUI
typecheck/Vitest/lint/production build, Collection Mock Playwright, bilingual
documentation validation, shell syntax, and whitespace checks. Each run writes
step evidence to
`.verification/collection-purge/<run-id>/summary.md`.

The PostgreSQL phase uses Testcontainers by default and requires all five
purge scenarios plus all six integration-observability V56 compatibility
scenarios to execute with `failures=errors=skipped=0`. A caller-provided
disposable database can be selected explicitly:

```bash
COLLECTION_PURGE_IT_JDBC_URL=jdbc:postgresql://127.0.0.1:55439/purge_it \
COLLECTION_PURGE_IT_USERNAME=postgres \
COLLECTION_PURGE_IT_PASSWORD=postgres \
COLLECTION_PURGE_IT_CLEAN_CONFIRM=YES \
./scripts/verify-collection-purge.sh
```

The matrix covers empty and populated Collections, mixed local/external
documents and all derivations, feedback/Chat reference cascades, unrelated
data and independent-file retention, active sync/repair/session-lease
blocking, malformed historical-reference fail-closed behavior, root/ADMIN/
loopback authorization, whole-transaction rollback after a changed preview,
exact successful replay, expiry cleanup, and the retired tombstone. Mock
Playwright uses only DOM, accessibility state, request JSON, and network
responses to prove capability gating, token non-rendering, exact-key
confirmation, active-card removal after success, and no automatic retry after
a `409`. Screenshots are not acceptance evidence.

The fast gate does not include real providers. After all mocks pass, start a
real service on isolated PostgreSQL/ports and run:

```bash
BASE_URL=http://127.0.0.1:18081 \
REAL_LLM_ENV_FILE=.env \
REAL_COLLECTION_PURGE_LOG_DIR=.verification/collection-purge/real-provider \
POSTGRES_HOST=127.0.0.1 \
POSTGRES_PORT=5432 \
POSTGRES_DATABASE=spring_ai_rag_purge_acceptance \
POSTGRES_USER=postgres \
POSTGRES_PASSWORD=postgres \
./scripts/real-collection-purge-e2e-smoke.sh
```

The script covers real embedding, Spring Event worker wake-up before the
Scheduled recovery scan, readiness, vector-only natural-language retrieval,
two native Chat turns, OpenAI-compatible Chat, preview/apply/exact replay,
three explicit retired-path rejections, default-scope exclusion, global and
Collection purge-operation rollups, and database tombstone facts. Durable
evidence contains only status, model, answer length, boolean assertions,
counts, and source IDs. It must not contain API keys, request bodies,
plaintext confirmation tokens, document bodies, or full model answers. Watch
backend logs during the run; any observation drop, provider error, or
database-constraint failure must be explained and resolved. All four global
and Collection preview/apply rollups must be positive. The script fails with
explicit conditions instead of relying on Bash-version-specific interaction
between arithmetic commands and `set -e`.

### Multi-Collection Retrieval Acceptance Gate

The scope implementation has DTO, resolver, ACL, SQL-fragment, vector/full-text
provider, Chat/Search/JSON, MockMvc, OpenAPI, WebUI, and PostgreSQL coverage.
The real PostgreSQL/Testcontainers test starts `pgvector/pgvector:pg16`, runs
Flyway V1..latest from an empty schema, and exercises the vector query with actual
PostgreSQL `bigint[]` bindings:

```bash
TESTCONTAINERS_RYUK_DISABLED=true \
mvn -pl spring-ai-rag-core -am \
  -Dapi.version=1.40 \
  -Dmulti.collection.it.enabled=true \
  -Dtestcontainers.pg.image=pgvector/pgvector:pg16 \
  -Dtest=MultiCollectionRetrievalPostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  test
```

`pg16` is only the default baseline; the verified coverage for 15/17/18, the
minimum pgvector version, and reproduction commands are in the
[PostgreSQL / pgvector support matrix](postgres-support-matrix.md).

The matrix verifies that unrestricted `CALLER_VISIBLE` includes unassigned
documents, `ANY_COLLECTION` excludes them, selected A+B cannot return another
Collection, an empty selected Collection stays empty, selected Collections and
explicit document IDs intersect in SQL, JSON records honor `document_type`, and
disabled, stale, or wrong-Profile documents remain excluded. Focused provider
tests separately verify that English FTS, pg_jieba, and pg_trgm use the same
`RetrievalScopeSql` predicates.

WebUI acceptance covers all three modes, multi-selection, server-side
Collection search and pagination, selected-empty blocking, and the Chat SSE
object request. Run `npm run test:run`, `npm run typecheck` (or
`npx tsc -b --pretty false`), `npm run build`, and the core Mock Playwright suite.

**Do not run `npx tsc --noEmit` here.** The WebUI's `tsconfig.json` is a solution
file: it carries `references` and no `files` or `include`, so a bare `tsc --noEmit`
compiles **nothing** and exits 0 — verified on 2026-10-06 by appending
`const __probe: number = "definitely not a number";` to `src/pages/Collections.tsx`,
after which it still reported success. The same run passed a real error it had been
hiding: `Collections.tsx` had come to use `i18n` in a component that never destructured
it, and six other components destructured `i18n` without using it. `npm run typecheck`
(`tsc -b`) reported all seven; `tsc --noEmit` reported none. `HEARTBEAT.md` records a
2026-04-25 entry claiming `tsc --noEmit ✅`, which is that empty green — the log is
append-only, so it stands as a record of what was run rather than of what passed.

`npm run typecheck` is now part of `npm run lint`, which `ci.yml`'s webui job runs, so
a type error cannot reach `main` unremarked even though `npm run build` would also have
caught it.

### JSONB Structured-Record Acceptance Gate

The JSONB implementation has both mocked HTTP/service coverage and a real
PostgreSQL/Testcontainers test. The latter starts `pgvector/pgvector:pg16`,
executes Flyway V1..latest from an empty database, and verifies JSONB round-trip,
nested `payloadContains`, V34 GIN planner use, payload-only versioning,
identical descriptions with distinct records, and cascade cleanup:

```bash
TESTCONTAINERS_RYUK_DISABLED=true \
mvn -pl spring-ai-rag-core -am \
  -Dapi.version=1.40 \
  -Djsonb.it.enabled=true \
  -Dtest=JsonbStructuredRecordsPostgresIntegrationTest \
  test
```

The focused all-layer gate is:

```bash
./scripts/verify-jsonb-records.sh
```

It also runs the API DTO, chunker, JSON service/controller/OpenAPI, Maven
compile, WebUI build, Mock Playwright, project-docs, and whitespace checks.
`.verification/jsonb-verification/<run-id>/summary.md` is the recorded result.
The browser preview binds strictly to `JSONB_PLAYWRIGHT_PORT` (default `4174`);
use an unused port when another local service occupies it. Run the complete
gate serially because the Maven clean phase removes module `target/` output.

### OpenAI Compatibility Preview Acceptance Gate

```bash
./scripts/verify-openai-compatibility.sh
```

The fixed scope covers model aliases, body/header Collection-scope merging,
API-key ACLs, complete text-only messages, unknown-alias errors,
non-streaming JSON, SSE role/content/finish chunk order, and final `[DONE]`.
The script also runs focused tests, `test-compile`, shell syntax, and whitespace
checks, writing evidence under
`.verification/openai-compatibility/<run-id>/`.

### Official SDK External-Client Black-Box Acceptance

The OpenAI compatibility layer must also pass real HTTP client acceptance; MockMvc,
controller tests, or WebUI success alone are not sufficient:

```bash
./scripts/verify-openai-sdk-e2e.sh
./scripts/verify-openai-sdk-e2e.sh --self-test
TESTCONTAINERS_RYUK_DISABLED=true mvn -pl spring-ai-rag-starter -am test \
  -Dtest=ExternalStarterConsumerContextTest -Dstarter-consumer.it.enabled=true \
  -Dsurefire.failIfNoSpecifiedTests=false
```

The script starts isolated PostgreSQL, the mock upstream, a Core standalone service,
and a Starter consumer that does not scan `com.springairag`. Official Python SDK
`2.14.0` and Node SDK `7.34.0` verify models, JSON, SSE, idempotency replay, error
envelopes, and authentication against both topologies. It also proves that the
external Starter consumer can run Flyway V1..latest and expose the same `/v1` client
contract. The isolated topology additionally exercises the live Native/OpenAI
consumer contract and async Collection Purge HTTP lifecycle against its temporary
PostgreSQL database. Evidence is written to
`.verification/openai-sdk-e2e/<run-id>/summary.md`; the default run does not incur
real-model cost.

Only an explicit real address and key enable real-LLM mode. A mock pass must never be
reported as real-model quality evidence. This gate complements
`verify-api-compatibility.sh`, `verify-client-consumer-contract.sh`, the full Maven
regression, and `scripts/dev.sh` startup/health/stop acceptance.
`verify-gated-it.sh` aggregates Core/Starter database suites; explicitly enabled
Starter IT fails rather than skips when Docker is unavailable. The runners have
20 positive/negative mutation checks for unexpected success, missing `[DONE]`,
duplicate termination, ordering, and identity errors. Isolated HTTP acceptance also
covers ACLs, PostgreSQL quota, upstream 503, Native availability with `/v1`
disabled, and idempotent provider call counts. Use
`verify-release.sh --with-openai-sdk` during release acceptance.

### Client SDK Quickstart And Recovery Acceptance

The minimal Python/Node examples and offline secret-safety gate are independent
of the WebUI:

```bash
./scripts/verify-client-sdk-quickstart.sh --self-test
```

For live HTTP acceptance against an already running service, explicitly provide
the service root URL (without `/v1`) and an API key:

```bash
CLIENT_SDK_LIVE=1 \
CLIENT_SDK_BASE_URL=http://127.0.0.1:18081 \
CLIENT_SDK_API_KEY="$RAG_ROOT_API_KEY" \
./scripts/verify-client-sdk-quickstart.sh
```

The recovery-readiness gate starts disposable PostgreSQL, runs every repository
Flyway migration, compares the database's actual `flyway_schema_history` with
the repository migration inventory, and runs the budget/governance PostgreSQL
integration tests. It is not a backup, restore-point, or cloud disaster-recovery
system:

```bash
./scripts/verify-recovery-readiness.sh
```

The release script does not run these extra gates by default. Opt in explicitly
with `./scripts/verify-release.sh --with-client-sdk --with-recovery-readiness`.
Neither offline nor Mock success is real-LLM quality evidence.

### Durable Embedding Jobs Acceptance Gate

```bash
./scripts/verify-embedding-jobs.sh
```

The script serially runs service/worker/controller focused tests, starts
isolated PostgreSQL, migrates an empty database through V1–V52, verifies V33
active-job coalescing, atomic force upgrades, and concurrent-worker atomic
conditional claims, then runs `test-compile`, shell syntax, and whitespace
checks. Set `EMBEDDING_JOBS_IT_JDBC_URL` to reuse an existing isolated database.

### Document Processing Run/Stage PostgreSQL Acceptance Gate

Processing Run is a stage ledger above the existing durable Embedding Job. The
focused suite migrates an empty database through V1–V61 and verifies five fixed
stage initialization, worker-claim mirroring, stage CAS/progress, Job terminal
mirroring, and the base constraints, without replacing the Job's lease, retry,
or generation fencing:

```bash
TESTCONTAINERS_RYUK_DISABLED=true \
mvn -pl spring-ai-rag-core -am \
  -Ddocument-processing.it.enabled=true \
  -Dtest=DocumentProcessingRunPostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  test
```

The suite is gated by `document-processing.it.enabled` and is registered in
`scripts/verify-gated-it.sh`. Run only it with
`./scripts/verify-gated-it.sh DocumentProcessingRunPostgresIntegrationTest`;
the `document-processing.it.*` system properties can point at an explicitly
disposable PostgreSQL database.

### PDF Import PostgreSQL Acceptance Gate

```bash
TESTCONTAINERS_RYUK_DISABLED=true \
mvn -pl spring-ai-rag-core -am \
  -Dpdf-import.it.enabled=true \
  -Dtest=PdfImportPostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  test
```

`PdfImportPostgresIntegrationTest` is gated behind `pdf-import.it.enabled` so a
plain `mvn test` never needs a Docker daemon. The suite starts
`pgvector/pgvector:pg16` (override with `TESTCONTAINERS_PG_IMAGE`), migrates an
empty schema through Flyway and asserts the highest installed version, then
drives the real `/api/v1/rag/files/pdf` endpoint with PDFBox-generated PDFs
through MockMvc. It checks that readable metadata survives the import, that
`/api/v1/rag/files/tree` resolves the stored `pdf-import:{uuid}/default.md`
source to preview and raw routes, that a non-PDF file has no import metadata, and
that a mid-batch failure rolls back files a JPA flush had already written.

Until Batch 790 this switch appeared in no script and in no document outside an
archived progress note, so both test methods had no documented way to run.
`scripts/verify-integration-test-switches.mjs` now fails when a gated suite has
no run path, in either direction.

### Document Parsing Corpus Acceptance (deterministic, no Docker or model)

```bash
mvn -pl spring-ai-rag-core -am \
  -Dtest=DocumentParsingCorpusAcceptanceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

`DocumentParsingCorpus` generates the fixed corpus deterministically at test
runtime: multi-column PDF, table PDF, a scanned PDF with no text layer, DOCX,
HTML with script/style noise, Markdown, UTF-8/GBK/UTF-16 text, an ultra-long
single line, and corrupt/encrypted/fake-extension files. The test asserts
reading order, table rows staying on one output line, noise removal, correct
decoding, and `NO_EXTRACTABLE_TEXT` for scanned PDFs. Chunks are validated with
a fixed-hash fake embedding to prove each one is non-empty, bounded, and
embeddable. This suite runs in plain `mvn test` and consumes no Docker daemon
or model quota.

### Multi-Instance Acceptance Gate

Replicas sharing one PostgreSQL are verified by `MultiInstancePostgresIntegrationTest`, gated
by `-Dmulti-instance.it.enabled=true`:

```bash
./scripts/verify-gated-it.sh MultiInstancePostgresIntegrationTest
```

It covers two store instances sharing one rate-limit quota, two cleanup instances deleting each
TTL row once, two index managers building one HNSW index at startup, and a crashed replica's
invalid index being repaired by another instance. Cross-instance chat lease races and crash
takeover are covered by `ChatSessionPostgresIntegrationTest` (`-Dchat.it.enabled=true`). See
[Multi-Instance Semantics](multi-instance-semantics.md).

### Multi-tenancy real PostgreSQL gated suites (WP2–WP10)

Each multi-tenancy work package has its own opt-in switch for its real
PostgreSQL suite. All of them are aggregated by `./scripts/verify-gated-it.sh`;
to re-run one suite directly, pass its switch explicitly:

```bash
mvn -o -pl spring-ai-rag-core -am test \
  -Dtenant-base.it.enabled=true \
  -Dtest=TenantBaseMigrationPostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dtenant-rls.it.enabled=true \
  -Dtest=TenantRlsVerifierPostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dtenant-isolation.it.enabled=true \
  -Dtest=TenantRlsIsolationPostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dtenant-guc-ds.it.enabled=true \
  -Dtest=TenantGucDataSourcePostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dtenant-jobs.it.enabled=true \
  -Dtest=TenantJobDispatcherPostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dtenant-wp8.it.enabled=true \
  -Dtest=TenantWp8EvidencePostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dtenant-wp9.it.enabled=true \
  -Dtest=TenantWp9PostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dtenant-wp10.it.enabled=true \
  -Dtest=TenantWp10PostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dtenant-admin-api-key.it.enabled=true \
  -Dtest=TenantAdminApiKeyIsolationPostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dtenant-skewed-recall.it.enabled=true \
  -Dtenant-skewed-recall.total-rows=20000 \
  -Dtest=TenantSkewedHnswRecallPostgresIntegrationTest
```

These suites need only a disposable PostgreSQL (Testcontainers
`pgvector/pgvector:pg16`) and never call a real model provider. Migration and
assertion connections explicitly set `lock_timeout=30s` and
`statement_timeout=900000` so a non-transactional DDL wait on a concurrent
transaction fails fast instead of hanging. The HNSW + RLS performance benchmark
is a separate gate with `-Dtenant-hnsw-bench.it.enabled=true`; its command and
thresholds are in [quality defaults](quality-defaults.md).
The skewed-corpus recall gate uses an 80% / 15% / 5% large/medium/small tenant
distribution and 20,000 rows by default; set
`-Dtenant-skewed-recall.total-rows=300000` for a production-scale run. It
requires the 5% tenant to reach `Recall@10 >= 0.90` under the real
`rag_app` (`NOBYPASSRLS`) role and asserts that the plan uses the
Embedding-Profile HNSW index. Both benchmarks are registered in
`scripts/verify-gated-it.sh`.

HTTP and external-CAS suites also run behind explicit switches:

```bash
mvn -o -pl spring-ai-rag-core -am test \
  -Dstrict-app-role.it.enabled=true \
  -Dtest=TenantStrictAppRoleHttpIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Doperator-http.it.enabled=true \
  -Dtest=OperatorConsoleStrictHttpPostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dexternal-cas.it.enabled=true \
  -Dtest=DocumentMutationExternalCasPostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dderived-cleanup.it.enabled=true \
  -Dtest=TombstoneDerivedIndexCleanupPostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Dprefilter-routing.it.enabled=true \
  -Dtest=PrefilterRoutingPostgresIntegrationTest
mvn -o -pl spring-ai-rag-core -am test \
  -Ddddml-kg.it.enabled=true \
  -Dtest=DddmlSyncAndKgPostgresIntegrationTest
```

The tenant-admin API-key isolation suite covers tenant-scoped listing,
consistent cross-tenant `404` responses for policy, revoke, rotate, and staged
rotation, privilege escalation rejection, self-revocation rejection, last-admin
protection, `403` for NORMAL management calls, and completion of a tenant-scoped
staged rotation. Because `rag_api_principal` / `rag_api_key` are the RLS-free
CREDENTIAL table family, these defenses also require real-database Service-layer
coverage.

### Running the Whole Gated Inventory

```bash
./scripts/verify-gated-it.sh                                     # every suite
./scripts/verify-gated-it.sh ChatSessionPostgresIntegrationTest  # one suite
```

The gated inventory is reconciled by `verify-integration-test-switches.mjs`
against `verify-gated-it.sh`; the audit baseline is 33 gated classes and 249
test methods, each behind its own `<x>.it.enabled` switch so a plain `mvn test`
never needs a Docker daemon. `verify-gated-it.sh` is the one command that turns
all of them on and takes about nine to nineteen minutes locally; nightly's
`gated-postgres` job runs it. The PR layer no longer runs it, so feedback does
not stay above twenty minutes.

Two things about that inventory are worth stating plainly, because both were
false until Batch 912:

- **It is complete as of Batch 912.** Until then the script's own comment —
  "runs all database-only suites" — described three of them. The other twenty
  could be run one at a time by their feature's script and by nothing else, and
  `verify-integration-test-switches.mjs` was green throughout, because
  "some run path turns this switch on" and "one command runs the inventory" are
  different questions. The gate now asks the second one too, and
  `unaggregated-gated-suite` is its name.
- **Two of its test methods were red.** `PdfImportPostgresIntegrationTest`
  fails to load its Spring context: since Batch 851 the controller takes
  `CollectionIdentityResolver` as a required constructor dependency, and the
  suite's hand-written `@Import` list never added it. The suite is gated, and
  the gate only checked that the switch was *switchable*, so nothing had run
  it. If you add a suite to `ALL_SUITES`, expect to find something.

**Run it before `verify-test-visibility`, not after.** Both write
`spring-ai-rag-core/target/surefire-reports`, and this script's output is the
newer of the two: `verify-test-visibility.mjs` reconciles the test source tree
against those reports in both directions, so a reports directory holding only
a partial gated-class set makes it report hundreds of sources that "neither ran
nor skipped". Twelve of the `scripts/verify-*.sh` acceptance scripts are a third
way to lose them — each starts with a compilation gate like
`mvn clean compile test-compile`, and `clean` takes the whole `target/`
directory with it. Five of the twelve put the reports back by re-running an
unscoped `mvn test`; the other seven say so in their own header, which
`verify-gate-wiring.mjs` enforces as `unannounced-report-destruction`, so a
thirteenth way in would turn that gate red rather than surprise you. The order that works is

```bash
mvn test                                  # full suite
./scripts/verify-gate-entry-points.mjs    # any gate reading surefire reports
./scripts/verify-gated-it.sh              # gated inventory — reports now stale
```

If a reports-reading gate reports *no surefire reports at all* rather than a
count mismatch, something ran `clean` since your `mvn test` — that is a
different failure from a stale report set, and the self-test now says so.

### Unassigned-Document Chat Commit Fence

`UnassignedDocumentChatFencePostgresIntegrationTest` verifies that after the V65
migration an unassigned document can still reserve durable Chat source references
under the default caller-visible scope, while revision/CAS and collection cleanup
constraints remain enforced. Plain `mvn test` does not start Docker; run the
focused acceptance explicitly when needed:

```bash
TESTCONTAINERS_RYUK_DISABLED=true \
TESTCONTAINERS_PG_IMAGE=pgvector/pgvector:pg16 \
mvn -pl spring-ai-rag-core -am \
  -Dunassigned-chat-fence.it.enabled=true \
  -Dtest=UnassignedDocumentChatFencePostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

It can also be run through
`./scripts/verify-gated-it.sh UnassignedDocumentChatFencePostgresIntegrationTest`
as part of the full gated inventory. The suite uses disposable PostgreSQL only;
it does not call a real model provider.

### Path Traversal Probe (no gate — runs in the default test run)

```bash
mvn -pl spring-ai-rag-core -Dtest=SecurityPathTraversalProbeTest test
```

`SecurityPathTraversalProbeTest` answers a question Batch 794 could only work
around: what a servlet container actually does with a request line such as
`/actuator/../api/v1/rag/...`. The suite starts the real server on a random port
and writes the request line to a **raw socket**, because `HttpClient` and every
browser normalise the URI before it leaves the process and would answer a
question about the client; MockMvc likewise never runs the container's URI
mapping. Only the bytes on the wire settle what the container routes.

The measured result, now recorded by a filter that runs ahead of auth:

```
requestURI  = /actuator/../api/v1/rag/probe-protected
servletPath = /api/v1/rag/probe-protected
```

The filter is matched on the normalised path and handed the raw one — the
disagreement `SecurityPathExclusions` guards against is real. The request then
returns 404 either way, because Spring MVC resolves the handler from the
unnormalised URI.

**This suite is deliberately not gated.** It needs no database and no model
provider, only the servlet container that is always there; a security invariant
that executes only when someone remembers a flag is a weak invariant.

**What it does not prove.** Deleting the fail-closed branch from
`SecurityPathExclusions` leaves all five cases green, because routing 404s the
traversal regardless. The anonymous 404 is therefore *not* evidence that the
exclusion rule works — `SecurityPathExclusionsTest` is what pins that rule, and
it fails when the branch is removed. The probe owns the container-level
precondition; the unit suite owns the rule.

### Next High-Value Features Acceptance Gates

```bash
./scripts/verify-retrieval-diagnostics.sh
./scripts/verify-retrieval-filters.sh
./scripts/verify-embedding-operations.sh
./scripts/verify-managed-quality.sh
./scripts/verify-no-pessimistic-locks.sh
# or run A–D serially:
./scripts/verify-next-high-value-features.sh
```

The fixed scopes cover retrieval diagnostics (V35), metadata/payload filters
(V36), embedding operations (V37, including SYNC/ASYNC/SKIP, ACL pagination,
and readiness), citation / managed suites (V38), and the post-V39 static gate
that prohibits explicit pessimistic coordination. The aggregator must run
serially because Maven clean removes module `target/` output.

### Live Retrieval Quality Regression Gate

```bash
BASE_URL=http://127.0.0.1:18081 \
  ./scripts/verify-quality-regression.sh
```

The gate first validates the contract between
`testdata/regression/retrieval-core-v1.json` and the committed baseline, then
calls real embedding/search APIs. Stable
`collectionKey + sourceNamespace(default) + externalId` identities define
relevance. It checks Hit Rate, MRR, Recall@K, nDCG, per-case
minimums, baseline regression, Collection-decoy leakage, and an explicit-empty
JSONB result. Provider, database, or embedding failures return nonzero and are
never reported as quality passes.

### `EACH_COLLECTION` Coverage Black-Box Regression

```bash
./scripts/verify-collection-coverage.sh --self-test
BASE_URL=http://127.0.0.1:18081 ./scripts/verify-collection-coverage.sh
```

The live command idempotently upserts the dedicated
`retrieval-collection-coverage-v1` fixture through external HTTP APIs, then
repeats GLOBAL and EACH Search calls. POST Search must preserve its existing
top-level `RetrievalResult` array contract. Hard assertions cover that response
shape, every expected hit Collection in EACH, selected-scope isolation,
forbidden-source exclusion, summary consistency, and the absence of a coverage
header on GLOBAL. It also writes comparative Hit Rate, MRR, Recall@K, nDCG,
result-count, and p95-latency evidence. The fixture uses reserved keys and a
dedicated source namespace; existing data is not deleted. A live run requires
the service, PostgreSQL, and real embedding configuration; credentials are
read from the environment or `.env`. Evidence goes to
`.verification/collection-coverage/`. Release verification runs only the local
self-test by default; use `--with-collection-coverage` for live HTTP acceptance.

### KNOWLEDGE Post-Retrieval Evidence Assembly Focused Regression

```bash
mvn -pl spring-ai-rag-core -am \
  -Dtest=RetrievalContextAssemblyPostProcessorTest,PromptBudgetDocumentPostProcessorTest,\
RetrievalDocumentMapperTest,ModeAwareChatClientFactoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
./scripts/verify-gated-it.sh MultiCollectionRetrievalPostgresIntegrationTest
```

`testdata/regression/context-assembly-v1.json` is the versioned quality fixture. It covers
cross-chunk definitions, table headers/units, multi-step procedures, overlap removal,
Chinese/emoji text, synthetic headings, and anchor restoration under a tight budget. Unit
tests must inspect the final text sent by the advisor to the model, not only the
post-processor return value. Sources must continue to use the original anchor citation
handle; `contextAssembly` is additive metadata only. The PostgreSQL suite also verifies
Collection/document/metadata scope, keyword-only retrieval, freshness, deleted/disabled
documents, hash/chunker/generation/seed-text mismatches, and JSON-record isolation.

Real Chat acceptance uses an isolated database and port through `scripts/dev.sh`, with a
self-owned fixture where retrieval hits the middle chunk only. It verifies that required
facts reach the final model input and answer, sources still retain the anchor, and diagnostics
exist without high-cardinality body/ID/hash data. A real call proves only this fixture's
contract; it does not replace deterministic tests and cannot pass solely because the answer is
non-empty or one LLM judge score is positive.

### Managed API Principal PostgreSQL Matrix

Run the V48-to-V55 migration, credential lifecycle, operation-capability,
idempotent provisioning/replay/conflict, owner isolation, concurrent first
create, immediate and staged rotation, complete/cancel/expiry/family revoke,
policy deadline clamping, rotation/revocation replay state, policy concurrency,
last-ADMIN, last-used, shared-quota, and bounded-cleanup matrix against real
PostgreSQL:

```bash
TESTCONTAINERS_RYUK_DISABLED=true \
mvn -pl spring-ai-rag-core -am \
  -Dmanaged-api-principal.it.enabled=true \
  -Dtest=ManagedApiPrincipalPostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

All tests must execute with `skipped=0`. Disabling Ryuk is only a local Docker
compatibility workaround; the test still stops its PostgreSQL container.
Release acceptance also starts two isolated backend instances on one database
to prove next-request revocation and a single shared request quota.

Use the unified script for the complete release gate:

```bash
./scripts/verify-managed-api-principals.sh

# Explicitly exercise the real provider after every Mock gate passes
MANAGED_API_REAL_ENV_FILE=.env \
MANAGED_API_REAL_LLM_PROVIDER=minimax \
./scripts/verify-managed-api-principals.sh --with-real-llm
```

The script serially runs the PostgreSQL migration/concurrency matrix,
`mvn clean compile test-compile`, the full Maven suite, WebUI Vitest/TypeScript/
production build/alignment, core Mock Playwright, and lock/documentation gates.
It then starts two real backends sharing a disposable PostgreSQL database plus
one Vite frontend to verify read-only identity/GET access, write `403`,
capability inheritance across rotation, rejection without persistence for
invalid capabilities, authenticated capability discovery, cross-instance
keyed provisioning/create/replay/conflict, staged prepare/replay/conflict/
complete/cancel/deadline/family-revoke, shared quota across overlap credentials,
replay after rotation/revocation, global quota, policy CAS, quota-store failure
closure, and no-screenshot real Playwright.
Real-LLM mode also covers native JSON/SSE and OpenAI-compatible JSON/SSE with a
principal explicitly limited to `RAG_READ`. It first proves that a write
returns `403` without changing the provider counter, then proves idempotent
replay does not call the model again. It exercises staged complete, cancel with
session restoration, and pending-family revoke, requiring exactly nine
successful real provider calls while rejected/replayed requests add zero.
Evidence is written to
`.verification/managed-api-principals/<run-id>/summary.md`; sensitive responses
remain only in the gitignored, permission-restricted `private/` directory.

`MANAGED_API_REAL_LLM_PROVIDER` accepts `openai`, `minimax`, or `anthropic`.
The script requires a key, base URL, and model only for the selected provider;
the summary records the provider selection without recording its key.

Those nine calls are the deterministic expected count for this managed-
principal staged-lifecycle contract. They are not an upper limit for broader
client-lifecycle acceptance,
which should continue through real Chat and Embedding paths for create, update,
delete, restore, credential rotation, and post-restart behavior.

### Managed API Principal Expiry Alert Gate

```bash
API_KEY_EXPIRY_ALERT_VERIFY_PHASE=focused \
./scripts/verify-api-key-expiry-alerts.sh

./scripts/verify-api-key-expiry-alerts.sh
```

The focused phase runs the affected backend tests, an empty-database V1-V61
PostgreSQL lifecycle matrix, WebUI typecheck/Vitest/alignment/production build,
and Alerts Mock Playwright in one pass. PostgreSQL scenarios cover eight-way
concurrency producing one active condition/notification claim, same-row
`WARNING → CRITICAL → EXPIRED` transitions, same-phase refresh, extension and
revocation resolution, a new history row after re-entry, missed-event recovery,
fair scanning beyond one batch, and the low-sensitivity durable projection.
Playwright uses network, JSON, DOM visibility, and accessibility assertions
only, never screenshots. The `all` phase also runs
`mvn clean compile test-compile`, no-pessimistic-lock, bilingual-documentation,
shell, diff, and added-line secret gates. Real-provider lifecycle acceptance
runs separately after the Mock gates and requires continuous log observation.

### Durable Alert Notification Outbox Gate

```bash
./scripts/verify-alert-notification-delivery.sh

MANAGED_API_REAL_ENV_FILE=.env \
MANAGED_API_REAL_LLM_PROVIDER=openai \
./scripts/verify-managed-api-principals.sh \
  --with-real-llm \
  --with-durable-notifications
```

The dedicated gate migrates an empty database through V59 and uses isolated
PostgreSQL, a real local HTTP provider stub, two backend instances, and the
real WebUI. It proves that after-commit events beat the one-minute fallback,
one ledger attempt makes exactly one provider call,
`503 -> RETRY_WAIT -> DELIVERED`, expired leases recover after killing a
process during blocked I/O, the delivery UUID remains stable, receipts remain
low-sensitivity, and the frontend DOM/network contract holds. Browser
assertions never use screenshots.

The combined gate loads `.env` only after Mock, Maven, frontend, and
documentation gates pass, then actually calls the selected Chat LLM and
Embedding service. `--with-durable-notifications` starts an isolated
notification stub, routes WARNING/CRITICAL lifecycle alerts through V58
receipts, and checks uniqueness, eventual delivery, event-driven latency, and
secret safety. Provider errors or an unavailable account pool remain failures
and must be retried; local stub evidence never substitutes for real-model
acceptance.

### Chat Capability Redesign Acceptance Gate

The Chat implementation is verified as three explicit modes:

- `KNOWLEDGE`: Spring AI Modular RAG with the project's hybrid retrieval and
  rerank implementation.
- `AGENT`: Spring AI Tool Calling with the server-owned retrieval scope.
- `PLAIN`: ordinary ChatClient plus memory, without knowledge retrieval.

Run the repeatable local gate:

```bash
./scripts/verify-chat-capability.sh
```

It runs the Chat execution, Tool Calling, memory/history, structured SSE,
controller/integration, and export tests; the V32 session lease/atomicity,
V46 summary-CAS, and V47 durable Chat-turn PostgreSQL matrix, including
`NextHighValueFeaturesPostgresIntegrationTest`; `mvn clean compile test-compile`; full `mvn test`; installation of the
current reactor artifacts followed by the independent
`demos/demo-domain-extension` and `demos/demo-tool-calling-sql` consumer tests; a Spring Boot startup/health
smoke with temporary PostgreSQL and dummy model endpoints; WebUI Vitest,
TypeScript, production build; Chat core Mock Playwright; project-docs; and
whitespace checks. Logs and a Markdown result are written to
`.verification/chat-capability/<run-id>/summary.md`.

The demo is outside the root reactor. Running Maven directly in the demo may
otherwise resolve an older local `spring-ai-rag-starter:1.0.0`; the one-click
gate installs the current workspace artifacts before testing that consumer.

The browser gate uses DOM visibility, request/response assertions, URL
assertions, and test assertions. Screenshots are not used as correctness
evidence. The browser suite covers mode/model requests, AGENT tool lifecycle,
sources, history source restoration, selected Collections, mobile overflow,
`Idempotency-Key` reuse across one retry, response-header/done turn identity,
partial-SSE replay without duplicate assistant bubbles, 409 input retention,
and stop without a retry request.

The `KNOWLEDGE` query-expansion gate also covers
`BoundedMultiQueryExpander` and the real PostgreSQL retrieval path. Focused tests
assert the default three-query plan, no expansion-model call when
`max-retrieval-queries=1`, pre-execution bounding, blank/exact-duplicate
removal, preservation of authorized query context/history, separate KNOWLEDGE
and AGENT budgets, and one shared bounded summary in response and persisted
attempt metadata. The PostgreSQL matrix's
`HybridRetrieverRrfPostgresIntegrationTest` executes expanded queries through
the real `ProjectDocumentRetriever` and `HybridRetrieverService` and verifies
that a duplicate variant does not cause a second embedding/SQL retrieval.

The same focused gate includes `ProjectDocumentJoinerTest`,
`ModeAwareChatClientFactoryTest`, `RetrievalTraceCollectorTest`, and
`ChatExecutionServiceTest`. Together they verify canonical Map-independent
ordering, highest-finite-score retention, anonymous and non-finite score
boundaries, removal before rerank, the four-integer
`metadata.retrieval.documentJoin` contract, persisted-attempt parity, and
absence from AGENT. No test uses query text, document IDs, content, or metadata
values as diagnostic payload.
Run:

```bash
TESTCONTAINERS_API_VERSION=1.40 \
TESTCONTAINERS_RYUK_DISABLED=true \
./scripts/verify-chat-capability.sh
```

The browser phase still uses only DOM, accessibility state, network
request/response, and JSON assertions; screenshots are not correctness
evidence. `metadata.retrieval.queryExpansion` must not contain original query
text, model output, or exception stacks. If Docker or PostgreSQL is unavailable,
retain the `SKIP` evidence; focused Mock tests do not prove the database path.

For rerank document-level evidence diversification, run:

```bash
./scripts/verify-rerank-document-diversity.sh
```

The focused gate first proves the two-pass selector with unit tests and a real
PostgreSQL/pgvector fixture. Its real browser phase uses POST Search JSON for
the diversity contract and the actual GET Search page for DOM/auth/proxy
compatibility. It asserts visible DOM, request/response data, JSON, and
database-backed behavior only; screenshots are disabled. After the real LLM
baseline passes, the gate also compares cap=`0` and cap=`2` against the same
disposable database and fixed fixture. Each variant is warmed up, then collects
20 Search and 5 Chat requests by default and correlates trace IDs through
read-only `rag_retrieval_logs` queries. `runtime-comparison.json` and
`runtime-comparison.md` record Search/Chat retrieval p95, rerank-stage p95,
HTTP latency/payload, and final unique-document count. Latency and payload do
not use pass/fail thresholds; deterministic correctness remains the
PostgreSQL integration matrix's responsibility.

The correlated database `result_count` is the latest retrieval-outcome count.
For Search it must equal the final HTTP result count. For KNOWLEDGE Chat, final
HTTP sources are read from the advisor's post-processed document context, so
query joining, reranking, or prompt budgeting may make that count differ from
the latest retrieval outcome; the runtime artifact records the relationship
without treating two pipeline stages as one contract.

Runtime Chat sampling allows at most two attempts by default for explicit
transient HTTP `429/502/503/504` responses. Each retry is logged; Search,
non-retryable HTTP responses, malformed payloads, and exhausted attempts still
fail the gate. Override the positive attempt bound only with
`RERANK_DIVERSITY_CHAT_MAX_ATTEMPTS`.

The same gate's `HeuristicRerankProviderTest`, `ReRankingServiceTest`, and
`HttpRerankProviderTest` cover no-whitespace CJK partial matching, mixed
languages, English compatibility, blank/long inputs, identical chunks,
default-weight ordering, title-only English/CJK/mixed IDs, exact blank-title
compatibility, title/diversity isolation, field copying, successful HTTP
requests without titles, title-aware heuristic fallback, rejection of Latin
and numeric terms embedded in longer identifiers, outer punctuation,
CJK/non-CJK boundary transitions, symbol-bearing technical terms, and a later
legal occurrence after an earlier embedded occurrence. The
`HybridRetrieverRrfPostgresIntegrationTest` uses real PostgreSQL/pgvector to
put a candidate with a slightly higher vector score and unrelated content
first, then separately proves that CJK chunk relevance and an authoritative
`rag_documents.title` can correct ordering through the real factory and
`ReRankingService`. It also proves that embedded title substrings such as
`storage`/`OpenAI`/`19042` do not outrank complete `RAG`/`AI`/`9042` title
terms. The full class must finish with `failures=0`, `errors=0`, and
`skipped=0`.

The PostgreSQL gate is attempted by default. If Docker is unavailable or the
daemon rejects the negotiated API version, the script records both Docker and
PostgreSQL gates as `SKIP`; `PASS_WITH_SKIPS` is not a complete release gate.
This repository has observed Testcontainers negotiating Docker API `1.32` while
the local daemon required at least `1.40`. Use:

```bash
TESTCONTAINERS_API_VERSION=1.40 \
TESTCONTAINERS_RYUK_DISABLED=true \
./scripts/verify-chat-capability.sh
```

`ChatSessionPostgresIntegrationTest` also accepts a disposable external
database to bypass Testcontainers Docker-API negotiation. It calls
`Flyway.clean()`, so never point it at development or production:

```bash
mvn -pl spring-ai-rag-core \
  -Dtest=ChatSessionPostgresIntegrationTest \
  -Dchat.it.enabled=true \
  -Dchat.it.jdbc-url=jdbc:postgresql://127.0.0.1:5432/disposable_chat_test \
  -Dchat.it.username=postgres \
  -Dchat.it.password=postgres \
  -Dchat.it.clean-confirm=YES \
  test
```

Use `--skip-postgres` only when the environment is intentionally unavailable
and retain the generated summary. The local workaround and mainland-China
registry/certificate notes are documented in
[china-network-guide.md](china-network-guide.md) and
[troubleshooting.md](troubleshooting.md).

The backend smoke binds strictly to `CHAT_STARTUP_PORT=4210`; override it when
that port is occupied. Use `--skip-startup` only when Docker is intentionally
unavailable and retain the resulting `SKIP` record.

Real provider verification is optional and explicit:

```bash
./scripts/verify-chat-capability.sh --with-real-llm
```

A narrower real-provider smoke is also available for this Chat-turn idempotency
delivery. It fixes the request to `PLAIN`, so Chat idempotency can be verified
without an Embedding key:

```bash
BASE_URL=http://127.0.0.1:18081 \
REAL_LLM_ENV_FILE=.env \
./scripts/real-llm-chat-idempotency-smoke.sh
```

Run it against an isolated PostgreSQL-profile server. It verifies native JSON/SSE
first requests, complete same-key replay, key conflict, `GET` turn status, and
that the provider counter increases only once across each first/replay pair. It
does not replace the real Embedding-backed retrieval smoke, and Mock Playwright
or code review is not evidence of real-provider correctness.

The script loads real model configuration from `.env` or the caller environment,
requires `RAG_ROOT_API_KEY` for the real WebUI path, creates a disposable
PostgreSQL database, starts an isolated `scripts/dev.sh` stack on backend
`18083` and WebUI `15175` by default, runs the real WebUI
`chat-real.spec.ts` and provider smoke, and cleans up the stack, overlay
environment, and database. Override the ports with
`CHAT_REAL_BACKEND_PORT` and `CHAT_REAL_FRONTEND_PORT` when needed. Without
this option, the real LLM gate is recorded as `SKIP`; local tests and Mock
Playwright never imply a real model/tool-capable endpoint was validated.

## Client Contract Governance Acceptance

The external Client API is the primary acceptance boundary; WebUI success alone is insufficient.
Run the static governance gate in every release verification:

```bash
./scripts/verify-client-contract-governance.sh
node scripts/lib/api-contract-check.mjs --self-test
```

Against a running PostgreSQL-profile service, run the HTTP compatibility gate as well:

```bash
API_CONTRACT_BASE_URL=http://127.0.0.1:18081 \
API_CONTRACT_API_KEY="$RAG_ROOT_API_KEY" \
./scripts/verify-api-compatibility.sh
```

The black-box gate checks native Chat/Search validation, Retrieval Trace, the governance policy and
audit routes, `X-Trace-Id`, `X-RAG-Failure-Class`, additive error fields, and the rule that a
successful audit response has no persisted `details` field. It accepts the deployment's valid
`200/401/403` authentication outcome for governance routes, but never accepts a server-side `5xx`.
With `API_CONTRACT_RUN_LIVE=1` it additionally exercises live Search and OpenAI-compatible Chat.
For a transport-only OpenAI-compatible probe on a deployment where the default RAG mode cannot
complete the live request safely, set `API_CONTRACT_RAG_MODE=PLAIN`. The gate then adds the
optional `rag.mode=PLAIN` and `rag.memory=STATELESS` request fields; the default remains unchanged,
and this option does not claim that KNOWLEDGE evidence safety was validated.

## Client Consumer Contract Kit

This is the consumer-side acceptance package for external clients; WebUI success
does not replace it. The offline gate is enabled by default:

```bash
node scripts/lib/client-consumer-contract.mjs --self-test
./scripts/verify-client-consumer-contract.sh
```

It verifies legacy requests, additive native JSON/SSE fields and terminal rules,
standard-field isolation for OpenAI JSON/SSE, `FailureClass`/
`EvidenceAssessment` mappings, trace/retry headers, and the deprecated registry.
Only `CLIENT_CONTRACT_LIVE=1` probes a running service. Missing live variables are
recorded as a conditional skip, not an invented pass. See the [Client Consumer
Contract Kit](client-contract-kit.md) for complete examples.

## LLM Budget And Data Governance Acceptance

This batch must be tested as a service contract, not only through the WebUI. The minimum server-side
matrix is:

- budget limit `429` and unavailable-store `503`, with `Retry-After` and no provider invocation;
- sync, stream cancellation, query transform/expand, summary, fallback, and AGENT model paths;
- durable reservation idempotency, settle/release/expiry recovery, concurrent CAS, and V64/V65 Flyway
  migration on both an empty database and a pre-existing V63 database;
- erasure preview/status/apply authorization, confirmation expiry/mismatch, path/body mismatch,
  idempotent terminal replay, partial failure recovery, bounded deletion, and audit-log protection;
- central retention runs exactly once by default while legacy cleanup entry points remain callable
  without duplicate scheduling.

The deterministic PostgreSQL/Flyway acceptance suite is gated so ordinary `mvn test` does not need
Docker. Run it directly when debugging the suite, or through the aggregate runner (which also keeps
it in the repository's gated inventory):

```bash
TESTCONTAINERS_RYUK_DISABLED=true \
TESTCONTAINERS_PG_IMAGE=pgvector/pgvector:pg16 \
mvn -pl spring-ai-rag-core -am \
  -Dllm-budget-governance.it.enabled=true \
  -Dtest=LlmBudgetAndGovernancePostgresIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

```bash
TESTCONTAINERS_RYUK_DISABLED=true \
TESTCONTAINERS_PG_IMAGE=pgvector/pgvector:pg16 \
./scripts/verify-gated-it.sh LlmBudgetAndGovernancePostgresIntegrationTest
```

The external-client gates remain mandatory after these tests: `mvn test`,
`scripts/verify-client-consumer-contract.sh`, OpenAPI additive-only checks, native and OpenAI JSON/SSE
probes, and `scripts/dev.sh` start/status/stop. A real LLM smoke is conditional on credentials, but
a mock provider result never replaces the no-provider-call proof.

## Rules for Writing New Tests

1. **Write tests before implementation** (TDD-friendly)
2. **At least one positive test + one boundary test per public method**
3. **Controller tests** use `MockMvc`, no real HTTP server
4. **Service tests** use `@Mock` pure unit tests or `@SpringBootTest` integration tests
5. **Never `@Ignore` tests** — fix them or delete them
6. **Test names use `should_ describe expected behavior` format**
7. **Each test is independent** — no execution order dependency
8. **Do not add a package-private production overload that only tests can reach.**
   A convenience overload that drops a parameter is a bypass, and a test that
   calls it pins behaviour the product can never exhibit. Batch 815 deleted four
   of them from `RagChatController`; each had passing tests, and the tests were
   the reason the bypass looked legitimate.

   The tell is a request-derived argument that disappears. `ChatPrincipal` is
   derived from `HttpServletRequest`, and `ChatPrincipal.from(null)` does not
   fail — it returns `local()`. So a "just for tests" overload that passes
   `null` does not blow up; it silently returns **unscoped** data, which is the
   dangerous direction. If a test needs a different arity, pass an explicit
   `MockHttpServletRequest` carrying the principal attributes and exercise the
   signature production actually uses.

   Two things make this census harder than "delete and let the compiler help":

   - **The null is often behind a variable.** Batch 819 found an overload that
     read `RequestContextHolder` itself and forwarded whatever it found —
     `HttpServletRequest currentRequest = … instanceof … ? … : null;` — so the
     literal was three lines from the call and no literal-matching rule saw it.
     Start the census from *unmapped public methods*, not from `null` literals.
   - **Deleting the overload is the easy half; migrating the call sites is
     where you will introduce a silent bug.** Insert the new argument at the
     parameter's **semantic position**. Appending is correct only when the new
     parameter is last. `listDocuments` gained `collectionKey` at position 8,
     *before* two date parameters, so a script that appended `null` shifted both
     dates one slot left — and **the compiler could not catch it**, because
     `String` fits both `String collectionKey` and `String createdAfter`. Only
     the tests did. Diff each migrated call against the version before the
     batch; do not trust a green compile.
   - **Some of these overloads always threw.** Two of the eleven Batch 819
     removed existed only to raise `IllegalArgumentException`, and their tests
     asserted that throw. Migrating such a test would preserve a behaviour that
     no longer has a method to live in — delete it and say so, rather than
     inventing a substitute that tests something else.

9. **Run mutation experiments one at a time, and never read a file while one is
   running.** Batch 815's first round of three mutations were all no-ops — the
   patterns did not match, so nothing changed and the tests were green. Reading
   the source during that window showed a line that the mutation had *temporarily*
   written, and it looked exactly like a live authorization hole. A mutation run
   in the background mutates the working tree; any `grep` you issue meanwhile is
   reading experimental state. Two rules follow: serialise mutation runs, and
   confirm a surprising finding against a copy taken **before** the experiment
   started.

## Performance Benchmark Tests

`RetrievalBenchmarkTest` verifies core operations complete within reasonable time:

| Operation | Target | Actual |
|-----------|--------|--------|
| Vector retrieval | < 500ms | ~1.9ms |
| Fusion retrieval | < 500ms | ~6ms |
| Cosine calculation (100k) | < 200ms | ~75ms |

## FAQ

### `mvn test` reports "Connection refused"

PostgreSQL not started or `.env` not loaded:

```bash
# Confirm PostgreSQL is running
pg_isready -h localhost -p 5432

# Load environment variables
export $(cat .env | grep -v '^#' | xargs)
```

### Embedding model tests too slow

Embedding model calls (SiliconFlow API) require network; mock in CI:

```java
@MockBean
private EmbeddingModel embeddingModel;

@BeforeEach
void setup() {
    when(embeddingModel.embed(any(String.class)))
        .thenReturn(new float[1024]); // Return fixed vector
}
```

### JaCoCo coverage inaccurate

```bash
# Clean and retest
mvn clean test jacoco:report
```
