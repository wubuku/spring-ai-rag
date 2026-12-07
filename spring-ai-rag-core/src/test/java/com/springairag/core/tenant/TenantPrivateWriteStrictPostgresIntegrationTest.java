package com.springairag.core.tenant;

import com.springairag.api.enums.IntegrationOperation;
import com.springairag.core.config.RagProperties;
import com.springairag.core.documentprocessing.DocumentProcessingRunRepository;
import com.springairag.core.embeddingjob.EmbeddingJob;
import com.springairag.core.embeddingjob.EmbeddingJobStatus;
import com.springairag.core.observability.IntegrationObservation;
import com.springairag.core.observability.IntegrationObservationRecorder;
import com.springairag.core.observability.IntegrationObservationRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 真实 PostgreSQL + STRICT 模式（NOBYPASSRLS）+ 非 default 租户写入集成测试。
 */
@EnabledIfSystemProperty(named = "tenant-isolation.it.enabled", matches = "true")
@DisplayName("STRICT non-default tenant writes (real PostgreSQL)")
class TenantPrivateWriteStrictPostgresIntegrationTest {

    private static PostgreSQLContainer<?> postgres;
    private static JdbcTemplate admin;
    private static DataSource tenantAwareAppDs;
    private static JdbcTemplate appJdbc;
    private static long collectionIdA;
    private static long collectionIdB;
    private static long docIdA;

    @BeforeAll
    static void startDatabase() {
        assumeTrue(Boolean.getBoolean("tenant-isolation.it.enabled"),
                "Set -Dtenant-isolation.it.enabled=true to run strict write PG IT");
        String image = System.getProperty("testcontainers.pg.image",
                System.getenv().getOrDefault("TESTCONTAINERS_PG_IMAGE", "pgvector/pgvector:pg16"));
        postgres = new PostgreSQLContainer<>(DockerImageName.parse(image)
                .asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("spring_ai_rag_strict_write_test")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();

        PGSimpleDataSource migrationDs = ds("postgres", "postgres");
        admin = new JdbcTemplate(migrationDs);
        Flyway.configure().dataSource(migrationDs).locations("classpath:db/migration")
                .baselineOnMigrate(true).load().migrate();

        admin.execute("CREATE ROLE rag_app LOGIN PASSWORD 'rag_app' NOSUPERUSER NOBYPASSRLS");
        admin.execute("GRANT USAGE ON SCHEMA public TO rag_app");
        admin.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO rag_app");
        admin.execute("GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO rag_app");

        PGSimpleDataSource rawAppDs = ds("rag_app", "rag_app");
        tenantAwareAppDs = new DelegatingDataSource(rawAppDs) {
            @Override
            public Connection getConnection() throws SQLException {
                Connection c = super.getConnection();
                bindSessionTenantGuc(c);
                return c;
            }
        };
        appJdbc = new JdbcTemplate(tenantAwareAppDs);

        admin.execute("INSERT INTO rag_tenant (tenant_id, display_name) VALUES "
                + "('tenant-a','Tenant A'),('tenant-b','Tenant B') ON CONFLICT DO NOTHING");
        collectionIdA = admin.queryForObject(
                "INSERT INTO rag_collection (collection_key, name, tenant_id) "
                        + "VALUES ('ck-strict-a','A','tenant-a') RETURNING id",
                Long.class);
        collectionIdB = admin.queryForObject(
                "INSERT INTO rag_collection (collection_key, name, tenant_id) "
                        + "VALUES ('ck-strict-b','B','tenant-b') RETURNING id",
                Long.class);
        docIdA = admin.queryForObject(
                "INSERT INTO rag_documents (title, content, collection_id, content_hash, version, tenant_id) "
                        + "VALUES ('doc-a','hello', ?, ?, 1, 'tenant-a') RETURNING id",
                Long.class, collectionIdA, "a".repeat(64));
    }

    private static void bindSessionTenantGuc(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("RESET app.current_tenant_id");
        }
        String tenantId = TenantContext.currentTenantId();
        if (tenantId != null && !tenantId.isBlank()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT set_config('app.current_tenant_id', ?, false)")) {
                ps.setString(1, tenantId);
                ps.execute();
            }
        }
    }

    private static PGSimpleDataSource ds(String user, String password) {
        PGSimpleDataSource d = new PGSimpleDataSource();
        d.setURL(postgres.getJdbcUrl());
        d.setUser(user);
        d.setPassword(password);
        return d;
    }

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    @DisplayName("DocumentProcessingRunRepository 在 STRICT 非 default 租户下写入 runs/stages 且跨租户不可见")
    void documentProcessingRunWritesUnderStrictNonDefaultTenant() {
        DocumentProcessingRunRepository repo = new DocumentProcessingRunRepository(appJdbc);
        UUID jobId = UUID.randomUUID();
        long profileId = admin.queryForObject("""
                INSERT INTO rag_embedding_profiles
                    (profile_key, provider, model_name, model_revision, dimensions, distance_metric, normalization)
                VALUES ('strict-write-test', 'test', 'test-model', 'v1', 1024, 'COSINE', 'PROVIDER_DEFAULT')
                ON CONFLICT (profile_key) DO UPDATE SET model_name = EXCLUDED.model_name
                RETURNING id
                """, Long.class);
        UUID batchId = UUID.randomUUID();
        admin.update("""
                INSERT INTO rag_embedding_jobs (
                    id, batch_id, document_id, embedding_profile_id, content_hash, document_version,
                    status, attempt_count, max_attempts, available_at, request_generation,
                    document_kind, chunker_version, tenant_id)
                VALUES (?, ?, ?, ?, ?, 1, 'QUEUED', 0, 3, NOW(), 1, 'TEXT', 'bounded-v3', 'tenant-a')
                """, jobId, batchId, docIdA, profileId, "a".repeat(64));

        OffsetDateTime now = OffsetDateTime.now();
        EmbeddingJob job = new EmbeddingJob(
                jobId, batchId, docIdA, profileId, false, "a".repeat(64), 1L,
                EmbeddingJobStatus.QUEUED, 0, 3, now, null, null, null, null,
                now, null, null, now, "DOCUMENT_UPSERT", "actor-a",
                1L, "TEXT", "bounded-v3", null, "tenant-a");

        TenantContext.set(new TenantContext("tenant-a", "actor-a", TenantMode.STRICT));
        var run = repo.ensureForJob(job, "DOCUMENT_UPSERT", "actor-a", null, false);
        assertNotNull(run);
        Long stagesA = appJdbc.queryForObject(
                "SELECT count(*) FROM rag_document_processing_stages WHERE run_id = ?",
                Long.class, run.id());
        assertEquals(5L, stagesA);

        TenantContext.clear();
        TenantContext.set(new TenantContext("tenant-b", "actor-b", TenantMode.STRICT));
        Long visibleRunsB = appJdbc.queryForObject(
                "SELECT count(*) FROM rag_document_processing_runs WHERE id = ?",
                Long.class, run.id());
        Long visibleStagesB = appJdbc.queryForObject(
                "SELECT count(*) FROM rag_document_processing_stages WHERE run_id = ?",
                Long.class, run.id());
        assertEquals(0L, visibleRunsB);
        assertEquals(0L, visibleStagesB);
    }

    @Test
    @DisplayName("IntegrationObservationRecorder 混合双租户观测后按租户分组刷盘，零串写零 RLS 违例")
    void integrationObservationRecorderFlushesMultiTenantBatchesWithoutCrossTenantLeak() {
        RagProperties props = new RagProperties();
        props.getIntegrationObservability().setEnabled(true);
        IntegrationObservationRepository repo = new IntegrationObservationRepository(appJdbc);
        IntegrationObservationRecorder recorder = new IntegrationObservationRecorder(
                repo, props, new SimpleMeterRegistry());

        Instant bucket = Instant.now();
        TenantContext.set(new TenantContext("tenant-a", "actor-a", TenantMode.STRICT));
        recorder.record(new IntegrationObservation(
                bucket, "DATABASE_API_KEY", "key-a",
                IntegrationOperation.JSON_RECORD_UPSERT, 200, 15, List.of(collectionIdA)));
        TenantContext.clear();

        TenantContext.set(new TenantContext("tenant-b", "actor-b", TenantMode.STRICT));
        recorder.record(new IntegrationObservation(
                bucket, "DATABASE_API_KEY", "key-b",
                IntegrationOperation.JSON_RECORD_SEARCH, 200, 22, List.of(collectionIdB)));
        TenantContext.clear();

        // 模拟后台/停机线程（无 TenantContext）直接触发 flush
        int flushed = recorder.flush();
        assertEquals(2, flushed);
        assertEquals(0L, recorder.droppedEvents());

        TenantContext.set(new TenantContext("tenant-a", "actor-a", TenantMode.STRICT));
        assertEquals(1L, appJdbc.queryForObject(
                "SELECT count(*) FROM rag_api_collection_operation_hourly WHERE collection_id = ?",
                Long.class, collectionIdA));
        assertEquals(0L, appJdbc.queryForObject(
                "SELECT count(*) FROM rag_api_collection_operation_hourly WHERE collection_id = ?",
                Long.class, collectionIdB));
        TenantContext.clear();

        TenantContext.set(new TenantContext("tenant-b", "actor-b", TenantMode.STRICT));
        assertEquals(1L, appJdbc.queryForObject(
                "SELECT count(*) FROM rag_api_collection_operation_hourly WHERE collection_id = ?",
                Long.class, collectionIdB));
        assertEquals(0L, appJdbc.queryForObject(
                "SELECT count(*) FROM rag_api_collection_operation_hourly WHERE collection_id = ?",
                Long.class, collectionIdA));
    }
}
