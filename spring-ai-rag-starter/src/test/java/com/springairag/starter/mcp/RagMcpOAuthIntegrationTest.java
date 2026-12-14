package com.springairag.starter.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.dto.RetrievalResult;
import com.springairag.core.config.EmbeddingProfileModelResolver;
import com.springairag.core.mcp.McpOAuthBearerAuthenticator;
import com.springairag.core.mcp.RagMcpServerConfiguration;
import com.springairag.core.mcp.RagMcpTools;
import com.springairag.core.retrieval.HybridRetrieverService;
import com.springairag.core.retrieval.RetrievalOutcome;
import com.springairag.core.retrieval.RetrievalScope;
import com.springairag.core.service.ApiKeyManagementService;
import com.springairag.core.service.DocumentChunkingService;
import com.springairag.core.service.DocumentQueryService;
import com.springairag.core.tenant.TenantMode;
import com.springairag.starter.sso.RagMcpOAuthProtectedResourceController;
import com.springairag.starter.sso.RagOidcClient;
import com.springairag.starter.sso.RagOidcMcpBearerAuthenticator;
import com.springairag.starter.sso.RagOidcProperties;
import com.springairag.starter.sso.RagOidcSsoService;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentMatchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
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
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * MCP OAuth 2.1 Resource Server 集成测试。
 *
 * <p>真实 Streamable HTTP 出入站 + 真实过滤器/SPI/绑定查询链路；JWT 由 JCA RSA 签发，
 * JWKS 验签细节由 {@code RagOidcClientTest} 单独证明，此处 mock client 的验签入口以
 * 聚焦 aud / exp / 绑定 / 租户隔离的端到端行为。</p>
 */
@SpringBootTest(
        classes = {
                RagMcpOAuthIntegrationTest.McpOAuthApplication.class,
                RagMcpOAuthIntegrationTest.McpOAuthTestConfiguration.class
        },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.autoconfigure.exclude="
                        + "com.springairag.starter.GeneralRagAutoConfiguration,"
                        + "com.springairag.starter.sso.RagOidcAutoConfiguration,"
                        + "org.springframework.ai.model.chat.memory.repository.jdbc.autoconfigure.JdbcChatMemoryRepositoryAutoConfiguration",
                "rag.mcp.enabled=true",
                "rag.mcp.max-results=5",
                "rag.mcp.excluded-probe-limit=100",
                "rag.mcp.max-token-ttl=15m",
                "rag.sso.oidc.enabled=true",
                "rag.sso.oidc.issuer-uri=http://localhost:19001",
                "rag.sso.oidc.client-id=rag-client",
                "spring.ai.mcp.server.enabled=true",
                "spring.ai.mcp.server.protocol=STREAMABLE",
                "spring.ai.mcp.server.type=SYNC",
                "spring.ai.mcp.server.tool-callback-converter=false",
                "spring.ai.mcp.server.streamable-http.mcp-endpoint=/mcp",
                "spring.main.allow-bean-definition-overriding=true"
        })
class RagMcpOAuthIntegrationTest {

    private static final String ISSUER = "http://localhost:19001";
    private static final String SUBJECT = "mcp-alice";

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class McpOAuthApplication {
    }

    @TestConfiguration
    @Import(RagMcpServerConfiguration.class)
    static class McpOAuthTestConfiguration {

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        ApiKeyManagementService apiKeyManagementService() {
            return mock(ApiKeyManagementService.class);
        }

        @Bean
        JdbcTemplate jdbcTemplate() {
            return mock(JdbcTemplate.class);
        }

        @Bean
        EmbeddingProfileModelResolver embeddingProfileModelResolver() {
            return mock(EmbeddingProfileModelResolver.class);
        }

        @Bean
        HybridRetrieverService hybridRetrieverService() {
            return mock(HybridRetrieverService.class);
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
        RagOidcProperties ragOidcProperties() {
            RagOidcProperties properties = new RagOidcProperties();
            properties.setEnabled(true);
            properties.setIssuerUri(ISSUER);
            properties.setClientId("rag-client");
            return properties;
        }

        @Bean
        RagOidcClient ragOidcClient() {
            return mock(RagOidcClient.class);
        }

        @Bean
        RagOidcSsoService ragOidcSsoService(RagOidcProperties properties, RagOidcClient client,
                                           JdbcTemplate jdbcTemplate, ObjectMapper mapper) {
            return new RagOidcSsoService(properties, client, jdbcTemplate, mapper,
                    TenantMode.SINGLE);
        }

        @Bean
        McpOAuthBearerAuthenticator mcpOAuthBearerAuthenticator(RagOidcProperties properties,
                                                               RagOidcClient client,
                                                               RagOidcSsoService service) {
            return new RagOidcMcpBearerAuthenticator(properties, client, service);
        }

        @Bean
        RagMcpOAuthProtectedResourceController ragMcpOAuthProtectedResourceController(
                RagOidcProperties properties) {
            return new RagMcpOAuthProtectedResourceController(properties);
        }

        @Bean
        RagMcpTools ragMcpTools(ObjectMapper mapper, HybridRetrieverService retriever,
                                DocumentQueryService documents,
                                DocumentChunkingService chunking) {
            return new RagMcpTools(mapper, retriever, documents, chunking, 5, 100);
        }
    }

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private RagOidcClient ragOidcClient;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ApiKeyManagementService apiKeyManagementService;
    @Autowired
    private HybridRetrieverService hybridRetrieverService;

    @LocalServerPort
    private int port;

    private String validJwt;
    private String badAudJwt;
    private String expiredJwt;
    private String unboundJwt;
    private String longTtlJwt;
    private String boundaryJwt;
    private KeyPair keyPair;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keyPair = generator.generateKeyPair();
        long now = Instant.now().getEpochSecond();
        String resource = "http://localhost:" + port + "/mcp";
        validJwt = jwt(SUBJECT, resource, now + 600);
        badAudJwt = jwt(SUBJECT, "http://localhost:" + port + "/wrong", now + 600);
        expiredJwt = jwt(SUBJECT, resource, now - 30);
        unboundJwt = jwt("unbound-user", resource, now + 600);
        longTtlJwt = jwt(SUBJECT, resource, now + 960);
        boundaryJwt = jwt(SUBJECT, resource, now + 905);

        reset(ragOidcClient, jdbcTemplate, apiKeyManagementService, hybridRetrieverService);
        stubVerify(validJwt, claims(SUBJECT, resource, now + 600));
        when(ragOidcClient.verifyAccessToken(eq(badAudJwt), anySet())).thenThrow(
                new RagOidcClient.OidcProtocolException("invalid_audience", "aud mismatch"));
        stubVerify(expiredJwt, claims(SUBJECT, resource, now - 30));
        stubVerify(unboundJwt, claims("unbound-user", resource, now + 600));
        stubVerify(longTtlJwt, claims(SUBJECT, resource, now + 960));
        stubVerify(boundaryJwt, claims(SUBJECT, resource, now + 905));

        doAnswer(invocation -> {
            if ("mcp-alice".equals(invocation.getArgument(3))) {
                return List.of(new RagOidcSsoService.Binding(
                        "mcp-oauth-tenant", "NORMAL", "[]"));
            }
            return List.of();
        }).when(jdbcTemplate).query(anyString(), ArgumentMatchers.<RowMapper<Object>>any(),
                any(), any());
        when(jdbcTemplate.queryForObject(anyString(), eq(Boolean.class),
                eq("mcp-oauth-tenant"))).thenReturn(true);

        when(hybridRetrieverService.searchInScopeDetailed(
                any(), any(), nullable(List.class), anyInt(), any(), any(),
                nullable(Boolean.class)))
                .thenAnswer(invocation -> outcome(
                        List.of(hit("oauth-doc", 42L, 0.9, "oauth scoped snippet"))));
        when(hybridRetrieverService.searchInScopeDetailed(
                any(), any(), nullable(List.class), anyInt(), any(), any()))
                .thenAnswer(invocation -> outcome(
                        List.of(hit("oauth-doc", 42L, 0.9, "oauth scoped snippet"))));
    }

    @Test
    void protectedResourceMetadataIsPublicAndRfc9728Shaped() {
        ResponseEntity<Map> response = restTemplate.getForEntity(
                "/.well-known/oauth-protected-resource", Map.class);
        assertEquals(200, response.getStatusCode().value());
        Map<?, ?> body = response.getBody();
        assertNotNull(body);
        assertEquals("http://localhost:" + port + "/mcp", body.get("resource"));
        assertEquals(List.of(ISSUER), body.get("authorization_servers"));
        assertEquals(List.of("header"), body.get("bearer_methods_supported"));
        assertEquals(List.of("openid", "profile", "email"), body.get("scopes_supported"));

        ResponseEntity<Map> mcpSuffix = restTemplate.getForEntity(
                "/.well-known/oauth-protected-resource/mcp", Map.class);
        assertEquals(200, mcpSuffix.getStatusCode().value());
        assertEquals(body.get("resource"), mcpSuffix.getBody().get("resource"));
    }

    @Test
    void anonymousMcpReturns401WithResourceMetadataChallenge() {
        ResponseEntity<String> response = exchange(null, initializeRequest(), null);
        assertEquals(401, response.getStatusCode().value());
        assertEquals("Bearer resource_metadata=\"http://localhost:" + port
                        + "/.well-known/oauth-protected-resource\"",
                response.getHeaders().getFirst("WWW-Authenticate"));
        verifyNoInteractions(apiKeyManagementService);
    }

    @Test
    void validRsaJwtCallsMcpToolsInsideBoundTenant() {
        ResponseEntity<String> initialize = exchange(validJwt, initializeRequest(), null);
        assertEquals(200, initialize.getStatusCode().value(), initialize.getBody());
        String sessionId = initialize.getHeaders().getFirst("Mcp-Session-Id");
        assertNotNull(sessionId);

        ResponseEntity<String> tools = exchange(validJwt,
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":{"
                        + "\"name\":\"rag_search_knowledge\",\"arguments\":{"
                        + "\"query\":\"secret\",\"maxResults\":5}}}",
                sessionId);
        assertEquals(200, tools.getStatusCode().value(), tools.getBody());
        assertTrue(tools.getBody().contains("oauth scoped snippet"), tools.getBody());
        assertFalse(tools.getBody().contains("tenant-b snippet"), tools.getBody());
        verifyNoInteractions(apiKeyManagementService);
    }

    @Test
    void boundaryTtlWithinClockSkewIsAccepted() {
        // 15m + 5s 落在 30s 整秒取整宽限内，必须放行。
        ResponseEntity<String> response = exchange(boundaryJwt, initializeRequest(), null);
        assertEquals(200, response.getStatusCode().value(), response.getBody());
    }

    @Test
    void badAudienceExpiredUnboundAndOverlongTtlJwtAreRejected() {
        assertEquals(401, exchange(badAudJwt, initializeRequest(), null).getStatusCode().value());
        assertEquals(401, exchange(expiredJwt, initializeRequest(), null).getStatusCode().value());
        assertEquals(401, exchange(unboundJwt, initializeRequest(), null).getStatusCode().value());
        assertEquals(401, exchange(longTtlJwt, initializeRequest(), null).getStatusCode().value());
        verifyNoInteractions(apiKeyManagementService);
    }

    private void stubVerify(String jwt, JsonNode claims) {
        when(ragOidcClient.verifyAccessToken(eq(jwt), anySet())).thenReturn(claims);
    }

    private JsonNode claims(String subject, String audience, long exp) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("iss", ISSUER);
        values.put("aud", audience);
        values.put("sub", subject);
        values.put("exp", exp);
        values.put("iat", exp - 60);
        return mapper.valueToTree(values);
    }

    private ResponseEntity<String> exchange(String token, String body, String sessionId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM));
        headers.set("MCP-Protocol-Version", "2025-03-26");
        if (token != null) {
            headers.setBearerAuth(token);
        }
        if (sessionId != null) {
            headers.set("Mcp-Session-Id", sessionId);
        }
        return restTemplate.exchange("/mcp", HttpMethod.POST,
                new HttpEntity<>(body, headers), String.class);
    }

    private static String initializeRequest() {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"oauth-integration-test\",\"version\":\"1.0\"}}}";
    }

    private String jwt(String subject, String audience, long exp) throws Exception {
        String header = b64(mapper.writeValueAsBytes(Map.of(
                "alg", "RS256", "typ", "JWT", "kid", "test-key")));
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", ISSUER);
        claims.put("aud", audience);
        claims.put("sub", subject);
        claims.put("exp", exp);
        claims.put("iat", exp - 60);
        String payload = b64(mapper.writeValueAsBytes(claims));
        String signingInput = header + "." + payload;
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(keyPair.getPrivate());
        signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signingInput + "." + b64(signature.sign());
    }

    private static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static RetrievalOutcome outcome(List<RetrievalResult> results) {
        return new RetrievalOutcome(
                java.util.UUID.randomUUID(), results, "secret", List.of(),
                Map.of(), Map.of(), List.of(), null, null,
                "FOUND", null, 1, results.size());
    }

    private static RetrievalResult hit(String id, long collectionId, double score, String text) {
        RetrievalResult result = new RetrievalResult();
        result.setDocumentId(id);
        result.setCollectionId(collectionId);
        result.setScore(score);
        result.setChunkText(text);
        result.setChunkIndex(0);
        return result;
    }
}
