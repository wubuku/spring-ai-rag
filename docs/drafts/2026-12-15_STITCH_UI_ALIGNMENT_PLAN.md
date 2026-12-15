# Stitch 全新 UI 对齐与共享组件返工计划

> 状态：核心返工已交付，复杂工作流精修继续（2026-12-15）
>
> 分支：`feat/webui-stitch-ui-system`；基线：`main @ 8b21ff30`。

## 1. 问题与目标

上一轮迁移主要改变导航分组、token 和少量页面样式，没有落地 Stitch 的页面结构与组件体系。Documents、API Keys、Evaluation 的表格分别使用原生 table、CSS grid 和无容器表格；按钮高度、边框、工具栏和页头也不一致。因此“token 门禁通过”不能证明视觉统一或还原 Stitch。

本轮以本地 Stitch 项目 `10291399050338986358` 的已导出屏幕为视觉基线，真正统一应用外壳、页头、按钮、表单控件、工具栏、表格/列表、面板、分页与主从布局，并逐页调整展示结构。

非目标：不修改 HTTP API、请求参数、query key、鉴权/ACL、SSE、URL 状态、mutation 顺序和业务文案；不接入 Stitch 示例数据，不增加无后端支持的假按钮。后端、数据库和模型行为不变。

## 2. 已核对事实

- Stitch 规范：`.stitch/DESIGN.md` 与 `.stitch/MIGRATION-BLUEPRINT.md`；标准按钮 32px、紧凑 28px，表格行约 40px，1px 边框、浅灰表头、12–16px 内容节奏。
- 现有共享基元只有 Button、IconButton、PageHeader、Pager、StatusBadge、Tabs、Dialog 等，没有 DataTable、DataToolbar 或统一 Panel。
- `Documents.module.css`、`Embeddings.module.css`、`Evaluation.module.css` 分别定义表格；`ApiKeys`、`ABTest`、`Alerts` 又使用各自 grid 行。
- `Button` 默认 32px，但 Search、Embeddings、Evaluation、ReembedAllButton、Files 等存在 36/40/42/44px 操作高度。
- 视觉测试只对既有实现拍基线，并未与 Stitch 对照；设计系统脚本不检查跨页表格和按钮几何一致性。

## 3. 文件级实施顺序

1. 共享基础：扩展 `Button` 尺寸；新增 `DataTable`、`DataToolbar`/`Panel`（按实际复用需要）；统一原生输入控件为 32px 标准高度；PageHeader 增加统一面包屑上下文。
2. 三个被明确指出的页面：Documents、API Keys、Evaluation。保留全部 testid、角色、单元格 `data-label`、菜单和分页行为；统一工具栏、表格容器、表头、行、操作按钮和移动卡片。
3. 高频列表：Files、Collections、Embeddings、Alerts、ABTest、Metrics、Digital Twins、Search；消除自定义表格和按钮例外，保留树表、主从详情与各 tab 的特殊信息架构。
4. Dashboard、Chat、Unlock、Settings 与对话框：对齐 Stitch 的页头、卡片、主从区域和操作区；不编造聚合数据。
5. 防回归：新增跨页几何 E2E 与共享组件测试，增加静态检查阻止页面重新定义操作控件高度/表格 chrome；更新视觉基线和双语设计语言文档。

## 4. 一次性验收矩阵

- 跨页一致性：Documents、API Keys、Evaluation 以及其余列表的标准操作按钮均为 32px，密集行内操作可为 24/28px；图标按钮与相邻按钮同高；不存在 36/40/42/44px 的页面自定义命令按钮。
- 表格：同一桌面断点下表头高度、背景、字号、padding、边框一致；行使用共享 padding、hover、选中态和操作列；容器只保留一层外边框；375/390px 下无整页横向溢出，保留既有移动卡片或局部滚动。
- 外壳与页头：所有受保护页面显示同一面包屑、页头标题/描述/操作区节奏；导航过滤、折叠、调宽、移动抽屉和路由记忆不回归。
- 功能：现有 Vitest、TypeScript、lint、生产构建、Files/Documents/API Keys/Evaluation 等 Mock Playwright 全通过；真实 Chromium 从 unlock 点击进入并完成搜索、筛选、菜单、tab、分页等非破坏性走查。
- 视觉：逐页对照 Stitch 截图并人工识图，保存 after 截图；不能仅以自动化绿色断言宣称“高度还原”。明确记录因真实数据/API 不支持而未复制的 Stitch 示例模块。
- 文档与交付：中英文设计语言和测试指南同步，文档门禁、`git diff --check` 通过；提交前检查不含解锁 Key 或本地数据。

后端 Maven 全量测试：N/A，因为不改 Java、API、schema 或运行拓扑；若意外触及后端则立即恢复范围并重跑受影响集成测试。

## 5. 风险与回滚

- DOM/角色变化可能破坏现有 E2E：优先保留 `<table>`、role、testid、data-label 和按钮可访问名称，只替换容器与 class；每改一页立即跑该页测试。
- 共享样式可能影响 Operator Console：只修改 WebUI 组件作用域；canonical token 若必须变化，先核对双端并运行 `design-system check:all`。
- 移动端表格退化可能失效：共享桌面规则不得覆盖既有 `@media (max-width: 640px)` 的卡片布局；逐页检查 390px。
- 大范围返工可能混入无关行为变更：业务 hooks 与请求代码不动；按“共享层 + 页面展示层”分提交，必要时按提交回滚，不使用 reset/stash。

## 6. 进度与规划检查

- 2026-12-15 规划第 1 轮（需求/范围/非目标）：对照用户指出的三页与 Stitch 截图，确认必须重做结构和跨页一致性，而非继续修单个搜索框。通过 `1/3`。
- 第 2 轮（代码/兼容/安全）：核对路由、现有 testid、表格移动 `data-label`、API/URL/权限边界与双端 token 约束。通过 `2/3`。
- 第 3 轮（顺序/验证/回滚）：确定共享层→三页样板→其余页面→文档交付，以及几何、功能、真实截图三层验收。通过 `3/3`。
- 共享层与全部一级页面的首轮统一已完成：面包屑/PageHeader、32/24px Button、DataTable、工具栏与控件；Documents、API Keys、Evaluation、Collections、Embeddings、Alerts、ABTest、Metrics 接入共享表格；API Keys 增加真实数据概览和前端筛选；Dashboard 增加真实集合健康表、快捷工作流和运行信息；Files、Chat、Search、Settings 完成主要操作区收敛。
- 验证：全量 Vitest 100 文件 / 1180 用例通过；设计系统 20 文件 / 527 用例通过；TypeScript、lint（仅 3 条既有 warning）、生产构建、双端 `check:all`、文档 24 项检查与 `git diff --check` 通过。
- Mock E2E：完整套件首轮 190 通过、5 条因新 DOM 结构导致旧选择器过宽失败；将导航限定到 `#app-sidebar`、集合列表限定到 `collection-row` 后，5 条全部单独通过。最终可视为 195 条通过。生产 preview 的导航、Pages、工作流连续性和 UI 一致性 27 条复测通过。
- 真实 Chromium：从 unlock 输入凭据并点击导航，14 个一级页面无 pageerror、无页面级横向溢出；最终重点复核 Dashboard、Documents、Collections、API Keys、Files、Search、Settings，均无横向溢出。截图保存在本地 `.stitch/exploration/ux/` 与 `.stitch/exploration/ui-system-rework/`，不提交。
- 明确未复制的 Stitch 内容：Dashboard 虚构待处理队列、告警/密钥趋势，Collections 虚构就绪分段与诊断，Alerts 虚构投递时间线，Evaluation 虚构指标，以及无真实 API/状态支持的批量操作和假按钮；未用假数据填充。
- 后续可选精修：Files 更深的目录树/预览三栏、Chat 多会话视觉状态、Digital Twins 工作流与复杂对话框的逐屏像素级还原。这些属于后续视觉精修，不影响本轮共享语言和核心结构已统一的结论，但不得宣称与全部 Stitch 屏幕逐像素一致。
- 追加交付：Files 已增加基于真实根目录响应的“位置 / 导入目录”侧栏，形成位置、当前目录、预览三栏；不伪造递归树。≤1280px 隐藏位置栏。`Files.test.tsx` 42/42、Files E2E 8/8、三档响应式 3/3、生产 preview 相关 10/10 通过；macOS/Linux 视觉基准已更新。
- 已推送提交：`ac9d1b4e`（共享体系与核心页面）、`03f8eb3c`（Settings/Search 精修）、`cfccdd68`（外壳与 darwin 基准）、`d07c9d6c`（Linux 基准）、`73743bec` + `8a1b4755`（Files 位置栏与基准）。
