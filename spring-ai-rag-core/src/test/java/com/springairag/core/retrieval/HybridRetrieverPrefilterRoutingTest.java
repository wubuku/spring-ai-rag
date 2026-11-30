package com.springairag.core.retrieval;

import com.springairag.api.dto.RetrievalConfig;
import com.springairag.core.config.RagProperties;
import com.springairag.core.properties.RagRetrievalProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 规划 §5 D2 / §7.1：高选择性过滤的自适应双路径分流。
 *
 * <p>命中文档数 ≤ {@code prefilterExactScanMaxDocs} 时走预过滤精确排序；
 * 超过阈值时回到 HNSW 迭代扫描；阈值为 0 时一键回退旧路径。</p>
 */
class HybridRetrieverPrefilterRoutingTest {

    private JdbcTemplate jdbc;
    private RagProperties props;
    private EmbeddingModel embeddingModel;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        props = new RagProperties();
        embeddingModel = mock(EmbeddingModel.class);
        float[] vector = new float[1024];
        Arrays.fill(vector, 0.1f);
        when(embeddingModel.embed(anyString())).thenReturn(vector);
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenAnswer(invocation -> List.of(row(1L)));
    }

    private static Map<String, Object> row(long documentId) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", documentId);
        row.put("document_id", documentId);
        row.put("chunk_text", "chunk");
        row.put("document_revision", 1L);
        row.put("content_hash", "hash");
        row.put("chunk_index", 0);
        row.put("collection_id", 42L);
        row.put("metadata", Map.of());
        return row;
    }

    private HybridRetrieverService service(HnswIterativeScanSupport support) {
        var service = new HybridRetrieverService(
                embeddingModel, jdbc, props, null, (executor -> executor.run()));
        service.configureHnswGuc(support, mock(TransactionTemplate.class));
        return service;
    }

    private HnswIterativeScanSupport unsupportedSupport() {
        // 探测为“不支持”时不会设置任何 GUC，便于只观察预探与向量 SQL 的分流。
        return new HnswIterativeScanSupport(jdbc,
                RagRetrievalProperties.HnswIterativeScan.RELAXED_ORDER);
    }

    private RetrievalConfig config() {
        return RetrievalConfig.builder().maxResults(10).useHybridSearch(false).build();
    }

    private JsonbContainmentFilter filter() {
        return new JsonbContainmentFilter("{\"tenantKey\":\"tenant-small\"}");
    }

    @Test
    @DisplayName("小候选集：先预探，再走 document_id = ANY(?) 精确排序路径")
    void smallCandidateSetUsesExactPrefilterPath() {
        props.getRetrieval().setPrefilterExactScanMaxDocs(500);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                any(Object[].class)))
                .thenReturn(List.of(1L, 2L, 3L));

        service(unsupportedSupport()).searchInScope(
                "高选择性查询",
                RetrievalScope.selectedCollections(List.of(42L), List.of(), "json-record"),
                List.of(), 10, config(), filter());

        verify(jdbc).query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                any(Object[].class));
        verify(jdbc).queryForList(org.mockito.ArgumentMatchers.contains(
                        "AND e.document_id = ANY (?)"), any(Object[].class));
        verify(jdbc).queryForList(org.mockito.ArgumentMatchers.contains(
                        "e.embedding_vector::text AS embedding"), any(Object[].class));
    }

    @Test
    @DisplayName("超过阈值：不进入精确路径，回到 HNSW 迭代扫描 SQL")
    void largeCandidateSetFallsBackToHnsw() {
        props.getRetrieval().setPrefilterExactScanMaxDocs(2);
        List<Long> tooMany = new ArrayList<>();
        tooMany.add(1L);
        tooMany.add(2L);
        tooMany.add(3L);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                any(Object[].class)))
                .thenReturn(tooMany);

        service(unsupportedSupport()).searchInScope(
                "低选择性查询",
                RetrievalScope.selectedCollections(List.of(42L), List.of(), "json-record"),
                List.of(), 10, config(), filter());

        verify(jdbc).queryForList(org.mockito.ArgumentMatchers.contains(
                "WITH candidates AS MATERIALIZED"), any(Object[].class));
        verify(jdbc, never()).queryForList(org.mockito.ArgumentMatchers.contains(
                        "AND e.document_id = ANY (?)"), any(Object[].class));
    }

    @Test
    @DisplayName("阈值 0：一键回退，不执行预探")
    void zeroThresholdDisablesPrefilter() {
        props.getRetrieval().setPrefilterExactScanMaxDocs(0);

        service(unsupportedSupport()).searchInScope(
                "回退查询",
                RetrievalScope.selectedCollections(List.of(42L), List.of(), "json-record"),
                List.of(), 10, config(), filter());

        verify(jdbc, never()).query(anyString(),
                any(org.springframework.jdbc.core.RowMapper.class), any(Object[].class));
        verify(jdbc).queryForList(org.mockito.ArgumentMatchers.contains(
                "WITH candidates AS MATERIALIZED"), any(Object[].class));
    }

    @Test
    @DisplayName("预探命中 0 篇：精确路径返回空，不进入 HNSW")
    void emptyCandidateSetReturnsEmptyWithoutHnsw() {
        props.getRetrieval().setPrefilterExactScanMaxDocs(500);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class),
                any(Object[].class)))
                .thenReturn(List.of());

        var results = service(unsupportedSupport()).searchInScope(
                "无命中查询",
                RetrievalScope.selectedCollections(List.of(42L), List.of(), "json-record"),
                List.of(), 10, config(), filter());

        assertTrue(results.isEmpty());
        verify(jdbc, never()).queryForList(org.mockito.ArgumentMatchers.contains(
                        "WITH candidates AS MATERIALIZED"), any(Object[].class));
    }
}
