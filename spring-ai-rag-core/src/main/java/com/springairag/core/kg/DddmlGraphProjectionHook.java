package com.springairag.core.kg;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/**
 * Optional deterministic Knowledge Graph projection hook invoked by
 * {@link com.springairag.core.domainmodel.DddmlSyncService} within the same
 * database transaction as the two-layer DDDML document sync.
 */
public interface DddmlGraphProjectionHook {

    ProjectionOutcome projectInCurrentTransaction(
            long collectionId,
            String filePath,
            ObjectNode parsedRoot,
            List<ProjectedUnitDocument> unitDocuments);

    record ProjectedUnitDocument(
            long documentId,
            long documentRevision,
            String contentHash,
            String unitType,
            String unitName,
            String externalId,
            ObjectNode jsonbPayload) {
    }

    record ProjectionOutcome(
            boolean projected,
            int entitiesUpserted,
            int factsUpserted) {

        public static ProjectionOutcome skipped() {
            return new ProjectionOutcome(false, 0, 0);
        }
    }
}
