package com.springairag.starter.sso;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("RagOidcProperties 默认值与启用校验")
class RagOidcPropertiesTest {

    @Test
    @DisplayName("默认关闭且默认值符合规划")
    void defaultsAreSafe() {
        RagOidcProperties properties = new RagOidcProperties();
        assertFalse(properties.isEnabled());
        assertEquals("rag_session", properties.getSessionCookieName());
        assertEquals(30, properties.getSessionIdleMinutes());
        assertEquals(8, properties.getSessionAbsoluteHours());
        assertFalse(properties.isAutoLinkVerifiedEmail());
        assertEquals(30, properties.getUnknownKidCooldownSeconds());
        assertEquals("/", properties.getPostLoginRedirect());
        // 关闭时无需任何必填配置即可通过校验。
        properties.validate();
    }

    @Test
    @DisplayName("启用后缺少 issuer/client/redirect 时 fail-fast")
    void enabledRequiresMandatoryConfiguration() {
        RagOidcProperties properties = new RagOidcProperties();
        properties.setEnabled(true);
        assertThrows(IllegalArgumentException.class, properties::validate);

        properties.setIssuerUri("https://idp.example.com");
        properties.setClientId("rag-client");
        properties.setRedirectUri("https://app.example.com/api/sso/callback");
        assertThrows(IllegalArgumentException.class, properties::validate,
                "缺少签名密钥时必须拒绝启动");

        properties.setClientSecret("secret");
        properties.validate();
    }

    @Test
    @DisplayName("非法时间/名称配置被拒绝")
    void invalidValuesAreRejected() {
        RagOidcProperties properties = new RagOidcProperties();
        assertThrows(IllegalArgumentException.class,
                () -> properties.setSessionIdleMinutes(0));
        assertThrows(IllegalArgumentException.class,
                () -> properties.setSessionAbsoluteHours(0));
        assertThrows(IllegalArgumentException.class,
                () -> properties.setSessionCookieName(" "));
        assertThrows(IllegalArgumentException.class,
                () -> properties.setUnknownKidCooldownSeconds(0));
        assertTrue(properties.getSessionCookieName().equals("rag_session"));
    }
}
