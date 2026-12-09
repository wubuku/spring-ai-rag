package com.springairag.core.domainmodel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.DecimalNode;
import com.fasterxml.jackson.databind.node.DoubleNode;
import com.fasterxml.jackson.databind.node.LongNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.springairag.core.config.RagProperties;
import com.springairag.core.properties.RagDomainModelProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.events.AliasEvent;
import org.yaml.snakeyaml.events.DocumentEndEvent;
import org.yaml.snakeyaml.events.DocumentStartEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.MappingEndEvent;
import org.yaml.snakeyaml.events.MappingStartEvent;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.events.ScalarEvent;
import org.yaml.snakeyaml.events.SequenceEndEvent;
import org.yaml.snakeyaml.events.SequenceStartEvent;
import org.yaml.snakeyaml.events.StreamEndEvent;
import org.yaml.snakeyaml.events.StreamStartEvent;

import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Safe parser for DDDML files restricted to the JSON-compatible basic subset of YAML.
 *
 * <p>Security and determinism guardrails:
 * <ul>
 *   <li>Enforces maximum UTF-8 byte length and maximum container nesting depth;</li>
 *   <li>Rejects YAML anchors ({@code &}), aliases ({@code *}), merge keys ({@code <<}),
 *       and non-JSON custom tags ({@code !tag});</li>
 *   <li>Rejects multi-document YAML streams;</li>
 *   <li>Rejects duplicate mapping keys at the same object level and non-string keys;</li>
 *   <li>Requires the document root to be a JSON object ({@link ObjectNode}).</li>
 * </ul>
 */
@Component
public class DddmlYamlParser {

    private static final Set<String> ALLOWED_TAGS = Set.of(
            "tag:yaml.org,2002:map",
            "tag:yaml.org,2002:seq",
            "tag:yaml.org,2002:str",
            "tag:yaml.org,2002:int",
            "tag:yaml.org,2002:float",
            "tag:yaml.org,2002:bool",
            "tag:yaml.org,2002:null"
    );

    private static final Pattern INTEGER_PATTERN = Pattern.compile("^-?(0|[1-9][0-9]*)$");
    private static final Pattern FLOAT_PATTERN =
            Pattern.compile("^-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?$");

    private final ObjectMapper objectMapper;
    private final int maxYamlBytes;
    private final int maxNestingDepth;

    @Autowired
    public DddmlYamlParser(ObjectMapper objectMapper, RagProperties ragProperties) {
        this(objectMapper, ragProperties.getDomainModel());
    }

    public DddmlYamlParser(ObjectMapper objectMapper, RagDomainModelProperties properties) {
        this.objectMapper = objectMapper;
        this.maxYamlBytes = properties.getMaxYamlBytes();
        this.maxNestingDepth = properties.getMaxNestingDepth();
    }

    public ObjectNode parse(String rawYaml) {
        if (rawYaml == null || rawYaml.isBlank()) {
            throw new IllegalArgumentException("DDDML YAML content must not be blank");
        }
        int bytes = rawYaml.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > maxYamlBytes) {
            throw new IllegalArgumentException(
                    "DDDML YAML content exceeds max size of " + maxYamlBytes + " bytes (got " + bytes + ")");
        }

        LoaderOptions loaderOptions = new LoaderOptions();
        loaderOptions.setAllowDuplicateKeys(false);
        loaderOptions.setAllowRecursiveKeys(false);
        loaderOptions.setMaxAliasesForCollections(0);
        loaderOptions.setNestingDepthLimit(maxNestingDepth + 4);
        loaderOptions.setCodePointLimit(maxYamlBytes);

        Yaml yaml = new Yaml(loaderOptions);
        try {
            Iterator<Event> events = yaml.parse(new StringReader(rawYaml)).iterator();
            if (!events.hasNext() || !(events.next() instanceof StreamStartEvent)) {
                throw new IllegalArgumentException("Invalid YAML stream");
            }
            if (!events.hasNext()) {
                throw new IllegalArgumentException("Empty YAML stream");
            }
            Event first = events.next();
            if (first instanceof StreamEndEvent) {
                throw new IllegalArgumentException("DDDML YAML document must not be empty");
            }
            if (!(first instanceof DocumentStartEvent)) {
                throw new IllegalArgumentException("Unexpected YAML event before document start: " + first.getEventId());
            }

            if (!events.hasNext()) {
                throw new IllegalArgumentException("Unexpected end of YAML document");
            }
            JsonNode root = readNode(events.next(), events, 0);

            if (!events.hasNext() || !(events.next() instanceof DocumentEndEvent)) {
                throw new IllegalArgumentException("Malformed YAML document end");
            }
            if (events.hasNext()) {
                Event trailing = events.next();
                if (trailing instanceof DocumentStartEvent) {
                    throw new IllegalArgumentException("Multi-document YAML streams are not supported for DDDML");
                }
                if (!(trailing instanceof StreamEndEvent)) {
                    throw new IllegalArgumentException("Unexpected trailing YAML event: " + trailing.getEventId());
                }
            }
            if (!(root instanceof ObjectNode objectRoot)) {
                throw new IllegalArgumentException("DDDML root must be a YAML/JSON object");
            }
            return objectRoot;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Failed to parse DDDML YAML: " + e.getMessage(), e);
        }
    }

    private JsonNode readNode(Event event, Iterator<Event> events, int depth) {
        if (depth > maxNestingDepth) {
            throw new IllegalArgumentException(
                    "DDDML YAML nesting depth exceeds limit of " + maxNestingDepth);
        }
        if (event instanceof AliasEvent) {
            throw new IllegalArgumentException("YAML aliases (*) are not allowed in DDDML JSON subset");
        }
        if (event instanceof NodeEvent nodeEvent && nodeEvent.getAnchor() != null) {
            throw new IllegalArgumentException("YAML anchors (&) are not allowed in DDDML JSON subset");
        }

        if (event instanceof MappingStartEvent mappingStart) {
            validateTag(mappingStart.getTag());
            return readObject(events, depth + 1);
        }
        if (event instanceof SequenceStartEvent seqStart) {
            validateTag(seqStart.getTag());
            return readArray(events, depth + 1);
        }
        if (event instanceof ScalarEvent scalar) {
            validateTag(scalar.getTag());
            return readScalar(scalar);
        }
        throw new IllegalArgumentException("Unexpected YAML event: " + event.getEventId());
    }

    private ObjectNode readObject(Iterator<Event> events, int depth) {
        if (depth > maxNestingDepth) {
            throw new IllegalArgumentException(
                    "DDDML YAML nesting depth exceeds limit of " + maxNestingDepth);
        }
        ObjectNode node = objectMapper.createObjectNode();
        while (events.hasNext()) {
            Event keyEvent = events.next();
            if (keyEvent instanceof MappingEndEvent) {
                return node;
            }
            if (keyEvent instanceof AliasEvent) {
                throw new IllegalArgumentException("YAML aliases (*) are not allowed in DDDML JSON subset");
            }
            if (!(keyEvent instanceof ScalarEvent keyScalar)) {
                throw new IllegalArgumentException("DDDML mapping keys must be strings");
            }
            if (keyScalar.getAnchor() != null) {
                throw new IllegalArgumentException("YAML anchors (&) are not allowed in DDDML JSON subset");
            }
            validateTag(keyScalar.getTag());
            String key = keyScalar.getValue();
            if (key == null) {
                throw new IllegalArgumentException("DDDML mapping key must not be null");
            }
            if ("<<".equals(key) && keyScalar.isPlain()) {
                throw new IllegalArgumentException("YAML merge keys (<<) are not allowed in DDDML JSON subset");
            }
            if (node.has(key)) {
                throw new IllegalArgumentException("Duplicate YAML key detected: '" + key + "'");
            }
            if (!events.hasNext()) {
                throw new IllegalArgumentException("Unexpected end of YAML mapping after key '" + key + "'");
            }
            JsonNode value = readNode(events.next(), events, depth);
            node.set(key, value);
        }
        throw new IllegalArgumentException("Unterminated YAML mapping");
    }

    private ArrayNode readArray(Iterator<Event> events, int depth) {
        if (depth > maxNestingDepth) {
            throw new IllegalArgumentException(
                    "DDDML YAML nesting depth exceeds limit of " + maxNestingDepth);
        }
        ArrayNode array = objectMapper.createArrayNode();
        while (events.hasNext()) {
            Event itemEvent = events.next();
            if (itemEvent instanceof SequenceEndEvent) {
                return array;
            }
            array.add(readNode(itemEvent, events, depth));
        }
        throw new IllegalArgumentException("Unterminated YAML sequence");
    }

    private JsonNode readScalar(ScalarEvent scalar) {
        String value = scalar.getValue();
        String tag = scalar.getTag();
        if (!scalar.isPlain()) {
            return TextNode.valueOf(value == null ? "" : value);
        }
        if ("tag:yaml.org,2002:str".equals(tag)) {
            return TextNode.valueOf(value == null ? "" : value);
        }
        if (value == null || value.isEmpty() || "null".equals(value) || "~".equals(value)
                || "Null".equals(value) || "NULL".equals(value)
                || "tag:yaml.org,2002:null".equals(tag)) {
            return NullNode.getInstance();
        }
        if ("true".equals(value) || "True".equals(value) || "TRUE".equals(value)) {
            return BooleanNode.TRUE;
        }
        if ("false".equals(value) || "False".equals(value) || "FALSE".equals(value)) {
            return BooleanNode.FALSE;
        }
        if (INTEGER_PATTERN.matcher(value).matches()) {
            try {
                return LongNode.valueOf(Long.parseLong(value));
            } catch (NumberFormatException ignored) {
                return DecimalNode.valueOf(new BigDecimal(value));
            }
        }
        if (FLOAT_PATTERN.matcher(value).matches()
                && (value.indexOf('.') >= 0 || value.indexOf('e') >= 0 || value.indexOf('E') >= 0)) {
            try {
                double d = Double.parseDouble(value);
                if (Double.isFinite(d)) {
                    return DoubleNode.valueOf(d);
                }
            } catch (NumberFormatException ignored) {
                // fall through to text
            }
        }
        return TextNode.valueOf(value);
    }

    private void validateTag(String tag) {
        if (tag != null && !ALLOWED_TAGS.contains(tag)) {
            throw new IllegalArgumentException(
                    "Custom YAML tags are not allowed in DDDML JSON subset: " + tag);
        }
    }
}
