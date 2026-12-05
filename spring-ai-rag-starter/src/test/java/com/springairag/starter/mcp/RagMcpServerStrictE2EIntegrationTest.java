package com.springairag.starter.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.config.EmbeddingProfile;
import com.springairag.core.config.RagProperties;
import com.springairag.core.entity.ApiKeyRole;
import com.springairag.core.mcp.RagMcpTools;
import com.springairag.core.retrieval.HybridRetrieverService;
import com.springairag.core.security.ApiCapabilitySupport;
import com.springairag.core.security.AuthenticatedApiPrincipal;
import com.springairag.core.service.ApiKeyManagementService;
import com.springairag.core.service.DocumentChunkingService;
import com.springairag.core.service.DocumentQueryService;
import com.springairag.core.tenant.TenantDataSourceBeanPostProcessor;
import com.springairag.core.mcp.RagMcpServerConfiguration;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 真实 STRICT 端到端：一次性 PostgreSQL + pgvector、NOSUPERUSER NOBYPASSRLS app 角色、
 * 真实 RLS/GUC、真实 HybridRetrieverService、真实 MCP SDK Streamable HTTP 客户端。
 *
 * <p>嵌入模型在此测试内为确定性实现（固定向量），其余链路均为真实数据库与真实协议；
 * 这是显式 opt-in 用例：{@code -Dmcp.strict.e2e.enabled=true}。</p>
 */
@EnabledIfSystemProperty(named = "mcp.strict.e2e.enabled", matches = "true")
@SpringBootTest(
        classes = {
                RagMcpServerStrictE2EIntegrationTest.TestApplication.class
        },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.autoconfigure.exclude="
                        + "com.springairag.starter.GeneralRagAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration",
                "rag.mcp.enabled=true",
                "rag.mcp.max-results=10",
                "rag.mcp.excluded-probe-limit=100",
                "rag.mcp.max-token-ttl=15m",
                "rag.tenant.mode=STRICT",
                "spring.ai.mcp.server.enabled=true",
                "spring.ai.mcp.server.protocol=STREAMABLE",
                "spring.ai.mcp.server.type=SYNC",
                "spring.ai.mcp.server.tool-callback-converter=false",
                "spring.ai.mcp.server.streamable-http.mcp-endpoint=/mcp",
                "spring.main.allow-bean-definition-overriding=true"
        })
class RagMcpServerStrictE2EIntegrationTest {

    private static final String TENANT_ID = "mcp-e2e";
    private static final String TOKEN_ALLOWED = "mcp-e2e-allowed-token";
    private static final String PRINCIPAL_ALLOWED = "mcp-allowed-principal";

    private static PostgreSQLContainer<?> postgres;
    private static JdbcTemplate admin;
    private static DataSource appDataSource;
    private static EmbeddingProfile profile;
    private static long visibleCollectionId;
    private static long visibleDocumentId;

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ApiKeyManagementService apiKeyManagementService;

    @Autowired(required = false)
    private McpSyncServer mcpSyncServer;

    @org.junit.jupiter.api.AfterEach
    void closeMcpServer() {
        if (mcpSyncServer != null) {
            mcpSyncServer.close();
        }
    }

    @BeforeAll
    static void requireFlag() {
        assumeTrue(Boolean.getBoolean("mcp.strict.e2e.enabled"),
                "Set -Dmcp.strict.e2e.enabled=true to run strict MCP end-to-end test");
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        String image = System.getProperty("testcontainers.pg.image",
                System.getenv().getOrDefault("TESTCONTAINERS_PG_IMAGE", "pgvector/pgvector:pg16"));
        postgres = new PostgreSQLContainer<>(DockerImageName.parse(image)
                .asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("mcp_strict_e2e")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();

        PGSimpleDataSource migrationDs = new PGSimpleDataSource();
        migrationDs.setURL(postgres.getJdbcUrl());
        migrationDs.setUser("postgres");
        migrationDs.setPassword("postgres");
        Flyway.configure().dataSource(migrationDs)
                .locations("classpath:db/migration").baselineOnMigrate(true).load().migrate();
        admin = new JdbcTemplate(migrationDs);

        admin.execute("CREATE ROLE rag_app LOGIN PASSWORD 'rag_app' NOSUPERUSER NOBYPASSRLS");
        admin.execute("GRANT USAGE ON SCHEMA public TO rag_app");
        admin.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO rag_app");
        admin.execute("GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO rag_app");

        seedData();

        PGSimpleDataSource appDs = new PGSimpleDataSource();
        appDs.setURL(postgres.getJdbcUrl());
        appDs.setUser("rag_app");
        appDs.setPassword("rag_app");
        appDataSource = appDs;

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

    private static void seedData() {
        admin.update("INSERT INTO rag_tenant (tenant_id, display_name, status) "
                + "VALUES (?, ?, 'ACTIVE')", TENANT_ID, "MCP strict e2e");
        Long profileId = admin.queryForObject(
                "INSERT INTO rag_embedding_profiles (profile_key, provider, model_name, "
                        + "model_revision, dimensions, distance_metric, normalization, enabled) "
                        + "VALUES ('mcp-e2e-profile', 'test', 'test-model', 'v1', 1024, "
                        + "'COSINE', 'PROVIDER_DEFAULT', true) RETURNING id",
                Long.class);
        profile = new EmbeddingProfile(profileId, "mcp-e2e-profile", "test",
                "test-model", "v1", 1024, "COSINE", "PROVIDER_DEFAULT", true);

        visibleCollectionId = admin.queryForObject(
                "INSERT INTO rag_collection (collection_key, name, tenant_id) "
                        + "VALUES ('mcp-e2e-visible', 'Visible', ?) RETURNING id",
                Long.class, TENANT_ID);
        Long hiddenCollectionId = admin.queryForObject(
                "INSERT INTO rag_collection (collection_key, name, tenant_id) "
                        + "VALUES ('mcp-e2e-hidden', 'Hidden', ?) RETURNING id",
                Long.class, TENANT_ID);

        admin.update("INSERT INTO rag_api_principal (principal_id, name, role, capabilities, "
                        + "policy_version, next_credential_version, created_at, updated_at, "
                        + "allowed_collection_ids, tenant_id) "
                        + "VALUES (?, 'mcp allowed', 'NORMAL', 'RAG_READ,RAG_WRITE', 1, 2, "
                        + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?, ?)",
                PRINCIPAL_ALLOWED, String.valueOf(visibleCollectionId), TENANT_ID);
        admin.update("INSERT INTO rag_api_key (key_id, key_hash, principal_id, "
                        + "credential_version, name, enabled, role, created_at, expires_at, tenant_id) "
                        + "VALUES ('mcp-e2e-key', ?, ?, 1, 'mcp e2e', true, 'NORMAL', "
                        + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '10 minutes', ?)",
                sha256(TOKEN_ALLOWED), PRINCIPAL_ALLOWED, TENANT_ID);

        visibleDocumentId = insertDocument(visibleCollectionId, "visible-doc",
                "visible low score evidence", 0.10f, profileId);
        for (int i = 0; i < 60; i++) {
            insertDocument(hiddenCollectionId, "hidden-doc-" + i,
                    "hidden high score evidence " + i, 0.99f, profileId);
        }
    }

    private static long insertDocument(long collectionId, String title,
                                       String content, float similarity, long profileId) {
        String hash = String.format("%064x", Math.abs((title + content).hashCode()));
        Long documentId = admin.queryForObject(
                "INSERT INTO rag_documents (collection_id, title, content, content_hash, "
                        + "enabled, processing_status, tenant_id) "
                        + "VALUES (?, ?, ?, ?, true, 'COMPLETED', ?) RETURNING id",
                Long.class, collectionId, title, content, hash, TENANT_ID);
        admin.update("INSERT INTO rag_embeddings (document_id, chunk_text, chunk_index, "
                        + "embedding_1024, embedding_profile_id, tenant_id) "
                        + "VALUES (?, ?, 0, ?::vector, ?, ?)",
                documentId, content, vectorText(vector(1024, similarity)), profileId, TENANT_ID);
        admin.update("INSERT INTO rag_document_embedding_state (document_id, "
                        + "embedding_profile_id, content_hash, chunker_version, status, "
                        + "chunk_count, request_generation, tenant_id) "
                        + "VALUES (?, ?, ?, 'bounded-v3:1000:100:100:1000000:20000', "
                        + "'COMPLETED', 1, 1, ?)",
                documentId, profileId, hash, TENANT_ID);
        return documentId;
    }

    @Test
    void realStrictRetrievalOverRealMcpClientHonoursAclAndRevocation() {
        stubAuthenticateFromDatabase();

        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport
                .builder("http://localhost:" + port)
                .endpoint("/mcp")
                .customizeRequest(builder -> builder.header(
                        "Authorization", "Bearer " + TOKEN_ALLOWED))
                .build();
        try (McpSyncClient client = McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(30)).build()) {
            client.initialize();
            List<String> toolNames = client.listTools().tools().stream()
                    .map(McpSchema.Tool::name).toList();
            assertTrue(toolNames.contains("rag_search_knowledge"), toolNames.toString());
            assertTrue(toolNames.contains("rag_get_source_evidence"), toolNames.toString());
            assertFalse(toolNames.contains("searchKnowledge"),
                    "chat tools must not leak into MCP");

            Map<String, Object> allowed = callSearch(client, TOKEN_ALLOWED);
            assertEquals(1, ((List<?>) allowed.get("hits")).size(),
                    "ACL must be pushed down; hidden high-score docs must not crowd out visible");
            assertEquals(String.valueOf(visibleDocumentId),
                    ((Map<?, ?>) ((List<?>) allowed.get("hits")).getFirst()).get("documentId"));
            assertEquals(60, allowed.get("excluded_count"),
                    "real PostgreSQL probe must count excluded hidden documents");
        } finally {
            transport.closeGracefully().block(Duration.ofSeconds(5));
        }

        // 真实撤权：只改数据库 ACL，同一个令牌下一次调用必须立即 0 命中。
        admin.update("UPDATE rag_api_principal SET allowed_collection_ids = '999999', "
                + "policy_version = policy_version + 1 WHERE principal_id = ?", PRINCIPAL_ALLOWED);
        HttpClientStreamableHttpTransport revokedTransport = HttpClientStreamableHttpTransport
                .builder("http://localhost:" + port)
                .endpoint("/mcp")
                .customizeRequest(builder -> builder.header(
                        "Authorization", "Bearer " + TOKEN_ALLOWED))
                .build();
        try (McpSyncClient client = McpClient.sync(revokedTransport)
                .requestTimeout(Duration.ofSeconds(30)).build()) {
            client.initialize();
            Map<String, Object> revoked = callSearch(client, TOKEN_ALLOWED);
            assertTrue(((List<?>) revoked.get("hits")).isEmpty(),
                    "revoked caller must not retrieve any document");
            assertEquals("NO_VISIBLE_EVIDENCE", revoked.get("status"));
        } finally {
            revokedTransport.closeGracefully().block(Duration.ofSeconds(5));
        }

        // 真实租户停用：数据库状态改为 SUSPENDED 后边缘必须 403。
        admin.update("UPDATE rag_tenant SET status = 'SUSPENDED' WHERE tenant_id = ?", TENANT_ID);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM));
        headers.setBearerAuth(TOKEN_ALLOWED);
        headers.set("MCP-Protocol-Version", "2025-03-26");
        ResponseEntity<String> suspended = restTemplate.exchange(
                "/mcp", HttpMethod.POST,
                new HttpEntity<>("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
                        + "\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                        + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"1\"}}}", headers),
                String.class);
        assertEquals(403, suspended.getStatusCode().value());
    }

    private Map<String, Object> callSearch(McpSyncClient client, String token) {
        // token 已由 transport customizer 注入；此处保留参数用于失败时的诊断信息。
        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest(
                "rag_search_knowledge",
                Map.of("query", "evidence", "maxResults", 5)));
        Object structured = result.structuredContent();
        if (structured instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) map;
            return typed;
        }
        throw new AssertionError("MCP tool result has no structuredContent for " + token);
    }

    /** 真实凭据库读取：按 key_hash 查 key + principal + tenant 状态，不缓存 ACL。 */
    private void stubAuthenticateFromDatabase() {
        when(apiKeyManagementService.authenticate(anyString())).thenAnswer(invocation -> {
            String hash = sha256(invocation.getArgument(0));
            List<Map<String, Object>> rows = admin.queryForList(
                    "SELECT k.principal_id, k.tenant_id, k.role, k.credential_version, "
                            + "k.expires_at, p.allowed_collection_ids, p.policy_version, "
                            + "p.capabilities, t.status "
                            + "FROM rag_api_key k "
                            + "JOIN rag_api_principal p ON p.principal_id = k.principal_id "
                            + "AND p.tenant_id = k.tenant_id "
                            + "JOIN rag_tenant t ON t.tenant_id = k.tenant_id "
                            + "WHERE k.key_hash = ? AND k.enabled = true "
                            + "AND k.revoked_at IS NULL",
                    hash);
            if (rows.isEmpty()) {
                return null;
            }
            Map<String, Object> row = rows.getFirst();
            String capabilities = String.valueOf(row.get("capabilities"));
            List<String> caps = capabilities == null || capabilities.isBlank()
                    ? ApiCapabilitySupport.fullCapabilities()
                    : List.of(capabilities.split(","));
            return new AuthenticatedApiPrincipal(
                    String.valueOf(row.get("principal_id")),
                    "credential-" + row.get("principal_id"),
                    ((Number) row.get("credential_version")).intValue(),
                    "DATABASE_API_KEY",
                    ApiKeyRole.valueOf(String.valueOf(row.get("role"))),
                    (String) row.get("allowed_collection_ids"),
                    ((java.sql.Timestamp) row.get("expires_at")).toLocalDateTime(),
                    ((Number) row.get("policy_version")).longValue(),
                    60,
                    caps,
                    String.valueOf(row.get("tenant_id")),
                    String.valueOf(row.get("status")));
        });
    }

    private static String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static float[] vector(int dimensions, float firstValue) {
        float[] vector = new float[dimensions];
        vector[0] = firstValue;
        vector[1] = (float) Math.sqrt(Math.max(0.0, 1.0 - firstValue * firstValue));
        return vector;
    }

    private static String vectorText(float[] vector) {
        StringBuilder value = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                value.append(',');
            }
            value.append(vector[i]);
        }
        return value.append(']').toString();
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(RagMcpServerConfiguration.class)
    static class TestApplication {

        @Bean(name = "dataSource")
        DataSource dataSource() {
            return appDataSource;
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        static TenantDataSourceBeanPostProcessor tenantDataSourceBeanPostProcessor() {
            return new TenantDataSourceBeanPostProcessor();
        }

        @Bean
        @ConfigurationProperties("rag")
        RagProperties ragProperties() {
            RagProperties properties = new RagProperties();
            properties.getTenant().setMode(com.springairag.core.tenant.TenantMode.STRICT);
            properties.getRetrieval().setFulltextEnabled(false);
            properties.getRerank().setEnabled(false);
            return properties;
        }

        @Bean
        ApiKeyManagementService apiKeyManagementService() {
            return mock(ApiKeyManagementService.class);
        }

        @Bean
        DocumentQueryService documentQueryService() {
            return mock(DocumentQueryService.class);
        }

        @Bean
        DocumentChunkingService documentChunkingService() {
            return mock(DocumentChunkingService.class);
        }

        @Bean
        RagMcpTools ragMcpTools(ObjectMapper objectMapper, JdbcTemplate jdbc,
                                RagProperties properties) {
            EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
            when(embeddingModel.embed(anyString())).thenReturn(vector(1024, 1.0f));
            HybridRetrieverService retriever = new HybridRetrieverService(
                    embeddingModel, () -> profile, jdbc, properties, null, Runnable::run);
            return new RagMcpTools(objectMapper, retriever,
                    mock(DocumentQueryService.class), mock(DocumentChunkingService.class),
                    10, 100);
        }
    }
}
