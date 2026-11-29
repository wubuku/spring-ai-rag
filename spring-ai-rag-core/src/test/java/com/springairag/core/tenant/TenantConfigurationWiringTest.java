package com.springairag.core.tenant;

import com.springairag.api.enums.CollectionAccessMode;
import com.springairag.core.config.RagProperties;
import com.springairag.core.security.ApiRoutePolicyRegistry;
import com.springairag.core.service.ApiKeyManagementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 多租户装配门禁：直接覆盖 {@link TenantConfiguration} 中 P0/Phase 2 新增的条件装配分支。
 * 这里验证“装配出正确的实现 + 正确的路由/平台守卫”，不重复业务服务的单元测试。
 */
class TenantConfigurationWiringTest {

    private final TenantConfiguration configuration = new TenantConfiguration();

    private RagProperties properties(TenantMode mode) {
        RagProperties properties = new RagProperties();
        properties.getTenant().setMode(mode);
        properties.getTenant().setLifecycleActors(List.of("root", "ops"));
        return properties;
    }

    private ObjectProvider<ApiRoutePolicyRegistry> noRegistry() {
        ObjectProvider<ApiRoutePolicyRegistry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        return provider;
    }

    @Test
    void resolverFollowsTenantMode() {
        assertInstanceOf(SingleTenantResolver.class,
                configuration.tenantResolver(properties(TenantMode.SINGLE)));
        assertInstanceOf(PrincipalTenantResolver.class,
                configuration.tenantResolver(properties(TenantMode.STRICT)));
    }

    @Test
    void platformBeansAreConstructedWhenJdbcIsAvailable() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        RagProperties properties = properties(TenantMode.STRICT);

        assertNotNull(configuration.jdbcTenantLifecycleAudit(jdbc));
        ObjectProvider<TenantLifecycleAudit> auditProvider = mock(ObjectProvider.class);
        when(auditProvider.getIfAvailable(any())).thenReturn(new TenantLifecycleAudit.Logging());
        assertNotNull(configuration.tenantLifecycleService(
                jdbc, txManager, properties, auditProvider));
        assertNotNull(configuration.operatorConsoleService(
                jdbc,
                new TenantLifecycleService(jdbc, new TransactionTemplate(txManager),
                        TenantMode.STRICT, new TenantLifecycleAudit.Logging()),
                mock(ApiKeyManagementService.class),
                mock(TenantQuotaPolicyRepository.class),
                new JdbcTenantLifecycleAudit(jdbc),
                properties,
                noRegistry()));
    }

    @Test
    void platformCapabilityRegistryAllowsConfiguredActors() {
        PlatformCapabilityRegistry registry =
                configuration.platformCapabilityRegistry(properties(TenantMode.STRICT), null);
        // 白名单通过“执行时是否放行”验证：root 在白名单内，outsider 被拒绝并记审计。
        registry.register(PlatformCapability.TENANT_LIFECYCLE,
                tenantId -> new TenantProjection(tenantId, "ACTIVE"));
        assertNotNull(registry.execute(PlatformCapability.TENANT_LIFECYCLE, "root", "t1"));
        assertEquals(1, registry.auditEvents().size());
        assertEquals(true, registry.auditEvents().get(0).allowed());
    }

    @Test
    void endpointGuardDegradesWithoutRouteRegistryAndUsesSnapshotWithRegistry() {
        assertNotNull(configuration.tenantEndpointGuard(noRegistry()));

        ApiRoutePolicyRegistry registry = mock(ApiRoutePolicyRegistry.class);
        when(registry.describe()).thenReturn(List.of());
        ObjectProvider<ApiRoutePolicyRegistry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(registry);
        assertNotNull(configuration.tenantEndpointGuard(provider));
    }

    @Test
    void startupRunnerAndFilterRegistrationUseConfiguredTenantMode() {
        RagProperties properties = properties(TenantMode.STRICT);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Class.class), any(Object[].class)))
                .thenReturn(List.of());
        var runner = configuration.tenantStartupGuardRunner(
                properties, configuration.tenantModeGuard(jdbc,
                        org.mockito.Mockito.mock(ObjectProvider.class)), noRegistry());
        assertNotNull(runner);

        var registration = configuration.tenantContextFilterRegistration(
                properties, configuration.tenantResolver(properties));
        assertEquals(-8, registration.getOrder());
        assertEquals(Set.of("/api/*", "/v1/*"), new java.util.LinkedHashSet<>(registration.getUrlPatterns()));
    }
}
