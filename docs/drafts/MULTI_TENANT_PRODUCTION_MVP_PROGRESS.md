# 多租户生产级 MVP 进度账本

> 规划：[MULTI_TENANT_PRODUCTION_MVP_PLAN.md](MULTI_TENANT_PRODUCTION_MVP_PLAN.md)
> 分支：`feat/multi-tenant-production-mvp`（基线 `main@fbc7fd7002f39be0847e6eaa09ca56470db1325c`）
> 开工：2026-11-30

## 1. 工作包进度

| WP | 状态 | 实际墙钟 | 关键验证 |
|---|---|---|---|
| WP-MVP-1 | ✅ 完成 | ~50m | `mvn -pl spring-ai-rag-core -am -Dtest='OperatorConsole*,TenantWp9*,TenantLifecycleControllerTest' test`：25 tests / 0 failures / 5 skipped（PG IT 默认关闭） |
| WP-MVP-2 | ✅ 完成 | ~55m | API Key 兼容回归 236 tests 全绿；真实 PG 隔离套件 5 tests / 0 failures / 0 skipped |
| WP-MVP-3 | ✅ 完成 | ~12m | 新端点定向测试 60 tests / 0 failures；端点行为矩阵 201 routes；多租户 guard 与 SLO 覆盖通过 |
| WP-MVP-4 | ✅ 完成 | ~35m | operator console typecheck/build 绿；Mock Playwright 7/7 绿 |
| WP-MVP-5 | ✅ 完成 | ~22m | Vitest 93 files / 1152 tests；20 项 lint；build、静态产物 `diff -r`、性能预算全绿 |
| WP-MVP-6..10 | 待开始 | — | — |

## 2. Checkpoint

| 时刻 | Commit | 说明 |
|---|---|---|
| 开工 | 待创建 | 规划 + 账本落盘 |
| WP-MVP-1 完成 | `491ffbb7` | bootstrapRole 全链路（Command→SqlExecutor→Lifecycle→ApiKeyService→OperatorConsole）+ 聚合/合规修复 |
| WP-MVP-2 完成 | `本 WP checkpoint commit` | TENANT_ADMIN CREDENTIAL 租户隔离、防提权、最后 ADMIN 保护与真实 PG 验证 |
| WP-MVP-3 完成 | `67af80fd` | 租户自助只读配额/用量端点 |
| WP-MVP-4 完成 | `本 WP checkpoint commit` | 运营控制台内存凭据解锁与真实/Mock 切换 |
| WP-MVP-5 完成 | `本 WP checkpoint commit` | 客户 WebUI 三角色解锁、角色导航与配额显隐 |

## 3. 验证记录

### WP-MVP-1（完成）

- `TenantCreateCommand` 增 `bootstrapRole`（record 第 5 参）；旧 3/4 参构造器默认 `NORMAL`（WP9 单测零回归）。
- `TenantSqlExecutor.insertInitialPrincipal` 新增 3 参 default 委托旧 2 参（NORMAL），ADMIN 由 `JdbcTenantSqlExecutor` 覆盖并在同事务 `rag_api_admin_guard.non_revoked_admin_count + 1`；ADMIN fail-closed（无 guard 维护的替身拒绝）。
- `ApiKeyManagementService.issueKeyForTenant(tenantId, request, role, managed)`：ADMIN 强制 full capabilities + guard +1；旧 3 参委托 NORMAL。
- `OperatorConsoleService.createTenant(..., bootstrapRole, ...)` 默认 ADMIN；`issueTenantApiKey(..., role, ...)` 默认 NORMAL，非法值 400。
- 修复：`listTenants()` `monthCostUsedUsd` 不再错填 `estimatedStorageMb`；`getTenantDetail()` 接 `queryTenantQueueCounts`；`getComplianceSnapshot()` 真实 `isTableOwner` + STRICT RLS 覆盖（`relrowsecurity AND relforcerowsecurity`）与 P0 finding。
- 实测：`mvn -B -ntp -pl spring-ai-rag-core -am -Dtest='OperatorConsole*,TenantWp9*,TenantLifecycleControllerTest' -Dsurefire.failIfNoSpecifiedTests=false test` → 25/0/0（BUILD SUCCESS）。

### WP-MVP-2（完成）

- `RagApiPrincipalRepository` / `RagApiKeyRepository` 增加本租户有序查询与可用 ADMIN 计数。
- `ApiKeyManagementService` 增加本租户 list/policy/revoke/rotate/幂等建 Key 与 staged rotation 全链路租户归属校验；跨租户统一 `404`。
- `TENANT_ADMIN` 新建 Key 固定 `NORMAL`，不能自建或提权 `ADMIN`；禁自删、禁删本租户最后可用 ADMIN。
- 保留 legacy 单租户语义：未配置 environment root 时，匿名/受限调用方自助建 Key、NORMAL 轮换自身的行为不变；全局 list/principals/policy/revoke 仍要求 ADMIN。
- 幂等指纹纳入租户作用域，避免相同请求在不同租户间误判为冲突。
- 真实 PostgreSQL IT 覆盖 7 类隔离与防枚举场景、staged rotation 完成以及 policy 作用域。

验证：

- `mvn -B -ntp -pl spring-ai-rag-core -am -Dtest='ApiKeyController*Test,ApiKeyManagement*Test,OpenApiContractTest' -Dsurefire.failIfNoSpecifiedTests=false test` → 236 tests / 0 failures / 0 errors。
- `./scripts/verify-gated-it.sh TenantAdminApiKeyIsolationPostgresIntegrationTest` → 5 tests / 0 failures / 0 skipped，`BUILD SUCCESS`。
- `node scripts/verify-integration-test-switches.mjs` → 48 switches / 314 tests，全部有运行路径。

### WP-MVP-3（完成）

- 新增 `GET /api/v1/rag/tenant/quota`，`@ApiRoutePolicy(READ)` 且响应 `Cache-Control: no-store`。
- tenant 仅取自 `TenantContext.current()`；无上下文直接 403，忽略任何 query/header 租户参数。
- 未配置或 disabled 策略返回 `enabled=false`；启用时返回日/月阈值、预留与已结算 token 整数。
- 查询逻辑下沉到 `TenantQuotaSelfService`，避免 controller→repository 架构违规。

验证：

- `mvn -B -ntp -pl spring-ai-rag-core -am -Dtest='TenantQuotaSelfServiceControllerTest,TenantWp10*Test,OpenApiContractTest' -Dsurefire.failIfNoSpecifiedTests=false test` → 60 tests / 0 failures（8 个既有 gated PG 测试默认 skipped）。
- `./scripts/verify-multi-tenancy-endpoint-guard.sh` → PASS。
- `node scripts/verify-slo-endpoint-coverage.mjs` → 92 `@Timed` endpoints，全部可解析。
- `node scripts/verify-endpoint-behavior-matrix.mjs` → 201 endpoints / 21 probes。
- 架构门禁在 `main@fbc7fd70` 的独立只读 worktree 上复核同样存在 19 条 tenant 包图基线漂移，确认是既有债务而非本 WP 新增。

### WP-MVP-4（完成）

- 新增 `operatorCredentialStore`：凭据仅驻留模块内存，订阅式驱动回锁，不写 localStorage/sessionStorage/cookie/URL。
- 新增 `OperatorUnlockGate`，真实与 Mock 模式都先解锁；提供 `operator-api-key` 与 `operator-unlock-submit`。
- `HttpOperatorClient` 自动带 `X-API-Key`；401 清空凭据回锁；`authenticate()` 串行校验 `/auth/me` 与 `/operator/compliance`，租户 Key 在第二步 403 拒登。
- 运营控制台生产默认 real；`VITE_OPERATOR_CLIENT=mock` 保留原型预览。代理默认对齐 `http://localhost:8081`。
- App 运行模式与身份来自真实合规/认证快照；增加退出锁定。租户开户与签发 Key 支持 `ADMIN`/`NORMAL` 角色。

验证：

- `npm run typecheck` → PASS。
- `npm run build` → PASS（249.61 kB JS / 25.21 kB CSS）。
- `VITE_OPERATOR_CLIENT=mock npx playwright test` → 7 tests / 0 failures。

### WP-MVP-5（完成）

- `ApiKeyAuthProvider` 从 `DATABASE_API_KEY` 的 `ADMIN` / `NORMAL` 派生 `TENANT_ADMIN` /
  `TENANT_USER`；`ENVIRONMENT_ROOT` 保持 `ROOT`，单租户 ROOT 体验不变。
- 解锁识别 `TENANT_SUSPENDED` / `TENANT_DISABLED` / `TENANT_INACTIVE`；HTTP 403
  的显式 `error` 代码原样进入错误归一化，供中英文提示使用。
- `TENANT_USER` 默认落 `/chat`，导航仅保留文档、知识库、对话、检索、文件；管理路由
  直访重定向 `/chat`。`ROOT` 与 `TENANT_ADMIN` 默认 `/dashboard`。
- `tenant-info` 增加角色与受限集合数；租户管理员 API Key 页面显示本租户范围提示。
- Dashboard 仅在 `GET /tenant/quota` 返回 `enabled === true` 时渲染配额卡。
- 新增 `api/quota.ts`；新增 HTTP 403 生命周期码、真实路由直访、配额显隐和租户状态
  提示测试。API Key 仍仅驻留内存。
- 静态产物已同步到 `spring-ai-rag-core/src/main/resources/static/webui/`，`diff -r` 为空。

验证：

- `npx vitest run`（新增相关测试）→ 6 files / 69 tests 全绿。
- `npm run test:run` → 93 files / 1152 tests 全绿。
- `npm run lint` → ESLint 0 error（2 条既有 Fast Refresh warning）；设计系统 20 files /
  525 tests 全绿；i18n、可访问性、查询失败、破坏性确认等 20 项门禁全绿。
- `npm run build` → PASS。
- `npm run check:performance-budget` → 首屏 7 资源、gzip 132.6 KB、Slow 4G FCP 2500 ms，
  全部在预算内。

## 4. 红绿证明

待 WP-MVP-8 执行。

## 5. 恢复入口

`git status` + 本文件对照；分支 `feat/multi-tenant-production-mvp`；禁止 stash/reset/push。
