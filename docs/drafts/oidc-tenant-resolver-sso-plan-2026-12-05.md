# Spring AI RAG 宿主层接入标准 OIDC 1.0 SSO（经 `TenantResolver` SPI 桥接，核心零污染）实施规划

- **日期**：2026-12-05
- **状态**：IMPLEMENTED（2026-12-06 已落地；三条门禁全绿，真实 IdP / PostgreSQL 联调仍列为未验项）
- **目标仓库**：`spring-ai-rag`（`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag`）
- **质量标准**：遵循自包含、代码基线实测核验、默认决策与可逆边界、消费者中立、三轮自审闭环。

---

## 1. 基线核验（已直接查证代码与迁移脚本）

1. **数据库迁移基线**：
   - 最新迁移为 `spring-ai-rag-core/src/main/resources/db/migration/V88__tenant_collection_jsonb_gin_index.sql`（单测基线 `9,312` tests PASS）。
   - 本次新增迁移编号锚定为 **`V89__oidc_identity_bindings_and_web_sessions.sql`**（若仅在宿主应用侧启用，可放于宿主模块迁移目录或核心可选迁移，见 D2）。
2. **已有解耦架构基线**（核验自 `spring-ai-rag-core/src/main/java/com/springairag/core/tenant/`）：
   - `TenantResolver.java`：核心 SPI 接口，已有 `SingleTenantResolver` 与 `PrincipalTenantResolver` 两种实现。
   - `TenantContextFilter`、`TenantMode.SINGLE` / `STRICT`、`ApiKeyAuthFilter`、`rag_api_principal`：完整的多租户会话级 GUC + PostgreSQL RLS 隔离链路。
   - 既有架构文档明确规定：**`spring-ai-rag-core` 不得引入 OIDC / SSO / 外部认证框架依赖**，SSO 必须由宿主层通过 `TenantResolver` SPI 桥接进入核心层。
3. **当前缺口**：
   - 缺少开箱即用的标准 OIDC 1.0 Relying Party BFF 模块（Authorization Code + PKCE `S256`、HttpOnly Session Cookie、Back-Channel Logout 1.0）。
   - 缺少将 OIDC `(issuer, subject)` 映射到 RAG 本地 `tenant_id` 与角色/ACL 属性的持久化绑定表，以及将其桥接到 `TenantResolver` SPI 的实现类。

---

## 2. 范围与非目标

### 2.1 本次范围（In Scope）
1. **保持 `spring-ai-rag-core` 零 OIDC 依赖**：
   - 不在 `spring-ai-rag-core/pom.xml` 中增加任何 OAuth2/OIDC 依赖；核心 `TenantResolver` SPI 保持纯净。
2. **在宿主/独立可选模块提供标准 OIDC BFF + `OidcSessionTenantResolver`**：
   - 端点：
     - `GET /api/sso/login`（PKCE `S256` + 签名 HttpOnly 状态 Cookie）
     - `GET /api/sso/callback`（换码、JWKS RSA 验签含未知 `kid` 30s 冷却刷新、查本地 `(issuer, sub)` 绑定表、签发 HttpOnly `rag_session` Cookie + CSRF Token）
     - `GET /api/sso/session`（返回当前主体、可用租户列表、CSRF Token）
     - `POST /api/sso/switch-tenant`（多租户用户显式切换租户并轮换 Session ID）
     - `POST /api/sso/logout`（吊销本地会话并返回可选 IdP `end_session_endpoint`）
     - `POST /api/sso/backchannel-logout`（校验标准 `logout_token`，含 `events`、**拒绝 `nonce`**、`jti` 防重放，立即吊销对应 `idp_sid` 或 `(issuer, subject)` 的活跃会话）
   - **SPI 桥接**：新增 `OidcSessionTenantResolver`（或组合式 `CompositeTenantResolver`：优先识别已认证的 `rag_session` Cookie，未携带 Cookie 时无缝回退既有 `PrincipalTenantResolver` 供 API/MCP 凭据使用），将解析出的 `tenant_id` 与主体权限（`roles` / `user_id`）传入 `TenantContextFilter` 与既有的检索 ACL 过滤链。
3. **数据存储与 RLS 边界（`V89`）**：
   - 新增 `rag_oidc_identity_bindings`（`(issuer, subject, tenant_id)` 唯一约束，存本地角色、可选检索 ACL 组标签、`status`）。
   - 新增 `rag_sso_web_sessions`（`session_id_hash` PK、`issuer`、`subject`、`idp_sid`、`tenant_id`、`roles_json`、`csrf_token_hash`、`expires_at`、`absolute_expires_at`、`revoked_at`）。
   - 新增 `rag_oidc_logout_jti`（`issuer`、`jti` PK、`expires_at`）。

### 2.2 明确非目标（Non-Goals）
- **不改动 `/mcp` Streamable HTTP 端点及其逐调用 ACL 下推（`RetrievalScope` / `restricted` / `excluded_count`）**：机器/Agent MCP 凭据与人类 Web UI SSO 严格隔离。
- **不在 `spring-ai-rag-core` 引入任何特定 IdP 或外部业务系统概念**（严格遵守消费者中立）。
- **不修改 `TenantMode.SINGLE` 默认单租户开箱体验**。

---

## 3. 默认决策与可逆边界

| 编号 | 决策项 | 默认决策 | 可逆边界 / 备选 |
| --- | --- | --- | --- |
| **D1** | 模块落点 | 将 OIDC BFF 与 `OidcSessionTenantResolver` 放在宿主应用模块（或独立可选模块 `spring-ai-rag-sso`），**绝不放进 `spring-ai-rag-core`** | 可作为独立 Spring Boot Auto-Configuration 按需引入 |
| **D2** | 迁移放置 | 若为独立模块，使用独立表前缀 `rag_oidc_*` / `rag_sso_*`，迁移编号在公共 Flyway 序列中锚定为 `V89__oidc_identity_bindings_and_web_sessions.sql`（幂等 `CREATE TABLE IF NOT EXISTS`） | 开关关闭时三张表空置，零运行时开销 |
| **D3** | 默认开关与双通道共存 | `rag.sso.oidc.enabled` 默认 `false`；开启后，浏览器 Cookie 会话与既有 `ApiKeyAuthFilter`（API / MCP 凭据）并行共存：有合法 `rag_session` Cookie 走 BFF 会话，否则走既有凭据过滤链，绝不互相干扰 | 单配置开关，秒级回退 |
| **D4** | 未绑定主体与 `TenantMode.STRICT` | 在 `TenantMode.STRICT` 下，未绑定 `(issuer, sub)` 必须 Fail-Closed 返回 `403`（`OIDC_IDENTITY_UNBOUND`）；禁止回落到默认租户 | 与 `TenantMode.STRICT` 铁律完全一致 |
| **D5** | 依赖版本纪律 | OIDC 客户端采用零重型外部依赖实现（JDK `HttpClient` + Jackson + JCA RSA 验签），无需新增第三方 Maven 依赖，天然通过 `node scripts/verify-dependency-versions.mjs` 守卫 | 零供应链与版本冲突风险 |

---

## 4. 文件级实施计划

### 4.1 数据库迁移（Flyway `V89`）
- 新增 `V89__oidc_identity_bindings_and_web_sessions.sql`（放置于项目标准 Flyway 迁移目录）：
  - `rag_oidc_identity_bindings`（`id`、`issuer`、`subject`、`tenant_id`、`role`、`acl_groups_json`、`status`、`created_at`、`updated_at`；唯一约束 `(issuer, subject, tenant_id)`）。
  - `rag_sso_web_sessions`（`session_id_hash` PK、`issuer`、`subject`、`idp_sid`、`tenant_id`、`role`、`acl_groups_json`、`csrf_token_hash`、`expires_at`、`absolute_expires_at`、`revoked_at`；索引 `(issuer, idp_sid)`、`(issuer, subject)`）。
  - `rag_oidc_logout_jti`（`issuer`、`jti` PK、`expires_at`）。

### 4.2 宿主层 OIDC BFF 与 SPI 桥接代码
- 新增 `RagOidcProperties.java`（`@ConfigurationProperties("rag.sso.oidc")`）：`enabled`、`issuer-uri`、`client-id`、`client-secret`、`redirect-uri`、`post-login-redirect`、`session-cookie-name`（默认 `rag_session`）、`session-idle-minutes`（30）、`session-absolute-hours`（8）、`auto-link-verified-email`（默认 `false`）。
- 新增 `RagOidcClient.java`：零外部依赖的标准 OIDC 1.0 Discovery、PKCE `S256`、换码、RSA JWKS 验签（含未知 `kid` 30s 冷却刷新）、`logout_token` 严格验签（禁 `nonce`、校验 `events`）。
- 新增 `RagOidcSsoService.java` & `RagOidcSsoController.java`：完整实现 `/api/sso/{login,callback,session,switch-tenant,logout,backchannel-logout}`。
- 新增 `OidcSessionAuthFilter.java` & `OidcSessionTenantResolver.java`：
  - `OidcSessionAuthFilter` 在 `TenantContextFilter` 之前运行，校验 `rag_session` Cookie（写请求校验 CSRF）、检查未过期未吊销，将解析出的主体与 `tenant_id` 放入请求属性。
  - `OidcSessionTenantResolver` 实现 `TenantResolver` SPI：若请求已由 `OidcSessionAuthFilter` 认证则直接返回对应 `tenant_id`，否则委托给既有 `PrincipalTenantResolver`（或 `SingleTenantResolver`）。
- 新增 `RagOidcAutoConfiguration.java`：仅在 `rag.sso.oidc.enabled=true` 时注册上述 Bean，确保默认关闭时零副作用。

### 4.3 文档同步
- 更新项目多租户/认证文档，补充宿主层 OIDC BFF 配置方式与 `TenantResolver` SPI 组合示例，确保 `bash scripts/verify-project-docs.sh` 通过。

---

## 5. 测试与可执行验证计划

### 5.1 必须覆盖的自动化测试
1. **核心模块零污染静态断言**：验证 `spring-ai-rag-core` 不包含任何 OIDC 类或依赖。
2. **SPI 桥接与 RLS 隔离测试（`TenantMode.STRICT`）**：
   - Mock OIDC IdP → `/api/sso/login` → `/api/sso/callback` → 携带 `rag_session` Cookie 调用检索/文档管理接口 → `OidcSessionTenantResolver` 正确解析 `tenant_id`，PostgreSQL RLS 严格隔离跨租户文档，且 `acl_groups_json` 正确传入检索权限上下文。
   - 未绑定 `(issuer, sub)` 返回 `403`。
   - 多租户用户调用 `/api/sso/switch-tenant` 切换后轮换 Session ID，旧 Session 失效，尝试切换至未授权租户返回 `403`。
3. **双通道共存测试**：开启 `rag.sso.oidc.enabled=true` 后，不带 Cookie 但携带合法既有凭据的 API/MCP 调用仍由 `PrincipalTenantResolver` 正常解析，零回归。
4. **Back-Channel Logout 1.0 测试**：合法 `logout_token` 立即吊销 `rag_sso_web_sessions`；含 `nonce`、错误 `aud` 或重放 `jti` 返回 `400`。

### 5.2 可执行验证命令
```bash
cd /Users/yangjiefeng/Documents/wubuku/spring-ai-rag
node scripts/verify-dependency-versions.mjs
./mvnw test
bash scripts/verify-project-docs.sh
```

---

## 6. 三轮自审记录（Review Log）

- **Round 1（模块边界与核心纯净度检查）**：
  - *发现*：若直接把 OIDC 控制器或 Cookie 解析塞进 `spring-ai-rag-core`，会违背该项目长期坚持的「核心库零认证框架耦合，通过 `TenantResolver` SPI 扩展」架构纪律。
  - *修正*：在 §2.1、D1 与 §5.1 明确隔离在宿主/独立可选模块，并加入核心模块零污染断言。
- **Round 2（依赖守卫检查）**：
  - *发现*：`spring-ai-rag` 仓库执行 `node scripts/verify-dependency-versions.mjs` 强约束依赖版本，引入重型 OIDC SDK 易触发版本漂移或传递依赖冲突。
  - *修正*：采用 JDK `HttpClient` + Jackson + JCA RSA 验签的零新增依赖方案（D5），天然兼容依赖版本守卫。
- **Round 3（与既有 API/MCP 通道兼容性检查）**：
  - *发现*：如果直接替换 `PrincipalTenantResolver` 而非组合委托，开启 SSO 后会导致既有 API 与 `/mcp` 凭据调用全部失效。
  - *修正*：采用组合委托模式（`OidcSessionTenantResolver` 有合法 `rag_session` 时返回 SSO 租户，否则无缝回退既有 `PrincipalTenantResolver`），并加入双通道共存集成测试。三轮审后无残余阻塞项，状态置为 **READY**。
