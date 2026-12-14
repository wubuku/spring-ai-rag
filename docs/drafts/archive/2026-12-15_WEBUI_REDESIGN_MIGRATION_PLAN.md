# WebUI 全新视觉迁移规划与进度

> 状态：实施与验收完成，Git 交付中（2026-12-15）
>
> 分支：`feat/webui-redesign-2026-12-15`
>
> 基线：`main @ 2188205c`，与 `origin/main` 一致；TypeScript 通过，Vitest 100 文件 / 1180 用例通过。

## 1. 目标与非目标

将 Stitch 项目 `10291399050338986358` 的信息架构与视觉语言落到现有 React WebUI：深色分组导航、高密度浅色工作区、清晰页头、统一表格/筛选/状态/抽屉、移动端导航与关键工作流适配。

本迁移不改 HTTP API、Java 服务、数据库迁移、鉴权、ACL、SSE 协议、请求参数、query key、mutation 顺序和 i18n 文案。不新增无后端支持的批量操作、会话搜索、自动刷新或聚合统计；不为视觉效果编造数据。

设计稿和探索证据保存在本地 `.stitch/`（已加入 `.git/info/exclude`），不是项目正式事实源。稳定行为仍以 `docs/project-context-zh-CN.md`、`docs/rest-api-zh-CN.md` 和现有代码为准。

## 2. 已核对事实

- `App.tsx` 的 14 个一级路由及 `/unlock` 保持不变；`Layout.tsx` 负责侧栏、折叠/调宽、移动抽屉、路由记忆和滚动恢复。
- `TENANT_USER_NAV_PATHS` 仅允许 `/chat`、`/search`、`/collections`、`/documents`、`/files`，分组导航必须继续使用同一过滤条件。
- 页面已经共享 `PageHeader`、`Button`、`StatusBadge`、`EmptyState`、`QueryErrorBanner`、`Dialog`、`CollectionScopeSelector` 等基元；优先改共享样式，避免逐页重写逻辑。
- 稳定 URL 状态包括 Chat/Search 的 `mode/scopeMode/collectionKey/query/hybrid`，Documents 的 `page/keyword/collectionKey/previewDocumentId`，Embeddings 的 `status/collectionKey/batchId/jobId`，Files 的 `path/file/sort`，Evaluation/Alerts/Settings 的 `tab`。
- 设计 token 的唯一源是 `design-system/tokens/tokens.json`，生成产物不能手改；图标继续使用 Lucide，禁止 emoji。
- 现有 Mock Playwright、Vitest、设计系统、对齐、表单、i18n、page-shell、heading-levels、reduced-motion 与响应式门禁必须继续通过。

## 3. 实施切片

1. **外壳与 token**：在 canonical tokens 增加导航语义色并构建双端产物；`Layout.tsx` 增加四组导航标题、品牌/工作区层级和移动导航，保留所有现有 testid 与宽度/折叠行为。
2. **共享视觉**：统一页头、面板、表格、筛选输入、按钮、badge、分页、tabs、dialog/drawer、toast；保持左对齐、可见 focus、错误/空/加载状态。
3. **特殊布局**：Chat 的历史/对话/上下文区域，Search 的查询与结果，Documents/Collections 的宽表与抽屉，Files 三栏，Digital Twins 步骤与发布，Unlock 分栏；只调整 JSX 展示结构和 CSS，不移动数据逻辑。
4. **响应式**：375/390/768/1440 宽度下无整页横向溢出；宽表在容器内滚动，Chat 上下文和文件预览可通过现有入口到达；不绕过权限。
5. **文档与交付**：将必要的导航/视觉变化同步到中英文 WebUI 设计语言与项目上下文，完成验证后按仓库流程提交、合并和推送。

## 4. 一次性验收矩阵

| 层 | 范围 | 证据 |
|---|---|---|
| 后端 | 预期 N/A：无 Java/API/schema 改动；最终仍运行编译与必要门禁证明未误伤 | Maven 输出 |
| 单元/组件 | 全量 Vitest、TypeScript、设计系统与 Layout/页面测试 | 命令报告 |
| 生产构建 | `npm run build`，静态资源可由真实服务提供 | 构建输出 |
| Mock E2E | 导航、页面主路径、Chat/Search/Documents/Collections/Files/Evaluation/Alerts/ApiKeys/Settings、响应式与键盘 | Playwright 报告 |
| 真实 UX | 用户从 `/webui/unlock` 输入 Key，通过点击进入各页；禁止用地址栏直达作为走查手段。覆盖标签、筛选、预览/弹窗、深浅主题、移动导航；必要时创建专用测试 Collection/Document 并清理 | 独立 Chromium 截图、逐张识图记录、操作日志 |
| 真实模型 | 本轮 N/A：不修改模型/RAG 行为；如真实 Chat 环境可用，只做一次有界正向问答，失败如实归为环境/ provider | 浏览器证据与日志 |
| 文档/安全 | 中英文同步、文档门禁、无 Key 入库、`git diff --check` | 脚本输出与 diff |

真实 UX 验收不能仅以截图替代 DOM/网络断言；截图用于视觉复核，功能通过仍需可见状态和请求/响应证据。

## 5. 风险与回滚

- 共享样式可能影响 Operator Console：新增 token 不得改变其既有语义；构建后运行设计系统全部门禁。若共享回归，回退共享 token，仅在 WebUI 导航作用域使用新值。
- 分组/移动导航可能改变现有查询链接和测试：继续由同一 `NAV_ITEMS` 生成 `NavLink`，保留 `rememberedRouteFor` 和过滤。
- 特殊页面 CSS 可能造成横向溢出、遮挡 composer 或抽屉：逐页真实截图与 375px 检查。
- 不执行删除、吊销、轮换等破坏性演示；需要写入时创建明确命名的临时对象，使用取消/关闭和非破坏性筛选验证，清理仅针对该临时对象。
- 回滚以本特性分支提交为单位；不使用 `git reset --hard`、`git stash` 或覆盖他人 WIP。

## 6. 规划检查记录

- 2026-12-15 第 1 轮（需求/范围/非目标）：核对用户补充的真实浏览器、禁止地址栏直达、充分数据与 `dev.sh --force-kill` 要求；已纳入验收矩阵。结果：通过，`1/3`。
- 2026-12-15 第 2 轮（代码/API/安全/兼容性）：核对路由、权限、URL 状态、token 源和现有测试；确认无 API/schema 变更。结果：通过，`2/3`。
- 2026-12-15 第 3 轮（顺序/验证/回滚/交付）：按外壳→共享→特殊布局→响应式→文档交付切片，验证与回滚明确。结果：通过，`3/3`。

## 7. 实施进度

- [x] 探索全部一级页面、主要 tab/表单/行菜单与移动布局；Stitch 24 个屏幕导出。
- [x] 基线 typecheck 与 Vitest。
- [x] 外壳和 token：四组导航、专用 nav tokens、ThemeToggle、测试顺序与 spy 恢复修正；Layout/Button/PageHeader/Dashboard 54 项定向测试通过。
- [x] Unlock 分栏与 Chat 三栏/响应式上下文：Chat/Unlock/ChatSidebar 90 项定向测试通过。
- [x] 共享视觉与主要特殊页面：页头/按钮/卡片/弹窗/tabs、Unlock、Chat、Search、Documents、Collections、Files、Settings、Evaluation、Alerts、DigitalTwins、Embeddings 已完成首轮统一。
- [x] 首轮真实浏览器桌面/移动巡检（14 个一级入口）：无 pageerror、无页面级横向溢出；截图发现 Chat 空态滚动导致页头遮挡、API Keys 移动宽表操作困难。
- [x] 修复 Chat 空会话外层滚动（仅消息存在时 `block: nearest` 跟随）和 API Keys 手机字段卡片；补充 390px 页头/composer 与密钥行操作 E2E。
- [x] 真实 UX 发现主题图例对比度 2.56:1 与图标拦截点击：改用 `--nav-subtle`、装饰图标 `pointer-events:none`；待最新构建的 14 页 axe 复测。
- [x] 真实 UX 发现默认 CORS 方法表遗漏文档 CAS 更新使用的 `PATCH`，导致浏览器编辑保存 403；已补默认配置、Java 断言和中英文配置文档，`CorsConfigTest` + `RagCorsPropertiesTest` 8/8 通过。
- [x] 真实数据主链路、深色主题、键盘与移动交互复核；外部 provider 限制见下方验证记录。
- [x] 全量 Mock E2E 328/328、Vitest 1180、lint、生产构建与设计系统门禁通过；移动菜单最后修正另跑定向复测。
- [x] 基线测试漂移修复（仅测试配置/匹配器，无生产检索行为变化）：JSON Record 7 参数 stub/verify、OpenAPI 上下文仓库 mock 与功能开关；对应定向测试通过。
- [x] Maven 全量 clean test 最终通过；实现连续三轮只读审查 `3/3`。
- [ ] 提交、合并 `main`、推送与规划归档。

### 验证记录（2026-12-15）

- 全量 Vitest：100 文件 / 1180 用例通过；TypeScript、生产构建、lint（含 i18n、对齐、表单、页头与硬编码文案）通过。
- 设计系统：20 文件 / 527 用例通过，`check:all` 通过。
- `api-key-mvp.spec.ts` + `navigation.spec.ts`：6/6 通过。会话存储断言已适配正常 Layout 写入的 `sidebar-layout`，仍断言不包含 root/business Key。
- `documents.spec.ts` + `chat.spec.ts` + `collections.spec.ts`：29/29 通过。
- 真实 dev 环境：`scripts/dev.sh`，后端 `18082`、前端 `15173`，PostgreSQL/Flyway V93 启动成功，健康检查 200。
- 真实数据已验证：创建临时 Collection、取消删除（无 DELETE）、上传 Markdown、预览完整正文、版本历史、处理记录、设置/评估/告警 tabs、API Key 创建弹窗取消、文件页、数字分身能力错误态、深色主题切换。每轮仅删除以本次运行 ID 精确匹配的临时文档和 Collection；既有数据与 Key 未修改。
- 真实限定 Collection 检索 200，返回本次唯一令牌；真实 Chat 已到达 provider，但 LongCat 账户额度耗尽（上游 402 → 服务 503），Embedding 上游 401，因此真实生成回答与向量召回未通过，明确属于外部 provider 限制。
- 14 页 axe critical/serious 扫描与键盘、对齐用例 62/62 通过；全量 Mock E2E 328/328 通过。
- `OpenApiContractTest` 42/42 通过（含 121 个 WebUI 调用点路由覆盖）；全部 JSON Record 定向测试通过。
- 最终 `mvn clean test`：BUILD SUCCESS；Core 8758 tests / 0 failures / 0 errors / 335 skipped，Starter 94 tests / 0 failures / 0 errors / 2 skipped，API、Documents、starter 其他模块、Docling 与 rag-sync 均通过。
- 实现审查：第 1 轮 CORS/安全/后端契约通过；第 2 轮前端权限/URL/请求与移动焦点通过；第 3 轮测试证据/双语文档/密钥与交付清单通过。连续 `3/3`，期间未再修改实现。
