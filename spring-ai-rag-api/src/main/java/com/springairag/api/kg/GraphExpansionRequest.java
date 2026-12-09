package com.springairag.api.kg;

import java.util.List;

/**
 * Request for bounded multi-hop Knowledge Graph expansion.
 */
public record GraphExpansionRequest(
        String query,
        List<String> seedTerms,
        GraphRetrievalScope scope,
        int maxHops,
        int seedLimit,
        int degreeCap,
        int maxNodes,
        int maxEvidence,
        long deadlineMs) {

    public GraphExpansionRequest {
        seedTerms = seedTerms == null ? List.of() : List.copyOf(seedTerms);
        scope = scope == null ? GraphRetrievalScope.matchNoneScope() : scope;
        maxHops = Math.max(1, Math.min(maxHops, 2));
        seedLimit = Math.max(1, Math.min(seedLimit, 32));
        degreeCap = Math.max(1, Math.min(degreeCap, 64));
        maxNodes = Math.max(1, Math.min(maxNodes, 256));
        maxEvidence = Math.max(1, Math.min(maxEvidence, 100));
        deadlineMs = Math.max(10L, Math.min(deadlineMs, 5_000L));
    }
}
