package com.springairag.core.controller;

import com.springairag.core.service.EmbedWidgetPublicFacade;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开访客 Embeddable Chat Widget 端点（WP7，挂载于 /public/widgets/**，默认关闭）。
 */
@RestController
@RequestMapping("/public/widgets")
@ConditionalOnProperty(
        prefix = "rag.embed-widget",
        name = "enabled",
        havingValue = "true")
public class EmbedWidgetPublicController {

    private final EmbedWidgetPublicFacade facade;

    public EmbedWidgetPublicController(EmbedWidgetPublicFacade facade) {
        this.facade = facade;
    }

    public record PublicChatRequest(String message, String sessionId) {
    }

    @GetMapping("/{widgetKey}/config")
    public ResponseEntity<?> getPublicConfig(
            @PathVariable String widgetKey,
            @RequestHeader(value = "Origin", required = false) String origin) {
        return facade.getPublicConfig(widgetKey, origin);
    }

    @PostMapping("/{widgetKey}/chat")
    public ResponseEntity<?> chat(
            @PathVariable String widgetKey,
            @RequestHeader(value = "Origin", required = false) String origin,
            @RequestBody PublicChatRequest request,
            HttpServletRequest httpRequest) {
        String clientIp = httpRequest != null ? httpRequest.getRemoteAddr() : "unknown";
        return facade.chat(
                widgetKey,
                origin,
                request == null ? null : request.message(),
                request == null ? null : request.sessionId(),
                clientIp);
    }
}
