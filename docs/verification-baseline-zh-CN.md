# 验证基线总览

> 一句话：这个仓的每个结论都由哪条门禁证明、跑在哪一层、大概多久、红了先看哪里。
> 数据来源是 [gate-registry.mjs](../scripts/gate-registry.mjs)、
> [ci.yml](../.github/workflows/ci.yml)、[nightly.yml](../.github/workflows/nightly.yml)
> 与本机实测，不是凭印象汇总。

## 1. 阅读方式与证据口径

- **实测环境**：macOS arm64，JDK 21，Node 24.21.0，npm 11，Vite 8.3.5，
  Playwright Chromium；时间为单次实际运行，含进程启动。
- **CI 会更慢**：GitHub runner 上同一命令通常是本机的 1.5–3 倍；下表用于判断
  量级，不作为 SLA。
- **耗时标注**：`实测` 是本机单次值；`未实测` 表示依赖 Docker、真实模型或
  外部密钥，本机没有复现条件，不编造数字。
- **门禁注册表**：`scripts/gate-registry.mjs` 是机器可读事实源；新增脚本必须
  同时登记、接入 CI 或说明手工原因，`verify-gate-wiring.mjs` 会校验三者一致。
- **失败产物**：CI 日志落在 `.verification/ci/`、`.verification/nightly/`；本机
  运行脚本时优先看脚本最后 40 行与它打印的诊断路径。

## 2. 层级总表

| 层 | 触发 | 入口 | 主要证明 | 本机实测 |
|----|------|------|----------|----------|
| PR 快层 | push `main`/`develop`、PR | `.github/workflows/ci.yml` | 编译、单元/契约测试、静态门禁、文档门禁、WebUI 类型/规范/单测/构建/Mock E2E | 分项见下表；Mock E2E 约 9.6 分钟 |
| 长跑层 | 每日 18:00 UTC 与手动 | `.github/workflows/nightly.yml` | gated PostgreSQL、PG 15/17/18 矩阵、故障模式、崩溃一致性、发版产物、真实模型与 goldenset、性能/慢 SQL、soak、安全回归、容器交付、真实 WebUI | 子项见下表；故障模式最长约 8 分钟 |
| 供应链层 | push `main` 与每周一 03:00 UTC | `.github/workflows/codeql.yml` | Java/JS 静态安全扫描 | 未实测（CI 专属） |
| 手工发版 | 发版前人工执行 | `./scripts/verify-release.sh` | 产物完整性、内嵌 WebUI、清单与验签 | 未实测（需完整发版环境） |
| 本地可选 | 按需 | `scripts/verify-*.py`、`scripts/verify-*.sh` | 真实进程/浏览器/故障注入的深度验收 | 见第 6 节 |

## 3. PR 快层

| 门禁/入口 | 证明的命题 | 实测 | 依赖 | 红了先看 |
|-----------|------------|------|------|----------|
| `mvn test` | 全模块单元与契约测试通过；OpenAPI 形状与 WebUI 路由契约不漂移 | 111.2s | JDK 21；不需要数据库（契约测试显式关闭 Flyway） | `.verification/ci/mvn-test.log`、`target/surefire-reports/` |
| `mvn -f demos/demo-basic-rag/pom.xml test` | demo 的配置绑定不遮蔽 core 配置，环境变量不会静默失效 | 2.6s | JDK 21 | demo 的 `application.yml` 与 `RagProperties` 绑定 |
| `./scripts/verify-project-tests.sh` | 76 项仓库门禁通过（可见性、接线、静态契约、WebUI 规范、自测） | 45.6s | Node、`rg`、Maven surefire 报告 | 脚本输出的第一个 `FAIL`；第 4 节逐项 |
| `./scripts/verify-project-docs.sh` | 24 项文档门禁通过（链接、双语结构、翻译、代码真相、脚本登记、密钥、空白及多租户专项门禁） | 4.2s | Node、`rg`、git | 第 4 节里的 `verify-*` 文档项与失败文件名 |
| Flyway 迁移清单 | 迁移文件名格式、版本连续且无重复 | <1s | shell、`find` | `spring-ai-rag-core/src/main/resources/db/migration/` |
| OpenAPI 破坏性变更 | 启动 demo 取真实 `/v3/api-docs`，新增可选字段不算破坏 | 未实测 | JDK 21、PostgreSQL、demo jar | `/tmp/openapi-app.log`、`target/openapi-baseline` 差异 |
| `npx tsc -b` | WebUI 类型检查通过 | 未单测 | Node、依赖安装 | `tsc` 报错文件与行号 |
| `npm run lint` | ESLint、水平对齐、设计 token、共享基元等规范通过 | 28.3s | Node、`npm ci` | 对应 `spring-ai-rag-webui/scripts/check-*.mjs` |
| `npm run test:run` | WebUI 单元测试全部通过 | 13.8s | Node、jsdom | Vitest 失败用例与组件 diff |
| `npm run test:coverage` | 覆盖率阈值不下降 | 未单测 | Node | `coverage/` 与阈值配置 |
| `npm run build` | 生产构建成功，静态产物可生成 | 2.5s | Node、Vite 8 | 构建日志与 `dist/` |
| 静态产物与提交一致 | 重建结果与 `spring-ai-rag-core/src/main/resources/static/webui/` 逐字节一致 | 2.5s 重建 + 比较 | Node、Vite 8 | 先看 `diff -r` 列出的文件，再确认是否漏提交重建产物 |
| `npm run check:performance-budget` | 构建产物体积预算不超限 | 18.2s | Node、`dist/` | 报告里的超预算 chunk |
| `npm run test:e2e:mock` | 312 条 Mock E2E 通过（Chromium/Firefox/WebKit，含响应式） | 579.4s | Playwright 浏览器、无后端 | `playwright-report/`、失败 trace |
| `verify-visual-regression.sh` | 视觉回归基线不被意外改变 | 未实测 | Docker、Playwright | 视觉 diff 图与基线提交记录 |

## 4. 静态门禁明细（`verify-project-tests.sh` 内）

下表 56 个自动化门禁（注册表共 57 个；`verify-container-image.sh` 需要真实 Docker 镜像、没有自测，列在第 5 节）全部带自测；耗时为本机单次实测，单位秒。

### 4.1 后端与仓库契约

| 脚本 | 证明的命题 | 实测 | 红了先看 |
|------|------------|------|----------|
| `verify-architecture-boundaries.mjs` | 模块依赖方向与分层边界未被破坏 | 0.52 | 报出的跨层 import |
| `verify-capability-protocol-pinning.mjs` | capability 协议常量在客户端/服务端一致 | 0.21 | 漂移的常量名 |
| `verify-controller-constructor-count.mjs` | 控制器构造器注入数量在可测试上限内 | 0.28 | 超限控制器 |
| `verify-dependency-versions.mjs` | 第三方版本只在根 `pom.xml` 声明，模块无手写版本 | 2.79 | 报出的模块与版本 |
| `verify-docs-code-truth.mjs` | 文档中的迁移范围、端口、配置与代码一致 | 0.40 | 文档与代码不一致项 |
| `verify-e2e-run-paths.mjs` | E2E 脚本路径与真实入口存在 | 0.23 | 缺失路径 |
| `verify-embedding-state-generation.mjs` | embedding 状态机代次字段一致 | 0.23 | 状态/代次不匹配 |
| `verify-endpoint-behavior-matrix.mjs` | 端点行为矩阵覆盖全部路由 | 0.23 | 未覆盖路由 |
| `verify-env-example-consumers.mjs` | `.env.example` 每个变量都有消费者 | 2.30 | 无消费者变量 |
| `verify-error-code-catalog.mjs` | 错误码目录完整、无重复、无未使用 | 0.30 | 目录与枚举差异 |
| `verify-error-response-contract.mjs` | 错误响应 envelope 与契约一致 | 0.29 | 违反 envelope 的控制器 |
| `verify-external-db-safety.mjs` | 外部数据库安全开关默认值正确 | 0.37 | 不安全的默认值 |
| `verify-false-optional-wiring.mjs` | 标为可选的 Bean 实际已接线 | 0.35 | 假可选 Bean |
| `verify-flyway-version-pinning.mjs` | 迁移版本连续、不重复、不改写已发布脚本 | 0.24 | 版本号与文件 |
| `verify-gate-entry-points.mjs` | 门禁入口脚本可达且可执行 | 0.19 | 缺失入口 |
| `verify-gate-wiring.mjs` | 注册表、文档、CI 三方接线一致 | 0.32 | `undocumented-gate`/`orphan-gate`/`stale-ci-reason` |
| `verify-helm-env-consumers.mjs` | Helm 注入的每个环境变量都有应用消费者 | 2.76 | 无消费者变量 |
| `verify-helm-helper-liveness.mjs` | Helm helper 模板被引用且可渲染 | 0.20 | 未引用 helper |
| `verify-integration-test-switches.mjs` | 集成测试开关默认关闭且可显式开启 | 0.40 | 开关默认值 |
| `verify-interrupt-handling.mjs` | 线程中断被正确传播，不被吞掉 | 0.51 | 吞中断的代码位置 |
| `verify-json-assertions.mjs` | 测试中的 JSON 断言非空泛 | 0.22 | 空泛断言文件 |
| `verify-lifecycle-truth-source-wiring.mjs` | 生命周期真相源单点接线 | 0.44 | 多真相源路径 |
| `verify-list-endpoint-pagination.mjs` | 列表端点声明分页与稳定排序 | 0.19 | 缺失契约的端点 |
| `verify-null-request-forwarding.mjs` | null 请求字段透传不被静默丢弃 | 6.45 | 丢弃字段的控制器/DTO |
| `verify-playwright-suite-selection.mjs` | Playwright suite 选择与命名一致 | 0.22 | suite 映射 |
| `verify-port-probe-authority.mjs` | 端口探测只有一个权威来源 | 0.23 | 重复探测逻辑 |
| `verify-slo-endpoint-coverage.mjs` | SLO 覆盖全部对外端点 | 0.37 | 未覆盖端点 |
| `verify-surefire-method-selection.mjs` | surefire 方法选择语法有效 | 0.20 | 无效选择表达式 |
| `verify-tautological-assertions.mjs` | 无同义反复、永真断言 | 0.53 | 永真断言位置 |
| `verify-test-expectations.mjs` | 测试期望与覆盖基线不丢失 | 1.36 | 期望数量下降项 |
| `verify-test-visibility.mjs` | 每个测试类可见且被执行，无孤立测试 | 1.07 | 未执行的测试类 |
| `verify-tracked-env-files.mjs` | 只跟踪安全 env 文件，密钥不入库 | 0.28 | 被跟踪的敏感文件 |
| `verify-write-endpoint-idempotency.mjs` | 写端点声明并实现幂等契约 | 0.32 | 缺失幂等的端点 |
| `verify-zh-translation.mjs` | 中文文档无未翻译英文散文，双语标题结构一致 | 0.19 | 报出的文档与行号 |
| `verify-client-consumer-contract.sh` | 外部 consumer 契约样例可编译通过 | 0.41 | 契约样例差异 |
| `verify-no-pessimistic-locks.sh` | 无显式悲观锁、`SKIP LOCKED`、 advisory lock | 0.19 | 报出的 SQL/代码位置 |

### 4.2 WebUI 规范

| 脚本 | 证明的命题 | 实测 | 红了先看 |
|------|------------|------|----------|
| `check-a11y-forms.mjs` | 表单 label 与 aria 关联完整 | 0.30 | 缺失 label 的控件 |
| `check-alignment-policy.mjs` | 正文默认 `text-align: start`，居中仅限明确语义 | 0.19 | 违规选择器 |
| `check-clipboard-calls.mjs` | 复制行为统一走共享封装 | 0.20 | 直接调用剪贴板 |
| `check-decorative-graphics.mjs` | 装饰图形标记 `aria-hidden` | 0.20 | 未标记图形 |
| `check-design-system.mjs` | 设计 token、图标、共享基元规则成立 | 0.27 | 违规类别与文件 |
| `check-destructive-confirm.mjs` | 破坏性操作有二次确认 | 0.21 | 缺失确认的入口 |
| `check-double-submit.mjs` | 提交按钮防重复提交 | 0.21 | 未加锁的提交 |
| `check-hardcoded-copy.mjs` | 无硬编码用户文案 | 2.57 | 硬编码字符串 |
| `check-heading-levels.mjs` | 标题层级不跳级 | 0.20 | 跳级页面 |
| `check-i18n-keys.mjs` | i18n key 完整、无缺失 | 0.24 | 缺失 key |
| `check-mutation-errors.mjs` | 变更操作错误处理统一 | 0.21 | 未处理错误 |
| `check-number-formatting.mjs` | 数字格式化统一 | 0.19 | 直接格式化 |
| `check-page-shell.mjs` | 页面 shell 结构统一 | 0.20 | 偏离 shell 的页面 |
| `check-performance-budget.mjs` | 构建产物体积预算通过 | 9.17 | 超预算 chunk |
| `check-query-errors.mjs` | 查询错误处理统一 | 0.26 | 未处理错误 |
| `check-reduced-motion.mjs` | 尊重 `prefers-reduced-motion` | 0.18 | 未降级动画 |
| `check-single-api-base.mjs` | 只有一个 API base 来源 | 0.20 | 硬编码 base |
| `check-text-truncation.mjs` | 文本截断策略统一 | 0.20 | 直接截断 |
| `check-time-formatting.mjs` | 时间格式化统一且显式时区 | 0.31 | 直接 `toLocaleString` |
| `check-timing-constants.mjs` | 计时常量集中管理 | 0.21 | 散落魔数 |

## 5. 长跑层（nightly）

| 入口 | 证明的命题 | 实测 | 依赖 | 红了先看 |
|------|------------|------|------|----------|
| `verify-gated-it.sh` | 31 套 gated PostgreSQL 集成测试通过（真实迁移、事务、租约） | 未实测 | Docker/Testcontainers、JDK 21 | `.verification/nightly/gated-it.log` |
| `verify-postgres-version-matrix.sh --versions 15/17/18` | 全量 V1..最新版本 迁移探针在 pgvector pg15/17/18 上可应用，核心 gated 套件在同版本通过 | 未实测 | Docker、Node、JDK 21 | `postgres-matrix-<pg>.log` 的迁移版本与失败套件 |
| `verify-upstream-recovery-e2e.py` | 上游重试、`Retry-After`、恢复后可用 | 83.4s | 隔离 PostgreSQL、mock provider | 三阶段失败点与恢复断言 |
| `verify-embedding-failure-e2e.py` | embedding 失败后恢复为 `SYNC` 且可检索 | 490.0s | 隔离 PostgreSQL、mock provider | 失败状态与恢复轮询 |
| `verify-crash-consistency-e2e.py` | 真实 `SIGKILL` 后数据一致、无半写 | 未实测 | 隔离 PostgreSQL、demo jar | 崩溃点与恢复后 SQL 断言 |
| `verify-endpoint-behavior-e2e.py` | 运行时端点行为矩阵与契约一致（195 端点 + 21 成功探针） | 未实测 | 隔离 PostgreSQL、mock provider | 矩阵差异行 |
| `verify-release-artifact.py --blackbox` | fat jar 的 zip CRC、manifest、内嵌 WebUI、依赖收敛、checksums；打包 jar 黑盒启动、Flyway V1..最新版本、静态 content-type、优雅停机 | 未实测 | Docker/隔离 PostgreSQL、mock provider、Demo jar | `release-artifact.log` 的首个契约失败项 |
| `real-llm-e2e-smoke.sh` + `run-retrieval-goldenset.sh` + `run-retrieval-regression.sh` | 真实 MiniMax + BGE-M3 冒烟、48 条 goldenset 与版本化检索回归 | 未实测 | 真实模型密钥、外部网络 | 模型调用日志、goldenset 与回归差异 |
| `verify-real-llm-failure-e2e.py --run --providers openai` | 真实 LongCat 调用下的 429/5xx/超时/断流/客户端断开、预算诊断与 base-url 拼接 | 未实测 | 真实模型密钥、本地故障代理 | `longcat-failure-e2e.log` 的失败分类断言 |
| `run-real-embedding-goldenset.py --ack-paid-models` | 真实 SiliconFlow BGE-M3 下 32 文档 / 48 查询的纯向量、混合与权重对照 | 未实测（付费、手工） | 真实 embedding 密钥、隔离库 | 生成 manifest 与分组指标 |
| `run-bounded-soak.py --minutes 10 --concurrency 4` | 固定时长混合负载无泄漏、无锁竞争，首尾资源与延迟不持续爬升 | 未实测 | 隔离 PostgreSQL、真实进程 | `.verification/soak/nightly/` 的漂移与资源曲线 |
| `verify-performance-baseline.py --run --profile quick` | 并发 1/8/32 的检索、创建、上传解析、embedding、导出相对基线不退化（p95≤2.5×、p99≤3×、吞吐≥0.3×） | 未实测 | 隔离 PostgreSQL、mock provider | `performance/baseline.json` 的超限工作负载 |
| `verify-query-plans.py --docker` | 1200 文档 × 8 chunk 下 top SQL 与 EXPLAIN：向量走 HNSW、关键查询无全表扫描 | 未实测 | Docker、`pg_stat_statements` | `query-plans.json` 里的 Seq Scan / 索引断言 |
| `verify-security-boundary.py` | 受限 key 不能跨 Collection/principal，路径穿越被拒 | 14.0s | 隔离 PostgreSQL、mock provider | 具体越权断言 |
| `verify-security-upgrade-path.py` | V70→V71 升级路径 fail-closed、归属回填正确 | 34.7s | 隔离 PostgreSQL、V70 数据构造 | 升级前后可见性断言 |
| `verify-security-deployment-posture.py` | 部署态安全开关默认值正确 | 32.2s | 隔离 PostgreSQL、demo jar | 不安全的默认值 |
| `verify-log-secrecy-e2e.py` | 敏感 canary 不进日志/指标/错误体/导出；actuator 诊断端点关闭 | 24.0s | 隔离 PostgreSQL、mock provider | 报告里泄漏的 canary 名称与被扫描位置 |
| `verify-container-image.sh` | 镜像可构建、可启动、健康检查、认证与只读文件系统断言通过 | 未实测 | Docker、Buildx | 构建日志与容器健康输出 |
| 真实 WebUI specs（`api-key-real`/`chat-real`/`files-real`） | 真实后端 + 真实模型下页面流程可用；`alerts-real`/`rerank-document-diversity-real` 需人工 fixture，不在 nightly 自动跑 | 未实测 | 开发栈、真实模型、Playwright | Playwright trace 与后端日志 |
| 打包 WebUI（`webui-real-packaged`） | 浏览器加载后端 classpath 里的打包产物；`/webui/` 静态资源、旧标签页 lazy chunk 刷新横幅、解锁页与 401 失效提示 | 未实测 | 18081 打包后端、真实模型 | `nightly-webui-real-packaged` 里的 trace 与 404/401 断言 |
| CodeQL | Java/JS 静态安全扫描无新增高置信告警 | 未实测 | GitHub Actions | CodeQL 告警位置 |

### 5.1 nightly job 清单与各自守什么

| job | 入口脚本 | 守什么 |
|-----|----------|--------|
| `gated-postgres` | `verify-gated-it.sh` | 真实迁移、事务、租约的 31 套集成测试 |
| `postgres-version-matrix` | `verify-postgres-version-matrix.sh` + 核心 gated 子集 | pgvector pg15/17/18 的迁移与关键路径兼容 |
| `failure-modes` | `verify-upstream-recovery-e2e.py`、`verify-embedding-failure-e2e.py` | chat/embedding 的 5xx/429/超时/断流降级与恢复 |
| `resilience` | `verify-release-artifact.py --blackbox`、`verify-crash-consistency-e2e.py`、`verify-endpoint-behavior-e2e.py` | 发版产物契约、`SIGKILL` 收敛、端点运行时矩阵 |
| `real-llm-longcat` | `real-llm-e2e-smoke.sh`、`verify-real-llm-failure-e2e.py` | provider 中立性与真实失败语义；缺密钥时显式 skip（不是通过） |
| `real-llm` | `real-llm-e2e-smoke.sh`、`run-retrieval-goldenset.sh`、`run-retrieval-regression.sh` | 真实 MiniMax/BGE-M3、goldenset、检索回归；请求量硬上限 600 |
| `soak` | `run-bounded-soak.py`、`verify-performance-baseline.py`、`verify-query-plans.py`、四个安全回归 | 稳定性/性能/执行计划与安全边界 |
| `container-smoke` | `verify-container-image.sh --skip-build` | 镜像构建、健康、认证与只读文件系统 |
| `webui-real` | `dev.sh` + 三个真实 WebUI spec | 真实模型下的页面流程 |
| `webui-real-packaged` | `start-real-e2e-server.sh` + `playwright.real.config.ts` | classpath 打包 WebUI 的真实浏览器行为 |
| `report` | `.github/scripts/nightly-issue.mjs` | 失败可见性：创建/更新/关闭追踪 issue；不产生模型调用 |

## 6. 手工发版与本地可选

| 脚本 | 证明的命题 | 依赖 |
|------|------------|------|
| `verify-release.sh` | 1.0 发版门禁：产物、内嵌 WebUI、资源存在性、Git 可跟踪性 | 完整构建环境 |
| `verify-clean-clone.sh` | 干净克隆可构建、可测试，不依赖本地残留 | 网络、Maven |
| `verify-baseline.sh` | 基线能力集合与默认配置不漂移 | 本地服务 |
| `verify-api-compatibility.sh` | 对外接口兼容性 | 服务进程 |
| `verify-business-client-readiness.sh` | 外部业务客户端接入就绪 | 服务进程、示例客户端 |
| `verify-client-api-e2e.sh` | 客户端 API 端到端 | 服务进程 |
| `verify-client-contract-governance.sh` | 客户端契约治理流程 | 样例与契约 |
| `verify-client-sdk-quickstart.sh` | SDK 快速开始可运行 | 服务进程、SDK |
| `verify-openai-compatibility.sh` | OpenAI 兼容端点行为 | 服务进程 |
| `verify-openai-sdk-e2e.sh` | OpenAI SDK 端到端 | 服务进程、SDK |
| `verify-chat-capability.sh` | 聊天能力开关与路由 | 服务进程 |
| `verify-chunking-quality.sh` | 分块质量阈值 | 隔离数据库 |
| `verify-collection-provisioning.sh` | Collection 创建/版本/别名 | 隔离数据库 |
| `verify-collection-coverage.sh` | Collection 覆盖与归属 | 隔离数据库 |
| `verify-collection-purge.sh` | 清理语义与幂等 | 隔离数据库 |
| `verify-derivation-integrity.sh` | 派生数据完整性 | 隔离数据库 |
| `verify-document-lifecycle.sh` | 文档生命周期状态机 | 隔离数据库 |
| `verify-document-relocation.sh` | 文档迁移/重定位 | 隔离数据库 |
| `verify-document-sync-runs.sh` | 外部文档幂等同步 | 隔离数据库 |
| `verify-embedding-jobs.sh` | embedding 任务队列与重试 | 隔离数据库 |
| `verify-embedding-operations.sh` | embedding 运维操作 | 隔离数据库 |
| `verify-jsonb-records.sh` | JSONB 记录读写一致 | 隔离数据库 |
| `verify-keyword-vector-decoupling.sh` | 关键词与向量检索解耦 | 隔离数据库 |
| `verify-llm-usage-ledger.sh` | LLM 用量账本准确 | 服务进程 |
| `verify-managed-api-principals.sh` | 受管 API principal 生命周期 | 隔离数据库 |
| `verify-managed-quality.sh` | 受管质量评估流程 | 隔离数据库 |
| `verify-retrieval-diagnostics.sh` | 检索诊断字段与输出 | 隔离数据库 |
| `verify-retrieval-filters.sh` | 检索过滤条件正确 | 隔离数据库 |
| `verify-rerank-document-diversity.sh` | rerank 文档多样性 | 隔离数据库、rerank fixture |
| `verify-quality-regression.sh` | 质量回归阈值 | goldenset |
| `verify-recovery-readiness.sh` | 备份/恢复就绪 | 备份产物 |
| `verify-api-key-expiry-alerts.sh` | API key 过期告警 | 告警投递配置 |
| `verify-alert-notification-delivery.sh` | 告警投递链路 | 告警投递配置 |
| `verify-flyway-schema-paths.sh` | Flyway schema 路径正确 | 隔离数据库 |
| `verify-openapi-breaking-change.mjs` | OpenAPI 基线差异 | 服务进程 |
| `verify-next-high-value-feature.sh` | 下一特性清单完整性 | 仓库状态 |
| `verify-next-high-value-features.sh` | 多特性清单完整性 | 仓库状态 |

### 6.1 本机可复现的深度验收（本轮新增/近期新增）

| 脚本 | 证明的命题 | 实测 | 依赖 |
|------|------------|------|------|
| `verify-timezone-consistency-e2e.py` | 三时区下存储/返回/解析/cron/TTL/日志一致 | 36.5s（22 项） | 隔离 PostgreSQL、mock provider |
| `verify-collection-export-roundtrip-e2e.py` | 导出→重建后文档/chunk/向量/检索一致 | 12.5s（7 项） | 隔离 PostgreSQL、mock provider |
| `verify-browser-security-headers-e2e.py` | 安全头、CSP 不阻断功能、注入被拒 | 19.5s | 隔离 PostgreSQL、Chromium、mock provider |
| `verify-webui-credential-security-e2e.py` | API Key 只驻留内存；刷新/登出/多标签/注入脚本读不到 | 22.0s | 隔离 PostgreSQL、Chromium、mock provider |
| `verify-upload-boundaries-e2e.py` | 413/503、预读拒绝、并发与中断清理 | 未实测 | 隔离 PostgreSQL、mock provider |
| `verify-resource-saturation-e2e.py` | 池耗尽/慢查询/DB 不可达的 503/504 与恢复 | 未实测 | 隔离 PostgreSQL、mock provider |
| `verify-concurrency-idempotency.py` | 并发写幂等与租约语义 | 未实测 | 隔离 PostgreSQL、mock provider |
| `verify-backup-restore-drill.py` | pg_dump→清理→隔离恢复演练；恢复后向量、文档与检索可用 | 未实测 | Docker、隔离 PostgreSQL |
| `verify-deletion-integrity.py` | 逐类删除后全库无孤儿、同 id 重建与批量回滚一致 | 未实测 | 隔离 PostgreSQL、mock provider |
| `verify-multi-instance-e2e.py` | 双进程跨实例：共享幂等/lease/限流；有 key SSE 可续传，无 key SSE 只做整轮重放、不做跨实例续传 | 未实测 | 隔离 PostgreSQL、两个服务进程、mock provider |
| `verify-quality-real-e2e.py` | 真实模型多轮问答、诊断字段与质量门禁的确定性对照 | 未实测（付费、手工） | 真实模型密钥、隔离 PostgreSQL |

## 7. WebUI 静态产物：入库决策与可复现性

### 7.1 结论

静态产物**继续入库**，并新增 CI 校验保证“重建结果 = 提交结果”。理由是宿主的
jar 要能直接跑，使用者不应被迫安装 Node；在锁定依赖下产物逐字节可复现，因此
diff 噪声只在升级构建工具链时出现，而不是每次构建都出现。

### 7.2 实测证据（本机）

- 同一 commit、同一 Node 24.21.0 连续两次构建：`sha256` 清单完全一致。
- Node 22.15.1 与 Node 24.21.0 构建：清单完全一致。
- 不同绝对路径（仓库内 vs `/tmp`）构建：清单完全一致。
- `TZ=Asia/Shanghai`、`LANG=zh_CN.UTF-8` 构建：清单完全一致。
- 只有文件 mtime 变化；Git 只比较内容，因此不会产生 diff。
- 未发现构建时间戳、绝对路径、并行顺序或 locale 注入；Vite 配置没有
  `define` 时间、没有 sourcemap、chunk 名为内容 hash。

### 7.3 口径与边界

- 可复现性承诺以 `package-lock.json` 锁定版本为前提；升级 Vite/Rolldown 或
  Node 大版本后产物可能整体变化，这是预期变更，必须重新生成并提交。
- 不承诺跨操作系统一致（本机只验证了 macOS arm64）；CI 的校验步骤在 Linux
  runner 上执行，若未来出现平台差异，以 CI 的 `diff -r` 结果为准。
- 不提交 `dist/`，只提交 `spring-ai-rag-core/src/main/resources/static/webui/`。

### 7.4 本地与 CI 校验

```bash
cd spring-ai-rag-webui
npm ci
npm run build
diff -r dist ../spring-ai-rag-core/src/main/resources/static/webui
```

CI 在 WebUI job 的 `Committed static build matches a fresh build` 步骤执行同样的
重建与目录比较；任何未提交的重建结果都会让 PR 变红。

## 8. 红了先看哪里

| 症状 | 优先看 |
|------|--------|
| PR 后端门禁失败 | `.verification/ci/repo-test-gates.log` 的第一条 `FAIL`，再按第 4 节定位脚本 |
| PR 文档门禁失败 | 报出的文件名与 `verify-zh-translation`/`verify-docs-code-truth` 的具体差异 |
| WebUI 规范失败 | 对应 `check-*.mjs` 的违规类别与文件行号 |
| Mock E2E 失败 | `playwright-report/` 的 trace 与截图；先确认是否只是 flaky |
| nightly gated 失败 | gated IT 日志中的迁移版本、事务或租约断言 |
| 安全回归失败 | `security-boundary`/`upgrade-path`/`posture` 的具体越权或默认值断言 |
| 静态产物门禁失败 | `diff -r` 列出的文件；确认是否改前端后忘记重建入库 |
| 真实模型 nightly 失败 | 密钥、网络、模型配额与 goldenset 差异 |
| 真实 WebUI 失败 | 后端日志、`playwright-report/` trace，以及是否走的是打包产物而非 dev server |

## 9. 当前验证结论（2026-11-05）

- **检索真实基线**（32 文档 / 48 查询，真实 BGE-M3）：
  - 纯向量：R@5 / R@10 / MRR / 片段 MRR / nDCG@10 = `0.917 / 0.938 / 0.822 / 0.812 / 0.846`
  - 混合 55/45：`0.917 / 0.938 / 0.871 / 0.864 / 0.884`
  - 纯关键词（可排序 OR）：`0.823 / 0.823 / 0.802 / 0.802 / 0.802`
  - 分组细节、显著性区间与失败类型见
    [quality-defaults-zh-CN.md](quality-defaults-zh-CN.md#真实-embedding-检索基线人工标注-goldenset)。
- **确定性质量门禁**：hash embedding 下 40 例 / 28 文档，MRR `0.9583`、
  nDCG@5 `0.9710`；它守管线，不代表真实语义质量。
- **关键词通道**：已从纯 AND 改为可排序 OR（OR 词项 + `ts_rank_cd` +
  标题/标识符加权），解决“候选只有 0–2 条”的通道失效；执行计划证据在
  [quality-defaults-zh-CN.md](quality-defaults-zh-CN.md)。
- **迁移**：当前到 **V1..最新版本**。V74 把
  `rag_embeddings.document_id`、`rag_derivation_repair_items.document_id`
  从 `NO ACTION` 改为 `ON DELETE CASCADE`，保证受控永久删除不会因漏删顺序
  失败或留下孤儿；其他引用语义不变。
- **WebUI**：Mock E2E、设计系统/对齐/可复现静态产物门禁，以及真实后端
  spec 的归属见 §4、§5；是否有绿以对应 CI/nightly 最近运行为准。
- 本表“未实测”只表示本轮本地没有重新跑，**不等于通过**；nightly 的“绿”
  以最近一次成功运行为准。

### 9.1 多租户当前结论（2026-11-14）

- **实现状态**：方向 C（单仓单 schema、表永远租户化）已实施完成。
  `rag.tenant.mode` 默认 `SINGLE`（固定 `default`，N=1 兼容底座）；
  `STRICT` 为真实隔离模式。迁移 V75–V85；WP1–WP12 完成并合并 `main`
  （`1ad305c7`，V85 纠正 `cc181480`）。权威设计与红绿证据见
  [实施进度账本](drafts/MULTI_TENANCY_IMPLEMENTATION_PROGRESS.md)、
  [实施规划](drafts/MULTI_TENANCY_IMPLEMENTATION_PLAN.md)、
  [表归属清单](drafts/MULTI_TENANCY_TABLE_CATALOG.md)与
  [升级演练](drafts/MULTI_TENANCY_UPGRADE_REHEARSAL.md)；行为契约见
  [多租户配置](configuration-zh-CN.md#多租户配置-wp5)与
  [架构 §9](architecture-zh-CN.md#9-多租户隔离架构wp2wp10)。
- **本地实测证据**：八道 `verify-multi-tenancy-*.sh` 专项门禁 +
  `verify-project-docs.sh` **24/24**；9 组 STRICT 真实 PostgreSQL 集成
  **44/44**；SINGLE 全量 `mvn clean test` **8595/0/0**；V74→V84
  双路径升级 schema 逐字一致；HNSW+RLS 基准 `rlsQueryMs=8 / noRls=5`、
  开销 `1.6×` ≤ `3×` 门槛。
- **隔离边界**：`SINGLE` 关闭 RLS **不等于**可做多租户；只有 `STRICT` +
  `TenantRlsVerifier` 启动校验通过 + 应用角色 `NOSUPERUSER NOBYPASSRLS`
  才提供行级隔离。无租户上下文一律 fail-closed。
- **已知未验项**：见 §10 的多租户行；未验项不冒充通过。

### 9.2 全量真实 HTTP 契约修复（2026-11-29）

- **BPP/GUC 装配**：`AsyncConfig` 的 BeanPostProcessor 改为静态基础设施 Bean，构造器与任务回调都经
  `ObjectProvider` 惰性解析；`TenantDataSourceBeanPostProcessor` 以 `HIGHEST_PRECEDENCE` 运行；
  `TenantModeGuard.verify(STRICT)` 对未包装 `DataSource` fail-closed。
- **实测证据**：真实 PostgreSQL + `NOSUPERUSER NOBYPASSRLS` app 角色的 STRICT HTTP 集成验证
  `/auth/me=200`、精确 3 个 Collection ACL、无 GUC 直查 0 行、绑定后可见；stale explicit
  `expectedSourceRevision` 在单条/批量/墓碑路径均返回 `409`，合法重放保持 `200 UNCHANGED`。
- **细节**：见[全量契约修复进度账本](drafts/SCENEMILL_FULL_CONTRACT_REMEDIATION_PROGRESS_2026-11-29.md)；
  该账本是当前批次证据入口，稳定契约以上文业务接入指南为准。

### 9.3 多租户生产级 MVP（2026-12-03）

- **三角色闭环**：运营方（environment root）、企业管理员（租户 `ADMIN`）与企业普通用户
  （租户 `NORMAL`）均具备 API 与 WebUI 主路径。运营控制台可开户、签发
  `ADMIN`/`NORMAL` Key、调配额、暂停/恢复并查询审计；客户 WebUI 按角色收敛导航，
  `TENANT_USER` 默认 `/chat` 且只能访问业务路由。
- **单租户零破坏**：`rag.tenant.mode` 默认仍为 `SINGLE`；原
  `docker/docker-compose.yml`、`scripts/dev.sh`、`scripts/start-real-e2e-server.sh`
  未改。客户 WebUI 的 `ROOT` 默认 `/dashboard`、13 个菜单顺序和
  `data-testid="root-api-key"` 保持不变；未启用配额策略时不渲染配额卡。
- **真实 STRICT 实测**：一次性 PostgreSQL 16 + pgvector，`rag_app
  NOSUPERUSER NOBYPASSRLS`；开户 `acme`/`beta`，运营方签发 `ADMIN`，acme 管理员签发
  `NORMAL`，两租户 Collection 严格隔离；暂停后 `/collections`、OpenAI 兼容 chat 和
  `/auth/me` 均为 `403 TENANT_SUSPENDED`，恢复后为 `200`。运营台 Real Playwright
  `2 passed`，客户 WebUI Real Playwright `3 passed`。
- **安全边界**：租户管理员只管理本租户 API Key，跨租户统一 `404`；不能创建/提权
  `ADMIN`、不能自删、不能删最后可用 `ADMIN`；普通用户调用 `/api-keys` 和
  `/operator/**` 均为 `403`；API Key 只驻留内存。`default` 禁用/软删返回
  `409 DEFAULT_TENANT_PROTECTED`。
- **单租户回归**：隔离端口执行 `BUSINESS_CLIENT_VERIFY_PHASE=real
  scripts/verify-business-client-readiness.sh` 通过 6 个阶段、261 项 HTTP 契约断言与
  真实 WebUI `1 passed`；共享集合 ASYNC create→update→tombstone→restore 均收敛 fresh。
- **证据入口**：[多租户生产级 MVP 进度账本](drafts/MULTI_TENANT_PRODUCTION_MVP_PROGRESS.md)。
  `scripts/verify-multi-tenant-mvp-e2e.sh` 是一次性全链路入口，单租户 readiness 仍是
  独立回归门禁。

### 9.4 宿主层 OIDC SSO 桥接（2026-12-06）

- **当前状态**：已落地 `V89` 三张平台全局表、宿主层 OIDC 1.0 BFF（PKCE `S256`、RSA JWKS
  验签与未知 `kid` 30 秒冷却、Back-Channel Logout 1.0 禁 `nonce`）与组合委托式
  `OidcSessionTenantResolver`。默认关闭；开启后合法 `rag_session` 走 SSO，否则回退既有
  `PrincipalTenantResolver` / `SingleTenantResolver`，API / MCP 凭据链路零回归。
- **验证证据**：`node scripts/verify-dependency-versions.mjs`、`./mvnw test`（全 reactor 通过）
  与 `bash scripts/verify-project-docs.sh`（24 项）均通过；核心模块零污染断言覆盖文件名、
  类型声明、import 与依赖坐标，未引入任何第三方 Maven 依赖。
- **前端接入**：WebUI 启动时探测 `GET /api/auth/sso/session`；未启用时保持原有 API Key
  解锁流程零变化。启用后提供登录入口、主体/租户状态、租户切换与登出；CSRF 只存 React
  内存态，token 不写入浏览器存储。运营方控制台继续使用 root 凭据，不接入租户级 SSO。
  `npm run typecheck`、`npm run test:run`、`npm run build` 与 `npm run lint` 均通过。
- **用户体验级验收（2026-12-06）**：隔离端口 `19001`(UniAuth) / `18181` 自动避让到
  `18183`(RAG)，真实 Chromium 六步走查全部通过；截图与 `report.json` 位于
  [验收证据目录](acceptance/2026-12-06-uniauth-ux/shots/)，人工步骤见
  [联合验收指南](user-guide/JOINT-E2E-ACCEPTANCE.md)。走查中发现并修复了回调签发的
  CSRF token 与会话哈希不一致的问题，已补回归单测。
- **未验项**：尚未对真实 IdP 做联调，也未在真实 PostgreSQL 上执行 V89 迁移演练；
  单元测试用可注入的 HTTP 夹具与模拟 RSA 密钥覆盖协议与负向语义，详见
  [宿主层 OIDC SSO](sso-oidc-zh-CN.md)。

## 10. 已知红 / 跳过 / 未实施（及原因）

| 项 | 状态 | 原因 / 边界 | 落档位置 |
|----|------|-------------|----------|
| MiniMax 真实成功样本 | 未取得 | 外部额度/配额阻断（429），不拿替身数据冒充通过；provider 中立性由 LongCat 真实失败语义 + smoke 覆盖 | [multi-model-external-config-zh-CN.md](multi-model-external-config-zh-CN.md) |
| 跨语言 / 同义查询扩展 | **未实施，已终止** | 中文查英文仍只靠向量；`paraphrase-zh` 是分组最弱项（MRR `0.302`）。重启必须先证明中文改善且 p95 不劣化 | [quality-defaults-zh-CN.md](quality-defaults-zh-CN.md#真实-embedding-检索基线人工标注-goldenset) |
| 上传解析 p95 | 最紧容量路径 | 约 `7.0s`，对 `20s` 上限约 `2.9×` 余量；是容量优化的第一优先 | [capacity-and-scale-zh-CN.md](capacity-and-scale-zh-CN.md) |
| 两栏 / 表格版式 | 启发式，有剩余失败样本 | 48 条 goldenset 本次全部可定位，但不承诺任意版式；新样本仍可能误判，需继续补样本 | [quality-defaults-zh-CN.md](quality-defaults-zh-CN.md#真实-embedding-检索基线人工标注-goldenset) |
| 上传幂等 | 无 key 不去重 | 没有 `Idempotency-Key` 的重复上传产生独立记录；客户端重试必须带 key | 本文 §5 + [rest-api-zh-CN.md](rest-api-zh-CN.md) |
| 无 key SSE 跨实例续传 | 不支持 | 无 `last-event-id` 时只能整轮重放；有 key 才走持久化事件续传 | 本文 §6.1 + [multi-instance-semantics-zh-CN.md](multi-instance-semantics-zh-CN.md) |
| `alerts-real` / `rerank-document-diversity-real` | 跳过 | 需要人工告警与 rerank fixture，nightly 不自动跑 | 本文 §5 |
| 真实 embedding goldenset、手工 release、CodeQL、容器 | 本机未实测 | 付费/CI 专属/需完整发版环境 | 本文 §2、§5 |
| 样本量 | 偏小 | 32 文档 / 48 查询，bootstrap 区间偏宽；分组结论只作方向 | [quality-defaults-zh-CN.md](quality-defaults-zh-CN.md) |
| 多租户：生产级大表在线索引重建 / 分批回填 | 未实测 | V78 `CONCURRENTLY` 挂事故后迁移链改为纯事务 DDL；百万级 `rag_embeddings` 的在线锁窗口需运维独占库专项演练，不以空库结果外推 | [升级演练](drafts/MULTI_TENANCY_UPGRADE_REHEARSAL.md) |
| 多租户：混合语料 Recall@K | 未测 | 基准用 2000 行合成向量且 planner 走 Seq Scan，只证明 ANN 索引可用与延迟门槛；全局 HNSW top-k 被其他租户占满的风险需生产规模复测 | [实施进度账本](drafts/MULTI_TENANCY_IMPLEMENTATION_PROGRESS.md) |
| 多租户：真实外部 Provider 回调 | 未走通 | WP8 以计数器/探针证明「任意 task ID 不触发外部 Provider」，真实回调模拟属红队后续项 | [实施进度账本](drafts/MULTI_TENANCY_IMPLEMENTATION_PROGRESS.md) |
| 多租户：真实 LLM 本地运行时 HTTP E2E | 跳过 | `--with-local-runtime` 需 `.env` 凭据与独占 18081 端口；显式 opt-in，不以 Mock 冒充 | 本文 §6 |
| 多租户 SSE 接线范围 | 单端点 | 逐次授权已实现，但当前仅 `embedDocumentStream` 一个 request-scoped 短流接线，无长期订阅注册表 | [SSE 协议](SSE-PROTOCOL.md#81-多租户逐次授权wp8) |
| 多租户：PG 版本矩阵脚本 RLS 断言滞后 | 已修复 | 矩阵脚本已改为逐 `TENANT_PRIVATE` 表校验 `ENABLE + FORCE` 与唯一 `tenant_isolation` 策略，并核对 `PLATFORM_GLOBAL` / `CREDENTIAL` 排除项；PG 16 已实测，PG 15/17/18 仍以 nightly 结果为准 | [PostgreSQL 支持矩阵](postgres-support-matrix-zh-CN.md) |
| MCP Server | **已实施，默认关闭** | Streamable HTTP `/mcp`；6/6 协议契约测试 + 1/1 真实 STRICT E2E（一次性 PG16+pgvector、`rag_app NOBYPASSRLS`、真实 RLS/GUC、真实 MCP SDK 客户端、DB 驱动撤权/停用）。未跑全量 `mvn verify` 与运维级服务启动 | [MCP Server](mcp-server-zh-CN.md) · [实施进度](drafts/MCP_SERVER_IMPLEMENTATION_PROGRESS.md) |

## 11. 下一步还能往哪打（候选，未承诺）

1. **paraphrase-zh / 跨语言**：若重启，只做确定性术语表 + 有界扩展预算，
   并以“中文改善且 p95 不劣化”为准入；不做默认开启的 LLM 改写。
2. **上传解析 p95**：最紧容量路径，优先做流式解析、分片与超时预算。
3. **两栏 / 表格解析**：先把剩余失败样本固化成 goldenset，再动启发式。
4. **上传幂等去重**：为 upload 增加可选 `Idempotency-Key`（契约变更，需兼容评审）。
5. **无 key SSE 跨实例续传**：需要可恢复事件存储与 last-event id 语义。
6. **扩样本**：把 goldenset 扩到能收紧 bootstrap 区间的规模，再谈分组胜负。
7. **验成本**：按变更面选择深验（检索改动跑 goldenset，上传改动跑 upload/perf），
   避免 nightly 全量重跑。
