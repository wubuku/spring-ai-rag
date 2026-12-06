package com.springairag.starter.sso;

import com.springairag.core.security.ApiRoutePolicy;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * 宿主层 OIDC BFF HTTP 端点。
 *
 * <p>类级 {@link ApiRoutePolicy} 声明满足核心端点声明覆盖守卫；本控制器只存在于
 * starter 模块， {@code rag.sso.oidc.enabled=false} 时根本不注册。</p>
 */
@RestController
@ConditionalOnProperty(prefix = "rag.sso.oidc", name = "enabled", havingValue = "true")
@RequestMapping({"/api/sso", "/api/auth/sso"})
@ApiRoutePolicy(access = ApiRoutePolicy.Access.MANAGEMENT)
public final class RagOidcSsoController {

    private static final String STATE_COOKIE = "rag_sso_state";
    private static final String CSRF_COOKIE = "rag_csrf";
    private static final String CSRF_HEADER = "X-CSRF-Token";

    private final RagOidcProperties properties;
    private final RagOidcSsoService service;

    public RagOidcSsoController(RagOidcProperties properties, RagOidcSsoService service) {
        this.properties = properties;
        this.service = service;
    }

    /** 生成 PKCE state 并 302 到 IdP authorization endpoint。 */
    @GetMapping("/login")
    public ResponseEntity<Void> login(HttpServletResponse response) {
        RagOidcSsoService.LoginRedirect redirect = service.beginLogin();
        setCookie(response, STATE_COOKIE, redirect.stateCookieValue(),
                properties.getStateMaxAgeMinutes() * 60, true);
        return ResponseEntity.status(HttpStatus.FOUND)
                .header(HttpHeaders.LOCATION, redirect.authorizationUrl()).build();
    }

    /** 换码、验签、绑定、签发 HttpOnly 会话 Cookie 与 CSRF Cookie。 */
    @GetMapping("/callback")
    public ResponseEntity<?> callback(
            @RequestParam(value = "code", required = false) String code,
            @RequestParam(value = "error", required = false) String error,
            HttpServletRequest request, HttpServletResponse response) {
        try {
            RagOidcSsoService.CallbackResult result = service.handleCallback(
                    code, cookieValue(request, STATE_COOKIE), error);
            clearCookie(response, STATE_COOKIE);
            setCookie(response, properties.getSessionCookieName(), result.sessionId(),
                    properties.getSessionAbsoluteHours() * 3600L, true);
            setCookie(response, CSRF_COOKIE, result.csrfToken(),
                    properties.getSessionAbsoluteHours() * 3600L, false);
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header(HttpHeaders.LOCATION, result.redirectUri()).build();
        } catch (RagOidcClient.OidcProtocolException e) {
            return errorResponse(HttpStatus.BAD_REQUEST, e.errorCode(), e.getMessage());
        } catch (RagOidcSsoService.SsoException e) {
            return errorResponse(HttpStatus.valueOf(e.status()), e.errorCode(), e.getMessage());
        }
    }

    /**
     * 返回探测字段与当前主体、可用租户列表与 CSRF token。
     *
     * <p>未登录时也返回 200（{@code authenticated=false}），让 WebUI 能在启动时
     * 一次请求内同时判断开关与登录态；{@code sso_enabled=false} 的旧后端会 404，
     * WebUI 据此保持原有 API Key / 默认模式零变化。</p>
     */
    @GetMapping("/session")
    public ResponseEntity<?> session(HttpServletRequest request) {
        try {
            RagOidcSsoService.SessionView view = service.currentSession(
                    cookieValue(request, properties.getSessionCookieName()),
                    cookieValue(request, CSRF_COOKIE));
            Map<String, Object> body = new HashMap<>();
            body.put("sso_enabled", true);
            body.put("authenticated", true);
            body.put("subject", view.subject());
            body.put("tenantId", view.tenantId());
            body.put("roles", view.roles());
            body.put("availableTenants", view.availableTenants());
            body.put("csrfToken", view.csrfToken());
            return ResponseEntity.ok(body);
        } catch (RagOidcSsoService.SsoException e) {
            if (e.status() == HttpStatus.UNAUTHORIZED.value()) {
                return ResponseEntity.ok(Map.of("sso_enabled", true, "authenticated", false));
            }
            return errorResponse(HttpStatus.valueOf(e.status()), e.errorCode(), e.getMessage());
        }
    }

    /** 显式切换租户并轮换 Session ID / CSRF token。 */
    @PostMapping("/switch-tenant")
    public ResponseEntity<?> switchTenant(
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest request, HttpServletResponse response) {
        try {
            String tenantId = body == null ? null : String.valueOf(body.get("tenantId"));
            RagOidcSsoService.SwitchResult result = service.switchTenant(
                    cookieValue(request, properties.getSessionCookieName()),
                    cookieValue(request, CSRF_COOKIE), tenantId);
            setCookie(response, properties.getSessionCookieName(), result.sessionId(),
                    properties.getSessionAbsoluteHours() * 3600L, true);
            setCookie(response, CSRF_COOKIE, result.csrfToken(),
                    properties.getSessionAbsoluteHours() * 3600L, false);
            return ResponseEntity.ok(Map.of("tenantId", result.tenantId()));
        } catch (RagOidcSsoService.SsoException e) {
            return errorResponse(HttpStatus.valueOf(e.status()), e.errorCode(), e.getMessage());
        }
    }

    /** 本地登出：吊销会话并清理 Cookie，返回可选 IdP end_session_endpoint。 */
    @PostMapping("/logout")
    public ResponseEntity<?> logout(HttpServletRequest request, HttpServletResponse response) {
        try {
            RagOidcSsoService.LogoutResult result = service.logout(
                    cookieValue(request, properties.getSessionCookieName()),
                    cookieValue(request, CSRF_COOKIE));
            clearCookie(response, properties.getSessionCookieName());
            clearCookie(response, CSRF_COOKIE);
            Map<String, Object> body = new HashMap<>();
            body.put("endSessionEndpoint", result.endSessionEndpoint());
            return ResponseEntity.ok(body);
        } catch (RagOidcSsoService.SsoException e) {
            return errorResponse(HttpStatus.valueOf(e.status()), e.errorCode(), e.getMessage());
        }
    }

    /** OIDC Back-Channel Logout 1.0：application/x-www-form-urlencoded 的 logout_token。 */
    @PostMapping(value = "/backchannel-logout", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<?> backchannelLogout(
            @RequestParam(value = "logout_token", required = false) String logoutToken) {
        try {
            service.handleBackchannelLogout(logoutToken);
            return ResponseEntity.ok().build();
        } catch (RagOidcClient.OidcProtocolException e) {
            return errorResponse(HttpStatus.BAD_REQUEST, e.errorCode(), e.getMessage());
        } catch (RagOidcSsoService.SsoException e) {
            return errorResponse(HttpStatus.valueOf(e.status()), e.errorCode(), e.getMessage());
        }
    }

    /** 错误码同时写进响应体；失败分类头由核心 FailureClassResponseHeaderFilter 统一补齐。 */
    private static ResponseEntity<Map<String, String>> errorResponse(
            HttpStatus status, String error, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", error, "error_description", message == null ? "" : message));
    }

    private void setCookie(HttpServletResponse response, String name, String value,
                           long maxAgeSeconds, boolean httpOnly) {
        ResponseCookie cookie = ResponseCookie.from(name, value)
                .httpOnly(httpOnly)
                .secure(properties.isCookieSecure())
                .sameSite("Lax")
                .path("/")
                .maxAge(Duration.ofSeconds(Math.max(1, maxAgeSeconds)))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private void clearCookie(HttpServletResponse response, String name) {
        ResponseCookie cookie = ResponseCookie.from(name, "")
                .httpOnly(true).secure(properties.isCookieSecure())
                .sameSite("Lax").path("/").maxAge(Duration.ZERO).build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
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
}
