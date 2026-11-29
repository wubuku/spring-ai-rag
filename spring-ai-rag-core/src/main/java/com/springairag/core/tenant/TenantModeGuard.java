package com.springairag.core.tenant;

import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.SQLException;

/**
 * WP3：启动模式守卫（实施规划 §0 / §5.6 / §6 WP3）。
 *
 * <ul>
 *   <li>SINGLE：校验凭据表 {@code rag_api_key} / {@code rag_api_principal} 的
 *       {@code tenant_id} 全为 {@code default}；存在非 default 凭据即拒绝启动
 *       （fail-closed：防止「关 RLS + 多租户凭据」形成越权路径）。</li>
 *   <li>STRICT：委托 {@link TenantRlsVerifier} 全项校验（三角色 / RLS 覆盖 /
 *       policy 语义 / 无 GUC 0 行）。</li>
 * </ul>
 */
public final class TenantModeGuard {

    private final JdbcTemplate jdbc;
    private final TenantRlsVerifier rlsVerifier;
    private final ObjectProvider<EntityManagerFactory> entityManagerFactoryProvider;
    private final boolean requireWrappedDataSource;

    /** 生产装配：verifier 用默认 JDBC 实现。 */
    public TenantModeGuard(JdbcTemplate jdbc) {
        this(jdbc, new TenantRlsVerifier.JdbcTenantRlsVerifier(jdbc));
    }

    /** 测试 / 替身注入构造。 */
    public TenantModeGuard(JdbcTemplate jdbc, TenantRlsVerifier rlsVerifier) {
        this(jdbc, rlsVerifier, null, false);
    }

    /**
     * 生产装配构造器：STRICT 模式强制校验 JDBC（及可选 JPA）DataSource 已被
     * {@link TenantGucDataSource} 包装；旧 1/2 参构造器保持测试替身兼容。
     */
    public TenantModeGuard(JdbcTemplate jdbc, TenantRlsVerifier rlsVerifier,
                           ObjectProvider<EntityManagerFactory> entityManagerFactoryProvider,
                           boolean requireWrappedDataSource) {
        this.jdbc = jdbc;
        this.rlsVerifier = rlsVerifier;
        this.entityManagerFactoryProvider = entityManagerFactoryProvider;
        this.requireWrappedDataSource = requireWrappedDataSource;
    }

    /**
     * 按模式执行启动校验；失败抛 {@link IllegalStateException} 并拒绝启动。
     *
     * @param mode 当前租户运行模式
     */
    public void verify(TenantMode mode) {
        if (mode == TenantMode.STRICT) {
            if (requireWrappedDataSource) {
                verifyDataSourceWrapped();
            }
            rlsVerifier.verify();
            return;
        }
        verifySingleModeCredentials();
    }

    /**
     * 启动期 fail-closed 断言：JdbcTemplate 与 JPA EntityManagerFactory 使用的
     * DataSource 必须全部经过 {@link TenantGucDataSource} 包装，否则 STRICT 模式
     * 的 app 角色不会绑定 {@code app.current_tenant_id}，FORCE RLS 将静默返回 0 行。
     */
    private void verifyDataSourceWrapped() {
        DataSource jdbcDataSource = jdbc.getDataSource();
        assertWrapped("JdbcTemplate", jdbcDataSource);
        if (entityManagerFactoryProvider == null) {
            return;
        }
        EntityManagerFactory emf = entityManagerFactoryProvider.getIfAvailable();
        if (emf == null) {
            return;
        }
        try {
            if (emf.unwrap(DataSource.class) != null) {
                assertWrapped("EntityManagerFactory", emf.unwrap(DataSource.class));
            }
        } catch (RuntimeException ignored) {
            // Hibernate 可在无 DataSource 暴露的轻量切片中启动；此时没有 JPA 池可校验。
        }
    }

    private static void assertWrapped(String owner, DataSource dataSource) {
        if (dataSource == null) {
            throw new IllegalStateException(
                    "STRICT 模式拒绝启动：" + owner + " 没有 DataSource；"
                            + "无法保证 app.current_tenant_id 绑定");
        }
        boolean wrapped = dataSource instanceof TenantGucDataSource;
        if (!wrapped) {
            try {
                wrapped = dataSource.isWrapperFor(TenantGucDataSource.class);
            } catch (SQLException e) {
                wrapped = false;
            }
        }
        if (!wrapped) {
            throw new IllegalStateException(
                    "STRICT 模式拒绝启动：" + owner + " 的 DataSource 未被 TenantGucDataSource 包装（"
                            + dataSource.getClass().getName() + "）；"
                            + "app 角色下 FORCE RLS 会因缺少 app.current_tenant_id 静默返回 0 行");
        }
    }

    private void verifySingleModeCredentials() {
        long keyCount = countNonDefault("rag_api_key");
        long principalCount = countNonDefault("rag_api_principal");
        if (keyCount > 0 || principalCount > 0) {
            throw new IllegalStateException(
                    "SINGLE 模式拒绝启动：rag_api_key 存在 " + keyCount + " 条、"
                            + "rag_api_principal 存在 " + principalCount + " 条非 default 凭据。"
                            + "回退前须将这些凭据清理为 tenant_id='default'，或切回 STRICT 模式；"
                            + "严禁在关闭 RLS 的同时保留多租户凭据。");
        }
    }

    private long countNonDefault(String table) {
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM " + table + " WHERE tenant_id <> 'default'", Long.class);
        return count == null ? 0 : count;
    }
}
