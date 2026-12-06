package com.springairag.core.mcp;

import com.springairag.core.security.AuthenticatedApiPrincipal;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Optional;

/**
 * MCP OAuth 2.1 Bearer JWT 可选认证 SPI。
 *
 * <p>核心只定义契约，不依赖任何具体 IdP / JWT 库。宿主层在开启 OIDC 时提供实现；
 * 未实现时 {@link McpTenantAuthFilter} 完全保持原有短时 API Key 行为。</p>
 */
public interface McpOAuthBearerAuthenticator {

    /**
     * 验证三段式 JWT Bearer token。返回 empty 表示拒绝（不再回退到 API Key 路径）。
     *
     * @param jwt     Authorization: Bearer 的原始 token
     * @param request 当前请求（用于解析 resource / origin）
     */
    Optional<AuthenticatedApiPrincipal> authenticate(String jwt, HttpServletRequest request);

    /** RFC 9728 元数据地址；empty 时由过滤器按请求 origin 推导。 */
    Optional<String> resourceMetadataUrl(HttpServletRequest request);
}
