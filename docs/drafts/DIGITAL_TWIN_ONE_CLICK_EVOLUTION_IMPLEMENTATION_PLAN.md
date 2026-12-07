# 实施规划：Spring AI RAG 一键构建数字分身与多 Agent 智囊平台演进（全阶段 WP0–WP9）

> **状态**：冻结实施规划（待用户批准后进入分支实施）  
> **创建日期**：2026-12-06  
> **前置提案**：[DIGITAL_TWIN_ONE_CLICK_EVOLUTION_RFC.md](DIGITAL_TWIN_ONE_CLICK_EVOLUTION_RFC.md)  
> **配套规范**：[规划、实施与验收工作流](../delivery-workflow-zh-CN.md)、[多租户表归属清单](MULTI_TENANCY_TABLE_CATALOG.md)、[OpenAI 兼容层文档](../openai-compatibility-readiness-zh-CN.md)、[MCP Server 文档](../mcp-server-zh-CN.md)、[文件管理与 PDF RAG 文档](../file-management-and-pdf-rag-zh-CN.md)  
> **唯一进度账本（实施前创建）**：采用独立进度文档 `docs/drafts/DIGITAL_TWIN_ONE_CLICK_EVOLUTION_PROGRESS.md`（跨多阶段、多模块且含前端与 CLI，首次修改业务代码或迁移前写入初始 checkpoint，见 §10）。

---

## 1. 问题与成功标准

### 1.1 业务问题
当前 `spring-ai-rag` 已具备领先的企业级检索底座（`pgvector` HNSW + `pg_jieba`/`pg_trgm` 混合检索 + Rerank + 证据溯源）、STRICT 多租户 RLS、Streamable HTTP `/mcp` 与 OpenAI `/v1/chat/completions` 兼容层，但在“一键构建数字分身与多 Agent 智囊”场景下存在 5 处最后一公里断层：

1. **无法仅凭标准三元组接入智囊**：`OpenAiModelAliasRegistry` 显式不绑定 Collection，导致 Codex / Claude Code / OpenCode 等仅支持填写 `base_url` + `api_key` + `model` 的客户端无法直接对话特定数字分身。
2. **人格配置需改代码发版且无常驻置顶文档**：System Prompt 定制依赖 Java SPI（`DomainRagExtension` / `PromptCustomizer`），且不存在 `Pinned Context` 与分项 Token 预算保护，导致红线护栏、人格视角、当下状态无法 100% 稳定注入，或在小窗口下挤空检索片段。
3. **异构书籍与大体积扫描版 PDF 摄取受限**：`DocumentTextExtractor` 缺少 `epub` / `pptx`；无文本层扫描版 PDF 直接 `422 NO_EXTRACTABLE_TEXT`；同步上传上限默认 20 MB，无法处理百兆扫描书籍。
4. **缺少公开对外发布形态**：`spring-ai-rag-webui` 仅面向已登录内部用户，缺少带 Origin 白名单、共享限流与 AI 免责声明的嵌入式 `widget.js`。
5. **缺少开箱即用的本地目录同步与全量导出工具**：后端已有幂等 `upsert`，但缺少一键 `push` / `export` / `apply` 的官方 CLI 与 WebUI 向导。

### 1.2 成功标准（可观察终态）
全部阶段交付完成后，系统同时满足以下可验证行为：

- **零回归（硬底线）**：所有新增 Feature Flag 默认为 `false`；关闭状态下，单租户、STRICT 多租户、OpenAI 兼容层、MCP Server、文档解析语料测试与外部客户 HTTP 契约门禁 100% 零差异通过。
- **P0 智囊闭环（Phase 1）**：管理员通过 REST API 创建含 `system_prompt`、`default_collection_keys` 与 4 类 `Pinned Documents`（`GUARDRAIL`/`PERSONA`/`STATE`/`EXAMPLE`）的 `Assistant Profile` 后，任意标准 OpenAI SDK 客户端仅配置 `base_url` + `api_key` + `model`（零自定义 Header）即可完成分身流式对话；API Key 越权访问未授权 Collection 时严格 fail-closed 返回 403；超长 Pinned 内容下检索片段最低保底预算不被击穿。
- **P1 摄取与发布闭环（Phase 2）**：纯 Java 确定性解析支持 `.epub` 与 `.pptx`；开启可选 `VlmOcrPdfConverter` 或 `DoclingServePdfConverter` 后，100 MiB 级扫描 PDF 可经异步 `DocumentImportJobs` 无 OOM 完成入库；一行 `<script>` 即可将指定 Profile 发布为 Shadow DOM 嵌入式对话组件（非法 Origin 拒绝、超限流 429、非公开层文档不可检索）；`rag-sync push` 重复执行 100% 幂等，`rag-sync export` → `apply` 可跨租户无损重建分身。
- **P2 一键体验（Phase 3）**：开启 `digital-twin-studio` 开关后，用户在 WebUI 按 4 步向导可在 10 分钟内从空集合产出可同时用于 OpenAI 智囊、MCP 外挂记忆与官网 Embed Widget 的完整数字分身。

---

## 2. 范围与非目标

### 2.1 本次实施范围
- **后端核心（`spring-ai-rag-api` / `spring-ai-rag-core` / `spring-ai-rag-starter`）**：
  - 增量 Flyway 迁移（基线 `V89` 之后顺延，暂定 `V90`–`V92`）与 `TenantTableCatalog.java` 同步登记；
  - `Assistant Profile` 与 `Pinned Documents` 领域模型、CRUD API、`PinnedContextAdvisor` 与分项 Token 预算器；
  - `OpenAiModelAliasRegistry` / `OpenAiRequestRetrievalScopeAdapter` / `OpenAiCompatibilityController` 可选 Profile 绑定扩展；
  - `DocumentTextExtractor` 新增纯 Java `.epub` / `.pptx` 解析；
  - `PdfConverter` SPI 新增 `VlmOcrPdfConverter` 与可选模块 `spring-ai-rag-converter-docling`（`DoclingServePdfConverter`）；
  - 异步大文档导入队列 `DocumentImportJobs`（基于持久化任务租约模式）；
  - 公开 `Embeddable Chat Widget` 配置表、限流/Origin 守卫与公开流式对话端点。
- **前端（`spring-ai-rag-webui`）**：
  - 独立轻量打包产物 `widget.js`（Shadow DOM）；
  - 受开关控制的“数字分身工坊（Digital Twin Studio）”向导与调试台（默认关闭，不改动既有客户页面布局）。
- **独立 CLI（`spring-ai-rag-cli`）**：
  - `rag-sync push` / `export` / `apply` 命令实现。
- **双语长青文档与门禁脚本**：在各阶段验收通过后同步更新对应 `docs/*-zh-CN.md` 与英文版文档。

### 2.2 明确非目标（Non-Goals）
- **不改造现有客户端契约与默认开关**：不修改 `/api/v1/rag/**`、`/v1/**`、`/mcp` 的既有默认行为，不将 `rag.openai-compatibility.enabled`、`parameter-mode`、`ignore-client-tools`、`defer-streaming-for-evidence-safety` 或 `rag.pdf.max-upload-bytes` 的默认值改成新值。
- **不引入 Python 运行时到核心镜像**：核心 `spring-ai-rag` 进程绝不内置 Python、Docling 或 PyTorch；Docling 仅作为可选 HTTP 外部转换器插件存在。
- **不实现多 Agent 编排引擎本身**：本仓只做好“标准 OpenAI 智囊 + MCP 记忆 + Embed Widget”三入口底座，不在本仓内自研 AutoGen/CrewAI 式多 Agent 状态机。
- **不引入悲观锁（`SELECT ... FOR UPDATE`）**：严守仓库 `scripts/verify-no-pessimistic-locks.sh` 红线，所有并发与配额控制均采用 CAS / 租约 / 乐观锁。
- **不在本规划中改造 `spring-ai-rag-operator-console` 商业化计费 UI**：运营方控制台的按租户 Entitlement 开关作为独立后续增强（见决策 D5）。

---

## 3. 现状证据（已核对代码与基线）

以下事实均于 2026-12-06 直接核对本仓源码与脚本：

1. **数据库与多租户基线**：
   - 最新 Flyway 迁移为 `spring-ai-rag-core/src/main/resources/db/migration/V89__oidc_identity_bindings_and_web_sessions.sql`。
   - `com.springairag.core.tenant.TenantTableCatalog` 是所有表归属裁决（`TENANT_PRIVATE` / `PLATFORM_GLOBAL` / `CREDENTIAL`）与 RLS 校验的机器可读唯一真相源；新增表必须先登记 `TenantTableCatalog` 与 `docs/drafts/MULTI_TENANCY_TABLE_CATALOG.md`，否则 `TenantTableCatalogTest` fail-closed 报错。
   - 已有持久化长任务/队列基础设施：`rag_embedding_jobs`、`rag_long_running_operations`、`rag_document_sync_runs`、`rag_api_rate_limit_bucket`、`rag_tenant_quota_window`。
2. **OpenAI 兼容层现状**：
   - `RagOpenAiCompatibilityProperties`（`com.springairag.core.config`）包含 `enabled`（默认 `false`）、`requireExplicitScope`、`parameterMode`（默认 `STRICT`，可选 `LENIENT`）、`ignoreClientTools`（默认 `false`）与 `models` 映射。
   - `OpenAiModelAliasRegistry` 仅读取静态配置 `models`，要求开启兼容层时至少配置 1 个 alias，且 `AliasDefinition` 仅含 `alias/candidates/mode/memory/allowRequestModeOverride/allowRequestMemoryOverride`。
   - `OpenAiRequestRetrievalScopeAdapter.resolve(...)` 仅从 `rag.scope` 与 `X-RAG-Collection-Key` 解析范围，再交由 `CollectionRetrievalScopeResolver.resolve(...)` 结合 `ApiKeyCollectionAccess.currentPolicy(request)` 执行 ACL 校验。
3. **对话与 Prompt 装配链路**：
   - 现有检索 Advisor 位于 `com.springairag.core.advisor`：`QueryRewriteAdvisor`、`HybridSearchAdvisor`、`RerankAdvisor`、`AbstractRagAdvisor`。
   - Prompt 定制入口位于 `ChatExecutionService` 与 `RagChatService`，通过 `PromptCustomizerChain` 调用 `com.springairag.api.service.PromptCustomizer` 与 `DomainRagExtension`。代码库内目前无文档置顶（Pinned Context）实现。
4. **文档抽取与 PDF 流水线**：
   - `com.springairag.core.service.DocumentTextExtractor` 采用**纯 Java、无临时文件、零模型、安全 XML（禁用 XXE）**实现：`PDF`（委托 `PdfTextExtractor`）、`DOCX`（`ZipInputStream` + `word/document.xml` DOM 解析）、`HTML`（`Jsoup`）、`MARKDOWN/TEXT/JSON/XML/CSV/LOG`（UTF-8 / GB18030 回退）；默认 `MAX_CONTENT_BYTES = 20 MB`。目前**不支持 `EPUB` 与 `PPTX`**。
   - `com.springairag.core.service.pdf.PdfConverter` 定义了 `convert(Path, Path)`、`isAvailable()`、`getName()` 三个方法，现有实现为 `MarkerPdfConverter` 与 `PdfBoxConverter`，由 `PdfImportService` 编排；无文本层 PDF 抛出 `NO_EXTRACTABLE_TEXT`（HTTP 422）。
5. **仓库既有质量门禁脚本**：
   - `scripts/verify-openai-compatibility.sh`、`scripts/verify-openai-sdk-e2e.sh`
   - `scripts/verify-multi-tenancy-rls.sh`、`scripts/verify-multi-tenancy-guc.sh`、`scripts/verify-multi-tenancy-redteam.sh`、`scripts/verify-multi-tenancy-quota.sh`、`scripts/verify-multi-tenancy-endpoint-guard.sh`
   - `scripts/verify-no-pessimistic-locks.sh`、`scripts/verify-openapi-breaking-change.mjs`、`scripts/verify-controller-constructor-count.mjs`、`scripts/verify-architecture-boundaries.mjs`、`scripts/verify-project-docs.sh`、`scripts/verify-webui-e2e-mock.sh`、`scripts/business-client-contract-e2e.sh`。

---

## 4. 关键决策收敛（D1–D5 冻结结论）

按规划收敛原则，所有阻断设计的决策均在此冻结推荐方案、依据与可逆边界，实施阶段不再悬而未决：

| 编号 | 决策主题 | 冻结决策 | 理由与依据 | 可逆边界 / 重估触发条件 |
| :--- | :--- | :--- | :--- | :--- |
| **D1** | `Pinned Documents` 归属维度 | **仅绑定在 `Assistant Profile` 维度**（不绑定在 `Collection` 维度） | 同一知识 Collection 常被多个角色复用（如同一批技术文档既服务“严厉架构师”又服务“温和客服”）；绑定在 Profile 上可避免人格互相污染，且与 `rag_assistant_profiles` 生命周期一致。 | 未来若出现“集合级强制合规声明”需求，可增量加 `rag_collection_pinned_documents` 表而不改现有表。 |
| **D2** | Phase 2 OCR 插件优先顺序 | **先落地零 Python 运维的 `VlmOcrPdfConverter`（WP5a），同阶段提供可选模块 `spring-ai-rag-converter-docling`（WP5b）** | `VlmOcrPdfConverter` 纯 Java 实现、直接复用已配置的 LLM Router 多模态模型，部署零额外容器；`DoclingServePdfConverter` 封装为独立可选模块，满足复杂表格/公式客户，互不冲突。 | 两者均实现 `PdfConverter` SPI 并受独立 Feature Flag 控制，可按部署环境任选或级联。 |
| **D3** | `rag-sync` CLI 技术栈 | **采用独立 Maven 子模块 `spring-ai-rag-cli`（Java 21 + Picocli，构建可执行 fat-jar，并预留 GraalVM Native Image 打包脚本）** | 与主仓同语言栈，直接复用 `spring-ai-rag-api` 的 DTO 与校验规则，CI/Maven 构建链路零新增异构工具链；对个人创作者提供一键运行脚本与安装包。 | CLI 仅依赖公开 HTTP API，未来若需 npm/Go 发行版可随时并行封装，不影响服务端契约。 |
| **D4** | Embed Widget 配额计费口径 | **租户总配额池下的 Widget 独立子上限**（同时扣减租户 `rag_tenant_quota_window` 并校验 Widget 级 `daily_token_quota` + 分钟限流） | 既保证租户总成本账本精确一致，又防止官网匿名访客流量打爆企业内部生产 API 额度；全部使用现有 CAS 原子计数，零悲观锁。 | `daily_token_quota` 为 Widget 表可配置字段，支持按单个 Widget 动态调大或置 0 熔断。 |
| **D5** | 多租户特性启停粒度 | **本规划内采用配置级 Feature Flag（默认 `false`）+ 租户表级 `enabled` 字段**；不改动 `operator-console` 商业化 Entitlement UI | 保持 `operator-console` 变更面为零，避免跨控制台耦合拖慢核心交付；租户管理员在开启全局开关后可通过 API 自主启停具体 Profile / Widget。 | 待 Phase 2 稳定后，若运营方需要按租户售卖该特性包，可在 `rag_tenant` 增设 `feature_flags` JSONB 列对接控制台。 |

---

## 5. 约束与不变量（红线清单）

1. **增量 Schema 与 RLS 不变量**：
   - 新增业务表均为 `TENANT_PRIVATE`，必须包含 `tenant_id VARCHAR(64) NOT NULL`、复合唯一键 `(tenant_id, ...)`、tenant-leading 索引、`ENABLE ROW LEVEL SECURITY` + `FORCE ROW LEVEL SECURITY` + 规范 policy，且**先登记 `TenantTableCatalog.java` 再写 Flyway SQL**。
   - 严禁修改现有 76+ 张表的既有列类型、约束或语义；若确需引用 `rag_documents`，遵守 `TenantTableCatalog` 的同域外键与删除语义（文档软删除/清除时，Pinned 引用在查询时自动过滤非活跃文档，不阻塞原有 `collection purge`）。
2. **Fail-Closed 权限交集不变量**：
   - OpenAI 入口：`effectiveCollections = requestedOrProfileCollections ∩ ApiKeyCollectionAccess`。若请求既无显式 scope、命中的 alias 也未绑定 Profile，则完全沿用既有逻辑；若绑定了 Profile 但交集为空，严格返回 HTTP `403`（`collection_not_allowed`）。
   - Pinned 文档运行时加载：必须经过当前事务的 RLS（`tenant_id`）且校验文档所属 Collection 落在 `effectiveCollections` 内（或显式允许的同租户 Profile 专属只读集合），禁止跨集合/跨租户读取。
   - Embed Widget 公开入口：严禁绕过 Origin 白名单；严禁检索非 `public` 可见性或不在 Widget 绑定 Profile 集合内的文档；无 `Authorization` 凭据时以受限匿名 Principal（仅限该 Widget 作用域）进入执行链。
3. **并发与无悲观锁不变量**：
   - 全程禁止 `SELECT ... FOR UPDATE` / `LOCK TABLE`，必须通过 `scripts/verify-no-pessimistic-locks.sh`。
   - 异步导入任务认领（lease）、Widget 配额扣减、Profile 并发编辑均使用乐观锁 `version` 或原子 `UPDATE ... WHERE ... RETURNING` CAS。
4. **成本与资源边界不变量**：
   - `VlmOcrPdfConverter` 必须具备硬上限：`maxPagesPerJob`（默认 500）、`maxConcurrency`（默认 4）、单页超时与总任务超时，且每次 VLM 调用纳入 `rag_llm_usage_event` 用量账本。
   - `DocumentTextExtractor` 新增的 `.epub` / `.pptx` 解析必须延续现有防 ZIP 炸弹与防 XXE 守卫（`MAX_ZIP_ENTRIES = 2000`、解压总字节上限 `64 MB`、`disallow-doctype-decl = true`），且**零新增重型第三方库**（复用现有 JDK `ZipInputStream` + `DocumentBuilderFactory` + `Jsoup`）。
5. **架构与控制器守卫不变量**：
   - 所有位于 `/api/**` 与 `/v1/**` 下的新增 Controller/方法必须显式标注 `@ApiRoutePolicy`（由 `ApiRoutePolicyRegistry` 启动时强制自检，未标注直接拒绝启动）：管理面 `/api/v1/rag/assistant-profiles/**` 与 `/api/v1/rag/embed-widgets/**` 使用 `ApiRoutePolicy.Access.MANAGEMENT`（或按读/写细分），异步导入 `/api/v1/rag/documents/import-jobs/**` 使用 `METHOD_DEFAULT`。
   - 公开匿名 Widget 端点不放在 `/api/**` 之下，统一挂载于独立前缀 `/public/widgets/**`（仅在 `rag.embed-widget.enabled=true` 时注册），由专用 `EmbedWidgetSecurityFilter` 实施 Origin 白名单、租户路由、限流与配额守卫，避免与 `ApiKeyAuthFilter` / `ApiRoutePolicyRegistry` 冲突。
   - 新增 Controller 必须控制构造器注入参数数量，通过 `scripts/verify-controller-constructor-count.mjs` 与 `scripts/verify-architecture-boundaries.mjs`（必要时使用 Facade Service 聚合依赖）。
   - 新增 REST API 必须通过 `scripts/verify-openapi-breaking-change.mjs` 与 `scripts/verify-api-compatibility.sh`。

---

## 6. 目标架构与端到端契约设计

### 6.1 端到端数据流 1：OpenAI “智囊即模型” + Pinned Context + 分项预算

```text
OpenAI 客户端 / Multi-Agent 编排器 (仅传 base_url + api_key + model="twin-ludi")
  │
  ▼ POST /v1/chat/completions
OpenAiCompatibilityController
  ├─ 1. OpenAiModelAliasRegistry.resolve(...)
  │     ├─ 优先查静态 YAML alias；若未命中且 expose-assistant-profiles-as-models=true，
  │     │  查询当前租户 enabled=true 的 AssistantProfile（由 RLS 隔离）
  │     └─ 返回 ResolvedAlias（携带可选 assistantProfileId + defaultCollectionKeys）
  ├─ 2. OpenAiRequestRetrievalScopeAdapter.resolve(rag, request, resolvedAlias)
  │     ├─ 若请求显式传 rag.scope / X-RAG-Collection-Key → 沿用既有解析
  │     ├─ 否则若 resolvedAlias 绑定了 Profile 且 defaultCollectionKeys 非空 → 视为显式受限作用域（满足 requireExplicitScope=true，不退化为全库）
  │     ├─ 否则若 requireExplicitScope=true → 保持既有行为抛 RAG_SCOPE_REQUIRED
  │     └─ 统一委托 CollectionRetrievalScopeResolver 与 ApiKeyCollectionAccess 取交集（空则 403）
  ├─ 3. ChatExecutionService (携带 AssistantProfileContext)
  │     ├─ QueryRewriteAdvisor(+10) → HybridSearchAdvisor(+20) → RerankAdvisor(+30)
  │     ├─ PinnedContextAdvisor(+35, 仅当命中含 Pinned 文档的 Profile 时激活)
  │     │   └─ 按 GUARDRAIL → PERSONA → STATE → EXAMPLE → CUSTOM 顺序装入
  │     ├─ ContextTokenBudgetPlanner
  │     │   ├─ 计算有效窗口 = modelContextWindow - reservedOutputTokens
  │     │   ├─ 保障 Retrieved Chunks 最低保底占比（默认 >= 40%）
  │     │   ├─ Pinned 超限时逆序裁剪（EXAMPLE → CUSTOM → STATE → PERSONA，GUARDRAIL 永不静默丢弃）
  │     │   └─ 记录 pinnedTokens / retrievedTokens / historyTokens / truncatedSections 指标
  │     └─ System Prompt 装配：基础模板 → Profile.systemPrompt → Pinned 区块 → PromptCustomizerChain SPI
  └─ 4. 流式/非流式响应（兼容现有 citationRegistry、X-RAG-Ignored-Parameters 与 usage 契约）
```

### 6.2 增量数据库 Schema 契约（顺延 V89，全量 `TENANT_PRIVATE`）

- **`V90__add_assistant_profiles_and_pinned_documents.sql`**（Phase 1）：
  - `rag_assistant_profiles`：`id BIGSERIAL PK`、`tenant_id VARCHAR(64) NOT NULL`、`profile_key VARCHAR(128) NOT NULL`、`display_name VARCHAR(255) NOT NULL`、`description TEXT`、`system_prompt TEXT NOT NULL`、`default_collection_keys JSONB NOT NULL DEFAULT '[]'`、`default_chat_mode VARCHAR(32) NOT NULL DEFAULT 'KNOWLEDGE'`、`upstream_model_alias VARCHAR(128)`、`retrieval_overrides_json JSONB NOT NULL DEFAULT '{}'`、`context_budget_json JSONB NOT NULL DEFAULT '{}'`、`expose_as_openai_model BOOLEAN NOT NULL DEFAULT FALSE`、`enabled BOOLEAN NOT NULL DEFAULT TRUE`、`version BIGINT NOT NULL DEFAULT 0`、`created_at`、`updated_at`；唯一索引 `(tenant_id, profile_key)` + RLS。
  - `rag_profile_pinned_documents`：`id BIGSERIAL PK`、`tenant_id VARCHAR(64) NOT NULL`、`profile_id BIGINT NOT NULL`、`document_id BIGINT NOT NULL`、`pin_role VARCHAR(32) NOT NULL`（CHECK IN `'GUARDRAIL','PERSONA','STATE','EXAMPLE','CUSTOM'`）、`sort_order INT NOT NULL DEFAULT 0`、`max_tokens_override INT`、`enabled BOOLEAN NOT NULL DEFAULT TRUE`、`created_at`、`updated_at`；唯一索引 `(tenant_id, profile_id, document_id)` + 复合索引 `(tenant_id, profile_id, enabled, sort_order)` + RLS。
- **`V91__add_document_import_jobs.sql`**（Phase 2）：
  - `rag_document_import_jobs`：`id BIGSERIAL PK`、`tenant_id VARCHAR(64) NOT NULL`、`job_uuid VARCHAR(64) NOT NULL`、`collection_key VARCHAR(128) NOT NULL`、`source_namespace VARCHAR(128)`、`external_id VARCHAR(255)`、`filename VARCHAR(512) NOT NULL`、`content_sha256 VARCHAR(64) NOT NULL`、`file_size_bytes BIGINT NOT NULL`、`converter_strategy VARCHAR(64) NOT NULL`、`status VARCHAR(32) NOT NULL`（`QUEUED` / `RUNNING` / `SUCCEEDED` / `FAILED` / `CANCELLED`）、`progress_pages INT NOT NULL DEFAULT 0`、`total_pages INT`、`document_id BIGINT`、`error_code VARCHAR(64)`、`error_message TEXT`、`lease_owner VARCHAR(128)`、`lease_expires_at TIMESTAMPTZ`、`attempt_count INT NOT NULL DEFAULT 0`、`metadata_json JSONB NOT NULL DEFAULT '{}'`、`created_at`、`updated_at`；唯一索引 `(tenant_id, job_uuid)` + 调度索引 `(tenant_id, status, lease_expires_at)` + RLS。
- **`V92__add_embed_widgets.sql`**（Phase 2）：
  - `rag_embed_widgets`（`TENANT_PRIVATE`，ENABLE + FORCE RLS）：`id BIGSERIAL PK`、`tenant_id VARCHAR(64) NOT NULL`、`widget_key VARCHAR(64) NOT NULL`、`assistant_profile_id BIGINT NOT NULL`、`display_name VARCHAR(255) NOT NULL`、`allowed_origins JSONB NOT NULL DEFAULT '[]'`、`welcome_message TEXT`、`disclaimer_text TEXT NOT NULL`、`show_citations BOOLEAN NOT NULL DEFAULT TRUE`、`rate_limit_per_minute INT NOT NULL DEFAULT 20`、`daily_token_quota BIGINT NOT NULL DEFAULT 100000`、`visibility_filter VARCHAR(32) NOT NULL DEFAULT 'public'`、`theme_json JSONB NOT NULL DEFAULT '{}'`、`enabled BOOLEAN NOT NULL DEFAULT TRUE`、`version BIGINT NOT NULL DEFAULT 0`、`created_at`、`updated_at`。
  - `rag_embed_widget_directory`（冻结为 `CREDENTIAL` 类别，无 RLS，与 `rag_api_key` 同类）：仅存 `widget_key PK`、`tenant_id NOT NULL`、`enabled BOOLEAN`；公开请求按 `widget_key` 精确查找确定 `tenant_id` 后，立即切入该租户 GUC/RLS 读取完整 `rag_embed_widgets`（完全遵循 V80/V89 认证早于租户解析的模式）。
  - `rag_embed_widget_quota_window`（冻结为 `PLATFORM_GLOBAL` 类别，无 RLS，与 V84 `rag_tenant_quota_window` 同类）：按 `(tenant_id, widget_key, utc_day)` 主键记账 `reserved_tokens` / `settled_tokens`，全量使用 CAS 原子预留/结算，零悲观锁。

### 6.3 端到端数据流 2：分层文档摄取与异步大文档导入

- **同步上传路径（既有 `/api/v1/rag/documents/upload` 与 `/api/v1/rag/documents/upsert`）**：
  - `DocumentTextExtractor` 新增 `Format.EPUB` 与 `Format.PPTX`：
    - `EPUB`：校验 ZIP 魔数 → 读 `META-INF/container.xml` → 定位 `content.opf` → 按 `<spine>` 顺序读取章节 XHTML → 用既有 `Jsoup` 转为结构化 Markdown（保留 `#`/`##` 标题与段落），零外部依赖。
    - `PPTX`：校验 ZIP 魔数 → 按页码自然序读取 `ppt/slides/slide{N}.xml` 与可选 `ppt/notesSlides/notesSlide{N}.xml` → 用安全 `DocumentBuilderFactory` 提取 `<a:t>` 文本与表格，输出 `## Slide {N}` 区块，零新增 POI 依赖。
  - 同步上传 20 MB 上限与无文本层 PDF 返回 `422 NO_EXTRACTABLE_TEXT` 的既有契约 **100% 不变**。
- **异步导入路径（新增 `/api/v1/rag/documents/import-jobs`，默认受 `rag.import-jobs.enabled=false` 保护）**：
  - 接收 Multipart 流式落盘至受控临时目录（上限独立配置 `rag.import-jobs.max-upload-bytes`，默认 `150MB`）→ 计算 SHA-256 → 写入 `rag_document_import_jobs(QUEUED)` 立即返回 `202 Accepted` 与 `jobUuid`。
  - 后台 `DocumentImportJobWorker`（通过 CAS 抢占 `lease_owner`/`lease_expires_at`，无悲观锁）按策略路由：
    1. 文本型 PDF / EPUB / PPTX / DOCX → 直接纯 Java 提取；
    2. 扫描版 PDF → 按配置优先调用 `VlmOcrPdfConverter`（PDFBox 逐页渲染 PNG + 有界并发调用多模态模型）或 `DoclingServePdfConverter`（HTTP POST 至 `docling-serve`）；
    3. 产出结构化 Markdown 后调用既有 `ExternalDocumentService.upsert(...)`（若提供 `sourceNamespace` + `externalId`）或 `DocumentMutationService`，完成后清理临时文件并标记 `SUCCEEDED`。
- **认知元数据推荐约定（Schema-on-Write，不破坏老客户）**：
  - 支持在 `metadata` JSONB 中传入 `attribution`（`self`/`quoted`/`ai_dialogue`/`co_authored`）、`published_at`、`source_type`、`visibility_tier`（`public`/`internal`/`private`）；当 `Assistant Profile` 开启 `attributionGuardEnabled=true` 时，系统提示词与检索上下文块会显式标注片段的 `attribution` 与 `published_at`，避免模型将引用或 AI 对话归为本人观点。

### 6.4 端到端数据流 3：公开 Embed Widget

```text
宿主网站 (<script src=".../public/widgets/widget.js" data-widget-key="wgt_xxx"></script>)
  │
  ▼ POST /public/widgets/{widgetKey}/chat (SSE)
EmbedWidgetSecurityFilter → EmbedWidgetPublicController (仅 rag.embed-widget.enabled=true 时注册)
  ├─ 1. 查 rag_embed_widget_directory(widgetKey) → 404/403 若不存在或未启用 → 提取 tenant_id
  ├─ 2. 切入 tenant_id GUC/RLS → 读 rag_embed_widgets 与绑定 rag_assistant_profiles
  ├─ 3. Origin/Referer 精确匹配 allowed_origins（不匹配直接 403）
  ├─ 4. 共享限流（widgetKey + 客户端 IP，复用 PostgreSQL UTC 固定分钟桶）+ Widget 日配额 & 租户总配额 CAS 预留
  ├─ 5. 强制叠加 visibility_tier = widget.visibility_filter（默认 'public'）到检索过滤器
  ├─ 6. 走 ChatExecutionService 流式输出（附带 disclaimer_text 与按需脱敏的 citations）
  └─ 7. 流结束后 CAS 结算实际 Token 用量并释放多余预留
```

---

## 7. 全阶段分步实施计划（WP0–WP9）

每个工作包（WP）均按依赖顺序排列，具备明确的代码锚点、预期产物与可独立验证的退出条件。

### Phase 0：基线守卫与非破坏性契约锁定

#### WP0：回归基线确认与开关骨架
- **代码锚点**：`RagProperties`、`RagOpenAiCompatibilityProperties`、现有验证脚本。
- **预期产物**：
  - 创建唯一进度账本 `docs/drafts/DIGITAL_TWIN_ONE_CLICK_EVOLUTION_PROGRESS.md` 并写入初始基线 checkpoint（commit SHA、测试数据库、隔离端口）。
  - 跑通基线门禁，确认零历史红灯。
- **退出条件**：`mvn clean compile test-compile`、`scripts/verify-openai-compatibility.sh`、`scripts/verify-multi-tenancy-rls.sh`、`scripts/verify-no-pessimistic-locks.sh` 全绿并记入进度账本。

---

### Phase 1（P0）：智囊闭环（`Assistant Profile` + `Pinned Context` + OpenAI 绑定）

#### WP1：`Assistant Profile` 与 `Pinned Documents` Schema、表登记及 CRUD API
- **依赖**：WP0
- **代码锚点**：
  - `com.springairag.core.tenant.TenantTableCatalog` + `docs/drafts/MULTI_TENANCY_TABLE_CATALOG.md`
  - 新增 `V90__add_assistant_profiles_and_pinned_documents.sql`
  - 新增 `RagAssistantProfileProperties`（`rag.assistant-profiles.enabled=false`）
  - 新增 `AssistantProfileEntity` / `ProfilePinnedDocumentEntity` / Repository / `AssistantProfileService` / `AssistantProfileController`（`/api/v1/rag/assistant-profiles/**`）
- **核心逻辑**：
  - CRUD + 乐观锁 `version`；保存 Profile 时校验 `default_collection_keys` 合法性；绑定 Pinned 文档时校验文档存在、属于当前租户且当前 API Key 有权访问，并对过长 `GUARDRAIL` 返回校验告警。
- **退出条件**：
  - `TenantTableCatalogTest` 与 PostgreSQL 真实 Flyway 迁移通过；
  - `AssistantProfileIntegrationTest` 覆盖 CRUD、乐观锁冲突（409）、跨租户 RLS 隔离（STRICT 模式）与默认关闭时 404/不可达。

#### WP2：`PinnedContextAdvisor` 与分项 Token 预算治理
- **依赖**：WP1
- **代码锚点**：
  - 新增 `com.springairag.core.advisor.PinnedContextAdvisor`、`ContextTokenBudgetPlanner`
  - 增量接入 `com.springairag.core.chat.ChatExecutionService` 与 `com.springairag.core.config.RagChatService`（保留 `PromptCustomizerChain` 最终执行顺序）
- **核心逻辑**：
  - 无 Profile 命中时零开销直通；
  - 有 Profile 命中时加载启用且活跃的 Pinned 文档（过滤已软删/归档文档），按 `GUARDRAIL → PERSONA → STATE → EXAMPLE → CUSTOM` 组装；
  - 执行分项 Token 预算切分（保底 Retrieved Chunks ≥ 40%，逆序裁剪 Pinned，`GUARDRAIL` 永不静默丢弃），输出 Micrometer 指标与结构化诊断字段；若开启 `attributionGuardEnabled`，在检索上下文块中附加 `[attribution=..., published_at=...]` 提示。
- **退出条件**：
  - 单元与集成测试验证：排序确定性、保底预算保护、超长 `EXAMPLE` 裁剪但 `GUARDRAIL` 保留、软删文档自动跳过、老链路零变化。

#### WP3：`OpenAiModelAlias` 绑定 Profile 与“三元组直连智囊”闭环
- **依赖**：WP1、WP2
- **代码锚点**：
  - `com.springairag.core.config.RagOpenAiCompatibilityProperties`（新增 `exposeAssistantProfilesAsModels=false` 及静态 `ModelAlias.assistantProfileKey` 可选字段）
  - `com.springairag.core.openai.OpenAiModelAliasRegistry`
  - `com.springairag.core.openai.OpenAiRequestRetrievalScopeAdapter`
  - `com.springairag.core.controller.OpenAiCompatibilityController`
- **核心逻辑**：
  - 保留 `OpenAiModelAliasRegistry` 启动校验：当 `exposeAssistantProfilesAsModels=false` 时仍强制要求至少配置 1 个静态 alias；仅当 `exposeAssistantProfilesAsModels=true` 时允许静态 `models` 为空并由租户动态 Profile 提供模型；
  - `GET /v1/models` 在 `exposeAssistantProfilesAsModels=true` 时合并列出当前租户启用的 Profile 模型；
  - `POST /v1/chat/completions` 仅传 `model=<profile-key>` 且无显式 scope 时，若 Profile 绑定了非空 `default_collection_keys`，视为已提供显式受限作用域（兼容 `requireExplicitScope=true`）并与 `ApiKeyCollectionAccess` 取交集（空交集返回 403 `collection_not_allowed`）；若 Profile 的 `default_collection_keys` 为空且 `requireExplicitScope=true`，仍返回 `RAG_SCOPE_REQUIRED`；
  - 与既有 `parameter-mode=LENIENT` + `ignore-client-tools=true` 无缝协同。
- **退出条件**：
  - `OpenAiAssistantProfileIntegrationTest`（含红队越权 403、STRICT 多租户隔离、流式/非流式、`LENIENT` 忽略 tools）；
  - 既有 `scripts/verify-openai-compatibility.sh` 与 `scripts/verify-openai-sdk-e2e.sh` 100% 通过。

---

### Phase 2（P1）：分层文档摄取、公开 Embed Widget 与官方 `rag-sync` CLI

#### WP4：纯 Java 零依赖补齐 `.epub` 与 `.pptx` 确定性解析
- **依赖**：WP0（可与 Phase 1 并行，无 Schema 依赖）
- **代码锚点**：
  - `com.springairag.core.service.DocumentTextExtractor`（新增 `Format.EPUB`、`Format.PPTX` 及 `epubText` / `pptxText`）
  - `DocumentParsingCorpusAcceptanceTest`（扩展确定性语料库：正常中文 EPUB、多页含备注 PPTX、伪造扩展名、ZIP 炸弹/XXE 负例、空内容负例）
- **退出条件**：
  - 纯 Java 零新增外部依赖，通过 `DocumentParsingCorpusAcceptanceTest` 与 `scripts/verify-upload-boundaries-e2e.py`。

#### WP5：可插拔 OCR 转换器（WP5a `VlmOcrPdfConverter` + WP5b `DoclingServePdfConverter`）
- **依赖**：WP0
- **代码锚点**：
  - `com.springairag.core.service.pdf.PdfConverter`、`PdfImportService`、`RagPdfProperties`
  - WP5a：`com.springairag.core.service.pdf.VlmOcrPdfConverter`（`@ConditionalOnProperty(prefix="rag.pdf.converters.vlm-ocr", name="enabled", havingValue="true")`，PDFBox 逐页渲染 + 有界并发调用 VLM + 用量记账）
  - WP5b：独立可选子模块 `spring-ai-rag-converter-docling`（`DoclingServePdfConverter`，`@ConditionalOnProperty(prefix="rag.pdf.converters.docling-serve", name="enabled", havingValue="true")`，HTTP 客户端调用 `docling-serve`）
- **退出条件**：
  - 默认关闭时扫描版 PDF 仍严格 `422 NO_EXTRACTABLE_TEXT`；
  - Mock VLM / Mock Docling Serve HTTP 集成测试验证成功转写、超页数/超时有界失败、单页失败语义与零内存泄漏；
  - `spring-ai-rag-core` 不引入任何 Docling/Python 依赖。

#### WP6：大文档异步导入队列（`DocumentImportJobs`）
- **依赖**：WP4、WP5
- **代码锚点**：
  - `TenantTableCatalog.java` + `V91__add_document_import_jobs.sql`
  - 新增 `RagImportJobProperties`（`rag.import-jobs.enabled=false`，`maxUploadBytes=150MB`）
  - 新增 `DocumentImportJobEntity` / Repository / `DocumentImportJobService` / `DocumentImportJobWorker`（CAS lease 认领、超时回收、取消、幂等去重）/ `DocumentImportJobController`（`POST/GET/DELETE /api/v1/rag/documents/import-jobs`）
- **退出条件**：
  - PostgreSQL 集成测试验证大文件流式落盘、异步状态机（`QUEUED → RUNNING → SUCCEEDED/FAILED/CANCELLED`）、Worker 崩溃后租约过期重领、STRICT 跨租户隔离、同步上传 20 MB 默认限制零变化；
  - 通过 `scripts/verify-no-pessimistic-locks.sh`。

#### WP7：公开 `Embeddable Chat Widget`（后端安全端点 + `widget.js`）
- **依赖**：WP1、WP2
- **代码锚点**：
  - `TenantTableCatalog.java` + `V92__add_embed_widgets.sql`（含 `rag_embed_widget_directory` 与 `rag_embed_widgets`）
  - 新增 `RagEmbedWidgetProperties`（`rag.embed-widget.enabled=false`）
  - 新增管理端点 `/api/v1/rag/embed-widgets/**`（标注 `@ApiRoutePolicy(ApiRoutePolicy.Access.MANAGEMENT)`）与公开端点 `/public/widgets/{widgetKey}/chat`（配 `EmbedWidgetSecurityFilter`，含 Origin 精确白名单校验、共享限流、日配额与租户总配额 CAS 联动、`visibility_tier` 强制过滤）
  - `spring-ai-rag-webui` 新增独立构建入口 `src/widget/index.ts` → 产出 `dist-widget/widget.js`（Shadow DOM、SSE 流式渲染、折叠引用卡片、AI 免责声明）
- **退出条件**：
  - 后端集成测试覆盖 Origin 拒绝（403）、超限流（429）、日配额耗尽（429）、`visibility_tier=private` 文档不可被召回、禁用 Widget 即刻熔断；
  - 前端 `npx tsc -b --pretty false`、`npm run test:run`、`npm run build` + Widget Mock Playwright（DOM/ARIA 断言 + SSE 网络断言，不依赖截图）。

#### WP8：官方幂等同步与资产导出 CLI（`spring-ai-rag-cli` / `rag-sync`）
- **依赖**：WP1、WP6
- **代码锚点**：
  - 新增独立 Maven 子模块 `spring-ai-rag-cli`（Java 21 + Picocli，仅依赖 `spring-ai-rag-api`）
  - 命令实现：`rag-sync push`（递归扫描 + `.ragignore` + YAML frontmatter 映射 + SHA-256 增量跳过 + 大文件自动走 `import-jobs` 轮询）、`rag-sync export`（导出 `profile.yaml` + `pinned/` + `knowledge/` + `manifest.json`）、`rag-sync apply`（幂等重建）
- **退出条件**：
  - 针对真实本地后端（或 WireMock + PostgreSQL 集成测试）验证：`push` 两次第二次 0 冗余写入、`export → apply` 跨集合/跨租户无损重建、中断重试幂等。

---

### Phase 3（P2）：一键数字分身工坊与体验闭环

#### WP9：WebUI 数字分身工坊（Digital Twin Studio）与 Starter Packs
- **依赖**：WP1、WP3、WP6、WP7
- **代码锚点**：
  - `spring-ai-rag-webui`：新增特性开关 `VITE_ENABLE_DIGITAL_TWIN_STUDIO` / 后端 `/integration-capabilities` 能力位联动（默认 `false`）
  - 新增 4 步向导页面（选模板 → 导语料/看 Job 进度 → 配 4 份 Pinned 与调试台 → 一键复制 OpenAI / MCP / Embed `<script>` 接入片段）
  - 遵循公司 `classic-light` / `classic-dark` 令牌与既有 i18n 规范
- **退出条件**：
  - 开关关闭时，既有 WebUI 路由、导航与 Mock Playwright 测试 100% 零差异；
  - 开启开关后，新增 Digital Twin Studio 核心 Mock Playwright 旅程全绿（DOM/ARIA + API 请求契约断言）。

---

## 8. 一次性验收矩阵（Verification Plan）

遵循“最低充分测试集 + 先 Mock 后有界真实调用”原则，所有阶段按以下矩阵验收：

| 验证层级 | 适用阶段 | 具体命令 / 测试集 | 通过标准 |
| :--- | :--- | :--- | :--- |
| **编译与静态红线** | 全阶段 | `mvn clean compile test-compile`<br>`./scripts/verify-no-pessimistic-locks.sh`<br>`./scripts/verify-controller-constructor-count.mjs`<br>`./scripts/verify-architecture-boundaries.mjs`<br>`./scripts/verify-openapi-breaking-change.mjs`<br>`./scripts/verify-project-docs.sh`<br>`git diff --check` | 全部 0 退出；无新增悲观锁；OpenAPI 无破坏性变更；控制器构造器数量合规。 |
| **数据库与多租户安全** | WP1, WP6, WP7 | `TenantTableCatalogTest` + 可处置 PostgreSQL 真实 Flyway `V1..V92` 迁移 + `./scripts/verify-multi-tenancy-rls.sh` + `./scripts/verify-multi-tenancy-guc.sh` + `./scripts/verify-multi-tenancy-redteam.sh` + `./scripts/verify-multi-tenancy-quota.sh` | 新表全部通过 FORCE RLS 审计；跨租户读/写/越权 100% 拒绝；默认关闭开关时老租户零回归。 |
| **OpenAI 兼容与智囊红队** | WP2, WP3 | `AssistantProfileIntegrationTest`、`PinnedContextBudgetTest`、`OpenAiAssistantProfileIntegrationTest` + `./scripts/verify-openai-compatibility.sh` + `./scripts/verify-openai-sdk-e2e.sh` | 零自定义 Header 三元组直连成功；ACL 空交集 403；超长 Pinned 下检索保底预算成立；既有 OpenAI 门禁全绿。 |
| **文档解析与异步导入** | WP4, WP5, WP6 | `DocumentParsingCorpusAcceptanceTest`（含 EPUB/PPTX 语料与负例）、`VlmOcrPdfConverterTest`、`DoclingServePdfConverterTest`、`DocumentImportJobIntegrationTest` + `./scripts/verify-upload-boundaries-e2e.py` | 扫描 PDF 默认仍 422；开启插件后 Mock 转换与异步租约重领通过；同步 20 MB 边界不变。 |
| **Embed Widget 与前端** | WP7, WP9 | `EmbedWidgetSecurityIntegrationTest`；前端 `cd spring-ai-rag-webui && npx tsc -b --pretty false && npm run test:run && npm run build` + `./scripts/verify-webui-e2e-mock.sh` + 新增 Widget & Studio Mock Playwright spec | Origin 拒绝/429 限流/公开层隔离全绿；Shadow DOM 渲染、SSE 流式与 DOM/ARIA 断言通过（禁用截图验收）。 |
| **CLI 端到端** | WP8 | `spring-ai-rag-cli` 集成测试（`push` 幂等 + `export`/`apply` 往返） | 二次 `push` 跳过未变更文件；导出重建后 Profile/Pinned/文档哈希一致。 |
| **外部客户零回归** | 每个 Phase 结束 | `./scripts/business-client-contract-e2e.sh`（默认 `GENERIC` 基线；若环境提供外部夹具则同步回放） | 既有外部客户契约 100% 零回归。 |
| **有界真实 LLM 冒烟（显式 opt-in）** | Phase 1 / Phase 2 收尾（需用户明确批准） | 使用 `.env` 或本地测试路由执行有界冒烟：<br>1. OpenAI 智囊真实 3 轮问答（验证 `bge-m3` 中文检索 + Pinned 人格 + `citationRegistry`）；<br>2. `VlmOcrPdfConverter` 真实 2 页扫描 PDF 转写验证。<br>**预算护栏**：总调用 ≤ 10 次、单次超时 30s、全程观察后端与脚本日志。 | 仅在全部 Mock 与集成测试通过后执行；凭据不可用时明确标注环境限制，绝不用 Mock 冒充真实模型证据。 |

---

## 9. 发布、可观测性与回滚策略

1. **迁移与部署顺序（零停机兼容）**：
   - Flyway `V90`–`V92` 均为纯新增表迁移（无大表 `ALTER TABLE` 锁表风险），先执行数据库迁移，再滚动发布应用实例。
   - 发布后所有新 Feature Flag 默认保持 `false`，观察既有客户 SLA 与错误率稳定后，再按目标租户/环境灰度开启。
2. **核心可观测信号**：
   - Micrometer 指标：`rag_pinned_context_tokens`、`rag_context_budget_truncations_total{section}`、`rag_import_jobs_total{status,converter}`、`rag_embed_widget_requests_total{outcome}`。
   - 结构化日志与审计：记录 `profileKey`、`effectiveCollectionCount`、`truncatedSections`、`widgetKey`（严禁在日志中打印任何 API Key、Token 或原始密钥）。
3. **安全停止与回滚**：
   - **应用级秒级回退**：任意新能力出现异常，将对应 Feature Flag（`rag.assistant-profiles.enabled` / `rag.openai-compatibility.expose-assistant-profiles-as-models` / `rag.import-jobs.enabled` / `rag.embed-widget.enabled` / `rag.pdf.converters.*`）置为 `false` 并重启/刷新即可 100% 回到原有链路，**无需回滚数据库 Schema**。
   - **不可逆风险提示**：本规划所有迁移均为增量新表，无不可逆列删除或数据改写；唯一需注意的操作是清理异步导入临时文件（仅限新创建的受控临时子目录，绝不触碰原有 `fs_files` 存储目录）。

---

## 10. 进度跟踪方式与遗留事项

### 10.1 唯一进度账本与分支策略
- **分支策略**：规划在 `main` 上冻结；经用户批准进入实施后，基于最新 `main` 创建特性分支（例如 `feat/digital-twin-one-click-evolution`），按 Phase 1 → Phase 2 → Phase 3 分阶段合入（每个 Phase 均可独立验收、独立合入，避免超长分支漂移）。
- **唯一进度账本**：首次修改业务代码或 Flyway 迁移前，创建 `docs/drafts/DIGITAL_TWIN_ONE_CLICK_EVOLUTION_PROGRESS.md`，记录分支/基线、当前唯一 `in_progress` 工作包、已执行验证证据、已知偏离与恢复入口；每完成一个 WP 先落盘 checkpoint 再推进下一步。
- **实现收尾门禁**：每个 Phase 编码完成后，先跑通 §8 基本硬门槛，再执行连续 `3/3` 只读实现检查，最后提升稳定事实到双语长青文档并归档对应阶段。

### 10.2 非阻断遗留事项
1. **观点时间衰减排序（`published_at` recency boost）**：影响长周期博主早期与近期观点冲突时的排序权重；不阻断 Phase 1–2 主闭环，默认关闭（仅在 Prompt 中透出 `published_at` 由模型判断），触发重估条件为真实中文分身评测中出现 >10% 的“旧观点覆盖新观点”案例。
2. **运营方控制台商业化 Entitlement UI（D5）**：不阻断核心能力交付，默认以全局配置开关 + 租户表级 `enabled` 控制；触发重估条件为多租户 SaaS 需要按租户差异化售卖数字分身特性包。
3. **CLI GraalVM Native Image 跨平台二进制分发**：默认先交付 Java 21 fat-jar（与主仓构建零摩擦）；触发重估条件为非 Java 个人创作者批量反馈安装 JRE 门槛过高。
