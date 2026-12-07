package com.springairag.core.service;

import com.springairag.core.entity.EmbedWidgetEntity;
import com.springairag.core.repository.AssistantProfileRepository;
import com.springairag.core.repository.EmbedWidgetRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.repository.AssistantProfileRepository;
import com.springairag.core.config.RagProperties;
import com.springairag.core.exception.RagException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("EmbedWidgetService Security & Quota Unit Tests (WP7)")
class EmbedWidgetServiceTest {

    @Test
    @DisplayName("Origin allowlist enforces exact match and rejects wildcard by default")
    void enforcesOriginAllowlistFailClosed() {
        RagProperties props = new RagProperties();
        props.getEmbedWidget().setEnabled(true);
        EmbedWidgetService service = new EmbedWidgetService(
                Mockito.mock(EmbedWidgetRepository.class),
                Mockito.mock(AssistantProfileRepository.class),
                props,
                new ObjectMapper(),
                null);

        EmbedWidgetEntity widget = new EmbedWidgetEntity();
        widget.setWidgetKey("wgt-ludi-blog");
        widget.setEnabled(true);
        widget.setAllowedOriginsJson("[\"https://blog.example.com\",\"*\"]");

        assertTrue(service.isOriginAllowed(widget, "https://blog.example.com"));
        assertTrue(service.isOriginAllowed(widget, "https://blog.example.com/"));
        assertFalse(service.isOriginAllowed(widget, "https://evil.example.org"));
        assertFalse(service.isOriginAllowed(widget, null));

        // Wildcard creation is blocked unless explicitly enabled
        assertThrows(RagException.class, () -> service.createWidget(
                new EmbedWidgetService.UpsertWidgetRequest(
                        "wgt-wild", 1L, "Wild", List.of("*"),
                        null, null, true, 10, 1000L, "public", Map.of(), true, null)));
    }

    @Test
    @DisplayName("Fixed-minute rate limiter blocks requests exceeding rateLimitPerMinute")
    void enforcesPerMinuteRateLimit() {
        RagProperties props = new RagProperties();
        props.getEmbedWidget().setEnabled(true);
        EmbedWidgetService service = new EmbedWidgetService(
                Mockito.mock(EmbedWidgetRepository.class),
                Mockito.mock(AssistantProfileRepository.class),
                props,
                new ObjectMapper(),
                null);

        EmbedWidgetEntity widget = new EmbedWidgetEntity();
        widget.setWidgetKey("wgt-rate");
        widget.setRateLimitPerMinute(2);

        assertTrue(service.tryAcquireMinuteRateLimit(widget, "203.0.113.10"));
        assertTrue(service.tryAcquireMinuteRateLimit(widget, "203.0.113.10"));
        assertFalse(service.tryAcquireMinuteRateLimit(widget, "203.0.113.10"));
        // Different IP gets its own bucket
        assertTrue(service.tryAcquireMinuteRateLimit(widget, "203.0.113.11"));
    }

    @Test
    @DisplayName("Zero daily quota immediately rejects reservations")
    void zeroDailyQuotaRejects() {
        RagProperties props = new RagProperties();
        props.getEmbedWidget().setEnabled(true);
        EmbedWidgetService service = new EmbedWidgetService(
                Mockito.mock(EmbedWidgetRepository.class),
                Mockito.mock(AssistantProfileRepository.class),
                props,
                new ObjectMapper(),
                null);

        EmbedWidgetEntity widget = new EmbedWidgetEntity();
        widget.setWidgetKey("wgt-zero");
        widget.setDailyTokenQuota(0L);
        assertFalse(service.tryReserveDailyTokens(widget, 100));
    }
}
