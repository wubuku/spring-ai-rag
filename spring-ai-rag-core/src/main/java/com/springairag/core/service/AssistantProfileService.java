package com.springairag.core.service;

import com.springairag.core.entity.AssistantProfileEntity;
import com.springairag.core.entity.PinRole;
import com.springairag.core.entity.ProfilePinnedDocumentEntity;
import com.springairag.core.repository.AssistantProfileRepository;
import com.springairag.core.repository.ProfilePinnedDocumentRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.enums.ChatMode;
import com.springairag.api.enums.ErrorCode;
import com.springairag.core.config.RagProperties;
import com.springairag.core.entity.RagDocument;
import com.springairag.core.exception.RagException;
import com.springairag.core.repository.RagDocumentRepository;
import com.springairag.core.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Assistant Profile & Pinned Context 领域服务（WP1 + WP2）。
 *
 * <p>受 {@code rag.assistant-profiles.enabled}（默认 false）保护；仅在开启时激活运行时查询与写入。</p>
 */
@Service
public class AssistantProfileService {

    private static final Logger log = LoggerFactory.getLogger(AssistantProfileService.class);
    private static final Pattern PROFILE_KEY = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$");

    private final AssistantProfileRepository profileRepository;
    private final ProfilePinnedDocumentRepository pinnedRepository;
    private final RagDocumentRepository documentRepository;
    private final RagProperties ragProperties;
    private final ObjectMapper objectMapper;
    private final ContextTokenBudgetPlanner budgetPlanner;

    public AssistantProfileService(
            AssistantProfileRepository profileRepository,
            ProfilePinnedDocumentRepository pinnedRepository,
            RagDocumentRepository documentRepository,
            RagProperties ragProperties,
            ObjectMapper objectMapper) {
        this.profileRepository = profileRepository;
        this.pinnedRepository = pinnedRepository;
        this.documentRepository = documentRepository;
        this.ragProperties = ragProperties;
        this.objectMapper = objectMapper;
        this.budgetPlanner = new ContextTokenBudgetPlanner(ragProperties.getAssistantProfiles());
    }

    public boolean isEnabled() {
        return ragProperties.getAssistantProfiles().isEnabled();
    }

    public record UpsertProfileRequest(
            String profileKey,
            String displayName,
            String description,
            String systemPrompt,
            List<String> defaultCollectionKeys,
            String defaultChatMode,
            String upstreamModelAlias,
            Map<String, Object> retrievalOverrides,
            Map<String, Object> contextBudget,
            Boolean attributionGuardEnabled,
            Boolean exposeAsOpenAiModel,
            Boolean enabled,
            Long expectedVersion) {
    }

    public record PinDocumentRequest(
            Long documentId,
            PinRole pinRole,
            Integer sortOrder,
            Integer maxTokensOverride,
            Boolean enabled) {
    }

    public record PinnedDocumentView(
            Long id,
            Long documentId,
            String documentTitle,
            PinRole pinRole,
            int sortOrder,
            Integer maxTokensOverride,
            boolean enabled,
            int estimatedTokens,
            String warning) {
    }

    public record ProfileView(
            Long id,
            String profileKey,
            String displayName,
            String description,
            String systemPrompt,
            List<String> defaultCollectionKeys,
            ChatMode defaultChatMode,
            String upstreamModelAlias,
            Map<String, Object> retrievalOverrides,
            Map<String, Object> contextBudget,
            boolean attributionGuardEnabled,
            boolean exposeAsOpenAiModel,
            boolean enabled,
            Long version,
            Instant createdAt,
            Instant updatedAt,
            List<PinnedDocumentView> pinnedDocuments) {
    }

    public record RuntimeProfileContext(
            Long profileId,
            String profileKey,
            String systemPrompt,
            List<String> defaultCollectionKeys,
            ChatMode defaultChatMode,
            String upstreamModelAlias,
            boolean attributionGuardEnabled,
            ContextTokenBudgetPlanner.PlanResult budgetPlan) {
    }

    @Transactional(readOnly = true)
    public List<ProfileView> listProfiles() {
        return profileRepository.findAllByOrderByProfileKeyAsc().stream()
                .map(this::toView)
                .toList();
    }

    @Transactional(readOnly = true)
    public ProfileView getProfile(String profileKey) {
        AssistantProfileEntity entity = profileRepository.findByProfileKey(profileKey)
                .orElseThrow(() -> new RagException(ErrorCode.NOT_FOUND, "Assistant profile not found: " + profileKey));
        return toView(entity);
    }

    public record OpenAiProfileSummary(
            String profileKey,
            String defaultChatMode,
            String upstreamModelAlias,
            List<String> defaultCollectionKeys,
            boolean exposeAsOpenAiModel) {
    }

    @Transactional(readOnly = true)
    public List<OpenAiProfileSummary> listExposedOpenAiProfileSummaries() {
        if (!isEnabled()) {
            return List.of();
        }
        return profileRepository.findAllByEnabledTrueAndExposeAsOpenAiModelTrueOrderByProfileKeyAsc()
                .stream()
                .map(this::toOpenAiSummary)
                .toList();
    }

    @Transactional(readOnly = true)
    public Optional<OpenAiProfileSummary> findEnabledOpenAiProfileSummary(String profileKey) {
        if (!isEnabled() || profileKey == null || profileKey.isBlank()) {
            return Optional.empty();
        }
        return profileRepository.findByProfileKeyAndEnabledTrue(profileKey.trim())
                .map(this::toOpenAiSummary);
    }

    private OpenAiProfileSummary toOpenAiSummary(AssistantProfileEntity e) {
        return new OpenAiProfileSummary(
                e.getProfileKey(),
                e.getDefaultChatMode(),
                e.getUpstreamModelAlias(),
                parseStringList(e.getDefaultCollectionKeysJson()),
                e.isExposeAsOpenAiModel());
    }

    @Transactional(readOnly = true)
    public List<AssistantProfileEntity> listExposedOpenAiProfiles() {
        if (!isEnabled()) {
            return List.of();
        }
        return profileRepository.findAllByEnabledTrueAndExposeAsOpenAiModelTrueOrderByProfileKeyAsc();
    }

    @Transactional(readOnly = true)
    public Optional<AssistantProfileEntity> findEnabledProfile(String profileKey) {
        if (!isEnabled() || profileKey == null || profileKey.isBlank()) {
            return Optional.empty();
        }
        return profileRepository.findByProfileKeyAndEnabledTrue(profileKey.trim());
    }

    @Transactional
    public ProfileView createProfile(UpsertProfileRequest req) {
        validateProfileRequest(req, true);
        if (profileRepository.existsByProfileKey(req.profileKey().trim())) {
            throw new RagException(ErrorCode.CONCURRENT_MODIFICATION, "Assistant profile already exists: " + req.profileKey());
        }
        AssistantProfileEntity entity = new AssistantProfileEntity();
        entity.setTenantId(currentTenantId());
        entity.setProfileKey(req.profileKey().trim());
        applyFields(entity, req);
        AssistantProfileEntity saved = profileRepository.save(entity);
        return toView(saved);
    }

    @Transactional
    public ProfileView updateProfile(String profileKey, UpsertProfileRequest req) {
        validateProfileRequest(req, false);
        AssistantProfileEntity entity = profileRepository.findByProfileKey(profileKey)
                .orElseThrow(() -> new RagException(ErrorCode.NOT_FOUND, "Assistant profile not found: " + profileKey));
        if (req.expectedVersion() != null && !req.expectedVersion().equals(entity.getVersion())) {
            throw new RagException(ErrorCode.CONCURRENT_MODIFICATION,
                    "Assistant profile version conflict: expected=" + req.expectedVersion()
                            + ", actual=" + entity.getVersion());
        }
        applyFields(entity, req);
        AssistantProfileEntity saved = profileRepository.saveAndFlush(entity);
        return toView(saved);
    }

    @Transactional
    public void deleteProfile(String profileKey) {
        AssistantProfileEntity entity = profileRepository.findByProfileKey(profileKey)
                .orElseThrow(() -> new RagException(ErrorCode.NOT_FOUND, "Assistant profile not found: " + profileKey));
        pinnedRepository.deleteAllByProfileId(entity.getId());
        profileRepository.delete(entity);
    }

    @Transactional
    public PinnedDocumentView upsertPinnedDocument(String profileKey, PinDocumentRequest req) {
        if (req == null || req.documentId() == null || req.documentId() <= 0) {
            throw new RagException(ErrorCode.VALIDATION_FAILED, "documentId is required");
        }
        AssistantProfileEntity profile = profileRepository.findByProfileKey(profileKey)
                .orElseThrow(() -> new RagException(ErrorCode.NOT_FOUND, "Assistant profile not found: " + profileKey));
        RagDocument doc = documentRepository.findById(req.documentId())
                .filter(d -> d.getSourceDeletedAt() == null && Boolean.TRUE.equals(d.getEnabled()))
                .orElseThrow(() -> new RagException(ErrorCode.NOT_FOUND, "Document not found: " + req.documentId()));

        List<ProfilePinnedDocumentEntity> existing = pinnedRepository.findAllByProfileIdOrderBySortOrderAscIdAsc(profile.getId());
        ProfilePinnedDocumentEntity pin = pinnedRepository.findByProfileIdAndDocumentId(profile.getId(), doc.getId())
                .orElseGet(() -> {
                    if (existing.size() >= ragProperties.getAssistantProfiles().getMaxPinnedDocumentsPerProfile()) {
                        throw new RagException(ErrorCode.VALIDATION_FAILED, "Exceeded max pinned documents per profile");
                    }
                    ProfilePinnedDocumentEntity created = new ProfilePinnedDocumentEntity();
                    created.setTenantId(currentTenantId());
                    created.setProfileId(profile.getId());
                    created.setDocumentId(doc.getId());
                    return created;
                });
        pin.setPinRole(req.pinRole() != null ? req.pinRole() : PinRole.CUSTOM);
        pin.setSortOrder(req.sortOrder() != null ? req.sortOrder() : 0);
        pin.setMaxTokensOverride(req.maxTokensOverride());
        pin.setEnabled(req.enabled() == null || req.enabled());
        ProfilePinnedDocumentEntity saved = pinnedRepository.save(pin);
        return toPinnedView(saved, doc);
    }

    @Transactional
    public void removePinnedDocument(String profileKey, Long documentId) {
        AssistantProfileEntity profile = profileRepository.findByProfileKey(profileKey)
                .orElseThrow(() -> new RagException(ErrorCode.NOT_FOUND, "Assistant profile not found: " + profileKey));
        ProfilePinnedDocumentEntity pin = pinnedRepository.findByProfileIdAndDocumentId(profile.getId(), documentId)
                .orElseThrow(() -> new RagException(ErrorCode.NOT_FOUND, "Pinned document not found: " + documentId));
        pinnedRepository.delete(pin);
    }

    /**
     * 解析指定 Profile 在当前请求下的运行时上下文（含已过滤的活跃 Pinned 文档与分项预算结果）。
     *
     * @param allowedCollectionIds 允许访问的 Collection ID 集合（若非 null，则仅加载落在允许集合内的置顶文档，fail-closed）
     */
    @Transactional(readOnly = true)
    public Optional<RuntimeProfileContext> resolveRuntimeContext(
            String profileKey,
            String baseSystemPrompt,
            Set<Long> allowedCollectionIds) {
        if (!isEnabled() || profileKey == null || profileKey.isBlank()) {
            return Optional.empty();
        }
        Optional<AssistantProfileEntity> maybeProfile = profileRepository.findByProfileKeyAndEnabledTrue(profileKey.trim());
        if (maybeProfile.isEmpty()) {
            return Optional.empty();
        }
        AssistantProfileEntity profile = maybeProfile.get();
        List<ProfilePinnedDocumentEntity> pins =
                pinnedRepository.findAllByProfileIdAndEnabledTrueOrderBySortOrderAscIdAsc(profile.getId());

        List<ContextTokenBudgetPlanner.PinnedItem> items = new ArrayList<>();
        for (ProfilePinnedDocumentEntity pin : pins) {
            Optional<RagDocument> docOpt = documentRepository.findById(pin.getDocumentId());
            if (docOpt.isEmpty()) continue;
            RagDocument doc = docOpt.get();
            if (doc.getSourceDeletedAt() != null || !Boolean.TRUE.equals(doc.getEnabled())) {
                continue;
            }
            if (allowedCollectionIds != null && !allowedCollectionIds.isEmpty()
                    && doc.getCollectionId() != null
                    && !allowedCollectionIds.contains(doc.getCollectionId())) {
                log.debug("Skipping pinned doc {} outside effective collection ACL for profile {}",
                        doc.getId(), profile.getProfileKey());
                continue;
            }
            String content = doc.getContent();
            if (content == null || content.isBlank()) continue;
            items.add(new ContextTokenBudgetPlanner.PinnedItem(
                    doc.getId(),
                    doc.getTitle() != null ? doc.getTitle() : ("doc-" + doc.getId()),
                    pin.getPinRole(),
                    pin.getSortOrder(),
                    content,
                    pin.getMaxTokensOverride()));
        }

        ContextTokenBudgetPlanner.BudgetConfig budgetCfg = parseBudgetConfig(profile.getContextBudgetJson());
        String combinedBase = (baseSystemPrompt == null ? "" : baseSystemPrompt)
                + "\n\n" + (profile.getSystemPrompt() == null ? "" : profile.getSystemPrompt());
        ContextTokenBudgetPlanner.PlanResult plan = budgetPlanner.plan(combinedBase, items, budgetCfg);

        return Optional.of(new RuntimeProfileContext(
                profile.getId(),
                profile.getProfileKey(),
                profile.getSystemPrompt(),
                parseStringList(profile.getDefaultCollectionKeysJson()),
                parseChatMode(profile.getDefaultChatMode()),
                profile.getUpstreamModelAlias(),
                profile.isAttributionGuardEnabled(),
                plan));
    }

    public List<String> parseCollectionKeys(AssistantProfileEntity entity) {
        return parseStringList(entity.getDefaultCollectionKeysJson());
    }

    public ChatMode parseChatMode(String raw) {
        if (raw == null || raw.isBlank()) return ChatMode.KNOWLEDGE;
        try {
            return ChatMode.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return ChatMode.KNOWLEDGE;
        }
    }

    private void validateProfileRequest(UpsertProfileRequest req, boolean creating) {
        if (req == null) {
            throw new RagException(ErrorCode.VALIDATION_FAILED, "Request body is required");
        }
        if (creating) {
            if (req.profileKey() == null || !PROFILE_KEY.matcher(req.profileKey().trim()).matches()) {
                throw new RagException(ErrorCode.VALIDATION_FAILED, "Invalid profileKey format");
            }
        }
        if (req.displayName() == null || req.displayName().isBlank()) {
            throw new RagException(ErrorCode.VALIDATION_FAILED, "displayName is required");
        }
        if (req.systemPrompt() == null || req.systemPrompt().isBlank()) {
            throw new RagException(ErrorCode.VALIDATION_FAILED, "systemPrompt is required");
        }
        if (req.defaultChatMode() != null && !req.defaultChatMode().isBlank()) {
            try {
                ChatMode.valueOf(req.defaultChatMode().trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new RagException(ErrorCode.VALIDATION_FAILED, "Invalid defaultChatMode: " + req.defaultChatMode());
            }
        }
    }

    private void applyFields(AssistantProfileEntity entity, UpsertProfileRequest req) {
        entity.setDisplayName(req.displayName().trim());
        entity.setDescription(req.description());
        entity.setSystemPrompt(req.systemPrompt());
        entity.setDefaultCollectionKeysJson(toJson(req.defaultCollectionKeys() == null ? List.of() : req.defaultCollectionKeys()));
        entity.setDefaultChatMode(req.defaultChatMode() != null && !req.defaultChatMode().isBlank()
                ? req.defaultChatMode().trim().toUpperCase() : ChatMode.KNOWLEDGE.name());
        entity.setUpstreamModelAlias(req.upstreamModelAlias());
        entity.setRetrievalOverridesJson(toJson(req.retrievalOverrides() == null ? Map.of() : req.retrievalOverrides()));
        entity.setContextBudgetJson(toJson(req.contextBudget() == null ? Map.of() : req.contextBudget()));
        if (req.attributionGuardEnabled() != null) {
            entity.setAttributionGuardEnabled(req.attributionGuardEnabled());
        }
        if (req.exposeAsOpenAiModel() != null) {
            entity.setExposeAsOpenAiModel(req.exposeAsOpenAiModel());
        }
        if (req.enabled() != null) {
            entity.setEnabled(req.enabled());
        }
    }

    private ProfileView toView(AssistantProfileEntity entity) {
        List<PinnedDocumentView> pins = pinnedRepository.findAllByProfileIdOrderBySortOrderAscIdAsc(entity.getId())
                .stream()
                .map(pin -> toPinnedView(pin, documentRepository.findById(pin.getDocumentId()).orElse(null)))
                .toList();
        return new ProfileView(
                entity.getId(),
                entity.getProfileKey(),
                entity.getDisplayName(),
                entity.getDescription(),
                entity.getSystemPrompt(),
                parseStringList(entity.getDefaultCollectionKeysJson()),
                parseChatMode(entity.getDefaultChatMode()),
                entity.getUpstreamModelAlias(),
                parseMap(entity.getRetrievalOverridesJson()),
                parseMap(entity.getContextBudgetJson()),
                entity.isAttributionGuardEnabled(),
                entity.isExposeAsOpenAiModel(),
                entity.isEnabled(),
                entity.getVersion(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                pins);
    }

    private PinnedDocumentView toPinnedView(ProfilePinnedDocumentEntity pin, RagDocument doc) {
        String title = doc != null && doc.getTitle() != null ? doc.getTitle() : ("doc-" + pin.getDocumentId());
        int tokens = doc != null ? ContextTokenBudgetPlanner.estimateTokens(doc.getContent()) : 0;
        String warning = (pin.getPinRole() == PinRole.GUARDRAIL
                && tokens > ragProperties.getAssistantProfiles().getGuardrailWarningTokens())
                ? "guardrail_tokens_high:" + tokens
                : null;
        return new PinnedDocumentView(
                pin.getId(),
                pin.getDocumentId(),
                title,
                pin.getPinRole(),
                pin.getSortOrder(),
                pin.getMaxTokensOverride(),
                pin.isEnabled(),
                tokens,
                warning);
    }

    private ContextTokenBudgetPlanner.BudgetConfig parseBudgetConfig(String json) {
        Map<String, Object> map = parseMap(json);
        if (map.isEmpty()) return budgetPlanner.defaultConfig();
        ContextTokenBudgetPlanner.BudgetConfig def = budgetPlanner.defaultConfig();
        int window = intOrDefault(map.get("modelContextWindowTokens"), def.modelContextWindowTokens());
        int reserved = intOrDefault(map.get("reservedOutputTokens"), def.reservedOutputTokens());
        double minRet = doubleOrDefault(map.get("minRetrievedChunksRatio"), def.minRetrievedChunksRatio());
        double maxPin = doubleOrDefault(map.get("maxPinnedRatio"), def.maxPinnedRatio());
        return new ContextTokenBudgetPlanner.BudgetConfig(window, reserved, minRet, maxPin);
    }

    private static int intOrDefault(Object v, int def) {
        return v instanceof Number n && n.intValue() > 0 ? n.intValue() : def;
    }

    private static double doubleOrDefault(Object v, double def) {
        return v instanceof Number n && n.doubleValue() > 0 && n.doubleValue() < 1 ? n.doubleValue() : def;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize assistant profile JSON", e);
        }
    }

    private List<String> parseStringList(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private Map<String, Object> parseMap(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return new LinkedHashMap<>(objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {}));
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String currentTenantId() {
        String tid = TenantContext.currentTenantId();
        return (tid == null || tid.isBlank()) ? "default" : tid;
    }
}
