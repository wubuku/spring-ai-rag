package com.springairag.starter.sso;

import com.springairag.core.entity.ApiKeyRole;
import com.springairag.core.security.AuthenticatedApiPrincipal;
import com.springairag.core.tenant.PrincipalTenantResolver;
import com.springairag.core.tenant.SingleTenantResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("组合委托式 TenantResolver：SSO 优先，API/MCP 凭据无回归")
class OidcSessionTenantResolverTest {

    private static AuthenticatedApiPrincipal principal(String type, String tenantId,
                                                       String tenantStatus) {
        return new AuthenticatedApiPrincipal(
                "p1", "c1", 1, type, ApiKeyRole.NORMAL, "*",
                LocalDateTime.now().plusHours(1), 1, 60,
                List.of("rag:read", "rag:write"), tenantId, tenantStatus);
    }

    @Test
    @DisplayName("STRICT：SSO 主体解析绑定租户")
    void strictSsoPrincipalResolvesTenant() {
        OidcSessionTenantResolver resolver =
                new OidcSessionTenantResolver(new PrincipalTenantResolver(), true);
        Optional<String> result = resolver.resolveTenantId(
                principal(OidcSessionTenantResolver.PRINCIPAL_TYPE, "tenant-a", "ACTIVE"));
        assertEquals(Optional.of("tenant-a"), result);
    }

    @Test
    @DisplayName("STRICT：SSO 主体租户非 ACTIVE / 空租户 fail-closed")
    void strictSsoPrincipalFailsClosed() {
        OidcSessionTenantResolver resolver =
                new OidcSessionTenantResolver(new PrincipalTenantResolver(), true);
        assertTrue(resolver.resolveTenantId(principal(
                OidcSessionTenantResolver.PRINCIPAL_TYPE, "tenant-a", "SUSPENDED")).isEmpty());
        assertTrue(resolver.resolveTenantId(principal(
                OidcSessionTenantResolver.PRINCIPAL_TYPE, "", "ACTIVE")).isEmpty());
        assertTrue(resolver.resolveTenantId(principal(
                OidcSessionTenantResolver.PRINCIPAL_TYPE, null, "ACTIVE")).isEmpty());
    }

    @Test
    @DisplayName("无 SSO 主体时委托既有解析器（API/MCP 凭据零回归）")
    void delegatesWhenNoSsoPrincipal() {
        OidcSessionTenantResolver strict =
                new OidcSessionTenantResolver(new PrincipalTenantResolver(), true);
        assertEquals(Optional.of("tenant-b"), strict.resolveTenantId(
                principal("DATABASE_API_KEY", "tenant-b", "ACTIVE")));
        assertTrue(strict.resolveTenantId(principal(
                "DATABASE_API_KEY", "tenant-b", "DISABLED")).isEmpty());
        assertTrue(strict.resolveTenantId(null).isEmpty());

        OidcSessionTenantResolver single =
                new OidcSessionTenantResolver(new SingleTenantResolver(), false);
        assertEquals(Optional.of("default"), single.resolveTenantId(null));
        assertEquals(Optional.of("default"), single.resolveTenantId(
                principal("LEGACY_STATIC", "anything", "ACTIVE")));
    }
}
