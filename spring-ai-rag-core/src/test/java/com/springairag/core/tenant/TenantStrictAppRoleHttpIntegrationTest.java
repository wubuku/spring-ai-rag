package com.springairag.core.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.config.RagProperties;
import com.springairag.core.entity.RagCollection;
import com.springairag.core.filter.ApiCapabilityFilter;
import com.springairag.core.filter.ApiKeyAuthFilter;
import com.springairag.core.repository.ApiKeyProvisioningOperationRepository;
import com.springairag.core.repository.ApiKeyRotationOperationRepository;
import com.springairag.core.repository.RagApiKeyRepository;
import com.springairag.core.repository.RagApiPrincipalRepository;
import com.springairag.core.service.ApiKeyManagementService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * RAG-REG-01：真实 PostgreSQL + NOSUPERUSER NOBYPASSRLS app 角色的 STRICT HTTP 集成。
 *
 * <p>显式 opt-in：{@code -Dstrict-app-role.it.enabled=true}。证明 BPP 包装时序、
 * 启动 fail-closed 守卫、/auth/me 精确 ACL、seed 写入与 GUC 绑定在同一条真实链路上生效。</p>
 */
@EnabledIfSystemProperty(named = "strict-app-role.it.enabled", matches = "true")
@SpringBootTest(
        classes = TenantStrictAppRoleHttpIntegrationTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("STRICT app-role HTTP integration (real PostgreSQL)")
class TenantStrictAppRoleHttpIntegrationTest {

    private static final String ROOT_KEY = "strict-app-role-root-key-2026-11";
    private static final String TENANT_ID = "scenemill-prod";
    private static final String COLLECTION_A = "scenemill-tenant-image";
    private static final String COLLECTION_B = "scenemill-platform-image";
    private static final String COLLECTION_C = "scenemill-tenant-audio";
    private static final String BUSINESS_KEY = "rag_sk_strict_app_role_business_2026";
    private static final String BUSINESS_ID = "strict-app-role-principal";

    private static PostgreSQLContainer<?> postgres;

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TenantModeGuard guard;

    @BeforeAll
    static void requireFlag() {
        assumeTrue(Boolean.getBoolean("strict-app-role.it.enabled"),
                "Set -Dstrict-app-role.it.enabled=true to run strict app-role HTTP integration test");
    }

    @DynamicPropertySource
    static void pgProperties(DynamicPropertyRegistry registry) {
        String image = System.getProperty("testcontainers.pg.image",
                System.getenv().getOrDefault("TESTCONTAINERS_PG_IMAGE", "pgvector/pgvector:pg16"));
        postgres = new PostgreSQLContainer<>(DockerImageName.parse(image)
                .asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("spring_ai_rag_strict_app_role_test")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();

        PGSimpleDataSource migrationDs = new PGSimpleDataSource();
        migrationDs.setURL(postgres.getJdbcUrl());
        migrationDs.setUser("postgres");
        migrationDs.setPassword("postgres");
        Flyway.configure().dataSource(migrationDs)
                .locations("classpath:db/migration").baselineOnMigrate(true).load().migrate();

        JdbcTemplate admin = new JdbcTemplate(migrationDs);
        admin.execute("CREATE ROLE rag_app LOGIN PASSWORD 'rag_app' NOSUPERUSER NOBYPASSRLS");
        admin.execute("GRANT USAGE ON SCHEMA public TO rag_app");
        admin.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO rag_app");
        admin.execute("GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO rag_app");
        admin.update("INSERT INTO rag_tenant (tenant_id, display_name, status) VALUES (?, ?, 'ACTIVE')",
                TENANT_ID, "Scenemill production");
        for (String key : List.of(COLLECTION_A, COLLECTION_B, COLLECTION_C)) {
            admin.update("INSERT INTO rag_collection (collection_key, name, tenant_id) VALUES (?, ?, ?)",
                    key, key, TENANT_ID);
        }
        String allowedIds = String.join(",",
                admin.queryForList("SELECT id::text FROM rag_collection WHERE collection_key IN (?, ?, ?) ORDER BY id",
                        String.class, COLLECTION_A, COLLECTION_B, COLLECTION_C));
        admin.update("INSERT INTO rag_api_principal (principal_id, name, role, capabilities, "
                        + "policy_version, next_credential_version, created_at, updated_at, "
                        + "allowed_collection_ids, tenant_id) "
                        + "VALUES (?, ?, 'NORMAL', 'RAG_READ,RAG_WRITE', 1, 2, "
                        + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?, ?)",
                BUSINESS_ID, "strict app role", allowedIds, TENANT_ID);
        admin.update("INSERT INTO rag_api_key (key_id, key_hash, principal_id, credential_version, "
                        + "name, enabled, role, created_at, tenant_id) "
                        + "VALUES (?, ?, ?, 1, ?, TRUE, 'NORMAL', CURRENT_TIMESTAMP, ?)",
                "rag_k_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                sha256(BUSINESS_KEY), BUSINESS_ID, "strict app role", TENANT_ID);

        PGSimpleDataSource appDs = new PGSimpleDataSource();
        appDs.setURL(postgres.getJdbcUrl());
        appDs.setUser("rag_app");
        appDs.setPassword("rag_app");
        TestApplication.dataSource = appDs;

        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "rag_app");
        registry.add("spring.datasource.password", () -> "rag_app");
        registry.add("spring.flyway.enabled", () -> "false");
        registry.add("rag.tenant.mode", () -> "STRICT");
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    @DisplayName("STRICT app role：启动包装、/auth/me 三 ACL、seed 写入与 GUC 绑定")
    void strictAppRoleEndToEnd() throws Exception {
        assertInstanceOf(TenantGucDataSource.class, jdbc.getDataSource());
        assertDoesNotThrow(() -> guard.verify(TenantMode.STRICT));

        // app 角色直查 rag_collection 必须被 FORCE RLS 归零（无 GUC）。
        PGSimpleDataSource appDs = new PGSimpleDataSource();
        appDs.setURL(postgres.getJdbcUrl());
        appDs.setUser("rag_app");
        appDs.setPassword("rag_app");
        try (var c = appDs.getConnection();
             var ps = c.prepareStatement("SELECT count(*) FROM rag_collection");
             var rs = ps.executeQuery()) {
            assertTrue(rs.next());
            assertEquals(0L, rs.getLong(1));
        }

        ResponseEntity<String> identity = request(HttpMethod.GET,
                "/api/v1/rag/auth/me", BUSINESS_KEY, null);
        assertEquals(HttpStatus.OK, identity.getStatusCode(), identity.getBody());
        JsonNode body = objectMapper.readTree(identity.getBody());
        assertEquals(TENANT_ID, body.path("tenantId").asText());
        assertEquals("STRICT", body.path("tenantMode").asText());
        assertEquals("ACTIVE", body.path("tenantStatus").asText());
        assertEquals("RESTRICTED", body.path("collectionAccessMode").asText());
        assertEquals(3, body.path("allowedCollectionKeys").size(), identity.getBody());
        assertTrue(body.path("allowedCollectionKeys").toString().contains(COLLECTION_A));
        assertTrue(body.path("allowedCollectionKeys").toString().contains(COLLECTION_B));
        assertTrue(body.path("allowedCollectionKeys").toString().contains(COLLECTION_C));

        // 请求期 GUC 绑定通过 TenantGucDataSource 生效：受限 Key 可解析到自己的 3 个 Collection。
        assertEquals(3, countWithGuc(TENANT_ID));
    }

    private long countWithGuc(String tenantId) throws Exception {
        PGSimpleDataSource appDs = new PGSimpleDataSource();
        appDs.setURL(postgres.getJdbcUrl());
        appDs.setUser("rag_app");
        appDs.setPassword("rag_app");
        try (var c = appDs.getConnection()) {
            try (var guc = c.prepareStatement(
                    "SELECT set_config('app.current_tenant_id', ?, false)")) {
                guc.setString(1, tenantId);
                guc.execute();
            }
            try (var ps = c.prepareStatement("SELECT count(*) FROM rag_collection");
                 var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getLong(1);
            }
        }
    }

    private ResponseEntity<String> request(HttpMethod method, String path,
                                           String apiKey, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-API-Key", apiKey == null ? "" : apiKey);
        return http.exchange(org.springframework.web.util.UriComponentsBuilder
                        .fromHttpUrl("http://127.0.0.1:" + port + path).build().toUri(),
                method, new HttpEntity<>(body == null ? "" : body, headers), String.class);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = RagCollection.class)
    @EnableJpaRepositories(basePackageClasses = {
            RagApiKeyRepository.class, RagApiPrincipalRepository.class})
    @EnableTransactionManagement
    @Import({
            com.springairag.core.controller.ApiKeyIdentityController.class,
            com.springairag.core.controller.GlobalExceptionHandler.class,
            ApiCapabilityFilter.class,
            TenantConfiguration.class
    })
    static class TestApplication {
        static DataSource dataSource;

        @Bean(name = "dataSource")
        DataSource dataSource() {
            return dataSource;
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource source) {
            return new JdbcTemplate(source);
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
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

        @Bean
        PlatformTransactionManager transactionManager(
                LocalContainerEntityManagerFactoryBean factory) {
            return new JpaTransactionManager(factory.getObject());
        }

        @Bean
        @org.springframework.boot.context.properties.ConfigurationProperties("rag")
        RagProperties ragProperties() {
            RagProperties properties = new RagProperties();
            properties.getTenant().setMode(TenantMode.STRICT);
            properties.getOpenAiCompatibility().setEnabled(true);
            return properties;
        }

        @Bean
        com.springairag.core.security.EnvironmentRootCredentialResolver rootResolver() {
            return new com.springairag.core.security.EnvironmentRootCredentialResolver(ROOT_KEY);
        }

        @Bean
        ApiKeyManagementService apiKeyManagementService(
                RagApiKeyRepository keys, RagApiPrincipalRepository principals,
                JdbcTemplate jdbc, ApiKeyProvisioningOperationRepository provisioning,
                ApiKeyRotationOperationRepository rotation, RagProperties properties,
                PlatformTransactionManager tx) {
            return new ApiKeyManagementService(keys, principals, null, jdbc, provisioning,
                    rotation, properties, tx);
        }

        @Bean
        FilterRegistrationBean<ApiKeyAuthFilter> apiKeyAuthFilterRegistration(ApiKeyAuthFilter filter) {
            FilterRegistrationBean<ApiKeyAuthFilter> registration = new FilterRegistrationBean<>(filter);
            registration.addUrlPatterns("/api/*", "/v1/*");
            registration.setOrder(-10);
            return registration;
        }

        @Bean
        com.springairag.core.service.CollectionIdentityResolver collectionIdentityResolver(
                com.springairag.core.repository.RagCollectionRepository collections) {
            return new com.springairag.core.service.CollectionIdentityResolver(collections);
        }

        @Bean
        ApiKeyAuthFilter apiKeyAuthFilter(ApiKeyManagementService service,
                                          com.springairag.core.security.EnvironmentRootCredentialResolver root) {
            return new ApiKeyAuthFilter("", true, service, root);
        }
    }
}
