package com.springairag.core.controller;

import com.springairag.core.security.ApiRoutePolicy;
import com.springairag.core.tenant.TenantContext;
import com.springairag.core.service.TenantQuotaSelfService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;


/**
 * 租户自助只读配额/用量端点。
 *
 * <p>租户唯一取自 {@link TenantContext#current()}：不读取 query/header 中的
 * tenant 参数。STRICT 无上下文时 fail-closed；策略未配置或 disabled 时返回
 * {@code enabled=false}，不暴露任何其他租户数据。</p>
 */
@RestController
@ApiRoutePolicy(access = ApiRoutePolicy.Access.READ)
@RequestMapping("/api/v1/rag/tenant/quota")
public class TenantQuotaSelfServiceController {

    private final TenantQuotaSelfService quotaService;

    public TenantQuotaSelfServiceController(TenantQuotaSelfService quotaService) {
        this.quotaService = quotaService;
    }

    @GetMapping
    public ResponseEntity<TenantQuotaSelfService.TenantQuotaView> quota() {
        TenantContext context = TenantContext.current();
        if (context == null) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .cacheControl(CacheControl.noStore())
                    .build();
        }
        String tenantId = context.tenantId();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(quotaService.load(tenantId, java.time.Instant.now()));
    }
}
