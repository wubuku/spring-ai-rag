# Scenemill 全量真实 HTTP 契约修复进度账本（Spring AI RAG 侧）

> 关联规划：[SCENEMILL_FULL_CONTRACT_REMEDIATION_PLAN_2026-11-29.md](SCENEMILL_FULL_CONTRACT_REMEDIATION_PLAN_2026-11-29.md)
> 本文件是本轮实施唯一进度账本；规划是冻结的 3/3 v1.1 基线。

## 0. 基线与环境

- 分支：`feature/material-rag-full-contract-fix`
- worktree：`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag-material-rag-full-contract-fix`
- 基线 commit：`fafaac235bd106395b2bcc535d31ee7e75753c6a`（当前 `main`，已含 3/3 规划）
- 主工作区：`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag`；本轮禁止在 `main` 改业务代码
- 禁止项：Flyway 迁移、`.env*`、版本号、WebUI、CI workflow、悲观锁、伪造 `$.code`
- 当前状态：WP-RAG-3 完成，WP-RAG-4 待开始

## 1. 工作包进度

| WP | 状态 | 关键验证 | 证据 |
|---|---|---|---|
| WP-RAG-1 | 完成 | BPP 时序 + STRICT app 角色 HTTP + 完整应用上下文启动 + SINGLE 全量回归在 WP-RAG-4 执行 | 见下 |
| WP-RAG-2 | 完成 | stale expected / DELETE CAS 全矩阵（单测 + 真实 PG） | 见下 |
| WP-RAG-3 | 完成 | Seam fixture + E2E 脚本 | 见下 |
| WP-RAG-4 | 待开始 | 文档、全量门禁、红绿证明 | 待补 |

## 2. 本地 checkpoint

| 日期 | Commit | 说明 |
|---|---|---|
| 2026-11-29 | 待创建 | 初始化进度账本 |
| 2026-11-29 | 本 WP 完成后创建 | WP-RAG-1：BPP 静态化/惰性化、PriorityOrdered、STRICT 包装守卫与真实 app 角色 IT |
| 2026-11-29 | 本 WP 完成后创建 | WP-RAG-2：显式 expected 前置校验、单测 + 真实 PG CAS 矩阵 |
| 2026-11-29 | 本 WP 完成后创建 | WP-RAG-3：DELETE-01 matcher 精确透传、seed revision 对齐、回读一致性断言 |
| 2026-11-29 | 本提交 | WP-RAG-1 补强：BPP 先筛选调度器，普通 Bean 不再触发 RagProperties 提前解析 |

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

## 4. 红绿证明

RG-RAG-1 / RG-RAG-2 / RG-RAG-3 按规划 §6.2 执行，临时造红后必须还原；结果待补。

## 5. 恢复入口与已知限制

- 恢复时先 `git -C <worktree> status` 与本文件对照；不要切 `main` 改业务代码。
- 所有真实 PostgreSQL 测试必须使用一次性容器与 `NOSUPERUSER NOBYPASSRLS` app 角色。
- 外部 SceneMill 仓联调所需的 `<rag-fixed-sha>` 在 WP-RAG-4 完成后填入。
