package com.springairag.core.openai;

import com.springairag.api.enums.ChatMode;
import com.springairag.core.service.AssistantProfileService;
import com.springairag.core.chat.MemoryMode;
import com.springairag.core.config.RagOpenAiCompatibilityProperties;
import com.springairag.core.config.RagProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 公开 OpenAI model alias 与内部 Chat pipeline 的注册表。
 *
 * <p>默认仅暴露静态配置的 YAML alias；当开启
 * {@code rag.openai-compatibility.expose-assistant-profiles-as-models=true}
 * 且 {@code rag.assistant-profiles.enabled=true} 时，自动暴露当前租户启用的
 * Assistant Profile（受 RLS 隔离），实现“仅传 base_url + api_key + model 接入数字分身智囊”。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "rag.openai-compatibility",
        name = "enabled",
        havingValue = "true")
public class OpenAiModelAliasRegistry {

    private static final Pattern ALIAS =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final int MAX_CANDIDATES = 16;

    private final Map<String, AliasDefinition> aliases;
    private final boolean exposeAssistantProfilesAsModels;
    private AssistantProfileService assistantProfileService;

    public OpenAiModelAliasRegistry(RagProperties properties) {
        RagOpenAiCompatibilityProperties source =
                properties.getOpenAiCompatibility();
        this.exposeAssistantProfilesAsModels = source.isExposeAssistantProfilesAsModels();
        Map<String, AliasDefinition> validated = new LinkedHashMap<>();
        source.getModels().forEach((alias, model) -> {
            if (alias == null || !ALIAS.matcher(alias).matches()) {
                throw new IllegalStateException(
                        "Invalid rag.openai-compatibility model alias: " + alias);
            }
            if (model == null) {
                throw new IllegalStateException(
                        "Missing configuration for OpenAI model alias " + alias);
            }
            List<String> candidates = normalizeCandidates(
                    alias, model.getCandidates());
            String profileKey = model.getAssistantProfileKey();
            if (profileKey != null && profileKey.isBlank()) {
                profileKey = null;
            }
            validated.put(alias, new AliasDefinition(
                    alias,
                    candidates,
                    model.getMode(),
                    model.getMemory(),
                    model.isAllowRequestModeOverride(),
                    model.isAllowRequestMemoryOverride(),
                    profileKey,
                    List.of()));
        });
        if (validated.isEmpty() && !exposeAssistantProfilesAsModels) {
            throw new IllegalStateException(
                    "rag.openai-compatibility.enabled=true requires at least one model alias");
        }
        this.aliases = Map.copyOf(validated);
    }

    @Autowired(required = false)
    public void setAssistantProfileService(AssistantProfileService assistantProfileService) {
        this.assistantProfileService = assistantProfileService;
    }

    public List<AliasDefinition> list() {
        Map<String, AliasDefinition> merged = new LinkedHashMap<>(aliases);
        if (exposeAssistantProfilesAsModels
                && assistantProfileService != null
                && assistantProfileService.isEnabled()) {
            for (AssistantProfileService.OpenAiProfileSummary profile : assistantProfileService.listExposedOpenAiProfileSummaries()) {
                merged.putIfAbsent(profile.profileKey(), fromProfile(profile));
            }
        }
        return merged.values().stream()
                .sorted(Comparator.comparing(AliasDefinition::alias))
                .toList();
    }

    public AliasDefinition require(String alias) {
        AliasDefinition definition = alias != null ? aliases.get(alias) : null;
        if (definition != null) {
            if (definition.assistantProfileKey() != null
                    && assistantProfileService != null
                    && assistantProfileService.isEnabled()) {
                Optional<AssistantProfileService.OpenAiProfileSummary> bound =
                        assistantProfileService.findEnabledOpenAiProfileSummary(definition.assistantProfileKey());
                if (bound.isPresent()) {
                    List<String> keys = bound.get().defaultCollectionKeys();
                    return new AliasDefinition(
                            definition.alias(),
                            definition.candidates(),
                            definition.mode(),
                            definition.memory(),
                            definition.allowRequestModeOverride(),
                            definition.allowRequestMemoryOverride(),
                            definition.assistantProfileKey(),
                            keys);
                }
            }
            return definition;
        }
        if (alias != null
                && exposeAssistantProfilesAsModels
                && assistantProfileService != null
                && assistantProfileService.isEnabled()) {
            Optional<AssistantProfileService.OpenAiProfileSummary> dynamicProfile =
                    assistantProfileService.findEnabledOpenAiProfileSummary(alias);
            if (dynamicProfile.isPresent() && dynamicProfile.get().exposeAsOpenAiModel()) {
                return fromProfile(dynamicProfile.get());
            }
        }
        throw OpenAiProtocolException.modelNotFound(alias);
    }

    public ResolvedAlias resolve(
            String alias,
            ChatMode requestedMode,
            String requestedMemory) {
        AliasDefinition definition = require(alias);
        ChatMode mode = definition.mode();
        if (requestedMode != null && requestedMode != mode) {
            if (!definition.allowRequestModeOverride()) {
                throw OpenAiProtocolException.invalid(
                        "rag.mode override is not allowed for model '" + alias + "'",
                        "rag.mode",
                        "unsupported_parameter");
            }
            mode = requestedMode;
        }

        MemoryMode memory = definition.memory();
        if (requestedMemory != null && !requestedMemory.isBlank()) {
            MemoryMode parsed;
            try {
                parsed = MemoryMode.valueOf(requestedMemory.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw OpenAiProtocolException.invalid(
                        "rag.memory must be STATELESS or SERVER",
                        "rag.memory",
                        "invalid_value");
            }
            if (parsed != memory && !definition.allowRequestMemoryOverride()) {
                throw OpenAiProtocolException.invalid(
                        "rag.memory override is not allowed for model '" + alias + "'",
                        "rag.memory",
                        "unsupported_parameter");
            }
            memory = parsed;
        }
        return new ResolvedAlias(
                definition.alias(),
                definition.candidates(),
                mode,
                memory,
                definition.assistantProfileKey(),
                definition.defaultCollectionKeys());
    }

    private AliasDefinition fromProfile(AssistantProfileService.OpenAiProfileSummary profile) {
        List<String> candidates = List.of();
        if (profile.upstreamModelAlias() != null && !profile.upstreamModelAlias().isBlank()) {
            AliasDefinition upstream = aliases.get(profile.upstreamModelAlias().trim());
            candidates = upstream != null
                    ? upstream.candidates()
                    : List.of(profile.upstreamModelAlias().trim());
        }
        return new AliasDefinition(
                profile.profileKey(),
                candidates,
                assistantProfileService.parseChatMode(profile.defaultChatMode()),
                MemoryMode.STATELESS,
                false,
                true,
                profile.profileKey(),
                profile.defaultCollectionKeys());
    }

    private List<String> normalizeCandidates(
            String alias, List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        if (values.size() > MAX_CANDIDATES) {
            throw new IllegalStateException(
                    "OpenAI alias '" + alias + "' has more than "
                            + MAX_CANDIDATES + " candidates");
        }
        java.util.LinkedHashSet<String> normalized =
                new java.util.LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw new IllegalStateException(
                        "OpenAI alias '" + alias + "' contains a blank candidate");
            }
            normalized.add(value.trim());
        }
        return List.copyOf(new ArrayList<>(normalized));
    }

    public record AliasDefinition(
            String alias,
            List<String> candidates,
            ChatMode mode,
            MemoryMode memory,
            boolean allowRequestModeOverride,
            boolean allowRequestMemoryOverride,
            String assistantProfileKey,
            List<String> defaultCollectionKeys) {

        /** 保留既有 6 参数构造签名以兼容历史调用与测试。 */
        public AliasDefinition(
                String alias,
                List<String> candidates,
                ChatMode mode,
                MemoryMode memory,
                boolean allowRequestModeOverride,
                boolean allowRequestMemoryOverride) {
            this(alias, candidates, mode, memory, allowRequestModeOverride,
                    allowRequestMemoryOverride, null, List.of());
        }

        public AliasDefinition {
            defaultCollectionKeys = defaultCollectionKeys == null
                    ? List.of() : List.copyOf(defaultCollectionKeys);
        }
    }

    public record ResolvedAlias(
            String alias,
            List<String> candidates,
            ChatMode mode,
            MemoryMode memory,
            String assistantProfileKey,
            List<String> defaultCollectionKeys) {

        /** 保留既有 4 参数构造签名以兼容历史调用与测试。 */
        public ResolvedAlias(
                String alias,
                List<String> candidates,
                ChatMode mode,
                MemoryMode memory) {
            this(alias, candidates, mode, memory, null, List.of());
        }

        public ResolvedAlias {
            defaultCollectionKeys = defaultCollectionKeys == null
                    ? List.of() : List.copyOf(defaultCollectionKeys);
        }
    }
}
