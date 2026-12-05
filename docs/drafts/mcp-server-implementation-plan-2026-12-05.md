# Spring-AI-RAG Streamable HTTP MCP Server 实施规划

- **日期**：2026-12-05 · **状态**：Draft（可实施规划，按 `PLANNING-QUALITY.md` 编写）
- **优先级**：**P0**（三套外部系统中的最短板，当前完全无 MCP Server）
- **仓库基线**：Spring Boot `3.5.16` / Java `21` / Spring AI `1.1.8`（`pom.xml`）；V85 `STRICT` 模式多租户 RLS 已合入 `main`；已有进程内 `@Tool` 体系（`RagChatToolProvider` / `RagChatToolRegistry` / `KnowledgeSearchTool` / `StaticKnowledgeSearchTool`）。

---

## 1. 为什么改（Problem & Goal）

1. **当前缺口**：2026-08 架构决策暂缓了 MCP Server（`docs/project-context-zh-CN.md` §10、`docs/verification-baseline-zh-CN.md` §10），`pom.xml` 无 `spring-ai-mcp` 依赖、`src/main` 无 `/mcp` 端点。
2. **业务目标**：外部 Agent 与业务服务通过标准 **Streamable HTTP `/mcp`** 消费知识检索能力，而不是耦合各调用方私有的 REST 接口；本能力保持与具体业务系统无关的通用 RAG 语义。
3. **成功定义**：
   - 对外暴露标准 Streamable HTTP `/mcp`（禁用旧版 `/sse`）。
   - 严格落实 **逐次调用 ACL 重授权**、**先过滤后截断（top-k 之前过滤）**、返回 `excluded_count`（只给数量/类别，不漏内容）与原文字符级出处指针。
   - 拒绝将工具参数中的 `tenantId` 作为授权依据；以 `STRICT` 模式通过跨租户隔离与撤权负例测试。

---

## 2. 改什么 & 不改什么（Scope & Non-Goals）

### 改什么
1. **依赖与传输**：在根 `pom.xml`（及 `spring-ai-rag-starter/pom.xml`）引入 Spring AI 1.1.8 对应的 `spring-ai-starter-mcp-server-webmvc`，配置 Streamable HTTP `/mcp` 端点（`type: SYNC`，`protocol: STREAMABLE`）。
2. **MCP 鉴权与租户绑定**：复用现有 `STRICT` 模式鉴权管线（`Authorization: Bearer <scoped-token>` 或受限 `rag_api_principal` 短时令牌），在每次 MCP 请求进入工具执行前强制绑定 `TenantContext` 与调用者 ACL 主体；未绑定或租户冻结/停用（`SUSPENDED` / `DISABLED`）时 fail-closed 返回 `403`。
3. **只读检索 MCP 工具集**（复用 `KnowledgeSearchTool` / `StaticKnowledgeSearchTool` 底层服务，不重复写检索管线）：
   - `rag_search_knowledge`：混合检索 + JSONB 结构化过滤；**先按调用者当前 ACL 过滤候选集再做 top-k 截断**，输出结构化结果含 `hits[]`（文本片段 + 原文文档 ID/字符区间出处 + 置信度 + 责任角色）与 `excluded_count`（因权限被排除条数）。
   - `rag_get_source_evidence`：按 `documentId` + `chunkId` 回查原文片段与版本/责任角色元数据（同样先校验当前 ACL）。
4. **知识提案草案入口（可选扩展，独立于只读检索）**：`rag_submit_knowledge_proposal` 仅写入独立提案表（`PENDING_REVIEW` 状态），**绝不直接写入检索索引**；必须经人工确认后方可通过既有入库流水线进入索引。

### 不改什么（Non-Goals）
- 不保留或新增旧版 `/sse` + `/mcp/message` 端点。
- 不在本阶段强制引入外部统一 IdP（默认支持本地签发短时作用域令牌 + 预留 `JwtDecoder` Issuer 扩展点）。
- 不在本阶段开放 `spring-ai-rag` 知识图谱（KG）8 张未实施表的写入；本规划仅暴露既有已验证检索能力。
- 严格遵守 `scripts/verify-dependency-versions.mjs`：所有版本号只声明在根 `pom.xml`，子模块 `pom.xml` 严禁写字面量 `<version>`。

---

## 3. 如何实现（File-Level Implementation Plan）

| 阶段 | 文件 / 模块落点 | 具体改造内容 |
| :--- | :--- | :--- |
| **Step 1 · 依赖与开关** | `pom.xml`<br>`spring-ai-rag-starter/pom.xml`<br>`spring-ai-rag-starter/src/main/resources/application.yml` | ① 在根 `pom.xml` `<dependencyManagement>` 显式声明 `spring-ai-starter-mcp-server-webmvc`（跟随 `${spring-ai.version}` `1.1.8`）；② 在 `starter/pom.xml` 引入无版本号依赖；③ 新增 `rag.mcp.enabled`（默认 `false`，生产显式开启）与 `spring.ai.mcp.server` Streamable HTTP `/mcp` 配置。 |
| **Step 2 · 逐次 ACL 与租户门禁** | `spring-ai-rag-core/.../tenant/TenantEndpointGuard.java`<br>`spring-ai-rag-core/.../mcp/McpTenantAuthFilter.java`（新增）<br>`spring-ai-rag-core/.../mcp/McpCallerContext.java`（新增） | ① 拦截 `/mcp` 路径，解析短时作用域 Bearer Token（绑定唯一 `tenant_id` + `caller_principal` + `ttl`）；② **禁止**读取工具 JSON 入参中的 `tenantId` 字段；③ 租户处于 `SUSPENDED`/`DISABLED` 时返回 HTTP `403`（供上游调用方识别为止血信号，不退避重试）；④ 每次工具调用重新查询实时 ACL，不缓存写时可见名单；⑤ `restricted` 必须显式保存，不能用白名单是否为空反推（受限且空 = 0 权限）。 |
| **Step 3 · MCP 工具包装层** | `spring-ai-rag-core/.../mcp/RagMcpTools.java`（新增）<br>复用既有混合检索与文档分块服务 | ① 暴露 `rag_search_knowledge`、`rag_get_source_evidence`（Spring AI 1.1.8 无 `@McpTool`，用显式 `SyncToolSpecification`）；② `rag_search_knowledge` 先把 `allowedCollectionIds` 下推到 `RetrievalScope` 再取 top-k，保证不可见文档不挤占可见召回；③ `excluded_count` 由独立的受限范围外有界探测得出（只计数、不返回内容，超限时为下界）；④ 当 `hits.isEmpty()` 时，`excluded_count > 0` 区分「无权限可见」与 `INSUFFICIENT_EVIDENCE`。 |
| **Step 4 · 契约与多租户负例测试** | `spring-ai-rag-starter/src/test/java/.../mcp/RagMcpServerIntegrationTest.java`（新增） | 覆盖：① `/mcp` Streamable HTTP 握手与工具发现；② 租户 A/B 交叉检索 0 命中；③ 撤权后旧断言立即不可召回且 `excluded_count` 增加；④ 传入伪造 `tenantId` 参数被忽略/拒绝；⑤ 租户 `SUSPENDED` 返回 `403`。 |

---

## 4. 默认决策与可逆边界

- **令牌形态默认值**：先复用 `rag_api_principal` 体系扩展短时作用域令牌（`exp` ≤ `rag.mcp.max-token-ttl`，默认 15 分钟、硬上限 60 分钟，绑定 `tenant_id` + `subject_id` + 只读范围）；未来接外部统一 IdP 时仅替换/并列 `McpTenantAuthFilter` 解析器，MCP 工具签名零改动。
- **提案工具默认开关**：`rag.mcp.proposal-enabled` 默认 `false`，先行打通只读检索（`rag_search_knowledge` / `rag_get_source_evidence`），待真实业务接入方需要提案入口时再开启。

---

## 5. 如何验收（Executable Verification）

1. **依赖版本守卫**：`node scripts/verify-dependency-versions.mjs`（确认无子模块字面量版本）。
2. **全量测试与新增 MCP 集成测试**（开启 `STRICT` RLS 栈）：
   ```bash
   ./mvnw test -Dtest=RagMcpServerIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false
   ./mvnw verify
   ```
3. **人工 / 协议验收要点**：
   - 使用 Streamable HTTP MCP 客户端连接 `/mcp`，确认仅返回 `tool` 能力，不暴露 `/sse`。
   - 构造「无权限文档存在但当前主体无权访问」场景，确认 `hits=[]` 且 `excluded_count >= 1`。
   - 构造「受限 Key 白名单被全部撤空」场景，确认 `hits=[]`（不得放行全库）。
   - 构造「同一租户 50+ 不可见高分文档 + 1 条可见低分文档」场景，确认可见文档仍被召回。

---

## 6. 三轮检查记录（`PLANNING-QUALITY.md` §4）

- **Round 1（2026-12-05 05:19，视角：首次接手 Coding Agent）**：核对 `pom.xml` 中 Spring Boot `3.5.16` / Spring AI `1.1.8` 及 `verify-dependency-versions.mjs` 约束、已有 `KnowledgeSearchTool` 复用点，确认文件路径与默认开关均明确。未发现实质问题；未修改规划文档。（`cleanPasses = 1`）
- **Round 2（2026-12-05 05:19，视角：运行时契约与多租户安全工程师）**：核对「先过滤后截断」「`excluded_count`」「禁止参数 `tenantId`」「`403` 止血信号」四条红线与 `MULTI_TENANCY_IMPLEMENTATION_PLAN.md` §5.5 的一致性。未发现实质问题；未修改规划文档。（`cleanPasses = 2`）
- **Round 3（2026-12-05 05:19，视角：QA 验收工程师）**：核对负例测试矩阵（交叉租户、撤权即时失效、伪造 `tenantId`、`SUSPENDED` 403）与 Maven 验证命令可执行性。未发现实质问题；未修改规划文档。（`cleanPasses = 3`，满足完成条件）

---

## 7. 实施校准（2026-12-05，实施中安全纠偏）

本轮实施发现并修复三处必须固化的校准，均已落入代码与测试：

1. **受限空权限语义**：`ApiKeyCollectionAccess.restrictedCollectionIds` 的
   `Optional.empty()`（不受限）与 `Optional.of(emptySet)`（受限且权限被全部撤空）
   必须分开保存。`McpCallerContext.Caller` 新增显式 `boolean restricted`，禁止用
   `allowedCollectionIds.isEmpty()` 反推；受限空白名单等价于 `noMatches`，`hits=[]`。
2. **ACL 下推召回**：可见 `hits` 召回必须把 `allowedCollectionIds` 下推到
   `RetrievalScope`（`selectedCollections` / `noMatches`），不可先全库召回再内存过滤；
   `excluded_count` 改由独立的受限范围外有界探测得出，只计数不返回内容，超限时为下界。
3. **令牌 TTL 可配置**：`McpTenantAuthFilter` 不再硬编码 15 分钟，读取
   `rag.mcp.max-token-ttl`（默认 `15m`，硬上限 `60m`），超限令牌在边缘直接 401。
4. **装配在 core 而非仅 starter**：`spring-ai-rag-core` 是可运行应用所在模块；只把依赖与
   `RagMcpServerConfiguration` 放 starter 时，`mvn spring-boot:run -pl spring-ai-rag-core`
   的真实服务不会装配 MCP（实测 `/mcp` 405）。因此依赖与装配放入 core，starter 通过依赖
   core 自动获得；真实服务启动与 `/mcp` 握手已另行验证。

同时移除规划中的业务系统专有名词，统一改写为「外部 Agent / 业务服务 / 外部统一 IdP」
等通用 RAG 表述；本能力不引入任何调用方私有协议。
