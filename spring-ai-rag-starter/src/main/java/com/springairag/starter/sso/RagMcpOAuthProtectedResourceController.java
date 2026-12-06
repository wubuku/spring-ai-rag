package com.springairag.starter.sso;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * RFC 9728 Protected Resource Metadata。
 *
 * <p>两个路径均无认证要求（不在 {@code /api/*} 过滤链内），供 MCP OAuth 客户端发现
 * authorization server 与资源标识。默认资源标识为当前请求 origin + {@code /mcp}。</p>
 */
@RestController
@ConditionalOnProperty(prefix = "rag.sso.oidc", name = "enabled", havingValue = "true")
public final class RagMcpOAuthProtectedResourceController {

    private final RagOidcProperties properties;

    public RagMcpOAuthProtectedResourceController(RagOidcProperties properties) {
        this.properties = properties;
    }

    @GetMapping({
            "/.well-known/oauth-protected-resource",
            "/.well-known/oauth-protected-resource/mcp"
    })
    public Map<String, Object> metadata(HttpServletRequest request) {
        String resource = properties.getMcpResourceUri().isBlank()
                ? origin(request) + "/mcp" : properties.getMcpResourceUri();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("resource", resource);
        body.put("authorization_servers", List.of(properties.getIssuerUri()));
        body.put("bearer_methods_supported", List.of("header"));
        body.put("scopes_supported", List.of("openid", "profile", "email"));
        return body;
    }

    private static String origin(HttpServletRequest request) {
        String scheme = request.getScheme();
        String host = request.getServerName();
        int port = request.getServerPort();
        boolean defaultPort = ("http".equals(scheme) && port == 80)
                || ("https".equals(scheme) && port == 443);
        return scheme + "://" + host + (defaultPort ? "" : ":" + port);
    }
}
