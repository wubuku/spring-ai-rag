package com.springairag.starter.sso;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("零依赖 OIDC Client：Discovery / PKCE / RSA JWKS / Back-Channel Logout")
class RagOidcClientTest {

    private static final String ISSUER = "https://idp.example.com";
    private static final String CLIENT_ID = "rag-client";

    private final ObjectMapper mapper = new ObjectMapper();
    private RagOidcProperties properties;
    private FakeFetcher fetcher;
    private RagOidcClient client;
    private KeyPair keyPair;

    @BeforeEach
    void setUp() throws Exception {
        properties = new RagOidcProperties();
        properties.setEnabled(true);
        properties.setIssuerUri(ISSUER);
        properties.setClientId(CLIENT_ID);
        properties.setClientSecret("s3cret");
        properties.setRedirectUri("https://app.example.com/api/sso/callback");

        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keyPair = generator.generateKeyPair();

        fetcher = new FakeFetcher();
        fetcher.discoveryJson = mapper.writeValueAsString(Map.of(
                "issuer", ISSUER,
                "authorization_endpoint", ISSUER + "/authorize",
                "token_endpoint", ISSUER + "/token",
                "jwks_uri", ISSUER + "/jwks",
                "end_session_endpoint", ISSUER + "/logout"));
        fetcher.jwksJson = jwks("k1", (RSAPublicKey) keyPair.getPublic());
        fetcher.tokenJson = mapper.writeValueAsString(Map.of(
                "access_token", "access", "id_token", "unused"));
        client = new RagOidcClient(properties, mapper, fetcher);
    }

    @Test
    @DisplayName("Discovery 只拉取一次；授权 URL 带 S256 PKCE 与 state/nonce")
    void discoveryIsCachedAndAuthorizationUrlContainsPkce() {
        client.discovery();
        client.discovery();
        assertEquals(1, fetcher.discoveryGets);

        String url = client.authorizationUrl("state123", "nonce456", "challenge789");
        assertTrue(url.startsWith(ISSUER + "/authorize?"));
        assertTrue(url.contains("response_type=code"));
        assertTrue(url.contains("client_id=rag-client"));
        assertTrue(url.contains("code_challenge=challenge789"));
        assertTrue(url.contains("code_challenge_method=S256"));
        assertTrue(url.contains("state=state123"));
        assertTrue(url.contains("nonce=nonce456"));
        assertTrue(url.contains("redirect_uri="));
    }

    @Test
    @DisplayName("token 端点收到 code_verifier 与 client_secret")
    void tokenExchangeSendsPkceVerifier() {
        RagOidcClient.TokenResponse response = client.exchangeCode("code123", "verifier123");
        assertEquals("unused", response.idToken());
        assertEquals(1, fetcher.postBodies.size());
        String form = fetcher.postBodies.get(0);
        assertTrue(form.contains("grant_type=authorization_code"));
        assertTrue(form.contains("code=code123"));
        assertTrue(form.contains("code_verifier=verifier123"));
        assertTrue(form.contains("client_secret=s3cret"));
    }

    @Test
    @DisplayName("id_token RSA 验签 + iss/aud/exp + nonce 严格校验")
    void verifiesIdTokenClaims() throws Exception {
        String token = sign(keyPair.getPrivate(), "k1", idClaims("nonce456"));
        JsonNode claims = client.verifyIdToken(token, "nonce456");
        assertEquals("user-1", claims.get("sub").asText());

        RagOidcClient.OidcProtocolException badNonce = assertThrows(
                RagOidcClient.OidcProtocolException.class,
                () -> client.verifyIdToken(token, "other-nonce"));
        assertEquals("invalid_nonce", badNonce.errorCode());

        Map<String, Object> wrongIssuer = new LinkedHashMap<>(idClaims("nonce456"));
        wrongIssuer.put("iss", "https://evil.example.com");
        RagOidcClient.OidcProtocolException badIssuer = assertThrows(
                RagOidcClient.OidcProtocolException.class,
                () -> client.verifyIdToken(sign(keyPair.getPrivate(), "k1", wrongIssuer), "nonce456"));
        assertEquals("invalid_issuer", badIssuer.errorCode());

        Map<String, Object> wrongAud = new LinkedHashMap<>(idClaims("nonce456"));
        wrongAud.put("aud", List.of("other-client"));
        RagOidcClient.OidcProtocolException badAud = assertThrows(
                RagOidcClient.OidcProtocolException.class,
                () -> client.verifyIdToken(sign(keyPair.getPrivate(), "k1", wrongAud), "nonce456"));
        assertEquals("invalid_audience", badAud.errorCode());
    }

    @Test
    @DisplayName("未知 kid 触发 JWKS 刷新；30 秒冷却期内不再刷新；新 key 可验签")
    void unknownKidRefreshesWithCooldown() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair rotatedKey = generator.generateKeyPair();
        String token = sign(rotatedKey.getPrivate(), "k2", idClaims("nonce456"));

        // JWKS 中还没有 k2：刷新后仍找不到 → unknown_kid。
        RagOidcClient.OidcProtocolException unknown = assertThrows(
                RagOidcClient.OidcProtocolException.class,
                () -> client.verifyIdToken(token, "nonce456"));
        assertEquals("unknown_kid", unknown.errorCode());
        int jwksGetsAfterRefresh = fetcher.jwksGets;
        assertTrue(jwksGetsAfterRefresh >= 1);

        // 冷却期内第二次未知 kid：连 JWKS 都不再拉取。
        RagOidcClient.OidcProtocolException cooldown = assertThrows(
                RagOidcClient.OidcProtocolException.class,
                () -> client.verifyIdToken(token, "nonce456"));
        assertEquals("unknown_kid_cooldown", cooldown.errorCode());
        assertEquals(jwksGetsAfterRefresh, fetcher.jwksGets);

        // IdP 发布新 key 后，新客户端（无冷却记录）能验签成功。
        fetcher.jwksJson = jwks("k1", (RSAPublicKey) keyPair.getPublic())
                .replace("]}", "," + jwk("k2", (RSAPublicKey) rotatedKey.getPublic()) + "]}");
        RagOidcClient freshClient = new RagOidcClient(properties, mapper, fetcher);
        assertEquals("user-1",
                freshClient.verifyIdToken(token, "nonce456").get("sub").asText());
    }

    @Test
    @DisplayName("logout_token：验签+events 必填+禁 nonce+jti/sid 必需")
    void verifiesLogoutTokenStrictly() throws Exception {
        String valid = sign(keyPair.getPrivate(), "k1", logoutClaims());
        assertEquals("user-1", client.verifyLogoutToken(valid).get("sub").asText());

        Map<String, Object> withNonce = logoutClaims();
        withNonce.put("nonce", "must-not-be-here");
        assertEquals("nonce_forbidden", assertThrows(RagOidcClient.OidcProtocolException.class,
                () -> client.verifyLogoutToken(sign(keyPair.getPrivate(), "k1", withNonce)))
                .errorCode());

        Map<String, Object> noEvents = logoutClaims();
        noEvents.remove("events");
        assertEquals("invalid_events", assertThrows(RagOidcClient.OidcProtocolException.class,
                () -> client.verifyLogoutToken(sign(keyPair.getPrivate(), "k1", noEvents)))
                .errorCode());

        Map<String, Object> noJti = logoutClaims();
        noJti.remove("jti");
        assertEquals("missing_jti", assertThrows(RagOidcClient.OidcProtocolException.class,
                () -> client.verifyLogoutToken(sign(keyPair.getPrivate(), "k1", noJti)))
                .errorCode());

        String tampered = valid.substring(0, valid.length() - 2) + "xx";
        assertThrows(RagOidcClient.OidcProtocolException.class,
                () -> client.verifyLogoutToken(tampered));
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Object> idClaims(String nonce) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", ISSUER);
        claims.put("aud", List.of(CLIENT_ID));
        claims.put("sub", "user-1");
        claims.put("sid", "sid-1");
        claims.put("nonce", nonce);
        claims.put("iat", Instant.now().getEpochSecond());
        claims.put("exp", Instant.now().getEpochSecond() + 300);
        return claims;
    }

    private static Map<String, Object> logoutClaims() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", ISSUER);
        claims.put("aud", CLIENT_ID);
        claims.put("sub", "user-1");
        claims.put("sid", "sid-1");
        claims.put("jti", "jti-1");
        claims.put("iat", Instant.now().getEpochSecond());
        claims.put("exp", Instant.now().getEpochSecond() + 300);
        claims.put("events", Map.of(RagOidcClient.BACKCHANNEL_LOGOUT_EVENT, Map.of()));
        return claims;
    }

    private String sign(java.security.PrivateKey privateKey, String kid, Map<String, Object> claims)
            throws Exception {
        String header = mapper.writeValueAsString(Map.of(
                "alg", "RS256", "typ", "JWT", "kid", kid));
        String payload = mapper.writeValueAsString(claims);
        String signingInput = b64(header.getBytes(StandardCharsets.UTF_8)) + "."
                + b64(payload.getBytes(StandardCharsets.UTF_8));
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(privateKey);
        signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signingInput + "." + b64(signature.sign());
    }

    private static String jwks(String kid, RSAPublicKey key) throws Exception {
        return "{\"keys\":[" + jwk(kid, key) + "]}";
    }

    private static String jwk(String kid, RSAPublicKey key) {
        return "{\"kty\":\"RSA\",\"use\":\"sig\",\"kid\":\"" + kid + "\",\"n\":\""
                + b64(unsigned(key.getModulus().toByteArray())) + "\",\"e\":\""
                + b64(unsigned(key.getPublicExponent().toByteArray())) + "\"}";
    }

    private static byte[] unsigned(byte[] bytes) {
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] trimmed = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return bytes;
    }

    private static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static final class FakeFetcher implements RagOidcClient.HttpFetcher {
        private String discoveryJson;
        private String jwksJson;
        private String tokenJson;
        private int discoveryGets;
        private int jwksGets;
        private final List<String> postBodies = new ArrayList<>();

        @Override
        public String get(URI uri) throws IOException {
            String url = uri.toString();
            if (url.contains(".well-known")) {
                discoveryGets++;
                return discoveryJson;
            }
            if (url.contains("jwks")) {
                jwksGets++;
                return jwksJson;
            }
            throw new IOException("unexpected GET " + url);
        }

        @Override
        public String postForm(URI uri, Map<String, String> form) throws IOException {
            StringBuilder body = new StringBuilder();
            form.forEach((key, value) -> body.append(body.length() > 0 ? "&" : "")
                    .append(key).append('=').append(value));
            postBodies.add(body.toString());
            return tokenJson;
        }
    }
}
