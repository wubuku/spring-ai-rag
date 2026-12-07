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
 * 公开 Embeddable Chat Widget 租户私有配置实体（V92 rag_embed_widgets）。
 */
@Entity
@Table(name = "rag_embed_widgets")
public class EmbedWidgetEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId = "default";

    @Column(name = "widget_key", nullable = false, length = 64)
    private String widgetKey;

    @Column(name = "assistant_profile_id", nullable = false)
    private Long assistantProfileId;

    @Column(name = "display_name", nullable = false, length = 255)
    private String displayName;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "allowed_origins", nullable = false, columnDefinition = "jsonb")
    private String allowedOriginsJson = "[]";

    @Column(name = "welcome_message", columnDefinition = "TEXT")
    private String welcomeMessage;

    @Column(name = "disclaimer_text", nullable = false, columnDefinition = "TEXT")
    private String disclaimerText = "AI 数字分身回复，仅供参考，不代表本人实时意见。";

    @Column(name = "show_citations", nullable = false)
    private boolean showCitations = true;

    @Column(name = "rate_limit_per_minute", nullable = false)
    private int rateLimitPerMinute = 20;

    @Column(name = "daily_token_quota", nullable = false)
    private long dailyTokenQuota = 100_000L;

    @Column(name = "visibility_filter", nullable = false, length = 32)
    private String visibilityFilter = "public";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "theme_json", nullable = false, columnDefinition = "jsonb")
    private String themeJson = "{}";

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

    public String getWidgetKey() { return widgetKey; }
    public void setWidgetKey(String widgetKey) { this.widgetKey = widgetKey; }

    public Long getAssistantProfileId() { return assistantProfileId; }
    public void setAssistantProfileId(Long assistantProfileId) { this.assistantProfileId = assistantProfileId; }

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public String getAllowedOriginsJson() { return allowedOriginsJson; }
    public void setAllowedOriginsJson(String allowedOriginsJson) { this.allowedOriginsJson = allowedOriginsJson; }

    public String getWelcomeMessage() { return welcomeMessage; }
    public void setWelcomeMessage(String welcomeMessage) { this.welcomeMessage = welcomeMessage; }

    public String getDisclaimerText() { return disclaimerText; }
    public void setDisclaimerText(String disclaimerText) { this.disclaimerText = disclaimerText; }

    public boolean isShowCitations() { return showCitations; }
    public void setShowCitations(boolean showCitations) { this.showCitations = showCitations; }

    public int getRateLimitPerMinute() { return rateLimitPerMinute; }
    public void setRateLimitPerMinute(int rateLimitPerMinute) { this.rateLimitPerMinute = rateLimitPerMinute; }

    public long getDailyTokenQuota() { return dailyTokenQuota; }
    public void setDailyTokenQuota(long dailyTokenQuota) { this.dailyTokenQuota = dailyTokenQuota; }

    public String getVisibilityFilter() { return visibilityFilter; }
    public void setVisibilityFilter(String visibilityFilter) { this.visibilityFilter = visibilityFilter; }

    public String getThemeJson() { return themeJson; }
    public void setThemeJson(String themeJson) { this.themeJson = themeJson; }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
