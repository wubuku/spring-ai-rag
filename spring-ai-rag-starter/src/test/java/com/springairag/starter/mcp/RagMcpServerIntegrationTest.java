package com.springairag.starter.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.dto.RetrievalResult;
import com.springairag.core.entity.ApiKeyRole;
import com.springairag.core.mcp.McpCallerContext;
import com.springairag.core.mcp.RagMcpTools;
import com.springairag.core.retrieval.HybridRetrieverService;
import com.springairag.core.retrieval.RetrievalOutcome;
import com.springairag.core.retrieval.RetrievalScope;
import com.springairag.core.security.ApiCapabilitySupport;
import com.springairag.core.security.AuthenticatedApiPrincipal;
import com.springairag.core.service.ApiKeyManagementService;
import com.springairag.core.service.DocumentChunkingService;
import com.springairag.core.service.DocumentQueryService;
import com.springairag.core.mcp.RagMcpServerConfiguration;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * MCP Server 契约与多租户负例测试。
 *
 * <p>真实 Streamable HTTP 握手与工具发现走 RANDOM_PORT；检索与主体由测试配置注入，
 * 从而可确定性地证明逐次 ACL、ACL 下推召回、excluded_count 与禁止信任 tenantId。</p>
 */
@SpringBootTest(
        classes = {
                RagMcpServerIntegrationTest.McpTestApplication.class,
                RagMcpServerIntegrationTest.McpTestConfiguration.class
        },
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.autoconfigure.exclude=com.springairag.starter.GeneralRagAutoConfiguration",
                "rag.mcp.enabled=true",
                "rag.mcp.max-results=5",
                "rag.mcp.excluded-probe-limit=100",
                "rag.mcp.max-token-ttl=15m",
                "spring.ai.mcp.server.enabled=true",
                "spring.ai.mcp.server.protocol=STREAMABLE",
                "spring.ai.mcp.server.type=SYNC",
                "spring.ai.mcp.server.tool-callback-converter=false",
                "spring.ai.mcp.server.streamable-http.mcp-endpoint=/mcp",
                "spring.main.allow-bean-definition-overriding=true"
        })
class RagMcpServerIntegrationTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class McpTestApplication {
    }

    @TestConfiguration
    @Import(RagMcpServerConfiguration.class)
    static class McpTestConfiguration {

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        ApiKeyManagementService apiKeyManagementService() {
            return mock(ApiKeyManagementService.class);
        }

        @Bean
        com.springairag.core.config.EmbeddingProfileModelResolver embeddingProfileModelResolver() {
            return mock(com.springairag.core.config.EmbeddingProfileModelResolver.class);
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
        RagMcpTools ragMcpTools(ObjectMapper mapper, HybridRetrieverService retriever,
                                DocumentQueryService documents,
                                DocumentChunkingService chunking) {
            return new RagMcpTools(mapper, retriever, documents, chunking, 5, 100);
        }
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ApiKeyManagementService apiKeyManagementService;

    @Autowired
    private HybridRetrieverService hybridRetrieverService;

    @Autowired
    private RagMcpTools ragMcpTools;

    private static final String TOKEN_A = "tenant-a-token";
    private static final String TOKEN_B = "tenant-b-token";
    private static final String TOKEN_SUSPENDED = "suspended-token";
    private static final String TOKEN_LONG_TTL = "long-ttl-token";

    @BeforeEach
    void stubCredentialsAndRetrieval() {
        when(apiKeyManagementService.authenticate(TOKEN_A)).thenReturn(
                principal("principal-a", "tenant-a", "ACTIVE", "1", 5));
        when(apiKeyManagementService.authenticate(TOKEN_B)).thenReturn(
                principal("principal-b", "tenant-b", "ACTIVE", "2", 5));
        when(apiKeyManagementService.authenticate(TOKEN_SUSPENDED)).thenReturn(
                principal("principal-s", "tenant-a", "SUSPENDED", "1", 5));
        when(apiKeyManagementService.authenticate(TOKEN_LONG_TTL)).thenReturn(
                principal("principal-l", "tenant-a", "ACTIVE", "1", 90));

        when(hybridRetrieverService.searchInScopeDetailed(
                any(), any(), nullable(List.class), anyInt(), any(), any(),
                nullable(Boolean.class)))
                .thenAnswer(invocation -> outcome(filterByScope(
                        List.of(hit("1", 1L, 0.90, "tenant-a snippet"),
                                hit("2", 2L, 0.95, "tenant-b snippet")),
                        invocation.getArgument(1))));
        when(hybridRetrieverService.searchInScopeDetailed(
                any(), any(), nullable(List.class), anyInt(), any(), any()))
                .thenAnswer(invocation -> outcome(filterByScope(
                        List.of(hit("1", 1L, 0.90, "tenant-a snippet"),
                                hit("2", 2L, 0.95, "tenant-b snippet")),
                        invocation.getArgument(1))));
    }

    @AfterEach
    void clearCaller() {
        McpCallerContext.clear();
    }

    @Test
    void streamableHttpHandshakeAndToolDiscoveryExposeOnlyCuratedTools() {
        ResponseEntity<String> initialize = exchange(TOKEN_A, initializeRequest(), null);
        assertEquals(200, initialize.getStatusCode().value(), initialize.getBody());
        String sessionId = initialize.getHeaders().getFirst("Mcp-Session-Id");
        assertNotNull(sessionId, "Streamable HTTP handshake must establish a session");
        String initBody = jsonPayload(initialize.getBody());
        assertTrue(initBody.contains("\"result\""), initBody);

        ResponseEntity<String> tools = exchange(
                TOKEN_A, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}",
                sessionId);
        assertEquals(200, tools.getStatusCode().value(), tools.getBody());
        String body = jsonPayload(tools.getBody());
        assertTrue(body.contains("rag_search_knowledge"), body);
        assertTrue(body.contains("rag_get_source_evidence"), body);
        assertFalse(body.contains("searchKnowledge"), "chat tool must not leak into MCP");
    }

    @Test
    void unauthenticatedSuspendedAndOverlongTtlAreRejectedAtEdge() {
        assertEquals(401, exchange(null, initializeRequest(), null)
                .getStatusCode().value());
        ResponseEntity<String> suspended = exchange(TOKEN_SUSPENDED, initializeRequest(), null);
        assertEquals(403, suspended.getStatusCode().value());
        assertTrue(suspended.getBody() == null
                || suspended.getBody().contains("TENANT_SUSPENDED"));
        assertEquals(401, exchange(TOKEN_LONG_TTL, initializeRequest(), null)
                .getStatusCode().value(), "TTL beyond rag.mcp.max-token-ttl must be rejected");
    }

    @Test
    void tenantACannotSeeTenantBAndExcludedCountGrowsAfterRevocation() {
        McpCallerContext.set(caller("tenant-a", "principal-a", true, List.of(1L)));
        McpSchema.CallToolResult resultA = search(Map.of("query", "secret", "maxResults", 1));
        assertFalse(resultA.isError());
        @SuppressWarnings("unchecked")
        Map<String, Object> a = (Map<String, Object>) resultA.structuredContent();
        assertEquals(1, a.get("excluded_count"));
        assertEquals(1, ((List<?>) a.get("hits")).size());
        assertEquals("1", firstHit(a).get("documentId"));

        // 撤权：当前主体仍受限，但白名单已不含 1/2，命中必须为空。
        McpCallerContext.clear();
        McpCallerContext.set(caller("tenant-a", "principal-a", true, List.of(99L)));
        McpSchema.CallToolResult revoked = search(Map.of("query", "secret", "maxResults", 1));
        @SuppressWarnings("unchecked")
        Map<String, Object> revokedBody = (Map<String, Object>) revoked.structuredContent();
        assertEquals(2, revokedBody.get("excluded_count"));
        assertTrue(((List<?>) revokedBody.get("hits")).isEmpty());
        assertEquals("NO_VISIBLE_EVIDENCE", revokedBody.get("status"));

        McpCallerContext.clear();
        McpCallerContext.set(caller("tenant-b", "principal-b", true, List.of(2L)));
        McpSchema.CallToolResult resultB = search(Map.of("query", "secret", "maxResults", 1));
        @SuppressWarnings("unchecked")
        Map<String, Object> b = (Map<String, Object>) resultB.structuredContent();
        assertEquals("2", firstHit(b).get("documentId"));
    }

    @Test
    void restrictedKeyWithAllCollectionsRevokedReturnsNoHits() {
        // 受限且权限被全部撤空：restricted=true + 空白名单，必须等价于 0 命中，
        // 绝不能因为白名单为空而被当成不限权。
        McpCallerContext.set(caller("tenant-a", "principal-a", true, List.of()));
        McpSchema.CallToolResult result = search(Map.of("query", "secret", "maxResults", 5));
        assertFalse(result.isError());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) result.structuredContent();
        assertTrue(((List<?>) body.get("hits")).isEmpty(), "empty ACL must not fall back to all collections");
        assertEquals("NO_VISIBLE_EVIDENCE", body.get("status"));
    }

    @Test
    void visibleDocumentStillRecalledWhenManyInvisibleHighScoreDocsExist() {
        List<RetrievalResult> invisible = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            invisible.add(hit("hidden-" + i, 99L, 0.95, "high-score hidden"));
        }
        RetrievalResult visible = hit("visible-1", 1L, 0.10, "low-score visible");

        when(hybridRetrieverService.searchInScopeDetailed(
                any(), any(), nullable(List.class), anyInt(), any(), any(),
                nullable(Boolean.class)))
                .thenAnswer(invocation -> {
                    RetrievalScope scope = invocation.getArgument(1);
                    if (scope.matchNone()) {
                        return outcome(List.of());
                    }
                    if (scope.collectionFilter() == RetrievalScope.CollectionFilter.SELECTED) {
                        return outcome(filterByScope(List.of(visible), scope));
                    }
                    List<RetrievalResult> pool = new ArrayList<>(invisible);
                    pool.add(visible);
                    return outcome(pool);
                });
        when(hybridRetrieverService.searchInScopeDetailed(
                any(), any(), nullable(List.class), anyInt(), any(), any()))
                .thenAnswer(invocation -> {
                    RetrievalScope scope = invocation.getArgument(1);
                    if (scope.matchNone()) {
                        return outcome(List.of());
                    }
                    if (scope.collectionFilter() == RetrievalScope.CollectionFilter.SELECTED) {
                        return outcome(filterByScope(List.of(visible), scope));
                    }
                    List<RetrievalResult> pool = new ArrayList<>(invisible);
                    pool.add(visible);
                    return outcome(pool);
                });

        McpCallerContext.set(caller("tenant-a", "principal-a", true, List.of(1L)));
        McpSchema.CallToolResult result = search(Map.of("query", "secret", "maxResults", 5));
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) result.structuredContent();
        assertEquals(1, ((List<?>) body.get("hits")).size(),
                "ACL must be pushed down so hidden docs cannot crowd out the visible hit");
        assertEquals("visible-1", firstHit(body).get("documentId"));
        assertEquals(60, body.get("excluded_count"),
                "bounded probe must still report the excluded lower bound");
    }

    @Test
    void forgedTenantIdArgumentIsRejected() {
        McpCallerContext.set(caller("tenant-a", "principal-a", true, List.of(1L)));
        McpSchema.CallToolResult result = search(Map.of(
                "query", "secret", "tenantId", "tenant-b"));
        assertTrue(result.isError());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) result.structuredContent();
        assertEquals("invalid_tool_arguments", body.get("error"));
        assertEquals("tenantId", body.get("detail"));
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
        return restTemplate.exchange(
                "/mcp", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }

    private static String initializeRequest() {
        return "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"integration-test\",\"version\":\"1.0\"}}}";
    }

    private static String jsonPayload(String body) {
        if (body == null) {
            return "";
        }
        String trimmed = body.trim();
        if (!trimmed.startsWith("{")) {
            return java.util.Arrays.stream(trimmed.split("\\R"))
                    .filter(line -> line.startsWith("data:"))
                    .map(line -> line.substring(5).trim())
                    .findFirst()
                    .orElse(trimmed);
        }
        return trimmed;
    }

    private McpSchema.CallToolResult search(Map<String, Object> arguments) {
        McpServerFeatures.SyncToolSpecification spec = ragMcpTools.specifications().getFirst();
        return spec.call().apply(null, arguments);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstHit(Map<String, Object> body) {
        return (Map<String, Object>) ((List<?>) body.get("hits")).getFirst();
    }

    private static List<RetrievalResult> filterByScope(
            List<RetrievalResult> results, RetrievalScope scope) {
        if (scope == null || scope.matchNone()) {
            return List.of();
        }
        if (scope.collectionFilter() == RetrievalScope.CollectionFilter.SELECTED) {
            return results.stream()
                    .filter(result -> scope.collectionIds().contains(result.getCollectionId()))
                    .toList();
        }
        return results;
    }

    private static RetrievalOutcome outcome(List<RetrievalResult> results) {
        return new RetrievalOutcome(
                UUID.randomUUID(), results, "secret", List.of(),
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

    private static AuthenticatedApiPrincipal principal(
            String principalId, String tenantId, String status,
            String allowedCollections, int ttlMinutes) {
        return new AuthenticatedApiPrincipal(
                principalId, "credential-" + principalId, 1, "DATABASE_API_KEY",
                ApiKeyRole.NORMAL, allowedCollections,
                LocalDateTime.now(ZoneOffset.UTC).plusMinutes(ttlMinutes), 1, 60,
                ApiCapabilitySupport.fullCapabilities(), tenantId, status);
    }

    private static McpCallerContext.Caller caller(
            String tenantId, String principalId, boolean restricted, List<Long> allowed) {
        return new McpCallerContext.Caller(
                tenantId, principalId, "credential-" + principalId,
                ApiKeyRole.NORMAL.name(), restricted, allowed, "ACTIVE",
                java.time.Instant.now());
    }
}
