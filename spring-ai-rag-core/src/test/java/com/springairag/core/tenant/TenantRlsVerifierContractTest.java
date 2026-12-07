package com.springairag.core.tenant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP3：verifier 语义契约的纯 JVM 部分（不依赖数据库）。
 *
 * <p>真实 PG 的五种负向启动用例见
 * {@code TenantRlsVerifierPostgresIntegrationTest}（opt-in）。</p>
 */
@DisplayName("TenantRlsVerifier 语义契约")
class TenantRlsVerifierContractTest {

    @Test
    @DisplayName("规范 policy 表达式必须绑定 GUC，拒绝 USING(true) / WITH CHECK(true)")
    void rejectsPermissivePolicyExpression() {
        assertTrue(TenantRlsVerifier.isPermissivePolicy("true"));
        assertTrue(TenantRlsVerifier.isPermissivePolicy("TRUE"));
        assertTrue(TenantRlsVerifier.isPermissivePolicy(" true "));
        assertFalse(TenantRlsVerifier.isPermissivePolicy(
                "tenant_id = current_setting('app.current_tenant_id', true)"));
    }

    @Test
    @DisplayName("catalog 中 TENANT_PRIVATE 表就是 RLS 覆盖清单")
    void rlsTableListComesFromCatalog() {
        List<String> tables = TenantRlsVerifier.rlsProtectedTables();
        assertFalse(tables.isEmpty());
        long privateCount = TenantTableCatalog.entries().stream()
                .filter(e -> e.ownership() == TenantTableCatalog.TableOwnership.TENANT_PRIVATE)
                .count();
        assertTrue(tables.size() == privateCount,
                "RLS 清单必须与 catalog 的 TENANT_PRIVATE 裁决一致（不写死张数）");
    }

    @Test
    @DisplayName("所有写入 TENANT_PRIVATE 表的 SQL INSERT 必须显式携带 tenant_id 列（防 STRICT RLS WITH CHECK 违例）")
    void allTenantPrivateInsertsIncludeTenantIdColumn() throws java.io.IOException {
        java.nio.file.Path srcRoot = java.nio.file.Path.of("src/main/java");
        assertTrue(java.nio.file.Files.isDirectory(srcRoot), "src/main/java 必须存在");
        java.util.Set<String> privateTables = TenantTableCatalog.entries().stream()
                .filter(e -> e.ownership() == TenantTableCatalog.TableOwnership.TENANT_PRIVATE)
                .map(e -> e.tableName().toLowerCase(java.util.Locale.ROOT))
                .collect(java.util.stream.Collectors.toSet());
        java.util.regex.Pattern insertPattern = java.util.regex.Pattern.compile(
                "INSERT\\s+INTO\\s+([a-zA-Z0-9_]+)\\s*\\(([^)]*)\\)",
                java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL);
        List<String> violations = new java.util.ArrayList<>();
        try (var stream = java.nio.file.Files.walk(srcRoot)) {
            for (java.nio.file.Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                String content = java.nio.file.Files.readString(file);
                java.util.regex.Matcher matcher = insertPattern.matcher(content);
                while (matcher.find()) {
                    String table = matcher.group(1).toLowerCase(java.util.Locale.ROOT);
                    String columns = matcher.group(2).toLowerCase(java.util.Locale.ROOT);
                    if (privateTables.contains(table) && !columns.contains("tenant_id")) {
                        int line = (int) content.substring(0, matcher.start()).chars().filter(c -> c == '\n').count() + 1;
                        violations.add(srcRoot.relativize(file) + ":" + line + " -> " + table);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "发现遗漏 tenant_id 列的 TENANT_PRIVATE INSERT（STRICT 模式下会触发 RLS WITH CHECK 违例）：\n"
                        + String.join("\n", violations));
    }
}
