-- Digital Twin Phase 2 (WP6): Durable Asynchronous Document Import Jobs
-- Additive-only TENANT_PRIVATE table with CAS lease columns, ENABLE + FORCE RLS and terminal assertions.

CREATE TABLE IF NOT EXISTS rag_document_import_jobs (
    id                 BIGSERIAL    PRIMARY KEY,
    tenant_id          VARCHAR(64)  NOT NULL DEFAULT 'default',
    job_uuid           VARCHAR(64)  NOT NULL,
    collection_key     VARCHAR(128) NOT NULL,
    source_namespace   VARCHAR(128),
    external_id        VARCHAR(255),
    filename           VARCHAR(512) NOT NULL,
    content_sha256     VARCHAR(64)  NOT NULL,
    file_size_bytes    BIGINT       NOT NULL CHECK (file_size_bytes > 0),
    storage_path       TEXT         NOT NULL,
    converter_strategy VARCHAR(64)  NOT NULL DEFAULT 'AUTO',
    status             VARCHAR(32)  NOT NULL DEFAULT 'QUEUED'
        CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    progress_pages     INT          NOT NULL DEFAULT 0,
    total_pages        INT,
    document_id        BIGINT,
    error_code         VARCHAR(64),
    error_message      TEXT,
    lease_owner        VARCHAR(128),
    lease_expires_at   TIMESTAMPTZ,
    attempt_count      INT          NOT NULL DEFAULT 0,
    metadata_json      JSONB        NOT NULL DEFAULT '{}'::jsonb,
    version            BIGINT       NOT NULL DEFAULT 0,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_rag_document_import_jobs_tenant_uuid
        UNIQUE (tenant_id, job_uuid),
    CONSTRAINT ck_rag_document_import_jobs_tenant
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$')
);

CREATE INDEX IF NOT EXISTS idx_rag_document_import_jobs_schedule
    ON rag_document_import_jobs (tenant_id, status, lease_expires_at, created_at);

CREATE INDEX IF NOT EXISTS idx_rag_document_import_jobs_dedup
    ON rag_document_import_jobs (tenant_id, collection_key, content_sha256, status);

ALTER TABLE rag_document_import_jobs ENABLE ROW LEVEL SECURITY;
ALTER TABLE rag_document_import_jobs FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_isolation ON rag_document_import_jobs;
CREATE POLICY tenant_isolation ON rag_document_import_jobs
    USING      (tenant_id = current_setting('app.current_tenant_id', true))
    WITH CHECK (tenant_id = current_setting('app.current_tenant_id', true));

DO $$
DECLARE
    ok BOOLEAN;
    n INTEGER;
BEGIN
    SELECT c.relrowsecurity AND c.relforcerowsecurity INTO ok
    FROM pg_class c JOIN pg_namespace ns ON ns.oid = c.relnamespace
    WHERE ns.nspname = 'public' AND c.relname = 'rag_document_import_jobs';
    IF ok IS DISTINCT FROM TRUE THEN
        RAISE EXCEPTION 'V91 终态断言失败：rag_document_import_jobs 未 ENABLE+FORCE RLS';
    END IF;
    SELECT count(*) INTO n FROM pg_policies
     WHERE schemaname = 'public' AND tablename = 'rag_document_import_jobs'
       AND policyname = 'tenant_isolation' AND qual IS DISTINCT FROM 'true';
    IF n <> 1 THEN
        RAISE EXCEPTION 'V91 终态断言失败：rag_document_import_jobs 缺规范 tenant_isolation policy';
    END IF;
END
$$;
