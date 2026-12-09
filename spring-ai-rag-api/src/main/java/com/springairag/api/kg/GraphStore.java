package com.springairag.api.kg;

/**
 * Pluggable Knowledge Graph store SPI.
 *
 * <p>Default implementation uses PostgreSQL adjacency tables with RLS and per-hop ACL
 * pushdown ({@code PostgresAdjacencyGraphStore}). Alternate backends (e.g. Apache AGE,
 * Neo4j) can be plugged in behind this SPI without changing callers.
 */
public interface GraphStore {

    /**
     * Expand query seed terms across the authorized scope and return ranked document-chunk evidence.
     */
    GraphExpansionResult expand(GraphExpansionRequest request);

    /**
     * Human-readable provider identifier for retrieval trace stages.
     */
    String providerName();
}
