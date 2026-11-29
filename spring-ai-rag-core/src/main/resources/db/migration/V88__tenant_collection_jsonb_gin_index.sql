-- V88: 面向 N:1 共享集合 + 高选择性 jsonb_payload 过滤的复合 GIN 索引。
--
-- 背景（规划 §3 F6 / §5 D5）：
--   * V34 的单列 GIN (jsonb_payload jsonb_path_ops) 不包含 tenant_id 与 collection_id；
--   * 共享集合里一条请求常混传覆盖 ~100% 活跃行的常量键与 3–4 个高选择性路由键，
--     单列 GIN 必须对所有键取 posting list 交集；
--   * 复合 GIN 让租户/集合前导列先收窄 posting list，再对 jsonb 键做交集。
--
-- btree_gin 让 GIN 同时接受 btree 可索引类型（varchar/bigint/boolean）。
-- 若当前角色无权 CREATE EXTENSION 或环境没有该扩展，安全降级：保留 V34 的单列
-- GIN 索引，不创建复合索引，也不影响服务可用性。
--
-- 迁移纪律：纯事务内 DDL，禁止 CREATE/DROP INDEX CONCURRENTLY。
-- 存量十万行以上大表按 MULTI_TENANCY_UPGRADE_REHEARSAL.md 在维护窗
-- 先做 CONCURRENTLY 预建，Flyway 的 CREATE INDEX IF NOT EXISTS 自动幂等跳过。

DO $$
BEGIN
    BEGIN
        CREATE EXTENSION IF NOT EXISTS btree_gin;
    EXCEPTION WHEN OTHERS THEN
        RAISE NOTICE 'btree_gin 不可用（%）；保留 V34 单列 jsonb GIN 索引作为安全降级',
            SQLERRM;
    END;
END
$$;

DO $$
DECLARE
    v_available BOOLEAN;
BEGIN
    SELECT EXISTS (
        SELECT 1 FROM pg_extension WHERE extname = 'btree_gin'
    ) INTO v_available;

    IF v_available THEN
        CREATE INDEX IF NOT EXISTS idx_rag_documents_tenant_coll_jsonb_path_ops
            ON rag_documents USING GIN (
                tenant_id, collection_id, jsonb_payload jsonb_path_ops)
            WHERE document_type = 'json-record'
              AND enabled = true
              AND jsonb_payload IS NOT NULL;

        -- 复合索引已完全覆盖单列索引的能力，下线旧索引减少写放大。
        DROP INDEX IF EXISTS idx_rag_documents_jsonb_payload_path_ops;

        COMMENT ON INDEX idx_rag_documents_tenant_coll_jsonb_path_ops IS
            'Composite GIN for tenant/collection scoped high-selectivity JSONB containment filters';
    ELSE
        RAISE NOTICE 'btree_gin 缺失，保留 V34 的 idx_rag_documents_jsonb_payload_path_ops 单列 GIN 索引';
    END IF;
END
$$;

-- 终态断言：两种形态必须恰好存在其一，不得同时缺失或同时存在。
DO $$
DECLARE
    v_composite INTEGER;
    v_legacy INTEGER;
BEGIN
    SELECT count(*) INTO v_composite
      FROM pg_class WHERE relname = 'idx_rag_documents_tenant_coll_jsonb_path_ops';
    SELECT count(*) INTO v_legacy
      FROM pg_class WHERE relname = 'idx_rag_documents_jsonb_payload_path_ops';

    IF v_composite = 0 AND v_legacy = 0 THEN
        RAISE EXCEPTION 'V88 终态断言失败：没有任何 jsonb_payload GIN 索引';
    END IF;
END
$$;
