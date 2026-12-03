# 多租户生产级 MVP 进度账本

> 规划：[MULTI_TENANT_PRODUCTION_MVP_PLAN.md](MULTI_TENANT_PRODUCTION_MVP_PLAN.md)
> 分支：`feat/multi-tenant-production-mvp`（基线 `main@fbc7fd7002f39be0847e6eaa09ca56470db1325c`）
> 开工：2026-11-30

## 1. 工作包进度

| WP | 状态 | 实际墙钟 | 关键验证 |
|---|---|---|---|
| WP-MVP-1 | ✅ 完成 | ~50m | `mvn -pl spring-ai-rag-core -am -Dtest='OperatorConsole*,TenantWp9*,TenantLifecycleControllerTest' test`：25 tests / 0 failures / 5 skipped（PG IT 默认关闭） |
| WP-MVP-2..10 | 待开始 | — | — |

## 2. Checkpoint

| 时刻 | Commit | 说明 |
|---|---|---|
| 开工 | 待创建 | 规划 + 账本落盘 |
| WP-MVP-1 完成 | `本 WP checkpoint commit` | bootstrapRole 全链路（Command→SqlExecutor→Lifecycle→ApiKeyService→OperatorConsole）+ 聚合/合规修复 |

## 3. 验证记录

### WP-MVP-1（完成）

- `TenantCreateCommand` 增 `bootstrapRole`（record 第 5 参）；旧 3/4 参构造器默认 `NORMAL`（WP9 单测零回归）。
- `TenantSqlExecutor.insertInitialPrincipal` 新增 3 参 default 委托旧 2 参（NORMAL），ADMIN 由 `JdbcTenantSqlExecutor` 覆盖并在同事务 `rag_api_admin_guard.non_revoked_admin_count + 1`；ADMIN fail-closed（无 guard 维护的替身拒绝）。
- `ApiKeyManagementService.issueKeyForTenant(tenantId, request, role, managed)`：ADMIN 强制 full capabilities + guard +1；旧 3 参委托 NORMAL。
- `OperatorConsoleService.createTenant(..., bootstrapRole, ...)` 默认 ADMIN；`issueTenantApiKey(..., role, ...)` 默认 NORMAL，非法值 400。
- 修复：`listTenants()` `monthCostUsedUsd` 不再错填 `estimatedStorageMb`；`getTenantDetail()` 接 `queryTenantQueueCounts`；`getComplianceSnapshot()` 真实 `isTableOwner` + STRICT RLS 覆盖（`relrowsecurity AND relforcerowsecurity`）与 P0 finding。
- 实测：`mvn -B -ntp -pl spring-ai-rag-core -am -Dtest='OperatorConsole*,TenantWp9*,TenantLifecycleControllerTest' -Dsurefire.failIfNoSpecifiedTests=false test` → 25/0/0（BUILD SUCCESS）。

待各 WP 补充实际命令与结果。

## 4. 红绿证明

待 WP-MVP-8 执行。

## 5. 恢复入口

`git status` + 本文件对照；分支 `feat/multi-tenant-production-mvp`；禁止 stash/reset/push。
