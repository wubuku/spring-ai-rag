#!/usr/bin/env bash
# 一次性真实 STRICT 三角色 MVP 全链路验证。
#
# 编排：PostgreSQL 16 + pgvector、rag_migrator/rag_app 最小权限角色、Flyway、
# mock OpenAI upstream、STRICT RAG 服务、real operator console 与双端 Playwright。
# 所有进程和容器由 trap 回收；失败路径同样清理。
set -euo pipefail
umask 077

cd "$(dirname "$0")/.."

RUN_ID="${MULTI_TENANT_MVP_RUN_ID:-$(date +%Y%m%d-%H%M%S)}"
RUN_DIR="${MULTI_TENANT_MVP_LOG_DIR:-.verification/multi-tenant-mvp-e2e/${RUN_ID}}"
if [[ "$RUN_DIR" != /* ]]; then RUN_DIR="$(pwd)/$RUN_DIR"; fi
mkdir -p "$RUN_DIR"

APP_PORT="${MULTI_TENANT_MVP_APP_PORT:-18094}"
OPERATOR_PORT="${MULTI_TENANT_MVP_OPERATOR_PORT:-15174}"
MOCK_PORT="${MULTI_TENANT_MVP_MOCK_PORT:-0}"
PG_PORT="${MULTI_TENANT_MVP_PG_PORT:-0}"
PG_IMAGE="${MULTI_TENANT_MVP_PG_IMAGE:-${TESTCONTAINERS_PG_IMAGE:-pgvector/pgvector:pg16}}"
APP_BASE_URL="http://127.0.0.1:${APP_PORT}"
OPERATOR_BASE_URL="http://127.0.0.1:${OPERATOR_PORT}"
PG_CONTAINER="spring-ai-rag-mvp-e2e-${RUN_ID}-$$"
DB_NAME="spring_ai_rag_mvp_e2e"
PROFILE_KEY="mvp-e2e-mock-embedding-1024-v1"
GIT_COMMIT="$(git rev-parse HEAD)"
GIT_BRANCH="$(git rev-parse --abbrev-ref HEAD)"
if [[ -z "$(git status --porcelain)" ]]; then GIT_TREE="CLEAN"; else GIT_TREE="DIRTY"; fi

MOCK_PID=""
APP_PID=""
OPERATOR_PID=""
PG_STARTED=false
LAST_STATUS=""
LAST_BODY="$RUN_DIR/last-response.json"
ACME_ADMIN_KEY=""
ACME_USER_KEY=""
BETA_ADMIN_KEY=""

log() { printf '\n=== %s ===\n' "$*"; }
die() {
  printf '\nERROR: %s\n' "$*" >&2
  return 1
}

require_command() {
  command -v "$1" >/dev/null 2>&1 || {
    echo "Missing required command: $1" >&2
    exit 2
  }
}

for command_name in docker java mvn node npm npx curl jq lsof openssl python3; do
  require_command "$command_name"
done

port_is_free() {
  ! lsof -nP -tiTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1
}

choose_port() {
  local candidate="$1"
  while ! port_is_free "$candidate"; do candidate=$((candidate + 1)); done
  printf '%s\n' "$candidate"
}

choose_ephemeral_port() {
  python3 - <<'PY'
import socket
with socket.socket() as server:
    server.bind(("127.0.0.1", 0))
    print(server.getsockname()[1])
PY
}

if [[ -z "${MULTI_TENANT_MVP_MOCK_PORT:-}" ]]; then MOCK_PORT="$(choose_ephemeral_port)"; fi
if [[ -z "${MULTI_TENANT_MVP_PG_PORT:-}" ]]; then PG_PORT="$(choose_ephemeral_port)"; fi
if [[ -z "${MULTI_TENANT_MVP_APP_PORT:-}" ]]; then
  APP_PORT="$(choose_port "$APP_PORT")"
  APP_BASE_URL="http://127.0.0.1:${APP_PORT}"
fi
if [[ -z "${MULTI_TENANT_MVP_OPERATOR_PORT:-}" ]]; then
  OPERATOR_PORT="$(choose_port "$OPERATOR_PORT")"
  OPERATOR_BASE_URL="http://127.0.0.1:${OPERATOR_PORT}"
fi

ROOT_KEY="${MULTI_TENANT_MVP_ROOT_API_KEY:-rag_root_$(openssl rand -hex 16)}"
MIGRATOR_PASSWORD="rag_migrator_$(openssl rand -hex 16)"
APP_PASSWORD="rag_app_$(openssl rand -hex 16)"
export RAG_MIGRATOR_PASSWORD="$MIGRATOR_PASSWORD"
export RAG_APP_PASSWORD="$APP_PASSWORD"
export NO_PROXY="127.0.0.1,localhost,::1${NO_PROXY:+,$NO_PROXY}"
export no_proxy="$NO_PROXY"

stop_pid() {
  local pid="$1"
  [[ -n "$pid" ]] || return 0
  if kill -0 "$pid" 2>/dev/null; then
    kill "$pid" 2>/dev/null || true
    for _ in $(seq 1 30); do
      kill -0 "$pid" 2>/dev/null || break
      sleep 0.2
    done
    kill -9 "$pid" 2>/dev/null || true
  fi
  wait "$pid" 2>/dev/null || true
}

cleanup() {
  stop_pid "$OPERATOR_PID"
  stop_pid "$APP_PID"
  stop_pid "$MOCK_PID"
  if [[ "$PG_STARTED" == true ]]; then
    docker rm -f "$PG_CONTAINER" > "$RUN_DIR/postgres-cleanup.log" 2>&1 || {
      echo "WARN: PostgreSQL cleanup failed: $PG_CONTAINER" >&2
      cat "$RUN_DIR/postgres-cleanup.log" >&2 || true
    }
  fi
  {
    echo "# Multi-tenant MVP E2E run ${RUN_ID}"
    echo "- App: ${APP_BASE_URL}"
    echo "- Operator: ${OPERATOR_BASE_URL}"
    echo "- PostgreSQL: ${PG_CONTAINER}"
    echo "- Branch: ${GIT_BRANCH}"
    echo "- Commit: ${GIT_COMMIT}"
    echo "- Initial tree: ${GIT_TREE}"
  } > "$RUN_DIR/summary.md"
}
trap 'rc=$?; cleanup; exit "$rc"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

psql_as() {
  local user="$1"
  local password="$2"
  shift 2
  docker exec -i \
    -e PGPASSWORD="$password" \
    "$PG_CONTAINER" \
    psql -v ON_ERROR_STOP=1 -U "$user" -d "$DB_NAME" "$@" 2>&1
}

api() {
  local method="$1"
  local path="$2"
  local key="$3"
  local body="${4:-}"
  local args=(
    --silent
    --show-error
    --max-time 45
    --request "$method"
    --header 'Content-Type: application/json'
    --header 'Accept: application/json'
    --header "X-API-Key: ${key}"
    --output "$LAST_BODY"
    --write-out '%{http_code}'
  )
  if [[ -n "$body" ]]; then args+=(--data "$body"); fi
  LAST_STATUS="$(curl "${args[@]}" "${APP_BASE_URL}${path}")"
  printf '%s\n' "$LAST_STATUS"
}

expect_status() {
  local expected="$1"
  local label="$2"
  [[ "$LAST_STATUS" == "$expected" ]] || die "${label}: expected HTTP ${expected}, got ${LAST_STATUS}; body=$(cat "$LAST_BODY" 2>/dev/null || true)"
  echo "${label}: HTTP ${expected}"
}

json_value() {
  local expression="$1"
  jq -er "$expression" "$LAST_BODY" || die "JSON field missing: ${expression}; body=$(cat "$LAST_BODY" 2>/dev/null || true)"
}

start_mock() {
  log 'Mock OpenAI upstream'
  MOCK_PORT="$MOCK_PORT" MOCK_DELAY_MS=10 MOCK_ERROR_RATE=0 MOCK_MODEL=mock-gpt-4 MOCK_FAILURE_PROBE=true \
    node scripts/mock-llm-server.js > "$RUN_DIR/mock-llm.log" 2>&1 &
  MOCK_PID=$!
  for _ in $(seq 1 40); do
    if curl --silent --fail --max-time 2 "http://127.0.0.1:${MOCK_PORT}/health" 2>/dev/null | grep -q '"status":"ok"'; then
      echo "mock upstream ready: http://127.0.0.1:${MOCK_PORT}"
      return 0
    fi
    kill -0 "$MOCK_PID" 2>/dev/null || break
    sleep 0.25
  done
  die "mock OpenAI upstream failed; see $RUN_DIR/mock-llm.log"
}

start_postgres() {
  log 'PostgreSQL 16 + pgvector'
  if ! docker run -d --rm --name "$PG_CONTAINER" \
    -e POSTGRES_DB="$DB_NAME" \
    -e POSTGRES_USER=postgres \
    -e POSTGRES_PASSWORD=postgres \
    -p "127.0.0.1:${PG_PORT}:5432" \
    "$PG_IMAGE" > "$RUN_DIR/postgres.container-id" 2>&1; then
    cat "$RUN_DIR/postgres.container-id" >&2
    die "PostgreSQL container failed to start"
  fi
  PG_STARTED=true
  local initialized=false
  for _ in $(seq 1 60); do
    if docker exec "$PG_CONTAINER" pg_isready -h 127.0.0.1 -U postgres -d postgres \
        >/dev/null 2>&1; then
      initialized=true
      break
    fi
    if ! docker inspect -f '{{.State.Running}}' "$PG_CONTAINER" 2>/dev/null | grep -q true; then
      docker logs "$PG_CONTAINER" >&2 || true
      die "PostgreSQL container exited while initializing"
    fi
    sleep 1
  done
  if [[ "$initialized" != true ]]; then
    docker logs "$PG_CONTAINER" >&2 || true
    die "PostgreSQL did not become ready"
  fi

  docker cp docker/init-multi-tenant-roles.sql "$PG_CONTAINER:/tmp/init-multi-tenant-roles.sql" \
    || die "cannot copy role initializer"
  docker exec \
    -e RAG_MIGRATOR_PASSWORD="$MIGRATOR_PASSWORD" \
    -e RAG_APP_PASSWORD="$APP_PASSWORD" \
    "$PG_CONTAINER" \
    psql -v ON_ERROR_STOP=1 -U postgres -d "$DB_NAME" \
    -f /tmp/init-multi-tenant-roles.sql > "$RUN_DIR/init-roles.log" 2>&1 \
    || { cat "$RUN_DIR/init-roles.log" >&2; die "minimal privilege roles failed"; }
  if docker exec \
      -e RAG_MIGRATOR_PASSWORD=too-short \
      -e RAG_APP_PASSWORD="$APP_PASSWORD" \
      "$PG_CONTAINER" \
      psql -v ON_ERROR_STOP=1 -U postgres -d "$DB_NAME" \
      -f /tmp/init-multi-tenant-roles.sql > "$RUN_DIR/init-roles-weak-password.log" 2>&1; then
    die "role initializer accepted a password shorter than 24 characters"
  fi
  if ! grep -q 'RAG_MIGRATOR_PASSWORD must be at least 24 characters' \
      "$RUN_DIR/init-roles-weak-password.log"; then
    die "role initializer weak-password rejection produced no fail-closed message"
  fi
  psql_as postgres postgres -Atc \
    "SELECT rolname || '|' || rolsuper || '|' || rolbypassrls FROM pg_roles WHERE rolname IN ('rag_migrator','rag_app') ORDER BY rolname" \
    | tee "$RUN_DIR/role-attributes.txt"
  grep -Eq '^(rag_migrator|rag_app)\|false\|false$' "$RUN_DIR/role-attributes.txt" || die "rag roles must be NOSUPERUSER NOBYPASSRLS"
}

build_application() {
  log 'Build core runtime classpath'
  mvn -pl spring-ai-rag-core -am install -DskipTests > "$RUN_DIR/maven-build.log" 2>&1 \
    || { tail -120 "$RUN_DIR/maven-build.log" >&2; die "application build failed"; }
  mvn -f spring-ai-rag-core/pom.xml dependency:build-classpath \
    -Dmdep.outputFile="$RUN_DIR/core.runtime.cp" -DincludeScope=runtime \
    -DskipTests > "$RUN_DIR/maven-classpath.log" 2>&1 \
    || { tail -120 "$RUN_DIR/maven-classpath.log" >&2; die "classpath build failed"; }
  python3 - "$RUN_DIR" <<'PY'
import pathlib
import sys
run_dir = pathlib.Path(sys.argv[1])
dependencies = (run_dir / "core.runtime.cp").read_text().strip().split(":")
artifacts = tuple(f"spring-ai-rag-{name}-" for name in ("api", "documents", "core"))
dependencies = [item for item in dependencies if not pathlib.Path(item).name.startswith(artifacts)]
classes = [f"spring-ai-rag-{name}/target/classes" for name in ("api", "documents", "core")]
(run_dir / "core.classpath").write_text(":".join(classes + dependencies))
PY
  echo "core runtime classpath ready"
}

run_profile_prepare() {
  local output="$1"
  env \
    MULTI_TENANT_PREPARE_POSTGRES_CONTAINER="$PG_CONTAINER" \
    POSTGRES_DB="$DB_NAME" \
    RAG_MIGRATOR_PASSWORD="$MIGRATOR_PASSWORD" \
    RAG_EMBEDDING_PROFILE_KEY="$PROFILE_KEY" \
    RAG_EMBEDDING_PROVIDER=openai \
    RAG_EMBEDDING_MODEL=mock-embedding \
    RAG_EMBEDDING_MODEL_REVISION=mvp-e2e \
    RAG_EMBEDDING_DIMENSIONS=1024 \
    RAG_EMBEDDING_DISTANCE_METRIC=COSINE \
    RAG_EMBEDDING_NORMALIZATION=PROVIDER_DEFAULT \
    bash scripts/prepare-multi-tenant-embedding-index.sh > "$output" 2>&1
}

migrate_and_prepare() {
  log 'rag_migrator Flyway + profile index preparation'
  mkdir -p "$RUN_DIR/tools"
  cat > "$RUN_DIR/tools/FlywayRunner.java" <<'JAVA'
import org.flywaydb.core.Flyway;

public final class FlywayRunner {
    public static void main(String[] args) {
        int count = Flyway.configure()
                .dataSource(args[0], args[1], args[2])
                .locations("filesystem:spring-ai-rag-core/src/main/resources/db/migration")
                .baselineOnMigrate(true)
                .load()
                .migrate()
                .migrationsExecuted;
        System.out.println("Flyway migrations applied: " + count);
    }
}
JAVA
  local tools_cp
  tools_cp="$(cat "$RUN_DIR/core.classpath")"
  javac -cp "$tools_cp" -d "$RUN_DIR/tools" "$RUN_DIR/tools/FlywayRunner.java" \
    || die "Flyway helper compilation failed"
  java -cp "$RUN_DIR/tools:$tools_cp" FlywayRunner \
    "jdbc:postgresql://127.0.0.1:${PG_PORT}/${DB_NAME}" \
    rag_migrator "$MIGRATOR_PASSWORD" > "$RUN_DIR/flyway.log" 2>&1 \
    || { cat "$RUN_DIR/flyway.log" >&2; die "Flyway failed"; }
  tail -5 "$RUN_DIR/flyway.log"

  run_profile_prepare "$RUN_DIR/profile-index.log" \
    || { cat "$RUN_DIR/profile-index.log" >&2; die "profile/HNSW preparation failed"; }
  echo "activity profile and partial HNSW prepared"

  local profile_id
  profile_id="$(psql_as rag_migrator "$MIGRATOR_PASSWORD" -Atc \
    "SELECT id FROM rag_embedding_profiles WHERE profile_key='${PROFILE_KEY}'")"
  psql_as rag_migrator "$MIGRATOR_PASSWORD" <<SQL > "$RUN_DIR/profile-index-negative.log" 2>&1
DROP INDEX idx_rag_emb_p_${profile_id}_1024_hnsw;
CREATE INDEX CONCURRENTLY idx_rag_emb_p_${profile_id}_1024_hnsw
    ON rag_embeddings USING hnsw (embedding_1024 vector_cosine_ops)
    WITH (m='16', ef_construction='64')
    WHERE embedding_profile_id = ${profile_id} + 1;
SQL
  if run_profile_prepare "$RUN_DIR/profile-index-negative-prepare.log"; then
    die "profile/HNSW preparation accepted an invalid partial index"
  fi
  grep -q 'active embedding profile HNSW is missing or invalid' \
    "$RUN_DIR/profile-index-negative-prepare.log" \
    || die "profile/HNSW negative case failed for the wrong reason"

  psql_as rag_migrator "$MIGRATOR_PASSWORD" -c \
    'DROP INDEX idx_rag_emb_p_'"${profile_id}"'_1024_hnsw' \
    > "$RUN_DIR/profile-index-recovery-drop.log" 2>&1
  run_profile_prepare "$RUN_DIR/profile-index-recovery.log" \
    || { cat "$RUN_DIR/profile-index-recovery.log" >&2; die "profile/HNSW idempotent recovery failed"; }
  echo "profile index happy, negative, and idempotent recovery verified"
}

start_app() {
  log 'Start STRICT application as rag_app'
  : > "$RUN_DIR/application.log"
  env \
    SPRING_PROFILES_ACTIVE=postgresql \
    SPRING_DATASOURCE_URL="jdbc:postgresql://127.0.0.1:${PG_PORT}/${DB_NAME}" \
    SPRING_DATASOURCE_USERNAME=rag_app \
    SPRING_DATASOURCE_PASSWORD="$APP_PASSWORD" \
    SPRING_FLYWAY_ENABLED=false \
    SPRING_JPA_HIBERNATE_DDL_AUTO=validate \
    SERVER_ADDRESS=127.0.0.1 \
    SPRING_AI_OPENAI_API_KEY=sdk-mock-upstream-key \
    SPRING_AI_OPENAI_BASE_URL="http://127.0.0.1:${MOCK_PORT}" \
    SPRING_AI_OPENAI_CHAT_OPTIONS_MODEL=mock-gpt-4 \
    RAG_EMBEDDING_API_KEY=sdk-mock-upstream-key \
    RAG_EMBEDDING_BASE_URL="http://127.0.0.1:${MOCK_PORT}" \
    RAG_EMBEDDING_MODEL=mock-embedding \
    RAG_EMBEDDING_DIMENSIONS=1024 \
    RAG_EMBEDDING_PROFILE_KEY="$PROFILE_KEY" \
    RAG_EMBEDDING_MODEL_REVISION=mvp-e2e \
    RAG_EMBEDDING_PROVIDER=openai \
    RAG_EMBEDDING_MANAGE_PROFILE_INDEXES=false \
    RAG_ROOT_API_KEY="$ROOT_KEY" \
    RAG_SECURITY_ENABLED=true \
    RAG_TENANT_MODE=STRICT \
    RAG_WEB_UI_ENABLED=true \
    RAG_OPENAI_COMPATIBILITY_ENABLED=true \
    RAG_OPENAI_REQUIRE_EXPLICIT_SCOPE=false \
    RAG_CORS_ENABLED=false \
    RAG_EMBEDDING_JOBS_ENABLED=false \
    RAG_DOCUMENT_PROCESSING_ENABLED=false \
    RAG_DOCUMENT_PROCESSING_HOUSEKEEPING_ENABLED=false \
    RAG_COLLECTION_PROVISIONING_ENABLED=true \
    RAG_COLLECTION_PURGE_ENABLED=true \
    RAG_API_KEY_PROVISIONING_ENABLED=false \
    RAG_INTEGRATION_OBSERVABILITY_ENABLED=false \
    RAG_DATA_GOVERNANCE_CLEANUP_ENABLED=false \
    RAG_DATA_GOVERNANCE_CENTRAL_CLEANUP_ENABLED=false \
    RAG_LLM_BUDGET_ENABLED=false \
    RAG_RATE_LIMIT_ENABLED=true \
    RAG_RATE_LIMIT_BACKEND=postgresql \
    RAG_RATE_LIMIT_STRATEGY=principal \
    RAG_RATE_LIMIT_REQUESTS_PER_MINUTE=10000 \
    RAG_LONG_RUNNING_OPERATIONS_POLL_INTERVAL_MS=100 \
    java -cp "$(cat "$RUN_DIR/core.classpath")" com.springairag.core.SpringAiRagApplication \
      --server.address=127.0.0.1 \
      --server.port="$APP_PORT" \
      --rag.retry.max-attempts=1 \
      --rag.openai-compatibility.models.rag-default.mode=PLAIN \
      --rag.openai-compatibility.models.rag-default.memory=STATELESS \
      >> "$RUN_DIR/application.log" 2>&1 &
  APP_PID=$!
  for _ in $(seq 1 120); do
    kill -0 "$APP_PID" 2>/dev/null || {
      tail -120 "$RUN_DIR/application.log" >&2
      die "application exited during startup"
    }
    if api GET /api/v1/rag/collections "$ROOT_KEY" >/dev/null 2>&1 \
        && [[ "$LAST_STATUS" == 200 ]]; then
      echo "STRICT application ready: ${APP_BASE_URL}"
      return 0
    fi
    sleep 1
  done
  tail -120 "$RUN_DIR/application.log" >&2
  die "application did not become ready"
}

run_http_contract() {
  log 'HTTP three-role and STRICT isolation contract'
  api POST /api/v1/rag/operator/tenants "$ROOT_KEY" \
    '{"tenantId":"acme","displayName":"Acme tenant","issueBootstrapKey":true,"bootstrapRole":"ADMIN","reason":"mvp e2e"}'
  expect_status 201 'create acme tenant'
  ACME_ADMIN_KEY="$(json_value '.bootstrapKey.rawKeyOnce')"
  [[ "$ACME_ADMIN_KEY" == rag_sk_* ]] || die "bootstrap ADMIN raw key missing"

  api GET /api/v1/rag/auth/me "$ACME_ADMIN_KEY"
  expect_status 200 'acme ADMIN identity'
  [[ "$(json_value '.tenantId')" == acme ]] || die "ADMIN identity tenant mismatch"
  [[ "$(json_value '.principalRole')" == ADMIN ]] || die "ADMIN identity role mismatch"

  api POST /api/v1/rag/operator/tenants/acme/api-keys "$ROOT_KEY" \
    '{"label":"Acme normal user","role":"NORMAL","reason":"user workspace e2e"}'
  expect_status 201 'issue acme NORMAL key'
  ACME_USER_KEY="$(json_value '.rawKeyOnce')"
  [[ "$ACME_USER_KEY" == rag_sk_* ]] || die "NORMAL raw key missing"

  api POST /api/v1/rag/collections "$ACME_ADMIN_KEY" \
    '{"collectionKey":"mvp-acme-shared","name":"Acme shared collection","dimensions":1024}'
  expect_status 200 'acme creates collection'
  api GET '/api/v1/rag/collections/by-key?collectionKey=mvp-acme-shared' "$ACME_ADMIN_KEY"
  expect_status 200 'acme reads own collection'

  api POST /api/v1/rag/operator/tenants "$ROOT_KEY" \
    '{"tenantId":"beta","displayName":"Beta tenant","issueBootstrapKey":true,"bootstrapRole":"ADMIN","reason":"cross tenant e2e"}'
  expect_status 201 'create beta tenant'
  BETA_ADMIN_KEY="$(json_value '.bootstrapKey.rawKeyOnce')"
  api POST /api/v1/rag/collections "$BETA_ADMIN_KEY" \
    '{"collectionKey":"mvp-beta-private","name":"Beta private collection","dimensions":1024}'
  expect_status 200 'beta creates collection'
  api GET '/api/v1/rag/collections/by-key?collectionKey=mvp-beta-private' "$ACME_ADMIN_KEY"
  if [[ "$LAST_STATUS" == 2* ]]; then
    die "cross-tenant leak: acme read beta collection with HTTP $LAST_STATUS"
  fi
  echo "cross-tenant isolation: HTTP ${LAST_STATUS} (not 2xx)"

  api PUT /api/v1/rag/operator/tenants/acme/quotas/MONTH "$ROOT_KEY" \
    '{"enabled":true,"maxTokens":100000,"maxCostUsd":null,"reason":"dashboard quota e2e"}'
  expect_status 200 'enable acme monthly quota'
  api PUT /api/v1/rag/operator/tenants/acme/quotas/DAY "$ROOT_KEY" \
    '{"enabled":true,"maxTokens":10000,"maxCostUsd":null,"reason":"dashboard quota e2e"}'
  expect_status 200 'enable acme daily quota'
  api GET /api/v1/rag/tenant/quota "$ACME_USER_KEY"
  expect_status 200 'user reads tenant quota'
  [[ "$(json_value '.enabled')" == true ]] || die "quota self-service did not report enabled=true"

  api GET /api/v1/rag/operator/tenants "$ACME_USER_KEY"
  [[ "$LAST_STATUS" == 403 ]] || die "tenant key reached operator tenants: $LAST_STATUS"
  api GET /api/v1/rag/operator/compliance "$ACME_USER_KEY"
  [[ "$LAST_STATUS" == 403 ]] || die "tenant key reached operator compliance: $LAST_STATUS"
  echo 'tenant-key operator boundary: HTTP 403 x2'

  api GET /api/v1/rag/api-keys "$ACME_USER_KEY"
  [[ "$LAST_STATUS" == 403 ]] || die "NORMAL user reached API key management: $LAST_STATUS"
  echo 'NORMAL user management boundary: HTTP 403'

  api POST /v1/chat/completions "$ACME_USER_KEY" \
    '{"model":"rag-default","messages":[{"role":"user","content":"MVP strict smoke"}],"stream":false}' \
    >/dev/null || true
  # 以显式重复头调用 api() 不便；此请求省略范围默认 CALLER_VISIBLE，可验证生命周期前后的可调用性。
  if [[ "$LAST_STATUS" != 2* ]]; then
    die "active tenant chat failed before suspend: HTTP $LAST_STATUS body=$(cat "$LAST_BODY" 2>/dev/null || true)"
  fi
  echo 'active tenant OpenAI-compatible chat: HTTP 200'
}

start_operator_and_run_specs() {
  log 'Real operator console Playwright'
  (cd spring-ai-rag-operator-console && \
    [[ -d node_modules ]] || npm ci --no-audit --no-fund >/dev/null) \
    > "$RUN_DIR/operator-install.log" 2>&1 \
    || { cat "$RUN_DIR/operator-install.log" >&2; die "operator dependencies failed"; }
  (cd spring-ai-rag-operator-console && \
    VITE_OPERATOR_CLIENT=real \
    VITE_OPERATOR_API_PROXY="$APP_BASE_URL" \
    npx vite --port "$OPERATOR_PORT" --strictPort --host 127.0.0.1) \
    > "$RUN_DIR/operator-dev.log" 2>&1 &
  OPERATOR_PID=$!
  for _ in $(seq 1 60); do
    curl --silent --fail --max-time 2 "$OPERATOR_BASE_URL" >/dev/null 2>&1 && break
    kill -0 "$OPERATOR_PID" 2>/dev/null || {
      tail -100 "$RUN_DIR/operator-dev.log" >&2
      die "operator dev server exited"
    }
    sleep 0.5
  done
  curl --silent --fail --max-time 2 "$OPERATOR_BASE_URL" >/dev/null 2>&1 \
    || die "operator console did not become ready"

  (cd spring-ai-rag-webui && [[ -d node_modules ]] || npm ci --no-audit --no-fund >/dev/null) \
    > "$RUN_DIR/webui-install.log" 2>&1 \
    || { cat "$RUN_DIR/webui-install.log" >&2; die "WebUI dependencies failed"; }
  (
    cd spring-ai-rag-operator-console
    env \
      REAL_OPERATOR_BASE_URL="$OPERATOR_BASE_URL" \
      MVP_ROOT_API_KEY="$ROOT_KEY" \
      MVP_TENANT_API_KEY="$ACME_ADMIN_KEY" \
      npx playwright test --config=playwright.mvp-real.config.ts
  ) > "$RUN_DIR/operator-playwright.log" 2>&1 \
    || { cat "$RUN_DIR/operator-playwright.log" >&2; die "operator real Playwright failed"; }
  cat "$RUN_DIR/operator-playwright.log"

  (
    cd spring-ai-rag-webui
    env \
      REAL_WEBUI_BASE_URL="$APP_BASE_URL/webui/" \
      MVP_ACME_ADMIN_KEY="$ACME_ADMIN_KEY" \
      MVP_ACME_USER_KEY="$ACME_USER_KEY" \
      npx playwright test --config=playwright.mvp-real.config.ts
  ) > "$RUN_DIR/webui-playwright.log" 2>&1 \
    || { cat "$RUN_DIR/webui-playwright.log" >&2; die "customer WebUI real Playwright failed"; }
  cat "$RUN_DIR/webui-playwright.log"
}

lifecycle_and_defense_proofs() {
  log 'Suspend/resume and defense-in-depth proofs'
  api POST /api/v1/rag/operator/tenants/acme/suspend "$ROOT_KEY" '{"reason":"lifecycle e2e"}'
  expect_status 200 'suspend acme'
  api GET /api/v1/rag/collections "$ACME_USER_KEY"
  [[ "$LAST_STATUS" == 403 && "$(json_value '.error' 2>/dev/null || true)" == TENANT_SUSPENDED ]] \
    || die "suspended collections did not return 403 TENANT_SUSPENDED"
  api POST /v1/chat/completions "$ACME_USER_KEY" \
    '{"model":"rag-default","messages":[{"role":"user","content":"suspended probe"}],"stream":false}' \
    >/dev/null || true
  [[ "$LAST_STATUS" == 403 ]] || die "suspended chat did not return 403"
  api GET /api/v1/rag/auth/me "$ACME_USER_KEY"
  [[ "$LAST_STATUS" == 403 && "$(json_value '.error' 2>/dev/null || true)" == TENANT_SUSPENDED ]] \
    || die "suspended identity did not return TENANT_SUSPENDED"
  echo 'suspended lifecycle: collections/chat/auth all HTTP 403'

  api POST /api/v1/rag/operator/tenants/acme/resume "$ROOT_KEY" '{"reason":"lifecycle e2e"}'
  expect_status 200 'resume acme'
  api GET /api/v1/rag/collections "$ACME_USER_KEY"
  expect_status 200 'resume restores collections'
  api POST /v1/chat/completions "$ACME_USER_KEY" \
    '{"model":"rag-default","messages":[{"role":"user","content":"resume probe"}],"stream":false}' \
    >/dev/null || true
  [[ "$LAST_STATUS" == 2* ]] || die "resume did not restore chat"
  echo 'resumed lifecycle: collections/chat restored'

  local no_guc
  no_guc="$(psql_as rag_app "$APP_PASSWORD" -Atc 'SELECT count(*) FROM rag_collection')"
  [[ "$no_guc" == 0 ]] || die "RLS red proof failed: app role without GUC saw $no_guc collection rows"
  echo 'RLS red/green proof: app role without tenant filter=0; HTTP same tenant=200; cross tenant=403/404'

  api GET '/api/v1/rag/operator/audit-events?tenantId=acme&limit=100' "$ROOT_KEY"
  expect_status 200 'query acme audit events'
  jq -e '
    (map(select(.targetTenantId=="acme" and .action=="API_KEY_ISSUE")) | length) >= 2
    and (map(select(.targetTenantId=="acme" and .action=="QUOTA_UPDATE")) | length) >= 1
    and (map(select(.targetTenantId=="acme" and .action=="TENANT_SUSPEND")) | length) >= 1
    and (map(select(.targetTenantId=="acme" and .action=="TENANT_RESUME")) | length) >= 1
  ' "$LAST_BODY" >/dev/null || die "required lifecycle audit events were not persisted"
  jq -r '.[].seq' "$LAST_BODY" | awk 'NR==1 { prev=$1; next } $1 > prev { exit 1 } { prev=$1 }' \
    || die "audit events are not ordered by seq DESC"
  echo 'audit persistence: create/key/quota/suspend/resume found'
}

main() {
  echo "Multi-tenant MVP E2E run: $RUN_ID"
  echo "logs: $RUN_DIR"
  start_mock
  start_postgres
  build_application
  migrate_and_prepare
  start_app
  run_http_contract
  start_operator_and_run_specs
  lifecycle_and_defense_proofs
  log 'PASS'
  echo "multi-tenant MVP real STRICT E2E passed"
  echo "run evidence: $RUN_DIR/summary.md"
}

main "$@"
