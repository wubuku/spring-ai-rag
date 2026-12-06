package com.springairag.starter.sso;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.springairag.core.tenant.SingleTenantResolver;
import com.springairag.core.tenant.TenantMode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * 宿主层 SSO 业务服务：登录 state 签名、code 回调绑定、会话签发/轮换/吊销、
 * Back-Channel Logout 1.0 的 jti 防重放与会话撤销。
 *
 * <p>数据访问只走 JdbcTemplate 精确键查询；session 与 csrf 只存哈希，不存原文。
 * 未绑定主体在 STRICT 下必须 fail-closed（{@code OIDC_IDENTITY_UNBOUND}）。</p>
 */
public final class RagOidcSsoService {

    public static final String UNBOUND_ERROR = "OIDC_IDENTITY_UNBOUND";

    private static final String BINDING_SELECT =
            "SELECT tenant_id, role, acl_groups_json FROM rag_oidc_identity_bindings "
                    + "WHERE issuer = ? AND subject = ? AND status = 'ACTIVE' ORDER BY tenant_id";

    private static final RowMapper<Binding> BINDING_MAPPER = (rs, row) -> new Binding(
            rs.getString("tenant_id"),
            rs.getString("role"),
            rs.getString("acl_groups_json"));

    private final RagOidcProperties properties;
    private final RagOidcClient client;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final TenantMode tenantMode;
    private final SecureRandom random = new SecureRandom();
    private final byte[] stateSigningKey;

    public RagOidcSsoService(RagOidcProperties properties, RagOidcClient client,
                             JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                             TenantMode tenantMode) {
        this.properties = properties;
        this.client = client;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.tenantMode = tenantMode;
        String secret = properties.getStateSigningSecret().isBlank()
                ? properties.getClientSecret() : properties.getStateSigningSecret();
        this.stateSigningKey = secret.isBlank()
                ? randomBytes(32) : secret.getBytes(StandardCharsets.UTF_8);
    }

    public record LoginRedirect(String authorizationUrl, String stateCookieValue) {
    }

    public record SsoSession(String sessionIdHash, String issuer, String subject, String idpSid,
                             String tenantId, String role, String aclGroupsJson,
                             String csrfTokenHash, Instant expiresAt,
                             Instant absoluteExpiresAt) {
    }

    public record CallbackResult(String sessionId, String csrfToken, String redirectUri) {
    }

    public record SessionView(String subject, String tenantId, List<String> roles,
                              List<String> availableTenants, String csrfToken) {
    }

    public record SwitchResult(String sessionId, String csrfToken, String tenantId) {
    }

    public record LogoutResult(String endSessionEndpoint) {
    }

    public record Binding(String tenantId, String role, String aclGroupsJson) {
    }

    /** 带稳定错误码的宿主层 SSO 失败；controller 按码映射 HTTP 状态。 */
    public static final class SsoException extends RuntimeException {
        private final String errorCode;
        private final int status;

        public SsoException(int status, String errorCode, String message) {
            super(message);
            this.status = status;
            this.errorCode = errorCode;
        }

        public String errorCode() { return errorCode; }

        public int status() { return status; }
    }

    /** 生成 PKCE S256 挑战并签发带 HMAC 的 state cookie。 */
    public LoginRedirect beginLogin() {
        String state = randomToken(32);
        String nonce = randomToken(32);
        String codeVerifier = randomToken(48);
        String codeChallenge = base64Url(sha256(codeVerifier.getBytes(StandardCharsets.US_ASCII)));
        String payload = "{\"s\":\"" + state + "\",\"n\":\"" + nonce
                + "\",\"v\":\"" + codeVerifier + "\",\"t\":" + Instant.now().getEpochSecond() + "}";
        String signed = base64Url(payload.getBytes(StandardCharsets.UTF_8)) + "."
                + base64Url(hmac(payload.getBytes(StandardCharsets.UTF_8)));
        return new LoginRedirect(client.authorizationUrl(state, nonce, codeChallenge), signed);
    }

    /** code 回调：验 state → 换 token → 验 id_token → 查绑定 → 签发会话。 */
    public CallbackResult handleCallback(String code, String stateCookieValue, String error) {
        if (error != null && !error.isBlank()) {
            throw new SsoException(400, "idp_error", "IdP 回调返回错误: " + error);
        }
        if (code == null || code.isBlank()) {
            throw new SsoException(400, "missing_code", "回调缺少 authorization code");
        }
        JsonNode state = verifyStateCookie(stateCookieValue);
        String nonce = requireClaim(state, "n");
        String codeVerifier = requireClaim(state, "v");
        RagOidcClient.TokenResponse tokens = client.exchangeCode(code, codeVerifier);
        JsonNode claims = client.verifyIdToken(tokens.idToken(), nonce);
        String issuer = properties.getIssuerUri();
        String subject = requireClaim(claims, "sub");
        String idpSid = text(claims, "sid");

        List<Binding> bindings = jdbcTemplate.query(BINDING_SELECT, BINDING_MAPPER, issuer, subject);
        Binding binding;
        if (bindings.isEmpty()) {
            binding = autoLinkIfAllowed(claims, issuer, subject);
            if (binding == null) {
                throw new SsoException(403, UNBOUND_ERROR,
                        "外部身份未绑定到本地租户: issuer=" + issuer);
            }
        } else {
            binding = bindings.get(0);
        }
        // 同一个 token 必须同时写入 Cookie 与会话哈希，否则首次探测即 CSRF 失败。
        String csrfToken = randomToken(32);
        String sessionId = createSession(issuer, subject, idpSid, binding, csrfToken);
        return new CallbackResult(sessionId, csrfToken, properties.getPostLoginRedirect());
    }

    /** 读取当前会话；csrf cookie 的哈希必须与库内一致，否则拒绝返回 CSRF token。 */
    public SessionView currentSession(String sessionCookieValue, String csrfToken) {
        SsoSession session = requireSession(sessionCookieValue);
        if (!csrfMatches(session, csrfToken)) {
            throw new SsoException(403, "CSRF_MISMATCH", "CSRF token 校验失败");
        }
        touch(session.sessionIdHash());
        List<Binding> bindings = jdbcTemplate.query(BINDING_SELECT, BINDING_MAPPER,
                session.issuer(), session.subject());
        List<String> tenants = bindings.stream().map(Binding::tenantId).toList();
        return new SessionView(session.subject(), session.tenantId(),
                parseRoles(session.role()), tenants, csrfToken);
    }

    /** 显式切换租户：校验绑定后轮换 session id 与 CSRF token，旧会话立即失效。 */
    public SwitchResult switchTenant(String sessionCookieValue, String csrfToken,
                                     String requestedTenant) {
        SsoSession session = requireSession(sessionCookieValue);
        if (!csrfMatches(session, csrfToken)) {
            throw new SsoException(403, "CSRF_MISMATCH", "CSRF token 校验失败");
        }
        if (requestedTenant == null || requestedTenant.isBlank()) {
            throw new SsoException(400, "missing_tenant", "缺少 tenantId");
        }
        List<Binding> bindings = jdbcTemplate.query(
                "SELECT tenant_id, role, acl_groups_json FROM rag_oidc_identity_bindings "
                        + "WHERE issuer = ? AND subject = ? AND tenant_id = ? AND status = 'ACTIVE'",
                BINDING_MAPPER, session.issuer(), session.subject(), requestedTenant);
        if (bindings.isEmpty()) {
            throw new SsoException(403, "TENANT_NOT_AUTHORIZED",
                    "当前主体未绑定到租户 " + requestedTenant);
        }
        jdbcTemplate.update(
                "UPDATE rag_sso_web_sessions SET revoked_at = CURRENT_TIMESTAMP "
                        + "WHERE session_id_hash = ? AND revoked_at IS NULL",
                session.sessionIdHash());
        String newCsrfToken = randomToken(32);
        String newSessionId = createSession(session.issuer(), session.subject(),
                session.idpSid(), bindings.get(0), newCsrfToken);
        return new SwitchResult(newSessionId, newCsrfToken, requestedTenant);
    }

    /** 本地登出：吊销会话并返回 IdP 的 end_session_endpoint（可为 null）。 */
    public LogoutResult logout(String sessionCookieValue, String csrfToken) {
        SsoSession session = requireSession(sessionCookieValue);
        if (!csrfMatches(session, csrfToken)) {
            throw new SsoException(403, "CSRF_MISMATCH", "CSRF token 校验失败");
        }
        jdbcTemplate.update(
                "UPDATE rag_sso_web_sessions SET revoked_at = CURRENT_TIMESTAMP "
                        + "WHERE session_id_hash = ? AND revoked_at IS NULL",
                session.sessionIdHash());
        return new LogoutResult(client.discovery().endSessionEndpoint());
    }

    /**
     * Back-Channel Logout 1.0：验签通过后先原子登记 jti，再按 sid（或 subject）吊销会话。
     * 重放 jti 立即返回 400；即使撤销本身失败也不会放过重放。
     */
    public void handleBackchannelLogout(String logoutToken) {
        JsonNode claims = client.verifyLogoutToken(logoutToken);
        String issuer = properties.getIssuerUri();
        String jti = requireClaim(claims, "jti");
        long expiresAt = jsonLong(claims, "exp").orElse(Instant.now().getEpochSecond() + 300);
        int inserted = jdbcTemplate.update(
                "INSERT INTO rag_oidc_logout_jti (issuer, jti, expires_at) "
                        + "VALUES (?, ?, ?) ON CONFLICT (issuer, jti) DO NOTHING",
                issuer, jti, Timestamp.from(Instant.ofEpochSecond(expiresAt)));
        if (inserted != 1) {
            throw new SsoException(400, "logout_token_replayed", "logout_token jti 重放");
        }
        String sid = text(claims, "sid");
        if (sid != null) {
            jdbcTemplate.update(
                    "UPDATE rag_sso_web_sessions SET revoked_at = CURRENT_TIMESTAMP "
                            + "WHERE issuer = ? AND idp_sid = ? AND revoked_at IS NULL",
                    issuer, sid);
        } else {
            jdbcTemplate.update(
                    "UPDATE rag_sso_web_sessions SET revoked_at = CURRENT_TIMESTAMP "
                            + "WHERE issuer = ? AND subject = ? AND revoked_at IS NULL",
                    issuer, requireClaim(claims, "sub"));
        }
        jdbcTemplate.update("DELETE FROM rag_oidc_logout_jti WHERE expires_at < CURRENT_TIMESTAMP");
    }

    /** 供过滤器使用：校验 session cookie 并验证 CSRF header（写请求）。 */
    public SsoSession requireSession(String sessionCookieValue) {
        if (sessionCookieValue == null || sessionCookieValue.isBlank()) {
            throw new SsoException(401, "SESSION_MISSING", "缺少 SSO 会话 Cookie");
        }
        byte[] raw = decode(sessionCookieValue);
        String hash = base64Url(sha256(raw));
        List<SsoSession> sessions = jdbcTemplate.query(
                "SELECT session_id_hash, issuer, subject, idp_sid, tenant_id, role, "
                        + "acl_groups_json, csrf_token_hash, expires_at, absolute_expires_at "
                        + "FROM rag_sso_web_sessions "
                        + "WHERE session_id_hash = ? AND revoked_at IS NULL "
                        + "AND expires_at > CURRENT_TIMESTAMP "
                        + "AND absolute_expires_at > CURRENT_TIMESTAMP",
                SESSION_MAPPER, hash);
        if (sessions.isEmpty()) {
            throw new SsoException(401, "SESSION_INVALID", "SSO 会话不存在、过期或已吊销");
        }
        return sessions.get(0);
    }

    public boolean csrfMatches(SsoSession session, String csrfToken) {
        if (csrfToken == null || csrfToken.isBlank()) {
            return false;
        }
        String hash = base64Url(sha256(csrfToken.getBytes(StandardCharsets.UTF_8)));
        return MessageDigest.isEqual(
                hash.getBytes(StandardCharsets.UTF_8),
                session.csrfTokenHash().getBytes(StandardCharsets.UTF_8));
    }

    /** 供 MCP Bearer 认证复用同一张身份绑定表（只读、ACTIVE）。 */
    public List<Binding> activeBindings(String issuer, String subject) {
        return jdbcTemplate.query(BINDING_SELECT, BINDING_MAPPER, issuer, subject);
    }

    /** MCP Bearer 必须确认目标租户仍为 ACTIVE 且未软删；任何查询失败都 fail-closed。 */
    public boolean isTenantActive(String tenantId) {
        try {
            Boolean active = jdbcTemplate.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM rag_tenant WHERE tenant_id = ? "
                            + "AND status = 'ACTIVE' AND deleted_at IS NULL)",
                    Boolean.class, tenantId);
            return Boolean.TRUE.equals(active);
        } catch (org.springframework.dao.DataAccessException e) {
            return false;
        }
    }

    /** 会话滑动过期：永不突破 absolute_expires_at。 */
    public void touch(String sessionIdHash) {
        jdbcTemplate.update(
                "UPDATE rag_sso_web_sessions SET expires_at = LEAST(?, absolute_expires_at) "
                        + "WHERE session_id_hash = ? AND revoked_at IS NULL",
                Timestamp.from(Instant.now().plus(Duration.ofMinutes(
                        properties.getSessionIdleMinutes()))),
                sessionIdHash);
    }

    private static final RowMapper<SsoSession> SESSION_MAPPER = (rs, row) -> new SsoSession(
            rs.getString("session_id_hash"),
            rs.getString("issuer"),
            rs.getString("subject"),
            rs.getString("idp_sid"),
            rs.getString("tenant_id"),
            rs.getString("role"),
            rs.getString("acl_groups_json"),
            rs.getString("csrf_token_hash"),
            rs.getTimestamp("expires_at").toInstant(),
            rs.getTimestamp("absolute_expires_at").toInstant());

    private Binding autoLinkIfAllowed(JsonNode claims, String issuer, String subject) {
        boolean verified = claims.path("email_verified").isBoolean()
                && claims.path("email_verified").asBoolean();
        if (tenantMode != TenantMode.SINGLE || !properties.isAutoLinkVerifiedEmail() || !verified) {
            return null;
        }
        String acl = claims.path("rag_acl_groups").isArray()
                ? claims.path("rag_acl_groups").toString() : "[]";
        String role = Optional.ofNullable(text(claims, "rag_role")).orElse("NORMAL");
        int inserted = jdbcTemplate.update(
                "INSERT INTO rag_oidc_identity_bindings "
                        + "(issuer, subject, tenant_id, role, acl_groups_json, status) "
                        + "VALUES (?, ?, ?, ?, CAST(? AS jsonb), 'ACTIVE') "
                        + "ON CONFLICT (issuer, subject, tenant_id) DO NOTHING",
                issuer, subject, SingleTenantResolver.DEFAULT_TENANT_ID, role, acl);
        return inserted == 1
                ? new Binding(SingleTenantResolver.DEFAULT_TENANT_ID, role, acl) : null;
    }

    private String createSession(String issuer, String subject, String idpSid,
                                 Binding binding, String csrfToken) {
        String sessionId = randomToken(32);
        Instant now = Instant.now();
        Instant absolute = now.plus(Duration.ofHours(properties.getSessionAbsoluteHours()));
        jdbcTemplate.update(
                "INSERT INTO rag_sso_web_sessions "
                        + "(session_id_hash, issuer, subject, idp_sid, tenant_id, role, "
                        + "acl_groups_json, csrf_token_hash, expires_at, absolute_expires_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?)",
                base64Url(sha256(decode(sessionId))),
                issuer, subject, idpSid, binding.tenantId(), binding.role(),
                binding.aclGroupsJson() == null ? "[]" : binding.aclGroupsJson(),
                base64Url(sha256(csrfToken.getBytes(StandardCharsets.UTF_8))),
                Timestamp.from(now.plus(Duration.ofMinutes(properties.getSessionIdleMinutes()))),
                Timestamp.from(absolute));
        return sessionId;
    }

    private JsonNode verifyStateCookie(String cookieValue) {
        if (cookieValue == null || cookieValue.isBlank()) {
            throw new SsoException(400, "invalid_state", "缺少登录 state Cookie");
        }
        int dot = cookieValue.indexOf('.');
        if (dot <= 0 || dot == cookieValue.length() - 1) {
            throw new SsoException(400, "invalid_state", "登录 state Cookie 格式错误");
        }
        try {
            byte[] payload = decode(cookieValue.substring(0, dot));
            byte[] signature = decode(cookieValue.substring(dot + 1));
            if (!MessageDigest.isEqual(hmac(payload), signature)) {
                throw new SsoException(400, "invalid_state", "登录 state Cookie 签名不匹配");
            }
            JsonNode state = objectMapper.readTree(payload);
            long issuedAt = jsonLong(state, "t").orElse(0);
            long maxAge = properties.getStateMaxAgeMinutes() * 60;
            if (issuedAt + maxAge < Instant.now().getEpochSecond()) {
                throw new SsoException(400, "state_expired", "登录 state Cookie 已过期");
            }
            return state;
        } catch (SsoException e) {
            throw e;
        } catch (Exception e) {
            throw new SsoException(400, "invalid_state", "登录 state Cookie 解析失败");
        }
    }

    private byte[] hmac(byte[] payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(stateSigningKey, "HmacSHA256"));
            return mac.doFinal(payload);
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 不可用", e);
        }
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private String requireClaim(JsonNode node, String field) {
        String value = text(node, field);
        if (value == null || value.isBlank()) {
            throw new SsoException(400, "missing_claim", "token 缺少 " + field + " 声明");
        }
        return value;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private static java.util.OptionalLong jsonLong(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isNumber()
                ? java.util.OptionalLong.of(value.asLong()) : java.util.OptionalLong.empty();
    }

    private static List<String> parseRoles(String role) {
        return role == null || role.isBlank() ? List.of() : List.of(role);
    }

    private String randomToken(int byteLength) {
        return base64Url(randomBytes(byteLength));
    }

    private byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] decode(String value) {
        return Base64.getUrlDecoder().decode(value);
    }
}
