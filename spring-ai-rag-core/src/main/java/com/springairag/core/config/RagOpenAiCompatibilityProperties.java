package com.springairag.core.config;

import com.springairag.api.enums.ChatMode;
import com.springairag.core.chat.MemoryMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI Chat Completions 兼容入口配置。
 *
 * <p>公开 model alias 只描述 Chat pipeline 和后端候选，不包含 Collection 范围。
 * Collection 必须由每个请求显式提供，或按调用者当前可见范围动态解析。</p>
 */
public class RagOpenAiCompatibilityProperties {

    /**
     * 请求参数兼容模式。STRICT 保持既有 fail-closed 行为；LENIENT 只接受明确列出的
     * 无害标准 OpenAI 字段并透明回报被忽略参数，不放行任何工具/结构化输出能力。
     */
    public enum ParameterMode {
        STRICT,
        LENIENT
    }

    private boolean enabled;
    private boolean requireExplicitScope;
    private ParameterMode parameterMode = ParameterMode.STRICT;
    private boolean ignoreClientTools;
    private boolean exposeAssistantProfilesAsModels;
    private Map<String, ModelAlias> models = new LinkedHashMap<>();

    public ParameterMode getParameterMode() {
        return parameterMode;
    }

    public void setParameterMode(ParameterMode parameterMode) {
        this.parameterMode = parameterMode == null
                ? ParameterMode.STRICT : parameterMode;
    }

    public boolean isLenient() {
        return parameterMode == ParameterMode.LENIENT;
    }

    public boolean isIgnoreClientTools() {
        return ignoreClientTools;
    }

    public void setIgnoreClientTools(boolean ignoreClientTools) {
        this.ignoreClientTools = ignoreClientTools;
    }

    public boolean isExposeAssistantProfilesAsModels() {
        return exposeAssistantProfilesAsModels;
    }

    public void setExposeAssistantProfilesAsModels(boolean exposeAssistantProfilesAsModels) {
        this.exposeAssistantProfilesAsModels = exposeAssistantProfilesAsModels;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isRequireExplicitScope() {
        return requireExplicitScope;
    }

    public void setRequireExplicitScope(boolean requireExplicitScope) {
        this.requireExplicitScope = requireExplicitScope;
    }

    public Map<String, ModelAlias> getModels() {
        return models;
    }

    public void setModels(Map<String, ModelAlias> models) {
        this.models = models != null ? new LinkedHashMap<>(models) : new LinkedHashMap<>();
    }

    public static class ModelAlias {
        private List<String> candidates = new ArrayList<>();
        private ChatMode mode = ChatMode.KNOWLEDGE;
        private MemoryMode memory = MemoryMode.STATELESS;
        private boolean allowRequestModeOverride;
        private boolean allowRequestMemoryOverride;
        private String assistantProfileKey;

        public List<String> getCandidates() {
            return candidates;
        }

        public void setCandidates(List<String> candidates) {
            this.candidates = candidates != null
                    ? new ArrayList<>(candidates)
                    : new ArrayList<>();
        }

        public ChatMode getMode() {
            return mode;
        }

        public void setMode(ChatMode mode) {
            this.mode = mode != null ? mode : ChatMode.KNOWLEDGE;
        }

        public MemoryMode getMemory() {
            return memory;
        }

        public void setMemory(MemoryMode memory) {
            this.memory = memory != null ? memory : MemoryMode.STATELESS;
        }

        public boolean isAllowRequestModeOverride() {
            return allowRequestModeOverride;
        }

        public void setAllowRequestModeOverride(boolean allowRequestModeOverride) {
            this.allowRequestModeOverride = allowRequestModeOverride;
        }

        public boolean isAllowRequestMemoryOverride() {
            return allowRequestMemoryOverride;
        }

        public void setAllowRequestMemoryOverride(boolean allowRequestMemoryOverride) {
            this.allowRequestMemoryOverride = allowRequestMemoryOverride;
        }

        public String getAssistantProfileKey() {
            return assistantProfileKey;
        }

        public void setAssistantProfileKey(String assistantProfileKey) {
            this.assistantProfileKey = assistantProfileKey;
        }
    }
}
