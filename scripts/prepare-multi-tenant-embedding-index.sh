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

sql="$(cat <<SQL
BEGIN;
INSERT INTO rag_embedding_profiles
    (profile_key, provider, model_name, model_revision, dimensions,
     distance_metric, normalization, enabled)
VALUES
    ('${PROFILE_KEY}', '${PROVIDER}', '${MODEL}', '${REVISION}', ${DIMENSIONS},
     '${METRIC}', '${NORMALIZATION}', TRUE)
ON CONFLICT (profile_key) DO UPDATE SET enabled = TRUE;
COMMIT;
SELECT format(
    'CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_rag_emb_p_%s_%s_hnsw '
    'ON rag_embeddings USING hnsw (embedding_%s vector_cosine_ops) '
    'WITH (m=''16'', ef_construction=''64'') '
    'WHERE embedding_profile_id = %s AND embedding_%s IS NOT NULL',
    id, dimensions, dimensions, id, dimensions)
FROM rag_embedding_profiles
WHERE profile_key = '${PROFILE_KEY}'
\gexec
SQL
)"

docker compose -f "$COMPOSE_FILE" exec -T postgres \
  psql -v ON_ERROR_STOP=1 -U rag_migrator -d "${POSTGRES_DB:-spring_ai_rag}" \
  -c "$sql" >/dev/null

echo "embedding profile index prepared: $PROFILE_KEY"
