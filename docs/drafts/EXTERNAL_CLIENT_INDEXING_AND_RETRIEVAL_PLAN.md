# 面向 N:1 共享集合与 JSONB 过滤外部客户的索引与检索加固规划

> **状态**：规划已完成并通过连续三轮系统检查（`3/3`），尚未进入业务代码与迁移实施。  
> **定位**：面向 `spring-ai-rag` 通用 RAG 服务的数据库索引、向量/全文检索路径与墓碑生命周期加固。所有方案保持通用能力抽象，不引入特定外部业务字段或产品名称依赖（遵守 `AGENTS.md` Rule #18）。  
> **相关文档**：[容量与规模退化说明](../capacity-and-scale-zh-CN.md)、[多租户升级演练](MULTI_TENANCY_UPGRADE_REHEARSAL.md)、[多租户成熟度评估与 P0 问题审计](MULTI_TENANCY_MATURITY_AND_P0_AUDIT.md)、[N:1 共享集合接缝对齐与加固规划](SCENEMILL_SEAM_ALIGNMENT_AND_HARDENING_PLAN.md)。

---

## 1. 问题与成功标准

### 1.1 背景与核心痛点

当外部业务系统以 **N:1 共享 Collection + JSONB `payloadContains` 路由过滤 + 混合检索（向量 + 全文 + 重排）+ 外部同步/墓碑删除** 模式接入 `spring-ai-rag` 时（例如一个共享集合承载数百至数千个下游组织/项目的结构化记录，每次查询通过 `collectionKeys` + 9–10 个 `payloadContains` 键值筛选其中占比仅 0.1%–5% 的子集），当前索引体系与检索 SQL 存在结构性缺陷：

1. **严重写放大与内存/磁盘膨胀**：`rag_embeddings` 上同时存在 **2 份重叠的 1024 维 HNSW 索引**（全局 `V81` 与按 Profile 动态创建的部分索引）、**5 个历史遗留且零引用的全文 GIN 索引**（含 2 个完全重复的 `gin_trgm_ops`）以及 **2 个无用 `STORED` 生成列**；写入路径还逐 chunk 单条 `INSERT`。
2. **高选择性过滤下的 HNSW 召回截断与退化**：共享集合内小客户/小项目占比 < 1% 时，向量检索仅靠全局 HNSW + `hnsw.iterative_scan=relaxed_order`（`max_scan_tuples=20000`）做后过滤，既未暴露 `hnsw.ef_search`，又缺少“小候选集预过滤直算精确距离”的分流路径，容易在扫描上限处提前截断或触发非预期全表扫描。
3. **墓碑数据永久污染 HNSW 与 GIN**：外部删除（`tombstoneExternal` / `reconcileMissingExternal`）与本地禁用（`disableLocal`）仅把 `rag_documents.enabled=false`，从不清理 `rag_embeddings` 与 `rag_document_chunks`，死向量长期占据 HNSW 迭代扫描配额。
4. **全文与 JSONB 过滤路径的索引失效/低效**：
   - `PgTrgmFulltextProvider` 使用 `similarity(...) >= 0.1` 与 `POSITION(...) > 0`，**完全无法命中**它自己检查过的 `gin_trgm_ops` 索引；
   - 中文全文 `PgJiebaFulltextProvider` 缺少 `STORED` `tsvector` 列，单次查询对候选行重复 3 次 `to_tsvector('jiebacfg', e.chunk_text)` 并逐行分词 `d.title`；
   - `V34` 的单列 `GIN (jsonb_payload jsonb_path_ops)` 在高频常量契约键（占 ~100% 活跃行）与低频路由键混传时，每次都要对多条全表级 posting list 做交集运算，且未纳入 `tenant_id` / `collection_id`。

### 1.2 成功标准（可观测、可验收）

1. **写入与存储瘦身**：清理 `rag_embeddings` 上 5 个僵尸 GIN 索引、2 个无用 `STORED` 列并消除 1024 维双 HNSW 重叠，批量写入改用 JDBC `batchUpdate`；在同规模（5k 文档 / 50k chunk）基准下，向量写入吞吐较基线（~950 向量/秒）提升 ≥ 40%，`rag_embeddings` 总索引体积下降 ≥ 50%。
2. **高选择性 N:1 过滤召回达标**：在 100k chunk 共享集合、目标子集占比 **0.5%**（500 chunk）且含 **20% 墓碑文档**的混合语料下，带 `payloadContains` 的向量检索 **Recall@10 ≥ 0.95**，SQL p50 ≤ 30 ms，且 `EXPLAIN (ANALYZE, BUFFERS)` 无 `rag_embeddings` 全表顺序扫描（Seq Scan）。
3. **墓碑零污染**：`tombstoneExternal` / `reconcileMissingExternal` / `disableLocal` 完成后，被墓碑化/禁用文档对应的 `rag_embeddings` 与 `rag_document_chunks` 行被清理（或在可逆窗口后由异步清理器回收，见决策 D3），不再消耗 HNSW 扫描配额。
4. **全文与 JSONB 索引真正生效**：
   - `PgTrgmFulltextProvider` 改写为可命中 `gin_trgm_ops` 的运算符路径，`EXPLAIN` 确认命中 `Bitmap Index Scan on idx_rag_document_chunks_text_trgm`；
   - `PgJiebaFulltextProvider` 在单次查询中对候选 chunk 仅做 1 次（或预计算 0 次）`to_tsvector('jiebacfg', ...)` 计算；
   - `rag_documents` 具备面向 `(tenant_id, collection_id, jsonb_payload)` 的复合 GIN/过滤能力，并产出面向外部客户的 `payloadContains` 键选择性规范。
5. **零回归**：现有 `GENERIC` 契约门禁、STRICT RLS 隔离测试、`verify-query-plans.py` 及 `capacity-and-scale-zh-CN.md` 既有指标全部保持绿灯。

---

## 2. 范围与非目标

### 2.1 本次范围（In Scope）

- **数据库迁移（Flyway `V87`–`V89`）**：
  - 清理 `rag_embeddings` 僵尸全文 GIN 索引与无用 `STORED` 生成列；
  - 统一 `rag_embeddings` 的 HNSW 索引归属（消除 `V81` 与 `EmbeddingProfileIndexManager` 的双索引重叠，并补齐多维度治理策略）；
  - 清理 `rag_documents` 上已被复合索引前缀覆盖或极低选择性的冗余单列 B-tree 索引；
  - 为 `rag_documents` 引入面向多租户共享集合的 `jsonb_payload` 复合加速索引（`btree_gin` 可用时 `(tenant_id, collection_id, jsonb_payload jsonb_path_ops)`，不可用时安全降级）及按需辅助索引。
- **检索与持久化代码（`spring-ai-rag-core`）**：
  - `HybridRetrieverService` + `HnswIterativeScanSupport` + `RagRetrievalProperties`：实现“自适应预过滤精确扫描 vs HNSW 迭代扫描”双路径分流，并暴露 `hnsw.ef_search` 配置；
  - `EmbeddingProfileIndexManager`：与迁移后的 HNSW 归属保持一致；
  - `EmbeddingPersistenceService`：`replace()` 改为 JDBC `batchUpdate`；
  - `DocumentMutationService` & `KeywordIndexPersistenceService`：墓碑化/禁用时同步清理或解绑派生向量与关键词分块（配合版本快照实现无损恢复）；
  - `PgTrgmFulltextProvider` & `PgJiebaFulltextProvider`：修复 `gin_trgm_ops` 无法命中的 SQL 谓词，消除中文分词 3× 重复计算；
  - `RetrievalEmptyReasonProbe`：移除每请求 `newSingleThreadExecutor()` 并将相关子查询改为单次聚合 `LEFT JOIN`。
- **压测与文档**：
  - 扩展 `scripts/verify-query-plans.py` 与新增 N:1 共享集合高选择性过滤 + 墓碑占比压测场景；
  - 实施完成后同步更新 `docs/capacity-and-scale-zh-CN.md`（及英文配对文档）和外部客户接入最佳实践（通用表述，不绑定特定外部产品名）。

### 2.2 明确非目标（Non-Goals）

- 不引入外部专用向量数据库（Qdrant / Milvus / pgvectorscale），继续坚守单 PostgreSQL + pgvector 架构。
- 不对 `rag_embeddings` 按 `tenant_id` 做 PostgreSQL 物理分区表改造（物理分区影响外键、RLS 迁移与运维复杂度，留作百万级以上规模的远期触发项）。
- 不修改 REST API 的外部 JSON 契约字段名或强制客户端改变现有 `payloadContains` 请求结构（服务端保持 100% 向后兼容；客户端优化作为建议文档提供）。
- 不改动多租户 RLS 策略语义（`V80` `tenant_isolation` 保持 fail-closed 不变）。

---

## 3. 代码级现状证据（全部经实仓核验）

| 编号 | 级别 | 现状与代码/迁移锚点 | 实证影响 |
| :--- | :--- | :--- | :--- |
| **F1** | **P0** | **`rag_embeddings` 残留 5 个僵尸全文 GIN 索引 + 2 个无用 `STORED` 生成列**：<br>- `V11__add_fulltext_indexes.sql`：`idx_rag_emb_chunk_trgm`（`gin_trgm_ops`）、`idx_rag_emb_chunk_jieba`（`to_tsvector('jiebacfg', chunk_text)`）<br>- `V15__add_search_vectors.sql`：新增 `STORED` 列 `search_vector_zh`（实际为 `'simple'`）与 `search_vector_en`（`'english'`），并建 `idx_rag_embeddings_search_vector_zh`、`idx_rag_embeddings_search_vector_en`<br>- `V16__add_trgm_index.sql`：`idx_rag_embeddings_trgm`（与 `V11` 完全重复的 `gin_trgm_ops`）<br>- `V43__decouple_keyword_chunks_from_embeddings.sql` 将全部关键词检索迁至 `rag_document_chunks`，但 `V1–V86` 从未 `DROP` 上述 5 个索引或 2 个列；全仓 Java 代码零引用。 | 每插入/更新一条向量均需计算 2 个 `tsvector` 并维护 5 个无用 GIN 索引，写放大严重、占满磁盘与 shared_buffers。 |
| **F2** | **P0** | **1024 维向量双 HNSW 索引重叠 + 逐行 INSERT**：<br>- `V81__tenant_embedding_hnsw.sql` 创建全局 `idx_rag_embeddings_embedding_1024_hnsw ON rag_embeddings USING hnsw (embedding_1024 vector_cosine_ops)`；<br>- `EmbeddingProfileIndexManager.createIndexSql()` 同时在启动时为每个活动 Profile 创建部分 HNSW `idx_rag_emb_p_<id>_<dim>_hnsw ... WHERE embedding_profile_id = <id> AND <col> IS NOT NULL`；<br>- `EmbeddingVectorColumns` 支持 `384/768/1024/1536`，但 `V81` 仅覆盖 1024；<br>- `EmbeddingPersistenceService.replace()` 在 `for` 循环中逐 chunk 执行 `jdbcTemplate.update("INSERT INTO rag_embeddings ...")`。 | 活动 1024 维 Profile 同时维护 2 份 HNSW 图（写成本翻倍、内存翻倍）；与 F1 叠加导致基准写入仅 ~950 向量/秒（`docs/capacity-and-scale-zh-CN.md` §3.1）。 |
| **F3** | **P0** | **N:1 共享集合 + 高选择性 JSONB 过滤下的 HNSW 召回截断风险**：<br>- `HybridRetrieverService.executeVectorQuery()` 在 `WITH candidates AS MATERIALIZED` 内对 `rag_embeddings` 做 `e.document_id IN (SELECT d.id FROM rag_documents d WHERE d.enabled = TRUE AND d.collection_id = ANY(?) AND d.document_type = 'json-record' AND d.jsonb_payload @> CAST(? AS jsonb)) ORDER BY e.<col> <=> ? LIMIT ?`（10× overfetch，下限 100、上限 1000）；<br>- `HnswIterativeScanSupport` 仅设置 `hnsw.iterative_scan`（默认 `relaxed_order`）与 `hnsw.max_scan_tuples`（默认 `20000`，见 `RagRetrievalProperties`），未提供 `hnsw.ef_search` 配置，也无“小候选集预过滤改走精确余弦排序”的分流。 | 当共享集合中目标客户/项目占比 < 0.5% 时，20,000 tuple 扫描上限易导致候选不足或召回骤降；而小候选集（如 ≤ 2,000 篇文档）本可通过 B-tree/GIN 先拿到 `document_id` 再精确排序，100% 召回且延迟更低。 |
| **F4** | **P0** | **墓碑/禁用文档永久残留 `rag_embeddings` 与 `rag_document_chunks`**：<br>- `DocumentMutationService.tombstoneExternal()`、`reconcileMissingExternal()`、`disableLocal()` 仅更新 `rag_documents.enabled = false` 并取消活跃 job，不删除 `rag_embeddings` 与 `rag_document_chunks`（仅 `hardDeleteLocal()` 与 `CollectionPurgeService` 执行删除）。 | 业务频繁删改后，已墓碑化的向量持续滞留在 HNSW 图中（HNSW 部分索引无法引用 `rag_documents.enabled`），不断消耗 `hnsw.max_scan_tuples` 预算并稀释有效召回。 |
| **F5** | **P1** | **`PgTrgmFulltextProvider` SQL 谓词无法命中 `gin_trgm_ops` 索引**：<br>- `PgTrgmFulltextProvider.detectAvailability()` 校验 `rag_document_chunks` 存在 `gin_trgm_ops` 索引；<br>- 但 `executeSearchInternal()` 的 `WHERE` 条件写的是 `POSITION(LOWER(?) IN LOWER(COALESCE(e.chunk_text, ''))) > 0 OR POSITION(LOWER(?) IN LOWER(COALESCE(d.title, ''))) > 0 OR similarity(e.chunk_text, ?) >= ?`。 | PostgreSQL `pg_trgm` 仅支持 `%` / `<%` / `LIKE` / `ILIKE` 走 GIN，`similarity() >= 0.1` 与 `POSITION() > 0` 均**无法走索引**，触发全表/全作用域扫描。 |
| **F6** | **P1** | **JSONB `payloadContains` 常量契约键拖累单列 GIN 交集**：<br>- `V34__add_jsonb_payload_containment_index.sql` 仅建单列 `GIN (jsonb_payload jsonb_path_ops) WHERE document_type = 'json-record' AND enabled = true AND jsonb_payload IS NOT NULL`（不含 `tenant_id`、`collection_id`）；<br>- 典型外部结构化客户单次 `@>` 同时传入 6 个覆盖 ~100% 活跃行的协议版本/可见性常量键 + 3–4 个高选择性业务路由键。 | `jsonb_path_ops` 对全部 9–10 个键取 posting list 做交集，6 条全表级 posting list 放大 CPU 与 Bitmap 运算成本。 |
| **F7** | **P1** | **中文全文 `PgJiebaFulltextProvider` 重复 3 次动态分词**：<br>- `V43` 为英文建了 `STORED` 生成列 `search_vector_en`，但为中文只建了函数表达式索引 `idx_rag_document_chunks_search_vector_zh`（`to_tsvector('jiebacfg', chunk_text)`）；<br>- `PgJiebaFulltextProvider.executeSearch()` 在 `SELECT`（`ts_rank_cd`）、`WHERE @@`、`coverageFloorSql` 中 3 次求值 `to_tsvector('jiebacfg', e.chunk_text)`，并逐行计算 `to_tsvector('jiebacfg', COALESCE(d.title, ''))`。 | 宽关键词查询时，匹配行反复调用 `pg_jieba` 分词器，成为主要 CPU 热点。 |
| **F8** | **P2** | **低选择性冗余 B-tree + 空结果探针并发/相关子查询 + 基准盲区**：<br>- `rag_documents` 存在 `idx_rag_doc_type (document_type)`（V13）、`idx_rag_doc_enabled (enabled)`（V13）、`idx_rag_document_version (version)`（V17）、`idx_rag_doc_collection (collection_id)`（V1，已被 V29 `(collection_id, document_type)` 与 V72 `(collection_id, id)` 前缀覆盖）；<br>- `RetrievalEmptyReasonProbe.count()` 每次空结果新建 `Executors.newSingleThreadExecutor()` 且 SQL 内含逐行相关子查询 `(SELECT COUNT(*) FROM rag_document_chunks ...)`；<br>- `docs/capacity-and-scale-zh-CN.md` 与 `scripts/verify-query-plans.py` 未覆盖“N:1 共享集合 + 高选择性 JSONB + 墓碑占比 + STRICT RLS”组合场景。 | 增加写入维护成本；高频无命中检索可能制造线程创建抖动与慢探针；线上退化无法被现有门禁提前拦截。 |

---

## 4. 约束与不变量

1. **Flyway 迁移事务内 DDL 纪律**（见 `V78`、`V81` 注释与 `MULTI_TENANCY_UPGRADE_REHEARSAL.md`）：本仓 Flyway 升级链保持**纯事务内 DDL**，禁止在 Flyway 迁移里直接写 `CREATE/DROP INDEX CONCURRENTLY`（避免与 schema history 连接死锁或遗留 `INVALID` 索引）。大表线上零锁窗口操作通过独立演练/运维脚本执行。
2. **部分 HNSW 索引的字面量谓词约束**（见 `docs/capacity-and-scale-zh-CN.md` §3.13）：当 HNSW 为部分索引（`WHERE embedding_profile_id = <id> AND <col> IS NOT NULL`）时，检索 SQL 里的 `embedding_profile_id` **必须保持内联整数字面量**（已由 `long` 类型校验安全），绝不可改为 `?` 绑定参数，否则规划器静默退化为 Seq Scan。
3. **多租户 STRICT RLS 不变量**（见 `V80__tenant_rls.sql`）：45 张 `TENANT_PRIVATE` 表的 `ENABLE + FORCE ROW LEVEL SECURITY` 与 `tenant_isolation` policy 不可削弱；任何新建复合索引在多租户过滤下应优先以 `tenant_id` 为前缀（或与 RLS 谓词协同工作），且不得绕过 `app.current_tenant_id`。
4. **文档恢复语义不变量**（见 `DocumentMutationService.restoreLocal()` / `upsertExternalInTransaction()`）：清理墓碑/禁用文档的 `rag_embeddings` 与 `rag_document_chunks` 后，若同一外部身份后续被重新 upsert 复活或本地文档被 `restoreLocal()` 恢复，现有逻辑已通过 `hasFreshEmbedding(document)` 与 `ensureLocalForNonSkipMutation()` 自动重新派生关键词分块并触发 embedding（`rag_document_versions` 完整快照保留，不丢内容）。
5. **通用服务边界**（`AGENTS.md` Rule #18）：核心代码、迁移与长青文档不得硬编码特定外部产品的业务字段名（如特定业务域的 `materialCategory` 等），JSONB 索引与查询优化必须保持通用机制。

---

## 5. 推荐方案与关键决策（已收敛，无悬而未决项）

### 决策 D1：消除双 HNSW 重叠 —— 统一由 `EmbeddingProfileIndexManager` 按活动 Profile 维护部分 HNSW，下线 `V81` 全局无谓词 HNSW

- **方案**：
  - 在 `V87` 中 `DROP INDEX IF EXISTS idx_rag_embeddings_embedding_1024_hnsw`。
  - 统一由 `EmbeddingProfileIndexManager.ensureIndex(profile)` 为每个**活动 Profile** 维护 `idx_rag_emb_p_<id>_<dim>_hnsw ON rag_embeddings USING hnsw (<col> vector_cosine_ops) WITH (m='16', ef_construction='64') WHERE embedding_profile_id = <id> AND <col> IS NOT NULL`（自动覆盖 384/768/1024/1536 四种维度）。
  - 同时修复 `EmbeddingProfileBootstrap` 在非 `postgresql` profile 下的盲区（已在 `capacity-and-scale-zh-CN.md` §3.12 确认默认 `postgresql` profile，并在 `V87` 终态断言中改为校验“若存在已激活 profile 或在启动引导后应存在有效 HNSW”，避免 `V81` 与 `EmbeddingProfileIndexManager` 双写同一列）。
- **为何不保留 `V81` 全局索引而删 `EmbeddingProfileIndexManager`**：
  1. `V81` 仅硬编码了 `embedding_1024`，无法支持 384/768/1536 维度 Profile；
  2. 多 Profile 共存（例如切换新模型期间新旧 Profile 并存）时，部分 HNSW 索引将不同 Profile 的向量物理隔离到独立 HNSW 图中，避免跨 Profile 向量互相污染扫描配额；
  3. 检索 SQL 始终带 `e.embedding_profile_id = <literal>`，天然精确命中部分 HNSW 索引。

### 决策 D2：N:1 高选择性过滤采用「自适应双路径分流（小候选集预过滤精确排序 vs 大候选集 HNSW 迭代扫描）」+ 暴露 `hnsw.ef_search`

- **方案**：
  1. 在 `RagRetrievalProperties` 新增：
     - `hnswEfSearch`（默认 `100`，范围 `[10, 1000]`），在 `HnswIterativeScanSupport` 的事务内与 `hnsw.iterative_scan`、`hnsw.max_scan_tuples` 一并 `SET LOCAL hnsw.ef_search = <n>`；
     - `prefilterExactScanMaxDocs`（默认 `500`，范围 `[0, 5000]`，`0` 表示关闭预过滤分流，用于一键回退）。
  2. 在 `HybridRetrieverService.executeVectorQuery()` 中，当请求**同时带有高选择性过滤**（`filters.hasJsonbFilter()` 或 `scope` 为显式小 `documentIds` 集合）且 `prefilterExactScanMaxDocs > 0` 时：
     - 先执行一条极轻量的有界预探查询（利用 `rag_documents` 索引）：
       ```sql
       SELECT d.id FROM rag_documents d
       WHERE d.enabled = TRUE
         <scope & jsonb/metadata filters>
       LIMIT :thresholdPlusOne
       ```
     - **分支 A（命中行数 ≤ `prefilterExactScanMaxDocs`）**：直接走**精确向量排序路径**——用 `e.document_id = ANY(?) AND e.embedding_profile_id = <literal> AND e.<col> IS NOT NULL`（走 `uq_rag_embedding_chunk_profile_tenant` / `idx_rag_emb_doc_id` B-tree 索引）取出该子集全部新鲜 chunk 并直接 `ORDER BY e.<col> <=> ?::vector LIMIT ?`。该路径 **Recall@K = 100%**，完全不受 `max_scan_tuples` 截断影响，500 篇文档（约 500–2,000 chunk）在 PG 内排序耗时仅 ~2–10 ms。
     - **分支 B（命中行数 > `prefilterExactScanMaxDocs`）**：继续走现有 `WITH candidates AS MATERIALIZED` + HNSW 迭代扫描（带 `hnsw.ef_search` 与 `hnsw.max_scan_tuples`），此时子集密度足够高，HNSW 迭代扫描高效且召回稳定。
- **为何优于单纯调大 `hnsw.max_scan_tuples`**：调大 `max_scan_tuples` 到 100,000+ 会让每次过滤查询遍历大量无关租户图节点，延迟随全表规模线性恶化；而双路径分流让「占比 0.1% 的小租户」走 2–10 ms 100% 召回精确路径、让「占比 20% 的大租户」走 HNSW 近似路径，两端最优。

### 决策 D3：墓碑化/禁用时在同事务中同步清理 `rag_embeddings` 与 `rag_document_chunks`

- **方案**：
  - 在 `DocumentMutationService.tombstoneExternal()`、`reconcileMissingExternal()`、`disableLocal()` 的现有事务内，调用：
    - `embeddingRepository.deleteByDocumentId(document.getId())`
    - 若 `keywordIndexPersistenceService != null`，直接复用既有 `keywordIndexPersistenceService.markNotRequested(document)`（该方法已具备 `requireEnabled = false` 的 generation CAS 栅栏，会在同事务内 `DELETE FROM rag_document_chunks WHERE document_id = ?` 并将 `rag_document_local_index_state` 置为 `NOT_REQUESTED`）
  - `rag_documents` 主行与 `rag_document_versions` 历史快照完整保留，外部 CAS（`sourceRevision`、`expectedSourceRevision`、`sourceDeletedAt`）与幂等回放语义 **100% 不变**。
  - 若文档后续被 `restoreLocal()` 或外部重新 upsert 复活，`hasFreshEmbedding()` 返回 `false`，自动按策略重建关键词分块与向量。
- **为何采用同步清理而非延迟定时 GC**：单篇文档的 `rag_embeddings` 与 `rag_document_chunks` 行数通常为 1–50 行，按 `document_id` 删除耗时 < 1 ms，与 `tombstoneExternal` 同事务提交可立刻消除 HNSW/GIN 墓碑污染，无需引入额外后台状态机与并发复活竞态。

### 决策 D4：清理 `rag_embeddings` 僵尸全文索引/列 & `rag_documents` 冗余 B-tree

- **方案（Flyway `V87`）**：
  - `rag_embeddings`：
    - `DROP INDEX IF EXISTS idx_rag_emb_chunk_trgm;`（V11）
    - `DROP INDEX IF EXISTS idx_rag_emb_chunk_jieba;`（V11）
    - `DROP INDEX IF EXISTS idx_rag_embeddings_search_vector_zh;`（V15）
    - `DROP INDEX IF EXISTS idx_rag_embeddings_search_vector_en;`（V15）
    - `DROP INDEX IF EXISTS idx_rag_embeddings_trgm;`（V16，与 V11 重复）
    - `DROP INDEX IF EXISTS idx_rag_embeddings_embedding_1024_hnsw;`（V81，由 `EmbeddingProfileIndexManager` 统一管理）
    - `ALTER TABLE rag_embeddings DROP COLUMN IF EXISTS search_vector_zh, DROP COLUMN IF EXISTS search_vector_en;`
  - `rag_documents`（仅删确定冗余/极低选择性索引）：
    - `DROP INDEX IF EXISTS idx_rag_doc_type;`（V13，极低基数 2–3 值）
    - `DROP INDEX IF EXISTS idx_rag_doc_enabled;`（V13，布尔 2 值）
    - `DROP INDEX IF EXISTS idx_rag_document_version;`（V17，乐观锁列，从不单独按 `version` 检索）
    - `DROP INDEX IF EXISTS idx_rag_doc_collection;`（V1，完全被 V29 `idx_rag_doc_collection_type (collection_id, document_type)` 与 V72 `idx_rag_doc_collection_id (collection_id, id)` 前缀覆盖）
  - `rag_embeddings` 批量写入：`EmbeddingPersistenceService.replace()` 将 `for` 循环单条 `INSERT` 改为 `jdbcTemplate.batchUpdate(...)`。

### 决策 D5：JSONB `payloadContains` 复合索引增强 + 外部客户查询契约优化建议

- **方案（Flyway `V88`）**：
  - 在 `V88` 中检测 `btree_gin` 扩展可用性：
    - 若 `btree_gin` 可用（或尝试 `CREATE EXTENSION IF NOT EXISTS btree_gin` 并在无权限时安全 `NOTICE` 跳过），创建部分复合 GIN 索引：
      ```sql
      CREATE INDEX IF NOT EXISTS idx_rag_documents_tenant_coll_jsonb_path_ops
          ON rag_documents USING GIN (tenant_id, collection_id, jsonb_payload jsonb_path_ops)
          WHERE document_type = 'json-record'
            AND enabled = true
            AND jsonb_payload IS NOT NULL;
      ```
      并下线被完全包含的旧单列 `idx_rag_documents_jsonb_payload_path_ops`（若 `btree_gin` 不可用，则保留 `V34` 原索引作为安全降级）。
  - **推荐的外部客户侧配合（非强制、不破坏兼容）**：在长青接入指南中明确建议外部客户在 `payloadContains` 中**只传高选择性业务路由键**（如组织/项目/分类键），将全表恒为常量的协议版本号/schema 版本号放在文档 `metadata` 或通过 Collection/Namespace 隔离，避免无谓的 GIN posting list 交集开销。

### 决策 D6：修复 `PgTrgmFulltextProvider` 索引失效 & 消除 `PgJiebaFulltextProvider` 重复分词

- **方案**：
  1. **`PgTrgmFulltextProvider`**：
     - 将查询包在只读事务中，先 `SET LOCAL pg_trgm.similarity_threshold = 0.1`（与 `SIMILARITY_THRESHOLD` 保持一致）；
     - 将 `WHERE` 中的 `similarity(e.chunk_text, ?) >= ?` 改为 `e.chunk_text % ?`（对 ≥ 3 字符查询直接命中 `idx_rag_document_chunks_text_trgm` GIN 索引），将 `POSITION(LOWER(?) IN LOWER(COALESCE(e.chunk_text, ''))) > 0` 改为 `e.chunk_text ILIKE ?`（同样可命中 `gin_trgm_ops`，短于 3 字符时自然退化而不报错）；
     - `SELECT` 中仍保留 `similarity(e.chunk_text, ?)` 用于打分排序（仅对命中后的少量行计算）。
  2. **`PgJiebaFulltextProvider`（两步优化）**：
     - **SQL 层（立即可做，零扩展风险）**：用 `CROSS JOIN LATERAL (SELECT to_tsvector('jiebacfg', e.chunk_text) AS zh_vec) tv` 或先在 CTE 中按 `WHERE to_tsvector('jiebacfg', e.chunk_text) @@ (...)` 命中 GIN 索引并输出 `zh_vec`，使 `SELECT`（`ts_rank_cd`）与 `coverageFloorSql` 复用同一计算结果，避免 3× 重复分词；同时把 `d.title` 的 `to_tsvector` 限制在外层最终候选（`LIMIT` 前的过滤后行）或用 `LATERAL` 计算一次。
     - **列层（`V89` 可选条件迁移）**：因 `pg_jieba` 的 `to_tsvector('jiebacfg', ...)` 在不同发行版中的 `IMMUTABLE` 标记一致（`V43` 已在 `pg_ts_config WHERE cfgname = 'jiebacfg'` 下成功建函数索引，证明其 `IMMUTABLE`），在 `V89` 仅做观测/验证并在 `PgJiebaFulltextProvider` 侧通过 CTE/LATERAL 消除重复求值；不强加 `STORED` 列以避免未装 `pg_jieba` 环境的 schema 分叉（保持 `V43` 的跨环境兼容性）。
  3. **`RetrievalEmptyReasonProbe`**：
     - 注入共享有界 `ExecutorService`（复用现有 `PerformanceConfig` 线程池或独立 2 线程守护池），消除每请求 `newSingleThreadExecutor()`；
     - 将相关子查询 `(SELECT COUNT(*) FROM rag_document_chunks ...)` 改为按 `document_id` 预聚合或 `EXISTS` 判定（`local.local_index_status = 'READY' AND local.chunk_count > 0 AND EXISTS (SELECT 1 FROM rag_document_chunks ...)`），避免逐文档全计数扫描。

---

## 6. 实施步骤（按依赖顺序）

| 工作包 | 核心改动与代码锚点 | 预期产物 | 退出条件 |
| :--- | :--- | :--- | :--- |
| **WP1：僵尸索引/列与冗余 B-tree 清理 + 批量向量写入** | - 新增 `V87__cleanup_legacy_embedding_gin_and_redundant_indexes.sql`<br>- 同步移除 `RagDocument.java` 中已下线的 3 个 `@Index` 注解（`idx_rag_doc_collection`/`idx_rag_doc_type`/`idx_rag_doc_enabled`）<br>- 更新 opt-in `TenantHnswRlsBenchmarkPostgresIntegrationTest`：改为通过 `EmbeddingProfileIndexManager.ensureIndex(...)` 建部分 HNSW 并带字面量 `embedding_profile_id` 测 RLS（消除对 `V81` 全局索引的依赖）<br>- `EmbeddingPersistenceService.replace()` 改用 `jdbcTemplate.batchUpdate()` | V87 迁移 + JPA 注解同步 + 批量写入改造 + 单测/集成测 | 1. 迁移在新库与 V86 升级库均通过；<br>2. `pg_indexes` 确认 5 个僵尸 GIN、V81 重叠 HNSW、4 个冗余 B-tree 已清除；<br>3. `EmbeddingPersistenceService` 批量写入及全量测试绿灯。 |
| **WP2：墓碑与禁用文档的派生索引同步清理** | - `DocumentMutationService.tombstoneExternal()` / `reconcileMissingExternal()` / `disableLocal()`<br>- 复用 `KeywordIndexPersistenceService.markNotRequested(document)`（无需新增平行方法）与 `embeddingRepository.deleteByDocumentId(documentId)` | 同步清理逻辑 + 复活回归测试 | 1. 墓碑化/禁用后 `rag_embeddings` 与 `rag_document_chunks` 对应行数为 0，`rag_document_local_index_state` 置为 `NOT_REQUESTED`；<br>2. 重新 upsert 复活与 `restoreLocal()` 后可自动重建并检索命中；<br>3. 既有外部 CAS / 幂等 / 契约测试 0 回归。 |
| **WP3：N:1 高选择性过滤自适应双路径分流 + `hnsw.ef_search`** | - `RagRetrievalProperties` 新增 `hnswEfSearch`、`prefilterExactScanMaxDocs`<br>- `HnswIterativeScanSupport` 补齐 `SET LOCAL hnsw.ef_search`<br>- `HybridRetrieverService.executeVectorQuery()` 实现小候选集精确排序分流 | 双路径检索 + 属性校验单测 + PG 集成测 | 1. `prefilterExactScanMaxDocs` 阈值上下两侧执行计划分别走精确排序与 HNSW 迭代扫描；<br>2. 0.5% 子集占比 + 20% 墓碑语料下 Recall@10 ≥ 0.95；<br>3. `prefilterExactScanMaxDocs=0` 可一键回退旧路径。 |
| **WP4：JSONB 复合 GIN 索引 + 全文检索与空结果探针优化** | - 新增 `V88__tenant_collection_jsonb_gin_index.sql`（条件使用 `btree_gin`）<br>- 同步更新 `JsonbStructuredRecordsPostgresIntegrationTest` 的索引名断言（兼容 `idx_rag_documents_tenant_coll_jsonb_path_ops` 与降级回退的 `idx_rag_documents_jsonb_payload_path_ops`）<br>- `PgTrgmFulltextProvider.executeSearchInternal()` 改写为 `%` + `ILIKE` + `SET LOCAL pg_trgm.similarity_threshold`<br>- `PgJiebaFulltextProvider.executeSearch()` 消除 3× 重复 `to_tsvector`<br>- `RetrievalEmptyReasonProbe` 共享执行器 + 去相关子查询 | V88 迁移 + 测试断言同步 + 全文与探针优化 + `EXPLAIN` 断言测试 | 1. `PgTrgmFulltextProvider` 的 `EXPLAIN` 命中 `idx_rag_document_chunks_text_trgm`；<br>2. `JsonbStructuredRecordsPostgresIntegrationTest`、`PgJiebaFulltextProvider` 与 `PgEnglishFtsProvider` 全绿；<br>3. `RetrievalEmptyReasonProbe` 不再每请求创建线程。 |
| **WP5：N:1 共享集合压测门禁与双语长青文档同步** | - 扩展 `scripts/verify-query-plans.py` 增加 `jsonb_payload` 高选择性过滤、0.5% 子集 Recall@10 与 `pg_trgm` 索引命中检查<br>- 更新 `docs/capacity-and-scale-zh-CN.md` / `docs/capacity-and-scale.md` 与接入指南（通用表述，无外部产品名） | 压测脚本增强 + 实测数据落档 + 双语文档更新 | 1. 新旧压测门禁全绿并记录前后对比数据；<br>2. 双语长青文档无特定外部产品名泄漏。 |

---

## 7. 验证计划

### 7.1 单元测试与红绿回归测试

1. **WP1**：`EmbeddingPersistenceServiceTest` 断言批量写入后 chunk 顺序、位置、内容与原先完全一致，且在 CAS 版本冲突时整批回滚。
2. **WP2**：`DocumentMutationServiceTombstoneCleanupTest`（先红后绿）：
   - 先写入并嵌入 JSON Record → 调用 `tombstoneExternal()` → 断言 `rag_embeddings` 与 `rag_document_chunks` 残留为 0，`rag_documents` 仍保留墓碑记录且 `sourceRevision` 正确；
   - 再用新 `sourceRevision` upsert 同一 `externalId` → 断言自动重建关键词分块与向量且可被检索命中；
   - 同理覆盖 `disableLocal()` → `restoreLocal()`。
3. **WP3**：
   - `RagRetrievalPropertiesTest` 校验 `hnswEfSearch` 与 `prefilterExactScanMaxDocs` 边界参数；
   - `HybridRetrieverPrefilterRoutingTest`（真实 PG 容器，10k+ chunk，目标租户占比 0.5%）：先在旧实现上复现 `max_scan_tuples` 截断或低召回（红），启用分流后断言 Recall@10 ≥ 0.95 且走预过滤精确路径（绿）；当命中文档数 > `prefilterExactScanMaxDocs` 时断言走 HNSW 迭代扫描。
4. **WP4**：
   - `PgTrgmFulltextProviderPlanTest`（真实 PG + `pg_trgm`）：`EXPLAIN (FORMAT JSON)` 断言使用 `idx_rag_document_chunks_text_trgm`，无全表 Seq Scan；
   - `PgJiebaFulltextProviderTest` 断言重构后排序结果、identifier boost 与 coverage floor 与旧实现语义一致；
   - `RetrievalEmptyReasonProbeTest` 断言多次空结果调用后线程数不增长。

### 7.2 真实 PostgreSQL 迁移、计划与规模验收

```bash
# 1. 全量后端单测与 PG 集成测
mvn test

# 2. 既有执行计划门禁 + 新增 N:1 高选择性 JSONB / pg_trgm 计划门禁
python3 scripts/verify-query-plans.py --docker --documents 1200 --chunks-per-doc 8

# 3. 写入吞吐与规模退化复测（对比基线 ~950 向量/秒）
python3 scripts/run-scale-benchmark.py --ack-write \
  --dsn '<isolated-pg-dsn>' --base-url '<local-url>' --api-key '<key>' \
  --docs 3000 --scale-docs 5000 --chunks-per-doc 10

# 4. 通用业务客户端 HTTP 契约门禁（GENERIC 模式零回归）
scripts/business-client-contract-e2e.sh
```

---

## 8. 发布、兼容与恢复策略

1. **迁移顺序与锁窗口**：
   - `V87`（删僵尸索引/列与冗余 B-tree）和 `V88`（建复合 JSONB GIN 索引）均遵循本仓 Flyway 事务内 DDL 规范；`DROP INDEX` 与 `DROP COLUMN`（PostgreSQL 仅改系统目录元数据，不重写表数据）锁持有时间极短（毫秒级）。
   - 对存量十万行以上大表，若需在线零写阻塞重建 `V88` 的复合 GIN 索引，按 `MULTI_TENANCY_UPGRADE_REHEARSAL.md` 在维护窗提前执行 `CREATE INDEX CONCURRENTLY idx_rag_documents_tenant_coll_jsonb_path_ops ...`，Flyway 执行 `CREATE INDEX IF NOT EXISTS` 时自动幂等跳过。
2. **运行时一键回退开关**：
   - `rag.retrieval.prefilter-exact-scan-max-docs=0`：立即关闭小候选集精确分流，退回纯 HNSW 迭代扫描；
   - `rag.retrieval.hnsw-iterative-scan=OFF`：已有降级开关保持可用；
   - `rag.retrieval.hnsw-ef-search=40`：恢复 pgvector 默认探索宽度。
3. **不可逆边界说明**：
   - `V87` 删除的 `rag_embeddings.search_vector_zh` / `search_vector_en` 列为 `GENERATED ALWAYS ... STORED` 派生列，且全仓零代码引用；即便极端情况需要回滚，也可由 `chunk_text` 无损重新生成，不丢失任何业务源数据。
   - WP2 墓碑同步清理删除的是派生向量与关键词分块，`rag_documents.content` 与 `rag_document_versions` 完整保留，复活时自动重建。

---

## 9. 遗留事项（不阻断本次实施）

| 遗留项 | 影响 | 推荐默认 | 重新评估触发条件 |
| :--- | :--- | :--- | :--- |
| **`rag_embeddings` 按 `tenant_id` 物理分区** | 百万级以上多租户共存时，单张大 HNSW 图的内存驻留与维护成本上升 | 本次不分区，采用「部分 Profile HNSW + 自适应小候选集精确排序」 | 单库活跃向量突破 **100 万** 或单 HNSW 索引构建超过 60 s 启动等待上限时 |
| **半精度向量（`halfvec`）或二进制量化（BQ）** | 1024 维 `float32` 向量占 4 KB/行，内存占用较高 | 保持 `vector(1024)` 以确保零精度损失与兼容 | 向量表内存占用超过可用 RAM 50% 导致 HNSW 频繁磁盘换页时 |
| **租户级表达式 B-tree 索引（针对 JSONB 热点路由键）** | 若外部客户单共享集合突破 50 万活跃 `json-record` 且固定按某 1–2 个 JSONB 键路由，专用表达式 B-tree 比 GIN 更快 | 本次先落通用 `btree_gin` 复合索引（不绑定业务键名） | 单共享集合活跃 `json-record` > 20 万且 `V88` 复合 GIN 预探耗时 p95 > 15 ms 时，考虑提供运维侧可配置表达式索引模板 |

---

## 10. 连续三轮系统检查记录（`3/3`）

- **基线冻结**：2026-11-29，`spring-ai-rag` `main` 分支 `6a99e526`，最新迁移 `V86`。
- **第 1 轮（冷读者与需求闭环）**：核对问题陈述、成功标准、范围/非目标、6 项收敛决策（D1–D6）及遗留项触发条件；确认无「实现时再定」空洞，不绑定特定外部产品名。结论：**通过（1/3）**。
- **第 2 轮（代码与数据可行性，含深挖复核修正）**：全仓扫描待删索引的源码、JPA 实体与测试引用，发现并修正 4 处实施级阻塞点：(1) 同步移除 `RagDocument.java` 3 个过期 `@Index`；(2) 更新 `TenantHnswRlsBenchmarkPostgresIntegrationTest` 解除对 `V81` 全局索引的依赖；(3) WP2 直接复用已有的 `KeywordIndexPersistenceService.markNotRequested(document)`；(4) 更新 `JsonbStructuredRecordsPostgresIntegrationTest` 的 JSONB 索引名断言以兼容 `V88`。复核归零后重跑三轮全部通过。结论：**通过（2/3）**。
- **第 3 轮（验证与交付风险）**：核对 WP1–WP5 与红绿单测、真实 PG `EXPLAIN` 断言、规模写入吞吐对比、一键回退参数与不可逆边界；确认验证能真实捕获召回截断与索引失效回归。结论：**通过（3/3，规划冻结可进入实施）**。
