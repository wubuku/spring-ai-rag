package com.springairag.core.tenant;

import com.springairag.core.entity.ApiKeyRole;

/**
 * WP9：租户生命周期 SQL 执行端口。
 *
 * <p>抽成接口有两个目的：① 生命周期状态机与状态迁移规则可以脱离数据库单测；
 * ② 事务原子性由 {@link TenantLifecycleService} 统一包住「租户 INSERT + 初始 principal
 * INSERT」，数据库实现在真实 PostgreSQL 上验证回滚（见 TenantWp9PostgresIntegrationTest）。</p>
 */
public interface TenantSqlExecutor {

    /** 插入租户行；已存在时抛冲突。 */
    void insertTenant(String tenantId, String displayName);

    /** 插入该租户的初始 principal（凭据绑定 tenant_id）。 */
    void insertInitialPrincipal(String tenantId, String principalId);

    /**
     * 插入指定角色的初始 principal。{@code role == ADMIN} 时实现必须同步把
     * {@code rag_api_admin_guard.non_revoked_admin_count} 原子加一（CREDENTIAL
     * 表无 RLS，guard 单例行是最后管理员保护的唯一事实源）。
     *
     * <p>default 委托旧 2 参方法：WP9 测试替身只实现旧方法即可零回归（NORMAL 角色无需
     * guard 维护）；ADMIN 角色必须由维护 guard 的实现（如 {@code JdbcTenantSqlExecutor}）
     * 覆盖，否则 fail-closed 拒绝。</p>
     */
    default void insertInitialPrincipal(String tenantId, String principalId, ApiKeyRole role) {
        if (role == ApiKeyRole.ADMIN) {
            throw new UnsupportedOperationException(
                    "ADMIN bootstrap principal requires a TenantSqlExecutor that "
                            + "maintains rag_api_admin_guard");
        }
        insertInitialPrincipal(tenantId, principalId);
    }

    /** 租户是否存在（含软删行）。 */
    boolean tenantExists(String tenantId);

    /** 更新租户状态。 */
    void updateStatus(String tenantId, String status);

    /** 打软删标记。 */
    void markDeleted(String tenantId);
}
