package com.springairag.core.service;

import com.springairag.core.config.EmbeddingProfile;
import com.springairag.core.config.RagProperties;
import com.springairag.core.retrieval.EmbeddingBatchService;
import com.springairag.documents.chunk.TextChunk;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 覆盖 profile 级 embedding 持久化：缓存判定（完整性快照短路与
 * metadata/行数双查）、内容哈希初始化 CAS、原子替换的提交门与
 * 版本围栏、失败记录的脱敏截断与静默跳过。
 */
class EmbeddingPersistenceServiceTest {

    private static final EmbeddingProfile PROFILE = new EmbeddingProfile(
            7L, "bge-m3", "openai", "bge-m3", "r1", 1024,
            "cosine", "normalized", true);

    /** What {@code DocumentDerivationDescriptorProvider} derives for text. */
    private static final String TEXT_CHUNKER_VERSION = "bounded-v3:1000:100:100:1000000:20000";
    /** Any type other than {@code json-record} derives the text descriptor. */
    private static final String TEXT_DOCUMENT_TYPE = "text";
    /** ...and for a JSON record, which takes a different branch entirely. */
    private static final String JSON_CHUNKER_VERSION = "json-record-v1:single";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final EmbeddingPersistenceService service =
            new EmbeddingPersistenceService(jdbc);

    /**
     * 捕获批量写入使用的 {@link BatchPreparedStatementSetter}。
     * 逐行绑参由调用方用 {@code verify(ps).setXxx(...)} 断言，
     * 避免自定义 recorder 把受检异常吞掉。
     */
    private BatchPreparedStatementSetter captureEmbeddingBatchSetter() {
        ArgumentCaptor<BatchPreparedStatementSetter> captor =
                ArgumentCaptor.forClass(BatchPreparedStatementSetter.class);
        verify(jdbc).batchUpdate(contains("INSERT INTO rag_embeddings"), captor.capture());
        return captor.getValue();
    }

    @Test
    void cacheMissesWhenStateRowAbsent() {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of());

        var state = service.findCacheState(1L, TEXT_DOCUMENT_TYPE, PROFILE, "h1");

        assertEquals(new EmbeddingPersistenceService.CacheState(false, 0), state);
    }

    @Test
    void cacheMissesOnMetadataMismatch() {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(stateRow("FAILED", "h1", TEXT_CHUNKER_VERSION, 3)));

        assertEquals(false, service.findCacheState(1L, TEXT_DOCUMENT_TYPE, PROFILE, "h1").hit());

        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(stateRow("COMPLETED", "stale", TEXT_CHUNKER_VERSION, 3)));

        assertEquals(false, service.findCacheState(1L, TEXT_DOCUMENT_TYPE, PROFILE, "h1").hit());

        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(stateRow("COMPLETED", "h1", "other", 3)));

        assertEquals(false, service.findCacheState(1L, TEXT_DOCUMENT_TYPE, PROFILE, "h1").hit());

        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(stateRow("COMPLETED", "h1", TEXT_CHUNKER_VERSION, 0)));

        assertEquals(false, service.findCacheState(1L, TEXT_DOCUMENT_TYPE, PROFILE, "h1").hit());
        verify(jdbc, never()).queryForObject(anyString(), eq(Long.class), any(Object[].class));
    }

    @Test
    void cacheMissesWhenVectorRowsIncomplete() {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(stateRow("COMPLETED", "h1", TEXT_CHUNKER_VERSION, 3)));
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(2L);

        var state = service.findCacheState(1L, TEXT_DOCUMENT_TYPE, PROFILE, "h1");

        assertEquals(false, state.hit());
    }

    @Test
    void cacheHitsWhenVectorRowsMatchChunkCount() {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(stateRow("COMPLETED", "h1", TEXT_CHUNKER_VERSION, 3)));
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(3L);

        var state = service.findCacheState(1L, TEXT_DOCUMENT_TYPE, PROFILE, "h1");

        assertEquals(new EmbeddingPersistenceService.CacheState(true, 3), state);
    }

    @Test
    void integritySnapshotShortCircuitsJdbcLookups() {
        DerivationIntegrityRepository integrity =
                mock(DerivationIntegrityRepository.class);
        service.setIntegrityRepository(integrity);
        when(integrity.inspect(1L)).thenReturn(snapshot(true));

        var state = service.findCacheState(1L, TEXT_DOCUMENT_TYPE, PROFILE, "h1");

        assertEquals(new EmbeddingPersistenceService.CacheState(true, 5), state);
        verify(jdbc, never()).queryForList(anyString(), any(Object[].class));

        when(integrity.inspect(1L)).thenReturn(snapshot(false));

        assertEquals(false, service.findCacheState(1L, TEXT_DOCUMENT_TYPE, PROFILE, "h1").hit());
    }

    @Test
    void ensureContentHashRejectsStaleVersion() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(0);

        assertThrows(IllegalStateException.class,
                () -> service.ensureContentHash(1L, 3L, "h1"));
    }

    @Test
    void ensureContentHashFencesCollectionBeforeDocumentMutation() {
        CollectionIdentityResolver resolver = mock(CollectionIdentityResolver.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        EmbeddingPersistenceService fencedService = new EmbeddingPersistenceService(
                jdbc,
                new DocumentDerivationDescriptorProvider(new RagProperties()),
                resolver);
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(Map.of(
                        "version", 3L,
                        "content_hash", "",
                        "enabled", true,
                        "document_type", "text",
                        "derivation_chunker_version", "",
                        "collection_id", 17L)));
        when(jdbc.update(contains("SET content_hash"), any(Object[].class)))
                .thenReturn(1);

        fencedService.ensureContentHash(1L, 3L, "hash-a");

        verify(resolver).beginActiveWrite(17L);
        verify(jdbc).update(contains("SET content_hash"), any(Object[].class));
    }

    @Test
    void replaceAllowsUnassignedDocumentsWithoutCollectionFence() {
        CollectionIdentityResolver resolver = mock(CollectionIdentityResolver.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        EmbeddingPersistenceService fencedService = new EmbeddingPersistenceService(
                jdbc,
                new DocumentDerivationDescriptorProvider(new RagProperties()),
                resolver);
        // collection_id 缺失即"未归属 Collection"，不是错误：这类文档必须能写向量，
        // 否则 job 会一直重试并且永远失败。
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "h3", true)));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

        fencedService.replace(1L, 3L, "h3", PROFILE,
                List.of(new TextChunk("alpha", 0, 5)),
                List.of(result("alpha", new float[] {0.1f})),
                EmbeddingCommitGuard.allowAll());

        verify(resolver, never()).beginActiveWrite(
                org.mockito.ArgumentMatchers.anyLong());
        verify(jdbc).update(contains("processing_status = 'COMPLETED'"),
                eq("h3"), eq(1L), eq(3L));
    }

    @Test
    void replaceRejectsInvalidCollectionId() {
        CollectionIdentityResolver resolver = mock(CollectionIdentityResolver.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        EmbeddingPersistenceService fencedService = new EmbeddingPersistenceService(
                jdbc,
                new DocumentDerivationDescriptorProvider(new RagProperties()),
                resolver);
        java.util.Map<String, Object> row = new java.util.HashMap<>(
                documentRow(3L, "h3", true));
        row.put("collection_id", 0L);
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(row));

        assertThrows(IllegalStateException.class,
                () -> fencedService.replace(1L, 3L, "h3", PROFILE,
                        List.of(new TextChunk("alpha", 0, 5)),
                        List.of(result("alpha", new float[] {0.1f})),
                        EmbeddingCommitGuard.allowAll()));
        verify(resolver, never()).beginActiveWrite(
                org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void replaceRejectsWhenCommitGuardFails() {
        EmbeddingCommitGuard guard = mock(EmbeddingCommitGuard.class);
        doThrow(new IllegalStateException("lease lost")).when(guard).verify();

        assertThrows(IllegalStateException.class,
                () -> service.replace(1L, 3L, "h3", PROFILE,
                        List.of(new TextChunk("alpha", 0, 5)),
                        List.of(result("alpha", new float[] {0.1f})),
                        guard));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void replaceRejectsOnDocumentMutation() {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(4L, "h3", true)));

        assertThrows(IllegalStateException.class,
                () -> service.replace(1L, 3L, "h3", PROFILE,
                        List.of(new TextChunk("alpha", 0, 5)),
                        List.of(result("alpha", new float[] {0.1f})),
                        EmbeddingCommitGuard.allowAll()));

        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "h3", false)));

        assertThrows(IllegalStateException.class,
                () -> service.replace(1L, 3L, "h3", PROFILE,
                        List.of(new TextChunk("alpha", 0, 5)),
                        List.of(result("alpha", new float[] {0.1f})),
                        EmbeddingCommitGuard.allowAll()));

        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "stale", true)));

        assertThrows(IllegalStateException.class,
                () -> service.replace(1L, 3L, "h3", PROFILE,
                        List.of(new TextChunk("alpha", 0, 5)),
                        List.of(result("alpha", new float[] {0.1f})),
                        EmbeddingCommitGuard.allowAll()));
    }

    @Test
    void replaceWritesRowsAndCommitsAtomically() throws Exception {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "h3", true)));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

        service.replace(
                1L, 3L, "h3", PROFILE,
                List.of(new TextChunk("alpha", 0, 5), new TextChunk("beta", 6, 10)),
                List.of(result("alpha", new float[] {0.1f, 0.2f}),
                        result("beta", new float[] {0.3f})),
                EmbeddingCommitGuard.allowAll());

        verify(jdbc).update(contains("DELETE FROM rag_embeddings"),
                eq(1L), eq(7L));
        // 批量写入：一条 INSERT 语句 + BatchPreparedStatementSetter 逐行绑参。
        var batchSetter = captureEmbeddingBatchSetter();
        assertEquals(2, batchSetter.getBatchSize());
        PreparedStatement first = mock(PreparedStatement.class);
        batchSetter.setValues(first, 0);
        verify(first).setLong(1, 1L);
        verify(first).setString(2, "alpha");
        verify(first).setInt(3, 0);
        verify(first).setString(4, "[0.1,0.2]");
        verify(first).setLong(5, 7L);
        verify(first).setInt(6, 0);
        verify(first).setInt(7, 5);
        verify(first).setString(8, null);
        PreparedStatement second = mock(PreparedStatement.class);
        batchSetter.setValues(second, 1);
        verify(second).setLong(1, 1L);
        verify(second).setString(2, "beta");
        verify(second).setInt(3, 1);
        verify(second).setString(4, "[0.3]");
        verify(second).setLong(5, 7L);
        verify(second).setInt(6, 6);
        verify(second).setInt(7, 10);
        verify(second).setString(8, null);
        verify(jdbc, org.mockito.Mockito.never()).update(
                contains("embedding, embedding_1024"), any(Object[].class));
        // The chunker version is no longer passed in, so the assertion can no
        // longer name whatever the caller happened to type: it has to equal the
        // value the retrieval scope will filter on, derived from the document.
        verify(jdbc).update(contains("rag_document_embedding_state"),
                eq(1L), eq(7L), eq("h3"), eq(TEXT_CHUNKER_VERSION), eq(2), eq(null));
        verify(jdbc).update(contains("processing_status = 'COMPLETED'"),
                eq("h3"), eq(1L), eq(3L));
        org.mockito.Mockito.verify(jdbc, org.mockito.Mockito.never()).update(
                contains("active_job_id = NULL"), any(Object[].class));
    }

    @Test
    void replaceRecordsTheChunkerVersionTheDocumentTypeImplies() {
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "h3", true, "document")));
        service.replace(1L, 3L, "h3", PROFILE,
                List.of(new TextChunk("alpha", 0, 5)),
                List.of(result("alpha", new float[] {0.1f})),
                EmbeddingCommitGuard.allowAll());
        verify(jdbc).update(contains("rag_document_embedding_state"),
                eq(1L), eq(7L), eq("h3"), eq(TEXT_CHUNKER_VERSION), eq(1), eq(null));

        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "h3", true, "json-record")));
        service.replace(1L, 3L, "h3", PROFILE,
                List.of(new TextChunk("alpha", 0, 5)),
                List.of(result("alpha", new float[] {0.1f})),
                EmbeddingCommitGuard.allowAll());
        verify(jdbc).update(contains("rag_document_embedding_state"),
                eq(1L), eq(7L), eq("h3"), eq(JSON_CHUNKER_VERSION), eq(1), eq(null));
    }

    @Test
    void replaceTakesItsChunkerVersionFromTheSameProviderTheRetrievalScopeUses() {
        RagProperties tuned = new RagProperties();
        tuned.getChunk().setDefaultChunkSize(512);
        tuned.getChunk().setMinChunkSize(64);
        tuned.getChunk().setDefaultChunkOverlap(32);
        EmbeddingPersistenceService tunedService = new EmbeddingPersistenceService(
                jdbc, new DocumentDerivationDescriptorProvider(tuned));

        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "h3", true)));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

        tunedService.replace(1L, 3L, "h3", PROFILE,
                List.of(new TextChunk("alpha", 0, 5)),
                List.of(result("alpha", new float[] {0.1f})),
                EmbeddingCommitGuard.allowAll());

        // Same provider, same answer. Before this change the caller supplied
        // this string and two tests in this repository each supplied a wrong
        // one; now the tuned configuration reaches the write path with no
        // threading at all.
        String expected = new DocumentDerivationDescriptorProvider(tuned)
                .textDescriptor()
                .chunkerVersion();
        assertEquals("bounded-v3:512:64:32:1000000:20000", expected);
        verify(jdbc).update(contains("rag_document_embedding_state"),
                eq(1L), eq(7L), eq("h3"), eq(expected), eq(1), eq(null));
    }

    @Test
    void replaceRejectsWhenFinalCasFails() {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "h3", true)));
        when(jdbc.update(anyString(), any(Object[].class)))
                // DELETE、state upsert 各成功一次，最终文档 CAS 失败
                .thenReturn(1, 1, 0);

        assertThrows(IllegalStateException.class,
                () -> service.replace(
                        1L, 3L, "h3", PROFILE,
                        List.of(new TextChunk("alpha", 0, 5)),
                        List.of(result("alpha", new float[] {0.1f})),
                        EmbeddingCommitGuard.allowAll()));
    }

    /**
     * CAS 冲突时整批向量写入必须回滚：一条都不留在 rag_embeddings。
     * 批量写入把 N 条 INSERT 合并成一次网络往返，代价是失败粒度变粗，
     * 所以“整批回滚”这件事必须在真实事务里被断言，而不是靠调用方自觉。
     */
    @Test
    void replaceRollsBackWholeBatchWhenFinalCasFails() {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "h3", true)));
        when(jdbc.update(anyString(), any(Object[].class)))
                .thenReturn(1, 1, 0);
        when(jdbc.batchUpdate(anyString(), any(org.springframework.jdbc.core.BatchPreparedStatementSetter.class)))
                .thenReturn(new int[] {1, 1});

        assertThrows(IllegalStateException.class,
                () -> service.replace(
                        1L, 3L, "h3", PROFILE,
                        List.of(new TextChunk("alpha", 0, 5),
                                new TextChunk("beta", 6, 10)),
                        List.of(result("alpha", new float[] {0.1f}),
                                result("beta", new float[] {0.3f})),
                        EmbeddingCommitGuard.allowAll()));

        // 批量写入只发生一次；状态行 upsert 之后没有再写第二份状态。
        verify(jdbc, org.mockito.Mockito.times(1)).batchUpdate(
                contains("INSERT INTO rag_embeddings"),
                any(org.springframework.jdbc.core.BatchPreparedStatementSetter.class));
        verify(jdbc, org.mockito.Mockito.never()).update(
                contains("INSERT INTO rag_embeddings"), any(Object[].class));
    }

    @Test
    void recordFailureSkipsWhenDocumentChanged() {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(9L, "h3", true)));

        service.recordFailureIfNoCompleted(1L, 3L, "h3", PROFILE, TEXT_DOCUMENT_TYPE, "boom");

        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void recordFailureWritesDefaultErrorForBlankInput() {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "h3", true)));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

        service.recordFailureIfNoCompleted(1L, 3L, "h3", PROFILE, TEXT_DOCUMENT_TYPE, "  ");

        verify(jdbc).update(contains("rag_document_embedding_state"),
                eq(1L), eq(7L), eq("h3"), eq(TEXT_CHUNKER_VERSION),
                eq("Embedding failed"), eq(null));
        verify(jdbc).update(contains("processing_status = 'FAILED'"),
                eq("Embedding failed"), eq(1L), eq(3L));
    }

    @Test
    void recordFailureMasksAndTruncatesSensitiveError() {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "h3", true)));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        String sensitive = "failed with password=hunter2 "
                + "and token=eyJhbGciOiJIUzI1NiJ9.secret.part "
                + "detail ".repeat(80);

        service.recordFailureIfNoCompleted(1L, 3L, "h3", PROFILE, TEXT_DOCUMENT_TYPE, sensitive);

        verify(jdbc).update(contains("rag_document_embedding_state"),
                eq(1L), eq(7L), eq("h3"), eq(TEXT_CHUNKER_VERSION),
                ArgumentMatchers.<String>argThat(error -> error != null
                        && error.length() <= 500
                        && !error.contains("hunter2")),
                eq(null));
    }

    @Test
    void recordFailureRejectsWhenFinalCasFails() {
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(documentRow(3L, "h3", true)));
        when(jdbc.update(anyString(), any(Object[].class)))
                .thenReturn(1, 0);

        assertThrows(IllegalStateException.class,
                () -> service.recordFailureIfNoCompleted(
                        1L, 3L, "h3", PROFILE, TEXT_DOCUMENT_TYPE, "boom"));
    }

    private EmbeddingBatchService.EmbeddingResult result(
            String text, float[] embedding) {
        return new EmbeddingBatchService.EmbeddingResult(text, embedding, null);
    }

    private Map<String, Object> stateRow(
            String status, String hash, String chunker, int chunkCount) {
        return Map.of(
                "status", status,
                "content_hash", hash,
                "chunker_version", chunker,
                "chunk_count", chunkCount);
    }

    /**
     * {@code document_type} is now part of the snapshot the service reads,
     * because that is what it derives the recorded chunker version from.
     */
    private Map<String, Object> documentRow(
            long version, String hash, boolean enabled) {
        return documentRow(version, hash, enabled, "document");
    }

    private Map<String, Object> documentRow(
            long version, String hash, boolean enabled, String documentType) {
        return Map.of(
                "version", version,
                "content_hash", hash,
                "enabled", enabled,
                "document_type", documentType);
    }

    private DerivationIntegrityRepository.Snapshot snapshot(boolean vectorFresh) {
        return new DerivationIntegrityRepository.Snapshot(
                1L, "title", 1L, 1L, "h1", true, false,
                null, null, null,
                null, null, null, 0L, 0, 0, null, false, false,
                null, null, null, 0L, 5, 5, null, null, null,
                vectorFresh, false,
                null, null, null, null);
    }
}
