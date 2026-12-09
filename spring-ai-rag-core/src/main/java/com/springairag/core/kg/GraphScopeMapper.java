package com.springairag.core.kg;

import com.springairag.api.kg.GraphRetrievalScope;
import com.springairag.core.retrieval.RetrievalScope;

/**
 * Bidirectional mapper between core {@link RetrievalScope} and API {@link GraphRetrievalScope}.
 */
public final class GraphScopeMapper {

    private GraphScopeMapper() {
    }

    public static GraphRetrievalScope toGraphScope(RetrievalScope scope) {
        if (scope == null || scope.matchNone()) {
            return GraphRetrievalScope.matchNoneScope();
        }
        GraphRetrievalScope.CollectionFilter filter = switch (scope.collectionFilter()) {
            case NONE -> GraphRetrievalScope.CollectionFilter.NONE;
            case ANY_ASSIGNED -> GraphRetrievalScope.CollectionFilter.ANY_ASSIGNED;
            case SELECTED -> GraphRetrievalScope.CollectionFilter.SELECTED;
        };
        return new GraphRetrievalScope(
                filter,
                scope.collectionIds(),
                scope.documentIds(),
                scope.documentType(),
                false);
    }

    public static RetrievalScope toRetrievalScope(GraphRetrievalScope scope) {
        if (scope == null || scope.matchNone()) {
            return RetrievalScope.noMatches();
        }
        RetrievalScope.CollectionFilter filter = switch (scope.collectionFilter()) {
            case NONE -> RetrievalScope.CollectionFilter.NONE;
            case ANY_ASSIGNED -> RetrievalScope.CollectionFilter.ANY_ASSIGNED;
            case SELECTED -> RetrievalScope.CollectionFilter.SELECTED;
        };
        if (filter == RetrievalScope.CollectionFilter.SELECTED && scope.collectionIds().isEmpty()) {
            return RetrievalScope.noMatches();
        }
        return new RetrievalScope(
                filter,
                scope.collectionIds(),
                scope.documentIds(),
                scope.documentType(),
                false);
    }
}
