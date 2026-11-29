package com.springairag.core.integration.externalcas;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.dto.ExternalDocumentUpsertRequest;
import com.springairag.api.enums.EmbeddingPolicy;
import com.springairag.core.config.RagProperties;
import com.springairag.core.embeddingjob.EmbeddingDispatchService;
import com.springairag.core.entity.RagDocument;
import com.springairag.core.repository.RagDocumentRepository;
import com.springairag.core.service.CollectionIdentityResolver;
import com.springairag.core.service.DocumentChunkingService;
import com.springairag.core.service.DocumentDerivationDescriptorProvider;
import com.springairag.core.service.DocumentEmbedService;
import com.springairag.core.service.DocumentLifecycleService;
import com.springairag.core.service.DocumentMutationService;
import com.springairag.core.service.DocumentVersionService;
import com.springairag.core.service.KeywordIndexPersistenceService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 规划 §5 D3 / §7.1：墓碑化在真实 PostgreSQL 上清空派生索引。
 *
 * <p>显式 opt-in：{@code -Dderived-cleanup.it.enabled=true}。覆盖：
 * 墓碑后 {@code rag_embeddings} / {@code rag_document_chunks} 归零、
 * {@code rag_document_local_index_state} 置 NOT_REQUESTED、主行与 sourceRevision 保留；
 * 新 revision 重新 upsert 后派生索引自动重建。</p>
 */
@EnabledIfSystemProperty(named = "derived-cleanup.it.enabled", matches = "true")
@SpringBootTest(classes = TombstoneDerivedIndexCleanupPostgresIntegrationTest.TestApplication.class)
@DisplayName("Tombstone derived-index cleanup (real PostgreSQL)")
class TombstoneDerivedIndexCleanupPostgresIntegrationTest {

    private static PostgreSQLContainer<?> postgres;
    private static DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DocumentMutationService mutationService;
    @Autowired
    private KeywordIndexPersistenceService keywordIndexService;
    @Autowired
    private RagDocumentRepository documents;
    @Autowired
    private CollectionIdentityResolver collectionResolver;

    @BeforeAll
    static void startDatabase() {
        String image = System.getProperty("testcontainers.pg.image",
                System.getenv().getOrDefault("TESTCONTAINERS_PG_IMAGE", "pgvector/pgvector:pg16"));
        postgres = new PostgreSQLContainer<>(DockerImageName.parse(image)
                .asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("spring_ai_rag_derived_cleanup_test")
                .withUsername("postgres")
                .withPassword("postgres");
        postgres.start();

        PGSimpleDataSource migrationDs = new PGSimpleDataSource();
        migrationDs.setURL(postgres.getJdbcUrl());
        migrationDs.setUser(postgres.getUsername());
        migrationDs.setPassword(postgres.getPassword());
        Flyway.configure().dataSource(migrationDs)
                .locations("classpath:db/migration").load().migrate();
        dataSource = migrationDs;
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.flyway.enabled", () -> "false");
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM rag_document_chunks");
        jdbc.update("DELETE FROM rag_embeddings");
        jdbc.update("DELETE FROM rag_document_local_index_state");
        jdbc.update("DELETE FROM rag_documents");
        jdbc.update("DELETE FROM rag_collection");
    }

    @Test
    @DisplayName("墓碑化清空派生索引，新 revision 复活后自动重建")
    void tombstoneClearsDerivedIndexesAndRevivalRebuildsThem() {
        long collectionId = insertCollection();
        long documentId = insertDocument(collectionId, "doc-1", "rev-1");
        insertEmbedding(documentId, collectionId);
        insertChunk(documentId);
        insertLocalIndexState(documentId);

        assertEquals(1L, embeddingCount(documentId));
        assertEquals(1L, chunkCount(documentId));

        mutationService.tombstoneExternal(
                "kb", "default", "doc-1", "rev-2", "rev-1", false);

        // 派生行必须归零：墓碑向量不再占用 HNSW 扫描配额，关键词分块不再被全文命中。
        assertEquals(0L, embeddingCount(documentId));
        assertEquals(0L, chunkCount(documentId));
        assertEquals("NOT_REQUESTED", localIndexStatus(documentId));
        // 主行与外部 CAS 语义不变。
        assertEquals("rev-2", sourceRevision(documentId));
        assertEquals(Boolean.FALSE, enabled(documentId));

        // 复活：新 revision 重新 upsert，派生索引按既有策略重建。
        // 关键词派生只在非 SKIP 策略下触发（ensureLocalForNonSkipMutation），
        // 因此这里用 ASYNC：向量由 embedding job 负责，关键词分块同步重建。
        mutationService.upsertExternal(upsertRequest("doc-1", "rev-3", "rev-2", EmbeddingPolicy.ASYNC));
        assertEquals("rev-3", sourceRevision(documentId));
        assertTrue(chunkCount(documentId) >= 1,
                "复活后关键词分块必须重建（hasFreshLocalIndex 为 false 时自动重建）");
    }

    private ExternalDocumentUpsertRequest upsertRequest(
            String externalId, String revision, String expected) {
        return upsertRequest(externalId, revision, expected, EmbeddingPolicy.SKIP);
    }

    private ExternalDocumentUpsertRequest upsertRequest(
            String externalId, String revision, String expected, EmbeddingPolicy policy) {
        var request = new ExternalDocumentUpsertRequest();
        request.setCollectionKey("kb");
        request.setExternalId(externalId);
        request.setSourceRevision(revision);
        request.setExpectedSourceRevision(expected);
        request.setTitle("title");
        request.setContent("content for chunking");
        request.setSource("connector://x");
        request.setDocumentType("text");
        request.setEmbed(false);
        request.setEmbeddingPolicy(policy);
        return request;
    }

    private long insertCollection() {
        return jdbc.queryForObject(
                "INSERT INTO rag_collection (collection_key, name, tenant_id) "
                        + "VALUES ('kb', 'kb', 'default') RETURNING id",
                Long.class);
    }

    private long insertDocument(long collectionId, String externalId, String revision) {
        return jdbc.queryForObject(
                "INSERT INTO rag_documents (collection_id, source_namespace, external_id, "
                        + "source_revision, title, content, content_hash, document_type, "
                        + "enabled, tenant_id) "
                        + "VALUES (?, 'default', ?, ?, 'title', 'content for chunking', ?, "
                        + "'text', TRUE, 'default') RETURNING id",
                Long.class, collectionId, externalId, revision,
                com.springairag.core.util.DigestUtils.sha256("content for chunking"));
    }

    private void insertEmbedding(long documentId, long collectionId) {
        jdbc.update("INSERT INTO rag_embedding_profiles (id, profile_key, provider, "
                        + "model_name, model_revision, dimensions, distance_metric, "
                        + "normalization, enabled) VALUES (1, 'cleanup-bge-m3', 'test', "
                        + "'bge-m3', 'r1', 1024, 'cosine', 'normalize', TRUE) "
                        + "ON CONFLICT DO NOTHING");
        jdbc.update("INSERT INTO rag_embeddings (document_id, chunk_index, chunk_text, "
                        + "embedding_1024, tenant_id, embedding_profile_id) "
                        + "VALUES (?, 0, 'chunk', CAST(? AS vector), 'default', 1)",
                documentId, "[" + "0.1,".repeat(1023) + "0.1]");
    }

    private void insertChunk(long documentId) {
        jdbc.update("INSERT INTO rag_document_chunks (document_id, local_index_generation, "
                        + "content_hash, chunker_version, chunk_text, chunk_index, chunk_start_pos, "
                        + "chunk_end_pos) VALUES (?, 1, ?, 'bounded-v3:1000:100:100:1000000:20000', "
                        + "'chunk', 0, 0, 5)",
                documentId,
                com.springairag.core.util.DigestUtils.sha256("content for chunking"));
    }

    private void insertLocalIndexState(long documentId) {
        jdbc.update("INSERT INTO rag_document_local_index_state (document_id, content_hash, "
                        + "chunker_version, local_index_generation, local_index_status, chunk_count, "
                        + "updated_at) VALUES (?, ?, 'bounded-v3:1000:100:100:1000000:20000', 1, "
                        + "'READY', 1, CURRENT_TIMESTAMP)",
                documentId,
                com.springairag.core.util.DigestUtils.sha256("content for chunking"));
    }

    private long embeddingCount(long documentId) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM rag_embeddings WHERE document_id = ?",
                Long.class, documentId);
    }

    private long chunkCount(long documentId) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM rag_document_chunks WHERE document_id = ?",
                Long.class, documentId);
    }

    private String localIndexStatus(long documentId) {
        return jdbc.queryForObject(
                "SELECT local_index_status FROM rag_document_local_index_state WHERE document_id = ?",
                String.class, documentId);
    }

    private String sourceRevision(long documentId) {
        return jdbc.queryForObject(
                "SELECT source_revision FROM rag_documents WHERE id = ?",
                String.class, documentId);
    }

    private Boolean enabled(long documentId) {
        return jdbc.queryForObject(
                "SELECT enabled FROM rag_documents WHERE id = ?",
                Boolean.class, documentId);
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = RagDocument.class)
    @EnableJpaRepositories(basePackages = "com.springairag.core.repository")
    @EnableTransactionManagement
    @Import(DocumentMutationService.class)
    static class TestApplication {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource source) {
            return new JdbcTemplate(source);
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
            LocalContainerEntityManagerFactoryBean factory =
                    new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(source);
            factory.setPackagesToScan("com.springairag.core.entity");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of(
                    "hibernate.hbm2ddl.auto", "none",
                    "hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect"));
            return factory;
        }

        @Bean
        PlatformTransactionManager transactionManager(
                LocalContainerEntityManagerFactoryBean factory) {
            return new JpaTransactionManager(factory.getObject());
        }

        @Bean
        RagProperties ragProperties() {
            return new RagProperties();
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        DocumentDerivationDescriptorProvider descriptorProvider(RagProperties properties) {
            return new DocumentDerivationDescriptorProvider(properties);
        }

        @Bean
        DocumentChunkingService chunkingService(
                RagProperties properties,
                DocumentDerivationDescriptorProvider descriptorProvider) {
            return new DocumentChunkingService(properties, descriptorProvider);
        }

        @Bean
        KeywordIndexPersistenceService keywordIndexPersistenceService(
                JdbcTemplate jdbcTemplate,
                DocumentChunkingService chunkingService,
                DocumentDerivationDescriptorProvider descriptorProvider) {
            return new KeywordIndexPersistenceService(
                    jdbcTemplate, chunkingService, descriptorProvider);
        }

        @Bean
        CollectionIdentityResolver collectionIdentityResolver() {
            CollectionIdentityResolver resolver = mock(CollectionIdentityResolver.class);
            lenient().when(resolver.beginActiveWrite(anyLong()))
                    .thenReturn(mock(CollectionIdentityResolver.ActiveCollectionToken.class));
            lenient().when(resolver.requireActive(any(), anyString()))
                    .thenAnswer(invocation -> {
                        var collection = new com.springairag.core.entity.RagCollection();
                        collection.setId(1L);
                        collection.setCollectionKey("kb");
                        return collection;
                    });
            return resolver;
        }

        @Bean
        DocumentVersionService versionService() {
            DocumentVersionService service = mock(DocumentVersionService.class);
            lenient().when(service.forceRecordVersion(
                    any(RagDocument.class), anyString(), anyString()))
                    .thenAnswer(invocation -> {
                        var version = new com.springairag.core.entity.RagDocumentVersion();
                        version.setVersionNumber(2);
                        return version;
                    });
            return service;
        }

        @Bean
        EmbeddingDispatchService dispatchService() {
            return mock(EmbeddingDispatchService.class);
        }

        @Bean
        DocumentEmbedService documentEmbedService() {
            DocumentEmbedService service = mock(DocumentEmbedService.class);
            lenient().when(service.hasFreshEmbedding(any(RagDocument.class)))
                    .thenReturn(false);
            return service;
        }

        @Bean
        DocumentLifecycleService lifecycleService() {
            DocumentLifecycleService service = mock(DocumentLifecycleService.class);
            lenient().when(service.read(any(RagDocument.class)))
                    .thenReturn(new com.springairag.api.dto.DocumentLifecycleResponse(
                            "LIVE", "READY", "COMPLETED", "QUEUED",
                            "profile-key", null, null, null, false));
            return service;
        }
    }
}
