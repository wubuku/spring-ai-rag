package com.springairag.core.tenant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    private static final Pattern JAVA_TOKEN_PATTERN = Pattern.compile(
            "\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|/\\*[\\s\\S]*?\\*/|//[^\\n]*");
    private static final Pattern INSERT_WITH_COLS = Pattern.compile(
            "INSERT\\s+INTO\\s+(?:[a-zA-Z0-9_]+\\.)?([a-zA-Z0-9_]+)\\s*\\(([^)]*)\\)",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern INSERT_WITHOUT_COLS = Pattern.compile(
            "INSERT\\s+INTO\\s+(?:[a-zA-Z0-9_]+\\.)?([a-zA-Z0-9_]+)\\s+VALUES\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TENANT_ID_WORD = Pattern.compile("\\btenant_id\\b", Pattern.CASE_INSENSITIVE);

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
    void allTenantPrivateInsertsIncludeTenantIdColumn() throws IOException {
        Path srcRoot = Path.of("src/main/java");
        assertTrue(Files.isDirectory(srcRoot), "src/main/java 必须存在");
        Set<String> privateTables = TenantTableCatalog.entries().stream()
                .filter(e -> e.ownership() == TenantTableCatalog.TableOwnership.TENANT_PRIVATE)
                .map(e -> e.tableName().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        List<String> violations = new ArrayList<>();
        try (var stream = Files.walk(srcRoot)) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                String content = Files.readString(file);
                for (String finding : findMissingTenantIdInserts(content, privateTables)) {
                    violations.add(srcRoot.relativize(file) + ":" + finding);
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "发现遗漏 tenant_id 列的 TENANT_PRIVATE INSERT（STRICT 模式下会触发 RLS WITH CHECK 违例）：\n"
                        + String.join("\n", violations));
    }

    @Test
    @DisplayName("静态 INSERT 门禁负向与边界自测：拦截缺列/schema 前缀/省略列名，忽略注释")
    void staticInsertScannerCatchesViolationsAndIgnoresComments() {
        Set<String> priv = Set.of("rag_documents");

        // 1. 合法带 tenant_id 放行
        assertTrue(findMissingTenantIdInserts(
                "String sql = \"INSERT INTO rag_documents (title, tenant_id) VALUES (?, ?)\";",
                priv).isEmpty());

        // 2. 遗漏 tenant_id 必须拦截
        List<String> missing = findMissingTenantIdInserts(
                "String sql = \"INSERT INTO rag_documents (title) VALUES (?)\";",
                priv);
        assertEquals(1, missing.size());
        assertTrue(missing.get(0).contains("rag_documents"));

        // 3. 带 public. 前缀且遗漏 tenant_id 必须拦截
        List<String> schemaQualified = findMissingTenantIdInserts(
                "String sql = \"INSERT INTO public.rag_documents (title) VALUES (?)\";",
                priv);
        assertEquals(1, schemaQualified.size());

        // 4. 省略列名的 INSERT INTO tbl VALUES(...) 必须拦截
        List<String> columnless = findMissingTenantIdInserts(
                "String sql = \"INSERT INTO rag_documents VALUES (1, 'a')\";",
                priv);
        assertEquals(1, columnless.size());
        assertTrue(columnless.get(0).contains("columnless"));

        // 5. 行注释与块注释里的示例代码不得产生误报
        String commented = """
                // INSERT INTO rag_documents (title) VALUES (?)
                /* INSERT INTO public.rag_documents VALUES (1) */
                String ok = "INSERT INTO rag_documents (title, tenant_id) VALUES (?, ?)";
                """;
        assertTrue(findMissingTenantIdInserts(commented, priv).isEmpty());
    }

    static List<String> findMissingTenantIdInserts(String javaSource, Set<String> privateTables) {
        String cleaned = stripJavaCommentsPreservingLines(javaSource);
        List<String> findings = new ArrayList<>();
        Matcher withCols = INSERT_WITH_COLS.matcher(cleaned);
        while (withCols.find()) {
            String table = withCols.group(1).toLowerCase(Locale.ROOT);
            String cols = withCols.group(2);
            if (privateTables.contains(table) && !TENANT_ID_WORD.matcher(cols).find()) {
                int line = countLine(cleaned, withCols.start());
                findings.add(line + " -> " + table + " (missing tenant_id)");
            }
        }
        Matcher withoutCols = INSERT_WITHOUT_COLS.matcher(cleaned);
        while (withoutCols.find()) {
            String table = withoutCols.group(1).toLowerCase(Locale.ROOT);
            if (privateTables.contains(table)) {
                int line = countLine(cleaned, withoutCols.start());
                findings.add(line + " -> " + table + " (columnless INSERT VALUES)");
            }
        }
        return findings;
    }

    private static String stripJavaCommentsPreservingLines(String source) {
        Matcher m = JAVA_TOKEN_PATTERN.matcher(source);
        StringBuilder sb = new StringBuilder(source.length());
        while (m.find()) {
            String token = m.group();
            if (token.startsWith("\"") || token.startsWith("'")) {
                m.appendReplacement(sb, Matcher.quoteReplacement(token));
            } else {
                StringBuilder spaces = new StringBuilder(token.length());
                for (int i = 0; i < token.length(); i++) {
                    spaces.append(token.charAt(i) == '\n' ? '\n' : ' ');
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(spaces.toString()));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static int countLine(String text, int offset) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }
}
