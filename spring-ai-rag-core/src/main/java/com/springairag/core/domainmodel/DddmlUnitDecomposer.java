package com.springairag.core.domainmodel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.springairag.core.config.RagProperties;
import com.springairag.core.properties.RagDomainModelProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Deterministic decomposer that turns a parsed DDDML model object into stable Layer-2
 * {@code json-record} semantic units while preserving Layer-1 raw file traceability.
 */
@Component
public class DddmlUnitDecomposer {

    public static final String LAYER_RAW = "raw";
    public static final String LAYER_UNIT = "unit";
    public static final String META_LAYER = "dddml_layer";
    public static final String META_FILE_PATH = "dddml_file_path";
    public static final String META_UNIT_TYPE = "dddml_unit_type";
    public static final String META_UNIT_NAME = "dddml_unit_name";
    public static final String META_RAW_EXTERNAL_ID = "dddml_raw_external_id";

    private static final List<SectionSpec> SECTIONS = List.of(
            new SectionSpec("aggregates", "AGGREGATE"),
            new SectionSpec("valueObjects", "VALUE_OBJECT"),
            new SectionSpec("enumObjects", "ENUM_OBJECT"),
            new SectionSpec("services", "SERVICE"),
            new SectionSpec("events", "EVENT"),
            new SectionSpec("commands", "COMMAND")
    );

    private final ObjectMapper objectMapper;
    private final int maxUnitsPerFile;

    @Autowired
    public DddmlUnitDecomposer(ObjectMapper objectMapper, RagProperties ragProperties) {
        this(objectMapper, ragProperties.getDomainModel());
    }

    public DddmlUnitDecomposer(ObjectMapper objectMapper, RagDomainModelProperties properties) {
        this.objectMapper = objectMapper;
        this.maxUnitsPerFile = properties.getMaxUnitsPerFile();
    }

    public static String normalizeFilePath(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("filePath must not be blank");
        }
        String normalized = filePath.trim().replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.isEmpty() || normalized.contains("..")) {
            throw new IllegalArgumentException("Invalid filePath: " + filePath);
        }
        return normalized;
    }

    public static String rawExternalId(String normalizedFilePath) {
        return "dddml-raw:" + normalizedFilePath;
    }

    public static String unitExternalId(String normalizedFilePath, String unitType, String unitName) {
        String id = "dddml:" + normalizedFilePath + "#" + unitType + ":" + unitName;
        if (id.length() > 255) {
            throw new IllegalArgumentException(
                    "Derived unit externalId exceeds 255 characters: " + id);
        }
        return id;
    }

    public List<DddmlUnit> decompose(
            String rawFilePath,
            ObjectNode root,
            Map<String, String> provenanceMeta) {
        String filePath = normalizeFilePath(rawFilePath);
        String rawExtId = rawExternalId(filePath);
        List<DddmlUnit> units = new ArrayList<>();

        for (SectionSpec section : SECTIONS) {
            JsonNode sectionNode = root.get(section.yamlKey());
            if (sectionNode == null || !sectionNode.isObject()) {
                continue;
            }
            TreeMap<String, JsonNode> sorted = new TreeMap<>();
            sectionNode.fields().forEachRemaining(e -> sorted.put(e.getKey(), e.getValue()));
            for (Map.Entry<String, JsonNode> entry : sorted.entrySet()) {
                String unitName = entry.getKey();
                JsonNode body = entry.getValue();
                if (unitName == null || unitName.isBlank() || body == null || !body.isObject()) {
                    continue;
                }
                units.add(buildUnit(
                        filePath, rawExtId, section.unitType(), unitName.trim(),
                        (ObjectNode) body, provenanceMeta));
                if (units.size() > maxUnitsPerFile) {
                    throw new IllegalArgumentException(
                            "DDDML file '" + filePath + "' exceeds maxUnitsPerFile=" + maxUnitsPerFile);
                }
            }
        }

        JsonNode configuration = root.get("configuration");
        if (configuration != null && configuration.isObject() && !configuration.isEmpty()) {
            units.add(buildUnit(
                    filePath, rawExtId, "CONFIGURATION", "configuration",
                    (ObjectNode) configuration, provenanceMeta));
            if (units.size() > maxUnitsPerFile) {
                throw new IllegalArgumentException(
                        "DDDML file '" + filePath + "' exceeds maxUnitsPerFile=" + maxUnitsPerFile);
            }
        }

        return Collections.unmodifiableList(units);
    }

    private DddmlUnit buildUnit(
            String filePath,
            String rawExternalId,
            String unitType,
            String unitName,
            ObjectNode body,
            Map<String, String> provenanceMeta) {
        String externalId = unitExternalId(filePath, unitType, unitName);
        String title = truncate(unitType + " " + unitName + " (" + filePath + ")", 255);

        ObjectNode payload = body.deepCopy();
        ObjectNode metaNode = objectMapper.createObjectNode();
        metaNode.put("filePath", filePath);
        metaNode.put("unitType", unitType);
        metaNode.put("unitName", unitName);
        metaNode.put("rawExternalId", rawExternalId);
        payload.set("_dddmlMeta", metaNode);

        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(META_LAYER, LAYER_UNIT);
        metadata.put(META_FILE_PATH, filePath);
        metadata.put(META_UNIT_TYPE, unitType);
        metadata.put(META_UNIT_NAME, unitName);
        metadata.put(META_RAW_EXTERNAL_ID, rawExternalId);
        if (provenanceMeta != null) {
            provenanceMeta.forEach((k, v) -> {
                if (v != null && !v.isBlank()) {
                    metadata.put(k, v);
                }
            });
        }

        String retrievalText = buildRetrievalText(filePath, unitType, unitName, body);
        return new DddmlUnit(
                unitType,
                unitName,
                externalId,
                title,
                retrievalText,
                payload,
                Collections.unmodifiableMap(metadata));
    }

    private String buildRetrievalText(
            String filePath, String unitType, String unitName, ObjectNode body) {
        StringBuilder sb = new StringBuilder();
        sb.append("DDDML ").append(unitType).append(": ").append(unitName)
                .append(" [file: ").append(filePath).append("]\n");

        appendIfText(sb, "Description", body.get("description"));
        appendIfText(sb, "Module", body.get("module"));
        appendIfText(sb, "BaseType", body.get("baseType"));

        JsonNode idNode = body.get("id");
        if (idNode != null && idNode.isObject()) {
            sb.append("ID: ");
            appendKeyValues(sb, idNode);
            sb.append('\n');
        }

        appendNamedSection(sb, "Properties", body.get("properties"));
        appendNamedSection(sb, "Entities", body.get("entities"));
        appendNamedSection(sb, "Methods", body.get("methods"));
        appendNamedSection(sb, "Events", body.get("events"));
        appendNamedSection(sb, "Commands", body.get("commands"));
        appendNamedSection(sb, "Values", body.get("values"));

        // Include any additional top-level scalar fields not already printed
        body.fields().forEachRemaining(entry -> {
            String key = entry.getKey();
            JsonNode val = entry.getValue();
            if (val != null && val.isValueNode() && !val.isNull()
                    && !"description".equals(key) && !"module".equals(key) && !"baseType".equals(key)) {
                sb.append(key).append(": ").append(val.asText()).append('\n');
            }
        });

        String text = sb.toString().trim();
        return text.isEmpty() ? unitType + " " + unitName : text;
    }

    private void appendIfText(StringBuilder sb, String label, JsonNode node) {
        if (node != null && node.isTextual() && !node.asText().isBlank()) {
            sb.append(label).append(": ").append(node.asText().trim()).append('\n');
        }
    }

    private void appendNamedSection(StringBuilder sb, String header, JsonNode section) {
        if (section == null || !section.isObject() || section.isEmpty()) {
            return;
        }
        sb.append(header).append(":\n");
        TreeMap<String, JsonNode> sorted = new TreeMap<>();
        section.fields().forEachRemaining(e -> sorted.put(e.getKey(), e.getValue()));
        for (Map.Entry<String, JsonNode> entry : sorted.entrySet()) {
            sb.append("- ").append(entry.getKey());
            JsonNode val = entry.getValue();
            if (val != null && val.isObject()) {
                StringBuilder detail = new StringBuilder();
                appendKeyValues(detail, val);
                if (!detail.isEmpty()) {
                    sb.append(" (").append(detail).append(')');
                }
            } else if (val != null && val.isValueNode() && !val.isNull()) {
                sb.append(": ").append(val.asText());
            }
            sb.append('\n');
        }
    }

    private void appendKeyValues(StringBuilder sb, JsonNode obj) {
        boolean first = true;
        Iterator<Map.Entry<String, JsonNode>> it = obj.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            JsonNode v = e.getValue();
            if (v == null || v.isNull()) {
                continue;
            }
            if (!first) {
                sb.append(", ");
            }
            first = false;
            if (v.isValueNode()) {
                sb.append(e.getKey()).append('=').append(v.asText());
            } else if (v.isObject()) {
                sb.append(e.getKey()).append("={");
                List<String> keys = new ArrayList<>();
                v.fieldNames().forEachRemaining(keys::add);
                sb.append(String.join(",", keys)).append('}');
            } else if (v.isArray()) {
                List<String> items = new ArrayList<>();
                v.forEach(item -> items.add(item.isValueNode() ? item.asText() : item.toString()));
                sb.append(e.getKey()).append("=[").append(String.join(",", items)).append(']');
            }
        }
    }

    private static String truncate(String value, int maxLen) {
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private record SectionSpec(String yamlKey, String unitType) {
    }
}
