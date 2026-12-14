# 配置参考

预算 TTL 默认保守结算而不退款，迟到 usage 按原窗口校正；有费用上限时未知模型价格在调用前
返回503。V66 自动回填历史 EXPIRED。见[预算结算安全](budget-settlement-safety-zh-CN.md)。

候选熔断默认启用；查询增强新增5秒扩展上限、10秒回答预留、8个零排队 worker。
完整配置与物理取消边界见[候选隔离与回答契约 §2](candidate-isolation-answer-contract-zh-CN.md#2-可选查询增强的独立时限)。

> 📖 English | 📖 中文

完整的 Spring AI RAG 配置项说明。所有业务配置通过 `rag.*` 前缀统一管理。

配置写错时的失败时机、错误消息与静默降级清单见[配置错误快速失败矩阵](config-validation-zh-CN.md)。

## 快速配置

### 最小启动配置

```yaml
# application.yml
spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/spring_ai_rag_dev
    username: postgres
    password: postgres
  ai:
    openai:
      api-key: ${OPENAI_API_KEY}
      base-url: https://api.deepseek.com
      chat:
        enabled: false

app:
  llm:
    provider: openai

rag:
  embedding:
    api-key: ${RAG_EMBEDDING_API_KEY}
```

## LLM 配置

### 提供者切换

通过 `app.llm.provider` 切换 LLM 提供者：

| 提供者 | `app.llm.provider` | 配置前缀 | 说明 |
|--------|-------------------|---------|------|
| DeepSeek | `openai` | `spring.ai.openai.*` | OpenAI 兼容接口 |
| 智谱 GLM | `openai` | `spring.ai.openai.*` | OpenAI 兼容接口 |
| Anthropic | `anthropic` | `spring.ai.anthropic.*` | 独立 starter |

**重要**：`spring.ai.openai.chat.enabled` 和 `spring.ai.anthropic.chat.enabled` 必须设为 `false`，由 `SpringAiConfig` 手动创建 Bean。

### OpenAI / DeepSeek 配置

```yaml
spring:
  ai:
    openai:
      api-key: ${OPENAI_API_KEY}
      base-url: ${OPENAI_BASE_URL:https://api.deepseek.com}
      chat:
        enabled: false
        options:
          model: ${OPENAI_MODEL:deepseek-chat}
          temperature: ${OPENAI_TEMPERATURE:0.7}
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `spring.ai.openai.api-key` | (必填) | API Key |
| `spring.ai.openai.base-url` | `https://api.deepseek.com` | API 端点；不要追加 `/v1` |
| `spring.ai.openai.chat.options.model` | `deepseek-chat` | 兼容路径的默认模型名 |
| `spring.ai.openai.chat.options.temperature` | `0.7` | 生成温度 |

### Anthropic 配置

```yaml
spring:
  ai:
    anthropic:
      api-key: ${ANTHROPIC_API_KEY}
      base-url: ${ANTHROPIC_BASE_URL:https://api.anthropic.com}
      chat:
        enabled: false
        options:
          model: ${ANTHROPIC_MODEL:claude-3-5-sonnet-20241022}
          temperature: ${ANTHROPIC_TEMPERATURE:0.7}
          max-tokens: ${ANTHROPIC_MAX_TOKENS:4096}
```

### 运行时选模

`app.models.providers` 定义彼此独立的 ChatModel 实例。每个 provider 配置
API 类型、端点、密钥占位符和一个或多个模型 ID：

```yaml
app:
  models:
    config-file: ${MODELS_CONFIG_FILE:}
    providers:
      openrouter:
        displayName: OpenRouter
        baseUrl: https://openrouter.ai/api
        apiKey: ${OPENROUTER_API_KEY:}
        apiType: openai-completions
        enabled: true
        priority: 1
        models:
          - id: xiaomi/mimo-v2-pro
            name: MiMo V2 Pro
            type: chat
            contextWindow: 600000
            maxTokens: 32000
    chatModel:
      primary: openrouter/xiaomi/mimo-v2-pro
      fallbacks: []
```

调用 `GET /api/v1/rag/models` 获取 `providerId/modelId` 引用，并将其作为
两个 Chat 端点的 `model` 字段。显式指定未知或不可用模型会返回 HTTP
400；省略 `model` 时使用 primary/fallback 链。外部 JSON 会完整替换
YAML 模型注册表，见
[multi-model-external-config-zh-CN.md](multi-model-external-config-zh-CN.md)。

#### legacy provider 与 `legacyCapabilities`

没有被 `providers` 里任何条目覆盖的 `ChatModel` **bean**，同样会出现在
`GET /api/v1/rag/models` 里，带 `"source": "legacy"`，`ref` 就是 provider 名。
这些条目自身没有任何声明，它们的能力来自 `app.models.legacyCapabilities`，
按 provider 名索引：

```yaml
app:
  models:
    legacyCapabilities:
      openai:
        streaming: true
        tool-calling: true
```

**没有声明的一律默认 `toolCalling: false`**，而这有一个看得见的后果：
WebUI 只有在**至少有一个可用模型**报告 `toolCalling: true` 时才放开
"Agent retrieval" 聊天模式，所以一个完全能用的 provider 也可能让 AGENT 模式
灰掉，屏幕上不给任何说明。`e2e/chat-real.spec.ts` 会以同样的方式失败：
`No available tool-calling model is exposed by /models`。

legacy 条目有两点与 configured 条目不同，依赖它们之前值得知道：它的 `available`
是**无条件**报 `true` 的——`ChatModelRouter` 对一个不是自己构造的 bean **不做
任何检查**；而且与 configured provider 不同，**没解析掉的 `${PLACEHOLDER}` 凭据
不会被识别**。provider 确实支持该能力时就在这里声明——产品其余部分读的就是
这份声明。

### 持久化模型调用用量账本

用量账本为属于 Chat execution 的每次模型调用记录一个有界终态事实。
记录 provider 在可用时返回的 token 用量、模型、调用用途、终态、耗时和
基于配置的成本估算。它不会保存 prompt、answer、工具参数/结果、凭据或
异常正文。记录采用 fail-open：账本暂时不可用时不能让 provider 结果或
Chat 响应失败。

```yaml
rag:
  usage:
    enabled: ${RAG_USAGE_ENABLED:true}
    cost-unit: ${RAG_USAGE_COST_UNIT:CONFIGURED_MODEL_COST}
    retention-days: ${RAG_USAGE_RETENTION_DAYS:400}
    cleanup-enabled: ${RAG_USAGE_CLEANUP_ENABLED:true}
    cleanup-batch-size: ${RAG_USAGE_CLEANUP_BATCH_SIZE:1000}
    cleanup-max-batches: ${RAG_USAGE_CLEANUP_MAX_BATCHES:20}
    cleanup-cron: ${RAG_USAGE_CLEANUP_CRON:0 20 * * * *}
    recorder-threads: ${RAG_USAGE_RECORDER_THREADS:2}
    recorder-queue-capacity: ${RAG_USAGE_RECORDER_QUEUE_CAPACITY:1000}
    record-timeout-ms: ${RAG_USAGE_RECORD_TIMEOUT_MS:2000}
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.usage.enabled` | `true` | 是否记录新的调用事实并启用持久化用量聚合 |
| `rag.usage.cost-unit` | `CONFIGURED_MODEL_COST` | 配置估算的可打印单位/币种标识 |
| `rag.usage.retention-days` | `400` | 保留 30–3650 天 |
| `rag.usage.cleanup-enabled` | `true` | 是否启用有界定时清理过期事件 |
| `rag.usage.cleanup-batch-size` | `1000` | 每批清理行数，范围 100–10000 |
| `rag.usage.cleanup-max-batches` | `20` | 每次任务最多批次数，范围 1–100 |
| `rag.usage.cleanup-cron` | `0 20 * * * *` | retention 清理的 Spring cron |
| `rag.usage.recorder-threads` | `2` | 固定账本线程数，范围 1–16 |
| `rag.usage.recorder-queue-capacity` | `1000` | 有界账本队列容量，范围 100–10000 |
| `rag.usage.record-timeout-ms` | `2000` | 同步记账等待确认的超时，范围 100–10000 毫秒 |

账本通过 Flyway V53 以增量方式写入 `rag_llm_usage_event`。非流式终态
只等待有界记账超时；流式终态异步排队。队列满、超时或数据库错误会增加
实例本地的丢失事件指标，但不会从 provider 调用路径发起重试。retention
使用有界批次和较短的数据库 statement timeout。

多租户（WP10）下，每次模型调用记账都会显式携带请求上下文中的租户 ID；
平台管理员可通过 `rag_tenant_quota_policy`（`V84`，PLATFORM_GLOBAL，无 RLS）
为指定租户启用 `daily/monthly_token_limit` 聚合硬阈值。阈值生效后，
租户级 DAY/MONTH 窗口账本（`rag_tenant_quota_window`）用条件 UPDATE/CAS
在既有 per-principal 预算之上做第二层聚合硬阈值；两层任一超限，
整个预留事务回滚并返回 429。这不是 billing、充值或成员间分配语义。
`GET /api/v1/rag/usage` 返回按 principal 隔离、按 UTC 日期范围聚合的用量。
普通认证 principal 只能查询自身；ADMIN 或 environment root 可以查询全部
principal 或指定 principal。因为响应可能聚合大量数据库行，token 合计使用
`BigDecimal`，而不是单个数据库整数。provider 未返回 usage、模型没有价格
配置或成本无法计算时都会显式表示，不会猜测为零。响应结构和隐私边界见
[REST API 参考](rest-api-zh-CN.md)。

### OpenAI Chat Completions 服务端兼容

受控兼容入口默认关闭。启用后提供 `GET /v1/models`、`GET /v1/models/{id}` 和
`POST /v1/chat/completions`；公开的 model alias 表示 RAG pipeline 与后端候选链，
**不保存固定 Collection**。Collection 范围由每次请求的 `rag.scope` 或重复发送的
`X-RAG-Collection-Key` Header 提供，并继续受 API Key ACL 限制。

```yaml
rag:
  openai-compatibility:
    enabled: ${RAG_OPENAI_COMPATIBILITY_ENABLED:false}
    parameter-mode: ${RAG_OPENAI_COMPATIBILITY_PARAMETER_MODE:STRICT}
    ignore-client-tools: ${RAG_OPENAI_COMPATIBILITY_IGNORE_CLIENT_TOOLS:false}
    require-explicit-scope: ${RAG_OPENAI_REQUIRE_EXPLICIT_SCOPE:false}
    models:
      rag-default:
        candidates: []
        mode: KNOWLEDGE
        memory: STATELESS
        allow-request-mode-override: false
        allow-request-memory-override: false
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.openai-compatibility.enabled` | `false` | 注册 `/v1/models` 与 `/v1/chat/completions` |
| `rag.openai-compatibility.parameter-mode` | `STRICT` | 参数兼容模式；`LENIENT` 只接受明确白名单中的无害字段并在 `X-RAG-Ignored-Parameters` 回报，能力类字段仍 fail-closed |
| `rag.openai-compatibility.ignore-client-tools` | `false` | 仅在 `LENIENT` 模式下生效；开启后受控忽略客户端附带的 `tools`/`tool_choice`/`functions`/`function_call`/`parallel_tool_calls` 并在 `X-RAG-Ignored-Parameters` 回报，便于固定附带工具声明的 OpenAI 客户端直连 |
| `rag.openai-compatibility.require-explicit-scope` | `false` | 要求每个请求显式提供 `rag.scope` 或 Collection Header |
| `rag.openai-compatibility.models.<alias>.candidates` | `[]` | 内部 `provider/modelId` 候选链；空列表使用全局 primary/fallback |
| `rag.openai-compatibility.models.<alias>.mode` | `KNOWLEDGE` | alias 的默认 Chat 模式 |
| `rag.openai-compatibility.models.<alias>.memory` | `STATELESS` | alias 的默认记忆模式 |
| `allow-request-*-override` | `false` | 是否允许请求覆盖 alias 的 mode/memory |

需要将 RAG 服务直接作为 OpenAI 兼容 LLM 供应商接入外部聊天或 Agent 客户端，并获得实时逐 token 流式输出时，最小组合配置为：
`RAG_OPENAI_COMPATIBILITY_ENABLED=true`、`RAG_OPENAI_COMPATIBILITY_PARAMETER_MODE=LENIENT`、
`RAG_OPENAI_COMPATIBILITY_IGNORE_CLIENT_TOOLS=true` 与
`RAG_CHAT_KNOWLEDGE_DEFER_STREAMING_FOR_EVIDENCE_SAFETY=false`。

当前是 text-only、`n=1` 的受控预览；未允许的 OpenAI 参数会明确返回兼容错误信封，
不会静默忽略。协议与范围示例见 [REST API](rest-api-zh-CN.md#openai-chat-completions-兼容预览)。

## 嵌入模型配置

嵌入模型配置独立于 Chat 提供者，始终生效。
环境变量统一使用与供应商无关的 `RAG_EMBEDDING_*` 前缀。当前示例默认使用
SiliconFlow 的 BGE-M3；变量名表达的是嵌入角色，而不是某个具体供应商。

```yaml
rag:
  embedding:
    api-key: ${RAG_EMBEDDING_API_KEY}
    base-url: ${RAG_EMBEDDING_BASE_URL:https://api.siliconflow.cn}
    model: ${RAG_EMBEDDING_MODEL:BAAI/bge-m3}
    dimensions: ${RAG_EMBEDDING_DIMENSIONS:1024}
    retry-max-attempts: ${RAG_EMBEDDING_RETRY_MAX_ATTEMPTS:3}
    request-timeout-ms: ${RAG_EMBEDDING_REQUEST_TIMEOUT_MS:30000}
    profile-key: ${RAG_EMBEDDING_PROFILE_KEY:siliconflow-bge-m3-1024-v1}
    provider: ${RAG_EMBEDDING_PROVIDER:siliconflow}
    model-revision: ${RAG_EMBEDDING_MODEL_REVISION:unspecified}
    distance-metric: COSINE
    normalization: PROVIDER_DEFAULT
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.embedding.api-key` | `""` | 嵌入服务 API Key；推荐由 `RAG_EMBEDDING_API_KEY` 提供 |
| `rag.embedding.base-url` | `https://api.siliconflow.cn` | API 端点 |
| `rag.embedding.model` | `BAAI/bge-m3` | 嵌入模型名称 |
| `rag.embedding.dimensions` | `1024` | 向量维度（必须与模型输出一致）；仅支持 `384` / `768` / `1024` / `1536` |
| `rag.embedding.request-dimensions` | `false` | 显式向兼容服务发送 `dimensions`；仅对已验证支持该参数的模型开启，环境变量 `RAG_EMBEDDING_REQUEST_DIMENSIONS` |
| `rag.embedding.retry-max-attempts` | `3` | 单次 provider 调用最大尝试次数，范围 1–10；还受依赖总时限约束，独立于持久化 job 预算 |
| `rag.embedding.request-timeout-ms` | `30000` | 单次 provider HTTP 调用超时，范围 100–120000；还会被依赖总时限进一步收紧，避免慢上游挂住线程 |
| `rag.embedding.profile-key` | `siliconflow-bge-m3-1024-v1` | 写入和检索使用的不可变模型空间身份 |
| `rag.embedding.provider` | `siliconflow` | Profile 中保存的提供商身份 |
| `rag.embedding.model-revision` | `unspecified` | 显式模型版本身份；模型语义变化必须创建新 Profile |
| `rag.embedding.distance-metric` | `COSINE` | 距离度量；本版本只支持 `COSINE` |
| `rag.embedding.normalization` | `PROVIDER_DEFAULT` | 保存于 Profile 的归一化语义 |

最小 `.env` 示例：

```dotenv
RAG_EMBEDDING_API_KEY=<embedding-provider-api-key>
RAG_EMBEDDING_BASE_URL=https://api.siliconflow.cn
RAG_EMBEDDING_MODEL=BAAI/bge-m3
RAG_EMBEDDING_DIMENSIONS=1024
```

`RAG_EMBEDDING_BASE_URL` 不要带 `/v1`；Spring AI 会自行追加
`/v1/embeddings`。`scripts/dev.sh` 默认在启动前检查 key、URL、模型和维度，
缺少配置时直接拒绝启动。只有明确设置 `RAG_EMBEDDING_STARTUP_CHECK=warn` 时才会
允许以诊断模式继续；该模式不会注入 mock embedding 或占位凭据。该检查只验证本地
配置形状，不代表远程 provider 已接受 key；真实可用性仍需执行一次实际 embedding
请求。

每个 `rag.embedding.profiles.<key>` 也支持可选的 `request-dimensions`，默认 `false`，
因此旧模型仍不接收该请求字段。使用支持可变输出维度的模型时，显式开启后发送该 Profile
的 `dimensions`；这不是本地截断向量，实际响应仍须匹配固定列维度。更改模型空间或输出维度
必须创建新 Profile，不得原地修改既有身份。

`RAG_EMBEDDING_URL` 以及所有 `SILICONFLOW_*` 嵌入变量名都已经退役，不是兼容别名，
脚本不会自动映射。如果本地 `.env` 仍保留这些变量，请在启动开发栈或真实 E2E 脚本前
改名为对应的 `RAG_EMBEDDING_*`；脚本会明确提示迁移，而不是静默使用默认值。

活动 Profile 注册在 `rag_embedding_profiles` 中，创建后身份不可变。支持的维度为
`384` / `768` / `1024` / `1536`，分别存储在固定长度的
`rag_embeddings.embedding_384 / embedding_768 / embedding_1024 / embedding_1536`
列中；其他维度在启动注册时即被拒绝。兼容窗口内新向量还会双写旧 `embedding` 列。
更换模型必须创建新 Profile 并完整重嵌入，不能只改 `dimensions`、把旧向量 cast 成
新向量，或在一次检索中混用多个 Profile。Legacy 向量只能通过显式认领并提供正确确认值接入。

#### 换 Embedding Profile：迁移、回滚与已知限制

该路径由 gated PostgreSQL 集成测试覆盖（`EmbeddingProfilePostgresIntegrationTest`
中的 `profileSwitchFrom1024To768WritesTargetVectorsAndRollsBack`、
`queryEmbeddingDimensionMustMatchTheActiveProfile`、
`changingDimensionsWithoutAnExplicitProfileKeyIsRejectedAtStartup`）：1024 维 → 768 维
新 Profile、目标向量补齐、Collection 切换、切回旧 Profile，以及只改维度的拒绝。

迁移是**在线、无停机**的，前提是目标 Profile 已在启动时注册：

1. **预配置目标 Profile**：在 `rag.embedding.profiles.<new-key>` 中填写目标 provider /
   model / `dimensions`，重启服务。启动注册会写入 `rag_embedding_profiles`，并为它建立
   专属 HNSW 索引（`idx_rag_emb_p_<profileId>_<dimensions>_hnsw`）。
   **不要复用旧 profile key**：沿用默认 key 只改维度会在启动时报
   `RAG_EMBEDDING_PROFILE_KEY must be explicit when overriding embedding identity`；
   自定义 key 但身份不一致会报 `Embedding profile identity mismatch`。两种情况都会在
   启动阶段失败，不会写入或污染向量数据。
2. **提交切换 Operation**：`POST /api/v1/rag/collections/by-key/embedding-profile/operations`，
   带 `Idempotency-Key`、`expectedCollectionVersion` 与 `targetProfileKey`。受理返回
   `202`，切换异步执行。目标 Profile 必须已注册且启用。
3. **观察进度**：`GET /api/v1/rag/operations/{operationId}`。阶段依次为
   `SCAN → WAIT_CHILDREN → COMPLETED`；`progress.documentsScanned` 可查。`SCAN` 为每个
   文档排入目标 Profile 的 embedding job；`WAIT_CHILDREN` 校验目标 Profile 的 state、
   content hash 与 chunk 数都齐全后才允许切换。
4. **失败与重试**：目标数据不完整时 worker 退回 `SCAN` 继续派发；持久失败的任务按
   `embedding-jobs` 的 attempt/backoff 重试。Operation 可用 `POST .../retry` 重试
   `DEGRADED` 或到期的 `RETRY_WAIT`。
5. **切换期间的检索行为**：目标向量全部就绪前，Collection 的
   `active_embedding_profile_id` **保持旧 Profile**，旧向量继续可查；目标向量写入相邻
   维度列（如 `embedding_768`），属于**只双写、不双读**。检索只读活动 Profile 对应的
   列，不会把旧 Profile 的向量当作新 Profile 使用；查询向量维度与活动 Profile 不一致
   时，向量分支失败并标记 `ERROR`（错误码 `IllegalStateException`），不会静默查错列。
6. **完成切换**：目标 Profile 通过完整性校验后，Collection 的活动 Profile 与维度原子
   切换，旧列数据保留。
7. **回滚**：对同一 Collection 再提交一次以旧 Profile 为 `targetProfileKey` 的
   Operation。旧 Profile 的 state 与向量在切换期间未被删除，回滚不需要重新嵌入，但仍走
   `SCAN → WAIT_CHILDREN` 完整性校验。

已知限制：

- 目标 Profile 必须先在 `rag.embedding.profiles` 中配置并在启动时注册；只向
  `rag_embedding_profiles` 插一行不足以让运行时解析模型或建立索引。
- 切换按 Collection 进行，不是全局一次性切换；多 Collection 需要各自提交 Operation。
- 不同维度的列会并存（保留旧向量用于回滚与审计），不会自动清理，存储成本由运维评估。
- 若手工删除了旧 Profile 的向量或 state，回滚会退化为一次完整重嵌入，不再是零成本。
- 取消切换不会回滚已生成的目标 Profile 向量，也不会把 Collection 切到目标 Profile。

`rag.embedding.retry-max-attempts` 控制一次 worker/provider 调用内部的 Spring Retry
预算；只重试 Spring AI transient 异常和网络访问异常，并保留默认指数退避。它与下方
`rag.embedding-jobs.default-max-attempts` /
`rag.embedding-jobs.max-attempts` 的持久化任务预算相互独立；生产环境应同时为两层设置
有限值，避免一个失败任务产生无界外部调用。

### 持久化 Embedding Jobs

job worker 用于持久化、可重试的 embedding/reindex。V41 起默认开启，因为文档正文
`SYNC` 与 `ASYNC` mutation 都先在同一事务中持久化任务；`SYNC` 只是对同一个任务做有界
等待。任务事务提交后会发布轻量 Spring Event，立即唤醒本实例的有界 worker；事件不承载
正文或可靠状态，数据库任务表仍是唯一事实来源。还可通过
`/api/v1/rag/embedding-jobs` 创建、查询、取消和重试运维任务。

```yaml
rag:
  embedding-jobs:
    enabled: ${RAG_EMBEDDING_JOBS_ENABLED:true}
    sync-wait-seconds: ${RAG_EMBEDDING_JOBS_SYNC_WAIT_SECONDS:30}
    poll-interval-ms: ${RAG_EMBEDDING_JOBS_POLL_INTERVAL_MS:30000}
    claim-batch-size: ${RAG_EMBEDDING_JOBS_CLAIM_BATCH_SIZE:4}
    lease-seconds: ${RAG_EMBEDDING_JOBS_LEASE_SECONDS:120}
    default-max-attempts: ${RAG_EMBEDDING_JOBS_DEFAULT_MAX_ATTEMPTS:3}
    max-attempts: ${RAG_EMBEDDING_JOBS_MAX_ATTEMPTS:5}
    max-documents-per-batch: 1000
    retry-backoff-seconds: ${RAG_EMBEDDING_JOBS_RETRY_BACKOFF_SECONDS:10}
    worker-concurrency: ${RAG_EMBEDDING_JOBS_WORKER_CONCURRENCY:4}
```

`poll-interval-ms` 是遗漏通知、进程重启和异常恢复的低频扫描周期，不是正常任务的主触发
路径；默认 `30000ms`，配置下限为 `10000ms`。同一事务创建多个任务只发布一次提交后
事件，worker 内部继续合并并发唤醒，并使用既有 semaphore、claim batch 和数据库 lease
约束并发。事务回滚不会发布事件；本地事件丢失也不会丢任务，最迟由恢复扫描重新发现。

worker 使用 PostgreSQL lease 与带状态/过期条件的原子 `UPDATE ... RETURNING` 支持多
worker claim，并在提交向量前校验活动 Profile、任务 lease、取消标记、request generation、
document kind、chunker version 与 content hash。相同 generation 的活动任务会合并；
正文变更会分配更高 generation 并取消旧任务，旧 worker 不能提交到新正文。
仍有重试次数时，过期租约会被重新 claim；若最后一次允许的尝试也发生租约过期，任务会
原子转为 `FAILED` 并清空租约字段，不会永久停留在 `RUNNING`。

导入与显式 embed 入口接受可选 `embeddingPolicy`：`SYNC` / `ASYNC` / `SKIP`。
提供该字段时它覆盖旧的 `embed` 布尔值；省略时保持 `embed=true→SYNC`、
`embed=false→SKIP`。显式 embed/re-embed 拒绝 `SKIP`。`ASYNC` 要求
`rag.embedding-jobs.enabled=true`，否则返回 `503 EMBEDDING_JOBS_DISABLED`。

### 文档处理运行账本

Processing Run/Stage 是 Embedding Job 之上的可查询阶段账本，记录解析、分块、嵌入、索引和收尾
五个固定阶段。它不替换 Job 的 lease、generation、重试和提交 fencing；关闭本开关只停用新账本，
旧 Job/lifecycle 路径仍可用。

```yaml
rag:
  document-processing:
    enabled: ${RAG_DOCUMENT_PROCESSING_ENABLED:true}
    housekeeping-enabled: ${RAG_DOCUMENT_PROCESSING_HOUSEKEEPING_ENABLED:true}
    housekeeping-interval-ms: ${RAG_DOCUMENT_PROCESSING_HOUSEKEEPING_INTERVAL_MS:60000}
    stuck-threshold-seconds: ${RAG_DOCUMENT_PROCESSING_STUCK_THRESHOLD_SECONDS:300}
    max-housekeeping-runs-per-scan: ${RAG_DOCUMENT_PROCESSING_MAX_HOUSEKEEPING_RUNS_PER_SCAN:100}
    stage-progress-write-interval-ms: ${RAG_DOCUMENT_PROCESSING_STAGE_PROGRESS_WRITE_INTERVAL_MS:1000}
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.document-processing.enabled` | `true` | 创建/推进 Processing Run；关闭时新账本 API 返回 `503 EMBEDDING_JOBS_DISABLED` |
| `rag.document-processing.housekeeping-enabled` | `true` | 开启有界 terminal mirror 和 stuck 收尾扫描 |
| `rag.document-processing.housekeeping-interval-ms` | `60000` | housekeeping 固定延迟，最小 10 秒 |
| `rag.document-processing.stuck-threshold-seconds` | `300` | 无 active Job 且无新 heartbeat 时判定 stuck，限制 60–3600 秒 |
| `rag.document-processing.max-housekeeping-runs-per-scan` | `100` | 每轮最多处理的 active Run，限制 1–1000 |
| `rag.document-processing.stage-progress-write-interval-ms` | `1000` | 进度写入合并窗口；阶段边界不受此窗口影响，最小 1 秒 |

新 API 和生命周期摘要见 [REST API](rest-api-zh-CN.md#文档处理运行账本)；V61 迁移只保存短错误摘要、
计数和快照 hash，不保存正文、chunk、向量、lease owner/token 或 provider secret。

### 文档生命周期与外部来源同步

```yaml
rag:
  document-lifecycle:
    strict-external-cas: ${RAG_DOCUMENT_STRICT_EXTERNAL_CAS:true}
    allow-non-default-namespace: ${RAG_DOCUMENT_ALLOW_NON_DEFAULT_NAMESPACE:true}
    idempotency-ttl-hours: ${RAG_DOCUMENT_IDEMPOTENCY_TTL_HOURS:24}
    sync-runs-enabled: ${RAG_DOCUMENT_SYNC_RUNS_ENABLED:false}
    version-restore-enabled: ${RAG_DOCUMENT_VERSION_RESTORE_ENABLED:false}
    relocation-enabled: ${RAG_DOCUMENT_RELOCATION_ENABLED:false}
    derivation-repair-enabled: ${RAG_DOCUMENT_DERIVATION_REPAIR_ENABLED:false}
    sync-run-max-missing-absolute: ${RAG_DOCUMENT_SYNC_RUN_MAX_MISSING_ABSOLUTE:1000}
    sync-run-max-missing-percent: ${RAG_DOCUMENT_SYNC_RUN_MAX_MISSING_PERCENT:20}
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.document-lifecycle.strict-external-cas` | `true` | 已存在外部身份的新 revision 必须提供 `expectedSourceRevision`；精确重放不受影响 |
| `rag.document-lifecycle.allow-non-default-namespace` | `true` | 接受显式外部 `sourceNamespace`；关闭时只允许兼容值 `default` |
| `rag.document-lifecycle.idempotency-ttl-hours` | `24` | 本地 create/upload `Idempotency-Key` 记录的保留小时数，限制为 1–168 |
| `rag.document-lifecycle.sync-runs-enabled` | `false` | 开启权威外部快照 Sync Run API 及其持久化 item receipt 查询；默认关闭，开启前应先完成一次性 PostgreSQL/E2E 验收 |
| `rag.document-lifecycle.version-restore-enabled` | `false` | 开启本地文档 `FULL` 历史版本恢复 API；外部托管文档仍不可由该入口恢复 |
| `rag.document-lifecycle.relocation-enabled` | `false` | 开启外部文档跨 Collection 原子迁移；开启前运行 relocation 专项门禁 |
| `rag.document-lifecycle.derivation-repair-enabled` | `false` | 开启有副作用的派生修复 preview/apply；只读 derivation readiness 不受此开关影响 |
| `rag.document-lifecycle.sync-run-max-missing-absolute` | `1000` | `TOMBSTONE` 快照的绝对缺失保护阈值；超出且未显式确认时拒绝完成，限制为 1–100000 |
| `rag.document-lifecycle.sync-run-max-missing-percent` | `20` | `TOMBSTONE` 快照的相对缺失保护阈值（百分比）；限制为 1–100 |

本地文档使用公开 `documentRevision` 做 PATCH/disable/restore/permanent-delete CAS。
外部文档和 JSON record 使用
`collectionKey + sourceNamespace + externalId` 身份及 opaque `sourceRevision`。正文 mutation
与派生任务同事务提交；metadata、JSONB payload 或 Collection-only 变化不请求 embedding。

对启用文档，所有非 `SKIP` 的正文 mutation 都会准备本地关键词 chunk。
V43 将它们存入独立的 `rag_document_chunks`，并用独立的
`rag_document_local_index_state` 记录 freshness；这条路径不依赖 embedding provider 或
Profile。`SKIP` 会删除当前本地 chunk，并将本地状态标为 `NOT_REQUESTED`。因此远程
embedding 分支排队、执行中或失败时，全文检索仍可通过 `KEYWORD_ONLY` 工作。当前没有
额外的关键词索引开关配置。

普通外部文本文档同步要求 `collectionKey`，且它必须指向真实存在的活动 Collection。
JSON record upsert 仍兼容 deprecated 数字输入，但最终解析到同一个以 key 为准的规范地址。
`sourceNamespace` 可以省略或为空白，服务会将其规范化为 `default`；
`allow-non-default-namespace` 控制是否接受其他显式 namespace。当前标识长度上限为：
`collectionKey` 和 `sourceNamespace` 各 128 个字符，`externalId` 255 个字符。
这些上限属于外部 Client 契约，后续迁移不得缩短。`default` 是兼容 namespace，不是默认
Collection；`NULL` Collection 只表示本地/未归属状态。

### Collection 永久清理与退役

高风险 purge 默认关闭。启用前必须完成专项 PostgreSQL、WebUI 和真实生命周期验收：

```yaml
rag:
  collection-purge:
    enabled: ${RAG_COLLECTION_PURGE_ENABLED:false}
    allow-auth-disabled: ${RAG_COLLECTION_PURGE_ALLOW_AUTH_DISABLED:false}
    confirmation-window: 15m
    operation-window: 1h
    result-retention: 24h
    apply-lease: 2m
    max-active-previews-per-owner: 20
    cleanup-batch-size: 500
    cleanup-interval: 1h
    max-documents: 10000
    max-embeddings: 100000
    max-versions: 100000
    max-derived-rows: 250000
    max-affected-chat-sessions: 1000
    max-chat-rows: 50000
    async-preview-deadline: ${RAG_COLLECTION_PURGE_ASYNC_PREVIEW_DEADLINE:60s}
    async-preview-statement-timeout: ${RAG_COLLECTION_PURGE_ASYNC_PREVIEW_STATEMENT_TIMEOUT:10s}
    async-preview-admission-lease: ${RAG_COLLECTION_PURGE_ASYNC_PREVIEW_ADMISSION_LEASE:180s}
    async-preview-max-documents: ${RAG_COLLECTION_PURGE_ASYNC_PREVIEW_MAX_DOCUMENTS:1000000}
    async-preview-max-derived-rows: ${RAG_COLLECTION_PURGE_ASYNC_PREVIEW_MAX_DERIVED_ROWS:10000000}
    async-operation-lease: ${RAG_COLLECTION_PURGE_ASYNC_OPERATION_LEASE:120s}
    async-operation-heartbeat: ${RAG_COLLECTION_PURGE_ASYNC_OPERATION_HEARTBEAT:20s}
    async-batch-deadline: ${RAG_COLLECTION_PURGE_ASYNC_BATCH_DEADLINE:60s}
    async-batch-statement-timeout: ${RAG_COLLECTION_PURGE_ASYNC_BATCH_STATEMENT_TIMEOUT:30s}
    async-batch-max-documents: ${RAG_COLLECTION_PURGE_ASYNC_BATCH_MAX_DOCUMENTS:500}
    async-batch-max-rows: ${RAG_COLLECTION_PURGE_ASYNC_BATCH_MAX_ROWS:5000}
    async-worker-concurrency: ${RAG_COLLECTION_PURGE_ASYNC_WORKER_CONCURRENCY:2}
    async-max-coordinator-attempts: ${RAG_COLLECTION_PURGE_ASYNC_MAX_COORDINATOR_ATTEMPTS:5}
    async-manifest-batch-size: ${RAG_COLLECTION_PURGE_ASYNC_MANIFEST_BATCH_SIZE:5000}
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.collection-purge.enabled` | `false` | 暴露 caller-aware capability 和 preview/apply；关闭时 endpoint 返回 `503` |
| `rag.collection-purge.allow-auth-disabled` | `false` | 仅用于显式关闭认证的本地开发；仍要求 Servlet 直接来源为 loopback，且不信任转发地址 Header |
| `confirmation-window` | `15m` | 明文一次性确认 token 与 preview 的有效窗口，范围 1m–1h |
| `operation-window` | `1h` | 已开始 apply 的总操作窗口，不能短于 confirmation window，最大 24h |
| `result-retention` | `24h` | 成功结果精确 replay 的保留期，不能短于 operation window，最大 7d |
| `apply-lease` | `2m` | APPLYING owner lease，范围 15s–15m |
| `max-active-previews-per-owner` | `20` | 单 owner 未终结 preview 上限，范围 1–100 |
| `cleanup-batch-size` | `500` | 过期 preview/result 的有界清理批次，范围 10–5000 |
| `cleanup-interval` | `1h` | preview/result 恢复与清理周期，范围 1m–24h |
| `max-documents` | `10000` | 单次同步 purge 文档上限，范围 1–100000 |
| `max-embeddings` | `100000` | 单次向量行上限，范围 1–1000000 |
| `max-versions` | `100000` | 单次文档版本行上限，范围 1–1000000 |
| `max-derived-rows` | `250000` | 其他派生/控制行总上限，范围 1–2000000 |
| `max-affected-chat-sessions` | `1000` | 受影响 owner/session 上限，范围 1–10000 |
| `max-chat-rows` | `50000` | history/memory/summary/turn replay 总行上限，范围 1–500000 |
| `async-preview-deadline` | `60s` | 异步 preview 扫描硬 deadline，范围 1s–120s |
| `async-preview-statement-timeout` | `10s` | 单条扫描 SQL timeout，范围 1s–30s |
| `async-preview-admission-lease` | `180s` | Preview admission lease，范围 150s–240s，必须覆盖 deadline 及 SQL timeout + 30s |
| `async-preview-max-documents` | `1000000` | 异步 preview 文档扫描硬上限，最大 1000000 |
| `async-preview-max-derived-rows` | `10000000` | 异步 preview 派生/引用行扫描硬上限，最大 10000000 |
| `async-operation-lease` | `120s` | Purge worker operation lease，范围 30s–180s，必须大于批次 deadline + 15s |
| `async-operation-heartbeat` | `20s` | Worker heartbeat 周期，范围 1s–60s，不能超过 lease 的三分之一 |
| `async-batch-deadline` | `60s` | 单个删除事务硬 deadline，范围 1s–120s |
| `async-batch-statement-timeout` | `30s` | 单条删除 SQL timeout，范围 1s–60s 且不大于 batch deadline |
| `async-batch-max-documents` | `500` | 每个事务最多处理的文档数，硬上限 500 |
| `async-batch-max-rows` | `5000` | 每个事务最多删除的显式依赖行数，硬上限 10000 |
| `async-worker-concurrency` | `2` | 异步 Purge worker 并发数，范围 1–8 |
| `async-max-coordinator-attempts` | `5` | 协调器可恢复重试次数，范围 1–10 |
| `async-manifest-batch-size` | `5000` | 目标清单持久化批次大小，范围 1–5000；数据留在 PostgreSQL，不全量载入 JVM |

所有配置在启动时 fail fast 校验。能力开启时还要求 Chat durable coordinator、事务管理器
和必要引用索引可用；不能以放宽配置跳过完整性检查。超过任一上限时 preview 返回冲突，
不会截断计划或执行部分清理。正式 API、权限和保留边界见
[REST API](rest-api-zh-CN.md#受保护的-collection-清理与退役)，专项门禁为
`./scripts/verify-collection-purge.sh`。

## 检索配置

```yaml
rag:
  retrieval:
    vector-weight: 0.5
    fulltext-weight: 0.5
    default-limit: 10
    min-score: 0.3
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.retrieval.vector-weight` | `0.5` | 向量检索融合权重 |
| `rag.retrieval.fulltext-weight` | `0.5` | 全文检索融合权重 |
| `rag.retrieval.fulltext-enabled` | `true` | 启用全文检索（不可用时自动降级为纯向量检索） |
| `rag.retrieval.fulltext-strategy` | `auto` | 全文检索策略（见下表） |
| `rag.retrieval.default-limit` | `10` | 默认返回结果数 |
| `rag.retrieval.min-score` | `0.3` | 模糊全文提供者（如 `pg_trgm`）的最低相似度；`pg_jieba` / English FTS 以 `@@` 判定词法命中，再用 `ts_rank` 排序 |

### 逐 Collection 覆盖检索

该能力没有服务端开关：Client 通过 Search/Chat 请求中的
`collectionCoverageMode=EACH_COLLECTION` 或 OpenAI `rag.scope.coverage_mode` 显式启用；
缺省仍为 `GLOBAL`，以保持已有 Client 的排序语义。它仅支持显式
`SELECTED_COLLECTIONS`，每次最多 20 个 Collection，`limit/maxResults` 至少等于
selected 数、最多 100。Native Search/Chat 不会自动提高调用方明确提供的不足 limit；OpenAI
协议没有 `maxResults` 字段，因此使用服务端默认值并在必要时提高到 selected 数。

执行预算为每分支最多 200 行、融合前每请求最多 8,000 行；Embedding 隔离池固定为 4 线程、
32 队列项，EACH 检索分支以进程级许可限制 80 个在途任务，并共享检索 deadline。容量拒绝、
超时和失败会在覆盖摘要中显式报告。没有数据库 schema 或迁移要求。

> 💡 `vector-weight + fulltext-weight` 建议和为 `1.0`；服务会分别校验两个权重必须是
> 有限的 `0.0..1.0` 数值，但不会自动归一化权重之和。这样可以让缩放后的加权 RRF
> 分数保持易于理解的量级。

**全文检索策略（`fulltext-strategy`）：**

| 策略 | 说明 | 依赖 |
|------|------|------|
| `auto` | 自动检测：优先 pg_jieba → pg_trgm → 纯向量 | — |
| `pg_jieba` | PostgreSQL 中文分词（推荐中文场景） | `pg_jieba` 扩展 |
| `pg_trgm` | 三元组模糊匹配 | `pg_trgm` 扩展 |
| `none` | 禁用全文检索，纯向量检索 | — |

详见 [PostgreSQL 扩展文档](postgresql-extensions.md)。

### 检索诊断

```yaml
rag:
  retrieval-diagnostics:
    enabled: ${RAG_RETRIEVAL_DIAGNOSTICS_ENABLED:true}
    persist: ${RAG_RETRIEVAL_DIAGNOSTICS_PERSIST:true}
    retention-days: ${RAG_RETRIEVAL_DIAGNOSTICS_RETENTION_DAYS:7}
    store-query-text: ${RAG_RETRIEVAL_DIAGNOSTICS_STORE_QUERY_TEXT:false}
    max-detail-bytes: ${RAG_RETRIEVAL_DIAGNOSTICS_MAX_DETAIL_BYTES:32768}
```

默认记录 outcome / empty-reason / filter 摘要，不写 query 明文。写入失败 fail-open，
不影响 Search/Chat。

### 评估套件与 citation

```yaml
rag:
  evaluation:
    managed-suites-enabled: ${RAG_EVALUATION_MANAGED_SUITES_ENABLED:true}
    citation-validation-enabled: ${RAG_EVALUATION_CITATION_VALIDATION_ENABLED:true}
    max-concurrent-runs: ${RAG_EVALUATION_MAX_CONCURRENT_RUNS:1}
    run-concurrency: ${RAG_EVALUATION_RUN_CONCURRENCY:4}
    max-cases-per-version: ${RAG_EVALUATION_MAX_CASES_PER_VERSION:200}
    max-variants-per-run: ${RAG_EVALUATION_MAX_VARIANTS_PER_RUN:4}
    semantic-batch-limit: ${RAG_EVALUATION_SEMANTIC_BATCH_LIMIT:50}
```

citation 校验只解析约定的 `[S1]` token，不是覆盖率分数。受管 suite worker 默认启用；
宿主应用覆盖 `application.yml` 且省略该属性时仍保持启用（`matchIfMissing`）。
`max-concurrent-runs` 限制同时执行的 run；`run-concurrency` 限制单个 run 内并行执行的
检索 case 数，取值上限为 8。

受管 suite 与本批次的 `KNOWLEDGE_QA` 评测默认可用；只有显式创建 Evaluation Run 才会调用
真实 Chat，普通 Chat 不会额外付出评测费用。旧 case 省略 `task` 时继续保持
`RETRIEVAL` 语义，这是为了保持已有 suite 定义和 API 行为兼容，而不是把旧逻辑作为新能力的
默认实现。`KNOWLEDGE_QA` case 可声明 `requiredFacts`、`forbiddenFacts`、
`evidenceExpectation`（`SUFFICIENT`/`INSUFFICIENT`）和可选 `judge`。确定性断言是 hard gate，
judge 只写入辅助 metrics。

### PDF 导入资源预算

```yaml
rag:
  pdf:
    max-upload-bytes: ${RAG_PDF_MAX_UPLOAD_BYTES:20971520}
    max-pages: ${RAG_PDF_MAX_PAGES:500}
    max-output-files: ${RAG_PDF_MAX_OUTPUT_FILES:256}
    max-output-bytes: ${RAG_PDF_MAX_OUTPUT_BYTES:209715200}
    conversion-timeout: ${RAG_PDF_CONVERSION_TIMEOUT:5m}
    max-in-memory-bytes: ${RAG_PDF_MAX_IN_MEMORY_BYTES:33554432}
```

以上预算默认启用，上传通过流复制到临时文件；转换、产物数量/大小和内存读取均有界。
Marker 超时会强制结束子进程并限制日志；任何超限或失败都会清理临时目录并回滚本次导入，
不留下部分 `fs_files` 记录。没有 schema 变化，不需要运维手工迁移。

## 查询改写配置

```yaml
rag:
  query-rewrite:
    enabled: true
    padding-count: 2
    synonym-dictionary:
      AI: [人工智能, Artificial Intelligence]
      机器学习: [ML, Machine Learning]
    domain-qualifiers: [皮肤科, 美容]
    llm-enabled: false
    llm-max-rewrites: 3
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.query-rewrite.enabled` | `true` | 启用查询聚焦与改写 |
| `rag.query-rewrite.padding-count` | `2` | 扩展查询数 |
| `rag.query-rewrite.synonym-dictionary` | `{}` | 同义词词典 |
| `rag.query-rewrite.domain-qualifiers` | `[]` | 领域限定词 |
| `rag.query-rewrite.llm-enabled` | `false` | 启用 LLM 辅助改写 |
| `rag.query-rewrite.llm-max-rewrites` | `3` | LLM 改写最大数 |

这些属性配置旧的/组件级 `QueryRewriteAdvisor`，不控制生产 mode-aware Chat。
生产 `KNOWLEDGE` 的查询转换由 `rag.chat.knowledge.query-transformer` 控制；
`AGENT` 由模型通过 Spring AI Tool Calling 形成工具查询。

## 重排序配置

```yaml
rag:
  rerank:
    enabled: false
    provider: heuristic
    diversity-weight: 0.2
    top-n: 5
    candidate-limit: ${RAG_RERANK_CANDIDATE_LIMIT:20}
    preferred-max-chunks-per-document: ${RAG_RERANK_PREFERRED_MAX_CHUNKS_PER_DOCUMENT:2}
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.rerank.enabled` | `false` | 启用重排序 |
| `rag.rerank.provider` | `heuristic` | 重排提供者；`none`、`noop`、`off` 表示关闭重排候选池扩展 |
| `rag.rerank.diversity-weight` | `0.2` | 结果多样性权重（避免相似结果堆叠） |
| `rag.rerank.top-n` | `5` | 调用方未提供正数 `maxResults` 时的最终结果数 fallback |
| `rag.rerank.candidate-limit` | `20` | 启用有效 rerank 时的内部候选池上限，绑定值限制为 `1..100` |
| `rag.rerank.preferred-max-chunks-per-document` | `2` | 第一遍按精确非空文档 ID 优先保留的 chunk 数，范围 `0..100`；`0` 关闭文档多样化 |

当请求的 `useRerank=true`、全局重排已启用且 provider 不是 no-op 时，检索服务使用
`max(requestedMaxResults, candidate-limit)` 作为 rerank 前的候选池；`maxResults` 仍是
Search、Chat、Agent 工具、JSON record 和 Evaluation 的最终对外数量。hybrid 检索会继续
按候选池的 `2x` 查询向量和全文通道，再以候选池上限执行加权 RRF。关闭重排、使用
no-op provider 或旧版 GET Search（该入口明确 `useRerank=false`）时，不会扩大查询池。

`candidate-limit` 只可通过服务端配置调整，推荐环境变量
`RAG_RERANK_CANDIDATE_LIMIT`。提高它可能改善 rerank 召回质量，但会增加数据库候选数、
HTTP rerank 请求体和响应延迟；先使用检索 goldenset 比较 MRR/nDCG 与延迟，再逐步调整。

候选池大于最终结果数时，有效 reranker 会先对有界候选池完整排序，再执行最终选择。
选择器第一遍按精确、非空 `documentId` 优先最多保留
`preferred-max-chunks-per-document` 项；如果不同文档不足以填满请求数量，再按 provider
原排名回填被跳过的 chunk。因此该值是软性的第一遍上限：它提高证据覆盖，但不会在
provider 已返回结果的基础上减少数量。null 或 blank 文档 ID 按独立结果处理。设置
`RAG_RERANK_PREFERRED_MAX_CHUNKS_PER_DOCUMENT=0` 可恢复原来的 provider top-N 选择。

## 文档分块配置

默认使用 `bounded-v3`，无需运维开启或手工重索引。V62自动登记旧文档的真实分块身份，
后台自动升级已有关键词和活动Profile的向量，成功后原子切换；迁移完成前旧结果仍可检索。
模型调用不在Flyway事务内，不阻塞服务就绪；每实例并发1、每30秒最多2篇、每篇/Profile
每轮最多3次尝试。只为已有COMPLETED向量重新调用Embedding；关键词-only、SKIP/NOT_REQUESTED
不会产生新模型费用，后者也不擅自生成索引。超限/原子行等永久错误保留旧数据和真实身份，
任务安全code可在 `rag_chunking_upgrade_tasks` 查询；正文或目标变更后重新评估永久失败。
V63 默认补齐无人值守恢复：临时服务故障或提交冲突先做最多三次短期尝试（间隔60秒），再进入
`COOLDOWN`，首次1小时、恢复轮次倍增至最多24小时；冷却到期自动开始新轮次，应用重启不丢
恢复进度。供应商拒绝或未知异常直接进入最长冷却，配置/服务恢复后无需改正文或手工重置任务。
确定性分块/向量形状错误仍为 `FAILED/PERMANENT`，保留旧索引而不反复调用模型。
历史通用失败/重试自动迁为未知冷却，历史租约耗尽迁为临时冷却；确定性失败不重新排队。

同一活动Profile的重试批处理跨实例共享每UTC小时12次配额；缺额持久延期至下一小时，数据库
配额故障不调用模型。首次升级维持原吞吐，关键词-only不占模型配额。此配额限制重试文档的
批处理入口数，**不是token、金额或供应商HTTP次数硬限额**：batch/fallback和模型内部重试
仍可能产生多次调用。默认不要求新增环境变量；低基数指标和安全SQL见
[自动升级恢复排障](troubleshooting-zh-CN.md#分块自动升级恢复)。
`legacy-v2` 仅是显式应急回退，恢复旧配置后的派生物同样由后台自动重建，不伪造版本标签。
正常发布不要求改环境变量；关闭自动升级只用于明确的应急控制。
Flyway在应用启动前完成schema升级；不保证旧/新二进制共用数据库的混合版本滚动发布。

```yaml
rag:
  chunk:
    profile: bounded-v3
    auto-upgrade-enabled: true
    upgrade-recovery:
      cooldown: PT1H
      max-cooldown: PT24H
      retry-documents-per-hour: 12
    max-input-chars: 1000000
    max-chunks: 20000
    preview-max-chars: 100000
    default-chunk-size: 1000
    default-chunk-overlap: 100
    min-chunk-size: 100
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.chunk.profile` | `bounded-v3` | `legacy-v2` / `bounded-v3`；环境变量 `RAG_CHUNK_PROFILE` |
| `rag.chunk.auto-upgrade-enabled` | `true` | 自动升级；应急覆盖 `RAG_CHUNK_AUTO_UPGRADE_ENABLED` |
| `rag.chunk.upgrade-recovery.cooldown` | `PT1H` | 临时故障耗尽后的初始冷却，1分钟–24小时；`RAG_CHUNK_UPGRADE_COOLDOWN` |
| `rag.chunk.upgrade-recovery.max-cooldown` | `PT24H` | 不小于初始冷却、最多7天；`RAG_CHUNK_UPGRADE_MAX_COOLDOWN` |
| `rag.chunk.upgrade-recovery.retry-documents-per-hour` | `12` | Profile跨实例UTC小时重试批处理配额，1–1000；`RAG_CHUNK_UPGRADE_RETRY_DOCUMENTS_PER_HOUR` |
| `rag.chunk.max-input-chars` | `1000000` | v3 文本输入限额；`RAG_CHUNK_MAX_INPUT_CHARS` |
| `rag.chunk.max-chunks` | `20000` | v3 输出块数上限；`RAG_CHUNK_MAX_CHUNKS` |
| `rag.chunk.preview-max-chars` | `100000` | 所有策略的只读 preview 输入限额；`RAG_CHUNK_PREVIEW_MAX_CHARS` |
| `rag.chunk.default-chunk-size` | `1000` | 默认分块大小（字符） |
| `rag.chunk.default-chunk-overlap` | `100` | 分块重叠大小（字符） |
| `rag.chunk.min-chunk-size` | `100` | 生成分块的尽力而为目标，不是丢弃短文档的准入门槛 |

v3 要求 size>=32、0<=overlap<size、0<=min<=size，输入/块数限额为正。尺寸使用 Java
UTF-16 字符数而不是 token；最终 payload 的标题前缀、重复表头也占用预算。
普通文本 overlap 是上限，实际最多为扣除标题后正文容量的一半，保证前进和有界重复；
保护块按整行拆分，不额外注入正文 overlap。
原文位置为 `[startPos,endPos)`，不切断 emoji surrogate pair；同级标题替换当前层，
代码围栏、独占行 `$$` 公式和合法 pipe table 受保护。超长保护块按原文行拆分，长表续块
复制表头；不可安全拆分的超长单行显式报错，不截断、不允许无限长特例。
代码/公式续块保留原行及缩进，不自动补闭合围栏或公式定界符；诊断会标记按行拆分，
调用方不要将每个续块误当作独立、语法闭合的 Markdown 片段。

v3 identity 为 `bounded-v3:size:min:overlap:maxInputChars:maxChunks`。JSON_RECORD 保留
`json-record-v1:single` 单块契约，不套用普通文本尺寸拆分。只读诊断见
[分块预览 API](rest-api-zh-CN.md#get-apiv1ragdocumentsidchunkspreview)。

## JSON 结构化记录配置

```yaml
rag:
  structured-records:
    max-jsonb-payload-bytes: ${RAG_STRUCTURED_RECORDS_MAX_JSONB_PAYLOAD_BYTES:1048576}
    max-retrieval-text-chars: ${RAG_STRUCTURED_RECORDS_MAX_RETRIEVAL_TEXT_CHARS:10000}
    max-batch-size: ${RAG_STRUCTURED_RECORDS_MAX_BATCH_SIZE:20}
    max-batch-payload-bytes: ${RAG_STRUCTURED_RECORDS_MAX_BATCH_PAYLOAD_BYTES:10485760}
    max-search-results: ${RAG_STRUCTURED_RECORDS_MAX_SEARCH_RESULTS:20}
    max-payload-filter-bytes: ${RAG_STRUCTURED_RECORDS_MAX_PAYLOAD_FILTER_BYTES:16384}
    max-payload-filter-depth: ${RAG_STRUCTURED_RECORDS_MAX_PAYLOAD_FILTER_DEPTH:8}
    agent-tool-enabled: ${RAG_JSON_AGENT_TOOL_ENABLED:false}
    agent-tool-max-results: 5
    agent-tool-max-payload-bytes: 32768
```

这些限制用于保护 JSONB 请求、批量请求和响应大小，不会改变 embedding 输入：
只有调用者提供的 `retrievalText` 会被分块和嵌入。`jsonbPayload` 以 JSONB 保存，不计算
hash；API 设计上也没有 payload hash 配置。`payloadContains` 使用 PostgreSQL
`jsonb @>` 做精确子树包含过滤，默认限制 16 KiB 和 8 层嵌套。可选的
`searchJsonRecords` Spring AI Tool 默认关闭；启用后仍由服务端注入 Collection/ACL
范围，模型只能提供查询、payload 子树和结果数。

## 集成 operation 可观测性

```yaml
rag:
  integration-observability:
    enabled: ${RAG_INTEGRATION_OBSERVABILITY_ENABLED:true}
    retention: ${RAG_INTEGRATION_OBSERVABILITY_RETENTION:90d}
    max-query-range: ${RAG_INTEGRATION_OBSERVABILITY_MAX_QUERY_RANGE:31d}
    max-collection-breakdown-items: ${RAG_INTEGRATION_OBSERVABILITY_MAX_COLLECTION_BREAKDOWN_ITEMS:100}
    queue-capacity: ${RAG_INTEGRATION_OBSERVABILITY_QUEUE_CAPACITY:10000}
    flush-batch-size: ${RAG_INTEGRATION_OBSERVABILITY_FLUSH_BATCH_SIZE:500}
    flush-interval: ${RAG_INTEGRATION_OBSERVABILITY_FLUSH_INTERVAL:1s}
    shutdown-drain-timeout: ${RAG_INTEGRATION_OBSERVABILITY_SHUTDOWN_DRAIN_TIMEOUT:5s}
    cleanup-batch-size: ${RAG_INTEGRATION_OBSERVABILITY_CLEANUP_BATCH_SIZE:5000}
    cleanup-interval: ${RAG_INTEGRATION_OBSERVABILITY_CLEANUP_INTERVAL:1h}
```

| 配置 | 默认值 | 校验 / 含义 |
|---|---:|---|
| `enabled` | `true` | 开启记录与查询 API；关闭时查询返回 `503` |
| `retention` | `90d` | 整天，7–730 天 |
| `max-query-range` | `31d` | 整天，1–90 天，且不能超过 retention |
| `max-collection-breakdown-items` | `100` | 1–1000 条 Collection contribution |
| `queue-capacity` | `10000` | 100–100000 个请求观测 |
| `flush-batch-size` | `500` | 10–5000，且不能超过 queue capacity |
| `flush-interval` | `1s` | 100 ms–60 s |
| `shutdown-drain-timeout` | `5s` | 0–30 s |
| `cleanup-batch-size` | `5000` | 每次有界删除 100–50000 条过期行 |
| `cleanup-interval` | `1h` | 1 分钟–24 小时 |

记录器只分类有限的稳定集成路由，捕获最终 HTTP status 与 wall duration，并异步 upsert
UTC 小时聚合。queue/repository 故障对业务请求 fail-open，并通过固定 reason counter
暴露。`GET /api/v1/rag/integration-observability` 返回 best-effort 聚合，不是 billing、
quota、审计或 mutation receipt。

Micrometer 只使用固定低基数标签：`operation`、`status_class`、`principal_type`、
`result` 与 `reason`。principal ID、Collection key、external ID、请求路径和 payload
都不进入标签。V54 只在 PostgreSQL 聚合行中保存 stable principal/Collection 引用。

## Chat 执行配置

```yaml
rag:
  chat:
    default-mode: KNOWLEDGE
    context-assembly:
      enabled: true
      neighbor-radius: 1
      max-seeds: 20
      max-window-characters: 4000
    knowledge:
      query-transformer: none
      query-transform-timeout-seconds: 30
      query-expander-variants: 2
      query-expander-include-original: true
      max-retrieval-queries: 3
      allow-empty-context: false
      evidence-safety-enabled: true
      defer-streaming-for-evidence-safety: ${RAG_CHAT_KNOWLEDGE_DEFER_STREAMING_FOR_EVIDENCE_SAFETY:true}
      safe-answer-text: 根据当前授权范围内可检索到的资料，无法确认该问题的答案。请补充更具体的信息，或提供相关资料后再试。
      max-buffered-answer-chars: 64000
    agent:
      enabled: true
      max-tool-rounds: 3
      max-retrieval-calls: 3
      max-results-per-call: 10
      max-unique-sources: 20
      max-tool-result-characters: 24000
    history:
      lease-ttl-seconds: 30
      lease-renew-interval-seconds: 10
    idempotency:
      enabled: true
      retention-hours: 24
      response-snapshot-max-bytes: 524288
      execution-snapshot-max-bytes: 65536
      max-attempts: 3
      lease-grace-ms: 10000
      cleanup-batch-size: 500
      cleanup-interval-ms: 600000
      cleanup-initial-delay-ms: 60000
    static-knowledge:
      enabled: false
      locations: []
      file-extensions: [md, markdown, txt]
      max-files-per-root: 200
      max-file-bytes: 262144
      max-total-bytes: 10485760
      chunk-max-characters: 4000
      chunk-overlap-characters: 200
      retrieval-max-results: 5
      retrieval-max-result-characters: 24000
      fail-fast: true
      visibility: GLOBAL
    skills:
      enabled: false
      locations: []
      max-skills: 50
      max-skill-body-bytes: 131072
      max-reference-bytes: 262144
      max-catalog-characters: 24000
      max-loads-per-request: 4
      max-reference-reads-per-request: 8
      fail-fast: true
    http-tools:
      enabled: false
      max-total-response-bytes: 262144
      endpoints: []
```

| 属性 | 默认值 | 说明 |
|---|---|---|
| `rag.chat.default-mode` | `KNOWLEDGE` | `ChatRequest.mode` 省略时使用的模式 |
| `rag.chat.context-assembly.enabled` | `true` | `KNOWLEDGE` 检索后是否按有界邻居补全证据；应急覆盖 `RAG_CHAT_CONTEXT_ASSEMBLY_ENABLED` |
| `rag.chat.context-assembly.neighbor-radius` | `1` | 每个已命中 chunk 的前后邻居范围，`0..2`；覆盖 `RAG_CHAT_CONTEXT_ASSEMBLY_NEIGHBOR_RADIUS` |
| `rag.chat.context-assembly.max-seeds` | `20` | 一次组装最多处理的已注册命中 seed 数，`1..40`；覆盖 `RAG_CHAT_CONTEXT_ASSEMBLY_MAX_SEEDS` |
| `rag.chat.context-assembly.max-window-characters` | `4000` | 单个组装窗口字符上限，`256..16000`；覆盖 `RAG_CHAT_CONTEXT_ASSEMBLY_MAX_WINDOW_CHARACTERS` |
| `rag.chat.knowledge.query-transformer` | `none` | `none` 或 `spring-ai`；`postgresql`、`local`、`prod` profile 使用 `spring-ai` |
| `rag.chat.knowledge.query-transform-timeout-seconds` | `30` | Spring AI 历史压缩调用超时；可用 `RAG_CHAT_QUERY_TRANSFORM_TIMEOUT_SECONDS` 覆盖 |
| `rag.chat.knowledge.query-expander-variants` | `2` | 启用 `spring-ai` 策略时由 LLM 生成的检索变体数量；可用 `RAG_CHAT_QUERY_EXPANDER_VARIANTS` 覆盖 |
| `rag.chat.knowledge.query-expander-include-original` | `true` | 是否保留原始请求作为额外检索查询；可用 `RAG_CHAT_QUERY_EXPANDER_INCLUDE_ORIGINAL` 覆盖 |
| `rag.chat.knowledge.max-retrieval-queries` | `3` | 每个 `KNOWLEDGE` attempt 最多计划的检索 query 数，范围 `1..5`；可用 `RAG_CHAT_KNOWLEDGE_MAX_RETRIEVAL_QUERIES` 覆盖 |
| `rag.chat.knowledge.allow-empty-context` | `false` | false 时，零召回会向模型注入明确的“无证据”指令 |
| `rag.chat.knowledge.evidence-safety-enabled` | `true` | `KNOWLEDGE` 是否启用确定性证据安全门；仅建议作为应急开关，覆盖 `RAG_CHAT_KNOWLEDGE_EVIDENCE_SAFETY_ENABLED` |
| `rag.chat.knowledge.defer-streaming-for-evidence-safety` | `true` | `true` 时流式 `KNOWLEDGE` 先缓存全文待证据安全门通过后再输出；设为 `false` 时直接逐 token 透传上游流（结束时不再重复输出全文），仍照常输出 `evidenceAssessment`/`sources`/`usage`，覆盖 `RAG_CHAT_KNOWLEDGE_DEFER_STREAMING_FOR_EVIDENCE_SAFETY` |
| `rag.chat.knowledge.safe-answer-text` | 固定中文安全回答 | 证据不足或评估不可用时返回的受控回答；不能为空，覆盖 `RAG_CHAT_KNOWLEDGE_SAFE_ANSWER_TEXT` |
| `rag.chat.knowledge.max-buffered-answer-chars` | `64000` | 流式 `KNOWLEDGE` 在证据评估前允许缓存的答案字符上限，范围 `1024..262144`；覆盖 `RAG_CHAT_KNOWLEDGE_MAX_BUFFERED_ANSWER_CHARS` |
| `rag.chat.agent.enabled` | `true` | 是否启用 `AGENT` 模式 |
| `rag.chat.agent.max-tool-rounds` | `3` | 单次 attempt 的 Spring AI 工具调用轮数上限 |
| `rag.chat.agent.max-retrieval-calls` | `3` | 单次 attempt 未命中缓存的知识检索调用上限 |
| `rag.chat.agent.max-results-per-call` | `10` | 单次工具检索的服务端结果数上限 |
| `rag.chat.agent.max-unique-sources` | `20` | 多次工具调用累计保留的唯一 source chunk 上限 |
| `rag.chat.agent.max-tool-result-characters` | `24000` | 工具结果序列化字符上限；会以合法 JSON 安全减少结果/截断 snippet |
| `rag.chat.history.lease-ttl-seconds` | `30` | 单个 principal/session 请求的数据库 lease TTL |
| `rag.chat.history.lease-renew-interval-seconds` | `10` | lease 续租间隔 |
| `rag.chat.idempotency.enabled` | `true` | keyed Chat operation 与重放总开关；关闭时带 key 请求返回 `IDEMPOTENCY_DISABLED` |
| `rag.chat.idempotency.retention-hours` | `24` | 终态 operation 与 stale orphan 的保留时间；范围 1–168 |
| `rag.chat.idempotency.response-snapshot-max-bytes` | `524288` | UTF-8 响应快照上限；范围 65536–2097152 |
| `rag.chat.idempotency.execution-snapshot-max-bytes` | `65536` | UTF-8 不可变执行快照上限；范围 16384–262144 |
| `rag.chat.idempotency.max-attempts` | `3` | durable execution 总尝试上限，含 stale 接管；范围 1–8 |
| `rag.chat.idempotency.lease-grace-ms` | `10000` | 加在 Chat deadline 上的 operation lease 宽限；范围 1000–60000 |
| `rag.chat.idempotency.cleanup-batch-size` | `500` | 每次维护最多清理的终态/stale orphan 行数；范围 1–5000 |
| `rag.chat.idempotency.cleanup-interval-ms` | `600000` | cleanup 固定延迟间隔；范围 10000–86400000 |
| `rag.chat.idempotency.cleanup-initial-delay-ms` | `60000` | 服务启动后的首次 cleanup 延迟；范围 1–86400000 |
| `rag.chat.static-knowledge.enabled` | `false` | 启用启动期构建的非 embedding 静态知识快照 |
| `rag.chat.static-knowledge.locations` | `[]` | `classpath:`、`classpath*:`、`file:` 或受限 `jar:file:...!/prefix/` 资源目录 |
| `rag.chat.static-knowledge.file-extensions` | `[md, markdown, txt]` | 允许读取的 UTF-8 文件扩展名 |
| `rag.chat.static-knowledge.max-files-per-root` | `200` | 单个配置根的文件数上限 |
| `rag.chat.static-knowledge.max-file-bytes` | `262144` | 单文件字节上限 |
| `rag.chat.static-knowledge.max-total-bytes` | `10485760` | 所有静态知识根累计字节上限 |
| `rag.chat.static-knowledge.chunk-max-characters` | `4000` | 按 Markdown 标题和段落切分时的目标 chunk 字符上限 |
| `rag.chat.static-knowledge.chunk-overlap-characters` | `200` | 相邻 chunk 的字符重叠；必须小于 chunk 上限 |
| `rag.chat.static-knowledge.retrieval-max-results` | `5` | 单次静态词法检索结果上限 |
| `rag.chat.static-knowledge.retrieval-max-result-characters` | `24000` | 单次静态检索返回文本总字符上限 |
| `rag.chat.static-knowledge.fail-fast` | `true` | 加载失败时阻止启动；false 时整个静态快照降级且不发布部分结果 |
| `rag.chat.static-knowledge.visibility` | `GLOBAL` | 当前唯一支持的可见性；内容对所有已授权 Chat principal 相同 |
| `rag.chat.skills.enabled` | `false` | 启用 AGENT Runtime Skill catalog 和加载工具 |
| `rag.chat.skills.locations` | `[]` | 包含 `<skill-name>/SKILL.md` 的 classpath/filesystem/JAR 资源根 |
| `rag.chat.skills.max-skills` | `50` | Skill 数量上限 |
| `rag.chat.skills.max-skill-body-bytes` | `131072` | 单个 `SKILL.md` 正文字节上限 |
| `rag.chat.skills.max-reference-bytes` | `262144` | 单个 `references/` 文件及单次 reference 读取上限 |
| `rag.chat.skills.max-catalog-characters` | `24000` | Level 1 catalog 和单次 `loadSkill` 输出字符上限 |
| `rag.chat.skills.max-loads-per-request` | `4` | 单请求最多加载的 Skill 数 |
| `rag.chat.skills.max-reference-reads-per-request` | `8` | 单请求最多读取的 Skill reference 数 |
| `rag.chat.skills.fail-fast` | `true` | Skill 加载失败时阻止启动；false 时 catalog 降级且不注册 Skill 工具 |
| `rag.chat.http-tools.enabled` | `false` | 启用服务端配置、Skill gated 的只读 HTTPS 工具 |
| `rag.chat.http-tools.max-total-response-bytes` | `262144` | 单个逻辑请求累计 HTTP 响应字节预算 |
| `rag.chat.http-tools.endpoints` | `[]` | 固定 endpoint 列表；模型不能提供 URL、method、header 或 credential |

模式语义：

- `KNOWLEDGE` 始终通过项目混合检索器和可选 reranker 执行 Spring AI Modular RAG。
- 正常的 `postgresql`、`local`、`prod` profile 使用 Spring AI 内置的
  `CompressionQueryTransformer` 处理带历史的追问，并使用内置
  `MultiQueryExpander` 生成检索查询。默认保留原始请求，再生成两个额外变体；
  项目提供的 `BoundedMultiQueryExpander` 会在 advisor 执行前按
  `max-retrieval-queries` 收敛 fan-out，trim 空白项并按精确文本去重，同时保留
  Spring AI `Query` 的 history/context。项目提供的提示词要求保留产品名、引号短语、
  标识符和其他特殊词，并至少生成一个精确词检索变体。项目的
  `ProjectDocumentJoiner` 在 rerank 前按稳定 chunk identity 合并结果。这样即使语义改写产生了近义描述，
  也不会丢失 `破皮沙发` 这样的精确词；当配置的变体数超过预算时，也不会先为无效
  fan-out 生成多余的扩展请求。
- `query-expander-variants` 表示请求 LLM 生成的变体数，`max-retrieval-queries` 表示
  原始 query 与有效变体合计的上限。`include-original=true,max-retrieval-queries=1`
  时不调用多查询扩展模型，直接检索一次原始/转换后 query。KNOWLEDGE 使用该独立预算；
  `AGENT` 仍使用 `rag.chat.agent.max-retrieval-calls`。响应的
  `metadata.retrieval.queryExpansion` 与持久化 retrieval trace 的 attempt metadata
  只记录有界整数/布尔摘要，不记录扩展 query 文本。
- `AGENT` 使用 Spring AI Tool Calling；模型必须声明
  `capabilities.toolCalling=true`，Collection/document/credential 范围仍由服务端持有。
- `PLAIN` 不检索，并拒绝检索专用的请求覆盖项。
- `KNOWLEDGE` 默认执行确定性证据安全门；新能力不依赖旧的
  `rag.evaluation.citation-validation-enabled` 输出开关。该旧开关只控制兼容的
  `metadata.citationValidation` 是否返回，不能关闭证据安全判定。
- `evidenceAssessment` 会在 JSON 响应和原生 SSE `done` 中增量返回；OpenAI-compatible
  `/v1` 继续保持原有 response shape，不把内部诊断字段强行加入标准 OpenAI body。
- 客户端取消的 partial turn 不会持久化。

### 非 embedding 静态知识

静态知识在启动时从配置根读取并构建不可变、有界词法快照；不调用 embedding，不写入
`rag_documents`/`rag_embeddings`。`KNOWLEDGE` 会把它和项目文档检索结果组合，
`AGENT` 会在快照健康时注册 `searchStaticKnowledge`，`PLAIN` 不读取。静态来源使用
`STATIC_KNOWLEDGE` 类型并跳过外部 reranker。资源变更需要重启服务才能生效。

```yaml
rag:
  chat:
    static-knowledge:
      enabled: true
      locations:
        - classpath*:knowledge/company-terms/
        - file:/opt/spring-ai-rag/knowledge/
```

`classpath:` 读取当前匹配根，`classpath*:` 搜索所有 classpath/JAR 匹配根；显式 JAR
目录可使用 `jar:file:/opt/lib/policies.jar!/knowledge/`。filesystem 路径必须写为
`file:` URI。当前 `GLOBAL` 可见性不适合保存 tenant/private 内容；这类内容仍应进入带
ACL 的项目文档库。

### Runtime Skill 与 allowlisted HTTP 工具

Runtime Skill 仅用于 `AGENT`。启动时只把名称、描述和 capability 的有界 catalog 加入
system prompt；模型必须先调用 `loadSkill` 才能取得 Skill 正文，之后才能调用
`readSkillReference` 或依赖该 Skill 的 HTTP 工具。加载状态和读取预算均为 request-local。

```text
skills/
  weather/
    SKILL.md
    references/
      response-schema.md
```

`SKILL.md` 使用 YAML frontmatter：

```markdown
---
name: weather
description: Query the configured weather service
version: "1.0"
capabilities:
  - weather.read
---

Load this Skill, then call the weather endpoint with a city name.
```

HTTP endpoint 由服务端固定配置，且 Skill 必须声明匹配 capability：

```yaml
rag:
  chat:
    skills:
      enabled: true
      locations:
        - classpath*:skills/
    http-tools:
      enabled: true
      max-total-response-bytes: 262144
      endpoints:
        - tool-name: getWeather
          skill-name: weather
          capability: weather.read
          base-url: https://weather.example.com
          path: /v1/current
          method: GET
          query-parameters:
            - name: city
              required: true
              max-length: 128
          response-content-types: [application/json]
          max-calls-per-request: 2
          timeout-ms: 5000
          max-response-bytes: 65536
          max-result-characters: 24000
          max-json-depth: 12
          max-json-nodes: 1000
          max-json-array-items: 100
          credential-env: WEATHER_API_TOKEN
          credential-header: Authorization
```

endpoint 仅允许 HTTPS `GET`/`HEAD`，禁止 redirect、私网/loopback/link-local/metadata
地址、任意 header 和模型指定 URL；固定 `path` 不允许百分号编码。DNS 解析得到的全部
地址先通过公网校验，再由 transport 钉扎到实际连接，TLS 仍按配置 hostname 校验。
凭据只从 `credential-env` 指定的进程环境变量读取。每个 endpoint 还受单请求调用数、
timeout、响应字节、JSON 深度/节点/数组项和工具结果字符上限约束；逻辑请求的累计响应
字节容量在下载前预留，避免并发或重复调用先读取、后超预算。

## 对话记忆配置

```yaml
spring:
  ai:
    chat:
      memory:
        repository:
          jdbc:
            initialize-schema: always
            platform: postgresql

rag:
  memory:
    max-messages: 20
    message-ttl-days: 30        # 0=不过期，非0=超过天数的历史记录被清理
    cleanup-cron: "0 0 3 * * *" # 每日凌晨3点执行清理（Asia/Shanghai时区）
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.memory.max-messages` | `20` | 单会话最大消息保留数 |
| `rag.memory.message-ttl-days` | `30` | 聊天历史保留天数（0=不过期） |
| `rag.memory.cleanup-cron` | `0 0 3 * * *` | 历史清理 cron 表达式（每日凌晨3点） |

系统维护双表：
- `spring_ai_chat_memory`：Spring AI JDBC 存储，项目只提交可恢复的 user/plain assistant
  消息，给 LLM 的近期上下文用
- `rag_chat_history`：按 principal 归属的业务历史，保存完整 `user_message`、
  `ai_response`、来源快照、mode/model 元数据和有界 `toolTranscript`，并按 TTL 清理

完成 turn 会在 `rag_chat_session_lease` 保护下原子更新两类存储。带 key 的 turn
还会在同一事务写入 V47 的 `rag_chat_turn_operations`，保存不可变的
transport-neutral 响应快照，并把业务 history 行绑定到 opaque `turn_id`。历史、导出、
清空与 Memory baseline 均按认证 principal 隔离。`GET /api/v1/rag/chat/turns/{turnId}`
提供状态查询，但不会暴露幂等 key 或其 hash。

## 异步线程池配置

```yaml
rag:
  async:
    core-pool-size: 4
    max-pool-size: 16
    queue-capacity: 100
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.async.core-pool-size` | `4` | 核心线程数 |
| `rag.async.max-pool-size` | `16` | 最大线程数 |
| `rag.async.queue-capacity` | `100` | 队列容量 |

## LLM API 超时配置

Chat 默认使用[同源故障决策](upstream-client-recovery-zh-CN.md#原因与执行决策)：只有明确的暂时性
上游故障进入已有重试/fallback预算，未知错误、永久拒绝和正常安全拒答不自动重试。
默认 OpenAI/Anthropic/MiniMax 及配置型 OpenAI/Anthropic 的同步传输显式使用无自动 HTTP 状态重试的请求工厂，
Spring AI 模型内部重试设为单次，避免绕过应用层次数、成本和 deadline 限额。
连接/读取超时及代理仍沿用已有配置；Python/Node 示例也禁用 SDK 隐式重试。
Retry-After 仅接受有界秒数或 HTTP 日期（最多10秒）；要求的等待达到配置上界或超出剩余期限时
终止，不提前重试。无需新增开关或数据迁移。

```yaml
rag:
  timeout:
    connect-timeout-ms: 10000   # 连接建立超时
    read-timeout-ms: 60000     # 读取超时（等待首字节时间）
    chat-ask-ms: 120000       # 非流式对话超时
    chat-stream-ms: 180000     # 流式对话超时（更长以支持 token 生成）
    search-ms: 30000          # 检索端点超时
    embed-ms: 60000           # 嵌入端点超时
    model-compare-ms: 90000    # 单模型对比超时
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.timeout.connect-timeout-ms` | `10000` | HTTP 连接建立超时（毫秒） |
| `rag.timeout.read-timeout-ms` | `60000` | LLM API 响应读取超时（毫秒） |
| `rag.timeout.chat-ask-ms` | `120000` | 非流式对话调用超时（毫秒） |
| `rag.timeout.chat-stream-ms` | `180000` | 流式对话调用超时（毫秒） |
| `rag.timeout.search-ms` | `30000` | 检索端点超时（毫秒） |
| `rag.timeout.embed-ms` | `60000` | 嵌入调用超时（毫秒） |
| `rag.timeout.model-compare-ms` | `90000` | 单模型对比超时（毫秒） |

超时作用于 `RestClient` 层级，对所有外部 LLM API 调用生效（OpenAI、Anthropic、MiniMax）。复杂查询或网络慢时建议增大配置值。

## 安全认证配置

```yaml
rag:
  security:
    root-api-key: ${RAG_ROOT_API_KEY:}
    api-key: ${RAG_API_KEY:}
    enabled: false
  api-key-provisioning:
    enabled: ${RAG_API_KEY_PROVISIONING_ENABLED:true}
    retention: ${RAG_API_KEY_PROVISIONING_RETENTION:400d}
    cleanup-batch-size: ${RAG_API_KEY_PROVISIONING_CLEANUP_BATCH_SIZE:500}
    concurrent-retry-attempts: ${RAG_API_KEY_PROVISIONING_CONCURRENT_RETRY_ATTEMPTS:3}
  api-key-rotation:
    default-overlap: ${RAG_API_KEY_ROTATION_DEFAULT_OVERLAP:15m}
    max-overlap: ${RAG_API_KEY_ROTATION_MAX_OVERLAP:1h}
    operation-retention: ${RAG_API_KEY_ROTATION_OPERATION_RETENTION:400d}
    cleanup-interval-ms: ${RAG_API_KEY_ROTATION_CLEANUP_INTERVAL_MS:60000}
    cleanup-batch-size: ${RAG_API_KEY_ROTATION_CLEANUP_BATCH_SIZE:500}
  api-key-expiry-alerts:
    enabled: ${RAG_API_KEY_EXPIRY_ALERTS_ENABLED:true}
    warning-window: ${RAG_API_KEY_EXPIRY_ALERTS_WARNING_WINDOW:P30D}
    critical-window: ${RAG_API_KEY_EXPIRY_ALERTS_CRITICAL_WINDOW:P7D}
    fallback-scan-interval: ${RAG_API_KEY_EXPIRY_ALERTS_FALLBACK_SCAN_INTERVAL:PT1H}
    fallback-scan-limit: ${RAG_API_KEY_EXPIRY_ALERTS_FALLBACK_SCAN_LIMIT:10000}
    event-retry-attempts: ${RAG_API_KEY_EXPIRY_ALERTS_EVENT_RETRY_ATTEMPTS:3}
  notifications:
    enabled: ${RAG_NOTIFICATIONS_ENABLED:false}
    delivery:
      enabled: ${RAG_NOTIFICATION_DELIVERY_ENABLED:false}
      fallback-scan-interval: ${RAG_NOTIFICATION_DELIVERY_FALLBACK_SCAN_INTERVAL:PT1M}
      worker-concurrency: ${RAG_NOTIFICATION_DELIVERY_WORKER_CONCURRENCY:4}
      claim-batch-size: ${RAG_NOTIFICATION_DELIVERY_CLAIM_BATCH_SIZE:100}
      provider-attempt-timeout: ${RAG_NOTIFICATION_DELIVERY_PROVIDER_ATTEMPT_TIMEOUT:PT30S}
      lease-duration: ${RAG_NOTIFICATION_DELIVERY_LEASE_DURATION:PT2M}
      max-attempts: ${RAG_NOTIFICATION_DELIVERY_MAX_ATTEMPTS:8}
      initial-backoff: ${RAG_NOTIFICATION_DELIVERY_INITIAL_BACKOFF:PT30S}
      max-backoff: ${RAG_NOTIFICATION_DELIVERY_MAX_BACKOFF:PT1H}
      delivered-retention: ${RAG_NOTIFICATION_DELIVERY_DELIVERED_RETENTION:P30D}
      failed-retention: ${RAG_NOTIFICATION_DELIVERY_FAILED_RETENTION:P90D}
      cleanup-interval: ${RAG_NOTIFICATION_DELIVERY_CLEANUP_INTERVAL:PT1H}
      cleanup-batch-size: ${RAG_NOTIFICATION_DELIVERY_CLEANUP_BATCH_SIZE:1000}
      max-payload-bytes: ${RAG_NOTIFICATION_DELIVERY_MAX_PAYLOAD_BYTES:65536}
  collection-provisioning:
    enabled: ${RAG_COLLECTION_PROVISIONING_ENABLED:true}
    retention: ${RAG_COLLECTION_PROVISIONING_RETENTION:400d}
    cleanup-batch-size: ${RAG_COLLECTION_PROVISIONING_CLEANUP_BATCH_SIZE:500}
    cleanup-interval-ms: ${RAG_COLLECTION_PROVISIONING_CLEANUP_INTERVAL_MS:3600000}
    concurrent-retry-attempts: ${RAG_COLLECTION_PROVISIONING_CONCURRENT_RETRY_ATTEMPTS:3}
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.security.root-api-key` | `""` | 独立服务 root 凭据；对应环境变量 `RAG_ROOT_API_KEY` |
| `rag.security.enabled` | `false`（本地）/ `true`（`prod`） | 启用 API Key 认证 |
| `rag.security.api-key` | `""` | Legacy 静态全库 Key；root 模式下不参与认证 |

API route policy 不增加配置项：Servlet 应用默认从真实
`RequestMappingHandlerMapping` 构建 registry，并在启动期检查受保护 handler 的
`@ApiRoutePolicy`。因此不需要为每个 route 维护路径配置，也不需要迁移数据库。数据库
NORMAL 业务 Key 对未注册的 `/api/*` 或 `/v1/*` route 默认收到 `403 ROUTE_NOT_DECLARED`；
root、ADMIN、legacy static key、认证关闭和管理 route 继续使用既有授权语义。route policy
切换或新增 route 时，优先通过 Controller 类级声明，只有只读 POST 等例外才使用方法级
声明；实现缺失会让应用在 readiness 之前失败。

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.api-key-provisioning.enabled` | `true` | 启用 keyed API principal provisioning；关闭后携带 `Idempotency-Key` 的请求 fail closed 返回 `503` |
| `rag.api-key-provisioning.retention` | `400d` | 成功 provisioning ledger 的保留时间和保证 replay 窗口；范围 7–3650 天 |
| `rag.api-key-provisioning.cleanup-batch-size` | `500` | 每次定时清理最多删除的已完成 ledger 行数，限制为 10–5000 |
| `rag.api-key-provisioning.concurrent-retry-attempts` | `3` | 同 owner/key 唯一约束竞争后读取胜者的有界尝试次数，限制为 1–8 |

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.api-key-rotation.default-overlap` | `15m` | staged rotation 默认 overlap；必须为正整数秒且不大于 `max-overlap` |
| `rag.api-key-rotation.max-overlap` | `1h` | 调用方可请求的最大 overlap；范围 1 秒至 24 小时，必须为整数秒 |
| `rag.api-key-rotation.operation-retention` | `400d` | 终态 operation 保留期及幂等 replay/status 窗口；范围 7–3650 个整天 |
| `rag.api-key-rotation.cleanup-interval-ms` | `60000` | 推进过期 operation 和清理旧终态行的固定延迟；范围 1,000–86,400,000 毫秒 |
| `rag.api-key-rotation.cleanup-batch-size` | `500` | 每轮最多处理的过期/终态 operation 数；范围 10–5000 |

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.api-key-expiry-alerts.enabled` | `true` | 启用受管 principal 到期条件的创建与升级；关闭后仍会解决已不成立的 active 条件 |
| `rag.api-key-expiry-alerts.warning-window` | `P30D` | WARNING 窗口，范围 1–180 天 |
| `rag.api-key-expiry-alerts.critical-window` | `P7D` | CRITICAL 窗口，至少 1 小时且必须小于 WARNING 窗口 |
| `rag.api-key-expiry-alerts.fallback-scan-interval` | `PT1H` | 漏事件和时间跨阈值的低频兜底；范围 10 分钟至 24 小时 |
| `rag.api-key-expiry-alerts.fallback-scan-limit` | `10000` | 单轮公平扫描上限，范围 100–100000 |
| `rag.api-key-expiry-alerts.event-retry-attempts` | `3` | 唯一约束/CAS 竞争的有界重试次数，范围 1–10 |

principal 创建、expiry policy 更新和 family revoke 在事务提交后发布 Spring Event，
异步 worker 通常会准实时对账。Scheduled 只负责低频恢复，不是主消费路径，默认不要降低到
秒级轮询。PostgreSQL 中同一 principal 最多一条 active 到期告警，阶段为 `WARNING`、
`CRITICAL` 或 `EXPIRED`；延期出窗口或吊销会自动解决。Email/DingTalk 的默认
`alertTypes` 包含 `API_PRINCIPAL_EXPIRY`，部署显式配置 allow-list 时以部署值为准。

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.notifications.enabled` | `false` | 全局启用 Email/DingTalk route；关闭时不发送通知 |
| `rag.notifications.delivery.enabled` | `false` | 启用 V58 durable outbox；关闭时保留兼容直发模式，滚动升级需全部实例升级后再开启 |
| `rag.notifications.delivery.fallback-scan-interval` | `PT1M` | 漏事件、重启和过期 lease 的 Scheduled 兜底；范围 10 秒至 10 分钟 |
| `rag.notifications.delivery.worker-concurrency` | `4` | 独立有界 worker 并发，范围 1–32 |
| `rag.notifications.delivery.claim-batch-size` | `100` | 单次 eligible claim 上限，范围 1–1000，且不得小于 worker 并发 |
| `rag.notifications.delivery.provider-attempt-timeout` | `PT30S` | 单次 provider 调用上限，范围 5–60 秒 |
| `rag.notifications.delivery.lease-duration` | `PT2M` | delivery lease，范围 30 秒至 15 分钟，且至少为 provider timeout 的两倍 |
| `rag.notifications.delivery.max-attempts` | `8` | 每个自动/人工 retry 周期增加的 attempt budget，范围 1–20 |
| `rag.notifications.delivery.initial-backoff` | `PT30S` | 首次 transient retry 退避，范围 1 秒至 10 分钟 |
| `rag.notifications.delivery.max-backoff` | `PT1H` | 最大退避，不能小于初始值且不超过 24 小时 |
| `rag.notifications.delivery.delivered-retention` | `P30D` | `DELIVERED` receipt 保留期，范围 1–365 天 |
| `rag.notifications.delivery.failed-retention` | `P90D` | `FAILED`/`SUPERSEDED` receipt 保留期，范围 7–730 天 |
| `rag.notifications.delivery.cleanup-interval` | `PT1H` | 有界清理周期，范围 10 分钟至 24 小时 |
| `rag.notifications.delivery.cleanup-batch-size` | `1000` | 单轮最多清理行数，范围 100–10000 |
| `rag.notifications.delivery.max-payload-bytes` | `65536` | sanitizer 后 provider payload 上限，范围 4096–1048576 bytes |

durable mode 中，告警与 delivery 在同一 PostgreSQL 事务提交，after-commit Spring Event
准实时唤醒 worker；Scheduled 不是主消费路径。provider 调用位于事务外，失败通过
lease/CAS 和有界退避跨重启恢复。语义为 at-least-once，不承诺 exactly-once。receipt
与 payload 不保存渠道 secret、收件人、业务正文、provider 响应正文或异常堆栈。

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.collection-provisioning.enabled` | `true` | 启用按调用方隔离的 keyed Collection 创建；关闭后携带 `Idempotency-Key` 的 `POST /collections` fail closed 返回 `503` |
| `rag.collection-provisioning.retention` | `400d` | Collection 创建成功账本的保留时间和保证 replay 窗口；范围 7–3650 天 |
| `rag.collection-provisioning.cleanup-batch-size` | `500` | 每次清理最多删除的已完成 Collection operation 行数，限制为 10–5000 |
| `rag.collection-provisioning.cleanup-interval-ms` | `3600000` | best-effort 清理的固定延迟，限制为 10,000–86,400,000 毫秒 |
| `rag.collection-provisioning.concurrent-retry-attempts` | `3` | 同 owner/key 创建竞争后读取胜者的有界尝试次数，限制为 1–8 |

Collection provisioning 只保存服务端派生 owner、`Idempotency-Key` hash、规范化请求
fingerprint 和结果 Collection ID。关闭该功能不会关闭普通无 header 的 Collection 创建；
它只会拒绝 keyed 请求，避免静默丢失重试保证。

配置有效 `RAG_ROOT_API_KEY` 后进入独立服务 MVP 安全模式：

- 值必须至少 32 个不含空白的可打印 ASCII 字符；弱占位符会导致启动失败。
- 无论 `rag.security.enabled` 为何，所有 `/api/**` 都自动要求 environment root
  或有效的数据库业务 Key。
- 只接受 `Authorization: Bearer` 或 `X-API-Key` Header；query credential 被拒绝。
- 只有 environment root 能创建、列出、轮换和吊销业务 Key。
- root 不入库、不写日志；WebUI 只在当前页面内存中持有，刷新后需重新解锁。
- root 模式禁用空表 ADMIN 自动生成和 raw secret 日志分发。
- root 签发的业务 Key 可选择只读 `RAG_READ` 或完整
  `RAG_READ + RAG_WRITE` 数据面能力，不能管理 Key；省略能力字段时兼容为完整读写。
  expiry 必填、必须在未来且不设固定的最长有效期。

未配置 `RAG_ROOT_API_KEY` 时保持 legacy 行为：`rag.security.enabled` 控制认证开关，
`rag.security.api-key` 和数据库 ADMIN/NORMAL 语义继续生效，query credential 仍兼容。

数据库业务 Key 通过 `POST /api/v1/rag/api-keys` 的 `allowedCollectionKeys` 定义外部
范围；deprecated 的 `allowedCollectionIds` 继续兼容。V48 将 stable
`rag_api_principal` policy 与版本化 `rag_api_key` credential 分离，因此轮换会保留
`db:{principalId}` owner、role、Collection ACL、expiry、policy version 与 quota。
V49 在 principal policy 中增加规范化 `capabilities`：只允许 `RAG_READ` 或
`RAG_READ,RAG_WRITE`；创建省略时默认完整读写，策略更新省略时保留现值，轮换继承现值。
NORMAL principal 的读取和明确的只读 POST 需要 `RAG_READ`，其他写请求需要
`RAG_WRITE`；能力拒绝发生在共享 quota 计数之前。ADMIN、environment root、legacy
static 和关闭认证的兼容路径保持完整权限。V50 增加可选 `Idempotency-Key` 使用的成功
provisioning ledger，只保存 owner/key/request hash 和结果 metadata，绝不保存 raw
credential。每次请求都联查权威 credential/principal；仅近似审计字段 `last_used_at`
的写入在五分钟内抑制。legacy `api_key` 列为迁移兼容继续存在，但被约束为只能是
`NULL`。V55 增加有界 staged rotation：prepare 必须携带 `Idempotency-Key`，创建一个
新 current credential，并把旧 credential 标为在有效 deadline 前 retiring。两者仍绑定
同一 principal、ACL、capabilities、owner、用量归因和共享 quota。认证直接检查 deadline；
complete、cancel、expiry 或 family revoke 都会收敛回至多一个 active credential。
operation ledger 只保存 hash 和 metadata，绝不保存或重放 raw secret。详见
[rest-api-zh-CN.md](rest-api-zh-CN.md)。

## API 限流配置

```yaml
rag:
  rate-limit:
    enabled: true
    backend: local
    requests-per-minute: 60
    strategy: ip
    key-limits:
      vip-key: 200
      basic-key: 60
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.rate-limit.enabled` | `false` | 启用 API 限流 |
| `rag.rate-limit.backend` | `local` | `local` 进程内计数或共享 `postgresql` UTC 固定分钟 bucket |
| `rag.rate-limit.requests-per-minute` | `60` | 默认每分钟最大请求数 |
| `rag.rate-limit.strategy` | `ip` | local 可选 `ip`、`api-key`、`user`；PostgreSQL 必须为 `principal` |
| `rag.rate-limit.key-limits` | `{}` | 仅 local 使用的分级限额；PostgreSQL 模式必须为空 |
| `rag.rate-limit.bucket-retention-minutes` | `1440` | PostgreSQL bucket 保留时间 |
| `rag.rate-limit.cleanup-interval-seconds` | `300` | best-effort 清理间隔 |
| `rag.rate-limit.cleanup-batch-size` | `10000` | 单轮清理最多删除的行数 |
| `rag.rate-limit.trusted-proxies` | `[]` | 可信代理地址或 CIDR；**为空即完全不采信 `X-Forwarded-For`** |

**`X-Forwarded-For` 与可信代理（安全相关，务必读完）**

默认情况下过滤器**完全忽略** `X-Forwarded-For`，只用直连对端
（`request.getRemoteAddr()`）作为限流标识。早期实现是无条件采信该头的，
于是默认 `strategy=ip` 下，任何客户端换一个伪造的 `X-Forwarded-For`
就能拿到一个全新的计数窗口，限流形同虚设——这正是本项目 API Key 加固计划
4.2 中"通过假 `X-Forwarded-For` 绕过 pre-auth IP limiter"所描述的攻击。

要采信该头，必须显式登记直连对端：

```yaml
rag:
  rate-limit:
    enabled: true
    strategy: ip
    trusted-proxies:
      - 10.0.0.0/8          # IPv4 CIDR
      - 192.168.1.5         # 精确地址
      - 2001:db8::/32       # IPv6 CIDR
```

解析规则：直连对端不在该集合内 → 头被**完全忽略**；在集合内 →
从右往左剥离可信代理，取**第一个不可信**的地址作为客户端标识
（整条链都可信时取最左侧）。因此客户端往链前面塞的任何值都取不到。

> **迁移提示**：部署在反向代理 / 负载均衡后面却**没有**配置
> `trusted-proxies` 时，所有请求会算在代理 IP 上、共享同一个计数窗口——
> 这是把安全默认设成"不信任"的必然代价。请按实际代理网段配置该项。
> 写错的条目（非法地址、前缀越界）会在启动期 `validateTopology()` 直接失败，
> 而不是等到第一个被限流的请求。

`strategy=api-key`、`user` 与 PostgreSQL `principal` 模式不涉及客户端 IP 解析，
不受此配置影响。

**哪些路径跳过鉴权与限流**

`ApiKeyAuthFilter` 与 `RateLimitFilter` 共用同一份排除判定
（`SecurityPathExclusions`），因此同一个 URI 在两处永远得到同一个答案。
当前排除清单：

| 路径 | 形式 |
|------|------|
| `/actuator`、`/actuator/**` | 分段前缀 |
| `/swagger-ui.html` | 整条匹配（`springdoc.swagger-ui.path` 默认值） |
| `/swagger-ui`、`/swagger-ui/**` | 分段前缀 |
| `/v3/api-docs`、`/v3/api-docs/**` | 分段前缀 |
| `/health`、`/health/**` | 分段前缀（`RagHealthController`） |
| `/error`、`/error/**` | 分段前缀 |
| `/api/v1/rag/cache/stats` | 仅 legacy auth 模式，整条匹配 |

判定规则有两条，都是安全方向：

1. **分段感知**。`/healthz`、`/actuator-admin` 这类**不再**被当作
   `/health`、`/actuator` 一起排除——将来若新增这类端点，它不会被静默放过鉴权。
2. **形态可疑的 URI 一律不算排除**（fail closed）。`getRequestURI()` 返回的是
   客户端发来的**原始未规范化**路径，而容器按**规范化后**的路径路由。形如
   `/actuator/../api/v1/rag/documents` 的请求在过滤器眼里以 `/actuator` 开头，
   在路由器眼里却指向受保护端点。含 `..`/`.` 独立分段、编码的
   `%2e`/`%2f`/`%5c`/`%00` 的 URI 一律按"不排除"处理，即**必须**通过鉴权与限流。

> **实测，不是假设**。`SecurityPathTraversalProbeTest` 会起一个真实 Tomcat，用裸
> socket 发出 `GET /actuator/../api/v1/rag/probe-protected`（普通 HTTP 客户端会在
> 请求离开进程前就规范化路径，那样只能回答"客户端做了什么"）。测出来的结果是：
> 容器按**规范化后**的路径匹配过滤器，却把**原始**请求行交给过滤器——
>
> ```
> requestURI  = /actuator/../api/v1/rag/probe-protected
> servletPath = /api/v1/rag/probe-protected
> ```
>
> 也就是说第 2 条防的是**真实存在**的分歧，不是假想。实测同时发现：在当前这套
> 栈上，请求随后**无论走不走排除判定都是 404**，因为 Spring MVC 是按未规范化的
> URI 解析 handler 的。所以第 2 条在这里属于**纵深防御**，而不是唯一挡住请求的
> 那一道——前面挂一个反向代理、改一下 connector 配置、或者框架升级，都可能让这个
> 404 消失。改这一层不会放宽任何既有公开端点。

**操作能力与同一个路径问题**

`ApiCapabilityFilter` 把每个数据面请求分类为 `RAG_READ`、`RAG_WRITE`
或"不要求能力"（管理/身份端点，如 `/api/v1/rag/api-keys`、`/api/v1/rag/alerts`、
`/api/v1/rag/auth`，以及只读的 `POST` 列表，如 `/api/v1/rag/search`、
`/v1/chat/completions`）。

它复用同一个形态检查，但**方向是相反的**：这里返回 `null` 表示
"不要求能力"，那是**宽松**的那一侧。因此 fail closed 在这里的含义是
形态可疑的 URI **绝不能**拿到豁免——读类动词按 `RAG_READ`、
其余（含未知动词）一律按 `RAG_WRITE` 要求能力。
修复前 `/api/v1/rag/api-keys/../chat` 会命中身份路径前缀而返回 `null`，
也就是一个**完全没有 RAG 能力**的调用方可以跳过能力检查去做数据面写操作。

身份路径前缀现在也是分段感知的，`/api/v1/rag/api-keys-foo` 会被当作普通
数据面路径，而不是一个静默的身份端点。

**限流策略选择：**
- `ip`：按客户端 IP 独立计数，适合无认证场景
- `api-key`：按 API Key 限流（无 Key 回退 IP），适合多租户场景；`key-limits` 中未配置的 Key 使用默认 `requests-per-minute`

多实例受管调用方应使用：

```yaml
rag:
  rate-limit:
    enabled: true
    backend: postgresql
    strategy: principal
    requests-per-minute: 60
```

PostgreSQL backend 只使用认证后的 stable principal。principal policy 中可选的
`requestsPerMinute` 覆盖全局默认值；credential 轮换不会重置用量。store 故障时 fail
closed 返回 `503`，不会自动降级到 local。

多副本共享同一 PostgreSQL 时还应声明 `rag.multi-instance.enabled=true`；若同时启用
`rate-limit.enabled=true` 却使用 `backend=local`，应用会拒绝启动，而不是把配额按副本数
静默放大。完整语义见[多实例语义](multi-instance-semantics-zh-CN.md)。

超限返回 `429 Too Many Requests`，响应头包含 `Retry-After`、`X-RateLimit-Limit`、`X-RateLimit-Remaining`。

## CORS 跨域配置

```yaml
rag:
  cors:
    enabled: true
    allowed-origins:
      - "https://example.com"
      - "http://localhost:3000"
    allowed-methods: "GET,POST,PUT,PATCH,DELETE,OPTIONS"
    allowed-headers: "*"
    max-age: 3600
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.cors.enabled` | `false` | 启用 CORS 配置 |
| `rag.cors.allowed-origins` | `["*"]` | 允许的源（生产环境应指定具体域名） |
| `rag.cors.allowed-methods` | `GET,POST,PUT,PATCH,DELETE,OPTIONS` | 允许的 HTTP 方法（含文档 CAS 更新使用的 `PATCH`） |
| `rag.cors.allowed-headers` | `*` | 允许的请求头 |
| `rag.cors.max-age` | `3600` | 预检请求缓存时间（秒） |

`./scripts/dev.sh` 会根据 `FRONTEND_PORT` 计算并启用精确的 Vite origin。生产部署仍应
显式配置 origin allow-list。

## 缓存配置

```yaml
rag:
  cache:
    maximum-size: 2000
    expire-after-write-minutes: 30
    embedding-maximum-size: 10000
    embedding-expire-after-write-hours: 2
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.cache.maximum-size` | `2000` | 检索结果 L1 缓存最大条目数 |
| `rag.cache.expire-after-write-minutes` | `30` | 检索结果缓存写入后过期时间（分钟） |
| `rag.cache.embedding-maximum-size` | `10000` | 嵌入缓存最大条目数 |
| `rag.cache.embedding-expire-after-write-hours` | `2` | 嵌入缓存写入后过期时间（小时） |

缓存使用 Caffeine 实现 L1 内存缓存，支持 LRU 驱逐。嵌入缓存基于内容哈希避免重复嵌入未变更文档。

## 分布式追踪配置

```yaml
rag:
  tracing:
    enabled: true
    sampling-rate: 1.0
    w3c-format: false
    span-id-enabled: false
```

| 属性 | 默认值 | 说明 |
|------|--------|------|
| `rag.tracing.enabled` | `true` | 启用请求追踪 |
| `rag.tracing.sampling-rate` | `1.0` | 采样率（0.0~1.0，1.0=全量追踪） |
| `rag.tracing.w3c-format` | `false` | 使用 W3C traceparent 格式输出（32 字符 traceId） |
| `rag.tracing.span-id-enabled` | `false` | 生成 spanId 支持嵌套追踪 |

追踪信息通过 `X-Trace-Id` 响应头传递，MDC 注入 traceId 写入日志。支持外部传入 `X-Trace-Id` 头实现跨服务链路追踪。

## API 版本管理

系统通过 `@ApiVersion("v1")` 注解支持 API 版本共存。当前所有端点标注为 `v1`，基础路径为 `/api/v1/rag`。

新增版本时，使用 `@ApiVersion("v2")` 标注新 Controller，即可实现 `/api/v1/rag` 和 `/api/v2/rag` 共存。

## 国际化

错误消息通过 Spring `MessageSource` 实现国际化，按 `Accept-Language` 请求头自动选择语言：

| 语言文件 | 语言 |
|----------|------|
| `messages.properties` | 默认（中文） |
| `messages_en.properties` | 英文 |
| `messages_zh_CN.properties` | 中文（简体） |

## 时区与时间语义

服务端时间语义固定为 **UTC**，不读宿主机 `TZ`：

```yaml
rag:
  time-zone: ${RAG_TIME_ZONE:UTC}          # JVM 默认时区（LocalDateTime.now() 等的来源）
spring:
  jackson:
    time-zone: UTC
    serialization:
      write-dates-as-timestamps: false
  task:
    scheduling:
      timezone: ${APP_CRON_TIME_ZONE:Asia/Shanghai}   # @Scheduled(cron) 的显式 zone
```

- 启动最早阶段由 `TimeZoneEnvironmentPostProcessor`（注册于 `META-INF/spring.factories`）
  设置 `TimeZone.setDefault` 与 `Locale.setDefault(Locale.ROOT)`，早于日志系统与 Bean
  创建；`rag.time-zone` 可显式覆盖，非法值回退 UTC。
- 需要"按业务本地日历执行"的 cron 用显式 `zone`（默认 `Asia/Shanghai`）；所有 cron
  `@Scheduled` 都必须声明 `zone`，`TimeZoneEnvironmentPostProcessorTest` 会扫描强制校验，
  避免触发时刻跟随 JVM 默认时区漂移。
- 数据库连接带 `options=-c TimeZone=UTC`，`TIMESTAMP(6)` 列的墙上时间即 UTC，与 Jackson
  输出一致。
- 日志时间格式为 `yyyy-MM-dd HH:mm:ss.SSSXXX`，零偏移输出 `Z`。
- 真实进程的三时区验收：`python3 scripts/verify-timezone-consistency-e2e.py`。夏令时切换日
  的日算术（UTC 24h vs 纽约 23h/25h）由单元测试覆盖；生产进程固定 UTC，本身没有 DST 跳变。

## 配置文件遮蔽与环境变量生效规则

demo 模块自带 `application.yml`，与 `spring-ai-rag-core` jar 内的同名文件冲突。
fat jar 中 `BOOT-INF/classes` 优先于依赖 jar，**core 的基础配置会被整体遮蔽**（
`application-postgresql.yml` 等 profile 文件不受影响）。因此：

- 变量名与属性路径一致的变量（如 `RAG_SECURITY_ENABLED` → `rag.security.enabled`、
  `RAG_EMBEDDING_MODEL` → `rag.embedding.model`）通过 relaxed binding 直接生效；
- 变量名与属性路径**不一致**的变量（如 `RAG_ROOT_API_KEY`、`POSTGRES_*`）只能在
  demo 的 `application.yml` 中用 `${...}` 占位符映射，否则会静默失效。

| 环境变量 | 目标属性 | 是否需要 demo 占位符 | 判定 |
|----------|----------|---------------------|------|
| `RAG_SECURITY_ENABLED` | `rag.security.enabled` | 否（relaxed） | 生效 |
| `RAG_ROOT_API_KEY` | `rag.security.root-api-key` | **是** | 生效（四个 demo 均已声明） |
| `POSTGRES_HOST` / `PORT` / `DATABASE` / `USER` / `PASSWORD` | `spring.datasource.*` | **是** | 生效（四个 demo 均已声明） |
| `DB_POOL_SIZE` / `DB_POOL_MIN_IDLE` | `spring.datasource.hikari.maximum-pool-size` / `minimum-idle` | **是** | 生效（四个 demo 与 Helm ConfigMap 均已声明） |
| `DB_CONNECTION_TIMEOUT_MS` / `DB_STATEMENT_TIMEOUT_MS` | `spring.datasource.hikari.connection-timeout` / `connection-init-sql` | **是** | 生效（四个 demo 均已声明） |
| `SPRING_DATASOURCE_URL` | `spring.datasource.url` | 否（relaxed） | 生效（但会覆盖 `POSTGRES_*`） |
| `RAG_EMBEDDING_API_KEY` / `BASE_URL` / `MODEL` / `DIMENSIONS` / `PROFILE_KEY` | `rag.embedding.*` | 否（relaxed） | 生效；`profile-key` 另显式声明以避免默认值随遮蔽丢失 |

**不会随遮蔽保留的部分**：core `application.yml` 里还有一些变量名与属性路径不一致的配置组，
它们在主应用（`mvn spring-boot:run -pl spring-ai-rag-core` 或基于 starter 的应用，classpath
上没有 demo 的同名文件）中有效，但在 demo 部署（包括容器镜像）里没有对应占位符，因此不会生效：`RAG_DOCUMENT_*`（文档生命周期）、`RAG_NOTIFICATION_DELIVERY_*`、
`RAG_CHAT_COMPACTION_*`、`RAG_CHUNK_UPGRADE_*`、`RERANK_BASE_URL/API_KEY/MODEL`、
`MODELS_CONFIG_FILE`、`OPENROUTER_API_KEY`、`ZHIPU_API_KEY`、`ANTHROPIC_*`、`MINIMAX_*`。
判定方法是算 canonical 名：把属性路径的 `.` 和 `-` 都换成 `_` 再大写，若与环境变量名相同，
relaxed binding 直接生效；不同就必须有 `${...}` 占位符。新增 `RAG_*` 变量时按这条规则检查。

`spring-ai-rag-starter` 与 `spring-ai-rag-documents` 不含 `application.yml`，不参与遮蔽。
Helm 的 ConfigMap 以 `SPRING_CONFIG_ADDITIONAL_LOCATION` 加载，优先级高于 classpath，
其中已给出完整 `spring.datasource.url`；但 `RAG_ROOT_API_KEY` 仍依赖镜像内 demo 配置的
占位符。新增 demo 或新增 `RAG_*` 变量时，必须同步检查这一层。

回归测试：
`demos/demo-basic-rag/src/test/java/com/springairag/demo/ApplicationEnvironmentBindingTest.java`
在 CI 快层执行，断言安全 root key、数据源（含连接池）、embedding profile 三类变量都能解析。

## 数据库配置

```yaml
spring:
  datasource:
    url: jdbc:postgresql://${POSTGRES_HOST:localhost}:${POSTGRES_PORT:5432}/${POSTGRES_DATABASE:spring_ai_rag_dev}
    driver-class-name: org.postgresql.Driver
    username: ${POSTGRES_USER:postgres}
    password: ${POSTGRES_PASSWORD:postgres}
    hikari:
      maximum-pool-size: ${DB_POOL_SIZE:20}
      minimum-idle: ${DB_POOL_MIN_IDLE:5}
      idle-timeout: 300000
      max-lifetime: 1800000
      connection-timeout: ${DB_CONNECTION_TIMEOUT_MS:10000}
      # 每条池连接初始化时设置语句上限；0 表示不限制（长迁移/大索引维护时使用）。
      connection-init-sql: "SET statement_timeout = ${DB_STATEMENT_TIMEOUT_MS:30000}"
      leak-detection-threshold: 60000
      pool-name: rag-hikari
  flyway:
    enabled: true
    locations: classpath:db/migration
    baseline-on-migrate: true
```

| HikariCP 属性 | 默认值 | 说明 |
|---------------|--------|------|
| `maximum-pool-size` | `20` | 最大连接数 |
| `minimum-idle` | `5` | 最小空闲连接 |
| `idle-timeout` | `300000` | 空闲连接回收时间（ms） |
| `max-lifetime` | `1800000` | 连接最大存活时间（ms） |
| `connection-timeout` | `10000` | 获取连接超时（ms）；池耗尽时请求最多排队这么久，随后 503 |
| `connection-init-sql` | `SET statement_timeout = 30000` | 单条语句上限（ms），锁等待/慢查询不会无限挂起 |
| `leak-detection-threshold` | `60000` | 连接泄漏检测时间（ms） |

`connection-init-sql` 对池中每条连接生效，也包括 Flyway 启动迁移。大表索引构建等
维护操作如果可能超过默认 30s，应在升级时设置 `DB_STATEMENT_TIMEOUT_MS=0`（关闭上限）
或调大；日常请求路径不建议关闭。

饱和下的响应语义（503/504、`Retry-After`、健康检查）见
[capacity-and-scale-zh-CN.md](capacity-and-scale-zh-CN.md#310-资源饱和与降级语义2026-11-实测)
与 [observability-runbook-zh-CN.md](observability-runbook-zh-CN.md#41-数据库饱和与不可达)。

## PostgreSQL 向量存储

应用使用自有的 `rag_embeddings` 表，而不是 Spring AI 独立的 vector-store 表。当前
1024 维活动 Profile 使用 `embedding_1024` 上的 Profile 专属 HNSW 索引；索引由
Embedding Profile 注册器管理。`postgresql` profile 提供 PostgreSQL 运行配置。Flyway
V25/V26 创建 Profile/状态结构，并在 `rag_vector_store` 不存在或为空时清理该无效表；
V27/V28 增加必填、全局唯一、不可变的 `rag_collection.collection_key`；V29 增加 JSONB
结构化记录列和 payload 感知的版本快照；V30 增加外部文档来源版本、tombstone、版本快照
以及 Collection 范围的外部身份唯一约束；V31 使用与 API 一致的 ASCII trim 语义规范化已存
external ID，并重建局部唯一索引；V32–V39 增加 Chat lease、持久化任务、过滤/诊断/质量
运营和无悲观锁协调；V40/V41 增加文档业务 revision、完整快照、source namespace、
generation fencing 与 lifecycle/idempotency contract；V42 增加权威外部快照对账 run
以及 SOURCE/RECONCILIATION 删除标记；V43 增加与 Profile 无关的本地关键词 chunk 和
独立的本地索引生命周期状态；V44/V45 增加外部文档迁移和 Collection 派生 repair
控制面；V46/V47 增加持久化 Chat 摘要与 turn operation；V48–V50 增加 stable managed
principal、operation capability、共享 quota 和 principal provisioning 幂等；V51
增加 Sync Run item receipt 游标索引；V52 增加按调用方隔离的 Collection 创建幂等账本；
V53 增加按 principal 隔离的模型调用用量账本；V54 增加有界 UTC 小时级 integration
operation 与已授权 Collection contribution 聚合。

## Profile 一览

| Profile | 用途 |
|---------|------|
| `local` | 本地开发，从 `.env` 加载密钥 |
| `postgresql` | 启用 pgvector 自动配置 |

## 服务器配置

```yaml
server:
  port: 8081
```

## 监控配置

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,metrics,info
  endpoint:
    health:
      show-details: always
```

Actuator 端点：
- `GET /actuator/health` — 健康检查（含数据库、向量存储、嵌入模型）
- `GET /actuator/metrics` — 指标（检索延迟、Token 用量等）
- `GET /actuator/info` — 应用信息

## 日志配置

```yaml
logging:
  level:
    com.springairag: INFO
    org.springframework.ai: INFO
```

建议生产环境将 `com.springairag` 设为 `INFO`，调试时改 `DEBUG` 可查看完整 RAG Pipeline 日志（查询改写 → 混合检索 → 重排 → Prompt 组装）。

## 数据治理配置

默认启用数据治理策略，并自动清理过期的审计日志、客户端错误、检索评估、聊天历史、检索
诊断、LLM 用量、集成观测和预算 reservation；V64 由 Flyway 自动迁移：

```yaml
rag:
  data-governance:
    enabled: true
    audit-log-retention-days: 400
    client-error-retention-days: 30
    evaluation-retention-days: 400
    cleanup-enabled: true
    central-cleanup-enabled: true
    cleanup-batch-size: 500
    cleanup-max-batches: 10
    cleanup-cron: "0 40 * * * *"
```

对应环境变量使用 `RAG_DATA_GOVERNANCE_*` 前缀。清理任务有界、可重入，并为每个批次使用独立
事务；某个类别失败时只记录脱敏日志，并在下一次调度重试，不阻塞 Chat 或 Search。已有的
chat、retrieval-diagnostics、usage 和 integration-observability 清理任务仍保留公开手工入口，
但默认不再重复调度；统一由 central coordinator 触发。设置 `central-cleanup-enabled: false`
才恢复旧的分散 scheduler，通常只用于兼容性排障。

V64 会由 Flyway 自动迁移，新增预算 reservation 和擦除 operation 表，不需要运维手工建表。
LLM 调用默认在 provider 调用前持久化 token/cost reservation；超限返回 `429
LLM_BUDGET_EXCEEDED`，预算存储不可用返回 `503 LLM_BUDGET_SERVICE_UNAVAILABLE`。预算账本只
保存归因和 token/cost 摘要，不保存 prompt、回答或密钥：

```yaml
rag:
  llm-budget:
    enabled: true
    daily-token-limit: 5000000
    monthly-token-limit: 50000000
    max-request-tokens: 200000
    reservation-ttl-seconds: 900
    retention-days: 30
    cleanup-batch-size: 200
    cleanup-cron: "0 */5 * * * *"
```

对应环境变量使用 `RAG_LLM_BUDGET_*` 前缀。旧 Chat、Search、Native/OpenAI 请求体不需要增加
预算字段；只有显式 `enabled: false` 才关闭新 enforcement，不应把旧的 fail-open usage ledger
当作默认实现。

## 在线容量准入

`rag.admission` 默认启用，限额均为**每个服务实例**的并发上限，不是跨实例配额或费用预算。
超限立即返回 `429 TOO_MANY_REQUESTS` 和 `Retry-After: 1`，不在应用层无限排队。

| 配置 | 默认值 | 范围 |
|---|---:|---|
| `rag.admission.enabled` | `true` | 紧急容量回退开关 |
| `rag.admission.max-requests` | 64 | Native Chat/Search、OpenAI completion |
| `rag.admission.max-requests-per-principal` | 16 | 稳定认证身份，不使用原始 Key |
| `rag.admission.max-model-calls` | 32 | 在线模型调用 |
| `rag.admission.max-model-calls-per-principal` | 8 | 单身份在线模型调用 |
| `rag.admission.max-model-calls-per-provider` | 16 | 模型引用的 provider 前缀 |
| `rag.admission.max-background-model-calls` | 2 | 受管 QA 与主动 judge 的独立后台容量 |
| `rag.admission.max-embedding-calls` | 16 | 在线 embedding；缓存命中不占许可 |
| `rag.admission.max-background-embedding-calls` | 4 | 文档任务与主动 Evaluation 的独立 embedding 容量 |
| `rag.admission.max-rerank-calls` | 8 | 远程 HTTP rerank；heuristic/noop 不占许可 |
| `rag.admission.dependency-timeout-ms` | 10000 | 在线 embedding/远程 rerank 总时限，含等待/重试 |
| `rag.admission.background-embedding-timeout-ms` | 30000 | 后台 embedding 总时限 |

限额必须为正整数。HTTP 异步完成/超时/错误幂等释放请求许可；阻塞 provider 在实际返回前继续占用
模型许可，流式调用在终态或取消时释放。模型拒绝发生在调用次数和费用预留之前。
后台身份由服务端预算捕获，Client metadata 不能绕过在线限额。健康、状态、历史和管理查询不受本层影响。
受管 QA 单次 run 的用例并行度自动取配置值与后台容量的较小值，避免默认调度自行挤爆许可；
其他并行 run 或主动 judge 仍共享后台上限，饱和时明确拒绝，不宣称无限排队。
普通检索池固定 4 worker、64 个等待任务，满载明确拒绝而不是返回空证据。
依赖池零等待队列。检索入队捕获 deadline/后台分类，过期任务不访问上游。超时/取消停止等待并尝试中断，
不假设自定义 provider 一定响应中断；实际任务结束前仍占许可。Embedding 失败保留分支诊断（包括
`DEPENDENCY_TIMEOUT`、`DEPENDENCY_CANCELLED`、`EMBEDDING_CAPACITY`），空结果不代表成功；
HTTP rerank 失败沿用配置的 heuristic/original fallback。关闭 admission 不关闭时限或线程池物理上限。
低基数指标：`rag.admission.active`、`rag.admission.rejected` 的 kind 增加 `embedding|backgroundEmbedding|rerank`；
`rag.dependency.calls` 按 kind/outcome 记录成功、错误、超时、取消、拒绝，不标记 principal 或输入内容。
费用硬上限仍由既有数据库 Budget Reservation 管理。本批无需数据迁移。

## 配置继承

Starter 模块使用者只需配置：
1. 数据源（`spring.datasource.*`）
2. LLM 提供者（`spring.ai.openai.*` 或 `spring.ai.anthropic.*` + `app.llm.provider`）
3. 嵌入模型（`rag.embedding.*`）

其余配置项均有合理默认值，按需覆盖即可。

Starter 默认自动装配完整 Core Bean Graph；外部 Consumer 不需要主动扫描
`com.springairag`。`general.rag.enabled=false` 仍可整体关闭该能力。兼容层的
`rag.openai-compatibility.enabled` 默认值保持不变，外部 `/v1` 客户端契约的增量验收
使用 `scripts/verify-openai-sdk-e2e.sh`，而不是通过 WebUI 可用性推断。2026-11-04 的
SDK 全链路与暴露面复核结论、受控开启门槛见
[OpenAI 兼容就绪度](openai-compatibility-readiness-zh-CN.md) §11。

## 多租户配置（WP5）

租户运行模式由 `rag.tenant.mode` 控制，默认 `SINGLE`；不配置即保持当前单租户行为，
无配置迁移要求。

```yaml
rag:
  tenant:
    mode: SINGLE   # 或 STRICT
```

| 模式 | 行为 |
|---|---|
| `SINGLE`（默认） | 所有请求固定解析到 `default` 租户；仍写 `tenant_id`、仍走同一 SQL/任务路径；不启用 RLS 与 verifier；启动时校验凭据表 `tenant_id` 全为 `default`，存在非 default 凭据即拒绝启动（fail-closed）。 |
| `STRICT` | 按凭据绑定租户解析；RLS `ENABLE+FORCE`；启动时执行 `TenantRlsVerifier` 全项校验（三角色 / RLS 覆盖 / policy 语义 / 函数体依赖 / 无 GUC 0 行）。 |

**`SINGLE` 关闭 RLS 不等于「已经多租户」。** `SINGLE` 只保证所有请求落在同一个 `default`
租户上（兼容性底座），数据面没有任何行级隔离：`tenant_id` 是普通列而不是安全边界，
绕过应用路径的直接 SQL 写入不会被拦截。因此只有在 `STRICT` 下、通过
`TenantRlsVerifier` 启动校验、且运维确认应用角色为 `NOSUPERUSER NOBYPASSRLS` 时，
本仓才提供多租户隔离保证。对外声明多租户能力前必须满足上述条件。

请求链路的三件套对两种模式都生效：

1. **checkout RESET**：借出连接时清掉上一位租户的 `app.current_tenant_id` 残留；
2. **session 级 set_config**：`SELECT set_config('app.current_tenant_id', ?, false)`，
   自动提交路径（非事务 `JdbcTemplate.update`）同样有效，不依赖 `SET LOCAL`；
3. **归还 RESET**：连接归还池前再次 RESET，避免下家租户继承上家 GUC；
   物理连接创建时的兜底由 Hikari `connection-init-sql` / `data-source-properties.options` 承担
   （第二层卫生，不能替代 checkout 清理）。

首条租户作用域读查询前做 GUC 回读断言：`current_setting('app.current_tenant_id', true)` 回显值
必须等于当前上下文，不一致立即拒绝连接（fail-closed），把「读 0 行 ≠ 成功」变成可测护栏。

`X-Tenant-Id` 请求头不用于租户解析（仅 dev 调试工具可用，且不能提升角色）。
解析顺序：宿主可信 resolver（本版未提供）→ 凭据绑定 `tenant_id` → 单租户 `default`；
凭据未绑定或租户状态非 `ACTIVE` 一律 fail-closed，不落回 `default`。

相关静态门禁：`scripts/verify-multi-tenancy-rls.sh`（WP3）与
`scripts/verify-multi-tenancy-guc.sh`（WP5，核对 GUC 三件套与非事务 JDBC 现场清单）。

### 租户生命周期 actor 白名单（WP9）

平台面（创建/暂停/恢复/禁用/软删租户）的调用方白名单由 `rag.tenant.lifecycle-actors`
配置，默认只有 `environment-root`：

```yaml
rag:
  tenant:
    mode: SINGLE
    lifecycle-actors:
      - environment-root
```

- 白名单之外的 actor 一律 403，并且**每次调用都记 capability 审计**（actor / 目标租户 /
  允许与否），不记录租户私有正文。
- actor 只能来自认证后的 principal 身份，**不接受请求头自称的 actor**。
- 生命周期端点在 root 凭据未配置时同样 fail-closed（403），避免任何一条静态/数据库凭据
  绕开平台白名单创建租户。
- 生命周期管理端点是平台面（`/api/v1/rag/tenants`），与凭据表一样不走业务租户 RLS；
  业务数据面不暴露任何跨租户入口。

相关静态门禁：`scripts/verify-multi-tenancy-lifecycle.sh`（WP9）。

## MCP Server（Streamable HTTP）

MCP Server **默认关闭**，只暴露服务端挑选的只读检索工具。完整契约、鉴权语义与验证命令见
[MCP Server](mcp-server-zh-CN.md)。关键配置：

```yaml
rag:
  mcp:
    enabled: false                 # 同时驱动 spring.ai.mcp.server.enabled
    max-results: 10
    excluded-probe-limit: 100      # excluded_count 有界探测上限（下界语义）
    max-token-ttl: 15m             # 硬上限 60m
```

`spring.ai.mcp.server.protocol=STREAMABLE`、`type=SYNC`、
`tool-callback-converter=false`，端点固定 `/mcp`，不提供旧版 `/sse`。

---

## DDDML 领域模型与 PostgreSQL 知识图谱

两组能力默认均为关闭（`false`），未显式开启时不会改变既有路由、检索行为或 OpenAPI 基线。

### DDDML 两层存储（`rag.domain-model.*`）

| 配置项 | 环境变量 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `rag.domain-model.enabled` | `RAG_DOMAIN_MODEL_ENABLED` | `false` | 注册 `POST /api/v1/rag/domain-models/dddml/sync` 与 `POST /api/v1/rag/domain-models/dddml/delete-by-file` |
| `rag.domain-model.max-yaml-bytes` | `RAG_DOMAIN_MODEL_MAX_YAML_BYTES` | `524288` | 单次请求 DDDML YAML 原文大小上限（512 KiB） |
| `rag.domain-model.max-nesting-depth` | `RAG_DOMAIN_MODEL_MAX_NESTING_DEPTH` | `32` | YAML 最大嵌套深度（仅接受 JSON 兼容基础子集，拒绝锚点、别名、merge key 与自定义标签） |
| `rag.domain-model.max-units-per-file` | `RAG_DOMAIN_MODEL_MAX_UNITS_PER_FILE` | `500` | 单个 DDDML 文件最多拆解的 Layer-2 单元数 |

### PostgreSQL 知识图谱（`rag.kg.*`）

| 配置项 | 环境变量 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `rag.kg.enabled` | `RAG_KG_ENABLED` | `false` | 启用纯 PostgreSQL 邻接表图谱投影与第三通道图谱检索 |
| `rag.kg.retrieval.weight` | `RAG_KG_RETRIEVAL_WEIGHT` | `0.0` | 三通道 RRF（向量 + 全文 + 图谱）中图谱通道权重 |
| `rag.kg.retrieval.max-hops` | `RAG_KG_RETRIEVAL_MAX_HOPS` | `2` | 递归 CTE 遍历最大跳数（`1` 或 `2`） |
| `rag.kg.retrieval.seed-limit` | `RAG_KG_RETRIEVAL_SEED_LIMIT` | `8` | 单次查询匹配实体名/别名的最大种子词数 |
| `rag.kg.retrieval.degree-cap` | `RAG_KG_RETRIEVAL_DEGREE_CAP` | `12` | 遍历时单节点每跳扇出边数上限 |
| `rag.kg.retrieval.max-nodes` | `RAG_KG_RETRIEVAL_MAX_NODES` | `64` | 单次扩展查询最多访问的实体节点数 |
| `rag.kg.retrieval.max-evidence` | `RAG_KG_RETRIEVAL_MAX_EVIDENCE` | `20` | 单次扩展查询最多返回的证据引用数 |
| `rag.kg.retrieval.deadline-ms` | `RAG_KG_RETRIEVAL_DEADLINE_MS` | `150` | 图谱扩展查询语句超时护栏（毫秒） |
| `rag.kg.worker.enabled` | `RAG_KG_WORKER_ENABLED` | `false` | 启用基于租约的 `rag_kg_extraction_job` 后台 worker（无悲观锁 CAS 认领） |
| `rag.kg.worker.poll-interval-ms` | `RAG_KG_WORKER_POLL_INTERVAL_MS` | `5000` | `KgProjectionJobWorker` 轮询间隔（毫秒） |
| `rag.kg.worker.batch-size` | `RAG_KG_WORKER_BATCH_SIZE` | `10` | 单轮最多认领的任务数 |
| `rag.kg.worker.lease-seconds` | `RAG_KG_WORKER_LEASE_SECONDS` | `120` | 认领任务的租约时长（秒） |
| `rag.kg.worker.max-attempts` | `RAG_KG_WORKER_MAX_ATTEMPTS` | `5` | 标记 `FAILED` 前的最大重试次数 |
