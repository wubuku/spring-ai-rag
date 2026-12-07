package com.springairag.core.controller;

import com.springairag.core.security.ApiRoutePolicy;
import com.springairag.core.service.EmbedWidgetService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 公开 Embed Widget 管理面控制器（WP7，默认关闭，受 @ApiRoutePolicy 保护）。
 */
@RestController
@ApiRoutePolicy(access = ApiRoutePolicy.Access.MANAGEMENT)
@RequestMapping("/api/v1/rag/embed-widgets")
@ConditionalOnProperty(
        prefix = "rag.embed-widget",
        name = "enabled",
        havingValue = "true")
public class EmbedWidgetAdminController {

    private final EmbedWidgetService widgetService;

    public EmbedWidgetAdminController(EmbedWidgetService widgetService) {
        this.widgetService = widgetService;
    }

    @GetMapping
    public List<EmbedWidgetService.WidgetView> list() {
        return widgetService.listWidgets();
    }

    @GetMapping("/{widgetKey}")
    public EmbedWidgetService.WidgetView get(@PathVariable String widgetKey) {
        return widgetService.getWidget(widgetKey);
    }

    @PostMapping
    public ResponseEntity<EmbedWidgetService.WidgetView> create(
            @RequestBody EmbedWidgetService.UpsertWidgetRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(widgetService.createWidget(request));
    }

    @PutMapping("/{widgetKey}")
    public EmbedWidgetService.WidgetView update(
            @PathVariable String widgetKey,
            @RequestBody EmbedWidgetService.UpsertWidgetRequest request) {
        return widgetService.updateWidget(widgetKey, request);
    }

    @DeleteMapping("/{widgetKey}")
    public ResponseEntity<Void> delete(@PathVariable String widgetKey) {
        widgetService.deleteWidget(widgetKey);
        return ResponseEntity.noContent().build();
    }
}
