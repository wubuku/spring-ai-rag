-- V87: 清理 rag_embeddings 上的僵尸全文索引/生成列与 rag_documents 的冗余单列索引。
--
-- 背景（规划 §3 F1/F2/F8）：
--   * V11 建的 idx_rag_emb_chunk_trgm / idx_rag_emb_chunk_jieba 与 V16 的
--     idx_rag_embeddings_trgm 都是 rag_embeddings.chunk_text 的全文/相似度索引，
--     但 V43 已把关键词检索全量迁到 rag_document_chunks，这三个索引自此零引用；
--   * V15 的 search_vector_zh / search_vector_en 是 GENERATED ALWAYS STORED 派生列，
--     同样只服务于 rag_embeddings 上的旧全文路径，全仓 Java 代码零引用；
--     每插入一条向量都要额外计算两个 tsvector 并维护两个 GIN 索引；
--   * V81 的全局 idx_rag_embeddings_embedding_1024_hnsw 与
--     EmbeddingProfileIndexManager 维护的按 Profile 部分 HNSW（384/768/1024/1536）
--     在活动 1024 维 Profile 上重复建图，写成本与内存占用翻倍；
--   * rag_documents 上 idx_rag_doc_type（2–3 值）、idx_rag_doc_enabled（布尔）、
--     idx_rag_document_version（乐观锁列，从不单独检索）、idx_rag_doc_collection
--     （已被 V29 的 (collection_id, document_type) 与 V72 的 (collection_id, id) 前缀覆盖）
--     均为冗余或极低选择性索引。
--
-- HNSW 归属统一：由 EmbeddingProfileIndexManager.ensureIndex(profile) 为每个活动
-- Profile 维护部分索引 idx_rag_emb_p_<id>_<dim>_hnsw（WHERE embedding_profile_id = <id>
-- AND <col> IS NOT NULL）。该部分索引覆盖全部四种维度，检索 SQL 始终带
-- e.embedding_profile_id = <字面量>，因此可以安全下线全局无谓词索引。
--
-- 迁移纪律：纯事务内 DDL，禁止 CREATE/DROP INDEX CONCURRENTLY（V78/V81 教训）。
-- DROP INDEX / DROP COLUMN 只改系统目录、不重写表数据，锁持有时间为毫秒级；
-- 大表在线重建走 MULTI_TENANCY_UPGRADE_REHEARSAL.md 的运维独占连接流程。

-- 1. rag_embeddings：僵尸全文 GIN 与重复 trigram 索引
DROP INDEX IF EXISTS idx_rag_emb_chunk_trgm;
DROP INDEX IF EXISTS idx_rag_emb_chunk_jieba;
DROP INDEX IF EXISTS idx_rag_embeddings_trgm;
DROP INDEX IF EXISTS idx_rag_embeddings_search_vector_zh;
DROP INDEX IF EXISTS idx_rag_embeddings_search_vector_en;

-- 2. rag_embeddings：无用的 STORED 派生列（由 chunk_text 可无损重建）
ALTER TABLE rag_embeddings DROP COLUMN IF EXISTS search_vector_zh;
ALTER TABLE rag_embeddings DROP COLUMN IF EXISTS search_vector_en;

-- 3. rag_embeddings：与按 Profile 部分 HNSW 重复的全局 1024 维索引
DROP INDEX IF EXISTS idx_rag_embeddings_embedding_1024_hnsw;

-- 4. rag_documents：冗余或极低选择性的单列 B-tree
DROP INDEX IF EXISTS idx_rag_doc_type;
DROP INDEX IF EXISTS idx_rag_doc_enabled;
DROP INDEX IF EXISTS idx_rag_document_version;
DROP INDEX IF EXISTS idx_rag_doc_collection;

-- 终态断言：上述对象必须全部不存在，且不得留下同名残骸。
DO $$
DECLARE
    v_leftovers TEXT;
BEGIN
    SELECT string_agg(c.relname, ', ' ORDER BY c.relname)
      INTO v_leftovers
      FROM pg_class c
      JOIN pg_namespace n ON n.oid = c.relnamespace
      WHERE c.relkind = 'i'
        AND n.nspname = 'public'
        AND c.relname IN (
            'idx_rag_emb_chunk_trgm',
            'idx_rag_emb_chunk_jieba',
            'idx_rag_embeddings_trgm',
            'idx_rag_embeddings_search_vector_zh',
            'idx_rag_embeddings_search_vector_en',
            'idx_rag_embeddings_embedding_1024_hnsw',
            'idx_rag_doc_type',
            'idx_rag_doc_enabled',
            'idx_rag_document_version',
            'idx_rag_doc_collection');

    IF v_leftovers IS NOT NULL THEN
        RAISE EXCEPTION 'V87 终态断言失败：以下僵尸索引仍存在：%', v_leftovers;
    END IF;

    IF EXISTS (
        SELECT 1 FROM information_schema.columns
         WHERE table_schema = 'public'
           AND table_name = 'rag_embeddings'
           AND column_name IN ('search_vector_zh', 'search_vector_en')
    ) THEN
        RAISE EXCEPTION 'V87 终态断言失败：rag_embeddings 仍存在已下线的 search_vector_* 派生列。';
    END IF;
END
$$;
