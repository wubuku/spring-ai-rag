package com.springairag.core.tenant;

import com.springairag.core.entity.ApiKeyRole;

import java.util.Objects;

/**
 * WP9：创建租户的入参（租户行 + 初始 principal 的同事务原子创建）。
 *
 * @param tenantId       租户 id（须匹配 {@code ^[a-z0-9][a-z0-9_-]{0,63}$}）
 * @param displayName    展示名（可空）
 * @param actorId        操作者（平台 capability 白名单内的 actor），用于审计
 * @param principalId    初始 principal id（可空 → 由服务生成）
 * @param bootstrapRole  初始 principal 角色（可空 → NORMAL；ADMIN 时由服务同步
 *                       维护 {@code rag_api_admin_guard} 单例计数）
 */
public record TenantCreateCommand(
        String tenantId,
        String displayName,
        String actorId,
        String principalId,
        ApiKeyRole bootstrapRole) {

    public TenantCreateCommand {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(actorId, "actorId must not be null");
    }

    public TenantCreateCommand(String tenantId, String displayName, String actorId) {
        this(tenantId, displayName, actorId, null);
    }

    /** 旧 4 参构造器：保持既有单测/调用方零改动，bootstrap 角色默认 NORMAL。 */
    public TenantCreateCommand(String tenantId, String displayName, String actorId, String principalId) {
        this(tenantId, displayName, actorId, principalId, ApiKeyRole.NORMAL);
    }
}
