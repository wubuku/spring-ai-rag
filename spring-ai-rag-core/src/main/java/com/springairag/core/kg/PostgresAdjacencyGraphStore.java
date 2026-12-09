package com.springairag.core.kg;

import com.springairag.api.kg.GraphEvidenceRef;
import com.springairag.api.kg.GraphExpansionRequest;
import com.springairag.api.kg.GraphExpansionResult;
import com.springairag.api.kg.GraphStore;
import com.springairag.core.retrieval.RetrievalFilters;
import com.springairag.core.retrieval.RetrievalScope;
import com.springairag.core.retrieval.RetrievalScopeSql;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PostgreSQL-native adjacency-table implementation of {@link GraphStore}.
 *
 * <p>Security and performance invariants:
 * <ul>
 *   <li>All queries rely on PostgreSQL RLS ({@code tenant_id = current_setting('app.current_tenant_id', true)})
 *       plus explicit per-hop ACL and active-collection pushdown via {@link RetrievalScopeSql#buildDocumentOnly};</li>
 *   <li>Seed resolution only matches entities backed by at least one authorized active document,
 *       preventing cross-collection existence or degree side channels;</li>
 *   <li>Traversal uses bounded unrolled 1–2 hop queries with {@code LATERAL (... LIMIT :degreeCap)},
 *       {@code maxNodes}, and wall-clock {@code deadlineMs} guardrails;</li>
 *   <li>Zero pessimistic locks or advisory locks.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(prefix = "rag.kg", name = "enabled", havingValue = "true")
public class PostgresAdjacencyGraphStore implements GraphStore {

    private static final String ACTIVE_DOC_PREDICATE =
            " d.enabled = TRUE AND d.source_deleted_at IS NULL "
                    + "AND (d.collection_id IS NULL OR (c.deleted = FALSE AND c.enabled = TRUE AND c.purged_at IS NULL)) ";

    private final JdbcTemplate jdbcTemplate;

    public PostgresAdjacencyGraphStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String providerName() {
        return "postgres-adjacency";
    }

    @Override
    @Transactional(readOnly = true)
    public GraphExpansionResult expand(GraphExpansionRequest request) {
        long startedNs = System.nanoTime();
        if (request == null || request.scope().matchNone()) {
            return GraphExpansionResult.empty(0L);
        }

        RetrievalScope retrievalScope = GraphScopeMapper.toRetrievalScope(request.scope());
        if (retrievalScope.matchNone()) {
            return GraphExpansionResult.empty(elapsedMs(startedNs));
        }

        List<String> seedTerms = request.seedTerms().isEmpty()
                ? GraphSeedTermExtractor.extract(request.query())
                : request.seedTerms().stream()
                        .map(GraphSeedTermExtractor::normalizeAlias)
                        .filter(s -> !s.isBlank())
                        .distinct()
                        .toList();
        if (seedTerms.isEmpty()) {
            return GraphExpansionResult.empty(elapsedMs(startedNs));
        }

        RetrievalScopeSql.Fragment scopeFrag =
                RetrievalScopeSql.buildDocumentOnly(retrievalScope, RetrievalFilters.none());

        // 1. Resolve authorized seed entities
        List<SeedEntity> seeds = findAuthorizedSeeds(seedTerms, scopeFrag, request.seedLimit());
        if (seeds.isEmpty()) {
            return GraphExpansionResult.empty(elapsedMs(startedNs));
        }

        Map<Long, Integer> entityMinHop = new LinkedHashMap<>();
        Map<Long, String> entityNames = new LinkedHashMap<>();
        List<Long> frontier = new ArrayList<>();
        for (SeedEntity seed : seeds) {
            if (entityMinHop.size() >= request.maxNodes()) {
                break;
            }
            entityMinHop.put(seed.entityId(), 0);
            entityNames.put(seed.entityId(), seed.canonicalName());
            frontier.add(seed.entityId());
        }

        List<TraversedEdge> traversedEdges = new ArrayList<>();
        boolean truncated = false;
        boolean timedOut = false;

        // 2. Unrolled 1..maxHops bounded traversal with per-hop ACL pushdown
        for (int hop = 1; hop <= request.maxHops(); hop++) {
            if (frontier.isEmpty()) {
                break;
            }
            if (elapsedMs(startedNs) >= request.deadlineMs()) {
                timedOut = true;
                break;
            }
            int remainingNodeBudget = request.maxNodes() - entityMinHop.size();
            List<TraversedEdge> hopEdges = traverseOneHop(
                    frontier, scopeFrag, request.degreeCap(), hop);
            List<Long> nextFrontier = new ArrayList<>();
            for (TraversedEdge edge : hopEdges) {
                traversedEdges.add(edge);
                entityNames.putIfAbsent(edge.neighborEntityId(), edge.neighborName());
                if (!entityMinHop.containsKey(edge.neighborEntityId())) {
                    if (remainingNodeBudget <= 0) {
                        truncated = true;
                        continue;
                    }
                    entityMinHop.put(edge.neighborEntityId(), hop);
                    nextFrontier.add(edge.neighborEntityId());
                    remainingNodeBudget--;
                }
            }
            frontier = nextFrontier;
        }

        // 3. Hydrate and rank authorized evidence references
        List<GraphEvidenceRef> evidence = collectAuthorizedEvidence(
                entityMinHop, entityNames, traversedEdges, scopeFrag, request.maxEvidence());

        return new GraphExpansionResult(
                evidence,
                seeds.size(),
                entityMinHop.size(),
                traversedEdges.size(),
                truncated,
                timedOut,
                elapsedMs(startedNs));
    }

    private List<SeedEntity> findAuthorizedSeeds(
            List<String> seedTerms,
            RetrievalScopeSql.Fragment scopeFrag,
            int seedLimit) {
        String sql = """
                SELECT DISTINCT e.id AS entity_id,
                                e.collection_id,
                                e.canonical_name
                FROM rag_kg_entity_alias a
                JOIN rag_kg_entity e ON e.id = a.entity_id
                WHERE a.alias_norm = ANY (?)
                  AND (
                      EXISTS (
                          SELECT 1
                          FROM rag_kg_entity_mention em
                          JOIN rag_documents d ON d.id = em.document_id
                          LEFT JOIN rag_collection c ON c.id = d.collection_id
                          WHERE em.entity_id = e.id
                            AND """ + ACTIVE_DOC_PREDICATE + scopeFrag.sql() + """
                      )
                      OR EXISTS (
                          SELECT 1
                          FROM rag_kg_fact f
                          JOIN rag_kg_fact_evidence fe ON fe.fact_id = f.id
                          JOIN rag_documents d ON d.id = fe.document_id
                          LEFT JOIN rag_collection c ON c.id = d.collection_id
                          WHERE (f.subject_entity_id = e.id OR f.object_entity_id = e.id)
                            AND """ + ACTIVE_DOC_PREDICATE + scopeFrag.sql() + """
                      )
                  )
                ORDER BY e.id ASC
                LIMIT ?
                """;
        List<Object> args = new ArrayList<>();
        args.add(new SqlArrayValue("varchar", seedTerms.toArray(new String[0])));
        args.addAll(scopeFrag.args());
        args.addAll(scopeFrag.args());
        args.add(seedLimit);

        return jdbcTemplate.query(sql, (rs, rowNum) -> new SeedEntity(
                rs.getLong("entity_id"),
                rs.getLong("collection_id"),
                rs.getString("canonical_name")), args.toArray());
    }

    private List<TraversedEdge> traverseOneHop(
            List<Long> frontier,
            RetrievalScopeSql.Fragment scopeFrag,
            int degreeCap,
            int hop) {
        String sql = """
                SELECT edges.fact_id,
                       edges.source_entity_id,
                       edges.neighbor_entity_id,
                       edges.predicate_code,
                       edges.confidence,
                       ne.canonical_name AS neighbor_name
                FROM unnest(?) AS src(entity_id)
                CROSS JOIN LATERAL (
                    SELECT f.id AS fact_id,
                           src.entity_id AS source_entity_id,
                           CASE WHEN f.subject_entity_id = src.entity_id
                                THEN f.object_entity_id
                                ELSE f.subject_entity_id
                           END AS neighbor_entity_id,
                           f.predicate_code,
                           f.confidence
                    FROM rag_kg_fact f
                    WHERE (f.subject_entity_id = src.entity_id OR f.object_entity_id = src.entity_id)
                      AND EXISTS (
                          SELECT 1
                          FROM rag_kg_fact_evidence fe
                          JOIN rag_documents d ON d.id = fe.document_id
                          LEFT JOIN rag_collection c ON c.id = d.collection_id
                          WHERE fe.fact_id = f.id
                            AND """ + ACTIVE_DOC_PREDICATE + scopeFrag.sql() + """
                      )
                    ORDER BY f.confidence DESC, f.id ASC
                    LIMIT ?
                ) AS edges
                JOIN rag_kg_entity ne ON ne.id = edges.neighbor_entity_id
                """;
        List<Object> args = new ArrayList<>();
        args.add(new SqlArrayValue("bigint", frontier.toArray(new Long[0])));
        args.addAll(scopeFrag.args());
        args.add(degreeCap);

        return jdbcTemplate.query(sql, (rs, rowNum) -> new TraversedEdge(
                rs.getLong("fact_id"),
                rs.getLong("source_entity_id"),
                rs.getLong("neighbor_entity_id"),
                rs.getString("predicate_code"),
                rs.getDouble("confidence"),
                rs.getString("neighbor_name"),
                hop), args.toArray());
    }

    private List<GraphEvidenceRef> collectAuthorizedEvidence(
            Map<Long, Integer> entityMinHop,
            Map<Long, String> entityNames,
            List<TraversedEdge> traversedEdges,
            RetrievalScopeSql.Fragment scopeFrag,
            int maxEvidence) {

        Map<DocChunkKey, EvidenceAccumulator> accMap = new LinkedHashMap<>();

        // A. Evidence from traversed facts
        if (!traversedEdges.isEmpty()) {
            Map<Long, TraversedEdge> edgeByFact = new LinkedHashMap<>();
            for (TraversedEdge edge : traversedEdges) {
                edgeByFact.merge(edge.factId(), edge,
                        (a, b) -> a.hop() <= b.hop() ? a : b);
            }
            Long[] factIds = edgeByFact.keySet().toArray(new Long[0]);
            String factSql = """
                    SELECT fe.fact_id,
                           fe.document_id,
                           fe.chunk_index,
                           d.collection_id,
                           fe.snippet
                    FROM rag_kg_fact_evidence fe
                    JOIN rag_documents d ON d.id = fe.document_id
                    LEFT JOIN rag_collection c ON c.id = d.collection_id
                    WHERE fe.fact_id = ANY (?)
                      AND """ + ACTIVE_DOC_PREDICATE + scopeFrag.sql();
            List<Object> args = new ArrayList<>();
            args.add(new SqlArrayValue("bigint", factIds));
            args.addAll(scopeFrag.args());

            jdbcTemplate.query(factSql, rs -> {
                long factId = rs.getLong("fact_id");
                long docId = rs.getLong("document_id");
                int chunkIdx = rs.getInt("chunk_index");
                long colId = rs.getLong("collection_id");
                String snippet = rs.getString("snippet");
                TraversedEdge edge = edgeByFact.get(factId);
                if (edge == null) {
                    return;
                }
                double hopWeight = edge.hop() == 1 ? 0.75 : 0.45;
                double delta = hopWeight * edge.confidence();
                DocChunkKey key = new DocChunkKey(docId, chunkIdx);
                EvidenceAccumulator acc = accMap.computeIfAbsent(
                        key, k -> new EvidenceAccumulator(docId, chunkIdx, colId));
                acc.addScore(delta, edge.hop());
                acc.addEntity(entityNames.get(edge.sourceEntityId()));
                acc.addEntity(edge.neighborName());
                acc.addPredicate(edge.predicateCode());
                acc.setSnippetIfAbsent(snippet);
            }, args.toArray());
        }

        // B. Evidence from entity mentions for reached entities
        if (!entityMinHop.isEmpty()) {
            Long[] entityIds = entityMinHop.keySet().toArray(new Long[0]);
            String mentionSql = """
                    SELECT em.entity_id,
                           em.document_id,
                           em.chunk_index,
                           d.collection_id,
                           em.mention_text
                    FROM rag_kg_entity_mention em
                    JOIN rag_documents d ON d.id = em.document_id
                    LEFT JOIN rag_collection c ON c.id = d.collection_id
                    WHERE em.entity_id = ANY (?)
                      AND """ + ACTIVE_DOC_PREDICATE + scopeFrag.sql();
            List<Object> args = new ArrayList<>();
            args.add(new SqlArrayValue("bigint", entityIds));
            args.addAll(scopeFrag.args());

            jdbcTemplate.query(mentionSql, rs -> {
                long entityId = rs.getLong("entity_id");
                long docId = rs.getLong("document_id");
                int chunkIdx = rs.getInt("chunk_index");
                long colId = rs.getLong("collection_id");
                String mentionText = rs.getString("mention_text");
                int hop = entityMinHop.getOrDefault(entityId, 2);
                double delta = hop == 0 ? 1.0 : (hop == 1 ? 0.65 : 0.4);
                DocChunkKey key = new DocChunkKey(docId, chunkIdx);
                EvidenceAccumulator acc = accMap.computeIfAbsent(
                        key, k -> new EvidenceAccumulator(docId, chunkIdx, colId));
                acc.addScore(delta, hop);
                acc.addEntity(entityNames.getOrDefault(entityId, mentionText));
                acc.setSnippetIfAbsent(mentionText);
            }, args.toArray());
        }

        return accMap.values().stream()
                .map(EvidenceAccumulator::toRef)
                .sorted(Comparator
                        .comparingDouble(GraphEvidenceRef::score).reversed()
                        .thenComparingInt(GraphEvidenceRef::minHop)
                        .thenComparingLong(GraphEvidenceRef::documentId)
                        .thenComparingInt(GraphEvidenceRef::chunkIndex))
                .limit(maxEvidence)
                .toList();
    }

    private static long elapsedMs(long startedNs) {
        return (System.nanoTime() - startedNs) / 1_000_000L;
    }

    private record SeedEntity(long entityId, long collectionId, String canonicalName) {
    }

    private record TraversedEdge(
            long factId,
            long sourceEntityId,
            long neighborEntityId,
            String predicateCode,
            double confidence,
            String neighborName,
            int hop) {
    }

    private record DocChunkKey(long documentId, int chunkIndex) {
    }

    private static final class EvidenceAccumulator {
        private final long documentId;
        private final int chunkIndex;
        private final long collectionId;
        private double score = 0.0;
        private int minHop = Integer.MAX_VALUE;
        private final Set<String> entities = new LinkedHashSet<>();
        private final Set<String> predicates = new LinkedHashSet<>();
        private String snippet;

        EvidenceAccumulator(long documentId, int chunkIndex, long collectionId) {
            this.documentId = documentId;
            this.chunkIndex = chunkIndex;
            this.collectionId = collectionId;
        }

        void addScore(double delta, int hop) {
            this.score += delta;
            if (hop < this.minHop) {
                this.minHop = hop;
            }
        }

        void addEntity(String name) {
            if (name != null && !name.isBlank()) {
                entities.add(name);
            }
        }

        void addPredicate(String predicate) {
            if (predicate != null && !predicate.isBlank()) {
                predicates.add(predicate);
            }
        }

        void setSnippetIfAbsent(String candidate) {
            if (this.snippet == null && candidate != null && !candidate.isBlank()) {
                this.snippet = candidate;
            }
        }

        GraphEvidenceRef toRef() {
            return new GraphEvidenceRef(
                    documentId,
                    chunkIndex,
                    collectionId,
                    score,
                    minHop == Integer.MAX_VALUE ? 0 : minHop,
                    List.copyOf(entities),
                    List.copyOf(predicates),
                    snippet);
        }
    }
}
