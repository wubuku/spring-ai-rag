package com.springairag.core.service;

import com.springairag.api.dto.DocumentDisableRequest;
import com.springairag.api.dto.DocumentRestoreRequest;
import com.springairag.api.enums.EmbeddingPolicy;
import com.springairag.core.config.RagProperties;
import com.springairag.core.embeddingjob.EmbeddingDispatchService;
import com.springairag.core.entity.RagDocument;
import com.springairag.core.entity.RagDocumentVersion;
import com.springairag.core.exception.DocumentRevisionConflictException;
import com.springairag.core.repository.RagDocumentRepository;
import com.springairag.core.repository.RagEmbeddingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 规划 §5 D3 / §7.1：墓碑与禁用必须同步清理派生索引。
 *
 * <p>墓碑文档的向量留在 {@code rag_embeddings} 里会持续占用 HNSW 迭代扫描配额，
 * 关键词分块留在 {@code rag_document_chunks} 里会被全文检索命中。清理必须与
 * 墓碑/禁用同事务，且不改变 {@code rag_documents} 主行与外部 CAS 语义。</p>
 */
class DocumentMutationServiceTombstoneCleanupTest {

    private static final long DOCUMENT_ID = 41L;

    private RagDocumentRepository documentRepository;
    private RagEmbeddingRepository embeddingRepository;
    private KeywordIndexPersistenceService keywordIndexPersistenceService;
    private DocumentVersionService versionService;
    private DocumentEmbedService documentEmbedService;
    private EmbeddingDispatchService dispatchService;
    private CollectionIdentityResolver resolver;
    private DocumentMutationService service;
    private RagDocument document;

    @BeforeEach
    void setUp() {
        documentRepository = mock(RagDocumentRepository.class);
        embeddingRepository = mock(RagEmbeddingRepository.class);
        keywordIndexPersistenceService = mock(KeywordIndexPersistenceService.class);
        versionService = mock(DocumentVersionService.class);
        documentEmbedService = mock(DocumentEmbedService.class);
        dispatchService = mock(EmbeddingDispatchService.class);
        resolver = mock(CollectionIdentityResolver.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        // 源变更序号分配：命名空间 upsert + 序号自增返回。
        lenient().when(jdbcTemplate.queryForObject(
                org.mockito.ArgumentMatchers.contains("RETURNING mutation_sequence"),
                eq(Long.class), anyLong(), anyString()))
                .thenReturn(7L);
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        lenient().when(transactionManager.getTransaction(any()))
                .thenReturn(mock(TransactionStatus.class));
        lenient().when(versionService.forceRecordVersion(
                any(RagDocument.class), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    RagDocumentVersion version = new RagDocumentVersion();
                    version.setVersionNumber(9);
                    return version;
                });
        lenient().when(documentRepository.saveAndFlush(any(RagDocument.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(documentEmbedService.hasFreshEmbedding(any(RagDocument.class)))
                .thenReturn(false);

        document = new RagDocument();
        document.setId(DOCUMENT_ID);
        document.setCollectionId(10L);
        document.setSourceNamespace("default");
        document.setExternalId("doc-1");
        document.setSourceRevision("rev-1");
        document.setTitle("Title");
        document.setContent("Content");
        document.setContentHash(com.springairag.core.util.DigestUtils.sha256("Content"));
        document.setSource("connector://x");
        document.setDocumentType("text");
        document.setDocumentRevision(4L);
        document.setEnabled(Boolean.TRUE);
        lenient().when(documentRepository.findById(DOCUMENT_ID))
                .thenReturn(Optional.of(document));

        service = new DocumentMutationService(
                documentRepository,
                embeddingRepository,
                resolver,
                versionService,
                dispatchService,
                documentEmbedService,
                mock(DocumentLifecycleService.class),
                jdbcTemplate,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                new RagProperties(),
                transactionManager);
        service.setKeywordIndexPersistenceService(keywordIndexPersistenceService);
    }

    @Test
    @DisplayName("墓碑化：同事务内清空向量与关键词分块，主行与 revision 不变")
    void tombstonePurgesDerivedIndexes() {
        when(resolver.requireActive(any(), anyString())).thenReturn(collection());
        when(documentRepository
                .findByCollectionIdAndSourceNamespaceAndExternalId(
                        anyLong(), anyString(), anyString()))
                .thenReturn(Optional.of(document));

        var response = service.tombstoneExternal(
                "kb", "default", "doc-1", "rev-2", "rev-1", false);

        assertEquals("DELETED", response.action());
        verify(embeddingRepository).deleteByDocumentId(DOCUMENT_ID);
        verify(keywordIndexPersistenceService).markNotRequested(document);
        // 外部 CAS 语义不变：墓碑行仍在，revision 推进到调用方给的新值。
        assertEquals("rev-2", document.getSourceRevision());
        assertEquals(Boolean.FALSE, document.getEnabled());
    }

    @Test
    @DisplayName("墓碑化：清理与 tombstone 同一事务，失败即回滚")
    void tombstoneCleanupRunsInsideTheMutationTransaction() {
        when(resolver.requireActive(any(), anyString())).thenReturn(collection());
        when(documentRepository
                .findByCollectionIdAndSourceNamespaceAndExternalId(
                        anyLong(), anyString(), anyString()))
                .thenReturn(Optional.of(document));
        org.mockito.Mockito.doThrow(new IllegalStateException("keyword index unavailable"))
                .when(keywordIndexPersistenceService).markNotRequested(any(RagDocument.class));

        assertThrows(IllegalStateException.class,
                () -> service.tombstoneExternal(
                        "kb", "default", "doc-1", "rev-2", "rev-1", false));
    }

    @Test
    @DisplayName("对账墓碑：同样清理派生索引")
    void reconcileMissingPurgesDerivedIndexes() {
        when(documentRepository.findById(DOCUMENT_ID))
                .thenReturn(Optional.of(document));

        assertEquals(true, service.reconcileMissingExternal(
                DOCUMENT_ID, java.util.UUID.randomUUID(), 100L));

        verify(embeddingRepository).deleteByDocumentId(DOCUMENT_ID);
        verify(keywordIndexPersistenceService).markNotRequested(document);
    }

    @Test
    @DisplayName("本地禁用：清理派生索引，恢复时重新派生")
    void disableLocalPurgesAndRestoreRebuilds() {
        // 本地文档：不得带 externalId（外部身份只能由来源侧变更）。
        document.setExternalId(null);
        document.setSourceRevision(null);
        when(documentRepository.findById(DOCUMENT_ID))
                .thenReturn(Optional.of(document));

        var disabled = service.disableLocal(DOCUMENT_ID, disableRequest());
        assertEquals("DISABLED", disabled.action());
        verify(embeddingRepository).deleteByDocumentId(DOCUMENT_ID);
        verify(keywordIndexPersistenceService).markNotRequested(document);

        // 恢复：向量已不存在 → hasFreshEmbedding 为 false → 重新派发派生。
        // disable 已把 enabled 置 false，这里必须真实保持禁用态再恢复。
        assertEquals(Boolean.FALSE, document.getEnabled());
        var restored = service.restoreLocal(DOCUMENT_ID, restoreRequest());
        assertEquals("RESTORED", restored.action());
        verify(keywordIndexPersistenceService).ensureCurrent(document);
    }

    @Test
    @DisplayName("禁用已禁用的文档：不重复清理")
    void disableAlreadyDisabledDoesNotPurgeAgain() {
        document.setExternalId(null);
        document.setSourceRevision(null);
        document.setEnabled(Boolean.FALSE);
        when(documentRepository.findById(DOCUMENT_ID))
                .thenReturn(Optional.of(document));

        var response = service.disableLocal(DOCUMENT_ID, disableRequest());
        assertEquals("UNCHANGED", response.action());
        verify(embeddingRepository, never()).deleteByDocumentId(anyLong());
        verify(keywordIndexPersistenceService, never())
                .markNotRequested(any(RagDocument.class));
    }

    @Test
    @DisplayName("墓碑化：stale expected 仍然 409，清理不得放宽 CAS")
    void tombstoneKeepsStrictCas() {
        when(resolver.requireActive(any(), anyString())).thenReturn(collection());
        when(documentRepository
                .findByCollectionIdAndSourceNamespaceAndExternalId(
                        anyLong(), anyString(), anyString()))
                .thenReturn(Optional.of(document));

        assertThrows(DocumentRevisionConflictException.class,
                () -> service.tombstoneExternal(
                        "kb", "default", "doc-1", "rev-2", "stale-revision", false));
        verify(embeddingRepository, never()).deleteByDocumentId(anyLong());
    }

    private DocumentDisableRequest disableRequest() {
        var request = new DocumentDisableRequest();
        request.setExpectedDocumentRevision(4L);
        return request;
    }

    private DocumentRestoreRequest restoreRequest() {
        var request = new DocumentRestoreRequest();
        request.setExpectedDocumentRevision(5L);
        request.setEmbeddingPolicy(EmbeddingPolicy.ASYNC);
        return request;
    }

    private com.springairag.core.entity.RagCollection collection() {
        var collection = new com.springairag.core.entity.RagCollection();
        collection.setId(10L);
        collection.setCollectionKey("kb");
        return collection;
    }
}
