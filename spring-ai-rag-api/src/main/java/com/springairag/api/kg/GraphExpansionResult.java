package com.springairag.api.kg;

import java.util.List;

/**
 * Result of a bounded Knowledge Graph expansion query.
 */
public record GraphExpansionResult(
        List<GraphEvidenceRef> evidence,
        int seedEntityCount,
        int visitedNodeCount,
        int traversedEdgeCount,
        boolean truncated,
        boolean timedOut,
        long elapsedMs) {

    public GraphExpansionResult {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
    }

    public static GraphExpansionResult empty(long elapsedMs) {
        return new GraphExpansionResult(List.of(), 0, 0, 0, false, false, elapsedMs);
    }
}
