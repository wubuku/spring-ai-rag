package com.springairag.starter.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.dto.RetrievalResult;
import com.springairag.core.chat.AuthorizedRetrievalContext;
import com.springairag.core.chat.SessionIdValidator;
import com.springairag.core.mcp.McpCallerContext;
import com.springairag.core.mcp.RagMcpTools;
import com.springairag.core.rag.CompositeChatDocumentRetriever;
import com.springairag.core.rag.ProjectDocumentRetriever;
import com.springairag.core.rag.RetrievalDocumentMapper;
import com.springairag.core.rag.StaticKnowledgeDocumentRetriever;
import com.springairag.core.retrieval.HybridRetrieverService;
import com.springairag.core.retrieval.RetrievalOutcome;
import com.springairag.core.retrieval.RetrievalScope;
import com.springairag.core.service.DocumentChunkingService;
import com.springairag.core.service.DocumentQueryService;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.rag.Query;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * RagMcpTools → CompositeChatDocumentRetriever 授权上下文集成测试。
 *
 * <p>验证真实 Modular RAG 路径不再抛
 * {@code Missing server-owned authorized retrieval context}，且 scope/ACL 完全来自
 * 服务端鉴权后的 {@link McpCallerContext}，客户端入参无法越权。</p>
 */
class RagMcpToolsAuthorizedContextTest {

    private static final long ALLOWED_COLLECTION = 1L;
    private static final long FORBIDDEN_COLLECTION = 2L;

    private HybridRetrieverService hybrid;
    private CompositeChatDocumentRetriever composite;
    private RagMcpTools tools;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        McpCallerContext.set(new McpCallerContext.Caller(
                "tenant-a", "principal-a", "credential-a", "NORMAL",
                true, List.of(ALLOWED_COLLECTION), "ACTIVE", Instant.now()));

        hybrid = mock(HybridRetrieverService.class);
        when(hybrid.searchInScopeDetailed(
                anyString(), any(RetrievalScope.class), nullable(List.class),
                anyInt(), any(), any(), nullable(Boolean.class)))
                .thenAnswer(invocation -> {
                    RetrievalScope scope = invocation.getArgument(1);
                    if (scope.matchNone()) return outcome(List.of());
                    List<RetrievalResult> pool = List.of(
                            hit("visible-doc", ALLOWED_COLLECTION, 0.9, "visible snippet"),
                            hit("forbidden-doc", FORBIDDEN_COLLECTION, 0.95, "forbidden snippet"));
                    if (scope.collectionFilter() == RetrievalScope.CollectionFilter.SELECTED) {
                        return outcome(pool.stream()
                                .filter(result -> scope.collectionIds()
                                        .contains(result.getCollectionId()))
                                .toList());
                    }
                    return outcome(pool);
                });
        when(hybrid.searchInScopeDetailed(
                anyString(), any(RetrievalScope.class), nullable(List.class),
                anyInt(), any(), any()))
                .thenAnswer(invocation -> {
                    RetrievalScope scope = invocation.getArgument(1);
                    if (scope.matchNone()) return outcome(List.of());
                    List<RetrievalResult> pool = List.of(
                            hit("visible-doc", ALLOWED_COLLECTION, 0.9, "visible snippet"),
                            hit("forbidden-doc", FORBIDDEN_COLLECTION, 0.95, "forbidden snippet"));
                    if (scope.collectionFilter() == RetrievalScope.CollectionFilter.SELECTED) {
                        return outcome(pool.stream()
                                .filter(result -> scope.collectionIds()
                                        .contains(result.getCollectionId()))
                                .toList());
                    }
                    return outcome(pool);
                });

        RetrievalDocumentMapper mapper = new RetrievalDocumentMapper();
        ProjectDocumentRetriever project = new ProjectDocumentRetriever(hybrid, mapper);
        StaticKnowledgeDocumentRetriever staticRetriever =
                mock(StaticKnowledgeDocumentRetriever.class);
        when(staticRetriever.retrieve(anyString(), any(AuthorizedRetrievalContext.class)))
                .thenReturn(List.of());
        composite = spy(new CompositeChatDocumentRetriever(project, staticRetriever));

        ObjectProvider<CompositeChatDocumentRetriever> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(composite);
        tools = new RagMcpTools(new ObjectMapper(), hybrid,
                mock(DocumentQueryService.class), mock(DocumentChunkingService.class),
                5, 100, provider);
    }

    @AfterEach
    void clearCaller() {
        McpCallerContext.clear();
    }

    @Test
    @SuppressWarnings("unchecked")
    void searchPopulatesServerOwnedContextAndIsolatesByCallerAcl() {
        McpServerFeatures.SyncToolSpecification search = tools.specifications().get(0);
        McpSchema.CallToolResult result = search.call().apply(null, Map.of("query", "secret"));

        assertNotNull(result);
        assertEquals(false, result.isError());
        Map<String, Object> body = (Map<String, Object>) result.structuredContent();
        assertNotNull(body);
        List<Map<String, Object>> hits = (List<Map<String, Object>>) body.get("hits");
        assertEquals(1, hits.size());
        assertEquals("visible-doc", hits.get(0).get("documentId"));
        assertFalse(body.toString().contains("forbidden-doc"));

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(composite).retrieve(queryCaptor.capture());
        Query query = queryCaptor.getValue();
        Object value = query.context().get(ProjectDocumentRetriever.CONTEXT_KEY);
        assertTrue(value instanceof AuthorizedRetrievalContext,
                "Query.context() must carry a server-owned AuthorizedRetrievalContext");
        AuthorizedRetrievalContext context = (AuthorizedRetrievalContext) value;
        assertEquals(List.of(ALLOWED_COLLECTION), context.scope().collectionIds());
        assertTrue(context.principal().id().matches("mcp-[0-9a-f]{16}"),
                context.principal().id());
        assertEquals(Boolean.TRUE, query.context().get(
                CompositeChatDocumentRetriever.COMPOSITE_RETRIEVAL_CONTEXT_KEY));
    }

    @Test
    @SuppressWarnings("unchecked")
    void oauthPrincipalWithColonsAndLongIdYieldsValidSyntheticSessionId() {
        String oauthPrincipalId = "oidc:http://localhost:19010:" + "a".repeat(200);
        McpCallerContext.set(new McpCallerContext.Caller(
                "tenant-a", oauthPrincipalId, "credential-oauth", "NORMAL",
                true, List.of(ALLOWED_COLLECTION), "ACTIVE", Instant.now()));

        McpServerFeatures.SyncToolSpecification search = tools.specifications().get(0);
        McpSchema.CallToolResult result = search.call().apply(null, Map.of("query", "secret"));
        assertFalse(result.isError());

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(composite).retrieve(queryCaptor.capture());
        AuthorizedRetrievalContext context = (AuthorizedRetrievalContext)
                queryCaptor.getValue().context().get(ProjectDocumentRetriever.CONTEXT_KEY);
        assertTrue(SessionIdValidator.isValid(context.sessionId()));
        assertTrue(context.sessionId().matches("mcp-[0-9a-f]{16}"),
                context.sessionId());
        assertTrue(context.principal().id().length() <= 36);
    }

    @Test
    void clientSuppliedTenantCannotOverrideServerScope() {
        McpServerFeatures.SyncToolSpecification search = tools.specifications().get(0);
        McpSchema.CallToolResult result = search.call().apply(null,
                Map.of("query", "secret", "tenantId", "tenant-b"));
        assertTrue(result.isError());
        assertTrue(result.toString().contains("invalid_tool_arguments"));
        verifyNoInteractions(composite);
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
}
