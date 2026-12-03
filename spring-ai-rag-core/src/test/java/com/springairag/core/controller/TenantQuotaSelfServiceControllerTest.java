package com.springairag.core.controller;

import com.springairag.core.service.TenantQuotaSelfService;
import com.springairag.core.tenant.TenantContext;
import com.springairag.core.tenant.TenantMode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TenantQuotaSelfServiceControllerTest {

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void noTenantContextFailsClosedWithoutTouchingStorage() {
        TenantQuotaSelfService quota = mock(TenantQuotaSelfService.class);
        var controller = new TenantQuotaSelfServiceController(quota);

        var response = controller.quota();

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertTrue(response.getHeaders().getCacheControl().contains("no-store"));
        verifyNoInteractions(quota);
    }

    @Test
    void unconfiguredPolicyReturnsDisabledWithoutReadingWindows() {
        TenantQuotaSelfService quota = mock(TenantQuotaSelfService.class);
        when(quota.load(eq("acme"), any(Instant.class)))
                .thenReturn(TenantQuotaSelfService.TenantQuotaView.disabled("acme"));
        TenantContext.set(new TenantContext("acme", "principal", TenantMode.STRICT));

        var response = new TenantQuotaSelfServiceController(quota).quota();

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertFalse(response.getBody().enabled());
        assertEquals("acme", response.getBody().tenantId());
        assertNull(response.getBody().dailyTokenLimit());
        verify(quota).load(eq("acme"), any(Instant.class));
    }

    @Test
    void tenantIdComesOnlyFromContextAndWindowProjectionIsExact() {
        TenantQuotaSelfService quota = mock(TenantQuotaSelfService.class);
        when(quota.load(eq("acme"), any(Instant.class)))
                .thenReturn(new TenantQuotaSelfService.TenantQuotaView(
                        "acme", true, 10_000L, 100_000L,
                        new TenantQuotaSelfService.Window(200L, 800L),
                        new TenantQuotaSelfService.Window(1_000L, 9_000L)));
        TenantContext.set(new TenantContext("acme", "principal", TenantMode.STRICT));

        var response = new TenantQuotaSelfServiceController(quota).quota();

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(response.getBody().enabled());
        assertEquals("acme", response.getBody().tenantId());
        assertEquals(10_000L, response.getBody().dailyTokenLimit());
        assertEquals(200L, response.getBody().day().reservedTokens());
        assertEquals(800L, response.getBody().day().settledTokens());
        verify(quota).load(eq("acme"), any(Instant.class));
    }
}
