package com.springairag.core.tenant;

/**
 * 租户私有 raw SQL 的显式绑定辅助。
 *
 * <p>数据库列的 {@code DEFAULT 'default'} 只服务 SINGLE 存量兼容；STRICT 写入
 * 必须显式给出与 GUC 一致的 {@code tenant_id}，否则会被 RLS 的 {@code WITH CHECK}
 * 拒绝。这里的 {@code null} 表示不覆盖数据库默认值，供 SINGLE 既有路径使用。</p>
 */
public final class TenantSql {

    private TenantSql() {
    }

    /** 当前上下文的租户 ID；无上下文时返回 {@code null}。 */
    public static String currentTenantId() {
        return TenantContext.currentTenantId();
    }

    /** STRICT 写入缺少上下文时 fail-closed。 */
    public static String requireCurrentTenantId() {
        String tenantId = currentTenantId();
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalStateException(
                    "STRICT 租户私有写入缺少 TenantContext（fail-closed）");
        }
        return tenantId;
    }
}
