-- 多租户生产编排的一次性角色初始化。
--
-- 由 PostgreSQL 官方镜像的 /docker-entrypoint-initdb.d 在空数据目录首次启动时执行；
-- 也可在 bootstrap 脚本中重复执行（所有语句均为幂等形态）。
--
-- 安全边界：
--   * rag_migrator 只负责 Flyway DDL，拥有 public schema 的 CREATE 权限；
--   * rag_app 是业务运行角色，NOSUPERUSER + NOBYPASSRLS + NOINHERIT；
--   * 通过 ALTER DEFAULT PRIVILEGES 让 rag_migrator 后续创建的表/序列自动授权给
--     rag_app，避免每次迁移后手工补 GRANT；
--   * 密码只从容器环境读取，不写入镜像、SQL、compose 或日志。

\getenv migrator_password RAG_MIGRATOR_PASSWORD
\getenv app_password RAG_APP_PASSWORD
\set ECHO none
-- DO 块看不到 psql 变量；set_config 只作用于当前 psql 会话，
-- 使 SQL 层校验可用，同时避免密码进入容器进程 argv。
SELECT set_config('rag.migrator_password', :'migrator_password', false) AS migrator_validated,
       set_config('rag.app_password', :'app_password', false) AS app_validated \gset

-- psql \quit 不保证非零退出；密码策略必须在 SQL 层 fail-closed，
-- 覆盖 compose 直接初始化和 bootstrap 重跑两条路径。
DO $$
DECLARE
    migrator_password text := current_setting('rag.migrator_password', true);
    app_password text := current_setting('rag.app_password', true);
BEGIN
    IF coalesce(length(migrator_password), 0) < 24 THEN
        RAISE EXCEPTION 'RAG_MIGRATOR_PASSWORD must be at least 24 characters';
    END IF;
    IF coalesce(length(app_password), 0) < 24 THEN
        RAISE EXCEPTION 'RAG_APP_PASSWORD must be at least 24 characters';
    END IF;
END
$$;

-- 角色只创建一次；密码在每次 bootstrap 时更新，支持密钥轮换。
SELECT 'CREATE ROLE rag_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'rag_migrator') \gexec

SELECT 'CREATE ROLE rag_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'rag_app') \gexec

SELECT format(
    'ALTER ROLE rag_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS PASSWORD %L',
    :'migrator_validated') \gexec
SELECT format(
    'ALTER ROLE rag_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS PASSWORD %L',
    :'app_validated') \gexec

-- 扩展创建需要超级用户；迁移角色只负责 DDL，不应被提升为超级用户。
-- 缺少某个扩展时保留 V1/V88 的既有安全降级路径。
DO $$
BEGIN
    BEGIN
        CREATE EXTENSION IF NOT EXISTS vector;
    EXCEPTION WHEN OTHERS THEN
        RAISE NOTICE 'vector extension unavailable: %', SQLERRM;
    END;
    BEGIN
        CREATE EXTENSION IF NOT EXISTS pg_trgm;
    EXCEPTION WHEN OTHERS THEN
        RAISE NOTICE 'pg_trgm extension unavailable: %', SQLERRM;
    END;
    BEGIN
        CREATE EXTENSION IF NOT EXISTS pg_jieba;
    EXCEPTION WHEN OTHERS THEN
        RAISE NOTICE 'pg_jieba extension unavailable: %', SQLERRM;
    END;
    BEGIN
        CREATE EXTENSION IF NOT EXISTS btree_gin;
    EXCEPTION WHEN OTHERS THEN
        RAISE NOTICE 'btree_gin extension unavailable: %', SQLERRM;
    END;
END
$$;

GRANT USAGE, CREATE ON SCHEMA public TO rag_migrator;
GRANT USAGE ON SCHEMA public TO rag_app;

DO $$
BEGIN
    EXECUTE format(
        'GRANT CONNECT ON DATABASE %I TO rag_migrator, rag_app',
        current_database());
END
$$;

-- 先给已有对象授权，覆盖初始化脚本在迁移之后重跑的场景。
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO rag_app;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO rag_app;

-- Flyway 的 schema history 归迁移角色所有；应用只需读取版本状态，不应能改迁移账本。
ALTER TABLE IF EXISTS public.flyway_schema_history OWNER TO rag_migrator;
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.tables
               WHERE table_schema = 'public'
                 AND table_name = 'flyway_schema_history') THEN
        EXECUTE 'GRANT SELECT ON TABLE public.flyway_schema_history TO rag_app';
    END IF;
END
$$;

-- 迁移角色以后创建的对象自动授权给应用角色。
ALTER DEFAULT PRIVILEGES FOR ROLE rag_migrator IN SCHEMA public
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO rag_app;
ALTER DEFAULT PRIVILEGES FOR ROLE rag_migrator IN SCHEMA public
    GRANT USAGE, SELECT ON SEQUENCES TO rag_app;

-- 防止 PUBLIC 角色在 public schema 中创建对象；rag_migrator 已显式获得 CREATE。
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
