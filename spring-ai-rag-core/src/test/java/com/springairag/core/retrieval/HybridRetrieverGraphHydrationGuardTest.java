package com.springairag.core.retrieval;

import com.springairag.api.dto.RetrievalConfig;
import com.springairag.api.dto.RetrievalResult;
import com.springairag.api.kg.GraphEvidenceRef;
import com.springairag.api.kg.GraphExpansionResult;
import com.springairag.api.kg.GraphStore;
import com.springairag.core.config.RagProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Regression guard tests for {@link HybridRetrieverService} graph-channel evidence hydration.
 */
class HybridRetrieverGraphHydrationGuardTest {

    @Test
    void hydrateGraphEvidenceBindsChunkGenerationToActiveLocalIndexGeneration() {
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        GraphStore graphStore = mock(GraphStore.class);

        RagProperties properties = new RagProperties();
        properties.getRetrieval().setFulltextEnabled(false);
        properties.getKg().setEnabled(true);
        properties.getKg().getRetrieval().setWeight(0.25f);

        float[] unitVec = new float[1024];
        unitVec[0] = 1.0f;
        when(embeddingModel.embed(anyString())).thenReturn(unitVec);
        when(graphStore.providerName()).thenReturn("postgres-adjacency");
        when(graphStore.expand(any())).thenReturn(new GraphExpansionResult(
                List.of(new GraphEvidenceRef(
                        42L,
                        0,
                        7L,
                        0.9d,
                        1,
                        List.of("Order"),
                        List.of("EMITS_EVENT"),
                        "Order cancelled")),
                1,
                2,
                1,
                false,
                false,
                3L));

        Map<String, Object> hydratedRow = new LinkedHashMap<>();
        hydratedRow.put("document_id", 42L);
        hydratedRow.put("chunk_index", 0);
        hydratedRow.put("chunk_text", "Aggregate Order emits OrderCancelled");
        hydratedRow.put("evidence_revision", 2L);
        hydratedRow.put("evidence_content_hash", "abc123");
        hydratedRow.put("evidence_index_kind", "KEYWORD");
        hydratedRow.put("evidence_profile_id", null);
        hydratedRow.put("evidence_generation", 5L);
        hydratedRow.put("evidence_chunker", "json-record-v1");
        hydratedRow.put("metadata", Map.of("title", "Order"));
        hydratedRow.put("collection_id", 7L);
        hydratedRow.put("collection_key", "orders");
        hydratedRow.put("document_title", "Order");
        hydratedRow.put("document_source", "dddml");
        hydratedRow.put("original_filename", "order.yaml");

        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0, String.class);
            if (sql.contains("FROM rag_document_chunks c")) {
                return List.of(hydratedRow);
            }
            return List.of();
        });

        HybridRetrieverService service = new HybridRetrieverService(
                embeddingModel,
                jdbcTemplate,
                properties,
                null,
                Runnable::run);
        service.setGraphStore(graphStore);

        RetrievalOutcome outcome = service.searchInScopeDetailed(
                "order cancel inventory",
                RetrievalScope.selectedCollections(List.of(7L), List.of(), null),
                List.of(),
                5,
                RetrievalConfig.builder().maxResults(5).useHybridSearch(false).useRerank(false).build(),
                RetrievalFilters.none(),
                true);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, org.mockito.Mockito.atLeastOnce())
                .queryForList(sqlCaptor.capture(), any(Object[].class));

        String hydrationSql = sqlCaptor.getAllValues().stream()
                .filter(sql -> sql.contains("FROM rag_document_chunks c"))
                .findFirst()
                .orElse(null);
        assertNotNull(hydrationSql, "Expected graph evidence hydration SQL to run");
        assertTrue(
                hydrationSql.contains("AND c.local_index_generation = s.local_index_generation"),
                "Graph hydration JOIN must bind chunk local_index_generation to active local_index_state generation");
        assertTrue(hydrationSql.contains("s.local_index_status = 'READY'"));
        assertTrue(hydrationSql.contains("s.content_hash = d.content_hash"));
        assertTrue(hydrationSql.contains("d.enabled = TRUE"));
        assertTrue(hydrationSql.contains("d.source_deleted_at IS NULL"));

        assertFalse(outcome.results().isEmpty(), "Expected hydrated graph evidence in fused results");
        RetrievalResult top = outcome.results().getFirst();
        assertEquals("42", top.getDocumentId());
        assertEquals(1, top.getMetadata().get("graphMinHop"));
        assertTrue(outcome.branchStages().stream()
                .anyMatch(stage -> RetrievalBranchStage.GRAPH.equals(stage.branch())
                        && RetrievalBranchStage.SUCCESS.equals(stage.status())));
    }

    @Test
    void graphChannelIsBypassedWhenOverrideIsFalse() {
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        GraphStore graphStore = mock(GraphStore.class);

        RagProperties properties = new RagProperties();
        properties.getRetrieval().setFulltextEnabled(false);
        properties.getKg().setEnabled(true);
        properties.getKg().getRetrieval().setWeight(0.25f);

        float[] unitVec = new float[1024];
        unitVec[0] = 1.0f;
        when(embeddingModel.embed(anyString())).thenReturn(unitVec);
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());

        HybridRetrieverService service = new HybridRetrieverService(
                embeddingModel,
                jdbcTemplate,
                properties,
                null,
                Runnable::run);
        service.setGraphStore(graphStore);

        service.searchInScopeDetailed(
                "order cancel",
                RetrievalScope.selectedCollections(List.of(7L), List.of(), null),
                List.of(),
                5,
                RetrievalConfig.builder().maxResults(5).useHybridSearch(false).useRerank(false).build(),
                RetrievalFilters.none(),
                false);

        verify(graphStore, never()).expand(any());
    }
}
