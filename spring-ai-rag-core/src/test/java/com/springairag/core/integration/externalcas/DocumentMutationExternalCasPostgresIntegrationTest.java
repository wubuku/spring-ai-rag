package com.springairag.core.integration.externalcas;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.dto.ExternalDocumentUpsertRequest;
import com.springairag.api.enums.EmbeddingPolicy;
import com.springairag.api.enums.ErrorCode;
import com.springairag.core.config.RagProperties;
import com.springairag.core.entity.RagCollection;
import com.springairag.core.embeddingjob.EmbeddingDispatchService;
import com.springairag.core.entity.RagDocument;
import com.springairag.core.exception.DocumentRevisionConflictException;
import com.springairag.core.repository.RagDocumentRepository;
import com.springairag.core.repository.RagEmbeddingRepository;
import com.springairag.core.service.CollectionIdentityResolver;
import com.springairag.core.service.DocumentEmbedService;
import com.springairag.core.service.DocumentLifecycleService;
import com.springairag.core.service.DocumentMutationService;
import com.springairag.core.service.DocumentVersionService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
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
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * RAG-REG-03：真实 PostgreSQL 上的显式 expectedSourceRevision / tombstone CAS 矩阵。
 *
 * <p>显式 opt-in：{@code -Dexternal-cas.it.enabled=true}。使用一次性 Testcontainers
 * 容器，不连接共享 dev 库；验证 stale expected 409、合法重放 200、同 revision 不同
 * payload 409、墓碑 409/200 与墓碑恢复。批量/并发/sync-run/relocation 的既有回归
 * 由 WP-RAG-4 的全量测试覆盖。</p>
 */
@EnabledIfSystemProperty(named = "external-cas.it.enabled", matches = "true")
@SpringBootTest(classes = DocumentMutationExternalCasPostgresIntegrationTest.TestApplication.class)
class DocumentMutationExternalCasPostgresIntegrationTest {

    private static PostgreSQLContainer<?> postgres;
    private static DataSource dataSource;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private RagDocumentRepository documents;
    @Autowired
    private DocumentMutationService service;
    @Autowired
    private CollectionIdentityResolver collectionResolver;
    @Autowired
    private DocumentVersionService versionService;
    @Autowired
    private DocumentLifecycleService lifecycleService;
    private static long collectionId;

    @BeforeAll
    static void startDatabase() {
        String image = System.getProperty("testcontainers.pg.image",
                System.getenv().getOrDefault("TESTCONTAINERS_PG_IMAGE", "pgvector/pgvector:pg16"));
        postgres = new PostgreSQLContainer<>(DockerImageName.parse(image)
                .asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("spring_ai_rag_external_cas_test")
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
        Flyway.configure().dataSource(dataSource)
                .locations("classpath:db/migration").cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(dataSource)
                .locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        collectionId = insertCollection();

        when(collectionResolver.beginActiveWrite(collectionId)).thenReturn(
                mock(CollectionIdentityResolver.ActiveCollectionToken.class));
        when(collectionResolver.requireActive(any(), anyString())).thenReturn(collection());
        lenient().when(versionService.forceRecordVersion(
                any(RagDocument.class), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    var version = new com.springairag.core.entity.RagDocumentVersion();
                    version.setVersionNumber(2);
                    return version;
                });
        lenient().when(lifecycleService.read(any(RagDocument.class)))
                .thenReturn(new com.springairag.api.dto.DocumentLifecycleResponse(
                        "LIVE", "READY", "COMPLETED", "QUEUED",
                        "profile-key", null, null, null, false));
        RagProperties properties = new RagProperties();
        properties.getDocumentLifecycle().setStrictExternalCas(true);
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(excludeName = {
            "org.springframework.ai.model.minimax.autoconfigure.MiniMaxChatAutoConfiguration",
            "org.springframework.ai.model.minimax.autoconfigure.MiniMaxEmbeddingAutoConfiguration"
    })
    @EntityScan(basePackageClasses = RagDocument.class)
    @EnableJpaRepositories(basePackageClasses = RagDocumentRepository.class)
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
        CollectionIdentityResolver collectionIdentityResolver(JdbcTemplate jdbc) {
            return mock(CollectionIdentityResolver.class);
        }

        @Bean
        RagProperties ragProperties() {
            RagProperties properties = new RagProperties();
            properties.getDocumentLifecycle().setStrictExternalCas(true);
            return properties;
        }

        @Bean
        RagEmbeddingRepository embeddingRepository() { return mock(RagEmbeddingRepository.class); }
        @Bean
        DocumentVersionService versionService() { return mock(DocumentVersionService.class); }
        @Bean
        EmbeddingDispatchService dispatchService() { return mock(EmbeddingDispatchService.class); }
        @Bean
        DocumentEmbedService embedService() { return mock(DocumentEmbedService.class); }
        @Bean
        DocumentLifecycleService lifecycleService() { return mock(DocumentLifecycleService.class); }
        @Bean
        ObjectMapper objectMapper() { return new ObjectMapper(); }
    }

    @Test
    void staleExpectedOnSameRevisionReturns409AndMatchingExpectedStillUnchanged() {
        String externalId = "cas-" + UUID.randomUUID();
        assertEquals("CREATED", service.upsertExternal(request(externalId, "rev-1", null)).action());

        DocumentRevisionConflictException stale = assertThrows(
                DocumentRevisionConflictException.class,
                () -> service.upsertExternal(request(externalId, "rev-1", "stale")));
        assertEquals(ErrorCode.DOCUMENT_REVISION_CONFLICT,
                stale.getErrorCodeEnum());
        assertTrue(stale.getMessage().contains("expectedSourceRevision does not match"));

        var replay = service.upsertExternal(request(externalId, "rev-1", "rev-1"));
        assertEquals("UNCHANGED", replay.action());
    }

    @Test
    void sameRevisionWithDifferentPayloadReturns409() {
        String externalId = "cas-" + UUID.randomUUID();
        service.upsertExternal(request(externalId, "rev-1", null));
        var different = request(externalId, "rev-1", "rev-1");
        different.setTitle("different title");
        assertThrows(DocumentRevisionConflictException.class,
                () -> service.upsertExternal(different));
    }

    @Test
    void tombstoneStrictCasAndRestoreMatrix() {
        String externalId = "del-" + UUID.randomUUID();
        service.upsertExternal(request(externalId, "rev-1", null));

        // 新 revision tombstone 缺少 expected → 409。
        assertThrows(DocumentRevisionConflictException.class,
                () -> service.tombstoneExternal("kb", "default", externalId,
                        "rev-2", null, false));
        // 错误 expected → 409。
        assertThrows(DocumentRevisionConflictException.class,
                () -> service.tombstoneExternal("kb", "default", externalId,
                        "rev-2", "stale", false));
        // 正确 expected → DELETED。
        var deleted = service.tombstoneExternal("kb", "default", externalId,
                "rev-2", "rev-1", false);
        assertEquals("DELETED", deleted.action());
        assertEquals(Boolean.FALSE, jdbc.queryForObject(
                "SELECT enabled FROM rag_documents WHERE external_id = ?",
                Boolean.class, externalId));
        assertTrue(jdbc.queryForObject(
                "SELECT source_deleted_at IS NOT NULL FROM rag_documents WHERE external_id = ?",
                Boolean.class, externalId));

        // 已墓碑同 revision 重复删除 → UNCHANGED；stale expected → 409。
        var unchanged = service.tombstoneExternal("kb", "default", externalId,
                "rev-2", "rev-2", false);
        assertEquals("UNCHANGED", unchanged.action());
        assertThrows(DocumentRevisionConflictException.class,
                () -> service.tombstoneExternal("kb", "default", externalId,
                        "rev-2", "stale", false));

        // 墓碑恢复：新 revision + expected == tombstone revision。
        var restored = service.upsertExternal(request(externalId, "rev-3", "rev-2"));
        assertEquals("UPDATED", restored.action());
        assertEquals(Boolean.TRUE, jdbc.queryForObject(
                "SELECT enabled FROM rag_documents WHERE external_id = ?",
                Boolean.class, externalId));
        assertTrue(jdbc.queryForObject(
                "SELECT source_deleted_at IS NULL FROM rag_documents WHERE external_id = ?",
                Boolean.class, externalId));
    }

    private ExternalDocumentUpsertRequest request(
            String externalId, String revision, String expected) {
        var request = new ExternalDocumentUpsertRequest();
        request.setCollectionKey("kb");
        request.setExternalId(externalId);
        request.setSourceRevision(revision);
        request.setExpectedSourceRevision(expected);
        request.setTitle("title");
        request.setContent("content");
        request.setSource("connector://x");
        request.setDocumentType("text");
        request.setEmbed(false);
        request.setEmbeddingPolicy(EmbeddingPolicy.SKIP);
        return request;
    }

    private long insertCollection() {
        return jdbc.queryForObject(
                "INSERT INTO rag_collection (collection_key, name, tenant_id) "
                        + "VALUES ('kb', 'kb', 'default') RETURNING id",
                Long.class);
    }

    private com.springairag.core.entity.RagCollection collection() {
        var collection = new com.springairag.core.entity.RagCollection();
        collection.setId(collectionId);
        collection.setCollectionKey("kb");
        return collection;
    }
}
