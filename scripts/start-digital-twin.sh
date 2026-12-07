#!/usr/bin/env bash
# Single-tenant Digital Twin one-command launcher.
# Usage:
#   LLM_API_KEY=sk-xxx EMBEDDING_API_KEY=sk-yyy ./scripts/start-digital-twin.sh
#   # or with an env file:
#   ./scripts/start-digital-twin.sh --env-file .env.digital-twin
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd -P)"
COMPOSE_FILE="${REPO_ROOT}/docker/docker-compose.digital-twin.yml"
ENV_FILE="${REPO_ROOT}/.env.digital-twin"
ROOT_KEY_FILE="${REPO_ROOT}/.digital-twin.root.key"
APP_PORT="${APP_PORT:-8081}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --env-file)
      ENV_FILE="$2"
      shift 2
      ;;
    --stop)
      docker compose -f "${COMPOSE_FILE}" down
      exit 0
      ;;
    -h|--help)
      echo "Usage: LLM_API_KEY=sk-... EMBEDDING_API_KEY=sk-... $0 [--env-file .env.digital-twin] [--stop]"
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      exit 2
      ;;
  esac
done

if [[ -f "${ENV_FILE}" ]]; then
  set -a
  # shellcheck disable=SC1090
  source "${ENV_FILE}"
  set +a
fi

if [[ -z "${LLM_API_KEY:-}" ]]; then
  echo "ERROR: LLM_API_KEY is required. Pass LLM_API_KEY=sk-... or configure ${ENV_FILE}." >&2
  exit 1
fi

if [[ -z "${EMBEDDING_API_KEY:-}" ]]; then
  export EMBEDDING_API_KEY="${LLM_API_KEY}"
fi

if [[ -z "${RAG_ROOT_API_KEY:-}" ]]; then
  if [[ -s "${ROOT_KEY_FILE}" ]]; then
    RAG_ROOT_API_KEY="$(tr -d '\r\n' <"${ROOT_KEY_FILE}")"
  else
    umask 077
    RAG_ROOT_API_KEY="rag_root_$(openssl rand -hex 20)"
    printf '%s\n' "${RAG_ROOT_API_KEY}" >"${ROOT_KEY_FILE}"
  fi
  export RAG_ROOT_API_KEY
fi

export APP_PORT="${APP_PORT:-8081}"

echo "Starting Spring AI RAG (Single-Tenant Digital Twin preset)..."
docker compose -f "${COMPOSE_FILE}" up -d --build

echo "Waiting for http://127.0.0.1:${APP_PORT}/actuator/health ..."
for _ in $(seq 1 90); do
  if curl -fsS "http://127.0.0.1:${APP_PORT}/actuator/health" >/dev/null 2>&1; then
    echo ""
    echo "============================================================"
    echo "  Spring AI RAG Digital Twin is READY!"
    echo "  Web UI:    http://127.0.0.1:${APP_PORT}/webui/digital-twins"
    echo "  Unlock:    http://127.0.0.1:${APP_PORT}/webui/unlock"
    echo "  Root Key:  saved in ${ROOT_KEY_FILE} (paste in Unlock page)"
    echo "============================================================"
    exit 0
  fi
  sleep 2
done

echo "ERROR: Timed out waiting for Spring AI RAG health check." >&2
docker compose -f "${COMPOSE_FILE}" logs --tail=60 rag-service >&2 || true
exit 1
