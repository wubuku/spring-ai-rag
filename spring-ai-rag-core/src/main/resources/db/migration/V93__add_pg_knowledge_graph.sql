-- =============================================================================
-- V93: PostgreSQL-Native Knowledge Graph (PG-KG) Tables (8 TENANT_PRIVATE tables)
-- =============================================================================
-- All 8 tables are TENANT_PRIVATE with:
--   - tenant_id VARCHAR(64) NOT NULL DEFAULT 'default' + regex CHECK
--   - tenant-leading composite indexes & composite FKs
--   - ENABLE + FORCE ROW LEVEL SECURITY + tenant_isolation policy
--   - Zero pessimistic locks / advisory locks (CAS + lease job queue)
-- =============================================================================

-- 1. Controlled predicate vocabulary (tenant-scoped, seeded per-tenant on demand)
CREATE TABLE rag_kg_predicate (
    id BIGSERIAL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    code VARCHAR(64) NOT NULL,
    display_name VARCHAR(128) NOT NULL,
    inverse_code VARCHAR(64),
    is_symmetric BOOLEAN NOT NULL DEFAULT FALSE,
    description TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_rag_kg_predicate_tenant_id
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    CONSTRAINT uq_rag_kg_predicate_code UNIQUE (tenant_id, code)
);

-- 2. Collection-isolated KG entities
CREATE TABLE rag_kg_entity (
    id BIGSERIAL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    collection_id BIGINT NOT NULL REFERENCES rag_collection(id) ON DELETE CASCADE,
    entity_type VARCHAR(64) NOT NULL,
    canonical_key VARCHAR(255) NOT NULL,
    canonical_name VARCHAR(255) NOT NULL,
    summary TEXT,
    attributes JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_rag_kg_entity_tenant_id
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    CONSTRAINT uq_rag_kg_entity_key UNIQUE (tenant_id, collection_id, entity_type, canonical_key),
    CONSTRAINT uq_rag_kg_entity_tenant_id UNIQUE (tenant_id, id)
);

CREATE INDEX idx_rag_kg_entity_collection
    ON rag_kg_entity (tenant_id, collection_id, entity_type);

-- 3. Entity aliases for fast seed lookup
CREATE TABLE rag_kg_entity_alias (
    id BIGSERIAL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    collection_id BIGINT NOT NULL,
    entity_id BIGINT NOT NULL,
    alias_text VARCHAR(255) NOT NULL,
    alias_norm VARCHAR(255) NOT NULL,
    alias_kind VARCHAR(32) NOT NULL DEFAULT 'CANONICAL',
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_rag_kg_entity_alias_tenant_id
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    CONSTRAINT fk_rag_kg_entity_alias_entity
        FOREIGN KEY (tenant_id, entity_id)
        REFERENCES rag_kg_entity (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_rag_kg_entity_alias UNIQUE (tenant_id, entity_id, alias_norm)
);

CREATE INDEX idx_rag_kg_entity_alias_norm
    ON rag_kg_entity_alias (tenant_id, collection_id, alias_norm);

-- 4. Directed typed facts (edges) within a Collection
CREATE TABLE rag_kg_fact (
    id BIGSERIAL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    collection_id BIGINT NOT NULL,
    subject_entity_id BIGINT NOT NULL,
    predicate_code VARCHAR(64) NOT NULL,
    object_entity_id BIGINT NOT NULL,
    confidence DOUBLE PRECISION NOT NULL DEFAULT 1.0,
    valid_from TIMESTAMP,
    valid_to TIMESTAMP,
    attributes JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_rag_kg_fact_tenant_id
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    CONSTRAINT chk_rag_kg_fact_confidence
        CHECK (confidence >= 0.0 AND confidence <= 1.0),
    CONSTRAINT fk_rag_kg_fact_subject
        FOREIGN KEY (tenant_id, subject_entity_id)
        REFERENCES rag_kg_entity (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_rag_kg_fact_object
        FOREIGN KEY (tenant_id, object_entity_id)
        REFERENCES rag_kg_entity (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_rag_kg_fact_triple
        UNIQUE (tenant_id, collection_id, subject_entity_id, predicate_code, object_entity_id),
    CONSTRAINT uq_rag_kg_fact_tenant_id UNIQUE (tenant_id, id)
);

CREATE INDEX idx_rag_kg_fact_out
    ON rag_kg_fact (tenant_id, collection_id, subject_entity_id, predicate_code, object_entity_id);
CREATE INDEX idx_rag_kg_fact_in
    ON rag_kg_fact (tenant_id, collection_id, object_entity_id, predicate_code, subject_entity_id);

-- 5. Document-anchored evidence for facts (ACL + freshness anchor)
CREATE TABLE rag_kg_fact_evidence (
    id BIGSERIAL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    collection_id BIGINT NOT NULL,
    fact_id BIGINT NOT NULL,
    document_id BIGINT NOT NULL REFERENCES rag_documents(id) ON DELETE CASCADE,
    chunk_index INTEGER NOT NULL DEFAULT 0,
    document_revision BIGINT NOT NULL DEFAULT 1,
    content_hash VARCHAR(128) NOT NULL,
    extractor_version VARCHAR(64) NOT NULL DEFAULT 'dddml-deterministic-v1',
    snippet TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_rag_kg_fact_evidence_tenant_id
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    CONSTRAINT fk_rag_kg_fact_evidence_fact
        FOREIGN KEY (tenant_id, fact_id)
        REFERENCES rag_kg_fact (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_rag_kg_fact_evidence
        UNIQUE (tenant_id, fact_id, document_id, chunk_index)
);

CREATE INDEX idx_rag_kg_fact_evidence_fact
    ON rag_kg_fact_evidence (tenant_id, fact_id, document_id);
CREATE INDEX idx_rag_kg_fact_evidence_doc
    ON rag_kg_fact_evidence (tenant_id, document_id);

-- 6. Document-anchored entity mentions
CREATE TABLE rag_kg_entity_mention (
    id BIGSERIAL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    collection_id BIGINT NOT NULL,
    entity_id BIGINT NOT NULL,
    document_id BIGINT NOT NULL REFERENCES rag_documents(id) ON DELETE CASCADE,
    chunk_index INTEGER NOT NULL DEFAULT 0,
    mention_text VARCHAR(255) NOT NULL,
    document_revision BIGINT NOT NULL DEFAULT 1,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_rag_kg_entity_mention_tenant_id
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    CONSTRAINT fk_rag_kg_entity_mention_entity
        FOREIGN KEY (tenant_id, entity_id)
        REFERENCES rag_kg_entity (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_rag_kg_entity_mention
        UNIQUE (tenant_id, entity_id, document_id, chunk_index)
);

CREATE INDEX idx_rag_kg_entity_mention_entity
    ON rag_kg_entity_mention (tenant_id, entity_id, document_id);
CREATE INDEX idx_rag_kg_entity_mention_doc
    ON rag_kg_entity_mention (tenant_id, document_id);

-- 7. Per-document single-row extraction/projection state (atomic switch)
CREATE TABLE rag_kg_extraction_state (
    id BIGSERIAL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    collection_id BIGINT NOT NULL,
    document_id BIGINT NOT NULL REFERENCES rag_documents(id) ON DELETE CASCADE,
    document_revision BIGINT NOT NULL,
    content_hash VARCHAR(128) NOT NULL,
    extractor_version VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    entity_count INTEGER NOT NULL DEFAULT 0,
    fact_count INTEGER NOT NULL DEFAULT 0,
    last_error TEXT,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_rag_kg_extraction_state_tenant_id
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    CONSTRAINT chk_rag_kg_extraction_state_status
        CHECK (status IN ('PENDING', 'READY', 'FAILED', 'INVALIDATED')),
    CONSTRAINT uq_rag_kg_extraction_state_doc UNIQUE (tenant_id, document_id)
);

CREATE INDEX idx_rag_kg_extraction_state_col
    ON rag_kg_extraction_state (tenant_id, collection_id, status);

-- 8. Asynchronous KG projection job queue (V91-aligned CAS + lease, zero row locks)
CREATE TABLE rag_kg_extraction_job (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    collection_id BIGINT NOT NULL,
    document_id BIGINT NOT NULL REFERENCES rag_documents(id) ON DELETE CASCADE,
    document_revision BIGINT NOT NULL,
    content_hash VARCHAR(128) NOT NULL,
    extractor_version VARCHAR(64) NOT NULL DEFAULT 'dddml-deterministic-v1',
    status VARCHAR(32) NOT NULL DEFAULT 'QUEUED',
    lease_owner VARCHAR(128),
    lease_expires_at TIMESTAMP,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    max_attempts INTEGER NOT NULL DEFAULT 5,
    next_attempt_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error TEXT,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_rag_kg_extraction_job_tenant_id
        CHECK (tenant_id ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
    CONSTRAINT chk_rag_kg_extraction_job_status
        CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED'))
);

CREATE UNIQUE INDEX uq_rag_kg_extraction_job_active
    ON rag_kg_extraction_job (tenant_id, document_id)
    WHERE status IN ('QUEUED', 'RUNNING');
CREATE INDEX idx_rag_kg_extraction_job_claim
    ON rag_kg_extraction_job (tenant_id, status, next_attempt_at);
CREATE INDEX idx_rag_kg_extraction_job_lease
    ON rag_kg_extraction_job (tenant_id, status, lease_expires_at);

-- =============================================================================
-- ENABLE + FORCE ROW LEVEL SECURITY + tenant_isolation policy on all 8 tables
-- =============================================================================
DO $$
DECLARE
    tables TEXT[] := ARRAY[
        'rag_kg_predicate',
        'rag_kg_entity',
        'rag_kg_entity_alias',
        'rag_kg_fact',
        'rag_kg_fact_evidence',
        'rag_kg_entity_mention',
        'rag_kg_extraction_state',
        'rag_kg_extraction_job'
    ];
    t TEXT;
    rls_ok BOOLEAN;
    pol_count INTEGER;
BEGIN
    FOREACH t IN ARRAY tables LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format(
            'CREATE POLICY tenant_isolation ON %I '
            || 'USING (tenant_id = current_setting(''app.current_tenant_id'', true)) '
            || 'WITH CHECK (tenant_id = current_setting(''app.current_tenant_id'', true))',
            t
        );

        SELECT c.relrowsecurity AND c.relforcerowsecurity
          INTO rls_ok
          FROM pg_class c
          JOIN pg_namespace n ON n.oid = c.relnamespace
         WHERE n.nspname = current_schema()
           AND c.relname = t;

        IF NOT COALESCE(rls_ok, FALSE) THEN
            RAISE EXCEPTION 'V93 assertion failed: table % does not have ENABLE+FORCE RLS', t;
        END IF;

        SELECT COUNT(*)
          INTO pol_count
          FROM pg_policies
         WHERE schemaname = current_schema()
           AND tablename = t
           AND policyname = 'tenant_isolation';

        IF pol_count <> 1 THEN
            RAISE EXCEPTION 'V93 assertion failed: table % expected 1 tenant_isolation policy, got %', t, pol_count;
        END IF;
    END LOOP;
END $$;
