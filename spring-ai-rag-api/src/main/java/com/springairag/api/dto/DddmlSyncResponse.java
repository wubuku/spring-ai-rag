package com.springairag.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * Response from a two-layer DDDML file sync operation.
 */
@Schema(description = "DDDML model file two-layer sync response")
public record DddmlSyncResponse(
        @Schema(description = "Collection stable key") String collectionKey,
        @Schema(description = "Collection numeric ID") Long collectionId,
        @Schema(description = "Normalized source namespace") String sourceNamespace,
        @Schema(description = "Normalized relative file path") String filePath,
        @Schema(description = "Layer-1 raw YAML document ID") Long rawDocumentId,
        @Schema(description = "Layer-1 raw YAML external ID") String rawExternalId,
        @Schema(description = "Layer-1 raw YAML mutation action (CREATED/UPDATED/UNCHANGED)") String rawAction,
        @Schema(description = "Total decomposed units in this file") int unitsTotal,
        @Schema(description = "Number of decomposed units created") int unitsCreated,
        @Schema(description = "Number of decomposed units updated") int unitsUpdated,
        @Schema(description = "Number of decomposed units unchanged") int unitsUnchanged,
        @Schema(description = "Number of stale units tombstoned") int unitsTombstoned,
        @Schema(description = "Per-unit sync results") List<UnitResult> units,
        @Schema(description = "Whether deterministic KG projection ran") boolean graphProjected,
        @Schema(description = "Number of KG entities upserted") int graphEntitiesUpserted,
        @Schema(description = "Number of KG facts upserted") int graphFactsUpserted,
        @Schema(description = "Source revision applied") String sourceRevision) {

    public DddmlSyncResponse {
        units = units == null ? List.of() : List.copyOf(units);
    }

    @Schema(description = "Per-unit sync outcome")
    public record UnitResult(
            @Schema(description = "Unit external ID") String externalId,
            @Schema(description = "Semantic unit type") String unitType,
            @Schema(description = "Semantic unit name") String unitName,
            @Schema(description = "Persisted document ID") Long documentId,
            @Schema(description = "Mutation action (CREATED/UPDATED/UNCHANGED)") String action) {
    }
}
