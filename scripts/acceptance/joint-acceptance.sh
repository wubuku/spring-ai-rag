#!/usr/bin/env bash
# 用户体验级联合验收环境：Spring AI RAG + UniAuth OIDC SSO。
# 只用隔离端口与独立数据库；绝不 pkill / 不触碰 8081 或任何共享服务。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd -P)"
UNIAUTH_DIR="${UNIAUTH_DIR:-/Users/yangjiefeng/Documents/wubuku/UniAuth}"
STATE_DIR="${ROOT}/.acceptance"
STATE_FILE="${STATE_DIR}/state.env"
UNIAUTH_PID_FILE="${STATE_DIR}/uniauth.pid"
RAG_PID_FILE="${STATE_DIR}/rag.pid"
UNIAUTH_LOG="${STATE_DIR}/uniauth.log"
RAG_LOG="${STATE_DIR}/rag.log"

RAG_DB="${RAG_DB:-spring_ai_rag_ux_accept}"
UNIAUTH_DB="${UNIAUTH_DB:-uniauth_rag_ux_accept}"
CLIENT_ID="${CLIENT_ID:-rag-ux-accept}"
CLIENT_SECRET="${CLIENT_SECRET:-RagUxAccept-ClientSecret-20261206-32bytes}"
SSO_USER="${SSO_USER:-rag-alice}"
SSO_PASSWORD="${SSO_PASSWORD:-UXaccept-Pass123!}"
SSO_EMAIL="${SSO_EMAIL:-rag-alice@ux.accept.local}"
SSO_TENANT="${SSO_TENANT:-default}"

mkdir -p "${STATE_DIR}"

log() { printf '[joint-acceptance] %s\n' "$*"; }
fail() { printf '[joint-acceptance] ERROR: %s\n' "$*" >&2; exit 1; }

require_command() {
  command -v "$1" >/dev/null 2>&1 || fail "缺少命令 $1"
}

load_rag_env() {
  local env_file="${ROOT}/.env"
  [[ -f "${env_file}" ]] || fail "缺少 ${env_file}（PostgreSQL / embedding 配置在此）"
  set +u
  set -a
  # shellcheck disable=SC1090,SC2046
  export $(grep -v '^#' "${env_file}" | grep -v '^$' | xargs) || true
  set +a
  set -u
}

pg_uri() {
  printf 'postgresql://%s:%s@%s:%s/%s' \
    "${POSTGRES_USER}" "${POSTGRES_PASSWORD}" \
    "${POSTGRES_HOST:-localhost}" "${POSTGRES_PORT:-5432}" "$1"
}

psql_admin() {
  PGPASSWORD="${POSTGRES_PASSWORD}" psql \
    -h "${POSTGRES_HOST:-localhost}" -p "${POSTGRES_PORT:-5432}" \
    -U "${POSTGRES_USER}" -d postgres -XqAt "$@"
}

psql_db() {
  local db="$1"; shift
  PGPASSWORD="${POSTGRES_PASSWORD}" psql \
    -h "${POSTGRES_HOST:-localhost}" -p "${POSTGRES_PORT:-5432}" \
    -U "${POSTGRES_USER}" -d "${db}" -XqAt -v ON_ERROR_STOP=1 "$@"
}

ensure_database() {
  local db="$1"
  if [[ "$(psql_admin -c "SELECT 1 FROM pg_database WHERE datname='${db}'" | tr -d '[:space:]')" == "1" ]]; then
    log "数据库已存在：${db}"
    return
  fi
  psql_admin -c "CREATE DATABASE ${db}" >/dev/null
  log "已创建隔离数据库：${db}"
}

discovery_ok() {
  local base="$1"
  curl --noproxy '*' -fsS --max-time 4 "${base}/.well-known/openid-configuration" >/dev/null 2>&1
}

health_ok() {
  local url="$1"
  curl --noproxy '*' -fsS --max-time 4 "${url}" >/dev/null 2>&1
}

choose_port() {
  local start="$1" end="$2" port
  for ((port=start; port<=end; port++)); do
    if ! lsof -nP -iTCP:"${port}" -sTCP:LISTEN >/dev/null 2>&1; then
      printf '%s' "${port}"
      return 0
    fi
  done
  return 1
}

discovery_issuer() {
  local base="$1"
  curl --noproxy '*' -fsS --max-time 5 "${base}/.well-known/openid-configuration" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["issuer"])'
}

bcrypt_hash() {
  python3 -c 'import bcrypt,sys; print(bcrypt.hashpw(sys.argv[1].encode(), bcrypt.gensalt()).decode())' "$1"
}

deterministic_uuid() {
  python3 -c 'import uuid,sys; print(uuid.uuid5(uuid.NAMESPACE_URL, sys.argv[1]))' "$1"
}

wait_for() {
  local label="$1" url="$2" log_file="$3" attempts="$4" i
  for ((i=1; i<=attempts; i++)); do
    if health_ok "${url}"; then
      log "${label} ready (${url})"
      return 0
    fi
    if [[ -n "${log_file}" && -f "${log_file}" ]] && (( i % 10 == 0 )); then
      log "等待 ${label}… 最近日志："
      tail -5 "${log_file}" >&2 || true
    fi
    sleep 2
  done
  fail "${label} 在 ${attempts} 次探测内未就绪；日志：${log_file}"
}

stop_pid() {
  local pid_file="$1" marker="$2" label="$3" pid command_line
  [[ -f "${pid_file}" ]] || return 0
  pid="$(cat "${pid_file}")"
  [[ "${pid}" =~ ^[0-9]+$ ]] || { log "${label} PID 文件无效，忽略"; return 0; }
  command_line="$(ps -p "${pid}" -o command= 2>/dev/null || true)"
  if [[ -z "${command_line}" ]]; then
    log "${label} 进程 ${pid} 已不存在"
  elif [[ "${command_line}" != *"${marker}"* ]]; then
    log "${label} PID ${pid} 不属于本脚本（命令行不匹配），拒绝停止"
    return 0
  else
    log "停止 ${label} PID ${pid}（命令行已核对）"
    kill "${pid}" 2>/dev/null || true
    for _ in 1 2 3 4 5 6 7 8 9 10; do
      kill -0 "${pid}" 2>/dev/null || break
      sleep 1
    done
    if kill -0 "${pid}" 2>/dev/null; then
      log "${label} PID ${pid} 未自行退出，发送 SIGTERM 后不再等待"
    fi
  fi
  rm -f "${pid_file}"
}

write_state() {
  cat > "${STATE_FILE}" <<EOF
UNIAUTH_BASE=${UNIAUTH_BASE}
UNIAUTH_PORT=${UNIAUTH_PORT}
UNIAUTH_OWNED=${UNIAUTH_OWNED}
ISSUER=${ISSUER}
RAG_BASE=${RAG_BASE}
RAG_PORT=${RAG_PORT}
CLIENT_ID=${CLIENT_ID}
CLIENT_SECRET=${CLIENT_SECRET}
SSO_USER=${SSO_USER}
SSO_PASSWORD=${SSO_PASSWORD}
RAG_DB=${RAG_DB}
UNIAUTH_DB=${UNIAUTH_DB}
EOF
}

read_state() {
  [[ -f "${STATE_FILE}" ]] || fail "尚未执行 start，或状态文件不存在：${STATE_FILE}"
  # shellcheck disable=SC1090
  source "${STATE_FILE}"
}

start_uniauth() {
  require_command mvn
  [[ -d "${UNIAUTH_DIR}" ]] || fail "找不到 UniAuth 目录：${UNIAUTH_DIR}"
  local jar="${UNIAUTH_DIR}/target/uni-auth-1.0.0.jar"
  log "构建 UniAuth 可执行 jar（跳过测试）…"
  (cd "${UNIAUTH_DIR}" && mvn -q -DskipTests package) >"${UNIAUTH_LOG}" 2>&1 \
    || fail "UniAuth 构建失败，见 ${UNIAUTH_LOG}"
  [[ -f "${jar}" ]] || fail "UniAuth jar 不存在：${jar}"

  UNIAUTH_OWNED=true
  UNIAUTH_BASE="http://localhost:${UNIAUTH_PORT}"
  ISSUER="${UNIAUTH_BASE}"

  local json
  json="$(python3 - "${CLIENT_ID}" "${CLIENT_SECRET}" "${RAG_BASE}" "${ISSUER}" <<'PY'
import json, sys
client_id, secret, rag_base, issuer = sys.argv[1:5]
config = {
  "uniauth": {
    "oidc": {
      "issuer": issuer,
      "allow-http-in-dev": True,
      "clients": [{
        "client-id": client_id,
        "client-secret": secret,
        "redirect-uris": [rag_base + "/api/auth/sso/callback"],
        "post-logout-redirect-uris": [rag_base + "/webui/"],
        "backchannel-logout-uri": rag_base + "/api/auth/sso/backchannel-logout",
        "scopes": ["openid", "profile", "email"],
        "require-consent": False,
      }],
    }
  }
}
print(json.dumps(config, separators=(",", ":")))
PY
)"

  local jwt_secret key_encryption
  jwt_secret="${JWT_SECRET:-UXacceptLocalJwtSecret-20261206-32bytes-minimum}"
  # 签名私钥以该密钥加密入库；必须跨重启稳定，否则旧行无法解密。
  key_encryption="${UNIAUTH_KEY_ENCRYPTION_KEY:-UXacceptUniAuthKeyEncryptionKey-20261206-32bytes}"

  # 隔离库的旧签名密钥由上一轮随机密钥加密，重启前清空让本轮重新生成。
  psql_db "${UNIAUTH_DB}" <<'SQL' >/dev/null
DO $$
BEGIN
  IF to_regclass('public.oidc_signing_keys') IS NOT NULL THEN
    TRUNCATE TABLE public.oidc_signing_keys;
  END IF;
END
$$;
SQL

  log "启动隔离 UniAuth：${UNIAUTH_BASE}（数据库 ${UNIAUTH_DB}）"
  (
    cd "${UNIAUTH_DIR}"
    exec nohup env \
    "SERVER_PORT=${UNIAUTH_PORT}" \
    "SPRING_PROFILES_ACTIVE=dev" \
    "POSTGRES_HOST=${POSTGRES_HOST:-localhost}" \
    "POSTGRES_PORT=${POSTGRES_PORT:-5432}" \
    "POSTGRES_DATABASE=${UNIAUTH_DB}" \
    "POSTGRES_USER=${POSTGRES_USER}" \
    "POSTGRES_PASSWORD=${POSTGRES_PASSWORD}" \
    "SPRING_DATASOURCE_URL=jdbc:postgresql://${POSTGRES_HOST:-localhost}:${POSTGRES_PORT:-5432}/${UNIAUTH_DB}" \
    "SPRING_DATASOURCE_USERNAME=${POSTGRES_USER}" \
    "SPRING_DATASOURCE_PASSWORD=${POSTGRES_PASSWORD}" \
    "JWT_SECRET=${jwt_secret}" \
    "JWT_ISSUER=${ISSUER}" \
    "UNIAUTH_KEY_ENCRYPTION_KEY=${key_encryption}" \
    "UNIAUTH_OIDC_ALLOW_HTTP_IN_DEV=true" \
    "OAUTH2_CALLBACK_URI=${UNIAUTH_BASE}/oauth2/callback" \
    "APP_FRONTEND_URL=${UNIAUTH_BASE}" \
    "CORS_ALLOWED_ORIGINS=${RAG_BASE}" \
    "GOOGLE_CLIENT_ID=ux-placeholder-google" \
    "GOOGLE_CLIENT_SECRET=ux-placeholder-google-secret" \
    "GITHUB_CLIENT_ID=ux-placeholder-github" \
    "GITHUB_CLIENT_SECRET=ux-placeholder-github-secret" \
    "TWITTER_CLIENT_ID=ux-placeholder-twitter" \
    "TWITTER_CLIENT_SECRET=ux-placeholder-twitter-secret" \
    "SPRING_APPLICATION_JSON=${json}" \
      java -jar "${jar}" --server.port="${UNIAUTH_PORT}"
  ) >"${UNIAUTH_LOG}" 2>&1 &
  echo $! > "${UNIAUTH_PID_FILE}"
  wait_for "UniAuth discovery" "${UNIAUTH_BASE}/.well-known/openid-configuration" \
    "${UNIAUTH_LOG}" 150
}

prepare_uniauth_user() {
  local user_id hash
  user_id="$(deterministic_uuid "${SSO_EMAIL}")"
  hash="$(bcrypt_hash "${SSO_PASSWORD}")"
  psql_db "${UNIAUTH_DB}" <<SQL >/dev/null
INSERT INTO public.users
  (id, username, email, display_name, email_verified, enabled,
   email_identity_type, login_methods_revision, token_security_version)
VALUES
  ('${user_id}', '${SSO_USER}', '${SSO_EMAIL}', '${SSO_USER}', TRUE, TRUE,
   'VERIFIED_CONTACT', 1, 0)
ON CONFLICT (id) DO UPDATE SET
  email_verified = TRUE, enabled = TRUE, display_name = EXCLUDED.display_name;

INSERT INTO public.user_login_methods
  (id, user_id, auth_provider, local_username, local_password_hash,
   is_primary, is_verified)
VALUES
  ('${user_id}', '${user_id}', 'LOCAL', '${SSO_USER}', '${hash}', TRUE, TRUE)
ON CONFLICT (id) DO UPDATE SET local_password_hash = EXCLUDED.local_password_hash;

INSERT INTO public.user_authorities (user_id, authority)
VALUES ('${user_id}', 'ROLE_USER')
ON CONFLICT (user_id, authority) DO NOTHING;
SQL
  log "UniAuth 测试用户已就绪：${SSO_USER} / ${SSO_EMAIL}（sub=${user_id}）"
  SSO_SUB="${user_id}"
}

start_rag() {
  require_command mvn
  require_command java
  log "编译 RAG（含 spring-ai-rag-starter，保证 SSO 自动装配在 classpath 上）…"
  (cd "${ROOT}" && mvn -q -pl spring-ai-rag-starter -am -DskipTests compile) \
    >"${RAG_LOG}" 2>&1 || fail "RAG 编译失败，见 ${RAG_LOG}"
  (cd "${ROOT}" && mvn -q -pl spring-ai-rag-core -am -DskipTests \
      dependency:build-classpath -Dmdep.outputFile="${STATE_DIR}/rag-cp.txt" \
      -DincludeScope=runtime) >>"${RAG_LOG}" 2>&1 \
    || fail "RAG classpath 构建失败，见 ${RAG_LOG}"

  local cp="${ROOT}/spring-ai-rag-core/target/classes:${ROOT}/spring-ai-rag-api/target/classes:${ROOT}/spring-ai-rag-documents/target/classes:${ROOT}/spring-ai-rag-starter/target/classes:$(cat "${STATE_DIR}/rag-cp.txt")"
  local state_secret
  state_secret="$(python3 -c 'import secrets; print(secrets.token_hex(32))')"

  log "启动 RAG 后端：${RAG_BASE}（数据库 ${RAG_DB}）"
  nohup env \
    "SERVER_PORT=${RAG_PORT}" \
    "SPRING_PROFILES_ACTIVE=postgresql" \
    "SPRING_DATASOURCE_URL=jdbc:postgresql://${POSTGRES_HOST:-localhost}:${POSTGRES_PORT:-5432}/${RAG_DB}" \
    "SPRING_DATASOURCE_USERNAME=${POSTGRES_USER}" \
    "SPRING_DATASOURCE_PASSWORD=${POSTGRES_PASSWORD}" \
    "RAG_SECURITY_ENABLED=true" \
    "RAG_ROOT_API_KEY=${RAG_ROOT_API_KEY:-UXacceptLocalOnlyRootKey-20261206}" \
    "RAG_TENANT_MODE=SINGLE" \
    "RAG_SSO_OIDC_ENABLED=true" \
    "RAG_SSO_OIDC_ISSUER_URI=${ISSUER}" \
    "RAG_SSO_OIDC_CLIENT_ID=${CLIENT_ID}" \
    "RAG_SSO_OIDC_CLIENT_SECRET=${CLIENT_SECRET}" \
    "RAG_SSO_OIDC_REDIRECT_URI=${RAG_BASE}/api/auth/sso/callback" \
    "RAG_SSO_OIDC_POST_LOGIN_REDIRECT=/webui/" \
    "RAG_SSO_OIDC_COOKIE_SECURE=false" \
    "RAG_SSO_OIDC_STATE_SIGNING_SECRET=${state_secret}" \
    java -cp "${cp}" com.springairag.core.SpringAiRagApplication \
    >>"${RAG_LOG}" 2>&1 &
  echo $! > "${RAG_PID_FILE}"
  wait_for "RAG health" "${RAG_BASE}/actuator/health" "${RAG_LOG}" 150
  wait_for "RAG SSO probe" "${RAG_BASE}/api/auth/sso/session" "${RAG_LOG}" 60
}

prepare_rag_binding() {
  psql_db "${RAG_DB}" <<SQL >/dev/null
INSERT INTO rag_oidc_identity_bindings
  (issuer, subject, tenant_id, role, acl_groups_json, status)
VALUES
  ('${ISSUER}', '${SSO_SUB}', '${SSO_TENANT}', 'NORMAL', '[]'::jsonb, 'ACTIVE')
ON CONFLICT (issuer, subject, tenant_id) DO UPDATE SET
  status = 'ACTIVE', role = EXCLUDED.role, updated_at = CURRENT_TIMESTAMP;
SQL
  log "RAG 身份绑定已就绪：issuer=${ISSUER} subject=${SSO_SUB} tenant=${SSO_TENANT}"
}

cmd_start() {
  require_command curl
  require_command psql
  require_command python3
  load_rag_env

  local requested_uniauth="${UNIAUTH_URL:-}"
  if [[ -n "${requested_uniauth}" ]] && discovery_ok "${requested_uniauth}"; then
    UNIAUTH_BASE="${requested_uniauth%/}"
    UNIAUTH_PORT="$(python3 -c 'from urllib.parse import urlparse; import sys; print(urlparse(sys.argv[1]).port or "")' "${UNIAUTH_BASE}")"
    UNIAUTH_OWNED=false
    ISSUER="$(discovery_issuer "${UNIAUTH_BASE}")"
    log "复用已健康的 UniAuth：${UNIAUTH_BASE}（issuer=${ISSUER}）"
    log "复用模式要求 oauth2_registered_client 中已注册 ${CLIENT_ID}；否则请用自启模式"
  else
    UNIAUTH_OWNED=true
    UNIAUTH_PORT="${UNIAUTH_PORT:-19001}"
    if lsof -nP -iTCP:"${UNIAUTH_PORT}" -sTCP:LISTEN >/dev/null 2>&1; then
      local alt
      alt="$(choose_port $((UNIAUTH_PORT+1)) $((UNIAUTH_PORT+10)))" \
        || fail "UniAuth 端口 ${UNIAUTH_PORT} 段均被占用，绝不停止共享进程"
      log "UniAuth 端口 ${UNIAUTH_PORT} 被占用，自动改用 ${alt}（不触碰原进程）"
      UNIAUTH_PORT="${alt}"
    fi
  fi

  RAG_PORT="${RAG_PORT:-18181}"
  if lsof -nP -iTCP:"${RAG_PORT}" -sTCP:LISTEN >/dev/null 2>&1; then
    local alt_rag
    alt_rag="$(choose_port $((RAG_PORT+1)) $((RAG_PORT+20)))" \
      || fail "RAG 端口 ${RAG_PORT} 段均被占用，绝不停止共享进程"
    log "RAG 端口 ${RAG_PORT} 被占用，自动改用 ${alt_rag}（不触碰原进程）"
    RAG_PORT="${alt_rag}"
  fi
  RAG_BASE="http://localhost:${RAG_PORT}"

  ensure_database "${RAG_DB}"
  if [[ "${UNIAUTH_OWNED:-false}" == "true" ]]; then
    ensure_database "${UNIAUTH_DB}"
    start_uniauth
    prepare_uniauth_user
  else
    if [[ -z "${UNIAUTH_DB:-}" ]]; then
      UNIAUTH_DB="${UNIAUTH_DB:-}"
    fi
  fi

  start_rag
  if [[ "${UNIAUTH_OWNED:-false}" == "true" ]]; then
    prepare_rag_binding
  else
    log "复用模式：请在 UniAuth 数据库预先准备用户与 RAG 绑定（见用户指南）"
  fi
  write_state

  echo
  echo "=== 联合验收环境就绪 ==="
  echo "RAG WebUI : ${RAG_BASE}/webui/unlock"
  echo "RAG 探测  : ${RAG_BASE}/api/auth/sso/session"
  echo "UniAuth   : ${UNIAUTH_BASE} (issuer=${ISSUER})"
  echo "登录账号  : ${SSO_USER} / ${SSO_PASSWORD}"
  echo "状态文件  : ${STATE_FILE}"
}

cmd_stop() {
  stop_pid "${UNIAUTH_PID_FILE}" 'uni-auth-1.0.0.jar' "UniAuth"
  stop_pid "${RAG_PID_FILE}" 'com.springairag.core.SpringAiRagApplication' "RAG"
  rm -f "${STATE_FILE}"
  log "已停止本脚本启动的进程；共享服务与 8081 从未被触碰"
}

cmd_url() {
  read_state
  echo "RAG_BASE=${RAG_BASE}"
  echo "WEBUI_URL=${RAG_BASE}/webui/unlock"
  echo "PROBE_URL=${RAG_BASE}/api/auth/sso/session"
  echo "UNIAUTH_BASE=${UNIAUTH_BASE}"
  echo "ISSUER=${ISSUER}"
}

case "${1:-}" in
  start) cmd_start ;;
  stop)  cmd_stop ;;
  url)   cmd_url ;;
  *) printf 'Usage: %s {start|stop|url}\n' "$0" >&2; exit 2 ;;
esac
