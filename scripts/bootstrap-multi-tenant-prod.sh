#!/usr/bin/env bash
# 多租户生产编排启动与前置校验。
#
# 用法：
#   scripts/bootstrap-multi-tenant-prod.sh --check   # 只校验 compose 展开
#   scripts/bootstrap-multi-tenant-prod.sh           # 启动并等待健康检查
#
# 默认读取 docker/.env.multi-tenant（本地、已 gitignore），也可通过
# MULTI_TENANT_ENV_FILE 指定；所有密码/root key 只从环境或该文件读取。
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

if [[ "$(id -u)" != "0" && -r /etc/passwd ]] \
    && ! awk -F: '$3 >= 1000 && $3 < 65534 { found=1 } END { exit found ? 0 : 1 }' /etc/passwd; then
  if ! docker info --format '{{.SecurityOptions}}' 2>/dev/null | grep -q 'rootless'; then
    export RAG_MIGRATOR_PASSWORD="${RAG_MIGRATOR_PASSWORD:-$(openssl rand -hex 24)}"
    export RAG_APP_PASSWORD="${RAG_APP_PASSWORD:-$(openssl rand -hex 24)}"
    echo "WARN: no UID>=1000 account exists in the RAG container; generated ephemeral DB role passwords." >&2
  fi
fi

required=(
  POSTGRES_PASSWORD
  RAG_MIGRATOR_PASSWORD
  RAG_APP_PASSWORD
  RAG_ROOT_API_KEY
)
for name in "${required[@]}"; do
  if [[ -z "${!name:-}" ]]; then
    echo "ERROR: $name is required (set it in the environment or $ENV_FILE)" >&2
    exit 2
  fi
done

if (( ${#RAG_MIGRATOR_PASSWORD} < 24 || ${#RAG_APP_PASSWORD} < 24 )); then
  echo "ERROR: RAG_MIGRATOR_PASSWORD and RAG_APP_PASSWORD must each be at least 24 characters" >&2
  exit 2
fi
if (( ${#RAG_ROOT_API_KEY} < 32 )) || ! [[ "$RAG_ROOT_API_KEY" =~ ^[[:print:]]+$ ]]; then
  echo "ERROR: RAG_ROOT_API_KEY must be at least 32 printable ASCII characters" >&2
  exit 2
fi

docker compose -f "$COMPOSE_FILE" config --quiet
if [[ "${1:-}" == "--check" ]]; then
  echo "multi-tenant compose config: PASS"
  exit 0
fi

echo "waiting for PostgreSQL..."
# 让 postgres 与一次性 migrate 同时参与 compose 图；migrate 以独立 rag_migrator 身份
# 执行 Flyway，随后才启动应用与运营控制台。
docker compose -f "$COMPOSE_FILE" up -d postgres
ready=false
for _ in $(seq 1 60); do
  if docker compose -f "$COMPOSE_FILE" exec -T postgres \
      pg_isready -U "${POSTGRES_USER:-postgres}" -d "${POSTGRES_DB:-spring_ai_rag}" \
      >/dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 1
done
if [[ "$ready" != true ]]; then
  echo "ERROR: PostgreSQL did not become ready within 60 seconds" >&2
  docker compose -f "$COMPOSE_FILE" logs --tail=100 postgres >&2 || true
  exit 1
fi

# 初始化脚本可安全重跑；确保已有卷上的角色密码也与当前受控 Secret 对齐。
docker compose -f "$COMPOSE_FILE" exec -T postgres \
  psql -v ON_ERROR_STOP=1 -U "${POSTGRES_USER:-postgres}" -d "${POSTGRES_DB:-spring_ai_rag}" \
  -f /docker-entrypoint-initdb.d/10-multi-tenant-roles.sql >/dev/null

# 初始化 SQL 可重跑；在已有数据卷上也会把角色密码对齐到当前受控 Secret。
docker compose -f "$COMPOSE_FILE" run --rm migrate
"$ROOT_DIR/scripts/prepare-multi-tenant-embedding-index.sh"
docker compose -f "$COMPOSE_FILE" up -d --build rag-service operator-console

echo "waiting for RAG service..."
ready=false
for _ in $(seq 1 90); do
  if docker compose -f "$COMPOSE_FILE" exec -T rag-service \
      wget -q -O - http://127.0.0.1:8081/actuator/health >/dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 1
done
if [[ "$ready" != true ]]; then
  echo "ERROR: RAG service did not become healthy within 90 seconds" >&2
  docker compose -f "$COMPOSE_FILE" logs --tail=120 rag-service >&2 || true
  exit 1
fi

echo "multi-tenant stack: UP"
echo "RAG API: http://127.0.0.1:${MULTI_TENANT_APP_PORT:-18081}"
echo "operator console: http://127.0.0.1:${OPERATOR_CONSOLE_PORT:-5174}"
