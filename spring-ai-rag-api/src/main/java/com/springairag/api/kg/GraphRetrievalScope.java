package com.springairag.api.kg;

import java.util.List;

/**
 * Pure-API authorization and filter scope passed to {@link GraphStore} implementations.
 * Mirrors {@code com.springairag.core.retrieval.RetrievalScope} without coupling
 * {@code spring-ai-rag-api} to {@code spring-ai-rag-core}.
 */
public record GraphRetrievalScope(
        CollectionFilter collectionFilter,
        List<Long> collectionIds,
        List<Long> documentIds,
        String documentType,
        boolean matchNone) {

    public enum CollectionFilter {
        NONE,
        ANY_ASSIGNED,
        SELECTED
    }

    public GraphRetrievalScope {
        collectionFilter = collectionFilter == null ? CollectionFilter.NONE : collectionFilter;
        collectionIds = collectionIds == null ? List.of() : List.copyOf(collectionIds);
        documentIds = documentIds == null ? List.of() : List.copyOf(documentIds);
    }

    public static GraphRetrievalScope matchNoneScope() {
        return new GraphRetrievalScope(CollectionFilter.SELECTED, List.of(), List.of(), null, true);
    }

    public static GraphRetrievalScope selectedCollections(List<Long> collectionIds) {
        if (collectionIds == null || collectionIds.isEmpty()) {
            return matchNoneScope();
        }
        return new GraphRetrievalScope(CollectionFilter.SELECTED, collectionIds, List.of(), null, false);
    }
}
