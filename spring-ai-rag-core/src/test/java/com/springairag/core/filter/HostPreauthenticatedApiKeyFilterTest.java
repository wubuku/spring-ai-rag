package com.springairag.core.filter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@DisplayName("通用 host pre-auth seam：可信宿主认证放行，凭据链路零回归")
class HostPreauthenticatedApiKeyFilterTest {

    @Test
    @DisplayName("宿主标记存在时无需 API Key 直接放行")
    void hostPreauthenticatedRequestPasses() throws Exception {
        ApiKeyAuthFilter filter = new ApiKeyAuthFilter("static-key", true);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/rag/search");
        request.setAttribute(ApiKeyAuthFilter.HOST_PREAUTHENTICATED_ATTRIBUTE, Boolean.TRUE);
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertNotNull(chain.getRequest());
        assertEquals(Boolean.FALSE,
                request.getAttribute(ApiKeyAuthFilter.AUTHENTICATION_REQUIRED_ATTRIBUTE));
    }

    @Test
    @DisplayName("标记缺失时仍按既有规则拒绝无凭据请求")
    void unmarkedRequestStillRequiresApiKey() throws Exception {
        ApiKeyAuthFilter filter = new ApiKeyAuthFilter("static-key", true);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/rag/search");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(401, response.getStatus());
        assertNull(chain.getRequest());
        assertEquals(Boolean.TRUE,
                request.getAttribute(ApiKeyAuthFilter.AUTHENTICATION_REQUIRED_ATTRIBUTE));
    }

    @Test
    @DisplayName("标记缺失但携带合法静态 Key 时照常通行")
    void apiKeyChannelUnaffected() throws Exception {
        ApiKeyAuthFilter filter = new ApiKeyAuthFilter("static-key", true);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/rag/search");
        request.addHeader("X-API-Key", "static-key");
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertNotNull(chain.getRequest());
        assertEquals(ApiKeyAuthFilter.PRINCIPAL_LEGACY_STATIC,
                request.getAttribute(ApiKeyAuthFilter.AUTHENTICATED_PRINCIPAL_TYPE));
    }
}
