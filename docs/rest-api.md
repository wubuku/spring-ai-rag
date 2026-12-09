# REST API Reference

Budget safety preserves routes, envelopes and SSE ordering; unknown prices under cost caps use the
existing503 error, and exhausted limits retain429. See [settlement compatibility](budget-settlement-safety.md#3-automatic-migration-and-compatibility).

Optional `answerRequirements` / `rag.answer_requirements`:
[request/response, idempotency, and streaming compatibility §3](candidate-isolation-answer-contract.md#3-request-level-answer-contracts).

See [upstream failures and client recovery](upstream-client-recovery.md) for additive error details and answer outcomes.

Additive capabilities: [trustworthy assertions, active diagnostics and offline quality admission](trustworthy-evaluation-admission.md); existing API contracts and ordinary Chat evaluation costs are unchanged.

📖 [English](rest-api.md) · 📖 [中文](rest-api-zh-CN.md)

> Swagger UI available at `/swagger-ui.html` after startup.
>
> Main base path: `/api/v1/rag`. The disabled-by-default OpenAI compatibility
> preview uses `/v1`.

**What this document is.** A reference with editorial judgement in it, not an
exhaustive index — `/swagger-ui.html` is the complete list, generated from the
running application. Batch 934 measured the gap: roughly 177 mounted routes
against 112 endpoints named in headings here. Those 65 are a choice, not debt,
and no allowlist of them exists.

**What is enforced.** The direction that *is* checked is the one that can lie to
somebody: **every endpoint named in a heading below is served by the application.**
`DocumentedRouteContract` in `OpenApiContractTest` reads these headings and
compares them against the runtime spec, in both languages, and a documented
endpoint that 404s fails the build — a caller who read it will have built against
it. The reference can stay selective about what it covers; it cannot promise
something that does not exist.

---

## General

### Authentication

Send credentials in a header:

```
Authorization: Bearer your-api-key
X-API-Key: your-api-key
```

Providing both headers with different values returns `401`.

Setting `RAG_ROOT_API_KEY` enables standalone-service root mode:

- Every `/api/**` request automatically requires the environment root or a
  valid database business key.
- Query credentials (`?apiKey=`) return `401`; SSE uses `fetch` with a header.
- The environment root can use the RAG data plane and manage API keys.
- Database NORMAL business keys have either read-only `RAG_READ` or full
  `RAG_READ + RAG_WRITE` principal capabilities, but still receive `403` from
  `/api-keys` management endpoints.
- Legacy `rag.security.api-key` does not participate in root-mode
  authentication.

Without a root credential, legacy behavior remains. Setting
`rag.security.enabled=true` accepts the headers above and continues to support
`?apiKey=` with the existing database ADMIN/NORMAL and static-key semantics.

### Pagination and ordering contract

List, history and log endpoints share one contract (parameter clamping lives in
`PaginationSupport`):

- **Two styles, never mixed**: nested-resource lists (documents, collections,
  collection documents) use `offset` + `limit`; every other paged endpoint uses
  `page` + `size`.
- **Clamping**: negative `offset`/`page` becomes `0`; `limit`/`size` below `1`
  becomes `1`, and anything above the global cap is truncated (default cap
  **200**). `limit=100000` can never pull the whole table into memory.
- **Offsets align to page boundaries**: `offset` is aligned by `limit` and the
  response echoes the offset that actually took effect. For example
  `offset=25&limit=20` really starts at row 20 and reports `offset=20`, so
  "page 2" can never repeat page 1's contents.
- **Out-of-range is empty**: an `offset`/`page` beyond the total returns an empty
  list with the real `totalElements`; it never errors and never wraps back to
  page 1.
- **Stable total order**: every newest-first endpoint sorts by
  `createdAt DESC, id DESC` (or its business timestamp plus primary key) as a
  tie-break, so equal timestamps cannot swap places between requests. SQL
  endpoints spell out `ORDER BY ..., id DESC` too.
- **Hard caps on exports/history**: chat export is capped at 5000 records, alert
  history at 1000, and a single file-tree directory at 1000 entries. Callers that
  need more must page; `limit=0` does not mean "everything".

New list endpoints must be registered with their pagination mode and sort
evidence in [`scripts/testdata/list-endpoints.json`](../scripts/testdata/list-endpoints.json);
`scripts/verify-list-endpoint-pagination.mjs` re-checks controller sources and
fails on an unregistered endpoint or missing evidence.

### Write-endpoint idempotency registry

Every **POST / PUT / PATCH / DELETE** endpoint—including read-only search POSTs—is
registered in [`scripts/testdata/write-endpoints.json`](../scripts/testdata/write-endpoints.json)
with its duplicate-submission semantics. This is executable, not documentation-only:
`scripts/verify-write-endpoint-idempotency.mjs` extracts 118 write endpoints (including
the demo chat endpoints under `demos/`) from controller sources and checks each entry's
classification, conflict semantics, duplicate outcome, and source evidence. A new
unregistered write endpoint, a stale entry, a vanished evidence token, or a source that
declares `Idempotency-Key` but is registered as read-only fails the gate.

| Classification | Count | Duplicate-submission semantics |
|---|---|---|
| `header-key` | 13 | Supports `Idempotency-Key`; same key + same request replays, same key + different request `409 IDEMPOTENCY_KEY_REUSED`; a concurrent duplicate may get `409` (Collection write-slot CAS or same-key in progress) and replays on retry with the same key |
| `unique-key` | 16 | Business unique constraint or idempotent upsert converges to one row |
| `cas` | 9 | `expectedDocumentRevision` / `sourceRevision` conditional write; loser gets `409` |
| `state-guard` | 41 | State machine / terminal guard returns current state or `409`; no repeated side effect |
| `read-only` | 10 | No business row; at most repeated reads or model billing |
| `caller-responsibility` | 29 | Non-idempotent; may create a row or bill twice; the contract assigns dedupe to the caller |

Of these, 19 endpoints **may** create duplicate records (imports, evaluation history,
experiment results, alert events, feedback, immediate rotation, chat history, etc.),
and 32 **may**
call the model/embedding provider twice (search, compare, evaluation, PDF-to-RAG,
embedding, chat, etc.); those entries must state the caller responsibility. `Idempotency-Key`
is **optional** on chat, document create, batch create, upload, and collection create:
with a key the request replays; a concurrent duplicate may get `409` (Collection
write-slot CAS or same-key in progress) and replays on retry with the same key;
without one, a duplicate submission calls the model again.

Real PostgreSQL concurrency is verified by
[`scripts/verify-concurrency-idempotency.py`](../scripts/verify-concurrency-idempotency.py),
covering concurrent same-key Collection creation, same-key Document creation, and
same-external-identity JSON upserts—not just source inspection. See the
[concurrency and idempotency acceptance guide](testing-guide.md).

### API route policy and default denial

Protected `/api/*` and `/v1/*` routes build a route-policy registry from the real Spring MVC
`RequestMappingHandlerMapping` during Servlet application startup. A Controller class can
declare a default `METHOD_DEFAULT`, `READ`, `WRITE`, or `MANAGEMENT` policy, and a method-level
declaration can override the class default. New or versioned routes therefore do not require a
second copied path list in the security filter.

- Startup self-check rejects a protected handler without `@ApiRoutePolicy` and rejects
  conflicting policies for the same method/path. The application fails before readiness rather
  than exposing an omission to live traffic.
- For a registered data-plane route, a database NORMAL key receives the capability required by
  the registry: `RAG_READ` or `RAG_WRITE`. Read-only POST routes such as Search, Chat, model
  comparison, and read-only evaluation are explicitly declared as `READ`.
- If a database NORMAL key reaches `/api/*` or `/v1/*` without a registered route, the service
  returns `403` with `ROUTE_NOT_DECLARED`. Existing authorization semantics remain unchanged for
  root, ADMIN, legacy static keys, authentication-disabled paths, and management routes.
- This adds no configuration property, HTTP request/success-response field, or database
  migration. It is enabled by default as a startup and request-security contract. See
  [`ApiRoutePolicyRegistry`](../spring-ai-rag-core/src/main/java/com/springairag/core/security/ApiRoutePolicyRegistry.java)
  and [`ApiCapabilityFilterRoutePolicyTest`](../spring-ai-rag-core/src/test/java/com/springairag/core/filter/ApiCapabilityFilterRoutePolicyTest.java)
  for the implementation and focused regression coverage.

#### `GET /api/v1/rag/auth/me`

Returns the current principal and capabilities. The WebUI uses this endpoint to
confirm that the submitted credential is the environment root:

```json
{
  "principalType": "ENVIRONMENT_ROOT",
  "principalId": "environment-root",
  "rootMode": true,
  "capabilities": ["RAG_READ", "RAG_WRITE", "API_KEY_MANAGE"],
  "principalRole": null,
  "collectionAccessMode": "UNRESTRICTED",
  "allowedCollectionKeys": null,
  "tenantId": "default",
  "tenantMode": "SINGLE",
  "tenantStatus": "ACTIVE"
}
```

Example for a restricted database business key:

```json
{
  "principalType": "DATABASE_API_KEY",
  "principalId": "rag_p_service",
  "rootMode": true,
  "capabilities": ["RAG_READ", "RAG_WRITE"],
  "credentialId": "rag_k_current",
  "credentialVersion": 2,
  "policyVersion": 3,
  "principalRole": "NORMAL",
  "collectionAccessMode": "RESTRICTED",
  "allowedCollectionKeys": ["customer-42:records:v1"],
  "tenantId": "acme",
  "tenantMode": "STRICT",
  "tenantStatus": "ACTIVE"
}
```

`principalRole` applies only to database principals; environment root and
legacy static principals return `null`. `collectionAccessMode` reflects the
current request principal's effective authorization: `RESTRICTED` returns its
complete stable-key allow-list, while `UNRESTRICTED` returns
`allowedCollectionKeys=null`. A legacy `ADMIN` is reported as unrestricted
even if its row retains allowed IDs.

`rootMode=true` only says the server has an environment root configured; it
does not mean the current credential is root. Callers must inspect
`principalType` first. If ACL references cannot be mapped completely, the
endpoint returns `503` instead of a partial allow-list. A database business
key cannot inspect another principal, and the WebUI refuses to unlock the
management console with one. Responses include `Cache-Control: no-store`.
See the [Business Service Integration Guide](business-client-integration.md)
for production binding and rotation.

`tenantId` / `tenantMode` / `tenantStatus` are the **read-only** tenant-context
fields added by WP9: `tenantId` is the tenant bound to the credential (root and
legacy static report `default`), `tenantMode` is the run mode (`SINGLE` /
`STRICT`), and `tenantStatus` is the bound tenant's status (`ACTIVE` /
`SUSPENDED` / `DISABLED`; a missing or soft-deleted tenant reports `DISABLED`,
fail-closed). The WebUI only displays them; there is no tenant switcher and no
invite code.

#### Tenant lifecycle endpoints (WP9, platform side)

The endpoints below are platform-side. Only an actor that has a configured
environment root credential, has passed root authentication, and is listed in
`rag.tenant.lifecycle-actors` may call them; when the root credential is not
configured they return 403 as well. Every call is audited as a capability event
(actor / target tenant / allowed or not).

| Endpoint | Semantics | Success | Conflict | Other |
|---|---|---|---|---|
| `POST /api/v1/rag/tenants` | Create a tenant (tenant row + initial principal, **single transaction**) | `201` | `409` (already exists / SINGLE rejects non-default) | `400` invalid `tenant_id`; `403` non-root or actor outside the whitelist |
| `POST /api/v1/rag/tenants/{tenantId}/suspend` | `ACTIVE → SUSPENDED` | `200` | `409` illegal state transition | `404` tenant missing or soft-deleted |
| `POST /api/v1/rag/tenants/{tenantId}/resume` | `SUSPENDED → ACTIVE` | `200` | `409` illegal state transition | `404` same as above |
| `POST /api/v1/rag/tenants/{tenantId}/disable` | `ACTIVE → DISABLED` (terminal) | `200` | `409` illegal state transition | `404` same as above |
| `DELETE /api/v1/rag/tenants/{tenantId}` | Soft-delete marker (idempotent, never physical) | `200` | — | `403` non-root |
| `GET /api/v1/rag/tenants/{tenantId}` | Minimal identity projection (`tenantId` + `status`) | `200` | — | `404` same as above |

`tenantId` must match `^[a-z0-9][a-z0-9_-]{0,63}$`. The state machine only
tightens: `DISABLED` is terminal, and `SUSPENDED` must be resumed before it can
be disabled. In `SINGLE` mode, creating a non-`default` tenant returns `409`
and records a `REJECT` audit entry (the same contract as `TenantModeGuard`).

```json
{
  "tenantId": "acme",
  "status": "ACTIVE"
}
```

#### `GET /api/v1/rag/integration-capabilities`

Returns a versioned, low-sensitivity integration contract projected for the
current caller. When authentication is enabled, the endpoint requires a valid
credential, but a database NORMAL principal does not need an additional
`RAG_READ` capability merely to discover its contract. Responses include
`Cache-Control: no-store`.

```json
{
  "protocol": {
    "name": "spring-ai-rag-integration",
    "version": "1.1",
    "apiVersion": "1.0.0"
  },
  "principal": {
    "principalType": "DATABASE_API_KEY",
    "principalRole": "NORMAL",
    "capabilities": ["RAG_READ"],
    "collectionAccessMode": "RESTRICTED",
    "allowedCollectionKeys": ["customer-42:records:v1"]
  },
  "features": {
    "provisioning": {
      "idempotencyKey": true,
      "replayReturnsSecret": false,
      "rawCredentialShownOnce": true,
      "collectionCreateIdempotencyKey": true
    },
    "dataPlane": {
      "collectionKey": true,
      "jsonRecords": {
        "upsert": true,
        "search": true,
        "payloadContains": true,
        "revisionCas": true,
        "exactReplay": true,
        "tombstoneRestore": true
      },
      "embedding": {
        "asyncPolicy": true,
        "readinessEndpoint": true
      },
      "bindingPreflight": true
    },
    "optional": {
      "documentSyncRuns": false,
      "documentSyncRunItemReceipts": false,
      "openAiCompatibility": false,
      "integrationObservability": true,
      "collectionPurge": false,
      "embeddingProfileRouting": true,
      "embeddingProfileOperations": true
    },
    "credentialRotation": {
      "immediate": true,
      "staged": true,
      "cancel": true,
      "idempotencyKeyRequired": true,
      "defaultOverlapSeconds": 900,
      "maxOverlapSeconds": 3600,
      "replayReturnsSecret": false,
      "operationRetentionDays": 400
    }
  },
  "limits": {
    "maxCollectionKeysPerPrincipal": 100,
    "collectionKeyMaxLength": 128,
    "sourceNamespaceMaxLength": 128,
    "externalIdMaxLength": 255,
    "sourceRevisionMaxLength": 255,
    "structuredRecords": {
      "maxJsonbPayloadBytes": 1048576,
      "maxRetrievalTextChars": 10000,
      "maxBatchItems": 20,
      "maxBatchPayloadBytes": 10485760,
      "maxSearchResults": 20,
      "maxPayloadFilterBytes": 16384,
      "maxPayloadFilterDepth": 8
    },
    "syncRuns": {
      "maxBatchItems": 100,
      "maxItemReceiptPageItems": 200,
      "maxRunListPageItems": 100
    },
    "observability": {
      "retentionDays": 90,
      "maxQueryRangeDays": 31,
      "maxCollectionBreakdownItems": 100
    },
    "collectionPurge": {
      "maxDocuments": 10000,
      "maxEmbeddings": 100000,
      "maxVersions": 100000,
      "maxDerivedRows": 250000,
      "maxAffectedChatSessions": 1000,
      "maxChatRows": 50000
    }
  }
}
```

The response intentionally omits credential/principal IDs, provider settings,
database details, and secrets. Runtime feature flags and configurable
structured-record/observability limits are reflected directly; fixed Sync Run
limits come from the same constants used by request validation.
If a restricted ACL cannot be mapped completely to stable Collection keys, the
endpoint returns `503 SERVICE_UNAVAILABLE` rather than publishing a partial
contract. Use this endpoint to select supported client behavior, then use
`/auth/me` and Collection probes to verify the exact deployment binding.

`features.optional.collectionPurge` is caller-aware. It is `true` only when
the service flag is enabled and the current identity is the environment root,
a database `ADMIN`, or an explicitly allowed auth-disabled direct-loopback
caller. Database `NORMAL`, legacy static, and ordinary remote anonymous callers
always see `false`. The published limits support early sizing, but do not
replace preview-time conflict and reference-integrity checks.

`features.optional.embeddingProfileRouting` indicates that Collection writes
and retrievals route through the Profile bound to that Collection;
`embeddingProfileOperations` indicates that the Collection Profile-switch and
Operation-receipt endpoints below are available. Neither flag advertises
asynchronous Collection Purge.

### Durable Collection Embedding Profile Switch

`POST /api/v1/rag/collections/by-key/embedding-profile/operations` accepts a
long-running Profile switch. The request requires `Idempotency-Key` and uses
the current Collection `version` for optimistic concurrency:

```http
POST /api/v1/rag/collections/by-key/embedding-profile/operations
Idempotency-Key: client-generated-operation-key
Content-Type: application/json

{"collectionKey":"customer-42:records:v1","targetProfileKey":"bge-m3-1024","expectedCollectionVersion":12}
```

The first accepted request returns `202 Accepted`, `Location`, and an
Operation receipt. Replaying the same owner, key, operation kind, Collection,
and request returns the same Operation; reusing the key for different input
returns `409 IDEMPOTENCY_KEY_REUSED`. Collection ACL is enforced and the target
Profile must be registered and enabled. Selecting the current Profile returns
`409 LONG_RUNNING_OPERATION_STATE_CONFLICT`. Acceptance does not mean
re-embedding or the Profile switch has completed.
Exhausted owner or global Operation capacity returns
`429 LONG_RUNNING_OPERATION_CAPACITY_EXCEEDED` with `Retry-After: 5` seconds as
a suggested delay; this does not guarantee capacity will be available then.

The receipt includes `operationId`, `operationKind`, `status`, redacted
`progress`, `statusUrl`, `resultUrl`, and timestamps. Status is one of
`QUEUED`, `RUNNING`, `RETRY_WAIT`, `SUCCEEDED`, `CANCELLED`, `STALE`, or
`DEGRADED`; `failure` exposes a stable error code only, never exception text
or document content. Poll the supplied URLs:

| Method and path | Purpose | Success |
|---|---|---|
| `GET /api/v1/rag/operations/{operationId}` | Read Operation status and progress | `200` |
| `GET /api/v1/rag/operations/{operationId}/result` | Read a completed result | `200` |
| `POST /api/v1/rag/operations/{operationId}/cancel` | Request cooperative cancellation | `202` |
| `POST /api/v1/rag/operations/{operationId}/retry` | Retry `DEGRADED` or due `RETRY_WAIT` | `202` |

An Operation is visible only to its creator, and current Collection access is
checked again; missing and unauthorized resources are not disclosed. A result
that is not ready returns `409 LONG_RUNNING_OPERATION_RESULT_NOT_READY`; an
expired result returns `410 LONG_RUNNING_OPERATION_RESULT_EXPIRED`. Only
recoverable states can be retried, and terminal states cannot be cancelled.
Profile-switch cancellation is cooperative: the service stops dispatching new
child work and waits for work owned by this Operation to quiesce safely. It does
not roll back safely generated target-Profile derivations, and it never switches
the Collection to the target Profile. Existing per-document Processing Run
and Embedding Job APIs and state semantics remain unchanged.

#### `GET /api/v1/rag/integration-observability`

Returns bounded, best-effort UTC rollups for the stable external-integration
operations published by the service. It requires `RAG_READ` for a database
NORMAL principal and always returns `Cache-Control: no-store`.

Query parameters:

| Parameter | Default | Contract |
|---|---|---|
| `from` | 24 hours before `to` | Inclusive ISO-8601 instant |
| `to` | Current time | Exclusive ISO-8601 instant |
| `bucket` | `HOUR` | `HOUR` or `DAY` |
| `operation` | All supported operations | `IntegrationOperation` enum value |
| `collectionKey` | All currently authorized Collections | Active Collection key |
| `principalId` | Current principal, or all for a management caller | Root/ADMIN only |

The configured query window is bounded to 31 days by default. A database
NORMAL principal can query only its own stable principal and current
Collection authorization. Root and database ADMIN callers can query globally
or select one database principal. Legacy static and anonymous identities are
denied; auth-disabled local mode provides only the local global view. Invalid
input returns `400`, unauthorized scope returns `403`, and disabled or
unresolvable observability returns `503`.

The response contains total requests, average/max duration, histogram-derived
P50/P95 upper bounds, status and operation breakdowns, authorized Collection
contributions, and an hourly/daily timeline. A request total is counted once;
Collection contributions describe authorized participation and must not be
summed as request totals. `completeness.mode=BEST_EFFORT` and
`currentInstanceDropped` make the non-billing boundary explicit.

V54 stores only UTC hourly aggregates in `rag_api_operation_hourly` and
`rag_api_collection_operation_hourly`. It does not store request/response
bodies, queries, payloads, external IDs, credentials, dynamic URLs, or
exception text. Recording uses an asynchronous bounded queue and fails open
for business requests. Micrometer tags are restricted to fixed operation,
status-class, principal-type, result, and drop-reason values; principal IDs
and Collection keys are never metric tags.

For database NORMAL principals, `GET`/`HEAD`/`OPTIONS` and explicit read-only
POST routes (Search, Chat, JSON-record search, model comparison,
non-persisting evaluation, and `/v1/chat/completions`) require `RAG_READ`.
Other `POST`/`PUT`/`PATCH`/`DELETE` requests require `RAG_WRITE` by default.
Missing capabilities return `403` before controller execution and shared-quota
accounting. Native `/api/**` uses `FORBIDDEN`; OpenAI-compatible `/v1/**` uses
`insufficient_permissions`. Environment root, legacy static, database ADMIN,
and auth-disabled compatibility paths are unrestricted.

Database business keys expose `allowedCollectionKeys`; deprecated
`allowedCollectionIds` remains in compatibility responses:

- Omit the scope to grant unrestricted access to all collections.
- A non-empty list limits search, chat, collection, document, upload, and
  PDF-to-RAG paths to those collections.
- Explicit requests for an unknown or unauthorized key return `403`, so a
  restricted caller cannot enumerate Collections.
- Retrieval without an explicit collection filter is constrained to the
  key's allow-list.

### Collection Identity

Collections have two identifiers:

- `id` is the internal database `BIGINT` primary key and foreign key.
- `collectionKey` is the caller-supplied stable external business identifier
  and the preferred API identity.

`collectionKey` is required for create, import, and clone targets. It must
contain 1-128 visible ASCII characters (`U+0021` through `U+007E`), is
case-sensitive, and is stored exactly as supplied. The service does not trim,
normalize, change case, truncate, or generate it. It is globally unique,
immutable after creation, and remains reserved after soft deletion. Callers
without a business naming scheme can generate a UUID locally.

Because keys may contain URL-reserved punctuation, by-key endpoints use query
parameters and callers must URL-encode the value. Deprecated numeric routes
and `collectionId(s)` fields remain available. When both forms are supplied,
they must resolve to the same Collection set; ordering is ignored, but a
mismatch returns `400`.

### Collection Retrieval Scope

Chat and Search accept `collectionScopeMode`:

| Mode | Unrestricted caller | Restricted API key |
|------|---------------------|--------------------|
| `CALLER_VISIBLE` | All retrievable documents, including unassigned documents | Documents inside the key's Collection allow-list |
| `ANY_COLLECTION` | All retrievable documents with `collection_id IS NOT NULL` | Documents inside the key's Collection allow-list; never expands access |
| `SELECTED_COLLECTIONS` | The union of explicitly selected Collections | The selected Collections must be a subset of the allow-list |

Compatibility inference keeps existing clients working:

- Omit the mode and all Collection fields: infer `CALLER_VISIBLE`.
- Omit the mode and send non-empty `collectionKeys` or deprecated
  `collectionIds`: infer `SELECTED_COLLECTIONS`.
- `CALLER_VISIBLE` and `ANY_COLLECTION` reject any present Collection list.
- `SELECTED_COLLECTIONS` requires a non-empty key or ID list.
- Explicit empty Collection lists return `400`.
- At most 100 Collection identities and 1000 `documentIds` may be supplied.
- If keys and IDs are both present, they must identify the same set.
- `documentIds` and `documentType`, when used, are intersected with the
  authorized Collection scope.

Unknown unrestricted keys return `404`. For restricted callers, unknown or
unauthorized keys return `403` to avoid leaking Collection existence.
Deprecated unrestricted numeric IDs that do not exist simply match no rows.

Vector, English FTS, pg_jieba, and pg_trgm retrieval apply the effective scope
directly in PostgreSQL with `d.collection_id = ANY (?)`,
`d.collection_id IS NOT NULL`, and optional JDBC `bigint[]` document filters.
They do not expand a Collection into all of its document IDs. Multiple
Collections form one candidate union and compete for the global top-k by
default. Clients can explicitly request `EACH_COLLECTION` coverage selection,
bounded to 20 authorized Collections and 100 results (the result limit must be
at least the selected Collection count). Incomplete branches are reported in
the coverage summary; a failed branch cannot contribute results.

#### External-client best practices

1. New clients should send `collectionScopeMode` explicitly. Compatibility
   inference exists mainly for gradual migration of older clients and should
   not become an implicit business rule in new integrations.
2. Persist and transmit `collectionKey`, not the database `collectionId`.
   Numeric IDs remain only for legacy compatibility and internal diagnosis.
3. Use `SELECTED_COLLECTIONS + collectionKeys` when a user explicitly chooses
   one or more knowledge bases. Use `CALLER_VISIBLE` only when all
   caller-visible content is intended. Use `ANY_COLLECTION` when unassigned
   documents must be excluded without naming specific knowledge bases.
4. Send `collectionKeys` only with `SELECTED_COLLECTIONS`. Do not send an
   explicit empty list. Deduplicate on the client, stay within 100 keys, and
   sort stably for consistent cache keys, logs, and tests.
5. Give each production connector or business service a restricted API key
   with `allowedCollectionKeys`. The request scope expresses the current
   business intent; the API-key allow-list is an independent authorization
   ceiling.
6. Carry the same scope semantics through Chat, SSE Chat, and GET/POST Search.
   Before release, inspect direct retrieval through Search and then validate
   Chat generation so retrieval defects can be separated from LLM behavior.
7. Selected Collections share one global top-k by default, so every Collection
   is not guaranteed to contribute. Request `EACH_COLLECTION` explicitly when
   per-Collection coverage is needed; it is bounded to 20 Collections and 100
   results. GLOBAL keeps its existing semantics.
8. Correct invalid combinations or limits after a `400`. Treat `403` for a
   restricted caller as unauthorized without inferring whether the Collection
   exists. An unrestricted caller receives `404` for an unknown key.

### Rate Limiting

`rag.rate-limit.backend=local` retains the process-local fixed-minute window and
the `ip`, `api-key`, or `user` strategy. It is suitable for one instance only.

`backend=postgresql` requires `strategy=principal`. It counts an authenticated
stable database principal in a PostgreSQL UTC-minute bucket shared by all
instances. A principal-level `requestsPerMinute` policy overrides the global
default, and credential rotation does not reset the bucket. This backend never
uses a raw credential or IP fallback. A quota-store failure returns `503`
(`RATE_LIMIT_STORE_UNAVAILABLE`, or the OpenAI error envelope under `/v1`) and
does not silently fall back to local counters.

**Rate limit response headers (on normal requests):**

| Header | Description |
|--------|-------------|
| `X-RateLimit-Limit` | Max requests per minute |
| `X-RateLimit-Remaining` | Remaining quota in current window |

**Rate limit exceeded response:**

```
HTTP/1.1 429 Too Many Requests
Retry-After: 17
X-RateLimit-Limit: 100
X-RateLimit-Remaining: 0
```

### Error Responses (RFC 7807 Problem Detail)

All error responses follow [RFC 7807](https://datatracker.ietf.org/doc/html/rfc7807) `application/problem+json` format:

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "message content must not be blank",
  "instance": "/api/v1/rag/chat/ask"
}
```

| Field | Description |
|-------|-------------|
| `type` | Problem type URI (defaults to `about:blank`) |
| `title` | HTTP status text |
| `status` | HTTP status code |
| `detail` | Specific error description |
| `instance` | Request path where the error occurred |

Every request returns an `X-Trace-Id` response header for client correlation.
Callers may also send the same header as their correlation ID. Error bodies add
an optional `traceId` field with the same value. This request-level ID is
distinct from the retrieval diagnostic `X-RAG-Retrieval-Trace-Id`.

**Parameter validation errors** (400) merge multiple field errors:

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "message: must not be blank; sessionId: must not be blank",
  "instance": "/api/v1/rag/chat/ask"
}
```

#### Unified Error Contract (every exit)

Native errors have exactly one envelope: `ErrorResponse`. Filter short circuits
(401/403/429/503), exception handlers, and the container-level `/error` that runs
without any advice must all produce the same field set: `type`, `title`, `status`,
`detail`, `instance`, `error`, `message`, `timestamp`, `path`, `traceId`,
`failureClass` (values that were not available are `null`; the fields themselves
are always present).

- **Classification header**: every failed response carries `X-RAG-Failure-Class`,
  including filter and container exits; its value equals the body's `failureClass`.
- **Correlation ID**: the body's `traceId` equals the `X-Trace-Id` response header.
- **Content type**: always `application/problem+json`.
- **5xx scrubbing**: `detail` / `message` lose stack frames, internal fully
  qualified class names, and `Foo.java:42` source locations. 4xx keeps the raw
  description because callers need it to fix the request.
- **OpenAI compatibility entry**: `/v1` keeps the OpenAI error envelope, but
  carries the same classification header and scrubs 5xx the same way; the two
  envelopes never mix.

Executable gate: `node scripts/verify-error-response-contract.mjs` censuses every
error exit in source (rules R1–R5); the live-process acceptance run is documented
in [testing-guide.md](testing-guide.md).

#### Failure codes for dependency saturation and upload boundaries

All of these use the same `ErrorResponse` envelope and carry
`X-RAG-Failure-Class`:

| Condition | Status | `error` | `failureClass` | `Retry-After` |
|-----------|--------|---------|----------------|---------------|
| Pool exhaustion / database temporarily unreachable | 503 | `DATABASE_UNAVAILABLE` | `DEPENDENCY_UNAVAILABLE` | `5` |
| Statement cancelled by `statement_timeout` | 504 | `DATABASE_TIMEOUT` | `TIMEOUT` | `1` |
| Single file or whole request over the multipart limit | 413 | `PAYLOAD_TOO_LARGE` | `CLIENT_REQUEST` | none |
| Multipart temp directory full/read-only | 503 | `UPLOAD_STORAGE_UNAVAILABLE` | `DEPENDENCY_UNAVAILABLE` | `5` |
| Malformed multipart (not size/storage) | 400 | `BAD_REQUEST` | `CLIENT_REQUEST` | none |
| Corrupt/encrypted/no-text-layer/fake-extension document | 422 | `DOCUMENT_EXTRACTION_FAILED` | `CLIENT_REQUEST` | none |

Pool exhaustion is **bounded queueing**: at most `DB_CONNECTION_TIMEOUT_MS`
(10 s default), never "read everything then reject" and never an unbounded hang.
An oversize upload is rejected by the container while parsing, so the controller
never receives the file. Measured evidence is in
[capacity-and-scale.md](capacity-and-scale.md#310-saturation-and-degradation-semantics-measured-2026-11).

---

## OpenAI Chat Completions Compatibility Preview

Set `RAG_OPENAI_COMPATIBILITY_ENABLED=true` to register:

- `GET /v1/models`
- `GET /v1/models/{id}`
- `POST /v1/chat/completions`

A model ID is a configured RAG alias such as `rag-default`, representing Chat
mode, memory policy, and a backend candidate chain. An alias never stores a
Collection. Each request supplies retrieval scope through `rag.scope` or
repeated `X-RAG-Collection-Key` headers, then the server intersects that scope
with the current API-key ACL.

```json
{
  "model": "rag-default",
  "messages": [
    {"role": "system", "content": "Ground answers in the knowledge base."},
    {"role": "user", "content": "Find the visual tone guidelines"}
  ],
  "stream": false,
  "rag": {
    "scope": {
      "mode": "SELECTED_COLLECTIONS",
      "coverage_mode": "EACH_COLLECTION",
      "collection_keys": ["brand:guides"]
    },
    "document_ids": [42]
  }
}
```

Collection headers are repeated and are never comma-joined:

```bash
curl http://localhost:8081/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer ${RAG_ROOT_API_KEY}" \
  -H 'X-RAG-Collection-Key: brand:guides' \
  -H 'X-RAG-Collection-Key: brand:faq' \
  -d '{"model":"rag-default","messages":[{"role":"user","content":"Find the visual tone guidelines"}]}'
```

When body and headers are both present, they must identify the same Collection
key set. Omitting both uses `CALLER_VISIBLE`; setting
`RAG_OPENAI_REQUIRE_EXPLICIT_SCOPE=true` makes omission a `400`.
`rag.scope.coverage_mode` defaults to `GLOBAL`. `EACH_COLLECTION` is accepted
only with `rag.mode=KNOWLEDGE` and explicit `mode=SELECTED_COLLECTIONS`. At most
20 Collections may be selected, and effective `maxResults` must be between
the selected count and 100. PLAIN, AGENT, and other scope combinations return
`unsupported_parameter` at `rag.scope.coverage_mode`. OpenAI requests do not
provide maxResults; the configured default is used and raised to the selected
count when necessary.

Current compatibility subset:

- text-only `system`, `developer`, `user`, and `assistant` messages;
- string content or content parts containing only `{type:"text", text:"..."}`;
- `n=1`, with both `stream=false` and `stream=true`;
- `temperature`, `top_p`, token limits, tools/functions, logprobs, structured
  output, and `stream_options` are not supported and return explicit OpenAI
  error envelopes instead of being ignored;
- unknown aliases return `404 model_not_found`.

### Lenient parameter mode (LENIENT)

`STRICT` (the default) keeps the fail-closed behavior above. Setting
`RAG_OPENAI_COMPATIBILITY_PARAMETER_MODE=LENIENT` allows exposing the RAG service as
an OpenAI-compatible LLM provider for pure-chat or tool-declaring external clients:

- `stream_options` is accepted only as `{"include_usage": true|false}`. With
  `stream=true` and `include_usage=true`, a standard usage chunk is emitted before
  `data: [DONE]` with `choices=[]` and
  `usage={prompt_tokens,completion_tokens,total_tokens}`.
- `temperature ∈ [0,2]`, `top_p ∈ (0,1]`, `max_tokens > 0`, and
  `max_completion_tokens > 0` are validated first; invalid values return
  `400 invalid_value`. Valid values are **controlled-ignored**: no model sampling
  semantics are fabricated.
- Ignorable standard fields: `presence_penalty`, `frequency_penalty`, `stop`,
  `seed`, `user`, `store`, `metadata`, `service_tier`, `reasoning_effort`,
  `logprobs`, `top_logprobs`, and `message.name`.
- Opt-in `RAG_OPENAI_COMPATIBILITY_IGNORE_CLIENT_TOOLS=true` (active only under
  `LENIENT`, default `false`): allows external agent/IDE clients that always attach
  `tools`, `tool_choice`, `functions`, `function_call`, or `parallel_tool_calls`
  to connect directly; those tool-declaration fields are controlled-ignored and
  reported in `X-RAG-Ignored-Parameters` without fabricating tool calls. Under
  `STRICT` or when disabled, they continue to return `400 unsupported_parameter`.
- Live token-by-token streaming: `KNOWLEDGE` mode buffers the full answer before
  evidence safety gating by default; setting
  `RAG_CHAT_KNOWLEDGE_DEFER_STREAMING_FOR_EVIDENCE_SAFETY=false` passes upstream
  chunks through live for unkeyed `stream=true` requests (without duplicating the
  full answer at completion), while still emitting `rag.evidenceAssessment`,
  `rag.sources`, `rag.citationRegistry`, and `usage` on the finish/usage chunks.
- Ignored fields are returned in sorted order in the `X-RAG-Ignored-Parameters`
  response header (comma-separated) for streaming, non-streaming, and keyed replay.
- **Both modes continue to fail closed with 400** for `response_format`, `n != 1`,
  `role=tool` / `tool_calls`, non-text multimodal content parts, unknown `rag.*`
  fields, and other undeclared top-level fields (so typos are not silently swallowed).
- The `Idempotency-Key` fingerprint covers only inputs that change execution or
  response shape: ignored parameters do not affect it, while
  `include_usage=true` does, keeping replay stable.

`/v1` currently exposes no client-controlled session ID. Distinct requests use
distinct internal sessions by default, so multi-turn callers should resend the complete
`messages` list on every request. Even when an alias selects `SERVER` memory, it is not
an externally stable, client-addressable cross-request conversation contract.

An optional `Idempotency-Key` header reuses a durable Chat turn. Exact replay returns a
stable completion result and is identified by `X-RAG-Turn-Id` and
`X-RAG-Idempotent-Replay`. With this header, `stream=true` completes and persists the
turn before emitting snapshot SSE. Callers that require live token-by-token first-byte
latency should not use the idempotency header on that request. See
[Durable Chat turn idempotency](#durable-chat-turn-idempotency) for the complete
reliability contract.

Non-streaming requests return `chat.completion`. Streaming returns standard
`data: <chunk>` records followed by `data: [DONE]`; project-specific event names
are not exposed on this protocol. Authentication, rate-limit, and runtime errors use the same
`{"error":{"message","type","param","code"}}` envelope.

### Additive `rag` response extension

When the execution result has RAG evidence that can be exposed to the caller, a
non-streaming JSON response may add a top-level `rag` object. Existing clients
can continue reading only `id`, `object`, `created`, `model`, `choices`, and
`usage`. Example:

```json
{
  "id": "chatcmpl-rag-example",
  "object": "chat.completion",
  "created": 1760000000,
  "model": "rag-default",
  "choices": [{"index": 0, "message": {"role": "assistant", "content": "..."}, "finish_reason": "stop"}],
  "rag": {
    "traceId": "trace-example",
    "evidenceAssessment": {"status": "SUPPORTED", "reasonCode": "citation_supported"},
    "sources": [{
      "citationId": "S1",
      "sourceHandle": "src-example",
      "documentId": "42",
      "chunkIndex": 0,
      "title": "Visual tone guidelines",
      "collectionKey": "brand:guides"
    }],
    "citationRegistry": {"S1": {"sourceHandle": "src-example"}},
    "collectionCoverage": {
      "mode": "EACH_COLLECTION",
      "requestedCount": 1,
      "returnedCount": 1,
      "missingCount": 0,
      "missingCollectionIds": [],
      "incompleteCollectionIds": [],
      "degraded": false,
      "degradationReasons": [],
      "perCollectionResultCounts": {"42": 1}
    }
  }
}
```

`rag.sources` uses the dedicated privacy-safe `OpenAiRagSource` projection. It
contains only authorized sources actually exposed in the final result, with
identity, ranking, and file-level fields; it omits `chunkText` and arbitrary
`metadata`. Use the Native API for full source text. The extension does not run
retrieval or the model a second time; JSON, ordinary SSE, and keyed replay
project the same execution result. `collectionCoverage` appears only for
explicit `EACH_COLLECTION`, summarizes final authorized Collection-scoped
results, and contains no query text, document text, or credentials.

With `stream=true`, `rag` appears only on the final chunk carrying
`finish_reason`. The existing role, content, finish, and `data: [DONE]` order is
unchanged and no private SSE event is added. Standard OpenAI SDKs should ignore
the unknown additive top-level field.

This endpoint is disabled by default and is a controlled-network preview. See
[OpenAI compatibility readiness](openai-compatibility-readiness.md) for public
and multi-instance production boundaries.

### Evidence Snapshots and Capacity Errors

Database Search results, Native Chat `sources`, and OpenAI `rag.sources` add a nullable
`evidenceSnapshot`: `documentRevision`, `contentHash`, `collectionId`, `indexKind`,
`embeddingProfileId`, `generation`, `chunkerVersion`, and `evidenceDigest`.
`indexKind` is `VECTOR` or `KEYWORD`; keyword evidence has no embedding profile ID.
The digest is SHA-256 over the complete final evidence text in UTF-8, not the 2000-character
`chunkText` display preview. Context expansion may switch to KEYWORD derivation identity.
Old history, static knowledge, and legacy custom retrievers may omit snapshots; absence does
not imply the current revision or a pinned-evidence guarantee.

Document and derivation identity are collected in the retrieval SQL and revalidated after
generation and inside durable/history commit. Updates, disablement, deletion, ownership changes,
or derivation generation changes cause `409 EVIDENCE_SNAPSHOT_CONFLICT`, without automatic model
regeneration or successful history/memory/replay commit. Model usage remains billable under the
existing budget settlement rules. SSE emits an error rather than successful `done`; an OpenAI
protocol terminator must not be interpreted as success. Already emitted text cannot be recalled;
clients should treat it as provisional until a successful terminal event.

Online admission is enabled by default. Excess Native Chat/Search and OpenAI completion work
receives `429 TOO_MANY_REQUESTS` and `Retry-After: 1` in the existing respective error envelopes.
This is per-instance concurrency protection, not exhausted account balance; retry with backoff.
Embedding has separate online/background capacity and remote rerank its own pool, with default total deadlines.
Existing degradation contracts remain: vector failure may retain full-text results; compatible Search HTTP 200 may
contain empty/partial results and is not proof of upstream health. Inspect diagnostics via `X-RAG-Retrieval-Trace-Id`.
Remote rerank retains configured fallback, without new required fields or enabling a paid provider.
See [Online Admission](configuration.md#online-admission) for limits, background isolation and metrics.
Only optional response fields and new error conditions are added; URLs, required parameters,
and success envelopes remain compatible. No data migration is required.

## Chat — RAG Q&A

### `POST /api/v1/rag/chat/ask`

Non-streaming Chat, returning one complete answer. The same endpoint supports
three explicit execution modes:

| Mode | Behavior |
|---|---|
| `KNOWLEDGE` | Always runs Spring AI Modular RAG through the project hybrid retriever; default when omitted |
| `AGENT` | Lets a Tool Calling-capable model invoke the authorized `searchKnowledge` tool as needed |
| `PLAIN` | Model + conversation memory only; no knowledge retrieval |

**Request body:**

```json
{
  "message": "What is Spring AI?",
  "sessionId": "session-001",
  "mode": "KNOWLEDGE",
  "domainId": "medical",
  "model": "openrouter/xiaomi/mimo-v2-pro",
  "collectionScopeMode": "SELECTED_COLLECTIONS",
  "collectionKeys": ["medical:guidelines:v3", "medical:drugs:v2"],
  "documentIds": [10, 20],
  "maxResults": 5,
  "useHybridSearch": true,
  "useRerank": true,
  "filters": {
    "metadataContains": { "source": "manual" }
  },
  "metadata": {}
}
```

| Field | Type | Required | Description |
|-------|------|----------|-------------|
| `message` | string | ✅ | Query content (≤10000 chars) |
| `sessionId` | string | | Session ID, maximum 36 characters; generated when omitted |
| `mode` | enum | | `KNOWLEDGE`, `AGENT`, or `PLAIN`; default `KNOWLEDGE` |
| `domainId` | string | | Domain extension ID |
| `model` | string | | Runtime model reference from `GET /rag/models`; omitted uses the default chain |
| `collectionScopeMode` | enum | | `CALLER_VISIBLE`, `ANY_COLLECTION`, or `SELECTED_COLLECTIONS` |
| `collectionCoverageMode` | enum | | `GLOBAL` (default) or `EACH_COLLECTION`; the latter is KNOWLEDGE-only and requires explicit selected scope |
| `collectionKeys` | string[] | | Preferred stable Collection scope |
| `collectionIds` | long[] | | Deprecated numeric compatibility scope |
| `documentIds` | long[] | | Restrict retrieval to these documents; intersects with collections |
| `maxResults` | int | | Number of retrieval results, default 5 |
| `useHybridSearch` | boolean | | Enable vector + full-text retrieval, default true |
| `useRerank` | boolean | | Enable reranking, default true |
| `filters` | object | | Optional JSONB containment; `PLAIN` rejects it with `400` |
| `metadata` | object | | Extended metadata. When enabled, includes protocol-level `citationValidation` |

`citationValidation` parses request-local `[cN]` tokens and legacy `[SN]` tokens. It is not a coverage
score.

`maxResults`, `useHybridSearch`, and `useRerank` are effective execution
overrides for `KNOWLEDGE` and `AGENT`. `PLAIN` rejects these fields and any
Collection/document retrieval scope when explicitly supplied.

`PLAIN` combined with `collectionCoverageMode=EACH_COLLECTION` also returns
HTTP `400 BAD_REQUEST` using the existing problem+json `ErrorResponse`. The
validation runs before idempotency lookup, replay/claim, model invocation, or
SSE response start. PLAIN requests that omit the field or explicitly use
`GLOBAL` preserve their existing behavior.

`AGENT` requires a model whose registry entry has
`capabilities.toolCalling=true` and whose Spring AI adapter exposes tool
options. An explicitly selected incompatible model returns
`MODEL_CAPABILITY_UNSUPPORTED`; default routing skips incompatible candidates.

`domainId` selects an extension only by explicit ID; an unknown ID returns
`UNKNOWN_DOMAIN`. Domain prompts do not inject retrieval context. A legacy
template containing `{context}` remains compatible with `KNOWLEDGE`, but
`AGENT` or `PLAIN` returns `DOMAIN_MODE_UNSUPPORTED` unless the extension
implements `getSystemPromptTemplate(ChatMode)` with safe instructions for that
mode.

**Response:**

```json
{
  "answer": "Spring AI is an AI application framework in the Spring ecosystem...",
  "traceId": "a1b2c3",
  "sessionId": "session-001",
  "mode": "KNOWLEDGE",
  "requestedModel": "openrouter/xiaomi/mimo-v2-pro",
  "resolvedModel": "openrouter/xiaomi/mimo-v2-pro",
  "usage": {
    "promptTokens": 120,
    "completionTokens": 36,
    "totalTokens": 156
  },
  "finishReason": "STOP",
  "evidenceAssessment": {
    "status": "SUPPORTED",
    "retrievalExecuted": true,
    "sourceCount": 1,
    "citedSourceCount": 1,
    "invalidCitationIds": [],
    "contextLimited": false,
    "safeAnswerApplied": false,
    "reasonCode": "citation_supported"
  },
  "sources": [
    {
      "citationId": "S1",
      "sourceHandle": "c1",
      "documentId": "1",
      "chunkIndex": 0,
      "title": "Introduction to Spring AI",
      "score": 0.92,
      "chunkText": "Spring AI provides ChatClient...",
      "collectionKey": "spring-ai:docs",
      "documentType": "PDF"
    }
  ],
  "metadata": {
    "sessionId": "session-001",
    "citationRegistry": {
      "version": 1,
      "handlePrefix": "c",
      "sourceCount": 1,
      "handles": ["c1"]
    },
    "retrievalExecuted": true,
    "retrieval": {
      "retrievalCalls": 3,
      "toolRounds": 0,
      "sourceCount": 1,
      "documentJoin": {
        "inputDocuments": 9,
        "uniqueDocuments": 6,
        "duplicateDocumentsRemoved": 3,
        "scoreReplacements": 2
      }
    }
  },
  "stepMetrics": []
}
```

Source scores are ranking signals for the current query/configuration, not
probabilities or percentages. `PLAIN` returns an empty source list.
`metadata.retrievalExecuted` is based on actual retrieval attempts: it is
always `false` for `PLAIN`, always `true` for a completed `KNOWLEDGE` pipeline,
and may be `false` for `AGENT` when the model answers without calling
`searchKnowledge`.

`evidenceAssessment` is an additive, optional machine-readable evidence result;
it does not remove or rename `answer`, `sources`, `metadata`, `traceId`, `usage`,
or other existing fields. `KNOWLEDGE` enables the deterministic evidence safety
gate by default: only `SUPPORTED` keeps the model answer. Missing evidence,
missing/invalid/partial citations, context-budget truncation, or evaluator
failure returns the configured safe answer and sets `safeAnswerApplied` to
`true`. `PLAIN` returns `NOT_APPLICABLE` and keeps its answer; `AGENT` only
reports diagnostics in this batch and keeps its existing tool conclusion.

Explicit structured safety refusals (`refusal` or `content_filter` upstream) are normal business results:
visible refusal/controlled safe-answer text, optional `metadata.modelSafetyRefusal=true`, unchanged JSON success
envelopes and unique SSE terminals, without retrying or switching models to bypass safety. Text refusals also
return normally, but their policy origin is not inferred without structured evidence. This is not content moderation.
KNOWLEDGE structured refusals use a controlled safety message and
`evidenceAssessment.reasonCode=provider_safety_refusal`; quality outcomes are separate from execution failures,
without weakening required-fact, forbidden-fact or authorization assertions.
The OpenAI-compatible endpoint adds optional `rag.modelSafetyRefusal=true`; ordinary results omit it and
the existing Java constructor signatures remain available.

For `KNOWLEDGE`, `metadata.retrieval.documentJoin` is an additive,
low-cardinality summary of the project join step before reranking. Its four
fields are nonnegative integers. It does not contain query text, document IDs,
document content, metadata values, or model output. The field is absent from
AGENT, PLAIN, direct Search, Evaluation, and legacy-advisor execution.

When the default `KNOWLEDGE` post-retrieval evidence assembly is enabled,
`sources[].metadata.contextAssembly` is optional additive diagnostics. It
describes the authorized chunk ranges shown for the source's original anchor,
deduplicated in Java UTF-16 coordinates, together with the local-index identity.
Neighbors do not create new `citationId` or `sourceHandle` values; after budget
truncation, ranges for text that is no longer shown are removed. This does not
change existing source fields or the citation protocol. `AGENT`, `PLAIN`, JSON
records, and static knowledge do not gain this field from the feature.

---

### `POST /api/v1/rag/chat/stream`

SSE streaming Q&A, returns answer chunks progressively.

**Request body:** Same as `/ask`.

The same 36-character `sessionId` limit applies. Longer values return `400 VALIDATION_FAILED` before Chat Memory persistence.

**Response:** `text/event-stream` with `content`, `tool_start`, `tool_result`,
`sources`, `done`, and `error` events. `done` and `error` are mutually
exclusive. See [SSE-PROTOCOL.md](SSE-PROTOCOL.md) for payloads, ordering,
heartbeat, cancellation, and fallback semantics.

Native Chat business-event payloads include a per-response positive `sequence`
starting at `1`. A keyed snapshot replay keeps the same `content`/`sources`/
`done` frame order and sequence values; the WebUI ignores duplicate or regressive
frames during the same turn retry. `sources` keeps the legacy `citationId` and
may include the request-local `sourceHandle`; `metadata.citationRegistry` is a
diagnostic snapshot of the handles present in the final sources list.
The `done` event adds optional `evidenceAssessment`. For `KNOWLEDGE`, content is
held until the evidence assessment completes, so unsupported model content is
not leaked before the safety gate runs.

**curl example:**

```bash
curl -N -X POST http://localhost:8081/api/v1/rag/chat/stream \
  -H "Content-Type: application/json" \
  -d '{"message":"What is RAG?","sessionId":"s1","mode":"KNOWLEDGE","model":"openrouter/xiaomi/mimo-v2-pro"}'
```

### Durable Chat turn idempotency

`POST /api/v1/rag/chat/ask`, `POST /api/v1/rag/chat`, and
`POST /api/v1/rag/chat/stream` accept one optional `Idempotency-Key` header.
The value is principal-scoped and is stored only as a SHA-256 hash. A keyed
request receives an opaque UUID `turnId` in the `X-RAG-Turn-Id` response
header; successful JSON responses also include the same value in
`ChatResponse.turnId` and `metadata.turnId`.

The first successful request persists the provider-independent business
response, history row, and server Memory update in one PostgreSQL transaction.
Repeating the same key with the same canonical request replays the immutable
response without invoking the provider or adding another history row. The
`X-RAG-Idempotent-Replay` header is `false` on the first response and `true` on
replay. Native SSE adds the same `turnId` and `idempotentReplay` fields to its
`done` event; a replay emits the complete answer/sources/done snapshot and does
not reproduce the original tool-event timing.

The same key with a different request returns `409 IDEMPOTENCY_KEY_REUSED`.
When another request currently owns the operation lease, the endpoint returns
`409 IDEMPOTENCY_OPERATION_IN_PROGRESS` with a bounded `Retry-After` header.
Malformed or repeated `Idempotency-Key` headers return
`400 IDEMPOTENCY_KEY_INVALID`. If durable coordination is unavailable or
disabled, a keyed request fails closed with `503 IDEMPOTENCY_DISABLED` rather
than falling back to a non-idempotent execution path. A key can be reused
after its terminal operation has been removed by the bounded retention
cleanup.

### `GET /api/v1/rag/chat/turns/{turnId}`

Returns the current principal-scoped status of an opaque Chat turn. It never
accepts an idempotency key or key hash.

```json
{
  "turnId": "opaque-uuid",
  "sessionId": "session-001",
  "status": "SUCCEEDED",
  "transport": "NATIVE_SSE",
  "createdAt": "2026-08-22T15:00:00Z",
  "updatedAt": "2026-08-22T15:00:01Z",
  "completedAt": "2026-08-22T15:00:01Z",
  "replayAvailable": true,
  "response": {
    "answer": "..."
  }
}
```

`includeResponse=false` (the default) returns status and a current
authorization-aware `replayAvailable` value without returning the response
snapshot. `includeResponse=true` returns the snapshot only when the current
principal can still read every cited source; otherwise it returns `403`.
Unknown, expired, or cross-principal turn IDs return `404 CHAT_TURN_NOT_FOUND`.

---

### `GET /api/v1/rag/chat/history/{sessionId}`

Query chat history for the authenticated principal's session, newest first.

| Parameter | Type | Default | Description |
|-----------|------|---------|-------------|
| `limit` | int | 50 | Number of records to return; clamped to 1–500 |

**Response:** `ChatHistoryResponse[]`

```json
[
  {
    "id": 1,
    "sessionId": "s1",
    "userMessage": "What is RAG?",
    "aiResponse": "RAG is Retrieval-Augmented Generation...",
    "relatedDocumentIds": [1],
    "metadata": {},
    "sources": [{
      "citationId": "S1",
      "sourceHandle": "c1",
      "documentId": "1",
      "title": "RAG Guide",
      "chunkText": "RAG combines retrieval and generation."
    }],
    "status": "COMPLETE",
    "mode": "KNOWLEDGE",
    "requestedModel": null,
    "resolvedModel": "minimax/MiniMax-M2.7",
    "createdAt": "2026-08-17T12:00:00"
  }
]
```

An unknown session and a session owned by another principal both return
`404 SESSION_NOT_FOUND`.

---

### `DELETE /api/v1/rag/chat/history/{sessionId}`

Clear the authenticated principal's business history and Spring AI Memory for
the session as one lease-protected operation. If the session currently has an
active request, the endpoint returns `409 SESSION_BUSY`.

**Response:**

```json
{
  "message": "Session history cleared",
  "sessionId": "s1",
  "deletedCount": 10
}
```

---

### `GET /api/v1/rag/chat/export/{sessionId}`

Export the authenticated principal's conversation history as a downloadable
file. Unknown and foreign sessions return `404 SESSION_NOT_FOUND`.

| Parameter | Type | Location | Description |
|-----------|------|---------|-------------|
| `format` | string | query | `json` or `md` (default: `json`) |
| `limit` | int | query | Max turn records to export; `0` means up to the hard cap (5000), default `0` |

**Response:** `application/json; charset=utf-8` or
`text/markdown; charset=utf-8`, with
`Content-Disposition: attachment; filename="{sessionId}.{format}"`.

The download header is RFC 5987 encoded (`filename*=UTF-8''...`); quotes, CJK,
and control characters in the session id cannot break the header. The internal
`ChatExportService` can also render CSV, but no HTTP endpoint exposes it; CSV
cells starting with `=` `+` `-` `@` (or leading whitespace followed by such a
character) are prefixed with `'` to prevent spreadsheet formula injection.

**JSON format response body:**
```json
{
  "sessionId": "s1",
  "totalMessages": 1,
  "messages": [
    { "role": "user", "content": "Hello", "timestamp": "..." },
    {
      "role": "assistant",
      "content": "Hi!",
      "timestamp": "...",
      "sources": [{
        "citationId": "S1",
        "documentId": "1",
        "title": "Greeting Guide",
        "chunkText": "..."
      }]
    }
  ]
}
```

**Markdown format response body:**
```markdown
# Chat Export: `s1`

**Total messages:** 1
**Exported at:** 2026-08-17T12:00:00

## User [2026-08-17T11:59:59]
Hello

## Assistant [2026-08-17T12:00:00]
Hi!

### Sources

- **S1**: Greeting Guide
```

---

## Multi-Tenant Roles And API Key Management

In root mode, management access is decided for three caller classes:

| Caller | Management permissions |
|---|---|
| environment root (operator) | Global tenant, credential, quota, audit, and read-only support control |
| database `ADMIN` (tenant admin) | API key list, policy, immediate/staged rotation, and revocation for its own tenant only |
| database `NORMAL` (tenant user) | No API key management; can read `/tenant/quota` and authorized data-plane routes |

A tenant admin can create only `NORMAL` principals and cannot create or
promote `ADMIN`; only the operator creates `ADMIN` keys. The CREDENTIAL tables
have no RLS, so every tenant-admin operation addressed by principal or key
checks tenant ownership in the service layer and returns `404` across tenants
to prevent enumeration. A tenant admin cannot revoke its own current
credential or the tenant's last usable `ADMIN` (`409`).
A tenant admin can rotate only its own tenant's `NORMAL` credentials, either
immediately or through staged rotation. Attempting to rotate a tenant `ADMIN`,
immediately or through staged rotation, returns `403`, while a cross-tenant
target still returns `404`. Only the operator rotates `ADMIN` credentials, so a
tenant admin cannot obtain an `ADMIN` plaintext through any rotation response
and thereby self-promote. A tenant admin also cannot inspect, complete, or
cancel an operator-created `ADMIN` staged rotation.

The operator console uses routes under `/api/v1/rag/operator`; tenant
credentials receive `403`. Tenant admins use only the
`/api/v1/rag/api-keys` management routes in this section.
Without a root credential, legacy ADMIN/NORMAL management semantics remain.

### `GET /api/v1/rag/tenant/quota`

Returns read-only quota policy and UTC day/month usage for the tenant bound to
the current credential. Tenant identity comes only from the server-side
`TenantContext`; query/header tenant parameters are ignored and missing context
returns `403`. An unconfigured or disabled policy returns `enabled=false`
without falling back to another tenant. Every response uses
`Cache-Control: no-store`.

```json
{
  "tenantId": "acme",
  "enabled": true,
  "dailyTokenLimit": 10000,
  "monthlyTokenLimit": 100000,
  "day": {"reservedTokens": 200, "settledTokens": 800},
  "month": {"reservedTokens": 1000, "settledTokens": 9000}
}
```

### Operator Console Management Endpoints

The following routes live under `/api/v1/rag/operator` and allow only the
environment root or an operator actor authorized by
`rag.tenant.lifecycle-actors`. Successful responses use
`Cache-Control: no-store`; tenant bootstrap and issued-key secrets are shown
once.

| Endpoint | Semantics |
|---|---|
| `GET /tenants` | Tenant directory with read-only aggregate counts |
| `GET /tenants/{tenantId}` | Tenant detail, quotas, credentials, queue health, recent audit |
| `POST /tenants` | Create tenant; `bootstrapRole` defaults to `ADMIN`, `NORMAL` accepted |
| `PATCH /tenants/{tenantId}` | Update display name |
| `POST /tenants/{tenantId}/suspend\|resume\|disable` | Lifecycle transitions |
| `DELETE /tenants/{tenantId}` | Soft delete; `default` is protected |
| `POST /tenants/{tenantId}/api-keys` | Issue tenant key; `role` defaults to `NORMAL` |
| `PUT /tenants/{tenantId}/quotas/{DAY\|MONTH}` | Update quota |
| `GET /knowledge-health` | Per-tenant integer counts and task-queue health |
| `GET /compliance` | Runtime mode, database role, and RLS coverage |
| `GET /audit-events` | Platform audit ordered by `seq DESC` |
| `GET/POST /support-sessions` and `POST /support-sessions/{id}/revoke` | Read-only support sessions |

Disabling or soft-deleting `default` returns
`409 DEFAULT_TENANT_PROTECTED`. A database key for a non-`ACTIVE` tenant is
short-circuited with `403` and
`$.error=TENANT_SUSPENDED`, `TENANT_DISABLED`, or `TENANT_INACTIVE`. That
explicit error code is a stable contract and must not be rewritten into a
legacy `$.code` field.

### `GET /api/v1/rag/api-keys`

List credential history for compatibility and audit. Raw secrets and hashes are
never returned. New management UIs should use the principal endpoint below.

**Response 200**:
```json
[{
  "keyId": "rag_k_abc123",
  "principalId": "rag_p_service",
  "credentialVersion": 2,
  "currentCredential": true,
  "retiringCredential": false,
  "retireAt": null,
  "name": "Production Server",
  "role": "NORMAL",
  "capabilities": ["RAG_READ", "RAG_WRITE"],
  "allowedCollectionKeys": ["customer-42:manual:v3"],
  "allowedCollectionIds": [1, 2],
  "enabled": true,
  "createdAt": "2026-08-14T00:00:00",
  "lastUsedAt": null,
  "expiresAt": "2026-10-01T00:00:00"
}]
```

### `GET /api/v1/rag/api-keys/principals`

List one row per stable caller. The response contains current credential
metadata but no raw secret, hash, or complete credential history:

```json
[{
  "principalId": "rag_p_service",
  "name": "Production Server",
  "role": "NORMAL",
  "capabilities": ["RAG_READ"],
  "allowedCollectionKeys": ["customer-42:manual:v3"],
  "requestsPerMinute": 120,
  "policyVersion": 3,
  "status": "ACTIVE",
  "currentCredentialId": "rag_k_abc123",
  "currentCredentialVersion": 2,
  "rotationPending": true,
  "pendingRotationId": "c675b6d2-f9b2-47aa-b7c0-cc46cd70e02b",
  "retiringCredentialId": "rag_k_previous",
  "retiringCredentialVersion": 1,
  "rotationExpiresAt": "2026-08-27T20:15:00",
  "lastUsedAt": "2026-08-23T12:00:00",
  "expiresAt": "2026-10-01T00:00:00"
}]
```

### `POST /api/v1/rag/api-keys`

In root mode, `expiresAt` is required and must be in the future. There is no
fixed maximum lifetime. `allowedCollectionKeys` is optional; omit it for all
collections. `allowedCollectionIds` is deprecated. `capabilities` accepts only
`["RAG_READ"]` or `["RAG_READ", "RAG_WRITE"]`; omission defaults to full
read/write.

An optional `Idempotency-Key` header makes provisioning safely retryable
within the configured retention window. The key must contain 1-255 visible
ASCII characters and is scoped to the authenticated provisioning principal.
The same key may be reused only with the same normalized request; Collection
keys and their equivalent resolved numeric IDs produce the same fingerprint.
Malformed or repeated header values return `400 IDEMPOTENCY_KEY_INVALID`.

**Request body**:
```json
{
  "name": "My API Key",
  "expiresAt": "2026-10-01T00:00:00",
  "allowedCollectionKeys": ["customer-42:manual:v3"],
  "requestsPerMinute": 120,
  "capabilities": ["RAG_READ"]
}
```

The raw secret appears only in the first `201 Created` response, which includes
`Cache-Control: no-store`:

```json
{
  "keyId": "rag_k_xyz789",
  "principalId": "rag_k_xyz789",
  "credentialVersion": 1,
  "policyVersion": 1,
  "rawKey": "rag_sk_...",
  "name": "My API Key",
  "allowedCollectionKeys": ["customer-42:manual:v3"],
  "allowedCollectionIds": [1, 2],
  "expiresAt": "2026-10-01T00:00:00",
  "requestsPerMinute": 120,
  "capabilities": ["RAG_READ"],
  "secretAvailable": true,
  "idempotentReplay": false,
  "currentCredentialActive": true
}
```

An exact keyed replay returns `200 OK`,
`X-RAG-Idempotent-Replay: true`, and `Cache-Control: no-store`. It never
replays the raw secret:

```json
{
  "keyId": "rag_k_xyz789",
  "principalId": "rag_k_xyz789",
  "credentialVersion": 1,
  "rawKey": null,
  "name": "My API Key",
  "secretAvailable": false,
  "idempotentReplay": true,
  "currentCredentialActive": true
}
```

Reusing the same owner/key with a different request returns
`409 IDEMPOTENCY_KEY_REUSED`. The ledger stores only hashes and result
metadata, never the raw credential. After rotation, replay reports the current
credential ID/version with `rawKey=null`; after revocation or expiry it reports
`keyId=null`, `credentialVersion=null`, and
`currentCredentialActive=false`. If the ledger is disabled or unavailable, a
keyed request fails closed with `503`; it does not silently fall back to a
non-idempotent create.

### `PUT /api/v1/rag/api-keys/principals/{principalId}/policy`

Atomically update name, expiry, Collection ACL, optional principal quota, and
operation capabilities.
`expectedPolicyVersion` is required; a stale value returns
`409 POLICY_VERSION_CONFLICT`. Omit `allowedCollectionKeys` for unrestricted
Collection access, omit `requestsPerMinute` to use the global quota, and omit
`capabilities` to preserve the current value. Database ADMIN principals cannot
be downgraded to read-only.

```json
{
  "expectedPolicyVersion": 1,
  "name": "My API Key",
  "expiresAt": "2027-10-01T00:00:00",
  "allowedCollectionKeys": ["customer-42:manual:v3"],
  "requestsPerMinute": 240,
  "capabilities": ["RAG_READ", "RAG_WRITE"]
}
```

### `POST /api/v1/rag/api-keys/{keyId}/rotate`

Immediate compatibility path. It disables the current credential and creates
the next credential version in one transaction. Owner, role, policy version,
ACL, expiry, quota, and capabilities stay unchanged. A stale credential ID
returns `409 CREDENTIAL_NOT_CURRENT`; an active staged rotation returns
`409 CREDENTIAL_ROTATION_PENDING`. The new raw secret appears only in this
`201 Created` response.

For rolling production deployments, use the bounded staged workflow below
instead.

### `POST /api/v1/rag/api-keys/{currentKeyId}/rotations`

Prepare a staged rotation. `Idempotency-Key` is required. The optional request
body selects the overlap in seconds; omission uses the configured default:

```http
POST /api/v1/rag/api-keys/rag_k_current/rotations
Idempotency-Key: deploy-2026-08-27-service-a
Content-Type: application/json

{"overlapSeconds":900}
```

The first success returns `201 Created`, `Cache-Control: no-store`, a stable
`rotationId`, and the new raw credential once:

```json
{
  "rotationId": "c675b6d2-f9b2-47aa-b7c0-cc46cd70e02b",
  "status": "PENDING",
  "principalId": "rag_p_service",
  "keyId": "rag_k_new",
  "credentialVersion": 2,
  "rawKey": "rag_sk_...",
  "secretAvailable": true,
  "idempotentReplay": false,
  "currentCredentialActive": true,
  "rotationPending": true,
  "retiringCredentialId": "rag_k_current",
  "retiringCredentialVersion": 1,
  "rotationExpiresAt": "2026-08-27T20:15:00"
}
```

During `PENDING`, both the new current credential and the retiring credential
authenticate against the same stable principal. They share ACLs,
capabilities, Chat/session ownership, usage attribution, and PostgreSQL quota;
the overlap does not create a second identity or quota bucket. The effective
deadline is capped by principal expiry and is enforced directly by
authentication, so delayed cleanup cannot extend the old credential's
lifetime.

Retry the exact request with the same `Idempotency-Key` after a timeout. It
returns `200 OK`, `X-RAG-Idempotent-Replay: true`, the same `rotationId`, and
`rawKey:null`; the service never reconstructs the shown-once secret. Reusing
the key with another current credential or overlap returns
`409 IDEMPOTENCY_KEY_REUSED`.

### `GET /api/v1/rag/api-keys/rotations/{rotationId}`

Read the current operation state. A pending operation becomes `EXPIRED` on or
after its deadline and the retiring credential is disabled. Terminal states
are `COMPLETED`, `CANCELED`, `EXPIRED`, and `REVOKED`. Responses never include
a raw credential and always use `Cache-Control: no-store`.

### `POST /api/v1/rag/api-keys/rotations/{rotationId}/complete`

Complete a pending rotation after every caller instance has deployed and
verified the new credential. The retiring credential is disabled immediately;
the new credential remains current. Repeating complete for the same completed
operation is idempotent. Completing after the deadline returns
`409 CREDENTIAL_ROTATION_EXPIRED`.

### `POST /api/v1/rag/api-keys/rotations/{rotationId}/cancel`

Cancel a pending rotation before its deadline. The replacement credential is
disabled and the retiring credential becomes current again. Repeating cancel
for the same canceled operation is idempotent. Credential versions are never
reused; a later rotation creates the next version. Cancel after the deadline
returns `409 CREDENTIAL_ROTATION_EXPIRED`.

All four staged endpoints return `Cache-Control: no-store` on success and
errors. In root mode, the environment root may manage them globally; a tenant
admin may use them only for own-tenant `NORMAL` rotations, while any `ADMIN`
rotation lifecycle remains operator-only. In legacy mode a database ADMIN may
manage any principal; a NORMAL principal may prepare only from its own
authenticated current credential and may inspect/complete/cancel only its own
operation.

### `DELETE /api/v1/rag/api-keys/{keyId}`

Revoke the principal family through its current credential ID. Repeating DELETE
for that last version is idempotent; a stale older credential returns
`409 CREDENTIAL_NOT_CURRENT`. Legacy mode prevents concurrent operations from
revoking the last ADMIN (`409 LAST_ADMIN_REQUIRED`); environment root mode may
explicitly revoke it. If a staged rotation is pending, revocation disables both
current and retiring credentials and marks the operation `REVOKED`. Success
returns `204 No Content`.

The management console is available at `/webui/unlock`. It keeps the root
credential only in page memory and requires it again after refresh or sign-out.
External callers do not use the WebUI; they only need a distributed business
key:

```bash
curl "http://localhost:8081/api/v1/rag/search?query=Spring%20AI" \
  -H "Authorization: Bearer ${RAG_ROOT_API_KEY}"
```

---

## Search — Direct Retrieval

> Does not go through LLM generation; used for debugging and previewing retrieval results.

### `GET /api/v1/rag/search`

| Parameter | Type | Default | Description |
|-----------|------|---------|-------------|
| `query` | string | ✅ | Search query text |
| `limit` | int | 10 | Number of results to return |
| `useHybrid` | bool | true | Use hybrid search |
| `vectorWeight` | double | 0.5 | Vector search weight |
| `fulltextWeight` | double | 0.5 | Full-text search weight |
| `collectionScopeMode` | enum | `CALLER_VISIBLE` | Explicit Collection scope mode |
| `collectionCoverageMode` | enum | `GLOBAL` | Optional `EACH_COLLECTION`; requires explicit `SELECTED_COLLECTIONS` |
| `collectionKeys` | string[] | | Preferred repeated Collection scope parameter |
| `collectionIds` | long[] | | Deprecated repeated numeric scope parameter |

**Response:**

```json
{
  "results": [
    {
      "documentId": 1,
      "title": "Introduction to Spring AI",
      "score": 0.5,
      "vectorScore": 0.92,
      "fulltextScore": 0.0,
      "chunkText": "Retrieved text snippet...",
      "source": "pdf-import:550e8400-e29b-41d4-a716-446655440000/default.md",
      "originalFilename": "spring-ai-reference.pdf",
      "fileDirectoryPath": "550e8400-e29b-41d4-a716-446655440000/",
      "indexedFilePath": "550e8400-e29b-41d4-a716-446655440000/default.md",
      "originalFilePath": "550e8400-e29b-41d4-a716-446655440000/original.pdf",
      "metadata": {}
    }
  ],
  "total": 3,
  "query": "Spring AI"
}
```

Score semantics:

- In hybrid mode, `score` is the scaled weighted Reciprocal Rank Fusion (RRF)
  signal used to order results within the same query and retrieval
  configuration. With `K=60`, each channel contributes
  `(K+1) * weight / (K+rank)` and a candidate found by both channels receives
  both contributions. Provider-specific raw scores determine rank only; they
  are not compared across channels. It is not a calibrated probability or
  relevance percentage, and it can exceed `1.0` when the configured weights
  sum above `1.0`.
- `vectorScore` is the raw vector cosine-similarity score. In a fused result,
  `0` means that the result did not receive a vector contribution.
- `fulltextScore` is the raw provider-specific full-text score. In a fused
  result, `0` means that the result did not receive a full-text contribution.
- Compare result order first. Raw component scores are useful for diagnosing
  whether a result was found through semantic vector retrieval, keyword
  retrieval, or both; they are not directly interchangeable.
- Ties in the final fused score use deterministic `documentId`, then
  `chunkIndex` ordering.
- A channel with weight `0` does not participate in fusion: its candidates
  never enter the result set with a `0` score. Setting `fulltextWeight` to `0`
  therefore yields pure vector results, and vice versa.
- Ordering inside a channel is deterministic as well: equal vector cosine or
  full-text raw scores are ordered by `documentId`, then `chunkIndex` ascending,
  so identical corpora and parameters reproduce the same order.

Provenance fields:

- `source` and `originalFilename` come from the current `rag_documents` row;
  ordinary documents may also return them.
- `fileDirectoryPath`, `indexedFilePath`, and `originalFilePath` are returned
  only when the service validates a safe relative
  `pdf-import:{uuid}/default.md` source.
- These paths let clients trace a hit to the Files directory, the converted
  Markdown that was embedded, and the original PDF. Fetch the original through
  `/api/v1/rag/files/raw` with the API key in a request header; do not put
  credentials in URLs.
- Historical rows that already have a `pdf-import:` source gain these fields
  without re-embedding. An older PDF import that was globally content-hash
  merged into a row without that source cannot be reconstructed reliably.

---

### `POST /api/v1/rag/search`

Submit more complex retrieval configuration via request body.

**Request body:**

```json
{
  "query": "Spring AI",
  "collectionScopeMode": "SELECTED_COLLECTIONS",
  "collectionCoverageMode": "EACH_COLLECTION",
  "collectionKeys": ["customer-42:manual:v3"],
  "documentIds": [1, 2, 3],
  "config": {
    "maxResults": 10,
    "useHybridSearch": true,
    "vectorWeight": 0.6,
    "fulltextWeight": 0.4,
    "minScore": 0.3
  },
  "filters": {
    "metadataContains": {"source": "manual"},
    "payloadContains": {"status": "active"}
  }
}
```

`filters.metadataContains` / `filters.payloadContains` must be non-empty JSON
objects and use PostgreSQL `@>` pushed into every candidate query. Invalid
objects, oversized filters, or unknown fields return `400`. The
`X-RAG-Retrieval-Trace-Id` response header identifies the caller-visible
diagnostic.
When omitted or set to `GLOBAL`, `collectionCoverageMode` preserves existing
global top-k behavior. `EACH_COLLECTION` requires explicit
`collectionScopeMode=SELECTED_COLLECTIONS`, 1–20 authorized Collections, and
`config.maxResults` between the selected count and 100. The response body and
envelope stay unchanged; the mode adds an `X-RAG-Collection-Coverage` JSON
response header, exposed to browser clients when CORS is enabled. The summary
counts only final Collection-scoped results and distinguishes a complete
no-hit from an incomplete branch. Legacy requests do not receive the header.

---

## Retrieval Diagnostics

| Endpoint | Description |
|----------|-------------|
| `GET /api/v1/rag/retrieval-traces` | Page caller-visible diagnostics; filter by `outcomeCode`, `emptyReasonCode`, or `citationStatus` |
| `GET /api/v1/rag/retrieval-traces/{traceId}` | One diagnostic detail |

Query text is omitted by default. Persist failures are fail-open.
The list endpoint accepts the additive optional `requestTraceId` query
parameter. Chat retrieval diagnostics store that request-level ID in the
existing JSONB metadata and return it on summary/detail records, allowing a
client to filter all retrieval records for one `X-Trace-Id`. The
`X-RAG-Retrieval-Trace-Id` header remains a retrieval-level UUID with different
semantics.

---

## JSON Structured Records — JSONB Payload Retrieval

Structured-record endpoints keep two caller-supplied values separate:

- `retrievalText` is the natural-language description used for `content_hash`,
  chunking, full-text search, and embedding.
- `jsonbPayload` is the business JSON stored as PostgreSQL JSONB and returned
  after a successful scoped retrieval.

The service does not generate or validate the relationship between the two
fields. Callers use `collectionKey + sourceNamespace + externalId` as the
stable external identity; the service resolves it to the internal
`(collectionId, sourceNamespace, documentType=json-record, externalId)`
identity. Deprecated
`collectionId` remains compatible. JSON records do not participate in global
content-hash deduplication, and there is no `payloadHash`.

### `POST /api/v1/rag/json-records/upsert`

Create or update one record. New external clients should send
`embeddingPolicy` explicitly. Legacy `embed` still maps to `SYNC`/`SKIP`.

```json
{
  "collectionKey": "customer-42:catalog:v1",
  "sourceNamespace": "catalog-main",
  "externalId": "product:sku-10001",
  "sourceRevision": "row-version:42",
  "expectedSourceRevision": "row-version:41",
  "title": "Compact wireless keyboard",
  "retrievalText": "A compact wireless keyboard supports Bluetooth and dual-mode 2.4G connectivity.",
  "jsonbPayload": {
    "sku": "10001",
    "protocols": ["bluetooth", "2.4g"],
    "stock": 42
  },
  "source": "catalog",
  "metadata": {
    "tenant": "demo"
  },
  "embeddingPolicy": "ASYNC"
}
```

Payload-only updates create a version snapshot but do not invalidate a fresh
embedding. `retrievalText` changes invalidate the active embedding and persist
a re-embedding job according to `embeddingPolicy`. A new revision for an
existing identity requires `expectedSourceRevision` by default; exact replay
remains idempotent.

### `POST /api/v1/rag/json-records/batch-upsert`

Accepts `{ "items": [ ... ] }`. Items are processed independently in input
order; one failed item is returned in the item result without rolling back
successful items.

### `POST /api/v1/rag/json-records/search`

Searches only JSON records in the required `collectionKeys` scope, using the
same hybrid retrieval path as ordinary search. Deprecated `collectionIds`
remains compatible. The response preserves ranking and includes the current
`collectionKey`, `retrievalText`, and `jsonbPayload` for each result.

```json
{
  "query": "wireless keyboard with Bluetooth",
  "collectionKeys": ["customer-42:catalog:v1"],
  "payloadContains": {
    "status": "active",
    "attributes": {"wireless": true}
  },
  "config": {
    "maxResults": 10,
    "useHybridSearch": true,
    "useRerank": true
  }
}
```

API-key Collection ACL is applied before retrieval. A restricted key cannot
expand the request beyond its `allowedCollectionKeys`; unknown and unauthorized
keys return `403`.
Optional `payloadContains` must be a non-empty JSON object. It uses PostgreSQL
`jsonb @>` exact subtree containment and is pushed into vector, pg_trgm,
English FTS, and pg_jieba candidate SQL. Defaults limit it to 16 KiB and depth
8; arrays follow PostgreSQL JSONB containment semantics.
Optional boolean `includeGraphExpansion` (default `false`) opts the search into
the PostgreSQL knowledge-graph expansion channel when `rag.kg.enabled=true`.

With `RAG_JSON_AGENT_TOOL_ENABLED=true`, `AGENT` mode also registers
`searchJsonRecords`. The model may provide only `query`, optional
`payloadContains`, and `maxResults`; Collection, document, and API-key scope is
injected by the server. The tool accepts no SQL, JSONPath, or Collection
arguments.

### `GET /api/v1/rag/json-records/{documentId}`

Returns the current structured record by internal document ID, including
`collectionKey`, deprecated `collectionId`, `externalId`, `retrievalText`, and
`jsonbPayload`. Upsert and search responses also return both Collection
identities. Collection export/import, clone, and document-version responses
preserve the structured fields and payload snapshots.

### JSON-record external lookup and tombstone

```text
GET /api/v1/rag/json-records/by-external-id
  ?collectionKey=customer-42%3Acatalog%3Av1
  &sourceNamespace=catalog-main
  &externalId=product%3Asku-10001

DELETE /api/v1/rag/json-records/by-external-id
  ?collectionKey=customer-42%3Acatalog%3Av1
  &sourceNamespace=catalog-main
  &externalId=product%3Asku-10001
  &sourceRevision=row-version%3A43
  &expectedSourceRevision=row-version%3A42
```

Deletion creates a tombstone without deleting JSONB history or stable
identity. A later upsert with a new source revision restores the same internal
document.

Lookup and tombstone query parameters use the same external-identity bounds as
upsert:

- `collectionKey` contains 1–128 visible ASCII characters;
- `sourceNamespace` is at most 128 characters; omitted or blank values
  normalize to `default`, while nonblank values contain printable ASCII only;
- `externalId` is at most 255 characters;
- tombstone `sourceRevision` and optional `expectedSourceRevision` are at most
  255 characters.

For a restricted principal, search, lookup, upsert, and tombstone return the
same generic `403` for unknown and unauthorized Collections before record
existence is checked. The response does not expose Collection, record, or
internal IDs. An embedding-provider failure does not roll back the accepted
external Record: identity, source revision, payload, enabled state, and
document revision remain committed while the derived job independently enters
`FAILED`.

### DDDML domain-model sync (disabled by default)

Setting `RAG_DOMAIN_MODEL_ENABLED=true` (`rag.domain-model.enabled=true`) registers
two DDDML domain-model write endpoints:

```text
POST /api/v1/rag/domain-models/dddml/sync
POST /api/v1/rag/domain-models/dddml/delete-by-file
```

- `/sync` parses the JSON-compatible YAML subset (fail-closed on anchors, aliases,
  merge keys, or custom tags), persists the raw YAML as Layer 1 (`documentType=dddml-yaml`,
  `embeddingPolicy=SKIP`), decomposes domain units into Layer-2 `json-record` documents,
  tombstones removed units, and runs deterministic KG projection (when `rag.kg.enabled=true`)
  in a single PostgreSQL transaction.
- `/delete-by-file` tombstones both the Layer-1 file document and all associated
  Layer-2 unit records with CAS revision checks and cleans up projected graph evidence.

<a id="external-documents-idempotent-synchronization"></a>

## External Documents — Idempotent Synchronization

These endpoints are for ordinary text documents whose source system owns the
document identity and revision. They do not fetch URLs or files. The caller
reads the source, then sends the current representation to the RAG service.

The stable external address is
`collectionKey + sourceNamespace + externalId`. The ordinary external-text
endpoint requires `collectionKey`, which must identify a real active
Collection. JSON-record upsert retains deprecated `collectionId` input for
compatibility, but it resolves to the same canonical key-based address.
`sourceNamespace` is optional: omitted or blank input is normalized to the
compatibility value `default`. A connector should choose and send a stable
explicit namespace when multiple connectors share a Collection or when source
reconciliation is used. It is an identity boundary, not an authorization
boundary; untrusted connectors should use separate Collections. `externalId`
is trimmed, case-sensitive, limited to 255 characters, and must remain stable
for the lifetime of the source object. `collectionKey` and `sourceNamespace`
accept up to 128 characters. These limits must not be reduced in a later
migration. `sourceRevision` is an opaque, non-empty caller token, such as an
ETag, upstream row version, commit ID, or canonical payload hash. The service
does not compare opaque revisions by ordering.

The external address, state revision, and internal ID are separate concepts.
Clients continue to address the document by the tuple; `sourceRevision`
describes only the complete desired state at that address; the returned
`documentId` is diagnostic. A Collection is currently both the placement
target and the ACL boundary, so `externalId` is not globally unique and one
source object may be explicitly placed in multiple Collections.
`sourceNamespace=default` is not a default Collection marker. An unassigned
(`NULL`) Collection is a local-document state, not an alternative external
synchronization target.

### `POST /api/v1/rag/documents/upsert`

Create or update one ordinary document. The endpoint requires a writable
Collection under the current API key's Collection ACL.

```json
{
  "collectionKey": "customer-42:manual:v3",
  "sourceNamespace": "cms-main",
  "externalId": "cms:article:10001",
  "sourceRevision": "etag:8b4d9f",
  "expectedSourceRevision": "etag:7a3c21",
  "title": "Refund policy",
  "content": "The current refund policy is ...",
  "source": "cms",
  "documentType": "markdown",
  "metadata": {
    "locale": "en-US"
  },
  "embeddingPolicy": "ASYNC"
}
```

`title` and `content` are required. `documentType` defaults to `text`;
`json-record` must use the JSON structured-record API. New clients should send
`embeddingPolicy=ASYNC`; legacy `embed=true/false` still maps to `SYNC/SKIP`.
The request content limit is 1,000,000 characters.

The service keeps the same internal `documentId` when a source document is
updated. Content changes create a version snapshot, immediately exclude old
chunks/embeddings, and persist a new-generation job in the same transaction.
`SYNC` performs a bounded wait on that job; `ASYNC` returns immediately.
Metadata-only and source-revision-only changes do not call the provider when a
fresh embedding already exists.

Ordinary upsert does not change placement. Changing `collectionKey` addresses
another tuple. Use the explicit relocation API below when the same internal ID,
version history, and derived rows must be preserved.

The response is HTTP 200 even when persistence succeeds but embedding fails:

```json
{
  "documentId": 42,
  "collectionKey": "customer-42:manual:v3",
  "externalId": "cms:article:10001",
  "sourceRevision": "etag:8b4d9f",
  "action": "UPDATED",
  "contentChanged": true,
  "versionNumber": 4,
  "embeddingStatus": "COMPLETED",
  "embeddingProfileKey": "bge-m3-1024",
  "embeddingFresh": true,
  "processingStatus": "COMPLETED",
  "sourceDeletedAt": null,
  "sourceNamespace": "cms-main",
  "documentRevision": 4,
  "embeddingAction": "QUEUED",
  "embeddingJobId": "67b62d78-9358-4fe4-b0f5-1fb8af34e2d5",
  "lifecycle": {
    "documentState": "ACTIVE",
    "searchability": "INDEXING",
    "localIndexStatus": "READY",
    "embeddingStatus": "INDEXING",
    "activeEmbeddingProfileKey": "bge-m3-1024",
    "activeJobId": "67b62d78-9358-4fe4-b0f5-1fb8af34e2d5",
    "lastErrorCode": null,
    "lastError": null,
    "retryable": true
  },
  "errorCode": null,
  "error": null
}
```

`action` is `CREATED`, `UPDATED`, or `UNCHANGED`. The nested lifecycle is the
canonical readiness contract:

- `localIndexStatus=READY` means current keyword chunks exist;
- `embeddingStatus=READY` means the active Profile has current vectors;
- `searchability=READY` means both branches are current;
- `searchability=KEYWORD_ONLY` means keyword retrieval is current while the
  vector branch is `INDEXING`, `FAILED`, or `NOT_REQUESTED`;
- `searchability=NOT_REQUESTED` means neither branch was requested;
- `searchability=DISABLED` applies to disabled/tombstoned documents.

The compatibility top-level `embeddingStatus` and `embeddingFresh` fields
describe the remote embedding branch only. Do not use them to decide whether
keyword retrieval is available. A provider failure does not roll back the
document or expose old chunks: the new local chunks remain searchable as
`KEYWORD_ONLY`, while old content is excluded by hash and generation
freshness. Replaying the same request or using the embedding retry operation
can restore `searchability=READY`.

Production defaults to `strictExternalCas=true`: a new revision for an
existing identity requires `expectedSourceRevision`. Exact replay is checked
first so a client can safely retry after losing a successful response.
The same revision with different managed fields returns `409`. A mismatching
expected revision also returns `409`. Omit it for a new identity. Compatibility
deployments can disable strict CAS, but connectors should not rely on
last-write-wins delivery.

### `POST /api/v1/rag/documents/batch-upsert`

Accepts `{ "items": [ ... ] }` with 1–50 items and a total content limit of
5,000,000 characters. Each item is processed independently and results retain
input order. An item may report `action=PERSISTENCE_FAILED` for a persistence
failure or `embeddingStatus=FAILED` when persistence succeeded but embedding
failed; successful items in the same batch are not rolled back.

### `POST /api/v1/rag/documents/relocate`

This endpoint is disabled by default; enable it with
`RAG_DOCUMENT_RELOCATION_ENABLED=true`. It changes only an externally managed
document's Collection placement. It does not change the namespace, external ID,
source revision, content, or derived rows, and it never calls the embedding
provider. The caller needs access to both Collections and must send one
`Idempotency-Key` header per business relocation; network retries reuse that key.

```json
{
  "sourceCollectionKey": "customer-42:draft:v1",
  "targetCollectionKey": "customer-42:published:v1",
  "sourceNamespace": "cms-main",
  "externalId": "cms:article:10001",
  "expectedSourceRevision": "etag:8b4d9f"
}
```

Success returns the same `documentId`, preserved `sourceRevision`, a new document
revision, the target Collection, `derivationAction=PRESERVED`, and the actual
post-relocation lifecycle. The same principal/key/request exactly replays the
first successful response. Reusing the key for another request returns
`409 IDEMPOTENCY_KEY_REUSED`. Active source/target Sync Runs, revision/CAS
conflicts, an existing target identity, and a target retired by another
relocation return stable `409` errors.

After commit, the old address is permanently retired. Lookup, upsert, delete,
batch, and Sync Run items at that address return
`409 EXTERNAL_IDENTITY_RELOCATED`, preventing delayed events from recreating a
duplicate. Only an explicit reverse relocation of the same document resolves
the target's old marker atomically. The error reveals the target Collection key
only when the caller still has target ACL.

### `GET /api/v1/rag/documents/by-external-id`

Query the current ordinary document without exposing an internal ID as the
source-system identity:

```text
GET /api/v1/rag/documents/by-external-id?collectionKey=customer-42%3Amanual%3Av3&sourceNamespace=cms-main&externalId=cms%3Aarticle%3A10001
```

The response is the normal document detail shape plus `externalId`,
`sourceRevision`, `sourceDeletedAt`, processing status, and embedding
freshness. An unauthorized Collection returns `403`; a missing identity
returns `404`.

### `DELETE /api/v1/rag/documents/by-external-id`

Record a source-managed deletion without losing the stable identity:

```text
DELETE /api/v1/rag/documents/by-external-id
  ?collectionKey=customer-42%3Amanual%3Av3
  &sourceNamespace=cms-main
  &externalId=cms%3Aarticle%3A10001
  &sourceRevision=etag%3Adeleted-9
  &expectedSourceRevision=etag%3A8b4d9f
```

This creates a tombstone (`enabled=false`, `sourceDeletedAt` set) and returns
`DELETED`. Replaying the same deletion revision returns `UNCHANGED`. An upsert
with a distinct subsequent `sourceRevision` can restore the same internal
document ID; the service does not compare revision size or freshness. The old
deletion revision cannot be replayed as an upsert. The legacy
`DELETE /documents/{documentId}` remains a hard-delete operation and has
different semantics.

### Recommended synchronization pattern

1. Assign a stable `sourceNamespace` per connector and derive `externalId`
   from the source object's immutable identity.
2. Send the source's current opaque revision with every upsert and deletion.
3. Persist the returned revision and internal ID only for diagnostics; use the
   external identity for future calls.
4. Use `expectedSourceRevision` when delivery can be duplicated or arrive out
   of order. Treat `409` as a synchronization conflict requiring a fresh
   source read, not as a create failure.
5. Treat `embeddingFresh=false` or `embeddingStatus=FAILED` as an operational
   retry condition. Replaying the same request is safe.
6. Use a separate API key per connector and restrict it to the connector's
   Collections. Do not put the root key in an external connector.
7. Stabilize Collection-placement rules before the first import. Do not
   simulate an atomic move by changing `collectionKey` on ordinary upsert.

See the
[External Document Synchronization Client Guide](external-document-sync-client-guide.md)
for delivery, retry, checkpoint, dead-letter, and production guidance. A
runnable reference implementation lives under `examples/external-sync-client/`.

---

## External Snapshot Synchronization Runs

Authoritative snapshot reconciliation is disabled by default and is enabled
with `RAG_DOCUMENT_SYNC_RUNS_ENABLED=true`. A run is scoped to one
`collectionKey + sourceNamespace`; the lease token is supplied in
`X-RAG-Sync-Lease`, but only its SHA-256 hash is persisted. Run items store
identity, fingerprint, status, and error information, never document content,
JSONB payloads, or the clear-text lease.

### `POST /api/v1/rag/document-sync-runs`

Begin or exactly replay a run:

```json
{
  "collectionKey": "customer-42:catalog:v1",
  "sourceNamespace": "cms-main",
  "clientRunId": "catalog-cut-2026-08-19T12:00:00Z",
  "snapshotMode": "ONLINE_CUT",
  "missingPolicy": "TOMBSTONE",
  "leaseSeconds": 900
}
```

`snapshotMode` and `missingPolicy` are explicit. `ONLINE_CUT` can use
`TOMBSTONE` after the connector establishes a consistent source cut.
`OFFLINE_MANIFEST` only permits `NONE`; the reference client uses this safe
combination for static manifests. `EXCLUSIVE_OFFLINE + TOMBSTONE` is a
dangerous opt-in and additionally requires `"confirmExclusiveOffline": true`;
the flag is rejected for every other mode/policy combination. At most one
active run exists for a Collection and namespace. Replaying the same
`clientRunId` requires the same lease and contract; a different lease or
contract returns `409`. Every run mutation rechecks the caller's current API
Key Collection ACL; a lease token does not bypass a later ACL restriction.

### `POST /api/v1/rag/document-sync-runs/{runId}/batch-upsert`

Send at most 100 bounded items using the run's Collection and namespace. Items
use the existing TEXT or JSON_RECORD representations and must include a stable
`externalId` and opaque `sourceRevision`. Exact item replay is idempotent.
An item that was changed after the run's snapshot boundary returns
`SKIPPED_NEWER_MUTATION` and is not overwritten. Failed items can be retried
with the same fingerprint.

### `GET /api/v1/rag/document-sync-runs/{runId}/items`

Returns low-sensitivity durable item receipts for response-loss recovery,
failed-item retry, and terminal audit. The endpoint requires `RAG_READ` and
revalidates `collectionKey`, `sourceNamespace`, run binding, and Collection
ACL. It neither requires nor accepts the lease token.

```http
GET /api/v1/rag/document-sync-runs/{runId}/items
    ?collectionKey=customer-42:catalog:v1
    &sourceNamespace=cms-main
    &status=FAILED
    &limit=100
    &cursor=<opaque>
```

Optional `status` is `APPLIED`, `UNCHANGED`, `SKIPPED_NEWER_MUTATION`, or
`FAILED`. `limit` defaults to 100 and is bounded to 1–200. `cursor` is an
opaque keyset cursor of at most 1024 characters, bound to the run and status
filter. It is not an authorization token; clients must not parse or log it.
Responses always include `Cache-Control: no-store`.

```json
{
  "runId": "2e3be660-4c08-4d07-9607-7ccca4c0ae4e",
  "runStatus": "ACTIVE",
  "statusFilter": "FAILED",
  "items": [
    {
      "externalId": "record-42",
      "documentKind": "JSON_RECORD",
      "status": "FAILED",
      "documentId": null,
      "sourceRevision": "opaque-r7",
      "errorCode": "BAD_REQUEST",
      "error": "jsonbPayload is required",
      "seenAt": "2026-08-26T13:55:00Z"
    }
  ],
  "currentSummary": {
    "total": 101,
    "applied": 96,
    "unchanged": 2,
    "skippedNewerMutation": 1,
    "failed": 2
  },
  "limit": 100,
  "hasMore": false,
  "nextCursor": null
}
```

`currentSummary` is the current status distribution of every unique ledger
item and is independent of the page or `status` filter. It is distinct from
the cumulative processing counters on the run response. Receipts omit item
fingerprints, bodies, JSONB payloads, metadata, lease/hash material,
credentials, and provider details. `error` is masked on write and read and is
capped at 500 characters.

Cursor traversal is stable for a terminal run. An active run may still add
items or move failed items by updating `seenAt`, so traversal is only
eventually consistent and may duplicate or temporarily miss items. Deduplicate
by `externalId`, then rescan from the beginning after the run reaches
`COMPLETED`, `ABORTED`, or `EXPIRED`.

### `POST /api/v1/rag/document-sync-runs/{runId}/preview-missing`

Returns a bounded identity summary, candidate fingerprint, counts by document
kind, and the number of newer mutations that were protected. The preview token
is required by `complete`; it is bound to the current candidate fingerprint.

### `POST /api/v1/rag/document-sync-runs/{runId}/complete`

```json
{
  "previewToken": "returned-by-preview",
  "confirmMissingCount": 1
}
```

For `missingPolicy=TOMBSTONE`, the candidate count must remain unchanged after
preview. A configured absolute/percentage deletion threshold protects against
an incomplete source manifest; exceeding it requires an explicit matching
`confirmMissingCount`. Reconciliation tombstones set `enabled=false` and
`deletionOrigin=RECONCILIATION` without inventing a source revision. A later
source upsert or explicit source tombstone continues to use the normal external
CAS path.

If the run still has any item whose current ledger status is `FAILED`,
completion with `missingPolicy=TOMBSTONE` returns `409 SYNC_RUN_INCOMPLETE`
and performs no missing tombstone. The client must retry failed items with
the same fingerprint or abort the run. A `missingPolicy=NONE` run may complete
with failed items because it never infers deletion from missing identities.

### `POST /api/v1/rag/document-sync-runs/{runId}/abort`

Abort an active run. Expired leases are fenced with conditional updates; no
pessimistic database lock is used. `GET /{runId}` and `GET /` provide authorized
status and history.

## Local Version Restore

Version restore is disabled by default and is enabled with
`RAG_DOCUMENT_VERSION_RESTORE_ENABLED=true`. It is intentionally limited to a
local document and a `snapshotCompleteness=FULL` version. External documents
remain owned by their source connector.

### `POST /api/v1/rag/documents/{documentId}/versions/{versionNumber}/restore`

```json
{
  "expectedDocumentRevision": 7,
  "embeddingPolicy": "ASYNC",
  "visibilityMode": "KEEP_CURRENT"
}
```

The request uses the current document revision as a CAS token. A successful
restore creates a new business revision and a new `RESTORE` version; it does
not rewind or delete later history. `visibilityMode=SNAPSHOT` also restores
the snapshot's enabled state, while `KEEP_CURRENT` retains the current
visibility. A content-changing restore schedules the normal new-generation
derivation path; a metadata-only restore does not call the embedding provider.

---

## Documents — Document Management

### `POST /api/v1/rag/documents`

Create a document. Use `collectionKey` to associate it with a Collection;
deprecated `collectionId` remains available. When both are supplied, they must
identify the same active Collection.

```json
{
  "title": "Introduction to Spring AI",
  "content": "Spring AI is...",
  "source": "manual",
  "documentType": "text",
  "metadata": {},
  "collectionKey": "customer-42:manual:v3"
}
```

| Field | Type | Required | Description |
|-------|------|----------|-------------|
| `title` | string | ✅ | Document title |
| `content` | string | ✅ | Document content |
| `source` | string | | Source identifier |
| `documentType` | string | | Document type |
| `metadata` | object | | Extended metadata |
| `collectionKey` | string | | Preferred stable Collection key |
| `collectionId` | long | | Deprecated numeric compatibility field |

Document detail, list, version, Collection-document, and create responses keep
numeric IDs for compatibility and add `collectionKey` wherever a Collection
identity is returned.

---

### `GET /api/v1/rag/documents`

Paginated document query.

| Parameter | Type | Default | Description |
|-----------|------|---------|-------------|
| `offset` | int | 0 | Number of documents to skip; aligned to `limit` and echoed as the effective value |
| `limit` | int | 20 | Maximum number of documents to return; capped at 200 |
| `title` | string | | Optional title filter |
| `documentType` | string | | Optional document-type filter |
| `processingStatus` | string | | Optional processing-status filter |
| `enabled` | boolean | | Optional enabled-state filter |
| `collectionId` | long | | Deprecated Collection ID filter |
| `collectionKey` | string | | Preferred stable Collection key filter |
| `createdAfter` | timestamp | | Lower bound for `createdAt` |
| `createdBefore` | timestamp | | Upper bound for `createdAt` |

---

### `GET /api/v1/rag/documents/{id}`

Returns content, metadata, `documentRevision`, and lifecycle by internal ID.
`lifecycle.searchability` is one of `READY`, `KEYWORD_ONLY`, `INDEXING`,
`FAILED`, `NOT_REQUESTED`, or `DISABLED`. Inspect
`localIndexStatus` and `embeddingStatus` separately: `embeddingFresh=false`
does not imply that keyword retrieval is unavailable. When a restricted key
does not own the document's Collection, the response is the same `404` as a
missing document (never `403` or `200`), so `documentId` probing cannot reveal
other Collections.

**Compatibility**: Restricted callers may previously have received `403`; they must now
treat `404` as "missing or invisible". Unrestricted callers and deployments with
authentication disabled are unchanged. See [API compatibility](api-compatibility.md#explicitly-accepted-semantic-changes).

---

### `GET /api/v1/rag/documents/{id}/chunks/preview`

Read-only preview of the current document snapshot using production chunking.
It writes no index and calls neither Embedding nor LLM. Requires `RAG_READ`
and access to the owning Collection. `offset` defaults to 0 and must be
non-negative; `limit` defaults to 20 and ranges from 1 to 100. Inputs exceeding
`rag.chunk.preview-max-chars` return 400.

The response contains `documentId`, `documentRevision`, `documentKind`, `profile`,
`chunkerVersion`, `totalChunks`, `offset`, `limit`, `hasMore`, `diagnostics`, and
the current page of `chunks`. Each chunk contains
`index/text/startPos/endPos/kind/titlePath/generatedChars`. Source ranges use
UTF-16 `[startPos,endPos)`; generated titles/headers are not part of those ranges.
Kinds are TEXT/CODE/FORMULA/TABLE, LEGACY for compatibility, or JSON_RECORD.

Diagnostics provide `valid/originalChars/coveredNonWhitespaceChars/minPayloadChars/maxPayloadChars/`
`generatedChars/overlapChars/warnings/violations`. Coverage excludes generated
context and repeated overlap. Legacy reports problems without v3 guarantees;
JSON_RECORD uses `single-record` without the ordinary text size cap. The preview
revision describes current content, not a persisted index; refetch after content
or Profile changes.

Errors: 404 missing, 403 unauthorized; stable 400 codes include
`CHUNK_PREVIEW_INVALID_PAGE`, `CHUNK_PREVIEW_INPUT_LIMIT`, `CHUNK_INPUT_LIMIT`,
`CHUNK_COUNT_LIMIT`, `CHUNK_ATOMIC_BLOCK_TOO_LARGE`, and `CHUNK_VALIDATION_FAILED`.
Error summaries contain no document text. See
[chunking configuration](configuration.md#document-chunking-configuration)
for enabled defaults, automatic upgrades, and rollback. During migration the
preview reports the document's actual serving Profile/version, not the future target.

---

### `PATCH /api/v1/rag/documents/{id}`

Presence-aware merge patch for locally managed documents. It requires
`expectedDocumentRevision` and may update `title`, `content`, `source`,
`metadata`, and `collectionKey`. Unknown fields or a request without mutable
fields return `400`.

```json
{
  "expectedDocumentRevision": 3,
  "content": "Updated document body",
  "embeddingPolicy": "ASYNC"
}
```

A content change increments the revision, records a complete snapshot, stales
old derived results, and queues the new job in one transaction. Title, source,
metadata, and Collection-only changes do not call the embedding provider.
An explicitly stale `expectedDocumentRevision` returns
`409 DOCUMENT_REVISION_CONFLICT`. If concurrent requests both pass the initial
check but race at commit, the optimistic-lock loser returns
`409 CONCURRENT_MODIFICATION`. Clients should re-read the document and latest
revision before deciding whether to retry either conflict; never overwrite
automatically.

### `POST /api/v1/rag/documents/{id}/disable`

The body is `{"expectedDocumentRevision":4}`. Disable immediately excludes the
document from retrieval and cancels active work while retaining content,
versions, and derived data for restoration.

### `POST /api/v1/rag/documents/{id}/restore`

The body includes `expectedDocumentRevision` and optional `embeddingPolicy`.
If current derived state is still fresh, restoration is immediately `READY`;
otherwise it is rebuilt according to the policy.

---

### `DELETE /api/v1/rag/documents/{id}`

Permanently deletes a locally managed document. The query parameter
`expectedDocumentRevision` is required, and versions, state, and jobs cascade.
Externally managed documents must use the source tombstone endpoint; local
PATCH/disable/restore/permanent-delete operations reject them.

---

### `GET /api/v1/rag/documents/stats`

Get document statistics (total count, embedded count, etc.).

---

### `POST /api/v1/rag/documents/{id}/embed`

Generate embedding vectors for a specified document.

On upstream failure the response is still `200`, but `status=FAILED` and it carries
`failureClass`, `failureDetails` (`origin`/`reason`/`retryable`/`retryAfterMs`/
`upstreamStatus`/`upstreamMessage`) and `retryable`, mirrored in the `X-RAG-Failure-Class` header.
Commit-time version or Collection races return `409 CONFLICT` instead of a
stack-trace 500. Existing vectors remain untouched.

---

## Embedding Jobs — Durable Re-Embedding

The durable, cancellable, retryable embedding/reindex worker is enabled by
default because content mutations use persistent jobs for both `SYNC` and
`ASYNC`. Explicitly disabling it causes content mutations that need scheduling
to return `503 EMBEDDING_JOBS_DISABLED`; reads and mutations that do not affect
derived input remain available.

### `POST /api/v1/rag/embedding-jobs`

Create jobs from either explicit document IDs or a Collection scope, never
both. Success returns `202 Accepted`. An active job for the same
document/Profile/content hash is coalesced and reports `coalesced=true`.

```json
{
  "collectionScopeMode": "SELECTED_COLLECTIONS",
  "collectionKeys": ["customer-42:manual:v3"],
  "force": false,
  "maxAttempts": 3
}
```

A Collection scope may expand to at most 1000 enabled documents. Callers may
instead send `{"documentIds":[1,2,3],"force":true}`. API-key Collection ACLs
apply to every target.

### Query And Control

| Endpoint | Description |
|----------|-------------|
| `GET /api/v1/rag/embedding-jobs/{id}` | Get one authorized-visible job |
| `GET /api/v1/rag/embedding-jobs?batchId=&status=&collectionKey=&page=0&size=50` | Filter and page jobs; Collection ACL is applied before `LIMIT` |
| `GET /api/v1/rag/collections/embedding-readiness?collectionKey=` | Exclusive Collection readiness buckets: fresh/queued/running/failed/stale |
| `POST /api/v1/rag/embedding-jobs/{id}/cancel` | Request cancellation |
| `POST /api/v1/rag/embedding-jobs/{id}/retry?maxAttempts=4` | Retry a `FAILED`, `STALE`, or `CANCELLED` job |

Statuses are `QUEUED`, `RUNNING`, `SUCCEEDED`, `FAILED`, `CANCELLED`, and
`STALE`. The job table never copies document content; it stores only
document/Profile/content hash/version, lease, retry, and terminal-state data.

## Document Processing Run Ledger

A Processing Run is the authorized, historical record for one document-derivation request. It
contains the fixed stage sequence `PARSING → CHUNKING → EMBEDDING → INDEXING → FINALIZING`.
It is an interpretation layer above Embedding Job and does not replace the Job lease, generation,
automatic retry, or commit-fencing source of truth. Existing embedding/job, document-mutation,
PDF-to-RAG, and external-sync paths remain the creation entry points; this batch adds no duplicate
public create endpoint and does not force a Run onto direct synchronous/SSE calls.

| Endpoint | Semantics |
|----------|-----------|
| `GET /api/v1/rag/document-processing-runs/{runId}` | Returns the full Run and five-stage timeline; invisible resources use not-found semantics |
| `GET /api/v1/rag/document-processing-runs?documentId=&collectionKey=&status=&deadLettered=&page=0&size=50` | Filters by document, Collection ACL, status, and dead-letter flag; `size` is bounded to 1–200 and ordering is stable by `createdAt DESC, runId DESC` |
| `POST /api/v1/rag/document-processing-runs/{runId}/cancel` | Cancels queued work immediately; running work records a request and finishes at a worker safety boundary; repeated calls are idempotent |
| `POST /api/v1/rag/document-processing-runs/{runId}/retry?maxAttempts=4` | Creates a new Run/Job for `FAILED`, `DEAD_LETTERED`, `CANCELLED`, or retryable `STALE`; an existing active target returns `coalesced=true` |

Run statuses are `QUEUED`, `RUNNING`, `COMPLETED`, `FAILED`, `CANCELLED`, `STALE`, and
`DEAD_LETTERED`; stage statuses are `PENDING`, `RUNNING`, `SUCCEEDED`, `FAILED`, `SKIPPED`,
`CANCELLED`, and `STALE`. Manual retry never reopens the old Run; `supersedesRunId` preserves the
history. `DocumentLifecycleResponse.processing` exposes a compact current-document summary with
`runId`, status, active stage, execution count, retryability, dead-letter flag, and short errors;
disabled documents return `processing=null`.

The ledger is controlled by `rag.document-processing.enabled`. When disabled, these new endpoints
return `503 EMBEDDING_JOBS_DISABLED` while the legacy Embedding Job API remains available. Responses
contain only hashes, counters, machine codes, and masked errors capped at 500 characters; they never
return document content, chunks, vectors, lease owner/tokens, or provider secrets.

## Collection Derivation Integrity and Controlled Repair

`GET /api/v1/rag/collections/derivation-readiness?collectionKey=` returns
exclusive Collection-level buckets for the active Profile: `READY`,
`KEYWORD_ONLY`, `INDEXING`, `NOT_REQUESTED`, `LOCAL_UNAVAILABLE`, and
`CORRUPT`. Classification verifies contiguous current-generation local chunks,
hash/chunker/text/positions, vector-to-local chunk correspondence, and fixed
vector dimensions. The legacy `embedding-readiness` endpoint uses this same
physical source of truth instead of trusting state plus row count.

`GET /api/v1/rag/collections/derivation-readiness/documents` accepts
`collectionKey`, optional `bucket`, `page`, and `size`. Size is bounded to
1–100. Responses omit content, metadata, JSON payloads, chunk text, and vectors;
they contain controlled states/counts, an error capped at 500 characters, and
recommended actions.

Side-effecting repair is disabled by default; enable it with
`RAG_DOCUMENT_DERIVATION_REPAIR_ENABLED=true`:

| Endpoint | Semantics |
|----------|-----------|
| `POST /api/v1/rag/collections/derivation-repairs/preview` | Builds a stable plan of at most 100 items by bucket/vector condition; the clear token appears only in this response and only its hash is stored |
| `POST /api/v1/rag/collections/derivation-repairs/apply` | Validates repair ID, Collection, token, fingerprint, owner, and ACL; local rebuild and vector enqueue use separate short transactions |
| `GET /api/v1/rag/collections/derivation-repairs/{repairId}` | Recovers durable item results and embedding job IDs after interruption or restart; owner and Collection ACL are rechecked |

A preview normally must start apply within 15 minutes, an operation is bounded
to one hour, and terminal results are retained for 24 hours. Apply does not loop
over synchronous provider calls: it reuses the formal local chunk path and only
persists required vector jobs. A document whose revision, hash, Collection, or
visibility changed after preview is reported as `SKIPPED_CHANGED`; the old plan
is never applied to its new state.

---

---

### `POST /api/v1/rag/documents/batch`

Batch create documents. Optional `embeddingPolicy` (`SYNC` / `ASYNC` / `SKIP`)
overrides the legacy `embed` flag; `ASYNC` enqueues in the same transaction and
returns `embeddingJobId`. Set the top-level `collectionKey` as the default
Collection for all items; an item may provide its own key. An item-level
identity overrides the default after normal ID/key consistency and ACL checks.
Set `embed=true` to embed in the same request.

```json
{
  "collectionKey": "customer-42:manual:v3",
  "embed": true,
  "force": false,
  "documents": [
    { "title": "doc1", "content": "content 1" },
    {
      "title": "doc2",
      "content": "content 2",
      "collectionKey": "customer-42:faq:v1"
    }
  ]
}
```

Deprecated top-level and item-level `collectionId` fields remain compatible.
`POST /documents/batch/create-and-embed` is deprecated; use this endpoint with
`embed=true`.

---

### `DELETE /api/v1/rag/documents/batch`

Batch delete documents.

```json
{
  "documentIds": [1, 2, 3]
}
```

---

### `POST /api/v1/rag/documents/batch/embed`

Batch embed documents (documents must already exist).

```json
{
  "documentIds": [1, 2, 3]
}
```

### `POST /api/v1/rag/documents/batch/embed/stream`

Batch embed documents via SSE streaming with real-time progress events.

**SSE Events:**
- `progress` — `BatchEmbedProgressEvent` with current document index, total docs, phase (PREPARING/CHUNKING/EMBEDDING/STORING/COMPLETED/FAILED), success/cached/failed counts
- `done` — Final confirmation with total count and status
- `error` — Error details (on validation failure)

**Request body:**
```json
{
  "ids": [1, 2, 3]
}
```

**Example SSE progress event:**
```json
{
  "currentDocIndex": 2,
  "totalDocs": 10,
  "currentDocId": 42,
  "phase": "EMBEDDING",
  "current": 5,
  "total": 10,
  "message": "Document 3/10: Generating embedding for chunk 5/10",
  "successCount": 1,
  "failedCount": 0,
  "cachedCount": 1
}
```

---

### `POST /api/v1/rag/documents/upload`

Upload text files and embed in one step. Suitable for direct file submission from frontend.

**Content-Type:** `multipart/form-data`

| Parameter | Type | Required | Description |
|-----------|------|----------|-------------|
| `files` | MultipartFile[] | ✅ | File list (max 100) |
| `collectionKey` | string | No | Preferred target Collection key |
| `collectionId` | long | No | Deprecated numeric Collection ID |
| `force` | boolean | No | `true` = force re-embed |

**Supported file types:** txt / md / json / xml / html / csv / log

**Response:**

```json
{
  "processed": 10,
  "success": 10,
  "failed": 0,
  "results": [
    {
      "filename": "Product Manual.txt",
      "documentId": 1,
      "title": "Product Manual",
      "embedded": true,
      "chunks": 5,
      "error": null
    }
  ]
}
```

---

<a id="pdf-and-file-artifact-apis"></a>

### PDF And File Artifact APIs

`POST /api/v1/rag/files/pdf` converts one PDF and stores the original,
`default.md`, and extracted assets under a new UUID path in `fs_files`. It does
not create a searchable RAG document. The legacy `collection` form field is
currently ignored; it is not a RAG `collectionKey`.

`GET /api/v1/rag/files/tree?path=...` lists direct files and synthetic
directories. Each entry includes:

| Field | Type | Description |
|-------|------|-------------|
| `name` | string | Last path segment |
| `path` | string | Full virtual path |
| `type` | string | `file` or `directory` |
| `mimeType` | string/null | File MIME type; null for directories |
| `size` | long | Bytes; zero for directories |
| `createdAt` | timestamp/null | File storage time; for a directory, the latest time among descendant files |

`POST /api/v1/rag/files/{uuid}/embed` reads `{uuid}/default.md`, creates or
reuses a RAG document by the stable
`pdf-import:{uuid}/default.md` source, and triggers embedding. Repeating the
same UUID/source reuses one logical document. Different UUIDs create distinct
documents even when converted content is identical. The content hash remains
the embedding-freshness signal; it is no longer the PDF identity.
`POST /api/v1/rag/files/pdf-to-rag` combines import and RAG registration.

The data-layer relationship and WebUI behavior are documented in
[File Management, PDF Import, And RAG Integration](file-management-and-pdf-rag.md).

#### PDF-to-RAG Collection Scope

The following multipart endpoints prefer `collectionKey`; deprecated
`collectionId` remains compatible:

- `POST /api/v1/rag/files/pdf-to-rag`
- `POST /api/v1/rag/files/{uuid}/embed`

`embed=false` on `/pdf-to-rag` returns JSON immediately. `embed=true`, or
omitting `embed`, returns an SSE progress stream. For `/{uuid}/embed`,
`embed=sync` returns JSON and `embed=sse`, or omission, returns SSE. If both
Collection identifiers are supplied, they must match.

The legacy `collection` parameter on `POST /api/v1/rag/files/pdf` is unrelated
and currently ignored. Imports always use a UUID directory. It is not a RAG
Collection identity.

---

### `GET /api/v1/rag/documents/{id}/versions`

Get document version history (recorded automatically when content_hash changes, newest first).

| Parameter | Type | Default | Description |
|-----------|------|---------|-------------|
| `page` | int | 0 | Page number |
| `size` | int | 20 | Page size |

**Response:**

```json
{
  "documentId": 1,
  "totalVersions": 5,
  "page": 0,
  "size": 20,
  "versions": [
    {
      "versionNumber": 5,
      "contentHash": "a1b2c3...",
      "title": "Introduction to Spring AI",
      "size": 2048,
      "changeType": "CONTENT_CHANGED",
      "createdAt": "2026-04-03T00:30:00Z"
    }
  ]
}
```

---

### `GET /api/v1/rag/documents/{id}/versions/{versionNumber}`

Get a specific version of a document (includes content snapshot).

**Response:**

```json
{
  "versionNumber": 3,
  "contentHash": "d4e5f6...",
  "title": "Introduction to Spring AI",
  "content": "Full content of version 3...",
  "size": 1024,
  "changeType": "INITIAL",
  "createdAt": "2026-04-02T10:00:00Z"
}
```

---

## Collections — Knowledge Base Management

### `POST /api/v1/rag/collections`

Create a Collection. `collectionKey` is required and follows the identity
contract above. Duplicate keys, including keys retained by soft-deleted
Collections, return `409`.

```json
{
  "collectionKey": "medical-knowledge-base",
  "name": "Medical Knowledge Base",
  "description": "Medical domain document collection",
  "embeddingModel": "BAAI/bge-m3",
  "dimensions": 1024,
  "enabled": true,
  "metadata": {}
}
```

The response contains both internal `id` and external `collectionKey`.

Automated provisioning should send one caller-generated `Idempotency-Key` for
the logical create command and reuse that same key after timeout, response
loss, process restart, or retry through another service instance:

```http
POST /api/v1/rag/collections
Idempotency-Key: collection-create-20260826-0001
```

- A request without the header preserves the legacy `200` response.
- The first keyed create returns `201`.
- An exact replay by the same authenticated owner returns `200` and
  `X-RAG-Idempotent-Replay: true`.
- Reusing the same owner/key with different effective create semantics returns
  `409 IDEMPOTENCY_KEY_REUSED`.
- An invalid header returns `400 IDEMPOTENCY_KEY_INVALID`.
- If keyed provisioning is disabled or its ledger cannot be trusted, the
  request fails closed with `503`; it never falls back to an unkeyed create.

Replay returns the operation's Collection in its current state and with its
current document count. A later update is therefore visible, and a
soft-deleted Collection is returned with `deleted=true`; replay never restores
or recreates it. Replay also does not emit another Collection-create audit.
Keys are isolated by server-derived provisioning owner. Only hashes and the
canonical request fingerprint are stored; the raw key and request body are
not persisted.

---

### `GET /api/v1/rag/collections`

Paginated collection query.

| Parameter | Type | Default | Description |
|-----------|------|---------|-------------|
| `offset` | int | 0 | Number of collections to skip; aligned to `limit` and echoed as the effective value |
| `limit` | int | 20 | Maximum number of collections to return; capped at 200 |
| `name` | string | | Optional collection-name filter |
| `query` | string | | Case-insensitive substring match on name or exact stored key text |
| `enabled` | boolean | | Optional enabled-state filter |

Restricted API keys see only their allowed Collections.

---

### By-Key Lifecycle Routes

These are the preferred lifecycle endpoints. URL-encode `collectionKey` as a
query parameter:

- `GET /api/v1/rag/collections/by-key?collectionKey=...`
- `PUT /api/v1/rag/collections/by-key?collectionKey=...`
- `DELETE /api/v1/rag/collections/by-key?collectionKey=...`
- `POST /api/v1/rag/collections/by-key/restore?collectionKey=...`
- `GET /api/v1/rag/collections/by-key/documents?collectionKey=...`
- `POST /api/v1/rag/collections/by-key/documents?collectionKey=...`
- `GET /api/v1/rag/collections/by-key/export?collectionKey=...`

The update body contains only mutable fields: `name`, `description`,
`embeddingModel`, `dimensions`, `enabled`, and `metadata`. Supplying
`collectionKey` in an update body returns `400`; renaming a key is not
supported.

Delete is a soft delete and unlinks legacy documents without deleting documents
or embeddings. A Collection containing any document with a nonblank
`externalId` returns `409`, because unlinking would destroy the
`collectionKey + sourceNamespace + externalId` identity. Use the guarded
preview/apply flow below when an entire Collection must be permanently
removed; do not simulate purge with ordinary soft delete. The key remains
reserved. Restore preserves the same key and does not re-link legacy documents
automatically.

---

### Guarded Collection Purge And Retirement

This capability is disabled by default. Read
`GET /api/v1/rag/integration-capabilities` first and expose or call the flow
only when `features.optional.collectionPurge=true`. Allowed identities are the
environment root and database `ADMIN`. Auth-disabled mode additionally needs
an explicit local-development flag and a direct loopback Servlet peer; forwarded
address headers are not trusted.

Create a short-lived preview first:

```http
POST /api/v1/rag/collections/by-key/purge/preview?collectionKey=customer-42%3Amanual%3Av3
```

The response contains no document body. It reports document, embedding,
version, keyword-derived, feedback, audit, and affected Chat-session counts,
plus a one-time `confirmationToken`, fingerprint, Collection version, Chat
commit-fence version, and expiry timestamps. Clients must not log or persist
the plaintext token.

After reviewing the unchanged plan, submit:

```json
{
  "collectionKey": "customer-42:manual:v3",
  "previewId": "33333333-3333-4333-8333-333333333333",
  "confirmationToken": "returned-only-by-preview",
  "fingerprint": "sha256",
  "expectedCollectionVersion": 7,
  "expectedChatCommitFenceVersion": 12
}
```

```http
POST /api/v1/rag/collections/by-key/purge
```

Apply revalidates the owner, token, fingerprint, versions, active Sync
Runs/repairs, live Chat leases, and complete reference indexes in one
transaction. A changed plan, active write, or configured-limit breach returns
`409` without partial deletion. Success returns `status=RETIRED`, deleted
document counts, `deletedAt`, `purgedAt`, and the final Collection version. An
exact replay during the result-retention window returns the same minimal
result; after cleanup it returns a stable preview unavailable/expired conflict.

Purge physically removes all local, external, and JSON documents in the
Collection together with embeddings, jobs, versions, keyword chunks, and
derived state. Feedback referencing a target document is deleted as a whole.
Any persisted Chat session that cited a target document is removed at the
owner/session level, including history, Spring AI memory, summaries, and turn
replay, so copied excerpts in answers or tool results do not remain. Precisely
attributed content-bearing Document/Collection audit rows are also deleted.

The Collection row remains as a minimal retired tombstone: ID, permanent
`collectionKey`, technical embedding profile, versions, and timestamps remain;
the name is fixed and description/metadata are cleared. The key can never be
reused, so this is not anonymization of the stable identifier. `fs_files` has
an independent file-subsystem lifecycle and no reliable Collection foreign key;
purge never guesses ownership from filenames or paths. Restore, writes,
explicit retrieval/Chat, export, and clone return
`409 COLLECTION_ALREADY_RETIRED`. Retrieval without an explicit Collection
scope simply excludes retired tombstones.

Primary errors:

- `403 COLLECTION_PURGE_FORBIDDEN`
- `409 COLLECTION_PURGE_CONFLICT`
- `409 COLLECTION_PURGE_PREVIEW_EXPIRED`
- `409 COLLECTION_PURGE_CONFIRMATION_INVALID`
- `409 COLLECTION_ALREADY_RETIRED`
- `503 COLLECTION_PURGE_DISABLED`

#### Asynchronous purge for large Collections

The synchronous preview/apply routes and their existing `200` responses remain
unchanged. Large Collections use a separate bounded scan and durable operation:

```http
POST /api/v1/rag/collections/by-key/purge/async/preview?collectionKey=customer-42%3Amanual%3Av3
POST /api/v1/rag/collections/by-key/purge/async
```

The async preview is still a synchronous HTTP request. By default it scans at
most 1,000,000 documents and 10,000,000 derived/reference rows, with a 60-second
deadline and a 10-second per-statement timeout. It streams counts and a
fingerprint instead of materializing every target ID in the JVM, and never
issues a token for a partial scan. Limit errors return `422
COLLECTION_PURGE_ASYNC_PREVIEW_LIMIT_EXCEEDED`; exhausted owner/global admission
returns `429` with `Retry-After`; a deadline returns `503
COLLECTION_PURGE_PREVIEW_TIMEOUT` with `Retry-After`. Set the caller's read/request
timeout to the configured preview deadline plus at least 15 seconds. The sample
clients use 150 seconds for this endpoint only; they do not increase the global
timeout for ordinary requests.

Apply uses the same JSON body as the synchronous API and requires one
`Idempotency-Key` header. Reuse the same key when retrying the same logical
request; a different request with that key returns `409 IDEMPOTENCY_KEY_REUSED`.
Acceptance returns `202`, `Location`, `Retry-After`, and a
`LongRunningOperationResponse` receipt:

```http
POST /api/v1/rag/collections/by-key/purge/async
Idempotency-Key: 4c695a13-8f0a-4e0c-92e0-ff2a59c26c43
```

```json
{
  "operationId": "33333333-3333-4333-8333-333333333333",
  "operationKind": "COLLECTION_PURGE",
  "status": "QUEUED",
  "statusUrl": "/api/v1/rag/operations/33333333-3333-4333-8333-333333333333",
  "resultUrl": "/api/v1/rag/operations/33333333-3333-4333-8333-333333333333/result"
}
```

Poll `statusUrl` and read the completed result from `resultUrl`; cancellation is
available at `POST /api/v1/rag/operations/{operationId}/cancel`. Cancellation is
accepted only before the destructive Collection fence commits. The operation
continues recoverable execution after fencing. Applying an async preview through
the legacy synchronous route returns `409
COLLECTION_PURGE_ASYNC_PREVIEW_REQUIRES_ASYNC_APPLY` and never enters the
synchronous deletion transaction. Owner isolation, confirmation, authorization,
and Collection-version checks also apply to the async route.

Minimal Python/Node clients are in
`examples/client-sdk/python/collection_purge_async.py` and
`examples/client-sdk/node/collection-purge-async.mjs`. They use a dedicated
150-second timeout for async preview and shorter timeouts for other requests;
never log or persist the plaintext `confirmationToken`.

---

### `POST /api/v1/rag/collections/clone`

Clone a Collection using stable source and target keys:

```json
{
  "sourceCollectionKey": "customer-42:manual:v3",
  "collectionKey": "customer-42:manual:v4"
}
```

The target key is required and must be unused. Documents are copied with
pending processing status; embeddings are not copied. Restricted API keys
cannot create, import, or clone Collections.

---

### Collection Documents

List documents with:

```http
GET /api/v1/rag/collections/by-key/documents?collectionKey=customer-42%3Amanual%3Av3
```

Associate one existing document with:

```json
{
  "documentId": 1,
  "expectedDocumentRevision": 3
}
```

sent to:

```http
POST /api/v1/rag/collections/by-key/documents?collectionKey=customer-42%3Amanual%3Av3
```

Because `rag_documents.collection_id` is single-valued, this operation
reassociates or moves an ordinary document that already belongs to another
Collection, without re-embedding it. The caller must be allowed to access both
the source document and target Collection. `expectedDocumentRevision` is
required and must match the document's current public revision; stale writers
receive `409`. Externally managed documents with a
nonblank `externalId` return `409`; keep synchronizing those documents by their
stable `collectionKey + sourceNamespace + externalId` identity instead of moving them through
this compatibility association route.

---

### Collection Export and Import

Export through:

```http
GET /api/v1/rag/collections/by-key/export?collectionKey=customer-42%3Amanual%3Av3
```

**Response:**

```json
{
  "collectionKey": "customer-42:manual:v3",
  "name": "Medical Knowledge Base",
  "description": "Medical domain document collection",
  "embeddingModel": "BAAI/bge-m3",
  "dimensions": 1024,
  "enabled": true,
  "metadata": {},
  "documents": [
    {
      "title": "doc1",
      "content": "...",
      "source": "manual",
      "documentType": "text",
      "metadata": {},
      "size": 1024
    }
  ],
  "exportedAt": "2026-04-03T00:00:00Z",
  "documentCount": 10
}
```

Export is a **streaming response**: the server reads batches of 200 rows with a
`(collection_id, id)` cursor and writes them as it goes, so memory does not grow
linearly with `documents`. The payload shape is unchanged, so existing clients need
no update. Auxiliary headers:

| Header | Meaning |
|--------|---------|
| `X-Rag-Export-Batch-Size` | Always `200` |
| `X-Rag-Export-Documents` | Document count measured before streaming (snapshot) |
| `X-Rag-Export-Planned-Batches` | `ceil(documentCount / 200)` |

Both counts are start-time snapshots. If documents are deleted concurrently, the
emitted `documents` array can be slightly shorter, but the response is always valid
JSON.

---

### `POST /api/v1/rag/collections/import`

Import and create a new Collection with documents from exported JSON data.
`collectionKey` is required. Because export preserves the source key and keys
are globally unique, change it before importing as a second Collection.

**Request body:** Use the JSON data returned by `/export`, with the target
`collectionKey`.

**Response:**

```json
{
  "id": 5,
  "collectionKey": "customer-42:manual:import-2026-08",
  "name": "Medical Knowledge Base",
  "importedDocuments": 10,
  "documentCount": 10
}
```

Import is a **content-level rebuild**, not a database-level restore:

- The export JSON contains Collection metadata plus document content, metadata, and
  source identity. It **does not contain chunk text or embedding vectors**. Import
  writes documents with `EmbeddingPolicy.SKIP` and does not chunk or embed them.
- For equivalent retrieval results, call
  `POST /api/v1/rag/documents/embed-vector-reembed?embeddingPolicy=SYNC` after
  import. With the same embedding model and deterministic vectors, the same query
  yields the same top-k and scores as the source Collection. The acceptance script
  `scripts/verify-collection-export-roundtrip-e2e.py` compares document counts,
  chunk fingerprints, vector dimensions, and retrieval results item by item.
- External identity `(sourceNamespace, externalId)` is globally unique. When
  rebuilding **in the same database**, change the imported documents'
  `sourceNamespace` (the script uses `roundtrip-copy`); otherwise the import
  matches the source document and updates/relocates it instead of creating an
  independent copy. Cross-database rebuilds may keep the original namespace.
- `/export` is a data export/migration entry point, **not a recoverable backup**.
  Disaster recovery (chunks, vectors, audit, permissions) uses
  [`scripts/rag-backup.py`](backup-restore.md).

---

### Deprecated Numeric Collection Routes

The following compatibility routes remain available but are deprecated in
OpenAPI:

- `GET`, `PUT`, and `DELETE /api/v1/rag/collections/{id}`
- `POST /api/v1/rag/collections/{id}/restore`
- `POST /api/v1/rag/collections/{id}/clone?collectionKey=...`
- `GET /api/v1/rag/collections/{id}/documents`
- `POST /api/v1/rag/collections/{id}/documents`
- `GET /api/v1/rag/collections/{id}/export`

They have the same ACL, immutability, soft-delete, and target-key rules as the
preferred routes. For a restricted key, `GET /{id}` returns `404` for an
invisible ID, matching a missing ID and blocking numeric-ID enumeration.
Restricted callers may previously have received `403`; they must now treat
`404` as "missing or invisible". Unrestricted callers and deployments with
authentication disabled are unchanged.

---

## Evaluation — Retrieval Evaluation

### `POST /api/v1/rag/evaluation/evaluate`

Execute a single retrieval evaluation.

---

### `POST /api/v1/rag/evaluation/batch`

Execute batch evaluations.

---

### `GET /api/v1/rag/evaluation/metrics/calculate`

Calculate retrieval metrics (Precision, Recall, MRR, etc.).

---

### `GET /api/v1/rag/evaluation/report`

Get evaluation report.

---

### `GET /api/v1/rag/evaluation/history`

Get evaluation history.

---

### `GET /api/v1/rag/evaluation/metrics/aggregated`

Get aggregated metrics.

---

### `POST /api/v1/rag/evaluation/feedback`

Submit user feedback.

```json
{
  "query": "What is RAG?",
  "feedbackType": "helpful",
  "comment": "Accurate answer",
  "rating": 5
}
```

---

### `GET /api/v1/rag/evaluation/feedback/stats`

Get feedback statistics.

---

### `GET /api/v1/rag/evaluation/feedback/history`

Get feedback history.

---

### `GET /api/v1/rag/evaluation/feedback/type/{feedbackType}`

Query feedback by type.

---

## Managed Quality Suites

Available by default; set `RAG_EVALUATION_MANAGED_SUITES_ENABLED=false` to
disable it. Disabled servers return `503 EVALUATION_SUITES_DISABLED`. A suite version is immutable after
creation. Relevant documents must use
`collectionKey + sourceNamespace + externalId`; omitted `sourceNamespace`
defaults to `default`. Internal document IDs are not a durable goldenset
identity.

| Endpoint | Description |
|----------|-------------|
| `POST /api/v1/rag/evaluation/suites` | Create a suite |
| `GET /api/v1/rag/evaluation/suites` | List suites for the current principal |
| `GET /api/v1/rag/evaluation/suites/{suiteKey}` | Get one suite owned by the current principal |
| `POST /api/v1/rag/evaluation/suites/{suiteKey}/versions` | Import an immutable version |
| `POST /api/v1/rag/evaluation/runs` | Create a PENDING run |
| `GET /api/v1/rag/evaluation/runs/{runId}` | Get a run and its case results |
| `GET /api/v1/rag/evaluation/runs/compare` | Compare two runs of the same version |
| `POST /api/v1/rag/evaluation/semantic` | Optional Spring AI FactChecking/Relevancy adapter; returns `DISABLED` when unavailable |
| `POST /api/v1/rag/evaluation/semantic/batch` | Same adapter for a bounded batch of items |

Citation validation checks request-local `[cN]` and legacy `[SN]` tokens. Compare marks `environmentDrift`
when the embedding profile, code revision, or corpus snapshot differs; drift is
not reported as a quality improvement.

Definitions remain immutable per version. Omitting `task` preserves `RETRIEVAL`, so existing
requests and suite definitions need no migration. Answer-level cases may add
`task: "KNOWLEDGE_QA"`, `requiredFacts`, `forbiddenFacts`, `evidenceExpectation`, and an optional
`judge` block; the `scope` and external-identity fields remain unchanged. `evidenceExpectation`
supports `SUFFICIENT` and `INSUFFICIENT`, with the latter allowing an empty `relevant` list.

`KNOWLEDGE_QA` invokes the real `KNOWLEDGE` Chat path only when an Evaluation Run is explicitly
started. Source coverage, required/forbidden facts, insufficient-evidence declaration, and citation
validity form the deterministic hard gate; judge status, model, score, and error are supporting
metrics only. Case metrics also record `retrievalExecuted`, latency, usage, and failure reasons;
compare returns numeric metric deltas for two runs of the same version. The response shape is
additive: existing fields are not removed or renamed.

QA case metrics additionally expose `actualModel` (provider-reported name, or configured name when absent),
`modelRef` (route alias), `modelAttribution` (`PROVIDER_RESPONSE` / `CONFIGURED_DEFAULT` / `UNKNOWN`), `modelDefaults` (non-sensitive sampling/length defaults), and `evidenceAssessment` (including safe-answer
application), plus the `modelSafetyRefusal` boolean, not answer text. The repeated quality gate additionally verifies actual model/full configuration identity;
existing compare `environmentDrift` still covers code, embedding profile and corpus snapshots only.
See [quality acceptance](quality-production-acceptance.md).

---

## A/B Tests — Experiment Management

### `GET /api/v1/rag/ab/experiments`

One page of experiments across **every status**, newest first. Query parameters
`page` (default 0) and `size` (default 20, capped at 200). Returns the paging
envelope `{ items, page, size, totalElements, totalPages }`.

Added in Batch 932. The WebUI's experiment list called exactly this path and
**no handler served it**, so the whole page was a set of 404s against a real
server. The envelope rather than a bare array is the point: an array cannot say
how many experiments exist past the page, and a list that stops at the page size
reads as "that is all of them".

This is deliberately not an alias for `GET /experiments/running`. The list shows
DRAFT, PAUSED and STOPPED badges, so answering it with the running subset would
have quietly hidden an experiment the user had just created.

Each item carries `sampleCount`: how many results have actually been **recorded**
for that experiment. `minSampleSize` is the configured minimum and is a different
number with a different meaning — do not substitute one for the other. The list
reads the whole page's counts with one grouped query, not one count per row.

### `GET /api/v1/rag/ab/experiments/{id}`

One experiment by id. Returns `404 NOT_FOUND` when it does not exist.

Added in Batch 932, for the same reason: the detail view called this path and
there was no handler behind it.

### `POST /api/v1/rag/ab/experiments`

Create an A/B experiment.

### `PUT /api/v1/rag/ab/experiments/{id}`

Update an experiment.

### `POST /api/v1/rag/ab/experiments/{id}/start`

Start an experiment.

### `POST /api/v1/rag/ab/experiments/{id}/pause`

Pause an experiment.

### `POST /api/v1/rag/ab/experiments/{id}/stop`

Stop an experiment.

### `GET /api/v1/rag/ab/experiments/running`

Get running experiments.

### `GET /api/v1/rag/ab/experiments/{id}/variant`

Get experiment variant assignment.

### `POST /api/v1/rag/ab/experiments/{id}/results`

Record experiment results.

### `GET /api/v1/rag/ab/experiments/{id}/analysis`

Get experiment analysis report.

### `GET /api/v1/rag/ab/experiments/{id}/results`

Get experiment results list.

---

## Timestamps — four shapes for one question

Every field here that answers "when did this happen" is typed `string` by the
WebUI, and the API sends **four** different wire shapes for it. Measured across
`spring-ai-rag-api` on 2026-10-06 (Batch 938), counting Java time-typed fields:

| Java type | Fields | JSON shape | Offset? |
|---|---|---|---|
| `LocalDateTime` | 73 | `2026-10-06T19:34:31` | **no** |
| `OffsetDateTime` | 31 | `2026-10-06T19:34:31+08:00` | yes |
| `ZonedDateTime` | 15 | `2026-10-06T19:34:31+08:00` | yes |
| `Instant` | 8 | `2026-10-06T11:34:31Z` | yes (UTC) |

`ApiPrincipalResponse.createdAt`, `ApiKeyResponse.createdAt`,
`DocumentVersionResponse.createdAt` and their siblings are `LocalDateTime`, so they
arrive with **no zone at all**. ECMAScript reads such a value in the *browser's*
timezone, which means the same field renders differently for a reader in Shanghai
and a reader in Berlin, and its meaning depends on which zone the server's JVM
was in.

The WebUI handles this as well as it can without guessing: `src/utils/time.ts`
parses all four shapes and renders a value it cannot read as `—` rather than as
the string `Invalid Date`. **It cannot recover an offset that was never sent.**
Making the offset travel is an API change with external business clients attached
(`docs/business-client-integration.md`), so it is recorded here as a decision for a
person rather than changed in a WebUI batch.

Whichever Java type a field uses, the **server clock is pinned to UTC** (see
[configuration.md](configuration.md#time-zone-and-time-semantics)):
`LocalDateTime` fields are offset-free UTC wall-clock values and `Instant` fields
carry `Z`. JSON never contains a server-local offset. Date/time query parameters
accept both `2026-11-04T10:00:00Z` and `2026-11-04T10:00:00+00:00`.

## Alerts — Monitoring & Alerting

Every route in this section belongs to the operator control plane. Environment
root, database `ADMIN`, legacy static, and auth-disabled direct-loopback
callers are allowed. A database `NORMAL` principal receives a generic
`403 FORBIDDEN` before alert data is read.

### `GET /api/v1/rag/alerts/active`

Get active alerts, at most `limit` records (default 200, capped at 1000), ordered
by `firedAt DESC, id DESC`. Unresolved alerts accumulate, so this endpoint is
bounded rather than unbounded. V57-managed `API_PRINCIPAL_EXPIRY` alerts expose
the server-authoritative `conditionState` and a low-sensitivity `metrics`
projection:

```json
[{
  "id": 42,
  "alertType": "API_PRINCIPAL_EXPIRY",
  "alertName": "Managed API principal expiry",
  "message": "Managed API principal rag_p_example is in WARNING phase and expires at 2026-09-20T00:00+08:00[Asia/Shanghai]",
  "severity": "WARNING",
  "status": "ACTIVE",
  "conditionState": "WARNING",
  "metrics": {
    "principalId": "rag_p_example",
    "principalRole": "NORMAL",
    "expiresAt": "2026-09-20T00:00+08:00[Asia/Shanghai]",
    "timeZone": "Asia/Shanghai",
    "phase": "WARNING",
    "secondsRemaining": 1987200,
    "policyVersion": 3
  },
  "firedAt": "2026-08-27T12:00:00+08:00"
}]
```

At most one active expiry alert exists per principal, with phase transitions
updating the same row. Extending expiry beyond the warning window or revoking
the principal resolves it automatically. Responses exclude raw credentials,
hashes, principal names, Collection allow-lists, quotas, and business payloads.
The time field is `firedAt`, not `triggeredAt`.

### `GET /api/v1/rag/alerts/notification-deliveries`

Lists V58 durable provider-delivery receipts with keyset pagination. Optional
parameters:

- `status`: `PENDING`, `IN_PROGRESS`, `RETRY_WAIT`, `DELIVERED`, `FAILED`, or
  `SUPERSEDED`;
- `provider`: `EMAIL` or `DINGTALK`;
- `alertId`: a positive integer;
- `limit`: 1–100, default 50;
- `cursor`: the opaque `nextCursor` returned by the previous page and bound to
  the current filters.

```json
{
  "notificationsEnabled": true,
  "durableDeliveryEnabled": true,
  "configuredProviders": ["DINGTALK"],
  "items": [{
    "id": "8abf1f68-7ed4-4fca-b33e-2c9cb22c8d87",
    "alertId": 42,
    "notificationVersion": 2,
    "provider": "DINGTALK",
    "status": "DELIVERED",
    "attemptCount": 2,
    "attemptBudget": 8,
    "manualRetryCount": 0,
    "nextAttemptAt": "2026-08-28T09:00:00+08:00",
    "lastErrorCode": null,
    "lastHttpStatus": 200,
    "lastAttemptAt": "2026-08-28T09:00:31+08:00",
    "deliveredAt": "2026-08-28T09:00:31+08:00",
    "createdAt": "2026-08-28T09:00:00+08:00",
    "updatedAt": "2026-08-28T09:00:31+08:00"
  }],
  "limit": 50,
  "hasMore": false,
  "nextCursor": null
}
```

The three mode fields make an empty page distinguish global notification
disablement, compatible direct delivery, no configured provider, and durable
mode with no receipts. Responses exclude provider endpoints, recipients,
payloads, leases, secrets, error bodies, and stack traces.

### `POST /api/v1/rag/alerts/notification-deliveries/{deliveryId}/retry`

Adds one current configured attempt-budget cycle to a `FAILED` delivery and
requeues it without resetting `attemptCount`. `PENDING`, `RETRY_WAIT`, and
`IN_PROGRESS` return the current receipt without duplicate enqueue.
`DELIVERED`, `SUPERSEDED`, unavailable providers, and stale managed source
states return `409 ALERT_NOTIFICATION_DELIVERY_CONFLICT`; a stale managed
receipt is first committed as `SUPERSEDED`. Successful and idempotent responses
are `200`.

### `GET /api/v1/rag/alerts/history`

Get alert history with the existing time, severity, and alert-type filters.

### `GET /api/v1/rag/alerts/stats`

Get alert statistics.

### `POST /api/v1/rag/alerts/{alertId}/resolve`

Resolve an alert.

### `POST /api/v1/rag/alerts/silence`

Silence an alert.

### `POST /api/v1/rag/alerts/fire`

Manually trigger an alert (for testing).

### `GET /api/v1/rag/alerts/slos`

Get all SLO definitions.

### `GET /api/v1/rag/alerts/slos/{sloName}`

Get details of a specific SLO. Requires the `startDate`/`endDate` query parameters
(ISO-8601 date-time). An unparseable date returns `400`; an unknown `sloName` still
returns `200` with a zero-valued status rather than 404.

### `POST /api/v1/rag/alerts/slos`

Create a new SLO configuration.

**Request body:**
```json
{
  "sloName": "latency_p99",
  "sloType": "LATENCY",
  "targetValue": 200.0,
  "unit": "ms",
  "description": "P99 latency should be under 200ms",
  "enabled": true
}
```

**Response:** `201 Created` with created SLO config.

### `PUT /api/v1/rag/alerts/slos/configs/{sloName}`

Update an existing SLO configuration.

**Request body:** Same as POST.

**Response:** `200 OK` with updated SLO config, or `404 Not Found`.

### `DELETE /api/v1/rag/alerts/slos/configs/{sloName}`

Delete an SLO configuration.

**Response:** `204 No Content`, or `404 Not Found`.

### `GET /api/v1/rag/alerts/slos/configs`

List all SLO configurations.

**Response:** Array of SLO config objects.

### `GET /api/v1/rag/alerts/silence-schedules`

List all silence schedules.

### `POST /api/v1/rag/alerts/silence-schedules`

Create a new silence schedule.

**Request body:**
```json
{
  "name": "weekend-maintenance",
  "alertKey": "high-latency",
  "silenceType": "RECURRING",
  "startTime": "2026-04-10T02:00:00+08:00",
  "endTime": "2026-04-10T04:00:00+08:00",
  "description": "Scheduled maintenance window",
  "enabled": true
}
```

**Response:** `201 Created` with created schedule.

### `GET /api/v1/rag/alerts/silence-schedules/{name}`

Get a specific silence schedule.

### `PUT /api/v1/rag/alerts/silence-schedules/{name}`

Update a silence schedule.

### `DELETE /api/v1/rag/alerts/silence-schedules/{name}`

Delete a silence schedule.

**Response:** `204 No Content`.

---

## Health — Health Checks

### `GET /api/v1/rag/health`

Service health check.

**Response:**

```json
{
  "status": "UP",
  "timestamp": "2026-08-15T16:00:00Z",
  "components": {
    "database": "UP",
    "pgvector": "UP",
    "tables": "UP",
    "cache": "UP"
  }
}
```

The detailed component endpoint is `GET /api/v1/rag/health/components`. It
returns the same component names with latency, extension, table-count, and
cache details.

---

## Cache — Cache Monitoring

### `GET /api/v1/rag/cache/stats`

Get embedding cache statistics.

**Response:**

```json
{
  "hitCount": 1523,
  "missCount": 478,
  "hitRate": 0.761,
  "totalRequests": 2001,
  "cacheSize": 342,
  "timestamp": "2026-04-03T10:00:00Z"
}
```

### `DELETE /api/v1/rag/cache/invalidate`

Admin endpoint: clear the embedding Caffeine cache, forcing subsequent embedding requests to call the remote API again.

**Response:**

```json
{
  "cleared": 42,
  "message": "Cache invalidated"
}
```

**Field descriptions:**

| Field | Type | Description |
|-------|------|-------------|
| `cleared` | int | Number of cache entries cleared |
| `message` | string | Human-readable status |

---

## Metrics — RAG Metrics Monitoring

### `GET /api/v1/rag/metrics`

Get RAG service key metrics summary (request count, success rate, retrieval result count, token consumption).

**Response:**

```json
{
  "totalRequests": 1523,
  "successfulRequests": 1498,
  "failedRequests": 25,
  "successRate": 0.984,
  "totalRetrievalResults": 8764,
  "totalLlmTokens": 245321
}
```

**Field descriptions:**

| Field | Type | Description |
|-------|------|-------------|
| `totalRequests` | long | Total requests since service startup |
| `successfulRequests` | long | Successful requests (LLM returned normally) |
| `failedRequests` | long | Failed requests (LLM call exception) |
| `successRate` | double | Success rate (successful/total) |
| `totalRetrievalResults` | long | Cumulative retrieval result count |
| `totalLlmTokens` | long | Cumulative LLM token consumption |

---

### `GET /api/v1/rag/usage`

Get durable model-invocation usage aggregated over an inclusive UTC date
range. This endpoint requires `RAG_READ`. A normal database principal can
query only its own events. An ADMIN or environment root can query all
principals, or one selected principal through `principalId`.

The default range is the latest 30 UTC calendar days. The maximum range is
366 days. `from` and `to` use `YYYY-MM-DD`; both endpoints are inclusive.
Configured costs are estimates based on the model price snapshot captured at
invocation start. They are not provider invoices, billing records, or
hard-limit settlement data.

**Query parameters:**

| Parameter | Type | Required | Description |
|-----------|------|----------|-------------|
| `from` | date | No | Inclusive UTC start date; defaults to 30 days before `to` |
| `to` | date | No | Inclusive UTC end date; defaults to today in UTC |
| `principalId` | string | No | Requested principal scope; ADMIN/root only may select another principal |
| `tenantScope` | string | No | `current` / `TENANT`: also return tenant-scoped aggregates.
  Aggregation is restricted to the tenant of the request context; arbitrary
  tenant IDs are not accepted and a missing tenant context fails closed.
  Omitted for backward compatibility (no tenant totals in the response) |

The response carries `tenantTotals` only when `tenantScope` is present;
a missing tenant context is rejected (fail closed). Tenant aggregates are
filtered strictly by the current tenant and never include other tenants' data.

**Response:**

```json
{
  "recordingEnabled": true,
  "localLostEventsSinceStart": 0,
  "scope": {
    "type": "SELF",
    "principalId": "rag_p_service"
  },
  "from": "2026-08-01",
  "to": "2026-08-27",
  "totals": {
    "logicalExecutionCount": 12,
    "invocationCount": 18,
    "succeededCount": 16,
    "failedCount": 1,
    "cancelledCount": 1,
    "promptTokens": 12500,
    "completionTokens": 3800,
    "totalTokens": 16300,
    "usageAvailableCount": 17,
    "usageUnavailableCount": 1,
    "pricingUnavailableCount": 2,
    "costUnavailableCount": 3
  },
  "costs": [
    {
      "unit": "CONFIGURED_MODEL_COST",
      "configuredCost": 0.24560000,
      "invocationCount": 18,
      "costAvailableCount": 15
    }
  ],
  "byModel": [
    {
      "modelRef": "openrouter/example-model",
      "totals": {}
    }
  ],
  "byPurpose": [
    {
      "purpose": "CHAT",
      "totals": {}
    }
  ],
  "byMode": [
    {
      "mode": "KNOWLEDGE",
      "totals": {}
    }
  ],
  "byDay": [
    {
      "day": "2026-08-27",
      "totals": {}
    }
  ]
}
```

Each nested `totals` object has the same fields as the top-level `totals`.
`byModel`, `byPurpose`, `byMode`, and `byDay` are returned in stable
ascending order. The purpose values are `CHAT`, `QUERY_TRANSFORM`,
`QUERY_EXPAND`, and `SUMMARY`; the mode values are `PLAIN`, `KNOWLEDGE`, and
`AGENT`.

`localLostEventsSinceStart` counts events that this process could not confirm
because its bounded recorder timed out, was rejected, or encountered a
database failure. It is process-local and is not a substitute for a durable
missing-event count. When provider usage or configured pricing is unavailable,
the corresponding counters increase and token/cost values are not guessed.
The ledger never stores prompts, answers, tool payloads, credentials, or
exception bodies.

---

### `GET /api/v1/rag/metrics/slow-queries`

Get slow query statistics from the database connection pool (HikariCP). Returns aggregated stats and recent slow query records.

Requires `rag.slow-query.enabled = true`.

**Response:**

```json
{
  "totalQueryCount": 15234,
  "totalQueryDurationMs": 4567890,
  "slowQueryCount": 12,
  "thresholdMs": 1000,
  "averageQueryDurationMs": 300,
  "recentSlowQueries": [
    {
      "timestampMs": 1712123456789,
      "sql": "SELECT * FROM rag_embeddings WHERE ...",
      "durationMs": 2345
    }
  ]
}
```

**Field descriptions:**

| Field | Type | Description |
|-------|------|-------------|
| `totalQueryCount` | long | Total query count since service startup |
| `totalQueryDurationMs` | long | Total query duration in ms |
| `slowQueryCount` | long | Number of queries exceeding threshold |
| `thresholdMs` | long | Configured slow query threshold in ms |
| `averageQueryDurationMs` | long | Average query duration in ms |
| `recentSlowQueries` | array | Last N slow query records (configurable via `rag.slow-query.keep-count`) |

---

### `GET /api/v1/rag/metrics/slo`

Get API SLO compliance metrics per endpoint using a sliding time window. Tracks p50/p95/p99 latency and compliance percentage against per-endpoint thresholds.

Requires `rag.slo.enabled = true`.

**Scope:** the report covers the endpoints named in the SLO threshold table
(`rag.slo.thresholds`, defaulting to `rag.search.post`, `rag.search.get`,
`rag.chat.ask`, `rag.chat.stream` and `rag.documents.embed`) — *not* every timed
endpoint. The interceptor measures all 81 `@Timed` endpoints, but an endpoint
absent from the threshold table is never surfaced here, so adding an SLO goal
means adding its threshold.

`POST /api/v1/rag/chat/ask` and its alias `POST /api/v1/rag/chat` both report
under `rag.chat.ask`: they are the same operation, and they share one timer so
that traffic split across the two URLs is judged against one threshold instead
of appearing as two independent streams.

**Response:**

```json
{
  "enabled": true,
  "windowSeconds": 300,
  "endpoints": [
    {
      "endpoint": "rag.search.post",
      "method": "POST",
      "thresholdMs": 500,
      "compliancePercent": 98.5,
      "requestCount": 1523,
      "sloCount": 1500,
      "breachCount": 23,
      "stats": {
        "p50Ms": 45.2,
        "p95Ms": 380.5,
        "p99Ms": 490.0,
        "minMs": 12.3,
        "maxMs": 1200.5,
        "avgMs": 87.4
      }
    }
  ]
}
```

**Field descriptions:**

| Field | Type | Description |
|-------|------|-------------|
| `enabled` | boolean | Whether SLO tracking is active |
| `windowSeconds` | int | Sliding time window size in seconds |
| `endpoints[].endpoint` | string | Endpoint identifier (e.g., `rag.search.post`) |
| `endpoints[].method` | string \| null | HTTP method observed on the requests counted here. It is read off the live request, not inferred from the endpoint name — names do not follow a method-suffix convention (`rag.documents.embed` is POST, `rag.collection.update` is PUT). `null` when the endpoint has no recorded traffic in the window: nothing observed, so nothing is claimed. |
| `endpoints[].thresholdMs` | long | SLO threshold in milliseconds |
| `endpoints[].compliancePercent` | double | Percentage of requests within SLO (0–100). An endpoint with no traffic in the window reports `100`, which is not evidence of health — check `requestCount`. |
| `endpoints[].requestCount` | int | Total requests in the window |
| `endpoints[].sloCount` | int | Requests meeting SLO |
| `endpoints[].breachCount` | int | Requests breaching SLO |

---

## Models — Runtime Model Selection

### `GET /api/v1/rag/models`

Get provider/model references that can be sent in `ChatRequest.model`.

**Response:**

```json
{
  "multiModelEnabled": true,
  "defaultProvider": "minimax",
  "defaultModel": "minimax/MiniMax-M2.7",
  "availableProviders": ["openrouter", "minimax"],
  "fallbackChain": ["openrouter/xiaomi/mimo-v2-pro"],
  "models": [
    {
      "ref": "openrouter/xiaomi/mimo-v2-pro",
      "provider": "openrouter",
      "providerName": "OpenRouter",
      "modelId": "xiaomi/mimo-v2-pro",
      "name": "MiMo V2 Pro",
      "apiType": "openai-completions",
      "available": true,
      "reasoning": false,
      "contextWindow": 600000,
      "maxTokens": 32000,
      "capabilities": {
        "streaming": true,
        "toolCalling": true
      },
      "source": "configured"
    },
    {
      "ref": "minimax/MiniMax-M2.7",
      "provider": "minimax",
      "providerName": "MiniMax",
      "modelId": "MiniMax-M2.7",
      "name": "MiniMax M2.7",
      "apiType": "anthropic-messages",
      "available": true,
      "reasoning": false,
      "contextWindow": 200000,
      "maxTokens": 8192,
      "capabilities": {
        "streaming": true,
        "toolCalling": false
      },
      "source": "configured"
    }
  ]
}
```

Models that are configured but missing credentials remain in the list with
`available: false` and an `unavailableReason`.

`available` is a **configuration** fact, not a liveness fact. It is computed
without contacting the provider: a model is available when its provider is
enabled, its `baseUrl` is non-blank, its `apiType` is supported, its declared
context limits are positive, and its API key resolves to a non-blank string.
**A key that the provider rejects still reports `available: true`** — a wrong
or revoked credential is indistinguishable here from a working one. Probing
liveness would mean a real provider call per model on every list request, so
this is deliberate; treat `available` as "configured" and let the first real
request be the thing that finds out.

One case *is* detected at list time: a **placeholder that was never
resolved**. A provider config file that does not come through Spring's binder
(for example `.dev/models.json`, read by `MultiModelConfigLoader`) can carry
`"apiKey": "${SOME_KEY}"` verbatim, and `Environment.resolvePlaceholders` leaves
a placeholder it cannot resolve as written — non-blank, so a blank check waves
it through. Such a provider is reported `available: false` with
`unavailableReason: "provider API key placeholder ${SOME_KEY} was not
resolved"`, naming the variable rather than sending the literal text to the
provider as a credential. Pinned by
`ConfiguredChatModelFactoryTest#unresolvedPlaceholderApiKey_isNotAvailableAndTheReasonNamesTheVariable`.
A key that merely contains `$` is still a key and is not affected. Pinned by
`ConfiguredChatModelFactoryTest#presentApiKey_isReportedAvailableWithoutContactingTheProvider`.

`capabilities.streaming` defaults to `true` when omitted for backward
compatibility. `capabilities.toolCalling` defaults to `false` and must be
explicitly enabled only after the concrete upstream model/endpoint has been
verified. `AGENT` mode requires Tool Calling; the WebUI uses this field to
disable incompatible selections.

### `GET /api/v1/rag/models/{provider}`

Get a provider summary and its model-level entries.

**Path parameters:**

| Parameter | Type | Description |
|-----------|------|-------------|
| `provider` | string | Provider identifier such as `openrouter` or `minimax` |

**Response (provider exists):**

```json
{
  "available": true,
  "details": {
    "provider": "openrouter",
    "available": true,
    "displayName": "OpenRouter",
    "models": [
      {
        "ref": "openrouter/xiaomi/mimo-v2-pro",
        "modelId": "xiaomi/mimo-v2-pro",
        "available": true,
        "capabilities": {
          "streaming": true,
          "toolCalling": true
        }
      }
    ]
  }
}
```

**Response (provider not found):** `404 Not Found`

### `POST /api/v1/rag/models/compare`

Compare responses from multiple model references in parallel.

**Request body:**

```json
{
  "query": "Explain the basic principles of quantum computing",
  "providers": [
    "openrouter/xiaomi/mimo-v2-pro",
    "minimax/MiniMax-M2.7"
  ],
  "timeoutSeconds": 30
}
```

| Field | Type | Required | Description |
|-------|------|----------|-------------|
| `query` | string | ✅ | Query text |
| `providers` | string[] | ✅ | Provider or `provider/model` references to compare |
| `timeoutSeconds` | int | ❌ | Per-model timeout in seconds (default 30) |

**Response:**

```json
{
  "query": "Explain the basic principles of quantum computing",
  "providers": [
    "openrouter/xiaomi/mimo-v2-pro",
    "minimax/MiniMax-M2.7"
  ],
  "results": [
    {
      "modelName": "openrouter/xiaomi/mimo-v2-pro",
      "success": true,
      "response": "Quantum computing is...",
      "latencyMs": 1200,
      "promptTokens": 50,
      "completionTokens": 180,
      "totalTokens": 230,
      "error": null
    },
    {
      "modelName": "minimax/MiniMax-M2.7",
      "success": true,
      "response": "The core of quantum computing is...",
      "latencyMs": 950,
      "promptTokens": 50,
      "completionTokens": 165,
      "totalTokens": 215,
      "error": null
    }
  ]
}
```

### `GET /api/v1/rag/metrics/models`

Get per-model invocation metrics (call count, error rate).

**Response:**

```json
{
  "multiModelEnabled": true,
  "models": [
    {
      "provider": "openai",
      "calls": 1523,
      "errors": 25,
      "errorRate": 0.016,
      "displayName": "OpenAI (DeepSeek/Compatible)"
    },
    {
      "provider": "minimax",
      "calls": 234,
      "errors": 3,
      "errorRate": 0.013,
      "displayName": "MiniMax"
    }
  ]
}
```

---

## Client Errors — WebUI Error Reporting

### `POST /api/v1/rag/client-errors`

Receive and record client-side errors from the WebUI for server-side aggregation and analysis. Used by the WebUI ErrorBoundary component.

**Request body:**

```json
{
  "errorType": "Error",
  "errorMessage": "Cannot read properties of undefined",
  "stackTrace": "TypeError: Cannot read properties of undefined\n    at Chat.render (Chat.tsx:42:10)",
  "componentStack": "at Chat (Chat.tsx:38)\nat App (App.tsx:12)",
  "pageUrl": "/webui/chat",
  "sessionId": "sess-abc123",
  "userId": null
}
```

**Field descriptions:**

| Field | Type | Required | Description |
|-------|------|----------|-------------|
| `errorType` | string | Yes | Error type (e.g., `Error`, `TypeError`, `ReferenceError`) |
| `errorMessage` | string | Yes | Error message text |
| `stackTrace` | string | No | JavaScript stack trace (max 8192 chars) |
| `componentStack` | string | No | React component stack trace (max 4096 chars) |
| `pageUrl` | string | No | Page URL where error occurred (max 512 chars) |
| `sessionId` | string | No | WebUI session identifier (max 64 chars) |
| `userId` | string | No | Authenticated user ID (max 64 chars) |

**Response:** `202 Accepted` (empty body)

---

### `GET /api/v1/rag/client-errors/count`

Get the total number of recorded client-side errors.

**Response:**

```json
{
  "count": 42
}
```

**Response fields:**

| Field | Type | Description |
|-------|------|-------------|
| `count` | integer | Total number of recorded client errors |

## Data Governance — Retention And Redacted Audit

### `GET /api/v1/rag/data-governance/policy`

Returns a low-sensitivity policy for the current caller. The response reports the redaction rule
version, retention days, bounded cleanup limits, and caller-visible capabilities. It never includes
provider credentials, database details, prompts, document content, or another principal's data.

The default policy is enabled. The response may add `erasure` and `coordinatorVersion`; older clients
may ignore these fields. Default retention is 400 days for audit logs, 30 days for client errors,
400 days for retrieval evaluations, `rag.memory.message-ttl-days` for chat history, 7 days for
retrieval diagnostics, 400 days for LLM usage, 90 days for integration observations, and 30 days
for terminal budget reservations. A single central coordinator triggers automatic cleanup; it
deletes at most 500 rows per batch and at most 10 batches per category per run.

### `POST /api/v1/rag/data-governance/erasures/preview`

Creates a short-lived, content-free erasure preview for the current principal. The optional scope
contains `targetPrincipalId` (other principals require management authorization), `sessionId`, and
`traceId`. The response contains an `operationId`, category counts, a short-lived
`confirmationToken`, a scope `fingerprint`, and expiry timestamps. It never returns prompts, answers,
document bodies, or credentials.

### `GET /api/v1/rag/data-governance/erasures/{operationId}`

Returns the low-sensitivity status visible to the operation owner, including completed categories,
remaining categories, and stable error codes. An unknown `operationId` (or one owned by a
different principal) returns `404 NOT_FOUND`.

### `POST /api/v1/rag/data-governance/erasures/{operationId}/apply`

The body contains `operationId`, `confirmationToken`, and `fingerprint`. The server validates owner,
preview expiry, confirmation hash, and path/body operation identity. Repeated apply returns the same
terminal result; a partial failure retries only incomplete categories. Ordinary erasure never deletes
audit logs; audit data remains governed by retention.

### `GET /api/v1/rag/audit-logs`

Returns a redacted, paginated audit view for the environment root or a database-backed `ADMIN`
principal. Existing audit details are deliberately omitted from the response; this endpoint does not
return prompt text, provider payloads, secrets, hashes, or document content.

Supported query parameters:

| Parameter | Type | Default | Constraint |
|-----------|------|---------|------------|
| `page` | integer | `0` | `0`–`1000000` |
| `size` | integer | `50` | `1`–`200` |
| `operation` | string | — | maximum 128 characters |
| `entityType` | string | — | maximum 128 characters |
| `entityId` | string | — | maximum 128 characters |
| `from` / `to` | ISO-8601 instant | — | range maximum 31 days |

### Error reliability fields

Native JSON errors retain every historical field and may additionally include `failureClass`.
Before an uncommitted native error response is sent, the server also adds
`X-RAG-Failure-Class`. The stable values are `CLIENT_REQUEST`, `AUTHENTICATION`,
`AUTHORIZATION`, `NOT_FOUND`, `CONFLICT`, `RATE_LIMITED`, `DEPENDENCY_UNAVAILABLE`, `TIMEOUT`,
and `INTERNAL`.

The existing `X-Trace-Id` correlation header remains the HTTP-level guarantee; the body `traceId`
field remains nullable for compatibility. Native SSE `error` events carry `failureClass` because
headers cannot be changed after a `200` streaming response is committed. OpenAI-compatible error
JSON is unchanged.
