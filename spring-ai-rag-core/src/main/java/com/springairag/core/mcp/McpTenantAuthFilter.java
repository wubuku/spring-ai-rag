package com.springairag.core.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.filter.ApiKeyAuthFilter;
import com.springairag.core.filter.FailureClassHttpSupport;
import com.springairag.core.filter.NativeErrorResponseWriter;
import com.springairag.core.security.ApiKeyCollectionAccess;
import com.springairag.core.security.AuthenticatedApiPrincipal;
import com.springairag.core.service.ApiKeyManagementService;
import com.springairag.core.tenant.PrincipalTenantResolver;
import com.springairag.core.tenant.TenantContext;
import com.springairag.core.tenant.TenantMode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * MCP 端点专用鉴权 filter：每次请求重新解析凭据、重新绑定租户、重新读取 ACL。
 *
 * <p>只挂在 {@code /mcp} / {@code /mcp/*}。凭据必须来自 {@code Authorization: Bearer}，
 * 不接受 query 参数、不接受工具 JSON 入参中的 tenantId；租户非 ACTIVE 时 403 止血，
 * 不返回退化后的 200 空结果。短时令牌最长有效期由 {@code rag.mcp.max-token-ttl}
 * 配置（默认 15 分钟，硬上限 60 分钟）。</p>
 */
public class McpTenantAuthFilter extends OncePerRequestFilter {

    public static final String MCP_PATH = "/mcp";
    public static final String TENANT_ID_TOOL_ARGUMENT = "tenantId";
    static final Duration DEFAULT_TOKEN_TTL = Duration.ofMinutes(15);
    static final Duration TOKEN_TTL_HARD_CAP = Duration.ofMinutes(60);
    /** JWT exp 为整秒、数据库时间精度与时钟差异的宽限，仅用于上限比较。 */
    static final Duration CLOCK_SKEW_TOLERANCE = Duration.ofSeconds(30);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final ApiKeyManagementService apiKeyService;
    private final TenantMode mode;
    private final Duration maxTokenTtl;
    private final McpOAuthBearerAuthenticator oauthAuthenticator;

    public McpTenantAuthFilter(ApiKeyManagementService apiKeyService, TenantMode mode,
                               Duration maxTokenTtl) {
        this(apiKeyService, mode, maxTokenTtl, null);
    }

    public McpTenantAuthFilter(ApiKeyManagementService apiKeyService, TenantMode mode) {
        this(apiKeyService, mode, DEFAULT_TOKEN_TTL);
    }

    /** 宿主层可选 OAuth Bearer 认证；传 null 时行为与旧版本完全一致。 */
    public McpTenantAuthFilter(ApiKeyManagementService apiKeyService, TenantMode mode,
                               Duration maxTokenTtl,
                               McpOAuthBearerAuthenticator oauthAuthenticator) {
        if (apiKeyService == null) {
            throw new IllegalArgumentException("MCP requires a database credential service");
        }
        this.apiKeyService = apiKeyService;
        this.mode = mode == null ? TenantMode.SINGLE : mode;
        this.maxTokenTtl = clampTokenTtl(maxTokenTtl);
        this.oauthAuthenticator = oauthAuthenticator;
    }

    static Duration clampTokenTtl(Duration configured) {
        if (configured == null || configured.isZero() || configured.isNegative()) {
            return DEFAULT_TOKEN_TTL;
        }
        return configured.compareTo(TOKEN_TTL_HARD_CAP) > 0
                ? TOKEN_TTL_HARD_CAP : configured;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String token = bearerCredential(request);
        if (token == null) {
            write(request, response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED",
                    "MCP requires Authorization: Bearer <short-lived scoped token>.");
            return;
        }

        AuthenticatedApiPrincipal principal;
        if (oauthAuthenticator != null && isJwt(token)) {
            // OAuth 2.1 Bearer JWT：由宿主 SPI 验签与查绑定；失败不回退到 API Key 路径。
            try {
                Optional<AuthenticatedApiPrincipal> oauthPrincipal =
                        oauthAuthenticator.authenticate(token, request);
                if (oauthPrincipal.isEmpty()) {
                    write(request, response, HttpStatus.UNAUTHORIZED,
                            "UNAUTHORIZED", "Invalid MCP Bearer token.");
                    return;
                }
                principal = oauthPrincipal.get();
            } catch (RuntimeException e) {
                write(request, response, HttpStatus.UNAUTHORIZED,
                        "UNAUTHORIZED", "Invalid MCP Bearer token.");
                return;
            }
        } else {
            try {
                // 每次调用都向凭据存储重新认证：撤权 / 轮换 / 过期立即生效，不缓存 ACL。
                principal = apiKeyService.authenticate(token);
            } catch (RuntimeException e) {
                write(request, response, HttpStatus.SERVICE_UNAVAILABLE,
                        "CREDENTIAL_SERVICE_UNAVAILABLE",
                        "MCP credential service is unavailable.");
                return;
            }
        }
        if (principal == null) {
            write(request, response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Invalid MCP credential.");
            return;
        }

        Optional<PrincipalTenantResolver.TenantDenial> denial =
                PrincipalTenantResolver.evaluateDenial(principal);
        if (denial.isPresent()) {
            write(request, response, HttpStatus.FORBIDDEN, denial.get().errorCode(), denial.get().message());
            return;
        }
        if (!hasValidShortTtl(principal)) {
            write(request, response, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED",
                    "MCP credential must be short-lived (expires within "
                            + maxTokenTtl.toMinutes() + " minutes).");
            return;
        }
        if (mode == TenantMode.STRICT
                && (principal.getTenantId() == null || principal.getTenantId().isBlank())) {
            write(request, response, HttpStatus.FORBIDDEN, "TENANT_CONTEXT_MISSING",
                    "STRICT MCP request has no server-bound tenant.");
            return;
        }

        String tenantId = principal.getTenantId() == null || principal.getTenantId().isBlank()
                ? AuthenticatedApiPrincipal.DEFAULT_TENANT_ID
                : principal.getTenantId();
        // Optional.empty() = 不受限；Optional.of(emptySet) = 受限且权限被全部撤空。
        // 两种语义必须分开保存，禁止用「白名单为空」反推是否受限。
        java.util.Optional<java.util.Set<Long>> restrictedOpt =
                ApiKeyCollectionAccess.restrictedCollectionIds(principal);
        boolean restricted = restrictedOpt.isPresent();
        List<Long> allowed = restricted
                ? List.copyOf(restrictedOpt.orElseThrow())
                : List.of();

        TenantContext previousTenant = TenantContext.current();
        if (previousTenant != null && !previousTenant.tenantId().equals(tenantId)) {
            write(request, response, HttpStatus.FORBIDDEN, "TENANT_CONTEXT_CONFLICT",
                    "MCP request tenant conflicts with the ambient tenant context.");
            return;
        }

        McpCallerContext.set(new McpCallerContext.Caller(
                tenantId,
                principal.getPrincipalId(),
                principal.getCredentialId(),
                principal.getRole() == null ? null : principal.getRole().name(),
                restricted,
                allowed,
                principal.getTenantStatus(),
                Instant.now()));
        if (previousTenant == null) {
            TenantContext.set(new TenantContext(
                    tenantId, principal.getPrincipalId(), mode));
        }
        // 让后续 service 层通过既有 ApiKeyCollectionAccess 看到同一个 principal 快照。
        request.setAttribute(
                ApiKeyAuthFilter.AUTHENTICATED_API_PRINCIPAL_ATTRIBUTE, principal);
        try {
            chain.doFilter(request, response);
        } finally {
            McpCallerContext.clear();
            if (previousTenant == null) {
                TenantContext.clear();
            } else {
                TenantContext.set(previousTenant);
            }
        }
    }

    private boolean hasValidShortTtl(AuthenticatedApiPrincipal principal) {
        LocalDateTime expiresAt = principal.getExpiresAt();
        if (expiresAt == null) {
            return false;
        }
        Instant expiry = expiresAt.atZone(ZoneOffset.UTC).toInstant();
        Instant now = Instant.now();
        // 过期判定保持严格；上限才允许整秒取整/时钟偏差宽限。
        if (!expiry.isAfter(now)) {
            return false;
        }
        return !expiry.isAfter(now.plus(maxTokenTtl).plus(CLOCK_SKEW_TOLERANCE));
    }

    /** 仅三段式且各段非空才当成 JWT；普通短时 API Key 一律走既有路径。 */
    private static boolean isJwt(String token) {
        String[] parts = token.split("\\.", -1);
        return parts.length == 3
                && !parts[0].isBlank() && !parts[1].isBlank() && !parts[2].isBlank();
    }

    private static String origin(HttpServletRequest request) {
        String scheme = request.getScheme();
        String host = request.getServerName();
        int port = request.getServerPort();
        boolean defaultPort = ("http".equals(scheme) && port == 80)
                || ("https".equals(scheme) && port == 443);
        return scheme + "://" + host + (defaultPort ? "" : ":" + port);
    }

    private String bearerCredential(HttpServletRequest request) {
        String authorization = request.getHeader("Authorization");
        if (authorization == null || authorization.isBlank()) {
            return null;
        }
        String value = authorization.trim();
        if (!value.startsWith("Bearer ")
                || value.length() == "Bearer ".length()
                || Character.isWhitespace(value.charAt("Bearer ".length()))) {
            return null;
        }
        return value.substring("Bearer ".length()).trim();
    }

    private void write(HttpServletRequest request, HttpServletResponse response,
                       HttpStatus status, String errorCode, String message) throws IOException {
        if (status == HttpStatus.UNAUTHORIZED && oauthAuthenticator != null) {
            String metadataUrl = oauthAuthenticator.resourceMetadataUrl(request)
                    .orElseGet(() -> origin(request)
                            + "/.well-known/oauth-protected-resource");
            response.setHeader("WWW-Authenticate",
                    "Bearer resource_metadata=\"" + metadataUrl + "\"");
        }
        FailureClassHttpSupport.apply(response, status.value(), errorCode);
        NativeErrorResponseWriter.write(
                OBJECT_MAPPER, request, response, status.value(), errorCode, message);
    }
}
