package com.springairag.core.domainmodel;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.springairag.api.dto.DddmlDeleteByFileRequest;
import com.springairag.api.dto.DddmlDeleteByFileResponse;
import com.springairag.api.dto.DddmlSyncRequest;
import com.springairag.api.dto.DddmlSyncResponse;
import com.springairag.api.enums.EmbeddingPolicy;
import com.springairag.core.entity.RagCollection;
import com.springairag.core.entity.RagDocument;
import com.springairag.core.kg.DddmlGraphProjectionHook;
import com.springairag.core.kg.KgInvalidationHook;
import com.springairag.core.security.ApiKeyCollectionAccess;
import com.springairag.core.service.CollectionIdentityResolver;
import com.springairag.core.service.DocumentMutationService;
import com.springairag.core.util.DigestUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Coordinates atomic single-transaction two-layer DDDML storage (Layer-1 raw YAML
 * with {@code embeddingPolicy=SKIP} + Layer-2 decomposed {@code json-record} units +
 * stale-unit tombstoning + optional deterministic KG projection).
 */
@Service
public class DddmlSyncService {

    private final DddmlYamlParser yamlParser;
    private final DddmlUnitDecomposer decomposer;
    private final DocumentMutationService mutationService;
    private final CollectionIdentityResolver collectionIdentityResolver;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private DddmlGraphProjectionHook graphProjectionHook;
    private KgInvalidationHook kgInvalidationHook;

    @Autowired
    public DddmlSyncService(
            DddmlYamlParser yamlParser,
            DddmlUnitDecomposer decomposer,
            DocumentMutationService mutationService,
            CollectionIdentityResolver collectionIdentityResolver,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager) {
        this.yamlParser = yamlParser;
        this.decomposer = decomposer;
        this.mutationService = mutationService;
        this.collectionIdentityResolver = collectionIdentityResolver;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Autowired(required = false)
    void setGraphProjectionHook(DddmlGraphProjectionHook graphProjectionHook) {
        this.graphProjectionHook = graphProjectionHook;
    }

    @Autowired(required = false)
    void setKgInvalidationHook(KgInvalidationHook kgInvalidationHook) {
        this.kgInvalidationHook = kgInvalidationHook;
    }

    public DddmlSyncResponse syncFile(DddmlSyncRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        String collectionKey = requireNonBlank(request.getCollectionKey(), "collectionKey");
        boolean embedUnits = request.getEmbedUnits() == null || Boolean.TRUE.equals(request.getEmbedUnits());
        boolean projectGraph = request.getProjectGraph() == null || Boolean.TRUE.equals(request.getProjectGraph());
        if (projectGraph && !embedUnits) {
            throw new IllegalArgumentException(
                    "projectGraph=true requires embedUnits=true because embeddingPolicy=SKIP "
                            + "does not materialize rag_document_chunks needed for graph evidence hydration");
        }
        RagCollection collection = ApiKeyCollectionAccess.requireActiveCollectionByKey(
                collectionKey,
                ApiKeyCollectionAccess.currentPolicy(),
                collectionIdentityResolver);
        String namespace = mutationService.normalizeSourceNamespace(request.getSourceNamespace());
        String filePath = DddmlUnitDecomposer.normalizeFilePath(request.getFilePath());

        ObjectNode parsedRoot = yamlParser.parse(request.getYamlContent());
        Map<String, String> provenance = buildProvenance(request);
        List<DddmlUnit> units = decomposer.decompose(filePath, parsedRoot, provenance);

        String rawExternalId = DddmlUnitDecomposer.rawExternalId(filePath);
        String sourceRevision = normalizeOptional(request.getSourceRevision());
        String expectedSourceRevision = normalizeOptional(request.getExpectedSourceRevision());
        EmbeddingPolicy unitPolicy = embedUnits ? EmbeddingPolicy.ASYNC : EmbeddingPolicy.SKIP;

        Map<String, Object> rawMetadata = new LinkedHashMap<>();
        rawMetadata.put(DddmlUnitDecomposer.META_LAYER, DddmlUnitDecomposer.LAYER_RAW);
        rawMetadata.put(DddmlUnitDecomposer.META_FILE_PATH, filePath);
        provenance.forEach(rawMetadata::put);

        List<DocumentMutationService.InTransactionMutationResult> postCommitBatch = new ArrayList<>();

        DddmlSyncResponse response = Objects.requireNonNull(transactionTemplate.execute(status -> {
            // 1. Layer-1 raw YAML document (always embeddingPolicy=SKIP so raw file does not burn embedding tokens)
            DocumentMutationService.InTransactionMutationResult rawResult =
                    mutationService.upsertExternalInCurrentTransaction(
                            collection.getId(),
                            collectionKey,
                            namespace,
                            rawExternalId,
                            sourceRevision,
                            expectedSourceRevision,
                            "DDDML Raw: " + filePath,
                            request.getYamlContent(),
                            "dddml:" + filePath,
                            "yaml",
                            rawMetadata,
                            null,
                            false,
                            EmbeddingPolicy.SKIP,
                            "DDDML_RAW_SYNC");
            postCommitBatch.add(rawResult);

            // 2. Find previously active decomposed units for this filePath before upsert
            List<String> existingUnitExternalIds = findActiveUnitExternalIds(
                    collection.getId(), namespace, filePath);

            // 3. Upsert each Layer-2 decomposed json-record unit in the same transaction
            List<DddmlSyncResponse.UnitResult> unitResults = new ArrayList<>(units.size());
            List<DddmlGraphProjectionHook.ProjectedUnitDocument> projectedUnits = new ArrayList<>(units.size());
            Set<String> newUnitExternalIds = new LinkedHashSet<>();
            int created = 0;
            int updated = 0;
            int unchanged = 0;

            for (DddmlUnit unit : units) {
                newUnitExternalIds.add(unit.externalId());
                DocumentMutationService.InTransactionMutationResult unitMutation =
                        mutationService.upsertExternalInCurrentTransaction(
                                collection.getId(),
                                collectionKey,
                                namespace,
                                unit.externalId(),
                                sourceRevision,
                                null,
                                unit.title(),
                                unit.retrievalText(),
                                "dddml:" + filePath,
                                RagDocument.JSON_RECORD,
                                unit.metadata(),
                                unit.jsonbPayload(),
                                true,
                                unitPolicy,
                                "DDDML_UNIT_SYNC");
                postCommitBatch.add(unitMutation);
                switch (unitMutation.action()) {
                    case "CREATED" -> created++;
                    case "UPDATED" -> updated++;
                    default -> unchanged++;
                }
                unitResults.add(new DddmlSyncResponse.UnitResult(
                        unit.externalId(),
                        unit.unitType(),
                        unit.unitName(),
                        unitMutation.documentId(),
                        unitMutation.action()));
                projectedUnits.add(new DddmlGraphProjectionHook.ProjectedUnitDocument(
                        unitMutation.documentId(),
                        unitMutation.documentRevision(),
                        DigestUtils.sha256(unit.retrievalText()),
                        unit.unitType(),
                        unit.unitName(),
                        unit.externalId(),
                        unit.jsonbPayload()));
            }

            // 4. Tombstone stale units that no longer exist in the new file revision
            int tombstoned = 0;
            for (String oldExtId : existingUnitExternalIds) {
                if (!newUnitExternalIds.contains(oldExtId)) {
                    DocumentMutationService.InTransactionTombstoneResult tRes =
                            mutationService.tombstoneExternalInCurrentTransaction(
                                    collection.getId(),
                                    namespace,
                                    oldExtId,
                                    sourceRevision,
                                    null,
                                    true);
                    if (tRes != null && "DELETED".equals(tRes.action())) {
                        tombstoned++;
                    }
                }
            }

            // 5. Optional deterministic KG projection in the same transaction
            DddmlGraphProjectionHook.ProjectionOutcome graphOutcome =
                    DddmlGraphProjectionHook.ProjectionOutcome.skipped();
            if (projectGraph && graphProjectionHook != null) {
                graphOutcome = graphProjectionHook.projectInCurrentTransaction(
                        collection.getId(), filePath, parsedRoot, projectedUnits);
            }

            return new DddmlSyncResponse(
                    collectionKey,
                    collection.getId(),
                    namespace,
                    filePath,
                    rawResult.documentId(),
                    rawExternalId,
                    rawResult.action(),
                    units.size(),
                    created,
                    updated,
                    unchanged,
                    tombstoned,
                    unitResults,
                    graphOutcome.projected(),
                    graphOutcome.entitiesUpserted(),
                    graphOutcome.factsUpserted(),
                    sourceRevision);
        }));

        mutationService.completeAfterCommit(postCommitBatch);
        return response;
    }

    public DddmlDeleteByFileResponse deleteByFile(DddmlDeleteByFileRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        String collectionKey = requireNonBlank(request.getCollectionKey(), "collectionKey");
        RagCollection collection = ApiKeyCollectionAccess.requireActiveCollectionByKey(
                collectionKey,
                ApiKeyCollectionAccess.currentPolicy(),
                collectionIdentityResolver);
        String namespace = mutationService.normalizeSourceNamespace(request.getSourceNamespace());
        String filePath = DddmlUnitDecomposer.normalizeFilePath(request.getFilePath());
        String rawExternalId = DddmlUnitDecomposer.rawExternalId(filePath);
        String sourceRevision = normalizeOptional(request.getSourceRevision());
        String expectedSourceRevision = normalizeOptional(request.getExpectedSourceRevision());

        return Objects.requireNonNull(transactionTemplate.execute(status -> {
            List<String> tombstonedExternalIds = new ArrayList<>();
            boolean rawTombstoned = false;

            DocumentMutationService.InTransactionTombstoneResult rawResult =
                    mutationService.tombstoneExternalInCurrentTransaction(
                            collection.getId(),
                            namespace,
                            rawExternalId,
                            sourceRevision,
                            expectedSourceRevision,
                            false);
            if (rawResult != null && "DELETED".equals(rawResult.action())) {
                rawTombstoned = true;
                tombstonedExternalIds.add(rawExternalId);
            }

            List<String> activeUnits = findActiveUnitExternalIds(
                    collection.getId(), namespace, filePath);
            int unitsTombstoned = 0;
            for (String unitExtId : activeUnits) {
                DocumentMutationService.InTransactionTombstoneResult unitResult =
                        mutationService.tombstoneExternalInCurrentTransaction(
                                collection.getId(),
                                namespace,
                                unitExtId,
                                sourceRevision,
                                null,
                                true);
                if (unitResult != null && "DELETED".equals(unitResult.action())) {
                    unitsTombstoned++;
                    tombstonedExternalIds.add(unitExtId);
                }
            }

            boolean graphInvalidated = kgInvalidationHook != null && (rawTombstoned || unitsTombstoned > 0);
            return new DddmlDeleteByFileResponse(
                    collectionKey,
                    collection.getId(),
                    namespace,
                    filePath,
                    rawTombstoned,
                    unitsTombstoned,
                    tombstonedExternalIds,
                    graphInvalidated);
        }));
    }

    private List<String> findActiveUnitExternalIds(long collectionId, String namespace, String filePath) {
        String filterJson;
        try {
            filterJson = objectMapper.writeValueAsString(Map.of(
                    DddmlUnitDecomposer.META_LAYER, DddmlUnitDecomposer.LAYER_UNIT,
                    DddmlUnitDecomposer.META_FILE_PATH, filePath));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize metadata filter", e);
        }
        return jdbcTemplate.queryForList("""
                SELECT external_id
                FROM rag_documents
                WHERE collection_id = ?
                  AND source_namespace = ?
                  AND document_type = ?
                  AND enabled = TRUE
                  AND source_deleted_at IS NULL
                  AND metadata @> CAST(? AS jsonb)
                ORDER BY external_id
                """,
                String.class,
                collectionId,
                namespace,
                RagDocument.JSON_RECORD,
                filterJson);
    }

    private static Map<String, String> buildProvenance(DddmlSyncRequest request) {
        Map<String, String> map = new LinkedHashMap<>();
        putIfPresent(map, "repo_name", request.getRepoName());
        putIfPresent(map, "project", request.getProject());
        putIfPresent(map, "branch", request.getBranch());
        putIfPresent(map, "commit_sha", request.getCommitSha());
        return map;
    }

    private static void putIfPresent(Map<String, String> map, String key, String value) {
        if (value != null && !value.isBlank()) {
            map.put(key, value.trim());
        }
    }

    private static String normalizeOptional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
