# 宿主层 OIDC 1.0 SSO（BFF + `TenantResolver` SPI 桥接）

本能力是**宿主层可选模块**，代码位于 `spring-ai-rag-starter/` 的 `com.springairag.starter.sso` 包。
`spring-ai-rag-core/` 不引入任何 OIDC / OAuth2 / Spring Security 依赖，也没有任何 OIDC 类：
宿主只通过既有 `TenantResolver` SPI 把已认证的 `(issuer, subject) → tenant_id` 桥接进核心层。

## 启用条件

默认关闭：`rag.sso.oidc.enabled=false`。关闭时不注册任何 Bean，不写任何新表，
现有 API Key / MCP 凭据链路完全不变。启用后才装配 BFF 控制器、会话过滤器与组合解析器。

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

必填项：`issuer-uri`、`client-id`、`redirect-uri`，以及 `state-signing-secret` 或 `client-secret`
二者之一。密钥只放环境变量，不写入文档或代码。

## 配置项

| 配置键 | 默认值 | 说明 |
| --- | --- | --- |
| `rag.sso.oidc.enabled` | `false` | 总开关；关闭时零副作用 |
| `rag.sso.oidc.issuer-uri` | 空 | IdP issuer，必须与 discovery / JWT 的 `iss` 一致 |
| `rag.sso.oidc.client-id` | 空 | 本服务在 IdP 注册的客户端 ID |
| `rag.sso.oidc.client-secret` | 空 | 机密客户端密钥；同时作为 state 签名密钥的回退 |
| `rag.sso.oidc.redirect-uri` | 空 | 回调地址，必须与 IdP 注册值逐字一致 |
| `rag.sso.oidc.post-login-redirect` | `/` | 登录成功后的前端跳转地址 |
| `rag.sso.oidc.session-cookie-name` | `rag_session` | HttpOnly 会话 Cookie 名 |
| `rag.sso.oidc.session-idle-minutes` | `30` | 空闲滑动过期分钟数 |
| `rag.sso.oidc.session-absolute-hours` | `8` | 绝对有效期小时数，滑动刷新不得突破 |
| `rag.sso.oidc.auto-link-verified-email` | `false` | 仅在 SINGLE 模式且邮箱已验证时允许自动绑定到默认租户 |
| `rag.sso.oidc.unknown-kid-cooldown-seconds` | `30` | 未知 `kid` 触发 JWKS 刷新后的冷却时间，防随机 kid 攻击 |
| `rag.sso.oidc.cookie-secure` | `false` | HTTPS 部署应设为 `true` |
| `rag.sso.oidc.mcp-resource-uri` | 空 | MCP OAuth audience/resource 显式 URI；为空时取当前 origin + `/mcp` |

## HTTP 端点

WebUI 使用 `/api/auth/sso/*` 前缀；后端同时保留 `/api/sso/*` 作为兼容别名。
两者行为完全一致，均由同一个控制器按多路径映射提供。

| 方法 | 路径（WebUI 前缀） | 行为 |
| --- | --- | --- |
| `GET` | `/api/sso/login` | 生成 PKCE `S256` 挑战、签名 state Cookie，302 跳转 IdP |
| `GET` | `/api/sso/callback` | 换码、验 id_token、查本地绑定、签发 HttpOnly 会话 Cookie 与 CSRF Cookie |
| `GET` | `/api/auth/sso/session` | 启动探测：未登录也返回 `200` 与 `sso_enabled=true`、`authenticated=false`；已登录再带主体、可用租户与 CSRF token |
| `POST` | `/api/sso/switch-tenant` | 校验绑定后切换租户并轮换 Session ID / CSRF token |
| `POST` | `/api/sso/logout` | 吊销本地会话，返回可选 IdP `end_session_endpoint` |
| `POST` | `/api/sso/backchannel-logout` | 标准 `logout_token` 验签 + `jti` 防重放，立即撤销会话 |

WebUI 启动时只发一次 `GET /api/auth/sso/session`：旧后端返回 `404` 或响应体
`sso_enabled=false` 时保持原有 API Key / 默认模式零变化；只有确认开启后才显示单点登录入口。
写请求必须带 `X-CSRF-Token` 请求头；Back-Channel Logout 由 `logout_token` 自身鉴权，
不依赖浏览器 Cookie。严格校验 `events` 事件声明，**禁止携带 `nonce`**，
并校验 `aud`、`iss`、`exp`、`jti`；`jti` 重复立即返回 `400`。

## 与既有 API / MCP 通道的共存

`OidcSessionAuthFilter`（order `-11`）只在**合法 `rag_session` 存在**时标记宿主预认证并写入
已认证 principal；`OidcSessionTenantResolver` 优先消费该 principal 并返回其绑定租户，
否则委托既有 `PrincipalTenantResolver`（STRICT）或 `SingleTenantResolver`（SINGLE）。
没有 Cookie 的 API / MCP 请求走原有凭据过滤链，零回归；失效 Cookie 且无凭据时对数据面
请求 fail-closed 返回 `401`，但携带合法 API Key 时自动回退到原通道。

STRICT 模式下未绑定的 `(issuer, subject)` 返回 `403` 与错误码 `OIDC_IDENTITY_UNBOUND`，
绝不回落到默认租户。`/mcp` 端点及其逐调用 ACL 下推未被改动。

## 安全边界

- Cookie 会话：HttpOnly、SameSite=Lax；会话表只保存 `session_id_hash` 与 `csrf_token_hash`，不存原文。
- JWT 验签：仅 RS256；JWKS 按 `kid` 缓存，未知 `kid` 允许刷新一次，30 秒冷却期内拒绝再次刷新。
- PKCE：仅 `S256`；state / nonce / code_verifier 存于带 HMAC-SHA256 签名的 HttpOnly state Cookie。
- 核心零污染：核心只有通用 host pre-auth 标记与 `TenantResolver` SPI，不含 OIDC 协议概念。
- 零新增第三方 Maven 依赖：仅用 JDK `HttpClient` + Jackson + JCA RSA，依赖版本门禁天然通过。

## WebUI 接入

`spring-ai-rag-webui` 启动时只发一次 `GET /api/auth/sso/session`：`404`、非 2xx 或响应体
`sso_enabled=false` 一律视为未启用，继续原有 API Key 解锁流程，界面没有任何变化。
确认开启后，未登录用户在解锁页看到「使用单点登录」入口并整页跳转到
`GET /api/auth/sso/login`；已登录用户在侧栏看到主体、租户与角色状态，可调用
`POST /api/auth/sso/switch-tenant` 切换租户（成功后自动重新探测以轮换内存态 CSRF token），
或调用 `POST /api/auth/sso/logout` 登出。

前端不把任何 token 写入 `localStorage` / `sessionStorage`：会话完全依赖浏览器
HttpOnly Cookie，CSRF token 只存在于 React 内存态，写请求通过 `X-CSRF-Token` 回传。
SSO 主体只映射到租户工作台角色（必要时收敛到租户用户可访问路由），不获得平台 root 权限。

## MCP OAuth 2.1 Resource Server

开启 SSO 后，MCP 端点除既有短时 API Key Bearer 外，还接受标准 OAuth 2.1 Bearer JWT。
`GET /.well-known/oauth-protected-resource` 与 `GET /.well-known/oauth-protected-resource/mcp`
无需认证，返回 RFC 9728 元数据：`resource`、`authorization_servers`、`bearer_methods_supported`
与 `scopes_supported`。`resource` 默认取当前请求 origin + `/mcp`，可用
`rag.sso.oidc.mcp-resource-uri` 显式覆盖。

匿名访问 `/mcp` 返回 `401`，并带 `WWW-Authenticate: Bearer resource_metadata="…"` 挑战头。
Bearer JWT 复用 RSA JWKS 验签，要求 `iss` 等于 issuer、`exp` 未过期、`sub` 非空，
且 `aud` 匹配 origin + `/mcp`、`mcp-resource-uri` 或 `client-id`；随后按
`rag_oidc_identity_bindings` 查找绑定租户，并验证租户状态为 ACTIVE。
OAuth 主体只映射到租户工作台角色，绝不获得平台 root 权限。

MCP Bearer JWT 仍受 `rag.mcp.max-token-ttl`（默认 15 分钟、硬上限 60 分钟）约束；
IdP 签发 60 分钟 access token 时需同步提高该配置，否则会在边缘返回 `401`。

未开启 SSO 时，可选 SPI 不存在，MCP 仍只接受原有短时 API Key，行为完全不变。

## 运营方控制台边界

`spring-ai-rag-operator-console` 是平台运营方控制台，与租户工作台物理隔离，
使用 `environment root` 凭据管理租户、密钥、配额与审计。OIDC SSO 只把人类用户映射到
租户身份，不授予平台 root 权限；因此本次不对运营方控制台做同步接入，
它继续走原有 root 凭据解锁流程，避免把租户级 SSO 身份提升为平台权限。

## 数据存储（V89）

迁移 `V89__oidc_identity_bindings_and_web_sessions.sql` 新增三张平台全局表（无 RLS）：
`rag_oidc_identity_bindings`（身份绑定）、`rag_sso_web_sessions`（Web 会话）、
`rag_oidc_logout_jti`（Logout jti 防重放）。认证发生在租户解析之前，
与凭据表一样不启用 RLS，且只能在精确键值上读写。

## 验证

```bash
node scripts/verify-dependency-versions.mjs
./mvnw test
bash scripts/verify-project-docs.sh
```

核心模块零污染、双通道共存、未知 `kid` 冷却、Back-Channel Logout 负向用例均已纳入单元测试。
