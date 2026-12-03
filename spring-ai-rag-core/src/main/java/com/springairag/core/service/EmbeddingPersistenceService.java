package com.springairag.core.service;

import com.springairag.core.config.EmbeddingProfile;
import com.springairag.core.config.EmbeddingVectorColumns;
import com.springairag.core.config.RagProperties;
import com.springairag.core.entity.RagDocument;
import com.springairag.core.logging.SensitiveDataMaskingConverter;
import com.springairag.core.retrieval.EmbeddingBatchService;
import com.springairag.core.retrieval.RetrievalUtils;
import com.springairag.core.tenant.TenantSql;
import com.springairag.documents.chunk.TextChunk;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/**
 * Profile 级 embedding 缓存、失败状态和原子替换。
 */
@Service
public class EmbeddingPersistenceService {

    private static final int MAX_ERROR_LENGTH = 500;

    private final JdbcTemplate jdbcTemplate;
    private final DocumentDerivationDescriptorProvider descriptors;
    private final CollectionIdentityResolver collectionIdentityResolver;
    private DerivationIntegrityRepository integrityRepository; // optional-claim: DerivationIntegrityRepository 是无条件 @Repository，null 臂只在不走 Spring 装配的构造路径可达；守卫真正的职责是完整性快照缺席时走默认嵌入状态，而不是 NPE

    public EmbeddingPersistenceService(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new DocumentDerivationDescriptorProvider(new RagProperties()), null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public EmbeddingPersistenceService(
            JdbcTemplate jdbcTemplate,
            DocumentDerivationDescriptorProvider descriptors,
            CollectionIdentityResolver collectionIdentityResolver) {
        this.jdbcTemplate = jdbcTemplate;
        this.descriptors = descriptors;
        this.collectionIdentityResolver = collectionIdentityResolver;
    }

    public EmbeddingPersistenceService(
            JdbcTemplate jdbcTemplate,
            DocumentDerivationDescriptorProvider descriptors) {
        this(jdbcTemplate, descriptors, null);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setIntegrityRepository(DerivationIntegrityRepository integrityRepository) {
        this.integrityRepository = integrityRepository;
    }

    /**
     * Whether the stored embedding for this document is still current, i.e. the
     * row's content hash, chunker version and chunk count all agree with what
     * this code would derive today.
     *
     * <p>The caller supplies the document's type rather than the chunker version
     * it expects. That is the same correction Batch 803 made on the write side:
     * a version string passed in from outside is a value nothing constrains, and
     * two call sites did derive it independently and had already drifted apart
     * once. Deriving it here means the comparison is "what this code would write
     * today" against "what is in the row", which is the comparison that can
     * actually detect a mismatch — reading the type back out of the row instead
     * would make the check self-fulfilling.
     *
     * <p>Deriving here also costs nothing: it is the same O(1) descriptor lookup
     * the write side does, whereas having the caller ask
     * {@code DocumentChunkingService.prepare(...)} for a version string chunked
     * the whole document to answer it.
     */
    public CacheState findCacheState(
            long documentId,
            String documentType,
            EmbeddingProfile profile,
            String contentHash) {
        String chunkerVersion = effectiveChunkerVersion(documentId, documentType);
        if (integrityRepository != null) {
            DerivationIntegrityRepository.Snapshot snapshot =
                    integrityRepository.inspect(documentId);
            return snapshot.vectorFresh()
                    ? CacheState.hit(snapshot.vectorExpected()) : CacheState.miss();
        }
        String column = EmbeddingVectorColumns.columnFor(profile.dimensions());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT status, content_hash, chunker_version, chunk_count "
                        + "FROM rag_document_embedding_state "
                        + "WHERE document_id = ? AND embedding_profile_id = ?",
                documentId,
                profile.id());
        if (rows.isEmpty()) {
            return CacheState.miss();
        }
        Map<String, Object> row = rows.getFirst();
        int chunkCount = ((Number) row.get("chunk_count")).intValue();
        boolean metadataMatches = "COMPLETED".equals(row.get("status"))
                && contentHash.equals(row.get("content_hash"))
                && chunkerVersion.equals(row.get("chunker_version"))
                && chunkCount > 0;
        if (!metadataMatches) {
            return CacheState.miss();
        }
        Long actualCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM rag_embeddings "
                        + "WHERE document_id = ? AND embedding_profile_id = ? "
                        + "AND " + column + " IS NOT NULL",
                Long.class,
                documentId,
                profile.id());
        return actualCount != null && actualCount == chunkCount
                ? CacheState.hit(chunkCount)
                : CacheState.miss();
    }

    @Transactional
    public void ensureContentHash(long documentId, long expectedVersion, String contentHash) {
        Map<String, Object> document = readDocumentSnapshot(documentId);
        requireActiveCollectionWrite(document);
        int updated = jdbcTemplate.update(
                "UPDATE rag_documents SET content_hash = ?, version = version + 1, "
                        + "updated_at = NOW() WHERE id = ? AND version = ? "
                        + "AND (content_hash IS NULL OR content_hash = '')",
                contentHash,
                documentId,
                expectedVersion);
        if (updated != 1) {
            throw new IllegalStateException(
                    "Document changed while initializing content hash: " + documentId);
        }
    }

    @Transactional
    public void replace(
            long documentId,
            long expectedVersion,
            String expectedContentHash,
            EmbeddingProfile profile,
            List<TextChunk> chunks,
            List<EmbeddingBatchService.EmbeddingResult> results) {
        replace(
                documentId,
                expectedVersion,
                expectedContentHash,
                profile,
                chunks,
                results,
                EmbeddingCommitGuard.allowAll());
    }

    /**
     * 在文档快照 CAS 和可选 worker 提交门保护下原子替换向量。
     *
     * <p>这个方法<b>曾经</b>接受一个 {@code String chunkerVersion} 参数，由调用方
     * 从描述符推导后传进来。生产侧的每一处调用方都确实是从
     * {@code DocumentDerivationDescriptorProvider} 取的值，但"每个调用方都要记得
     * 推导对"这件事本身就是个隐患：一个裸 {@code String} 参数既不能被编译器检查，
     * 也不能被静态分析认出"这个值必须等于某个 provider 的输出"。
     *
     * <p>代价是实实在在付过的：Batch 801 和 Batch 802 各有一次集成测试把
     * {@code chunker_version} 写死成字面量（先是 {@code 'test'}，后是
     * {@code 'chunker-v1'}），而生产检索谓词要的是
     * {@code hierarchical-v2:<size>:<min>:<overlap>}，于是<b>一条数据都匹配不上</b>，
     * 测试却以"检索器把文档弄丢了"的面貌失败。现在这个值由服务自己按
     * {@code document_type} 推导，<b>写错的可能性在结构上被消除了</b>——
     * 不再存在一个"可以传错"的参数。
     *
     * <p>下面写状态行时<b>必须</b>显式给出 {@code request_generation}。Batch 928：
     * 这一列曾经不在 INSERT 列表里，于是新建行吃列默认值 {@code 0}；
     * 而 {@code DerivationIntegrityRepository} 把
     * {@code vector_generation > 0} 当作向量新鲜的前置条件之一，
     * 那些行于是被归成 {@code CORRUPT}，对外表现为
     * {@code embeddingStatus=FAILED} 且 {@code error=null}——
     * 向量有效、hash 对得上、却"失败"得没有理由。实测本地库 82 行里有 69 行如此。
     *
     * <p>ON CONFLICT 分支<b>不</b>递增这一列。代数是 job 路径的栅栏
     * （{@code state.request_generation = job.request_generation}），
     * 提交时递增会让刚跑完的 job 认不出自己的状态行，随后每一次带该等值守卫的
     * 状态更新都会静默影响 0 行。这里写 {@code 1} 只针对"此前没有状态行"的新建分支，
     * 冲突分支保留既有代数，与 {@code allocateGeneration} 不矛盾。
     * <p>同理，job 路径的冲突分支必须保留 {@code active_job_id}。它由 claim/activate
     * 阶段绑定，随后由 {@code EmbeddingJobRepository.markSucceeded} 以 owner、lease
     * 和 active-job 条件完成最终 CAS；在这里提前清空会把已经成功写入的向量误判为
     * {@code STALE}。无 job 的同步路径本来就没有 active job，不需要额外清理。
     */
    @Transactional
    public void replace(
            long documentId,
            long expectedVersion,
            String expectedContentHash,
            EmbeddingProfile profile,
            List<TextChunk> chunks,
            List<EmbeddingBatchService.EmbeddingResult> results,
            EmbeddingCommitGuard commitGuard) {
        Map<String, Object> document = readDocumentSnapshot(documentId);
        long actualVersion = ((Number) document.get("version")).longValue();
        String actualHash = (String) document.get("content_hash");
        boolean enabled = Boolean.TRUE.equals(document.get("enabled"));
        if (actualVersion != expectedVersion
                || !expectedContentHash.equals(actualHash)
                || !enabled) {
            throw new IllegalStateException(
                    "Document changed while embeddings were generated: " + documentId);
        }
        requireActiveCollectionWrite(document);
        commitGuard.verify();
        String chunkerVersion = effectiveChunkerVersion(document);
        String column = EmbeddingVectorColumns.columnFor(profile.dimensions());
        jdbcTemplate.update(
                "DELETE FROM rag_embeddings WHERE document_id = ? AND embedding_profile_id = ?",
                documentId,
                profile.id());
        if (!chunks.isEmpty()) {
            String tenantId = TenantSql.currentTenantId();
            String sql = "INSERT INTO rag_embeddings "
                    + "(document_id, chunk_text, chunk_index, " + column + ", "
                    + "embedding_profile_id, chunk_start_pos, chunk_end_pos, created_at, tenant_id) "
                    + "VALUES (?, ?, ?, ?::vector, ?, ?, ?, NOW(), COALESCE(?, 'default'))";
            long profileId = profile.id();
            List<TextChunk> batchChunks = chunks;
            List<EmbeddingBatchService.EmbeddingResult> batchResults = results;
            jdbcTemplate.batchUpdate(sql, new org.springframework.jdbc.core.BatchPreparedStatementSetter() {
                @Override
                public void setValues(
                        java.sql.PreparedStatement ps, int i) throws java.sql.SQLException {
                    TextChunk chunk = batchChunks.get(i);
                    String vector = RetrievalUtils.vectorToString(
                            batchResults.get(i).getEmbedding());
                    ps.setLong(1, documentId);
                    ps.setString(2, chunk.text());
                    ps.setInt(3, i);
                    ps.setString(4, vector);
                    ps.setLong(5, profileId);
                    ps.setInt(6, chunk.startPos());
                    ps.setInt(7, chunk.endPos());
                    ps.setString(8, tenantId);
                }

                @Override
                public int getBatchSize() {
                    return batchChunks.size();
                }
            });
        }

        jdbcTemplate.update(
                "INSERT INTO rag_document_embedding_state "
                        + "(document_id, embedding_profile_id, content_hash, chunker_version, "
                        + "status, chunk_count, request_generation, processing_error, "
                        + "completed_at, updated_at, tenant_id) "
                        + "VALUES (?, ?, ?, ?, 'COMPLETED', ?, 1, NULL, NOW(), NOW(), COALESCE(?, 'default')) "
                        + "ON CONFLICT (document_id, embedding_profile_id) DO UPDATE SET "
                        + "content_hash = EXCLUDED.content_hash, "
                        + "chunker_version = EXCLUDED.chunker_version, "
                        + "status = 'COMPLETED', chunk_count = EXCLUDED.chunk_count, "
                        + "processing_error = NULL, "
                        + "completed_at = NOW(), updated_at = NOW()",
                documentId,
                profile.id(),
                expectedContentHash,
                chunkerVersion,
                chunks.size(),
                TenantSql.currentTenantId());
        int updated = jdbcTemplate.update(
                "UPDATE rag_documents SET processing_status = 'COMPLETED', "
                        + "processing_error = NULL, embedded_content_hash = ?, "
                        + "version = version + 1, updated_at = NOW() WHERE id = ? AND version = ?",
                expectedContentHash,
                documentId,
                expectedVersion);
        if (updated != 1) {
            throw new IllegalStateException(
                    "Document changed during embedding commit: " + documentId);
        }
    }

    /**
     * Records a failed embedding attempt as the current state for this profile,
     * but only while the document still matches the version the caller started
     * from.
     *
     * <p>Like {@link #findCacheState}, the caller supplies the document's type
     * rather than the chunker version it believes in, and the version is derived
     * here. Three methods on this service now take a document type for exactly
     * this reason; the version string is an output of the descriptor provider,
     * not something a caller gets to state.
     */
    @Transactional
    public void recordFailureIfNoCompleted(
            long documentId,
            long expectedVersion,
            String expectedContentHash,
            EmbeddingProfile profile,
            String documentType,
            String error) {
        String chunkerVersion = effectiveChunkerVersion(documentId, documentType);
        String safeError = sanitizeError(error);
        Map<String, Object> document = readDocumentSnapshot(documentId);
        long actualVersion = ((Number) document.get("version")).longValue();
        String actualHash = (String) document.get("content_hash");
        if (actualVersion != expectedVersion || !expectedContentHash.equals(actualHash)) {
            return;
        }
        requireActiveCollectionWrite(document);
        jdbcTemplate.update(
                "INSERT INTO rag_document_embedding_state "
                        + "(document_id, embedding_profile_id, content_hash, chunker_version, "
                        + "status, chunk_count, request_generation, "
                        + "processing_error, updated_at, tenant_id) "
                        + "VALUES (?, ?, ?, ?, 'FAILED', 0, 1, ?, NOW(), COALESCE(?, 'default')) "
                        + "ON CONFLICT (document_id, embedding_profile_id) DO UPDATE SET "
                        + "content_hash = EXCLUDED.content_hash, "
                        + "chunker_version = EXCLUDED.chunker_version, status = 'FAILED', "
                        + "chunk_count = 0, processing_error = EXCLUDED.processing_error, "
                        + "completed_at = NULL, updated_at = NOW()",
                documentId,
                profile.id(),
                expectedContentHash,
                chunkerVersion,
                safeError,
                TenantSql.currentTenantId());
        int updated = jdbcTemplate.update(
                "UPDATE rag_documents SET processing_status = 'FAILED', processing_error = ?, "
                        + "version = version + 1, updated_at = NOW() WHERE id = ? AND version = ?",
                safeError,
                documentId,
                expectedVersion);
        if (updated != 1) {
            throw new IllegalStateException(
                    "Document changed during embedding failure commit: " + documentId);
        }
    }

    private String sanitizeError(String error) {
        if (error == null || error.isBlank()) {
            return "Embedding failed";
        }
        String masked = SensitiveDataMaskingConverter.maskSensitiveData(error);
        return masked.length() <= MAX_ERROR_LENGTH
                ? masked : masked.substring(0, MAX_ERROR_LENGTH);
    }

    private Map<String, Object> readDocumentSnapshot(long documentId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT version, content_hash, enabled, document_type, derivation_chunker_version, collection_id FROM rag_documents "
                        + "WHERE id = ?",
                documentId);
        if (rows.isEmpty()) {
            throw new IllegalStateException("Document not found during embedding commit: " + documentId);
        }
        return rows.getFirst();
    }

    private void requireActiveCollectionWrite(Map<String, Object> document) {
        if (collectionIdentityResolver == null) {
            return;
        }
        Object collectionId = document.get("collection_id");
        // collection_id 为 NULL 表示文档未归属任何 Collection（历史上的本地/公共文档），
        // 不是"默认 Collection"，也没有可围栏的收集目标。此前这里把 NULL 当成错误，
        // 这类文档因此永远写不进向量：job 每次重试都重新调用 provider，最后停在 FAILED，
        // 生命周期长期 INDEXING。非 NULL 但非法（<=0）才是真正的数据异常。
        if (collectionId == null) {
            return;
        }
        if (!(collectionId instanceof Number number) || number.longValue() <= 0) {
            throw new IllegalStateException(
                    "Document has an invalid Collection id during embedding persistence: "
                            + collectionId);
        }
        collectionIdentityResolver.beginActiveWrite(number.longValue());
    }

    /**
     * The chunker version the retrieval scope will look for, derived from the
     * document's own type.
     *
     * <p>This is the single place that decides which
     * {@code rag_document_embedding_state.chunker_version} a write records, and
     * it deliberately uses the same provider the retrieval scope is built from —
     * two derivations that can drift are exactly the bug this replaced.
     */
    private String chunkerVersionFor(String documentType) {
        return RagDocument.JSON_RECORD.equals(documentType)
                ? descriptors.jsonRecordDescriptor().chunkerVersion()
                : descriptors.textDescriptor().chunkerVersion();
    }

    private String effectiveChunkerVersion(long documentId, String documentType) {
        if (RagDocument.JSON_RECORD.equals(documentType)) {
            return chunkerVersionFor(documentType);
        }
        List<String> versions = jdbcTemplate.query(
                "SELECT derivation_chunker_version FROM rag_documents WHERE id = ?",
                (row, index) -> row.getString(1), documentId);
        return versions.isEmpty() || versions.getFirst() == null
                ? chunkerVersionFor(documentType) : versions.getFirst();
    }

    private String effectiveChunkerVersion(Map<String, Object> document) {
        String type = (String) document.get("document_type");
        String version = (String) document.get("derivation_chunker_version");
        return RagDocument.JSON_RECORD.equals(type) || version == null
                ? chunkerVersionFor(type) : version;
    }

    public record CacheState(boolean hit, int chunkCount) {
        static CacheState hit(int chunkCount) {
            return new CacheState(true, chunkCount);
        }

        static CacheState miss() {
            return new CacheState(false, 0);
        }
    }
}
