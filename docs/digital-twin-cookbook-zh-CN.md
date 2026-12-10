# 创建数字分身 Cookbook：从部署、配置、调试到上线验收

> 📖 [English](digital-twin-cookbook.md) · 📖 [中文](digital-twin-cookbook-zh-CN.md)
>
> 本指南面向希望基于 `spring-ai-rag` 快速构建、调试并上线**专家数字分身与多 Agent 智囊**的开发者与运维人员。所有数字分身能力均为**增量式、默认关闭**，开启后不会影响既有外部客户的原有接口契约。

---

## 1. 极简 3 步快速上线（单租户推荐）

本节是单租户与个人部署的最短路径：只需两个模型 API Key 和一条命令，无需手敲 `curl`，也无需记忆任何文档 ID。全过程约 3 分钟。后续章节是进阶运维与自动化参考，不影响本节的最短路径。

### 1.1 第 1 步：填写环境变量模板

复制 `.env.digital-twin.example` 为 `.env.digital-twin`，只填两个必填项，其余保持默认值：

```bash
cp .env.digital-twin.example .env.digital-twin
```

| 变量 | 说明 |
|---|---|
| `LLM_API_KEY` | 对话模型 API Key（任意 OpenAI 兼容服务） |
| `EMBEDDING_API_KEY` | 嵌入模型 API Key；留空时自动复用 `LLM_API_KEY` |

可选覆盖项：`LLM_BASE_URL`、`LLM_MODEL`、`EMBEDDING_BASE_URL`、`EMBEDDING_MODEL`、`EMBEDDING_DIMENSIONS`、`APP_PORT`。`RAG_ROOT_API_KEY` 留空即可，启动脚本会自动生成并持久化到 `.digital-twin.root.key`（该文件已加入 `.gitignore`）。

### 1.2 第 2 步：一条命令启动

三种方式任选其一：

方式 A（推荐，脚本自动生成 root key 并等待健康检查通过）：

```bash
./scripts/start-digital-twin.sh --env-file .env.digital-twin
```

方式 B（直接使用编排文件）：

```bash
docker compose --env-file .env.digital-twin -f docker/docker-compose.digital-twin.yml up -d
```

方式 C（单容器体验镜像，内置 PostgreSQL）：

```bash
docker build -f docker/Dockerfile.allinone -t spring-ai-rag:digital-twin .
docker run -p 8081:8081 -v rag_twin_data:/var/lib/postgresql/data \
  --env-file .env.digital-twin spring-ai-rag:digital-twin
```

看到 `READY` 即表示启动成功。解锁页面所需的 root key 位于启动日志或 `.digital-twin.root.key` 中。

### 1.3 第 3 步：在浏览器完成四合一工作台

打开 `http://127.0.0.1:8081/webui/digital-twins`，在 `/webui/unlock` 用上一步的 root key 解锁，然后跟随 3 步向导：

1. **建分身**：填写名称、人格描述与所用模型；
2. **传资料**：拖入文档，系统按文件类型与大小自动选择同步或异步摄取，并展示处理进度；
3. **拿接入代码**：复制 OpenAI 三元组（`base_url` / `api_key` / `model`）、Widget 的 `<script>` 标签或 MCP 配置。

工作台把「分身列表、资料库、在线试聊、接入代码」四件事合并在同一页面完成，无需在多个页面间来回跳转，也无需手写任何 `curl` 命令。

---

## 2. 架构总览：同一份知识与人格，一键暴露三种入口

在 `spring-ai-rag` 中，一个数字分身由**知识集合（Collection）+ 人格配置（Assistant Profile）+ 4 类置顶常驻文档（Pinned Context）**构成。配置完成后，可同时以三种形态对外提供服务：

1. **OpenAI 智囊入口（`/v1/chat/completions`）**：将数字分身暴露为标准模型别名，任意 Agent（Codex、Claude Code、OpenCode 或多 Agent 编排框架）仅填 `base_url`、`api_key`、`model` 即可直接与分身对话，无需传递自定义请求头。
2. **MCP 外挂记忆入口（`/mcp`）**：供具备工具调用能力的执行者 Agent 按需调用 `rag_search_knowledge` 与 `rag_get_source_evidence` 逐条取证。
3. **公开嵌入式对话组件（Embed Widget）**：通过一行 `<script>` 将分身安全挂载到个人主页、博客或产品文档站，内置 Origin 白名单、分钟限流、日配额与 AI 免责声明。

---

## 3. 第 1 步：基础部署与环境就绪

基础安装、数据库初始化与容器/K8s 部署步骤已在既有长青文档中详细说明，本文不重复展开，请直接按需参阅：

- 本地快速跑通：[快速开始](getting-started-zh-CN.md) 与 [开发者参考](developer-reference-zh-CN.md)
- 生产环境部署：[部署指南](DEPLOYMENT.md) 与 [多实例语义](multi-instance-semantics-zh-CN.md)
- 多租户与安全隔离：[安全边界与租户隔离](security-boundary-zh-CN.md)

在进入第 2 步前，只需确认以下 3 项前提已满足：

1. **数据库迁移已执行至最新版本**：服务以 `SPRING_PROFILES_ACTIVE=postgresql` 启动后，Flyway 自动完成从 V1 到最新版本的迁移（包含 `rag_assistant_profiles`、`rag_profile_pinned_documents`、`rag_document_import_jobs`、`rag_embed_widgets` 等新表及 `FORCE RLS` 策略）。
2. **中文检索嵌入模型与 `pg_jieba` 混合检索镜像**：中文或双语语料强烈推荐使用 `BAAI/bge-m3`（1024 维），并搭配内置 `pgvector + pg_jieba` 的 PostgreSQL 镜像以释放中文全文 + 向量 RRF 混合检索。仓库内置一键构建与验证脚本（`./scripts/build-postgres-pgvector-jieba.sh --china --verify`，详见 [PostgreSQL + pgvector + pg_jieba 构建指南](../docker/postgres-pgvector-jieba-zh-CN.md)）。
3. **对话模型上下文窗口与推理模型调优**：建议为上游对话模型配置 `>= 32768` token 的上下文窗口，确保置顶人格文档与检索片段均有充足空间。若上游使用带思考链的推理模型（如 `DeepSeek-R1`、`GLM` 系列），建议设置 `rag.timeout.read-timeout-ms=180000`、`rag.retry.retry-on-read-timeout=false` 与 `rag.chat.knowledge.max-retrieval-queries=1`，避免默认 60s 读超时叠加重试触发 `504`，同时由服务端干净剥离 `<think>` 思考链。

---

## 4. 第 2 步：开启数字分身配置开关

为保护既有外部客户零回归，所有数字分身特性开关**默认均为 `false`**。请在 `application.yml` 或对应环境变量中按需开启（完整配置项见 [配置参考](configuration-zh-CN.md)）：

```yaml
rag:
  assistant-profiles:
    enabled: true
    default-model-context-window-tokens: 32768
    default-reserved-output-tokens: 4096
    min-retrieved-chunks-budget-ratio: 0.40
    max-pinned-budget-ratio: 0.35

  openai-compatibility:
    enabled: true
    expose-assistant-profiles-as-models: true
    parameter-mode: LENIENT
    ignore-client-tools: true

  # 可选：需要处理百兆扫描版 PDF 或大书稿时开启异步导入队列
  import-jobs:
    enabled: true
    max-upload-bytes: 157286400

  # 可选：需要对外挂载官网/博客聊天气泡时开启
  embed-widget:
    enabled: true
    allow-wildcard-origin: false

  # 可选：扫描版 PDF 转写插件（二选一或级联，均默认关闭）
  pdf:
    converters:
      vlm-ocr:
        enabled: false
      docling-serve:
        enabled: false
        base-url: ""
```

配置生效后重启服务，确认健康检查正常：

```bash
curl -fsS "${RAG_BASE_URL}/actuator/health"
```

---

## 5. 第 3 步：准备知识集合与摄取异构语料

### 5.1 创建集合与最小权限凭据

按 [REST API 文档](rest-api-zh-CN.md) 创建一个专属知识集合（例如 `ludi-kb`），并为每个数字分身签发**仅授权访问该集合**的受限 API Key（遵循最小权限原则，后续所有请求通过环境变量 `RAG_API_KEY` 传入）。

### 5.2 按语料类型选择摄取方式

- **常规文档同步上传**（原生纯 Java 确定性支持 `.md`、`.txt`、`.docx`、`.epub`、`.pptx`、`.html`、`.json`、`.csv` 及文本型 `.pdf`，详见 [文件管理与 PDF-to-RAG 流程](file-management-and-pdf-rag-zh-CN.md)）：直接调用 `POST /api/v1/rag/documents/upload` 或在 WebUI 上传。
- **百兆扫描版 PDF 异步导入**（需开启 `rag.import-jobs.enabled=true` 及可选 OCR 插件）：

```bash
curl -fsS -X POST "${RAG_BASE_URL}/api/v1/rag/documents/import-jobs" \
  -H "X-API-Key: ${RAG_API_KEY}" \
  -F "collectionKey=ludi-kb" \
  -F "file=@./scanned-book.pdf" \
  -F "converterStrategy=AUTO"
```

接口返回 `202 Accepted` 与 `jobUuid`，通过 `GET /api/v1/rag/documents/import-jobs/{jobUuid}` 轮询直至状态变为 `SUCCEEDED`。

- **本地知识目录幂等同步（推荐用于博客/书稿持续更新）**：使用 `spring-ai-rag-cli` 提供的 `rag-sync push`，自动解析 Markdown 头部 YAML 元数据并按 SHA-256 跳过未变更文件：

```yaml
---
title: "关于 AI 编程的工程化思考"
attribution: self
published_at: 2026-01-15
visibility_tier: public
---
正文内容...
```

```bash
java -cp spring-ai-rag-cli/target/spring-ai-rag-cli-1.0.0.jar \
  com.springairag.cli.RagSyncCli push \
  --base-url "${RAG_BASE_URL}" \
  --api-key-env RAG_API_KEY \
  --collection ludi-kb \
  --namespace blog \
  --dir ./knowledge
```

> **认知元数据建议**：若语料包含引用他人观点或 AI 对话实录，请在元数据中标注 `attribution: quoted` 或 `attribution: ai_dialogue`，并开启下方 Profile 的 `attributionGuardEnabled: true`，避免数字分身将他人或 AI 的话误当成自己观点。

---

## 6. 第 4 步：创建数字分身 Profile 与置顶人格文档

### 6.1 创建 Assistant Profile

```bash
curl -fsS -X POST "${RAG_BASE_URL}/api/v1/rag/assistant-profiles" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${RAG_API_KEY}" \
  -d '{
    "profileKey": "twin-ludi",
    "displayName": "路迪数字分身",
    "description": "面向架构与产品讨论的领域智囊",
    "systemPrompt": "你是路迪的数字分身。严格基于知识库与置顶原则回答，知识库未覆盖的事实直接说明未知，不得编造。",
    "defaultCollectionKeys": ["ludi-kb"],
    "defaultChatMode": "KNOWLEDGE",
    "attributionGuardEnabled": true,
    "exposeAsOpenAiModel": true,
    "enabled": true,
    "contextBudget": {
      "modelContextWindowTokens": 32768,
      "reservedOutputTokens": 4096,
      "minRetrievedChunksRatio": 0.40,
      "maxPinnedRatio": 0.35
    }
  }'
```

### 6.2 绑定 4 类置顶常驻文档（Pinned Context）

先将 4 份高密度控制文档（红线护栏、核心人格、当下状态、风格范例）作为普通文档上传到 `ludi-kb` 获取各自的 `documentId`，再按角色绑定到 `twin-ludi`：

```bash
curl -fsS -X POST "${RAG_BASE_URL}/api/v1/rag/assistant-profiles/twin-ludi/pinned-documents" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${RAG_API_KEY}" \
  -d '{"documentId": 101, "pinRole": "GUARDRAIL", "sortOrder": 1, "enabled": true}'
```

依次可绑定 `GUARDRAIL`（红线护栏）、`PERSONA`（人格视角）、`STATE`（当下阶段）与 `EXAMPLE`（表达范例）。运行时系统严格保证检索片段占用不低于有效窗口的 40%；若置顶内容超限，按 `CUSTOM → EXAMPLE → STATE → PERSONA` 逆序裁剪，**`GUARDRAIL` 永不静默丢弃**。

---

## 7. 第 5 步：接入三大消费入口

### 7.1 OpenAI 智囊入口（多 Agent 团队直连）

开启 `expose-assistant-profiles-as-models: true` 后，任何兼容 OpenAI 协议的客户端或 Agent 仅需配置三元组即可接入（完整协议矩阵见 [OpenAI 兼容就绪度](openai-compatibility-readiness-zh-CN.md)）：

```json
{
  "base_url": "https://your-rag-host/v1",
  "model": "twin-ludi",
  "api_key": "<仅授权 ludi-kb 的受限 API Key>"
}
```

当多个 Agent 分别指向不同 `model`（例如 `twin-architect`、`twin-ludi`）时，它们可以作为“纯问答智囊”直接加入同一个多 Agent 讨论组；客户端自带的工具声明会在 `LENIENT + ignore-client-tools=true` 下被安全忽略并通过 `X-RAG-Ignored-Parameters` 透明回告。

### 7.2 MCP 外挂记忆入口

若执行者 Agent 需要主动检索与逐条取证，请直接按 [MCP Server 文档](mcp-server-zh-CN.md) 配置 `/mcp` 端点，复用同一份 `ludi-kb` 集合与受限 API Key。

### 7.3 公开嵌入式对话组件（Embed Widget）

创建受 Origin 白名单与日配额保护的公开 Widget：

```bash
curl -fsS -X POST "${RAG_BASE_URL}/api/v1/rag/embed-widgets" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${RAG_API_KEY}" \
  -d '{
    "widgetKey": "wgt-ludi-site",
    "assistantProfileId": 1,
    "displayName": "路迪 AI 智囊",
    "allowedOrigins": ["https://your-blog.example"],
    "welcomeMessage": "你好，欢迎就我的文章与实践提问。",
    "disclaimerText": "AI 数字分身回复，仅供参考，不代表本人实时意见。",
    "showCitations": true,
    "rateLimitPerMinute": 20,
    "dailyTokenQuota": 100000,
    "visibilityFilter": "public",
    "enabled": true
  }'
```

在目标网站 HTML 中粘贴一行脚本即可上线：

```html
<script src="https://your-rag-host/webui/widget.js"
        data-widget-key="wgt-ludi-site"
        data-api-base="https://your-rag-host"
        defer></script>
```

---

## 8. 第 6 步：调试与确认部署成功（6 项验收清单）

按以下 6 步逐项验收，全部通过即可确认数字分身已安全上线：

1. **模型发现验收**：请求 `GET ${RAG_BASE_URL}/v1/models`（携带受限 API Key），确认返回列表中包含 `"id": "twin-ludi"`。
2. **零自定义请求头问答验收**：向 `POST ${RAG_BASE_URL}/v1/chat/completions` 发送仅包含 `model: "twin-ludi"` 与 `messages` 的请求（不带 `X-RAG-Collection-Key`），确认回答命中 `ludi-kb` 语料、符合置顶人设，且返回 `rag.sources` 与 `rag.citationRegistry`。
3. **归属与拒答红线验收**：分别提问“知识库中完全不存在的近况”与“语料中标记为 `ai_dialogue` 的段落”，确认分身对未知事实明确拒答、对引用/AI 对话内容不张冠李戴。
4. **权限交集负例验收（防越权）**：使用另一把**未授权访问 `ludi-kb`** 的 API Key 请求 `model: "twin-ludi"`，必须返回 HTTP `403` 且错误码为 `collection_not_allowed`。
5. **公开 Widget 安全验收**：
   - 使用不在 `allowedOrigins` 中的 `Origin` 请求 `GET /public/widgets/wgt-ludi-site/config`，必须返回 HTTP `403`（`origin_not_allowed`）。
   - 使用白名单 `Origin` 提问，确认只召回 `visibility_tier: public` 文档，且响应包含 `disclaimer`；超过分钟限流或日配额时返回 HTTP `429`。
6. **资产可移植性备份验收**：执行 `rag-sync export --base-url "${RAG_BASE_URL}" --api-key-env RAG_API_KEY --profile twin-ludi --out ./backup`，确认导出目录包含完整的 `profile.json` 与 `manifest.json`，可用于跨环境 `rag-sync apply` 一键重建。

---

## 9. 第 7 步：常见排障与安全回滚

通用系统排障请参阅 [排障指南](troubleshooting-zh-CN.md) 与 [可观测性 Runbook](observability-runbook-zh-CN.md)；数字分身场景高频问题速查如下：

| 现象 | 常见原因 | 处理方式 |
| :--- | :--- | :--- |
| `/v1/models` 看不到分身模型 | 未开启 `rag.assistant-profiles.enabled` 或 `rag.openai-compatibility.expose-assistant-profiles-as-models`，或 Profile 的 `exposeAsOpenAiModel` 为 `false` | 核对上述三处开关均已开启，并确认租户上下文一致 |
| OpenAI 调用返回 `403 collection_not_allowed` | Profile 绑定的 `defaultCollectionKeys` 与当前 API Key 的集合白名单交集为空 | 为该 API Key 授予对应集合只读权限，或修正 Profile 的 `defaultCollectionKeys` |
| 上传扫描版 PDF 返回 `422 NO_EXTRACTABLE_TEXT` | 同步上传链路默认仅做确定性纯 Java 文本提取 | 开启 `rag.import-jobs.enabled=true` 与 `vlm-ocr` 或 `docling-serve` 插件，改走异步导入端点 |
| 公开 Widget 返回 `403 origin_not_allowed` | 请求 `Origin` 与 `allowedOrigins` 不完全匹配，或试图配置通配符 `*` | 填入完整协议+域名（不含末尾斜杠），默认拒绝 `*` |
| 线上需要立即回退到改造前状态 | 需紧急隔离新特性 | 将 `rag.assistant-profiles.enabled`、`rag.import-jobs.enabled`、`rag.embed-widget.enabled` 置为 `false` 并重启，秒级恢复既有链路，无需回滚数据库 Schema |
