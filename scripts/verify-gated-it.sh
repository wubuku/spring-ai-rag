#!/usr/bin/env bash
# gated PostgreSQL 集成测试（纯数据库型）一键回归门禁。
#
# 覆盖不依赖真实模型 provider、只依赖 PostgreSQL/Testcontainers 的 IT 套件。
# 境内网络友好：默认禁用 Ryuk，PostgreSQL 镜像可用 TESTCONTAINERS_PG_IMAGE 覆盖。
# 默认值与其它脚本保持一致使用 pgvector 官方镜像；`postgres:16-pgvector` 只是
# 个别开发机上的本地 tag，Docker Hub 上并不存在（CI 拉取会 404）。
#
# 这个清单现在是**全部**：逐个核实所有 `*.it.enabled` 门控类，
# 每一个都只起一个 Testcontainers PostgreSQL 加一份 Flyway schema，没有一个
# 需要模型 provider 或外部进程。在那之前这里只登记了 3 个，而上面那句"跑全部"
# 已经写了不知道多久——此前只有少数套件能通过聚合命令运行，其余只能靠各自
# feature 的脚本单独跑，
# 没有一条命令能跑完整个门控清单，而 verify-integration-test-switches.mjs 是
# 绿的：它只查开关有没有被某条 run path 点亮，不查有没有聚合入口。
#
# 不需要数据库的容器行为类 IT（例如 SecurityPathTraversalProbeTest：它测的是
# Tomcat 怎么处理穿越请求行，与数据库无关）刻意不放进这个清单——它属于默认
# mvn test 范围，放在开关后面只会让一条安全不变量在"有人记得加 flag"时才跑。
#
# 用法：
#   ./scripts/verify-gated-it.sh                 # 跑全部纯 DB 型套件
#   ./scripts/verify-gated-it.sh <ClassNames>    # 只跑指定套件（逗号分隔）
set -euo pipefail

cd "$(dirname "$0")/.."

export TESTCONTAINERS_RYUK_DISABLED="${TESTCONTAINERS_RYUK_DISABLED:-true}"
export TESTCONTAINERS_PG_IMAGE="${TESTCONTAINERS_PG_IMAGE:-pgvector/pgvector:pg16}"

# 套件清单："<it 开关前缀>:<测试类名>"。新增纯 DB 型套件时在此登记；
# scripts/verify-integration-test-switches.mjs 的 unaggregated-gated-suite 规则
# 会把任何漏登记的门控套件报红，所以"忘记加一行"不再是静默失败。
ALL_SUITES=(
  "alert-notification-delivery:AlertNotificationDeliveryPostgresIntegrationTest"
  "api-principal-expiry-alert:ApiPrincipalExpiryAlertPostgresIntegrationTest"
  "chat:ChatSessionPostgresIntegrationTest"
  "chat.idempotency:ChatTurnOperationPostgresIntegrationTest"
  "unassigned-chat-fence:UnassignedDocumentChatFencePostgresIntegrationTest"
  "chunking-upgrade:ChunkingUpgradePostgresIntegrationTest"
  "collection-key:CollectionKeyPostgresIntegrationTest"
  "collection-provisioning:CollectionProvisioningPostgresIntegrationTest"
  "collection-purge:CollectionPurgePostgresIntegrationTest"
  "collection-purge-http:CollectionPurgeHttpPostgresIntegrationTest"
  "deletion-consistency:DeletionConsistencyPostgresIntegrationTest"
  "document-lifecycle:DocumentLifecyclePostgresIntegrationTest"
  "document-sync-runs:DocumentSyncRunsPostgresIntegrationTest"
  "document-processing:DocumentProcessingRunPostgresIntegrationTest"
  "embedding-jobs:EmbeddingJobsPostgresIntegrationTest"
  "embedding-profile:EmbeddingProfilePostgresIntegrationTest"
  "embedding-profile-migration:EmbeddingProfileMigrationLockPostgresIntegrationTest"
  "evaluation-suites:EvaluationSuitePostgresIntegrationTest"
  "external-document:ExternalDocumentSyncPostgresIntegrationTest"
  "hybrid-rrf:HybridRetrieverRrfPostgresIntegrationTest"
  "integration-observability:IntegrationObservabilityPostgresIntegrationTest"
  "jsonb:JsonbStructuredRecordsPostgresIntegrationTest"
  "llm-budget-governance:LlmBudgetAndGovernancePostgresIntegrationTest"
  "llm-usage:LlmUsagePostgresIntegrationTest"
  "managed-api-principal:ManagedApiPrincipalPostgresIntegrationTest"
  "multi-instance:MultiInstancePostgresIntegrationTest"
  "retrieval-filters:MetadataFiltersPostgresIntegrationTest"
  "multi.collection:MultiCollectionRetrievalPostgresIntegrationTest"
  "next-high-value:NextHighValueFeaturesPostgresIntegrationTest"
  "pdf-import:PdfImportPostgresIntegrationTest"
  "retrieval-diagnostics:RetrievalDiagnosticsPostgresIntegrationTest"
  "retrieval-correctness:RetrievalCorrectnessPostgresIntegrationTest"
  "starter-consumer:ExternalStarterConsumerContextTest"
  # 多租户阶段（WP2–WP10）：租户迁移/RLS/GUC/分发/证据/配额/HNSW 基准套件，
  # 未登记会被 verify-integration-test-switches.mjs 判 unaggregated-gated-suite。
  "tenant-base:TenantBaseMigrationPostgresIntegrationTest"
  "tenant-rls:TenantRlsVerifierPostgresIntegrationTest"
  "tenant-isolation:TenantRlsIsolationPostgresIntegrationTest"
  "tenant-guc-ds:TenantGucDataSourcePostgresIntegrationTest"
  "tenant-jobs:TenantJobDispatcherPostgresIntegrationTest"
  "tenant-wp8:TenantWp8EvidencePostgresIntegrationTest"
  "tenant-wp9:TenantWp9PostgresIntegrationTest"
  "tenant-wp10:TenantWp10PostgresIntegrationTest"
  "tenant-admin-api-key:TenantAdminApiKeyIsolationPostgresIntegrationTest"
  "strict-app-role:TenantStrictAppRoleHttpIntegrationTest"
  "tenant-hnsw-bench:TenantHnswRlsBenchmarkPostgresIntegrationTest"
  "tenant-skewed-recall:TenantSkewedHnswRecallPostgresIntegrationTest"
  "operator-http:OperatorConsoleStrictHttpPostgresIntegrationTest"
  "external-cas:DocumentMutationExternalCasPostgresIntegrationTest"
  "derived-cleanup:TombstoneDerivedIndexCleanupPostgresIntegrationTest"
  "prefilter-routing:PrefilterRoutingPostgresIntegrationTest"
  "dddml-kg:DddmlSyncAndKgPostgresIntegrationTest"
)

SELECTED="${1:-}"
CLASSES=()
TEST_FLAGS=()
for suite in "${ALL_SUITES[@]}"; do
  flag="${suite%%:*}"
  class="${suite##*:}"
  if [[ -z "$SELECTED" || ",$SELECTED," == *",$class,"* ]]; then
    CLASSES+=("$class")
    TEST_FLAGS+=("-D${flag}.it.enabled=true")
  fi
done

if [[ ${#CLASSES[@]} -eq 0 ]]; then
  echo "No matching gated suite for: $SELECTED" >&2
  echo "Available suites:" >&2
  for suite in "${ALL_SUITES[@]}"; do
    echo "  ${suite##*:}" >&2
  done
  exit 1
fi

echo "Testcontainers: RYUK_DISABLED=$TESTCONTAINERS_RYUK_DISABLED PG_IMAGE=$TESTCONTAINERS_PG_IMAGE"
echo "Suites: ${CLASSES[*]}"

# `failIfNoSpecifiedTests=false` is required because the -am reactor includes
# modules that never see this class list. That leaves a hole: a renamed suite, a
# removed `@EnabledIfSystemProperty` flag, or a suite that skips itself still
# exits 0. The marker below makes each report prove it came from *this* run,
# then the check requires every class to have executed real, non-skipped tests.
REPORT_MARKER="$(mktemp)"
trap 'rm -f "$REPORT_MARKER"' EXIT
touch "$REPORT_MARKER"

set +e
mvn test "${TEST_FLAGS[@]}" \
  -Djacoco.append=false \
  -Dtest="$(IFS=,; echo "${CLASSES[*]}")" \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -pl spring-ai-rag-starter -am
STATUS=$?
set -e
if [[ $STATUS -ne 0 ]]; then
  exit $STATUS
fi

node - "$REPORT_MARKER" "${CLASSES[@]}" <<'NODE'
const fs = require('fs');
const path = require('path');
const markerMs = fs.statSync(process.argv[2]).mtimeMs;
const classes = process.argv.slice(3);
const problems = [];
let total = 0;
for (const name of classes) {
  const starter = name.startsWith('ExternalStarterConsumer');
  const module = starter ? 'spring-ai-rag-starter' : 'spring-ai-rag-core';
  const reportsDir = path.join(module, 'target', 'surefire-reports');
  // 套件不一定都在 com.springairag.core.integration；按类名后缀查找报告，
  // 避免把 alertdelivery 等真实执行过的套件误判为未运行。
  const reportName = fs.existsSync(reportsDir)
    ? fs.readdirSync(reportsDir)
      .find((file) => file.startsWith('TEST-') && file.endsWith(`.${name}.xml`))
    : undefined;
  const report = reportName ? path.join(reportsDir, reportName) : '';
  if (!reportName || !fs.existsSync(report)) {
    problems.push(`${name}: no surefire report (suite did not run)`);
    continue;
  }
  if (fs.statSync(report).mtimeMs < markerMs) {
    problems.push(`${name}: stale surefire report (not produced by this run)`);
    continue;
  }
  const suiteTag = fs.readFileSync(report, 'utf8').match(/<testsuite\b[^>]*>/)?.[0] ?? '';
  const attr = (key) => Number(suiteTag.match(new RegExp(`${key}="(\\d+)"`))?.[1] ?? 0);
  const tests = attr('tests');
  const skipped = attr('skipped');
  const failures = attr('failures');
  const errors = attr('errors');
  total += tests;
  if (tests <= 0) problems.push(`${name}: 0 tests (silently skipped)`);
  if (skipped !== 0) problems.push(`${name}: ${skipped} skipped test(s)`);
  if (failures !== 0 || errors !== 0) {
    problems.push(`${name}: failures=${failures} errors=${errors}`);
  }
}
if (problems.length) {
  console.error('Gated-suite integrity check failed:');
  for (const problem of problems) console.error(`  - ${problem}`);
  process.exit(1);
}
console.log(`Gated suites verified: ${classes.length} classes, ${total} tests, 0 skipped`);
NODE
