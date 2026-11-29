package com.springairag.core.retrieval.fulltext;

import com.springairag.api.dto.RetrievalResult;
import com.springairag.core.retrieval.JsonbContainmentFilter;
import com.springairag.core.retrieval.KeywordIndexSqlScope;
import com.springairag.core.retrieval.RetrievalFilters;
import com.springairag.core.retrieval.RetrievalResultProvenance;
import com.springairag.core.retrieval.RetrievalScope;
import com.springairag.core.retrieval.RetrievalScopeSql;
import com.springairag.core.service.DocumentDerivationDescriptorProvider;
import com.springairag.core.config.RagProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

/**
 * pg_trgm fuzzy full-text search strategy
 *
 * <p>Uses PostgreSQL pg_trgm extension trigram matching capability,
 * providing fuzzy search via similarity() function and % operator.
 *
 * <p>Features:
 * <ul>
 *   <li>Character-level matching, language-independent</li>
 *   <li>Supports short words, partial match, minor spelling errors</li>
 *   <li>Requires gin_trgm_ops index for efficiency</li>
 * </ul>
 *
 * <p>As fallback strategy, provides text search when FTS is unavailable.
 */
public class PgTrgmFulltextProvider implements FulltextSearchProvider {
    
    private static final Logger log = LoggerFactory.getLogger(PgTrgmFulltextProvider.class);
    private static final double SIMILARITY_THRESHOLD = 0.1;
    
    private final JdbcTemplate jdbcTemplate;
    private final boolean available;
    private final DocumentDerivationDescriptorProvider descriptorProvider;
    private TransactionTemplate readOnlyTransaction;
    
    public PgTrgmFulltextProvider(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new RagProperties());
    }

    public PgTrgmFulltextProvider(
            JdbcTemplate jdbcTemplate,
            RagProperties ragProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.descriptorProvider =
                new DocumentDerivationDescriptorProvider(ragProperties);
        this.available = detectAvailability();
        if (available) {
            log.info("pg_trgm full-text search provider initialized (trigram similarity)");
        }
    }

    /** 生产装配：注入只读事务模板，保证 SET LOCAL 与查询复用同一连接。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReadOnlyTransaction(TransactionTemplate readOnlyTransaction) {
        this.readOnlyTransaction = readOnlyTransaction;
    }
    
    private boolean detectAvailability() {
        try {
            // Detect pg_trgm extension
            jdbcTemplate.queryForObject(
                    "SELECT 1 FROM pg_extension WHERE extname = 'pg_trgm'", Integer.class);
            // Detect gin_trgm_ops index
            Boolean hasIndex = jdbcTemplate.queryForObject(
                    "SELECT EXISTS (" +
                    "SELECT 1 FROM pg_indexes " +
                    "WHERE tablename = 'rag_document_chunks' " +
                    "  AND indexdef ILIKE '%gin_trgm_ops%')",
                    Boolean.class);
            boolean available = Boolean.TRUE.equals(hasIndex);
            log.info("pg_trgm availability check: extension and index found={}", available);
            return available;
        } catch (Exception e) {
            // Resilience: DB query failure means pg_trgm not available (graceful degradation)
            log.warn("pg_trgm not available: {}", e.getMessage());
            return false;
        }
    }
    
    @Override
    public String getName() {
        return "pg_trgm";
    }
    
    @Override
    public boolean isAvailable() {
        return available;
    }
    
    @Override
    public List<RetrievalResult> search(String query, List<Long> documentIds,
                                        List<Long> excludeIds, int limit, double minScore,
                                        long embeddingProfileId) {
        return searchInScope(query, RetrievalScope.forDocumentIds(documentIds),
                excludeIds, limit, minScore, embeddingProfileId);
    }

    @Override
    public List<RetrievalResult> searchInScope(
            String query, RetrievalScope scope, List<Long> excludeIds,
            int limit, double minScore, long embeddingProfileId) {
        return searchInScope(
                query, scope, excludeIds, limit, minScore,
                embeddingProfileId, RetrievalFilters.none());
    }

    @Override
    public List<RetrievalResult> searchInScope(
            String query, RetrievalScope scope, List<Long> excludeIds,
            int limit, double minScore, long embeddingProfileId,
            JsonbContainmentFilter payloadFilter) {
        return searchInScope(
                query, scope, excludeIds, limit, minScore,
                embeddingProfileId, RetrievalFilters.ofPayload(payloadFilter));
    }

    @Override
    public List<RetrievalResult> searchInScope(
            String query, RetrievalScope scope, List<Long> excludeIds,
            int limit, double minScore, long embeddingProfileId,
            RetrievalFilters filters) {
        return searchInScopeDetailed(
                query, scope, excludeIds, limit, minScore,
                embeddingProfileId, filters).results();
    }

    @Override
    public SearchResult searchInScopeDetailed(
            String query, RetrievalScope scope, List<Long> excludeIds,
            int limit, double minScore, long embeddingProfileId,
            RetrievalFilters filters) {
        if (!available) return SearchResult.success(List.of());
        if (query == null || query.isBlank()) return SearchResult.success(List.of());
        if (scope != null && scope.matchNone()) return SearchResult.success(List.of());
        
        try {
            List<Map<String, Object>> rows =
                    executeSearch(
                            query.trim(), scope, limit,
                            embeddingProfileId, filters);
            log.debug("pg_trgm search returned {} rows (queryChars={})", rows.size(), query.length());
            List<RetrievalResult> candidates = rows.stream()
                    .filter(row -> !isExcluded(row, excludeIds))
                    .map(row -> {
                        // similarity() can return NULL for edge cases (e.g., empty strings)
                        Number scoreNum = (Number) row.get("score_trgm");
                        double score = scoreNum != null ? scoreNum.doubleValue() : 0.0;
                        return toResult(row, score);
                    })
                    .toList();
            List<RetrievalResult> results = candidates.stream()
                    .filter(r -> r.getScore() >= minScore)
                    .limit(limit)
                    .toList();
            return SearchResult.success(results, candidates.size());
        } catch (Exception e) {
            // Resilience: search failure returns empty list (graceful degradation)
            log.warn("pg_trgm search failed (queryChars={}): {}", query.length(), e.getMessage());
            return SearchResult.failure(e.getClass().getSimpleName());
        }
    }
    
    List<Map<String, Object>> executeSearch(
            String query, RetrievalScope retrievalScope,
            int limit, long embeddingProfileId,
            RetrievalFilters filters) {
        if (filters == null || filters.isEmpty()) {
            return executeSearch(
                    query, retrievalScope, limit, embeddingProfileId);
        }
        return executeSearchInternal(
                query, retrievalScope, limit,
                embeddingProfileId, filters);
    }

    List<Map<String, Object>> executeSearch(
            String query, RetrievalScope retrievalScope,
            int limit, long embeddingProfileId) {
        return executeSearchInternal(
                query, retrievalScope, limit,
                embeddingProfileId, RetrievalFilters.none());
    }

    private List<Map<String, Object>> executeSearchInternal(
            String query, RetrievalScope retrievalScope,
            int limit, long embeddingProfileId,
            RetrievalFilters filters) {
        String select = "SELECT e.id AS local_chunk_id, v.id AS embedding_id, "
                + "d.document_revision AS evidence_revision, d.content_hash AS evidence_content_hash, "
                + "'KEYWORD' AS evidence_index_kind, NULL::bigint AS evidence_profile_id, "
                + "s.local_index_generation AS evidence_generation, s.chunker_version AS evidence_chunker, "
                + "e.chunk_text, e.document_id, e.chunk_index, "
                + currentMetadataSql() + ", "
                + "d.collection_id AS collection_id, "
                + "(SELECT c.collection_key FROM rag_collection c WHERE c.id = d.collection_id) AS collection_key, "
                + "d.title AS document_title, d.source AS document_source, "
                + "d.original_filename AS original_filename, "
                + "CASE "
                + "WHEN e.chunk_text ILIKE ? "
                + "  OR d.title ILIKE ? "
                + "THEN 1.0 "
                + "ELSE similarity(e.chunk_text, ?) "
                + "END AS score_trgm";
        String scope = KeywordIndexSqlScope.fromAndFreshness(
                embeddingProfileId,
                descriptorProvider.textDescriptor().chunkerVersion(),
                descriptorProvider.jsonRecordDescriptor().chunkerVersion());
        RetrievalScopeSql.Fragment fragment =
                RetrievalScopeSql.build(retrievalScope, filters);
        String sql = select + scope + fragment.sql()
                + "AND ("
                // pg_trgm 的 GIN(gin_trgm_ops) 只被 % / LIKE / ILIKE 命中；
                // 原来的 POSITION()>0 与 similarity()>=? 都无法走索引。
                + "e.chunk_text % ? "
                + "OR e.chunk_text ILIKE ? "
                + "OR d.title ILIKE ? "
                + "OR similarity(e.chunk_text, ?) >= ?"
                + ") "
                + "ORDER BY score_trgm DESC, e.document_id, e.chunk_index LIMIT ?";
        List<Object> args = new ArrayList<>();
        args.add("%" + query + "%");
        args.add("%" + query + "%");
        args.add(query);
        args.addAll(fragment.args());
        args.add(query);
        args.add("%" + query + "%");
        args.add("%" + query + "%");
        args.add(query);
        args.add(SIMILARITY_THRESHOLD);
        args.add(limit);
        return queryWithSimilarityThreshold(sql, args.toArray());
    }

    /**
     * pg_trgm 的 {@code %} 运算符使用会话级 {@code pg_trgm.similarity_threshold}。
     *
     * <p>只读事务内在同一连接上先 {@code SET LOCAL} 再查询，事务结束自动复位，
     * 不污染连接池；无事务时保持 {@code pgvector} 阈值默认值，并由 SQL 中显式的
     * {@code similarity(...) >= ?} 维持原有打分门槛。索引命中由 {@code %} /
     * {@code ILIKE} 谓词保证，与阈值无关。</p>
     */
    private List<Map<String, Object>> queryWithSimilarityThreshold(
            String sql, Object[] args) {
        if (readOnlyTransaction != null
                && !org.springframework.transaction.support.TransactionSynchronizationManager
                        .isActualTransactionActive()) {
            return readOnlyTransaction.execute(status -> {
                jdbcTemplate.execute(
                        "SET LOCAL pg_trgm.similarity_threshold = " + SIMILARITY_THRESHOLD);
                return jdbcTemplate.queryForList(sql, args);
            });
        }
        if (org.springframework.transaction.support.TransactionSynchronizationManager
                .isActualTransactionActive()) {
            jdbcTemplate.execute(
                    "SET LOCAL pg_trgm.similarity_threshold = " + SIMILARITY_THRESHOLD);
        }
        return jdbcTemplate.queryForList(sql, args);
    }

    private String currentMetadataSql() {
        return "(COALESCE(e.metadata, '{}'::jsonb) "
                + "|| COALESCE(d.metadata, '{}'::jsonb) "
                + "|| jsonb_build_object("
                + "'title', d.title, 'documentType', d.document_type)) "
                + "AS metadata";
    }
    
    private boolean isExcluded(Map<String, Object> row, List<Long> excludeIds) {
        if (excludeIds == null || excludeIds.isEmpty()) return false;
        Object embeddingId = row.get("embedding_id");
        if (embeddingId instanceof Number number) {
            return excludeIds.contains(number.longValue());
        }
        // Compatibility for fixed-result/unit-test rows from the pre-V43 SQL.
        if (!row.containsKey("local_chunk_id")
                && row.get("id") instanceof Number number) {
            return excludeIds.contains(number.longValue());
        }
        return false;
    }
    
    private RetrievalResult toResult(Map<String, Object> row, double score) {
        RetrievalResult r = new RetrievalResult();
        r.setDocumentId(String.valueOf(row.get("document_id")));
        r.setChunkText((String) row.get("chunk_text"));
        r.setScore(score);
        r.setVectorScore(0.0);
        r.setFulltextScore(score);
        r.setChunkIndex(((Number) row.get("chunk_index")).intValue());
        Object metadata = row.get("metadata");
        if (metadata instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> meta = (Map<String, Object>) metadata;
            r.setMetadata(meta);
        }
        RetrievalResultProvenance.applyDocumentFields(r, row);
        return r;
    }
}
