# 单租户“3 步极简数字分身”体验走查与改进落档规划

> **文档状态**：待开工（仅落档记录，等待用户确认开工指令后实施）
> **落档日期**：2026-12-07
> **目标场景**：单租户用户以最小配置（LLM Key + Embedding Key）→ 一行命令拉起系统 → 在 Web UI 内完成全部配置并立即使用数字分身。
> **核心约束**：所有改进必须对既有外部客户（如 SceneMill / `SINGLE` & `STRICT` 既有契约）保持**零回归、默认向后兼容**。

---

## 1. 深刻反省：现状与“3 步理想状态”的 5 大真实断层

对照用户设想的理想路径（`最小化配置` → `一行命令启动` → `Web UI 完成配置即用`），对当前代码、Docker 配置、Web UI 与 Cookbook 逐项走查后，**结论是：目前尚未达到理想状态**。当前能力虽然在后端引擎与测试覆盖上已经完整（WP0–WP9 + V90–V92），但在产品最后一公里上仍是“面向后端工程师的 YAML + curl 工具箱”。

| 序号 | 理想步骤 | 当前真实状态（经代码与文件核实） | 严重度 |
| :--- | :--- | :--- | :--- |
| **G1** | 第 1 步：仅填最小化 Key（LLM + Embedding） | `.env.example` / `docker/docker-compose.yml` 暴露 10+ 环境变量；且 5 个数字分身核心开关（`rag.assistant-profiles.enabled`、`rag.openai-compatibility.enabled`、`expose-assistant-profiles-as-models`、`rag.embed-widget.enabled`、`rag.import-jobs.enabled`）默认均为 `false`，新用户必须手写一长串配置再重启。 | **P0（阻断）** |
| **G2** | 第 2 步：一行命令（如 `docker run` / 一行 `docker compose`）拉起整个系统 | ① `docker/Dockerfile` **没有前端构建阶段**，只打包旧的 `classpath:/static/webui/`，且该目录**缺少 `widget.js`**（按现有 Dockerfile 构建后 `/webui/widget.js` 直接 404）；② `docker/Dockerfile` POM 缓存层遗漏了 `spring-ai-rag-cli` 与 `spring-ai-rag-converter-docling`；③ `docker/docker-compose.yml` 默认启用 `prod` + `RAG_SECURITY_ENABLED=true` 但 `RAG_ROOT_API_KEY` 默认为空，首次启动易卡在鉴权与密码获取上；④ 尚无“单命令一键拉起（自动含 PG+pgvector+后端+WebUI+数字分身预设）”入口。 | **P0（阻断）** |
| **G3** | 第 3 步：打开 Web UI 完成数字分身全部设置 | 走查 `spring-ai-rag-webui/src/App.tsx` 与 `src/pages/`：当前仅有 14 个运维/通用 RAG 页面，**完全没有数字分身管理页面、置顶人格文档管理页面、嵌入式 Widget 管理页面与向导**。WP9 仅落了纯数据模块 `src/features/digitalTwin/starterPacks.ts`，尚未接入任何 UI 路由。 | **P0（阻断）** |
| **G4** | Web UI 内一气呵成完成“建分身 → 传资料 → 试聊 → 拿接入代码” | 现行 `docs/digital-twin-cookbook-zh-CN.md` 仍要求用户手敲 4 段 `curl`、手动记 `documentId`/`assistantProfileId`、手动拼 JSON、手动签发最小权限 API Key；Web UI 上传页也未按文件类型/大小自动分流到异步 `import-jobs` 队列并显示进度。 | **P1（高）** |
| **G5** | Cookbook 与文档极简化 | `docs/digital-twin-cookbook-zh-CN.md` 偏向运维/API 手册，缺少“单租户 3 分钟极简路径”主干入口，普通用户首屏就会被 Flyway V92、YAML 开关、`curl` 与 CLI 命令劝退。 | **P1（高）** |

---

## 2. 改进落档清单（按阶段拆解，待开工后实施）

### Phase A：最小化配置与一键启动基座（解决 G1 + G2）

1. **新增专用 Spring Profile：`digital-twin`（保护老客户零回归）**
   - 在 `spring-ai-rag-core/src/main/resources/application-digital-twin.yml` 中预设单租户数字分身全套开箱即用参数：
     - `rag.tenant.mode: SINGLE`
     - `rag.assistant-profiles.enabled: true`
     - `rag.openai-compatibility.enabled: true`
     - `rag.openai-compatibility.expose-assistant-profiles-as-models: true`
     - `rag.openai-compatibility.parameter-mode: LENIENT`
     - `rag.openai-compatibility.ignore-client-tools: true`
     - `rag.import-jobs.enabled: true`
     - `rag.embed-widget.enabled: true`
     - `rag.chat.knowledge.defer-streaming-for-evidence-safety: false`（默认即时逐 token 流式输出，体验更丝滑）
   - 既有默认 profile 与 `prod` profile **完全不变**，SceneMill 等老客户不受任何影响。

2. **极简环境变量别名与首次启动 Root Key 自举**
   - 兼容用户直觉化的最小环境变量集合：
     - `LLM_API_KEY`（自动回退映射到 `SPRING_AI_OPENAI_API_KEY` / `OPENAI_API_KEY`；可选 `LLM_BASE_URL`、`LLM_MODEL`，内置常见国内/国际厂商默认提示）
     - `EMBEDDING_API_KEY`（可选：若未单独提供且使用同厂商如 SiliconFlow，允许显式回退或一键复用；默认 `BAAI/bge-m3` 1024 维）
     - `RAG_ROOT_API_KEY`（可选：在 `digital-twin` 单租户模式下若未填写，首次启动时安全生成一次性随机强密码并持久化/在启动日志框线中醒目打印，同时支持用户自定义固定值）

3. **修复并升级 `docker/Dockerfile`（单镜像内含最新 WebUI + `widget.js`）**
   - 新增 Stage 0（`node:22-alpine`）：执行 `npm --prefix design-system run tokens:check` + `npm --prefix spring-ai-rag-webui ci && npm --prefix spring-ai-rag-webui run build`，将构建产物（含 `widget.js`、`index.html`、`assets/**`）直接打入 `spring-ai-rag-core/src/main/resources/static/webui/`，确保容器内 `/webui/` 与 `/webui/widget.js` 永远最新且零 404。
   - 补全 Maven POM 缓存层中的 `spring-ai-rag-cli/pom.xml` 与 `spring-ai-rag-converter-docling/pom.xml`。

4. **提供真正“一行命令拉起整个系统”的启动方式**
   - **方式 1（推荐，生产/持久化友好）**：新增 `docker/docker-compose.digital-twin.yml` + 根目录精简 `.env.digital-twin.example`（仅 4 行核心变量）+ 一键脚本 `scripts/start-digital-twin.sh`：
     ```bash
     LLM_API_KEY=sk-xxx EMBEDDING_API_KEY=sk-yyy ./scripts/start-digital-twin.sh
     ```
     或直接：
     ```bash
     LLM_API_KEY=sk-xxx EMBEDDING_API_KEY=sk-yyy docker compose -f docker/docker-compose.digital-twin.yml up -d
     ```
   - **方式 2（极致单容器体验评估）**：提供可选的 `docker/Dockerfile.allinone`（单容器内嵌 PostgreSQL 16 + pgvector + Spring AI RAG + WebUI，支持真正意义上的一条 `docker run -p 8081:8081 -v rag_data:/var/lib/postgresql/data -e LLM_API_KEY=... -e EMBEDDING_API_KEY=... spring-ai-rag:digital-twin` 启动），明确标注“仅限个人/单机快速体验，生产请用 Compose/外置 PG”。

---

### Phase B：Web UI「数字分身工作台」闭环落地（解决 G3 + G4）

所有新增 `.tsx`/`.module.css` 严格遵守 L1/L2 设计系统规范（零裸色值、语义 token、表单无障碍名称、图标走 Lucide、`prefers-reduced-motion` 合规、中英双语 i18n）。

1. **新增一级导航与页面：`/webui/digital-twins`（数字分身列表 + 一键创建向导）**
   - **3 步创建向导（复用并激活 `src/features/digitalTwin/starterPacks.ts`）**：
     - **Step 1 选定位**：从 3 个开箱模板选择（领域专家智囊 / 个人博客与文章分身 / 产品文档客服）或空白创建；填写分身名称、`profileKey`（自动生成拼音/slug 建议）、简介与系统人设提示词。
     - **Step 2 绑知识与护栏**：一键自动创建专属知识库 Collection（或选已有 Collection），并可当场勾选生成 4 份可编辑置顶控制文档（`GUARDRAIL` 红线护栏 / `PERSONA` 人格视角 / `STATE` 当下状态 / `EXAMPLE` 表达范例），自动完成上传与 Pin 绑定，用户全程不需要接触 `documentId`。
     - **Step 3 立即启用**：默认勾选“暴露为 OpenAI 模型别名”和“开启观点归属护栏（Attribution Guard）”，点击完成直接跳转至该分身详情工作台。

2. **新增分身详情工作台：`/webui/digital-twins/:profileKey`（4 个 Tab 一站式闭环）**
   - **Tab 1：知识投喂（Knowledge）**
     - 拖拽上传 `.md` / `.txt` / `.docx` / `.epub` / `.pptx` / `.pdf` / `.html` / `.json`。
     - 大文件或扫描版 PDF 自动路由至 `POST /api/v1/rag/documents/import-jobs` 并展示实时进度条与失败原因；支持直接查看已入库文档列表与元数据标签（`self` / `quoted` / `ai_dialogue`、`public` / `internal`）。
   - **Tab 2：人格与置顶护栏（Persona & Pinned）**
     - 可视化管理 4 类置顶文档（拖拽排序、开关启用、在线编辑内容并一键更新版本）；展示实时 **Token 预算分配条**（置顶占比 ≤35%、检索证据保底 ≥40%、输出预留）。
   - **Tab 3：实时试聊与调优（Playground）**
     - 复用现有流式对话能力，直接向该分身提问，右侧实时展示命中引用片段、归属标签与拒答/护栏触发情况，方便边改人设边验证。
   - **Tab 4：一键发布与接入（Publish & Integrate）**
     - **OpenAI / Agent 智囊接入卡片**：一键签发仅授权该分身集合的最小权限受限 API Key（复用现有 API Key 签发接口），自动拼装并支持一键复制 `base_url`、`model`、`api_key` 三元组及 `curl` / Codex / Claude Code 配置片段。
     - **官网 / 博客挂件（Embed Widget）卡片**：可视化表单配置 `displayName`、`allowedOrigins`（支持回车添加多个域名，实时校验格式并禁止通配符 `*`）、`welcomeMessage`、`disclaimerText`、限流与日配额、主题模式（`auto` / `light` / `dark`）；保存后直接生成可复制的一行 `<script>` 嵌入代码，并提供**页内沙盒预览按钮**立即体验挂件浮窗。
     - **MCP 接入卡片**：一键复制标准 `/mcp` JSON 配置片段。
     - **资产导出**：提供“导出分身配置包”入口（便于迁移备份）。

3. **单租户首屏引导优化（`Dashboard` / `Unlock`）**
   - 当系统检测到 `assistant-profiles` 已开启且当前尚无分身时，在 `Dashboard` 顶部展示一张简洁的「3 分钟创建你的第一个数字分身」引导卡片，直接跳转向导。
   - 若后端返回 `rag.assistant-profiles.enabled = false`（老客户默认环境），导航栏自动隐藏或折叠数字分身入口，保持既有客户界面零干扰。

---

### Phase C：Cookbook 与双语文档重构（解决 G5）

1. **重构 `docs/digital-twin-cookbook-zh-CN.md` 与 `docs/digital-twin-cookbook.md`**
   - **上半部分（「极简 3 步快速上线（单租户）」）**：
     - 第 1 步：准备 2 个 API Key（LLM + Embedding）；
     - 第 2 步：运行 1 行命令拉起系统；
     - 第 3 步：打开 `http://localhost:8081/webui` 跟随向导建分身、拖文档、复制接入代码。
   - **下半部分（「进阶运维与自动化（API / CLI / OCR 插件 / 多租户）」）**：保留现有的 REST API、`rag-sync` CLI、Docling/VLM-OCR 插件、6 项深度验收与回滚手册，做到“新手 3 步上手，老手有全套工程参考”。
2. **同步更新 `docker/README.md`、`docker/README-en.md`、`docs/index*.md` 并全量通过 `./scripts/verify-project-docs.sh`**。

---

## 3. 验收标准（开工实施后必须全部满足）

1. **老客户零回归**：默认配置与 `prod` profile 行为 100% 不变；`ScenemillSeamContractTest`、OpenAI 兼容测试、Flyway `V1..V92` + RLS、全量后端与 WebUI 既有单测全部绿灯。
2. **极简路径实测验收**：在干净环境中仅提供 `LLM_API_KEY` + `EMBEDDING_API_KEY`，执行 1 行启动命令 → 打开浏览器 `/webui` → 全程不敲一条 `curl` 完成“建分身 → 传文档 → 试聊 → 生成 Widget 嵌入代码并预览 → 复制 OpenAI 三元组调通 `/v1/chat/completions`”。
3. **设计系统与文档门禁全绿**：`npm --prefix design-system run check:all`、`spring-ai-rag-webui` `npm run lint` / `test:run` / `test:design-system` / `build` / Playwright E2E（含数字分身向导与暗色挂件）、`./scripts/verify-project-docs.sh` 全部退出码 0。
