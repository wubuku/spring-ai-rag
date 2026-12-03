package com.springairag.core.tenant;

import com.springairag.api.dto.ApiKeyCreateRequest;
import com.springairag.api.dto.ApiKeyCreatedResponse;
import com.springairag.api.dto.ApiPrincipalPolicyUpdateRequest;
import com.springairag.api.enums.ErrorCode;
import com.springairag.core.config.RagProperties;
import com.springairag.core.controller.ApiKeyController;
import com.springairag.core.entity.ApiKeyRole;
import com.springairag.core.exception.RagException;
import com.springairag.core.filter.ApiKeyAuthFilter;
import com.springairag.core.repository.ApiKeyProvisioningOperationRepository;
import com.springairag.core.repository.ApiKeyRotationOperationRepository;
import com.springairag.core.repository.RagApiKeyRepository;
import com.springairag.core.repository.RagApiPrincipalRepository;
import com.springairag.core.security.AuthenticatedApiPrincipal;
import com.springairag.core.security.EnvironmentRootCredentialResolver;
import com.springairag.core.security.ProvisioningOwnerResolver;
import com.springairag.core.service.ApiKeyManagementService;
import jakarta.persistence.EntityManagerFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 多租户生产 MVP WP2：真实 PostgreSQL 上的 CREDENTIAL 隔离与防枚举验证。
 *
 * <p>该表族无 RLS，因此所有跨租户防线必须在 Service/Controller 层显式生效。
 * 本套件用真实 Flyway schema 验证这些防线不是单元测试里的假设。</p>
 */
@EnabledIfSystemProperty(named = "tenant-admin-api-key.it.enabled", matches = "true")
@DisplayName("Tenant admin API key isolation (real PostgreSQL)")
class TenantAdminApiKeyIsolationPostgresIntegrationTest {

    private static PostgreSQLContainer<?> postgres;
    private static DataSource dataSource;
    private static AnnotationConfigApplicationContext context;

    private JdbcTemplate jdbc;
    private ApiKeyManagementService service;
    private ApiKeyController controller;
    private ApiKeyCreatedResponse t1Admin;
    private ApiKeyCreatedResponse t1Normal;
    private ApiKeyCreatedResponse t2Admin;
    private ApiKeyCreatedResponse t2Normal;

    @BeforeAll
    static void startDatabase() {
        assumeTrue(Boolean.getBoolean("tenant-admin-api-key.it.enabled"),
                "Set -Dtenant-admin-api-key.it.enabled=true to run this test");
        try {
            assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                    "Docker is unavailable for PostgreSQL integration tests");
        } catch (RuntimeException unavailable) {
            assumeTrue(false, "Docker is unavailable: " + unavailable.getMessage());
        }
        String image = System.getProperty("testcontainers.pg.image",
                System.getenv().getOrDefault(
                        "TESTCONTAINERS_PG_IMAGE", "pgvector/pgvector:pg16"));
        postgres = new PostgreSQLContainer<>(DockerImageName.parse(image)
                .asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("tenant_admin_api_keys")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();
        dataSource = dataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        TestConfiguration.dataSource = dataSource;
        context = new AnnotationConfigApplicationContext(TestConfiguration.class);
    }

    @AfterAll
    static void stopDatabase() {
        if (context != null) {
            context.close();
        }
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void migrateAndSeedTenants() {
        flyway().clean();
        flyway().migrate();
        jdbc = context.getBean(JdbcTemplate.class);
        service = context.getBean(ApiKeyManagementService.class);
        controller = context.getBean(ApiKeyController.class);
        insertTenant("t1");
        insertTenant("t2");
        t1Admin = service.issueKeyForTenant(
                "t1", request("t1 admin"), ApiKeyRole.ADMIN, true);
        t1Normal = service.issueKeyForTenant("t1", request("t1 user"), true);
        t2Admin = service.issueKeyForTenant(
                "t2", request("t2 admin"), ApiKeyRole.ADMIN, true);
        t2Normal = service.issueKeyForTenant("t2", request("t2 user"), true);
    }

    @Test
    @DisplayName("1-2 list 严格隔离；3 跨租户 policy/revoke/rotate/rotation 一致 404")
    void listAndMutationAreTenantScopedWithEnumerationResistance() {
        assertEquals(List.of("t1"), service.listPrincipalsForTenant("t1").stream()
                .map(p -> p.getTenantId()).distinct().toList());
        assertEquals(2, service.listPrincipalsForTenant("t1").size());
        assertEquals(2, service.listKeysForTenant("t1").size());
        assertTrue(service.listKeysForTenant("t1").stream()
                .allMatch(key -> "t1".equals(key.getTenantId())));
        assertEquals(0, service.listKeysForTenant("t1").stream()
                .filter(key -> "t2".equals(key.getTenantId())).count());

        ApiPrincipalPolicyUpdateRequest policy = policy("stolen");
        RagException policyError = assertThrows(RagException.class, () ->
                service.updatePolicyForTenant("t1", t2Normal.getPrincipalId(),
                        policy, null));
        assertEquals(HttpStatus.NOT_FOUND.value(), policyError.getHttpStatus());
        RagException revokeError = assertThrows(RagException.class, () ->
                service.revokeKeyForTenant(
                        "t1", t1Admin.getPrincipalId(), t2Normal.getKeyId()));
        assertEquals(HttpStatus.NOT_FOUND.value(), revokeError.getHttpStatus());
        RagException rotateError = assertThrows(RagException.class,
                () -> service.rotateKeyForTenant("t1", t2Normal.getKeyId()));
        assertEquals(HttpStatus.NOT_FOUND.value(), rotateError.getHttpStatus());
        RagException adminRotateError = assertThrows(RagException.class,
                () -> service.rotateKeyForTenant("t1", t1Admin.getKeyId()));
        assertEquals(HttpStatus.FORBIDDEN.value(), adminRotateError.getHttpStatus());
        assertNotNull(service.authenticate(t1Admin.getRawKey()));

        AuthenticatedApiPrincipal admin = service.authenticate(t1Admin.getRawKey());
        RagException rotationError = assertThrows(RagException.class,
                () -> service.prepareRotationForTenant(
                        "t1", t2Normal.getKeyId(), 120,
                        "z".repeat(64), admin));
        assertEquals(HttpStatus.NOT_FOUND.value(), rotationError.getHttpStatus());
    }

    @Test
    @DisplayName("4 TENANT_ADMIN 新建强制 NORMAL；幂等创建显式绑定租户")
    void tenantAdminCreationCannotElevateAndIdempotencyKeepsTenant() {
        ApiKeyCreateRequest elevate = request("forbidden admin");
        IllegalArgumentException adminError = assertThrows(
                IllegalArgumentException.class, () -> service.generateIdempotentKeyForTenant(
                        "t1", elevate, ApiKeyRole.ADMIN, "tenant-admin:" + t1Admin.getPrincipalId(),
                        "e".repeat(64), true));
        assertTrue(adminError.getMessage().contains("ADMIN"));

        ApiKeyCreatedResponse direct = service.issueKeyForTenant(
                "t1", elevate, ApiKeyRole.NORMAL, true);
        assertEquals(ApiKeyRole.NORMAL, principalRole(direct.getPrincipalId()));

        String idempotencyHash = "f".repeat(64);
        ApiKeyCreateRequest idempotentRequest = request("idempotent");
        ApiKeyManagementService.ProvisioningResult created =
                service.generateIdempotentKeyForTenant(
                        "t2", idempotentRequest, ApiKeyRole.NORMAL,
                        "tenant-admin:" + t2Admin.getPrincipalId(), idempotencyHash, true);
        assertEquals("t2", jdbc.queryForObject(
                "SELECT tenant_id FROM rag_api_principal WHERE principal_id=?",
                String.class, created.response().getPrincipalId()));
        assertEquals("t2", jdbc.queryForObject(
                "SELECT tenant_id FROM rag_api_key WHERE key_id=?",
                String.class, created.response().getKeyId()));
        ApiKeyManagementService.ProvisioningResult replay =
                service.generateIdempotentKeyForTenant(
                        "t2", idempotentRequest, ApiKeyRole.NORMAL,
                        "tenant-admin:" + t2Admin.getPrincipalId(), idempotencyHash, true);
        assertTrue(replay.replay());
        assertEquals(created.response().getPrincipalId(),
                replay.response().getPrincipalId());
    }

    @Test
    @DisplayName("5 禁自删；6 禁删最后 ADMIN；guard 精确递减")
    void tenantAdminRevocationSafetyIsEnforced() {
        RagException selfError = assertThrows(RagException.class, () ->
                service.revokeKeyForTenant(
                        "t1", t1Admin.getPrincipalId(), t1Admin.getKeyId()));
        assertEquals(HttpStatus.CONFLICT.value(), selfError.getHttpStatus());
        Integer guardBefore = adminGuardCount();
        RagException lastAdminError = assertThrows(RagException.class, () ->
                service.revokeKeyForTenant(
                        "t1", t1Normal.getPrincipalId(), t1Admin.getKeyId()));
        assertEquals(HttpStatus.CONFLICT.value(), lastAdminError.getHttpStatus());
        assertEquals(guardBefore, adminGuardCount());
        assertNotNull(service.authenticate(t1Admin.getRawKey()));

        assertTrue(service.revokeKeyForTenant(
                "t1", t1Admin.getPrincipalId(), t1Normal.getKeyId()));
        assertNull(service.authenticate(t1Normal.getRawKey()));
    }

    @Test
    @DisplayName("7 NORMAL 管理面 403；TENANT_ADMIN staged rotation 可完成")
    void normalRequestsAreDeniedAndTenantStagedRotationWorks() {
        MockHttpServletRequest normalRequest = requestWithCaller(
                service.authenticate(t1Normal.getRawKey()));
        ResponseEntity<?> normalList = controller.listKeys(normalRequest);
        assertEquals(HttpStatus.FORBIDDEN, normalList.getStatusCode());
        ResponseEntity<?> normalOperatorLike = controller.listPrincipals(normalRequest);
        assertEquals(HttpStatus.FORBIDDEN, normalOperatorLike.getStatusCode());

        AuthenticatedApiPrincipal admin = service.authenticate(t1Admin.getRawKey());
        ApiKeyManagementService.RotationResult prepared =
                service.prepareRotationForTenant(
                        "t1", t1Normal.getKeyId(), 120, "1".repeat(64), admin);
        assertFalse(prepared.replay());
        assertNotNull(prepared.response().getRawKey());
        assertEquals(ApiKeyRole.NORMAL, principalRole(prepared.response().getPrincipalId()));
        assertNotNull(service.getRotationForTenant(
                "t1", prepared.response().getRotationId(), admin));
        assertEquals("COMPLETED", service.completeRotationForTenant(
                "t1", prepared.response().getRotationId(), admin).getStatus());
        assertNull(service.authenticate(t1Normal.getRawKey()));
        assertNotNull(service.authenticate(prepared.response().getRawKey()));

        RagException stolen = assertThrows(RagException.class, () ->
                service.getRotationForTenant(
                        "t2", prepared.response().getRotationId(),
                        service.authenticate(t2Admin.getRawKey())));
        assertEquals(HttpStatus.NOT_FOUND.value(), stolen.getHttpStatus());
    }

    @Test
    @DisplayName("租户管理员 policy 只作用于本租户且不能新建 ADMIN")
    void tenantPolicyUpdateStaysScoped() {
        ApiPrincipalPolicyUpdateRequest update = policy("scoped name");
        var response = service.updatePolicyForTenant(
                "t1", t1Normal.getPrincipalId(), update, null);
        assertEquals("scoped name", response.getName());
        assertEquals("scoped name", jdbc.queryForObject(
                "SELECT name FROM rag_api_principal WHERE principal_id=?",
                String.class, t1Normal.getPrincipalId()));
        assertEquals("t2 user", jdbc.queryForObject(
                "SELECT name FROM rag_api_principal WHERE principal_id=?",
                String.class, t2Normal.getPrincipalId()));
    }

    @Test
    @DisplayName("租户管理员轮换 ADMIN 经 Controller 统一返回 403，且跨租户仍为 404")
    void tenantAdminCannotRotateAdminThroughController() {
        MockHttpServletRequest adminRequest = requestWithCaller(
                service.authenticate(t1Admin.getRawKey()));

        RagException ownAdminError = assertThrows(RagException.class,
                () -> controller.rotateKey(t1Admin.getKeyId(), adminRequest));
        assertEquals(HttpStatus.FORBIDDEN.value(), ownAdminError.getHttpStatus());
        assertEquals(ErrorCode.FORBIDDEN, ownAdminError.getErrorCodeEnum());
        assertNotNull(service.authenticate(t1Admin.getRawKey()));

        RagException crossTenantError = assertThrows(RagException.class,
                () -> controller.rotateKey(t2Normal.getKeyId(), adminRequest));
        assertEquals(HttpStatus.NOT_FOUND.value(), crossTenantError.getHttpStatus());
        assertEquals(ErrorCode.NOT_FOUND, crossTenantError.getErrorCodeEnum());
    }

    @Test
    @DisplayName("租户管理员分阶段轮换 ADMIN 同样 403；跨租户仍为 404")
    void tenantAdminCannotStageRotateAdminThroughController() {
        MockHttpServletRequest adminRequest = requestWithCaller(
                service.authenticate(t1Admin.getRawKey()));
        String idempotencyKey = "a".repeat(64);

        RagException ownAdminError = assertThrows(RagException.class,
                () -> controller.prepareRotation(
                        t1Admin.getKeyId(),
                        null,
                        idempotencyKey,
                        adminRequest));
        assertEquals(HttpStatus.FORBIDDEN.value(), ownAdminError.getHttpStatus());
        assertEquals(ErrorCode.FORBIDDEN, ownAdminError.getErrorCodeEnum());
        assertNotNull(service.authenticate(t1Admin.getRawKey()));

        RagException crossTenantError = assertThrows(RagException.class,
                () -> controller.prepareRotation(
                        t2Normal.getKeyId(),
                        null,
                        idempotencyKey,
                        adminRequest));
        assertEquals(HttpStatus.NOT_FOUND.value(), crossTenantError.getHttpStatus());
        assertEquals(ErrorCode.NOT_FOUND, crossTenantError.getErrorCodeEnum());
    }

    @Test
    @DisplayName("运营方预创建的 ADMIN rotation 生命周期对租户管理员 403")
    void tenantAdminCannotManageOperatorCreatedAdminRotation() {
        AuthenticatedApiPrincipal caller = service.authenticate(t1Admin.getRawKey());
        ApiKeyManagementService.RotationResult operatorPrepared =
                service.prepareRotation(
                        t1Admin.getKeyId(), 120, "b".repeat(64), caller, true);
        UUID rotationId = operatorPrepared.response().getRotationId();
        assertNotNull(service.authenticate(operatorPrepared.response().getRawKey()));

        RagException getError = assertThrows(RagException.class, () ->
                service.getRotationForTenant("t1", rotationId, caller));
        RagException completeError = assertThrows(RagException.class, () ->
                service.completeRotationForTenant("t1", rotationId, caller));
        RagException cancelError = assertThrows(RagException.class, () ->
                service.cancelRotationForTenant("t1", rotationId, caller));
        assertEquals(HttpStatus.FORBIDDEN.value(), getError.getHttpStatus());
        assertEquals(HttpStatus.FORBIDDEN.value(), completeError.getHttpStatus());
        assertEquals(HttpStatus.FORBIDDEN.value(), cancelError.getHttpStatus());

        assertEquals("PENDING", service.getRotation(rotationId, caller, true).getStatus());
        assertNotNull(service.authenticate(t1Admin.getRawKey()));
        assertNotNull(service.authenticate(operatorPrepared.response().getRawKey()));
    }

    private Integer adminGuardCount() {
        return jdbc.queryForObject(
                "SELECT non_revoked_admin_count FROM rag_api_admin_guard WHERE singleton=TRUE",
                Integer.class);
    }

    private ApiKeyRole principalRole(String principalId) {
        return ApiKeyRole.valueOf(jdbc.queryForObject(
                "SELECT role FROM rag_api_principal WHERE principal_id=?",
                String.class, principalId));
    }

    private ApiPrincipalPolicyUpdateRequest policy(String name) {
        ApiPrincipalPolicyUpdateRequest request = new ApiPrincipalPolicyUpdateRequest();
        request.setExpectedPolicyVersion(1L);
        request.setName(name);
        request.setExpiresAt(LocalDateTime.now().plusDays(30));
        return request;
    }

    private ApiKeyCreateRequest request(String name) {
        return new ApiKeyCreateRequest(name, LocalDateTime.now().plusDays(30));
    }

    private MockHttpServletRequest requestWithCaller(AuthenticatedApiPrincipal caller) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/rag/api-keys");
        request.setAttribute(ApiKeyAuthFilter.AUTHENTICATED_API_PRINCIPAL_ATTRIBUTE, caller);
        return request;
    }

    private void insertTenant(String tenantId) {
        jdbc.update("""
                INSERT INTO rag_tenant (tenant_id, display_name, status, created_at, updated_at)
                VALUES (?, ?, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, tenantId, tenantId.toUpperCase());
    }

    private static Flyway flyway() {
        return Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .cleanDisabled(false)
                .load();
    }

    private static DataSource dataSource(String url, String username, String password) {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(username);
        source.setPassword(password);
        return source;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableJpaRepositories(basePackageClasses = {
            RagApiKeyRepository.class,
            RagApiPrincipalRepository.class
    })
    @EnableTransactionManagement
    static class TestConfiguration {
        static DataSource dataSource;

        @Bean DataSource dataSource() { return dataSource; }

        @Bean JdbcTemplate jdbcTemplate(DataSource source) {
            return new JdbcTemplate(source);
        }

        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
            LocalContainerEntityManagerFactoryBean factory =
                    new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(source);
            factory.setPackagesToScan("com.springairag.core.entity");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of(
                    "hibernate.hbm2ddl.auto", "none",
                    "hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect"));
            return factory;
        }

        @Bean PlatformTransactionManager transactionManager(EntityManagerFactory factory) {
            return new JpaTransactionManager(factory);
        }

        @Bean ApiKeyManagementService apiKeyManagementService(
                RagApiKeyRepository credentials,
                RagApiPrincipalRepository principals,
                JdbcTemplate jdbcTemplate,
                ApiKeyProvisioningOperationRepository provisioningOperations,
                ApiKeyRotationOperationRepository rotationOperations,
                RagProperties ragProperties,
                PlatformTransactionManager transactionManager) {
            return new ApiKeyManagementService(
                    credentials, principals, null, jdbcTemplate,
                    provisioningOperations, rotationOperations, ragProperties,
                    transactionManager);
        }

        @Bean ApiKeyController apiKeyController(ApiKeyManagementService service) {
            return new ApiKeyController(
                    service,
                    new EnvironmentRootCredentialResolver(
                            "tenant-admin-isolation-root-key-with-minimum-length"),
                    null,
                    new ProvisioningOwnerResolver());
        }

        @Bean RagProperties ragProperties() {
            return new RagProperties();
        }
    }

}
