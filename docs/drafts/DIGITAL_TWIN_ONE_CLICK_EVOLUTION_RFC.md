# RFC：将 Spring AI RAG 演进为“一键构建数字分身与多 Agent 智囊”平台

> **状态**：活跃 RFC 草案（产品与架构设计提案，尚未进入实施承诺）  
> **创建日期**：2026-12-06  
> **适用基线**：`spring-ai-rag`（多租户 SINGLE/STRICT 双模式、OpenAI Chat Completions 兼容层、Streamable HTTP MCP Server、`List<PdfConverter>` 文档摄取流水线、持久化 `Embedding Jobs` 队列）  
> **硬性约束**：**100% 向后兼容、零破坏性变更（Zero Breaking Changes）**——所有新增能力均为增强式（Additive）、可配置且默认关闭（Feature-Flagged & Fail-Closed）、插件/SPI 隔离，确保现有外部客户零回归。

---

## 1. 背景、实战复盘与战略定位

### 1.1 问题起源：从真实数字分身落地得到的反向启发

近期我们基于开源工具链（AnythingLLM + 本地 Ollama `bge-m3:567m` + 本地 LLM 路由 + 反向代理）完成了一个完整、可复用的中文专家数字分身实战落地。实战语料包含 69 份 Markdown（约 202 万汉字），覆盖真实世界最典型的异构知识源：

- **5 本电子书**：3 本 EPUB + 1 本 434 页文本版 PDF + 1 本 361 页 / 103.3 MiB 纯图片扫描版 PDF（经离线 OCR 耗时 2 分 35 秒转写）。
- **63 篇深度博客**：其中 11 篇包含博主与 AI 的对话实录，存在显著的“观点归属混淆”风险。
- **4 份高密度人格控制文档**：人物画像（`profile`）、风格范例（`examples`）、当下状态（`state`）、红线护栏（`guardrails`）。

在落地与真实多 Agent 协作测试中，我们验证了三个关键产品洞察：

1. **“智囊即模型（Twin-as-a-Model）”是多 Agent 团队协作的杀手级形态**：在一个由 Codex、Claude Code、OpenCode 或其他框架组成的多 Agent 团队中，并不需要每个 Agent 都具备调用工具的能力——完全可以有一批 Agent 专门扮演“领域智囊 / 评审专家”，只要能按标准 OpenAI Chat Completions 协议回答问题即可。只要一个数字分身可以作为一个标准 `model`（仅配置 `base_url` + `api_key` + `model`）接入，任何支持多模型/多角色的 Agent 团队都能立刻把多个不同分身拉进同一个讨论组协同工作。
2. **纯向量检索不足以撑起“像本人”的数字分身**：如果人格约束、红线护栏和当下状态也只靠 Top-K 召回，模型会频繁“失忆”或越界；必须结合**常驻置顶上下文（Pinned Context）**与**清晰的 Token 预算分配**（实测将上下文窗口从 `4096` 提升至 `32768` 后，RAG 检索片段截断问题才彻底消除）。
3. **中文语料与异构书籍是成败分水岭**：AnythingLLM 默认自带的英文嵌入模型（`all-MiniLM-L6-v2`）在中文检索中相关性仅 ~0.32–0.38 且频繁召回无关段落；切换为 `bge-m3` 后 Top-1 命中率直接提升到 100%（~0.65+）。同时，现实中的知识资产大量以 EPUB、大体积扫描版 PDF 和本地 Markdown 目录形式存在。

### 1.2 `spring-ai-rag` 与 AnythingLLM 的核心能力对标

对照 `spring-ai-rag` 现有代码基线，一个非常清晰的事实是：**在企业级 RAG 底座能力上，`spring-ai-rag` 已经显著领先 AnythingLLM；我们距离“全面替代 AnythingLLM 并成为更强的数字分身底座”，只差最后 20% 的场景化封装。**

| 能力维度 | AnythingLLM（现状） | `spring-ai-rag`（当前基线） | 差距与演进方向 |
| :--- | :--- | :--- | :--- |
| **中文混合检索与精排** | 仅纯向量检索，默认嵌入模型偏向英文 | `pgvector` HNSW + 全文（`pg_jieba`/`pg_trgm`）+ `QueryRewriteAdvisor` → `HybridSearchAdvisor` → `RerankAdvisor`，原生适配 `BAAI/bge-m3` | **我方已大幅领先** |
| **多租户与安全隔离** | 单实例偏个人/小团队，无数据库级 RLS | SINGLE/STRICT 双模式、PostgreSQL GUC + RLS、`ApiKeyCollectionAccess`、固定分钟共享限流、fail-closed 策略 | **我方已大幅领先** |
| **证据溯源与幻觉治理** | OpenAI 接口不返回引用来源（见上游 issue #2711） | 完整的 `evidenceAssessment`、`sources`、`citationRegistry` 及流式安全控制 | **我方已大幅领先** |
| **MCP 协议支持** | 偏消费端 | 已落地 Streamable HTTP `/mcp`，提供 `rag_search_knowledge` 与 `rag_get_source_evidence` 且 ACL 下推 | **我方已大幅领先** |
| **OpenAI 兼容接口（智囊协议）** | Workspace 即 `model`，零额外请求头即可对接；但不支持工具调用参数透传/忽略策略 | 已有 `/v1/models` 与 `/v1/chat/completions`，且已支持 `LENIENT` 模式与 `ignore-client-tools`；**但 `model` alias 尚未支持绑定固定 Collection 与动态人格** | **P0 补齐（改动小、收益极大）** |
| **人格管理与置顶文档（Pinned）** | WebUI 可直接配置 Workspace System Prompt 与文档 Pin 置顶 | System Prompt 定制目前依赖 Java SPI（`DomainRagExtension` / `PromptCustomizer`），无运行时 CRUD，无 Pinned Context | **P0 补齐** |
| **异构文档摄取（EPUB/扫描 PDF）** | 内置多格式提取，但复杂扫描书仍需外部预处理 | 已有 `List<PdfConverter>`（`marker_single` → `PDFBox`）、`docx/md/html/csv` 确定性解析；缺 `epub`/`pptx`、扫描 PDF 默认 422、单文件默认上限 20 MB | **P1 分层增强** |
| **一键对外发布（Embed Widget）** | 原生提供一行 `<script>` 嵌入式聊天气泡 | 仅有登录态 `spring-ai-rag-webui` 与 `operator-console`，无公开访客 Embed Widget | **P1 补齐** |
| **本地目录幂等同步与导出** | 偏手工上传或自行脚本调用 API | 后端已有 `POST /api/v1/rag/documents/upsert` 幂等原语，缺官方开箱即用的 `rag-sync` CLI 与一键导出 | **P1 补齐** |

### 1.3 战略产品故事：独一无二的“三入口”数字分身底座

完成本 RFC 的增强演进后，`spring-ai-rag` 可以对外讲出一个极强且 AnythingLLM 难以复制的产品定位——**同一份知识库与人格配置，一键暴露三种消费形态**：

1. **OpenAI 智囊入口（`/v1/chat/completions`）**：把数字分身伪装成一个标准 LLM 模型，零改造成本接入 Codex、Claude Code、OpenCode 或任意多 Agent 协作框架，担任“智囊 / 评审专家 / 领域顾问”。
2. **MCP 外挂记忆入口（`/mcp`）**：把同一份知识库暴露为结构化工具（`rag_search_knowledge` / `rag_get_source_evidence`），供具备工具调用能力的“执行者 Agent”按需检索、逐条取证。
3. **公开访客嵌入入口（Embed Widget）**：一行 `<script>` 挂到官网、博客或个人主页，带 Origin 白名单、共享限流与 AI 分身声明，安全服务外部访客。

---

## 2. 硬性非破坏性约束（向后兼容红线）

由于 `spring-ai-rag` 已有外部客户（如 Scenemill 等）在生产/准生产环境稳定运行，本 RFC 所有设计必须严格遵守以下 **6 条不可突破的工程红线**：

1. **Schema 仅做增量演进（Additive-Only）**
   - 只允许新增独立表，或给现有表增加带安全默认值的可空列；严禁修改、删除或重命名现有 76 张表中的既有列及其业务语义。
   - 所有新增的租户私有表必须同步登记到 `TenantTableCatalog.java`，在 Flyway 迁移中补齐 `tenant_id` 与 RLS 策略，保证 SINGLE 与 STRICT 双模式行为一致。
2. **特性开关默认关闭（Feature-Flagged & Fail-Closed）**
   - 本文所有新增模块与能力均受独立 `rag.*` 配置开关控制，且**默认值全部为 `false`**。
   - 现有客户升级版本后，若不主动开启任何新开关，系统的路由集合、API 响应结构、检索排序、Token 预算与资源占用与升级前保持 100% 一致。
3. **权限只做交集、绝不放权（Fail-Closed ACL Intersection）**
   - 任何新引入的 `Assistant Profile`、`OpenAiModelAlias` 默认集合绑定或 `Embed Widget`，其最终可见 Collection 集合**必须与当前凭证的 `ApiKeyCollectionAccess` 以及租户 RLS 取严格交集**。
   - 交集为空时必须 fail-closed 拒绝（返回 403 或明确拒答），绝不允许出现“通过 alias 或 profile 绕过 API Key 集合白名单”的提权路径。
4. **现有协议与默认行为零变更**
   - 保持 `/api/v1/rag/**`、`/v1/**`、`/mcp` 的全部既有请求/响应契约不变。
   - `rag.openai-compatibility.enabled`（默认 `false`）、`rag.openai-compatibility.parameter-mode`（默认 `STRICT`）、`rag.openai-compatibility.ignore-client-tools`（默认 `false`）、`rag.chat.knowledge.defer-streaming-for-evidence-safety`（默认 `true`）、`rag.pdf.max-upload-bytes`（默认 `20MB`）等既有默认值一律不改动。
5. **插件/SPI 与可选模块隔离（零强耦合外部依赖）**
   - Docling Serve 客户端、VLM OCR 转换器、EPUB/PPTX 扩展提取器、Embed Widget 静态资源与 CLI 工具，全部通过 SPI 接口、`@ConditionalOnProperty` / `@ConditionalOnClass` 或独立可选 Maven 子模块提供。
   - 核心 `spring-ai-rag-core` 与 `spring-ai-rag-starter` **不引入任何 Python 运行时或强制外部守护进程依赖**。
6. **可观测与即时回滚**
   - 新增拦截器、Advisor、转换器均须输出独立的指标/结构化诊断日志；一旦线上出现异常，关闭对应 Feature Flag 即可在不回退数据库 Schema 的前提下即时恢复原链路。

---

## 3. 核心架构演进方案

### 3.1 支柱 1（P0）：`Assistant / Twin Profile` 与 `OpenAiModelAlias` 增强

#### 现状与痛点
- 当前 System Prompt 定制依赖 `spring-ai-rag-api` 中的 `DomainRagExtension` 与 `PromptCustomizer` Java SPI，调整一个分身的语气或规则需要改代码、重新打包发布。
- 当前 `OpenAiModelAliasRegistry` 的 `model` 别名仅绑定 `mode`、`memory` 和上游模型候选链，**显式不绑定 Collection**；调用方必须额外传递 `X-RAG-Collection-Key` 请求头或请求体扩展字段 `rag.scope`。然而绝大多数通用 Agent 客户端（Codex、Claude Code、OpenCode、Cursor 等）在配置自定义 OpenAI Provider 时，通常只允许填写 `base_url`、`api_key` 和 `model` 三个字段，无法按模型注入自定义 Header 或非标 Body 字段。

#### 增量设计

1. **新增租户私有实体与表：`rag_assistant_profiles`**（Feature Flag：`rag.assistant-profiles.enabled=false`）
   - 核心字段：
     - `id`、`tenant_id`、`profile_key`（租户内唯一，如 `twin-ludi`）、`display_name`、`description`
     - `system_prompt`（TEXT，运行时可编辑的完整人设与回答准则）
     - `default_collection_keys`（JSONB 字符串数组，定义该分身默认检索的知识集合）
     - `default_chat_mode`（如 `KNOWLEDGE` / `HYBRID`）、`upstream_model_alias`（可选，复用现有模型候选链）
     - `retrieval_overrides_json`（JSONB，可选覆写 `topK`、`similarityThreshold`、`rerankEnabled`、`metadataFilter` 等）
     - `enabled`（BOOLEAN）、`version`（乐观锁版本）、审计时间戳
   - 提供标准租户隔离管理接口（`/api/v1/rag/assistant-profiles/**`），纳入既有 `ApiCapabilityFilter` 权限体系。

2. **扩展 `OpenAiModelAliasRegistry`（可选绑定 Profile）**
   - 在现有 `OpenAiModelAlias` 配置与动态注册机制中，增加**可选字段** `assistantProfileKey`（默认 `null`，不影响任何既有静态 alias 配置）。
   - 同时支持在开启 `rag.openai-compatibility.expose-assistant-profiles-as-models=false`（默认关闭）后，自动将当前租户下 `enabled=true` 的 `Assistant Profile` 以 `profile:<profile_key>`（或配置允许的裸 `profile_key`）暴露在 `GET /v1/models` 列表中。
   - **作用域解析与 Fail-Closed 交集规则**（在 `OpenAiRequestRetrievalScopeAdapter` 中增量扩展）：
     1. 若请求显式携带 `rag.scope` 或 `X-RAG-Collection-Key`，沿用现有规则优先解析，并与 `ApiKeyCollectionAccess` 取交集（老客户行为 100% 不变）。
     2. 若请求未携带显式 scope，但命中的 `model` 绑定了 `Assistant Profile`，则取该 Profile 的 `default_collection_keys`，**再与当前 API Key 的 `ApiKeyCollectionAccess` 取严格交集**。
     3. 若交集为空，严格返回 403 / 拒绝检索，不退化为“全库检索”。

3. **Prompt 装配优先级契约（兼容现有 Java SPI）**
   - 明确装配顺序：`基础安全模板` → `Assistant Profile.system_prompt`（若命中）→ `Pinned Context`（见 3.2）→ 现有 `DomainRagExtension` / `PromptCustomizer` SPI 钩子（保留最终微调权，确保依赖 SPI 的外部客户零回归）。

4. **多 Agent “智囊模式”零配置对接体验**
   - 当租户为某个数字分身开启 `rag.openai-compatibility.enabled=true`、`parameter-mode=LENIENT`、`ignore-client-tools=true` 并绑定 `Assistant Profile` 后：
   - 外部多 Agent 编排器只需为不同角色配置同一个 `base_url`、各自最小权限的 `api_key`（仅授权该分身对应的 Collection）和不同的 `model`（例如 `twin-architect`、`twin-product`、`twin-ludi`），即可立刻组建“多数字分身智囊团”，且工具参数会被安全忽略并在 `X-RAG-Ignored-Parameters` 响应头中透明回告。

---

### 3.2 支柱 2（P0）：`Pinned Context`（置顶常驻文档）与分项 Token 预算治理

#### 现状与痛点
- 经代码检索确认，`spring-ai-rag-core` 目前不存在文档置顶（Pinned Context）机制。
- 数字分身的“红线护栏（绝不编造、绝不越界）”“核心人格画像”“当下最新状态”“典型回答风格范例”属于**低频但必现**的元知识——用户提问具体业务问题时，这些文档与问题字面相似度往往很低，无法靠向量检索稳定召回。
- 另一方面，若盲目将置顶文档直接拼进 Prompt 而不做预算隔离，很容易在较小的模型上下文窗口下把真正检索到的知识片段挤掉，造成“有性格但没干货”的静默退化。

#### 增量设计

1. **新增租户私有表：`rag_profile_pinned_documents`**（受 `rag.assistant-profiles.enabled` 控制）
   - 关联 `profile_id` 与现有 `document_id`（外键指向租户内已有文档，复用文档版本与权限体系），附加字段：
     - `pin_role`：枚举 `GUARDRAIL`（红线护栏）/ `PERSONA`（人格视角）/ `STATE`（当下状态）/ `EXAMPLE`（表达范例）/ `CUSTOM`。
     - `sort_order`：同角色内拼接顺序。
     - `max_tokens_override`：可选单文档预算上限。
     - `enabled`：可随时启停单个置顶项而无需删文档。
   - **安全校验**：绑定时与运行时均校验该 `document_id` 所属 Collection 在当前租户与 API Key 权限交集内。

2. **可插拔 `PinnedContextAdvisor`**
   - 注册于现有 Advisor 链中（仅当请求命中包含启用置顶文档的 `Assistant Profile` 时生效，对普通检索请求零开销）。
   - 按确定性角色顺序（`GUARDRAIL` → `PERSONA` → `STATE` → `EXAMPLE` → `CUSTOM`）装入结构化区块，避免不同角色内容互相覆盖。

3. **分项 Token 预算治理（Budget Allocation & Guardrails）**
   - 引入可配置的预算切分策略（`rag.context-budget.*`，默认保留既有宽松行为，仅在开启治理或命中 Profile 时启用）：
     - `Total Context Window` = `System & Pinned Budget` + `Retrieved Chunks Budget` + `Conversation History Budget` + `Reserved Output Budget`。
   - **保护底线（Minimum Guarantee）**：
     - 强制为 `Retrieved Chunks` 保留最低保底预算（例如默认不低于有效输入窗口的 40%，可配），防止过长的 `EXAMPLE` 或 `STATE` 置顶文档把知识检索结果挤空。
     - 若 Pinned 内容超出 `System & Pinned Budget`，按优先级逆序截断（先裁 `EXAMPLE`，最后才动 `GUARDRAIL`，`GUARDRAIL` 永不静默丢弃；若 `GUARDRAIL` 本身超限则在保存 Profile 时即给出校验警告）。
   - **可观测性**：在结构化日志、Micrometer 指标及（可选）OpenAI 扩展诊断信息中暴露 `pinnedTokens`、`retrievedTokens`、`historyTokens`、`truncatedSections`，让运维人员一眼看出是否因为上游模型窗口配置过小（如误配为 4096）导致上下文截断。

---

### 3.3 支柱 3（P1）：文档摄取流水线分层演进（内置纯 Java + 可插拔 Docling Serve / VLM OCR + 异步队列）

#### 核心架构决策：是否对接 Docling，还是内置不依赖 Docling？

**结论：采用“80/20 分层混合架构”——绝不将 Python / Docling 变成核心强依赖，同时通过 SPI 原生兼容可插拔重度解析器。**

理由如下：
- **80% 的常见文档（TXT/MD/HTML/CSV/DOCX/EPUB/PPTX/文本型 PDF）** 应当在 JVM 内用纯 Java 确定性库零外部依赖完成，保持 `spring-ai-rag` 极简部署、低内存占用与高可控性。
- **20% 的重度文档（纯图片扫描版 PDF、复杂跨页表格、学术双栏排版、公式截图）** 纯 Java 的 PDFBox/Tika 确实无能为力；但如果在 JVM 内每次 fork CLI（如现有 `marker_single`）会带来冷启动慢、进程管理重的问题。因此通过统一 SPI 提供**两条可插拔增强路线**，由客户按自身基础设施按需开启。

#### 增量设计

1. **保留现有 `PdfConverter` 兼容，新增通用 `DocumentExtractor` / `RichDocumentConverter` SPI**
   - 现有 `PdfImportService` 的 `List<PdfConverter>`（`marker_single` → `PDFBox`）及 `DocumentParsingCorpusAcceptanceTest` 基线保持 100% 不变。
   - **纯 Java 内置格式补齐（零外部进程）**：
     - 新增 `EpubDocumentExtractor`：基于 JDK `ZipInputStream` + XML/Jsoup 解析 `META-INF/container.xml` → `content.opf` spine 顺序 → 章节 XHTML 转洁净 Markdown，保留书名、作者与章节层级，直接接入现有 `HierarchicalTextChunker`。
     - 新增 `PptxDocumentExtractor`：基于 Apache POI `XMLSlideShow` 按页提取标题、正文、表格与演讲者备注，生成带页码锚点的 Markdown。
     - 两者均受 `rag.documents.extractors.epub.enabled` / `pptx.enabled` 控制（或随增量验证成熟后按版本说明默认启用），并纳入 `DocumentParsingCorpusAcceptanceTest` 回归语料库。

2. **两条可插拔重度文档 / OCR 插件路线（默认全部关闭）**
   - **插件 A：`DoclingServePdfConverter`（可选模块 `spring-ai-rag-converter-docling`）**
     - 定位：对接独立容器化运行的 `docling-serve` HTTP 服务（非 CLI fork），支持复杂版面分析、表格还原为 Markdown、公式与内置 OCR。
     - 优势：模型常驻在独立容器/GPU 节点中，不阻塞也不污染 Java 服务内存，适合对排版还原度要求极高的企业客户。
     - 配置开关：`rag.pdf.converters.docling-serve.enabled=false`、`base-url`、`timeout`、`ocr-enabled`、`fail-open-to-fallback`。
   - **插件 B：`VlmOcrPdfConverter`（纯 Java、零 Python 运维）**
     - 定位：当 PDFBox 检测到页面无有效文本层（或扫描页占比超阈值）时，用 PDFBox 将对应页渲染为受控 DPI 的图片，按受控并发度调用用户**已配置的多模态大模型（VLM）接口**直接转写为 Markdown。
     - 优势：**彻底不需要部署 Docling 或任何 Python 容器**；只要团队已有 LLM Router / 多模态模型额度，就能在纯 Java 架构下“原生消化”百兆级扫描书，且对古籍、手写批注、中英混排和复杂图表的理解力往往优于传统 OCR。
     - 配置开关：`rag.pdf.converters.vlm-ocr.enabled=false`、`model-alias`、`render-dpi=150`、`max-concurrency=4`、`max-pages-per-job`。
   - **降级契约不变**：当未启用任何 OCR 插件时，扫描版 PDF 依然严格保持现有 `422 DOCUMENT_EXTRACTION_FAILED` (`NO_EXTRACTABLE_TEXT`) 的 fail-fast 行为，绝不写入空壳占位文档。

3. **大文档异步导入队列（`DocumentImportJobs`）**
   - 现状 `RagPdfProperties` 默认 `maxUploadBytes = 20 MB`、`conversionTimeout = 5 min`，对于真实场景中 100 MiB+ 的 361 页扫描书，同步 HTTP 上传必然触发超时或 OOM。
   - 增量方案：复用现有持久化 `Embedding Jobs` 队列的成熟基础设施（数据库租约 lease、幂等去重、重试、取消、状态轮询），新增**异步导入端点**（如 `POST /api/v1/rag/documents/import-jobs` 与 `GET /api/v1/rag/documents/import-jobs/{jobId}`），流式落盘至受控临时区后交由后台 Worker 执行转换与分块入库。
   - 现有同步上传接口的 20 MB 默认限制与行为完全不变；异步通道允许租户/运维按需单独配置更高上限（如 `rag.import-jobs.max-upload-bytes`）。

4. **数字分身认知元数据推荐规范（Schema-on-Write，非破坏性约定）**
   - 利用现有文档 `metadata` JSONB 字段与 `btree_gin` 索引能力，定义一套**可选、不强制校验**的数字分身认知元数据推荐键：
     - `attribution`：`self`（本人原创）/ `quoted`（引用他人）/ `ai_dialogue`（含 AI 对话实录）/ `co_authored`（合著）
     - `published_at`：ISO-8601 日期（用于区分早期观点与近期演变）
     - `source_type`：`book` / `blog` / `speech` / `note` / `qa_log`
     - `visibility_tier`：`public` / `internal` / `private`
   - 在 `Assistant Profile` 的检索策略与提示词模板中，可选择性开启“归属声明提示”（例如检测到命中片段 `attribution=ai_dialogue` 或 `quoted` 时，提醒模型明确区分“博主本人观点”与“文中引用/对话方观点”），从机制上杜绝观点张冠李戴。

---

### 3.4 支柱 4（P1）：一键对外发布 `Embeddable Chat Widget`

#### 现状与痛点
- `spring-ai-rag-webui` 面向已认证的内部用户，无法直接嵌入个人主页、产品文档站或企业官网。
- 外部访客场景与内部管理场景的安全模型完全不同：访客无独立账号，必须防盗刷、防跨站滥用、防越权访问内部文档。

#### 增量设计

1. **新增租户私有表：`rag_embed_widgets`**（Feature Flag：`rag.embed-widget.enabled=false`）
   - 核心字段：`widget_key`（公开标识）、`tenant_id`、`assistant_profile_id`、`allowed_origins`（CORS / Origin 精确白名单数组）、`welcome_message`、`disclaimer_text`（默认强提示“由 AI 数字分身生成，非本人实时回复”）、`show_citations`（BOOLEAN）、`rate_limit_per_minute`、`daily_quota`、`theme_json`、`enabled`。
2. **专用公开端点与纵深防御**
   - 新增独立路径 `/api/v1/public/widgets/{widgetKey}/chat`（仅在 `rag.embed-widget.enabled=true` 时注册）。
   - **四重安全护栏**：
     1. 严格校验 `Origin` / `Referer` 匹配 `allowed_origins`（拒绝 `*` 通配符或默认禁用通配符）。
     2. 复用现有 PostgreSQL UTC 固定分钟共享限流器，按 `widgetKey` + 客户端 IP 指纹双重限流（fail-closed）。
     3. 强制叠加 `visibility_tier=public`（或 Widget 显式绑定的公开 Collection 白名单）过滤，物理阻断内部/私密文档外泄。
     4. 会话隔离在匿名访客 `sessionId` 内，不可跨访客串味。
3. **轻量前端产物 `widget.js`**
   - 在 `spring-ai-rag-webui` 中增加独立打包入口，输出无框架冲突的轻量脚本（Shadow DOM 样式隔离），支持 SSE 流式输出、Markdown 渲染、可折叠来源引用卡片，以及与公司 `classic-light` / `classic-dark` 设计令牌一致的主题切换。
   - 宿主页面仅需引入一行 `<script>` 标签并传入 `data-widget-key` 即可完成发布。

---

### 3.5 支柱 5（P1）：官方幂等同步与资产导出 CLI（`rag-sync`）

#### 现状与痛点
- 后端已经具备非常优秀的幂等更新接口 `POST /api/v1/rag/documents/upsert`（支持 `collectionKey + sourceNamespace + externalId + sourceRevision`），但内容创作者和工程团队仍需自己编写脚本遍历目录、算哈希、轮询任务。
- 数字分身的核心资产是“人格配置 + 清洗后的结构化知识”，客户非常在意**资产可移植性**（能否随时完整导出到 Git 仓库备份或迁移）。

#### 增量设计

新增独立可选工具（或独立子模块 `spring-ai-rag-cli`），不侵入核心服务端：

1. **`rag-sync push`**
   - 递归扫描本地目录（支持 `.ragignore`、YAML frontmatter 自动映射为 `metadata` JSONB）。
   - 计算内容哈希作为 `sourceRevision`，本地缓存或服务端比对后仅增量提交变更文件。
   - 对大体积 PDF/扫描书自动走 `DocumentImportJobs` 异步接口并展示进度条，支持断点续传与失败重试。
2. **`rag-sync export`**
   - 一键导出指定 `Assistant Profile` 的完整可移植资产包（纯文本、Git 友好）：
     - `profile.yaml`（人设 Prompt、检索参数、模型绑定、置顶清单）
     - `pinned/`（4 份置顶文档原文）
     - `knowledge/`（清洗后的 Markdown 文档及 frontmatter 元数据）
     - `manifest.json`（文件清单、哈希与来源统计）
   - 配套 `rag-sync apply` 可在全新租户或新环境中一键重建完全一致的数字分身。

---

### 3.6 支柱 6（P2）：一键数字分身向导与 Starter Packs

在 P0/P1 后端与 CLI 能力全部稳定后，在 `spring-ai-rag-webui` 中以**独立特性开关**（`rag.webui.digital-twin-studio.enabled=false`）提供面向非技术用户的“数字分身工坊”引导流：

1. **选择 Starter Pack 模板**：内置“个人专家智囊”“产品技术顾问”“代码/架构评审员”三套默认参数（含推荐的分项 Token 预算与 4 份 Pinned 文档骨架）。
2. **批量导入语料**：自动识别常规文档 vs. 扫描 PDF，实时展示 `DocumentImportJobs` 转换与向量化进度。
3. **在线调试与引用验真**：内置左右分栏测试台（左侧对话、右侧实时显示 Pinned 占用 Token、命中的 Top-K 片段、归属标签与拒答诊断）。
4. **一键复制三种接入代码**：自动生成 OpenAI 智囊配置、MCP Server 接入配置与官网 Embed Widget `<script>` 片段。

---

## 4. 分阶段交付路线图与验收门禁

为确保对外部客户“零惊扰、小步快跑、每步可独立验收”，建议按 4 个阶段推进：

| 阶段 | 目标与交付物 | 核心验收门禁（必须全部通过） |
| :--- | :--- | :--- |
| **Phase 0：基线守卫** | 冻结非破坏性回归基线，确认现有客户契约无隐性耦合 | 1. 现有单租户 + STRICT 多租户全量测试通过；<br>2. `verify-openai-compatibility.sh`、`verify-openai-sdk-e2e.sh` 全绿；<br>3. `DocumentParsingCorpusAcceptanceTest` 与 Scenemill 契约回归全绿。 |
| **Phase 1（P0）：智囊闭环** | `rag_assistant_profiles` + `rag_profile_pinned_documents` + `OpenAiModelAlias` 绑定 + `PinnedContextAdvisor` & 分项 Token 预算治理 | 1. 所有新开关关闭时，Phase 0 全量基线零差异；<br>2. 开启开关后，仅用 `base_url` + `api_key` + `model`（零自定义 Header）即可通过 OpenAI SDK 与真实 Agent 完成分身对话；<br>3. 红队越权测试：Profile 绑定未授权 Collection 时严格 403/拒答（ACL 交集有效）；<br>4. STRICT 多租户跨租户访问 Profile/Pinned 文档 100% 隔离；<br>5. 预算压力测试：超长 Pinned 文档下 `Retrieved Chunks` 保底预算与 `GUARDRAIL` 优先级不被击穿。 |
| **Phase 2（P1）：摄取与发布闭环** | 纯 Java `EpubExtractor`/`PptxExtractor` + 可插拔 `DoclingServeConverter`/`VlmOcrConverter` + `DocumentImportJobs` 异步队列 + `Embed Widget` + `rag-sync` CLI | 1. `DocumentParsingCorpusAcceptanceTest` 新增 EPUB/PPTX 确定性语料断言；<br>2. 未启用 OCR 插件时，扫描 PDF 仍严格返回 `422 NO_EXTRACTABLE_TEXT`；启用后可异步完成 100 MiB+ 扫描书入库且不 OOM；<br>3. Embed Widget 越权测试：非法 Origin 拒访、超限流 429、非公开文档不可被检索；<br>4. `rag-sync push` 重复执行 100% 幂等，`export` → `apply` 可跨环境无损重建。 |
| **Phase 3（P2）：一键体验** | WebUI 数字分身向导、Starter Packs、时间衰减加权（`published_at`）与分身一致性评测集 | 1. `digital-twin-studio` 开关关闭时，客户 WebUI 与既有布局 100% 一致；<br>2. 端到端演练：从空租户到“导入书籍+博客 → 生成 OpenAI 智囊 + MCP + Embed Widget”全流程可在 10 分钟内完成。 |

---

## 5. 风险评估与回滚策略

| 风险类别 | 具体风险描述 | 缓解与防护设计 | 回滚手段 |
| :--- | :--- | :--- | :--- |
| **权限越权风险** | `OpenAiModelAlias` 或 `Assistant Profile` 绑定的 Collection 绕过原有 `ApiKeyCollectionAccess` | 作用域解析层强制执行 `effectiveScope = profileScope ∩ apiKeyAllowedCollections`，交集为空即 fail-closed；纳入自动安全回归测试 | 关闭 `rag.assistant-profiles.enabled` 即刻回到显式 scope 模式 |
| **多租户隔离泄漏** | 新增表遗漏 `tenant_id` 或 RLS 策略，导致 STRICT 模式下串租户 | 所有新表必须同步注册到 `TenantTableCatalog.java`，由现有 STRICT RLS 审计测试自动扫描覆盖 | Flyway 增量表无侵入；关闭开关即停止读写新表 |
| **公开 Widget 被刷量/滥用** | 嵌入官网后的公开端点被恶意调用消耗大量上游 LLM Token | Origin 白名单 + PostgreSQL 固定分钟共享限流（按 Widget 与 IP 双维度）+ 每日配额硬上限 + 仅限公开 Collection | 单个 Widget 支持一键 `enabled=false` 熔断；全局可关闭 `rag.embed-widget.enabled` |
| **大文档与 OCR 拖垮 JVM** | 百兆级扫描 PDF 同步解析引发堆内存溢出或线程耗尽 | 同步接口保持 20 MB 默认上限不变；大文档与 OCR 强制走流式落盘 + `DocumentImportJobs` 有界线程池/独立队列 | 关闭 `docling-serve` / `vlm-ocr` 或 `import-jobs` 开关，同步上传链路不受影响 |
| **既有客户回归风险** | 默认提示词、流式格式或响应字段变化破坏上游外部客户（如 Scenemill）契约 | 严格执行 6 条非破坏性红线；每个 Phase 合并前必须跑通外部客户契约回归门禁 | 零默认开启变更；任何异常均可通过配置开关秒级回退 |

---

## 6. 待决决策清单（Open Decisions）

在将本 RFC 转化为正式 `*_IMPLEMENTATION_PLAN.md` 并进入编码前，需明确以下 5 项决策：

- **D1（模型层级归属）**：`Pinned Documents` 仅绑定在 `Assistant Profile` 维度，还是同时允许绑定在 `Collection` 维度？（建议仅绑定在 `Assistant Profile` 维度，避免同一知识库被不同角色复用时互相污染人格。）
- **D2（P1 优先 OCR 路线）**：Phase 2 首批落地的重度文档插件，优先实现零 Python 运维的 `VlmOcrConverter`，还是优先实现擅长复杂表格还原的 `DoclingServeConverter`？（或同步提供 SPI 骨架，先落地 `VlmOcrConverter` 快速闭环，再按客户需求补 `DoclingServeConverter`。）
- **D3（`rag-sync` CLI 技术栈）**：官方 CLI 选择 Java/Picocli（与主仓同栈、复用 DTO）、Node/TypeScript（前端与个人创作者安装门槛最低），还是 Go（单二进制零运行时依赖）？
- **D4（Embed Widget 计费与配额模型）**：公开 Widget 消耗的 Token 配额，是直接扣减所属租户的现有配额池，还是需要独立子配额上限防止官网流量耗尽企业内部生产额度？（建议支持“租户总配额下的 Widget 独立子上限”。）
- **D5（运营方控制台协同）**：在多租户 `spring-ai-rag-operator-console` 中，是否将“数字分身特性包（Assistant Profiles / Embed Widget / OCR 插件）”做成按租户粒度可启停的商业化 Entitlement，而非仅靠全局配置文件开关？

---

## 7. 参考依据（本仓既有文档与代码入口）

- `docs/openai-compatibility-readiness-zh-CN.md`（OpenAI Chat Completions 兼容层、`STRICT`/`LENIENT`、`ignore-client-tools`、流式证据安全）
- `docs/mcp-server-zh-CN.md`（Streamable HTTP `/mcp`、`rag_search_knowledge`、`rag_get_source_evidence`、ACL 下推与 STRICT 验证）
- `docs/file-management-and-pdf-rag-zh-CN.md`（文档管理、PDF 导入流水线、幂等 `upsert` 与确定性解析基线）
- `spring-ai-rag-core/.../properties/RagPdfProperties.java`、`spring-ai-rag-core/.../service/PdfImportService.java`
- `spring-ai-rag-api/.../DomainRagExtension.java`、`PromptCustomizer.java`
- `docs/drafts/MULTI_TENANCY_TABLE_CATALOG.md`（租户表归属裁决与 `TenantTableCatalog.java` 规范）
