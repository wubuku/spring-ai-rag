-- Digital Twin Phase 2 (WP7): Public Embeddable Chat Widgets
-- 1) rag_embed_widgets: TENANT_PRIVATE with ENABLE + FORCE RLS
-- 2) rag_embed_widget_directory: PLATFORM_GLOBAL (exact lookup by widget_key before tenant resolution, matching V89 pattern)
-- 3) rag_embed_widget_quota_window: PLATFORM_GLOBAL (CAS daily token quota ledger, matching V84 rag_tenant_quota_window)

CREATE TABLE IF NOT EXISTS rag_embed_widgets (
    id                    BIGSERIAL    PRIMARY KEY,
    tenant_id             VARCHAR(64)  NOT NULL DEFAULT 'default',
    widget_key            VARCHAR(64)  NOT NULL,
    assistant_profile_id  BIGINT       NOT NULL,
    display_name          VARCHAR(255) NOT NULL,
    allowed_origins       JSONB        NOT NULL DEFAULT '[]'::jsonb,
    welcome_message       TEXT,
    disclaimer_text       TEXT         NOT NULL DEFAULT 'AI 数字分身回复，仅供参考，不代表本人实时意见。',
    show_citations        BOOLEAN      NOT NULL DEFAULT TRUE,
    rate_limit_per_minute INT          NOT NULL DEFAULT 20 CHECK (rate_limit_per_minute > 0),
    daily_token_quota     BIGINT       NOT NULL DEFAULT 100000 CHECK (daily_token_quota >= 0),
    visibility_filter     VARCHAR(32)  NOT NULL DEFAULT 'public',
    theme_json            JSONB        NOT NULL DEFAULT '{}'::jsonb,
    enabled               BOOLEAN      NOT NULL DEFAULT TRUE,
    version               BIGINT       NOT NULL DEFAULT 0,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_rag_embed_widgets_tenant_key
        UNIQUE (tenant_id, widget_key),
    CONSTRAINT ck_rag_embed_widgets_tenant
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    CONSTRAINT ck_rag_embed_widgets_key
        CHECK (widget_key ~ '^[A-Za-z0-9][A-Za-z0-9._-]{3,63}$')
);

CREATE INDEX IF NOT EXISTS idx_rag_embed_widgets_tenant_enabled
    ON rag_embed_widgets (tenant_id, enabled);

CREATE TABLE IF NOT EXISTS rag_embed_widget_directory (
    widget_key VARCHAR(64) PRIMARY KEY,
    tenant_id  VARCHAR(64) NOT NULL,
    enabled    BOOLEAN     NOT NULL DEFAULT TRUE,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_rag_embed_widget_directory_tenant
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$')
);

CREATE INDEX IF NOT EXISTS idx_rag_embed_widget_directory_tenant
    ON rag_embed_widget_directory (tenant_id);

CREATE TABLE IF NOT EXISTS rag_embed_widget_quota_window (
    tenant_id       VARCHAR(64) NOT NULL,
    widget_key      VARCHAR(64) NOT NULL,
    utc_day         DATE        NOT NULL,
    reserved_tokens BIGINT      NOT NULL DEFAULT 0 CHECK (reserved_tokens >= 0),
    settled_tokens  BIGINT      NOT NULL DEFAULT 0 CHECK (settled_tokens >= 0),
    request_count   BIGINT      NOT NULL DEFAULT 0 CHECK (request_count >= 0),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_rag_embed_widget_quota_window
        PRIMARY KEY (tenant_id, widget_key, utc_day),
    CONSTRAINT ck_rag_embed_widget_quota_tenant
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$')
);

ALTER TABLE rag_embed_widgets ENABLE ROW LEVEL SECURITY;
ALTER TABLE rag_embed_widgets FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_isolation ON rag_embed_widgets;
CREATE POLICY tenant_isolation ON rag_embed_widgets
    USING      (tenant_id = current_setting('app.current_tenant_id', true))
    WITH CHECK (tenant_id = current_setting('app.current_tenant_id', true));

DO $$
DECLARE
    ok BOOLEAN;
    n INTEGER;
BEGIN
    SELECT c.relrowsecurity AND c.relforcerowsecurity INTO ok
    FROM pg_class c JOIN pg_namespace ns ON ns.oid = c.relnamespace
    WHERE ns.nspname = 'public' AND c.relname = 'rag_embed_widgets';
    IF ok IS DISTINCT FROM TRUE THEN
        RAISE EXCEPTION 'V92 终态断言失败：rag_embed_widgets 未 ENABLE+FORCE RLS';
    END IF;
    SELECT count(*) INTO n FROM pg_policies
     WHERE schemaname = 'public' AND tablename = 'rag_embed_widgets'
       AND policyname = 'tenant_isolation' AND qual IS DISTINCT FROM 'true';
    IF n <> 1 THEN
        RAISE EXCEPTION 'V92 终态断言失败：rag_embed_widgets 缺规范 tenant_isolation policy';
    END IF;
END
$$;
