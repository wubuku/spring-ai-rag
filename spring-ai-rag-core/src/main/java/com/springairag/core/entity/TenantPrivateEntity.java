package com.springairag.core.entity;

import com.springairag.core.tenant.TenantContext;
import com.springairag.core.tenant.TenantMode;
import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;

/**
 * 租户私有 JPA 实体的公共租户绑定。
 *
 * <p>STRICT 模式下 RLS 的 {@code WITH CHECK} 要求写入行与当前 GUC 一致；
 * 数据库列的 {@code DEFAULT 'default'} 只服务于 SINGLE 存量兼容，不能用于
 * 多租户写入。这里在持久化前显式绑定 {@link TenantContext}，无上下文时保持
 * 不填值，让数据库默认值服务 SINGLE 既有路径，同时由 STRICT 的 RLS fail-closed。</p>
 */
@MappedSuperclass
public abstract class TenantPrivateEntity {

    @Column(name = "tenant_id", nullable = false, updatable = false, length = 64)
    private String tenantId;

    @PrePersist
    @PreUpdate
    void bindTenantFromContext() {
        TenantContext context = TenantContext.current();
        if (context != null) {
            if (context.mode() == TenantMode.STRICT) {
                tenantId = context.tenantId();
            } else if (tenantId == null || tenantId.isBlank()) {
                tenantId = context.tenantId();
            }
        }
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }
}
