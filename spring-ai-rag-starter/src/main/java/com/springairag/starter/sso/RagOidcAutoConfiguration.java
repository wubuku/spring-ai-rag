package com.springairag.starter.sso;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.config.RagProperties;
import com.springairag.core.tenant.PrincipalTenantResolver;
import com.springairag.core.tenant.SingleTenantResolver;
import com.springairag.core.tenant.TenantMode;
import com.springairag.core.tenant.TenantResolver;
import com.springairag.starter.GeneralRagAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 宿主层 OIDC SSO 自动装配：仅在 {@code rag.sso.oidc.enabled=true} 时注册任何 bean。
 *
 * <p>默认关闭时本自动配置整类跳过，既有 TenantResolver / Filter / Controller 装配与
 * API / MCP 凭据链路完全不变。开启时覆盖核心的默认 resolver，但以组合委托方式
 * 保留 STRICT PrincipalTenantResolver 或 SINGLE SingleTenantResolver 作为回退。</p>
 */
@AutoConfiguration(before = GeneralRagAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "rag.sso.oidc", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(RagOidcProperties.class)
public class RagOidcAutoConfiguration {

    @Bean
    @Primary
    @ConditionalOnMissingBean(OidcSessionTenantResolver.class)
    public OidcSessionTenantResolver oidcSessionTenantResolver(
            RagOidcProperties properties, RagProperties ragProperties) {
        properties.validate();
        boolean strict = ragProperties.getTenant().getMode() == TenantMode.STRICT;
        TenantResolver delegate = strict
                ? new PrincipalTenantResolver() : new SingleTenantResolver();
        return new OidcSessionTenantResolver(delegate, strict);
    }

    @Bean
    @ConditionalOnMissingBean(RagOidcClient.class)
    public RagOidcClient ragOidcClient(RagOidcProperties properties, ObjectMapper objectMapper) {
        return new RagOidcClient(properties, objectMapper);
    }

    @Bean
    @ConditionalOnMissingBean(RagOidcSsoService.class)
    public RagOidcSsoService ragOidcSsoService(RagOidcProperties properties,
                                              RagOidcClient client,
                                              JdbcTemplate jdbcTemplate,
                                              ObjectMapper objectMapper,
                                              RagProperties ragProperties) {
        return new RagOidcSsoService(properties, client, jdbcTemplate, objectMapper,
                ragProperties.getTenant().getMode());
    }

    @Bean
    @ConditionalOnMissingBean(RagOidcSsoController.class)
    public RagOidcSsoController ragOidcSsoController(RagOidcProperties properties,
                                                    RagOidcSsoService service) {
        return new RagOidcSsoController(properties, service);
    }

    @Bean
    @ConditionalOnMissingBean(RagOidcMcpBearerAuthenticator.class)
    public RagOidcMcpBearerAuthenticator ragOidcMcpBearerAuthenticator(
            RagOidcProperties properties, RagOidcClient client, RagOidcSsoService service) {
        return new RagOidcMcpBearerAuthenticator(properties, client, service);
    }

    @Bean
    @ConditionalOnMissingBean(RagMcpOAuthProtectedResourceController.class)
    public RagMcpOAuthProtectedResourceController ragMcpOAuthProtectedResourceController(
            RagOidcProperties properties) {
        return new RagMcpOAuthProtectedResourceController(properties);
    }

    @Bean
    @ConditionalOnMissingBean(name = "oidcSessionAuthFilterRegistration")
    public FilterRegistrationBean<OidcSessionAuthFilter> oidcSessionAuthFilterRegistration(
            RagOidcProperties properties, RagOidcSsoService service,
            ObjectMapper objectMapper) {
        FilterRegistrationBean<OidcSessionAuthFilter> registration =
                new FilterRegistrationBean<>(
                        new OidcSessionAuthFilter(properties, service, objectMapper));
        registration.addUrlPatterns("/api/*", "/v1/*");
        // 必须早于 ApiKeyAuthFilter(-10)，让合法浏览器会话免于 API Key 要求。
        registration.setOrder(OidcSessionAuthFilter.ORDER);
        return registration;
    }
}
