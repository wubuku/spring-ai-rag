package com.springairag.core.domainmodel;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;

/**
 * A single deterministic semantic unit decomposed from a DDDML YAML/JSON model file.
 */
public record DddmlUnit(
        String unitType,
        String unitName,
        String externalId,
        String title,
        String retrievalText,
        ObjectNode jsonbPayload,
        Map<String, Object> metadata) {
}
