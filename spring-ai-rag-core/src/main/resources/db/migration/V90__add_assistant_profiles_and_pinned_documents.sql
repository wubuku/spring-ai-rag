-- Digital Twin Phase 1 (WP1): Assistant Profiles & Pinned Context Documents
-- Additive-only TENANT_PRIVATE tables with ENABLE + FORCE RLS and terminal assertions.

CREATE TABLE IF NOT EXISTS rag_assistant_profiles (
    id                       BIGSERIAL    PRIMARY KEY,
    tenant_id                VARCHAR(64)  NOT NULL DEFAULT 'default',
    profile_key              VARCHAR(128) NOT NULL,
    display_name             VARCHAR(255) NOT NULL,
    description              TEXT,
    system_prompt            TEXT         NOT NULL,
    default_collection_keys  JSONB        NOT NULL DEFAULT '[]'::jsonb,
    default_chat_mode        VARCHAR(32)  NOT NULL DEFAULT 'KNOWLEDGE'
        CHECK (default_chat_mode IN ('KNOWLEDGE', 'AGENT', 'PLAIN')),
    upstream_model_alias     VARCHAR(128),
    retrieval_overrides_json JSONB        NOT NULL DEFAULT '{}'::jsonb,
    context_budget_json      JSONB        NOT NULL DEFAULT '{}'::jsonb,
    attribution_guard_enabled BOOLEAN     NOT NULL DEFAULT FALSE,
    expose_as_openai_model   BOOLEAN      NOT NULL DEFAULT FALSE,
    enabled                  BOOLEAN      NOT NULL DEFAULT TRUE,
    version                  BIGINT       NOT NULL DEFAULT 0,
    created_at               TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at               TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_rag_assistant_profiles_tenant_key
        UNIQUE (tenant_id, profile_key),
    CONSTRAINT ck_rag_assistant_profiles_tenant
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    CONSTRAINT ck_rag_assistant_profiles_key
        CHECK (profile_key ~ '^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$')
);

CREATE INDEX IF NOT EXISTS idx_rag_assistant_profiles_tenant_enabled
    ON rag_assistant_profiles (tenant_id, enabled, expose_as_openai_model);

CREATE TABLE IF NOT EXISTS rag_profile_pinned_documents (
    id                  BIGSERIAL   PRIMARY KEY,
    tenant_id           VARCHAR(64) NOT NULL DEFAULT 'default',
    profile_id          BIGINT      NOT NULL,
    document_id         BIGINT      NOT NULL,
    pin_role            VARCHAR(32) NOT NULL
        CHECK (pin_role IN ('GUARDRAIL', 'PERSONA', 'STATE', 'EXAMPLE', 'CUSTOM')),
    sort_order          INT         NOT NULL DEFAULT 0,
    max_tokens_override INT
        CHECK (max_tokens_override IS NULL OR max_tokens_override > 0),
    enabled             BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_rag_profile_pinned_documents_tenant_prof_doc
        UNIQUE (tenant_id, profile_id, document_id),
    CONSTRAINT ck_rag_profile_pinned_documents_tenant
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$')
);

CREATE INDEX IF NOT EXISTS idx_rag_profile_pinned_documents_lookup
    ON rag_profile_pinned_documents (tenant_id, profile_id, enabled, sort_order);

DO $$
DECLARE
    tbl TEXT;
    tables TEXT[] := ARRAY[
        'rag_assistant_profiles',
        'rag_profile_pinned_documents'
    ];
BEGIN
    FOREACH tbl IN ARRAY tables
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', tbl);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', tbl);
        EXECUTE format('DROP POLICY IF EXISTS tenant_isolation ON %I', tbl);
        EXECUTE format($f$
            CREATE POLICY tenant_isolation ON %I
                USING      (tenant_id = current_setting('app.current_tenant_id', true))
                WITH CHECK (tenant_id = current_setting('app.current_tenant_id', true))
        $f$, tbl);
    END LOOP;
END
$$;

DO $$
DECLARE
    tbl TEXT;
    ok BOOLEAN;
    n INTEGER;
    tables TEXT[] := ARRAY[
        'rag_assistant_profiles',
        'rag_profile_pinned_documents'
    ];
BEGIN
    FOREACH tbl IN ARRAY tables
    LOOP
        SELECT c.relrowsecurity AND c.relforcerowsecurity INTO ok
        FROM pg_class c JOIN pg_namespace ns ON ns.oid = c.relnamespace
        WHERE ns.nspname = 'public' AND c.relname = tbl;
        IF ok IS DISTINCT FROM TRUE THEN
            RAISE EXCEPTION 'V90 终态断言失败：% 未 ENABLE+FORCE RLS', tbl;
        END IF;
        SELECT count(*) INTO n FROM pg_policies
         WHERE schemaname = 'public' AND tablename = tbl AND policyname = 'tenant_isolation'
           AND qual IS DISTINCT FROM 'true';
        IF n <> 1 THEN
            RAISE EXCEPTION 'V90 终态断言失败：% 缺规范 tenant_isolation policy', tbl;
        END IF;
    END LOOP;
END
$$;
