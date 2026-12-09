package com.springairag.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * Response from tombstoning a DDDML model file and its decomposed units.
 */
@Schema(description = "DDDML model file tombstone response")
public record DddmlDeleteByFileResponse(
        @Schema(description = "Collection stable key") String collectionKey,
        @Schema(description = "Collection numeric ID") Long collectionId,
        @Schema(description = "Normalized source namespace") String sourceNamespace,
        @Schema(description = "Normalized relative file path") String filePath,
        @Schema(description = "Whether the Layer-1 raw document was tombstoned") boolean rawTombstoned,
        @Schema(description = "Number of Layer-2 decomposed units tombstoned") int unitsTombstoned,
        @Schema(description = "All external IDs tombstoned in this operation") List<String> tombstonedExternalIds,
        @Schema(description = "Whether KG projections for the tombstoned documents were invalidated") boolean graphInvalidated) {

    public DddmlDeleteByFileResponse {
        tombstonedExternalIds = tombstonedExternalIds == null
                ? List.of() : List.copyOf(tombstonedExternalIds);
    }
}
