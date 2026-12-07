package com.springairag.core.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.api.enums.CollectionScopeMode;
import com.springairag.core.entity.AssistantProfileEntity;
import com.springairag.core.entity.EmbedWidgetEntity;
import com.springairag.core.repository.AssistantProfileRepository;
import com.springairag.core.repository.EmbedWidgetRepository;
import com.springairag.core.chat.ChatCommand;
import com.springairag.core.chat.ChatExecutionResult;
import com.springairag.core.chat.ChatExecutionService;
import com.springairag.core.chat.ChatPrincipal;
import com.springairag.core.chat.MemoryMode;
import com.springairag.core.chat.RetrievalOptions;
import com.springairag.core.config.RagProperties;
import com.springairag.core.retrieval.RetrievalFilterValidator;
import com.springairag.core.retrieval.RetrievalFilters;
import com.springairag.core.retrieval.RetrievalScope;
import com.springairag.core.service.CollectionRetrievalScopeResolver;
import com.springairag.core.tenant.TenantContext;
import com.springairag.core.tenant.TenantMode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 公开 Embed Widget 门面服务：收敛控制器依赖数量以满足 verify-controller-constructor-count 守卫。
 */
@Service
public class EmbedWidgetPublicFacade {

    private final EmbedWidgetService widgetService;
    private final EmbedWidgetRepository widgetRepository;
    private final AssistantProfileRepository profileRepository;
    private final AssistantProfileService profileService;
    private final CollectionRetrievalScopeResolver scopeResolver;
    private final ChatExecutionService chatExecutionService;
    private final RagProperties ragProperties;
    private final RetrievalFilterValidator filterValidator = new RetrievalFilterValidator();

    public EmbedWidgetPublicFacade(
            EmbedWidgetService widgetService,
            EmbedWidgetRepository widgetRepository,
            AssistantProfileRepository profileRepository,
            AssistantProfileService profileService,
            CollectionRetrievalScopeResolver scopeResolver,
            ChatExecutionService chatExecutionService,
            RagProperties ragProperties) {
        this.widgetService = widgetService;
        this.widgetRepository = widgetRepository;
        this.profileRepository = profileRepository;
        this.profileService = profileService;
        this.scopeResolver = scopeResolver;
        this.chatExecutionService = chatExecutionService;
        this.ragProperties = ragProperties;
    }

    public ResponseEntity<?> getPublicConfig(String widgetKey, String origin) {
        Optional<String> tenantOpt = widgetService.resolveTenantForPublicWidget(widgetKey);
        if (tenantOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "widget_not_found"));
        }
        return runInTenant(tenantOpt.get(), widgetKey, () -> {
            Optional<EmbedWidgetEntity> widgetOpt = widgetRepository.findByWidgetKeyAndEnabledTrue(widgetKey);
            if (widgetOpt.isEmpty()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "widget_not_found"));
            }
            EmbedWidgetEntity widget = widgetOpt.get();
            if (!widgetService.isOriginAllowed(widget, origin)) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "origin_not_allowed"));
            }
            return ResponseEntity.ok()
                    .header("Access-Control-Allow-Origin", origin)
                    .body(widgetService.toPublicConfig(widget));
        });
    }

    public ResponseEntity<?> chat(String widgetKey, String origin, String message, String sessionIdRaw, String clientIp) {
        if (message == null || message.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "message_required"));
        }
        Optional<String> tenantOpt = widgetService.resolveTenantForPublicWidget(widgetKey);
        if (tenantOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "widget_not_found"));
        }
        String tenantId = tenantOpt.get();
        return runInTenant(tenantId, widgetKey, () -> {
            Optional<EmbedWidgetEntity> widgetOpt = widgetRepository.findByWidgetKeyAndEnabledTrue(widgetKey);
            if (widgetOpt.isEmpty()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "widget_not_found"));
            }
            EmbedWidgetEntity widget = widgetOpt.get();
            if (!widgetService.isOriginAllowed(widget, origin)) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "origin_not_allowed"));
            }
            if (!widgetService.tryAcquireMinuteRateLimit(widget, clientIp)) {
                return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                        .body(Map.of("error", "widget_rate_limit_exceeded"));
            }
            long reserved = ragProperties.getEmbedWidget().getDefaultEstimatedReservationTokens();
            if (!widgetService.tryReserveDailyTokens(widget, reserved)) {
                return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                        .body(Map.of("error", "widget_daily_quota_exceeded"));
            }
            long actualTokens = 0L;
            try {
                Optional<AssistantProfileEntity> profileOpt = profileRepository.findById(widget.getAssistantProfileId())
                        .filter(AssistantProfileEntity::isEnabled);
                if (profileOpt.isEmpty()) {
                    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                            .body(Map.of("error", "assistant_profile_unavailable"));
                }
                AssistantProfileEntity profile = profileOpt.get();
                List<String> collectionKeys = profileService.parseCollectionKeys(profile);
                RetrievalScope scope = scopeResolver.resolve(
                        CollectionScopeMode.SELECTED_COLLECTIONS,
                        null, collectionKeys, null, null, null);
                RetrievalFilters visibilityFilter = filterValidator.validate(
                        new ObjectMapper().valueToTree(Map.of("visibility_tier", widget.getVisibilityFilter())), null);

                String sessionId = (sessionIdRaw == null || sessionIdRaw.isBlank())
                        ? "wgt-" + UUID.randomUUID().toString().replace("-", "")
                        : sessionIdRaw.trim();
                ChatPrincipal anonPrincipal = ChatPrincipal.local();
                ChatCommand cmd = new ChatCommand(
                        message,
                        sessionId,
                        anonPrincipal,
                        "widget:" + widgetKey + ":" + sessionId,
                        profileService.parseChatMode(profile.getDefaultChatMode()),
                        MemoryMode.STATELESS,
                        null,
                        null,
                        scope,
                        RetrievalOptions.from(ragProperties.getRetrieval(), null, false, 0, false, false, false, false),
                        Map.of("assistantProfileKey", profile.getProfileKey(), "widgetKey", widgetKey),
                        List.of(),
                        List.of())
                        .withFilters(visibilityFilter);

                ChatExecutionResult result = chatExecutionService.execute(cmd);
                Object total = result.usage() != null ? result.usage().get("totalTokens") : null;
                actualTokens = total instanceof Number n ? n.longValue() : 0L;

                Map<String, Object> body = new LinkedHashMap<>();
                body.put("answer", result.answer());
                body.put("sessionId", sessionId);
                body.put("disclaimer", widget.getDisclaimerText());
                if (widget.isShowCitations()) {
                    body.put("sources", result.sources());
                }
                return ResponseEntity.ok()
                        .header("Access-Control-Allow-Origin", origin)
                        .body(body);
            } finally {
                widgetService.settleDailyTokens(tenantId, widgetKey, reserved, actualTokens);
            }
        });
    }

    private <T> T runInTenant(String tenantId, String widgetKey, java.util.function.Supplier<T> action) {
        TenantContext previous = TenantContext.current();
        TenantMode mode = ragProperties.getTenant().getMode();
        TenantContext.set(new TenantContext(tenantId, "widget:" + widgetKey, mode == null ? TenantMode.SINGLE : mode));
        try {
            return action.get();
        } finally {
            if (previous == null) {
                TenantContext.clear();
            } else {
                TenantContext.set(previous);
            }
        }
    }
}
