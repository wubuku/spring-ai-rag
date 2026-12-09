package com.springairag.core.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.springairag.api.dto.CollectionPurgeApplyRequest;
import com.springairag.api.dto.CollectionPurgePreviewResponse;
import com.springairag.api.dto.CollectionPurgeResultResponse;
import com.springairag.api.dto.RetrievalConfig;
import com.springairag.api.dto.RetrievalResult;
import com.springairag.api.kg.GraphEvidenceRef;
import com.springairag.api.kg.GraphExpansionRequest;
import com.springairag.api.kg.GraphExpansionResult;
import com.springairag.api.kg.GraphRetrievalScope;
import com.springairag.core.config.EmbeddingProfile;
import com.springairag.core.config.RagProperties;
import com.springairag.core.domainmodel.DddmlUnit;
import com.springairag.core.domainmodel.DddmlUnitDecomposer;
import com.springairag.core.domainmodel.DddmlYamlParser;
import com.springairag.core.filter.ApiKeyAuthFilter;
import com.springairag.core.kg.DddmlGraphProjectionHook;
import com.springairag.core.kg.DddmlGraphProjector;
import com.springairag.core.kg.KgProjectionJobWorker;
import com.springairag.core.kg.PostgresAdjacencyGraphStore;
import com.springairag.core.properties.RagDomainModelProperties;
import com.springairag.core.repository.RagCollectionRepository;
import com.springairag.core.retrieval.HybridRetrieverService;
import com.springairag.core.retrieval.RetrievalBranchStage;
import com.springairag.core.retrieval.RetrievalFilters;
import com.springairag.core.retrieval.RetrievalOutcome;
import com.springairag.core.retrieval.RetrievalScope;
import com.springairag.core.service.CollectionPurgeAuthorization;
import com.springairag.core.service.CollectionPurgeService;
import com.springairag.core.service.LongRunningOperationService;
import com.springairag.core.util.DigestUtils;
import org.flywaydb.core.Flyway;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Real PostgreSQL end-to-end integration tests for V93 PG-KG schema, RLS,
 * two-layer DDDML decomposition & deterministic KG projection, bounded 1-2 hop
 * traversal with ACL & tenant isolation, 3-channel HybridRetrieverService RRF
 * with EvidenceSnapshot hydration, lock-free CAS job worker, and CollectionPurgeService cleanup.
 *
 * <p>Run with {@code -Ddddml-kg.it.enabled=true}.
 */
@EnabledIfSystemProperty(named = "dddml-kg.it.enabled", matches = "true")
class DddmlSyncAndKgPostgresIntegrationTest {

    private static final List<String> V93_KG_TABLES = List.of(
            "rag_kg_predicate",
            "rag_kg_entity",
            "rag_kg_entity_alias",
            "rag_kg_fact",
            "rag_kg_fact_evidence",
            "rag_kg_entity_mention",
            "rag_kg_extraction_state",
            "rag_kg_extraction_job"
    );

    private static final String SAMPLE_DDDML_YAML = """
            aggregates:
              Order:
                module: commerce
                description: Customer sales order aggregate
                properties:
                  totalAmount:
                    type: Money
                methods:
                  Confirm:
                    description: Confirms a pending order
                    event: OrderConfirmed
              Inventory:
                module: warehouse
                description: Warehouse stock aggregate
                methods:
                  Reserve:
                    description: Reserves stock after order confirmation
                    triggeredBy: OrderConfirmed
                    event: InventoryReserved
            valueObjects:
              Money:
                description: Monetary value with currency
                properties:
                  amount:
                    type: BigDecimal
                  currency:
                    type: String
            """;

    private static PostgreSQLContainer<?> postgres;
    private static DataSource dataSource;
    private JdbcTemplate jdbc;
    private TransactionTemplate txTemplate;
    private ObjectMapper objectMapper;
    private DddmlYamlParser yamlParser;
    private DddmlUnitDecomposer decomposer;
    private DddmlGraphProjector projector;
    private PostgresAdjacencyGraphStore graphStore;
    private LocalContainerEntityManagerFactoryBean entityManagerFactory;

    @BeforeAll
    static void startDatabase() {
        assumeTrue(Boolean.getBoolean("dddml-kg.it.enabled"),
                "Set -Ddddml-kg.it.enabled=true to run DDDML & PG-KG integration tests");
        try {
            assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                    "Docker is unavailable for PostgreSQL integration tests");
        } catch (RuntimeException unavailable) {
            assumeTrue(false, "Docker is unavailable: " + unavailable.getMessage());
        }
        String image = System.getProperty(
                "testcontainers.pg.image",
                System.getenv().getOrDefault("TESTCONTAINERS_PG_IMAGE", "pgvector/pgvector:pg16"));
        postgres = new PostgreSQLContainer<>(
                DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("spring_ai_rag_dddml_kg_test")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();
        PGSimpleDataSource pg = new PGSimpleDataSource();
        pg.setUrl(postgres.getJdbcUrl());
        pg.setUser(postgres.getUsername());
        pg.setPassword(postgres.getPassword());
        dataSource = pg;
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void resetDatabase() {
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .cleanDisabled(false)
                .load()
                .clean();
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();
        jdbc = new JdbcTemplate(dataSource);
        txTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        objectMapper = new ObjectMapper().findAndRegisterModules();
        RagProperties props = new RagProperties();
        yamlParser = new DddmlYamlParser(objectMapper, props);
        decomposer = new DddmlUnitDecomposer(objectMapper, props);
        projector = new DddmlGraphProjector(jdbc);
        graphStore = new PostgresAdjacencyGraphStore(jdbc);
    }

    @AfterEach
    void tearDownJpa() {
        if (entityManagerFactory != null) {
            entityManagerFactory.destroy();
            entityManagerFactory = null;
        }
    }

    @Test
    void v93MigrationCreatesAllEightTenantPrivateTablesWithForceRls() {
        for (String table : V93_KG_TABLES) {
            Map<String, Object> rel = jdbc.queryForMap("""
                    SELECT relrowsecurity, relforcerowsecurity
                    FROM pg_class
                    WHERE relname = ? AND relnamespace = 'public'::regnamespace
                    """, table);
            assertEquals(Boolean.TRUE, rel.get("relrowsecurity"), table + " must ENABLE RLS");
            assertEquals(Boolean.TRUE, rel.get("relforcerowsecurity"), table + " must FORCE RLS");

            Integer policyCount = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM pg_policies
                    WHERE schemaname = 'public' AND tablename = ? AND policyname = 'tenant_isolation'
                    """, Integer.class, table);
            assertEquals(1, policyCount, table + " must have tenant_isolation RLS policy");
        }
    }

    @Test
    void deterministicKgProjectionAndInvalidationPruneOrphansCleanly() {
        long colId = insertCollection("dddml-proj");
        ProjectedBatch batch = projectSampleDddml(colId, "models/commerce.yaml", SAMPLE_DDDML_YAML);

        assertTrue(batch.outcome().projected());
        assertTrue(batch.outcome().entitiesUpserted() >= 5);
        assertTrue(batch.outcome().factsUpserted() >= 4);

        assertEquals(batch.units().size(), count(
                "SELECT COUNT(*) FROM rag_kg_extraction_state WHERE collection_id = ? AND status = 'READY'",
                colId));
        assertTrue(count(
                "SELECT COUNT(*) FROM rag_kg_fact WHERE collection_id = ? AND predicate_code = 'EMITS_EVENT'",
                colId) >= 2);
        assertTrue(count(
                "SELECT COUNT(*) FROM rag_kg_fact WHERE collection_id = ? AND predicate_code = 'TRIGGERS_METHOD'",
                colId) >= 1);

        // Invalidate every projected document and verify orphan facts/entities are pruned
        txTemplate.executeWithoutResult(status -> {
            for (DddmlGraphProjectionHook.ProjectedUnitDocument u : batch.projectedUnits()) {
                projector.invalidateDocumentInCurrentTransaction(u.documentId());
            }
        });

        assertEquals(0L, count("SELECT COUNT(*) FROM rag_kg_fact WHERE collection_id = ?", colId));
        assertEquals(0L, count("SELECT COUNT(*) FROM rag_kg_entity WHERE collection_id = ?", colId));
        assertEquals(batch.units().size(), count(
                "SELECT COUNT(*) FROM rag_kg_extraction_state WHERE collection_id = ? AND status = 'INVALIDATED'",
                colId));
    }

    @Test
    void graphStoreTraversesTwoHopsAndEnforcesCollectionAndTenantIsolation() {
        long colA = insertCollection("commerce-col-a");
        long colB = insertCollection("billing-col-b");
        projectSampleDddml(colA, "models/commerce.yaml", SAMPLE_DDDML_YAML);

        String secretBillingYaml = """
                aggregates:
                  SecretBilling:
                    description: Confidential billing ledger
                    methods:
                      SettleInvoice:
                        description: Settles secret invoice
                        event: SecretInvoiceSettled
                """;
        projectSampleDddml(colB, "models/billing.yaml", secretBillingYaml);

        // 1. Expand from Order.Confirm scoped to colA -> should traverse Order.Confirm -> OrderConfirmed -> Inventory.Reserve
        GraphExpansionResult colAResult = graphStore.expand(new GraphExpansionRequest(
                "Order.Confirm",
                List.of(),
                new GraphRetrievalScope(
                        GraphRetrievalScope.CollectionFilter.SELECTED,
                        List.of(colA),
                        List.of(),
                        null,
                        false),
                2, 8, 50, 200, 20, 1000));

        assertTrue(colAResult.seedEntityCount() >= 1, "Order.Confirm seed must resolve");
        assertTrue(colAResult.visitedNodeCount() >= 3, "2-hop traversal must reach OrderConfirmed and Inventory.Reserve");
        assertFalse(colAResult.evidence().isEmpty());
        assertTrue(colAResult.evidence().stream().allMatch(e -> e.collectionId() == colA),
                "All evidence must belong strictly to colA");
        boolean reachedInventory = colAResult.evidence().stream()
                .flatMap(e -> e.matchedEntities().stream())
                .anyMatch(name -> name.contains("Inventory") || name.contains("Reserve"));
        assertTrue(reachedInventory, "2-hop expansion must reach Inventory.Reserve via OrderConfirmed");

        // 2. Cross-collection ACL check: querying SecretBilling scoped to colA must return 0 seeds/nodes/evidence
        GraphExpansionResult crossCollection = graphStore.expand(new GraphExpansionRequest(
                "SecretBilling SettleInvoice",
                List.of(),
                new GraphRetrievalScope(
                        GraphRetrievalScope.CollectionFilter.SELECTED,
                        List.of(colA),
                        List.of(),
                        null,
                        false),
                2, 8, 50, 200, 20, 1000));
        assertEquals(0, crossCollection.seedEntityCount(), "No cross-collection seed leak allowed");
        assertEquals(0, crossCollection.visitedNodeCount(), "No cross-collection node leak allowed");
        assertTrue(crossCollection.evidence().isEmpty(), "No cross-collection evidence leak allowed");

        // 3. Cross-tenant RLS isolation check using a non-BYPASSRLS role
        jdbc.execute("""
                DO $$
                BEGIN
                    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'rag_kg_rls_probe') THEN
                        CREATE ROLE rag_kg_rls_probe NOLOGIN NOBYPASSRLS;
                    END IF;
                END $$;
                """);
        jdbc.execute("GRANT USAGE ON SCHEMA public TO rag_kg_rls_probe");
        jdbc.execute("GRANT SELECT ON ALL TABLES IN SCHEMA public TO rag_kg_rls_probe");

        Long visibleInOtherTenant = txTemplate.execute(status -> {
            jdbc.execute("SET LOCAL ROLE rag_kg_rls_probe");
            jdbc.execute("SELECT set_config('app.current_tenant_id', 'tenant-isolated', true)");
            return jdbc.queryForObject("SELECT COUNT(*) FROM rag_kg_entity", Long.class);
        });
        assertEquals(0L, visibleInOtherTenant, "FORCE RLS must hide default-tenant KG entities from other tenants");
    }

    @Test
    void hybridRetrieverIntegratesGraphChannelWithEvidenceSnapshotAndZeroRegression() {
        long colId = insertCollection("hybrid-kg");
        long profileId = insertProfile();
        ProjectedBatch batch = projectSampleDddml(colId, "models/commerce.yaml", SAMPLE_DDDML_YAML);

        // Seed both a stale generation=1 chunk and the active generation=2 chunk so real PostgreSQL
        // verifies hydrateGraphEvidence binds c.local_index_generation = s.local_index_generation
        for (DddmlGraphProjectionHook.ProjectedUnitDocument u : batch.projectedUnits()) {
            jdbc.update("""
                    INSERT INTO rag_document_chunks (
                        document_id, local_index_generation, content_hash,
                        chunker_version, chunk_text, chunk_index, chunk_start_pos, chunk_end_pos
                    ) VALUES (?, 1, ?, 'json-record-v1:single', ?, 0, 0, 50)
                    """, u.documentId(), u.contentHash(), "STALE_GEN_1 " + u.unitName());
            jdbc.update("""
                    INSERT INTO rag_document_chunks (
                        document_id, local_index_generation, content_hash,
                        chunker_version, chunk_text, chunk_index, chunk_start_pos, chunk_end_pos
                    ) VALUES (?, 2, ?, 'json-record-v1:single', ?, 0, 0, 50)
                    """, u.documentId(), u.contentHash(), "ACTIVE_GEN_2 DDDML unit " + u.unitName());
            jdbc.update("""
                    INSERT INTO rag_document_local_index_state (
                        document_id, local_index_status, content_hash,
                        chunker_version, local_index_generation, chunk_count
                    ) VALUES (?, 'READY', ?, 'json-record-v1:single', 2, 1)
                    """, u.documentId(), u.contentHash());
        }

        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        when(embeddingModel.embed(anyString())).thenReturn(unitVector(1024));

        RagProperties props = new RagProperties();
        props.getRetrieval().setFulltextEnabled(false);
        props.getKg().setEnabled(true);
        props.getKg().getRetrieval().setWeight(0.5f);

        EmbeddingProfile profile = new EmbeddingProfile(
                profileId, "kg-test-profile", "test", "test-model", "v1",
                1024, "COSINE", "PROVIDER_DEFAULT", true);
        HybridRetrieverService retriever = new HybridRetrieverService(
                embeddingModel, () -> profile, jdbc, props, null, Runnable::run);
        retriever.setGraphStore(graphStore);

        RetrievalScope scope = RetrievalScope.selectedCollections(List.of(colId), List.of(), null);
        RetrievalConfig config = RetrievalConfig.builder()
                .maxResults(5)
                .minScore(0.0)
                .useHybridSearch(false)
                .useRerank(false)
                .build();

        // When graphExpansionOverride=FALSE -> zero-regression (no vector rows -> 0 results, no GRAPH stage)
        RetrievalOutcome bypassed = retriever.searchInScopeDetailed(
                "Order.Confirm", scope, null, 5, config, RetrievalFilters.none(), Boolean.FALSE);
        assertTrue(bypassed.results().isEmpty());
        assertTrue(bypassed.branchStages().stream().noneMatch(s -> RetrievalBranchStage.GRAPH.equals(s.branch())));

        // When graphExpansionOverride=TRUE -> GRAPH stage executes and hydrates EvidenceSnapshot fields
        RetrievalOutcome withGraph = retriever.searchInScopeDetailed(
                "Order.Confirm", scope, null, 5, config, RetrievalFilters.none(), Boolean.TRUE);
        assertFalse(withGraph.results().isEmpty(), "Graph channel must return hydrated evidence chunks");
        assertTrue(withGraph.branchStages().stream().anyMatch(
                s -> RetrievalBranchStage.GRAPH.equals(s.branch()) && RetrievalBranchStage.SUCCESS.equals(s.status())));
        RetrievalResult first = withGraph.results().getFirst();
        assertNotNull(first.getTitle());
        assertEquals(colId, first.getCollectionId());
        assertTrue(first.getChunkText().startsWith("ACTIVE_GEN_2 "),
                "Graph hydration must select active local_index_generation=2 chunk, got: " + first.getChunkText());
        assertTrue(withGraph.results().stream().noneMatch(r -> r.getChunkText().startsWith("STALE_GEN_1 ")),
                "Stale generation chunks must never be hydrated");
        assertNotNull(first.getEvidenceSnapshot(), "Hydrated graph result must carry EvidenceSnapshot");
        assertEquals("KEYWORD", first.getEvidenceSnapshot().indexKind());
        assertEquals(2L, first.getEvidenceSnapshot().generation());
        assertNotNull(first.getEvidenceSnapshot().contentHash());
    }

    @Test
    void kgProjectionJobWorkerSupportsLockFreeCasClaimRetryAndSuccess() {
        long colId = insertCollection("kg-worker");
        long docId = insertJsonDocument(colId, "dddml:unit:Order", "Order", "Order text", "h".repeat(64));

        RagProperties props = new RagProperties();
        props.getKg().getWorker().setMaxAttempts(2);
        KgProjectionJobWorker worker = new KgProjectionJobWorker(jdbc, props);

        UUID jobId = worker.enqueueJob(colId, docId, 1L, "h".repeat(64), DddmlGraphProjector.EXTRACTOR_VERSION);
        assertNotNull(jobId);

        List<KgProjectionJobWorker.ClaimedJob> batch1 = worker.claimNextBatch("worker-1", 5, 60);
        assertEquals(1, batch1.size());
        KgProjectionJobWorker.ClaimedJob claimed = batch1.getFirst();
        assertEquals(jobId, claimed.id());
        assertEquals(1, claimed.attemptCount());

        // Stale CAS version must fail
        assertFalse(worker.markSucceeded(jobId, claimed.version() - 1));

        // First failure transitions back to QUEUED
        assertTrue(worker.markFailedOrRetry(jobId, claimed.version(), claimed.attemptCount(), claimed.maxAttempts(), "transient"));
        assertEquals("QUEUED", jdbc.queryForObject(
                "SELECT status FROM rag_kg_extraction_job WHERE id = ?", String.class, jobId));

        // Make immediately eligible and reclaim, then succeed
        jdbc.update("UPDATE rag_kg_extraction_job SET next_attempt_at = CURRENT_TIMESTAMP - INTERVAL '1 second' WHERE id = ?", jobId);
        List<KgProjectionJobWorker.ClaimedJob> batch2 = worker.claimNextBatch("worker-2", 5, 60);
        assertEquals(1, batch2.size());
        assertTrue(worker.markSucceeded(jobId, batch2.getFirst().version()));
        assertEquals("SUCCEEDED", jdbc.queryForObject(
                "SELECT status FROM rag_kg_extraction_job WHERE id = ?", String.class, jobId));
    }

    @Test
    void collectionPurgeCleansAllSevenCollectionScopedKgTables() {
        long targetCol = insertCollection("purge-kg-target");
        long otherCol = insertCollection("purge-kg-other");
        ProjectedBatch targetBatch = projectSampleDddml(targetCol, "models/target.yaml", SAMPLE_DDDML_YAML);
        projectSampleDddml(otherCol, "models/other.yaml", SAMPLE_DDDML_YAML);

        RagProperties props = new RagProperties();
        props.getCollectionPurge().setEnabled(true);
        props.getCollectionPurge().setAllowAuthDisabled(true);
        KgProjectionJobWorker worker = new KgProjectionJobWorker(jdbc, props);
        worker.enqueueJob(targetCol, targetBatch.projectedUnits().getFirst().documentId(), 1L,
                targetBatch.projectedUnits().getFirst().contentHash(), DddmlGraphProjector.EXTRACTOR_VERSION);

        entityManagerFactory = new LocalContainerEntityManagerFactoryBean();
        entityManagerFactory.setDataSource(dataSource);
        entityManagerFactory.setPackagesToScan("com.springairag.core.entity");
        entityManagerFactory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        entityManagerFactory.setJpaPropertyMap(Map.of(
                "hibernate.hbm2ddl.auto", "none",
                "hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect",
                "hibernate.physical_naming_strategy", CamelCaseToUnderscoresNamingStrategy.class.getName()));
        entityManagerFactory.afterPropertiesSet();
        JpaTransactionManager jpaTxManager = new JpaTransactionManager(entityManagerFactory.getObject());
        var em = SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory.getObject());
        RagCollectionRepository collectionRepo = new JpaRepositoryFactory(em)
                .getRepository(RagCollectionRepository.class);
        CollectionPurgeAuthorization auth = new CollectionPurgeAuthorization(props);
        LongRunningOperationService opService = new LongRunningOperationService(jdbc, objectMapper, auth, jpaTxManager);
        CollectionPurgeService purgeService = new CollectionPurgeService(
                jdbc, objectMapper, collectionRepo, auth, props, jpaTxManager, opService);

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("127.0.0.1");
        req.setAttribute(ApiKeyAuthFilter.AUTHENTICATED_PRINCIPAL_TYPE, ApiKeyAuthFilter.PRINCIPAL_ENVIRONMENT_ROOT);

        CollectionPurgePreviewResponse preview = purgeService.preview("purge-kg-target", req);
        CollectionPurgeResultResponse result = purgeService.apply(new CollectionPurgeApplyRequest(
                preview.collectionKey(),
                preview.previewId(),
                preview.confirmationToken(),
                preview.fingerprint(),
                preview.collectionVersion(),
                preview.chatCommitFenceVersion()), req);
        assertEquals("RETIRED", result.status());

        for (String table : List.of(
                "rag_kg_fact_evidence",
                "rag_kg_entity_mention",
                "rag_kg_extraction_state",
                "rag_kg_extraction_job",
                "rag_kg_fact",
                "rag_kg_entity_alias",
                "rag_kg_entity")) {
            assertEquals(0L, count("SELECT COUNT(*) FROM " + table + " WHERE collection_id = ?", targetCol),
                    table + " must have 0 rows left for purged collection");
        }
        assertTrue(count("SELECT COUNT(*) FROM rag_kg_entity WHERE collection_id = ?", otherCol) > 0,
                "Unrelated collection KG rows must remain intact");
    }

    private ProjectedBatch projectSampleDddml(long colId, String filePath, String yaml) {
        ObjectNode root = yamlParser.parse(yaml);
        List<DddmlUnit> units = decomposer.decompose(filePath, root, Map.of("repo_name", "test-repo"));
        List<DddmlGraphProjectionHook.ProjectedUnitDocument> projectedDocs = new ArrayList<>();
        for (DddmlUnit unit : units) {
            String hash = DigestUtils.sha256(unit.retrievalText());
            long docId = insertJsonDocument(colId, unit.externalId(), unit.title(), unit.retrievalText(), hash);
            projectedDocs.add(new DddmlGraphProjectionHook.ProjectedUnitDocument(
                    docId, 1L, hash, unit.unitType(), unit.unitName(), unit.externalId(), unit.jsonbPayload()));
        }
        DddmlGraphProjectionHook.ProjectionOutcome outcome = txTemplate.execute(
                status -> projector.projectInCurrentTransaction(colId, filePath, root, projectedDocs));
        assertNotNull(outcome);
        return new ProjectedBatch(units, projectedDocs, outcome);
    }

    private long insertCollection(String key) {
        Long id = jdbc.queryForObject("""
                INSERT INTO rag_collection (collection_key, name, dimensions)
                VALUES (?, ?, 1024) RETURNING id
                """, Long.class, key, "Collection " + key);
        assertNotNull(id);
        return id;
    }

    private long insertProfile() {
        Long id = jdbc.queryForObject("""
                INSERT INTO rag_embedding_profiles (
                    profile_key, provider, model_name, model_revision,
                    dimensions, distance_metric, normalization, enabled
                ) VALUES (?, 'test', 'test-model', 'v1', 1024, 'COSINE', 'PROVIDER_DEFAULT', true)
                RETURNING id
                """, Long.class, "kg-prof-" + UUID.randomUUID());
        assertNotNull(id);
        return id;
    }

    private long insertJsonDocument(long colId, String externalId, String title, String content, String hash) {
        Long id = jdbc.queryForObject("""
                INSERT INTO rag_documents (
                    collection_id, title, content, document_type,
                    external_id, source_namespace, source_revision,
                    content_hash, enabled, processing_status, document_revision
                ) VALUES (?, ?, ?, 'json-record', ?, 'default', 'rev-1', ?, TRUE, 'COMPLETED', 1)
                RETURNING id
                """, Long.class, colId, title, content, externalId, hash);
        assertNotNull(id);
        return id;
    }

    private long count(String sql, Object... args) {
        Long v = jdbc.queryForObject(sql, Long.class, args);
        return v == null ? 0L : v;
    }

    private static float[] unitVector(int dim) {
        float[] v = new float[dim];
        v[0] = 1.0f;
        return v;
    }

    private record ProjectedBatch(
            List<DddmlUnit> units,
            List<DddmlGraphProjectionHook.ProjectedUnitDocument> projectedUnits,
            DddmlGraphProjectionHook.ProjectionOutcome outcome) {
    }
}
