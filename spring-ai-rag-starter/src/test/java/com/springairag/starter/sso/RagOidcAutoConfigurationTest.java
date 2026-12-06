package com.springairag.starter.sso;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.config.RagProperties;
import com.springairag.core.entity.ApiKeyRole;
import com.springairag.core.security.AuthenticatedApiPrincipal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@DisplayName("RagOidcAutoConfiguration：默认关闭零副作用，开启后按需装配")
class RagOidcAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RagOidcAutoConfiguration.class))
            .withBean(RagProperties.class, RagProperties::new)
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withBean(JdbcTemplate.class, () -> new JdbcTemplate(mock(DataSource.class)));

    @Test
    @DisplayName("默认关闭：不注册任何 OIDC bean")
    void disabledByDefault() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(RagOidcProperties.class);
            assertThat(context).doesNotHaveBean(RagOidcClient.class);
            assertThat(context).doesNotHaveBean(RagOidcSsoService.class);
            assertThat(context).doesNotHaveBean(RagOidcSsoController.class);
            assertThat(context).doesNotHaveBean(OidcSessionAuthFilter.class);
            assertThat(context).doesNotHaveBean(OidcSessionTenantResolver.class);
        });
    }

    @Test
    @DisplayName("开启后注册 BFF bean，组合 resolver 仍保留既有凭据回退")
    void enabledRegistersBeans() {
        runner.withPropertyValues(
                "rag.tenant.mode=STRICT",
                "rag.sso.oidc.enabled=true",
                "rag.sso.oidc.issuer-uri=https://idp.example.com",
                "rag.sso.oidc.client-id=rag-client",
                "rag.sso.oidc.client-secret=secret",
                "rag.sso.oidc.redirect-uri=https://app.example.com/api/sso/callback")
                .run(context -> {
                    assertThat(context).hasSingleBean(RagOidcClient.class);
                    assertThat(context).hasSingleBean(RagOidcSsoService.class);
                    assertThat(context).hasSingleBean(RagOidcSsoController.class);
                    OidcSessionTenantResolver resolver =
                            context.getBean(OidcSessionTenantResolver.class);
                    AuthenticatedApiPrincipal apiPrincipal = new AuthenticatedApiPrincipal(
                            "p", "c", 1, "DATABASE_API_KEY", ApiKeyRole.NORMAL, "*",
                            LocalDateTime.now().plusHours(1), 1, 60,
                            List.of(), "tenant-api", "ACTIVE");
                    assertThat(resolver.resolveTenantId(apiPrincipal))
                            .isEqualTo(Optional.of("tenant-api"));
                });
    }

    @Test
    @DisplayName("开启但必填项缺失时启动失败（fail-fast）")
    void enabledWithoutConfigurationFails() {
        runner.withPropertyValues("rag.sso.oidc.enabled=true")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("组件扫描 starter.sso 且默认关闭时，不加载 Controller 且启动不失败")
    void componentScanDisabledDoesNotInstantiateControllers() {
        runner.withUserConfiguration(SsoComponentScanConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(RagOidcProperties.class);
                    assertThat(context).doesNotHaveBean(RagOidcSsoController.class);
                    assertThat(context).doesNotHaveBean(RagMcpOAuthProtectedResourceController.class);
                });
    }

    @org.springframework.context.annotation.Configuration
    @org.springframework.context.annotation.ComponentScan(basePackageClasses = RagOidcSsoController.class)
    static class SsoComponentScanConfig {
    }
}
