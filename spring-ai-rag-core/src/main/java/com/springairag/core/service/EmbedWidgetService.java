package com.springairag.core.service;

import com.springairag.core.entity.AssistantProfileEntity;
import com.springairag.core.entity.EmbedWidgetEntity;
import com.springairag.core.repository.AssistantProfileRepository;
import com.springairag.core.repository.EmbedWidgetRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.enums.ErrorCode;
import com.springairag.core.entity.AssistantProfileEntity;
import com.springairag.core.repository.AssistantProfileRepository;
import com.springairag.core.config.RagProperties;
import com.springairag.core.exception.RagException;
import com.springairag.core.tenant.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * 公开 Embeddable Chat Widget 领域与安全服务（WP7）。
 *
 * <p>默认关闭（{@code rag.embed-widget.enabled=false}）；提供：
 * 1) Origin 精确白名单校验（默认拒绝通配符 *）；
 * 2) 分钟级限流与每日 Token 子配额 CAS 预留/结算；
 * 3) 强制公开层 visibility_tier 过滤与 AI 免责声明。</p>
 */
@Service
public class EmbedWidgetService {

    private static final Pattern WIDGET_KEY = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{3,63}$");

    private final EmbedWidgetRepository widgetRepository;
    private final AssistantProfileRepository profileRepository;
    private final RagProperties ragProperties;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final ConcurrentHashMap<String, MinuteBucket> rateBuckets = new ConcurrentHashMap<>();

    public EmbedWidgetService(
            EmbedWidgetRepository widgetRepository,
            AssistantProfileRepository profileRepository,
            RagProperties ragProperties,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate) {
        this.widgetRepository = widgetRepository;
        this.profileRepository = profileRepository;
        this.ragProperties = ragProperties;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean isEnabled() {
        return ragProperties.getEmbedWidget().isEnabled();
    }

    public record UpsertWidgetRequest(
            String widgetKey,
            Long assistantProfileId,
            String displayName,
            List<String> allowedOrigins,
            String welcomeMessage,
            String disclaimerText,
            Boolean showCitations,
            Integer rateLimitPerMinute,
            Long dailyTokenQuota,
            String visibilityFilter,
            Map<String, Object> theme,
            Boolean enabled,
            Long expectedVersion) {
    }

    public record WidgetView(
            Long id,
            String widgetKey,
            Long assistantProfileId,
            String displayName,
            List<String> allowedOrigins,
            String welcomeMessage,
            String disclaimerText,
            boolean showCitations,
            int rateLimitPerMinute,
            long dailyTokenQuota,
            String visibilityFilter,
            Map<String, Object> theme,
            boolean enabled,
            Long version,
            Instant createdAt,
            Instant updatedAt) {
    }

    public record PublicConfigView(
            String widgetKey,
            String displayName,
            String welcomeMessage,
            String disclaimerText,
            boolean showCitations,
            Map<String, Object> theme) {
    }

    @Transactional(readOnly = true)
    public List<WidgetView> listWidgets() {
        return widgetRepository.findAllByOrderByWidgetKeyAsc().stream()
                .map(this::toView)
                .toList();
    }

    @Transactional(readOnly = true)
    public WidgetView getWidget(String widgetKey) {
        return toView(requireWidget(widgetKey));
    }

    @Transactional
    public WidgetView createWidget(UpsertWidgetRequest req) {
        validateRequest(req, true);
        if (widgetRepository.existsByWidgetKey(req.widgetKey().trim())) {
            throw new RagException(ErrorCode.CONCURRENT_MODIFICATION, "Widget already exists: " + req.widgetKey());
        }
        AssistantProfileEntity profile = profileRepository.findById(req.assistantProfileId())
                .orElseThrow(() -> new RagException(ErrorCode.NOT_FOUND, "Assistant profile not found"));

        EmbedWidgetEntity entity = new EmbedWidgetEntity();
        entity.setTenantId(currentTenantId());
        entity.setWidgetKey(req.widgetKey().trim());
        entity.setAssistantProfileId(profile.getId());
        applyFields(entity, req);
        EmbedWidgetEntity saved = widgetRepository.save(entity);
        syncDirectory(saved.getWidgetKey(), saved.getTenantId(), saved.isEnabled());
        return toView(saved);
    }

    @Transactional
    public WidgetView updateWidget(String widgetKey, UpsertWidgetRequest req) {
        validateRequest(req, false);
        EmbedWidgetEntity entity = requireWidget(widgetKey);
        if (req.expectedVersion() != null && !req.expectedVersion().equals(entity.getVersion())) {
            throw new RagException(ErrorCode.CONCURRENT_MODIFICATION, "Widget version conflict");
        }
        if (req.assistantProfileId() != null) {
            profileRepository.findById(req.assistantProfileId())
                    .orElseThrow(() -> new RagException(ErrorCode.NOT_FOUND, "Assistant profile not found"));
            entity.setAssistantProfileId(req.assistantProfileId());
        }
        applyFields(entity, req);
        EmbedWidgetEntity saved = widgetRepository.saveAndFlush(entity);
        syncDirectory(saved.getWidgetKey(), saved.getTenantId(), saved.isEnabled());
        return toView(saved);
    }

    @Transactional
    public void deleteWidget(String widgetKey) {
        EmbedWidgetEntity entity = requireWidget(widgetKey);
        widgetRepository.delete(entity);
        if (jdbcTemplate != null) {
            jdbcTemplate.update("DELETE FROM rag_embed_widget_directory WHERE widget_key = ?", widgetKey);
        }
    }

    /**
     * 公开路由目录精确查找（认证/租户解析之前调用，无 RLS）。
     */
    public Optional<String> resolveTenantForPublicWidget(String widgetKey) {
        if (widgetKey == null || widgetKey.isBlank() || jdbcTemplate == null) {
            return Optional.empty();
        }
        List<String> tenants = jdbcTemplate.query(
                "SELECT tenant_id FROM rag_embed_widget_directory WHERE widget_key = ? AND enabled = TRUE",
                (rs, rowNum) -> rs.getString("tenant_id"),
                widgetKey.trim());
        return tenants.isEmpty() ? Optional.empty() : Optional.of(tenants.getFirst());
    }

    /**
     * 严格校验 Origin 白名单（fail-closed；默认拒绝通配符 *）。
     */
    public boolean isOriginAllowed(EmbedWidgetEntity widget, String originHeader) {
        if (widget == null || !widget.isEnabled()) {
            return false;
        }
        List<String> allowed = parseOrigins(widget.getAllowedOriginsJson());
        if (allowed.isEmpty() || originHeader == null || originHeader.isBlank()) {
            return false;
        }
        String normalizedOrigin = originHeader.trim().replaceAll("/+$", "");
        for (String entry : allowed) {
            if (entry == null || entry.isBlank()) continue;
            String normalizedAllowed = entry.trim().replaceAll("/+$", "");
            if ("*".equals(normalizedAllowed)) {
                if (ragProperties.getEmbedWidget().isAllowWildcardOrigin()) {
                    return true;
                }
                continue;
            }
            if (normalizedAllowed.equalsIgnoreCase(normalizedOrigin)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 固定 UTC 分钟窗口限流检查（按 widgetKey + clientIp 维度）。
     */
    public boolean tryAcquireMinuteRateLimit(EmbedWidgetEntity widget, String clientIp) {
        long currentMinute = Instant.now().getEpochSecond() / 60L;
        String key = widget.getWidgetKey() + "|" + (clientIp == null ? "unknown" : clientIp);
        MinuteBucket bucket = rateBuckets.compute(key, (k, existing) -> {
            if (existing == null || existing.minuteEpoch != currentMinute) {
                return new MinuteBucket(currentMinute, new AtomicInteger(0));
            }
            return existing;
        });
        return bucket.counter.incrementAndGet() <= Math.max(1, widget.getRateLimitPerMinute());
    }

    /**
     * CAS 每日 Token 子配额预留（零悲观锁，匹配 V84 rag_tenant_quota_window 模式）。
     */
    @Transactional
    public boolean tryReserveDailyTokens(EmbedWidgetEntity widget, long estimatedTokens) {
        if (widget.getDailyTokenQuota() <= 0) {
            return false;
        }
        if (jdbcTemplate == null) {
            return true;
        }
        LocalDate utcDay = LocalDate.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                "INSERT INTO rag_embed_widget_quota_window (tenant_id, widget_key, utc_day, reserved_tokens, settled_tokens, request_count) "
                        + "VALUES (?, ?, ?, 0, 0, 0) ON CONFLICT (tenant_id, widget_key, utc_day) DO NOTHING",
                widget.getTenantId(), widget.getWidgetKey(), utcDay);
        int updated = jdbcTemplate.update(
                "UPDATE rag_embed_widget_quota_window "
                        + "SET reserved_tokens = reserved_tokens + ?, request_count = request_count + 1, updated_at = CURRENT_TIMESTAMP "
                        + "WHERE tenant_id = ? AND widget_key = ? AND utc_day = ? "
                        + "AND (reserved_tokens + settled_tokens + ?) <= ?",
                estimatedTokens, widget.getTenantId(), widget.getWidgetKey(), utcDay,
                estimatedTokens, widget.getDailyTokenQuota());
        return updated == 1;
    }

    @Transactional
    public void settleDailyTokens(String tenantId, String widgetKey, long reservedTokens, long actualTokens) {
        if (jdbcTemplate == null) return;
        LocalDate utcDay = LocalDate.now(ZoneOffset.UTC);
        long safeActual = Math.max(0L, actualTokens);
        jdbcTemplate.update(
                "UPDATE rag_embed_widget_quota_window "
                        + "SET reserved_tokens = GREATEST(0, reserved_tokens - ?), "
                        + "settled_tokens = settled_tokens + ?, updated_at = CURRENT_TIMESTAMP "
                        + "WHERE tenant_id = ? AND widget_key = ? AND utc_day = ?",
                reservedTokens, safeActual, tenantId, widgetKey, utcDay);
    }

    public PublicConfigView toPublicConfig(EmbedWidgetEntity entity) {
        return new PublicConfigView(
                entity.getWidgetKey(),
                entity.getDisplayName(),
                entity.getWelcomeMessage(),
                entity.getDisclaimerText(),
                entity.isShowCitations(),
                parseMap(entity.getThemeJson()));
    }

    public List<String> parseOrigins(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private EmbedWidgetEntity requireWidget(String widgetKey) {
        return widgetRepository.findByWidgetKey(widgetKey)
                .orElseThrow(() -> new RagException(ErrorCode.NOT_FOUND, "Widget not found: " + widgetKey));
    }

    private void syncDirectory(String widgetKey, String tenantId, boolean enabled) {
        if (jdbcTemplate == null) return;
        jdbcTemplate.update(
                "INSERT INTO rag_embed_widget_directory (widget_key, tenant_id, enabled, updated_at) "
                        + "VALUES (?, ?, ?, CURRENT_TIMESTAMP) "
                        + "ON CONFLICT (widget_key) DO UPDATE SET tenant_id = EXCLUDED.tenant_id, "
                        + "enabled = EXCLUDED.enabled, updated_at = CURRENT_TIMESTAMP",
                widgetKey, tenantId, enabled);
    }

    private void validateRequest(UpsertWidgetRequest req, boolean creating) {
        if (req == null) {
            throw new RagException(ErrorCode.VALIDATION_FAILED, "Request body is required");
        }
        if (creating) {
            if (req.widgetKey() == null || !WIDGET_KEY.matcher(req.widgetKey().trim()).matches()) {
                throw new RagException(ErrorCode.VALIDATION_FAILED, "Invalid widgetKey format");
            }
            if (req.assistantProfileId() == null || req.assistantProfileId() <= 0) {
                throw new RagException(ErrorCode.VALIDATION_FAILED, "assistantProfileId is required");
            }
        }
        if (req.displayName() == null || req.displayName().isBlank()) {
            throw new RagException(ErrorCode.VALIDATION_FAILED, "displayName is required");
        }
        if (req.allowedOrigins() != null && !ragProperties.getEmbedWidget().isAllowWildcardOrigin()) {
            for (String origin : req.allowedOrigins()) {
                if ("*".equals(origin != null ? origin.trim() : "")) {
                    throw new RagException(ErrorCode.VALIDATION_FAILED,
                            "Wildcard '*' origin is disallowed unless rag.embed-widget.allow-wildcard-origin=true");
                }
            }
        }
    }

    private void applyFields(EmbedWidgetEntity entity, UpsertWidgetRequest req) {
        entity.setDisplayName(req.displayName().trim());
        if (req.allowedOrigins() != null) {
            entity.setAllowedOriginsJson(toJson(req.allowedOrigins()));
        }
        entity.setWelcomeMessage(req.welcomeMessage());
        if (req.disclaimerText() != null && !req.disclaimerText().isBlank()) {
            entity.setDisclaimerText(req.disclaimerText().trim());
        }
        if (req.showCitations() != null) entity.setShowCitations(req.showCitations());
        if (req.rateLimitPerMinute() != null && req.rateLimitPerMinute() > 0) {
            entity.setRateLimitPerMinute(req.rateLimitPerMinute());
        }
        if (req.dailyTokenQuota() != null && req.dailyTokenQuota() >= 0) {
            entity.setDailyTokenQuota(req.dailyTokenQuota());
        }
        if (req.visibilityFilter() != null && !req.visibilityFilter().isBlank()) {
            entity.setVisibilityFilter(req.visibilityFilter().trim());
        }
        if (req.theme() != null) {
            entity.setThemeJson(toJson(req.theme()));
        }
        if (req.enabled() != null) entity.setEnabled(req.enabled());
    }

    private WidgetView toView(EmbedWidgetEntity e) {
        return new WidgetView(
                e.getId(),
                e.getWidgetKey(),
                e.getAssistantProfileId(),
                e.getDisplayName(),
                parseOrigins(e.getAllowedOriginsJson()),
                e.getWelcomeMessage(),
                e.getDisclaimerText(),
                e.isShowCitations(),
                e.getRateLimitPerMinute(),
                e.getDailyTokenQuota(),
                e.getVisibilityFilter(),
                parseMap(e.getThemeJson()),
                e.isEnabled(),
                e.getVersion(),
                e.getCreatedAt(),
                e.getUpdatedAt());
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize widget JSON", e);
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

    private record MinuteBucket(long minuteEpoch, AtomicInteger counter) {
    }
}
