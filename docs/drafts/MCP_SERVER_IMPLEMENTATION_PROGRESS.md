# MCP Server 实施进度账本

> 规划：[mcp-server-implementation-plan-2026-12-05.md](mcp-server-implementation-plan-2026-12-05.md)
> 本文件是本次实施期间**唯一进度账本**；落地后把稳定事实回写长青文档。

## 基线与分支

- 基线：`main` @ `30486141`（本地领先 `origin/main` 1 个提交：规划文档）。
- 特性分支：`feat/mcp-server`，在当前工作区开发，不建 worktree。
- 规划状态：`PLANNING 3/3` 已于 2026-12-05 记录，未修改规划文档。

## 实施中的事实校准（相对规划）

1. Spring AI **1.1.8 没有 `@McpTool` 注解**（已核对 `spring-ai-mcp-annotations-1.1.8.jar`）：
   工具用 MCP SDK `SyncToolSpecification` 显式注册，避免 `@Tool` 被 chat 侧复用。
2. `ToolCallbackConverterAutoConfiguration` 默认会把上下文中**所有** `ToolCallback`
   Bean 暴露给 MCP（已核对 `aggregateToolCallbacks` 字节码）。因此显式设
   `spring.ai.mcp.server.tool-callback-converter=false`，只放行本特性白名单工具。
3. 现有 `KnowledgeSearchTool` / `StaticKnowledgeSearchTool` 是 `@Component ToolCallback`，
   不能被 MCP 自动扫描暴露；只读检索通过调用其底层服务复用。
4. `application.yml` 实际位于 `spring-ai-rag-core/src/main/resources/`，starter 无该文件；
   配置写入 core 的 `application.yml`。
5. `rag_submit_knowledge_proposal` 默认 `false`；提案入口只暴露在 `proposal-enabled=true`
   时，且只返回待人工审核状态，不进入检索索引。

## 阶段记录

| 阶段 | 状态 | 证据 |
|:---|:---|:---|
| Step 1 依赖与开关 | 完成 | 根 pom 声明 `spring-ai-starter-mcp-server-webmvc` 跟随 `${spring-ai.version}`；starter 无版本引入；配置默认关闭 |
| Step 2 逐次 ACL 与租户门禁 | 完成 | `McpTenantAuthFilter` + `McpCallerContext`：逐次重新认证、短时 TTL ≤15min、非 ACTIVE 403、拒绝参数 tenantId |
| Step 3 只读检索工具 | 完成 | `RagMcpTools` 两个显式 `SyncToolSpecification`；先过滤后截断、`excluded_count`、字符偏移证据；converter 关闭 |
| Step 4 集成测试 | 完成 | `RagMcpServerIntegrationTest` 6/6 通过；另见下方真实 STRICT E2E |
| 真实 STRICT E2E | 完成 | `RagMcpServerStrictE2EIntegrationTest` 1/1 通过：一次性 PG16+pgvector、88 迁移、`rag_app NOSUPERUSER NOBYPASSRLS`、真实 RLS/GUC、真实 HybridRetrieverService、真实 MCP SDK 客户端；DB 驱动撤权与租户 SUSPENDED 403 |
| Step 5 文档同步 | 完成 | 新增 `docs/mcp-server-zh-CN.md` / `docs/mcp-server.md`；同步 `AGENTS.md`、`project-context`、`verification-baseline`、`configuration`、`docs/index` 中英成对 |
| 基本硬门槛 | 完成 | 全量 `mvn clean test` **BUILD SUCCESS**（1357 条 Tests run 行）；`mvn -DskipTests verify` 成功；真实服务 `postgresql` profile 启动、`/mcp` 握手/工具/401 全部通过；依赖/文档/悲观锁/diff 门禁通过 |
| 实现 3/3 | 完成 | 三轮只读检查（安全并发 / 契约兼容 / 测试文档交付）均未修改实现，连续 3 次 clean |
| Git 交付 | 暂停 | 按用户先前「暂停提交」指令未 commit/merge/push；工作区保留全部改动 |

## 实施中安全纠偏（2026-12-05）

1. **受限空权限 P0**：`Caller` 显式保存 `restricted`，受限且空白名单走 `noMatches`；
   新增单测覆盖「撤空全部 Collection 权限 → hits=[]」。
2. **召回 P0**：可见 hits 把 ACL 下推到 `RetrievalScope`，不可见文档不进入候选池；
   `excluded_count` 改为独立有界探测（下界语义）；新增 60 条不可见高分文档 + 1 条可见
   文档仍能召回的负例。
3. **TTL 可配置**：`rag.mcp.max-token-ttl`（默认 `15m`，硬上限 `60m`）；新增超长
   TTL 令牌 401 用例。
4. 计划文档已移除业务系统专有名词，改为通用 RAG 表述。
5. **装配位置修正**：MCP 依赖与 `RagMcpServerConfiguration` 放入 `spring-ai-rag-core`
   （可运行应用所在模块）。只放 starter 时，`mvn spring-boot:run -pl spring-ai-rag-core`
   的真实服务 classpath 不含 MCP，实测 `/mcp` 返回 405；迁移后真实服务装配成功。

## 真实 STRICT E2E 证据（2026-12-05）

命令：
```bash
mvn -pl spring-ai-rag-starter -am test \
  -Dtest=RagMcpServerStrictE2EIntegrationTest \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dmcp.strict.e2e.enabled=true
```

结果：`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`（约 10s）。

覆盖：
- 一次性 PostgreSQL 16 + pgvector，Flyway V1–V88 真实迁移；
- app 角色 `rag_app NOSUPERUSER NOBYPASSRLS`，`TenantGucDataSource` 逐连接 GUC；
- 2 个 Collection、61 条文档/向量（60 条不可见高分 + 1 条可见低分）；
- 真实 MCP SDK `HttpClientStreamableHttpTransport` → `/mcp` initialize / tools/list / tools/call；
- 可见结果只含 1 条可见文档，`excluded_count=60`；
- 只改 `rag_api_principal.allowed_collection_ids` 即撤权，下一次调用立即 0 命中；
- 只改 `rag_tenant.status='SUSPENDED'`，边缘返回 403。

仍未覆盖（不得声称已完成）：
- 未跑全量 `mvn clean test` / `mvn verify`；
- ~~未用 `postgresql` profile 启动真实服务做运维级启动验证~~（已完成：一次性 pgvector +
  `postgresql` profile，`/actuator/health=UP`，`/mcp` initialize 200、tools/list 2 个、
  tools/call 结构化返回、无凭据 401）；
- 嵌入模型为测试内确定性向量；文档入库为直接种子，不是真实上传/分块流水线；
- `rag_get_source_evidence` 依赖的文档服务在本 E2E 中为 mock（另由契约测试覆盖参数与 ACL 分支）；
- `/mcp` 不是 MVC 路由，不在 `ApiRoutePolicyRegistry.describe()` / 端点声明快照内；
  已确认由 `McpTenantAuthFilter` 独立守护，并在 [MCP Server](../mcp-server-zh-CN.md) 记录该边界。

## 硬门槛与实现 3/3（2026-12-05）

- `mvn clean test`：**BUILD SUCCESS**，1357 条 `Tests run` 行。
- `mvn -DskipTests verify`：成功（编译、资源、打包链路）。
- 真实服务：一次性 pgvector + `postgresql` profile，`/actuator/health=UP`；
  `/mcp` initialize `200` + session id，`tools/list` 仅 2 个精选工具，
  `tools/call` 返回结构化 `hits/excluded_count/status`，无凭据 `401`。
- 静态门禁：`verify-dependency-versions.mjs`、`verify-project-docs.sh`（24 checks）、
  `verify-no-pessimistic-locks.sh`、`git diff --check` 全部通过。
- 实现检查三轮（只读、互不重叠、无代码改动）：
  1. 安全/并发：`restricted` 显式语义、ACL 下推、TTL 夹紧、ThreadLocal/TenantContext finally 清理；
  2. 契约/兼容：工具白名单、converter 关闭、`/mcp` 端点、参数与状态码；
  3. 测试/文档/交付：全量测试、真实 E2E、服务启动、文档中英成对与静态门禁。

## 已知偏差（相对规划）

1. 规划中的 `@McpTool` 在 Spring AI 1.1.8 不存在；改用显式 `SyncToolSpecification`，
   并关闭自动 tool-callback-converter，更严格地限制暴露面（只放行两个只读工具）。
2. `rag_submit_knowledge_proposal` 未纳入本次实现：规划定位为可选扩展且默认关闭；
   本轮先交付只读检索闭环，提案写入表与人工确认流水线需单独规划，不伪造已实现。
3. `RagMcpServerIntegrationTest` 使用本机 PostgreSQL（默认 `spring_ai_rag_dev`）做真实
   HTTP 握手；凭据与检索服务由测试配置注入，确定性覆盖 ACL 负例。
4. `-Dtest=RagMcpServerIntegrationTest` 在多模块构建需同时带
   `-Dsurefire.failIfNoSpecifiedTests=false`，否则无该测试的模块会报错。
