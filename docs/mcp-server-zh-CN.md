# MCP Server（Streamable HTTP）

> [English](mcp-server.md) | [中文](mcp-server-zh-CN.md)

本仓提供**默认关闭**的 Streamable HTTP MCP Server，端点固定为 `/mcp`，不提供旧版 `/sse`。
它面向外部 Agent / 业务服务，只暴露服务端挑选的只读工具，不改变既有 REST / OpenAI 兼容接口。

## 1. 能力与边界

- 传输：Spring AI 1.1.8 + MCP SDK，`spring.ai.mcp.server.protocol=STREAMABLE`、`type=SYNC`。
- 工具：
  - `rag_search_knowledge`：授权范围内的混合检索；**ACL 下推到检索层后再取 top-k**。
  - `rag_get_source_evidence`：按 `documentId` + `chunkId` 回查原文与字符区间。
- 传输默认 `STREAMABLE`（有会话，`POST /mcp` initialize 返回 `Mcp-Session-Id`），
  不是旧版 SSE，也不是 `STATELESS`；真实 Codex/Claude 直接 `POST /mcp` 不会 405。
  测试依赖会话头，因此不切到 `STATELESS`；如需无状态部署可显式覆盖
  `spring.ai.mcp.server.protocol=STATELESS` 并单独复验。

- `STREAMABLE` 与 `STATELESS` 双模式共用同一批工具：装配同时导出普通与 stateless
  工具规格列表，切换协议后 `tools/list` 仍包含上述两个工具。

- 不暴露 chat 侧 `ToolCallback`：`spring.ai.mcp.server.tool-callback-converter=false`。
- 不实现知识图谱写入、客户端自定义工具透传、提案直接入索引。

## 2. 配置

```yaml
rag:
  mcp:
    enabled: ${RAG_MCP_ENABLED:false}
    max-results: ${RAG_MCP_MAX_RESULTS:10}
    excluded-probe-limit: ${RAG_MCP_EXCLUDED_PROBE_LIMIT:100}
    max-token-ttl: ${RAG_MCP_MAX_TOKEN_TTL:15m}
```

- `rag.mcp.enabled` 同时驱动 `spring.ai.mcp.server.enabled`，避免双开关漂移。
- `max-token-ttl` 默认 15 分钟，硬上限 60 分钟；超限令牌在边缘直接 `401`。
- `excluded-probe-limit` 只用于 `excluded_count` 的有界探测，超过上限时为下界。

## 3. 鉴权与租户

- 只接受 `Authorization: Bearer <short-lived scoped token>`；不接受 query 参数。
- 每次请求重新认证并重新读取租户/ACL，不缓存写时可见名单。
- 租户非 `ACTIVE`（`SUSPENDED` / `DISABLED`）→ `403`，不退化为 200 空结果。
- `tenantId` 只来自凭据绑定；工具 JSON 入参中的 `tenantId` 一律拒绝。
- `restricted` 显式保存：受限且白名单为空等于 **0 命中**，绝不退化为全库。

## 4. 检索契约

- `rag_search_knowledge` 返回 `hits[]`、`excluded_count` 与 `status`。
- `hits=[]` 时：
  - `excluded_count > 0` → `NO_VISIBLE_EVIDENCE`（存在但当前主体不可见）；
  - 否则 → `INSUFFICIENT_EVIDENCE`。
- `excluded_count` 只返回数量，不泄露不可见内容；有界探测结果为下界。

## 5. 验证

真实服务冒烟（2026-12-05 已验证）：一次性 pgvector 容器 + `postgresql` profile 启动 core，
`/actuator/health` 为 `UP`；`/mcp` initialize 返回 `200` 与 session id，`tools/list`
仅返回上述两个工具，`tools/call` 返回结构化 `hits/excluded_count/status`，无凭据为 `401`。

```bash
# 协议与工具契约（mock 检索/凭据）
mvn -pl spring-ai-rag-starter -am test \
  -Dtest=RagMcpServerIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false

# 真实 STRICT E2E（Testcontainers PG16+pgvector、真实 RLS/GUC、真实 MCP SDK 客户端）
mvn -pl spring-ai-rag-starter -am test \
  -Dtest=RagMcpServerStrictE2EIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dmcp.strict.e2e.enabled=true
```

## 6. 已知限制

- 文档入库/分块流水线未在本 MCP E2E 中重复验证；E2E 直接种子文档与确定性向量。
- `rag_get_source_evidence` 的文档服务在 E2E 中为 mock，参数与 ACL 分支另由契约测试覆盖。
- 提案入口 `rag_submit_knowledge_proposal` 尚未实现（默认关闭，不伪造已落地）。
- `/mcp` 不是 MVC 路由，不进入 `ApiRoutePolicyRegistry.describe()` 与
  `TenantEndpointDeclarationCatalog`；它由 `McpTenantAuthFilter` 独立做逐次租户/ACL
  守护，而不是靠 MVC 端点声明。
