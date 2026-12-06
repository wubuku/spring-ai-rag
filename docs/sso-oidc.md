# Host-Layer OIDC 1.0 SSO (BFF + `TenantResolver` SPI Bridge)

This capability is an optional host-layer module. Its code lives in the `com.springairag.starter.sso`
package of `spring-ai-rag-starter/`. `spring-ai-rag-core/` gains no OIDC, OAuth2, or Spring Security
dependency, and contains no OIDC class: the host bridges an authenticated `(issuer, subject) →
tenant_id` pair into the core layer only through the existing `TenantResolver` SPI.

## Enabling

It is disabled by default: `rag.sso.oidc.enabled=false`. When disabled, no bean is registered, no new
table is written, and the existing API-key / MCP credential path is completely unchanged. Enabling it
registers the BFF controller, the session filter, and the composite resolver.

```yaml
rag:
  sso:
    oidc:
      enabled: true
      issuer-uri: https://idp.example.com
      client-id: rag-client
      client-secret: ${RAG_OIDC_CLIENT_SECRET}
      redirect-uri: https://app.example.com/api/sso/callback
      post-login-redirect: /
      session-cookie-name: rag_session
      session-idle-minutes: 30
      session-absolute-hours: 8
      auto-link-verified-email: false
      state-signing-secret: ${RAG_OIDC_STATE_SECRET}
      cookie-secure: true
```

Required fields are `issuer-uri`, `client-id`, `redirect-uri`, plus either `state-signing-secret` or
`client-secret`. Secrets belong in environment variables, never in documentation or source code.

## Configuration

| Key | Default | Meaning |
| --- | --- | --- |
| `rag.sso.oidc.enabled` | `false` | Master switch; zero side effects when disabled |
| `rag.sso.oidc.issuer-uri` | empty | IdP issuer, must match discovery and JWT `iss` |
| `rag.sso.oidc.client-id` | empty | Client identifier registered with the IdP |
| `rag.sso.oidc.client-secret` | empty | Confidential-client secret; fallback state-signing key |
| `rag.sso.oidc.redirect-uri` | empty | Callback URI, byte-for-byte identical to IdP registration |
| `rag.sso.oidc.post-login-redirect` | `/` | Front-end destination after login |
| `rag.sso.oidc.session-cookie-name` | `rag_session` | HttpOnly session cookie name |
| `rag.sso.oidc.session-idle-minutes` | `30` | Sliding idle expiry in minutes |
| `rag.sso.oidc.session-absolute-hours` | `8` | Absolute lifetime; sliding refresh never extends it |
| `rag.sso.oidc.auto-link-verified-email` | `false` | Auto-link verified email to the default tenant, SINGLE only |
| `rag.sso.oidc.unknown-kid-cooldown-seconds` | `30` | Cooldown after an unknown `kid` triggers JWKS refresh |
| `rag.sso.oidc.cookie-secure` | `false` | Set to `true` for HTTPS deployments |
| `rag.sso.oidc.mcp-resource-uri` | empty | Explicit MCP OAuth audience/resource URI; defaults to the request origin + `/mcp` |

## HTTP Endpoints

The WebUI uses the `/api/auth/sso/*` prefix. The backend also serves the identical routes under
`/api/sso/*` as a compatibility alias; both prefixes are handled by the same controller.

| Method | Path (WebUI prefix) | Behavior |
| --- | --- | --- |
| `GET` | `/api/sso/login` | Create PKCE `S256` challenge and signed state cookie, redirect to IdP |
| `GET` | `/api/sso/callback` | Exchange code, verify id_token, look up binding, issue session and CSRF cookies |
| `GET` | `/api/auth/sso/session` | Startup probe: always `200`, with `sso_enabled=true`; anonymous responses carry `authenticated=false`, logged-in responses also carry subject, tenants, and CSRF token |
| `POST` | `/api/sso/switch-tenant` | Verify binding, switch tenant, rotate session ID and CSRF token |
| `POST` | `/api/sso/logout` | Revoke the local session and return the optional IdP `end_session_endpoint` |
| `POST` | `/api/sso/backchannel-logout` | Verify `logout_token` and `jti`, revoke sessions immediately |

On startup the WebUI issues a single `GET /api/auth/sso/session`. A `404` from an older backend or
an `sso_enabled=false` body leaves the original API-key/default mode untouched; only a confirmed
enabled response reveals the SSO entry point. Write requests must carry `X-CSRF-Token`. Back-Channel Logout authenticates with its own
`logout_token`, not a browser cookie. The `events` claim is mandatory, and `nonce` is strictly
forbidden; `aud`, `iss`, `exp`, and `jti` are also validated. A replayed `jti` returns `400`.

## Coexistence with API / MCP Channels

`OidcSessionAuthFilter` (order `-11`) marks a request as host-preauthenticated only when a valid
`rag_session` exists. `OidcSessionTenantResolver` consumes that principal first and returns its bound
tenant; otherwise it delegates to the existing `PrincipalTenantResolver` (STRICT) or
`SingleTenantResolver` (SINGLE). Requests without a cookie continue through the original credential
filter chain with zero regression. A stale cookie without credentials fails closed with `401` on the
data plane, but a valid API key falls back to the original channel.

Under STRICT, an unbound `(issuer, subject)` returns `403` with `OIDC_IDENTITY_UNBOUND` and never
falls back to the default tenant. The `/mcp` endpoint and its per-call ACL downshift are untouched.

## Security Boundaries

- Session cookies are HttpOnly and SameSite=Lax; the session table stores only `session_id_hash` and
  `csrf_token_hash`, never the raw values.
- Only RS256 signatures are accepted. JWKS keys are cached by `kid`; an unknown `kid` may trigger one
  refresh, after which a 30-second cooldown blocks further refreshes.
- PKCE uses `S256` only; state, nonce, and code verifier are carried in an HMAC-SHA256 signed HttpOnly
  state cookie.
- The core module stays protocol-neutral: only a generic host pre-auth marker and the `TenantResolver`
  SPI are present.
- No new third-party Maven dependency: only JDK `HttpClient`, Jackson, and JCA RSA are used, so the
  dependency-version gate passes without exemptions.

## WebUI Integration

At startup `spring-ai-rag-webui` issues a single `GET /api/auth/sso/session`. A `404`, a non-2xx
response, or an `sso_enabled=false` body means SSO is disabled: the original API-key unlock flow
continues unchanged and no new control appears. Once enabled, an anonymous user sees a "Sign in
with SSO" entry on the unlock page that performs a full-page redirect to `GET /api/auth/sso/login`.
An authenticated user sees subject, tenant, and role in the sidebar, can call
`POST /api/auth/sso/switch-tenant` (then re-probes so the rotated CSRF token is used), and can call
`POST /api/auth/sso/logout`.

The frontend never writes a token to `localStorage` or `sessionStorage`: the session lives entirely
in browser HttpOnly cookies, while the CSRF token stays in React memory and is echoed back through
`X-CSRF-Token`. SSO principals map only to tenant-workspace roles, never to platform root authority.

## MCP OAuth 2.1 Resource Server

With SSO enabled, the MCP endpoint accepts standard OAuth 2.1 Bearer JWTs in addition to the existing
short-lived API-key Bearer credentials. `GET /.well-known/oauth-protected-resource` and
`GET /.well-known/oauth-protected-resource/mcp` are public and return RFC 9728 metadata with
`resource`, `authorization_servers`, `bearer_methods_supported`, and `scopes_supported`. The resource
defaults to the request origin plus `/mcp` and can be overridden with `rag.sso.oidc.mcp-resource-uri`.

Anonymous `/mcp` requests receive `401` with a `WWW-Authenticate: Bearer resource_metadata="..."`
challenge. Bearer JWTs reuse RSA JWKS verification and require `iss` to match the issuer, an unexpired
`exp`, a non-empty `sub`, and an `aud` matching origin + `/mcp`, the configured resource URI, or the
client ID. The bound tenant is then loaded from `rag_oidc_identity_bindings` and must be ACTIVE.
OAuth principals map to tenant-workspace roles only, never to platform root authority.

MCP Bearer JWTs remain subject to `rag.mcp.max-token-ttl` (15 minutes by default, 60-minute hard
cap). Raise this setting when the IdP issues 60-minute access tokens, or the edge returns `401`.

When SSO is disabled, the optional SPI is absent and MCP accepts only the original short-lived API key.

## Operator Console Boundary

`spring-ai-rag-operator-console` is the platform operator console. It is physically isolated from
the tenant workspace and uses environment-root credentials to manage tenants, keys, quotas, and
audit data. The OIDC SSO flow maps human users to tenant identities only and never grants platform
root authority. The operator console therefore keeps its existing root-credential unlock flow and
is intentionally not part of this integration.

## Data Storage (V89)

Migration `V89__oidc_identity_bindings_and_web_sessions.sql` adds three platform-global tables with no
RLS: `rag_oidc_identity_bindings`, `rag_sso_web_sessions`, and `rag_oidc_logout_jti`. Authentication
precedes tenant resolution, so these tables resemble credential tables: no RLS, and access only via
exact key lookups.

## Verification

```bash
node scripts/verify-dependency-versions.mjs
./mvnw test
bash scripts/verify-project-docs.sh
```

Core zero-pollution, dual-channel coexistence, unknown-`kid` cooldown, and negative Back-Channel
Logout cases are all covered by unit tests.
