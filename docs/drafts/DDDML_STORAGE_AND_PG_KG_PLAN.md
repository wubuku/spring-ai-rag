# DDDML 领域模型存储、JSONB 投射与纯 PostgreSQL 知识图谱改进规划

- **状态**：`implemented`（WP0–WP5 已于 `main @ 7436e77f` 合并落地，进度账本见 [DDDML_STORAGE_AND_PG_KG_PROGRESS.md](DDDML_STORAGE_AND_PG_KG_PROGRESS.md)；合并后代码复核与 P1 加固记录见文末）
- **代码与迁移基线**：规划基线 `main @ 83bdd16b`（`V1–V92`）；落地提交 `main @ 7436e77f`（新增迁移 `V93__add_pg_knowledge_graph.sql`）
- **语言**：仅中文（按 [活跃规划规范](README-zh-CN.md) 与 [知识图谱模块评审](KNOWLEDGE_GRAPH_MODULE_REVIEW.md) 惯例；能力落地后再提炼同步至双语长青文档）
- **适用范围**：`spring-ai-rag-api`、`spring-ai-rag-core`、`spring-ai-rag-starter`、`docs/`（不改动 WebUI 页面，不引入外部私有项目依赖）

---

## 一、为什么改（背景、问题与成功定义）

### 1. 问题陈述

企业或 AI Agent 将业务规则与捕获的隐性记忆整理为结构化领域模型（以开放标准 **DDDML YAML/JSON** 为首个参考方言——一种使用 YAML/JSON 基本数据子集来描述 DDD 风格领域模型的语言）并存入 `spring-ai-rag` 时，现有能力存在三处明显断层：

1. **直接当普通文本文档分块存入**：向量和全文检索能召回零散片段，但无法按 `boundedContext`、`elementType`、`lifecycleStatus` 等领域维度做高选择性结构化过滤，也无法在命中后一次回填机器可读的结构化契约（`spec`）与溯源信息。
2. **直接把整份 DDDML YAML 机械转成一条 `json-record`**：`spring-ai-rag` 约定 `json-record` 固定只有 **1 条 record-level chunk**（见 [项目上下文](../project-context-zh-CN.md) §4）。将数百上千行的整个限界上下文塞成一条记录，会导致检索粒度过粗、原始 YAML 注释与 Diff 形态丢失，且嵌套树结构不利于 V88 `jsonb_path_ops` GIN 索引的 `@>` 包含过滤。
3. **缺少跨对象多跳拓扑检索**：即便拆细为多条 `json-record`，`jsonb_payload` 依然不擅长回答跨聚合/跨流程的多跳影响问题（例如“订单取消事件会波及哪些库存或积分聚合、触发哪些 Saga 补偿步骤”）；而 [知识图谱模块评审](KNOWLEDGE_GRAPH_MODULE_REVIEW.md) 虽然已收敛了纯 PG 邻接表图谱方向，但开放域 LLM 抽取成本高、谓词词表缺治理，尚未落地。

### 2. 核心目标与成功定义

在 `spring-ai-rag` 内构建一套**自包含、零外部图库运维、多租户安全**的 DDDML 存储与图谱联动能力，实现：

1. **两层 DDDML 存储（零迁移复用现有表）**：保留完整原始 DDDML YAML/JSON（保注释、可审计、可无损交回编译器），同时按领域语义单元拆解投影为细粒度 `json-record`（高信噪比自然语言 `retrievalText` + 规范化 `jsonb_payload`）。
2. **纯 PostgreSQL 知识图谱底座（V93，8 张核心表 + 1–2 跳有界 CTE + `GraphStore` SPI）**：以 `TENANT_PRIVATE` + 强制 RLS 落地 8 张邻接表，否决 Apache AGE 首发并保留 `GraphStore` SPI，天然兼容未来 PostgreSQL 20 原生 SQL/PGQ。
3. **零 LLM 成本的确定性图谱投射与三通道 RRF 联动**：解析 DDDML YAML/JSON 自动将适合图表示的拓扑骨架与受控谓词投射进 PG 图表，证据挂回 `json-record` 代际三元组 `(document_id, local_index_generation, chunk_index)`（辅以 `content_hash` 校验）；查询时通过 1–2 跳有界展开 CTE 把关联聚合的真实 chunk 拉回三通道 RRF，自动继承 V85 租户 RLS、Collection ACL 与 `jsonb_payload` 回填。
4. **成功量化标准**：
   - 关闭新开关时，与现行主路径**字节级等价**（无新 SQL、分数与字段不变）；
   - 开启后，在跨聚合/跨事件基准测试集上 Recall@K 相对纯向量+全文基线有可验证提升，且图通道 p95 延迟增量 ≤ 30 ms（5 万 chunk / 20 万边基准）；
   - 跨租户与跨 Collection 负向测试 0 泄漏，所有并发/无悲观锁/OpenAPI 兼容门禁全绿。

---

## 二、已核对的本仓代码与契约基线

以下事实均经当前工作区源码与迁移脚本核实，是本规划的直接复用点与不可破坏边界：

| 基线领域 | 核实源码 / 迁移 | 关键约束与复用点 |
| :--- | :--- | :--- |
| **JSONB 结构化记录与文档写路径** | `V29`、`V34`、`V88__tenant_collection_jsonb_gin_index.sql`、`JsonRecordService.java`、`DocumentMutationService.java`、`CollectionPurgeService.java` | `rag_documents.jsonb_payload` 已有 V88 复合 GIN `(tenant_id, collection_id, jsonb_payload jsonb_path_ops)`；稳定三元身份 `collectionKey + sourceNamespace + externalId`（非 `default` 命名空间受 `rag.document-lifecycle.allow-non-default-namespace=true` 门控）；`JsonRecordService` 强制校验 `maxRetrievalTextChars` 与 `maxJsonbPayloadBytes`；仅在 `retrievalText`（`contentHash`）未变且 `hasFreshEmbedding` 为真时跳过重新 Embedding；`DocumentMutationService` 不发布 Spring 事件，派生清理直接挂在 `purgeDerivedIndexes`/`deleteContentReferences`，`CollectionPurgeService` 按固定阶段（同步 `deletePurgeTargets` 与异步 `ASYNC_DELETE_PHASES`）清理子表。 |
| **多租户与表登记** | `TenantTableCatalog.java`、`V75–V85`、`V91__add_document_import_jobs.sql`、`V92__add_embed_widgets.sql` | 所有新增业务表必须先登记到 `TenantTableCatalog` 与 [多租户表归属清单](MULTI_TENANCY_TABLE_CATALOG.md) 再写迁移；`TENANT_PRIVATE` 表沿用 V91/V92 约定：`tenant_id VARCHAR(64) NOT NULL DEFAULT 'default'` + 格式 `CHECK` 约束、复合唯一/外键、tenant-leading 索引、`ENABLE + FORCE ROW LEVEL SECURITY` 及迁移末尾 `DO $$` RLS 自检块。 |
| **检索、RRF 与证据快照** | `HybridRetrieverService.java`、`RetrievalUtils.java`、`RetrievalBranchStage.java`、`EvidenceSnapshotGuard.java`、`RetrievalScopeSql.java` | `RetrievalUtils.fuseResults` 现为双通道加权 RRF（`K=60`），需新增三通道重载；`RetrievalBranchStage` 现有 `VECTOR`/`FULLTEXT`/`FUSION`/`RERANK`；`EvidenceSnapshotGuard` **只接受 `VECTOR`/`KEYWORD` `indexKind`**，且对 `KEYWORD` 完整校验 `s.local_index_status='READY'`、`d.document_revision`、`d.content_hash`、`d.collection_id`、`s.chunker_version`、`s.content_hash=d.content_hash` 及 `rag_collection` 活跃态（`deleted=FALSE AND enabled=TRUE AND purged_at IS NULL`）；chunk 重建会删旧行，证据定位必须用 `(document_id, local_index_generation, chunk_index)`。 |
| **只读 MCP Server** | `RagMcpTools.java`、`McpCallerContext.java` | MCP 工具只从服务端 `McpCallerContext` 取主体与 ACL，拒绝工具入参携带 `tenantId` 或 `collection`；按「ACL 下推 → top-k 截断」执行；`countExcludedOutsideScope` 会用 `RetrievalScope.unscoped()` 做计数探测，需跳过图通道避免额外开销与语义漂移。 |
| **并发、预算与依赖规范** | [AGENTS.md](../../AGENTS.md) 规则 15 / 18 / 21、`spring-ai-rag-core/pom.xml`、`LlmInvocationPurpose.java`、`V53__add_llm_usage_event.sql` | 严禁显式悲观锁、`SKIP LOCKED` 与 advisory lock（用 CAS + lease + 唯一约束）；外部需求改写为本仓自包含通用能力；依赖版本只声明在根 `pom.xml` 或继承 Spring Boot BOM；`spring-ai-rag-core/pom.xml` 已显式引入 `jackson-dataformat-yaml`（含 SnakeYAML 2.x）。 |
| **KG 前期评审修正** | [知识图谱模块评审](KNOWLEDGE_GRAPH_MODULE_REVIEW.md) | 该评审写于 V73（多租户落地之前），其 §3.3(1)“删除 `tenant_id`”已过时；本规划在继承 DEC-1..DEC-12 原则的同时，按 V85+ 现行底座将全部 8 张 KG 表纳入 `TENANT_PRIVATE` + 强制 RLS。 |

---

## 三、阻断性架构决策冻结

为避免实施阶段悬置核心契约，以下六项决策在本规划冻结默认值与可逆边界：

| 决策 ID | 冻结默认方案 | 依据与工程理由 | 可逆边界与重议触发条件 |
| :--- | :--- | :--- | :--- |
| **D1：图存储引擎选型** | **纯 PostgreSQL 邻接表 + 1–2 跳有界展开 CTE 首发**，抽象并保留 `GraphStore` SPI；**否决 Apache AGE 首发** | 1. Starter 框架不能逼宿主安装 AGE（AWS RDS/GCP/华为云/Supabase 均不支持，且需 `shared_preload_libraries` 重启与连接级 `search_path`）；2. AGE 底层仍是 PG 普通表+`agtype`，1–2 跳并不比复合 B-Tree 邻接表快；3. PG 语法禁止在 `WITH RECURSIVE` 递归项内使用 `LIMIT`，将硬上限 2 跳直接展开为 1–2 层非递归有界 CTE（`LATERAL (... LIMIT :degreeCap)`），可在单条 SQL 内实现真正单点度数封顶、防环、走部分 B-Tree 索引并与 `rag_documents`/RLS/ACL 无缝联查；4. 邻接表零迁移平滑兼容未来 PostgreSQL 20 原生 SQL/PGQ（`CREATE PROPERTY GRAPH`）。 | 保留 `GraphStore` SPI；仅当出现 **3–5 跳以上变长路径/最短路径/环检测**、**图算法（社区发现/中心度）** 或需暴露开放 Cypher 查询且锁定支持 AGE 的部署环境时，再新增 AGE 或独立图库 SPI 实现。 |
| **D2：DDDML 两层存储形态** | **原件层（完整 YAML/JSON 文档）+ 检索层（按领域单元拆解的 `json-record`）**，零新增主表 | 原始 YAML/JSON 保留注释（`# rationale`）、键序与可编译性，写入时固定 `embeddingPolicy=SKIP`（见 `DocumentMutationService.ensureLocalForNonSkipMutation`，同时跳过向量化与本地关键词分块，零污染自然语言检索）；拆解后的 `json-record` 默认 `embeddingPolicy=ASYNC`（支持 `SYNC`），在同事务内同步落盘 `rag_document_chunks`（`chunk_index=0`）与 `rag_document_local_index_state`（`READY`），`retrievalText` 面向 `BGE-M3`+`pg_jieba`，`jsonb_payload` 面向 V88 GIN `@>` 过滤与后置回填。 | 两层通过 `sourceFileExternalId` + `yamlSha256` + `unitManifestSha256` 关联；若未来需要独立模型编辑器/审批流，可直接把权威写源迁至 Git 或外部注册中心，本仓退回纯只读同步投影。 |
| **D3：DDDML → 图谱确定性投射边界** | **只投射高多跳价值拓扑与消歧关系，0 LLM 成本；细节留在 `jsonb_payload`/YAML** | 投射：`BoundedContext`/`Aggregate`/`Entity`/`ValueObject`/`Enum`/`DomainEvent`/`Method`/`StateMachine State` 节点，结构依赖、行为因果、状态迁移边，`aliases` 与 `doNotConfuseWith` 负约束。禁止把标量字段属性、完整 CEL 表达式、参数列表、长段注释塞进图，防节点爆炸。证据一律挂回 `json-record` 代际三元组 `(document_id, local_index_generation, chunk_index)` 与 `content_hash`。 | 受控谓词由 `rag_kg_predicate` 版本化管理；后续若需新增元模型关系，仅增量扩充谓词词表并触发幂等重投影。 |
| **D4：8 张核心 KG 表与租户归属** | **8 张 `rag_kg_*` 表全部登记为 `TENANT_PRIVATE`（V93）**，强制 RLS；**实体不承载 ACL，ACL 下推到证据文档层** | 原评审 §7.2 标题写 8 张表、正文字段多出一张 `rag_kg_extraction_run`；本仓 V53 已有 `rag_llm_usage_event` 统一归账，因此本规划精简冻结为精确 **8 张核心表**（见 §5.2），全部挂 `tenant_id VARCHAR(64) NOT NULL DEFAULT 'default'` + 格式 `CHECK` + `ENABLE/FORCE RLS`；`rag_kg_entity`/`rag_kg_fact` 强制 `collection_id BIGINT NOT NULL` 防 NULL 绕过唯一约束与跨 Collection 合并；每跳遍历与别名种子匹配均强制联查可见文档与活跃 Collection。 | v1 禁止跨 Collection 实体合并；若后续有跨 Collection 联合图需求，需单独立项做聚合防泄漏安全评审。 |
| **D5：开关默认值与兼容策略** | **`rag.domain-model.enabled=false`、`rag.kg.enabled=false`、`rag.kg.retrieval.weight=0.0`** | 属可选增强能力，默认关闭确保既有外部客户与 goldenset 基线零变化；开启后按 Collection 白名单生效，应急时单开关回退。 | 经 Phase 0 探针与 WP4 goldenset 证明增益稳定后，可评估将确定性图投影默认开启（仍保留图通道权重可配与降级）。 |
| **D6：YAML/JSON 解析与安全防线** | **复用 `spring-ai-rag-core/pom.xml` 已声明的 `jackson-dataformat-yaml`（含 SnakeYAML 2.x）**，严格限制在 **JSON 基本数据子集**（`SafeConstructor` + `LoaderOptions`） | 严守 `AGENTS.md` 规则 21（不在模块 `pom.xml` 手写版本），零新增第三方依赖；DDDML 仅使用 YAML 中与 JSON 等价的基本结构（对象/数组/标量），天然同时兼容 YAML 与 JSON 输入，且可在解析层安全禁用锚点别名（`maxAliasesForCollections=0`，彻底阻断 Billion Laughs YAML 炸弹）、禁用自定义 YAML Tag、限制 `codePointLimit`（默认 512 KB）与 `nestingDepthLimit=32`。 | 若后续需要完整 YAML 注释 AST 保真修改，再在根 `pom.xml` `dependencyManagement` 评估引入专用库。 |

---

## 四、明确 Non-Goals（本阶段不做）

1. **不引入 Apache AGE、Neo4j 或任何外部图数据库进程**：零镜像变更、零 `shared_preload_libraries` 前提。
2. **不在本规划 v1 实现开放域全语料 LLM 图谱自动抽取**：先用 DDDML 确定性投影（0 Token 成本）把 8 张表、`GraphStore` SPI 与三通道 RRF 检索跑通并验出硬证据；表结构保留 `rag_kg_extraction_state` / `rag_kg_extraction_job` 接缝，供后续按需接入 LLM ABox 抽取。
3. **不把 `spring-ai-rag` 改造成 DDDML 编辑器、编译器或权威版本库**：严守 CQRS 读写分离边界，本仓只做可重建的认知存储与派生检索投影；成熟模型的权威写源仍归 Git 或外部模型管理服务。
4. **不在 v1 新增图谱手工编辑写接口或 WebUI 图谱可视化页面**：控制 OpenAPI 基线、ACL 与前端维护面；仅暴露自包含的领域模型同步/投影接口与只读检索诊断字段。
5. **不在跟踪代码与文档中依赖任何外部私有项目名称或私有协议**：所有溯源字段（如 `sourceReferences`）均采用通用 `system / recordType / recordId` 结构，测试使用自包含 DDDML 夹具。

---

## 五、详细设计

### 5.1 两层 DDDML 存储契约（复用 `rag_documents` + `json-record`，零新表）

通过现有三元身份 `(collectionKey, sourceNamespace, externalId)` 组织两层记录：

| 层级 | `document_type` | `externalId` 命名规范 | `content`（参与索引策略） | `jsonb_payload` / `metadata` |
| :--- | :--- | :--- | :--- | :--- |
| **原件层（Source Artifact）** | 普通外部文档（写入 `embeddingPolicy=SKIP`，参考 `ExternalDocumentUpsertRequest.java:66-67`） | `dddml-file:<boundedContext>/<fileName>` | 完整原始 DDDML YAML/JSON（原样保留注释、键序与缩进；因 `embeddingPolicy=SKIP` 不写 `rag_document_chunks` 与 `rag_embeddings`，不污染检索） | `metadata` 记录 `format=dddml-yaml`、`schemaVersion`、`boundedContext`、`yamlSha256`、`unitManifestSha256`、`syncState`（`IN_PROGRESS`/`SYNCED`）、`lifecycleStatus`（`CANDIDATE`/`REVIEWED`/`PUBLISHED`）、`sourceReferences` |
| **领域单元层（Projected Units）** | `json-record`（默认 `embeddingPolicy=ASYNC`，支持 `SYNC`） | `dddml:<boundedContext>:<elementType>:<elementName>`（如 `dddml:OrderContext:Aggregate:Order`、`dddml:OrderContext:Method:Order.Cancel`） | 确定性模板生成的自然语言语义卡片（业务定义、`ubiquitousLanguage`/`aliases`/`doNotConfuseWith`、`rationale`、不变量与状态迁移摘要），同事务写 `rag_document_chunks (chunk_index=0)` + `READY` 本地索引代际，并走 `BGE-M3` + `pg_jieba`/`pg_trgm` | 扁平顶层过滤键 + `sourceReferences` + 规范化 `spec` + `rawYamlSnippet`，走 V88 复合 GIN `@>` 过滤与后置回填 |

领域单元 `jsonb_payload` 规范结构（`schemaVersion: "dddml-model-v1"`）：

```json
{
  "schemaVersion": "dddml-model-v1",
  "format": "dddml",
  "boundedContext": "OrderContext",
  "elementType": "Aggregate",
  "elementName": "Order",
  "lifecycleStatus": "CANDIDATE",
  "sourceFileExternalId": "dddml-file:OrderContext/order.yaml",
  "yamlSha256": "e3b0c442...",
  "sourceReferences": [
    { "system": "memory-store", "recordType": "observation", "recordId": "obs_1042" }
  ],
  "spec": {
    "id": { "name": "orderId", "type": "string" },
    "properties": [],
    "methods": [],
    "stateMachine": {},
    "invariants": []
  },
  "rawYamlSnippet": "aggregates:\n  Order:\n    ..."
}
```

**增量同步、事务原子性与清理契约**：
- **单事务原子协调（防多记录半失败与重试黑洞）**：`DocumentMutationService.upsertExternal`/`upsertJsonRecord`/`tombstoneExternal` 各自默认开启独立事务；`DddmlSyncService` 禁止循环调用外部事务入口，必须新增同事务协调入口（镜像 `DocumentMutationService.upsertSyncRunItemInCurrentTransaction`），将原件更新 + 全部领域单元 upsert + 已移除单元 tombstone 纳入**同一个外层数据库事务**，并将 `SYNC` Embedding 推迟到事务提交后（`completeAfterCommit`）执行；若触发任何约束或 CAS 冲突则整批回滚。
- **幂等短路与防漂移校验**：仅当原件 `yamlSha256` 未变、且 `syncState == 'SYNCED'`、且当前计算出的 `unitManifestSha256` 与原件 metadata 一致时才允许直接幂等返回；避免历史异常或半同步状态被永久短路。
- **CAS 与体积边界**：单文件 `sourceRevision`/`expectedSourceRevision` 校验由原件文档承载；派生单元在 `strictExternalCas` 模式下由协调器统一生成单调单元修订号（如 `<fileSourceRevision>`）并读取同事务内当前单元修订号作为 `expectedSourceRevision`，避免单元级误报 `409`。`DddmlUnitDecomposer` 在落库前显式校验每个单元的 `retrievalText` 字符数与 `jsonb_payload` 字节数不超过 `JsonRecordService` 配置上限（`maxRetrievalTextChars` / `maxJsonbPayloadBytes`），超限快速返回 `400`。
- **Embedding 复用与命名空间门控**：仅补充 `sourceReferences` 或切换 `lifecycleStatus` 且 `retrievalText`（`contentHash`）未变、同时 `documentEmbedService.hasFreshEmbedding(document)` 为真时，复用 `JsonRecordService` 既有行为：**记录版本快照，不触发重新 Embedding**。非 `default` 的 `sourceNamespace` 继承 `DocumentMutationService.normalizeNamespace` 约束（需 `rag.document-lifecycle.allow-non-default-namespace=true`）。

### 5.2 V93 迁移：8 张纯 PG 邻接表知识图谱 Schema（全量 `TENANT_PRIVATE` + RLS）

新增纯事务 DDL 迁移 `V93__add_pg_knowledge_graph.sql`（禁止 `CONCURRENTLY`），并在 `TenantTableCatalog.java` 与 [多租户表归属清单](MULTI_TENANCY_TABLE_CATALOG.md) 同步登记以下 **8 张 `TENANT_PRIVATE` 表**。全部表严格遵循 V91/V92 规范：含 `tenant_id VARCHAR(64) NOT NULL DEFAULT 'default'`、`CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$')`、复合唯一/外键、tenant-leading 索引、`ENABLE + FORCE ROW LEVEL SECURITY` 及迁移末尾 `DO $$` RLS 自检块：

| # | 表名 | 关键列、主键/唯一约束与核心索引 | 职责说明 |
| :--- | :--- | :--- | :--- |
| 1 | `rag_kg_predicate` | `(tenant_id, name)` 唯一；`description`、`category`（`DDDML_STRUCTURAL`/`DDDML_BEHAVIORAL`/`SEMANTIC_DISAMBIGUATION`）、`is_symmetric`、`inverse_name`、`version`、`status` | 受控谓词词表，阻断谓词漂移 |
| 2 | `rag_kg_entity` | `id BIGSERIAL PK`；`collection_id BIGINT NOT NULL`；`(tenant_id, collection_id, entity_type, normalized_name)` 唯一；`canonical_name`、`source`（`DDDML_PROJECTION`/`LLM_EXTRACTION`）、`properties JSONB`、`merged_into_id`、`status` | 规范化实体节点；**不承载 Collection ACL**，但通过 `collection_id NOT NULL` 严格按同 Collection 隔离防跨集合合并与 NULL 绕过唯一键 |
| 3 | `rag_kg_entity_alias` | `(tenant_id, entity_id, normalized_alias)` 唯一；`alias`、`source`；索引 `(tenant_id, normalized_alias)` | 别名与 `ubiquitousLanguage` 映射，支持受 ACL 约束的精准种子召回 |
| 4 | `rag_kg_fact` | `id BIGSERIAL PK`；`collection_id BIGINT NOT NULL`；`(tenant_id, collection_id, content_key)` 唯一；`subject_entity_id`、`predicate`、`object_entity_id`、`source`、`properties JSONB`、`status`（`ACTIVE`/`SUPERSEDED`/`INVALID`）、`valid_from`、`valid_until`；部分索引 `(tenant_id, subject_entity_id, predicate) WHERE status='ACTIVE'` 与反向 `(tenant_id, object_entity_id, predicate) WHERE status='ACTIVE'` | 有向关系边；单向/双向 1–2 跳有界展开走复合部分 B-Tree 索引 |
| 5 | `rag_kg_fact_evidence` | `(tenant_id, fact_id, document_id, local_index_generation, chunk_index)` 唯一；`char_start`、`char_end`、`content_hash`、`projection_version`、`evidence_text`；索引 `(tenant_id, document_id, local_index_generation)` | 事实证据表；**不引用 chunk 行 ID**，采用代际三元组 `(document_id, local_index_generation, chunk_index)` + `content_hash`，ACL 通过 `JOIN rag_documents` 下推 |
| 6 | `rag_kg_entity_mention` | `(tenant_id, entity_id, document_id, local_index_generation, chunk_index)` 唯一；`char_start`、`char_end`、`surface_form`；索引 `(tenant_id, document_id, local_index_generation)` | 实体提及表；用于从向量/全文候选 chunk 零 LLM 成本提取图种子实体 |
| 7 | `rag_kg_extraction_state` | `(tenant_id, document_id)` 唯一（单文档单行当前态，镜像 V43 `rag_document_local_index_state`）；`active_generation`、`active_projection_version`、`content_hash`、`local_index_generation`、`mode`（`DETERMINISTIC_DDDML`/`LLM`）、`status`、`entity_count`、`fact_count`、`error_code`、`updated_at` | 文档级投影/抽取当前状态与代际原子切换点（单行语义避免多行 `active_generation` 脑裂）；成本遥测复用 V53 `rag_llm_usage_event` |
| 8 | `rag_kg_extraction_job` | `id BIGSERIAL PK`；状态域沿用 V91（`QUEUED`/`RUNNING`/`SUCCEEDED`/`FAILED`/`CANCELLED`）；部分唯一索引 `ON (tenant_id, document_id) WHERE status IN ('QUEUED', 'RUNNING')`；`lease_owner`、`lease_expires_at`、`attempt_count`、`next_attempt_at`、`version` | 后台异步投影/重算任务队列；严格复用 CAS + lease + fencing，禁止悲观锁与 `SKIP LOCKED` |

**外键级联与 Collection Purge 清理契约**：
- 文档级表（`rag_kg_fact_evidence`、`rag_kg_entity_mention`、`rag_kg_extraction_state`、`rag_kg_extraction_job`）引用 `rag_documents(tenant_id, id)` 与集合级表（`rag_kg_fact`、`rag_kg_entity_alias`、`rag_kg_entity`）引用 `rag_collection(tenant_id, id)` 时，一方面在 V93 按拓扑依赖配置合理的 `ON DELETE CASCADE`（防孤儿与外键阻塞），另一方面在 `CollectionPurgeService` 的同步 `deletePurgeTargets` 与异步 `ASYNC_DELETE_PHASES`（含 `counts`/`derivedRowCount` 统计）中显式按子表到父表顺序分批删除上述 KG 表，确保大集合 purge 可控分批、不触发锁表或 FK 报错。

### 5.3 DDDML → PG 图谱确定性投影映射规则

解析 DDDML YAML/JSON 后，由 `DddmlGraphProjector` 在单次确定性流水线中产出以下受控节点与边（**0 LLM 调用**）：

| DDDML 结构 | 投射的 `rag_kg_entity`（`entity_type`） | 投射的 `rag_kg_fact`（受控谓词） | 证据挂载目标（`rag_kg_fact_evidence`） |
| :--- | :--- | :--- | :--- |
| 限界上下文 / 聚合 / 子实体 / 值对象 / 枚举 | `BOUNDED_CONTEXT`、`AGGREGATE`、`ENTITY`、`VALUE_OBJECT`、`ENUM` | `BELONGS_TO_CONTEXT`、`HAS_ENTITY`、`HAS_VALUE_OBJECT`、`REFERENCES_AGGREGATE`、`SUBTYPE_OF` | 对应聚合/值对象的 `json-record` 代际三元组（`chunk_index=0`） |
| 方法 / 领域事件 / Saga 步骤 | `METHOD`、`DOMAIN_EVENT`、`SAGA_STEP` | `HAS_METHOD`、`EMITS_EVENT`、`CONSUMED_BY`、`TRIGGERS_METHOD`（由 `EMITS_EVENT ∘ CONSUMED_BY` 确定性推导的因果桥接边，0 LLM，确保 `maxHops=2` 可覆盖 2 跳跨聚合因果链）、`ORCHESTRATES_STEP`、`COMPENSATES_WITH` | 对应 `Method` 或 `Aggregate` 的 `json-record` 代际三元组（`chunk_index=0`） |
| 状态机迁移 | `STATE` | `TRANSITIONS_VIA`（`properties` 存 `methodName`、`guardSummary`） | 对应 `StateMachine`/`Aggregate` 的 `json-record` 代际三元组（`chunk_index=0`） |
| 认知注解（`ubiquitousLanguage` / `aliases` / `doNotConfuseWith`） | 复用对应领域节点 | `aliases` → `rag_kg_entity_alias`；`doNotConfuseWith` → `DO_NOT_CONFUSE_WITH`（对称负约束边） | 对应 `json-record` 代际三元组（`chunk_index=0`） |

**严格留存 `jsonb_payload` 与原始 YAML、禁止进图的内容**：标量属性细节（长度、nullable、正则、默认值）、完整 CEL 校验/守卫表达式、完整参数签名列表、大段 `# rationale` 注释。

### 5.4 `GraphStore` SPI、1–2 跳有界展开 CTE 与三通道 RRF 融合

1. **`GraphStore` SPI（位于 `spring-ai-rag-api`，零反向依赖 `core`）**：
   - 因 `RetrievalScope` 与 `RetrievalFilters` 位于 `spring-ai-rag-core`，SPI 严禁直接引用它们；在 `spring-ai-rag-api` 定义自包含不可变值对象 `GraphRetrievalScope`（含 `collectionFilter`、`collectionIds`、`documentIds`、`documentType` 及可选规范化 JSONB/metadata 过滤条件），由 `spring-ai-rag-core` 侧的 `GraphScopeMapper` 将其与 `RetrievalScope` + `RetrievalFilters` 互转并复用 `RetrievalScopeSql.buildDocumentOnly`。
   - `upsertProjection(GraphProjectionBatch batch)`：按文档代际幂等写入实体、别名、事实与证据，并通过条件更新原子推进 `rag_kg_extraction_state.active_generation`。
   - `invalidateDocument(String tenantId, Long documentId, long staleBeforeGeneration)`：将过期代际证据标记失效；若某事实活跃证据归零则置 `status='INVALID'`（不物理删历史）。
   - `expandSubgraph(GraphExpansionRequest request)`：输入种子实体集合、`GraphRetrievalScope`、`maxHops`（硬上限 `2`）、`degreeCap`（默认 `50`）、`maxNodes`（默认 `200`）、谓词白名单与 `deadlineMs`；返回命中的规范化证据定位列表 `(document_id, local_index_generation, chunk_index, content_hash)` 与有界关系路径摘要。
2. **默认实现 `PostgresAdjacencyGraphStore`**：
   - **1–2 跳非递归有界展开 CTE**：因 PostgreSQL 语法禁止在 `WITH RECURSIVE` 递归项内使用 `LIMIT`，将硬上限 `maxHops <= 2` 直接展开为 `hop1` 与可选 `hop2` 两个非递归 CTE，在每跳内通过 `LATERAL (... ORDER BY f.id LIMIT :degreeCap)`（或 `ROW_NUMBER() OVER (PARTITION BY src_entity_id ORDER BY f.id) <= :degreeCap`）严格实施单点度数封顶、防环排重及总节点上限 `LIMIT :maxNodes`。
   - **全路径 ACL 与活跃集合下推**：别名精确匹配种子提取（`rag_kg_entity_alias → rag_kg_entity_mention`）与每一跳边展开（`rag_kg_fact → rag_kg_fact_evidence`）均必须 `INNER JOIN rag_documents d` 并 `LEFT JOIN rag_collection c ON c.id = d.collection_id`，强制叠加 `d.enabled = TRUE AND d.source_deleted_at IS NULL AND (d.collection_id IS NULL OR (c.deleted = FALSE AND c.enabled = TRUE AND c.purged_at IS NULL))`、`RetrievalScopeSql.buildDocumentOnly(scope, filters)` 谓词与 V85 租户 RLS，彻底杜绝不可见文档的实体存在性、别名命中或度数侧信道泄漏。
   - 查询超时或异常时，图通道返回 `TIMEOUT`/`UNAVAILABLE` 状态并直接降级，不拖垮向量+全文主路径。
3. **接入现有检索、证据守卫与 MCP 管线**：
   - **完整 `EvidenceSnapshotGuard` 回查**：在 `HybridRetrieverService` 中作为可选第三通道接入（从向量+全文候选 chunk 通过 `rag_kg_entity_mention` 与受 ACL 约束的别名精确匹配提取种子实体，默认不调 LLM）→ 调用 `GraphStore.expandSubgraph` → 联表回查 `rag_document_chunks`、`rag_document_local_index_state s`（`s.local_index_status = 'READY' AND s.content_hash = d.content_hash`）、`rag_documents d` 与 `rag_collection c`，完整填充 `EvidenceSnapshotGuard.validate` 所需的全部 `KEYWORD` 快照字段（`document_revision`、`content_hash`、`collection_id`、`local_index_generation`、`chunker_version`，**绝不新增 `GRAPH` `indexKind`**）。
   - **三通道 RRF 与覆盖模式**：在 `RetrievalUtils` 新增三通道加权 RRF 重载（保留原双通道签名，默认 `rag.kg.retrieval.weight=0.0` 时完全不触发图通道，保持字节级等价）；在 `CollectionCoverageMode.EACH_COLLECTION` 下按单个 Collection 范围执行图展开（`graphWeight == 0` 时跳过）；在 `RetrievalBranchStage` 新增 `GRAPH = "GRAPH"` 常量纳入只读检索诊断，并复用既有 Rerank 与 `RetrievalContextAssemblyPostProcessor`。
   - **MCP 与工具边界**：`JsonRecordSearchTool` 与 `RagMcpTools` 复用 `HybridRetrieverService` / `JsonRecordService`，无需为 MCP 新增额外权限参数；`RagMcpTools.countExcludedOutsideScope` 的 `RetrievalScope.unscoped()` 计数探测显式跳过图通道，避免额外 2 跳开销与 `excluded_count` 语义漂移；`JsonRecordSearchRequest` 增加向后兼容的可选字段 `includeGraphExpansion`（默认 `false`）。

### 5.5 API 契约（向后兼容，不破坏既有 OpenAPI 基线）

新增独立受控同步入口（置于 `rag.domain-model.enabled=true` 条件装配下，全部标注 `@ApiRoutePolicy`）：

- `POST /api/v1/rag/domain-models/dddml/sync`（需要 `RAG_WRITE`）：接收 `collectionKey`、`sourceNamespace`（默认 `default`；非 `default` 需 `rag.document-lifecycle.allow-non-default-namespace=true`）、`fileName`、`sourceRevision`、`expectedSourceRevision`、`yamlContent`、`lifecycleStatus`、`sourceReferences`、`unitEmbeddingPolicy`（默认 `ASYNC`，支持 `SYNC`/`SKIP`）、`projectToGraph`（默认跟随 `rag.kg.enabled`）。若 `projectToGraph=true` 且 `unitEmbeddingPolicy=SKIP`，快速失败返回 `400`（`SKIP` 不生成 `rag_document_chunks` 与 `READY` 本地索引代际，无法挂载图谱证据）。在单事务内完成 YAML/JSON 安全校验、体积边界校验、两层落库（原件固定 `embeddingPolicy=SKIP` + 拆解 `json-record` + 已移除单元 tombstone）与可选确定性图投影，返回同步摘要（原件 `documentId`、新增/更新/删除单元计数、投射实体/边计数与 `yamlSha256`）。
- `DELETE /api/v1/rag/domain-models/dddml/by-file`（需要 `RAG_WRITE`）：按 `collectionKey + sourceNamespace + fileName + sourceRevision` 在单事务内原子 tombstone 原件与所有派生 `json-record`，并级联失效对应图谱证据。
- 既有 `/api/v1/rag/json-records/*`（`JsonRecordSearchRequest` 仅新增可选 `includeGraphExpansion=false`）、`/api/v1/rag/search`、`/api/v1/rag/chat*` 与 `/mcp` 端点保持 100% 向后兼容。

---

## 六、分阶段文件级实施路线（WP0–WP5）

| 阶段 | 核心交付 | 主要文件级落点 | 阶段退出门槛 |
| :--- | :--- | :--- | :--- |
| **WP0：可行性探针（纯测试，不改生产主链）** | 构建自包含 DDDML 多聚合测试夹具（如 Order/Inventory/Payment/Refund 含状态机与 Saga）与 15–20 条跨聚合/跨事件评测问句，在本地临时表验证 1–2 跳图展开对 Recall@K 的实际收益 | `spring-ai-rag-core/src/test/resources/testdata/dddml-kg-probe/`、独立探针单测 | 证明 Recall@K 相对纯向量+全文基线有可判定提升；若无收益则停止投入并归档本规划 |
| **WP1：DDDML 安全解析与两层 `json-record` 同步（零迁移）** | 实现受限 SnakeYAML 解析器、语义卡片模板生成器、单事务两层同步/tombstone 协调服务与受控 HTTP 端点（默认关闭） | `spring-ai-rag-api`: `DddmlSyncRequest/Response`；`spring-ai-rag-core`: `com.springairag.core.domainmodel.*`（`DddmlYamlParser`、`DddmlUnitDecomposer`、`DddmlSyncService`、`RagDomainModelController`）、`DocumentMutationService`（同事务协调入口）；`spring-ai-rag-core/properties`: `RagDomainModelProperties` | 真实 PG HTTP 集成测试覆盖单事务原子回滚、幂等重放（含 `syncState` 校验）、CAS 冲突、删除单元 tombstone、仅改 `sourceReferences` 不重嵌入、体积超限与 YAML 炸弹返回 `400` |
| **WP2：V93 8 张表迁移、`TenantTableCatalog` 与 `GraphStore` SPI** | 新增 V93 事务 DDL 迁移与 RLS 自检、登记 `TenantTableCatalog` 与表归属清单、定义 `spring-ai-rag-api` 自包含 `GraphStore` SPI/`GraphRetrievalScope` 并实现 1–2 跳有界 CTE `PostgresAdjacencyGraphStore` | `V93__add_pg_knowledge_graph.sql`、`TenantTableCatalog.java`、`docs/drafts/MULTI_TENANCY_TABLE_CATALOG.md`、`spring-ai-rag-api`: `com.springairag.api.kg.GraphStore`/`GraphRetrievalScope` 等 DTO；`spring-ai-rag-core`: `com.springairag.core.kg.PostgresAdjacencyGraphStore`、`GraphScopeMapper`、`RagKgProperties` | V93 干净建库与升级通过、`TenantTableCatalogTest` 绿、`verify-multi-tenancy-rls.sh` 与 `verify-no-pessimistic-locks.sh` 绿 |
| **WP3：DDDML → PG 图谱确定性投影与失效联动** | 实现 `DddmlGraphProjector`（受控谓词初始化、实体/别名/边/证据三元组写入、单行 `rag_kg_extraction_state` 代际原子切换），通过可选 `KgInvalidationHook`（`@Autowired(required=false)`）直连 `DocumentMutationService.purgeDerivedIndexes`/`deleteContentReferences` 并补齐 `CollectionPurgeService` 同步/异步清理阶段 | `com.springairag.core.kg.DddmlGraphProjector`、`KgInvalidationHook`、`KgProjectionJobWorker`（CAS+lease）、`DocumentMutationService.java`、`CollectionPurgeService.java`、`DddmlSyncService` | 并发重复投影幂等 0 重复边、删/改/禁用文档后旧代际立即退出子图、同步与异步 Collection purge 均无 FK 报错且计数准确 |
| **WP4：三通道 RRF 融合、诊断与只读 MCP/Tool 验证** | 扩展 `RetrievalBranchStage.GRAPH` 与 `RetrievalUtils` 三通道 RRF 重载、在 `HybridRetrieverService`（含 `EACH_COLLECTION` 模式）接入默认权重 0 的图通道与完整 `EvidenceSnapshotGuard` 字段回查、验证 `JsonRecordSearchTool` 与 `RagMcpTools`（含 `countExcludedOutsideScope` 跳过图通道） | `RetrievalBranchStage.java`、`HybridRetrieverService.java`、`RetrievalUtils.java`、`RagMcpTools.java`、`JsonRecordSearchRequest.java`、`RagKgAutoConfiguration`（starter 条件装配） | 关闭开关字节级等价；开启后跨聚合 goldenset 达标、跨租户/跨 Collection（含别名种子匹配）防泄漏红队测试全过、`EvidenceSnapshotGuard` 校验 100% 通过、5 万 chunk/20 万边 p95 增量 ≤ 30 ms |
| **WP5：双语长青文档提升与交付收口** | 同步更新中英文 `architecture*`、`configuration*`、`rest-api*`、`project-context*` 与 OpenAPI 基线，过全量门禁与实现 `3/3` 检查 | `docs/*-zh-CN.md` & `docs/*.md`、OpenAPI snapshot | `mvn test` 全绿、`verify-project-docs.sh` 全绿、`verify-openapi-breaking-change.mjs` 绿 |

---

## 七、一次性验收矩阵

| 维度 | 适用性 | 验收方式与必须覆盖的断言 |
| :--- | :--- | :--- |
| **后端迁移与多租户安全** | **适用** | 可处置 PG 库从零跑完 `V1–V93` 与 `V92→V93` 增量升级；`TenantTableCatalogTest`、`scripts/verify-multi-tenancy-rls.sh`、`scripts/verify-multi-tenancy-guc.sh`、`scripts/verify-multi-tenancy-endpoint-guard.sh` 全绿；双租户 + 双 Collection 负向测试证明：受限 Key 绝不能通过实体存在性、别名种子、度数或 2 跳路径看到无权文档支撑的事实或 chunk。 |
| **后端核心集成与并发** | **适用** | `mvn clean compile test-compile` 与新增 PG/HTTP 集成测试：DDDML 单事务两层同步与回滚、相同 `yamlSha256`+`syncState=SYNCED` 幂等、stale `expectedSourceRevision` 返回 `409`、删字段/删聚合自动 tombstone、体积超限/YAML 别名炸弹/超深嵌套返回 `400`、并发重复投影无重复 `rag_kg_fact`、同步/异步 Collection purge 无 FK 阻塞、`scripts/verify-no-pessimistic-locks.sh` 通过。 |
| **检索质量、兼容与性能** | **适用** | 开关关闭时与 `main` 基线字节级等价（分数、字段、SQL 路径不变）；开启后在 WP0 跨聚合评测集上 Recall@K 达标；`scripts/verify-openapi-breaking-change.mjs` 无破坏性变更；5 万 chunk / 20 万边基准下图通道 p95 增量 ≤ 30 ms，超时自动降级不报错；`EvidenceSnapshotGuard` 校验图通道产出的 `KEYWORD` 快照全部通过。 |
| **运行时启动与 MCP** | **适用** | `postgresql` profile（`SINGLE` 与 `STRICT` 双模式）启动健康检查通过；`/mcp` 开启时 `rag_search_knowledge` 在图通道开启前后均严格按 `McpCallerContext` 过滤、拒绝入参注入 `tenantId`/`collectionKey`，且 `countExcludedOutsideScope` 跳过图通道。 |
| **前端 WebUI** | **N/A** | v1 不新增或修改任何 WebUI 页面、路由与既有前端消费的 JSON 字段（由 `verify-openapi-breaking-change.mjs` 兜底验证契约零破坏）。 |
| **真实 LLM 冒烟** | **按需（WP4）** | DDDML 确定性投影本身为 0 LLM 成本；仅在 WP4 验收向量+图谱混合检索端到端回答时，若 `.env` 凭据可用，按 `scripts/start-real-e2e-server.sh`（18081 端口）跑有界冒烟；凭据不可用则如实记录为环境限制。 |
| **文档门禁** | **适用** | `./scripts/verify-project-docs.sh` 与 `git diff --check` 全绿。 |

---

## 八、风险、降级与回滚策略

| 风险 | 缓解与硬护栏 | 一键降级 / 回滚路径 |
| :--- | :--- | :--- |
| **稠密实体引发展开扇出打穿超时** | 硬限制 `maxHops=2`、`degreeCap=50`、`maxNodes=200`、受控谓词白名单、1–2 跳非递归 `LATERAL LIMIT` 与独立分支 deadline；超限立即截断/降级 | 将 `rag.kg.retrieval.weight=0.0` 或 `rag.kg.enabled=false` 即可秒级恢复纯向量+全文检索 |
| **YAML 恶意输入导致内存/CPU 耗尽** | 仅允许 JSON 基本数据子集，SnakeYAML 强制 `SafeConstructor`、`maxAliasesForCollections=0`、禁用自定义 Tag、单文件体积上限（默认 512 KB）与最大嵌套深度 `32` | `rag.domain-model.enabled=false` 关闭同步入口 |
| **V93 迁移与旧表冲突或回滚需求** | V93 全部为纯增量新建表与索引，不改任何既有表列或约束；`rag_documents` 零结构修改 | 关开关即可停止读写新表；必要时可直接停用新表而不影响任何既有文档与检索数据 |
| **实体/事实与文档版本漂移** | 证据表不存 chunk 行 ID，仅存 `(document_id, local_index_generation, chunk_index)` 与 `content_hash`；回查失败直接丢弃并记 metric，不以游离三元组补位 | 运行幂等重建命令重新投影对应 Collection |

---

## 九、恢复入口与规划 `3/3` 检查记录

- **中断恢复入口**：**WP0 探针已在 `main` 分支通过验证**（`DddmlKgFeasibilityProbeTest` 4/4 全绿：18 条跨聚合/跨事件问句下，基线 `Recall@5=0.3519 / MRR=0.2056`，启用 1–2 跳有界图展开后 `Recall@5=0.6481 (+0.2963) / MRR=0.6111 (+0.4056)`，同时验证了零权重字节级等价、ACL 下推 0 泄漏与 YAML 别名炸弹拦截）。后续 **WP1–WP5 正式实施**须待用户明确开工指令后，在**隔离 worktree** 中创建特性分支与进度账本 `docs/drafts/DDDML_STORAGE_AND_PG_KG_PROGRESS.md` 起步。
- **规划检查状态**：**已完成独立评审 R1 修订与 WP0 探针验证**（WP1–WP5 正式开工前按工作流完成连续 `3/3` 最终确认）。

| 轮次 | 时间 | 检查视角 | 发现问题与处置 | 连续清零计数 |
| :--- | :--- | :--- | :--- | :--- |
| **修订轮（R0）** | 2026-12-08 | 源码契约核对（`DocumentMutationService.upsertJsonRecord`、`ExternalDocumentUpsertRequest`、`RetrievalScopeSql`） | 修正 4 处实质偏差：① `embeddingMode=SKIP` → `embeddingPolicy=SKIP`；② 补齐 `SKIP` 跳过本地关键词分块契约，明确领域单元默认 `ASYNC` 且 `projectToGraph=true && unitEmbeddingPolicy=SKIP` 快速失败 `400`；③ 统一证据定位术语为代际三元组 `(document_id, local_index_generation, chunk_index)` + `content_hash` 并明确 `RetrievalScopeSql.buildDocumentOnly` + `d.enabled = TRUE AND d.source_deleted_at IS NULL`；④ 统一 `rag_kg_extraction_job` 状态列 `status` 与部分唯一索引定义 | `0/3`（触发重新计数） |
| **第 1 轮** | 2026-12-08 | 冷启动 Coding Agent 与需求自包含性（[delivery-workflow-zh-CN.md](../delivery-workflow-zh-CN.md) §1、[AGENTS.md](../../AGENTS.md) 规则 18/21） | 六段结构、D1–D6 冻结默认值与可逆边界、Non-Goals、文件级落点与零外部私有耦合均完整自包含；无实质问题 | `1/3` |
| **第 2 轮** | 2026-12-08 | 运行时合同、多租户 RLS、并发与检索安全工程师 | V93 8 张 `TENANT_PRIVATE` 表登记要求、无悲观锁 CAS+lease 队列、`EvidenceSnapshotGuard` 仅用 `KEYWORD` 快照、每跳 `RetrievalScopeSql` ACL 下推与 MCP 边界均与源码对齐；无实质问题 | `2/3` |
| **第 3 轮** | 2026-12-08 | 验收矩阵、性能护栏与发布/回滚工程师 | 验收脚本与量化阈值（5 万 chunk / 20 万边 p95 ≤ 30 ms、YAML 炸弹防线、WP0 止损门槛）、默认关闭零破坏兼容与单开关回滚闭环完整；无实质问题 | `3/3`（历史） |
| **修订轮（R1）** | 2026-12-09 | 独立架构与工程对抗评审（6 维度全量源码核对） | 修正 4 项 P0 与 5 项 P1 实质缺陷：① `GraphStore` SPI 引入 `api` 侧 `GraphRetrievalScope` 消除 `api→core` 模块循环依赖；② `DddmlSyncService` 改为单事务协调器 + `syncState`/`unitManifestSha256` 校验，消除多记录半失败与 `yamlSha256` 重试黑洞；③ 补齐 V93 外键级联与 `CollectionPurgeService` 同步/异步清理阶段，并以可选 `KgInvalidationHook` 直连 `DocumentMutationService` 替代不存在的事件总线；④ 将 PG 不支持的 `WITH RECURSIVE + LIMIT` 改为 1–2 跳非递归有界 `LATERAL` CTE，补齐 `EvidenceSnapshotGuard` 全字段回查、`RetrievalUtils` 三通道 RRF 与 `RagMcpTools.countExcludedOutsideScope` 跳过逻辑；⑤ 收敛 `rag_kg_extraction_state` 单行语义、`collection_id NOT NULL`、V91/V92 租户约束与 job 状态域、别名种子 ACL 下推、`sourceNamespace` 门控与 `jackson-dataformat-yaml` JSON 子集解析边界 | `0/3`（触发重新计数） |

---

## 十、合并后代码复核与整改记录（`main @ 7436e77f`，2026-12-09）

对 `6d59c177..7436e77f`（59 files changed）逐文件复核，V93 8 张 `TENANT_PRIVATE` 表 + `FORCE RLS` + 复合 FK/索引、`DddmlYamlParser` JSON 子集安全防线、`RagDomainModelController` 路由策略与写端点登记、`DocumentMutationService`/`CollectionPurgeService` 失效与清理挂钩、`KgProjectionJobWorker` 无悲观锁 CAS+lease 均通过检查（0 个 P0）。发现 2 项 P1 实质缺陷并当场修复，另记录 3 项 P2 观察项在案：

### 已修复的 P1 缺陷

1. **图谱证据回填缺少本地索引代际对齐（`HybridRetrieverService.hydrateGraphEvidence`）**：原 SQL 将 `rag_document_chunks c` 与 `rag_document_local_index_state s` 仅按 `s.document_id = c.document_id` 关联，未约束 `c.local_index_generation = s.local_index_generation`，在存在历史代际 chunk 时可能回填旧代际文本。**已修复**：补齐 `AND c.local_index_generation = s.local_index_generation`，并新增单元测试 `HybridRetrieverGraphHydrationGuardTest` 锁定该 SQL 契约。
2. **`projectGraph=true` 与 `embedUnits=false`（`SKIP`）组合未按规划 §5.5 快速失败（`DddmlSyncService.syncFile`）**：当调用方显式传 `projectGraph=true` 且 `embedUnits=false` 时，领域单元按 `EmbeddingPolicy.SKIP` 落库，不生成 `rag_document_chunks` 与 `READY` 本地索引代际，导致图谱证据静默不可回填。**已修复**：在 `DddmlSyncService.syncFile` 入口校验并抛出 `IllegalArgumentException`（HTTP 400），新增单元测试 `DddmlSyncServiceGuardTest` 覆盖该拒绝分支。

### 记录在案的 P2 观察项（非阻断）

1. **每跳查询超时控制粒度**：`PostgresAdjacencyGraphStore.expand` 当前在 Java 侧跳间检查 `deadlineMs`，未对单条 SQL 设置 `SET LOCAL statement_timeout`（外层仍受 `HybridRetrieverService` 的 `CompletableFuture.orTimeout(retrievalTimeoutSeconds)` 兜底）；后续大规模图压测时可按需补充事务内 `SET LOCAL statement_timeout`。
2. **确定性投影谓词覆盖范围**：v1 `DddmlGraphProjector` 已覆盖 `HAS_ENTITY`、`HAS_METHOD`、`EMITS_EVENT`、`TRIGGERS_METHOD`、`HANDLES_COMMAND`、`BELONGS_TO_MODULE`、`USES_VALUE_OBJECT`、`USES_ENUM`、`REFERENCES_TYPE`；规划 §5.3 中的 `stateMachine` 迁移边与 `doNotConfuseWith` 负约束边留作后续增量谓词扩展，无破坏性。
3. **既有测试基线噪音**：`CollectionPurgePostgresIntegrationTest` 第 843 行（`rag_document_sync_runs` 计数断言）为合并前 `main` 既有问题，与本次 KG/DDDML 改动无关（已在 [进度账本](DDDML_STORAGE_AND_PG_KG_PROGRESS.md) 记录）。
