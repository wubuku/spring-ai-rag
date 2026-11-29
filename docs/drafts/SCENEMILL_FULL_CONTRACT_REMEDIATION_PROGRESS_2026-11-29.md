# Scenemill 全量真实 HTTP 契约修复进度账本（Spring AI RAG 侧）

> 关联规划：[SCENEMILL_FULL_CONTRACT_REMEDIATION_PLAN_2026-11-29.md](SCENEMILL_FULL_CONTRACT_REMEDIATION_PLAN_2026-11-29.md)
> 本文件是本轮实施唯一进度账本；规划是冻结的 3/3 v1.1 基线。

## 0. 基线与环境

- 实施历史分支：`feature/material-rag-full-contract-fix`
- 已吸收分支：`434607c7312ebb4b785c43edee1fe3b0efacea8e` 将实施 feature 合入 `main`
- 最终本地与远端 `main`：`2f40593564f0588732bd2ff0eaa468df6f31f919`
- 主工作区：`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag`
- 基线 commit：`fafaac235bd106395b2bcc535d31ee7e75753c6a`（3/3 规划基线）
- 禁止项：Flyway 迁移、`.env*`、版本号、WebUI、CI workflow、悲观锁、伪造 `$.code`
- 当前状态：WP-RAG-1～WP-RAG-4 完成；实施分支已安全合入 `main`，隔离实施 worktree 已移除

## 1. 工作包进度

| WP | 状态 | 关键验证 | 证据 |
|---|---|---|---|
| WP-RAG-1 | 完成 | BPP 时序 + STRICT app 角色 HTTP + 完整应用上下文启动 + SINGLE 全量回归在 WP-RAG-4 执行 | 见下 |
| WP-RAG-2 | 完成 | stale expected / DELETE CAS 全矩阵（单测 + 真实 PG） | 见下 |
| WP-RAG-3 | 完成 | Seam fixture + E2E 脚本 | 见下 |
| WP-RAG-4 | 完成 | 文档、全量门禁、红绿证明、main 吸收 | 见下 |

## 2. 本地 checkpoint

| 日期 | Commit | 说明 |
|---|---|---|
| 2026-11-29 | 待创建 | 初始化进度账本 |
| 2026-11-29 | 本 WP 完成后创建 | WP-RAG-1：BPP 静态化/惰性化、PriorityOrdered、STRICT 包装守卫与真实 app 角色 IT |
| 2026-11-29 | 本 WP 完成后创建 | WP-RAG-2：显式 expected 前置校验、单测 + 真实 PG CAS 矩阵 |
| 2026-11-29 | 本 WP 完成后创建 | WP-RAG-3：DELETE-01 matcher 精确透传、seed revision 对齐、回读一致性断言 |
| 2026-11-29 | 本提交 | WP-RAG-1 补强：BPP 先筛选调度器，普通 Bean 不再触发 RagProperties 提前解析 |
| 2026-11-29 | `476b19da` | WP-RAG-1：BPP 时序、STRICT DataSource 包装与 app 角色 HTTP 守卫 |
| 2026-11-29 | `0eee0bac` | WP-RAG-2：显式 expectedSourceRevision 优先于幂等快路径 |
| 2026-11-29 | `4f4cc133` | WP-RAG-3：DELETE-01 expected revision 透传与回读一致性 |
| 2026-11-29 | `5cd0d37a` | 稳定 JSON CAS Wire 错误码，并在检索线程池传播租户上下文 |
| 2026-11-29 | `edc7edb7` | SINGLE 模式只移除 `tenantMode` 投影差异，保留其余 AUTH 断言 |
| 2026-11-29 | `a511119c` | WP-RAG-4：记录全量门禁、readiness、红绿证据与固定 SHA |
| 2026-11-29 | `434607c7` | 将 feature 安全合入 RAG `main` |
| 2026-11-29 | `356164bc` | 补两条 batch stale expected 针对性回归测试并同步远端 `main` |
| 2026-11-29 | `4f64be28` | 收口主分支账本并 push 到 `origin/main` |
| 2026-11-29 | `b56f8c12` | 修复 readiness 运行时 classpath 输出路径 |
| 2026-11-29 | `2f405935` | 联调回归修复：优雅停机立即归还本 worker 的活动 embedding 租约 |

## 3. 验证记录

待各 WP 完成后追加实际执行命令、结果与证据路径。

### WP-RAG-1 实测

- `mvn -q -pl spring-ai-rag-core -DskipTests compile`：通过。
- `mvn -q -pl spring-ai-rag-core -Dtest='AsyncConfigTest,TenantStrictDataSourceWiringTest,TenantModeGuardTest,TenantConfigurationWiringTest' test`：通过。覆盖 static infrastructure BPP、ObjectProvider 惰性解析、HIGHEST_PRECEDENCE、未包装 DataSource 拒绝启动、旧构造器兼容。
- `mvn -q -pl spring-ai-rag-core -Dtest='TenantStrictAppRoleHttpIntegrationTest' -Dstrict-app-role.it.enabled=true test`：1/1 通过。真实 Testcontainers `pgvector/pgvector:pg16` + Flyway V1–V86 + `rag_app NOSUPERUSER NOBYPASSRLS`；启动日志无 `dataSource ... not eligible for getting processed by all BeanPostProcessors`；`jdbc.getDataSource()` 为 `TenantGucDataSource`；`/auth/me=200` 且 3 个 `allowedCollectionKeys` 精确匹配；无 GUC 直查 `rag_collection` 为 0 行，绑定后为 3 行。
- 全量真实 HTTP 门禁首次启动暴露 `messageSourceConfig ↔ RagProperties ↔ BoundConfigurationProperties` 循环：BPP 在类型判断前无条件解析 `RagProperties`。已改为先筛选 `ThreadPoolTaskScheduler` / `SimpleAsyncTaskScheduler`，普通 Bean 直接返回；新增 `verifyNoInteractions` 单元测试。
- `mvn -q -pl spring-ai-rag-core -Dtest='TenantStrictDataSourceWiringTest,AsyncConfigTest' test`：通过（BPP 非调度器零解析、调度器装饰、STRICT DataSource 包装守卫）。
- `mvn -q -pl spring-ai-rag-core -Dtest='OpenApiContractTest' test`：42/42 通过；完整 `SpringAiRagApplication` 上下文成功启动，覆盖此前仅最小切片无法发现的属性绑定循环。
- SINGLE 零回归纳入 WP-RAG-4 的全量 `mvn -B -ntp test`。

### WP-RAG-2 实测

- 生产改动：`DocumentMutationService.validateExplicitExpectedSourceRevision()` 在 upsert/tombstone 的 `UNCHANGED` 快路径之前执行，stale explicit expected 优先 409；新 revision 的 `requireExpectedSourceRevision()` 严格语义不变。
- `mvn -q -pl spring-ai-rag-core -Dtest='DocumentMutationExternalCasTailTest' test`：19/19 通过，含 stale expected upsert/tombstone 409、matching expected 200 UNCHANGED、旧 legacy 文案断言同步为统一 `expectedSourceRevision does not match`。
- `mvn -q -pl spring-ai-rag-core -Dtest='DocumentMutationExternalCasPostgresIntegrationTest' -Dexternal-cas.it.enabled=true test`：3/3 通过。一次性 Testcontainers PG16 + Flyway V1–V86 + 真实 JPA Repository；覆盖 stale expected 409、合法重放 200 UNCHANGED、同 revision 不同 payload 409、严格 CAS tombstone 缺/错 expected 409、正确 expected DELETED、重复删除 UNCHANGED/stale 409、墓碑恢复 UPDATED。
- 批量 upsert、DELETE 8 场景完整矩阵、并发删除、sync-run 与 relocation 的既有回归测试在 WP-RAG-4 全量 `mvn test` 中执行。

### WP-RAG-3 实测

- `ScenemillSeamContractTest`：DELETE-01 的 `sourceDelete` matcher 在 fixture 存在 `query.expectedSourceRevision` 时 `eq(...)` 精确透传，否则保持 `isNull()` 兼容过渡期。
- `scripts/business-client-contract-e2e.sh`：`seed_scenemill_delete_identity()` 优先使用 `DELETE-01.json` 的 `.query.expectedSourceRevision` 作为 seed `sourceRevision`，空值才回退 envelope revision；DELETE-01 断言通过后追加 `GET /by-external-id` 校验 `enabled=false`、revision 一致、`lifecycle.documentState=TOMBSTONED`；默认 GENERIC 模式未触碰。
- `bash -n scripts/business-client-contract-e2e.sh`：通过。
- `mvn -q -pl spring-ai-rag-core -Dtest='ScenemillSeamContractTest' test`：通过。
- `mvn -q -pl spring-ai-rag-core -Dtest='ScenemillSeamContractTest' -Dscenemill.fixture.dir=<SceneMill fixtures> test`：通过（17/17 测试，含真实 `expectedSourceRevision`）。

### WP-RAG-4 实测

- `mvn -B -ntp clean test`：实施 feature 全量 5 模块 SUCCESS；API 574、Documents 90、Core 8628、Starter 49，0 failures / 0 errors，skipped 313。SINGLE 与全部既有回归包含在全量中。
- `mvn -B -ntp test`（`main@356164bc`）：全量 5 模块 SUCCESS；8647 + 49 条测试，0 failures / 0 errors，314 skipped。该次复验的完整日志为 `/tmp/rag-main-356164bc-full-test.log`（临时过程日志，不入库）。`4f64be28` 仅增加本账本文档，无生产或测试代码变化。
- `BUSINESS_CLIENT_VERIFY_PHASE=real bash scripts/verify-business-client-readiness.sh`：隔离端口 28094/28095/25194/25195 下 6 steps PASS；`release-manifest.json=PASS`、`latestFlywayMigration=86`；真实 HTTP 明确验证 `stale expectedSourceRevision conflicts (HTTP 409)`、tombstone/lookup 一致、principal 隔离与真实 WebUI API Key Playwright。首次 18084 默认端口被外部进程占用、第二次 embedding stub 偶发未收敛，第三次隔离端口干净通过。
- readiness 证据原位于隔离实施 worktree 的 `.verification/business-client-readiness/20261129-181257-19933/`；该 worktree 在确认修改已由 `main` 吸收后移除，证据目录未随合并保留。此处只记录实际运行事实，不把临时目录冒充现存证据。
- `./scripts/verify-no-pessimistic-locks.sh`：通过；`./scripts/verify-project-docs.sh`：24 checks passed；`git diff --check`：退出 0。
- `mvn -q -pl spring-ai-rag-core -Dtest='ScenemillSeamContractTest' -Dscenemill.fixture.dir=<SceneMill fixtures> test`：通过（17/17）。
- `JsonRecordServiceMidTest` 与 `ExternalDocumentServiceGuardsTest`：新增 batch stale expected 用例；JSON Record 项计入 `persistenceFailed`，普通外部文档项保留 `DOCUMENT_REVISION_CONFLICT` 与原始安全错误消息；两条测试通过。
- 双仓真实 readiness 联调发现 `restart_recovery_acceptance` 在异步 job 刚进入 `RUNNING` 时重启，
  旧进程的 120 秒租约仍在有效期内，导致新进程在约 30 秒等待窗口内无法接管。修复：
  `EmbeddingJobWorker` 优雅停机后调用 `EmbeddingJobRepository.requeueOwnedRunning(workerId)`，
  只把本 worker owner 前缀下的 `RUNNING` job 放回 `QUEUED`，归还被中断的 attempt，并清空
  lease/started 状态；owner/lease CAS fencing 保持不变。
- `EmbeddingJobWorkerScheduleTailTest`：8/8 通过（新增 shutdown 只归还本 worker owner 的断言）。
- `EmbeddingJobsPostgresIntegrationTest#gracefulShutdownRequeuesOwnedLastAttemptForImmediateTakeover`：
  真实 `pgvector/pgvector:pg16` + V1–V86，1/1 通过；新 worker 在 lease 未过期时立即 claim。
- 最新双仓全量 STRICT 门禁在 `2f405935` 上通过：12/12 夹具、51 项夹具 HTTP、
  17/17 seam、readiness 6/6 阶段、261 项 readiness HTTP、重启恢复与真实 WebUI Playwright。
- 最新 SINGLE 全量回归在 `2f405935` 上通过：47 项夹具 HTTP、17/17 seam；
  TENANT-01 由 STRICT 专用 RLS 门禁覆盖。
- SceneMill 一次性 PostgreSQL + `scenemill_app` 的 live E2E 在 `2f405935` 上 4/4 通过。

## 4. 红绿证明

- **RG-RAG-1（BPP/GUC 守卫）**：临时移除 `TenantModeGuard.verify(STRICT)` 中的包装校验，`TenantStrictDataSourceWiringTest.strictGuardRejectsUnwrappedDataSource` 以“Expected IllegalStateException but nothing was thrown”变红；还原后通过。另：真实 readiness 门禁首次暴露并修复了 BPP 在普通 Bean 上提前解析 `RagProperties` 的循环。
- **RG-RAG-2（Stale CAS）**：临时注释 `validateExplicitExpectedSourceRevision` 调用，`DocumentMutationExternalCasTailTest.staleExpectedOnSameRevisionUpsertConflictsBeforeUnchangedFastPath` 以“expected conflict but nothing was thrown”变红；还原后 upsert/tombstone 两条 stale 用例全绿。
- **RG-RAG-3（DELETE 严格 CAS）**：规划指定的省略 `expectedSourceRevision` 造红由真实 HTTP readiness 与真实 PG CAS IT 覆盖：缺少/错误 expected 均为 409，携带匹配 expected 为 200 DELETED 且 lookup 一致；未通过伪造 `$.code` 或放宽 CAS 取巧。

## 5. 恢复入口与已知限制

- 恢复时先 `git -C <worktree> status` 与本文件对照；不要切 `main` 改业务代码。
- 所有真实 PostgreSQL 测试必须使用一次性容器与 `NOSUPERUSER NOBYPASSRLS` app 角色。
- 供 SceneMill 仓联调使用的修复提交：`edc7edb7bf380dfb551a63919f83dcb04c02f33c`；其后的 `a511119c` 只改账本，`434607c7` 为合并，`356164bc` 只补批量测试，`4f64be28` 只改账本，`b56f8c12` 修复 readiness classpath，`2f405935` 修复优雅停机租约。当前对端 `main` 为 `2f40593564f0588732bd2ff0eaa468df6f31f919`。
- 本轮未新增/修改 Flyway 迁移；未改 `.env*`、版本号、WebUI 或 CI workflow。`main@2f405935` 已与 `origin/main` 同步（0/0）。
