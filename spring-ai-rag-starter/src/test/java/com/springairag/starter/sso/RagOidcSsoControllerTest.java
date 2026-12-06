package com.springairag.starter.sso;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("OIDC BFF 控制器：/api/auth/sso 别名与探测语义")
class RagOidcSsoControllerTest {

    @Mock
    private RagOidcSsoService service;

    private RagOidcProperties properties;
    private RagOidcSsoController controller;

    @BeforeEach
    void setUp() {
        properties = new RagOidcProperties();
        controller = new RagOidcSsoController(properties, service);
    }

    @Test
    @DisplayName("未登录探测返回 200 且 authenticated=false（不抛 401）")
    void sessionProbeIsAnonymousFriendly() {
        when(service.currentSession(any(), any())).thenThrow(
                new RagOidcSsoService.SsoException(
                        401, "SESSION_INVALID", "SSO 会话不存在、过期或已吊销"));

        ResponseEntity<?> response = controller.session(
                new MockHttpServletRequest("GET", "/api/auth/sso/session"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(Map.of("sso_enabled", true, "authenticated", false), response.getBody());
    }

    @Test
    @DisplayName("已登录探测带主体、租户与 CSRF token")
    @SuppressWarnings("unchecked")
    void sessionProbeReturnsSession() {
        when(service.currentSession(any(), any())).thenReturn(
                new RagOidcSsoService.SessionView(
                        "user-1", "tenant-a", List.of("NORMAL"),
                        List.of("tenant-a", "tenant-b"), "csrf-token"));

        MockHttpServletRequest request = new MockHttpServletRequest(
                "GET", "/api/auth/sso/session");
        request.setCookies(
                new jakarta.servlet.http.Cookie("rag_session", "session-id"),
                new jakarta.servlet.http.Cookie("rag_csrf", "csrf-token"));
        ResponseEntity<?> response = controller.session(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        Map<String, Object> body = (Map<String, Object>) response.getBody();
        assertEquals(true, body.get("sso_enabled"));
        assertEquals(true, body.get("authenticated"));
        assertEquals("user-1", body.get("subject"));
        assertEquals("tenant-a", body.get("tenantId"));
        assertEquals(List.of("tenant-a", "tenant-b"), body.get("availableTenants"));
        assertEquals("csrf-token", body.get("csrfToken"));
    }

    @Test
    @DisplayName("登录端点签发 HttpOnly state Cookie 并 302 跳转 IdP")
    void loginSetsStateCookieAndRedirects() {
        when(service.beginLogin()).thenReturn(new RagOidcSsoService.LoginRedirect(
                "https://idp.example.com/authorize?code_challenge_method=S256", "signed-state"));

        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        ResponseEntity<Void> response = controller.login(servletResponse);

        assertEquals(HttpStatus.FOUND, response.getStatusCode());
        assertEquals("https://idp.example.com/authorize?code_challenge_method=S256",
                response.getHeaders().getFirst("Location"));
        String cookie = servletResponse.getHeader("Set-Cookie");
        assertTrue(cookie.contains("rag_sso_state="));
        assertTrue(cookie.contains("HttpOnly"));
        assertFalse(cookie.contains("Secure"), "默认 HTTP 部署不强制 Secure");
    }
}
