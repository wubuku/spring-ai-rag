# spring-ai-rag

[![CI](https://github.com/wubuku/spring-ai-rag/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/wubuku/spring-ai-rag/actions/workflows/ci.yml) [![Nightly](https://github.com/wubuku/spring-ai-rag/actions/workflows/nightly.yml/badge.svg?branch=main)](https://github.com/wubuku/spring-ai-rag/actions/workflows/nightly.yml) ![Java 21](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white) ![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F?logo=springboot&logoColor=white) ![Spring AI 1.1](https://img.shields.io/badge/Spring%20AI-1.1-6DB33F?logo=spring&logoColor=white) ![PostgreSQL pgvector + pg_jieba](https://img.shields.io/badge/PostgreSQL-pgvector%20%2B%20pg_jieba-336791?logo=postgresql&logoColor=white) [![License: Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://www.apache.org/licenses/LICENSE-2.0)

> 📖 [English](README.md) · [简体中文](README-zh-CN.md) —— 快速跳转：[数字分身](#3-分钟构建你的-ai-数字分身)、[选型理由](#为什么选-spring-ai-rag)、[核心能力](#核心能力)、[快速开始](#快速开始)、[架构模块](#架构与模块概览)、[API 端点](#核心-api-端点)、[集成方式](#集成方式)、[文档导航](#文档导航)

基于 Spring AI 与 PostgreSQL（`pgvector` + `pg_jieba`）的企业级 **AI 数字分身（AI Digital Twin）与通用 RAG** 服务框架——一套知识与人格底座，一键暴露 **OpenAI 兼容模型服务（`/v1/chat/completions`）**、**Streamable HTTP MCP 外挂记忆（`/mcp`）**、**公开网页嵌入组件（`widget.js`）**，内置 `[cN]` 引用溯源、4 级人格护栏、多租户 RLS 与推理链干净剥离；**模型无关 · 领域解耦 · 组件化**。

---

## 3 分钟构建你的 AI 数字分身

### 一份底座，三大消费入口

在 `spring-ai-rag` 中，一个数字分身由 **知识 Collection + Assistant Profile + 4 篇置顶人格文档** 构成。配置一次，同一个分身即可同时服务三个消费入口：

```text
                  知识 Collection + Assistant Profile
                  + GUARDRAIL / PERSONA / STATE / EXAMPLE
                                     │
              ┌──────────────────────┼──────────────────────┐
              ▼                      ▼                      ▼
   OpenAI 兼容模型服务         Streamable HTTP MCP      公开嵌入组件 widget.js
   /v1/chat/completions       /mcp 外挂记忆            <script> 一行嵌入
   Codex · Claude Code ·      rag_search_knowledge     Origin 白名单
   OpenAI SDK · 多智能体       rag_get_source_evidence  限流 · 每日配额
   （零自定义头）             （逐次 ACL 授权）
```

### 三步极速上线

```bash
# 1. 在复制出的模板中填写 LLM_API_KEY 与 EMBEDDING_API_KEY
cp .env.digital-twin.example .env.digital-twin

# 2. 一条命令：生成 root key、启动技术栈并等待健康检查
./scripts/start-digital-twin.sh --env-file .env.digital-twin

# 3. 打开四合一数字分身工作台（macOS；Linux/Windows 请直接在浏览器打开该地址）
open http://127.0.0.1:8081/webui/digital-twins
```

工作台把分身创建、资料上传、实时对话与集成代码放在同一页面，无需手写 `curl`、无需记忆文档 ID。完整流程见[创建数字分身 Cookbook](docs/digital-twin-cookbook-zh-CN.md)。

### 零自定义头的 OpenAI 兼容调用

任何 OpenAI 兼容客户端只需要 `base_url`、`api_key` 与 `model` 三个字段，不需要 `X-RAG-*` 头；Collection ACL 由受限 API Key 与分身配置共同裁决：

```bash
curl -sS http://127.0.0.1:8081/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer ${RAG_API_KEY}" \
  -d '{
    "model": "twin-ludi",
    "messages": [{"role": "user", "content": "谈谈你对 RAG 架构的理解"}]
  }'
```

回答携带由 `rag.sources` / `rag.citationRegistry` 支撑的 `[cN]` 引用；推理模型的 `<think>` 思考链由服务端干净剥离，空 `content` 增量不会被误判为截断的最终回答；若 Key 无权访问该分身的 Collection，则返回 `403 collection_not_allowed`。

### 深入阅读

- [创建数字分身 Cookbook](docs/digital-twin-cookbook-zh-CN.md)——端到端部署、配置、调试、验证与回滚。
- [OpenAI 兼容就绪度](docs/openai-compatibility-readiness-zh-CN.md)——协议矩阵、`STRICT` / `LENIENT` 模式、证据与已知缺口。
- [MCP Server](docs/mcp-server-zh-CN.md)——Streamable HTTP 工具、逐次 ACL 与配置。
- [PostgreSQL + pgvector + pg_jieba 构建指南](docker/postgres-pgvector-jieba-zh-CN.md)——自包含镜像构建与中国境内源方案。

---

## 为什么选 spring-ai-rag？

| 痛点 | spring-ai-rag 方案 |
|------|-------------------|
| 数字分身无法直接接入 Codex、Claude Code 或 OpenAI SDK | 每个分身都作为标准 OpenAI 模型别名暴露在 `/v1/chat/completions` 与 `/v1/models`，三个字段即可接入，零自定义头 |
| 推理模型泄漏 `<think>` 思考链，或输出空 `content` 看似被截断 | 服务端剥离推理链，并对空增量做防截断处理，保持 OpenAI 线路契约干净 |
| 中文全文检索需要额外搜索引擎与定制镜像 | `pg_jieba` + `pgvector` 经 RRF 融合的混合检索，并提供[自包含 Docker 镜像](docker/postgres-pgvector-jieba-zh-CN.md)与一键构建 |
| API Key 可以访问所有知识库 | 最小权限 Collection ACL 加 `FORCE RLS` 多租户隔离，OpenAI、MCP、Widget 与异步路径均逐次授权 |
| 上下文紧张时人格提示词被丢弃 | `GUARDRAIL`、`PERSONA`、`STATE`、`EXAMPLE` 四级置顶；`GUARDRAIL` 永不静默丢弃，归属守卫阻止把引用内容当作分身自述 |
| 接入被单一模型厂商或大而全的捆绑锁死 | 模型无关的多 Provider 与 `DomainRagExtension`；Advisor 与服务可从 Starter 中按需独立引入 |

## 核心能力

### 数字分身与 OpenAI / MCP

- Assistant Profile 支持四级置顶控制文档与 token 预算规划，至少为检索片段保留 40% 输入窗口。
- OpenAI 兼容 `/v1/models` 与 `/v1/chat/completions`，支持 `STRICT` / `LENIENT` 参数模式、实时逐 token SSE、usage 块、幂等指纹与 `X-RAG-Ignored-Parameters` 透明提示。
- Streamable HTTP `/mcp` 外挂记忆，提供只读工具、逐次 ACL 授权与来源证据。
- 公开 `widget.js` 嵌入，具备精确 Origin 白名单、每分钟限流、每日 token 配额、可见性过滤与 AI 声明。

### 混合检索与中文分词

- pgvector HNSW 向量检索与 `pg_jieba` / `pg_trgm` 全文检索经倒数排名融合（RRF）。
- 全文策略可配置：`auto`、`pg_jieba`、`pg_trgm` 或 `none`。
- 查询改写、重排序，以及由来源快照支撑的 `[cN]` 引用注册表。

### 多租户安全与治理

- `SINGLE` / `STRICT` 多租户，配合 PostgreSQL RLS、GUC 传播与租户表 `FORCE RLS`。
- 受限 API Key、Collection 白名单、幂等键、凭据轮换与过期告警。
- 持久化 embedding jobs，支持 lease、有界重试、取消与合并；JSONB 结构化记录与 containment 过滤。

### 异构摄取与 WebUI / CLI

- 纯 Java 确定性摄取 Markdown、文本、DOCX、EPUB、PPTX、HTML、JSON、CSV 与文本层 PDF；可选 Docling / VLM OCR 转换器及大体积扫描 PDF 异步导入。
- React WebUI 内置四合一数字分身工作台，另有独立的多租户运营控制台。
- `rag-sync` 命令行工具（`push` / `export` / `apply`），支持幂等目录同步与可迁移的分身配置导出。

## 快速开始

### 方式 A：数字分身一键启动（3 分钟）

参见上文的[三步极速上线](#三步极速上线)与[创建数字分身 Cookbook](docs/digital-twin-cookbook-zh-CN.md)。按文档开启 `rag.assistant-profiles.enabled`、`rag.openai-compatibility.expose-assistant-profiles-as-models`，以及可选的 `rag.embed-widget.enabled`；所有数字分身能力均为增量能力且默认关闭。

### 方式 B：PostgreSQL + Spring Boot Starter

#### 1. 构建数据库镜像

```bash
# 自包含 pgvector + pg_jieba 镜像，并执行临时容器冒烟验证
./scripts/build-postgres-pgvector-jieba.sh --verify

# 中国境内：自动使用国内基础镜像源与阿里云 Debian APT 源，并执行冒烟验证
./scripts/build-postgres-pgvector-jieba.sh --china --verify
```

镜像 tag、架构、源码构建与网络注意事项见 [PostgreSQL + pgvector + pg_jieba 构建指南](docker/postgres-pgvector-jieba-zh-CN.md)及[英文版](docker/postgres-pgvector-jieba.md)。

#### 2. 用 psql 建扩展

```bash
createdb spring_ai_rag_dev
psql spring_ai_rag_dev -c "CREATE EXTENSION IF NOT EXISTS vector;"
psql spring_ai_rag_dev -c "CREATE EXTENSION IF NOT EXISTS pg_trgm;"
psql spring_ai_rag_dev -c "CREATE EXTENSION IF NOT EXISTS pg_jieba;"
```

随后 Flyway 在启动时自动执行从 V1 到最新版本的迁移——建表、Embedding Profile、固定维度 HNSW 索引、全文 GIN 索引、JSONB 记录、外部文档同步与租户级聊天历史。实际版本范围以 `spring-ai-rag-core/src/main/resources/db/migration/` 为准，不要在文档里写死。

#### 3. 添加 Starter 依赖

```xml
<dependency>
    <groupId>com.springairag</groupId>
    <artifactId>spring-ai-rag-starter</artifactId>
    <version>1.0.0</version>
</dependency>
```

#### 4. 配置应用

```yaml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/spring_ai_rag_dev
    username: postgres
    password: ${DB_PASSWORD}
  ai:
    openai:
      api-key: ${DEEPSEEK_API_KEY}
      base-url: https://api.deepseek.com   # 绝不要带 /v1，Spring AI 会自行拼接
      chat:
        enabled: false
        options:
          model: deepseek-chat

rag:
  embedding:
    api-key: ${RAG_EMBEDDING_API_KEY}
    base-url: https://api.siliconflow.cn
    model: BAAI/bge-m3
    dimensions: 1024
  retrieval:
    fulltext-enabled: true
    fulltext-strategy: auto   # auto | pg_jieba | pg_trgm | none
```

**OpenAI / Embedding 的 `base-url` 绝对不能带 `/v1`**：Spring AI 会再拼 `/v1/chat/completions` 或 `/v1/embeddings`，带了会变成 `/v1/v1/...` 并返回 401/404。本地运行请使用 `SPRING_PROFILES_ACTIVE=postgresql`。

#### 5. 调用 API

```bash
# RAG 问答
curl -X POST http://localhost:8081/api/v1/rag/chat/ask \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${RAG_API_KEY}" \
  -d '{"message": "什么是 RAG？"}'

# 不经过 LLM 的混合检索
curl "http://localhost:8081/api/v1/rag/search?query=RAG&limit=5"
```

完整 API 参考见 `http://localhost:8081/swagger-ui.html`。

## 架构与模块概览

### 检索流水线

```text
请求 → QueryRewriteAdvisor(+10) → HybridSearchAdvisor(+20)
     → pgvector HNSW + pg_jieba / pg_trgm 全文检索（GIN 索引）
     → RerankAdvisor(+30) → ChatClient.call() → MessageChatMemoryAdvisor → 响应
```

### 模块树

```text
spring-ai-rag/
├── spring-ai-rag-api/                 # API 接口与 DTO
├── spring-ai-rag-core/                # 核心实现（RAG、OpenAI、MCP、租户、Web）
├── spring-ai-rag-starter/             # Spring Boot 自动配置
├── spring-ai-rag-documents/           # 纯 Java 文档解析与分块
├── spring-ai-rag-converter-docling/   # 可选 Docling OCR 转换器
├── spring-ai-rag-cli/                 # rag-sync 命令行工具（push / export / apply）
├── spring-ai-rag-webui/               # React WebUI、数字分身工作台与 widget.js
├── spring-ai-rag-operator-console/    # 多租户运营控制台
├── demos/                             # 集成演示项目
├── docker/                            # 数字分身编排、单容器与 pg_jieba 镜像
├── docs/                              # 长青文档中心
└── k8s/                               # Kubernetes 部署清单
```

## 核心 API 端点

| 领域 | 端点 | 用途 |
|------|------|------|
| 数字分身 | `GET /v1/models` | 发现数字分身模型别名 |
| 数字分身 | `POST /v1/chat/completions` | 零自定义头的标准 OpenAI 对话 |
| 外挂记忆 | `POST /mcp` | Streamable HTTP MCP 工具与逐次 ACL |
| Profile | `/api/v1/rag/assistant-profiles` | 管理分身与置顶人格文档 |
| Widget | `/api/v1/rag/embed-widgets` | 注册公开嵌入组件与 Origin 白名单 |
| 问答 | `POST /api/v1/rag/chat/ask` / `POST /api/v1/rag/chat/stream` | 原生 RAG 问答与 SSE 流式 |
| 检索 | `GET /api/v1/rag/search` | 向量 + 全文混合检索 |
| 文档 | `/api/v1/rag/documents` | 上传、嵌入与版本管理 |
| 集合 | `/api/v1/rag/collections` | 知识库与 ACL 管理 |
| 文件 | `POST /api/v1/rag/files/pdf` | PDF 上传与 Markdown 转换 |
| 健康 | `GET /actuator/health` | Actuator 健康检查 |

完整契约见 [REST API 参考](docs/rest-api-zh-CN.md)与 [SSE 协议](docs/SSE-PROTOCOL.md)。

## 集成方式

进程内集成参考 `demos/README.md`；独立后端服务通过 HTTP 接入时，从业务服务指南开始：

| 方式 | 入口 | 适用场景 |
|------|------|---------|
| 完整 Starter | `demo-basic-rag` | 引入一个依赖即可快速集成 |
| 组件级 | `demo-component-level` | 已有 Spring AI 项目，选择性引入 Advisor |
| 后端 HTTP API | [业务服务接入指南](docs/business-client-integration-zh-CN.md) | 独立业务服务使用受限 Key、Collection ACL、共享 Collection 与 JSON Record 数据面 |
| 智能体 / MCP 客户端 | [MCP Server](docs/mcp-server-zh-CN.md) | 工具驱动的外挂记忆与证据检索 |
| 公开网站 | [创建数字分身 Cookbook](docs/digital-twin-cookbook-zh-CN.md) | 一行 `<script>` 嵌入分身，含 Origin 与配额控制 |

## 构建与测试

```bash
# 先安装全部模块（demos 依赖本地仓库中的 starter）
mvn -B -DskipTests install

# 测试（真实数据库）；clean 会清除 target 中已删除测试类的幽灵产物
set -a; source .env; set +a
mvn clean test

# 打包并运行 demo
mvn clean package -DskipTests
cd demos/demo-basic-rag && mvn test

# 文档门禁（24 项检查）
./scripts/verify-project-docs.sh
```

E2E、真实 LLM 冒烟与发布验证见[测试指南](docs/testing-guide-zh-CN.md)与[开发者参考](docs/developer-reference-zh-CN.md)。

## 文档导航

### 从这里开始

- [文档索引](docs/index-zh-CN.md)——全库渐进式导航
- [开发者上手](docs/getting-started-zh-CN.md)——从零跑通第一个 RAG 问答
- [创建数字分身 Cookbook](docs/digital-twin-cookbook-zh-CN.md)——旗舰级三分钟路径

### 数字分身与检索

- [OpenAI 兼容就绪度](docs/openai-compatibility-readiness-zh-CN.md)
- [MCP Server](docs/mcp-server-zh-CN.md)
- [业务服务接入指南](docs/business-client-integration-zh-CN.md)
- [架构设计](docs/architecture-zh-CN.md) · [领域扩展指南](docs/extension-guide-zh-CN.md)
- [PostgreSQL + pgvector + pg_jieba 构建指南](docker/postgres-pgvector-jieba-zh-CN.md) · [PostgreSQL 扩展说明](docs/postgresql-extensions.md)

### 配置、API 与数据

- [配置参考](docs/configuration-zh-CN.md) · [REST API 参考](docs/rest-api-zh-CN.md)
- [SSE 协议](docs/SSE-PROTOCOL.md) · [中国境内网络指南](docs/china-network-guide-zh-CN.md)
- [文件管理与 PDF-to-RAG](docs/file-management-and-pdf-rag-zh-CN.md)

### 质量、运维与排障

- [验证基线](docs/verification-baseline-zh-CN.md) · [测试指南](docs/testing-guide-zh-CN.md)
- [质量默认值](docs/quality-defaults-zh-CN.md) · [发布检查清单](docs/release-checklist-zh-CN.md)
- [部署](docs/DEPLOYMENT.md) · [故障排查](docs/troubleshooting-zh-CN.md)

### Agent 与项目协作

- [AGENTS.md](AGENTS.md) · [CLAUDE.md](CLAUDE.md) · [项目上下文](docs/project-context-zh-CN.md)
- [开发者参考](docs/developer-reference-zh-CN.md) · [交付工作流](docs/delivery-workflow-zh-CN.md)
- [WebUI 设计语言](docs/webui-design-language-zh-CN.md) · [贡献指南](CONTRIBUTING-zh-CN.md) · [变更记录](CHANGELOG-zh-CN.md)

## License

Apache License 2.0——见 <https://www.apache.org/licenses/LICENSE-2.0>。
