# Configuration Reference

Budget TTL conservatively settles instead of refunding; late usage adjusts original windows. With cost
caps, unknown model prices return503 before dispatch. V66 backfills legacy EXPIRED rows automatically.
See [budget settlement safety](budget-settlement-safety.md).

Candidate circuits are enabled by default; query enhancement adds a5-second expansion cap,10-second answer reserve,
and8 zero-queue workers. See [configuration and cancellation boundaries §2](candidate-isolation-answer-contract.md#2-independent-optional-stage-deadlines).

> 📖 English | 📖 中文

Complete reference for all Spring AI RAG configuration items. All business configurations are managed uniformly under the `rag.*` prefix.

See the [configuration failure matrix](config-validation.md) for failure timing, messages, and the silent-degradation inventory when configuration is wrong.

## Quick Configuration

### Minimum Startup Configuration

```yaml
# application.yml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/spring_ai_rag_dev
    username: postgres
    password: postgres
  ai:
    openai:
      api-key: ${OPENAI_API_KEY}
      base-url: https://api.deepseek.com
      chat:
        enabled: false

app:
  llm:
    provider: openai

rag:
  embedding:
    api-key: ${RAG_EMBEDDING_API_KEY}
```

## LLM Configuration

### Provider Switching

Switch LLM providers via `app.llm.provider`:

| Provider | `app.llm.provider` | Config Prefix | Notes |
|----------|-------------------|---------------|-------|
| DeepSeek | `openai` | `spring.ai.openai.*` | OpenAI-compatible interface |
| Zhipu GLM | `openai` | `spring.ai.openai.*` | OpenAI-compatible interface |
| Anthropic | `anthropic` | `spring.ai.anthropic.*` | Separate starter |

**Important**: `spring.ai.openai.chat.enabled` and `spring.ai.anthropic.chat.enabled` must be set to `false`; Beans are created manually by `SpringAiConfig`.

### OpenAI / DeepSeek Configuration

```yaml
spring:
  ai:
    openai:
      api-key: ${OPENAI_API_KEY}
      base-url: ${OPENAI_BASE_URL:https://api.deepseek.com}
      chat:
        enabled: false
        options:
          model: ${OPENAI_MODEL:deepseek-chat}
          temperature: ${OPENAI_TEMPERATURE:0.7}
```

| Property | Default | Description |
|----------|---------|-------------|
| `spring.ai.openai.api-key` | (required) | API Key |
| `spring.ai.openai.base-url` | `https://api.deepseek.com` | API endpoint; do not append `/v1` |
| `spring.ai.openai.chat.options.model` | `deepseek-chat` | Legacy/default model name |
| `spring.ai.openai.chat.options.temperature` | `0.7` | Generation temperature |

### Anthropic Configuration

```yaml
spring:
  ai:
    anthropic:
      api-key: ${ANTHROPIC_API_KEY}
      base-url: ${ANTHROPIC_BASE_URL:https://api.anthropic.com}
      chat:
        enabled: false
        options:
          model: ${ANTHROPIC_MODEL:claude-3-5-sonnet-20241022}
          temperature: ${ANTHROPIC_TEMPERATURE:0.7}
          max-tokens: ${ANTHROPIC_MAX_TOKENS:4096}
```

### Runtime Model Selection

`app.models.providers` defines independently instantiated chat models. Each
provider declares an API type, endpoint, credential placeholder, and one or more
model IDs:

```yaml
app:
  models:
    config-file: ${MODELS_CONFIG_FILE:}
    providers:
      openrouter:
        displayName: OpenRouter
        baseUrl: https://openrouter.ai/api
        apiKey: ${OPENROUTER_API_KEY:}
        apiType: openai-completions
        enabled: true
        priority: 1
        models:
          - id: xiaomi/mimo-v2-pro
            name: MiMo V2 Pro
            type: chat
            contextWindow: 600000
            maxTokens: 32000
    chatModel:
      primary: openrouter/xiaomi/mimo-v2-pro
      fallbacks: []
```

Use the returned `providerId/modelId` reference from
`GET /api/v1/rag/models` as the `model` field on both chat endpoints. An
explicit unknown or unavailable model returns HTTP 400; omitting `model` uses
the configured primary/fallback chain. An external JSON file fully replaces
the YAML model registry; see
[multi-model-external-config.md](multi-model-external-config.md).

#### Legacy providers and `legacyCapabilities`

A `ChatModel` **bean** that no entry under `providers` covers still reaches
`GET /api/v1/rag/models`, with `"source": "legacy"` and the bare provider name
as its `ref`. These entries have no declaration of their own, so their
capabilities come from `app.models.legacyCapabilities`, keyed by provider name:

```yaml
app:
  models:
    legacyCapabilities:
      openai:
        streaming: true
        tool-calling: true
```

**Anything you do not declare defaults to `toolCalling: false`**, and that has a
visible consequence: the WebUI disables its `Agent retrieval` chat mode unless
at least one *available* model reports `toolCalling: true`, so a perfectly
working provider can leave AGENT mode greyed out with no explanation on screen.
`e2e/chat-real.spec.ts` fails the same way, with
`No available tool-calling model is exposed by /models`.

Two properties of legacy entries differ from configured ones and are worth
knowing before relying on them: their `available` is reported `true`
unconditionally — `ChatModelRouter` performs **no** check of its own on a bean
it did not construct — and, unlike a configured provider, an unresolved
`${PLACEHOLDER}` credential is not detected for them. Declare capabilities here
when the provider genuinely supports the feature; the declaration is what the
rest of the product reads.

### Durable Model-Invocation Usage Ledger

The usage ledger records one bounded terminal fact for each model invocation
that belongs to a Chat execution. It includes provider-reported token usage
when available, the model and invocation purpose, outcome, duration, and a
configuration-based cost estimate. It never stores prompts, answers, tool
arguments/results, credentials, or exception bodies. Recording is fail-open:
provider results and Chat responses do not fail because the ledger is
temporarily unavailable.

```yaml
rag:
  usage:
    enabled: ${RAG_USAGE_ENABLED:true}
    cost-unit: ${RAG_USAGE_COST_UNIT:CONFIGURED_MODEL_COST}
    retention-days: ${RAG_USAGE_RETENTION_DAYS:400}
    cleanup-enabled: ${RAG_USAGE_CLEANUP_ENABLED:true}
    cleanup-batch-size: ${RAG_USAGE_CLEANUP_BATCH_SIZE:1000}
    cleanup-max-batches: ${RAG_USAGE_CLEANUP_MAX_BATCHES:20}
    cleanup-cron: ${RAG_USAGE_CLEANUP_CRON:0 20 * * * *}
    recorder-threads: ${RAG_USAGE_RECORDER_THREADS:2}
    recorder-queue-capacity: ${RAG_USAGE_RECORDER_QUEUE_CAPACITY:1000}
    record-timeout-ms: ${RAG_USAGE_RECORD_TIMEOUT_MS:2000}
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.usage.enabled` | `true` | Record new invocation facts and enable durable usage aggregation |
| `rag.usage.cost-unit` | `CONFIGURED_MODEL_COST` | Printable identifier for the configured estimate currency/unit |
| `rag.usage.retention-days` | `400` | Retain events for 30–3650 days |
| `rag.usage.cleanup-enabled` | `true` | Enable bounded scheduled deletion of expired events |
| `rag.usage.cleanup-batch-size` | `1000` | Rows per cleanup batch, 100–10000 |
| `rag.usage.cleanup-max-batches` | `20` | Maximum batches per scheduled run, 1–100 |
| `rag.usage.cleanup-cron` | `0 20 * * * *` | Spring cron for retention cleanup |
| `rag.usage.recorder-threads` | `2` | Fixed recorder worker count, 1–16 |
| `rag.usage.recorder-queue-capacity` | `1000` | Bounded recorder queue, 100–10000 |
| `rag.usage.record-timeout-ms` | `2000` | Timeout for synchronous record confirmation, 100–10000 ms |

The ledger is additive and stored in `rag_llm_usage_event` by Flyway V53.
Non-streaming terminal facts wait only for the bounded record timeout;
streaming terminal facts are queued asynchronously. A full queue, timeout, or
database error increments the local lost-event metric and is not retried by
the provider path. Retention uses bounded batches and a short database
statement timeout.

Under multi-tenancy (WP10), every recorded model invocation fact carries the
tenant ID of the request context. A platform administrator can enable
`daily/monthly_token_limit` aggregate hard thresholds per tenant through
`rag_tenant_quota_policy` (`V84`, PLATFORM_GLOBAL, no RLS). When enabled, the
tenant-level DAY/MONTH window ledger (`rag_tenant_quota_window`) applies a
second aggregation hard threshold on top of the existing per-principal budget
using conditional UPDATE/CAS; exceeding either layer rolls back the whole
reservation transaction and returns 429. This is not billing, top-up, or
member-level allocation semantics.
`GET /api/v1/rag/usage` exposes principal-scoped aggregate data for an
inclusive UTC date range. A normal authenticated principal can query only
itself; an ADMIN or environment root may query all principals or one selected
principal. Token totals are `BigDecimal` aggregates because the response is
not limited to a single database integer. Missing provider usage, missing
model pricing, and unavailable cost estimates are represented explicitly
instead of being inferred as zero. See the [REST API reference](rest-api.md)
for the response shape and privacy boundary.

### OpenAI Chat Completions Server Compatibility

The controlled adapter is disabled by default. When enabled, it exposes
`GET /v1/models`, `GET /v1/models/{id}`, and `POST /v1/chat/completions`.
A public model alias identifies a RAG pipeline and backend candidate chain; it
does **not** contain a fixed Collection. Each request supplies Collection scope
through `rag.scope` or repeated `X-RAG-Collection-Key` headers, still bounded by
the API-key ACL.

```yaml
rag:
  openai-compatibility:
    enabled: ${RAG_OPENAI_COMPATIBILITY_ENABLED:false}
    parameter-mode: ${RAG_OPENAI_COMPATIBILITY_PARAMETER_MODE:STRICT}
    ignore-client-tools: ${RAG_OPENAI_COMPATIBILITY_IGNORE_CLIENT_TOOLS:false}
    require-explicit-scope: ${RAG_OPENAI_REQUIRE_EXPLICIT_SCOPE:false}
    models:
      rag-default:
        candidates: []
        mode: KNOWLEDGE
        memory: STATELESS
        allow-request-mode-override: false
        allow-request-memory-override: false
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.openai-compatibility.enabled` | `false` | Register `/v1/models` and `/v1/chat/completions` |
| `rag.openai-compatibility.parameter-mode` | `STRICT` | Parameter compatibility mode; `LENIENT` accepts only an explicit allow-list of harmless fields and reports them in `X-RAG-Ignored-Parameters`; capability fields still fail closed |
| `rag.openai-compatibility.ignore-client-tools` | `false` | Active only under `LENIENT`; controlled-ignores client-supplied `tools`, `tool_choice`, `functions`, `function_call`, and `parallel_tool_calls` and reports them in `X-RAG-Ignored-Parameters` so tool-declaring OpenAI clients can connect directly |
| `rag.openai-compatibility.require-explicit-scope` | `false` | Require every request to supply `rag.scope` or a Collection header |
| `rag.openai-compatibility.models.<alias>.candidates` | `[]` | Internal `provider/modelId` candidate chain; empty uses the global primary/fallback |
| `rag.openai-compatibility.models.<alias>.mode` | `KNOWLEDGE` | Default Chat mode for the alias |
| `rag.openai-compatibility.models.<alias>.memory` | `STATELESS` | Default memory mode for the alias |
| `allow-request-*-override` | `false` | Whether the request may override alias mode/memory |

To expose the RAG service as an OpenAI-compatible LLM provider for external chat or agent
clients with live token-by-token streaming, the minimal combination is:
`RAG_OPENAI_COMPATIBILITY_ENABLED=true`, `RAG_OPENAI_COMPATIBILITY_PARAMETER_MODE=LENIENT`,
`RAG_OPENAI_COMPATIBILITY_IGNORE_CLIENT_TOOLS=true`, and
`RAG_CHAT_KNOWLEDGE_DEFER_STREAMING_FOR_EVIDENCE_SAFETY=false`.

The current controlled preview is text-only and supports `n=1`. Disallowed
OpenAI parameters return an explicit compatible error envelope instead of
being silently ignored. See [REST API](rest-api.md#openai-chat-completions-compatibility-preview)
for protocol and scope examples.

## Embedding Model Configuration

Embedding model configuration is independent of the Chat provider and is always active.
Use the provider-neutral `RAG_EMBEDDING_*` environment variables.
The current example uses SiliconFlow BGE-M3; the environment variable names describe
the embedding role rather than a specific vendor.

```yaml
rag:
  embedding:
    api-key: ${RAG_EMBEDDING_API_KEY}
    base-url: ${RAG_EMBEDDING_BASE_URL:https://api.siliconflow.cn}
    model: ${RAG_EMBEDDING_MODEL:BAAI/bge-m3}
    dimensions: ${RAG_EMBEDDING_DIMENSIONS:1024}
    retry-max-attempts: ${RAG_EMBEDDING_RETRY_MAX_ATTEMPTS:3}
    request-timeout-ms: ${RAG_EMBEDDING_REQUEST_TIMEOUT_MS:30000}
    profile-key: ${RAG_EMBEDDING_PROFILE_KEY:siliconflow-bge-m3-1024-v1}
    provider: ${RAG_EMBEDDING_PROVIDER:siliconflow}
    model-revision: ${RAG_EMBEDDING_MODEL_REVISION:unspecified}
    distance-metric: COSINE
    normalization: PROVIDER_DEFAULT
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.embedding.api-key` | `""` | Embedding provider API key; preferably from `RAG_EMBEDDING_API_KEY` |
| `rag.embedding.base-url` | `https://api.siliconflow.cn` | API endpoint |
| `rag.embedding.model` | `BAAI/bge-m3` | Embedding model name |
| `rag.embedding.dimensions` | `1024` | Vector dimensions (must match model output); only `384` / `768` / `1024` / `1536` are supported |
| `rag.embedding.request-dimensions` | `false` | Explicitly send `dimensions` only for models verified to support it; environment variable `RAG_EMBEDDING_REQUEST_DIMENSIONS` |
| `rag.embedding.retry-max-attempts` | `3` | Maximum provider attempts, range 1–10; also bounded by the dependency deadline, independent from durable-job attempts |
| `rag.embedding.request-timeout-ms` | `30000` | Per-call provider HTTP timeout, range 100–120000; further tightened by the dependency deadline so a slow upstream cannot hold threads |
| `rag.embedding.profile-key` | `siliconflow-bge-m3-1024-v1` | Immutable model-space identity used by writes and retrieval |
| `rag.embedding.provider` | `siliconflow` | Provider identity stored in the Profile |
| `rag.embedding.model-revision` | `unspecified` | Explicit revision identity; changing model semantics requires a new Profile |
| `rag.embedding.distance-metric` | `COSINE` | Distance metric; only `COSINE` is supported in this release |
| `rag.embedding.normalization` | `PROVIDER_DEFAULT` | Normalization semantics stored in the Profile |

Minimum `.env` example:

```dotenv
RAG_EMBEDDING_API_KEY=<embedding-provider-api-key>
RAG_EMBEDDING_BASE_URL=https://api.siliconflow.cn
RAG_EMBEDDING_MODEL=BAAI/bge-m3
RAG_EMBEDDING_DIMENSIONS=1024
```

Do not include `/v1` in `RAG_EMBEDDING_BASE_URL`; Spring AI appends
`/v1/embeddings`. `scripts/dev.sh` checks the key, URL, model, and dimensions before
starting and refuses an incomplete configuration by default. Set
`RAG_EMBEDDING_STARTUP_CHECK=warn` only for an explicit diagnostic startup; it does
not inject a mock embedding model or placeholder credential. The check is local
shape validation, not proof that the remote provider accepts the key. Execute a
real embedding request to verify provider availability.

Each `rag.embedding.profiles.<key>` also accepts optional `request-dimensions`, defaulting to
`false` so existing models receive no additional request field. For models supporting configurable
output dimensions, opt in to send that Profile's `dimensions`; this never truncates vectors locally.
The actual response must still match the fixed column dimension. Create a new Profile when changing
the model space or output dimension rather than mutating an existing identity.

`RAG_EMBEDDING_URL` and all `SILICONFLOW_*` embedding variables are retired names.
They are not compatibility aliases and are never mapped automatically. If a local
`.env` still contains one, rename it to the corresponding `RAG_EMBEDDING_*`
variable before starting the development stack or real E2E scripts; the scripts
fail with a migration hint instead of silently selecting a default.

The active Profile is registered in `rag_embedding_profiles` and is immutable after creation.
Supported dimensions are `384` / `768` / `1024` / `1536`, stored in the fixed-length
`rag_embeddings.embedding_384 / embedding_768 / embedding_1024 / embedding_1536` columns;
any other dimension is rejected during startup registration. New vectors are also written to
the legacy `embedding` column during the compatibility window. Changing models requires a new
Profile and a complete re-embedding; do not change only `dimensions`, cast old vectors, or
mix Profiles in one retrieval query. Legacy vector adoption is explicit and requires the
configured confirmation value.

#### Switching an Embedding Profile: Migration, Rollback, and Known Limitations

This path is covered by gated PostgreSQL integration tests in
`EmbeddingProfilePostgresIntegrationTest`: `profileSwitchFrom1024To768WritesTargetVectorsAndRollsBack`,
`queryEmbeddingDimensionMustMatchTheActiveProfile`, and
`changingDimensionsWithoutAnExplicitProfileKeyIsRejectedAtStartup`. They exercise a 1024→768
target Profile, target-vector completion, the Collection switch, rollback to the old Profile,
and rejection of a dimensions-only change.

Migration is **online and requires no downtime**, provided the target Profile is registered at
startup:

1. **Pre-configure the target Profile**: add the target provider / model / `dimensions` under
   `rag.embedding.profiles.<new-key>` and restart. Startup registration writes
   `rag_embedding_profiles` and creates the Profile-specific HNSW index
   (`idx_rag_emb_p_<profileId>_<dimensions>_hnsw`).
   **Do not reuse the old profile key.** Changing only the dimension under the default key fails
   startup with `RAG_EMBEDDING_PROFILE_KEY must be explicit when overriding embedding identity`; a
   custom key with mismatched identity fails with `Embedding profile identity mismatch`. Both
   cases fail during startup and never write or pollute vector data.
2. **Submit the switch Operation**: `POST /api/v1/rag/collections/by-key/embedding-profile/operations`
   with `Idempotency-Key`, `expectedCollectionVersion`, and `targetProfileKey`. It returns `202`
   and runs asynchronously. The target Profile must be registered and enabled.
3. **Observe progress**: `GET /api/v1/rag/operations/{operationId}`. Phases are
   `SCAN → WAIT_CHILDREN → COMPLETED`; `progress.documentsScanned` is queryable. `SCAN` enqueues a
   target-Profile embedding job for each document; `WAIT_CHILDREN` verifies that the target
   Profile's state, content hash, and chunk count are all complete before the switch.
4. **Failure and retry**: when target data is incomplete the worker returns to `SCAN` and keeps
   dispatching; task-level failures follow the `embedding-jobs` attempt/backoff budget. An
   Operation can be retried with `POST .../retry` for `DEGRADED` or an expired `RETRY_WAIT`.
5. **Retrieval during the switch**: until all target vectors are ready, the Collection's
   `active_embedding_profile_id` **stays on the old Profile**, so old vectors remain queryable.
   Target vectors are written into the adjacent dimension column (for example `embedding_768`);
   this is **dual-write only, never dual-read**. Retrieval reads only the active Profile's column
   and never treats old-Profile vectors as the new Profile's. If the query vector's dimension
   does not match the active Profile, the vector branch fails with `ERROR`
   (error code `IllegalStateException`) instead of silently querying the wrong column.
6. **Complete the switch**: once the target Profile passes the completeness checks, the
   Collection's active Profile and dimension switch atomically; old column data is retained.
7. **Rollback**: submit another Operation on the same Collection with the old Profile as
   `targetProfileKey`. The old Profile's state and vectors were never deleted during the switch,
   so rollback requires no re-embedding, though it still runs the `SCAN → WAIT_CHILDREN`
   completeness checks.

Known limitations:

- The target Profile must be configured in `rag.embedding.profiles` and registered at startup;
  inserting a row into `rag_embedding_profiles` alone does not let the runtime resolve the model
  or create its index.
- Switching is per Collection, not a single global switch; multiple Collections each need their
  own Operation.
- Columns for different dimensions coexist (old vectors are retained for rollback and audit) and
  are never cleaned up automatically; storage cost is an operational decision.
- If old-Profile vectors or state were deleted manually, rollback degrades to a full re-embedding
  instead of being free.
- Cancelling a switch does not roll back target-Profile vectors and never switches the Collection
  to the target Profile.

`rag.embedding.retry-max-attempts` bounds Spring Retry inside one
worker/provider call. It retries only Spring AI transient exceptions and
network-access failures while preserving the default exponential backoff. It
is independent from the durable-task budget in
`rag.embedding-jobs.default-max-attempts` /
`rag.embedding-jobs.max-attempts`; production deployments should bound both
layers so one failed task cannot cause unbounded external calls.

### Persistent Embedding Jobs

The job worker provides durable, retryable embedding/reindexing. It is enabled
by default from V41 because both `SYNC` and `ASYNC` document-content mutations
persist a job in the same transaction; `SYNC` only performs a bounded wait on
that same job. After the transaction commits, a lightweight Spring event wakes
the bounded worker in the same application instance. The event carries neither
content nor reliable state; the database job table remains the sole source of
truth. Operational callers can create, inspect, cancel, and retry jobs through
`/api/v1/rag/embedding-jobs`.

```yaml
rag:
  embedding-jobs:
    enabled: ${RAG_EMBEDDING_JOBS_ENABLED:true}
    sync-wait-seconds: ${RAG_EMBEDDING_JOBS_SYNC_WAIT_SECONDS:30}
    poll-interval-ms: ${RAG_EMBEDDING_JOBS_POLL_INTERVAL_MS:30000}
    claim-batch-size: ${RAG_EMBEDDING_JOBS_CLAIM_BATCH_SIZE:4}
    lease-seconds: ${RAG_EMBEDDING_JOBS_LEASE_SECONDS:120}
    default-max-attempts: ${RAG_EMBEDDING_JOBS_DEFAULT_MAX_ATTEMPTS:3}
    max-attempts: ${RAG_EMBEDDING_JOBS_MAX_ATTEMPTS:5}
    max-documents-per-batch: 1000
    retry-backoff-seconds: ${RAG_EMBEDDING_JOBS_RETRY_BACKOFF_SECONDS:10}
    worker-concurrency: ${RAG_EMBEDDING_JOBS_WORKER_CONCURRENCY:4}
```

`poll-interval-ms` is the low-frequency recovery scan for missed notifications,
process restarts, and worker failures, not the primary trigger for ordinary
jobs. It defaults to `30000ms` and is clamped to at least `10000ms`. Multiple
jobs created in one transaction produce one after-commit event. Concurrent
wake-ups are coalesced inside the worker, while the existing semaphore, claim
batch, and database lease still bound concurrency. Rollbacks publish no event;
a lost local event cannot lose work because the recovery scan rediscovers the
durable job.

Workers use PostgreSQL leases and atomic `UPDATE ... RETURNING` statements with
state and expiry predicates for multi-worker claims. Before committing vectors,
they recheck the active Profile, lease, cancellation flag, request generation,
document kind, chunker version, and content hash. Active work for the same
generation is coalesced. A content mutation allocates a later generation and
cancels old work, so an old worker cannot commit into a newer document. An
expired lease is reclaimed while retry attempts remain. If the
final allowed attempt expires, the job is atomically marked `FAILED` and its
lease fields are cleared, so it cannot remain permanently `RUNNING`.

Ingestion and explicit embed endpoints accept optional `embeddingPolicy`:
`SYNC` / `ASYNC` / `SKIP`. When present it overrides the legacy `embed`
boolean; when omitted, `embed=true` stays `SYNC` and `embed=false` stays
`SKIP`. Explicit embed/re-embed rejects `SKIP`. `ASYNC` requires
`rag.embedding-jobs.enabled=true` or returns `503 EMBEDDING_JOBS_DISABLED`.

### Document Processing Run Ledger

Processing Run/Stage is a queryable five-stage ledger above Embedding Job. It records parsing,
chunking, embedding, indexing, and finalization without replacing the Job lease, generation,
retry, or commit-fencing source of truth. Disabling this switch stops creation and advancement
of the new ledger while the legacy Job and lifecycle paths remain available.

```yaml
rag:
  document-processing:
    enabled: ${RAG_DOCUMENT_PROCESSING_ENABLED:true}
    housekeeping-enabled: ${RAG_DOCUMENT_PROCESSING_HOUSEKEEPING_ENABLED:true}
    housekeeping-interval-ms: ${RAG_DOCUMENT_PROCESSING_HOUSEKEEPING_INTERVAL_MS:60000}
    stuck-threshold-seconds: ${RAG_DOCUMENT_PROCESSING_STUCK_THRESHOLD_SECONDS:300}
    max-housekeeping-runs-per-scan: ${RAG_DOCUMENT_PROCESSING_MAX_HOUSEKEEPING_RUNS_PER_SCAN:100}
    stage-progress-write-interval-ms: ${RAG_DOCUMENT_PROCESSING_STAGE_PROGRESS_WRITE_INTERVAL_MS:1000}
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.document-processing.enabled` | `true` | Creates/advances Processing Runs; when disabled, new ledger APIs return `503 EMBEDDING_JOBS_DISABLED` |
| `rag.document-processing.housekeeping-enabled` | `true` | Enables bounded terminal mirroring and stuck-run reconciliation |
| `rag.document-processing.housekeeping-interval-ms` | `60000` | Fixed-delay housekeeping interval, minimum 10 seconds |
| `rag.document-processing.stuck-threshold-seconds` | `300` | Marks a run stuck only without an active Job and fresh heartbeat; clamped to 60–3600 seconds |
| `rag.document-processing.max-housekeeping-runs-per-scan` | `100` | Active Runs processed per scan, clamped to 1–1000 |
| `rag.document-processing.stage-progress-write-interval-ms` | `1000` | Progress coalescing window; stage boundaries are not delayed, minimum 1 second |

See [REST API](rest-api.md#document-processing-run-ledger) for the new endpoints and lifecycle summary.
V61 stores only short errors, counters, and snapshot hashes; it never stores document content,
chunks, vectors, lease owner/tokens, or provider secrets.

### Document Lifecycle And External Source Synchronization

```yaml
rag:
  document-lifecycle:
    strict-external-cas: ${RAG_DOCUMENT_STRICT_EXTERNAL_CAS:true}
    allow-non-default-namespace: ${RAG_DOCUMENT_ALLOW_NON_DEFAULT_NAMESPACE:true}
    idempotency-ttl-hours: ${RAG_DOCUMENT_IDEMPOTENCY_TTL_HOURS:24}
    sync-runs-enabled: ${RAG_DOCUMENT_SYNC_RUNS_ENABLED:false}
    version-restore-enabled: ${RAG_DOCUMENT_VERSION_RESTORE_ENABLED:false}
    relocation-enabled: ${RAG_DOCUMENT_RELOCATION_ENABLED:false}
    derivation-repair-enabled: ${RAG_DOCUMENT_DERIVATION_REPAIR_ENABLED:false}
    sync-run-max-missing-absolute: ${RAG_DOCUMENT_SYNC_RUN_MAX_MISSING_ABSOLUTE:1000}
    sync-run-max-missing-percent: ${RAG_DOCUMENT_SYNC_RUN_MAX_MISSING_PERCENT:20}
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.document-lifecycle.strict-external-cas` | `true` | A new revision for an existing external identity requires `expectedSourceRevision`; exact replay remains valid |
| `rag.document-lifecycle.allow-non-default-namespace` | `true` | Accept explicit external `sourceNamespace`; when disabled only the compatibility value `default` is accepted |
| `rag.document-lifecycle.idempotency-ttl-hours` | `24` | Retention for local create/upload `Idempotency-Key` records, clamped to 1–168 hours |
| `rag.document-lifecycle.sync-runs-enabled` | `false` | Enables the authoritative external snapshot Sync Run API and its durable item-receipt query; keep disabled until the disposable PostgreSQL/E2E acceptance passes |
| `rag.document-lifecycle.version-restore-enabled` | `false` | Enables local `FULL` historical-version restore; externally managed documents remain source-owned |
| `rag.document-lifecycle.relocation-enabled` | `false` | Enables atomic cross-Collection relocation for externally managed documents; run the relocation gate before enabling |
| `rag.document-lifecycle.derivation-repair-enabled` | `false` | Enables side-effecting derivation repair preview/apply; read-only derivation readiness remains available |
| `rag.document-lifecycle.sync-run-max-missing-absolute` | `1000` | Absolute missing-document safety threshold for `TOMBSTONE` runs; completion is rejected above it without explicit confirmation; clamped to 1–100000 |
| `rag.document-lifecycle.sync-run-max-missing-percent` | `20` | Relative missing-document safety threshold (percent) for `TOMBSTONE` runs; clamped to 1–100 |

Local documents use public `documentRevision` CAS for PATCH, disable, restore,
and permanent delete. External text and JSON records use
`collectionKey + sourceNamespace + externalId` plus an opaque
`sourceRevision`. Content mutations commit their durable derivation job in the
same transaction. Metadata, JSONB payload, and Collection-only mutations do
not request an embedding.

For enabled documents, every non-`SKIP` content mutation prepares local
keyword chunks in V43's `rag_document_chunks` table and records their
independent freshness in `rag_document_local_index_state`. This path does not
depend on an embedding provider or Profile. `SKIP` removes the current local
chunks and marks local indexing `NOT_REQUESTED`. Full-text retrieval can
therefore remain available as `KEYWORD_ONLY` while the remote embedding branch
is queued, processing, or failed. There is no separate configuration flag for
this behavior.

For ordinary external-text synchronization, `collectionKey` is required and
must identify a real active Collection. JSON-record upsert retains deprecated
numeric input but resolves it to the same canonical key-based address.
`sourceNamespace` may be omitted or blank and is
normalized to `default`; `allow-non-default-namespace` controls whether other
explicit namespaces are accepted. Current identifier limits are 128 characters
for `collectionKey` and `sourceNamespace`, and 255 for `externalId`. These
limits are part of the external client contract and must not be reduced by a
future migration. `default` is a compatibility namespace, not a default
Collection; a `NULL` Collection is only the local/unassigned state.

### Permanent Collection Purge And Retirement

The high-risk purge capability is disabled by default. Run the focused
PostgreSQL, WebUI, and real lifecycle acceptance before enabling it:

```yaml
rag:
  collection-purge:
    enabled: ${RAG_COLLECTION_PURGE_ENABLED:false}
    allow-auth-disabled: ${RAG_COLLECTION_PURGE_ALLOW_AUTH_DISABLED:false}
    confirmation-window: 15m
    operation-window: 1h
    result-retention: 24h
    apply-lease: 2m
    max-active-previews-per-owner: 20
    cleanup-batch-size: 500
    cleanup-interval: 1h
    max-documents: 10000
    max-embeddings: 100000
    max-versions: 100000
    max-derived-rows: 250000
    max-affected-chat-sessions: 1000
    max-chat-rows: 50000
    async-preview-deadline: ${RAG_COLLECTION_PURGE_ASYNC_PREVIEW_DEADLINE:60s}
    async-preview-statement-timeout: ${RAG_COLLECTION_PURGE_ASYNC_PREVIEW_STATEMENT_TIMEOUT:10s}
    async-preview-admission-lease: ${RAG_COLLECTION_PURGE_ASYNC_PREVIEW_ADMISSION_LEASE:180s}
    async-preview-max-documents: ${RAG_COLLECTION_PURGE_ASYNC_PREVIEW_MAX_DOCUMENTS:1000000}
    async-preview-max-derived-rows: ${RAG_COLLECTION_PURGE_ASYNC_PREVIEW_MAX_DERIVED_ROWS:10000000}
    async-operation-lease: ${RAG_COLLECTION_PURGE_ASYNC_OPERATION_LEASE:120s}
    async-operation-heartbeat: ${RAG_COLLECTION_PURGE_ASYNC_OPERATION_HEARTBEAT:20s}
    async-batch-deadline: ${RAG_COLLECTION_PURGE_ASYNC_BATCH_DEADLINE:60s}
    async-batch-statement-timeout: ${RAG_COLLECTION_PURGE_ASYNC_BATCH_STATEMENT_TIMEOUT:30s}
    async-batch-max-documents: ${RAG_COLLECTION_PURGE_ASYNC_BATCH_MAX_DOCUMENTS:500}
    async-batch-max-rows: ${RAG_COLLECTION_PURGE_ASYNC_BATCH_MAX_ROWS:5000}
    async-worker-concurrency: ${RAG_COLLECTION_PURGE_ASYNC_WORKER_CONCURRENCY:2}
    async-max-coordinator-attempts: ${RAG_COLLECTION_PURGE_ASYNC_MAX_COORDINATOR_ATTEMPTS:5}
    async-manifest-batch-size: ${RAG_COLLECTION_PURGE_ASYNC_MANIFEST_BATCH_SIZE:5000}
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.collection-purge.enabled` | `false` | Publishes the caller-aware capability and preview/apply endpoints; disabled endpoints return `503` |
| `rag.collection-purge.allow-auth-disabled` | `false` | Explicit local-development exception when authentication is off; the direct Servlet peer must still be loopback and forwarded-address headers are ignored |
| `confirmation-window` | `15m` | Validity of the one-time plaintext token and preview, range 1m–1h |
| `operation-window` | `1h` | Total apply window; at least the confirmation window and at most 24h |
| `result-retention` | `24h` | Exact successful-result replay retention; at least the operation window and at most 7d |
| `apply-lease` | `2m` | APPLYING owner lease, range 15s–15m |
| `max-active-previews-per-owner` | `20` | Unterminated previews per owner, range 1–100 |
| `cleanup-batch-size` | `500` | Bounded expired preview/result cleanup batch, range 10–5000 |
| `cleanup-interval` | `1h` | Preview/result recovery and cleanup interval, range 1m–24h |
| `max-documents` | `10000` | Documents per synchronous purge, range 1–100000 |
| `max-embeddings` | `100000` | Vector rows per purge, range 1–1000000 |
| `max-versions` | `100000` | Document-version rows per purge, range 1–1000000 |
| `max-derived-rows` | `250000` | Other derived/control rows, range 1–2000000 |
| `max-affected-chat-sessions` | `1000` | Affected owner/session pairs, range 1–10000 |
| `max-chat-rows` | `50000` | Total history/memory/summary/turn-replay rows, range 1–500000 |
| `async-preview-deadline` | `60s` | Async preview scan deadline, range 1s–120s |
| `async-preview-statement-timeout` | `10s` | Per-query scan timeout, range 1s–30s |
| `async-preview-admission-lease` | `180s` | Preview admission lease, range 150s–240s; must exceed deadline + SQL timeout + 30s |
| `async-preview-max-documents` | `1000000` | Async preview document scan limit, maximum 1000000 |
| `async-preview-max-derived-rows` | `10000000` | Async preview derived/reference scan limit, maximum 10000000 |
| `async-operation-lease` | `120s` | Purge worker operation lease, range 30s–180s; must exceed batch deadline + 15s |
| `async-operation-heartbeat` | `20s` | Worker heartbeat interval, range 1s–60s and no more than one third of the lease |
| `async-batch-deadline` | `60s` | Hard wall-clock deadline per delete transaction, range 1s–120s |
| `async-batch-statement-timeout` | `30s` | Per-statement delete timeout, range 1s–60s and no greater than the batch deadline |
| `async-batch-max-documents` | `500` | Maximum documents processed per transaction, hard cap 500 |
| `async-batch-max-rows` | `5000` | Maximum explicit dependency rows deleted per transaction, hard cap 10000 |
| `async-worker-concurrency` | `2` | Concurrent async Purge workers, range 1–8 |
| `async-max-coordinator-attempts` | `5` | Recoverable coordinator retry limit, range 1–10 |
| `async-manifest-batch-size` | `5000` | PostgreSQL purge-target manifest page size, range 1–5000; targets are not fully loaded into JVM memory |

Startup validation fails fast for invalid combinations. When enabled, the
application also requires the durable Chat coordinator, transaction manager,
and reference-index dependencies; configuration cannot bypass integrity
checks. A preview above any limit returns a conflict instead of truncating or
partially applying a plan. See
[REST API](rest-api.md#guarded-collection-purge-and-retirement) for the
contract, authorization, and retention boundary. Run
`./scripts/verify-collection-purge.sh` as the focused gate.

## Retrieval Configuration

```yaml
rag:
  retrieval:
    vector-weight: 0.5
    fulltext-weight: 0.5
    default-limit: 10
    min-score: 0.3
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.retrieval.vector-weight` | `0.5` | Vector retrieval fusion weight |
| `rag.retrieval.fulltext-weight` | `0.5` | Full-text retrieval fusion weight |
| `rag.retrieval.fulltext-enabled` | `true` | Enable full-text retrieval (auto-degrades to pure vector if unavailable) |
| `rag.retrieval.fulltext-strategy` | `auto` | Full-text strategy (see table below) |
| `rag.retrieval.default-limit` | `10` | Default number of results to return |
| `rag.retrieval.min-score` | `0.3` | Minimum similarity for fuzzy full-text providers such as `pg_trgm`; `pg_jieba` and English FTS use `@@` for lexical matching and `ts_rank` for ordering |

### Per-Collection Coverage Retrieval

There is no server-side feature switch. Clients explicitly opt in through
`collectionCoverageMode=EACH_COLLECTION` on Search/Chat or
`rag.scope.coverage_mode` on the OpenAI-compatible API. Omission remains
`GLOBAL` to preserve existing client ranking semantics. The feature requires
explicit `SELECTED_COLLECTIONS`, allows at most 20 Collections, and requires
`limit/maxResults` between the selected count and 100. Native Search/Chat do not
raise an explicitly undersized caller limit. OpenAI has no `maxResults` field,
so it uses the server default and raises it to the selected count when needed.

The fixed execution budgets cap each branch at 200 rows and each request at
8,000 pre-fusion rows. Embedding uses an isolated 4-thread/32-queue executor;
EACH retrieval branches share a process-wide 80-task permit budget and the
configured retrieval deadline. Capacity rejection, timeout, and errors are
reported in the coverage summary. No database schema or migration is required.

> 💡 `vector-weight + fulltext-weight` is recommended to sum to `1.0`.
> The service validates each weight independently as a finite value in
> `0.0..1.0`; it does not normalize their sum. The recommendation keeps the
> scaled weighted-RRF score in an easy-to-read range.

**Full-text search strategy (`fulltext-strategy`):**

| Strategy | Description | Dependency |
|----------|-------------|------------|
| `auto` | Auto-detect: pg_jieba → pg_trgm → pure vector | — |
| `pg_jieba` | PostgreSQL Chinese tokenizer (recommended for Chinese) | `pg_jieba` extension |
| `pg_trgm` | Trigram fuzzy matching | `pg_trgm` extension |
| `none` | Disable full-text, pure vector only | — |

See [PostgreSQL Extensions Documentation](postgresql-extensions.md).

### Retrieval Diagnostics

```yaml
rag:
  retrieval-diagnostics:
    enabled: ${RAG_RETRIEVAL_DIAGNOSTICS_ENABLED:true}
    persist: ${RAG_RETRIEVAL_DIAGNOSTICS_PERSIST:true}
    retention-days: ${RAG_RETRIEVAL_DIAGNOSTICS_RETENTION_DAYS:7}
    store-query-text: ${RAG_RETRIEVAL_DIAGNOSTICS_STORE_QUERY_TEXT:false}
    max-detail-bytes: ${RAG_RETRIEVAL_DIAGNOSTICS_MAX_DETAIL_BYTES:32768}
```

The default stores outcome / empty-reason / filter summaries, not raw query
text. Persist failures are fail-open and do not break Search or Chat.

### Evaluation Suites And Citations

```yaml
rag:
  evaluation:
    managed-suites-enabled: ${RAG_EVALUATION_MANAGED_SUITES_ENABLED:true}
    citation-validation-enabled: ${RAG_EVALUATION_CITATION_VALIDATION_ENABLED:true}
    max-concurrent-runs: ${RAG_EVALUATION_MAX_CONCURRENT_RUNS:1}
    run-concurrency: ${RAG_EVALUATION_RUN_CONCURRENCY:4}
    max-cases-per-version: ${RAG_EVALUATION_MAX_CASES_PER_VERSION:200}
    max-variants-per-run: ${RAG_EVALUATION_MAX_VARIANTS_PER_RUN:4}
    semantic-batch-limit: ${RAG_EVALUATION_SEMANTIC_BATCH_LIMIT:50}
```

Citation validation only parses the agreed `[S1]` tokens. It is not a coverage
score. Managed suites and the new `KNOWLEDGE_QA` evaluation are available by
default; only an explicitly started Evaluation Run invokes real Chat, so normal
Chat does not pay an evaluation cost. Omitting `task` from an old case preserves
its `RETRIEVAL` behavior for API and suite-definition compatibility; this is a
compatibility boundary, not the default implementation of the new capability.
`KNOWLEDGE_QA` cases may declare `requiredFacts`, `forbiddenFacts`,
`evidenceExpectation` (`SUFFICIENT` or `INSUFFICIENT`), and an optional `judge`.
Deterministic assertions are the hard gate; the judge is supporting metrics only.
`max-concurrent-runs` bounds concurrently executing runs, while
`run-concurrency` bounds parallel retrieval cases inside one run and is capped
at 8.

### PDF Import Resource Budgets

```yaml
rag:
  pdf:
    max-upload-bytes: ${RAG_PDF_MAX_UPLOAD_BYTES:20971520}
    max-pages: ${RAG_PDF_MAX_PAGES:500}
    max-output-files: ${RAG_PDF_MAX_OUTPUT_FILES:256}
    max-output-bytes: ${RAG_PDF_MAX_OUTPUT_BYTES:209715200}
    conversion-timeout: ${RAG_PDF_CONVERSION_TIMEOUT:5m}
    max-in-memory-bytes: ${RAG_PDF_MAX_IN_MEMORY_BYTES:33554432}
```

These budgets are enabled by default. Uploads stream to a temporary file, and
conversion, artifact count/size, and in-memory reads are bounded. Marker
timeouts forcibly terminate the child process and bound captured logs. Any
limit or conversion failure cleans the temporary directory and rolls back the
import, leaving no partial `fs_files` rows. No schema changed, so operations
needs no manual migration.

## Query Rewrite Configuration

```yaml
rag:
  query-rewrite:
    enabled: true
    padding-count: 2
    synonym-dictionary:
      AI: [人工智能, Artificial Intelligence]
      机器学习: [ML, Machine Learning]
    domain-qualifiers: [皮肤科, 美容]
    llm-enabled: false
    llm-max-rewrites: 3
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.query-rewrite.enabled` | `true` | Enable query focusing and rewriting |
| `rag.query-rewrite.padding-count` | `2` | Number of expanded queries |
| `rag.query-rewrite.synonym-dictionary` | `{}` | Synonym dictionary |
| `rag.query-rewrite.domain-qualifiers` | `[]` | Domain qualifier terms |
| `rag.query-rewrite.llm-enabled` | `false` | Enable LLM-assisted rewriting |
| `rag.query-rewrite.llm-max-rewrites` | `3` | Max LLM rewrites per query |

These properties configure the legacy/component-level `QueryRewriteAdvisor`.
They do not control the production mode-aware Chat path. Production
`KNOWLEDGE` query transformation is configured under
`rag.chat.knowledge.query-transformer`; `AGENT` relies on the model to form
tool queries through Spring AI Tool Calling.

## Reranking Configuration

```yaml
rag:
  rerank:
    enabled: false
    provider: heuristic
    diversity-weight: 0.2
    top-n: 5
    candidate-limit: ${RAG_RERANK_CANDIDATE_LIMIT:20}
    preferred-max-chunks-per-document: ${RAG_RERANK_PREFERRED_MAX_CHUNKS_PER_DOCUMENT:2}
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.rerank.enabled` | `false` | Enable reranking |
| `rag.rerank.provider` | `heuristic` | Rerank provider; `none`, `noop`, and `off` disable candidate-pool expansion |
| `rag.rerank.diversity-weight` | `0.2` | Result diversity weight (prevents similar results stacking) |
| `rag.rerank.top-n` | `5` | Final result fallback when callers omit a positive `maxResults` |
| `rag.rerank.candidate-limit` | `20` | Internal pre-rerank candidate-pool limit when effective reranking is enabled; bounded to `1..100` |
| `rag.rerank.preferred-max-chunks-per-document` | `2` | First-pass preferred chunk cap per exact nonblank document ID; bounded to `0..100`, where `0` disables document diversification |

When the request sets `useRerank=true`, global reranking is enabled, and the provider is
not a no-op, retrieval uses `max(requestedMaxResults, candidate-limit)` for the
pre-rerank candidate pool. `maxResults` remains the final caller-visible bound for
Search, Chat, the Agent tool, JSON records, and Evaluation. Hybrid retrieval continues
to query each vector and full-text channel at `2x` the candidate-pool limit before
weighted RRF fusion. Disabling reranking, selecting a no-op provider, or using the
legacy GET Search path (which explicitly sets `useRerank=false`) keeps the original
retrieval limit.

`candidate-limit` is server-side configuration only. The recommended environment
variable is `RAG_RERANK_CANDIDATE_LIMIT`. Increasing it can improve rerank recall,
but increases database candidates, HTTP rerank request size, and latency. Compare
MRR/nDCG and latency with the retrieval goldenset before raising it.

When the candidate pool is larger than the final result limit, an effective
reranker ranks the bounded pool before final selection. The selector first prefers
at most `preferred-max-chunks-per-document` results for each exact, nonblank
`documentId`, then backfills skipped provider-ranked chunks when distinct documents
cannot fill the requested count. The setting is therefore a soft first-pass cap:
it improves evidence coverage without reducing provider output. Null or blank
document IDs are treated as independent results. Set
`RAG_RERANK_PREFERRED_MAX_CHUNKS_PER_DOCUMENT=0` to restore the previous provider
top-N selection.

## Document Chunking Configuration

`bounded-v3` is enabled by default, without operator opt-in or manual reindexing.
V62 registers existing documents' actual serving identities. Background upgrades
atomically switch keyword indexes and active-Profile vectors after successful
rebuilding; old results remain searchable beforehand. Provider calls run outside
Flyway transactions and do not block readiness. Each instance handles at most
two documents every 30 seconds with one concurrent upgrade and three attempts per cycle
per document/Profile. Only existing COMPLETED vectors incur re-embedding costs;
keyword-only and SKIP/NOT_REQUESTED documents do not trigger new model calls,
and the latter do not gain indexes. Permanent budget/atomic-line failures retain
old data and actual identities; safe codes are in `rag_chunking_upgrade_tasks`.
Content or target changes re-evaluate permanent failures. V63 enables unattended
recovery by default: transient provider failures and commit conflicts receive up
to three short-term attempts 60 seconds apart, then enter durable `COOLDOWN`.
The initial delay is one hour, doubling with recovery cycles up to 24 hours.
Expired cooldown starts a new cycle; restarts preserve recovery state. Provider
rejections and unknown failures use the maximum cooldown directly, allowing
recovery after configuration/service repair without changing content or resetting
tasks. Deterministic chunk/vector-shape failures stay `FAILED/PERMANENT` and
preserve old indexes without repeated model calls. Migration re-arms historical
generic failures/retries and exhausted leases, not deterministic failures.

Retry document batches share a PostgreSQL quota of 12 per UTC hour per active
Profile across instances. Exhausted quota defers work to the next hour; quota DB
failure prevents model calls. Initial upgrades keep existing throughput and
keyword-only work consumes no model quota. This is a **retry batch-entry limit,
not a token, currency, or provider HTTP-call hard limit**: batch/fallback and
model-internal retries may make multiple calls. No new environment variables are
required. See [upgrade recovery diagnostics](troubleshooting.md#chunking-upgrade-recovery).

`legacy-v2` is an explicit emergency
override; rollback rebuilding is also automatic, never a version relabeling.
Normal deployment requires no environment changes; disabling upgrades is an
explicit emergency measure only.
Flyway upgrades the schema before application startup; mixed old/new binaries
sharing the same database are not a supported rolling-deployment guarantee.

```yaml
rag:
  chunk:
    profile: bounded-v3
    auto-upgrade-enabled: true
    upgrade-recovery:
      cooldown: PT1H
      max-cooldown: PT24H
      retry-documents-per-hour: 12
    max-input-chars: 1000000
    max-chunks: 20000
    preview-max-chars: 100000
    default-chunk-size: 1000
    default-chunk-overlap: 100
    min-chunk-size: 100
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.chunk.profile` | `bounded-v3` | `legacy-v2` / `bounded-v3`; environment `RAG_CHUNK_PROFILE` |
| `rag.chunk.auto-upgrade-enabled` | `true` | Automatic upgrades; emergency override `RAG_CHUNK_AUTO_UPGRADE_ENABLED` |
| `rag.chunk.upgrade-recovery.cooldown` | `PT1H` | Initial exhausted-transient cooldown, 1 minute–24 hours; `RAG_CHUNK_UPGRADE_COOLDOWN` |
| `rag.chunk.upgrade-recovery.max-cooldown` | `PT24H` | At least initial cooldown, at most 7 days; `RAG_CHUNK_UPGRADE_MAX_COOLDOWN` |
| `rag.chunk.upgrade-recovery.retry-documents-per-hour` | `12` | Cross-instance UTC-hour retry-batch quota per Profile, 1–1000; `RAG_CHUNK_UPGRADE_RETRY_DOCUMENTS_PER_HOUR` |
| `rag.chunk.max-input-chars` | `1000000` | v3 text input limit; `RAG_CHUNK_MAX_INPUT_CHARS` |
| `rag.chunk.max-chunks` | `20000` | v3 output chunk limit; `RAG_CHUNK_MAX_CHUNKS` |
| `rag.chunk.preview-max-chars` | `100000` | Read-only preview input limit for all profiles; `RAG_CHUNK_PREVIEW_MAX_CHARS` |
| `rag.chunk.default-chunk-size` | `1000` | Default chunk size (characters) |
| `rag.chunk.default-chunk-overlap` | `100` | Chunk overlap size (characters) |
| `rag.chunk.min-chunk-size` | `100` | Best-effort target, not an admission gate that discards short documents |

v3 requires size>=32, 0<=overlap<size, 0<=min<=size, and positive input/chunk
limits. Size means Java UTF-16 characters, not tokens; title prefixes and repeated
table headers count toward the final payload budget. Plain-text overlap is a
maximum, capped at half the remaining body capacity to guarantee forward
progress and bounded duplication. Protected blocks split on whole lines
without extra body overlap. Source ranges are
`[startPos,endPos)` and never split surrogate pairs. Sibling headings replace the
current level; fences, standalone `$$` formula blocks, and valid pipe tables are
protected. Oversized protected blocks split on original lines, and table
continuations repeat headers. Unsplittable oversized lines fail explicitly
rather than truncate or bypass the budget.
Code/formula continuations preserve original lines and indentation without
automatically adding balanced fences or formula delimiters. Diagnostics report
line splitting; consumers must not assume each continuation is independently
well-formed Markdown.

v3 identity is `bounded-v3:size:min:overlap:maxInputChars:maxChunks`. JSON_RECORD
retains `json-record-v1:single` without ordinary text splitting. See the
[chunk preview API](rest-api.md#get-apiv1ragdocumentsidchunkspreview).

## JSON Structured-Record Configuration

```yaml
rag:
  structured-records:
    max-jsonb-payload-bytes: ${RAG_STRUCTURED_RECORDS_MAX_JSONB_PAYLOAD_BYTES:1048576}
    max-retrieval-text-chars: ${RAG_STRUCTURED_RECORDS_MAX_RETRIEVAL_TEXT_CHARS:10000}
    max-batch-size: ${RAG_STRUCTURED_RECORDS_MAX_BATCH_SIZE:20}
    max-batch-payload-bytes: ${RAG_STRUCTURED_RECORDS_MAX_BATCH_PAYLOAD_BYTES:10485760}
    max-search-results: ${RAG_STRUCTURED_RECORDS_MAX_SEARCH_RESULTS:20}
    max-payload-filter-bytes: ${RAG_STRUCTURED_RECORDS_MAX_PAYLOAD_FILTER_BYTES:16384}
    max-payload-filter-depth: ${RAG_STRUCTURED_RECORDS_MAX_PAYLOAD_FILTER_DEPTH:8}
    agent-tool-enabled: ${RAG_JSON_AGENT_TOOL_ENABLED:false}
    agent-tool-max-results: 5
    agent-tool-max-payload-bytes: 32768
```

These limits protect JSONB request, batch, and response sizes. They do not
alter the embedding input: only caller-supplied `retrievalText` is chunked and
embedded. `jsonbPayload` is stored as JSONB and is not hashed; the API
intentionally has no payload hash setting. `payloadContains` uses PostgreSQL
`jsonb @>` exact subtree containment and defaults to a 16 KiB serialized limit
and maximum depth 8. The optional Spring AI `searchJsonRecords` tool is disabled
by default. When enabled, the server injects Collection/ACL scope; the model may
only supply the query, payload subtree, and result limit.

## Integration Operation Observability

```yaml
rag:
  integration-observability:
    enabled: ${RAG_INTEGRATION_OBSERVABILITY_ENABLED:true}
    retention: ${RAG_INTEGRATION_OBSERVABILITY_RETENTION:90d}
    max-query-range: ${RAG_INTEGRATION_OBSERVABILITY_MAX_QUERY_RANGE:31d}
    max-collection-breakdown-items: ${RAG_INTEGRATION_OBSERVABILITY_MAX_COLLECTION_BREAKDOWN_ITEMS:100}
    queue-capacity: ${RAG_INTEGRATION_OBSERVABILITY_QUEUE_CAPACITY:10000}
    flush-batch-size: ${RAG_INTEGRATION_OBSERVABILITY_FLUSH_BATCH_SIZE:500}
    flush-interval: ${RAG_INTEGRATION_OBSERVABILITY_FLUSH_INTERVAL:1s}
    shutdown-drain-timeout: ${RAG_INTEGRATION_OBSERVABILITY_SHUTDOWN_DRAIN_TIMEOUT:5s}
    cleanup-batch-size: ${RAG_INTEGRATION_OBSERVABILITY_CLEANUP_BATCH_SIZE:5000}
    cleanup-interval: ${RAG_INTEGRATION_OBSERVABILITY_CLEANUP_INTERVAL:1h}
```

| Property | Default | Validation / meaning |
|---|---:|---|
| `enabled` | `true` | Enables recording and the query API; disabled queries return `503` |
| `retention` | `90d` | Whole days, 7–730 days |
| `max-query-range` | `31d` | Whole days, 1–90 days, and no greater than retention |
| `max-collection-breakdown-items` | `100` | 1–1000 Collection contribution rows |
| `queue-capacity` | `10000` | 100–100000 request observations |
| `flush-batch-size` | `500` | 10–5000 and no greater than queue capacity |
| `flush-interval` | `1s` | 100 ms–60 s |
| `shutdown-drain-timeout` | `5s` | 0–30 s |
| `cleanup-batch-size` | `5000` | 100–50000 expired rows per bounded delete |
| `cleanup-interval` | `1h` | 1 minute–24 hours |

The recorder classifies a finite set of stable integration routes, captures
final HTTP status and wall duration, and asynchronously upserts UTC hourly
rollups. Queue/repository failure is fail-open for the business request and is
visible through fixed-reason counters. `GET /api/v1/rag/integration-observability`
returns best-effort aggregate data; it is not billing, quota, audit, or a
mutation receipt.

Micrometer uses only fixed low-cardinality tags:
`operation`, `status_class`, `principal_type`, `result`, and `reason`.
Principal IDs, Collection keys, external IDs, request paths, and payloads are
not tags. V54 stores stable principal/Collection references only in PostgreSQL
aggregate rows.

## Chat Execution Configuration

```yaml
rag:
  chat:
    default-mode: KNOWLEDGE
    context-assembly:
      enabled: true
      neighbor-radius: 1
      max-seeds: 20
      max-window-characters: 4000
    knowledge:
      query-transformer: none
      query-transform-timeout-seconds: 30
      query-expander-variants: 2
      query-expander-include-original: true
      max-retrieval-queries: 3
      allow-empty-context: false
      evidence-safety-enabled: true
      defer-streaming-for-evidence-safety: ${RAG_CHAT_KNOWLEDGE_DEFER_STREAMING_FOR_EVIDENCE_SAFETY:true}
      safe-answer-text: "根据当前授权范围内可检索到的资料，无法确认该问题的答案。请补充更具体的信息，或提供相关资料后再试。"
      max-buffered-answer-chars: 64000
    agent:
      enabled: true
      max-tool-rounds: 3
      max-retrieval-calls: 3
      max-results-per-call: 10
      max-unique-sources: 20
      max-tool-result-characters: 24000
    history:
      lease-ttl-seconds: 30
      lease-renew-interval-seconds: 10
    idempotency:
      enabled: true
      retention-hours: 24
      response-snapshot-max-bytes: 524288
      execution-snapshot-max-bytes: 65536
      max-attempts: 3
      lease-grace-ms: 10000
      cleanup-batch-size: 500
      cleanup-interval-ms: 600000
      cleanup-initial-delay-ms: 60000
    static-knowledge:
      enabled: false
      locations: []
      file-extensions: [md, markdown, txt]
      max-files-per-root: 200
      max-file-bytes: 262144
      max-total-bytes: 10485760
      chunk-max-characters: 4000
      chunk-overlap-characters: 200
      retrieval-max-results: 5
      retrieval-max-result-characters: 24000
      fail-fast: true
      visibility: GLOBAL
    skills:
      enabled: false
      locations: []
      max-skills: 50
      max-skill-body-bytes: 131072
      max-reference-bytes: 262144
      max-catalog-characters: 24000
      max-loads-per-request: 4
      max-reference-reads-per-request: 8
      fail-fast: true
    http-tools:
      enabled: false
      max-total-response-bytes: 262144
      endpoints: []
```

| Property | Default | Description |
|---|---|---|
| `rag.chat.default-mode` | `KNOWLEDGE` | Mode used when `ChatRequest.mode` is omitted |
| `rag.chat.context-assembly.enabled` | `true` | Whether `KNOWLEDGE` post-retrieval evidence assembly is enabled; emergency override `RAG_CHAT_CONTEXT_ASSEMBLY_ENABLED` |
| `rag.chat.context-assembly.neighbor-radius` | `1` | Previous/next chunk radius for registered hits, `0..2`; override `RAG_CHAT_CONTEXT_ASSEMBLY_NEIGHBOR_RADIUS` |
| `rag.chat.context-assembly.max-seeds` | `20` | Maximum registered hit seeds assembled per attempt, `1..40`; override `RAG_CHAT_CONTEXT_ASSEMBLY_MAX_SEEDS` |
| `rag.chat.context-assembly.max-window-characters` | `4000` | Maximum characters in one assembled window, `256..16000`; override `RAG_CHAT_CONTEXT_ASSEMBLY_MAX_WINDOW_CHARACTERS` |
| `rag.chat.knowledge.query-transformer` | `none` | `none` or `spring-ai`; `postgresql`, `local`, and `prod` profiles use `spring-ai` |
| `rag.chat.knowledge.query-transform-timeout-seconds` | `30` | Timeout for the Spring AI history compression call; override with `RAG_CHAT_QUERY_TRANSFORM_TIMEOUT_SECONDS` |
| `rag.chat.knowledge.query-expander-variants` | `2` | Number of LLM-generated search variants when the `spring-ai` strategy is enabled; override with `RAG_CHAT_QUERY_EXPANDER_VARIANTS` |
| `rag.chat.knowledge.query-expander-include-original` | `true` | Keep the original request as an additional retrieval query; override with `RAG_CHAT_QUERY_EXPANDER_INCLUDE_ORIGINAL` |
| `rag.chat.knowledge.max-retrieval-queries` | `3` | Maximum planned retrieval queries per `KNOWLEDGE` attempt, bounded to `1..5`; override with `RAG_CHAT_KNOWLEDGE_MAX_RETRIEVAL_QUERIES` |
| `rag.chat.knowledge.allow-empty-context` | `false` | When false, an empty retrieval result produces an explicit no-evidence instruction |
| `rag.chat.knowledge.evidence-safety-enabled` | `true` | Enables the deterministic evidence safety gate for `KNOWLEDGE`; emergency override `RAG_CHAT_KNOWLEDGE_EVIDENCE_SAFETY_ENABLED` |
| `rag.chat.knowledge.defer-streaming-for-evidence-safety` | `true` | When `true`, `KNOWLEDGE` streaming buffers the full answer until the evidence safety gate finishes; set to `false` to pass upstream tokens through live (without duplicating the full answer at completion) while still emitting `evidenceAssessment`, `sources`, and `usage`; override `RAG_CHAT_KNOWLEDGE_DEFER_STREAMING_FOR_EVIDENCE_SAFETY` |
| `rag.chat.knowledge.safe-answer-text` | Fixed Chinese safe answer | Controlled answer returned when evidence is insufficient or evaluation is unavailable; non-blank; override `RAG_CHAT_KNOWLEDGE_SAFE_ANSWER_TEXT` |
| `rag.chat.knowledge.max-buffered-answer-chars` | `64000` | Maximum answer characters buffered before `KNOWLEDGE` stream evidence assessment, `1024..262144`; override `RAG_CHAT_KNOWLEDGE_MAX_BUFFERED_ANSWER_CHARS` |
| `rag.chat.agent.enabled` | `true` | Enable `AGENT` mode |
| `rag.chat.agent.max-tool-rounds` | `3` | Maximum Spring AI tool-call rounds per attempt |
| `rag.chat.agent.max-retrieval-calls` | `3` | Maximum uncached knowledge retrieval calls per attempt |
| `rag.chat.agent.max-results-per-call` | `10` | Server cap for one tool retrieval |
| `rag.chat.agent.max-unique-sources` | `20` | Maximum unique source chunks retained across tool calls |
| `rag.chat.agent.max-tool-result-characters` | `24000` | Maximum serialized tool-result characters; results/snippets are safely truncated as valid JSON |
| `rag.chat.history.lease-ttl-seconds` | `30` | Database lease TTL for one principal/session request |
| `rag.chat.history.lease-renew-interval-seconds` | `10` | Lease renewal interval |
| `rag.chat.idempotency.enabled` | `true` | Durable keyed Chat operation and replay switch; keyed requests return `IDEMPOTENCY_DISABLED` when off |
| `rag.chat.idempotency.retention-hours` | `24` | Retention for terminal operations and stale orphan cleanup; range 1–168 |
| `rag.chat.idempotency.response-snapshot-max-bytes` | `524288` | UTF-8 response snapshot limit; range 65536–2097152 |
| `rag.chat.idempotency.execution-snapshot-max-bytes` | `65536` | UTF-8 immutable execution snapshot limit; range 16384–262144 |
| `rag.chat.idempotency.max-attempts` | `3` | Maximum total durable execution attempts, including stale reclaim; range 1–8 |
| `rag.chat.idempotency.lease-grace-ms` | `10000` | Operation lease grace added to the Chat deadline; range 1000–60000 |
| `rag.chat.idempotency.cleanup-batch-size` | `500` | Maximum terminal/stale orphan rows deleted per maintenance batch; range 1–5000 |
| `rag.chat.idempotency.cleanup-interval-ms` | `600000` | Cleanup fixed-delay interval; range 10000–86400000 |
| `rag.chat.idempotency.cleanup-initial-delay-ms` | `60000` | Initial cleanup delay after startup; range 1–86400000 |
| `rag.chat.static-knowledge.enabled` | `false` | Enable the startup-built, non-embedding static-knowledge snapshot |
| `rag.chat.static-knowledge.locations` | `[]` | `classpath:`, `classpath*:`, `file:`, or bounded `jar:file:...!/prefix/` resource roots |
| `rag.chat.static-knowledge.file-extensions` | `[md, markdown, txt]` | Allowed UTF-8 file extensions |
| `rag.chat.static-knowledge.max-files-per-root` | `200` | File limit for each configured root |
| `rag.chat.static-knowledge.max-file-bytes` | `262144` | Per-file byte limit |
| `rag.chat.static-knowledge.max-total-bytes` | `10485760` | Cumulative byte limit across static-knowledge roots |
| `rag.chat.static-knowledge.chunk-max-characters` | `4000` | Target chunk character limit when splitting by Markdown heading and paragraph |
| `rag.chat.static-knowledge.chunk-overlap-characters` | `200` | Character overlap between adjacent chunks; must be smaller than the chunk limit |
| `rag.chat.static-knowledge.retrieval-max-results` | `5` | Result cap for one static lexical retrieval |
| `rag.chat.static-knowledge.retrieval-max-result-characters` | `24000` | Total returned text-character cap for one static retrieval |
| `rag.chat.static-knowledge.fail-fast` | `true` | Fail startup on load error; false degrades the entire snapshot and publishes no partial result |
| `rag.chat.static-knowledge.visibility` | `GLOBAL` | The only supported visibility; content is shared across authorized Chat principals |
| `rag.chat.skills.enabled` | `false` | Enable the AGENT runtime-Skill catalog and loading tools |
| `rag.chat.skills.locations` | `[]` | Classpath/filesystem/JAR roots containing `<skill-name>/SKILL.md` |
| `rag.chat.skills.max-skills` | `50` | Skill count limit |
| `rag.chat.skills.max-skill-body-bytes` | `131072` | Byte limit for one `SKILL.md` body |
| `rag.chat.skills.max-reference-bytes` | `262144` | Limit for one `references/` file and one reference read |
| `rag.chat.skills.max-catalog-characters` | `24000` | Character limit for the Level 1 catalog and one `loadSkill` result |
| `rag.chat.skills.max-loads-per-request` | `4` | Skill-load limit per request |
| `rag.chat.skills.max-reference-reads-per-request` | `8` | Skill-reference read limit per request |
| `rag.chat.skills.fail-fast` | `true` | Fail startup on Skill load error; false degrades the catalog and registers no Skill tools |
| `rag.chat.http-tools.enabled` | `false` | Enable server-configured, Skill-gated, read-only HTTPS tools |
| `rag.chat.http-tools.max-total-response-bytes` | `262144` | Cumulative HTTP response-byte budget for one logical request |
| `rag.chat.http-tools.endpoints` | `[]` | Fixed endpoint list; the model cannot provide a URL, method, header, or credential |

Mode behavior:

- `KNOWLEDGE` always executes Spring AI Modular RAG through the project hybrid
  retriever and optional reranker.
- In the normal `postgresql`, `local`, and `prod` profiles, the project uses
  Spring AI's built-in `CompressionQueryTransformer` for follow-up history and
  built-in `MultiQueryExpander` for the retrieval query. The project-owned
  `BoundedMultiQueryExpander` bounds fan-out before the advisor starts retrieval,
  trims blank variants, removes exact duplicate text, and preserves each Spring AI
  `Query` history/context. The expander keeps the original request and generates
  two additional variants by default. Its project-supplied prompt requires exact
  lexical variants to preserve product names, quoted phrases, identifiers, and
  other unusual terms. The project-owned `ProjectDocumentJoiner` merges results
  by stable chunk identity before reranking. This prevents a semantic rewrite from discarding
  an exact term such as `破皮沙发` and prevents an over-configured variant count
  from creating retrieval work beyond the server budget.
- `query-expander-variants` is the requested number of LLM-generated variants;
  `max-retrieval-queries` is the total cap for the original query plus effective
  variants. With `query-expander-include-original=true` and
  `max-retrieval-queries=1`, no multi-query expansion model call is made and the
  original/transformed query is retrieved once. `KNOWLEDGE` uses this independent
  budget; `AGENT` continues to use `rag.chat.agent.max-retrieval-calls`. The
  response `metadata.retrieval.queryExpansion` and persisted retrieval-trace
  attempt metadata contain only bounded integer/boolean summaries, never expanded
  query text.
- `AGENT` uses Spring AI Tool Calling. A model must declare
  `capabilities.toolCalling=true`; Collection/document/credential scope remains
  server-owned.
- `PLAIN` does not retrieve and rejects retrieval-specific request overrides.
- `KNOWLEDGE` enables the deterministic evidence safety gate by default. It is
  independent of the legacy `rag.evaluation.citation-validation-enabled` output
  switch: that switch only controls whether compatible `metadata.citationValidation`
  is emitted and cannot bypass the safety decision.
- `evidenceAssessment` is additive in JSON and native SSE `done`. The
  OpenAI-compatible `/v1` path keeps its existing response shape rather than
  forcing internal diagnostics into the standard OpenAI body.
- Client-cancelled partial turns are not persisted.

### Non-Embedding Static Knowledge

Static knowledge is read at startup into an immutable, bounded lexical snapshot.
It neither calls an embedding model nor writes `rag_documents` or
`rag_embeddings`. `KNOWLEDGE` combines it with project-document retrieval,
`AGENT` registers `searchStaticKnowledge` while the snapshot is healthy, and
`PLAIN` does not read it. Static sources use the `STATIC_KNOWLEDGE` type and
bypass the external reranker. Resource changes require an application restart.

```yaml
rag:
  chat:
    static-knowledge:
      enabled: true
      locations:
        - classpath*:knowledge/company-terms/
        - file:/opt/spring-ai-rag/knowledge/
```

`classpath:` reads one matching root, while `classpath*:` searches all matching
classpath/JAR roots. An explicit JAR directory may use
`jar:file:/opt/lib/policies.jar!/knowledge/`. Filesystem paths must be `file:`
URIs. The current `GLOBAL` visibility is not suitable for tenant-private
content; use the ACL-protected project document store for that data.

### Runtime Skills And Allowlisted HTTP Tools

Runtime Skills are available only in `AGENT`. Startup adds only a bounded
catalog of names, descriptions, and capabilities to the system prompt. The
model must call `loadSkill` before it receives the Skill body, then may call
`readSkillReference` or an HTTP tool gated by that Skill. Load state and read
budgets are request-local.

```text
skills/
  weather/
    SKILL.md
    references/
      response-schema.md
```

`SKILL.md` uses YAML frontmatter:

```markdown
---
name: weather
description: Query the configured weather service
version: "1.0"
capabilities:
  - weather.read
---

Load this Skill, then call the weather endpoint with a city name.
```

The server fixes each HTTP endpoint, and the Skill must declare its capability:

```yaml
rag:
  chat:
    skills:
      enabled: true
      locations:
        - classpath*:skills/
    http-tools:
      enabled: true
      max-total-response-bytes: 262144
      endpoints:
        - tool-name: getWeather
          skill-name: weather
          capability: weather.read
          base-url: https://weather.example.com
          path: /v1/current
          method: GET
          query-parameters:
            - name: city
              required: true
              max-length: 128
          response-content-types: [application/json]
          max-calls-per-request: 2
          timeout-ms: 5000
          max-response-bytes: 65536
          max-result-characters: 24000
          max-json-depth: 12
          max-json-nodes: 1000
          max-json-array-items: 100
          credential-env: WEATHER_API_TOKEN
          credential-header: Authorization
```

Endpoints allow only HTTPS `GET`/`HEAD`. Redirects,
private/loopback/link-local/metadata addresses, arbitrary headers, and
model-supplied URLs are rejected; fixed `path` values cannot contain percent
encoding. Every DNS result is checked for public reachability and the validated
address set is pinned to the actual connection while TLS still verifies the
configured hostname. Credentials come only from the process environment
variable named by `credential-env`. Each endpoint also has per-request call,
timeout, response-byte, JSON depth/node/array, and tool-result character limits.
Cumulative response-byte capacity is reserved before download so concurrent or
repeated calls cannot read first and exceed the logical-request budget later.

## Conversation Memory Configuration

```yaml
spring:
  ai:
    chat:
      memory:
        repository:
          jdbc:
            initialize-schema: always
            platform: postgresql

rag:
  memory:
    max-messages: 20
    message-ttl-days: 30        # 0=no expiry, non-zero=history older than N days is cleaned
    cleanup-cron: "0 0 3 * * *" # Daily cleanup at 3 AM (Asia/Shanghai timezone)
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.memory.max-messages` | `20` | Max messages retained per session |
| `rag.memory.message-ttl-days` | `30` | Chat history retention days (0=never expire) |
| `rag.memory.cleanup-cron` | `0 0 3 * * *` | History cleanup cron expression (3 AM daily) |

System maintains dual tables:
- `spring_ai_chat_memory`: Spring AI JDBC storage; the project commits only
  recoverable user/plain-assistant messages for recent LLM context
- `rag_chat_history`: Principal-owned business history with complete
  `user_message`, `ai_response`, source snapshots, mode/model metadata, bounded
  `toolTranscript`, and TTL cleanup

Completed turns update both stores atomically under a
`rag_chat_session_lease`. Keyed turns additionally write V47's
`rag_chat_turn_operations` row in the same transaction, persist an immutable
transport-neutral response snapshot, and bind the business history row to the
opaque `turn_id`. History, export, clear, and Memory baselines are scoped to
the authenticated principal. `GET /api/v1/rag/chat/turns/{turnId}` exposes
status without exposing the idempotency key or its hash.

## Async Thread Pool Configuration

```yaml
rag:
  async:
    core-pool-size: 4
    max-pool-size: 16
    queue-capacity: 100
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.async.core-pool-size` | `4` | Core thread count |
| `rag.async.max-pool-size` | `16` | Max thread count |
| `rag.async.queue-capacity` | `100` | Queue capacity |

## LLM API Timeout Configuration

Chat uses [shared failure decisions](upstream-client-recovery.md#reasons-and-execution-decisions) by default:
only explicit transient upstream failures enter existing retry/fallback budgets. Unknown errors, permanent
rejections and normal safety refusals are not automatically retried. Default OpenAI/Anthropic/MiniMax and configured OpenAI/Anthropic
synchronous transports explicitly use a request factory without automatic HTTP-status retries, and Spring AI
model-internal retry is single-attempt to preserve application attempt, cost and deadline limits.
Existing connection/read timeouts and proxy configuration remain applicable; Python/Node examples also disable
SDK retries. Bounded Retry-After seconds or HTTP dates are capped at10 seconds. A requested wait reaching the
configured bound or exceeding remaining time ends execution rather than retrying early. No new switch or migration.

```yaml
rag:
  timeout:
    connect-timeout-ms: 10000   # Connection establishment timeout
    read-timeout-ms: 60000     # Read timeout (time waiting for first byte)
    chat-ask-ms: 120000        # Non-streaming chat endpoint timeout
    chat-stream-ms: 180000     # Streaming chat endpoint timeout
    search-ms: 30000           # Search endpoint timeout
    embed-ms: 60000            # Embedding endpoint timeout
    model-compare-ms: 90000    # Per-model comparison timeout
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.timeout.connect-timeout-ms` | `10000` | HTTP connection establishment timeout (ms) |
| `rag.timeout.read-timeout-ms` | `60000` | Read timeout for LLM API responses (ms) |
| `rag.timeout.chat-ask-ms` | `120000` | Non-streaming chat call timeout (ms) |
| `rag.timeout.chat-stream-ms` | `180000` | Streaming chat call timeout (ms, longer for token generation) |
| `rag.timeout.search-ms` | `30000` | Search endpoint timeout (ms) |
| `rag.timeout.embed-ms` | `60000` | Embedding call timeout (ms) |
| `rag.timeout.model-compare-ms` | `90000` | Per-model comparison timeout (ms) |

Timeouts are applied at the `RestClient` level to all external LLM API calls (OpenAI, Anthropic, MiniMax). Increase values for complex queries or slow network conditions.

## Security Authentication Configuration

```yaml
rag:
  security:
    root-api-key: ${RAG_ROOT_API_KEY:}
    api-key: ${RAG_API_KEY:}
    enabled: false
  api-key-provisioning:
    enabled: ${RAG_API_KEY_PROVISIONING_ENABLED:true}
    retention: ${RAG_API_KEY_PROVISIONING_RETENTION:400d}
    cleanup-batch-size: ${RAG_API_KEY_PROVISIONING_CLEANUP_BATCH_SIZE:500}
    concurrent-retry-attempts: ${RAG_API_KEY_PROVISIONING_CONCURRENT_RETRY_ATTEMPTS:3}
  api-key-rotation:
    default-overlap: ${RAG_API_KEY_ROTATION_DEFAULT_OVERLAP:15m}
    max-overlap: ${RAG_API_KEY_ROTATION_MAX_OVERLAP:1h}
    operation-retention: ${RAG_API_KEY_ROTATION_OPERATION_RETENTION:400d}
    cleanup-interval-ms: ${RAG_API_KEY_ROTATION_CLEANUP_INTERVAL_MS:60000}
    cleanup-batch-size: ${RAG_API_KEY_ROTATION_CLEANUP_BATCH_SIZE:500}
  api-key-expiry-alerts:
    enabled: ${RAG_API_KEY_EXPIRY_ALERTS_ENABLED:true}
    warning-window: ${RAG_API_KEY_EXPIRY_ALERTS_WARNING_WINDOW:P30D}
    critical-window: ${RAG_API_KEY_EXPIRY_ALERTS_CRITICAL_WINDOW:P7D}
    fallback-scan-interval: ${RAG_API_KEY_EXPIRY_ALERTS_FALLBACK_SCAN_INTERVAL:PT1H}
    fallback-scan-limit: ${RAG_API_KEY_EXPIRY_ALERTS_FALLBACK_SCAN_LIMIT:10000}
    event-retry-attempts: ${RAG_API_KEY_EXPIRY_ALERTS_EVENT_RETRY_ATTEMPTS:3}
  notifications:
    enabled: ${RAG_NOTIFICATIONS_ENABLED:false}
    delivery:
      enabled: ${RAG_NOTIFICATION_DELIVERY_ENABLED:false}
      fallback-scan-interval: ${RAG_NOTIFICATION_DELIVERY_FALLBACK_SCAN_INTERVAL:PT1M}
      worker-concurrency: ${RAG_NOTIFICATION_DELIVERY_WORKER_CONCURRENCY:4}
      claim-batch-size: ${RAG_NOTIFICATION_DELIVERY_CLAIM_BATCH_SIZE:100}
      provider-attempt-timeout: ${RAG_NOTIFICATION_DELIVERY_PROVIDER_ATTEMPT_TIMEOUT:PT30S}
      lease-duration: ${RAG_NOTIFICATION_DELIVERY_LEASE_DURATION:PT2M}
      max-attempts: ${RAG_NOTIFICATION_DELIVERY_MAX_ATTEMPTS:8}
      initial-backoff: ${RAG_NOTIFICATION_DELIVERY_INITIAL_BACKOFF:PT30S}
      max-backoff: ${RAG_NOTIFICATION_DELIVERY_MAX_BACKOFF:PT1H}
      delivered-retention: ${RAG_NOTIFICATION_DELIVERY_DELIVERED_RETENTION:P30D}
      failed-retention: ${RAG_NOTIFICATION_DELIVERY_FAILED_RETENTION:P90D}
      cleanup-interval: ${RAG_NOTIFICATION_DELIVERY_CLEANUP_INTERVAL:PT1H}
      cleanup-batch-size: ${RAG_NOTIFICATION_DELIVERY_CLEANUP_BATCH_SIZE:1000}
      max-payload-bytes: ${RAG_NOTIFICATION_DELIVERY_MAX_PAYLOAD_BYTES:65536}
  collection-provisioning:
    enabled: ${RAG_COLLECTION_PROVISIONING_ENABLED:true}
    retention: ${RAG_COLLECTION_PROVISIONING_RETENTION:400d}
    cleanup-batch-size: ${RAG_COLLECTION_PROVISIONING_CLEANUP_BATCH_SIZE:500}
    cleanup-interval-ms: ${RAG_COLLECTION_PROVISIONING_CLEANUP_INTERVAL_MS:3600000}
    concurrent-retry-attempts: ${RAG_COLLECTION_PROVISIONING_CONCURRENT_RETRY_ATTEMPTS:3}
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.security.root-api-key` | `""` | Standalone-service root credential; environment variable `RAG_ROOT_API_KEY` |
| `rag.security.enabled` | `false` | Enable API Key authentication |
| `rag.security.api-key` | `""` | Legacy static unrestricted key; ignored for authentication in root mode |

API route policy adds no configuration property. A Servlet application builds the registry from
the real `RequestMappingHandlerMapping` by default and checks protected handlers for
`@ApiRoutePolicy` during startup, so each route needs no separate path configuration and no
database migration. A database NORMAL key receives `403 ROUTE_NOT_DECLARED` for an unregistered
`/api/*` or `/v1/*` route; root, ADMIN, legacy static keys, authentication-disabled paths, and
management routes retain their existing authorization semantics. When adding or changing a
route, prefer a Controller-level declaration and use a method-level declaration only for
exceptions such as read-only POST routes; a missing declaration fails the application before
readiness.

| Property | Default | Description |
|----------|---------|-------------|
| `rag.api-key-provisioning.enabled` | `true` | Enables keyed API-principal provisioning; when disabled, requests carrying `Idempotency-Key` fail closed with `503` |
| `rag.api-key-provisioning.retention` | `400d` | Successful provisioning ledger retention and guaranteed replay window; accepted range 7–3650 days |
| `rag.api-key-provisioning.cleanup-batch-size` | `500` | Maximum completed ledger rows deleted per scheduled cleanup, clamped to 10–5000 |
| `rag.api-key-provisioning.concurrent-retry-attempts` | `3` | Bounded attempts used to observe the winner of a same-owner/key unique-constraint race, clamped to 1–8 |

| Property | Default | Description |
|----------|---------|-------------|
| `rag.api-key-rotation.default-overlap` | `15m` | Default staged-rotation overlap; must be a positive whole-second duration no greater than `max-overlap` |
| `rag.api-key-rotation.max-overlap` | `1h` | Maximum caller-requested overlap; whole seconds from 1 second through 24 hours |
| `rag.api-key-rotation.operation-retention` | `400d` | Terminal operation retention and idempotent replay/status window; whole days from 7 through 3650 days |
| `rag.api-key-rotation.cleanup-interval-ms` | `60000` | Fixed delay for expiring pending operations and deleting old terminal rows; 1,000–86,400,000 ms |
| `rag.api-key-rotation.cleanup-batch-size` | `500` | Maximum expired/terminal operations processed per cleanup pass; 10–5000 |

| Property | Default | Description |
|----------|---------|-------------|
| `rag.api-key-expiry-alerts.enabled` | `true` | Enables creation and escalation of managed-principal expiry conditions; cleared active conditions still resolve when disabled |
| `rag.api-key-expiry-alerts.warning-window` | `P30D` | WARNING window, from 1 through 180 days |
| `rag.api-key-expiry-alerts.critical-window` | `P7D` | CRITICAL window, at least 1 hour and strictly smaller than the WARNING window |
| `rag.api-key-expiry-alerts.fallback-scan-interval` | `PT1H` | Low-frequency recovery for missed events and time threshold crossings; 10 minutes through 24 hours |
| `rag.api-key-expiry-alerts.fallback-scan-limit` | `10000` | Fair-scan bound per pass, from 100 through 100000 |
| `rag.api-key-expiry-alerts.event-retry-attempts` | `3` | Bounded unique-constraint/CAS race retries, from 1 through 10 |

Principal creation, expiry-policy updates, and family revocation publish a
Spring Event after commit, so the asynchronous worker normally reconciles
almost immediately. Scheduled polling is a low-frequency recovery path, not
the primary consumer, and should not be reduced to seconds. PostgreSQL allows
at most one active expiry alert per principal, with a `WARNING`, `CRITICAL`,
or `EXPIRED` phase; extension beyond the window or revocation resolves it.
Email and DingTalk defaults include `API_PRINCIPAL_EXPIRY`, while an explicitly
configured deployment allow-list remains authoritative.

| Property | Default | Description |
|----------|---------|-------------|
| `rag.notifications.enabled` | `false` | Globally enables Email/DingTalk routes; when false, notifications are not sent |
| `rag.notifications.delivery.enabled` | `false` | Enables the V58 durable outbox; false preserves compatible direct delivery, and rolling upgrades should enable it only after every instance is upgraded |
| `rag.notifications.delivery.fallback-scan-interval` | `PT1M` | Scheduled recovery for lost events, restarts, and expired leases; 10 seconds through 10 minutes |
| `rag.notifications.delivery.worker-concurrency` | `4` | Dedicated bounded-worker concurrency, from 1 through 32 |
| `rag.notifications.delivery.claim-batch-size` | `100` | Eligible-claim limit per pass, from 1 through 1000 and not smaller than worker concurrency |
| `rag.notifications.delivery.provider-attempt-timeout` | `PT30S` | Single provider-call bound, from 5 through 60 seconds |
| `rag.notifications.delivery.lease-duration` | `PT2M` | Delivery lease, from 30 seconds through 15 minutes and at least twice the provider timeout |
| `rag.notifications.delivery.max-attempts` | `8` | Attempt budget added by each automatic/manual retry cycle, from 1 through 20 |
| `rag.notifications.delivery.initial-backoff` | `PT30S` | First transient retry backoff, from 1 second through 10 minutes |
| `rag.notifications.delivery.max-backoff` | `PT1H` | Maximum backoff, no smaller than the initial value and no greater than 24 hours |
| `rag.notifications.delivery.delivered-retention` | `P30D` | `DELIVERED` receipt retention, from 1 through 365 days |
| `rag.notifications.delivery.failed-retention` | `P90D` | `FAILED`/`SUPERSEDED` receipt retention, from 7 through 730 days |
| `rag.notifications.delivery.cleanup-interval` | `PT1H` | Bounded cleanup interval, from 10 minutes through 24 hours |
| `rag.notifications.delivery.cleanup-batch-size` | `1000` | Maximum rows removed per cleanup pass, from 100 through 10000 |
| `rag.notifications.delivery.max-payload-bytes` | `65536` | Sanitized provider-payload bound, from 4096 through 1048576 bytes |

In durable mode, the alert and delivery commit in one PostgreSQL transaction,
and an after-commit Spring Event wakes the worker almost immediately; Scheduled
polling is not the primary consumer. Provider I/O runs outside transactions,
while leases/CAS and bounded backoff recover failures across restarts.
Semantics are at-least-once, not exactly-once. Receipts and payloads exclude
channel secrets, recipients, business bodies, provider response bodies, and
stack traces.

| Property | Default | Description |
|----------|---------|-------------|
| `rag.collection-provisioning.enabled` | `true` | Enables caller-scoped keyed Collection creation; when disabled, `POST /collections` requests carrying `Idempotency-Key` fail closed with `503` |
| `rag.collection-provisioning.retention` | `400d` | Successful Collection-create ledger retention and guaranteed replay window; accepted range 7–3650 days |
| `rag.collection-provisioning.cleanup-batch-size` | `500` | Maximum completed Collection-operation rows deleted per cleanup, clamped to 10–5000 |
| `rag.collection-provisioning.cleanup-interval-ms` | `3600000` | Fixed delay between best-effort cleanup runs, clamped to 10,000–86,400,000 ms |
| `rag.collection-provisioning.concurrent-retry-attempts` | `3` | Bounded attempts used to observe the winner of a same-owner/key create race, clamped to 1–8 |

Collection provisioning stores only the server-derived owner, the
`Idempotency-Key` hash, the canonical request fingerprint, and the resulting
Collection ID. Disabling the feature does not disable ordinary unkeyed
Collection creation; it only rejects keyed requests instead of silently
discarding their retry guarantee.

Setting a valid `RAG_ROOT_API_KEY` enables standalone-service MVP security mode:

- The value must contain at least 32 printable non-whitespace ASCII characters;
  documented placeholder values fail startup.
- All `/api/**` requests automatically require the environment root or a valid
  database business key, regardless of `rag.security.enabled`.
- Only `Authorization: Bearer` and `X-API-Key` headers are accepted; query
  credentials are rejected.
- Only the environment root can create, list, rotate, or revoke business keys.
- The root is not stored in the database or logs. The WebUI keeps it only in
  page memory and requires it again after refresh.
- Empty-table ADMIN bootstrap and raw-secret logging are disabled.
- Root-created business keys may use read-only `RAG_READ` or full
  `RAG_READ + RAG_WRITE` data-plane capabilities and cannot manage keys.
  Omitting capabilities remains backward-compatible full read/write. A future
  expiry is required without a fixed maximum lifetime.

Without `RAG_ROOT_API_KEY`, legacy behavior remains: `rag.security.enabled`
controls authentication, while `rag.security.api-key` and database
ADMIN/NORMAL semantics continue to apply, including query-credential
compatibility.

Database business keys define their external scope with
`allowedCollectionKeys` through `POST /api/v1/rag/api-keys`; deprecated
`allowedCollectionIds` remains compatible. V48 separates the stable
`rag_api_principal` policy from versioned `rag_api_key` credentials. Rotation
therefore preserves the `db:{principalId}` owner, role, Collection ACL, expiry,
policy version, and quota. V49 adds canonical principal `capabilities`, allowing
only `RAG_READ` or `RAG_READ,RAG_WRITE`. Create omission defaults to full
read/write, policy-update omission preserves the current value, and rotation
inherits it. NORMAL-principal reads and explicit read-only POST routes require
`RAG_READ`; other mutations require `RAG_WRITE`, with rejection before shared
quota accounting. ADMIN, environment-root, legacy-static, and auth-disabled
compatibility paths remain unrestricted. V50 adds the successful provisioning
ledger used by optional `Idempotency-Key`; it stores only owner/key/request
hashes and result metadata, never raw credentials. Authentication queries the
authoritative credential and principal on every request; only the approximate
`last_used_at` write is suppressed for five minutes. The legacy `api_key`
column is retained for migration compatibility but constrained to `NULL`.
V55 adds bounded staged rotation. Prepare requires `Idempotency-Key`, creates
one new current credential, and marks the previous credential retiring until
the effective deadline. Both credentials remain tied to the same principal,
ACL, capabilities, owner, usage attribution, and shared quota. Authentication
checks the deadline directly; complete, cancel, expiry, or family revocation
converges back to at most one active credential. The operation ledger stores
hashes and metadata only and never stores or replays a raw secret. See
[rest-api.md](rest-api.md).

## API Rate Limiting Configuration

```yaml
rag:
  rate-limit:
    enabled: true
    backend: local
    requests-per-minute: 60
    strategy: ip
    key-limits:
      vip-key: 200
      basic-key: 60
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.rate-limit.enabled` | `false` | Enable API rate limiting |
| `rag.rate-limit.backend` | `local` | `local` process counter or shared `postgresql` fixed UTC-minute buckets |
| `rag.rate-limit.requests-per-minute` | `60` | Default max requests per minute |
| `rag.rate-limit.strategy` | `ip` | Local: `ip`, `api-key`, or `user`; PostgreSQL requires `principal` |
| `rag.rate-limit.key-limits` | `{}` | Local-only per-identifier limits; must be empty for PostgreSQL |
| `rag.rate-limit.bucket-retention-minutes` | `1440` | PostgreSQL bucket retention horizon |
| `rag.rate-limit.cleanup-interval-seconds` | `300` | Best-effort cleanup interval |
| `rag.rate-limit.cleanup-batch-size` | `10000` | Maximum rows removed by one cleanup pass |
| `rag.rate-limit.trusted-proxies` | `[]` | Trusted proxy addresses or CIDRs; **empty means `X-Forwarded-For` is ignored entirely** |

**`X-Forwarded-For` and trusted proxies (security-relevant — read this)**

By default the filter **ignores** `X-Forwarded-For` completely and uses the
immediate peer (`request.getRemoteAddr()`) as the rate-limit identity. The
earlier implementation trusted the header unconditionally, so under the
default `strategy=ip` any client could mint a fresh counting window simply by
sending a different forged `X-Forwarded-For` — the limiter was effectively
absent. That is the attack the project's own API-key hardening plan lists as
"bypass the pre-auth IP limiter with a fake `X-Forwarded-For`".

To honour the header, declare the peers you actually terminate on:

```yaml
rag:
  rate-limit:
    enabled: true
    strategy: ip
    trusted-proxies:
      - 10.0.0.0/8          # IPv4 CIDR
      - 192.168.1.5         # exact address
      - 2001:db8::/32       # IPv6 CIDR
```

Resolution: when the immediate peer is not in the set, the header is **ignored
entirely**; when it is, trusted proxies are stripped from the right and the
**first untrusted** address becomes the client identity (the left-most one when
the whole chain is trusted). Anything a client prepends to the chain is
therefore unreachable.

> **Migration note**: a deployment behind a reverse proxy or load balancer that
> does **not** set `trusted-proxies` will attribute every request to the proxy
> address and share one counting window. That is the deliberate cost of making
> "trust nothing" the secure default. Set this property to your real proxy
> ranges. A malformed entry (non-address, out-of-range prefix) fails fast in
> `validateTopology()` at startup rather than on the first limited request.

`strategy=api-key`, `strategy=user` and the PostgreSQL `principal` backend never
resolve a client IP and are unaffected by this setting.

**Which paths skip authentication and rate limiting**

`ApiKeyAuthFilter` and `RateLimitFilter` share one exclusion decision
(`SecurityPathExclusions`), so the same URI always gets the same answer in both
places. The current list:

| Path | Form |
|------|------|
| `/actuator`, `/actuator/**` | segment-aware prefix |
| `/swagger-ui.html` | exact (`springdoc.swagger-ui.path` default) |
| `/swagger-ui`, `/swagger-ui/**` | segment-aware prefix |
| `/v3/api-docs`, `/v3/api-docs/**` | segment-aware prefix |
| `/health`, `/health/**` | segment-aware prefix (`RagHealthController`) |
| `/error`, `/error/**` | segment-aware prefix |
| `/api/v1/rag/cache/stats` | exact, legacy auth mode only |

Two rules, both in the safe direction:

1. **Segment-aware matching.** `/healthz` and `/actuator-admin` are no longer
   swept in with `/health` and `/actuator`, so a future endpoint under either
   name cannot silently escape authentication.
2. **Ambiguous URIs are never excluded** (fail closed). `getRequestURI()`
   returns the raw, un-normalized path the client sent, while the container
   routes on the *normalized* path. A request shaped like
   `/actuator/../api/v1/rag/documents` looks excluded to the filter and
   protected to the router. A URI containing `..`/`.` as a standalone segment,
   or an encoded `%2e`/`%2f`/`%5c`/`%00`, is treated as *not* excluded — it
   must pass authentication and rate limiting.

> **Measured, not assumed.** `SecurityPathTraversalProbeTest` now starts a
> real Tomcat and sends `GET /actuator/../api/v1/rag/probe-protected` over a raw
> socket (a normal HTTP client would normalise the path before it left the
> process, so it could only answer a question about the client). The container
> matches the filter on the *normalized* path while handing the filter the *raw*
> request line:
>
> ```
> requestURI  = /actuator/../api/v1/rag/probe-protected
> servletPath = /api/v1/rag/probe-protected
> ```
>
> So rule 2 is guarding a real disagreement, not a hypothetical one. What the
> measurement also shows is that on this stack the request then returns 404
> either way, because Spring MVC resolves the handler from the unnormalised URI.
> Rule 2 is therefore defence in depth here, not the only thing preventing
> access — a reverse proxy, a different connector configuration, or a framework
> upgrade could each remove that 404. The change does not widen the set of
> public endpoints in any way.

**Operation capabilities and the same path problem**

`ApiCapabilityFilter` classifies each data-plane request into `RAG_READ`,
`RAG_WRITE`, or "no capability required" (management and identity endpoints such
as `/api/v1/rag/api-keys`, `/api/v1/rag/alerts`, `/api/v1/rag/auth`, plus the
read-only `POST` list such as `/api/v1/rag/search` and `/v1/chat/completions`).

It reuses the same ambiguity check, but note the direction is **opposite**:
there, `null` means *no capability required*, which is the **permissive**
answer. So fail closed means an ambiguous URI must never be handed an
exemption — it is classified as `RAG_READ` for read verbs and `RAG_WRITE` for
everything else, including unknown verbs. Before this rule,
`/api/v1/rag/api-keys/../chat` matched the identity-path prefix and returned
`null`, i.e. a principal holding no RAG capability at all would have skipped the
capability check on a data-plane write.

The identity-path prefixes are also segment-aware now, so `/api/v1/rag/api-keys-foo`
is an ordinary data-plane path rather than a silent identity endpoint.

**Rate limit strategy selection:**
- `ip`: Count per client IP independently, suitable for unauthenticated scenarios
- `api-key`: Rate limit by API Key (falls back to IP if no key), suitable for multi-tenant; unconfigured keys use default `requests-per-minute`

For multi-instance managed callers, use:

```yaml
rag:
  rate-limit:
    enabled: true
    backend: postgresql
    strategy: principal
    requests-per-minute: 60
```

The PostgreSQL backend uses the authenticated stable principal only. The
optional principal policy `requestsPerMinute` overrides the global default.
Credential rotation does not reset usage. Store failures fail closed with
`503`; there is no automatic local fallback.

When replicas share one PostgreSQL, also declare `rag.multi-instance.enabled=true`.
If `rate-limit.enabled=true` is combined with `backend=local`, the application
refuses to start instead of silently multiplying the quota by replica count.
See [Multi-Instance Semantics](multi-instance-semantics.md).

Returns `429 Too Many Requests` when exceeded, with `Retry-After`, `X-RateLimit-Limit`, `X-RateLimit-Remaining` response headers.

## CORS Configuration

```yaml
rag:
  cors:
    enabled: true
    allowed-origins:
      - "https://example.com"
      - "http://localhost:3000"
    allowed-methods: "GET,POST,PUT,PATCH,DELETE,OPTIONS"
    allowed-headers: "*"
    max-age: 3600
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.cors.enabled` | `false` | Enable CORS configuration |
| `rag.cors.allowed-origins` | `["*"]` | Allowed origins (production should specify concrete domains) |
| `rag.cors.allowed-methods` | `GET,POST,PUT,PATCH,DELETE,OPTIONS` | Allowed HTTP methods (including `PATCH` for CAS document updates) |
| `rag.cors.allowed-headers` | `*` | Allowed request headers |
| `rag.cors.max-age` | `3600` | Preflight request cache time (seconds) |

`./scripts/dev.sh` enables CORS for the exact Vite origin calculated from
`FRONTEND_PORT`. Production deployments should continue to configure an
explicit allow-list.

## Cache Configuration

```yaml
rag:
  cache:
    maximum-size: 2000
    expire-after-write-minutes: 30
    embedding-maximum-size: 10000
    embedding-expire-after-write-hours: 2
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.cache.maximum-size` | `2000` | Retrieval result L1 cache max entries |
| `rag.cache.expire-after-write-minutes` | `30` | Retrieval result cache expiry after write (minutes) |
| `rag.cache.embedding-maximum-size` | `10000` | Embedding cache max entries |
| `rag.cache.embedding-expire-after-write-hours` | `2` | Embedding cache expiry after write (hours) |

Cache uses Caffeine for L1 in-memory cache with LRU eviction. Embedding cache avoids re-embedding unchanged documents based on content hash.

## Distributed Tracing Configuration

```yaml
rag:
  tracing:
    enabled: true
    sampling-rate: 1.0
    w3c-format: false
    span-id-enabled: false
```

| Property | Default | Description |
|----------|---------|-------------|
| `rag.tracing.enabled` | `true` | Enable request tracing |
| `rag.tracing.sampling-rate` | `1.0` | Sampling rate (0.0~1.0, 1.0=full tracing) |
| `rag.tracing.w3c-format` | `false` | Use W3C traceparent format output (32-char traceId) |
| `rag.tracing.span-id-enabled` | `false` | Generate spanId for nested tracing |

Trace info is passed via `X-Trace-Id` response header, MDC injects traceId into logs. Supports external `X-Trace-Id` header for cross-service trace propagation.

## API Versioning

The system supports API version coexistence via `@ApiVersion("v1")` annotation. All current endpoints are annotated `v1`, with base path `/api/v1/rag`.

For new versions, annotate new Controllers with `@ApiVersion("v2")` to coexist `/api/v1/rag` and `/api/v2/rag`.

## Internationalization

Error messages are internationalized via Spring `MessageSource`, auto-selecting language by `Accept-Language` request header:

| Language File | Language |
|---------------|----------|
| `messages.properties` | Default (Chinese) |
| `messages_en.properties` | English |
| `messages_zh_CN.properties` | Chinese (Simplified) |

## Time zone and time semantics

Server-side time semantics are pinned to **UTC** and never read the host `TZ`:

```yaml
rag:
  time-zone: ${RAG_TIME_ZONE:UTC}          # JVM default zone (source of LocalDateTime.now())
spring:
  jackson:
    time-zone: UTC
    serialization:
      write-dates-as-timestamps: false
  task:
    scheduling:
      timezone: ${APP_CRON_TIME_ZONE:Asia/Shanghai}   # explicit zone for @Scheduled(cron)
```

- `TimeZoneEnvironmentPostProcessor` (registered in `META-INF/spring.factories`) runs before
  logging and bean creation and sets `TimeZone.setDefault` plus
  `Locale.setDefault(Locale.ROOT)`. `rag.time-zone` can override the zone (an invalid value
  falls back to UTC).
- Crons that must follow a business calendar declare an explicit `zone` (default
  `Asia/Shanghai`). Every cron `@Scheduled` must declare `zone`;
  `TimeZoneEnvironmentPostProcessorTest` enforces this so trigger instants cannot drift with
  the JVM default zone.
- JDBC sessions carry `options=-c TimeZone=UTC`, so the wall-clock values in `TIMESTAMP(6)`
  columns are UTC and match Jackson output.
- Log timestamps use `yyyy-MM-dd HH:mm:ss.SSSXXX`; a zero offset renders as `Z`.
- Real-process verification across three zones:
  `python3 scripts/verify-timezone-consistency-e2e.py`. DST transition-day arithmetic
  (UTC 24h vs New York 23h/25h) is covered by unit tests; the production process is pinned
  to UTC and therefore has no DST jump itself.

## Config-file shadowing and environment-variable resolution

Demo modules ship their own `application.yml`, which collides with the same file inside
the `spring-ai-rag-core` jar. In a fat jar, `BOOT-INF/classes` wins over dependency jars,
so **the core base configuration is shadowed entirely** (profile files such as
`application-postgresql.yml` are still loaded). As a result:

- variables whose names match the property path (`RAG_SECURITY_ENABLED` →
  `rag.security.enabled`, `RAG_EMBEDDING_MODEL` → `rag.embedding.model`) bind directly
  through relaxed binding;
- variables whose names do **not** match (`RAG_ROOT_API_KEY`, `POSTGRES_*`) only work
  when the demo `application.yml` maps them with `${...}` placeholders; otherwise they
  fail silently.

| Environment variable | Target property | Demo placeholder needed | Verdict |
|----------------------|-----------------|-------------------------|---------|
| `RAG_SECURITY_ENABLED` | `rag.security.enabled` | No (relaxed) | Works |
| `RAG_ROOT_API_KEY` | `rag.security.root-api-key` | **Yes** | Works (declared in all four demos) |
| `POSTGRES_HOST` / `PORT` / `DATABASE` / `USER` / `PASSWORD` | `spring.datasource.*` | **Yes** | Works (declared in all four demos) |
| `DB_POOL_SIZE` / `DB_POOL_MIN_IDLE` | `spring.datasource.hikari.maximum-pool-size` / `minimum-idle` | **Yes** | Works (declared in all four demos and the Helm ConfigMap) |
| `DB_CONNECTION_TIMEOUT_MS` / `DB_STATEMENT_TIMEOUT_MS` | `spring.datasource.hikari.connection-timeout` / `connection-init-sql` | **Yes** | Works (declared in all four demos) |
| `SPRING_DATASOURCE_URL` | `spring.datasource.url` | No (relaxed) | Works (overrides `POSTGRES_*`) |
| `RAG_EMBEDDING_API_KEY` / `BASE_URL` / `MODEL` / `DIMENSIONS` / `PROFILE_KEY` | `rag.embedding.*` | No (relaxed) | Works; `profile-key` is also declared so its default is not lost to shadowing |

**What shadowing does not carry over**: the core `application.yml` also declares groups
whose variable names do not match their property paths. They work in the main application
(`mvn spring-boot:run -pl spring-ai-rag-core`, or a starter-based app whose classpath has
no same-named demo file) but have no placeholder in demo deployments (including the
container image), so they do not take effect there:
`RAG_DOCUMENT_*` (document lifecycle), `RAG_NOTIFICATION_DELIVERY_*`, `RAG_CHAT_COMPACTION_*`,
`RAG_CHUNK_UPGRADE_*`, `RERANK_BASE_URL/API_KEY/MODEL`, `MODELS_CONFIG_FILE`,
`OPENROUTER_API_KEY`, `ZHIPU_API_KEY`, `ANTHROPIC_*`, `MINIMAX_*`. Decide per variable by
computing the canonical name: replace `.` and `-` in the property path with `_` and
upper-case it; if that equals the environment variable name, relaxed binding applies
directly, otherwise a `${...}` placeholder is required. Audit new `RAG_*` variables
against this rule.

`spring-ai-rag-starter` and `spring-ai-rag-documents` contain no `application.yml` and do
not participate in shadowing. The Helm ConfigMap is loaded via
`SPRING_CONFIG_ADDITIONAL_LOCATION` (higher precedence than the classpath) and already
provides a full `spring.datasource.url`; `RAG_ROOT_API_KEY` still depends on the placeholder
in the demo config baked into the image. When adding a demo or a new `RAG_*` variable, audit
this layer as well.

Regression test:
`demos/demo-basic-rag/src/test/java/com/springairag/demo/ApplicationEnvironmentBindingTest.java`
runs in the CI fast layer and asserts that security root key, datasource (including the
connection pool), and embedding profile variables resolve.

## Database Configuration

```yaml
spring:
  datasource:
    url: jdbc:postgresql://${POSTGRES_HOST:localhost}:${POSTGRES_PORT:5432}/${POSTGRES_DATABASE:spring_ai_rag_dev}
    driver-class-name: org.postgresql.Driver
    username: ${POSTGRES_USER:postgres}
    password: ${POSTGRES_PASSWORD:postgres}
    hikari:
      maximum-pool-size: ${DB_POOL_SIZE:20}
      minimum-idle: ${DB_POOL_MIN_IDLE:5}
      idle-timeout: 300000
      max-lifetime: 1800000
      connection-timeout: ${DB_CONNECTION_TIMEOUT_MS:10000}
      # Applied to every pooled connection; 0 disables the bound for long
      # migrations or large index maintenance.
      connection-init-sql: "SET statement_timeout = ${DB_STATEMENT_TIMEOUT_MS:30000}"
      leak-detection-threshold: 60000
      pool-name: rag-hikari
  flyway:
    enabled: true
    locations: classpath:db/migration
    baseline-on-migrate: true
```

| HikariCP Property | Default | Description |
|-------------------|---------|-------------|
| `maximum-pool-size` | `20` | Max connections |
| `minimum-idle` | `5` | Min idle connections |
| `idle-timeout` | `300000` | Idle connection eviction time (ms) |
| `max-lifetime` | `1800000` | Connection max lifetime (ms) |
| `connection-timeout` | `10000` | Connection acquisition timeout (ms); a saturated request queues this long, then gets 503 |
| `connection-init-sql` | `SET statement_timeout = 30000` | Per-statement bound (ms); lock waits and slow queries cannot hang forever |
| `leak-detection-threshold` | `60000` | Connection leak detection time (ms) |

`connection-init-sql` applies to every pooled connection, including Flyway startup
migrations. If an upgrade may run a large index build beyond the default 30s, set
`DB_STATEMENT_TIMEOUT_MS=0` (disable) or raise it for that run; do not disable it for
the normal request path.

Saturation response semantics (503/504, `Retry-After`, health checks) are in
[capacity-and-scale.md](capacity-and-scale.md#310-saturation-and-degradation-semantics-measured-2026-11)
and [observability-runbook.md](observability-runbook.md#41-database-saturation-and-unavailability).

## PostgreSQL Vector Storage

The application uses the application-owned `rag_embeddings` table, not Spring AI's
standalone vector-store table. The active 1024-dimensional Profile receives a
Profile-specific HNSW index on `embedding_1024`; index creation is managed by the
Embedding Profile registry. The `postgresql` profile supplies the PostgreSQL runtime
configuration. Flyway V25/V26 creates the Profile/state schema and removes the
unused `rag_vector_store` table when it is absent or empty. V27/V28 adds the
required, globally unique, immutable `rag_collection.collection_key`;
V29 adds JSONB structured-record columns and payload-aware version snapshots.
V30 adds external-document source revisions, tombstones, version snapshots, and
a Collection-scoped external identity constraint. V31 normalizes stored external
IDs using the same ASCII trim semantics as the API and rebuilds the partial
unique index. V32–V39 add Chat leases, durable jobs, filter/diagnostic/quality
operations, and non-pessimistic coordination. V40/V41 add document business
revisions, complete snapshots, source namespaces, generation fencing, and the
lifecycle/idempotency contract. V42 adds authoritative external snapshot
reconciliation runs and source/reconciliation deletion markers. V43 adds
profile-neutral local keyword chunks and independent local-index lifecycle
state. V44/V45 add external-document relocation and Collection derivation
repair control planes; V46/V47 add durable Chat summaries and turn operations;
V48–V50 add stable managed principals, operation capabilities, shared quota,
and principal-provisioning idempotency; V51 adds Sync Run item-receipt cursor
indexes; V52 adds the caller-scoped Collection-create idempotency ledger; V53
adds the principal-scoped model-invocation usage ledger; V54 adds bounded UTC
hourly integration-operation and authorized Collection-contribution rollups.

## Profile Overview

| Profile | Purpose |
|---------|---------|
| `local` | Local development, load keys from `.env` |
| `postgresql` | Enable pgvector auto-configuration |

## Server Configuration

```yaml
server:
  port: 8081
```

## Monitoring Configuration

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,metrics,info
  endpoint:
    health:
      show-details: always
```

Actuator endpoints:
- `GET /actuator/health` — Health check (DB, embedding profile, embedding model)
- `GET /actuator/metrics` — Metrics (retrieval latency, token usage, etc.)
- `GET /actuator/info` — Application info

## Logging Configuration

```yaml
logging:
  level:
    com.springairag: INFO
    org.springframework.ai: INFO
```

Production recommends `INFO` for `com.springairag`; switch to `DEBUG` for full RAG Pipeline logs (query rewrite → hybrid search → rerank → prompt assembly).

## Data Governance Configuration

The default data-governance policy is enabled and cleans expired audit logs, client errors, retrieval
evaluations, chat history, retrieval diagnostics, LLM usage, integration observations, and terminal
budget reservations; Flyway applies V64 automatically:

```yaml
rag:
  data-governance:
    enabled: true
    audit-log-retention-days: 400
    client-error-retention-days: 30
    evaluation-retention-days: 400
    cleanup-enabled: true
    central-cleanup-enabled: true
    cleanup-batch-size: 500
    cleanup-max-batches: 10
    cleanup-cron: "0 40 * * * *"
```

The equivalent environment variables use the `RAG_DATA_GOVERNANCE_*` prefix. Cleanup is bounded,
re-entrant, and uses independent transactions per batch. A failed category is logged in masked form
and retried during the next scheduled run; it does not block Chat or Search. The existing chat,
retrieval-diagnostics, usage, and integration-observability cleanup entry points remain available for
manual and test invocation, but a central coordinator is the only default scheduler. Set
`central-cleanup-enabled: false` only for compatibility troubleshooting.

LLM calls now durably reserve token/cost budget before the provider call. Exceeded limits return
`429 LLM_BUDGET_EXCEEDED`; an unavailable budget store returns `503
LLM_BUDGET_SERVICE_UNAVAILABLE`. The budget ledger stores only attribution and token/cost summaries,
never prompts, answers, or secrets:

```yaml
rag:
  llm-budget:
    enabled: true
    daily-token-limit: 5000000
    monthly-token-limit: 50000000
    max-request-tokens: 200000
    reservation-ttl-seconds: 900
    retention-days: 30
    cleanup-batch-size: 200
    cleanup-cron: "0 */5 * * * *"
```

The corresponding environment-variable prefix is `RAG_LLM_BUDGET_*`. Existing Chat, Search,
Native, and OpenAI-compatible request bodies do not gain budget fields; only an explicit
`enabled: false` disables the new enforcement path. The legacy fail-open usage ledger is not the
default enforcement implementation.

## Online Admission

`rag.admission` is enabled by default. Limits apply **per service instance**, not across replicas or to cost budgets.
Excess work receives `429 TOO_MANY_REQUESTS` with `Retry-After: 1` without unbounded application queuing.

| Property | Default | Scope |
|---|---:|---|
| `rag.admission.enabled` | `true` | Emergency capacity rollback switch |
| `rag.admission.max-requests` | 64 | Native Chat/Search and OpenAI completions |
| `rag.admission.max-requests-per-principal` | 16 | Stable authenticated identity, never raw keys |
| `rag.admission.max-model-calls` | 32 | Online model invocations |
| `rag.admission.max-model-calls-per-principal` | 8 | Online model invocations per identity |
| `rag.admission.max-model-calls-per-provider` | 16 | Provider prefix of a model reference |
| `rag.admission.max-background-model-calls` | 2 | Separate managed QA and explicit judge capacity |
| `rag.admission.max-embedding-calls` | 16 | Online embedding; cache hits consume no permit |
| `rag.admission.max-background-embedding-calls` | 4 | Separate document-job and explicit Evaluation embedding capacity |
| `rag.admission.max-rerank-calls` | 8 | Remote HTTP rerank; heuristic/noop consumes no permit |
| `rag.admission.dependency-timeout-ms` | 10000 | Online embedding/remote rerank total deadline, including waits/retries |
| `rag.admission.background-embedding-timeout-ms` | 30000 | Background embedding total deadline |

All limits must be positive integers. Async HTTP completion/error/timeout releases request permits idempotently;
blocking providers retain model permits until they actually return, while streaming releases on termination or cancellation.
Model rejection precedes invocation counting and cost reservation. Background identity is captured server-side in the budget;
client metadata cannot bypass online limits. Health, status, history and management reads are excluded.
Managed QA case concurrency within each run is capped by background capacity so default scheduling cannot
overrun its own permits. Other concurrent runs or explicit judges still share that cap and may be rejected;
there is no unbounded queue guarantee.
The ordinary retrieval pool has four workers and 64 queued tasks; saturation is explicit rejection, not empty evidence.
Dependency pools have zero waiting queue. Retrieval submissions capture deadline/workload classification;
expired tasks do not call upstream. Timeout/cancellation stops waiting and attempts interruption, but providers
may ignore it: permits remain held until actual work ends. Embedding branch diagnostics retain
`DEPENDENCY_TIMEOUT`, `DEPENDENCY_CANCELLED`, `EMBEDDING_CAPACITY`; empty results are not success.
Remote rerank errors retain configured heuristic/original fallback. Disabling admission does not disable deadlines
or physical thread bounds. `rag.dependency.calls` is tagged by kind/outcome only.
Low-cardinality `rag.admission.active` and `rag.admission.rejected` add `embedding|backgroundEmbedding|rerank`
to existing kinds, never principal. Database Budget Reservation still enforces cost limits.
No data migration is needed for this batch.

## Configuration Inheritance

Starter module users only need to configure:
1. Datasource (`spring.datasource.*`)
2. LLM provider (`spring.ai.openai.*` or `spring.ai.anthropic.*` + `app.llm.provider`)
3. Embedding model (`rag.embedding.*`)

All other configuration items have sensible defaults, override as needed.

The Starter auto-configures the complete Core Bean Graph by default; an external
consumer does not need to scan `com.springairag`. `general.rag.enabled=false` remains
the complete disable boundary. The default value of
`rag.openai-compatibility.enabled` is unchanged. Use
`scripts/verify-openai-sdk-e2e.sh` for the external `/v1` client contract; do not
infer service readiness from WebUI availability. The 2026-11-04 end-to-end SDK and
exposure audit decision, plus the controlled enablement gate, are in
[OpenAI compatibility readiness](openai-compatibility-readiness.md) §11.

## Multi-tenancy Configuration (WP5)

Tenant run mode is controlled by `rag.tenant.mode`, defaulting to `SINGLE`; no
configuration is required to keep current single-tenant behavior.

```yaml
rag:
  tenant:
    mode: SINGLE   # or STRICT
```

| Mode | Behavior |
|---|---|
| `SINGLE` (default) | Every request resolves to the `default` tenant; `tenant_id` is still written and the same SQL/task path is used; RLS and the verifier are off; startup fails closed if any credential row has `tenant_id != 'default'`. |
| `STRICT` | Tenants resolve from credential binding; RLS `ENABLE+FORCE`; startup runs the full `TenantRlsVerifier` (three roles / RLS coverage / policy semantics / trigger function bodies / zero rows without GUC). |

**Turning RLS off under `SINGLE` does not mean the deployment is multi-tenant.**
`SINGLE` only pins every request to the same `default` tenant (the compatibility
base): there is no row-level isolation on the data plane, `tenant_id` is an
ordinary column rather than a security boundary, and a direct SQL write that
bypasses the application path is not blocked. This repository provides
multi-tenant isolation guarantees only under `STRICT`, after the
`TenantRlsVerifier` startup check passes and the application role is confirmed
`NOSUPERUSER NOBYPASSRLS`. Do not claim multi-tenancy before all of that holds.

The request-path three-piece contract applies to both modes:

1. **Checkout RESET**: clear any leftover `app.current_tenant_id` from the previous tenant
   when a connection is handed out.
2. **Session-scoped set_config**: `SELECT set_config('app.current_tenant_id', ?, false)`;
   also effective on the autocommit path (non-transactional `JdbcTemplate.update`), not
   relying on `SET LOCAL`.
3. **Return RESET**: clear the GUC again before the connection goes back to the pool;
   physical-connection hygiene is provided by the Hikari `connection-init-sql` /
   `data-source-properties.options` (a second layer, never a replacement for checkout).

Before the first tenant-scoped read, a GUC read-back assertion compares
`current_setting('app.current_tenant_id', true)` with the current context; a mismatch
rejects the connection immediately (fail-closed), turning "zero rows does not mean
success" into an enforceable guard.

The `X-Tenant-Id` header is never used for tenant resolution (dev debug tooling only and
never privilege-escalating). Resolution order: trusted host resolver (not provided in
this release) → credential-bound `tenant_id` → single-tenant `default`. An unbound
credential or a non-`ACTIVE` tenant fails closed and never falls back to `default`.

Related static gates: `scripts/verify-multi-tenancy-rls.sh` (WP3) and
`scripts/verify-multi-tenancy-guc.sh` (WP5, GUC three-piece plus the non-transactional
JDBC inventory).

### Tenant lifecycle actor whitelist (WP9)

The whitelist of callers allowed to run platform-side tenant operations
(create / suspend / resume / disable / soft-delete) is configured through
`rag.tenant.lifecycle-actors`; by default only `environment-root` is allowed:

```yaml
rag:
  tenant:
    mode: SINGLE
    lifecycle-actors:
      - environment-root
```

- An actor outside the whitelist gets 403, and **every call is audited** as a capability
  event (actor / target tenant / allowed or not); no tenant-private content is recorded.
- The actor is taken from the authenticated principal identity. A self-declared actor in
  a request header is never accepted.
- The lifecycle endpoints fail closed (403) when the root credential is not configured, so
  that no static or database credential can bypass the platform whitelist and create a
  tenant.
- The lifecycle endpoints are platform-side (`/api/v1/rag/tenants`) and, like the
  credential tables, do not go through business-tenant RLS. No cross-tenant entry point
  exists on the business data plane.

Related static gate: `scripts/verify-multi-tenancy-lifecycle.sh` (WP9).

## MCP Server (Streamable HTTP)

The MCP Server is **disabled by default** and exposes only server-curated read-only retrieval
tools. See [MCP Server](mcp-server.md) for the full contract, authorization semantics, and
verification commands. Key configuration:

```yaml
rag:
  mcp:
    enabled: false                 # also drives spring.ai.mcp.server.enabled
    max-results: 10
    excluded-probe-limit: 100      # bounded excluded_count probe (lower bound)
    max-token-ttl: 15m             # hard cap 60m
```

The endpoint is fixed at `/mcp` with `spring.ai.mcp.server.protocol=STREAMABLE`,
`type=SYNC`, and `tool-callback-converter=false`; the legacy `/sse` transport is not provided.

---

## DDDML Domain Model & PostgreSQL Knowledge Graph

Both subsystems are **disabled by default** (`false`) so existing deployments observe
zero schema, endpoint, or retrieval behavior changes until explicitly enabled.

### DDDML Two-Layer Storage (`rag.domain-model.*`)

| Property | Env Var | Default | Description |
| --- | --- | --- | --- |
| `rag.domain-model.enabled` | `RAG_DOMAIN_MODEL_ENABLED` | `false` | Registers `POST /api/v1/rag/domain-models/dddml/sync` and `POST /api/v1/rag/domain-models/dddml/delete-by-file` |
| `rag.domain-model.max-yaml-bytes` | `RAG_DOMAIN_MODEL_MAX_YAML_BYTES` | `524288` | Maximum raw DDDML YAML payload size per request (512 KiB) |
| `rag.domain-model.max-nesting-depth` | `RAG_DOMAIN_MODEL_MAX_NESTING_DEPTH` | `32` | Maximum YAML nesting depth (JSON-compatible subset only; anchors/aliases/merge keys/custom tags are rejected fail-closed) |
| `rag.domain-model.max-units-per-file` | `RAG_DOMAIN_MODEL_MAX_UNITS_PER_FILE` | `500` | Upper bound on decomposed Layer-2 units per DDDML file |

### PostgreSQL Knowledge Graph (`rag.kg.*`)

| Property | Env Var | Default | Description |
| --- | --- | --- | --- |
| `rag.kg.enabled` | `RAG_KG_ENABLED` | `false` | Enables PostgreSQL adjacency-list graph projection and third-channel graph retrieval |
| `rag.kg.retrieval.weight` | `RAG_KG_RETRIEVAL_WEIGHT` | `0.0` | Graph channel weight in 3-channel Reciprocal Rank Fusion (vector + fulltext + graph) |
| `rag.kg.retrieval.max-hops` | `RAG_KG_RETRIEVAL_MAX_HOPS` | `2` | Maximum recursive CTE traversal depth (`1` or `2`) |
| `rag.kg.retrieval.seed-limit` | `RAG_KG_RETRIEVAL_SEED_LIMIT` | `8` | Maximum seed terms matched against entity names/aliases per query |
| `rag.kg.retrieval.degree-cap` | `RAG_KG_RETRIEVAL_DEGREE_CAP` | `12` | Per-frontier-node edge fan-out cap during traversal |
| `rag.kg.retrieval.max-nodes` | `RAG_KG_RETRIEVAL_MAX_NODES` | `64` | Maximum visited entity nodes per expansion query |
| `rag.kg.retrieval.max-evidence` | `RAG_KG_RETRIEVAL_MAX_EVIDENCE` | `20` | Maximum evidence document/chunk references returned per expansion |
| `rag.kg.retrieval.deadline-ms` | `RAG_KG_RETRIEVAL_DEADLINE_MS` | `150` | Statement timeout guardrail for graph expansion queries (ms) |
| `rag.kg.worker.enabled` | `RAG_KG_WORKER_ENABLED` | `false` | Enables background lease-based `rag_kg_extraction_job` worker (CAS claim, no `FOR UPDATE`) |
| `rag.kg.worker.poll-interval-ms` | `RAG_KG_WORKER_POLL_INTERVAL_MS` | `5000` | Polling interval for `KgProjectionJobWorker` (ms) |
| `rag.kg.worker.batch-size` | `RAG_KG_WORKER_BATCH_SIZE` | `10` | Maximum jobs claimed per worker tick |
| `rag.kg.worker.lease-seconds` | `RAG_KG_WORKER_LEASE_SECONDS` | `120` | Lease duration for claimed KG projection jobs (seconds) |
| `rag.kg.worker.max-attempts` | `RAG_KG_WORKER_MAX_ATTEMPTS` | `5` | Maximum retry attempts before marking a job `FAILED` |
