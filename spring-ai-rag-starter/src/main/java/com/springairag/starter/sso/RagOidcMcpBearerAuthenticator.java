package com.springairag.starter.sso;

import com.fasterxml.jackson.databind.JsonNode;
import com.springairag.core.entity.ApiKeyRole;
import com.springairag.core.mcp.McpOAuthBearerAuthenticator;
import com.springairag.core.security.ApiCapabilitySupport;
import com.springairag.core.security.AuthenticatedApiPrincipal;
import com.springairag.core.tenant.PrincipalTenantResolver;
import jakarta.servlet.http.HttpServletRequest;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * MCP OAuth 2.1 Bearer JWT 认证（宿主层实现）。
 *
 * <p>复用 OIDC client 的 RSA JWKS 验签与身份绑定表；只接受签发给本 MCP resource 的
 * access token，不接触浏览器会话 Cookie。核心模块只看到可选 SPI，不认识任何 IdP。</p>
 */
public final class RagOidcMcpBearerAuthenticator implements McpOAuthBearerAuthenticator {

    public static final String PRINCIPAL_TYPE = "OIDC_MCP";

    private final RagOidcProperties properties;
    private final RagOidcClient client;
    private final RagOidcSsoService ssoService;

    public RagOidcMcpBearerAuthenticator(RagOidcProperties properties, RagOidcClient client,
                                         RagOidcSsoService ssoService) {
        this.properties = properties;
        this.client = client;
        this.ssoService = ssoService;
    }

    @Override
    public Optional<AuthenticatedApiPrincipal> authenticate(String jwt,
                                                            HttpServletRequest request) {
        if (jwt == null || jwt.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode claims = client.verifyAccessToken(jwt, allowedAudiences(request));
            String subject = text(claims, "sub");
            if (subject == null || subject.isBlank()) {
                return Optional.empty();
            }
            JsonNode expNode = claims.get("exp");
            if (expNode == null || !expNode.isNumber()) {
                return Optional.empty();
            }
            long exp = expNode.asLong();
            if (exp <= Instant.now().getEpochSecond()) {
                return Optional.empty();
            }

            List<RagOidcSsoService.Binding> bindings =
                    ssoService.activeBindings(properties.getIssuerUri(), subject);
            if (bindings.isEmpty()) {
                return Optional.empty();
            }
            RagOidcSsoService.Binding binding = bindings.get(0);
            if (!ssoService.isTenantActive(binding.tenantId())) {
                return Optional.empty();
            }
            ApiKeyRole role = "ADMIN".equalsIgnoreCase(binding.role())
                    ? ApiKeyRole.ADMIN : ApiKeyRole.NORMAL;
            AuthenticatedApiPrincipal principal = new AuthenticatedApiPrincipal(
                    "oidc-mcp:" + subject,
                    "oidc-mcp:" + subject,
                    1,
                    PRINCIPAL_TYPE,
                    role,
                    "",
                    LocalDateTime.ofInstant(Instant.ofEpochSecond(exp), ZoneOffset.UTC),
                    1,
                    null,
                    ApiCapabilitySupport.fullCapabilities(),
                    binding.tenantId(),
                    PrincipalTenantResolver.ACTIVE_STATUS);
            return Optional.of(principal);
        } catch (RuntimeException e) {
            // 验签失败 / aud 不匹配 / 过期 / 未绑定 / 查询失败一律 fail-closed。
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> resourceMetadataUrl(HttpServletRequest request) {
        return Optional.of(origin(request) + "/.well-known/oauth-protected-resource");
    }

    private Set<String> allowedAudiences(HttpServletRequest request) {
        Set<String> audiences = new HashSet<>();
        if (!properties.getClientId().isBlank()) {
            audiences.add(properties.getClientId());
        }
        if (!properties.getMcpResourceUri().isBlank()) {
            audiences.add(properties.getMcpResourceUri());
        }
        audiences.add(origin(request) + "/mcp");
        return audiences;
    }

    private static String origin(HttpServletRequest request) {
        String scheme = request.getScheme();
        String host = request.getServerName();
        int port = request.getServerPort();
        boolean defaultPort = ("http".equals(scheme) && port == 80)
                || ("https".equals(scheme) && port == 443);
        return scheme + "://" + host + (defaultPort ? "" : ":" + port);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }
}
