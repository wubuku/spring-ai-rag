# 面向 N:1 共享集合与 JSONB 过滤外部客户的索引与检索加固进度

> 权威规划：[EXTERNAL_CLIENT_INDEXING_AND_RETRIEVAL_PLAN.md](EXTERNAL_CLIENT_INDEXING_AND_RETRIEVAL_PLAN.md)（v1 冻结基线，3/3 系统检查通过）
> 本文件是本轮实施唯一进度账本；每完成一个工作包先落盘更新，再推进下一包。

## 0. 基线与环境

- 分支：`feat/external-client-indexing-hardening`
- worktree：`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag-ext-client-indexing`
- 基线 commit：`f5e2445a8584a890d1a3fec3b24296c17181ddd5`（`main`）
- 迁移水位：V1–V86；本轮新增 `V87`、`V88`，均为纯事务内 DDL
- 禁止项：Flyway `CONCURRENTLY`、悲观锁/`SKIP LOCKED`/advisory lock、REST 契约字段变更、
  `.env*`/版本号/WebUI/CI 改动、硬编码特定外部业务产品名（Rule #18）
- 当前状态：WP4 完成，WP5 待开始

## 1. 工作包进度

| WP | 主题 | 状态 | 关键实测 |
|---|---|---|---|
| WP1 | 僵尸索引/列清理 + HNSW 归属统一 + 批量向量写入 | 完成 | 见下 |
| WP2 | 墓碑/禁用文档派生索引同步清理 | 完成 | 见下 |
| WP3 | 高选择性过滤自适应双路径 + `hnsw.ef_search` | 完成 | 见下 |
| WP4 | JSONB 复合 GIN + 全文检索与空结果探针优化 | 完成 | 见下 |
| WP5 | 压测门禁扩展与双语文档同步 | 待开始 | 待补 |

## 2. 本地 checkpoint

| 日期 | Commit | 说明 |
|---|---|---|
| 2026-11-30 | 待创建 | 初始化进度账本 |
| 2026-11-30 | 本 WP 完成后创建 | WP1：V87 清理迁移、JPA 索引注解同步、批量向量写入、基准测试改造 |
| 2026-11-30 | 本 WP 完成后创建 | WP2：墓碑/禁用同步清理派生索引 + 单测 + 真实 PG 集成测 |
| 2026-11-30 | 本 WP 完成后创建 | WP3：双路径分流、`hnsw.ef_search` 与属性/集成测 |
| 2026-11-30 | 本 WP 完成后创建 | WP4：V88 复合 GIN、pg_trgm/Jieba 索引与探针优化 |

## 3. 验证记录

待各工作包完成后追加实际执行命令、结果与证据位置。

### WP1 实测

- 新增 `V87__cleanup_legacy_embedding_gin_and_redundant_indexes.sql`：删除 `rag_embeddings` 的 5 个僵尸全文 GIN 与重复 trigram 索引、2 个无用 `STORED` 派生列、V81 全局 1024 维 HNSW；删除 `rag_documents` 的 4 个冗余/极低选择性单列 B-tree；含终态断言（索引与列必须全部消失）。纯事务内 DDL，无 `CONCURRENTLY`。
- `RagDocument.java` 同步移除 3 个过期 `@Index`（`idx_rag_doc_collection` / `idx_rag_doc_type` / `idx_rag_doc_enabled`）。
- `scripts/rebuild-search-vectors.sql` 删除：它唯一作用是重建 V87 下线的两个派生列，保留必然失败；全仓无引用。
- `EmbeddingPersistenceService.replace()` 改为 `jdbcTemplate.batchUpdate(...)`（`BatchPreparedStatementSetter` 逐行绑参，行序、位置、内容与改写前一致）。
- `mvn -pl spring-ai-rag-core -Dtest='EmbeddingPersistenceServiceTest,EmbeddingPersistenceServiceReplaceTailTest' test`：26/26 通过（批量绑参逐行断言 + CAS 冲突整批回滚断言）。
- `mvn -pl spring-ai-rag-core -Dtest='TenantHnswRlsBenchmarkPostgresIntegrationTest' -Dtenant-hnsw-bench.it.enabled=true test`：1/1 通过。真实 PG16 + Flyway **87 个迁移全部成功（v87）**；改用 `EmbeddingProfileIndexManager.ensureIndex(...)` 建按 Profile 部分 HNSW，基准 SQL 带字面量 `embedding_profile_id = 9001`；实测 `anyAnnIndexOnRagEmbeddings=1`、`annIndexUsable=true`、`pureAnnUsesHnsw=true`、`rlsQueryMs=80 / noRlsQueryMs=51`、RLS 开销比 **1.569**（门槛 ≤3，通过）；部分 HNSW 定义断言含字面量谓词。
- 小数据集（2000 行）下默认计划选精确排序 + top-N heapsort 而非 HNSW，属成本估算的正常结果；基准以「禁用 seqscan + 禁用 sort 后必须走 ANN」与「索引定义含字面量谓词」两项断言证明索引真实可用，不伪造 ANN 命中。

### WP2 实测

- 生产改动：`DocumentMutationService.purgeDerivedIndexes(document)` 新增于 `tombstoneExternal()` / `reconcileMissingExternal()` / `disableLocal()` 的既有事务内 —— `embeddingRepository.deleteByDocumentId(...)` + 复用既有 `keywordIndexPersistenceService.markNotRequested(document)`（已带 `requireEnabled=false` 的 generation CAS 栅栏，会删 `rag_document_chunks` 并置 `NOT_REQUESTED`），未新增平行方法。
- `rag_documents` 主行、`rag_document_versions` 快照、外部 CAS 与幂等语义不变；复活路径由既有 `hasFreshEmbedding()` / `ensureLocalForNonSkipMutation()` 自动重建。
- 新增 `DocumentMutationServiceTombstoneCleanupTest`：6/6 通过（墓碑清理、对账清理、本地禁用清理、禁用后恢复重建、重复禁用不重复清理、stale expected 仍 409 且不清理）。
- 新增 `TombstoneDerivedIndexCleanupPostgresIntegrationTest`（真实 PG16 + Flyway v87）：1/1 通过。墓碑后 `rag_embeddings`/`rag_document_chunks` 归零、`rag_document_local_index_state=NOT_REQUESTED`、`source_revision` 推进而主行保留；新 revision 以 `EmbeddingPolicy.ASYNC` 复活后关键词分块自动重建。
- 说明：关键词派生只在非 `SKIP` 策略下触发（`ensureLocalForNonSkipMutation` 的既有语义），故复活验证使用 `ASYNC`；`SKIP` 表示调用方明确不要派生。

### WP3 实测


- `RagRetrievalProperties` 新增 `hnswEfSearch`（默认 100，范围 [10,1000]）与 `prefilterExactScanMaxDocs`（默认 500，范围 [0,5000]，`0` 一键回退）。
- `HnswIterativeScanSupport` 能力探测纳入 `hnsw.ef_search`，并在事务内 `SET LOCAL hnsw.ef_search = <受校验整数>`（与 `iterative_scan` / `max_scan_tuples` 一起）。
- `HybridRetrieverService` 在带高选择性过滤时先执行 `LIMIT threshold+1` 的轻量预探：命中 ≤ 阈值走 `e.document_id = ANY(?) AND e.embedding_profile_id = <字面量>` 精确余弦排序路径（Recall@K=100%）；超过阈值回 `WITH candidates AS MATERIALIZED` + HNSW 迭代扫描。无过滤或阈值为 0 时不分流。
- `mvn -pl spring-ai-rag-core -Dtest='HybridRetrieverPrefilterRoutingTest,HybridRetrieverHnswGucTest,HnswIterativeScanSupportTest,RagRetrievalPropertiesTest' test`：30/30 通过（小/大候选集分流、空候选集、阈值 0 回退、属性边界、GUC 三项含 ef_search）。
- `mvn -pl spring-ai-rag-core -Dtest='PrefilterRoutingPostgresIntegrationTest' -Dprefilter-routing.it.enabled=true test`：1/1 通过。真实 PG16 + 4000 chunk 共享集合 + 目标子集 0.5%（20 篇）+ 20% 墓碑；精确路径 Top-10 含最近邻（Recall@10=1.0），大候选集查询正常返回 10 条。
- 4000 行规模下 PG 成本估算常选精确排序而非 HNSW，属正常；ANN 索引可用性由 WP1 的 `TenantHnswRlsBenchmarkPostgresIntegrationTest`（强制计划）与 WP5 的 `verify-query-plans.py` 覆盖，不在本测试里伪造 ANN 命中。

### WP4 实测

- 新增 `V88__tenant_collection_jsonb_gin_index.sql`：尝试启用 `btree_gin`，可用时建 `idx_rag_documents_tenant_coll_jsonb_path_ops ON rag_documents USING GIN (tenant_id, collection_id, jsonb_payload jsonb_path_ops) WHERE document_type='json-record' AND enabled=true AND jsonb_payload IS NOT NULL` 并下线 V34 单列索引；扩展不可用时安全降级保留 V34。纯事务内 DDL，终态断言“复合或单列索引至少一个存在”。
- `JsonbStructuredRecordsPostgresIntegrationTest` 3/3 通过：兼容两种索引形态，并断言 GIN 索引对象真实存在；小表 EXPLAIN 选 Seq Scan 属正常成本估算，索引命中由 WP5 的 `verify-query-plans.py` 覆盖。
- `PgTrgmFulltextProvider` 改写为 `e.chunk_text % ?` + `ILIKE ?`（WHERE 与 SELECT 打分），并在只读事务模板内 `SET LOCAL pg_trgm.similarity_threshold = 0.1`；`FulltextSearchProviderFactory` 注入可选事务管理器，保证 SET 与查询同连接。`PgTrgmFulltextProviderTest` 15/15 及相关长尾全绿。
- `PgJiebaFulltextProvider` 用 `CROSS JOIN LATERAL (SELECT to_tsvector('jiebacfg', e.chunk_text) AS zh_vec) tv` 复用单次分词，SELECT 的 `ts_rank_cd`、WHERE 的 `@@`、`coverageFloorSql` 全部引用 `tv.zh_vec`；测试断言 `to_tsvector('jiebacfg', e.chunk_text)` 在 SQL 中恰好出现 1 次。`PgJiebaFulltextProviderTest` 10/10 与长尾全绿。
- `RetrievalEmptyReasonProbe` 改为共享有界 2 线程池（不再每请求 `newSingleThreadExecutor`），逐文档 `SELECT COUNT(*)` 改为 `EXISTS` 判定；`RetrievalEmptyReasonProbeTest` 5/5 通过。
- 本 WP 相关单测合计 44/44 通过。

## 4. 红绿证明

按规划 §7.1 逐条执行“先红后绿”；结果待补。

## 5. 恢复入口与已知限制

- 恢复时先 `git -C <worktree> status` 与本文件对照；不要在 `main` 上改业务代码。
- 所有真实 PostgreSQL 验证使用一次性容器与独立端口，不连接共享 dev 库。
