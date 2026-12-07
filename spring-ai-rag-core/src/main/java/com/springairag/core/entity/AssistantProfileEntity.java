package com.springairag.core.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * 租户隔离的数字分身 / 助手人格配置实体（V90 rag_assistant_profiles）。
 */
@Entity
@Table(name = "rag_assistant_profiles")
public class AssistantProfileEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId = "default";

    @Column(name = "profile_key", nullable = false, length = 128)
    private String profileKey;

    @Column(name = "display_name", nullable = false, length = 255)
    private String displayName;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "system_prompt", nullable = false, columnDefinition = "TEXT")
    private String systemPrompt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "default_collection_keys", nullable = false, columnDefinition = "jsonb")
    private String defaultCollectionKeysJson = "[]";

    @Column(name = "default_chat_mode", nullable = false, length = 32)
    private String defaultChatMode = "KNOWLEDGE";

    @Column(name = "upstream_model_alias", length = 128)
    private String upstreamModelAlias;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "retrieval_overrides_json", nullable = false, columnDefinition = "jsonb")
    private String retrievalOverridesJson = "{}";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "context_budget_json", nullable = false, columnDefinition = "jsonb")
    private String contextBudgetJson = "{}";

    @Column(name = "attribution_guard_enabled", nullable = false)
    private boolean attributionGuardEnabled;

    @Column(name = "expose_as_openai_model", nullable = false)
    private boolean exposeAsOpenAiModel;

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    @Version
    @Column(name = "version", nullable = false)
    private Long version = 0L;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public String getProfileKey() { return profileKey; }
    public void setProfileKey(String profileKey) { this.profileKey = profileKey; }

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getSystemPrompt() { return systemPrompt; }
    public void setSystemPrompt(String systemPrompt) { this.systemPrompt = systemPrompt; }

    public String getDefaultCollectionKeysJson() { return defaultCollectionKeysJson; }
    public void setDefaultCollectionKeysJson(String defaultCollectionKeysJson) {
        this.defaultCollectionKeysJson = defaultCollectionKeysJson;
    }

    public String getDefaultChatMode() { return defaultChatMode; }
    public void setDefaultChatMode(String defaultChatMode) { this.defaultChatMode = defaultChatMode; }

    public String getUpstreamModelAlias() { return upstreamModelAlias; }
    public void setUpstreamModelAlias(String upstreamModelAlias) {
        this.upstreamModelAlias = upstreamModelAlias;
    }

    public String getRetrievalOverridesJson() { return retrievalOverridesJson; }
    public void setRetrievalOverridesJson(String retrievalOverridesJson) {
        this.retrievalOverridesJson = retrievalOverridesJson;
    }

    public String getContextBudgetJson() { return contextBudgetJson; }
    public void setContextBudgetJson(String contextBudgetJson) {
        this.contextBudgetJson = contextBudgetJson;
    }

    public boolean isAttributionGuardEnabled() { return attributionGuardEnabled; }
    public void setAttributionGuardEnabled(boolean attributionGuardEnabled) {
        this.attributionGuardEnabled = attributionGuardEnabled;
    }

    public boolean isExposeAsOpenAiModel() { return exposeAsOpenAiModel; }
    public void setExposeAsOpenAiModel(boolean exposeAsOpenAiModel) {
        this.exposeAsOpenAiModel = exposeAsOpenAiModel;
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
