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
| WP-MVP-6 | ✅ 完成 | ~35m | 新旧 compose config、env 消费者、真实 PG 角色 init/权限、运营控制台镜像与 nginx 校验全绿 |
| WP-MVP-7 | ✅ 完成 | ~23m | PG16 版本矩阵 88 migrations / 48 private RLS tables PASS；倾斜 HNSW Recall@10 1.0000、P95 14.891ms、计划命中 HNSW |
| WP-MVP-8 前置 | ✅ 完成 | ~45m | 真实 `rag_app`（NOSUPERUSER NOBYPASSRLS）STRICT HTTP 建 Collection 写入绑定 `tenant_id`；跨租户不可见；实体/raw SQL 写入租户绑定补齐；应用无 DDL 启动边界已验证 |
| WP-MVP-8 | ✅ 完成 | ~70m | 一次性 PG16 + `rag_app` STRICT HTTP 三角色闭环；双端 Real Playwright 2+3 全绿；suspend/resume 403→200；RLS 红绿与审计 `seq DESC` 通过 |
| WP-MVP-9 | ✅ 完成 | ~55m | 双语文档与门禁注册落盘；REST 通配端点文档漂移已修正；`verify-project-docs.sh` 与 `verify-project-tests.sh`（76 checks）全绿 |
| WP-MVP-10 | ✅ 完成 | ~145m | 空杯全量回归与双前端复验全绿；修复重启后 embedding job 恢复唤醒、TENANT_ADMIN 轮换 ADMIN 提权缺口与 TENANT_USER 解锁落地页；第二轮审查发现的 staged 生命周期、索引门禁与 init SQL 缺陷已修复；第三轮 R2/R3 为 0 findings，R1 最后发现的契约文档与 E2E provenance 问题已修复并在 clean HEAD 复跑通过 |

## 2. Checkpoint

| 时刻 | Commit | 说明 |
|---|---|---|
| 开工 | `3b992d0b` | 规划 + 账本落盘 |
| WP-MVP-1 完成 | `491ffbb7` | bootstrapRole 全链路（Command→SqlExecutor→Lifecycle→ApiKeyService→OperatorConsole）+ 聚合/合规修复 |
| WP-MVP-2 完成 | `4cb5f5c7` | TENANT_ADMIN CREDENTIAL 租户隔离、防提权、最后 ADMIN 保护与真实 PG 验证 |
| WP-MVP-3 完成 | `67af80fd` | 租户自助只读配额/用量端点 |
| WP-MVP-4 完成 | `90dbc3c7` | 运营控制台内存凭据解锁与真实/Mock 切换 |
| WP-MVP-5 完成 | `3551756d` | 客户 WebUI 三角色解锁、角色导航与配额显隐 |
| WP-MVP-6 完成 | `a1814105` | 多租户生产 compose、三角色初始化与运营控制台托管 |
| WP-MVP-8 前置 | `0d14b832` | STRICT 真实 HTTP 写入租户绑定 + app 角色无 DDL 索引启动边界 |
| WP-MVP-8 | `01b15c11` | 真实三角色 E2E、生产条件装配修复、初始化 SQL 幂等修复 |
| WP-MVP-9 | `1ae85d4e` | 双语文档、三角色契约与真实 STRICT 门禁注册 |
| WP-MVP-10 门禁加固 | `8211cb3d` | E2E 可达性、架构债务基线、测试可见性与稳定错误码覆盖 |
| WP-MVP-10 启动恢复修复 | `55de241e` | 启动时唤醒遗留 embedding job，修复重启后任务不收敛 |
| WP-MVP-10 权限边界修复 | `97757b21` | TENANT_ADMIN 仅可轮换 NORMAL；ADMIN 轮换统一由运营方执行 |
| WP-MVP-10 WebUI 落地修复 | `8ae8c005` | TENANT_USER 解锁后进入 `/chat`，同步静态产物与回归测试 |
| 最终账本首检 | `7eb49089` | 记录全量回归、双真实门禁与首轮审查前状态 |
| 分阶段轮换提权修复 | `bae5b217` | R1/R2 发现 staged rotation 可取得 ADMIN 明文；补真实 PG 403/404 用例 |
| 生产 bootstrap 加固 | `cf6a0c2d` | R3 发现索引脚本事务化与 init SQL 弱密码/回显风险；补 STRICT E2E 门禁 |
| 第二轮边界补强 | `7005494c` | R2 发现 TENANT_ADMIN 可 complete/cancel 既有 ADMIN rotation；统一限制为 NORMAL 并补 PG 用例 |
| 索引/init SQL 修复 | `bfb26ffd` | R3 发现外层 format 转义错误与 compose/bootstrap 读不到 custom GUC；改为 SQL 层 fail-closed |
| 初始化输出加固 | `bdc40513` | set_config 结果改用 `\\gset`，避免受控密码回显 |
| 索引三态验证 | `6fc38b1b` / `a9160d31` | E2E 覆盖 happy、wrong-predicate negative、idempotent recovery，全绿 |
| 第三轮文档/证据收口 | `e6224013` | staged rotation 双语文档与实现一致；E2E summary 记录 branch/commit/tree |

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

### WP-MVP-6（完成）

- 新增 `docker/init-multi-tenant-roles.sql`：幂等创建 `rag_migrator` / `rag_app`，
  两者均 `NOSUPERUSER NOBYPASSRLS NOINHERIT`；密码只从环境读取；由超级用户一次性
  创建扩展，迁移角色保留 DDL 权限，应用角色无 public schema CREATE 权限。
- 新增 `docker/docker-compose.multi-tenant.yml`：原单租户 compose 零改动。PG 初始化后由
  `flyway/flyway` 以 `rag_migrator` 独立迁移，应用以 `rag_app` 启动并关闭自身 Flyway；
  `RAG_TENANT_MODE=STRICT`，运营控制台默认仅绑定 `127.0.0.1:5174`。
- 新增运营控制台多阶段 Dockerfile、nginx 同源 `/api` 代理和安全响应头；镜像已实际构建并
  启动验证首页与 nginx 配置。
- 新增 `scripts/bootstrap-multi-tenant-prod.sh`：受控 env 文件、必填密钥/长度校验、
  compose config、PG 健康等待、角色初始化幂等重跑、迁移、服务健康等待。
- `.env.example` 增量登记 4 个有真实消费者的多租户变量；旧 compose 未改。
- `docs/testing-guide*.md` 尚未登记 WP6 命令，留待 WP9 成对文档收口。

验证：

- `node scripts/verify-env-example-consumers.mjs` → 42 declared / PASS。
- `docker compose -f docker/docker-compose.yml config --quiet` → PASS。
- `docker compose -f docker/docker-compose.multi-tenant.yml config --quiet` → PASS。
- `scripts/bootstrap-multi-tenant-prod.sh --check` → PASS。
- 真实 `pgvector/pgvector:pg16` init：角色属性 `false:false:false`（非 superuser /
  NOBYPASSRLS / NOINHERIT）；`rag_migrator` 建表后 `rag_app` 可读写；
  `rag_app` 自建表被 `permission denied for schema public` 拒绝。
- `docker build ... spring-ai-rag-operator-console:wp6-check` → PASS；容器首页 200，
  `nginx -t` 通过。

### WP-MVP-7（完成）

- `scripts/verify-postgres-version-matrix.py` 从硬编码 V74 升级为“至少 V88”，并从
  `TenantTableCatalog` 动态读取租户表清单；V80+ 逐表断言 `TENANT_PRIVATE` 的
  `ENABLE + FORCE`、唯一规范 `tenant_isolation` 策略和 `PLATFORM_GLOBAL` /
  `CREDENTIAL` 的 RLS 排除项。
- 新增 `TenantSkewedHnswRecallPostgresIntegrationTest`：80% / 15% / 5% 大中小租户、
  默认 20k 行（可扩到 300k）、真实 PG16 + pgvector 0.8.7、独立 `rag_app`
  `NOBYPASSRLS` 角色；强制会话级 `hnsw.iterative_scan=relaxed_order`、
  `hnsw.max_scan_tuples=200000`、`hnsw.ef_search=100`。
- 小租户查询取自真实行向量并加 `N(0,0.002)` 扰动；精确顺序扫描作为 Recall 真值，
  近似路径必须命中 Embedding Profile HNSW。
- 实测 20k：`Recall@10=1.0000`、HNSW P95 `14.891 ms`、`planUsesHnsw=true`。
- PG16 矩阵实测：PostgreSQL 16.15、pgvector 0.8.7、88 migrations、
  48 张 private RLS 表、0 missing / 0 not-forced / 0 bad-policy、非私有表 0 误开。
- 新套件已登记到 `scripts/verify-gated-it.sh`，双语测试指南已登记命令与 300k 扩展方式；
  双语 PostgreSQL 支持矩阵已移除“矩阵仍是旧 RLS 探针”的过期说明。

### WP-MVP-8 前置（完成）

**发现（真实 STRICT 阻塞）**：JPA 实体 `RagCollection` / `RagDocument` / `RagEmbedding` /
`RagDocumentVersion` 等未映射 `tenant_id`，JPA INSERT 会落数据库默认 `default`；当 GUC 为
`acme` 时被 V80 `WITH CHECK` 拒绝。原 STRICT IT 主要用超级用户预置数据，只验证读取，
未覆盖业务 HTTP 新建写入。另一个生产启动风险是 `EmbeddingProfileBootstrap` 以 `rag_app`
执行 `CREATE INDEX CONCURRENTLY`，而生产 app 角色无 DDL 权限。

**修复**：

- 新增 `TenantPrivateEntity` 基类，在 JPA `@PrePersist` / `@PreUpdate` 从
  `TenantContext` 显式绑定 `tenant_id`；无上下文时保留数据库 `default` 兼容 SINGLE。
- 已接入 `RagCollection`、`RagDocument`、`RagEmbedding`、`RagDocumentVersion`、
  `CollectionProvisioningOperation`、`RagChatHistory`、`RagRetrievalLog`、
  `RagRetrievalEvaluation`、`RagUserFeedback`、`RagAbExperiment`、`RagAbResult`、
  `FsFile`、`FsImportBatch`。
- raw SQL 写入显式绑定租户：embedding 批量写入、embedding state、embedding jobs、
  keyword chunks/local index state、文档 source namespace/idempotency、sync run/item、
  chat reference/summary/turn operation、feedback document reference。
- `EmbeddingProfileBootstrap` 新增 `rag.embedding.manage-profile-indexes`（默认 `true`，
  单租户零破坏）。多租户 compose 设为 `false`：应用只读验证已由受控 DDL 角色准备的
  HNSW 索引，不提升 `rag_app` 权限。
- 新增 `scripts/prepare-multi-tenant-embedding-index.sh`，由 `rag_migrator` 在迁移后、
  应用启动前预注册活动 Profile 并预建部分 HNSW；bootstrap 主脚本已接入该步骤。

**验证**：

- `mvn ... -Dtest='EmbeddingPersistenceServiceTest,KeywordIndexPersistenceServiceTest,...' test`
  → 363 tests / 0 failures / 13 skipped（gated PG 默认跳过）。
- `TenantStrictAppRoleHttpIntegrationTest` 启用真实 Testcontainers PG16 +
  `rag_app NOSUPERUSER NOBYPASSRLS` → 2 tests / 0 failures / 0 skipped；HTTP 新建
  Collection 写入 `tenant_id=scenemill-prod`，同租户可见、其他租户 GUC 不可见。
- `EmbeddingProfileBootstrapTest,EmbeddingProfileIndexManagerTest` → 12 tests / 0 failures；
  默认 `manageProfileIndexes=true` 仍调用 `ensureIndex`，生产只读模式调用
  `requireIndexReady` 且不执行 DDL。
- `node scripts/verify-env-example-consumers.mjs` → 43 declared / PASS。
- `bash -n` 新脚本与 bootstrap 脚本 → PASS；带必需 env 的
  `docker compose -f docker/docker-compose.multi-tenant.yml config --quiet` → PASS。
- `git diff --check` → PASS。

**实际墙钟偏差**：WP1–7 合计约 235m，计划 425–540m，提前约 45–56%；主要因为多项
门禁复用已有容器与测试基础设施。新增真实 STRICT 写入缺口属原计划未列出的关键前置，
本 checkpoint 已单独落账。

### WP-MVP-8（完成）

- 新增 `scripts/verify-multi-tenant-mvp-e2e.sh`：一次性 PG16 + pgvector、`rag_migrator`
  迁移、`rag_app NOSUPERUSER NOBYPASSRLS` 启动、mock OpenAI provider、隔离端口
  `18094`/`15174`、STRICT、真实双端 Playwright 和失败路径自动回收。
- 新增双端真实 spec：运营控制台验证租户 Key 拒登与 ROOT 解锁；客户 WebUI 验证
  `TENANT_ADMIN` 管理导航、`TENANT_USER` 业务导航与受限集合可见性。
- HTTP 闭环：运营方开户 `acme`/`beta` + `ADMIN` Key；acme ADMIN 签发 NORMAL Key；
  两租户各自建 Collection；acme 读 beta Collection 返回 404；月/日配额生效；
  租户 Key 访问 `/operator/**` 403；NORMAL 访问 `/api-keys` 403；
  暂停后 `/collections`、`/v1/chat/completions`、`/auth/me` 均 403；
  恢复后 collections/chat 恢复 200。
- V86 审计按 `targetTenantId=acme` 查到 create、至少 2 次 key issue、quota、
  suspend、resume，且 `seq` 严格倒序；真实无 GUC 的 `rag_app` 读
  `rag_collection` 为 0 行。

**过程中发现并修复的真实缺陷**：

- `docker/init-multi-tenant-roles.sql` 使用 PostgreSQL 不支持的
  `GRANT SELECT ON TABLE IF EXISTS`；改为 `information_schema` 检查后的幂等 `DO` 块。
- 普通扫描配置 `TenantConfiguration` 上的 `@ConditionalOnBean` 在完整应用上下文里
  早于 JDBC 自动配置评估，导致 `TenantLifecycleService` / `OperatorConsoleService`
  静默不装配，生产运营端点 404。移除这些不可靠条件，改为显式依赖注入并在缺失时
  启动失败。
- `OperatorConsoleController` 同样因 `@ConditionalOnBean` 条件阶段差异未注册；
  改为显式注入，避免生产静默少路由。

**验证**：

- `./scripts/verify-multi-tenant-mvp-e2e.sh` → PASS；运营台 Real Playwright
  `2 passed`，客户 WebUI Real Playwright `3 passed`；审计与生命周期证据
  `.verification/multi-tenant-mvp-e2e/20261203-161658/summary.md`。
- `BUSINESS_CLIENT_VERIFY_PHASE=real bash scripts/verify-business-client-readiness.sh`
  默认端口 18084 被仓库外长驻服务占用；使用隔离端口
  `18184/18185/15284/15285` 重跑 → PASS：6 个阶段、261 项 HTTP 契约断言、
  真实 WebUI `1 passed`，证据
  `.verification/business-client-readiness/20261203-165416-39620/summary.md`。
- `./scripts/verify-gated-it.sh EmbeddingJobsPostgresIntegrationTest` →
  `10 tests / 0 failures / 0 skipped`。after-commit 用例此前因 WP8 新增的
  租户一致性断言而缺少真实请求作用域；现已按 SINGLE/default 请求语义建立
  `TenantContext`，未削弱生产 fail-closed 检查。
- 共享集合 `ASYNC` 在 create→update→tombstone→restore 期间发生文档快照替换时，
  旧 job 原被误记为永久失败，阻断恢复后的 fresh 收敛。现在快照 CAS 冲突优先
  尝试按旧结果成功收口，失败则记为 `STALE`，不再 `NON_RETRYABLE`；新增单元
  回归 `documentSnapshotChangeEndsStaleInsteadOfPermanentFailure`，readiness
  连续两处 `ASYNC embedding converged to fresh` 实测通过。

### WP-MVP-9（完成）

- 成对更新 REST API、部署、验证基线和 drafts 导航，登记三角色权限矩阵、
  `/tenant/quota`、运营端点、CREDENTIAL 表显式隔离和 `403 TENANT_SUSPENDED`
  稳定错误位置。
- `DEPLOYMENT.md` 更新 Flyway 范围为 V1–V88，并补充多租户 compose、
  `rag_migrator`/`rag_app`、运营控制台托管和三角色边界。
- 验证基线新增多租户生产级 MVP 实测；PG 版本矩阵 RLS 探针从“脚本漂移”
  更正为“已修复”。
- 双语测试指南登记一次性真实 STRICT 三角色门禁；`scripts/gate-registry.mjs`
  将其登记为 manual 长跑门禁。

验证：

- `./scripts/verify-no-pessimistic-locks.sh` → PASS。
- `./scripts/verify-project-docs.sh` → PASS；首轮发现的
  `/api/v1/rag/api-keys/**` 文档漂移已改为实际管理端点前缀。
- `./scripts/verify-project-tests.sh` → PASS；仓库门禁链 76 checks passed。
- `git diff --check` → PASS。

### WP-MVP-10（完成）

**空杯全量回归**

- `mvn -B -ntp clean test` → `BUILD SUCCESS`：API 572、Documents 90、
  Core 8682（325 个 gated PostgreSQL 测试按设计跳过）、Starter 49；
  0 failures / 0 errors。
- 全 reactor 合计 9393 项测试；测试可见性确认 1127 个 class、8682 个 test、
  325 个 skip，没有测试类静默消失。
- `./scripts/verify-project-tests.sh` → 76 checks passed。
- `./scripts/verify-project-docs.sh` → 24 checks passed。
- `./scripts/verify-no-pessimistic-locks.sh` → PASS。
- `git diff --check` → PASS。

**双前端最终复验**

- 运营控制台：`npx tsc --noEmit`、`npm run build`、Mock Playwright
  `7 passed`。
- 客户 WebUI：`npx tsc -b`、20 项 lint/设计门禁、93 files / 1155 tests、
  20 files / 525 design-system tests、production build、静态产物 `diff -r`
  与性能预算全绿；最终静态 bundle 首屏 gzip 132.6 KB，FCP 2500 ms。

**真实长跑发现并修复**

- 单租户 readiness 首轮复跑发现：服务重启后遗留 `QUEUED` 任务，
  `EmbeddingJobWorker` 只依赖新的提交事件与下一次固定周期扫描；
  30 秒验收窗口内没有恢复唤醒。这不是测试阈值问题，而是真实恢复缺口。
- `EmbeddingJobWorker` 新增 `@PostConstruct` 启动恢复唤醒，复用既有合并调度、
  租约 claim 和 fail-closed 租户校验；不新增锁，不改变任务状态机。
- 新增 `startupInitializationScansJobsLeftByPreviousProcess` 单元覆盖。
- Worker 定向与真实 PG 任务套件：41 tests / 0 failures / 10 gated skips；
  `EmbeddingJobsPostgresIntegrationTest` 在真实 PostgreSQL 上
  10 tests / 0 failures / 0 skipped。
- 修复后单租户 readiness：6 steps passed、261 HTTP contract checks、
  Real WebUI `1 passed`，`durable asynchronous embedding converges after restart`
  通过；证据
  `.verification/business-client-readiness/20261203-175931-55340/summary.md`。
- 修复后真实 STRICT 三角色 E2E：运营台 Real Playwright `2 passed`、
  客户 WebUI Real Playwright `3 passed`；跨租户隔离、配额、暂停 403、
  恢复 200、审计 `seq DESC` 与 RLS 红绿证明通过；证据
  `.verification/multi-tenant-mvp-e2e/20261203-181617/summary.md`。

**最终安全审查修复**

- 只读安全审查发现：原实现允许 TENANT_ADMIN 轮换本租户 ADMIN，从而取得新的
  ADMIN 明文，形成事实上的自助提权。`rotateKeyForTenant` 现仅允许 NORMAL；
  本租户 ADMIN 返回 `403 FORBIDDEN`，跨租户目标仍返回 `404 NOT_FOUND`，
  运营方保持 ADMIN 轮换权。
- 新增 Controller→Service 真实 PostgreSQL 测试，确认拒绝轮换后原 ADMIN Key
  仍可用；真实 PG 隔离套件由 5 项扩展到 6 项，`6/6` 全绿。
- 双语 REST API 文档明确写出上述权限边界。
- 普通用户解锁审查发现 `Unlock` 仍可能落到 `/dashboard`。现在 `unlock()`
  返回本次认证角色快照，成功后 `TENANT_USER` 无条件进入 `/chat`；已有
  解锁态按当前角色跳转，ROOT/TENANT_ADMIN 保持 `/dashboard`。
- 新增 ROOT、TENANT_ADMIN、TENANT_USER 三类解锁落地回归；相关认证测试
  `20/20` 全绿。

**只读审查发现与修复后的复验**

- R1/R2 独立发现同一高危缺口：即时轮换已禁用 ADMIN 后，租户管理员仍可
  staged rotation 本租户 ADMIN 并取得新明文。已在 Service 层前置拒绝，
  `prepareRotationForTenant` 本租户 ADMIN 返回 `403`，跨租户仍 `404`；
  Controller 级真实 PostgreSQL 用例确认原 ADMIN Key 继续可用。
- R3 发现两个 Medium 部署缺陷：生产索引准备脚本把
  `CREATE INDEX CONCURRENTLY` 放进事务且未接 E2E；compose 直连 init 路径
  可绕过密码长度校验。已拆分事务外索引执行、强制校验活动 partial HNSW
  `indisvalid` 与谓词，把 compose 依赖改为
  `migrate: service_completed_successfully`，并在 SQL 层 fail-closed 校验
  24 字符密码。STRICT E2E 现在真实调用生产准备脚本，并加入弱密码负向断言。
- R3 还发现 psql `\quit` 不保证非零退出；已避免依赖该语义，改为数据库
  错误 fail-closed，并在 E2E 断言错误文本。
- R1 第二轮确认 staged prepare 权限边界 0 findings，但指出 clean-HEAD
  证据与索引校验 fail-open 问题；R2 确认明文泄漏已封堵，但发现租户管理员
  仍可查看/完成/取消运营方预创建的 ADMIN rotation；R3 发现外层动态 SQL
  format 转义错误和 compose/bootstrap 读不到 custom GUC。
- 上述问题已修复：tenant 作用域的 rotation get/complete/cancel 同样要求
  目标为 NORMAL；生产索引有效性改为 PL/pgSQL 异常 fail-closed；init SQL
  通过 `\getenv` + `set_config` 传入会话 GUC 并用 `\\gset` 抑制输出；
  compose/bootstrap 无需 PGOPTIONS 注入密码。
- E2E 新增 profile index 三态验证：happy、wrong-predicate negative、
  idempotent recovery 全部通过。

**第二轮修复后、第三轮复核前门禁（HEAD `a9160d31`，初始树 CLEAN）**

- 真实 PG 隔离套件：`8/8`，0 skipped。
- 真实 STRICT E2E：运营台 `2/2`、客户 WebUI `3/3`；暂停/恢复、审计、RLS、
  越权拒绝与索引三态全部通过；证据
  `.verification/multi-tenant-mvp-e2e/20261203-190059/summary.md`。
- 单租户 readiness：6 steps、261 HTTP contract checks、Real WebUI `1/1`、
  重启后异步 embedding 收敛；证据
  `.verification/business-client-readiness/20261203-190217-76616/summary.md`。
- 全量后端 `mvn clean test`：API 572、Documents 90、Core 8684
  （327 gated skips）、Starter 49；合计 9395，0 failures / 0 errors。
- 最终仓库门禁：project tests `76 checks`、project docs `24 checks`、
  no pessimistic locks PASS、`git diff --check` PASS。

**第三轮只读复核与最终修正**

- R2 与 R3 分别对安全生命周期修复和生产索引/init SQL 修复给出
  `0 findings`；R3 另通过真实 PG16 实测确认 happy、幂等、wrong-predicate、
  弱密码和含单引号密码路径，均无明文泄漏。
- R1 确认权限边界与功能无旁路，但发现 staged endpoint 旧段落仍写
  “仅 environment root”，与三角色契约冲突；同时 STRICT E2E summary 缺少
  commit/tree provenance。已将双语 staged 契约改为“ROOT 全局；租户管理员仅
  本租户 NORMAL；ADMIN lifecycle 仅运营方”，并让 E2E summary 记录
  branch、commit 与 initial tree。
- R2 指出的 WP10 墙钟不一致也已修正。
- 最终修正提交 `e6224013` 在初始树 `CLEAN` 下复跑真实 STRICT E2E：
  profile index 三态通过，运营台 `2/2`、客户 WebUI `3/3`，生命周期、RLS、
  审计与越权拒绝全部通过；证据
  `.verification/multi-tenant-mvp-e2e/20261203-191454/summary.md`。
- 三轮只读审查收口：R1/R2/R3 均无剩余实质缺陷。

**实际墙钟对比**

WP1–10 实际合计约 557 分钟（含并行重试和真实验证），计划
570–720 分钟；偏差约 −2%，方向为提前完成，未以削减范围换时间。
其中 WP1–9 约 412 分钟，WP10 约 145 分钟。

## 4. 红绿证明

| 证明 | 结果 | 证据 |
|---|---|---|
| 去掉租户过滤必红 | PASS | 真实 `rag_app` 无 GUC 查询 `rag_collection` 返回 0；同租户 HTTP 200，跨租户 404 |
| 租户 Key 解锁运营台 403 | PASS | Real Playwright 租户 Key 停留解锁页并显示无权提示 |
| NORMAL 直调管理面 403 | PASS | `/api/v1/rag/api-keys` 与 `/operator/tenants` 均 HTTP 403 |
| TENANT_ADMIN 轮换本租户 ADMIN 被拒 | PASS | 新增真实 PG Controller 用例断言 `403`，原 ADMIN 仍可认证 |
| TENANT_ADMIN 操作既有 ADMIN staged rotation 被拒 | PASS | 真实 PG 用例断言 get/complete/cancel 均 `403`，ROOT 全局仍可查看且 PENDING |
| 生产 profile HNSW wrong-predicate 必红 | PASS | E2E 破坏谓词后 prepare 非零失败，随后恢复重建成功 |
| TENANT_USER 解锁落地 `/chat` | PASS | ROOT / TENANT_ADMIN / TENANT_USER 三态回归全绿 |

## 5. 恢复入口

`git status` + 本文件对照；分支 `feat/multi-tenant-production-mvp`；禁止 stash/reset/push。
