package com.springairag.starter.sso;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.filter.ApiKeyAuthFilter;
import com.springairag.core.security.AuthenticatedApiPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.http.Cookie;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("OidcSessionAuthFilter：合法会话走 SSO，其余双通道共存")
class OidcSessionAuthFilterTest {

    @Mock
    private RagOidcSsoService service;

    private RagOidcProperties properties;
    private OidcSessionAuthFilter filter;

    @BeforeEach
    void setUp() {
        properties = new RagOidcProperties();
        filter = new OidcSessionAuthFilter(properties, service, new ObjectMapper());
    }

    @Test
    @DisplayName("合法会话：写请求带 CSRF 时安装 principal 并标记宿主预认证")
    void validSessionInstallsPrincipal() throws Exception {
        RagOidcSsoService.SsoSession session = session();
        when(service.requireSession("session-id")).thenReturn(session);
        when(service.csrfMatches(session, "csrf-token")).thenReturn(true);

        MockHttpServletRequest request = request("POST", "/api/v1/rag/search");
        request.addHeader("X-CSRF-Token", "csrf-token");
        request.setCookies(new Cookie("rag_session", "session-id"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertNotNull(chain.getRequest());
        assertEquals(Boolean.TRUE,
                request.getAttribute(ApiKeyAuthFilter.HOST_PREAUTHENTICATED_ATTRIBUTE));
        AuthenticatedApiPrincipal principal = assertInstanceOf(AuthenticatedApiPrincipal.class,
                request.getAttribute(ApiKeyAuthFilter.AUTHENTICATED_API_PRINCIPAL_ATTRIBUTE));
        assertEquals(OidcSessionTenantResolver.PRINCIPAL_TYPE, principal.principalType());
        assertEquals("tenant-a", principal.getTenantId());
        assertEquals("ACTIVE", principal.getTenantStatus());
        assertEquals(session, request.getAttribute(OidcSessionAuthFilter.OIDC_SESSION_ATTRIBUTE));
        verify(service).touch("hash");
    }

    @Test
    @DisplayName("无 Cookie：不干预，既有 API Key 通道照常穿过")
    void noCookiePassesThrough() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/v1/rag/search");
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertNotNull(chain.getRequest());
        assertNull(request.getAttribute(ApiKeyAuthFilter.HOST_PREAUTHENTICATED_ATTRIBUTE));
        assertNull(request.getAttribute(ApiKeyAuthFilter.AUTHENTICATED_API_PRINCIPAL_ATTRIBUTE));
    }

    @Test
    @DisplayName("失效 Cookie 且无凭据：401 fail-closed；带 API Key 则无缝回退")
    void staleCookieDoesNotBreakApiKeyChannel() throws Exception {
        when(service.requireSession("stale")).thenThrow(new RagOidcSsoService.SsoException(
                401, "SESSION_INVALID", "会话已吊销"));

        MockHttpServletRequest protectedRequest = request("GET", "/api/v1/rag/search");
        protectedRequest.setCookies(new Cookie("rag_session", "stale"));
        MockHttpServletResponse forbidden = new MockHttpServletResponse();
        MockFilterChain blocked = new MockFilterChain();
        filter.doFilter(protectedRequest, forbidden, blocked);
        assertEquals(401, forbidden.getStatus());
        assertNull(blocked.getRequest());

        MockHttpServletRequest apiRequest = request("GET", "/api/v1/rag/search");
        apiRequest.setCookies(new Cookie("rag_session", "stale"));
        apiRequest.addHeader("X-API-Key", "valid-key");
        MockFilterChain passed = new MockFilterChain();
        filter.doFilter(apiRequest, new MockHttpServletResponse(), passed);
        assertNotNull(passed.getRequest());
        assertNull(apiRequest.getAttribute(ApiKeyAuthFilter.HOST_PREAUTHENTICATED_ATTRIBUTE));
    }

    @Test
    @DisplayName("写请求缺 CSRF：403；Back-Channel Logout 由 token 自身鉴权")
    void writeRequestRequiresCsrf() throws Exception {
        RagOidcSsoService.SsoSession session = session();
        when(service.requireSession("session-id")).thenReturn(session);
        when(service.csrfMatches(eq(session), any())).thenReturn(false);

        MockHttpServletRequest request = request("POST", "/api/sso/switch-tenant");
        request.setCookies(new Cookie("rag_session", "session-id"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertEquals(403, response.getStatus());
        assertTrue(response.getContentAsString().contains("CSRF_MISMATCH"));
        assertNull(chain.getRequest());

        MockHttpServletRequest logout = request("POST", "/api/sso/backchannel-logout");
        logout.setCookies(new Cookie("rag_session", "session-id"));
        MockFilterChain logoutChain = new MockFilterChain();
        filter.doFilter(logout, new MockHttpServletResponse(), logoutChain);
        assertNotNull(logoutChain.getRequest());
    }

    @Test
    @DisplayName("公共 SSO 端点无会话也标记宿主预认证（不要求 API Key）")
    void publicSsoEndpointBypassesApiKeyRequirement() throws Exception {
        for (String path : new String[]{
                "/api/sso/login", "/api/auth/sso/login", "/api/auth/sso/session"}) {
            MockHttpServletRequest request = request("GET", path);
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request, new MockHttpServletResponse(), chain);
            assertNotNull(chain.getRequest(), path);
            assertEquals(Boolean.TRUE,
                    request.getAttribute(ApiKeyAuthFilter.HOST_PREAUTHENTICATED_ATTRIBUTE), path);
            assertFalse(request.getAttribute(ApiKeyAuthFilter.AUTHENTICATION_REQUIRED_ATTRIBUTE)
                    instanceof String);
        }
    }

    private static MockHttpServletRequest request(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        return request;
    }

    private static RagOidcSsoService.SsoSession session() {
        return new RagOidcSsoService.SsoSession("hash", "https://idp.example.com",
                "user-1", "sid-1", "tenant-a", "NORMAL", "[]", "csrf-hash",
                Instant.now().plusSeconds(600), Instant.now().plusSeconds(3600));
    }
}
