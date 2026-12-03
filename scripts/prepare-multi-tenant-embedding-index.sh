#!/usr/bin/env bash
# 以受控 DDL 角色预建活动 Embedding Profile 的 HNSW 索引。
#
# 多租户生产编排中的应用角色 rag_app 无 CREATE 权限；该步骤必须在应用启动前
# 由 rag_migrator 执行。脚本只接受已注册 profile，不读取文档/分块正文。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMPOSE_FILE="${MULTI_TENANT_COMPOSE_FILE:-$ROOT_DIR/docker/docker-compose.multi-tenant.yml}"
ENV_FILE="${MULTI_TENANT_ENV_FILE:-$ROOT_DIR/docker/.env.multi-tenant}"

if [[ -f "$ENV_FILE" ]]; then
  set -a
  # shellcheck disable=SC1090
  source "$ENV_FILE"
  set +a
fi

PROFILE_KEY="${RAG_EMBEDDING_PROFILE_KEY:-siliconflow-bge-m3-1024-v1}"
DIMENSIONS="${RAG_EMBEDDING_DIMENSIONS:-1024}"
PROVIDER="${RAG_EMBEDDING_PROVIDER:-siliconflow}"
MODEL="${RAG_EMBEDDING_MODEL:-BAAI/bge-m3}"
REVISION="${RAG_EMBEDDING_MODEL_REVISION:-unspecified}"
METRIC="${RAG_EMBEDDING_DISTANCE_METRIC:-COSINE}"
NORMALIZATION="${RAG_EMBEDDING_NORMALIZATION:-PROVIDER_DEFAULT}"

if [[ ! "$PROFILE_KEY" =~ ^[A-Za-z0-9._-]{1,128}$ ]]; then
  echo "ERROR: invalid RAG_EMBEDDING_PROFILE_KEY" >&2
  exit 2
fi
if [[ ! "$DIMENSIONS" =~ ^(512|768|1024|1536|2048|3072|4096)$ ]]; then
  echo "ERROR: unsupported RAG_EMBEDDING_DIMENSIONS=$DIMENSIONS" >&2
  exit 2
fi

sql="$(cat <<'SQL'
INSERT INTO rag_embedding_profiles
    (profile_key, provider, model_name, model_revision, dimensions,
     distance_metric, normalization, enabled)
VALUES
    (:'profile_key', :'provider', :'model', :'revision', :dimensions,
     :'metric', :'normalization', TRUE)
ON CONFLICT (profile_key) DO UPDATE SET enabled = TRUE;

SELECT id AS profile_id
FROM rag_embedding_profiles
WHERE profile_key = :'profile_key'
\gset

SELECT format(
    'CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_rag_emb_p_%s_%s_hnsw '
    'ON rag_embeddings USING hnsw (embedding_%s vector_cosine_ops) '
    'WITH (m=''16'', ef_construction=''64'') '
    'WHERE embedding_profile_id = %s AND embedding_%s IS NOT NULL',
    :profile_id, :dimensions, :dimensions, :profile_id, :dimensions)
\gexec

-- psql 的 \\quit 不保证非零退出；索引有效性必须在 SQL 层 fail-closed。
SELECT format(
    $verify_template$
    DO $verify_block$
    DECLARE
        profile_id bigint := %s;
        dimensions int := %s;
    BEGIN
        IF NOT EXISTS (
            SELECT 1
            FROM pg_index i
            JOIN pg_class idx ON idx.oid = i.indexrelid
            JOIN pg_namespace n ON n.oid = idx.relnamespace
            WHERE n.nspname = 'public'
              AND idx.relname = 'idx_rag_emb_p_' || profile_id::text
                  || '_' || dimensions::text || '_hnsw'
              AND i.indisvalid
              AND i.indpred IS NOT NULL
              AND regexp_replace(
                      pg_get_expr(i.indpred, i.indrelid), '[()\s]', '', 'g'
                  ) = 'embedding_profile_id=' || profile_id::text
                      || 'ANDembedding_' || dimensions::text || 'ISNOTNULL'
        ) THEN
            RAISE EXCEPTION 'active embedding profile HNSW is missing or invalid: %%',
                (
                    SELECT coalesce(string_agg(pg_get_expr(i.indpred, i.indrelid), ' | '), '<null>')
                    FROM pg_index i
                    JOIN pg_class idx ON idx.oid = i.indexrelid
                    JOIN pg_namespace n ON n.oid = idx.relnamespace
                    WHERE n.nspname = 'public'
                      AND idx.relname = 'idx_rag_emb_p_' || profile_id::text
                          || '_' || dimensions::text || '_hnsw'
                );
        END IF;
    END
    $verify_block$;
    $verify_template$,
    :profile_id,
    :dimensions
) AS verify_command
\gexec
SQL
)"

if [[ -n "${MULTI_TENANT_PREPARE_POSTGRES_CONTAINER:-}" ]]; then
  docker exec -i \
    -e PGPASSWORD="${RAG_MIGRATOR_PASSWORD:-}" \
    "$MULTI_TENANT_PREPARE_POSTGRES_CONTAINER" \
    psql -v ON_ERROR_STOP=1 -U rag_migrator -d "${POSTGRES_DB:-spring_ai_rag}" \
    -v profile_key="$PROFILE_KEY" \
    -v provider="$PROVIDER" \
    -v model="$MODEL" \
    -v revision="$REVISION" \
    -v dimensions="$DIMENSIONS" \
    -v metric="$METRIC" \
    -v normalization="$NORMALIZATION" <<<"$sql"
else
  docker compose -f "$COMPOSE_FILE" exec -T postgres \
    psql -v ON_ERROR_STOP=1 -U rag_migrator -d "${POSTGRES_DB:-spring_ai_rag}" \
    -v profile_key="$PROFILE_KEY" \
    -v provider="$PROVIDER" \
    -v model="$MODEL" \
    -v revision="$REVISION" \
    -v dimensions="$DIMENSIONS" \
    -v metric="$METRIC" \
    -v normalization="$NORMALIZATION" <<<"$sql"
fi

echo "embedding profile index prepared: $PROFILE_KEY"
