package com.springairag.core.kg;

/**
 * Optional in-transaction invalidation hook invoked by {@link com.springairag.core.service.DocumentMutationService}
 * when a document is disabled, tombstoned, or hard-deleted, ensuring Knowledge Graph
 * evidence, mentions, and orphan facts/entities are removed atomically in the same
 * database transaction.
 */
@FunctionalInterface
public interface KgInvalidationHook {

    /**
     * Invalidate all Knowledge Graph projections anchored to {@code documentId}
     * within the caller's active database transaction.
     *
     * @param documentId the document whose KG projections must be removed
     */
    void invalidateDocumentInCurrentTransaction(long documentId);
}
