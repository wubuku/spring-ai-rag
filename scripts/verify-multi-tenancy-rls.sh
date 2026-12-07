#!/usr/bin/env bash
# WP3：多租户 RLS / 三角色 / 启动 verifier 门禁。
#
# 用法：
#   ./scripts/verify-multi-tenancy-rls.sh           # 静态门禁（默认，秒级）
#   ./scripts/verify-multi-tenancy-rls.sh --pg     # 追加真实 PG 负向集成测试（需 Docker 与 opt-in）
#
# 静态门禁（规划 §6 WP3 / §7 矩阵）：
#   0. TenantModeGuard 是唯一 STRICT→verifier 调用点，且被 Spring 装配；
#   1. V80 迁移存在，RLS 表清单与 TenantTableCatalog 的 TENANT_PRIVATE 一致；
#   2. policy 命名 tenant_isolation 且表达式绑定 app.current_tenant_id；
#   3. 凭据表带 tenant_id、无 RLS（V80 起）；
#   4. 负向用例清单齐全（WP3 5 类 STRICT + SINGLE 凭据 + WP11 函数体/trigger 2 类），以集成测试类名/方法名存在性校验。
set -euo pipefail
cd "$(dirname "$0")/.."

CATALOG="spring-ai-rag-core/src/main/java/com/springairag/core/tenant/TenantTableCatalog.java"
MIGRATION_DIR="spring-ai-rag-core/src/main/resources/db/migration"
RLS_SQL="${MIGRATION_DIR}/V80__tenant_rls.sql"
WP8_SQL="${MIGRATION_DIR}/V82__tenant_result_callback_evidence.sql"
GUARD="spring-ai-rag-core/src/main/java/com/springairag/core/tenant/TenantModeGuard.java"
VERIFIER="spring-ai-rag-core/src/main/java/com/springairag/core/tenant/TenantRlsVerifier.java"
IT="spring-ai-rag-core/src/test/java/com/springairag/core/tenant/TenantRlsVerifierPostgresIntegrationTest.java"

fail() { echo "FAIL: $*" >&2; exit 1; }
pass() { echo "PASS: $*"; }

[ -f "${CATALOG}" ] || fail "缺 ${CATALOG}"
[ -f "${RLS_SQL}" ] || fail "缺 ${RLS_SQL}（WP3 V80 迁移）"
[ -f "${WP8_SQL}" ] || fail "缺 ${WP8_SQL}（WP8 V82 证据表迁移）"
[ -f "${GUARD}" ] || fail "缺 ${GUARD}"
[ -f "${VERIFIER}" ] || fail "缺 ${VERIFIER}"
[ -f "${IT}" ] || fail "缺 ${IT}（负向启动集成测试）"

# 0) guard 装配契约：STRICT 必须委托 verifier；SINGLE 必须校验凭据。
grep -q "TenantMode.STRICT" "${GUARD}" || fail "guard 缺 STRICT 分支"
grep -q "rlsVerifier.verify()" "${GUARD}" || fail "guard 未委托 verifier"
grep -q "tenant_id <> 'default'" "${GUARD}" || fail "guard 缺 SINGLE 非 default 凭据校验"

# 1) V80 及后续迁移（V81+）的 RLS 表清单与 catalog 的 TENANT_PRIVATE 双向一致（不写死张数与版本号）。
python3 - "${CATALOG}" "${MIGRATION_DIR}" <<'PY' || fail "RLS 表清单与 catalog 不一致"
import pathlib, re, sys

cat = pathlib.Path(sys.argv[1]).read_text(encoding="utf-8")
mig_dir = pathlib.Path(sys.argv[2])

priv = {
    ('spring_ai_chat_memory' if n.upper() == 'SPRING_AI_CHAT_MEMORY' else n.lower())
    for n, o in re.findall(r'entry\("([^"]+)",\s*TableOwnership\.(\w+)', cat)
    if o == 'TENANT_PRIVATE'
}

v80_tables = set()
post_v80_tables = set()
for sql_file in sorted(mig_dir.glob("V*__*.sql")):
    ver_m = re.match(r"V(\d+)__", sql_file.name)
    if not ver_m:
        continue
    ver = int(ver_m.group(1))
    if ver < 80:
        continue
    sql = sql_file.read_text(encoding="utf-8")
    if "ENABLE ROW LEVEL SECURITY" not in sql:
        continue
    found = set()
    # 形式 A：PL/pgSQL 批量数组（V80 / V82 / V90）
    for arr_m in re.finditer(r'tables\s+TEXT\[\]\s*:=\s*ARRAY\[(.*?)\];', sql, re.S | re.I):
        if "ENABLE ROW LEVEL SECURITY" in sql and "FORCE ROW LEVEL SECURITY" in sql and "tenant_isolation" in sql:
            for item in re.findall(r"'([a-zA-Z0-9_]+)'", arr_m.group(1)):
                found.add(item.lower())
    # 形式 B：单表显式声明（V91 / V92 及后续迁移）
    enabled = {m.lower() for m in re.findall(r'ALTER\s+TABLE\s+([a-zA-Z0-9_]+)\s+ENABLE\s+ROW\s+LEVEL\s+SECURITY', sql, re.I)}
    forced = {m.lower() for m in re.findall(r'ALTER\s+TABLE\s+([a-zA-Z0-9_]+)\s+FORCE\s+ROW\s+LEVEL\s+SECURITY', sql, re.I)}
    policied = {m.lower() for m in re.findall(r'CREATE\s+POLICY\s+tenant_isolation\s+ON\s+([a-zA-Z0-9_]+)', sql, re.I)}
    found |= (enabled & forced & policied)

    if ver == 80:
        v80_tables |= found
    else:
        post_v80_tables |= found

all_rls = v80_tables | post_v80_tables
assert all_rls <= priv, f"RLS 迁移清单含非 TENANT_PRIVATE 表：{sorted(all_rls - priv)}"
assert priv == all_rls, (
    f"catalog 与 V80+后续迁移 RLS 覆盖不一致：未覆盖={sorted(priv - all_rls)} "
    f"幽灵={sorted(all_rls - priv)}")
print(f"catalog TENANT_PRIVATE={len(priv)}，V80 清单={len(v80_tables)}，V81+ 新增={len(post_v80_tables)}，一致")
PY
pass "V80 与后续迁移 RLS 表清单与 catalog 双向一致"

# 2) policy 命名 + GUC 绑定 + 拒绝恒真。
grep -q "CREATE POLICY tenant_isolation" "${RLS_SQL}" || fail "缺 tenant_isolation policy"
grep -q "current_setting('app.current_tenant_id', true)" "${RLS_SQL}" \
  || fail "policy 未绑定 app.current_tenant_id GUC"
grep -q "isPermissivePolicy" "${VERIFIER}" || fail "verifier 缺恒真表达式语义校验"
pass "policy 命名/GUC 绑定/恒真拒绝门禁齐全"

# 3) 凭据表带 tenant_id 且不得启用 RLS。
for t in rag_api_key rag_api_principal rag_api_key_rotation rag_api_provisioning_operation; do
  grep -q "ALTER TABLE ${t}" "${RLS_SQL}" || fail "V80 缺 ${t} 的 tenant_id 绑定列"
done
grep -q "凭据表 % 不得启用 RLS" "${RLS_SQL}" || fail "V80 缺凭据表无 RLS 断言"
grep -q "CREDENTIAL.*无 RLS" "${CATALOG}" || fail "catalog 未声明 CREDENTIAL 无 RLS"
pass "凭据表绑定列 + 无 RLS 契约齐全"

# 4) 负向用例存在性（WP3 5 类 + SINGLE 凭据 + WP11 函数体/trigger 2 类）。
for method in strictBaselinePasses permissivePolicyIsRejected bypassRlsRoleIsRejected \
              missingRlsTableIsRejected permissivePlatformRoleIsRejected \
              singleModeWithNonDefaultCredentialsIsRejected \
              triggerFunctionBodyBreakIsRejected missingImmutableTriggerIsRejected; do
  grep -q "${method}" "${IT}" || fail "集成测试缺负向用例 ${method}"
done
pass "WP3 5 类 STRICT + SINGLE 凭据 + WP11 函数体/trigger 负向用例齐全"

# 5) 静态 SQL 门禁：所有写入 TENANT_PRIVATE 表的 INSERT 必须显式包含 tenant_id 列（防 STRICT RLS WITH CHECK 违例）。
python3 - "${CATALOG}" "spring-ai-rag-core/src/main/java" <<'PY' || fail "存在写入 TENANT_PRIVATE 表但遗漏 tenant_id 列的 INSERT"
import pathlib, re, sys

cat = pathlib.Path(sys.argv[1]).read_text(encoding="utf-8")
src_root = pathlib.Path(sys.argv[2])
priv = {
    ('spring_ai_chat_memory' if n.upper() == 'SPRING_AI_CHAT_MEMORY' else n.lower())
    for n, o in re.findall(r'entry\("([^"]+)",\s*TableOwnership\.(\w+)', cat)
    if o == 'TENANT_PRIVATE'
}

def strip_java_comments(source: str) -> str:
    def repl(match: re.Match) -> str:
        s = match.group(0)
        if s.startswith(('"', "'")):
            return s
        return re.sub(r'[^\n]', ' ', s)
    pattern = re.compile(
        r'"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\'|/\*[\s\S]*?\*/|//[^\n]*',
        re.S,
    )
    return pattern.sub(repl, source)

insert_with_cols = re.compile(
    r'INSERT\s+INTO\s+(?:[a-zA-Z0-9_]+\.)?([a-zA-Z0-9_]+)\s*\(([^)]*)\)',
    re.I | re.S,
)
insert_without_cols = re.compile(
    r'INSERT\s+INTO\s+(?:[a-zA-Z0-9_]+\.)?([a-zA-Z0-9_]+)\s+VALUES\b',
    re.I,
)
tenant_col = re.compile(r'\btenant_id\b', re.I)

violations = []
for java_file in sorted(src_root.rglob("*.java")):
    cleaned = strip_java_comments(java_file.read_text(encoding="utf-8"))
    for m in insert_with_cols.finditer(cleaned):
        tbl = m.group(1).lower()
        cols = m.group(2)
        if tbl in priv and not tenant_col.search(cols):
            line = cleaned[:m.start()].count('\n') + 1
            violations.append(f"{java_file}:{line} -> {tbl} (missing tenant_id)")
    for m in insert_without_cols.finditer(cleaned):
        tbl = m.group(1).lower()
        if tbl in priv:
            line = cleaned[:m.start()].count('\n') + 1
            violations.append(f"{java_file}:{line} -> {tbl} (columnless INSERT VALUES)")

if violations:
    print("发现遗漏 tenant_id 的 TENANT_PRIVATE INSERT：", file=sys.stderr)
    for v in violations:
        print("  " + v, file=sys.stderr)
    sys.exit(1)
print(f"扫描 {len(priv)} 张 TENANT_PRIVATE 表：0 处遗漏 tenant_id 的 INSERT")
PY
pass "所有 TENANT_PRIVATE 表 INSERT 均显式携带 tenant_id"

# 6) 真实 PG 演练（可选）。
if [[ "${1:-}" == "--pg" ]]; then
  echo "== 真实 PG 负向集成测试（Testcontainers，需 Docker） =="
  mvn -o -pl spring-ai-rag-core test \
      -Dtest=TenantRlsVerifierPostgresIntegrationTest \
      -Dtenant-rls.it.enabled=true -q
  pass "真实 PG 负向集成测试通过"
fi

echo "ALL RLS GATES PASSED"
