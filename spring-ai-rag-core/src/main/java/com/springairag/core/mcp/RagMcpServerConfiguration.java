package com.springairag.core.mcp;

import com.springairag.core.service.ApiKeyManagementService;
import com.springairag.core.tenant.TenantMode;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

/**
 * Streamable HTTP MCP Server 装配。
 *
 * <p>放在 core（可运行应用所在模块），确保 `spring-boot:run -pl spring-ai-rag-core`
 * 的真实服务也能装配；starter 通过依赖 core 自动获得同一装配。</p>
 *
 * <p>默认关闭；开启后只注册服务端挑选的只读工具。显式关闭 Spring AI 的
 * tool-callback-converter（见 application.yml），避免 chat 侧 ToolCallback 被自动暴露。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "rag.mcp", name = "enabled", havingValue = "true")
public class RagMcpServerConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "mcpTenantAuthFilterRegistration")
    public FilterRegistrationBean<McpTenantAuthFilter> mcpTenantAuthFilterRegistration(
            ApiKeyManagementService apiKeyManagementService,
            @Value("${rag.tenant.mode:SINGLE}") TenantMode tenantMode,
            @Value("${rag.mcp.max-token-ttl:15m}") Duration maxTokenTtl,
            ObjectProvider<McpOAuthBearerAuthenticator> oauthAuthenticators) {
        McpTenantAuthFilter filter = new McpTenantAuthFilter(
                apiKeyManagementService, tenantMode, maxTokenTtl,
                oauthAuthenticators.getIfAvailable());
        FilterRegistrationBean<McpTenantAuthFilter> registration =
                new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns(McpTenantAuthFilter.MCP_PATH, "/mcp/*");
        // 独立端点：必须在任何 MVC handler 之前完成逐次鉴权与租户绑定。
        registration.setOrder(-6);
        return registration;
    }

    @Bean
    @ConditionalOnMissingBean(name = "ragMcpToolSpecifications")
    public List<McpServerFeatures.SyncToolSpecification> ragMcpToolSpecifications(
            RagMcpTools tools) {
        return List.copyOf(tools.specifications());
    }

    /**
     * STATELESS 协议下 Spring AI 注入的是 stateless 规格列表；1:1 包装同一批工具，
     * 保证 STREAMABLE 与 STATELESS 两种传输都能发现同样的只读工具。
     */
    @Bean
    @ConditionalOnMissingBean(name = "ragMcpStatelessToolSpecifications")
    public List<McpStatelessServerFeatures.SyncToolSpecification>
    ragMcpStatelessToolSpecifications(RagMcpTools tools) {
        return tools.specifications().stream()
                .map(specification -> new McpStatelessServerFeatures.SyncToolSpecification(
                        specification.tool(),
                        (context, request) -> specification.call().apply(null, request.arguments())))
                .toList();
    }
}
