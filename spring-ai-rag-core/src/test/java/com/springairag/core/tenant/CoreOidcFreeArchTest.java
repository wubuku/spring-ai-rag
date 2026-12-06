package com.springairag.core.tenant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 绝对红线：核心模块零 OIDC 依赖、零 OIDC 类污染。
 *
 * <p>宿主层 OIDC BFF 只允许出现在 starter 中，核心只保留通用 TenantResolver SPI
 * 与通用 host pre-auth seam。表名字符串（TenantTableCatalog 的迁移登记）不是
 * OIDC 类，故本测试针对文件名、类型声明、import 与依赖坐标，不对正文做粗暴子串匹配。</p>
 */
@DisplayName("核心模块 OIDC 零污染断言")
class CoreOidcFreeArchTest {

    private static final Pattern FORBIDDEN_IMPORT = Pattern.compile(
            "(?i)^\\s*import\\s+[^;]*(oidc|oauth|nimbus|springframework\\.security)[^;]*;");
    private static final Pattern FORBIDDEN_TYPE = Pattern.compile(
            "(?i)\\b(class|interface|enum|record)\\s+\\w*(oidc|oauth)\\w*\\b");

    @Test
    @DisplayName("核心源码无 OIDC 类、无 OIDC/OAuth import")
    void coreSourcesContainNoOidcTypesOrImports() throws IOException {
        Path sources = Paths.get("src", "main", "java");
        assertTrue(Files.isDirectory(sources), "应能定位 core 源码目录");
        try (Stream<Path> files = Files.walk(sources)) {
            List<Path> javaFiles = files.filter(p -> p.toString().endsWith(".java")).toList();
            assertFalse(javaFiles.isEmpty(), "扫描集合不得为空（空集合会假绿）");

            for (Path file : javaFiles) {
                assertFalse(file.getFileName().toString().toLowerCase().contains("oidc"),
                        "核心不得存在 OIDC 类文件: " + file);
                String source = Files.readString(file);
                for (String line : source.split("\\R")) {
                    // 显式白名单：McpOAuthBearerAuthenticator 是核心内定义的通用可选 SPI，
                    // 只描述契约，不引入任何 IdP / JWT 实现依赖。
                    if (line.contains("McpOAuthBearerAuthenticator")) continue;
                    assertFalse(FORBIDDEN_IMPORT.matcher(line).find(),
                            "核心不得引入 OIDC/OAuth 依赖: " + file + " -> " + line);
                    assertFalse(FORBIDDEN_TYPE.matcher(line).find(),
                            "核心不得声明 OIDC/OAuth 类型: " + file + " -> " + line);
                }
            }
        }
    }

    @Test
    @DisplayName("核心 pom 无 OIDC/OAuth/Security OAuth2 依赖")
    void corePomHasNoOidcDependencies() throws IOException {
        String pom = Files.readString(Paths.get("pom.xml"));
        String normalized = pom.toLowerCase();
        assertFalse(normalized.contains("oauth"), "core/pom.xml 不得出现 oauth 依赖");
        assertFalse(normalized.contains("oidc"), "core/pom.xml 不得出现 oidc 依赖");
        assertFalse(normalized.contains("nimbus"), "core/pom.xml 不得出现 nimbus 依赖");
    }

    @Test
    @DisplayName("核心通用 host pre-auth seam 不含任何具体认证协议概念")
    void hostPreAuthSeamRemainsProtocolNeutral() throws IOException {
        String filter = Files.readString(Paths.get(
                "src", "main", "java", "com", "springairag", "core", "filter",
                "ApiKeyAuthFilter.java"));
        assertTrue(filter.contains("HOST_PREAUTHENTICATED_ATTRIBUTE"),
                "必须保留通用 host pre-auth seam");
        assertFalse(filter.toLowerCase().contains("oidc"),
                "通用 seam 不得携带 OIDC 协议语义");
    }
}
