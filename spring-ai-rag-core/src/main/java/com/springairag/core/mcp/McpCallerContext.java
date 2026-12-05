package com.springairag.core.mcp;

import java.time.Instant;
import java.util.List;

/**
 * MCP 每次调用的不可变服务端主体快照。
 *
 * <p>只允许由 {@link McpTenantAuthFilter} 在请求边缘写入；工具不得读取请求参数里的
 * tenantId、principalId 或 collection 范围。工具执行前必须调用 {@link #require()}，
 * 无上下文时 fail-closed。</p>
 */
public final class McpCallerContext {

    private static final ThreadLocal<Caller> CURRENT = new ThreadLocal<>();

    private McpCallerContext() {
    }

    /**
     * @param tenantId              凭据绑定的租户（服务端解析，不接受工具参数）
     * @param principalId           稳定主体 id
     * @param credentialId          凭据 id（只用于审计，不输出正文）
     * @param role                  API Key 角色
     * @param restricted            凭据是否带 Collection 白名单（受限）；必须显式传入，
     *                              不能通过白名单是否为空推断。受限且白名单为空表示
     *                              「权限被全部撤空」，应返回 0 命中而不是放行全库。
     * @param allowedCollectionIds  受限 Collection 白名单；不受限时必须为空
     * @param tenantStatus          租户状态
     * @param authenticatedAt       认证时刻
     */
    public record Caller(
            String tenantId,
            String principalId,
            String credentialId,
            String role,
            boolean restricted,
            List<Long> allowedCollectionIds,
            String tenantStatus,
            Instant authenticatedAt) {

        public Caller {
            if (tenantId == null || tenantId.isBlank()) {
                throw new IllegalArgumentException("MCP caller tenantId must not be blank");
            }
            if (principalId == null || principalId.isBlank()) {
                throw new IllegalArgumentException("MCP caller principalId must not be blank");
            }
            allowedCollectionIds = allowedCollectionIds == null
                    ? List.of() : List.copyOf(allowedCollectionIds);
            if (!restricted && !allowedCollectionIds.isEmpty()) {
                throw new IllegalArgumentException(
                        "Unrestricted MCP caller must not carry allowed collection IDs");
            }
        }

        /** 显式受限标记；禁止用白名单是否为空反推。 */
        public boolean restricted() {
            return restricted;
        }
    }

    public static void set(Caller caller) {
        if (caller == null) {
            throw new IllegalArgumentException("MCP caller must not be null");
        }
        Caller previous = CURRENT.get();
        if (previous != null && !previous.tenantId().equals(caller.tenantId())) {
            throw new IllegalStateException("MCP caller tenant switch is forbidden within one request");
        }
        CURRENT.set(caller);
    }

    /** 无上下文返回 null；调用方不得把它当成默认租户。 */
    public static Caller current() {
        return CURRENT.get();
    }

    /** 工具侧统一入口：没有经过鉴权-filter 的主体直接拒绝。 */
    public static Caller require() {
        Caller caller = CURRENT.get();
        if (caller == null) {
            throw new IllegalStateException("MCP request is not authenticated");
        }
        return caller;
    }

    /** 请求结束必须在 finally 中调用，防止线程池串号。 */
    public static void clear() {
        CURRENT.remove();
    }
}
