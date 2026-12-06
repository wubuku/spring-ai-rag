package com.springairag.starter.sso;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.entity.ApiKeyRole;
import com.springairag.core.filter.ApiKeyAuthFilter;
import com.springairag.core.filter.FailureClassHttpSupport;
import com.springairag.core.security.ApiCapabilitySupport;
import com.springairag.core.security.AuthenticatedApiPrincipal;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

/**
 * 在核心认证过滤器之前运行（order -11）：校验 HttpOnly {@code rag_session} Cookie，
 * 写请求校验 CSRF，把已认证主体写入核心标准请求属性。
 *
 * <p>合法会话才标记宿主预认证并绕开 API Key 要求；无会话/无效会话时完全不干预，
 * 既有 API Key 与 MCP 凭据链路保持原样（双通道零回归）。</p>
 */
public final class OidcSessionAuthFilter extends OncePerRequestFilter {

    /** 必须早于 ApiKeyAuthFilter(-10)、晚于观测过滤器(-20)。 */
    public static final int ORDER = -11;

    /** 供组合 resolver / 控制器读取已校验会话。 */
    public static final String OIDC_SESSION_ATTRIBUTE = "oidcSession";

    private static final List<String> SAFE_METHODS = List.of("GET", "HEAD", "OPTIONS", "TRACE");
    private static final String CSRF_HEADER = "X-CSRF-Token";

    private final RagOidcProperties properties;
    private final RagOidcSsoService service;
    private final ObjectMapper objectMapper;

    public OidcSessionAuthFilter(RagOidcProperties properties, RagOidcSsoService service,
                                 ObjectMapper objectMapper) {
        this.properties = properties;
        this.service = service;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean publicSsoEndpoint = isPublicSsoEndpoint(path);
        String sessionCookie = cookieValue(request, properties.getSessionCookieName());

        if (sessionCookie != null && !sessionCookie.isBlank()) {
            try {
                RagOidcSsoService.SsoSession session = service.requireSession(sessionCookie);
                if (!SAFE_METHODS.contains(request.getMethod().toUpperCase())
                        && !service.csrfMatches(session, request.getHeader(CSRF_HEADER))
                        && !isBackchannelLogout(path)) {
                    sendError(response, HttpStatus.FORBIDDEN, "CSRF_MISMATCH",
                            "SSO 写请求必须携带有效 CSRF token");
                    return;
                }
                installPrincipal(request, session);
                service.touch(session.sessionIdHash());
            } catch (RagOidcSsoService.SsoException e) {
                if (publicSsoEndpoint || hasApiCredential(request)) {
                    // 公共 BFF 端点与既有凭据调用不因过期 Cookie 失败（双通道共存）。
                    filterChain.doFilter(request, response);
                    return;
                }
                sendError(response, HttpStatus.valueOf(e.status()), e.errorCode(), e.getMessage());
                return;
            }
        }

        if (publicSsoEndpoint) {
            markHostAuthenticated(request);
        }
        filterChain.doFilter(request, response);
    }

    private void installPrincipal(HttpServletRequest request,
                                  RagOidcSsoService.SsoSession session) {
        ApiKeyRole role = "ADMIN".equalsIgnoreCase(session.role())
                ? ApiKeyRole.ADMIN : ApiKeyRole.NORMAL;
        LocalDateTime expiresAt = LocalDateTime.ofInstant(
                session.absoluteExpiresAt(), ZoneId.systemDefault());
        AuthenticatedApiPrincipal principal = new AuthenticatedApiPrincipal(
                session.issuer() + "|" + session.subject(),
                session.sessionIdHash(),
                1,
                OidcSessionTenantResolver.PRINCIPAL_TYPE,
                role,
                session.aclGroupsJson(),
                expiresAt,
                1,
                null,
                ApiCapabilitySupport.fullCapabilities(),
                session.tenantId(),
                PrincipalStatus.ACTIVE);
        request.setAttribute(ApiKeyAuthFilter.AUTHENTICATED_API_PRINCIPAL_ATTRIBUTE, principal);
        request.setAttribute(ApiKeyAuthFilter.AUTHENTICATED_KEY_ATTRIBUTE, principal.principalId());
        request.setAttribute(ApiKeyAuthFilter.AUTHENTICATED_PRINCIPAL_TYPE,
                OidcSessionTenantResolver.PRINCIPAL_TYPE);
        request.setAttribute(OIDC_SESSION_ATTRIBUTE, session);
        markHostAuthenticated(request);
    }

    private static void markHostAuthenticated(HttpServletRequest request) {
        request.setAttribute(ApiKeyAuthFilter.HOST_PREAUTHENTICATED_ATTRIBUTE, Boolean.TRUE);
        request.setAttribute(ApiKeyAuthFilter.AUTHENTICATION_REQUIRED_ATTRIBUTE, Boolean.FALSE);
    }

    private static boolean isPublicSsoEndpoint(String path) {
        return "/api/sso/login".equals(path)
                || "/api/sso/callback".equals(path)
                || "/api/sso/session".equals(path)
                || "/api/sso/backchannel-logout".equals(path)
                || "/api/auth/sso/login".equals(path)
                || "/api/auth/sso/callback".equals(path)
                || "/api/auth/sso/session".equals(path)
                || "/api/auth/sso/backchannel-logout".equals(path);
    }

    private static boolean isBackchannelLogout(String path) {
        return "/api/sso/backchannel-logout".equals(path)
                || "/api/auth/sso/backchannel-logout".equals(path);
    }

    private static boolean hasApiCredential(HttpServletRequest request) {
        String key = request.getHeader("X-API-Key");
        String authorization = request.getHeader("Authorization");
        return (key != null && !key.isBlank())
                || (authorization != null && authorization.startsWith("Bearer "))
                || (request.getParameter("apiKey") != null
                    && !request.getParameter("apiKey").isBlank());
    }

    private static String cookieValue(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private void sendError(HttpServletResponse response, HttpStatus status,
                           String error, String message) throws IOException {
        FailureClassHttpSupport.apply(response, status.value(), error);
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(
                Map.of("error", error, "error_description", message == null ? "" : message)));
    }

    /** 租户状态字面量（不引入核心的 ACTIVE 常量以外的认证概念）。 */
    private static final class PrincipalStatus {
        private static final String ACTIVE = "ACTIVE";
    }
}
