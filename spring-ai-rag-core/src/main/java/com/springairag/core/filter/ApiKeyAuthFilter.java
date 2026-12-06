package com.springairag.core.filter;

import com.springairag.api.openai.OpenAiErrorResponse;
import com.springairag.core.security.AuthenticatedApiPrincipal;
import com.springairag.core.security.EnvironmentRootCredentialResolver;
import com.springairag.core.service.ApiKeyManagementService;
import com.springairag.core.security.ApiCapabilitySupport;
import com.springairag.core.web.ApiKeyRotationHttpPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * API Key authentication filter
 *
 * <p>Checks whether the X-API-Key request header matches:
 * <ol>
 *   <li>A valid database-stored API key (new path, checked first)</li>
 *   <li>The configured static API key (legacy path, backward compatible)</li>
 * </ol>
 *
 * <p>Excluded paths (no authentication required):
 * <ul>
 *   <li>/actuator/** — health checks</li>
 *   <li>/swagger-ui/** — API documentation</li>
 *   <li>/v3/api-docs — OpenAPI specification</li>
 *   <li>/health — health check</li>
 *   <li>/error — Spring error page</li>
 * </ul>
 */
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ApiKeyAuthFilter.class);
    private static final String API_KEY_HEADER = "X-API-Key";
    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final ObjectMapper objectMapper = new ObjectMapper();

    /** Request attribute: stable principal identity after successful auth. */
    public static final String AUTHENTICATED_KEY_ATTRIBUTE = "authenticatedApiKey";

    public static final String AUTHENTICATED_CREDENTIAL_ID_ATTRIBUTE =
            "authenticatedApiCredentialId";

    public static final String AUTHENTICATED_API_PRINCIPAL_ATTRIBUTE =
            "authenticatedApiPrincipal";

    /**
     * 旧扩展兼容名称。生产过滤链不再设置 JPA entity。
     */
    @Deprecated
    public static final String AUTHENTICATED_API_KEY_ENTITY = "authenticatedApiKeyEntity";
    public static final String AUTHENTICATED_PRINCIPAL_TYPE = "authenticatedPrincipalType";
    public static final String ROOT_AUTHENTICATED_ATTRIBUTE = "environmentRootAuthenticated";
    public static final String ROOT_MODE_ACTIVE_ATTRIBUTE = "environmentRootModeActive";
    public static final String AUTHENTICATION_REQUIRED_ATTRIBUTE =
            "apiAuthenticationRequired";

    /**
     * 宿主层可信 pre-auth 标记：宿主已通过自身的可信链路（如 {@code TenantResolver} SPI
     * 桥接）完成认证时置 {@code Boolean.TRUE}，本过滤器直接放行。
     *
     * <p>这里刻意不引入任何具体认证协议语义：核心只信任「宿主已完成认证」这一事实，
     * 不认识外部身份提供者的概念；标记只能由过滤器链中更早的可信宿主组件设置。</p>
     */
    public static final String HOST_PREAUTHENTICATED_ATTRIBUTE =
            "hostPreauthenticatedPrincipal";

    public static final String PRINCIPAL_ENVIRONMENT_ROOT = "ENVIRONMENT_ROOT";
    public static final String PRINCIPAL_DATABASE_API_KEY = "DATABASE_API_KEY";
    public static final String PRINCIPAL_LEGACY_STATIC = "LEGACY_STATIC";

    private final String configuredApiKey;
    private final boolean authEnabled;
    private final ApiKeyManagementService apiKeyService;
    private final EnvironmentRootCredentialResolver rootCredentialResolver;

    /**
     * @param configuredApiKey legacy static API key from configuration (may be blank)
     * @param authEnabled      whether authentication is enabled
     * @param apiKeyService    optional API key management service (null means database keys unavailable)
     */
    public ApiKeyAuthFilter(String configuredApiKey, boolean authEnabled,
                            ApiKeyManagementService apiKeyService,
                            EnvironmentRootCredentialResolver rootCredentialResolver) {
        this.configuredApiKey = configuredApiKey;
        this.authEnabled = authEnabled;
        this.apiKeyService = apiKeyService;
        this.rootCredentialResolver = rootCredentialResolver != null
                ? rootCredentialResolver
                : new EnvironmentRootCredentialResolver("");
    }

    public ApiKeyAuthFilter(String configuredApiKey, boolean authEnabled,
                            ApiKeyManagementService apiKeyService) {
        this(configuredApiKey, authEnabled, apiKeyService,
                new EnvironmentRootCredentialResolver(""));
    }

    /** Backward-compatible constructor (no database key service). */
    public ApiKeyAuthFilter(String configuredApiKey, boolean authEnabled) {
        this(configuredApiKey, authEnabled, null);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        ApiKeyRotationHttpPolicy.mark(request, response);
        if (Boolean.TRUE.equals(request.getAttribute(HOST_PREAUTHENTICATED_ATTRIBUTE))) {
            request.setAttribute(AUTHENTICATION_REQUIRED_ATTRIBUTE, false);
            filterChain.doFilter(request, response);
            return;
        }
        boolean rootMode = rootCredentialResolver.isConfigured();
        request.setAttribute(ROOT_MODE_ACTIVE_ATTRIBUTE, rootMode);
        request.setAttribute(
                AUTHENTICATION_REQUIRED_ATTRIBUTE,
                rootMode || authEnabled);

        // 有效 root 配置自动启用 /api/** 鉴权；未配置时保留 legacy 开关语义。
        if (!rootMode && !authEnabled) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = request.getRequestURI();
        if (isExcludedPath(path, rootMode)) {
            filterChain.doFilter(request, response);
            return;
        }

        if (rootMode && request.getParameterMap().containsKey("apiKey")) {
            log.warn("Query API credential rejected in root mode: {} {}",
                    request.getMethod(), path);
            sendUnauthorized(request, response, path,
                    "Query-string API credentials are not accepted. Use Authorization: Bearer or X-API-Key.");
            return;
        }

        CredentialResult credentialResult = resolveCredential(request, rootMode);
        if (credentialResult.error() != null) {
            sendUnauthorized(request, response, path, credentialResult.error());
            return;
        }
        String requestApiKey = credentialResult.credential();

        if (requestApiKey == null || requestApiKey.isBlank()) {
            log.warn("API Key missing: {} {}", request.getMethod(), path);
            sendUnauthorized(request, response, path, rootMode
                    ? "Missing API Key. Provide Authorization: Bearer or X-API-Key header."
                    : "Missing API Key. Provide X-API-Key header or ?apiKey= query parameter.");
            return;
        }

        if (rootMode && rootCredentialResolver.matches(requestApiKey)) {
            log.debug("API Key validated (environment root): {} {}",
                    request.getMethod(), path);
            request.setAttribute(AUTHENTICATED_KEY_ATTRIBUTE,
                    EnvironmentRootCredentialResolver.PRINCIPAL_ID);
            request.setAttribute(AUTHENTICATED_PRINCIPAL_TYPE,
                    PRINCIPAL_ENVIRONMENT_ROOT);
            request.setAttribute(ROOT_AUTHENTICATED_ATTRIBUTE, true);
            filterChain.doFilter(request, response);
            return;
        }

        // 数据库 Key 在 root 模式和 legacy auth 模式下都可访问数据面。
        if (apiKeyService != null) {
            AuthenticatedApiPrincipal validatedPrincipal;
            try {
                validatedPrincipal = apiKeyService.authenticate(requestApiKey);
            } catch (DataAccessException e) {
                log.error("API credential store unavailable: {} {}",
                        request.getMethod(), path);
                sendServiceUnavailable(request, response, path);
                return;
            } catch (ApiCapabilitySupport.InvalidPersistedCapabilitiesException e) {
                log.error("API principal policy is invalid: {} {}", request.getMethod(), path);
                sendPolicyUnavailable(request, response, path);
                return;
            }
            if (validatedPrincipal != null) {
                log.debug("API credential validated (database): principalId={}, version={}, {} {}",
                        validatedPrincipal.getPrincipalId(),
                        validatedPrincipal.getCredentialVersion(),
                        request.getMethod(), path);
                request.setAttribute(AUTHENTICATED_KEY_ATTRIBUTE,
                        validatedPrincipal.getPrincipalId());
                request.setAttribute(AUTHENTICATED_CREDENTIAL_ID_ATTRIBUTE,
                        validatedPrincipal.getCredentialId());
                request.setAttribute(AUTHENTICATED_API_PRINCIPAL_ATTRIBUTE,
                        validatedPrincipal);
                request.setAttribute(AUTHENTICATED_PRINCIPAL_TYPE,
                        PRINCIPAL_DATABASE_API_KEY);
                filterChain.doFilter(request, response);
                return;
            }
        }

        // root 模式明确禁用 legacy static fallback，避免普通静态 Key 获得 root 语义。
        if (!rootMode && configuredApiKey != null && !configuredApiKey.isBlank()
                && constantTimeEquals(configuredApiKey, requestApiKey)) {
            log.debug("API Key validated (legacy): {} {}", request.getMethod(), path);
            request.setAttribute(AUTHENTICATED_KEY_ATTRIBUTE, "legacy-static");
            request.setAttribute(AUTHENTICATED_PRINCIPAL_TYPE,
                    PRINCIPAL_LEGACY_STATIC);
            filterChain.doFilter(request, response);
            return;
        }

        log.warn("API Key invalid: {} {}", request.getMethod(), path);
        sendUnauthorized(request, response, path, "Invalid API Key.");
    }

    private CredentialResult resolveCredential(HttpServletRequest request, boolean rootMode) {
        String apiKeyHeader = normalize(request.getHeader(API_KEY_HEADER));
        String authorization = normalize(request.getHeader(AUTHORIZATION_HEADER));
        String bearer = null;
        if (authorization != null) {
            if (!authorization.startsWith(BEARER_PREFIX)
                    || authorization.length() == BEARER_PREFIX.length()) {
                return new CredentialResult(null,
                        "Authorization header must use the Bearer scheme.");
            }
            String credentialPart = authorization.substring(BEARER_PREFIX.length());
            if (credentialPart.isBlank()
                    || Character.isWhitespace(credentialPart.charAt(0))) {
                // 严格只接受 "Bearer" + 单个 SP + credential。多空格/制表符等
                // 歧义形态直接拒绝，避免不同代理与解析器对同一请求给出不同身份。
                return new CredentialResult(null,
                        "Authorization Bearer credential must not contain whitespace.");
            }
            bearer = normalize(credentialPart);
            if (bearer == null) {
                return new CredentialResult(null,
                        "Authorization Bearer credential must not be blank.");
            }
        }
        if (apiKeyHeader != null && bearer != null
                && !constantTimeEquals(apiKeyHeader, bearer)) {
            return new CredentialResult(null,
                    "Conflicting API credentials were provided.");
        }
        if (apiKeyHeader != null) {
            return new CredentialResult(apiKeyHeader, null);
        }
        if (bearer != null) {
            return new CredentialResult(bearer, null);
        }
        if (!rootMode) {
            return new CredentialResult(normalize(request.getParameter("apiKey")), null);
        }
        return new CredentialResult(null, null);
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private boolean constantTimeEquals(String left, String right) {
        return MessageDigest.isEqual(
                left.getBytes(StandardCharsets.UTF_8),
                right.getBytes(StandardCharsets.UTF_8));
    }

    private boolean isExcludedPath(String path, boolean rootMode) {
        // legacy auth 模式下 cache/stats 曾经是公开端点，只整条匹配。
        List<String> legacyExact =
                rootMode ? List.of() : List.of("/api/v1/rag/cache/stats");
        return SecurityPathExclusions.isExcluded(path, legacyExact);
    }

    private void sendUnauthorized(
            HttpServletRequest request,
            HttpServletResponse response,
            String path,
            String message) throws IOException {
        FailureClassHttpSupport.apply(response, HttpStatus.UNAUTHORIZED.value(), "UNAUTHORIZED");
        if (path != null && path.startsWith("/v1/")) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write(objectMapper.writeValueAsString(
                    OpenAiErrorResponse.of(
                            message,
                            "authentication_error",
                            null,
                            "invalid_api_key")));
            return;
        }
        NativeErrorResponseWriter.write(
                objectMapper, request, response, HttpStatus.UNAUTHORIZED.value(),
                "UNAUTHORIZED", message);
    }

    private void sendServiceUnavailable(
            HttpServletRequest request,
            HttpServletResponse response,
            String path) throws IOException {
        FailureClassHttpSupport.apply(
                response, HttpStatus.SERVICE_UNAVAILABLE.value(), "CREDENTIAL_SERVICE_UNAVAILABLE");
        if (path != null && path.startsWith("/v1/")) {
            response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write(objectMapper.writeValueAsString(
                    OpenAiErrorResponse.of(
                            "API credential service is unavailable.",
                            "server_error",
                            null,
                            "credential_service_unavailable")));
            return;
        }
        NativeErrorResponseWriter.write(
                objectMapper, request, response, HttpStatus.SERVICE_UNAVAILABLE.value(),
                "CREDENTIAL_SERVICE_UNAVAILABLE", "API credential service is unavailable.");
    }

    private void sendPolicyUnavailable(
            HttpServletRequest request,
            HttpServletResponse response,
            String path) throws IOException {
        FailureClassHttpSupport.apply(
                response, HttpStatus.SERVICE_UNAVAILABLE.value(), "POLICY_SERVICE_UNAVAILABLE");
        if (path != null && path.startsWith("/v1/")) {
            response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write(objectMapper.writeValueAsString(
                    OpenAiErrorResponse.of(
                            "API principal policy is unavailable.",
                            "server_error",
                            null,
                            "policy_service_unavailable")));
            return;
        }
        NativeErrorResponseWriter.write(
                objectMapper, request, response, HttpStatus.SERVICE_UNAVAILABLE.value(),
                "POLICY_SERVICE_UNAVAILABLE", "API principal policy is unavailable.");
    }

    private record CredentialResult(String credential, String error) {
    }
}
