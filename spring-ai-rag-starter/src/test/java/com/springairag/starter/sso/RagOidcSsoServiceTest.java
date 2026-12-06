package com.springairag.starter.sso;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.tenant.TenantMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("RagOidcSsoService：绑定、会话、CSRF、Back-Channel Logout")
class RagOidcSsoServiceTest {

    private static final String ISSUER = "https://idp.example.com";

    private final ObjectMapper mapper = new ObjectMapper();

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private RagOidcClient client;

    private RagOidcProperties properties;
    private RagOidcSsoService service;

    @BeforeEach
    void setUp() {
        properties = new RagOidcProperties();
        properties.setEnabled(true);
        properties.setIssuerUri(ISSUER);
        properties.setClientId("rag-client");
        properties.setClientSecret("client-secret");
        properties.setRedirectUri("https://app.example.com/api/sso/callback");
        service = new RagOidcSsoService(properties, client, jdbcTemplate, mapper,
                TenantMode.STRICT);
    }

    @Test
    @DisplayName("login 生成签名 state cookie 与 PKCE S256 授权 URL")
    void loginCreatesSignedStateCookie() throws Exception {
        when(client.authorizationUrl(any(), any(), any()))
                .thenReturn("https://idp.example.com/authorize?code_challenge_method=S256");
        RagOidcSsoService.LoginRedirect redirect = service.beginLogin();
        assertTrue(redirect.authorizationUrl().contains("code_challenge_method=S256"));
        String[] parts = redirect.stateCookieValue().split("\\.");
        assertEquals(2, parts.length);
        JsonNode state = mapper.readTree(Base64.getUrlDecoder().decode(parts[0]));
        assertTrue(state.get("s").asText().length() >= 32);
        assertTrue(state.has("n"));
        assertTrue(state.has("v"));
        assertTrue(state.has("t"));

        String tampered = redirect.stateCookieValue().substring(0, parts[0].length())
                + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        RagOidcSsoService.SsoException error = assertThrows(
                RagOidcSsoService.SsoException.class,
                () -> service.handleCallback("code", tampered, null));
        assertEquals("invalid_state", error.errorCode());
    }

    @Test
    @DisplayName("STRICT 未绑定主体返回 403 OIDC_IDENTITY_UNBOUND")
    void unboundIdentityFailsClosed() throws Exception {
        String cookie = service.beginLogin().stateCookieValue();
        JsonNode state = mapper.readTree(Base64.getUrlDecoder().decode(
                cookie.substring(0, cookie.indexOf('.'))));
        String nonce = state.get("n").asText();
        String verifier = state.get("v").asText();

        when(client.exchangeCode("code", verifier)).thenReturn(
                new RagOidcClient.TokenResponse("id-token", "access-token"));
        when(client.verifyIdToken("id-token", nonce)).thenReturn(claims(Map.of(
                "sub", "user-1", "sid", "sid-1", "email", "user@example.com",
                "email_verified", true)));
        doReturn(List.of()).when(jdbcTemplate).query(
                anyString(), ArgumentMatchers.<RowMapper<Object>>any(),
                ArgumentMatchers.<Object[]>any());

        RagOidcSsoService.SsoException error = assertThrows(
                RagOidcSsoService.SsoException.class,
                () -> service.handleCallback("code", cookie, null));
        assertEquals(403, error.status());
        assertEquals(RagOidcSsoService.UNBOUND_ERROR, error.errorCode());
    }

    @Test
    @DisplayName("回调签发的 CSRF token 必须与写入会话的哈希完全一致")
    void callbackStoresTheSameCsrfTokenItReturns() throws Exception {
        when(client.authorizationUrl(any(), any(), any()))
                .thenReturn("https://idp.example.com/authorize?code_challenge_method=S256");
        String cookie = service.beginLogin().stateCookieValue();
        JsonNode state = mapper.readTree(Base64.getUrlDecoder().decode(
                cookie.substring(0, cookie.indexOf('.'))));
        String nonce = state.get("n").asText();
        String verifier = state.get("v").asText();
        when(client.exchangeCode("code", verifier)).thenReturn(
                new RagOidcClient.TokenResponse("id-token", "access-token"));
        when(client.verifyIdToken("id-token", nonce)).thenReturn(claims(Map.of(
                "sub", "user-1", "sid", "sid-1")));
        doReturn(List.of(new RagOidcSsoService.Binding("default", "NORMAL", "[]")))
                .when(jdbcTemplate).query(
                        anyString(), ArgumentMatchers.<RowMapper<Object>>any(),
                        any(), any());

        final String[] storedHash = new String[1];
        doAnswer(invocation -> {
            Object[] args = invocation.getArguments();
            storedHash[0] = (String) args[8];
            return 1;
        }).when(jdbcTemplate).update(anyString(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any());

        RagOidcSsoService.CallbackResult result = service.handleCallback("code", cookie, null);
        assertEquals(hash(result.csrfToken()), storedHash[0]);
    }

    @Test
    @DisplayName("CSRF 哈希校验：正确 token 通过，伪造/空 token 拒绝")
    void csrfUsesHashComparison() {
        String csrf = "csrf-token-123";
        RagOidcSsoService.SsoSession session = session("hash", "tenant-a", hash(csrf));
        assertTrue(service.csrfMatches(session, csrf));
        assertFalse(service.csrfMatches(session, "wrong"));
        assertFalse(service.csrfMatches(session, null));
    }

    @Test
    @DisplayName("切换租户：未授权租户 403 且不吊销旧会话")
    void switchTenantRejectsUnauthorizedTenant() {
        String csrf = "csrf-token-123";
        RagOidcSsoService.SsoSession session = session("hash", "tenant-a", hash(csrf));
        doReturn(List.of(session), List.of()).when(jdbcTemplate).query(
                anyString(), ArgumentMatchers.<RowMapper<Object>>any(),
                ArgumentMatchers.<Object[]>any());

        RagOidcSsoService.SsoException error = assertThrows(
                RagOidcSsoService.SsoException.class,
                () -> service.switchTenant("session-id", csrf, "tenant-b"));
        assertEquals(403, error.status());
        assertEquals("TENANT_NOT_AUTHORIZED", error.errorCode());
        verify(jdbcTemplate, never()).update(
                org.mockito.ArgumentMatchers.contains("rag_sso_web_sessions"), any(), any());
    }

    @Test
    @DisplayName("Back-Channel Logout：合法 token 撤销会话，重放 jti 返回 400")
    void backchannelLogoutRevokesAndRejectsReplay() throws Exception {
        JsonNode claims = mapper.readTree("{\"iss\":\"" + ISSUER + "\",\"aud\":\"rag-client\","
                + "\"sub\":\"user-1\",\"sid\":\"sid-1\",\"jti\":\"jti-1\","
                + "\"exp\":" + (Instant.now().getEpochSecond() + 300) + "}");
        when(client.verifyLogoutToken("logout-token")).thenReturn(claims);
        doReturn(1).when(jdbcTemplate).update(anyString(), any(), any(), any());
        doReturn(1).when(jdbcTemplate).update(anyString(), any(), any());

        service.handleBackchannelLogout("logout-token");

        doReturn(0).when(jdbcTemplate).update(anyString(), any(), any(), any());
        RagOidcSsoService.SsoException replay = assertThrows(
                RagOidcSsoService.SsoException.class,
                () -> service.handleBackchannelLogout("logout-token"));
        assertEquals("logout_token_replayed", replay.errorCode());
    }

    // ------------------------------------------------------------------ helpers

    private static RagOidcSsoService.SsoSession session(String hash, String tenantId,
                                                        String csrfHash) {
        return new RagOidcSsoService.SsoSession(hash, ISSUER, "user-1", "sid-1",
                tenantId, "NORMAL", "[]", csrfHash,
                Instant.now().plusSeconds(600), Instant.now().plusSeconds(3600));
    }

    private String hash(String value) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode claims(Map<String, Object> extra) {
        Map<String, Object> claims = new java.util.LinkedHashMap<>();
        claims.put("sub", "user-1");
        claims.putAll(extra);
        return mapper.valueToTree(claims);
    }
}
