-- V89: 宿主层标准 OIDC 1.0 SSO 的本地身份绑定、Web 会话与 Logout jti 防重放。
--
-- 三张表均为 PLATFORM_GLOBAL：身份绑定与会话发生在租户解析之前，
-- 与凭据表一样不启用 RLS；应用通过 (issuer, subject) / session_id_hash /
-- (issuer, jti) 精确查找，禁止按请求头自称的身份查询。
-- 本迁移使用幂等建表语句，关闭 rag.sso.oidc.enabled 时三表空置。

CREATE TABLE IF NOT EXISTS rag_oidc_identity_bindings (
    id              BIGSERIAL    PRIMARY KEY,
    issuer          VARCHAR(512) NOT NULL,
    subject         VARCHAR(256) NOT NULL,
    tenant_id       VARCHAR(64)  NOT NULL,
    role            VARCHAR(64)  NOT NULL DEFAULT 'READ',
    acl_groups_json JSONB,
    status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE'
                    CHECK (status IN ('ACTIVE', 'DISABLED')),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_rag_oidc_identity_binding UNIQUE (issuer, subject, tenant_id)
);

CREATE INDEX IF NOT EXISTS idx_rag_oidc_binding_issuer_subject
    ON rag_oidc_identity_bindings (issuer, subject)
    WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS rag_sso_web_sessions (
    session_id_hash     VARCHAR(128) PRIMARY KEY,
    issuer              VARCHAR(512) NOT NULL,
    subject             VARCHAR(256) NOT NULL,
    idp_sid             VARCHAR(256),
    tenant_id           VARCHAR(64)  NOT NULL,
    role                VARCHAR(64)  NOT NULL,
    acl_groups_json     JSONB,
    csrf_token_hash     VARCHAR(128) NOT NULL,
    expires_at          TIMESTAMPTZ  NOT NULL,
    absolute_expires_at TIMESTAMPTZ  NOT NULL,
    revoked_at          TIMESTAMPTZ,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_rag_sso_session_window CHECK (absolute_expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS idx_rag_sso_session_issuer_sid
    ON rag_sso_web_sessions (issuer, idp_sid)
    WHERE revoked_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_rag_sso_session_issuer_subject
    ON rag_sso_web_sessions (issuer, subject)
    WHERE revoked_at IS NULL;

CREATE TABLE IF NOT EXISTS rag_oidc_logout_jti (
    issuer     VARCHAR(512) NOT NULL,
    jti        VARCHAR(256) NOT NULL,
    expires_at TIMESTAMPTZ  NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (issuer, jti)
);

CREATE INDEX IF NOT EXISTS idx_rag_oidc_logout_jti_expires_at
    ON rag_oidc_logout_jti (expires_at);
