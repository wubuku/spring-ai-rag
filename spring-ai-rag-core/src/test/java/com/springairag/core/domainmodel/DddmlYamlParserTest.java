package com.springairag.core.domainmodel;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.springairag.core.properties.RagDomainModelProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("DddmlYamlParser Tests")
class DddmlYamlParserTest {

    private final DddmlYamlParser parser = new DddmlYamlParser(
            new ObjectMapper(), new RagDomainModelProperties());

    @Test
    @DisplayName("parses valid JSON-subset YAML and pure JSON identically")
    void parsesValidYamlAndJson() {
        String yaml = """
                aggregates:
                  Order:
                    description: "Sales order aggregate"
                    properties:
                      orderId:
                        type: string
                      totalAmount:
                        type: decimal
                    active: true
                    retries: 3
                """;
        ObjectNode root = parser.parse(yaml);
        ObjectNode order = (ObjectNode) root.path("aggregates").path("Order");
        assertEquals("Sales order aggregate", order.path("description").asText());
        assertEquals("string", order.path("properties").path("orderId").path("type").asText());
        assertTrue(order.path("active").asBoolean());
        assertEquals(3L, order.path("retries").asLong());

        String json = "{\"aggregates\":{\"Order\":{\"description\":\"Sales order aggregate\"}}}";
        ObjectNode jsonRoot = parser.parse(json);
        assertEquals("Sales order aggregate",
                jsonRoot.path("aggregates").path("Order").path("description").asText());
    }

    @Test
    @DisplayName("rejects YAML anchors and aliases")
    void rejectsAnchorsAndAliases() {
        String yaml = """
                defaults: &def
                  type: string
                aggregates:
                  Order:
                    id: *def
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> parser.parse(yaml));
        assertTrue(ex.getMessage().toLowerCase().contains("anchor")
                || ex.getMessage().toLowerCase().contains("alias"));
    }

    @Test
    @DisplayName("rejects YAML merge keys (<<)")
    void rejectsMergeKeys() {
        String yaml = """
                aggregates:
                  Order:
                    <<: { a: 1 }
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> parser.parse(yaml));
        assertTrue(ex.getMessage().contains("<<"));
    }

    @Test
    @DisplayName("rejects custom YAML tags")
    void rejectsCustomTags() {
        String yaml = """
                aggregates:
                  Order: !!javax.script.ScriptEngineManager []
                """;
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> parser.parse(yaml));
        assertTrue(ex.getMessage().toLowerCase().contains("tag"));
    }

    @Test
    @DisplayName("rejects duplicate keys and multi-document YAML streams")
    void rejectsDuplicateKeysAndMultiDoc() {
        String dup = """
                aggregates:
                  Order:
                    a: 1
                    a: 2
                """;
        assertThrows(IllegalArgumentException.class, () -> parser.parse(dup));

        String multiDoc = """
                aggregates:
                  Order: {}
                ---
                aggregates:
                  Payment: {}
                """;
        assertThrows(IllegalArgumentException.class, () -> parser.parse(multiDoc));
    }

    @Test
    @DisplayName("enforces max byte size and max nesting depth")
    void enforcesSizeAndDepthLimits() {
        RagDomainModelProperties small = new RagDomainModelProperties();
        small.setMaxYamlBytes(64);
        small.setMaxNestingDepth(3);
        DddmlYamlParser strict = new DddmlYamlParser(new ObjectMapper(), small);

        assertThrows(IllegalArgumentException.class, () -> strict.parse("a: " + "x".repeat(100)));
        assertThrows(IllegalArgumentException.class, () -> strict.parse("a:\n  b:\n    c:\n      d: 1\n"));
    }
}
