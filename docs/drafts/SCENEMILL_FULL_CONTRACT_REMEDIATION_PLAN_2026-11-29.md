# Scenemill 全量真实 HTTP 契约问题修复实施规划（Spring AI RAG 侧）

> **文档状态**：可实施规划（v1.1 冻结基线，已完成 3/3 连续系统审查；本轮只做规划与审查，不修改业务代码）
> **适用仓库**：`spring-ai-rag`（`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag`）
> **配套对端规划**：`seedance-research/docs/drafts/material-rag/Spring-AI-RAG升级后全量契约修复-星幕实施规划-2026-11-29.md`
> **唯一进度账本（实施期新建）**：`docs/drafts/SCENEMILL_FULL_CONTRACT_REMEDIATION_PROGRESS_2026-11-29.md`
> **权威基线**：
> - Spring AI RAG `main`：`7bedf12682133612e5a0d16292b1f938d94abd84`（含 `feature/material-rag-contract-gate@31022e16d41bdd03f5ed6f70e849d3523ebd4f55`）
> - SceneMill `main`：`65d52ca14d531a2c16606b79505c25a64afbd263`；锁定子模块 `services/spring-ai-rag` 为 `584d26dd74bf1ca88420b355e2ef3b5e0e8d7dfd`
> - Flyway 迁移水位：V1–V86（0 失败迁移）；本规划**不新增** Flyway 迁移

---

## 1. 目标、实证根因与双仓共同契约裁决

### 1.1 背景与逐项根因核实

在针对 `584d26dd`（相对 `0fbd16b6` 仅改 2 个测试文件、生产代码 diff 为 0）执行真实一次性 PostgreSQL + HTTP 契约回放后，发现的 3 项 RAG 侧兼容缺陷均为既有生产代码问题，经逐行复核当前 `main@7bedf126` 源码与真实日志，根因均已 100% 实证定位：

| 编号 | 级别 | 实证根因（精确到类与方法） | 本轮裁决与修复方向 |
|---|---|---|---|
| **RAG-REG-01** | **P0** | **`AsyncConfig.scheduledTraceMdcPostProcessor()` 触发 `DataSource` 提前实例化，绕过 `TenantDataSourceBeanPostProcessor`**：`com.springairag.core.config.AsyncConfig` 将 `scheduledTraceMdcPostProcessor()` 声明为**非 `static` `@Bean BeanPostProcessor`**，且 `AsyncConfig` 构造器直接注入 `TenantDirectory`（`JdbcTenantDirectory` → `JdbcTemplate` → `HikariDataSource`）。Spring 在 `PostProcessorRegistrationDelegate.registerBeanPostProcessors` 阶段实例化该 BPP 时提前创建 `AsyncConfig` 与 `dataSource`，早于 `TenantDataSourceBeanPostProcessor` 注册（真实启动日志 `rag-backend-single-strict-gate.log` 已输出 `Bean 'dataSource' of type [com.zaxxer.hikari.HikariDataSource] is not eligible for getting processed by all BeanPostProcessors ... [scheduledTraceMdcPostProcessor]`）。因此 `JdbcTemplate`、JPA `EntityManagerFactory` 与事务管理器拿到的均为未包装的原始 `HikariDataSource`。在 `STRICT` + app 角色（`NOSUPERUSER NOBYPASSRLS`）下从不执行 `SELECT set_config('app.current_tenant_id', ?, false)`，`FORCE RLS` 返回 0 行 → `/auth/me`（`ApiKeyIdentityController.populateDatabasePolicy` → `CollectionIdentityResolver.mapKeys`）因缺失授权 Collection 映射返回 `503 SERVICE_UNAVAILABLE`；platform seed upsert 因 `rag_collection` 返回 0 行报 `403 Collection is not authorized`。 | 1) 将 `AsyncConfig.scheduledTraceMdcPostProcessor` 改为 `public static`（`@Role(ROLE_INFRASTRUCTURE)`）并通过 `ObjectProvider<RagProperties>` / `ObjectProvider<TenantDirectory>` 在任务执行期惰性获取，同时将 `AsyncConfig` 构造器的 `TenantDirectory` 改为 `ObjectProvider<TenantDirectory>`；<br>2) `TenantDataSourceBeanPostProcessor` 实现 `PriorityOrdered`（`Ordered.HIGHEST_PRECEDENCE`），`TenantConfiguration.tenantDataSourceBeanPostProcessor()` 标注 `@Role(ROLE_INFRASTRUCTURE)`；<br>3) 在 `TenantModeGuard.verify()` 新增**启动期 fail-closed 断言**：校验 `JdbcTemplate`（及 JPA `EntityManagerFactory`）持有的 `DataSource` 已被 `TenantGucDataSource` 包装，否则拒绝启动。 |
| **RAG-REG-02** | **P0** | **DELETE tombstone 与 `strict-external-cas=true` 冲突**：`RagDocumentLifecycleProperties.strictExternalCas` 默认 `true`，`DocumentMutationService.tombstoneExternal()` 对 `currentRevision != null` 且 `expectedSourceRevision == null` 的新 revision 删除抛出 409。核查双仓生产代码发现：`RagJsonRecordController.sourceDelete()` 与星幕 `MaterialRagDeliveryPreparation` / `MaterialRagRemoteDocumentCompiler` / `MaterialRagHttpClient.delete()` **均已支持** `expectedSourceRevision`，仅星幕 `DELETE-01` 夹具导出时传了 `null`。 | **维持 `strict-external-cas=true` 严格语义（不放宽无 expected 删除例外）**，避免并发删除/乱序覆盖技术债。星幕更新 `DELETE-01` 夹具携带确定性 `expectedSourceRevision`；RAG 侧同步更新 `scripts/business-client-contract-e2e.sh`（`seed_scenemill_delete_identity` 使用 `DELETE-01.query.expectedSourceRevision` 作为 seed revision）与 `ScenemillSeamContractTest`（断言 `expectedSourceRevision` 精确透传）。 |
| **RAG-REG-03** | **P1** | **stale `expectedSourceRevision` 被 `UNCHANGED` 快路径绕过**：`DocumentMutationService.upsertExternalInTransaction()`（同时服务 `upsertExternal`、`upsertJsonRecord`、`batchUpsert`、`importDocument`、`upsertSyncRunItem` 及墓碑恢复）在调用 `requireExpectedSourceRevision()` 前，遇到 `sourceRevision == currentRevision && sameExternalState(...)` 直接返回 `200 UNCHANGED`。**同源缺陷存在于 `DocumentMutationService.tombstoneExternal()`**：已墓碑文档遇到 `revision == currentRevision` 时直接返回 `200 UNCHANGED`，未检查显式传入的 `expectedSourceRevision`！ | 在 `upsertExternalInTransaction()` 与 `tombstoneExternal()` 的 `UNCHANGED` 快路径**之前**统一执行显式 `expectedSourceRevision` 校验：凡 `expectedSourceRevision != null` 且与 `currentRevision` 不等（含 `currentRevision == null` 时传非空 `expected`），一律立即返回 `409`；仅在 `expectedSourceRevision` 省略或匹配 `currentRevision` 时才允许命中 `200 UNCHANGED` 幂等快路径。 |
| **SCENEMILL-01** | **P1** | 真实 STRICT 响应已验证为 `403` + `{"error":"TENANT_SUSPENDED"}` + `X-RAG-Failure-Class: AUTHORIZATION` + `X-Trace-Id` 回显，属于星幕客户端解析缺陷。 | RAG 侧**保持现有 Wire 响应不变，严禁为了兼容旧客户端而伪造 `$.code`**；在 `ScenemillSeamContractTest` 与真实 STRICT HTTP 中继续锁定该 Wire 契约。 |

### 1.2 双仓共同契约矩阵（与星幕规划逐条一致）

| 契约维度 | 权威规范 | RAG 侧验收红线 |
|---|---|---|
| **SINGLE vs STRICT 部署支持矩阵** | `SINGLE`：单产品独占部署（如星幕独占实例，`tenant_id='default'`，`TenantModeGuard` 拒绝非 `default` 凭据）；`STRICT`：多产品共用部署（如 `scenemill-prod` + ESA + BOS，app 角色必须为 `NOSUPERUSER NOBYPASSRLS`，强制 `TenantRlsVerifier` + `TenantGucDataSource` 启动断言） | 新增真实 PostgreSQL + app 角色（严禁 `postgres` 超级用户）STRICT HTTP 集成测试，证明 `/auth/me=200`、3 个 `allowedCollectionKeys` 精确匹配、platform seed 可写、PG 日志/回读证明 `app.current_tenant_id` 已绑定；同时验证 `SINGLE` 零回归 |
| **`DELETE` tombstone 响应与 CAS 矩阵** | 1) 有效新 `sourceRevision` + 匹配 `expectedSourceRevision` → `200`，`action="DELETED"`、`enabled=false`、`sourceDeletedAt != null`、`lifecycle.documentState="TOMBSTONED"`；<br>2) 已 tombstone + 同 `sourceRevision` +（`expected` 省略或等于 `currentRevision`）→ `200 UNCHANGED`；<br>3) 已 tombstone + 同 `sourceRevision` + 不匹配 `expected` → `409`；<br>4) 活跃文档 + 同 `sourceRevision` → `409`；<br>5) `strict-external-cas=true` 下缺少 `expected` 或错误 `expected` → `409`；<br>6) 未授权 Collection → `403`（防枚举）；<br>7) 不存在 → `404`；<br>8) 墓碑恢复（新 `sourceRevision` + `expected == tombstoneRevision`）→ `200 UPDATED`、`enabled=true`、`ACTIVE` | 全部 8 种场景（含并发删除）均有真实 PostgreSQL/HTTP 测试；`DELETE` 回执与后续 `GET /by-external-id` 状态一致 |
| **Stale `expectedSourceRevision` 全同源路径矩阵** | 涵盖 `upsertExternal`、`upsertJsonRecord`、`JsonRecordService.batchUpsert`、`ExternalDocumentService.batchUpsert`、`tombstoneExternal`、墓碑恢复、`upsertSyncRunItem`、`reconcileMissingExternal`、`DocumentRelocationService.relocate` | 1) stale `expected` + same `sourceRevision` + same payload → 必得 `409`；<br>2) 合法重复写入（`expected` 省略或等于 `currentRevision`）+ same payload → 仍得 `200 UNCHANGED`；<br>3) same `sourceRevision` + different payload → 必得 `409`；<br>4) 批量写入中单条 stale `expected` 记入 `persistenceFailed`，不静默 `UNCHANGED`；<br>5) `relocate`（已严格校验）与 `sync-run` 对账恢复（内部传入 `current.getSourceRevision()`）均有回归测试证明安全 |
| **错误信封与响应头** | `403 TENANT_SUSPENDED` / `TENANT_DISABLED` / `TENANT_INACTIVE` 带 `X-RAG-Failure-Class: AUTHORIZATION`；`429 TOO_MANY_REQUESTS` 带 `Retry-After` 与 `X-RAG-Failure-Class: RATE_LIMITED`；全路径回显 `X-Trace-Id` | 真实 HTTP 与 `ScenemillSeamContractTest` 双侧锁定，严禁改写为 `$.code` |

### 1.3 成功标准（验收完成定义）

1. 启动期不再出现 `Bean 'dataSource' ... is not eligible for getting processed by all BeanPostProcessors` 警告；`JdbcTemplate` 与 JPA `EntityManagerFactory` 均持有 `TenantGucDataSource` 包装实例；启动守卫在未包装时确定性 fail-closed。
2. 真实 PostgreSQL（app 角色 `NOSUPERUSER NOBYPASSRLS`）+ `STRICT` HTTP 测试通过：受限 principal 的 `/auth/me=200` 且返回精确 3 个 `allowedCollectionKeys`，platform seed upsert=200，PG 日志/会话回读证明请求级 `set_config('app.current_tenant_id', ?, false)` 生效；`SINGLE` 模式全量回归通过。
3. `DocumentMutationService` 所有外部变更路径（含 `upsertExternal`、`upsertJsonRecord`、batch、tombstone、恢复、对账与迁移）通过 CAS 与幂等边界矩阵测试；`CAS-01` 真实 HTTP 返回 `409`，`DELETE-01`（携带 `expectedSourceRevision`）真实 HTTP 返回 `200` 且回执与 lookup 一致。
4. `mvn -B -ntp test` 全量单测通过；`ScenemillSeamContractTest`（含/不含 `-Dscenemill.fixture.dir`）全绿；`scripts/verify-business-client-readiness.sh` 的 `real` 阶段通过；`./scripts/verify-no-pessimistic-locks.sh` 与 `./scripts/verify-project-docs.sh` 全绿。
5. 未新增/修改 Flyway 迁移，未修改 `.env` / `.env.*`、项目版本号或 CI workflow。

---

## 2. 范围与非目标

### 2.1 本期范围（In Scope）

- **RAG-REG-01 装配与启动守卫修复**：
  - `spring-ai-rag-core/src/main/java/com/springairag/core/config/AsyncConfig.java`
  - `spring-ai-rag-core/src/main/java/com/springairag/core/tenant/TenantDataSourceBeanPostProcessor.java`
  - `spring-ai-rag-core/src/main/java/com/springairag/core/tenant/TenantConfiguration.java`
  - `spring-ai-rag-core/src/main/java/com/springairag/core/tenant/TenantModeGuard.java`
- **RAG-REG-02 & RAG-REG-03 CAS 顺序与全同源路径修复**：
  - `spring-ai-rag-core/src/main/java/com/springairag/core/service/DocumentMutationService.java`
  - 核验 `ExternalDocumentService.java`、`JsonRecordService.java`、`DocumentRelocationService.java`、`RagJsonRecordController.java`
- **测试与门禁脚本升级**：
  - 新增真实 PostgreSQL + STRICT app 角色 HTTP 集成测试（如 `TenantStrictAppRoleHttpIntegrationTest`）
  - 扩展 `DocumentMutationExternalCasTailTest` 及 PostgreSQL 集成测试（`JsonbStructuredRecordsPostgresIntegrationTest` / `DocumentLifecyclePostgresIntegrationTest`）覆盖 stale expected、batch、并发删除、墓碑恢复与对账
  - 更新 `spring-ai-rag-core/src/test/java/com/springairag/core/seam/ScenemillSeamContractTest.java`（适配 `DELETE-01` 的 `expectedSourceRevision`）
  - 更新 `scripts/business-client-contract-e2e.sh`（`seed_scenemill_delete_identity` 使用 `DELETE-01.query.expectedSourceRevision`，新增 `DELETE-01` 后 `GET /by-external-id` 一致性断言）
- **文档与进度同步**：
  - 新建唯一进度账本 `docs/drafts/SCENEMILL_FULL_CONTRACT_REMEDIATION_PROGRESS_2026-11-29.md`
  - 同步 `docs/business-client-integration-zh-CN.md` / `docs/business-client-integration.md`（明确 `DELETE` 严格 CAS 与 stale `expectedSourceRevision` 语义，以及 `SINGLE`/`STRICT` 支持矩阵，遵守外部 Client 边界规则不硬编码外部项目私有协议）
  - 同步 `docs/verification-baseline-zh-CN.md` / `docs/verification-baseline.md` 与 `docs/drafts/README-zh-CN.md` / `docs/drafts/README.md`

### 2.2 明确非目标（Non-Goals）

- **不新增或修改 Flyway 迁移**（V1–V86 schema 与 V80 RLS policy 已就绪，问题出在 Spring DataSource 装配时序与 Java 服务层 CAS 判断顺序）。
- **不放宽 `strict-external-cas` 默认值**，也不为 `DELETE` 引入不安全的无 expected 豁免。
- **不修改 `403 TENANT_SUSPENDED` 的 Wire 格式**（不添加假 `$.code`）。
- **不引入任何显式悲观锁、`SKIP LOCKED` 或 advisory lock**（必须通过 `./scripts/verify-no-pessimistic-locks.sh`）。
- **不修改 `.env`、版本号、WebUI 或 CI workflow**。

---

## 3. 根因深度技术核验（回答全部必答问题）

### 3.1 `RAG-REG-01` 逐问回答

1. **`TenantDataSourceBeanPostProcessor` 是否真正包装了请求实际使用的 `DataSource`？**
   - **否（现状失效）**。`AsyncConfig` 构造器注入 `TenantDirectory`（`JdbcTenantDirectory` → `JdbcTemplate` → `HikariDataSource`），而 `AsyncConfig.scheduledTraceMdcPostProcessor()` 是非 `static` `@Bean BeanPostProcessor`。Spring 在注册 BPP 阶段先创建 `scheduledTraceMdcPostProcessor` → 提前实例化 `AsyncConfig` → 提前实例化 `dataSource`（`HikariDataSource`），此时 `TenantDataSourceBeanPostProcessor` 尚未加入 `beanPostProcessors` 列表，导致 `postProcessAfterInitialization` 对 `dataSource` 完全跳过。
2. **`JdbcTemplate`、JPA、事务连接和认证查询是否都经过 `TenantGucDataSource`？**
   - **修复前**：均未经过（共享同一个裸 `HikariDataSource`）。
   - **修复后**：全仓只有唯一主 `dataSource` bean（排除项仅限显式命名的 `platformDataSource` / `flywayDataSource`），`TenantDataSourceBeanPostProcessor`（`PriorityOrdered` + `HIGHEST_PRECEDENCE`）在 `dataSource` 初始化后立即包装为 `TenantGucDataSource`。Spring Boot 自动配置的 `JdbcTemplate`、JPA `LocalContainerEntityManagerFactoryBean`、`JpaTransactionManager` 和认证查询全部通过同一个 `TenantGucDataSource` 借出连接。认证查询查 `rag_api_key` / `rag_api_principal`（无 RLS 平台表），此时 `TenantContext` 为空，`TenantGucDataSource` 执行 `RESET app.current_tenant_id` 后放行，认证正常完成。
3. **租户上下文绑定是否发生在第一条受 RLS 保护的查询之前？**
   - **是**。Servlet Filter 链路顺序在 `TenantConfiguration` 中已固定为：`RequestTraceFilter(-30)` → `ApiKeyAuthFilter(-10)` → `PrincipalMdcFilter(-9)` → `TenantContextFilter(-8)` → `ApiCapabilityFilter(-5)` → `RateLimitFilter(0)` → Controller。`TenantContextFilter` 在进入 Controller 前完成 `TenantContext.set(...)`，因此 Controller 中第一条查询 `rag_collection`（如 `/auth/me` 的 `CollectionIdentityResolver.mapKeys()` 或 `upsert` 的 `resolveExternalCollection()`）借出连接时，`TenantContext.current()` 已有值，只因 DataSource 未被包装才没执行 `set_config`。
4. **是否存在其他 `BeanPostProcessor` 提前触发 `DataSource`？**
   - 经全仓 `rg "BeanPostProcessor" spring-ai-rag-core/src/main/java/` 核验，全仓自定义 BPP 仅有两处：`AsyncConfig.scheduledTraceMdcPostProcessor` 与 `TenantDataSourceBeanPostProcessor`。将前者改为 `static` + `ObjectProvider` 惰性解析，后者提升为 `PriorityOrdered` + `HIGHEST_PRECEDENCE`，并在 `TenantModeGuard` 增加启动期 `TenantGucDataSource` 包装断言，彻底根除同源风险。
5. **如何避免用 `postgres` 超级用户绕过 RLS 制造假绿？**
   - 所有 STRICT 集成测试与门禁必须使用 `NOSUPERUSER NOBYPASSRLS` 的独立 app 角色连接应用数据源（仅建库/迁移阶段用超级用户或独立迁移角色），并在测试中断言 `SELECT rolsuper, rolbypassrls FROM pg_roles WHERE rolname = current_user` 均为 `false`，同时断言 PG 日志或会话回读存在 `app.current_tenant_id` 绑定。

### 3.2 `RAG-REG-03` 同源路径全量审计

| 路径 / 入口 | 底层方法 | 现状是否受影响 | 修复与安全证明 |
|---|---|---|---|
| JSON Record 单条 upsert | `DocumentMutationService.upsertJsonRecord` → `upsertExternalInTransaction` | **受影响**（`UNCHANGED` 早于 CAS） | 前置显式 `expectedSourceRevision` 校验 |
| JSON Record 批量 upsert | `JsonRecordService.batchUpsert` → 逐项 `upsert` → `upsertJsonRecord` | **受影响** | 随 `upsertExternalInTransaction` 统一修复；stale expected 项记入 `persistenceFailed` |
| 普通外部文档单条/批量 upsert | `ExternalDocumentService.upsert` / `batchUpsert` → `upsertExternal` → `upsertExternalInTransaction` | **受影响** | 随 `upsertExternalInTransaction` 统一修复 |
| JSON Record / 外部文档 DELETE tombstone | `DocumentMutationService.tombstoneExternal` | **受影响**（已 tombstone 同 revision 跳过 `expectedSourceRevision`） | 在 `if (tombstoned && Objects.equals(revision, currentRevision))` 前先校验显式 `expectedSourceRevision` |
| 墓碑恢复（Tombstone Restore） | `upsertJsonRecord` / `upsertExternal`（新 revision） | 无快路径绕过（因 `sameExternalState` 要求 `enabled=true && sourceDeletedAt==null`），但若用与墓碑相同的 revision + stale expected 会报错信息偏移 | 统一前置 `expectedSourceRevision` 校验，语义更一致：stale expected 必报 `expectedSourceRevision does not match` 409 |
| 集合导入（外部文档） | `DocumentMutationService.importDocument` → `upsertExternalInTransaction(..., expectedSourceRevision=null, ...)` | 不受影响（导入不传 `expected`） | 保持不变 |
| 权威快照同步（Sync Run Item） | `DocumentMutationService.upsertSyncRunItemInCurrentTransaction` | 不受影响（内部传入 `current == null ? null : current.getSourceRevision()` 且 `allowReconciliationRecovery=true`） | 显式 `expected` 恒等于 `currentRevision`，合法重放与对账恢复均不受阻断；补测证明 |
| 缺失对账墓碑（Reconciliation） | `DocumentMutationService.reconcileMissingExternal` | 不受影响（由 `snapshotStartSequence` 栅栏保护，无调用方 `expected`） | 补回归测试确认不回归 |
| 跨 Collection 迁移（Relocation） | `DocumentRelocationService.relocate` | 不受影响（已有严格 `if (!sourceRevision.equals(normalized.expectedSourceRevision()))` 409 校验，且无 `UNCHANGED` 绕过） | 补回归测试确认不回归 |

### 3.3 `upsertExternalInTransaction` 与 `tombstoneExternal` 精确校验顺序（设计冻结）

在 `document != null` 分支中，统一先执行**显式 `expectedSourceRevision` 校验**：

```java
// 1. 显式 expectedSourceRevision 校验（先于一切 UNCHANGED 快路径）
if (expectedSourceRevision != null) {
    if (currentRevision == null) {
        throw revisionConflict(
                jsonRecord,
                "Legacy identities must be claimed without expectedSourceRevision");
    }
    if (!Objects.equals(expectedSourceRevision, currentRevision)) {
        throw revisionConflict(
                jsonRecord,
                "expectedSourceRevision does not match the current source revision");
    }
}
```

随后再进入幂等判断与新 revision 严格 CAS 校验：
- **Upsert 路径**：
  - 若 `sourceRevision != null && Objects.equals(currentRevision, sourceRevision)`：
    - 若 `sameExternalState(...)` → 返回 `200 UNCHANGED`（此时已保证 `expectedSourceRevision` 要么为 `null`，要么等于 `currentRevision`！）；
    - 否则若满足 `allowReconciliationRecovery` 条件 → 允许继续恢复；
    - 否则 → `409`（`The same sourceRevision was used for different managed fields`）。
  - 若 `jsonRecord && sourceRevision == null && currentRevision == null && sameExternalState(...)` → 返回 `200 UNCHANGED`（此时已保证 `expectedSourceRevision == null`）。
  - 否则（新 revision）→ 调用 `requireExpectedSourceRevision(jsonRecord, currentRevision, expectedSourceRevision)`（`strictExternalCas=true` 且 `currentRevision != null` 且 `expectedSourceRevision == null` → `409`）。
- **Tombstone 路径**：
  - 执行上述步骤 1（显式 `expectedSourceRevision` 不匹配 → 立即 `409`）。
  - 若 `tombstoned && Objects.equals(revision, currentRevision)` → 返回 `200 UNCHANGED`（合法重复删除）。
  - 若 `Objects.equals(revision, currentRevision)`（活跃文档）→ `409`（`A source deletion must use a new sourceRevision`）。
  - 否则（新 revision tombstone）→ 调用 `requireExpectedSourceRevision(jsonRecord, currentRevision, expectedSourceRevision)`（`strictExternalCas=true` 且 `currentRevision != null` 且 `expectedSourceRevision == null` → `409`）。

---

## 4. 约束与不变量

1. **无悲观锁不变量**：禁止新增 `SELECT ... FOR UPDATE`、`SKIP LOCKED` 或 advisory lock，必须通过 `./scripts/verify-no-pessimistic-locks.sh`。
2. **启动 Fail-Closed 不变量**：`TenantModeGuard.verify(TenantMode.STRICT)` 必须校验 `JdbcTemplate` 与 JPA `DataSource` 均经 `TenantGucDataSource` 包装，否则拒绝启动。
3. **外部 Client 边界不变量**：正式生产代码和正式 `docs/` 文档中的能力描述保持通用后端接入语义，不把外部项目名称或私有协议硬编码进 RAG 服务端生产 API（`ScenemillSeamContractTest` 与 `scripts/business-client-contract-e2e.sh` 仅作为可选夹具消费测试护栏）。
4. **文档成对与门禁不变量**：中英文正式文档成对更新，提交前必须通过 `./scripts/verify-project-docs.sh`（需确保 `node` 与 `rg` 在 `PATH` 中）及 `git diff --check`。
5. **工作区隔离不变量**：实施期在独立同名分支/worktree `feature/material-rag-full-contract-fix` 上开发，禁止 `git stash` / `git reset --hard` / `git clean`。

---

## 5. 工作包与执行顺序（Work Packages）

实施期在分支 `feature/material-rag-full-contract-fix` 按以下顺序推进，每个 WP 完成后同步更新唯一进度账本并做本地 Checkpoint Commit：

### WP-RAG-1：修复 `RAG-REG-01`（BPP 装配时序 + `PriorityOrdered` + 启动期 `TenantGucDataSource` 守卫）
- **目标文件**：
  - `spring-ai-rag-core/src/main/java/com/springairag/core/config/AsyncConfig.java`
  - `spring-ai-rag-core/src/main/java/com/springairag/core/tenant/TenantDataSourceBeanPostProcessor.java`
  - `spring-ai-rag-core/src/main/java/com/springairag/core/tenant/TenantConfiguration.java`
  - `spring-ai-rag-core/src/main/java/com/springairag/core/tenant/TenantModeGuard.java`
- **实施细节**：
  1. `AsyncConfig`（同时封堵 `scheduledTraceMdcPostProcessor` 与 `@EnableAsync`→`AsyncConfigurer` 两条提前实例化路径）：
     - 将构造器参数 `TenantDirectory` 改为 `ObjectProvider<TenantDirectory>`（`RagProperties` 同样可惰性或保持无 DataSource 依赖），在 `tenantScheduledTaskDecorator()` 的 supplier lambda 内改为 `() -> tenantDirectoryProvider.getObject()`，确保无论是 `scheduledTraceMdcPostProcessor` 还是 `@EnableAsync`（`AsyncAnnotationBeanPostProcessor` 解析 `AsyncConfigurer`）实例化 `AsyncConfig`，都绝不触发 `JdbcTemplate`/`DataSource` 提前创建。
     - 将 `scheduledTraceMdcPostProcessor` 改为 `public static BeanPostProcessor scheduledTraceMdcPostProcessor(ObjectProvider<RagProperties> ragPropertiesProvider, ObjectProvider<TenantDirectory> tenantDirectoryProvider)` 并标注 `@Role(BeanDefinition.ROLE_INFRASTRUCTURE)`；在 `TaskDecorator` 回调内部惰性解析 `TenantMode` 与 `TenantDirectory`，避免在 `registerBeanPostProcessors` 阶段实例化任何业务/数据源 Bean。
  2. `TenantDataSourceBeanPostProcessor`：
     - 实现 `PriorityOrdered`，`getOrder()` 返回 `Ordered.HIGHEST_PRECEDENCE`。
     - `TenantConfiguration.tenantDataSourceBeanPostProcessor()` 保留 `public static` 并补充 `@Role(BeanDefinition.ROLE_INFRASTRUCTURE)`。
  3. `TenantModeGuard` 与 `TenantConfiguration`：
     - 在 `TenantModeGuard` 新增 `verifyDataSourceWrapped()`：检查 `jdbc.getDataSource()` 是否为 `TenantGucDataSource` 或 `isWrapperFor(TenantGucDataSource.class)`；若构造时传入可选的 JPA `DataSource` / `EntityManagerFactory`（经 `ObjectProvider<EntityManagerFactory>` 惰性读取，兼容无 JPA 的轻量 JDBC 测试切片），一并校验其经过 `TenantGucDataSource` 包装。
     - 保留既有 1 参/2 参构造器向后兼容旧单测（2 参测试替身构造器默认不强制 mock `JdbcTemplate.getDataSource()` 非空），新增生产装配构造器（`TenantConfiguration.tenantModeGuard(...)` 显式开启 `requireWrappedDataSource = true`），在 `TenantModeGuard.verify(TenantMode.STRICT)` 中**强制执行** `verifyDataSourceWrapped()`，未包装即抛 `IllegalStateException` 拒绝启动；并补充专门单测验证 `requireWrappedDataSource=true` 时未包装 `DataSource` 必被拦截。
  4. 新增单元测试与真实 PostgreSQL + STRICT app 角色 HTTP 集成测试：
     - 验证完整 Spring Boot 上下文启动时 `dataSource`、`jdbcTemplate.getDataSource()` 和 JPA `EntityManagerFactory` 的 `DataSource` 均为 `TenantGucDataSource`，且无 `Bean 'dataSource' ... is not eligible for getting processed by all BeanPostProcessors` 警告。
     - 验证 `STRICT` + `NOSUPERUSER NOBYPASSRLS` app 角色下：受限 principal `/auth/me=200`（精确 3 个 `allowedCollectionKeys`）、platform seed upsert=200、无租户上下文直查 `rag_collection` 返回 0 行、请求期 GUC 绑定可观测；`SINGLE` 模式零回归。

### WP-RAG-2：修复 `RAG-REG-03` 并巩固 `RAG-REG-02` 全同源 CAS 语义
- **目标文件**：
  - `spring-ai-rag-core/src/main/java/com/springairag/core/service/DocumentMutationService.java`
  - `spring-ai-rag-core/src/test/java/com/springairag/core/service/DocumentMutationExternalCasTailTest.java`
  - `spring-ai-rag-core/src/test/java/com/springairag/core/integration/JsonbStructuredRecordsPostgresIntegrationTest.java`（或新增专门 CAS 矩阵 PostgreSQL IT）
  - `spring-ai-rag-core/src/test/java/com/springairag/core/integration/DocumentLifecyclePostgresIntegrationTest.java`
- **实施细节**：
  1. 在 `DocumentMutationService` 抽出私有辅助方法 `validateExplicitExpectedSourceRevision(boolean jsonRecord, String currentRevision, String expectedRevision)`，分别在 `upsertExternalInTransaction()`（`document != null` 分支最顶部）与 `tombstoneExternal()`（获取 `currentRevision` 后、任何 `UNCHANGED` 返回前）调用。
  2. 保持 `requireExpectedSourceRevision()` 在新 revision 分支上的 `strict-external-cas=true` 强制校验不变。
  3. 补齐单元测试与真实 PostgreSQL 集成测试覆盖全部边界：
     - Upsert：stale `expected` + same `sourceRevision` + same payload → `409`；合法重放（`expected == null` 或 `expected == currentRevision`）+ same payload → `200 UNCHANGED`；same `sourceRevision` + different payload → `409`；`legacy`（`currentRevision == null`）带非空 `expected` → `409`；
     - Batch Upsert（JSON Record 与普通外部文档）：批次中混入 stale `expected` 项 → 该项 `persistenceFailed`、其余合法项成功；
     - Tombstone（DELETE）：有效 `expected` → `200 DELETED` + `enabled=false` + `TOMBSTONED` + lookup 一致；缺少 `expected`（strict CAS）→ `409`；错误 `expected` → `409`；重复删除（`expected == null` 或 `expected == currentRevision`）→ `200 UNCHANGED`；重复删除带 stale `expected` → `409`；活跃文档同 revision 删除 → `409`；无权限删除 → `403`；并发删除（多线程竞争同一文档）→ 一胜一 409；
     - 墓碑恢复（新 revision + `expected == tombstoneRevision`）→ `200 UPDATED`、`ACTIVE`；错误 `expected` 恢复 → `409`；
     - Reconciliation（`upsertSyncRunItem` / `reconcileMissingExternal`）与 Relocation（`DocumentRelocationService.relocate`）回归测试通过。

### WP-RAG-3：同步 `ScenemillSeamContractTest` 与 `scripts/business-client-contract-e2e.sh`（协同 `DELETE-01` 与真实 HTTP 验收）
- **目标文件**：
  - `spring-ai-rag-core/src/test/java/com/springairag/core/seam/ScenemillSeamContractTest.java`
  - `scripts/business-client-contract-e2e.sh`
- **实施细节**：
  1. `ScenemillSeamContractTest`：`DELETE-01` 分支中将 `jsonRecordService.sourceDelete(...)` 的第 5 个参数 matcher 改为：若夹具 `query.expectedSourceRevision` 非空，则精确匹配 `eq(query.path("expectedSourceRevision").asText())`，否则 `isNull()`（支持过渡期并在新版夹具上强制验证透传）。
  2. `scripts/business-client-contract-e2e.sh`：
     - `seed_scenemill_delete_identity()`：优先读取 `DELETE-01.json` 的 `.query.expectedSourceRevision` 作为 seed 的 `sourceRevision`（仅当为空时才回退 `previousSourceChangeId // sourceChangeId`），确保 seed 写入的 revision 与 `DELETE-01` 的 `expectedSourceRevision` 精确对齐！
     - 在 `DELETE-01` 断言通过后，追加一次 `GET /api/v1/rag/json-records/by-external-id` 校验回读结果与删除回执一致（`enabled == false`、`sourceRevision` 一致、`lifecycle.documentState == "TOMBSTONED"`）。
     - 保持默认 `GENERIC` 模式零改动、零回归。

### WP-RAG-4：文档同步、全量验证与双仓联调验收
- **目标文件**：
  - `docs/business-client-integration-zh-CN.md` & `docs/business-client-integration.md`（同步 `DELETE` 严格 CAS、stale `expectedSourceRevision` 优先 409 与 `SINGLE`/`STRICT` 部署矩阵）
  - `docs/verification-baseline-zh-CN.md` & `docs/verification-baseline.md`
  - `docs/drafts/SCENEMILL_FULL_CONTRACT_REMEDIATION_PROGRESS_2026-11-29.md`（唯一进度账本）
  - `docs/drafts/README-zh-CN.md` & `docs/drafts/README.md`
- **验证执行**：
  - `mvn -B -ntp test` 全量单测；
  - `ScenemillSeamContractTest`（无夹具 + 携带星幕新版夹具目录）；
  - 真实 PostgreSQL 集成测试矩阵（含新增 `STRICT` app 角色与 CAS 矩阵 IT）；
  - `BUSINESS_CLIENT_VERIFY_PHASE=real bash scripts/verify-business-client-readiness.sh`；
  - `./scripts/verify-no-pessimistic-locks.sh`、`./scripts/verify-project-docs.sh`、`git diff --check`；
  - 与星幕仓联动跑通 `verify-material-rag-contract.sh --http --readiness` 全量 STRICT 12 项与 SINGLE 回归。

---

## 6. 验证矩阵与红绿证明设计

### 6.1 Spring AI RAG 侧验证矩阵

| 编号 | 覆盖项 | 执行命令 / 范围 | 通过标准 |
|---|---|---|---|
| **V-RAG-1** | 全量后端单测 | `mvn -B -ntp test` | 0 failures / 0 errors |
| **V-RAG-2** | `RAG-REG-01` STRICT app 角色真实 HTTP + PG 集成 | 新增 `TenantStrictAppRoleHttpIntegrationTest`（一次性 PG + `NOSUPERUSER NOBYPASSRLS` 角色） | `/auth/me=200` + 精确 3 个 `allowedCollectionKeys` + platform seed 可写 + `TenantGucDataSource` 包装验证 + GUC 绑定实证 + `SINGLE` 回归通过 |
| **V-RAG-3** | `RAG-REG-02/03` CAS 与同源路径矩阵 | `DocumentMutationExternalCasTailTest` + `JsonbStructuredRecordsPostgresIntegrationTest` + `DocumentLifecyclePostgresIntegrationTest` | 覆盖 stale expected 409、合法重放 200、同 revision 不同 payload 409、batch、DELETE 8 场景、并发删除、墓碑恢复、sync-run 与 relocation |
| **V-RAG-4** | Seam 双模式（带/不带星幕夹具） | `mvn -q -pl spring-ai-rag-core -am -Dtest=ScenemillSeamContractTest [-Dscenemill.fixture.dir=...] test` | 带夹具 17/17 通过；无夹具 5 通过 + 1 条件跳过 |
| **V-RAG-5** | 真实服务就绪门禁 | `BUSINESS_CLIENT_VERIFY_PHASE=real bash scripts/verify-business-client-readiness.sh` | `release-manifest.json` 为 `PASS`，`latestFlywayMigration=86` |
| **V-RAG-6** | 静态/文档/禁锁门禁 | `./scripts/verify-no-pessimistic-locks.sh && ./scripts/verify-project-docs.sh && git diff --check` | 全部退出 0 |

### 6.2 必须执行的红绿证明（防假绿）

| 证明项 | 造红方式（临时且必须还原） | 预期红灯证据 | 还原后绿灯证据 |
|---|---|---|---|
| **RG-RAG-1 BPP/GUC 守卫** | 临时在测试上下文注入未包装 `DataSource` 触发 `TenantModeGuard.verify(STRICT)` | 启动守卫抛出 `IllegalStateException` 拒绝启动 | 恢复包装后 STRICT 启动且 `/auth/me=200` |
| **RG-RAG-2 Stale CAS** | 临时注释 `validateExplicitExpectedSourceRevision` | `CAS-01`（stale expected + same revision）返回 200 导致断言失败 | 恢复后必得 409 且合法重放仍为 200 |
| **RG-RAG-3 DELETE 严格 CAS** | 在 `DELETE-01` 中省略 `expectedSourceRevision` | 真实 HTTP 返回 409 `expectedSourceRevision is required for a new source revision` | 携带匹配 `expectedSourceRevision` 后返回 200 `DELETED` + lookup 一致 |

---

## 7. 发布、兼容与回退

1. **零停机、无迁移变更**：本轮不新增 Flyway 迁移，V86 schema 完全兼容。
2. **发布顺序**：优先发布 Spring AI RAG 修复版（立即消除 STRICT RLS/GUC 故障与 stale CAS 漏洞），再发布星幕修复版（消除 `TENANT_SUSPENDED` 误熔断）。
3. **紧急回退开关**：
   - 若外部旧客户端在迁移过渡期偶发不带 `expectedSourceRevision` 的 `DELETE` 请求，可临时设置 `RAG_DOCUMENT_LIFECYCLE_STRICT_EXTERNAL_CAS=false` 止血，但须记录告警并在客户端补齐后切回 `true`。
   - `SINGLE` 与 `STRICT` 切换遵循既有多租户切换守卫（切回 `SINGLE` 前不得存在非 `default` 凭据）。

---

## 8. 遗留风险与复议触发条件

| 事项 | 当前决策 | 复议触发条件 |
|---|---|---|
| 网络超时后的“同 `sourceRevision` + 旧 `expectedSourceRevision`”重试 | 严格按 CAS 返回 `409`，由客户端执行 `GET /by-external-id` 对账（星幕 `MaterialRagDeliveryWorker` 已具备 409 自动 lookup 对账并判定 `matchesDesired` → `DELIVERED`） | 若未来引入不具备 409 对账能力的第三方弱客户端，可单独评估 `Idempotency-Key` 账本扩展，不弱化 `expectedSourceRevision` 语义 |
| 真实 300k 倾斜语料 HNSW 压测 | 不在本轮契约修复阻塞路径内，维持既有独立跟踪 | 进入多产品大规模共用部署前单独执行 |

---

## 附录：连续三轮系统审查记录（3/3 通过 · v1.1 冻结基线）

- **初审发现与修订（触发重置后重走 3/3）**：
  - 核查 `AsyncConfig` 实现 `AsyncConfigurer` 与 `@EnableAsync` 时，发现除 `scheduledTraceMdcPostProcessor` 外，`AsyncAnnotationBeanPostProcessor` 也会提前解析 `AsyncConfigurer`；已在 WP-RAG-1 明确同步将 `AsyncConfig` 构造器的 `TenantDirectory` 改为 `ObjectProvider<TenantDirectory>`，双管齐下封堵提前实例化路径。
  - 核查 `TenantModeGuard` 既有测试替身构造器，明确生产装配开启 `requireWrappedDataSource=true` 且经 `ObjectProvider<EntityManagerFactory>` 惰性校验 JPA `DataSource`，兼容无 JPA 切片与既有单测。
- **第 1 轮（冷读者自包含与需求闭环）**：逐项核对 `RAG-REG-01/02/03`、`SCENEMILL-01`、双仓共同契约矩阵、SINGLE/STRICT 支持矩阵、基线 SHA、工作包与唯一进度账本定义，所有代码锚点精确到文件路径/类名/方法名且无未收敛开放项。实质性缺陷：**0**。
- **第 2 轮（代码、DB/RLS/CAS/事务与双仓契约可行性）**：逐行核验 `AsyncConfig`、`TenantConfiguration`、`TenantDataSourceBeanPostProcessor`、`TenantGucDataSource`、`TenantModeGuard`、`DocumentMutationService`、`JsonRecordService`、`ExternalDocumentService`、`DocumentRelocationService`、`ScenemillSeamContractTest` 与 `scripts/business-client-contract-e2e.sh`，确认 `validateExplicitExpectedSourceRevision` 覆盖全部外部变更同源路径且与星幕 `DELETE-01` 夹具、`CAS-01` 和 `TENANT-01` 双向一致。实质性缺陷：**0**。
- **第 3 轮（验证门禁、红绿证明、发布回退与交付风险）**：核对 V-RAG-1～V-RAG-6 强制使用 `NOSUPERUSER NOBYPASSRLS` app 角色、覆盖 RG-RAG-1～RG-RAG-3 红绿证明、无 Flyway 迁移与无悲观锁不变量、紧急回退开关与双仓发布顺序。实质性缺陷：**0**。
- **结论**：**连续 3/3 系统审查通过（v1.1 冻结基线），可交付 Spring AI RAG Coding Agent 实施**。
