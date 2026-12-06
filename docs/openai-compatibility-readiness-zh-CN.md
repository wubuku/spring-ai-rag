# OpenAI 兼容服务就绪度与代码库上下文

> 📖 [English](openai-compatibility-readiness.md) · 📖 [中文](openai-compatibility-readiness-zh-CN.md)

> **用途**：记录 OpenAI Chat Completions 服务端兼容层的当前实现、受控预览边界和
> 公网/多实例生产仍需完成的安全工作。
> **代码范围**：当前实现包含 Chat turn 可靠性、预算/数据治理、Starter Bean Graph
> 和官方 SDK 黑盒门禁；以本文链接的当前代码与验收脚本为准。
> **最近复核**：2026-11-04
> **状态**：`/v1/models` 与 `/v1/chat/completions` 已实现但默认关闭；受控预览已具备开启条件，
> 默认值保持不变，本文不宣称公网生产就绪。

文档总入口：[index-zh-CN.md](index-zh-CN.md)。当前可调用契约和配置以
[REST API](rest-api-zh-CN.md) 与 [配置参考](configuration-zh-CN.md) 为准；旧目标设计
只在需要审计历史时从 [规划归档](drafts/archive/README-zh-CN.md) 查阅。

---

## 1. 结论

将项目暴露为 OpenAI Chat Completions 兼容服务有明确价值：

> 把带检索策略、知识范围、领域 Prompt 和模型路由的完整 RAG deployment
> 暴露为标准 `model`，使 OpenAI SDK、Agent 框架、IDE 和网关可以按模型服务接入。

协议兼容和公网生产就绪是两件事。当前系统已经完成独立 RAG 服务 MVP、V48 stable
managed principal 与默认关闭的 `/v1` 兼容适配层。stable owner、versioned credential、
有界 staged rotation、即时跨实例吊销、PostgreSQL 共享请求 quota 和 quota store
fail-closed 已经落地。兼容层仍是受控预览而非全面公网生产声明，因为 legacy 兼容、
身份 federation、operator recovery、部署控制与 token/cost 治理仍是独立问题。

当前准确定位是：**Core 独立服务拓扑已经具备可供可信网络基本接入的 Chat Completions
兼容子集，但不是完整 OpenAI API 替代品，也尚未形成公网生产就绪声明。**兼容层本身
不是 Agent/subagent 编排器。它提供稳定的“RAG-as-a-model”边界；编排由调用方或后续
独立模块承担。

---

## 2. 与该能力相关的模块边界

| 模块 | 当前职责 | 对兼容层的约束 |
|------|----------|----------------|
| `spring-ai-rag-api` | DTO、SPI | OpenAI DTO 位于独立 `openai` package，不污染现有 `ChatRequest` 契约 |
| `spring-ai-rag-core` | RAG 实现和可运行应用 | 承载共享执行层、兼容 Controller、model alias registry 和错误映射 |
| `spring-ai-rag-starter` | 自动配置 | 默认通过限定 Core component scan 提供完整 `/v1` Bean Graph；外部 Consumer 不需要主动扫描 `com.springairag` |
| `spring-ai-rag-documents` | 文档处理 | 不应依赖 OpenAI 协议 |
| `spring-ai-rag-webui` | React 管理台 | root unlock 按 stable principal 管理 policy CAS、quota、staged/immediate credential 轮换、吊销和 shown-once secret |

项目存在两种运行拓扑：

1. 直接运行 `spring-ai-rag-core` 中的应用。
2. 由其他 Spring Boot 应用引入 `spring-ai-rag-starter`。

Core 独立服务通过 `SpringAiRagApplication` 扫描 `com.springairag`，Starter 则通过
`GeneralRagAutoConfiguration` 的限定扫描和显式 properties 注册完成同一核心 Bean Graph。
扫描排除了应用入口、`ApiSloConfig` 和 Web 安全配置，避免重复启动或重复 Bean；整体开关
`general.rag.enabled=false` 仍是关闭边界。外部 Consumer 的真实 PostgreSQL/Flyway
Context 测试和 HTTP 黑盒验收已经覆盖“不主动扫描 `com.springairag`”的产品边界。

---

## 3. 当前 RAG 对话执行事实

- 原生主路径仍是 `/api/v1/rag/**`；`/v1/**` 只有显式启用 feature flag 时注册。
- OpenAI 请求支持 text-only `messages[]`，映射到 transport-neutral `ChatCommand`；
  原生 `ChatRequest` 的单 message 契约保持不变。
- `model` 必须是公开 alias。alias 绑定 Chat mode、memory 和内部模型候选链，不绑定
  固定 Collection。
- Collection scope 来自 body `rag.scope` 或重复 `X-RAG-Collection-Key`，再委托统一
  `CollectionRetrievalScopeResolver` 与 API Key ACL。
- 非流式返回 `chat.completion`；流式返回完整 `chat.completion.chunk` 序列和精确
  `data: [DONE]`。认证、限流和 Controller 错误使用 OpenAI error envelope。
- `/v1` 没有客户端可指定的稳定会话 ID。不同请求默认生成不同内部 session；多轮客户端
  应像标准 Chat Completions 一样重传完整 `messages`。当前不应把 alias 的 `SERVER`
  memory 解释为对外稳定的跨请求会话合同。
- 可选 `Idempotency-Key` 复用持久化 Chat turn。精确重放保持 completion ID 和结果稳定；
  携带该 Header 的 `stream=true` 会先完成并持久化 turn，再发送快照式 SSE，不提供逐 token
  首包延迟语义。
- 原生 Chat SSE 继续提供 `tool_start`、`tool_result`、`sources`、`done` 等 RAG 事件；
  它与 `/v1` 标准流是两个独立契约。

详细架构见 [architecture-zh-CN.md](architecture-zh-CN.md)，现有 HTTP 契约见
[rest-api-zh-CN.md](rest-api-zh-CN.md) 和 [SSE-PROTOCOL.md](SSE-PROTOCOL.md)。

---

## 4. 实现状态评估

### 4.1 成熟度结论

| 评估面 | 当前状态 | 结论 |
|--------|----------|------|
| Core 独立服务基本接入 | 已实现并有聚焦测试 | 可用于可信网络中的基本 OpenAI Chat Completions 客户端接入 |
| 基础 SDK wire shape | 已有 HTTP 门禁 | Python/Node 官方 SDK 验证两种拓扑的 JSON/SSE 子集；不承诺完整 OpenAI 协议 |
| RAG 语义 | 已实现 | model alias、请求级 Collection/document scope、JSONB filter 和 API Key ACL 复用统一执行链 |
| 安全数据面 | 已实现基础加固 | Bearer/Header API Key、能力、ACL、共享 quota、吊销和 rotation 已进入 `/v1` Filter 链 |
| Starter consumer | 完整自动装配 | 限定 Core scan、properties 与 Actuator 依赖随 Starter 提供；外部 Consumer 无需扫描核心包 |
| 完整 Chat Completions 协议 | 未实现 | 仅 text-only、`n=1`；不支持采样、tools、structured output、多模态等 |
| 公网生产服务 | 未宣称就绪 | 仍需关闭 legacy 边界，并完成身份、预算、TLS、网络、恢复和运营控制 |

因此，“支持 OpenAI Chat Completions”只能用于描述**受控兼容子集**。对外能力声明应写成
“OpenAI Chat Completions-compatible preview”，不能写成“完整 OpenAI API compatible”。

### 4.2 当前协议矩阵

| 类别 | 已支持 | 明确不支持或受限 |
|------|--------|------------------|
| 端点 | `GET /v1/models`、`GET /v1/models/{id}`、`POST /v1/chat/completions` | Responses、Embeddings、Files、Batches、旧 Completions 等其他 OpenAI API |
| 消息 | `system`、`developer`、`user`、`assistant`；字符串或纯 text parts；最多 100 条、总计 1,000,000 字符 | image/audio/file parts、tool/function message、`name`、空白 content；请求必须至少有一条 user message |
| 生成参数 | `model`、`stream`、`n=1` | `temperature`、`top_p`、token 上限、`n>1`、logprobs、tools/functions、`response_format`、`stream_options`；未知字段也 fail closed |
| RAG 扩展 | `rag.scope`、`rag.document_ids`、`rag.filters`、受 alias 策略约束的 `rag.mode` / `rag.memory`；重复 `X-RAG-Collection-Key` | `PLAIN` 模式不接受检索 scope/filter；请求覆盖默认关闭 |
| 非流式响应 | 标准 `chat.completion`、单 choice、assistant text、`finish_reason`、可选 usage；可选顶层 `rag`（trace、evidence、脱敏 sources、citation registry） | 不返回任意 chunk 正文、任意 metadata 或 tool-call 对象；旧 Client 可忽略 `rag` |
| 流式响应 | role chunk、content chunks、finish chunk（可选 `rag`）、`data: [DONE]` | `rag` 只在 finish chunk；不支持 `stream_options.include_usage`；运行中失败只能在已建立的 SSE 中发送 error envelope |
| 幂等 | 可选 `Idempotency-Key`、稳定 replay、`X-RAG-Turn-Id` 与 replay Header | keyed streaming 是完成后快照式 SSE，不是实时 token stream |
| 会话 | 每个请求可携带完整 messages | 没有客户端可控 session ID；不同请求没有稳定的服务端 conversation 合同 |

基本的 OpenAI SDK 调用通常可接入：把 SDK `base_url` 指向服务的 `/v1`，API key 使用
服务签发的 RAG credential，`model` 使用 `/v1/models` 返回的 alias，并且只发送上表支持的
字段。会自动发送 tools、JSON schema、采样参数或多模态 content 的 Agent/IDE 需要先关闭
这些能力，否则会收到明确的 `unsupported_parameter`，不能假定静默降级。

### 4.3 代码导航

| 关注点 | 代码入口 |
|--------|----------|
| OpenAI DTO | `spring-ai-rag-api/.../api/openai/` |
| `/v1` Controller 与 JSON/SSE 映射 | `spring-ai-rag-core/.../controller/OpenAiCompatibilityController.java` |
| 请求校验、messages 与 `ChatCommand` 映射 | `spring-ai-rag-core/.../openai/OpenAiChatRequestMapper.java` |
| model alias 与 mode/memory/candidate policy | `spring-ai-rag-core/.../openai/OpenAiModelAliasRegistry.java` |
| Collection Header/body 合并与 ACL | `spring-ai-rag-core/.../openai/OpenAiRequestRetrievalScopeAdapter.java` |
| OpenAI 错误信封 | `OpenAiCompatibilityExceptionHandler.java`、`OpenAiProtocolException.java` |
| 结构化 RAG 证据投影 | `OpenAiRagExtension.java`、`OpenAiRagSource.java`、`OpenAiCompatibilityController.java` |
| 认证、能力和配额 | `ApiKeyAuthFilter.java`、`ApiCapabilityFilter.java`、`RateLimitFilter.java` |
| 共享 Chat 执行 | `ChatExecutionService.java`、`ChatTurnOperationService.java` |
| 聚焦测试和一键门禁 | `OpenAi*Test.java`、`OpenAiCompatibilityControllerWebTest.java`、`scripts/verify-openai-compatibility.sh` |

这里的 `...` 都位于对应模块的 `src/main/java/com/springairag/` 或
`src/test/java/com/springairag/` 下；表格用于快速定位，不替代代码搜索。

### 4.4 当前验证证据与证据缺口

2026-10-16 执行：

```bash
./scripts/verify-openai-compatibility.sh
```

结果为 4 个步骤全部通过，其中 Maven 聚焦集合共 55 个测试，覆盖 alias、scope mapper、
完整 text-only messages、非流式信封、协议错误、SSE 顺序、`[DONE]`、共享 Chat fallback 和
Web 安全装配；随后 `test-compile`、脚本语法与 `git diff --check` 通过。另执行官方 SDK
黑盒门禁：

```bash
./scripts/verify-openai-sdk-e2e.sh
```

隔离 PostgreSQL、仓库 Mock 上游、Core standalone 和外部 Starter Consumer 均成功启动；
官方 OpenAI Python SDK `2.14.0` 与 JavaScript SDK `7.34.0` 在两种拓扑下都通过
`/v1/models`、非流式 JSON、SSE、`Idempotency-Key` 重放、无效模型错误信封和无效凭据
认证。该门禁默认不调用真实模型；只有显式 `OPENAI_SDK_E2E_WITH_REAL_LLM=1` 才使用
指定的真实 HTTP 服务。完整结果写入 `.verification/`，不提交密钥、prompt、答案或完整
异常正文。

同日还使用隔离 PostgreSQL、真实 MiniMax 与 SiliconFlow provider，固定真实模型注册表，
执行了官方 Python/Node SDK 的 real-LLM JSON/SSE/幂等/错误/认证验收；两套 SDK 均通过。
同一服务上的 API Contract live、Client Consumer Contract live，以及完整真实模型冒烟
（建库、嵌入、检索、KNOWLEDGE Chat、AGENT 工具/引用、SSE）也通过，冒烟结果为
`PASS=11 FAIL=0`。这些结果证明了本批外部 Client 传输与当前 provider 组合可用，但不
等于所有 provider、模型、网络条件或公网生产配置都已覆盖。

2026-11-03 追加 OpenAI-compatible provider（LongCat）真实验证。使用 `.env` 的
`SPRING_AI_OPENAI_BASE_URL=https://api.longcat.chat/openai`（不带 `/v1`，符合仓库硬性规则）、
`SPRING_AI_OPENAI_CHAT_OPTIONS_MODEL=LongCat-2.5` 与一次性隔离 PostgreSQL 启动服务，后端日志
确认 `Creating OpenAI ChatModel ... model=LongCat-2.5`。`GET /v1/models` 返回 alias `rag-default`；
非流式 `POST /v1/chat/completions` 返回 `200`、`finish_reason=stop`、usage `83/113/196`，
SSE 返回 4 个 `data:` 事件并以 `[DONE]` 结束（`/v1` 请求走 KNOWLEDGE，未带 scope 时按既有拒答
契约返回）；经应用自身 PLAIN Chat 路径的直答返回 `LONGCAT_OK`（约 2.3s），完整
`real-llm-e2e-smoke.sh` 为 `PASS=13 FAIL=0`（含 AGENT 工具调用/引用）。嵌入仍为 SiliconFlow
BGE-M3（1024 维），未假设 LongCat 提供 embedding；`max_tokens` 等未支持参数仍按 §4.2 返回
`unsupported_parameter`。

这些证据**尚不能**证明以下事项：

1. 本次真实运行只覆盖已配置的 MiniMax/SiliconFlow 组合与 2026-11-03 的 LongCat 纯 Chat
   验证，且均是一次性隔离环境；费用、长期延迟分布、provider 特有错误与生产网络策略仍需在
   目标部署中单独验收，不能由 Mock 或一次真实冒烟外推。
2. Mock 门禁覆盖的 feature flag、Bearer、只读能力、Collection ACL、共享 quota 和
   上游故障组合，不应被一次真实模型运行替代；发布前仍需执行对应专项门禁。
3. 常见第三方 Agent、IDE 和网关不会自动发送当前不支持的 OpenAI 参数，仍需按客户矩阵
   增量扩展协议。

### 4.5 后续改进优先级

1. **已完成 P0：官方 SDK 级专项 E2E。** 脚本通过真实 HTTP 验证 Python/Node 两套 SDK
   的 models、JSON、SSE、错误、Bearer、幂等和 `[DONE]` 相关客户端行为，并区分 mock 与
   显式 real-LLM 证据。
2. **已完成 P0：Starter 完整 Bean Graph。** 只引入 Starter 且不扫描 `com.springairag`
   的外部 Consumer 已有 PostgreSQL/Flyway Context 与 HTTP 黑盒证据；新增扫描默认启用，
   不改变已有端点、旧字段、SSE 事件或 `/v1` 默认开关。
3. **已完成 P1：提供面向业务开发者的最小 SDK 接入指南。** 双语 quickstart 已提供固定版本的
   Python/Node 示例、secret-safe 离线门禁和显式 live HTTP 选项，并与版本化 Client Consumer
   Contract Kit 配套。
4. **已完成 P1：定义增量来源返回合同。** OpenAI JSON 可以增加顶层 `rag`，普通 SSE 只在
   finish chunk 增加它；投影只包含已授权、最终暴露且经过脱敏的来源，需要完整正文的 Client
   继续使用 Native API。
5. **P2：按真实 client 需求扩协议。** 优先基于客户端矩阵决定 sampling、structured output、
   tools 或多模态，不为追求字段数量而绕过 alias policy 或服务端工具授权。
6. **独立生产工作流：** legacy 关闭、OAuth/OIDC、token/cost hard limit、TLS、网络隔离、
   Secret 管理、备份恢复与告警继续按生产 readiness 单独规划。

---

## 5. 两种“OpenAI 兼容”不能混淆

| 方向 | 状态 | 含义 |
|------|------|------|
| `spring-ai-rag -> OpenAI-compatible provider` | 已有 | 本项目作为客户端调用 OpenAI、DeepSeek、SiliconFlow 等上游 |
| `OpenAI client / Agent -> spring-ai-rag` | 受控预览，默认关闭 | 本项目作为服务端提供 `/v1/chat/completions` 和 Models API |

当前 `adapter/` 下的 `OpenAiCompatibleAdapter` 处理的是**上游模型消息能力差异**，
不是服务端 Chat Completions 协议适配器。新增能力不能直接复用其名称或假设其已经实现
服务端兼容。

---

## 6. 当前 API Key 能力

当前实现已经具备并验收了独立服务 MVP-0：

- raw secret 格式为 `rag_sk_` + 随机值，公开标识为 `rag_k_...`。
- 认证时使用 SHA-256 hash 查询。
- 支持创建、列举、吊销、即时轮换、有界 staged 轮换、过期时间和 `last_used_at`。
- 角色为 `ADMIN` / `NORMAL`。
- V24 增加 `allowed_collection_ids`，数据访问路径可按 Collection ACL 收敛。
- `RAG_ROOT_API_KEY` 提供 environment-root principal；root 模式自动保护 `/api/**` 与
  `/v1/**`。
- root 可通过 `/webui/unlock` 解锁控制台，创建、列出、轮换和吊销业务 Key。
- root 创建的业务 Key 可选择只读 `RAG_READ` 或完整 `RAG_READ + RAG_WRITE`；省略时兼容为
  完整读写。expiry 必填、必须在未来且不设固定最长有效期，外部调用方不需要 WebUI。
- root 模式支持 `Authorization: Bearer` 和 `X-API-Key` Header，拒绝 query credential；
  未配置 root 时保留 legacy static/query 兼容行为。
- WebUI credential 只保存在页面内存，旧 localStorage 凭据会在升级时清理。
- V48 将 stable principal policy 与 versioned credential hash 分离；rotation 保留
  `db:{principalId}` owner 与 policy。
- V55 允许每个 stable principal 同时有一个 current 与至多一个受 deadline 约束的
  retiring credential。prepare 幂等但不重放一次性 replacement secret；complete、
  cancel、deadline expiry、policy expiry clamp 与 family revoke 会收敛，且不会扩大
  ACL 或 quota。
- 每次认证都执行权威 credential/principal 联查；吊销在其他实例的下一次认证立即生效。
- retiring credential 的 deadline 也直接由认证查询强制执行，不依赖 cleanup 是否及时。
- PostgreSQL UTC 固定分钟 backend 按 stable principal 共享请求 quota，且故障 fail
  closed，不使用 raw key 或 IP fallback。
- legacy 明文列被约束为只能是 `NULL`；legacy ADMIN 吊销有事务化 last-ADMIN guard。

相关实现：

- [RagApiKey](../spring-ai-rag-core/src/main/java/com/springairag/core/entity/RagApiKey.java)
- [RagApiPrincipal](../spring-ai-rag-core/src/main/java/com/springairag/core/entity/RagApiPrincipal.java)
- [ApiKeyManagementService](../spring-ai-rag-core/src/main/java/com/springairag/core/service/ApiKeyManagementService.java)
- [ApiKeyController](../spring-ai-rag-core/src/main/java/com/springairag/core/controller/ApiKeyController.java)
- [ApiKeyAuthFilter](../spring-ai-rag-core/src/main/java/com/springairag/core/filter/ApiKeyAuthFilter.java)
- [ApiKeyCollectionAccess](../spring-ai-rag-core/src/main/java/com/springairag/core/security/ApiKeyCollectionAccess.java)

---

## 7. 外部生产调用的剩余边界

| 缺口 | 当前代码事实 | 直接影响 |
|------|--------------|----------|
| 创建和委派 | root MVP 已关闭 NORMAL 自助管理；legacy 模式仍保留历史创建/委派语义 | 完整 hardening 仍需收紧 legacy 兼容和 policy 委派边界 |
| Bootstrap 与 recovery | root 模式禁用空表 ADMIN/raw secret bootstrap；legacy 模式无可用 ADMIN 时只记录低基数错误 | operator 仍需明确的 environment root provision/recovery 流程 |
| URL 和凭据格式 | `/v1/*` 已接入 Bearer/Header 认证；root 模式拒绝 query credential，并使用 OpenAI 错误信封 | 公网启用仍应关闭 legacy query/static 兼容并明确只允许受管 principal |
| 身份 federation | managed principal 是服务签发 secret，不是 OAuth/OIDC 身份 | 公网多租户可能需要本 credential family 之外的 issuer、audience、tenant 与 revocation 契约 |
| 成本治理 | 共享 quota 按 UTC 固定分钟统计请求数 | token、provider cost、日预算和 billing ledger 仍是独立能力 |
| 运营 | 代码层共享 quota、staged rotation 与即时吊销已经实现 | TLS、网络隔离、数据库容量、告警、备份恢复、Secret 存储集成和轮换 runbook 仍属部署职责 |

这些是 service readiness 问题，不是协议细节。V48 的历史设计理由在本轮交付完成前仍可
从活跃规划追溯；当前事实以 live API 和配置参考为准。

---

## 8. 当前实现与公开启用边界

1. 兼容能力默认关闭，通过 feature flag 显式启用。
2. `model` 表示 RAG alias，不允许客户端用任意底层模型名绕过检索和授权策略。
3. 默认无状态；`/v1` 不提供客户端可控 session ID，跨请求多轮调用必须重传完整 messages。
4. 新旧 HTTP/SSE 输出分别映射到共享的结构化内部执行结果，不能让一个 Controller
   调另一个 Controller。
5. model alias 不包含固定 Collection；有效范围由请求 scope 与 API Key ACL 解析，
   未授权范围 fail closed。
6. root 模式下 `/v1` 只接受 Bearer / `X-API-Key`，拒绝 query-string secret。
7. PostgreSQL 限流按认证后的 stable principal 跨实例共享，rotation 不重置；local backend
   继续作为显式单实例兼容选项。
8. credential 与 PostgreSQL quota store 故障均 fail closed；公网启用仍应移除 legacy
   static/query 兼容。
9. 保持 `/api/v1/rag/**` 现有契约，兼容能力关闭后旧 API 仍独立工作。
10. core standalone 已有聚焦合同测试；Starter-only Consumer 的完整 `/v1` Bean 图已经由
    PostgreSQL/Flyway Context 和官方 SDK HTTP 黑盒门禁验证，不要求宿主主动扫描核心包。
11. V54/V55 混合 fleet 必须冻结 API Key 管理写和 staged prepare。只有全部实例运行 V55
    后才能启用 staged rotation；应用回滚到 V54 前，必须清零 enabled retiring
    credential 和 `PENDING` rotation operation，同时保留 V55 schema。

---

## 9. 维护与加固阅读顺序

1. 本文：确认受控预览的当前实现事实和安全边界。
2. [REST API](rest-api-zh-CN.md) 与 [配置参考](configuration-zh-CN.md)：当前可调用契约。
3. [项目上下文](project-context-zh-CN.md) 与 [测试指南](testing-guide-zh-CN.md)：
   稳定能力边界和当前验证入口。
4. [历史规划归档](drafts/archive/README-zh-CN.md)：仅在追溯设计来源和旧验证证据时阅读；
   与当前代码冲突时以本文和 live reference 为准。

---

## 10. 维护规则

- 当前实现变化时更新本文；目标设计变化时更新规划稿，避免把“现状”和“计划”混为一体。
- API 或配置落地后，同步更新 `rest-api*`、`configuration*` 和测试文档。
- 不在本文记录真实 API Key、Token、数据库密码或其他 secret。
- 中英文版本必须同步维护。

---

## 11. 2026-11-04 复核：SDK 全链路与暴露面评审结论

### 11.1 明确决定

**继续把 `rag.openai-compatibility.enabled` 默认设为 `false`；受控预览已满足开启门槛，
部署方可以按 §11.3 显式开启，不需要修改客户端代码，也不需要放宽任何鉴权、配额或 ACL。**

理由不是协议缺陷，而是默认值的 fail-safe 语义：开启即新增公开 `/v1` 面，而部署仍可能
运行 legacy static/query 认证；若把开关改成默认开启，未配置 security 的环境会直接暴露
兼容端点。因此“可以开启”与“默认开启”是两件事，本轮只确认前者，不降低默认安全约束。

### 11.2 暴露面评审（`/v1` 与 `/api` 是否同一套约束）

| 关注点 | 结论 | 代码/证据 |
|--------|------|-----------|
| 认证 | `/v1` 与 `/api` 使用同一个 `ApiKeyAuthFilter`，注册模式同为 `"/api/*", "/v1/*"`，顺序 `-10`；root 模式只接受 Bearer / `X-API-Key`，拒绝 query secret | `RagWebSecurityConfiguration.java` |
| 能力 | `ApiCapabilityFilter` 同样覆盖 `"/api/*", "/v1/*"`；兼容 Controller 类级 `@ApiRoutePolicy`，`POST /v1/chat/completions` 显式 `READ` | `RagWebSecurityConfiguration.java`、`OpenAiCompatibilityController.java` |
| 配额/限流 | `RateLimitFilter` 同样注册 `"/api/*", "/v1/*"`，按认证后的 stable principal 跨实例共享；限流存储故障 fail closed，且 `/v1` 返回 OpenAI 错误信封 | `RateLimitFilter.java` |
| Collection ACL | body `rag.scope` 与重复 `X-RAG-Collection-Key` 先合并/冲突校验，再委托统一 `CollectionRetrievalScopeResolver` + `ApiKeyCollectionAccess.currentPolicy`；未授权 key 返回 403，不会因为走 `/v1` 放宽 | `OpenAiRequestRetrievalScopeAdapter.java` |
| 其他过滤器 | `PrincipalMdcFilter`、`IntegrationObservationFilter` 也使用同一 `"/api/*", "/v1/*"` 模式；没有只针对 `/api` 的过滤器绕过路径 | `RagWebSecurityConfiguration.java` |
| SSE 契约 | 标准 `chat.completion.chunk` 序列 + 精确 `[DONE]`；`rag` 只出现在 finish chunk；已建立 SSE 后的运行中失败仍发送 OpenAI error envelope | `OpenAiCompatibilityController.java`、SDK 门禁 |
| 错误体 | 认证、限流、Controller、未归类异常统一 OpenAI error envelope，并设置 `X-RAG-Failure-Class`；5xx 消息经 `ErrorMessageSanitizer` 脱敏，不泄漏堆栈或内部类名 | `OpenAiCompatibilityExceptionHandler.java`、`FailureClassHttpSupport` |
| provider 覆盖 | 请求体没有 `provider` 字段；`model` 只能是注册 alias，alias 在服务端解析候选链。未知字段、`temperature`/`tools`/`response_format` 等未支持参数一律 fail closed 返回 `unsupported_parameter`，不做静默降级 | `OpenAiChatCompletionRequest.java`、`OpenAiChatRequestMapper.java`、`OpenAiModelAliasRegistry.java` |
| 请求体上限 | 仅 text-only messages、`n=1` 等已声明子集；`rag.scope` 的未知字段同样拒绝 | `OpenAiChatRequestMapper.java` |

结论：`/v1` 没有独立的鉴权/配额/ACL 实现，也没有绕过 `/api` 侧过滤器的路径。该面唯一的
额外风险来自“是否默认打开”这个部署选择，而不是过滤链本身。

### 11.3 真实 SDK 证据

```bash
OPENAI_SDK_E2E_RUN_ID=run-1793792297 ./scripts/verify-openai-sdk-e2e.sh --topology both
```

结果为 **24 步全部通过、0 失败**（`.verification/openai-sdk-e2e/run-1793792297/summary.md`）：
隔离 PostgreSQL、Mock 上游、Core standalone 与 Starter-only Consumer 均成功启动；官方
Python / Node OpenAI SDK 在两种拓扑下分别验证 `/v1/models`、非流式 JSON、SSE、`[DONE]`、
`Idempotency-Key` 重放、无效模型错误信封、无效凭据认证和上游错误信封；feature flag 关闭时
`/v1` 返回 404。客户端只改 `base_url` / API key / alias，无需改代码。

### 11.4 显式开启门槛（全部满足才可打开）

1. `rag.security.enabled=true`，并已签发受管 principal 或配置 environment root key；公网
   不得停留在 legacy static/query 认证模式。
2. `rag.openai-compatibility.models` 至少配置一个 alias，显式声明 `mode`、`memory` 与
   候选链；alias 不绑定固定 Collection，请求范围仍由 ACL 收敛。
3. 在目标网络完成 TLS 终止与网络 ACL；接受 §4.2 的受控子集（纯文本、单候选、不支持
   工具调用、采样与结构化输出）。
4. 在目标环境重跑 `scripts/verify-openai-sdk-e2e.sh` 与
   `scripts/verify-openai-compatibility.sh`；任一步失败则保持关闭。
5. 已配置请求 quota 与 LLM token/cost 预算；`/v1` 与 `/api` 共用同一预算和 usage ledger。

### 11.5 仍不在本轮范围内

legacy static/query 关闭、OAuth/OIDC 身份 federation、目标 provider 全矩阵、TLS/网络隔离、
operator recovery、告警与容量 runbook 仍属部署/生产 readiness，不由 SDK 通过或暴露面评审
自动消除。它们也是“默认保持关闭”的运营理由，而不是协议层缺陷。

## 12. 2026-12-06 复核：LENIENT 参数兼容模式

为 Open WebUI / Cherry Studio / LibreChat / 官方 OpenAI SDK 等**纯对话**客户端新增
`rag.openai-compatibility.parameter-mode`（`STRICT` 默认 / `LENIENT`，环境变量
`RAG_OPENAI_COMPATIBILITY_PARAMETER_MODE`）。默认 `STRICT` 的 fail-closed 行为与既有契约不变。

- `LENIENT` 只接受明确白名单中的无害标准字段，并通过 `X-RAG-Ignored-Parameters`
  按字典序透明回报；`stream_options.include_usage=true` 在 `[DONE]` 前发送标准 usage chunk。
- 采样/长度参数先校验取值再受控忽略；不伪造模型采样能力。能力类字段（tools、
  functions、response_format 等）、非文本多模态、未知字段在两种模式下都继续 400。
- 指纹只包含改变执行/响应形状的输入：忽略参数不影响重放，`include_usage` 影响重放。
- 实测：`verify-openai-compatibility.sh` 4 步通过（含新增 mapper/Web 测试）；
  既有 OpenAI 兼容测试 166 条通过；新增 LENIENT 测试 7+4 条通过；依赖版本、文档、
  悲观锁、`git diff --check` 门禁通过。
- 流式 TenantContext 传播已修复：`ChatExecutionService.stream` 在请求线程捕获
  `TenantContext`，异步 `completeStreamAttempt` 与 `doFinally` 回调临时绑定快照并在
  `finally` 清理线程原值；无请求上下文时不伪造。已核查
  `OpenAiCompatibilityController.streamResponse` 的非请求线程回调只构造 DTO，不触达 DB。
- 实测：`verify-openai-sdk-e2e.sh --topology core` **15/15 PASS、0 failures**
  （`.verification/openai-sdk-e2e/20261206-232844/summary.md`），官方 Python/Node SDK
  的 SSE、幂等、认证与错误信封全部通过；新增 2 条异步 TenantContext 单测一并纳入
  `verify-openai-compatibility.sh` 并通过。
- 可选工具声明忽略开关 `rag.openai-compatibility.ignore-client-tools`（默认 `false`，环境变量
  `RAG_OPENAI_COMPATIBILITY_IGNORE_CLIENT_TOOLS`，仅在 `LENIENT` 下生效）：允许固定附带
  `tools`/`tool_choice`/`functions`/`function_call`/`parallel_tool_calls` 的外部 Agent/IDE
  客户端将 RAG 服务直接接入为 OpenAI 兼容 LLM 供应商，忽略字段按字典序回报在
  `X-RAG-Ignored-Parameters`；`response_format`、`n != 1`、`role=tool`/`tool_calls`、多模态和
  未知字段继续 400 fail-closed。
- 实时逐 token 流式透传开关 `rag.chat.knowledge.defer-streaming-for-evidence-safety`（默认
  `true`，环境变量 `RAG_CHAT_KNOWLEDGE_DEFER_STREAMING_FOR_EVIDENCE_SAFETY`）：设为 `false` 时，
  `KNOWLEDGE` 流式请求直接把上游模型分片实时透传给客户端（完成时不再重复发送全文），同时保留
  finish chunk 的 `rag.evidenceAssessment`/`rag.sources`/`rag.citationRegistry` 与可选 `usage`
  chunk。真实上游路由端到端验证确认实时返回多个增量 SSE 分片并附带 `usage` 与 `[DONE]`，且
  固定附带工具声明的外部客户端可正常完成多轮知识库问答。
