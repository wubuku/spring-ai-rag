package com.springairag.starter.sso;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 零第三方依赖的标准 OIDC 1.0 Relying Party 客户端。
 *
 * <p>只用 JDK {@link HttpClient}、Jackson 与 JCA RSA：Discovery、Authorization Code + PKCE
 * {@code S256}、RSA JWKS 验签、Back-Channel Logout 1.0 严格验签全部在这里完成。
 * 不引入 Spring Security OAuth2 / Nimbus / JOSE 实现，避免供应链版本分叉。</p>
 *
 * <p>安全约束：未知 {@code kid} 触发 JWKS 刷新，但 30 秒冷却期内只允许刷新一次，
 * 防止攻击者用随机 kid 把 IdP 打穿；验签必须先于任何 claim 使用； logout_token
 * 必须带 {@code events} 且禁止携带 {@code nonce}。</p>
 */
public final class RagOidcClient {

    /** OIDC Back-Channel Logout 1.0 标准事件名。 */
    public static final String BACKCHANNEL_LOGOUT_EVENT =
            "http://schemas.openid.net/event/backchannel-logout";

    /** 时间 claim 允许的时钟偏移（秒）。 */
    private static final long CLOCK_SKEW_SECONDS = 60;

    private final RagOidcProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpFetcher httpFetcher;

    private volatile Discovery discovery;
    private volatile Instant discoveryFetchedAt;
    private volatile Map<String, RSAPublicKey> jwks = Map.of();
    private volatile Instant jwksFetchedAt;

    public RagOidcClient(RagOidcProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, new JdkHttpFetcher(
                Duration.ofSeconds(properties.getHttpTimeoutSeconds())));
    }

    /** 注入 HTTP 夹具用于确定性的单元测试（无网络、无 IdP）。 */
    RagOidcClient(RagOidcProperties properties, ObjectMapper objectMapper, HttpFetcher httpFetcher) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpFetcher = httpFetcher;
    }

    /** 可被测试替换的最小 HTTP 抽象；生产实现只用 JDK HttpClient。 */
    interface HttpFetcher {
        String get(URI uri) throws IOException;

        String postForm(URI uri, Map<String, String> form) throws IOException;
    }

    public record Discovery(String issuer, String authorizationEndpoint, String tokenEndpoint,
                            String jwksUri, String endSessionEndpoint) {
    }

    public record TokenResponse(String idToken, String accessToken) {
    }

    /** 协议级失败，errorCode 直接映射到 HTTP 400 的响应体。 */
    public static final class OidcProtocolException extends RuntimeException {
        private final String errorCode;

        public OidcProtocolException(String errorCode, String message) {
            super(message);
            this.errorCode = errorCode;
        }

        public String errorCode() {
            return errorCode;
        }
    }

    /** 读取并缓存 discovery 文档；issuer 必须与配置完全一致（大小写与尾斜杠归一化后）。 */
    public synchronized Discovery discovery() {
        if (discovery != null
                && Duration.between(discoveryFetchedAt, Instant.now()).toMinutes()
                < properties.getDiscoveryCacheMinutes()) {
            return discovery;
        }
        try {
            URI uri = URI.create(normalizeIssuer(properties.getIssuerUri())
                    + "/.well-known/openid-configuration");
            JsonNode doc = objectMapper.readTree(httpFetcher.get(uri));
            String issuer = text(doc, "issuer");
            String authorizationEndpoint = text(doc, "authorization_endpoint");
            String tokenEndpoint = text(doc, "token_endpoint");
            String jwksUri = text(doc, "jwks_uri");
            if (issuer == null || authorizationEndpoint == null
                    || tokenEndpoint == null || jwksUri == null) {
                throw new OidcProtocolException("invalid_discovery",
                        "OIDC discovery 缺少必填端点");
            }
            if (!normalizeIssuer(issuer).equals(normalizeIssuer(properties.getIssuerUri()))) {
                throw new OidcProtocolException("issuer_mismatch",
                        "OIDC discovery issuer 与配置不一致");
            }
            Discovery loaded = new Discovery(issuer, authorizationEndpoint, tokenEndpoint,
                    jwksUri, text(doc, "end_session_endpoint"));
            discovery = loaded;
            discoveryFetchedAt = Instant.now();
            return loaded;
        } catch (IOException e) {
            throw new OidcProtocolException("discovery_unavailable",
                    "OIDC discovery 读取失败: " + e.getMessage());
        }
    }

    /** 构造 Authorization Endpoint URL（PKCE S256 + state + nonce）。 */
    public String authorizationUrl(String state, String nonce, String codeChallenge) {
        Discovery current = discovery();
        Map<String, String> query = new LinkedHashMap<>();
        query.put("response_type", "code");
        query.put("client_id", properties.getClientId());
        query.put("redirect_uri", properties.getRedirectUri());
        query.put("scope", "openid profile email");
        query.put("state", state);
        query.put("nonce", nonce);
        query.put("code_challenge", codeChallenge);
        query.put("code_challenge_method", "S256");
        StringBuilder url = new StringBuilder(current.authorizationEndpoint());
        url.append(current.authorizationEndpoint().contains("?") ? "&" : "?");
        query.forEach((key, value) -> url.append(encode(key)).append('=')
                .append(encode(value)).append('&'));
        url.setLength(url.length() - 1);
        return url.toString();
    }

    /** 用 authorization code + PKCE verifier 换取 token。 */
    public TokenResponse exchangeCode(String code, String codeVerifier) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", properties.getRedirectUri());
        form.put("client_id", properties.getClientId());
        form.put("code_verifier", codeVerifier);
        if (!properties.getClientSecret().isBlank()) {
            form.put("client_secret", properties.getClientSecret());
        }
        try {
            JsonNode body = objectMapper.readTree(
                    httpFetcher.postForm(URI.create(discovery().tokenEndpoint()), form));
            String idToken = text(body, "id_token");
            if (idToken == null) {
                throw new OidcProtocolException("missing_id_token", "token 响应缺少 id_token");
            }
            return new TokenResponse(idToken, text(body, "access_token"));
        } catch (IOException e) {
            throw new OidcProtocolException("token_exchange_failed",
                    "code 换 token 失败: " + e.getMessage());
        }
    }

    /** 验证 MCP OAuth access token：RSA 签名 + iss/exp + 自定义 aud 白名单。 */
    public JsonNode verifyAccessToken(String accessToken, java.util.Set<String> allowedAudiences) {
        JsonNode claims = verifySignedToken(accessToken);
        validateStandardClaims(claims, allowedAudiences);
        return claims;
    }

    /** 验证 id_token：RSA 签名 + iss/aud/exp + 可选 nonce。 */
    public JsonNode verifyIdToken(String idToken, String expectedNonce) {
        JsonNode claims = verifySignedToken(idToken);
        validateStandardClaims(claims, java.util.Set.of(properties.getClientId()));
        if (expectedNonce != null && !expectedNonce.isBlank()) {
            String nonce = text(claims, "nonce");
            if (nonce == null || !constantEquals(nonce, expectedNonce)) {
                throw new OidcProtocolException("invalid_nonce", "id_token nonce 不匹配");
            }
        }
        return claims;
    }

    /**
     * 验证 Back-Channel Logout 1.0 的 logout_token。
     *
     * <p>规范硬约束：必须有 {@code events} 事件对象；<b>禁止携带 nonce</b>；
     * 必须有 {@code jti} 供防重放；至少要能定位会话（{@code sid} 或 {@code sub}）。</p>
     */
    public JsonNode verifyLogoutToken(String logoutToken) {
        JsonNode claims = verifySignedToken(logoutToken);
        validateStandardClaims(claims, java.util.Set.of(properties.getClientId()));
        JsonNode events = claims.get("events");
        if (events == null || !events.isObject()
                || !events.has(BACKCHANNEL_LOGOUT_EVENT)
                || !events.get(BACKCHANNEL_LOGOUT_EVENT).isObject()) {
            throw new OidcProtocolException("invalid_events",
                    "logout_token 缺少 backchannel-logout events 声明");
        }
        if (claims.hasNonNull("nonce")) {
            throw new OidcProtocolException("nonce_forbidden",
                    "logout_token 禁止携带 nonce 声明");
        }
        String jti = text(claims, "jti");
        if (jti == null || jti.isBlank()) {
            throw new OidcProtocolException("missing_jti", "logout_token 缺少 jti");
        }
        if (text(claims, "sid") == null && text(claims, "sub") == null) {
            throw new OidcProtocolException("missing_session_reference",
                    "logout_token 缺少 sid/sub，无法定位会话");
        }
        return claims;
    }

    // ------------------------------------------------------------------ 验签内部

    private JsonNode verifySignedToken(String compactToken) {
        if (compactToken == null || compactToken.isBlank()) {
            throw new OidcProtocolException("missing_token", "token 为空");
        }
        String[] parts = compactToken.split("\\.", -1);
        if (parts.length != 3) {
            throw new OidcProtocolException("malformed_token", "JWT 必须为三段式");
        }
        try {
            JsonNode header = objectMapper.readTree(base64UrlDecode(parts[0]));
            String alg = text(header, "alg");
            if (!"RS256".equals(alg)) {
                throw new OidcProtocolException("unsupported_alg", "只接受 RS256 签名");
            }
            RSAPublicKey key = resolveKey(text(header, "kid"));
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(key);
            verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!verifier.verify(base64UrlDecode(parts[2]))) {
                throw new OidcProtocolException("invalid_signature", "JWT 签名验证失败");
            }
            return objectMapper.readTree(base64UrlDecode(parts[1]));
        } catch (OidcProtocolException e) {
            throw e;
        } catch (Exception e) {
            throw new OidcProtocolException("invalid_token", "JWT 解析/验签失败: " + e.getMessage());
        }
    }

    private RSAPublicKey resolveKey(String kid) {
        Map<String, RSAPublicKey> snapshot = jwks;
        RSAPublicKey found = lookup(snapshot, kid);
        if (found != null) {
            return found;
        }
        // 未知 kid：冷却期内拒绝刷新，避免随机 kid 把 IdP 打穿。
        Instant last = jwksFetchedAt;
        if (last != null
                && Duration.between(last, Instant.now()).getSeconds()
                < properties.getUnknownKidCooldownSeconds()) {
            throw new OidcProtocolException("unknown_kid_cooldown",
                    "未知 kid 且在 JWKS 刷新冷却期内");
        }
        synchronized (this) {
            refreshJwks();
            found = lookup(jwks, kid);
        }
        if (found == null) {
            throw new OidcProtocolException("unknown_kid", "JWKS 中找不到 kid=" + kid);
        }
        return found;
    }

    private static RSAPublicKey lookup(Map<String, RSAPublicKey> keys, String kid) {
        if (kid != null && !kid.isBlank()) {
            return keys.get(kid);
        }
        return keys.size() == 1 ? keys.values().iterator().next() : null;
    }

    private void refreshJwks() {
        try {
            JsonNode body = objectMapper.readTree(
                    httpFetcher.get(URI.create(discovery().jwksUri())));
            JsonNode keys = body.get("keys");
            if (keys == null || !keys.isArray()) {
                throw new OidcProtocolException("invalid_jwks", "JWKS 缺少 keys 数组");
            }
            Map<String, RSAPublicKey> parsed = new HashMap<>();
            for (JsonNode key : keys) {
                if (!"RSA".equals(text(key, "kty"))) {
                    continue;
                }
                String use = text(key, "use");
                if (use != null && !"sig".equals(use)) {
                    continue;
                }
                String n = text(key, "n");
                String e = text(key, "e");
                if (n == null || e == null) {
                    continue;
                }
                BigInteger modulus = new BigInteger(1, base64UrlDecode(n));
                BigInteger exponent = new BigInteger(1, base64UrlDecode(e));
                RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                        .generatePublic(new RSAPublicKeySpec(modulus, exponent));
                String kid = text(key, "kid");
                parsed.put(kid == null || kid.isBlank() ? "default" : kid, publicKey);
            }
            jwks = Map.copyOf(parsed);
            jwksFetchedAt = Instant.now();
        } catch (IOException e) {
            throw new OidcProtocolException("jwks_unavailable",
                    "JWKS 读取失败: " + e.getMessage());
        } catch (OidcProtocolException e) {
            throw e;
        } catch (Exception e) {
            throw new OidcProtocolException("invalid_jwks", "JWKS 解析失败: " + e.getMessage());
        }
    }

    private void validateStandardClaims(JsonNode claims, java.util.Set<String> allowedAudiences) {
        String issuer = text(claims, "iss");
        if (issuer == null
                || !normalizeIssuer(issuer).equals(normalizeIssuer(properties.getIssuerUri()))) {
            throw new OidcProtocolException("invalid_issuer", "JWT iss 与配置不一致");
        }
        JsonNode audience = claims.get("aud");
        boolean audienceMatches = audience != null
                && (audience.isTextual()
                    ? matchesAudience(audience.asText(), allowedAudiences)
                    : audience.isArray() && containsAudience(audience, allowedAudiences));
        if (!audienceMatches) {
            throw new OidcProtocolException("invalid_audience", "JWT aud 不在允许的 audience 列表内");
        }
        long now = Instant.now().getEpochSecond();
        jsonLong(claims, "exp").ifPresent(exp -> {
            if (exp + CLOCK_SKEW_SECONDS <= now) {
                throw new OidcProtocolException("token_expired", "JWT 已过期");
            }
        });
        if (jsonLong(claims, "exp").isEmpty()) {
            throw new OidcProtocolException("missing_exp", "JWT 缺少 exp");
        }
        jsonLong(claims, "iat").ifPresent(iat -> {
            if (iat > now + CLOCK_SKEW_SECONDS) {
                throw new OidcProtocolException("token_not_yet_valid", "JWT iat 超前");
            }
        });
    }

    private boolean containsAudience(JsonNode audience, java.util.Set<String> allowedAudiences) {
        for (JsonNode node : audience) {
            if (node.isTextual() && matchesAudience(node.asText(), allowedAudiences)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesAudience(String candidate, java.util.Set<String> allowedAudiences) {
        for (String allowed : allowedAudiences) {
            if (allowed != null && !allowed.isBlank() && constantEquals(candidate, allowed)) {
                return true;
            }
        }
        return false;
    }

    private static java.util.OptionalLong jsonLong(JsonNode claims, String name) {
        JsonNode node = claims.get(name);
        return node != null && node.isNumber()
                ? java.util.OptionalLong.of(node.asLong())
                : java.util.OptionalLong.empty();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private static byte[] base64UrlDecode(String value) {
        return Base64.getUrlDecoder().decode(value);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String normalizeIssuer(String issuer) {
        String normalized = issuer == null ? "" : issuer.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static boolean constantEquals(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return java.security.MessageDigest.isEqual(
                left.getBytes(StandardCharsets.UTF_8),
                right.getBytes(StandardCharsets.UTF_8));
    }

    /** 生产 HTTP 实现：纯 JDK HttpClient。 */
    private static final class JdkHttpFetcher implements HttpFetcher {
        private final HttpClient client;
        private final Duration timeout;

        private JdkHttpFetcher(Duration timeout) {
            this.timeout = timeout;
            this.client = HttpClient.newBuilder().connectTimeout(timeout).build();
        }

        @Override
        public String get(URI uri) throws IOException {
            HttpRequest request = HttpRequest.newBuilder(uri).GET().timeout(timeout).build();
            return send(request);
        }

        @Override
        public String postForm(URI uri, Map<String, String> form) throws IOException {
            StringBuilder body = new StringBuilder();
            for (Map.Entry<String, String> entry : form.entrySet()) {
                if (body.length() > 0) {
                    body.append('&');
                }
                body.append(encode(entry.getKey())).append('=').append(encode(entry.getValue()));
            }
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                    .timeout(timeout)
                    .build();
            return send(request);
        }

        private String send(HttpRequest request) throws IOException {
            try {
                HttpResponse<String> response = client.send(
                        request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new IOException("HTTP " + response.statusCode());
                }
                return response.body();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("HTTP 调用被中断", e);
            }
        }
    }
}
