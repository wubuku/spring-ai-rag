package com.springairag.core.domainmodel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.springairag.core.properties.RagDomainModelProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("DddmlUnitDecomposer Tests")
class DddmlUnitDecomposerTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final DddmlYamlParser parser = new DddmlYamlParser(mapper, new RagDomainModelProperties());
    private final DddmlUnitDecomposer decomposer = new DddmlUnitDecomposer(mapper, new RagDomainModelProperties());

    @Test
    @DisplayName("decomposes aggregates, valueObjects, enumObjects, services, and configuration deterministically")
    void decomposesDeterministically() {
        String yaml = """
                configuration:
                  boundedContextName: Commerce
                aggregates:
                  Order:
                    description: Order lifecycle aggregate
                    properties:
                      orderId:
                        type: string
                      total:
                        type: Money
                    methods:
                      Confirm:
                        event: OrderConfirmed
                  Inventory:
                    description: Stock reservation aggregate
                valueObjects:
                  Money:
                    properties:
                      amount:
                        type: decimal
                enumObjects:
                  OrderStatus:
                    values:
                      DRAFT: Draft
                      CONFIRMED: Confirmed
                services:
                  PaymentGateway:
                    methods:
                      Authorize:
                        event: PaymentAuthorized
                """;
        ObjectNode root = parser.parse(yaml);
        List<DddmlUnit> units = decomposer.decompose(
                "/dddml\\commerce.yaml", root, Map.of("repo_name", "commerce-repo"));

        assertEquals(6, units.size());
        assertEquals("dddml:dddml/commerce.yaml#AGGREGATE:Inventory", units.get(0).externalId());
        assertEquals("dddml:dddml/commerce.yaml#AGGREGATE:Order", units.get(1).externalId());
        assertEquals("dddml:dddml/commerce.yaml#VALUE_OBJECT:Money", units.get(2).externalId());
        assertEquals("dddml:dddml/commerce.yaml#ENUM_OBJECT:OrderStatus", units.get(3).externalId());
        assertEquals("dddml:dddml/commerce.yaml#SERVICE:PaymentGateway", units.get(4).externalId());
        assertEquals("dddml:dddml/commerce.yaml#CONFIGURATION:configuration", units.get(5).externalId());

        DddmlUnit order = units.get(1);
        assertEquals("unit", order.metadata().get(DddmlUnitDecomposer.META_LAYER));
        assertEquals("dddml/commerce.yaml", order.metadata().get(DddmlUnitDecomposer.META_FILE_PATH));
        assertEquals("commerce-repo", order.metadata().get("repo_name"));
        assertTrue(order.retrievalText().contains("OrderConfirmed"));
        assertEquals("dddml-raw:dddml/commerce.yaml",
                order.jsonbPayload().path("_dddmlMeta").path("rawExternalId").asText());
    }

    @Test
    @DisplayName("rejects path traversal and excessive unit counts")
    void rejectsPathTraversalAndExcessUnits() {
        ObjectNode root = parser.parse("aggregates:\n  A: {}\n  B: {}\n");
        assertThrows(IllegalArgumentException.class,
                () -> decomposer.decompose("../secret.yaml", root, Map.of()));

        RagDomainModelProperties small = new RagDomainModelProperties();
        small.setMaxUnitsPerFile(1);
        DddmlUnitDecomposer limited = new DddmlUnitDecomposer(mapper, small);
        assertThrows(IllegalArgumentException.class,
                () -> limited.decompose("a.yaml", root, Map.of()));
    }
}
