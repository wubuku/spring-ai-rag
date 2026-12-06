# MCP Server (Streamable HTTP)

> [English](mcp-server.md) | [Chinese](mcp-server-zh-CN.md)

This repository ships a **disabled-by-default** Streamable HTTP MCP Server at `/mcp`.
It exposes server-curated read-only tools to external agents/services and does not change
the existing REST or OpenAI-compatible interfaces. The legacy `/sse` transport is not provided.

## 1. Capabilities and boundaries

- Transport: Spring AI 1.1.8 + MCP SDK, `spring.ai.mcp.server.protocol=STREAMABLE`, `type=SYNC`.
- Tools:
  - `rag_search_knowledge`: hybrid retrieval inside the authorized scope; **ACL is pushed
    down to the retrieval layer before top-k truncation**.
  - `rag_get_source_evidence`: fetch one authorized chunk with character offsets.
- The default transport is `STREAMABLE` (stateful; `POST /mcp` initialize returns
  `Mcp-Session-Id`), not legacy SSE and not `STATELESS`. Real Codex/Claude `POST /mcp`
  calls therefore do not return 405. Tests rely on the session header, so the default
  stays stateful; stateless deployments may explicitly set
  `spring.ai.mcp.server.protocol=STATELESS` and re-verify separately.

- Both `STREAMABLE` and `STATELESS` expose the same curated tools: the configuration registers
  ordinary and stateless tool specification lists, so `tools/list` stays identical after a protocol switch.

- Chat-side `ToolCallback` beans are not exposed: `spring.ai.mcp.server.tool-callback-converter=false`.
- No knowledge-graph writes, client-side custom tool passthrough, or proposal writes into the index.

## 2. Configuration

```yaml
rag:
  mcp:
    enabled: ${RAG_MCP_ENABLED:false}
    max-results: ${RAG_MCP_MAX_RESULTS:10}
    excluded-probe-limit: ${RAG_MCP_EXCLUDED_PROBE_LIMIT:100}
    max-token-ttl: ${RAG_MCP_MAX_TOKEN_TTL:15m}
```

- `rag.mcp.enabled` drives `spring.ai.mcp.server.enabled` to avoid dual-switch drift.
- `max-token-ttl` defaults to 15 minutes and is hard-capped at 60 minutes; overlong tokens get `401`.
- `excluded-probe-limit` bounds the `excluded_count` probe; beyond it the value is a lower bound.

## 3. Authentication and tenancy

- Only `Authorization: Bearer <short-lived scoped token>` is accepted; query parameters are rejected.
- Every request re-authenticates and re-reads tenant/ACL; no write-time ACL cache.
- Non-`ACTIVE` tenants (`SUSPENDED` / `DISABLED`) get `403` instead of a misleading empty 200.
- `tenantId` comes only from the credential binding; a `tenantId` tool argument is rejected.
- `restricted` is stored explicitly: restricted with an empty allow-list means **zero hits**,
  never a fallback to all collections.

## 4. Retrieval contract

- `rag_search_knowledge` returns `hits[]`, `excluded_count`, and `status`.
- When `hits=[]`:
  - `excluded_count > 0` → `NO_VISIBLE_EVIDENCE`;
  - otherwise → `INSUFFICIENT_EVIDENCE`.
- `excluded_count` reports a count only, never hidden content; it is a bounded lower bound.

## 5. Verification

Real-service smoke (verified 2026-12-05): a disposable pgvector container plus the
`postgresql` profile started the core app; `/actuator/health` was `UP`; `/mcp` initialize
returned `200` with a session id, `tools/list` exposed only the two curated tools, `tools/call`
returned structured `hits/excluded_count/status`, and unauthenticated requests got `401`.

```bash
# Protocol and tool contract (mocked retrieval/credentials)
mvn -pl spring-ai-rag-starter -am test \
  -Dtest=RagMcpServerIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false

# Real STRICT E2E (Testcontainers PG16+pgvector, real RLS/GUC, real MCP SDK client)
mvn -pl spring-ai-rag-starter -am test \
  -Dtest=RagMcpServerStrictE2EIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dmcp.strict.e2e.enabled=true
```

## 6. Known limitations

- Document ingestion/chunking is not re-verified in the MCP E2E; documents and deterministic
  vectors are seeded directly.
- `rag_get_source_evidence` uses a mocked document service in the E2E; argument and ACL
  branches are covered by contract tests.
- `rag_submit_knowledge_proposal` is not implemented (disabled by default, not claimed).
- `/mcp` is not an MVC route, so it is not part of the `ApiRoutePolicyRegistry.describe()` /
  `TenantEndpointDeclarationCatalog` snapshot; `McpTenantAuthFilter` guards per-call tenant
  and ACL instead of relying on MVC endpoint declarations.
