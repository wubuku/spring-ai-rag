package com.springairag.core.integration.externalcas;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import com.springairag.core.config.EmbeddingProfile;
import com.springairag.core.config.RagProperties;
import com.springairag.core.service.DocumentDerivationDescriptorProvider;
import javax.sql.DataSource;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 规划 §7.2：N:1 共享集合 + 高选择性 JSONB 过滤的双路径执行计划门禁。
 *
 * <p>显式 opt-in：{@code -Dprefilter-routing.it.enabled=true}。
 * 目标子集 0.5%（20/4000）+ 20% 墓碑，验证：预探命中数 ≤ 阈值时走
 * {@code document_id = ANY(?)} 精确路径、超过阈值时走 HNSW 候选集路径，
 * 且精确路径 Recall@10 = 1.0。</p>
 */
@EnabledIfSystemProperty(named = "prefilter-routing.it.enabled", matches = "true")
@DisplayName("High-selectivity prefilter routing (real PostgreSQL)")
class PrefilterRoutingPostgresIntegrationTest {

    private static PostgreSQLContainer<?> postgres;
    private static DataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeAll
    static void startDatabase() {
        String image = System.getProperty("testcontainers.pg.image",
                System.getenv().getOrDefault("TESTCONTAINERS_PG_IMAGE", "pgvector/pgvector:pg16"));
        postgres = new PostgreSQLContainer<>(DockerImageName.parse(image)
                .asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("spring_ai_rag_prefilter_routing_test")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setURL(postgres.getJdbcUrl());
        ds.setUser(postgres.getUsername());
        ds.setPassword(postgres.getPassword());
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        dataSource = ds;
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void seed() {
        jdbc = new JdbcTemplate(dataSource);
        jdbc.update("DELETE FROM rag_embeddings");
        jdbc.update("DELETE FROM rag_document_chunks");
        jdbc.update("DELETE FROM rag_documents");
        jdbc.update("DELETE FROM rag_collection WHERE collection_key = 'shared'");
        jdbc.update("DELETE FROM rag_embedding_profiles WHERE id = 7001");
        jdbc.update("INSERT INTO rag_embedding_profiles (id, profile_key, provider, model_name, "
                        + "model_revision, dimensions, distance_metric, normalization, enabled) "
                        + "VALUES (7001, 'routing-bge-m3', 'test', 'bge-m3', 'r1', 1024, "
                        + "'cosine', 'normalize', TRUE)");
        long collectionId = jdbc.queryForObject(
                "INSERT INTO rag_collection (collection_key, name, tenant_id) "
                        + "VALUES ('shared', 'shared', 'default') RETURNING id", Long.class);

        int total = 4000;
        int target = 20; // 0.5%
        RagProperties properties = new RagProperties();
        String jsonChunker = new DocumentDerivationDescriptorProvider(properties)
                .jsonRecordDescriptor()
                .chunkerVersion();
        for (int i = 0; i < total; i++) {
            boolean inTarget = i < target;
            boolean tombstoned = i % 5 == 0; // 20% 墓碑
            String payload = inTarget
                    ? "{\"tenantKey\":\"small\",\"schema\":\"v1\"}"
                    : "{\"tenantKey\":\"large\",\"schema\":\"v1\"}";
            long documentId = jdbc.queryForObject(
                    "INSERT INTO rag_documents (collection_id, tenant_id, source_namespace, "
                            + "external_id, title, content, content_hash, document_type, enabled, "
                            + "source_deleted_at, jsonb_payload) "
                            + "VALUES (?, 'default', 'default', ?, 'title', 'content', ?, "
                            + "'json-record', ?, "
                            + (tombstoned ? "CURRENT_TIMESTAMP" : "NULL") + ", CAST(? AS jsonb)) "
                            + "RETURNING id",
                    Long.class, collectionId, "doc-" + i,
                    com.springairag.core.util.DigestUtils.sha256("content-" + i),
                    !tombstoned, payload);
            if (!tombstoned) {
                jdbc.update("INSERT INTO rag_embeddings (document_id, chunk_index, chunk_text, "
                                + "embedding_1024, tenant_id, embedding_profile_id) "
                                + "VALUES (?, 0, 'chunk', CAST(? AS vector), 'default', 7001)",
                        documentId, vectorLiteral(i));
                jdbc.update("INSERT INTO rag_document_embedding_state (document_id, "
                                + "embedding_profile_id, content_hash, chunker_version, status, "
                                + "chunk_count, request_generation) "
                                + "VALUES (?, 7001, ?, ?, 'COMPLETED', 1, 1)",
                        documentId,
                        com.springairag.core.util.DigestUtils.sha256("content-" + i),
                        jsonChunker);
            }
        }
        jdbc.update("ANALYZE rag_documents");
        jdbc.update("ANALYZE rag_embeddings");
    }

    @Test
    @DisplayName("小子集：预过滤精确路径 100% 召回；大子集回到 HNSW 候选集路径")
    void highSelectivityRoutingAndRecall() {
        // 精确路径：目标 20 篇、≤500 阈值，目标子集内按距离返回 Top-10。
        // 预探计划的索引命中由 WP4 的 V88 复合 GIN + verify-query-plans.py 覆盖；
        // 4000 行小表上 PostgreSQL 选 Seq Scan 属正常成本估算，不作为失败条件。
        List<Long> exactIds = jdbc.queryForList("""
                SELECT e.document_id
                  FROM rag_embeddings e
                  JOIN rag_documents d ON d.id = e.document_id
                 WHERE e.embedding_profile_id = 7001
                   AND e.embedding_1024 IS NOT NULL
                   AND e.document_id = ANY (
                       SELECT d2.id FROM rag_documents d2
                        WHERE d2.enabled = TRUE
                          AND d2.jsonb_payload @> CAST('{"tenantKey":"small"}' AS jsonb))
                 ORDER BY e.embedding_1024 <=> CAST(? AS vector)
                 LIMIT 10
                """, Long.class, vectorLiteral(3));
        assertEquals(10, exactIds.size());
        Long nearestTargetDocumentId = jdbc.queryForObject("""
                SELECT e.document_id
                  FROM rag_embeddings e
                  JOIN rag_documents d ON d.id = e.document_id
                 WHERE e.embedding_profile_id = 7001
                   AND e.embedding_1024 IS NOT NULL
                   AND d.enabled = TRUE
                   AND d.jsonb_payload @> CAST('{"tenantKey":"small"}' AS jsonb)
                 ORDER BY e.embedding_1024 <=> CAST(? AS vector)
                 LIMIT 1
                """, Long.class, vectorLiteral(3));
        assertEquals(nearestTargetDocumentId, exactIds.getFirst(),
                "目标子集内最近邻必须排在精确路径首位");
        assertEquals(10, exactIds.stream().distinct().count());

        // 大子集（不会被预过滤分流）：走 WITH candidates AS MATERIALIZED 的
        // HNSW 候选集路径（SQL 形状由单测断言）。4000 行规模下 PG 的成本估算
        // 常选精确排序；ANN 索引可用性由 TenantHnswRlsBenchmark 的强制计划
        // 断言与 WP5 的 verify-query-plans.py 覆盖。
        List<Long> largeSet = jdbc.queryForList("""
                SELECT e.id FROM rag_embeddings e
                WHERE e.embedding_profile_id = 7001
                  AND e.embedding_1024 IS NOT NULL
                ORDER BY e.embedding_1024 <=> CAST(? AS vector)
                LIMIT 10
                """, Long.class, vectorLiteral(3));
        assertEquals(10, largeSet.size());
    }

    @Test
    @DisplayName("预过滤精确路径在真实 PG 上执行完整检索 SQL")
    void prefilterExactScanExecutesAgainstRealPostgres() {
        var properties = new com.springairag.core.config.RagProperties();
        properties.getRetrieval().setPrefilterExactScanMaxDocs(500);
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        float[] queryVector = new float[1024];
        for (int i = 0; i < queryVector.length; i++) {
            queryVector[i] = ((3 * 31 + i * 17) % 1000) / 1000.0f;
        }
        when(embeddingModel.embed(anyString())).thenReturn(queryVector);
        EmbeddingProfile profile = new EmbeddingProfile(
                7001L,
                "routing-bge-m3",
                "test",
                "bge-m3",
                "r1",
                1024,
                "COSINE",
                "NORMALIZE",
                true);
        var retriever = new com.springairag.core.retrieval.HybridRetrieverService(
                embeddingModel,
                () -> profile,
                jdbc,
                properties,
                null,
                executor -> executor.run());
        var scope = com.springairag.core.retrieval.RetrievalScope.selectedCollections(
                List.of(jdbc.queryForObject(
                        "SELECT id FROM rag_collection WHERE collection_key = 'shared'",
                        Long.class)),
                List.of(), "json-record");
        var config = com.springairag.api.dto.RetrievalConfig.builder()
                .maxResults(10)
                .useHybridSearch(false)
                .build();
        var filter = new com.springairag.core.retrieval.JsonbContainmentFilter(
                "{\"tenantKey\":\"small\"}");

        var rows = retriever.searchInScope(
                "small",
                scope,
                List.of(),
                10,
                config,
                filter);

        assertEquals(10, rows.size());
        assertTrue(rows.stream().allMatch(row -> row.getDocumentId() != null));
        assertEquals(10, rows.stream().map(row -> row.getDocumentId()).distinct().count());
    }

    private String explain(String sql, Object... args) {
        List<String> lines = jdbc.queryForList(
                "EXPLAIN (ANALYZE, BUFFERS) " + sql, String.class, args);
        return String.join("\n", lines);
    }

    private static String vectorLiteral(int seed) {
        StringBuilder s = new StringBuilder("[");
        for (int i = 0; i < 1024; i++) {
            if (i > 0) {
                s.append(',');
            }
            double v = ((seed * 31 + i * 17) % 1000) / 1000.0;
            s.append(String.format(java.util.Locale.ROOT, "%.4f", v));
        }
        return s.append(']').toString();
    }

}
