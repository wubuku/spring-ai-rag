package com.springairag.starter.sso;

import com.springairag.core.security.AuthenticatedApiPrincipal;
import com.springairag.core.tenant.PrincipalTenantResolver;
import com.springairag.core.tenant.TenantResolver;

import java.util.Optional;

/**
 * 组合委托式租户解析器：合法 {@code rag_session} 走宿主 SSO 主体，其余请求无缝回退
 * 既有解析器，保证 API Key / MCP 凭据通道零回归。
 *
 * <p>本类实现核心 {@link TenantResolver} SPI，但不把任何 HTTP/Cookie 逻辑带进核心：
 * 过滤器先完成会话校验并把已认证 principal 写入标准请求属性，SPI 只依据 principal 判定。</p>
 */
public final class OidcSessionTenantResolver implements TenantResolver {

    /** 宿主 SSO 主体的 principalType；与 API Key 主体严格区分。 */
    public static final String PRINCIPAL_TYPE = "OIDC_SSO";

    private final TenantResolver delegate;
    private final boolean strict;

    public OidcSessionTenantResolver(TenantResolver delegate, boolean strict) {
        this.delegate = delegate;
        this.strict = strict;
    }

    @Override
    public Optional<String> resolveTenantId(AuthenticatedApiPrincipal principal) {
        if (principal != null && PRINCIPAL_TYPE.equals(principal.principalType())) {
            String tenantId = principal.getTenantId();
            if (tenantId == null || tenantId.isBlank()) {
                // 与 STRICT 铁律一致：无法安全解析即 fail-closed，不落 default。
                return Optional.empty();
            }
            if (strict && !PrincipalTenantResolver.ACTIVE_STATUS
                    .equalsIgnoreCase(principal.getTenantStatus())) {
                return Optional.empty();
            }
            return Optional.of(tenantId);
        }
        return delegate.resolveTenantId(principal);
    }
}
