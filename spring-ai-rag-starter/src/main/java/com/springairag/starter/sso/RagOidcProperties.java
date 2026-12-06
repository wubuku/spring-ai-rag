package com.springairag.starter.sso;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 宿主层标准 OIDC 1.0 BFF 配置（默认关闭，开启后才装配任何 bean）。
 *
 * <p>前缀 {@code rag.sso.oidc}；所有字段都可由 Spring Boot 绑定。
 * 签名密钥优先取 {@code state-signing-secret}，未配置时回退 {@code client-secret}，
 * 两者都为空才在进程启动时生成随机密钥（重启后旧的登录 state cookie 失效）。</p>
 */
@ConfigurationProperties(prefix = "rag.sso.oidc")
public class RagOidcProperties {

    /** 是否启用宿主层 OIDC SSO。默认 false：零副作用、零新增 bean。 */
    private boolean enabled = false;

    /** IdP issuer 标识，必须与 discovery / id_token 的 iss 完全一致。 */
    private String issuerUri = "";

    private String clientId = "";

    /** 机密客户端密钥；公开客户端可留空（仍需 state-signing-secret）。 */
    private String clientSecret = "";

    /** OAuth2 回调地址（必须与 IdP 注册值逐字一致）。 */
    private String redirectUri = "";

    /** 登录完成后的前端跳转地址。 */
    private String postLoginRedirect = "/";

    /** HttpOnly 会话 Cookie 名。 */
    private String sessionCookieName = "rag_session";

    /** 会话空闲分钟数（滑动过期）。 */
    private int sessionIdleMinutes = 30;

    /** 会话绝对有效期小时数（不可被滑动刷新突破）。 */
    private int sessionAbsoluteHours = 8;

    /** 未绑定主体是否允许用已验证邮箱自动链接到默认租户（仅 SINGLE 模式生效）。 */
    private boolean autoLinkVerifiedEmail = false;

    /** discovery 文档缓存分钟数。 */
    private long discoveryCacheMinutes = 60;

    /** 登录 state cookie 最大年龄分钟数。 */
    private long stateMaxAgeMinutes = 10;

    /** 未知 kid 的 JWKS 冷却刷新秒数（防 DoS：未知 kid 高频刷新会拖垮 IdP）。 */
    private long unknownKidCooldownSeconds = 30;

    /** state cookie 的 HMAC 签名密钥；留空回退 client-secret。 */
    private String stateSigningSecret = "";

    /** 会话 Cookie 是否带 Secure 属性（HTTPS 部署设为 true）。 */
    private boolean cookieSecure = false;

    /** OIDC 上游 HTTP 调用超时秒数。 */
    private int httpTimeoutSeconds = 10;

    /** MCP OAuth audience/resource 显式 URI；为空时按请求 origin + /mcp 推导。 */
    private String mcpResourceUri = "";

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getIssuerUri() { return issuerUri; }
    public void setIssuerUri(String issuerUri) { this.issuerUri = trim(issuerUri); }

    public String getClientId() { return clientId; }
    public void setClientId(String clientId) { this.clientId = trim(clientId); }

    public String getClientSecret() { return clientSecret; }
    public void setClientSecret(String clientSecret) { this.clientSecret = trim(clientSecret); }

    public String getRedirectUri() { return redirectUri; }
    public void setRedirectUri(String redirectUri) { this.redirectUri = trim(redirectUri); }

    public String getPostLoginRedirect() { return postLoginRedirect; }
    public void setPostLoginRedirect(String postLoginRedirect) {
        this.postLoginRedirect = postLoginRedirect == null || postLoginRedirect.isBlank()
                ? "/" : postLoginRedirect.trim();
    }

    public String getSessionCookieName() { return sessionCookieName; }
    public void setSessionCookieName(String sessionCookieName) {
        if (sessionCookieName == null || sessionCookieName.isBlank()) {
            throw new IllegalArgumentException("session-cookie-name must not be blank");
        }
        this.sessionCookieName = sessionCookieName.trim();
    }

    public int getSessionIdleMinutes() { return sessionIdleMinutes; }
    public void setSessionIdleMinutes(int sessionIdleMinutes) {
        if (sessionIdleMinutes <= 0) {
            throw new IllegalArgumentException("session-idle-minutes must be positive");
        }
        this.sessionIdleMinutes = sessionIdleMinutes;
    }

    public int getSessionAbsoluteHours() { return sessionAbsoluteHours; }
    public void setSessionAbsoluteHours(int sessionAbsoluteHours) {
        if (sessionAbsoluteHours <= 0) {
            throw new IllegalArgumentException("session-absolute-hours must be positive");
        }
        this.sessionAbsoluteHours = sessionAbsoluteHours;
    }

    public boolean isAutoLinkVerifiedEmail() { return autoLinkVerifiedEmail; }
    public void setAutoLinkVerifiedEmail(boolean autoLinkVerifiedEmail) {
        this.autoLinkVerifiedEmail = autoLinkVerifiedEmail;
    }

    public long getDiscoveryCacheMinutes() { return discoveryCacheMinutes; }
    public void setDiscoveryCacheMinutes(long discoveryCacheMinutes) {
        if (discoveryCacheMinutes <= 0) {
            throw new IllegalArgumentException("discovery-cache-minutes must be positive");
        }
        this.discoveryCacheMinutes = discoveryCacheMinutes;
    }

    public long getStateMaxAgeMinutes() { return stateMaxAgeMinutes; }
    public void setStateMaxAgeMinutes(long stateMaxAgeMinutes) {
        if (stateMaxAgeMinutes <= 0) {
            throw new IllegalArgumentException("state-max-age-minutes must be positive");
        }
        this.stateMaxAgeMinutes = stateMaxAgeMinutes;
    }

    public long getUnknownKidCooldownSeconds() { return unknownKidCooldownSeconds; }
    public void setUnknownKidCooldownSeconds(long unknownKidCooldownSeconds) {
        if (unknownKidCooldownSeconds <= 0) {
            throw new IllegalArgumentException("unknown-kid-cooldown-seconds must be positive");
        }
        this.unknownKidCooldownSeconds = unknownKidCooldownSeconds;
    }

    public String getStateSigningSecret() { return stateSigningSecret; }
    public void setStateSigningSecret(String stateSigningSecret) {
        this.stateSigningSecret = trim(stateSigningSecret);
    }

    public boolean isCookieSecure() { return cookieSecure; }
    public void setCookieSecure(boolean cookieSecure) { this.cookieSecure = cookieSecure; }

    public int getHttpTimeoutSeconds() { return httpTimeoutSeconds; }
    public void setHttpTimeoutSeconds(int httpTimeoutSeconds) {
        if (httpTimeoutSeconds <= 0) {
            throw new IllegalArgumentException("http-timeout-seconds must be positive");
        }
        this.httpTimeoutSeconds = httpTimeoutSeconds;
    }

    public String getMcpResourceUri() { return mcpResourceUri; }
    public void setMcpResourceUri(String mcpResourceUri) {
        this.mcpResourceUri = trim(mcpResourceUri);
    }

    /** 启用时校验必填项；默认关闭时无需任何配置即可启动。 */
    public void validate() {
        if (!enabled) {
            return;
        }
        require(issuerUri, "rag.sso.oidc.issuer-uri");
        require(clientId, "rag.sso.oidc.client-id");
        require(redirectUri, "rag.sso.oidc.redirect-uri");
        if (clientSecret.isBlank() && stateSigningSecret.isBlank()) {
            throw new IllegalArgumentException(
                    "rag.sso.oidc.state-signing-secret 或 client-secret 至少需要配置一个");
        }
    }

    private static void require(String value, String key) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must not be blank");
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}
