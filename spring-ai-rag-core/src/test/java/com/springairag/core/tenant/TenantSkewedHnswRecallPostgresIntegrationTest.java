package com.springairag.core.tenant;

import com.springairag.core.config.EmbeddingProfile;
import com.springairag.core.config.EmbeddingProfileIndexManager;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 80% / 15% / 5% 倾斜语料下的 HNSW + RLS Recall@10 基准。
 *
 * <p>默认 20,000 行；可通过
 * {@code -Dtenant-skewed-recall.total-rows=300000} 扩到生产规模。测试使用真实
 * PostgreSQL 16 + pgvector、独立 {@code rag_app NOBYPASSRLS} 角色、每租户 GUC，
 * 以精确排序结果作为真值，与强制 HNSW 迭代扫描结果比较。</p>
 *
 * <p>opt-in：{@code -Dtenant-skewed-recall.it.enabled=true}。</p>
 */
@EnabledIfSystemProperty(named = "tenant-skewed-recall.it.enabled", matches = "true")
@DisplayName("Tenant-skewed HNSW + RLS Recall@10 (real PostgreSQL)")
class TenantSkewedHnswRecallPostgresIntegrationTest {

    private static final int DIM = 1024;
    private static final long PROFILE_ID = 9101L;
    private static final int QUERY_COUNT = 10;
    private static final int K = 10;
    private static final double MIN_RECALL = 0.90;
    private static final String SMALL_TENANT = "tenant-small";

    private static PostgreSQLContainer<?> postgres;
    private static JdbcTemplate admin;
    private static PGSimpleDataSource appDs;
    private static int totalRows;
    private static int smallRows;

    @BeforeAll
    static void startDatabase() throws Exception {
        assumeTrue(Boolean.getBoolean("tenant-skewed-recall.it.enabled"),
                "Set -Dtenant-skewed-recall.it.enabled=true to run skewed HNSW recall");
        totalRows = Integer.getInteger("tenant-skewed-recall.total-rows", 20_000);
        if (totalRows < 1_000) {
            throw new IllegalArgumentException("tenant-skewed-recall.total-rows must be >= 1000");
        }
        smallRows = Math.max(1, totalRows * 5 / 100);

        String image = System.getProperty("testcontainers.pg.image",
                System.getenv().getOrDefault("TESTCONTAINERS_PG_IMAGE", "pgvector/pgvector:pg16"));
        postgres = new PostgreSQLContainer<>(DockerImageName.parse(image)
                .asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("spring_ai_rag_tenant_skew_recall")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();

        PGSimpleDataSource migrationDs = ds("postgres", "postgres", true);
        admin = new JdbcTemplate(ds("postgres", "postgres", false));
        Flyway.configure().dataSource(migrationDs).locations("classpath:db/migration")
                .baselineOnMigrate(true).load().migrate();

        admin.execute("CREATE ROLE rag_app LOGIN PASSWORD 'rag_app' NOSUPERUSER NOBYPASSRLS");
        admin.execute("GRANT USAGE ON SCHEMA public TO rag_app");
        admin.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO rag_app");
        admin.execute("GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO rag_app");
        appDs = ds("rag_app", "rag_app", false);

        seed();
        EmbeddingProfile profile = new EmbeddingProfile(
                PROFILE_ID, "skew-bge-m3", "bench", "bge-m3", "r1",
                DIM, "cosine", "normalize", true);
        new EmbeddingProfileIndexManager(admin).ensureIndex(profile);
        admin.execute("ANALYZE rag_embeddings");
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    @DisplayName("5% 小租户在 20k/300k 倾斜语料下 Recall@10 >= 0.90")
    void smallTenantRecall() throws Exception {
        List<double[]> queries = smallTenantQueries(QUERY_COUNT);
        double totalRecall = 0d;
        long hnswP95Nanos;
        List<Long> hnswLatencies = new ArrayList<>();
        String plan = "";
        Map<String, String> gucs = Map.of();

        for (int i = 0; i < queries.size(); i++) {
            String vector = vectorLiteral(queries.get(i));
            List<Long> truth = queryIds(vector, true);
            long started = System.nanoTime();
            List<Long> approximate = queryIds(vector, false);
            long elapsed = System.nanoTime() - started;
            hnswLatencies.add(elapsed);
            if (i == 0) {
                plan = explain(vector);
                gucs = currentGucs();
            }

            assertEquals(K, truth.size(), "精确排序真值必须返回 K 条");
            Set<Long> expected = new HashSet<>(truth);
            Set<Long> actual = new HashSet<>(approximate);
            long hits = actual.stream().filter(expected::contains).count();
            totalRecall += (double) hits / K;
        }

        hnswLatencies.sort(Long::compareTo);
        hnswP95Nanos = hnswLatencies.get((int) Math.ceil(hnswLatencies.size() * 0.95) - 1);
        double recall = totalRecall / queries.size();
        boolean indexUsed = plan.toLowerCase(Locale.ROOT).contains("hnsw");
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("totalRows", totalRows);
        report.put("distribution", Map.of(
                "large", totalRows - smallRows - (totalRows * 15 / 100),
                "medium", totalRows * 15 / 100,
                "small", smallRows));
        report.put("queryCount", QUERY_COUNT);
        report.put("querySource", "5% 小租户真实行向量 + N(0,0.002) 扰动后归一化");
        report.put("recallAt10", String.format(Locale.ROOT, "%.4f", recall));
        report.put("p95HnswQueryMs",
                String.format(Locale.ROOT, "%.3f", hnswP95Nanos / 1_000_000d));
        report.put("planUsesHnsw", indexUsed);
        report.put("hnswSessionGucs", gucs);
        report.put("explain", plan);

        String json = new com.fasterxml.jackson.databind.ObjectMapper()
                .writerWithDefaultPrettyPrinter().writeValueAsString(report);
        java.nio.file.Path out = java.nio.file.Path.of(
                "target/tenant-skewed-hnsw-recall.json");
        java.nio.file.Files.createDirectories(out.getParent());
        java.nio.file.Files.writeString(out, json);
        System.out.println("=== Tenant skewed HNSW recall (" + out + ") ===");
        System.out.println(json);
        assertTrue(indexUsed, "HNSW 查询必须命中索引，实际计划：\n" + plan);
        assertTrue(recall >= MIN_RECALL,
                "5% 小租户 Recall@10=" + recall + " 低于门槛 " + MIN_RECALL
                        + "，rows=" + totalRows + "，详见 " + out);
    }

    private static void seed() throws Exception {
        admin.execute("INSERT INTO rag_tenant (tenant_id, display_name) VALUES "
                + "('tenant-large','Large'),('tenant-medium','Medium'),"
                + "('tenant-small','Small') ON CONFLICT DO NOTHING");
        admin.execute("INSERT INTO rag_embedding_profiles (id, profile_key, provider, "
                + "model_name, model_revision, dimensions, distance_metric, normalization, enabled) "
                + "VALUES (" + PROFILE_ID + ", 'skew-bge-m3', 'bench', 'bge-m3', 'r1', "
                + DIM + ", 'cosine', 'normalize', TRUE) ON CONFLICT DO NOTHING");

        int mediumRows = totalRows * 15 / 100;
        int largeRows = totalRows - mediumRows - smallRows;
        String[][] tenantCounts = {
                {"tenant-large", Integer.toString(largeRows)},
                {"tenant-medium", Integer.toString(mediumRows)},
                {"tenant-small", Integer.toString(smallRows)}
        };
        for (String[] tc : tenantCounts) {
            admin.update("INSERT INTO rag_collection (collection_key, name, tenant_id) "
                    + "VALUES (?, ?, ?) ON CONFLICT (tenant_id, collection_key) DO NOTHING",
                    "skew-" + tc[0], tc[0], tc[0]);
        }

        Map<String, Long> docIds = new LinkedHashMap<>();
        admin.queryForList("SELECT id, tenant_id FROM rag_documents WHERE tenant_id LIKE 'tenant-%'")
                .forEach(row -> docIds.put(String.valueOf(row.get("tenant_id")),
                        ((Number) row.get("id")).longValue()));
        for (String[] tc : tenantCounts) {
            if (!docIds.containsKey(tc[0])) {
                Long collectionId = admin.queryForObject(
                        "SELECT id FROM rag_collection WHERE tenant_id=? AND collection_key=?",
                        Long.class, tc[0], "skew-" + tc[0]);
                admin.update("INSERT INTO rag_documents "
                                + "(collection_id, title, content, tenant_id) VALUES (?, ?, ?, ?)",
                        collectionId, "skew-doc-" + tc[0], "benchmark", tc[0]);
                docIds.put(tc[0], admin.queryForObject(
                        "SELECT id FROM rag_documents WHERE tenant_id=? ORDER BY id DESC LIMIT 1",
                        Long.class, tc[0]));
            }
        }

        Random random = new Random(20261130L);
        try (Connection c = admin.getDataSource().getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO rag_embeddings (document_id, chunk_index, chunk_text, "
                             + "embedding_1024, tenant_id, embedding_profile_id) "
                             + "VALUES (?,?,?,CAST(? AS vector),?,?)")) {
            int chunkIndex = 0;
            for (int i = 0; i < totalRows; i++) {
                String tenant;
                if (i < largeRows) {
                    tenant = "tenant-large";
                } else if (i < largeRows + mediumRows) {
                    tenant = "tenant-medium";
                } else {
                    tenant = "tenant-small";
                }
                ps.setLong(1, docIds.get(tenant));
                ps.setInt(2, chunkIndex++);
                ps.setString(3, "skew-bench");
                ps.setString(4, vectorLiteral(tenantVector(tenant, random)));
                ps.setString(5, tenant);
                ps.setLong(6, PROFILE_ID);
                ps.addBatch();
                if (i % 500 == 499) {
                    ps.executeBatch();
                }
            }
            ps.executeBatch();
        }
    }

    private static List<double[]> smallTenantQueries(int count) throws Exception {
        Random random = new Random(42L);
        List<double[]> source = admin.query(
                "SELECT embedding_1024::text FROM rag_embeddings "
                        + "WHERE tenant_id = ? ORDER BY id LIMIT ?",
                (rs, rowNum) -> parseVector(rs.getString(1)),
                SMALL_TENANT,
                Math.max(100, count * 10));
        assertTrue(source.size() >= count, "小租户向量池不足以构造查询");
        List<double[]> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            double[] query = source.get((i * 17) % source.size()).clone();
            for (int d = 0; d < DIM; d++) {
                query[d] += random.nextGaussian() * 0.002;
            }
            normalize(query);
            result.add(query);
        }
        return result;
    }

    private static double[] tenantVector(String tenant, Random random) {
        double[] vector = new double[DIM];
        for (int d = 0; d < DIM; d++) {
            vector[d] = random.nextDouble() * 2 - 1;
        }
        double center = switch (tenant) {
            case "tenant-large" -> 4.0;
            case "tenant-medium" -> 8.0;
            case "tenant-small" -> 12.0;
            default -> throw new IllegalArgumentException("unknown tenant: " + tenant);
        };
        // 与 P0-5 演练一致的租户簇：前 3 维围绕租户中心小扰动，其余维保持随机。
        vector[0] = center + random.nextDouble() * 0.7 - 0.35;
        vector[1] = random.nextDouble() * 0.7 - 0.35;
        vector[2] = random.nextDouble() * 0.7 - 0.35;
        normalize(vector);
        return vector;
    }

    private static double[] parseVector(String raw) {
        String body = raw.substring(1, raw.length() - 1);
        String[] parts = body.split(",");
        double[] vector = new double[parts.length];
        for (int i = 0; i < parts.length; i++) {
            vector[i] = Double.parseDouble(parts[i]);
        }
        return vector;
    }

    private static void normalize(double[] vector) {
        double norm = 0d;
        for (double value : vector) {
            norm += value * value;
        }
        norm = Math.sqrt(norm);
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= norm;
        }
    }

    private static String vectorLiteral(double[] vector) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(String.format(Locale.ROOT, "%.6f", vector[i]));
        }
        return sb.append(']').toString();
    }

    private static List<Long> queryIds(String vector, boolean exact) throws Exception {
        String sql = "SELECT id FROM rag_embeddings "
                + "WHERE embedding_profile_id = " + PROFILE_ID + " "
                + "AND embedding_1024 IS NOT NULL "
                + "ORDER BY embedding_1024 <=> CAST(? AS vector) LIMIT " + K;
        try (Connection c = appDs.getConnection(); Statement setup = c.createStatement()) {
            setup.execute("SELECT set_config('app.current_tenant_id', '" + SMALL_TENANT + "', false)");
            if (exact) {
                // 自动提交连接上 SET LOCAL 会在语句结束即失效；真值路径必须用
                // session 级 SET，强制精确 Seq Scan + 排序，不能用 ANN 自证 ANN。
                setup.execute("SET enable_indexscan = off");
                setup.execute("SET enable_bitmapscan = off");
                setup.execute("SET enable_sort = on");
            } else {
                setup.execute("SET enable_seqscan = off");
                // 5% 子集只有 100 行时，租户 B-tree + 精确排序可能比 ANN 更便宜；
                // 本门禁要证明 HNSW+RLS 路径本身，因此关闭排序候选，让规划器走部分 HNSW。
                setup.execute("SET enable_sort = off");
                setup.execute("SET hnsw.iterative_scan = relaxed_order");
                setup.execute("SET hnsw.max_scan_tuples = 200000");
                setup.execute("SET hnsw.ef_search = 100");
            }
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, vector);
                try (ResultSet rs = ps.executeQuery()) {
                    List<Long> ids = new ArrayList<>();
                    while (rs.next()) {
                        ids.add(rs.getLong(1));
                    }
                    return ids;
                }
            }
        }
    }

    private static String explain(String vector) throws Exception {
        try (Connection c = appDs.getConnection(); Statement setup = c.createStatement()) {
            setup.execute("SELECT set_config('app.current_tenant_id', '" + SMALL_TENANT + "', false)");
            setup.execute("SET enable_seqscan = off");
            setup.execute("SET enable_sort = off");
            setup.execute("SET hnsw.iterative_scan = relaxed_order");
            setup.execute("SET hnsw.max_scan_tuples = 200000");
            setup.execute("SET hnsw.ef_search = 100");
            try (PreparedStatement ps = c.prepareStatement(
                    "EXPLAIN (ANALYZE, BUFFERS) SELECT id FROM rag_embeddings "
                            + "WHERE embedding_profile_id = " + PROFILE_ID + " "
                            + "AND embedding_1024 IS NOT NULL "
                            + "ORDER BY embedding_1024 <=> CAST(? AS vector) LIMIT " + K)) {
                ps.setString(1, vector);
                try (ResultSet rs = ps.executeQuery()) {
                    StringBuilder sb = new StringBuilder();
                    while (rs.next()) {
                        sb.append(rs.getString(1)).append('\n');
                    }
                    return sb.toString();
                }
            }
        }
    }

    private static Map<String, String> currentGucs() throws Exception {
        Map<String, String> values = new LinkedHashMap<>();
        try (Connection c = appDs.getConnection(); Statement setup = c.createStatement()) {
            setup.execute("SELECT set_config('app.current_tenant_id', '" + SMALL_TENANT + "', false)");
            setup.execute("SET hnsw.iterative_scan = relaxed_order");
            setup.execute("SET hnsw.max_scan_tuples = 200000");
            setup.execute("SET hnsw.ef_search = 100");
            try (ResultSet rs = setup.executeQuery(
                    "SELECT current_setting('hnsw.iterative_scan'), "
                            + "current_setting('hnsw.max_scan_tuples'), "
                            + "current_setting('hnsw.ef_search')")) {
                while (rs.next()) {
                    values.put("hnsw.iterative_scan", rs.getString(1));
                    values.put("hnsw.max_scan_tuples", rs.getString(2));
                    values.put("hnsw.ef_search", rs.getString(3));
                }
            }
        }
        assertTrue("relaxed_order".equals(values.get("hnsw.iterative_scan"))
                        && "200000".equals(values.get("hnsw.max_scan_tuples"))
                        && "100".equals(values.get("hnsw.ef_search")),
                "HNSW 会话 GUC 未按预期生效: " + values);
        return values;
    }

    private static PGSimpleDataSource ds(String user, String password, boolean timeouts) {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setURL(postgres.getJdbcUrl() + (timeouts
                ? "&options=-c%20lock_timeout%3D30s%20-c%20statement_timeout%3D900000" : ""));
        dataSource.setUser(user);
        dataSource.setPassword(password);
        return dataSource;
    }
}
