package com.springairag.core.kg;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.springairag.core.tenant.TenantSql;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Deterministic DDDML-to-PostgreSQL Knowledge Graph projector and document-invalidation hook.
 *
 * <p>Runs inside the caller's active database transaction so document mutations,
 * KG entities/aliases/facts/evidence/mentions, and single-row {@code rag_kg_extraction_state}
 * commit or roll back atomically. Every {@code INSERT} into {@code TENANT_PRIVATE} tables
 * explicitly specifies {@code tenant_id} for STRICT RLS compliance.
 */
@Component
@ConditionalOnProperty(prefix = "rag.kg", name = "enabled", havingValue = "true")
public class DddmlGraphProjector implements DddmlGraphProjectionHook, KgInvalidationHook {

    public static final String EXTRACTOR_VERSION = "dddml-deterministic-v1";

    private static final Pattern CAMEL_SPLIT =
            Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");

    private static final List<String[]> CONTROLLED_PREDICATES = List.of(
            new String[]{"HAS_ENTITY", "Has Entity", "BELONGS_TO_AGGREGATE"},
            new String[]{"HAS_PROPERTY", "Has Property", "PROPERTY_OF"},
            new String[]{"REFERENCES_TYPE", "References Type", "REFERENCED_BY"},
            new String[]{"HAS_METHOD", "Has Method", "METHOD_OF"},
            new String[]{"EMITS_EVENT", "Emits Event", "EMITTED_BY"},
            new String[]{"TRIGGERS_METHOD", "Triggers Method", "TRIGGERED_BY_EVENT"},
            new String[]{"HANDLES_COMMAND", "Handles Command", "HANDLED_BY"},
            new String[]{"BELONGS_TO_MODULE", "Belongs To Module", "CONTAINS_UNIT"},
            new String[]{"USES_VALUE_OBJECT", "Uses Value Object", "USED_BY"},
            new String[]{"USES_ENUM", "Uses Enum", "USED_BY"}
    );

    private final JdbcTemplate jdbcTemplate;

    public DddmlGraphProjector(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    @Transactional
    public ProjectionOutcome projectInCurrentTransaction(
            long collectionId,
            String filePath,
            ObjectNode parsedRoot,
            List<ProjectedUnitDocument> unitDocuments) {
        if (unitDocuments == null || unitDocuments.isEmpty()) {
            return ProjectionOutcome.skipped();
        }
        String tenantId = currentTenantId();
        ensureControlledPredicates(tenantId);

        // Index known unit types in this file so property type references can resolve cleanly
        Map<String, String> knownTypeKind = new LinkedHashMap<>();
        for (ProjectedUnitDocument unit : unitDocuments) {
            knownTypeKind.put(unit.unitName(), unit.unitType());
        }

        int totalEntities = 0;
        int totalFacts = 0;

        for (ProjectedUnitDocument unit : unitDocuments) {
            // Clear prior evidence/mentions for this document before re-projecting
            deleteDocumentEvidenceAndMentions(unit.documentId());

            Set<Long> unitEntityIds = new LinkedHashSet<>();
            Set<Long> unitFactIds = new LinkedHashSet<>();

            ObjectNode body = unit.jsonbPayload();
            String primaryKey = canonicalKey(unit.unitType(), unit.unitName());
            String summary = textOrNull(body.get("description"));
            long primaryEntityId = upsertEntity(
                    tenantId, collectionId, unit.unitType(), primaryKey, unit.unitName(), summary);
            unitEntityIds.add(primaryEntityId);
            upsertAliases(tenantId, collectionId, primaryEntityId, unit.unitName(), null);
            upsertMention(tenantId, collectionId, primaryEntityId, unit.documentId(),
                    0, unit.unitName(), unit.documentRevision());

            // Module link
            String module = textOrNull(body.get("module"));
            if (module != null) {
                long modId = upsertEntity(tenantId, collectionId, "MODULE",
                        canonicalKey("MODULE", module), module, null);
                unitEntityIds.add(modId);
                upsertAliases(tenantId, collectionId, modId, module, null);
                long factId = upsertFactWithEvidence(
                        tenantId, collectionId, primaryEntityId, "BELONGS_TO_MODULE", modId, 1.0,
                        unit, unit.unitName() + " belongs to module " + module);
                unitFactIds.add(factId);
            }

            // Nested entities inside an aggregate
            JsonNode entitiesNode = body.get("entities");
            if (entitiesNode != null && entitiesNode.isObject()) {
                entitiesNode.fields().forEachRemaining(entry -> {
                    String childName = entry.getKey();
                    JsonNode childBody = entry.getValue();
                    if (childName == null || childName.isBlank()) {
                        return;
                    }
                    String qualified = unit.unitName() + "." + childName;
                    long childId = upsertEntity(tenantId, collectionId, "ENTITY",
                            canonicalKey("ENTITY", qualified), qualified,
                            childBody != null ? textOrNull(childBody.get("description")) : null);
                    unitEntityIds.add(childId);
                    upsertAliases(tenantId, collectionId, childId, qualified, childName);
                    upsertMention(tenantId, collectionId, childId, unit.documentId(),
                            0, qualified, unit.documentRevision());
                    unitFactIds.add(upsertFactWithEvidence(
                            tenantId, collectionId, primaryEntityId, "HAS_ENTITY", childId, 1.0,
                            unit, unit.unitName() + " has entity " + childName));
                    if (childBody != null && childBody.isObject()) {
                        projectProperties(tenantId, collectionId, childId, qualified,
                                childBody.get("properties"), knownTypeKind, unit, unitEntityIds, unitFactIds);
                    }
                });
            }

            // Properties & type references
            projectProperties(tenantId, collectionId, primaryEntityId, unit.unitName(),
                    body.get("properties"), knownTypeKind, unit, unitEntityIds, unitFactIds);

            // Methods, emitted events, handled commands, and causal event triggers
            JsonNode methodsNode = body.get("methods");
            if (methodsNode != null && methodsNode.isObject()) {
                methodsNode.fields().forEachRemaining(entry -> {
                    String methodName = entry.getKey();
                    JsonNode methodBody = entry.getValue();
                    if (methodName == null || methodName.isBlank()) {
                        return;
                    }
                    String qualified = unit.unitName() + "." + methodName;
                    long methodId = upsertEntity(tenantId, collectionId, "METHOD",
                            canonicalKey("METHOD", qualified), qualified,
                            methodBody != null ? textOrNull(methodBody.get("description")) : null);
                    unitEntityIds.add(methodId);
                    upsertAliases(tenantId, collectionId, methodId, qualified, methodName);
                    upsertMention(tenantId, collectionId, methodId, unit.documentId(),
                            0, qualified, unit.documentRevision());
                    unitFactIds.add(upsertFactWithEvidence(
                            tenantId, collectionId, primaryEntityId, "HAS_METHOD", methodId, 1.0,
                            unit, unit.unitName() + " defines method " + methodName));

                    if (methodBody != null && methodBody.isObject()) {
                        // Event emitted by this method
                        for (String eventName : extractStringList(methodBody, "event", "emitsEvent", "events")) {
                            long eventId = upsertEntity(tenantId, collectionId, "EVENT",
                                    canonicalKey("EVENT", eventName), eventName, null);
                            unitEntityIds.add(eventId);
                            upsertAliases(tenantId, collectionId, eventId, eventName, null);
                            upsertMention(tenantId, collectionId, eventId, unit.documentId(),
                                    0, eventName, unit.documentRevision());
                            unitFactIds.add(upsertFactWithEvidence(
                                    tenantId, collectionId, methodId, "EMITS_EVENT", eventId, 1.0,
                                    unit, qualified + " emits event " + eventName));
                        }
                        // Causal bridge: event that triggers this method
                        for (String triggerEvent : extractStringList(
                                methodBody, "triggeredBy", "onEvent", "handlesEvent", "consumesEvent")) {
                            long eventId = upsertEntity(tenantId, collectionId, "EVENT",
                                    canonicalKey("EVENT", triggerEvent), triggerEvent, null);
                            unitEntityIds.add(eventId);
                            upsertAliases(tenantId, collectionId, eventId, triggerEvent, null);
                            upsertMention(tenantId, collectionId, eventId, unit.documentId(),
                                    0, triggerEvent, unit.documentRevision());
                            unitFactIds.add(upsertFactWithEvidence(
                                    tenantId, collectionId, eventId, "TRIGGERS_METHOD", methodId, 1.0,
                                    unit, triggerEvent + " triggers " + qualified));
                        }
                        // Command handled by this method
                        for (String cmdName : extractStringList(methodBody, "command", "handlesCommand")) {
                            long cmdId = upsertEntity(tenantId, collectionId, "COMMAND",
                                    canonicalKey("COMMAND", cmdName), cmdName, null);
                            unitEntityIds.add(cmdId);
                            upsertAliases(tenantId, collectionId, cmdId, cmdName, null);
                            upsertMention(tenantId, collectionId, cmdId, unit.documentId(),
                                    0, cmdName, unit.documentRevision());
                            unitFactIds.add(upsertFactWithEvidence(
                                    tenantId, collectionId, methodId, "HANDLES_COMMAND", cmdId, 1.0,
                                    unit, qualified + " handles command " + cmdName));
                        }
                    }
                });
            }

            // Aggregate-level events section
            JsonNode eventsNode = body.get("events");
            if (eventsNode != null && eventsNode.isObject()) {
                eventsNode.fields().forEachRemaining(entry -> {
                    String eventName = entry.getKey();
                    if (eventName == null || eventName.isBlank()) {
                        return;
                    }
                    long eventId = upsertEntity(tenantId, collectionId, "EVENT",
                            canonicalKey("EVENT", eventName), eventName,
                            entry.getValue() != null ? textOrNull(entry.getValue().get("description")) : null);
                    unitEntityIds.add(eventId);
                    upsertAliases(tenantId, collectionId, eventId, eventName, null);
                    upsertMention(tenantId, collectionId, eventId, unit.documentId(),
                            0, eventName, unit.documentRevision());
                    unitFactIds.add(upsertFactWithEvidence(
                            tenantId, collectionId, primaryEntityId, "EMITS_EVENT", eventId, 0.95,
                            unit, unit.unitName() + " declares event " + eventName));
                });
            }

            upsertExtractionState(
                    tenantId, collectionId, unit.documentId(),
                    unit.documentRevision(), unit.contentHash(),
                    "READY", unitEntityIds.size(), unitFactIds.size(), null);
            totalEntities += unitEntityIds.size();
            totalFacts += unitFactIds.size();
        }

        pruneOrphansInCollection(collectionId);
        return new ProjectionOutcome(true, totalEntities, totalFacts);
    }

    @Override
    @Transactional
    public void invalidateDocumentInCurrentTransaction(long documentId) {
        Long collectionId = jdbcTemplate.query(
                "SELECT collection_id FROM rag_documents WHERE id = ?",
                rs -> rs.next() ? rs.getObject("collection_id", Long.class) : null,
                documentId);

        deleteDocumentEvidenceAndMentions(documentId);

        jdbcTemplate.update("""
                UPDATE rag_kg_extraction_state
                SET status = 'INVALIDATED',
                    entity_count = 0,
                    fact_count = 0,
                    updated_at = CURRENT_TIMESTAMP
                WHERE document_id = ?
                """, documentId);

        jdbcTemplate.update("""
                UPDATE rag_kg_extraction_job
                SET status = 'CANCELLED',
                    lease_owner = NULL,
                    lease_expires_at = NULL,
                    version = version + 1,
                    updated_at = CURRENT_TIMESTAMP
                WHERE document_id = ?
                  AND status IN ('QUEUED', 'RUNNING')
                """, documentId);

        if (collectionId != null) {
            pruneOrphansInCollection(collectionId);
        }
    }

    private void projectProperties(
            String tenantId,
            long collectionId,
            long ownerEntityId,
            String ownerName,
            JsonNode propertiesNode,
            Map<String, String> knownTypeKind,
            ProjectedUnitDocument unit,
            Set<Long> unitEntityIds,
            Set<Long> unitFactIds) {
        if (propertiesNode == null || !propertiesNode.isObject()) {
            return;
        }
        propertiesNode.fields().forEachRemaining(entry -> {
            String propName = entry.getKey();
            JsonNode propBody = entry.getValue();
            if (propName == null || propName.isBlank() || propBody == null || !propBody.isObject()) {
                return;
            }
            String refType = firstNonBlank(
                    textOrNull(propBody.get("type")),
                    textOrNull(propBody.get("itemType")),
                    textOrNull(propBody.get("referenceType")));
            if (refType == null) {
                return;
            }
            String targetKind = knownTypeKind.get(refType);
            if (targetKind == null) {
                // Only create reference edges for non-primitive domain types (starts with uppercase)
                if (Character.isUpperCase(refType.charAt(0)) && !isBuiltinScalarType(refType)) {
                    targetKind = "VALUE_OBJECT";
                } else {
                    return;
                }
            }
            String predicate = switch (targetKind) {
                case "VALUE_OBJECT" -> "USES_VALUE_OBJECT";
                case "ENUM_OBJECT" -> "USES_ENUM";
                default -> "REFERENCES_TYPE";
            };
            long targetId = upsertEntity(tenantId, collectionId, targetKind,
                    canonicalKey(targetKind, refType), refType, null);
            unitEntityIds.add(targetId);
            upsertAliases(tenantId, collectionId, targetId, refType, null);
            unitFactIds.add(upsertFactWithEvidence(
                    tenantId, collectionId, ownerEntityId, predicate, targetId, 1.0,
                    unit, ownerName + "." + propName + " references " + refType));
        });
    }

    private void deleteDocumentEvidenceAndMentions(long documentId) {
        jdbcTemplate.update("DELETE FROM rag_kg_fact_evidence WHERE document_id = ?", documentId);
        jdbcTemplate.update("DELETE FROM rag_kg_entity_mention WHERE document_id = ?", documentId);
    }

    private void pruneOrphansInCollection(long collectionId) {
        jdbcTemplate.update("""
                DELETE FROM rag_kg_fact f
                WHERE f.collection_id = ?
                  AND NOT EXISTS (
                      SELECT 1 FROM rag_kg_fact_evidence fe WHERE fe.fact_id = f.id
                  )
                """, collectionId);
        jdbcTemplate.update("""
                DELETE FROM rag_kg_entity e
                WHERE e.collection_id = ?
                  AND NOT EXISTS (
                      SELECT 1 FROM rag_kg_entity_mention em WHERE em.entity_id = e.id
                  )
                  AND NOT EXISTS (
                      SELECT 1 FROM rag_kg_fact f
                      WHERE f.subject_entity_id = e.id OR f.object_entity_id = e.id
                  )
                """, collectionId);
    }

    private void ensureControlledPredicates(String tenantId) {
        for (String[] spec : CONTROLLED_PREDICATES) {
            jdbcTemplate.update("""
                    INSERT INTO rag_kg_predicate (tenant_id, code, display_name, inverse_code)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT (tenant_id, code) DO NOTHING
                    """, tenantId, spec[0], spec[1], spec[2]);
        }
    }

    private long upsertEntity(
            String tenantId,
            long collectionId,
            String entityType,
            String canonicalKey,
            String canonicalName,
            String summary) {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO rag_kg_entity (
                    tenant_id, collection_id, entity_type, canonical_key, canonical_name, summary
                ) VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, collection_id, entity_type, canonical_key)
                DO UPDATE SET
                    canonical_name = EXCLUDED.canonical_name,
                    summary = COALESCE(EXCLUDED.summary, rag_kg_entity.summary),
                    updated_at = CURRENT_TIMESTAMP
                RETURNING id
                """, Long.class, tenantId, collectionId, entityType, canonicalKey, canonicalName, summary);
        if (id == null) {
            throw new IllegalStateException("Failed to upsert rag_kg_entity: " + canonicalKey);
        }
        return id;
    }

    private void upsertAliases(
            String tenantId,
            long collectionId,
            long entityId,
            String primaryName,
            String shortName) {
        LinkedHashMap<String, String> aliases = new LinkedHashMap<>();
        addAliasVariants(aliases, primaryName, "CANONICAL");
        if (shortName != null && !shortName.isBlank()) {
            addAliasVariants(aliases, shortName, "SHORT_NAME");
        }
        for (Map.Entry<String, String> entry : aliases.entrySet()) {
            String norm = entry.getKey();
            String kind = entry.getValue();
            jdbcTemplate.update("""
                    INSERT INTO rag_kg_entity_alias (
                        tenant_id, collection_id, entity_id, alias_text, alias_norm, alias_kind
                    ) VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT (tenant_id, entity_id, alias_norm) DO NOTHING
                    """, tenantId, collectionId, entityId, primaryName, norm, kind);
        }
    }

    private void addAliasVariants(Map<String, String> target, String raw, String kind) {
        String norm = GraphSeedTermExtractor.normalizeAlias(raw);
        if (!norm.isBlank()) {
            target.putIfAbsent(norm, kind);
        }
        String[] parts = CAMEL_SPLIT.split(raw.replace('.', ' '));
        if (parts.length > 1) {
            String spaced = GraphSeedTermExtractor.normalizeAlias(String.join(" ", parts));
            if (!spaced.isBlank()) {
                target.putIfAbsent(spaced, "SYNONYM");
            }
        }
    }

    private long upsertFactWithEvidence(
            String tenantId,
            long collectionId,
            long subjectEntityId,
            String predicateCode,
            long objectEntityId,
            double confidence,
            ProjectedUnitDocument unit,
            String snippet) {
        Long factId = jdbcTemplate.queryForObject("""
                INSERT INTO rag_kg_fact (
                    tenant_id, collection_id, subject_entity_id, predicate_code, object_entity_id, confidence
                ) VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, collection_id, subject_entity_id, predicate_code, object_entity_id)
                DO UPDATE SET
                    confidence = GREATEST(rag_kg_fact.confidence, EXCLUDED.confidence),
                    updated_at = CURRENT_TIMESTAMP
                RETURNING id
                """, Long.class, tenantId, collectionId, subjectEntityId, predicateCode, objectEntityId, confidence);
        if (factId == null) {
            throw new IllegalStateException("Failed to upsert rag_kg_fact");
        }
        jdbcTemplate.update("""
                INSERT INTO rag_kg_fact_evidence (
                    tenant_id, collection_id, fact_id, document_id, chunk_index,
                    document_revision, content_hash, extractor_version, snippet
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, fact_id, document_id, chunk_index)
                DO UPDATE SET
                    document_revision = EXCLUDED.document_revision,
                    content_hash = EXCLUDED.content_hash,
                    extractor_version = EXCLUDED.extractor_version,
                    snippet = EXCLUDED.snippet
                """,
                tenantId, collectionId, factId, unit.documentId(), 0,
                unit.documentRevision(), unit.contentHash(), EXTRACTOR_VERSION, snippet);
        return factId;
    }

    private void upsertMention(
            String tenantId,
            long collectionId,
            long entityId,
            long documentId,
            int chunkIndex,
            String mentionText,
            long documentRevision) {
        jdbcTemplate.update("""
                INSERT INTO rag_kg_entity_mention (
                    tenant_id, collection_id, entity_id, document_id, chunk_index,
                    mention_text, document_revision
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, entity_id, document_id, chunk_index)
                DO UPDATE SET
                    mention_text = EXCLUDED.mention_text,
                    document_revision = EXCLUDED.document_revision
                """, tenantId, collectionId, entityId, documentId, chunkIndex, mentionText, documentRevision);
    }

    private void upsertExtractionState(
            String tenantId,
            long collectionId,
            long documentId,
            long documentRevision,
            String contentHash,
            String status,
            int entityCount,
            int factCount,
            String lastError) {
        jdbcTemplate.update("""
                INSERT INTO rag_kg_extraction_state (
                    tenant_id, collection_id, document_id, document_revision,
                    content_hash, extractor_version, status, entity_count, fact_count, last_error
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, document_id)
                DO UPDATE SET
                    collection_id = EXCLUDED.collection_id,
                    document_revision = EXCLUDED.document_revision,
                    content_hash = EXCLUDED.content_hash,
                    extractor_version = EXCLUDED.extractor_version,
                    status = EXCLUDED.status,
                    entity_count = EXCLUDED.entity_count,
                    fact_count = EXCLUDED.fact_count,
                    last_error = EXCLUDED.last_error,
                    updated_at = CURRENT_TIMESTAMP
                """,
                tenantId, collectionId, documentId, documentRevision,
                contentHash, EXTRACTOR_VERSION, status, entityCount, factCount, lastError);
    }

    private static List<String> extractStringList(JsonNode obj, String... fieldNames) {
        List<String> out = new ArrayList<>();
        for (String field : fieldNames) {
            JsonNode node = obj.get(field);
            if (node == null || node.isNull()) {
                continue;
            }
            if (node.isTextual() && !node.asText().isBlank()) {
                out.add(node.asText().trim());
            } else if (node.isArray()) {
                node.forEach(item -> {
                    if (item != null && item.isTextual() && !item.asText().isBlank()) {
                        out.add(item.asText().trim());
                    }
                });
            }
        }
        return out;
    }

    private static boolean isBuiltinScalarType(String type) {
        return switch (type) {
            case "String", "Integer", "Long", "BigDecimal", "Boolean",
                 "Date", "DateTime", "Timestamp", "UUID", "Double", "Float", "Object" -> true;
            default -> false;
        };
    }

    private static String canonicalKey(String type, String name) {
        return type.toLowerCase(Locale.ROOT) + ":" + name.trim();
    }

    private static String textOrNull(JsonNode node) {
        return node != null && node.isTextual() && !node.asText().isBlank()
                ? node.asText().trim() : null;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private static String currentTenantId() {
        String t = TenantSql.currentTenantId();
        return (t == null || t.isBlank()) ? "default" : t;
    }
}
