package com.springairag.api.kg;

import java.util.List;

/**
 * A single document-chunk evidence reference discovered via graph expansion.
 */
public record GraphEvidenceRef(
        long documentId,
        int chunkIndex,
        long collectionId,
        double score,
        int minHop,
        List<String> matchedEntities,
        List<String> matchedPredicates,
        String snippet) {

    public GraphEvidenceRef {
        matchedEntities = matchedEntities == null ? List.of() : List.copyOf(matchedEntities);
        matchedPredicates = matchedPredicates == null ? List.of() : List.copyOf(matchedPredicates);
    }
}
