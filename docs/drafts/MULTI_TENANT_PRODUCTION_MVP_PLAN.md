# 多租户生产级 MVP（三角色端到端可用 · 单租户零破坏）实施规划

> **状态**：可实施（v1 冻结）。基线 `main@fbc7fd7002f39be0847e6eaa09ca56470db1325c`，Flyway V1–V88。
> **唯一进度账本**：[MULTI_TENANT_PRODUCTION_MVP_PROGRESS.md](MULTI_TENANT_PRODUCTION_MVP_PROGRESS.md)

## 1. 目标与非目标

**目标**：运营方（ROOT）、企业租户管理员（TENANT_ADMIN）、企业租户普通用户（TENANT_USER）
三类角色均具备生产可用的 API 与 WebUI 闭环。

**非目标**：不改 REST 请求/响应字段契约；不新增 Flyway 迁移（保持 V1–V88）；
不改动 `rag.tenant.mode` 默认值（保持 SINGLE）；不引入悲观锁/SKIP LOCKED/advisory lock；
不修改 `ApiCapabilitySupport.fullCapabilities()`；不修改
`docker/docker-compose.yml`、`scripts/dev.sh`、`scripts/start-real-e2e-server.sh`。

## 2. 已核验代码事实（2026-11-30，基线 fbc7fd70）

1. `TenantCreateCommand(tenantId, displayName, actorId, principalId)` 为 4 参 record；
   `TenantLifecycleService.create()` 单事务插租户行 + 初始 principal；
   `JdbcTenantSqlExecutor.insertInitialPrincipal` 硬编码 `role='NORMAL'`，不触碰
   `rag_api_admin_guard`。
2. `ApiKeyManagementService.issueKeyForTenant(tenantId, request, managed)` 只签
   `ApiKeyRole.NORMAL`；`decrementAdminGuard` 已存在（`rag_api_admin_guard` 单例行）。
3. `OperatorConsoleService.listTenants()` 把 `resources.estimatedStorageMb()` 传入
   `TenantSummaryDto.monthCostUsedUsd`（错位）；`getTenantDetail()` 的 KnowledgeHealth
   队列计数硬编码 0；`getComplianceSnapshot()` 的 `isTableOwner` 硬编码 `false`，
   无 STRICT RLS 覆盖计数。
4. `OperatorConsoleController.CreateTenantRequest` / `IssueKeyRequest` 无 role 字段。
5. `ApiKeyController` 全部端点经 `requireEnvironmentRoot` 只放行 ROOT；无租户自助路径。
6. `rag_api_principal` / `rag_api_key` / `rag_api_admin_guard` 是 CREDENTIAL 表（无 RLS）。
7. 客户 WebUI `ApiKeyAuthProvider` 目前只放行 environment root；客户 WebUI 13 个菜单
   与 `data-testid="root-api-key"` 为既有契约；运营控制台前端硬编码 SINGLE/environment-root。

## 3. 角色与安全裁决

| 角色 | 凭据 | 可达面 |
|---|---|---|
| ROOT（运营方） | `RAG_ROOT_API_KEY`（environment root） | 全部，含 `/api/v1/rag/operator/**` |
| TENANT_ADMIN | `DATABASE_API_KEY`，`role=ADMIN`，绑定租户 | 本租户 API Key 自助管理 + 业务数据面 + `/tenant/quota` |
| TENANT_USER | `DATABASE_API_KEY`，`role=NORMAL`，受限集合 | 业务数据面 + `/tenant/quota` |

TENANT_ADMIN 红线（CREDENTIAL 表无 RLS，必须 Service 层显式校验）：
所有按 id/keyId 寻址的操作先取目标，`target.tenantId != caller.tenantId` 一律抛
`NOT_FOUND`（防枚举）；禁止自删；禁止删除本租户最后一个可用 ADMIN；禁止自建或提权
ADMIN（`TENANT_ADMIN` 新建 principal 一律 `NORMAL`）；ADMIN 由 ROOT/运营方签发。

API Key 仅驻留内存（WebUI/运营台均不落 localStorage/sessionStorage/cookie/URL）。

## 4. 工作包与验收（先红后绿）

| WP | 内容 | 退出验证 |
|---|---|---|
| WP-MVP-1 | 运营方签发 ADMIN/NORMAL bootstrap；修复聚合/合规 | `mvn -q -pl spring-ai-rag-core -am -Dtest='OperatorConsole*,TenantWp9*,TenantLifecycleControllerTest' test` |
| WP-MVP-2 | TENANT_ADMIN 租户隔离 API Key 自助管理 + PG IT | `ApiKey*Test` + `OpenApiContractTest` + 新 PG IT |
| WP-MVP-3 | `GET /api/v1/rag/tenant/quota` 只读自服务 | `TenantQuotaSelfServiceControllerTest` + 三项多租户静态门禁 |
| WP-MVP-4 | 运营控制台前端真接闭环（内存凭据、解锁门、真实身份） | `tsc --noEmit` + `build` + mock Playwright |
| WP-MVP-5 | 客户 WebUI 三角色解锁/导航收敛/静态产物同步 | `lint`+`test:run`+`build`+`diff -r dist`+性能预算 |
| WP-MVP-6 | 多租户部署编排（roles SQL、operator Dockerfile/nginx/compose、bootstrap 脚本） | `docker compose config` ×2 + env 消费者门禁 |
| WP-MVP-7 | PG 版本矩阵 RLS 断言修复 + 倾斜语料召回 IT | 矩阵脚本 + 新 IT（`Recall@10 ≥ 0.90`） |
| WP-MVP-8 | 三角色 STRICT 全链路 E2E 脚本 + 红绿证明 + 单租户回归 | `verify-multi-tenant-mvp-e2e.sh` + `verify-business-client-readiness.sh` |
| WP-MVP-9 | 双语文档同步与门禁注册 | `verify-project-docs.sh` + `verify-project-tests.sh` |
| WP-MVP-10 | 全量回归与 3/3 只读审查收口 | 全部门禁 + 审查记录 |

## 5. 风险与回退

- 预过滤/角色放行回归客户 WebUI：以 WP-MVP-8 的单租户 readiness 与 WP-MVP-5 的
  ROOT 13 菜单断言守住；失败即收紧角色判定。
- 运营控制台默认 real 客户端后 Mock E2E 失效：以 `VITE_OPERATOR_CLIENT=mock` 保留。
- readiness 的 `runtime-classpath.txt` 路径问题（既有）：如实记录，不冒充绿灯。

## 6. 进度纪律

每 WP 完成即更新账本（含实际墙钟）并 checkpoint commit；每 2 个 WP 对比
「实际 vs 计划（目标 9.5–12.0h）」，偏差 >25% 在账本标注。全部完成后等待用户批准再合并。
