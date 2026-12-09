📖 [English](rest-api.md) · 📖 [中文](rest-api-zh-CN.md)

可选 `answerRequirements` / `rag.answer_requirements`：
[完整请求、返回摘要、幂等及流式兼容 §3](candidate-isolation-answer-contract-zh-CN.md#3-请求级回答契约)。

本批增量能力：[可信断言、主动诊断与离线质量发布准入](trustworthy-evaluation-admission-zh-CN.md)；既有 API 契约不变，普通 Chat 不增加评测费用。

---

# REST API 参考

预算修复不改路由、envelope 或 SSE 顺序；费用上限下未知价格使用既有503错误码，超限沿用429。
见[预算结算与兼容边界](budget-settlement-safety-zh-CN.md#3-自动迁移与兼容)。

错误原因、重试与回答结果的增量契约见[上游故障与Client恢复](upstream-client-recovery-zh-CN.md)。

📖 [English](rest-api.md) · 📖 [中文](rest-api-zh-CN.md)

> 启动后可通过 `/swagger-ui.html` 访问 Swagger UI。
>
> 主要基础路径：`/api/v1/rag`。默认关闭的 OpenAI 兼容预览使用 `/v1`。

**这份文档是什么。** 一份**带取舍的**参考，不是穷举索引——完整清单在
`/swagger-ui.html`，由运行中的应用生成。Batch 934 量过差距：服务端约 177 条映射，
本文以标题形式写了 112 条。那 65 条是一个**选择而不是欠债**，也没有为它们做豁免表。

**被强制的是什么。** 真正被检查的是那个**可能骗到人**的方向：
**下面每一个以标题写下的端点，服务端都真的挂着。**
`OpenApiContractTest` 里的 `DocumentedRouteContract` 读这些标题、与运行时 spec
对账，两种语言都查；一个被写进文档却会 404 的端点会让构建失败——因为读过它的人
会照着它接。参考文档可以不完整，但**不能承诺不存在的东西**。

---

## 通用约定

### 认证

请求凭据使用 Header：

```
Authorization: Bearer your-api-key
X-API-Key: your-api-key
```

同时提供两个 Header 且值不一致时返回 `401`。

配置 `RAG_ROOT_API_KEY` 后进入独立服务 root 模式：

- 所有 `/api/**` 自动要求 environment root 或有效数据库业务 Key。
- query credential（`?apiKey=`）返回 `401`；SSE 使用 `fetch` + Header。
- environment root 可访问 RAG 数据面并管理 API Key。
- 数据库 NORMAL 业务 Key 按 principal policy 具有只读 `RAG_READ` 或完整
  `RAG_READ + RAG_WRITE` 能力；调用 `/api-keys` 管理端点仍返回 `403`。
- legacy `rag.security.api-key` 在 root 模式下不参与认证。

未配置 root 时保持 legacy 模式：`rag.security.enabled=true` 后接受上述 Header，并继续
兼容 `?apiKey=`；数据库 ADMIN/NORMAL 与静态 Key 语义保持不变。

### 分页与排序约定

列表、历史、日志类端点统一遵守以下契约（参数收敛由 `PaginationSupport` 实现）：

- **两种风格不混用**：嵌套资源列表（文档、Collection、Collection 内文档）用
  `offset` + `limit`；其余分页端点用 `page` + `size`。
- **参数收敛**：负数 `offset`/`page` 按 `0` 处理；`limit`/`size` 小于 `1` 按 `1` 处理，
  超过全局上限按上限截断（默认上限 **200**）。不会因 `limit=100000` 把整表拉进内存。
- **offset 对齐页边界**：`offset` 会按 `limit` 对齐，响应回显**实际生效**的 `offset`。
  例如 `offset=25&limit=20` 实际从第 20 条开始，响应里的 `offset` 是 `20`，不会出现
  “说返回第 2 页、内容却是第 1 页”的不一致。
- **超范围返回空**：`offset`/`page` 超出总量时返回空列表和真实的 `totalElements`，
  不报错、不回绕到第 1 页。
- **稳定全序**：按时间倒序的端点一律使用 `createdAt DESC, id DESC`（或对应的
  业务时间 + 主键）作为 tie-break；同值记录在多次请求之间不会换位。SQL 端点同样
  显式写 `ORDER BY ... , id DESC`。
- **导出/历史有硬上限**：Chat 导出最多 5000 条、Alert 历史最多 1000 条、文件树单目录
  最多 1000 条；需要更多数据时应分批请求，而不是把 `limit=0` 解释为“全部”。

新增列表端点必须在 [`scripts/testdata/list-endpoints.json`](../scripts/testdata/list-endpoints.json)
登记分页模式与排序证据；`scripts/verify-list-endpoint-pagination.mjs` 会从 controller
源码逐项核对，未登记或证据缺失直接失败。

### 写端点幂等语义登记

所有 **POST / PUT / PATCH / DELETE** 端点——包括只读检索型 POST——都在
[`scripts/testdata/write-endpoints.json`](../scripts/testdata/write-endpoints.json)
登记重复提交语义。这不是文档附件：`scripts/verify-write-endpoint-idempotency.mjs`
从 controller 源码提取 118 个写端点（含 `demos/` 下的演示聊天端点），逐项核对分类、冲突语义、重复提交后果与源码证据；
新增写端点未登记、登记条目已过期、证据 token 消失、或源码声明了 `Idempotency-Key`
却登记为只读，都会直接失败。

| 分类 | 数量 | 重复提交的语义 |
|---|---|---|
| `header-key` | 13 | 支持 `Idempotency-Key`；同 key 同请求重放，同 key 不同请求 `409 IDEMPOTENCY_KEY_REUSED`；并发重复提交可能返回 409（Collection 写入位 CAS 或同 key 处理中），用同一 key 重试即重放 |
| `unique-key` | 16 | 业务唯一约束或幂等 upsert，重复提交收敛到一行 |
| `cas` | 9 | `expectedDocumentRevision` / `sourceRevision` 条件写入，落后者 `409` |
| `state-guard` | 41 | 状态机/终态守卫，重复提交返回当前状态或 `409`，不重复副作用 |
| `read-only` | 10 | 不写业务记录，最多重复读取或模型计费 |
| `caller-responsibility` | 29 | 非幂等；可能多建一行或重复计费，契约明确由调用方去重 |

其中 19 个端点重复提交**可能**多建记录（导入、评估历史、实验结果、告警事件、
反馈、立即轮换、会话历史等），32 个**可能**重复调用模型/embedding Provider（搜索、比较、
评估、PDF 转 RAG、嵌入、聊天等）；这些条目必须写明调用方责任。聊天、文档创建、
批量创建、上传、集合创建等端点的 `Idempotency-Key` 是**可选**的：带 key 时重放，
同 key 并发且首个仍在处理中返回 `409`（Collection 写入位 CAS 也可能返回 409；用同一 key 重试即重放），不带 key 时重复提交会重复模型调用。

真实 PostgreSQL 并发重复提交由
[`scripts/verify-concurrency-idempotency.py`](../scripts/verify-concurrency-idempotency.py)
验证，覆盖同 key 并发建 Collection、同 key 并发建 Document、同外部标识并发 JSON
upsert 等竞态；不只读代码。完整契约见[并发与幂等验收](testing-guide-zh-CN.md)。

### API route policy 与未声明默认拒绝

受保护的 `/api/*` 与 `/v1/*` route 会在 Servlet 应用启动时从真实 Spring MVC
`RequestMappingHandlerMapping` 构建 route policy registry。Controller 类可以声明默认
`METHOD_DEFAULT`、`READ`、`WRITE` 或 `MANAGEMENT` policy，方法级声明可以覆盖类级默认；
因此新增或版本化 route 不需要再复制一份路径字符串到安全过滤器。

- 启动自检会拒绝缺少 `@ApiRoutePolicy` 的受保护 handler，也会拒绝同一 method/path
  产生冲突的 policy；应用会在 ready 之前失败，而不是把遗漏暴露给线上请求。
- 数据库 NORMAL 业务 Key 访问已注册数据面 route 时，按 registry 决定需要
  `RAG_READ` 或 `RAG_WRITE`；只读 POST（例如 Search、Chat、模型比较和只读评估）由
  `READ` policy 明确声明。
- 数据库 NORMAL 业务 Key 命中 `/api/*` 或 `/v1/*` 但没有已注册 route 时，返回 `403`
  和错误码 `ROUTE_NOT_DECLARED`。root、ADMIN、legacy static key、关闭认证路径和管理
  route 的既有授权语义保持不变。
- 该能力无新增配置项、HTTP 请求/成功响应字段或数据库迁移；它是默认启用的启动与请求
  安全契约。实现与 focused 回归测试见
  [`ApiRoutePolicyRegistry`](../spring-ai-rag-core/src/main/java/com/springairag/core/security/ApiRoutePolicyRegistry.java)
  和 [`ApiCapabilityFilterRoutePolicyTest`](../spring-ai-rag-core/src/test/java/com/springairag/core/filter/ApiCapabilityFilterRoutePolicyTest.java)。

#### `GET /api/v1/rag/auth/me`

返回当前 principal 和能力。WebUI 使用该端点确认输入的是 environment root：

```json
{
  "principalType": "ENVIRONMENT_ROOT",
  "principalId": "environment-root",
  "rootMode": true,
  "capabilities": ["RAG_READ", "RAG_WRITE", "API_KEY_MANAGE"],
  "principalRole": null,
  "collectionAccessMode": "UNRESTRICTED",
  "allowedCollectionKeys": null,
  "tenantId": "default",
  "tenantMode": "SINGLE",
  "tenantStatus": "ACTIVE"
}
```

restricted 数据库业务 Key 的响应示例：

```json
{
  "principalType": "DATABASE_API_KEY",
  "principalId": "rag_p_service",
  "rootMode": true,
  "capabilities": ["RAG_READ", "RAG_WRITE"],
  "credentialId": "rag_k_current",
  "credentialVersion": 2,
  "policyVersion": 3,
  "principalRole": "NORMAL",
  "collectionAccessMode": "RESTRICTED",
  "allowedCollectionKeys": ["customer-42:records:v1"],
  "tenantId": "acme",
  "tenantMode": "STRICT",
  "tenantStatus": "ACTIVE"
}
```

`principalRole` 只适用于数据库 principal；environment root 和 legacy static 返回
`null`。`collectionAccessMode` 是当前请求 principal 的实际授权语义：
`RESTRICTED` 返回自身完整稳定 key allow-list，`UNRESTRICTED` 返回
`allowedCollectionKeys=null`。legacy `ADMIN` 即使存在残留 allowed IDs，也按实际权限返回
unrestricted。

`rootMode=true` 只表示服务配置了 environment root，不表示当前 credential 就是 root。
调用方必须先判断 `principalType`。ACL 引用无法完整映射时端点返回 `503`，不会返回部分
allow-list。数据库业务 Key 不能用该端点查看其他 principal；WebUI 也不允许其解锁管理台。
响应带 `Cache-Control: no-store`。完整生产 binding 和轮换流程见
[业务服务接入指南](business-client-integration-zh-CN.md)。

`tenantId` / `tenantMode` / `tenantStatus` 是 WP9 新增的**只读**租户上下文字段：
`tenantId` 为凭据绑定的租户（root 与 legacy static 固定 `default`），`tenantMode` 为
运行模式（`SINGLE` / `STRICT`），`tenantStatus` 为绑定租户的状态
（`ACTIVE` / `SUSPENDED` / `DISABLED`；查不到或已软删一律 `DISABLED`，fail-closed）。
WebUI 只做只读展示，不提供租户切换器与邀请码。

#### 租户生命周期管理端点（WP9，平台面）

以下端点属于平台管理面，只允许「已配置环境 root 凭据 + 通过 root 认证 + 在
`rag.tenant.lifecycle-actors` 白名单内」的 actor 调用；root 未配置时同样返回 403。
每次调用记 capability 审计（actor / 目标租户 / 允许与否）。

| 端点 | 语义 | 成功 | 冲突 | 其它 |
|---|---|---|---|---|
| `POST /api/v1/rag/tenants` | 创建租户（租户行 + 初始 principal **单事务原子**） | `201` | `409`（已存在 / SINGLE 拒绝非 default） | `400` 非法 `tenant_id`；`403` 非 root 或白名单外 actor |
| `POST /api/v1/rag/tenants/{tenantId}/suspend` | `ACTIVE → SUSPENDED` | `200` | `409` 非法状态迁移 | `404` 租户不存在或已软删 |
| `POST /api/v1/rag/tenants/{tenantId}/resume` | `SUSPENDED → ACTIVE` | `200` | `409` 非法状态迁移 | `404` 同上 |
| `POST /api/v1/rag/tenants/{tenantId}/disable` | `ACTIVE → DISABLED`（终态） | `200` | `409` 非法状态迁移 | `404` 同上 |
| `DELETE /api/v1/rag/tenants/{tenantId}` | 软删标记（幂等，不物理删除） | `200` | — | `403` 非 root |
| `GET /api/v1/rag/tenants/{tenantId}` | 最小身份投影（`tenantId` + `status`） | `200` | — | `404` 同上 |

`tenantId` 必须匹配 `^[a-z0-9][a-z0-9_-]{0,63}$`。状态机单向收紧：`DISABLED` 是终态，
`SUSPENDED` 必须先 `resume` 才能 `disable`。`SINGLE` 模式下创建非 `default` 租户返回
`409` 并记 `REJECT` 审计（与 `TenantModeGuard` 同一契约）。

```json
{
  "tenantId": "acme",
  "status": "ACTIVE"
}
```

#### `GET /api/v1/rag/integration-capabilities`

返回按当前调用方投影的版本化、低敏集成合同。启用认证时必须提供有效 credential；
数据库 NORMAL principal 仅为发现自身合同不额外要求 `RAG_READ`。响应带
`Cache-Control: no-store`。

```json
{
  "protocol": {
    "name": "spring-ai-rag-integration",
    "version": "1.1",
    "apiVersion": "1.0.0"
  },
  "principal": {
    "principalType": "DATABASE_API_KEY",
    "principalRole": "NORMAL",
    "capabilities": ["RAG_READ"],
    "collectionAccessMode": "RESTRICTED",
    "allowedCollectionKeys": ["customer-42:records:v1"]
  },
  "features": {
    "provisioning": {
      "idempotencyKey": true,
      "replayReturnsSecret": false,
      "rawCredentialShownOnce": true,
      "collectionCreateIdempotencyKey": true
    },
    "dataPlane": {
      "collectionKey": true,
      "jsonRecords": {
        "upsert": true,
        "search": true,
        "payloadContains": true,
        "revisionCas": true,
        "exactReplay": true,
        "tombstoneRestore": true
      },
      "embedding": {
        "asyncPolicy": true,
        "readinessEndpoint": true
      },
      "bindingPreflight": true
    },
    "optional": {
      "documentSyncRuns": false,
      "documentSyncRunItemReceipts": false,
      "openAiCompatibility": false,
      "integrationObservability": true,
      "collectionPurge": false,
      "embeddingProfileRouting": true,
      "embeddingProfileOperations": true
    },
    "credentialRotation": {
      "immediate": true,
      "staged": true,
      "cancel": true,
      "idempotencyKeyRequired": true,
      "defaultOverlapSeconds": 900,
      "maxOverlapSeconds": 3600,
      "replayReturnsSecret": false,
      "operationRetentionDays": 400
    }
  },
  "limits": {
    "maxCollectionKeysPerPrincipal": 100,
    "collectionKeyMaxLength": 128,
    "sourceNamespaceMaxLength": 128,
    "externalIdMaxLength": 255,
    "sourceRevisionMaxLength": 255,
    "structuredRecords": {
      "maxJsonbPayloadBytes": 1048576,
      "maxRetrievalTextChars": 10000,
      "maxBatchItems": 20,
      "maxBatchPayloadBytes": 10485760,
      "maxSearchResults": 20,
      "maxPayloadFilterBytes": 16384,
      "maxPayloadFilterDepth": 8
    },
    "syncRuns": {
      "maxBatchItems": 100,
      "maxItemReceiptPageItems": 200,
      "maxRunListPageItems": 100
    },
    "observability": {
      "retentionDays": 90,
      "maxQueryRangeDays": 31,
      "maxCollectionBreakdownItems": 100
    },
    "collectionPurge": {
      "maxDocuments": 10000,
      "maxEmbeddings": 100000,
      "maxVersions": 100000,
      "maxDerivedRows": 250000,
      "maxAffectedChatSessions": 1000,
      "maxChatRows": 50000
    }
  }
}
```

响应有意不暴露 credential/principal ID、provider 配置、数据库细节或 secret，并直接反映
运行时 feature flag、可配置 structured-record/observability 限制；固定 Sync Run 上限
与请求校验复用同一组常量。restricted ACL 无法完整映射为稳定 Collection key 时返回
`503 SERVICE_UNAVAILABLE`，不会发布部分合同。客户端先用该端点选择受支持行为，再用
`/auth/me` 和 Collection 探针验证精确部署 binding。

`features.optional.collectionPurge` 是调用方感知字段：只有服务开关开启，且当前身份是
environment root、数据库 `ADMIN`，或显式允许的 auth-disabled 直接 loopback 调用时才为
`true`。数据库 `NORMAL`、legacy static 和普通远程匿名调用始终看到 `false`。限制字段可
用于提前判断同步清理上限，但不替代 preview 时的实时冲突和引用完整性检查。

`features.optional.embeddingProfileRouting` 表示 Collection 检索与写入按其绑定的
Embedding Profile 路由；`embeddingProfileOperations` 表示下面的 Collection Profile
切换及 Operation 回执端点可用。它们不表示异步 Collection Purge 已开放。

### 持久化 Collection Embedding Profile 切换

`POST /api/v1/rag/collections/by-key/embedding-profile/operations` 接受一个长时间运行的
Profile 切换。请求必须携带 `Idempotency-Key`，并以 Collection 当前 `version` 作并发保护：

```http
POST /api/v1/rag/collections/by-key/embedding-profile/operations
Idempotency-Key: client-generated-operation-key
Content-Type: application/json

{"collectionKey":"customer-42:records:v1","targetProfileKey":"bge-m3-1024","expectedCollectionVersion":12}
```

首次接受返回 `202 Accepted`、`Location` 和 Operation 回执；相同 owner、key、操作类型、
Collection 与请求内容重放时返回同一个 Operation。相同 key 搭配不同请求返回
`409 IDEMPOTENCY_KEY_REUSED`。必须通过 Collection ACL，目标 Profile 必须已注册且启用；
目标已是当前 Profile 时返回 `409 LONG_RUNNING_OPERATION_STATE_CONFLICT`。成功受理
不表示重嵌入或 Profile 切换已经完成。
owner 或全局 Operation 容量耗尽返回 `429 LONG_RUNNING_OPERATION_CAPACITY_EXCEEDED`，并带
`Retry-After: 5` 秒作为建议等待时间；该提示不保证届时容量一定已释放。

回执包含 `operationId`、`operationKind`、`status`、脱敏 `progress`、`statusUrl`、
`resultUrl` 和时间字段。状态为 `QUEUED`、`RUNNING`、`RETRY_WAIT`、`SUCCEEDED`、
`CANCELLED`、`STALE` 或 `DEGRADED`；`failure` 只暴露稳定错误码，不含异常正文或文档内容。
使用回执提供的 URL 轮询：

| 方法与路径 | 用途 | 成功状态 |
|---|---|---|
| `GET /api/v1/rag/operations/{operationId}` | 读取 Operation 状态与进度 | `200` |
| `GET /api/v1/rag/operations/{operationId}/result` | 读取已完成结果 | `200` |
| `POST /api/v1/rag/operations/{operationId}/cancel` | 请求协作式取消 | `202` |
| `POST /api/v1/rag/operations/{operationId}/retry` | 重试 `DEGRADED` 或到期的 `RETRY_WAIT` | `202` |

Operation 只对创建者可见，并再次校验该调用方仍有目标 Collection 访问权；未授权或不
存在的资源不会泄漏给调用方。结果未就绪返回 `409 LONG_RUNNING_OPERATION_RESULT_NOT_READY`，
结果超过保留期返回 `410 LONG_RUNNING_OPERATION_RESULT_EXPIRED`。只有可恢复状态可重试；
终态不可取消。Profile 切换的取消是协作式的：服务停止派发新子任务，等待本操作拥有的
处理中任务安全收敛；取消不回滚已经安全生成的目标 Profile 派生缓存，也绝不切换 Collection
到目标 Profile。旧的单文档 Processing Run / Embedding Job API 与状态语义保持不变。

#### `GET /api/v1/rag/integration-observability`

返回服务稳定外部接入 operation 的有界、best-effort UTC 聚合。数据库 NORMAL
principal 调用时要求 `RAG_READ`，响应始终带 `Cache-Control: no-store`。

查询参数：

| 参数 | 默认值 | 合同 |
|---|---|---|
| `from` | `to` 之前 24 小时 | 包含边界的 ISO-8601 instant |
| `to` | 当前时间 | 不包含边界的 ISO-8601 instant |
| `bucket` | `HOUR` | `HOUR` 或 `DAY` |
| `operation` | 全部受支持 operation | `IntegrationOperation` 枚举值 |
| `collectionKey` | 当前有权访问的全部 Collection | active Collection key |
| `principalId` | 当前 principal；管理调用方默认全部 | 仅 root/ADMIN 可指定 |

查询窗口默认最多 31 天。数据库 NORMAL principal 只能查询自身 stable principal 和当前
Collection 授权范围；root 与数据库 ADMIN 可查询全局或指定一个数据库 principal。
legacy static 与匿名身份被拒绝；关闭认证的本地模式只提供本地全局视图。非法输入返回
`400`，越权范围返回 `403`，观测关闭或授权范围无法完整解析时返回 `503`。

响应包含请求总量、平均/最大耗时、由 histogram 估算的 P50/P95 上界、status/operation
拆分、已授权 Collection contribution 以及小时/日时间线。每个请求总量只计一次；
Collection contribution 表示已授权参与关系，不能相加冒充请求总量。
`completeness.mode=BEST_EFFORT` 与 `currentInstanceDropped` 明确说明其不是计费账本。

V54 只在 `rag_api_operation_hourly` 与
`rag_api_collection_operation_hourly` 保存 UTC 小时聚合，不保存请求/响应正文、query、
payload、external ID、credential、动态 URL 或异常正文。记录器使用异步有界队列，故障
对业务请求 fail-open。Micrometer 标签仅允许固定 operation、status class、principal
type、result 和 drop reason；principal ID 与 Collection key 不会进入 metric 标签。

对数据库 NORMAL principal，`GET`/`HEAD`/`OPTIONS` 和明确的只读 POST
（Search、Chat、JSON Record search、model compare、非持久化 evaluation、
`/v1/chat/completions`）需要 `RAG_READ`；其他 `POST`/`PUT`/`PATCH`/`DELETE`
默认需要 `RAG_WRITE`。缺少能力时在进入 controller 和共享限流计数前返回 `403`。
原生 `/api/**` 返回 `FORBIDDEN`，OpenAI 兼容 `/v1/**` 返回
`insufficient_permissions`。environment root、legacy static、数据库 ADMIN 与关闭
认证的兼容路径不受该 NORMAL 数据面门禁限制。

数据库业务 Key 对外使用 `allowedCollectionKeys`；响应中继续保留 deprecated 的
`allowedCollectionIds` 兼容字段：

- 省略范围表示可访问全部 Collection。
- 非空列表会把 Search、Chat、Collection、Document、上传和 PDF-to-RAG 限制在这些
  Collection 内。
- 受限 Key 显式请求未知或未授权 key 时返回 `403`，避免枚举 Collection。
- 受限 Key 未提供 Collection 过滤时，检索自动收敛到其允许列表。

### Collection 身份

Collection 同时具有两个标识：

- `id` 是内部数据库 `BIGINT` 主键和外键。
- `collectionKey` 是调用方提供的稳定外部业务标识，也是 API 推荐身份。

创建、导入和克隆目标必须提供 `collectionKey`。它只能包含 1-128 个可见 ASCII
字符（`U+0021` 至 `U+007E`），区分大小写，并按原值保存。服务不会 trim、归一化、
转换大小写、截断或自动生成。key 全局唯一，创建后不可变，软删除后仍被占用。不具备
业务命名方案的调用方可在本地生成 UUID。

key 可能包含 URL 保留标点，因此 by-key 路由使用 query parameter，调用方必须正确进行
URL 编码。数字路径及 `collectionId(s)` 字段继续兼容但已 deprecated。同时提供 ID 和
key 时，两者解析出的 Collection 集合必须一致；比较时忽略顺序，不一致返回 `400`。

### Collection 检索范围语义

Chat 和 Search 接受 `collectionScopeMode`：

| 模式 | 不受限调用方 | 受限 API Key |
|------|--------------|---------------|
| `CALLER_VISIBLE` | 全部可检索文档，包括未归属 Collection 的文档 | Key 的 Collection allow-list 内文档 |
| `ANY_COLLECTION` | 所有 `collection_id IS NOT NULL` 的可检索文档 | Key 的 Collection allow-list 内文档，不会扩大权限 |
| `SELECTED_COLLECTIONS` | 显式指定 Collection 的并集 | 指定 Collection 必须是 allow-list 子集 |

兼容推导规则：

- 同时省略 mode 和所有 Collection 字段：推导为 `CALLER_VISIBLE`。
- 省略 mode 但传入非空 `collectionKeys` 或 deprecated `collectionIds`：
  推导为 `SELECTED_COLLECTIONS`。
- `CALLER_VISIBLE` 与 `ANY_COLLECTION` 不允许出现任何 Collection 列表。
- `SELECTED_COLLECTIONS` 必须提供非空 key 或 ID 列表。
- 显式空 Collection 列表返回 `400`。
- Collection 身份最多 100 个，`documentIds` 最多 1000 个。
- 同时提供 key 和 ID 时，两者必须标识同一集合。
- `documentIds` 与内部使用的 `documentType` 会和授权后的 Collection 范围取交集。

不受限调用方传入未知 key 返回 `404`；受限调用方传入未知或未授权 key 返回 `403`，
避免泄露 Collection 是否存在。deprecated 的未知数字 ID 对不受限调用方只会零命中。

向量、English FTS、pg_jieba 与 pg_trgm 检索会直接在 PostgreSQL 使用
`d.collection_id = ANY (?)`、`d.collection_id IS NOT NULL` 和可选 JDBC
`bigint[]` 文档过滤，不再把 Collection 展开为全部 document IDs。默认多个 Collection
组成一个候选并集并统一竞争 global top-k；需要逐 Collection 覆盖选择时可显式请求
`EACH_COLLECTION`，最多 20 个授权 Collection、结果数至少为所选数且不超过 100。
分支不完整时通过 coverage 摘要报告，不保证失败分支仍有结果。

#### 外部客户端最佳实践

1. 新客户端应显式发送 `collectionScopeMode`；兼容推导主要用于旧客户端平滑迁移，
   不应作为新集成的隐式业务规则。
2. 对外持久化和传输 `collectionKey`，不要保存数据库 `collectionId`。数字 ID 仅用于
   旧客户端兼容和内部诊断。
3. 用户明确选择一个或多个知识库时使用 `SELECTED_COLLECTIONS + collectionKeys`；
   只有确实需要调用方全部默认可见内容时才使用 `CALLER_VISIBLE`；需要排除未归属文档
   但不限定具体知识库时使用 `ANY_COLLECTION`。
4. `collectionKeys` 只随 `SELECTED_COLLECTIONS` 发送。不要发送显式空列表；客户端应
   先去重并限制在 100 个以内，稳定排序有利于缓存键、日志和测试保持一致。
5. 对生产 connector 或业务服务创建受限 API Key，并配置 `allowedCollectionKeys`。
   请求级 selected 范围用于表达本次业务意图，API Key allow-list 用作独立的权限上限。
6. Chat、SSE Chat、GET/POST Search 应传递相同的 scope 语义。上线前先用 Search 端点
   观察直接召回结果，再验证 Chat 生成，便于区分检索问题和 LLM 生成问题。
7. 多个 selected Collection 默认共享一个 global top-k，不保证每个 Collection 都返回结果。
   需要逐 Collection 覆盖时可显式请求 `EACH_COLLECTION`；最多 20 个 Collection，结果上限
   为 100。GLOBAL 默认继续保持原语义。
8. 对 `400` 修正请求组合或上限；对 restricted caller 的 `403` 按未授权处理，不根据
   错误猜测 Collection 是否存在；不受限调用方的未知 key 返回 `404`。

### API 限流

`rag.rate-limit.backend=local` 保留进程内固定分钟窗口，可使用 `ip`、`api-key` 或
`user` 策略，只适合单实例。

`backend=postgresql` 必须配合 `strategy=principal`，按认证后的 stable database principal
在 PostgreSQL UTC 分钟 bucket 中计数，所有实例共享。principal 的
`requestsPerMinute` 可覆盖全局默认值，轮换 credential 不重置 bucket。该 backend
不读取 raw credential，也不回退 IP；quota store 故障时返回 `503`
（native 为 `RATE_LIMIT_STORE_UNAVAILABLE`，`/v1` 为 OpenAI error envelope），不会静默
降级到本地计数。

**正常响应中的限流 Header：**

| Header | 说明 |
|--------|------|
| `X-RateLimit-Limit` | 每分钟最大请求数 |
| `X-RateLimit-Remaining` | 当前窗口剩余额度 |

**超限响应：**

```
HTTP/1.1 429 Too Many Requests
Retry-After: 17
X-RateLimit-Limit: 100
X-RateLimit-Remaining: 0
```

### 错误响应（RFC 7807 Problem Detail）

所有错误响应遵循 [RFC 7807](https://datatracker.ietf.org/doc/html/rfc7807) 定义的 `application/problem+json` 格式：

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "message content must not be blank",
  "instance": "/api/v1/rag/chat/ask"
}
```

| 字段 | 说明 |
|-------|-------------|
| `type` | 问题类型 URI（默认 `about:blank`） |
| `title` | HTTP 状态文本 |
| `status` | HTTP 状态码 |
| `detail` | 具体错误描述 |
| `instance` | 发生错误的请求路径 |

所有请求都会返回可用于客户端关联的 `X-Trace-Id` 响应头；调用方也可以通过同名请求头
传入自己的 correlation ID。错误 body 额外包含可选的 `traceId` 字段，值与该响应头一致。
该字段是请求级关联 ID，不等同于检索诊断的 `X-RAG-Retrieval-Trace-Id`。

**参数校验错误** (400) merge multiple field errors:

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "message: must not be blank; sessionId: must not be blank",
  "instance": "/api/v1/rag/chat/ask"
}
```

#### 统一错误契约（所有出口）

原生错误只有一个信封：`ErrorResponse`。过滤器短路（401/403/429/503）、异常处理器、
以及不经过任何 advice 的容器级 `/error` 都必须产出同一组字段：
`type`、`title`、`status`、`detail`、`instance`、`error`、`message`、`timestamp`、
`path`、`traceId`、`failureClass`（未取到的值为 `null`，字段本身始终存在）。

- **分类头**：每个失败响应都带 `X-RAG-Failure-Class`，包括过滤器和容器级出口；
  其值与 body 的 `failureClass` 相同。稳定值见下文“失败分类”。
- **关联 ID**：body 的 `traceId` 与响应头 `X-Trace-Id` 相同。
- **内容类型**：统一为 `application/problem+json`。
- **5xx 脱敏**：`detail` / `message` 会移除堆栈帧、内部全限定类名和 `Foo.java:42`
  形式的源码位置；4xx 保留原始描述，因为调用方需要据此改请求。
- **OpenAI 兼容入口**：`/v1` 使用 OpenAI 自己的错误信封（见本节末尾），
  但仍带同一个分类头，且 5xx 同样脱敏；两套信封不会混用。

可执行门禁：`node scripts/verify-error-response-contract.mjs` 从源码普查全部错误
出口（规则 R1–R5），真实进程验收见
[testing-guide-zh-CN.md](testing-guide-zh-CN.md)。

#### 依赖饱和与上传边界的失败码

这些出口都在同一 `ErrorResponse` 信封内，并带 `X-RAG-Failure-Class`：

| 条件 | 状态 | `error` | `failureClass` | `Retry-After` |
|------|------|---------|----------------|---------------|
| 连接池耗尽 / 数据库临时不可达 | 503 | `DATABASE_UNAVAILABLE` | `DEPENDENCY_UNAVAILABLE` | `5` |
| 语句被 `statement_timeout` 截断 | 504 | `DATABASE_TIMEOUT` | `TIMEOUT` | `1` |
| 单文件或单请求超过 multipart 上限 | 413 | `PAYLOAD_TOO_LARGE` | `CLIENT_REQUEST` | 无 |
| multipart 临时目录满/只读 | 503 | `UPLOAD_STORAGE_UNAVAILABLE` | `DEPENDENCY_UNAVAILABLE` | `5` |
| multipart 结构非法（非大小/存储问题） | 400 | `BAD_REQUEST` | `CLIENT_REQUEST` | 无 |
| 文档损坏/加密/无文字层/伪造扩展名 | 422 | `DOCUMENT_EXTRACTION_FAILED` | `CLIENT_REQUEST` | 无 |

池耗尽请求是**有界排队**：最多等待 `DB_CONNECTION_TIMEOUT_MS`（默认 10 s），
不是读完再拒，也不是无限挂死。超限上传在解析阶段被容器拒绝，控制器不会收到文件。
实测证据见 [capacity-and-scale-zh-CN.md](capacity-and-scale-zh-CN.md#310-资源饱和与降级语义2026-11-实测)。

---

## OpenAI Chat Completions 兼容预览

设置 `RAG_OPENAI_COMPATIBILITY_ENABLED=true` 后注册以下端点：

- `GET /v1/models`
- `GET /v1/models/{id}`
- `POST /v1/chat/completions`

model ID 是服务端配置的 RAG alias，例如 `rag-default`，表示 Chat mode、memory 策略和
后端模型候选链。alias 不保存 Collection；每次请求通过 `rag.scope` 或重复的
`X-RAG-Collection-Key` Header 表达检索范围，再与当前 API Key ACL 取交集。

```json
{
  "model": "rag-default",
  "messages": [
    {"role": "system", "content": "回答时引用知识库内容。"},
    {"role": "user", "content": "查找风格基调"}
  ],
  "stream": false,
  "rag": {
    "scope": {
      "mode": "SELECTED_COLLECTIONS",
      "coverage_mode": "EACH_COLLECTION",
      "collection_keys": ["brand:guides"]
    },
    "document_ids": [42]
  }
}
```

也可以按 Collection 重复 Header，不使用逗号拼接：

```bash
curl http://localhost:8081/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -H "Authorization: Bearer ${RAG_ROOT_API_KEY}" \
  -H 'X-RAG-Collection-Key: brand:guides' \
  -H 'X-RAG-Collection-Key: brand:faq' \
  -d '{"model":"rag-default","messages":[{"role":"user","content":"查找风格基调"}]}'
```

body 与 Header 同时出现时必须表示相同的 Collection key 集合。省略两者时默认使用
`CALLER_VISIBLE`；若 `RAG_OPENAI_REQUIRE_EXPLICIT_SCOPE=true`，省略范围返回 `400`。
`rag.scope.coverage_mode` 默认为 `GLOBAL`；`EACH_COLLECTION` 仅允许与
`rag.mode=KNOWLEDGE` 和显式 `mode=SELECTED_COLLECTIONS` 配合。最多选择 20 个
Collection，服务端有效 `maxResults` 须在 selected 数量到 100 之间。PLAIN、AGENT
和其他范围组合会在 `rag.scope.coverage_mode` 返回 `unsupported_parameter`。OpenAI
请求未提供 maxResults 时使用服务端默认值，必要时向上调整到 selected 数量。

当前兼容子集：

- 支持 text-only `system`、`developer`、`user`、`assistant` 消息；
- 支持字符串 content 或仅包含 `{type:"text", text:"..."}` 的 content parts；
- `n` 只支持 `1`，`stream` 支持 `false/true`；
- 暂不支持 `temperature`、`top_p`、token 上限、tools/functions、logprobs、
  structured output 和 `stream_options`；传入时返回明确的 OpenAI 错误信封；
- 未知 alias 返回 `404 model_not_found`。

### 宽松兼容模式（LENIENT）

默认 `STRICT` 保持以上 fail-closed 行为。设置
`RAG_OPENAI_COMPATIBILITY_PARAMETER_MODE=LENIENT` 后，允许将 RAG 服务作为 OpenAI 兼容
LLM 供应商接入纯对话或固定附带工具声明的外部客户端：

- `stream_options`：只接受 `{"include_usage": true|false}`；当 `stream=true` 且
  `include_usage=true` 时，在 `data: [DONE]` 前发送标准 usage chunk
  （`choices=[]`、`usage={prompt_tokens,completion_tokens,total_tokens}`）。
- `temperature ∈ [0,2]`、`top_p ∈ (0,1]`、`max_tokens > 0`、
  `max_completion_tokens > 0`：先校验取值，非法值返回 `400 invalid_value`；合法值**受控忽略**，
  不伪造模型采样语义。
- 可忽略并回报的标准字段：`presence_penalty`、`frequency_penalty`、`stop`、`seed`、
  `user`、`store`、`metadata`、`service_tier`、`reasoning_effort`、`logprobs`、
  `top_logprobs` 以及 `message.name`。
- 可选 `RAG_OPENAI_COMPATIBILITY_IGNORE_CLIENT_TOOLS=true`（仅在 `LENIENT` 下生效，默认
  `false`）：允许固定发送 `tools`、`tool_choice`、`functions`、`function_call`、
  `parallel_tool_calls` 的外部 Agent/IDE 客户端直连，服务端受控忽略这些工具声明字段并
  写入 `X-RAG-Ignored-Parameters`，不会伪造工具调用；`STRICT` 模式或关闭该开关时仍返回
  `400 unsupported_parameter`。
- 实时逐 token 流式输出：`KNOWLEDGE` 模式默认先缓存全文完成证据安全门再发送；设置
  `RAG_CHAT_KNOWLEDGE_DEFER_STREAMING_FOR_EVIDENCE_SAFETY=false` 后，未携带
  `Idempotency-Key` 的 `stream=true` 请求将上游模型分片实时透传给客户端（结束时不再重复
  发送全文），同时继续在尾包与 usage 分片中输出 `rag.evidenceAssessment`、`rag.sources`、
  `rag.citationRegistry` 与 `usage`。
- 被忽略字段按字典序写入响应头 `X-RAG-Ignored-Parameters`（逗号分隔）；流式与非流式、
  幂等重放均返回同一响应头。
- **任何模式下都继续 400 fail-closed**：`response_format`、`n != 1`、`role=tool` /
  `tool_calls`、非文本多模态 content parts、`rag.*` 未知字段与其他未声明的未知顶层字段
  （防止拼写错误被静默吞掉）。
- `Idempotency-Key` 指纹只包含会改变执行/响应形状的输入；被忽略参数不改变指纹，
  `include_usage=true` 会改变指纹以保证重放一致。

`/v1` 当前没有客户端可指定的 session ID。不同请求默认使用不同内部 session；多轮调用方
应在每次请求中重传完整 `messages`。即使 alias 配置为 `SERVER` memory，也不能把它理解为
对外稳定、可由客户端寻址的跨请求会话合同。

可选 `Idempotency-Key` Header 会复用持久化 Chat turn。精确重放返回稳定的 completion
结果，并通过 `X-RAG-Turn-Id` 与 `X-RAG-Idempotent-Replay` 标识。携带该 Header 时，
`stream=true` 会先完成并持久化 turn，再发送快照式 SSE；需要实时逐 token 首包的调用方
不要在该请求上使用幂等 Header。完整可靠性语义见
[Chat turn 持久化幂等](#chat-turn-持久化幂等)。

非流式返回 `chat.completion`。流式返回标准 `data: <chunk>`，最后发送
`data: [DONE]`；项目专用 event 名称不会泄漏到该协议。认证、限流和运行时错误同样使用
`{ "error": { "message", "type", "param", "code" } }` 信封。

### 增量 `rag` 响应扩展

当执行结果产生可对外暴露的 RAG 证据时，非流式 JSON 可以增加一个顶层 `rag` 对象；旧
Client 继续读取原有 `id`、`object`、`created`、`model`、`choices` 和 `usage` 即可。示例：

```json
{
  "id": "chatcmpl-rag-example",
  "object": "chat.completion",
  "created": 1760000000,
  "model": "rag-default",
  "choices": [{"index": 0, "message": {"role": "assistant", "content": "..."}, "finish_reason": "stop"}],
  "rag": {
    "traceId": "trace-example",
    "evidenceAssessment": {"status": "SUPPORTED", "reasonCode": "citation_supported"},
    "sources": [{
      "citationId": "S1",
      "sourceHandle": "src-example",
      "documentId": "42",
      "chunkIndex": 0,
      "title": "Visual tone guidelines",
      "collectionKey": "brand:guides"
    }],
    "citationRegistry": {"S1": {"sourceHandle": "src-example"}},
    "collectionCoverage": {
      "mode": "EACH_COLLECTION",
      "requestedCount": 1,
      "returnedCount": 1,
      "missingCount": 0,
      "missingCollectionIds": [],
      "incompleteCollectionIds": [],
      "degraded": false,
      "degradationReasons": [],
      "perCollectionResultCounts": {"42": 1}
    }
  }
}
```

`rag.sources` 使用专用的 `OpenAiRagSource` 脱敏投影，只包含最终实际暴露且已授权来源的
身份、排序和文件级信息；不包含 `chunkText` 或任意 `metadata`。需要完整来源正文时使用
Native API。`rag` 不会重新执行检索或模型调用，JSON、普通 SSE 和 keyed replay 使用同一
次执行结果。`collectionCoverage` 仅在显式 `EACH_COLLECTION` 时出现，统计授权后的最终
Collection 检索列表，不包含 query、正文或凭据。

`stream=true` 时，`rag` 只出现在最后一个带 `finish_reason` 的 chunk；现有 role chunk、
content chunk、finish chunk 和 `data: [DONE]` 顺序不变，也不会新增私有 SSE event。标准
OpenAI SDK 通常会忽略这个未知顶层字段。

该入口默认关闭，只定位为受控网络预览；公网、多实例生产 readiness 边界见
[OpenAI 兼容就绪度](openai-compatibility-readiness-zh-CN.md)。

### 证据版本快照与容量错误

数据库 Search 结果、Native Chat `sources` 和 OpenAI `rag.sources` 增量提供可空的
`evidenceSnapshot`：`documentRevision`、`contentHash`、`collectionId`、`indexKind`、
`embeddingProfileId`、`generation`、`chunkerVersion`、`evidenceDigest`。
`indexKind` 为 `VECTOR` 或 `KEYWORD`；关键词来源的 `embeddingProfileId` 为空。
digest 是最终完整来源文本 UTF-8 的 SHA-256，不是 `chunkText` 的 2000 字符展示预览摘要。
上下文扩展后可能使用 KEYWORD 派生身份。旧历史、静态知识和旧自定义 retriever 可没有快照，
缺失不表示当前版本，也不表示已经做过版本固定。

检索时从同一 SQL 采集文档与派生身份；生成完成和 durable/history 提交时再次验证。
生成期间文档更新、禁用、删除、归属或派生代次变化返回 `409 EVIDENCE_SNAPSHOT_CONFLICT`，
不自动重调模型、不提交成功 history/memory/replay；已经产生的模型费用仍按原预算结算。
SSE 只发送错误终态，不发送成功 `done`；OpenAI 流可能包含协议结束标记，但不能将其当作成功结果。
已发出的文本不能撤回，Client 应在成功终态前把文本视为暂存内容。

在线容量保护默认启用。Native Chat/Search 和 OpenAI completion 超限返回
`429 TOO_MANY_REQUESTS`、`Retry-After: 1`，保持各自既有错误信封。
这是实例本地并发限制，不是账户余额不足；可在退避后重试。
Embedding 另按在线/后台分池，远程 rerank 单独分池，默认有总时限。保留既有降级契约：向量失败
可保留全文结果；Search 的兼容成功信封可能为空或部分结果，不能只凭 HTTP 200 判断上游正常。
通过 `X-RAG-Retrieval-Trace-Id` 查询诊断；远程 rerank 沿用配置的 fallback，不强制启用收费 provider。
限额、独立后台容量与监控指标见 [在线容量准入](configuration-zh-CN.md#在线容量准入)。
本次只有可选响应字段和新增错误条件，不改变原 URL、必填参数和成功 envelope，无需数据迁移。

## Chat — RAG 问答

### `POST /api/v1/rag/chat/ask`

非流式 Chat，返回完整答案。同一端点支持三种显式执行模式：

| 模式 | 行为 |
|---|---|
| `KNOWLEDGE` | 始终通过项目混合检索器执行 Spring AI Modular RAG；省略时默认使用 |
| `AGENT` | 由支持 Tool Calling 的模型按需调用授权 `searchKnowledge` 工具 |
| `PLAIN` | 仅模型 + 对话 Memory，不检索知识库 |

**请求体：**

```json
{
  "message": "什么是 Spring AI？",
  "sessionId": "session-001",
  "mode": "KNOWLEDGE",
  "domainId": "medical",
  "model": "openrouter/xiaomi/mimo-v2-pro",
  "collectionScopeMode": "SELECTED_COLLECTIONS",
  "collectionKeys": ["medical:guidelines:v3", "medical:drugs:v2"],
  "documentIds": [10, 20],
  "maxResults": 5,
  "useHybridSearch": true,
  "useRerank": true,
  "filters": {
    "metadataContains": { "source": "manual" }
  },
  "metadata": {}
}
```

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `message` | string | ✅ | 问题内容（不超过 10000 字符） |
| `sessionId` | string | | 会话 ID，最长 36 字符；省略时自动生成 |
| `mode` | enum | | `KNOWLEDGE`、`AGENT` 或 `PLAIN`；默认 `KNOWLEDGE` |
| `domainId` | string | | 领域扩展 ID |
| `model` | string | | `GET /rag/models` 返回的运行时模型引用；省略时使用默认链 |
| `collectionScopeMode` | enum | | `CALLER_VISIBLE`、`ANY_COLLECTION` 或 `SELECTED_COLLECTIONS` |
| `collectionCoverageMode` | enum | | `GLOBAL`（默认）或 `EACH_COLLECTION`；后者仅支持 `KNOWLEDGE` 且需显式 selected scope |
| `collectionKeys` | string[] | | 推荐的稳定 Collection 范围 |
| `collectionIds` | long[] | | deprecated 数字兼容范围 |
| `documentIds` | long[] | | 仅检索这些文档；与集合范围取交集 |
| `maxResults` | int | | 检索结果数，默认 5 |
| `useHybridSearch` | boolean | | 是否启用向量 + 全文检索，默认 true |
| `useRerank` | boolean | | 是否启用重排序，默认 true |
| `filters` | object | | 可选 JSONB containment；`PLAIN` 传入时返回 `400` |
| `metadata` | object | | 扩展元数据。启用时包含协议级 `citationValidation` |

`citationValidation` 同时解析请求级 `[cN]` 与兼容的 `[SN]` token，不是覆盖率评分。

`maxResults`、`useHybridSearch` 与 `useRerank` 会真实覆盖 `KNOWLEDGE` 和
`AGENT` 的执行参数。`PLAIN` 显式传入这些字段或任何 Collection/document 检索范围时
返回 `400`。

`PLAIN` 与 `collectionCoverageMode=EACH_COLLECTION` 组合也返回 HTTP `400 BAD_REQUEST`，沿用
现有 problem+json `ErrorResponse`。校验在幂等键查询、回放/认领、模型调用和 SSE 响应开始前执行；
`PLAIN` 省略该字段或显式使用 `GLOBAL` 时保持原有行为。

`AGENT` 要求模型注册项声明 `capabilities.toolCalling=true`，且 Spring AI adapter
提供工具选项。显式选择不兼容模型时返回 `MODEL_CAPABILITY_UNSUPPORTED`；默认路由会
跳过不兼容候选。

`domainId` 只按显式 ID 选择领域扩展；未知 ID 返回 `UNKNOWN_DOMAIN`。领域 Prompt
不负责拼接检索上下文。仍含 `{context}` 的 legacy 模板可继续用于 `KNOWLEDGE`，但在
`AGENT` 或 `PLAIN` 中会返回 `DOMAIN_MODE_UNSUPPORTED`，除非扩展实现
`getSystemPromptTemplate(ChatMode)` 提供对应模式的安全 instruction。

**响应：**

```json
{
  "answer": "Spring AI 是 Spring 生态的 AI 应用框架……",
  "traceId": "a1b2c3",
  "sessionId": "session-001",
  "mode": "KNOWLEDGE",
  "requestedModel": "openrouter/xiaomi/mimo-v2-pro",
  "resolvedModel": "openrouter/xiaomi/mimo-v2-pro",
  "usage": {
    "promptTokens": 120,
    "completionTokens": 36,
    "totalTokens": 156
  },
  "finishReason": "STOP",
  "evidenceAssessment": {
    "status": "SUPPORTED",
    "retrievalExecuted": true,
    "sourceCount": 1,
    "citedSourceCount": 1,
    "invalidCitationIds": [],
    "contextLimited": false,
    "safeAnswerApplied": false,
    "reasonCode": "citation_supported"
  },
  "sources": [
    {
      "citationId": "S1",
      "sourceHandle": "c1",
      "documentId": "1",
      "chunkIndex": 0,
      "title": "Spring AI 介绍",
      "score": 0.92,
      "chunkText": "Spring AI provides ChatClient...",
      "collectionKey": "spring-ai:docs",
      "documentType": "PDF"
    }
  ],
  "metadata": {
    "sessionId": "session-001",
    "retrievalExecuted": true,
    "retrieval": {
      "retrievalCalls": 3,
      "toolRounds": 0,
      "sourceCount": 1,
      "documentJoin": {
        "inputDocuments": 9,
        "uniqueDocuments": 6,
        "duplicateDocumentsRemoved": 3,
        "scoreReplacements": 2
      }
    }
  },
  "stepMetrics": []
}
```

来源 score 是当前查询/配置下的排序信号，不是概率或百分比。`PLAIN` 返回空来源列表。
`metadata.retrievalExecuted` 依据实际检索尝试生成：`PLAIN` 始终为 `false`，
完成 `KNOWLEDGE` pipeline 后始终为 `true`；`AGENT` 若模型未调用
`searchKnowledge`，则可以为 `false`。

`evidenceAssessment` 是新增的、可选的机器可读证据结论，不改变已有 `answer`、`sources`、
`metadata`、`traceId`、`usage` 等字段。`KNOWLEDGE` 默认启用确定性证据安全门：只有
`SUPPORTED` 才保留模型原回答；无证据、缺失/非法/部分引用、上下文预算裁剪或评估不可用时，
服务返回配置的安全回答，并将 `safeAnswerApplied` 置为 `true`。`PLAIN` 返回
`NOT_APPLICABLE` 且保留原回答；`AGENT` 本批只输出诊断，不改变既有工具结论。

模型明确的结构化安全拒答（上游`refusal`或`content_filter`）是正常业务结果：返回可见拒答/受控安全回答，
可选`metadata.modelSafetyRefusal=true`，JSON成功信封与SSE唯一终态不变，不自动重试或切模型绕过。
文本拒答同样正常返回，但无结构化上游证据时不猜测其政策来源。此归一化不替代独立内容审核。
KNOWLEDGE结构化拒答使用受控安全提示及`evidenceAssessment.reasonCode=provider_safety_refusal`；
其质量结果与上游执行故障分别统计，不改变必要事实、禁止事实或授权断言。
OpenAI兼容接口增量提供可选`rag.modelSafetyRefusal=true`；普通结果省略此字段，旧Java构造签名保留。

对 `KNOWLEDGE`，`metadata.retrieval.documentJoin` 是 rerank 前项目 join 步骤的
additive、低基数摘要，四个字段均为非负整数。它不包含 query 文本、Document ID、
文档正文、metadata 值或模型输出。AGENT、PLAIN、直接 Search、Evaluation 和旧
Advisor 执行不会出现该字段。

当 `KNOWLEDGE` 启用默认的检索后证据组装时，最终 `sources[].metadata.contextAssembly`
是可选的加法诊断，描述当前 source（原 anchor）展示文本对应的已授权 chunk 范围、
去重后的 UTF-16 区间和 local-index 身份。邻居不会创建新的 `citationId` 或
`sourceHandle`；预算裁剪后不会保留未展示范围。该字段不改变现有 source 字段或引用
协议，`AGENT`、`PLAIN`、JSON record 和静态知识不会因为此能力新增它。

---

### `POST /api/v1/rag/chat/stream`

SSE 流式问答，逐块返回答案。

**请求体：** 与 `/ask` 相同。

`sessionId` 同样限制为最长 36 字符；超限请求在进入 Chat Memory 前返回 `400 VALIDATION_FAILED`。

**响应：** `text/event-stream`，包含 `content`、`tool_start`、`tool_result`、
`sources`、`done` 与 `error`。`done` 和 `error` 是互斥终态。事件 payload、顺序、
heartbeat、取消和 fallback 语义见 [SSE-PROTOCOL.md](SSE-PROTOCOL.md)。原生 Chat 业务事件
带有从 `1` 开始的本响应正整数 `sequence`；带幂等 key 的快照重放保持
`content`/`sources`/`done` 的顺序和序号，WebUI 在同一 turn 重试中忽略重复或倒退帧。
`sources` 保留 `citationId`，并可返回请求级短期 `sourceHandle`；
`metadata.citationRegistry` 是最终 sources 中实际句柄的诊断快照。
`done` 事件新增可选的 `evidenceAssessment`；`KNOWLEDGE` 内容会先完成证据评估，
再发送最终 `content`，避免在安全门完成前泄漏未受支持的模型回答。

**curl 示例：**

```bash
curl -N -X POST http://localhost:8081/api/v1/rag/chat/stream \
  -H "Content-Type: application/json" \
  -d '{"message":"什么是 RAG？","sessionId":"s1","mode":"KNOWLEDGE","model":"openrouter/xiaomi/mimo-v2-pro"}'
```

### Chat turn 持久化幂等

`POST /api/v1/rag/chat/ask`、`POST /api/v1/rag/chat` 和
`POST /api/v1/rag/chat/stream` 都接受一个可选的 `Idempotency-Key` header。
该值按 principal 隔离，服务端只保存 SHA-256 hash。带 key 的请求成功后，会在
`X-RAG-Turn-Id` response header 返回 opaque UUID `turnId`；JSON 响应的
`ChatResponse.turnId` 与 `metadata.turnId` 也保持一致。

第一次成功请求会在同一个 PostgreSQL 事务内持久化与 provider 无关的业务响应、
history 行和 server Memory 更新。相同 key、相同 canonical request 的重试会重放
不可变响应，不会再次调用 provider，也不会新增 history 行。第一次响应的
`X-RAG-Idempotent-Replay` 为 `false`，重放时为 `true`。原生 SSE 的 `done` 事件也会
包含相同的 `turnId` 和 `idempotentReplay`；重放只发送完整 answer/source/done 快照，
不重复原始 tool event 的时间节奏。

同一个 key 对应不同请求时返回 `409 IDEMPOTENCY_KEY_REUSED`。已有请求持有 operation
lease 时返回 `409 IDEMPOTENCY_OPERATION_IN_PROGRESS`，并带有有界的 `Retry-After`
header。非法或重复的 `Idempotency-Key` header 返回 `400 IDEMPOTENCY_KEY_INVALID`。
如果 durable 协调不可用或已关闭，带 key 的请求会 fail closed，返回
`503 IDEMPOTENCY_DISABLED`，不会退回非幂等执行路径。终态 operation 被有界 retention
cleanup 删除后，原 key 才允许重新使用。

### `GET /api/v1/rag/chat/turns/{turnId}`

查询 opaque Chat turn 在当前 principal 下的状态；该接口不接受幂等 key 或 key hash。

```json
{
  "turnId": "opaque-uuid",
  "sessionId": "session-001",
  "status": "SUCCEEDED",
  "transport": "NATIVE_SSE",
  "createdAt": "2026-08-22T15:00:00Z",
  "updatedAt": "2026-08-22T15:00:01Z",
  "completedAt": "2026-08-22T15:00:01Z",
  "replayAvailable": true,
  "response": {
    "answer": "..."
  }
}
```

默认 `includeResponse=false` 只返回状态和经过当前授权复核的
`replayAvailable`，不返回响应快照。`includeResponse=true` 仅在当前 principal 仍有权
读取所有引用来源时返回快照，否则返回 `403`。未知、过期或其他 principal 的 turn ID
返回 `404 CHAT_TURN_NOT_FOUND`。

---

### `GET /api/v1/rag/chat/history/{sessionId}`

查询认证 principal 所拥有的 session history，按创建时间倒序返回。

| 参数 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `limit` | int | 50 | 返回记录数；服务端限制为 1–500 |

**响应：** `ChatHistoryResponse[]`

```json
[
  {
    "id": 1,
    "sessionId": "s1",
    "userMessage": "什么是 RAG？",
    "aiResponse": "RAG 是检索增强生成。",
    "relatedDocumentIds": [1],
    "metadata": {},
    "sources": [{
      "citationId": "S1",
      "sourceHandle": "c1",
      "documentId": "1",
      "title": "RAG 指南",
      "chunkText": "RAG 结合检索与生成。"
    }],
    "status": "COMPLETE",
    "mode": "KNOWLEDGE",
    "requestedModel": null,
    "resolvedModel": "minimax/MiniMax-M2.7",
    "createdAt": "2026-08-17T12:00:00"
  }
]
```

不存在的 session 与属于其他 principal 的 session 都返回
`404 SESSION_NOT_FOUND`。

---

### `DELETE /api/v1/rag/chat/history/{sessionId}`

在 lease 保护下同时清理当前 principal 的业务 history 与 Spring AI Memory。session
存在活动请求时返回 `409 SESSION_BUSY`。

**响应：**

```json
{
  "message": "Session history cleared",
  "sessionId": "s1",
  "deletedCount": 10
}
```

---

### `GET /api/v1/rag/chat/export/{sessionId}`

将当前 principal 的会话导出为下载文件。不存在或属于其他 principal 的 session 返回
`404 SESSION_NOT_FOUND`。

| 参数 | 类型 | 位置 | 说明 |
|---|---|---|---|
| `format` | string | query | `json` 或 `md`，默认 `json` |
| `limit` | int | query | 最大 turn 记录数；`0` 表示取到硬上限（5000 条），默认 `0` |

响应为 `application/json; charset=utf-8` 或
`text/markdown; charset=utf-8`，文件名为 `{sessionId}.{format}`。JSON 和 Markdown
中的 assistant 消息都会保留完成 turn 时保存的来源快照；CSV 不属于该 HTTP 端点支持的
格式。

下载头使用 RFC 5987（`Content-Disposition: attachment; filename*=UTF-8''...`），
`sessionId` 中的引号、中文与控制字符不会破坏响应头。内部 `ChatExportService`
虽提供 CSV 渲染，但未暴露 HTTP 端点；CSV 单元格会文本化 `=` `+` `-` `@`
等公式触发符（前缀 `'`），防止表格公式注入。

---
## 多租户角色与 API 密钥管理

root 模式下，管理面按三类调用者裁决：

| 调用者 | 管理面权限 |
|---|---|
| environment root（运营方） | 全局：租户、凭据、配额、审计和只读支持 |
| 数据库 `ADMIN`（租户管理员） | 仅本租户的 API Key 列表、策略、即时/分阶段轮换和吊销 |
| 数据库 `NORMAL`（租户普通用户） | 不可调用 API Key 管理端点；读取 `/tenant/quota` 和已授权数据面 |

租户管理员新建 principal 时强制为 `NORMAL`，不能自建或提权 `ADMIN`；`ADMIN` 只能由
运营方在开户或签发 Key 时创建。CREDENTIAL 表族没有 RLS，因此所有按 principal/key
寻址的租户管理员操作都在 Service 层校验租户归属，跨租户统一返回 `404` 以防枚举。
租户管理员不能吊销自己的当前凭据，也不能吊销本租户最后一个可用 `ADMIN`（`409`）。
租户管理员只能即时或分阶段轮换本租户的 `NORMAL` 凭据；尝试即时或分阶段轮换本租户
`ADMIN` 返回 `403`，跨租户目标仍统一返回 `404`。`ADMIN` 凭据的轮换仅由运营方执行，
租户管理员也不能查看、完成或取消运营方已预创建的 `ADMIN` staged rotation；
这些边界避免其通过任何轮换响应取得明文或控制 `ADMIN` 凭据生命周期。

运营方控制台使用 `/api/v1/rag/operator` 下的路由，普通租户 Key 一律 `403`；租户管理员
只使用本节 `/api/v1/rag/api-keys` 管理端点。未配置 root 时保留 legacy ADMIN/NORMAL
管理语义。

### `GET /api/v1/rag/tenant/quota`

返回当前凭据绑定租户的只读配额与 UTC 日/月窗口用量。租户身份只取自服务端
`TenantContext`，忽略任何 query/header 租户参数；无租户上下文返回 `403`。策略未配置或
未启用时返回 `enabled=false`，不会回退到其他租户。响应始终带
`Cache-Control: no-store`。

```json
{
  "tenantId": "acme",
  "enabled": true,
  "dailyTokenLimit": 10000,
  "monthlyTokenLimit": 100000,
  "day": {"reservedTokens": 200, "settledTokens": 800},
  "month": {"reservedTokens": 1000, "settledTokens": 9000}
}
```

### 运营方控制台管理端点

以下端点位于 `/api/v1/rag/operator`，只允许 environment root 或
`rag.tenant.lifecycle-actors` 中授权的运营主体。所有成功响应带
`Cache-Control: no-store`；创建租户和签发 Key 的明文只返回一次。

| 端点 | 语义 |
|---|---|
| `GET /tenants` | 租户目录与只读聚合计数 |
| `GET /tenants/{tenantId}` | 租户详情、配额、凭据、队列健康与近期审计 |
| `POST /tenants` | 开户；`bootstrapRole` 缺省 `ADMIN`，可选 `NORMAL` |
| `PATCH /tenants/{tenantId}` | 更新展示名称 |
| `POST /tenants/{tenantId}/suspend\|resume\|disable` | 生命周期迁移 |
| `DELETE /tenants/{tenantId}` | 软删；`default` 受保护 |
| `POST /tenants/{tenantId}/api-keys` | 为租户签发 Key；`role` 缺省 `NORMAL` |
| `PUT /tenants/{tenantId}/quotas/{DAY\|MONTH}` | 更新配额 |
| `GET /knowledge-health` | 逐租户整数计数与任务队列健康 |
| `GET /compliance` | 运行模式、数据库角色与 RLS 覆盖 |
| `GET /audit-events` | 按 `seq DESC` 查询平台审计 |
| `GET/POST /support-sessions` 与 `POST /support-sessions/{id}/revoke` | 只读支持会话 |

`default` 租户的禁用和软删返回 `409 DEFAULT_TENANT_PROTECTED`。非 `ACTIVE` 租户的数据库
Key 在边缘统一返回 `403` 和 `$.error=TENANT_SUSPENDED`、`TENANT_DISABLED` 或
`TENANT_INACTIVE`；该显式错误码是稳定契约，不得为兼容旧客户端改写。

### `GET /api/v1/rag/api-keys`

兼容性与审计用途的 credential history。响应不会包含原始密钥或 hash；新管理界面应使用
下方 principal 端点：

```json
[{
  "keyId": "rag_k_abc123",
  "principalId": "rag_p_service",
  "credentialVersion": 2,
  "currentCredential": true,
  "retiringCredential": false,
  "retireAt": null,
  "name": "Production Server",
  "role": "NORMAL",
  "capabilities": ["RAG_READ", "RAG_WRITE"],
  "allowedCollectionKeys": ["customer-42:manual:v3"],
  "allowedCollectionIds": [1, 2],
  "enabled": true,
  "createdAt": "2026-08-14T00:00:00",
  "lastUsedAt": null,
  "expiresAt": "2026-10-01T00:00:00"
}]
```

### `GET /api/v1/rag/api-keys/principals`

按稳定调用主体返回，每个 principal 一行。响应只带当前 credential 元数据，不返回 raw
secret、hash 或完整 history：

```json
[{
  "principalId": "rag_p_service",
  "name": "Production Server",
  "role": "NORMAL",
  "capabilities": ["RAG_READ"],
  "allowedCollectionKeys": ["customer-42:manual:v3"],
  "requestsPerMinute": 120,
  "policyVersion": 3,
  "status": "ACTIVE",
  "currentCredentialId": "rag_k_abc123",
  "currentCredentialVersion": 2,
  "rotationPending": true,
  "pendingRotationId": "c675b6d2-f9b2-47aa-b7c0-cc46cd70e02b",
  "retiringCredentialId": "rag_k_previous",
  "retiringCredentialVersion": 1,
  "rotationExpiresAt": "2026-08-27T20:15:00",
  "lastUsedAt": "2026-08-23T12:00:00",
  "expiresAt": "2026-10-01T00:00:00"
}]
```

### `POST /api/v1/rag/api-keys`

root 模式下 `expiresAt` 必填且必须在未来，不设固定的最长有效期。
`allowedCollectionKeys` 可省略；省略表示可访问全部 Collection。
`allowedCollectionIds` 已 deprecated。`capabilities` 只接受 `["RAG_READ"]` 或
`["RAG_READ", "RAG_WRITE"]`；省略时默认完整读写。

可选 `Idempotency-Key` Header 使 provisioning 在配置的保留窗口内可以安全重试。key
必须是 1-255 个可见 ASCII 字符，并按实际认证 provisioning principal 隔离。同一个 key
只能与同一个规范化请求复用；Collection key 与解析后等价的 numeric ID 会生成相同
fingerprint。非法或重复 Header 返回 `400 IDEMPOTENCY_KEY_INVALID`。

```json
{
  "name": "My API Key",
  "expiresAt": "2026-10-01T00:00:00",
  "allowedCollectionKeys": ["customer-42:manual:v3"],
  "requestsPerMinute": 120,
  "capabilities": ["RAG_READ"]
}
```

原始密钥仅在首次 `201 Created` 响应中返回一次，响应带
`Cache-Control: no-store`：

```json
{
  "keyId": "rag_k_xyz789",
  "principalId": "rag_k_xyz789",
  "credentialVersion": 1,
  "policyVersion": 1,
  "rawKey": "rag_sk_...",
  "name": "My API Key",
  "allowedCollectionKeys": ["customer-42:manual:v3"],
  "allowedCollectionIds": [1, 2],
  "expiresAt": "2026-10-01T00:00:00",
  "requestsPerMinute": 120,
  "capabilities": ["RAG_READ"],
  "secretAvailable": true,
  "idempotentReplay": false,
  "currentCredentialActive": true
}
```

精确 keyed replay 返回 `200 OK`、`X-RAG-Idempotent-Replay: true` 和
`Cache-Control: no-store`，绝不重放 raw secret：

```json
{
  "keyId": "rag_k_xyz789",
  "principalId": "rag_k_xyz789",
  "credentialVersion": 1,
  "rawKey": null,
  "name": "My API Key",
  "secretAvailable": false,
  "idempotentReplay": true,
  "currentCredentialActive": true
}
```

同一 owner/key 携带不同请求时返回 `409 IDEMPOTENCY_KEY_REUSED`。ledger 只保存 hash
和结果 metadata，不保存 raw credential。轮换后 replay 返回当前 credential ID/version，
仍保持 `rawKey=null`；吊销或到期后返回 `keyId=null`、
`credentialVersion=null`、`currentCredentialActive=false`。ledger 被关闭或不可用时，
keyed 请求 fail closed 返回 `503`，不会静默退化为非幂等 create。

### `PUT /api/v1/rag/api-keys/principals/{principalId}/policy`

原子更新 name、expiry、Collection ACL、可选 principal quota 与操作能力。
`expectedPolicyVersion` 必填，版本过期返回 `409 POLICY_VERSION_CONFLICT`。
省略 `allowedCollectionKeys` 表示不限制 Collection；省略 `requestsPerMinute` 表示使用
全局配额；省略 `capabilities` 保留当前能力。数据库 ADMIN 不能降级为只读。

```json
{
  "expectedPolicyVersion": 1,
  "name": "My API Key",
  "expiresAt": "2027-10-01T00:00:00",
  "allowedCollectionKeys": ["customer-42:manual:v3"],
  "requestsPerMinute": 240,
  "capabilities": ["RAG_READ", "RAG_WRITE"]
}
```

### `POST /api/v1/rag/api-keys/{keyId}/rotate`

这是即时切换的兼容路径：在一个事务中禁用当前 credential，并创建同一 stable principal
的下一个 credential version。owner、role、policy version、ACL、expiry、quota 与
capabilities 均保持不变。使用旧 credential ID 返回
`409 CREDENTIAL_NOT_CURRENT`；已有 staged rotation 时返回
`409 CREDENTIAL_ROTATION_PENDING`；raw secret 仅在本次 `201 Created` 响应中返回。

生产滚动部署应优先使用下面的有界 staged 工作流。

### `POST /api/v1/rag/api-keys/{currentKeyId}/rotations`

准备分阶段轮换。`Idempotency-Key` 必填；可选请求体以秒指定 overlap，省略时使用服务端
默认值：

```http
POST /api/v1/rag/api-keys/rag_k_current/rotations
Idempotency-Key: deploy-2026-08-27-service-a
Content-Type: application/json

{"overlapSeconds":900}
```

首次成功返回 `201 Created`、`Cache-Control: no-store`、稳定 `rotationId`，并且只展示
一次新 raw credential：

```json
{
  "rotationId": "c675b6d2-f9b2-47aa-b7c0-cc46cd70e02b",
  "status": "PENDING",
  "principalId": "rag_p_service",
  "keyId": "rag_k_new",
  "credentialVersion": 2,
  "rawKey": "rag_sk_...",
  "secretAvailable": true,
  "idempotentReplay": false,
  "currentCredentialActive": true,
  "rotationPending": true,
  "retiringCredentialId": "rag_k_current",
  "retiringCredentialVersion": 1,
  "rotationExpiresAt": "2026-08-27T20:15:00"
}
```

`PENDING` 期间，新 current credential 与 retiring credential 都可以使用同一 stable
principal 认证。两者共享 ACL、capabilities、Chat/session owner、用量归因和 PostgreSQL
quota；overlap 不会创建第二个身份或配额 bucket。实际 deadline 会被 principal expiry
截短，并直接进入认证条件，因此 cleanup 延迟不会延长旧 credential 的有效期。

请求超时后使用同一个 `Idempotency-Key` 精确重试。响应为 `200 OK`、
`X-RAG-Idempotent-Replay: true`、相同 `rotationId` 和 `rawKey:null`；服务绝不重建
一次性 secret。同一个 key 改用其他 current credential 或 overlap 时返回
`409 IDEMPOTENCY_KEY_REUSED`。

### `GET /api/v1/rag/api-keys/rotations/{rotationId}`

读取当前 operation 状态。pending operation 到达 deadline 后会推进为 `EXPIRED`，并禁用
retiring credential。终态包括 `COMPLETED`、`CANCELED`、`EXPIRED` 和 `REVOKED`。
响应绝不包含 raw credential，并始终带 `Cache-Control: no-store`。

### `POST /api/v1/rag/api-keys/rotations/{rotationId}/complete`

所有调用实例已经部署并验证新 credential 后完成 pending rotation。retiring credential
立即失效，新 credential 保持 current。对同一个已完成 operation 重复 complete 幂等；
deadline 后调用返回 `409 CREDENTIAL_ROTATION_EXPIRED`。

### `POST /api/v1/rag/api-keys/rotations/{rotationId}/cancel`

在 deadline 前取消 pending rotation。replacement credential 被禁用，retiring credential
恢复为 current。对同一个已取消 operation 重复 cancel 幂等。credential version 永不复用，
之后再次轮换会创建更高版本。deadline 后调用返回
`409 CREDENTIAL_ROTATION_EXPIRED`。

四个 staged endpoint 的成功和错误响应都带 `Cache-Control: no-store`。root 模式下
environment root 可全局管理；租户管理员只能管理本租户 `NORMAL` rotation，任何
`ADMIN` rotation 的生命周期仍由运营方执行。legacy 模式下数据库 ADMIN 可管理任意
principal，NORMAL principal 只能从自己当前认证的 credential 发起 prepare，也只能查询、
完成或取消自己的 operation。

### `DELETE /api/v1/rag/api-keys/{keyId}`

通过当前 credential ID 吊销整个 principal family。对最后一个版本重复 DELETE 幂等；
旧版本返回 `409 CREDENTIAL_NOT_CURRENT`。legacy 模式通过事务 guard 防止并发吊销最后一个
ADMIN（`409 LAST_ADMIN_REQUIRED`）；environment root 模式可显式吊销。若存在 staged
rotation，吊销会同时禁用 current 与 retiring credential，并把 operation 标为 `REVOKED`。
成功返回 `204 No Content`。

WebUI 管理台入口为 `/webui/unlock`。root credential 只保存在页面内存，刷新或退出后
需要重新输入；外部调用方不需要 WebUI，只需持有分发的业务 Key：

```bash
curl "http://localhost:8081/api/v1/rag/search?query=Spring%20AI" \
  -H "Authorization: Bearer ${RAG_ROOT_API_KEY}"
```


## Search — 直接检索

> 不经过 LLM 生成；用于调试和预览检索结果。

### `GET /api/v1/rag/search`

| 参数 | 类型 | 默认值 | 说明 |
|-----------|------|---------|-------------|
| `query` | string | ✅ | 检索查询文本 |
| `limit` | int | 10 | 返回结果条数 |
| `useHybrid` | bool | true | 使用混合检索 |
| `vectorWeight` | double | 0.5 | 向量检索权重 |
| `fulltextWeight` | double | 0.5 | 全文检索权重 |
| `collectionScopeMode` | enum | `CALLER_VISIBLE` | 显式 Collection 范围模式 |
| `collectionCoverageMode` | enum | `GLOBAL` | 可选 `EACH_COLLECTION`；要求显式 `SELECTED_COLLECTIONS` |
| `collectionKeys` | string[] | | 推荐的重复 Collection 范围参数 |
| `collectionIds` | long[] | | deprecated 的重复数字范围参数 |

**响应：**

```json
{
  "results": [
    {
      "documentId": 1,
      "title": "Introduction to Spring AI",
      "score": 0.5,
      "vectorScore": 0.92,
      "fulltextScore": 0.0,
      "chunkText": "Retrieved text snippet...",
      "source": "pdf-import:550e8400-e29b-41d4-a716-446655440000/default.md",
      "originalFilename": "spring-ai-reference.pdf",
      "fileDirectoryPath": "550e8400-e29b-41d4-a716-446655440000/",
      "indexedFilePath": "550e8400-e29b-41d4-a716-446655440000/default.md",
      "originalFilePath": "550e8400-e29b-41d4-a716-446655440000/original.pdf",
      "metadata": {}
    }
  ],
  "total": 3,
  "query": "Spring AI"
}
```

分数字段语义：

- 混合检索模式下，`score` 是同一次查询、同一套检索配置内用于排序的缩放加权
  Reciprocal Rank Fusion（RRF）信号。`K=60` 时，每个通道按
  `(K+1) * weight / (K+rank)` 贡献；同一候选同时被两个通道命中时会累加两项贡献。
  提供方原始分数只用于确定通道内名次，不在不同通道之间直接比较。它不是经过校准的
  概率或相关性百分比；当两个配置权重之和大于 `1.0` 时，结果可能超过 `1.0`。
- `vectorScore` 是原始向量余弦相似度；在融合结果中，`0` 表示该结果没有向量检索贡献。
- `fulltextScore` 是全文检索提供方产生的原始分数；在融合结果中，`0` 表示该结果没有
  全文检索贡献。
- 使用方应优先看结果顺序。组件分数适合诊断结果来自语义向量检索、关键词检索还是两者
  共同命中，但不同组件的原始分数不能直接互换比较。
- 最终融合分数相同时，按确定性的 `documentId`、再按 `chunkIndex` 排序。
- 权重为 `0` 的通道不参与融合：该通道的候选不会以 `0` 分进入结果集。把
  `fulltextWeight` 设为 `0` 即得到纯向量结果，反之亦然。
- 通道内部同样使用确定性排序：向量余弦或全文原始分数相同时，按 `documentId`、
  再按 `chunkIndex` 升序排列，因此相同语料和相同参数会得到可复现的顺序。

来源字段语义：

- `source` 和 `originalFilename` 来自当前 `rag_documents` 记录；普通文档也可能返回这两个
  字段。
- 只有服务端确认 `source` 是安全的 `pdf-import:{uuid}/default.md` 相对路径时，才返回
  `fileDirectoryPath`、`indexedFilePath` 和 `originalFilePath`。
- 三个文件路径字段允许调用方追溯到文件管理目录、实际用于嵌入的 Markdown 和原始 PDF。
  读取原始文件仍必须调用带 API Key 请求头的 `/api/v1/rag/files/raw`，不要把凭据放入
  URL。
- 历史 PDF 文档若已保存 `pdf-import:` source，无需重新嵌入即可获得这些字段；早期被全局
  内容哈希合并、因而没有 PDF source 的记录无法可靠反推来源。

---

### `POST /api/v1/rag/search`

通过请求体提交更复杂的检索配置。

**请求体：**

```json
{
  "query": "Spring AI",
  "collectionScopeMode": "SELECTED_COLLECTIONS",
  "collectionCoverageMode": "EACH_COLLECTION",
  "collectionKeys": ["customer-42:manual:v3"],
  "documentIds": [1, 2, 3],
  "config": {
    "maxResults": 10,
    "useHybridSearch": true,
    "vectorWeight": 0.6,
    "fulltextWeight": 0.4,
    "minScore": 0.3
  },
  "filters": {
    "metadataContains": {"source": "manual"},
    "payloadContains": {"status": "active"}
  }
}
```

`filters.metadataContains` / `filters.payloadContains` 必须是非空 JSON 对象，使用
PostgreSQL `@>` 下推到全部候选 SQL。非法对象、超限或未知字段返回 `400`。
响应头 `X-RAG-Retrieval-Trace-Id` 指向当前调用方可查询的诊断。
`collectionCoverageMode` 缺省或为 `GLOBAL` 时保持原有全局 top-k。`EACH_COLLECTION` 要求
显式 `collectionScopeMode=SELECTED_COLLECTIONS`、1–20 个授权 Collection，且
`config.maxResults` 在 selected 数量到 100 之间。响应 body/envelope 不变；该模式增加
`X-RAG-Collection-Coverage` JSON 响应头，启用 CORS 时浏览器可读取。摘要只计最终
Collection-scoped 结果；完整无命中与分支不完整分别报告。旧请求不会收到该 header。

---

## 检索诊断

| 端点 | 说明 |
|------|------|
| `GET /api/v1/rag/retrieval-traces` | 当前调用方可见的诊断分页；可按 `outcomeCode`、`emptyReasonCode`、`citationStatus` 过滤 |
| `GET /api/v1/rag/retrieval-traces/{traceId}` | 单条诊断详情 |

默认不返回 query 明文。写入失败 fail-open。
列表端点支持新增可选 `requestTraceId` 查询参数；Chat 产生的检索诊断会在已有
`metadata` JSONB 中记录该请求级 ID，列表项和详情也会增量返回 `requestTraceId`。
客户端可以先保存 `X-Trace-Id`，再按该值过滤同一次请求的检索记录；
`X-RAG-Retrieval-Trace-Id` 仍表示检索级 UUID，二者保持不同语义。

---

## JSON 结构化记录：JSONB Payload 检索

结构化记录端点将两个由调用者提供的值明确分开：

- `retrievalText` 是用于 `content_hash`、分块、全文检索和 embedding 的自然语言描述。
- `jsonbPayload` 是保存为 PostgreSQL JSONB 的业务 JSON，在通过范围检索后返回。

服务不会自动生成或校验这两个字段之间的对应关系。调用方使用
`collectionKey + sourceNamespace + externalId` 作为稳定外部身份；服务会解析为内部
`(collectionId, sourceNamespace, documentType=json-record, externalId)` 身份。deprecated 的
`collectionId` 继续兼容。JSON record 不参与普通文档的全局 content-hash 去重，也不存在
`payloadHash`。

### `POST /api/v1/rag/json-records/upsert`

创建或更新一条记录。新外部 client 应显式使用 `embeddingPolicy`；legacy `embed`
仍兼容映射为 `SYNC`/`SKIP`。

```json
{
  "collectionKey": "customer-42:catalog:v1",
  "sourceNamespace": "catalog-main",
  "externalId": "product:sku-10001",
  "sourceRevision": "row-version:42",
  "expectedSourceRevision": "row-version:41",
  "title": "紧凑型无线键盘",
  "retrievalText": "这是一款支持蓝牙与双模 2.4G 连接的紧凑型无线键盘。",
  "jsonbPayload": {
    "sku": "10001",
    "protocols": ["bluetooth", "2.4g"],
    "stock": 42
  },
  "source": "catalog",
  "metadata": {
    "tenant": "demo"
  },
  "embeddingPolicy": "ASYNC"
}
```

仅更新 payload 会创建版本快照，但不会使新鲜 embedding 失效。更新 `retrievalText` 会使
活动 embedding 失效，并按 `embeddingPolicy` 持久化重嵌入任务。已有 identity 的新
revision 默认必须提供 `expectedSourceRevision`；精确重放保持幂等。

### `POST /api/v1/rag/json-records/batch-upsert`

请求体为 `{ "items": [ ... ] }`。各 item 按输入顺序独立处理；单项失败会记录在该项结果中，
不会回滚已经成功的其他项。

### `POST /api/v1/rag/json-records/search`

只在必填的 `collectionKeys` 范围内搜索 JSON record，复用普通 Search 的混合检索链。
deprecated 的 `collectionIds` 继续兼容。响应保持排序，并为每条结果返回当前
`collectionKey`、`retrievalText` 和 `jsonbPayload`。

```json
{
  "query": "支持蓝牙的无线键盘",
  "collectionKeys": ["customer-42:catalog:v1"],
  "payloadContains": {
    "status": "active",
    "attributes": {"wireless": true}
  },
  "config": {
    "maxResults": 10,
    "useHybridSearch": true,
    "useRerank": true
  }
}
```

检索前会应用 API Key 的 Collection ACL；受限 Key 不能超出自身
`allowedCollectionKeys`，未知或未授权 key 返回 `403`。
可选 `payloadContains` 必须是非空 JSON object，使用 PostgreSQL `jsonb @>` 精确子树
包含语义，并在向量、pg_trgm、English FTS、pg_jieba 的候选 SQL 中下推。默认限制为
16 KiB、最大 8 层；数组遵循 PostgreSQL JSONB containment 语义。
可选布尔字段 `includeGraphExpansion`（默认 `false`）在 `rag.kg.enabled=true` 时允许将本次检索接入
PostgreSQL 知识图谱扩展通道。

设置 `RAG_JSON_AGENT_TOOL_ENABLED=true` 后，`AGENT` 模式额外注册
`searchJsonRecords`。模型只能提供 `query`、可选 `payloadContains` 和 `maxResults`；
Collection、document 与 API Key 范围由服务端上下文注入，工具不会接受 SQL、JSONPath
或 Collection 参数。

### `GET /api/v1/rag/json-records/{documentId}`

按内部 document ID 返回当前结构化记录，包括 `collectionKey`、deprecated
`collectionId`、`externalId`、`retrievalText` 和 `jsonbPayload`。upsert 与 search
响应也同时返回两种 Collection 身份。Collection export/import、clone 和文档版本响应会
保留结构化字段及 payload 快照。

### JSON record 外部身份查询与 tombstone

```text
GET /api/v1/rag/json-records/by-external-id
  ?collectionKey=customer-42%3Acatalog%3Av1
  &sourceNamespace=catalog-main
  &externalId=product%3Asku-10001

DELETE /api/v1/rag/json-records/by-external-id
  ?collectionKey=customer-42%3Acatalog%3Av1
  &sourceNamespace=catalog-main
  &externalId=product%3Asku-10001
  &sourceRevision=row-version%3A43
  &expectedSourceRevision=row-version%3A42
```

删除创建 tombstone，不删除 JSONB 历史或稳定身份。之后使用新的 source revision upsert
会恢复同一内部文档。

lookup 与 tombstone query parameter 使用与 upsert 相同的外部身份边界：

- `collectionKey` 必须为 1–128 个可见 ASCII 字符；
- `sourceNamespace` 最多 128 个字符，省略或空白会规范化为 `default`；非空值只能包含
  可打印 ASCII；
- `externalId` 最多 255 个字符；
- tombstone 的 `sourceRevision` 与可选 `expectedSourceRevision` 最多 255 个字符。

受限 principal 对 search、lookup、upsert 和 tombstone 的未知或未授权 Collection 都会在
查询记录存在性前返回相同的通用 `403`，响应不泄漏 Collection、record 或内部 ID。
embedding provider 失败不会回滚已经提交的外部 Record：identity、source revision、
payload、enabled 状态和 document revision 保持已接受值，派生 job 独立进入 `FAILED`。

### DDDML 领域模型同步（默认关闭）

设置 `RAG_DOMAIN_MODEL_ENABLED=true`（`rag.domain-model.enabled=true`）后注册
以下两个 DDDML 领域模型写端点：

```text
POST /api/v1/rag/domain-models/dddml/sync
POST /api/v1/rag/domain-models/dddml/delete-by-file
```

- `/sync` 仅解析 JSON 兼容的 YAML 基础子集（遇到锚点、别名、merge key 或自定义标签时
  fail-closed 拒绝），在同一 PostgreSQL 事务内将原文作为 Layer 1（`documentType=dddml-yaml`、
  固定 `embeddingPolicy=SKIP`）持久化，将拆解后的领域单元写入 Layer 2 `json-record`、
  对已移除单元执行 tombstone，并在 `rag.kg.enabled=true` 时同步完成确定性图谱投影。
- `/delete-by-file` 基于 CAS revision 校验同时对 Layer-1 原件与全部关联 Layer-2 单元执行
  tombstone，并清理对应的图谱投影证据。

<a id="external-documents-idempotent-synchronization"></a>

## 外部文档：幂等同步

这些端点用于同步由外部系统负责身份和版本的普通文本文档。服务不会主动抓取 URL
或文件；调用方读取外部来源后，将当前文档表示提交给 RAG 服务。

稳定外部地址是 `collectionKey + sourceNamespace + externalId`。普通外部文本文档端点要求
提供 `collectionKey`，且它必须指向真实存在的活动 Collection。JSON record upsert 仍为
兼容保留 deprecated `collectionId` 输入，但最终解析到同一个以 key 为准的规范地址。
`sourceNamespace` 可省略；
省略或空白会规范化为兼容值 `default`。如果多个 connector 共用一个 Collection，或启用
来源全量对账，connector 应选择并显式发送稳定的 namespace。它是身份边界而不是授权边界；
互不信任的 connector 应使用不同 Collection。`externalId` 会去除首尾空白、区分大小写，
长度最多 255 个字符，并且在来源对象生命周期内必须保持稳定。`collectionKey` 和
`sourceNamespace` 长度最多 128 个字符；后续迁移不得缩短这些上限。
`sourceRevision` 是调用方提供的非空 opaque 版本令牌，例如 ETag、上游行版本、
commit ID 或 canonical payload hash。服务不会按 opaque 版本的大小比较新旧。

外部地址、状态版本和内部 ID 是三个不同概念。调用方后续寻址始终使用三元地址；
`sourceRevision` 只表示该地址上的完整期望状态；返回的 `documentId` 只用于诊断。当前
Collection 同时是投放目标和 ACL 边界，因此 `externalId` 不要求全局唯一，同一来源对象也
可以被显式投放到多个 Collection。
`sourceNamespace=default` 不代表默认 Collection。`NULL` Collection 归属是本地文档的
未归属状态，不是外部同步的替代目标。

### `POST /api/v1/rag/documents/upsert`

创建或更新一条普通文档。当前 API Key 必须对目标 Collection 具有写权限。

```json
{
  "collectionKey": "customer-42:manual:v3",
  "sourceNamespace": "cms-main",
  "externalId": "cms:article:10001",
  "sourceRevision": "etag:8b4d9f",
  "expectedSourceRevision": "etag:7a3c21",
  "title": "退款政策",
  "content": "当前退款政策是……",
  "source": "cms",
  "documentType": "markdown",
  "metadata": {
    "locale": "zh-CN"
  },
  "embeddingPolicy": "ASYNC"
}
```

`title` 和 `content` 必填。`documentType` 默认是 `text`；`json-record` 必须使用
JSON 结构化记录 API。新 client 推荐显式发送 `embeddingPolicy=ASYNC`；legacy
`embed=true/false` 继续映射为 `SYNC/SKIP`。请求内容最多 1,000,000 个字符。

服务在更新来源文档时保留同一个内部 `documentId`。内容变化会创建版本快照、使旧
chunk/embedding 立即不再参与检索，并在同一事务中持久化新 generation 的任务。
`SYNC` 对该任务有界等待，`ASYNC` 立即返回。只有 metadata 或来源版本变化且当前
embedding 已新鲜时，不会调用 embedding provider。

普通 upsert 不用于改变 Collection；改变 `collectionKey` 会寻址另一组三元地址。需要保留
同一个内部 ID、版本历史和派生行时，使用下述显式 relocation API。

即使文档持久化成功但 embedding 失败，响应仍为 HTTP 200：

```json
{
  "documentId": 42,
  "collectionKey": "customer-42:manual:v3",
  "externalId": "cms:article:10001",
  "sourceRevision": "etag:8b4d9f",
  "action": "UPDATED",
  "contentChanged": true,
  "versionNumber": 4,
  "embeddingStatus": "COMPLETED",
  "embeddingProfileKey": "bge-m3-1024",
  "embeddingFresh": true,
  "processingStatus": "COMPLETED",
  "sourceDeletedAt": null,
  "sourceNamespace": "cms-main",
  "documentRevision": 4,
  "embeddingAction": "QUEUED",
  "embeddingJobId": "67b62d78-9358-4fe4-b0f5-1fb8af34e2d5",
  "lifecycle": {
    "documentState": "ACTIVE",
    "searchability": "INDEXING",
    "localIndexStatus": "READY",
    "embeddingStatus": "INDEXING",
    "activeEmbeddingProfileKey": "bge-m3-1024",
    "activeJobId": "67b62d78-9358-4fe4-b0f5-1fb8af34e2d5",
    "lastErrorCode": null,
    "lastError": null,
    "retryable": true
  },
  "errorCode": null,
  "error": null
}
```

`action` 为 `CREATED`、`UPDATED` 或 `UNCHANGED`。嵌套的 lifecycle 是规范的可检索就绪契约：

- `localIndexStatus=READY`：当前关键词 chunk 已存在；
- `embeddingStatus=READY`：活动 Profile 的当前向量已存在；
- `searchability=READY`：两条分支都已针对当前正文；
- `searchability=KEYWORD_ONLY`：关键词分支当前可用，但向量分支处于
  `INDEXING`、`FAILED` 或 `NOT_REQUESTED`；
- `searchability=NOT_REQUESTED`：两条分支都未请求；
- `searchability=DISABLED`：文档已禁用或 tombstone。

兼容性的顶层 `embeddingStatus` 和 `embeddingFresh` 只描述远程 embedding 分支，
不能用来判断关键词检索是否可用。provider 失败不会回滚文档，也不会暴露旧 chunk：
新的本地 chunk 仍以 `KEYWORD_ONLY` 可检索，旧正文由 hash 和 generation freshness
排除。重放同一请求或调用 embedding 重试操作后，可以恢复为 `searchability=READY`。

生产默认 `strictExternalCas=true`：已有 identity 的新 revision 必须携带
`expectedSourceRevision`。服务会先判断精确重放，
所以客户端可以安全重试“请求已成功但响应丢失”的场景。同一 revision 对应不同受管
字段时返回 `409`；expected revision 与当前版本不匹配时也返回 `409`。新 identity 不提供
expected revision；兼容部署可以关闭严格 CAS，但不推荐 connector 依赖 last-write-wins。

### `POST /api/v1/rag/documents/batch-upsert`

请求体为 `{ "items": [ ... ] }`，最多 50 项，累计内容最多 5,000,000 个字符。每项
独立处理并保持输入顺序；某项可能以 `action=PERSISTENCE_FAILED` 表示持久化失败，
或以 `embeddingStatus=FAILED` 表示文档已持久化但 embedding 失败，不会回滚同一批中
已经成功的其他项。

### `POST /api/v1/rag/documents/relocate`

该端点默认关闭，通过 `RAG_DOCUMENT_RELOCATION_ENABLED=true` 开启。它只改变外部文档的
Collection 投放位置，不修改 namespace、external ID、source revision、正文或派生行，也
不会调用 embedding provider。调用方必须同时拥有源和目标 Collection 权限，并为每个业务
迁移生成一个 `Idempotency-Key` header；网络重试必须复用同一个 key。

```json
{
  "sourceCollectionKey": "customer-42:draft:v1",
  "targetCollectionKey": "customer-42:published:v1",
  "sourceNamespace": "cms-main",
  "externalId": "cms:article:10001",
  "expectedSourceRevision": "etag:8b4d9f"
}
```

成功返回同一个 `documentId`、保留的 `sourceRevision`、新的 document revision、目标
Collection、`derivationAction=PRESERVED` 和迁移后的真实 lifecycle。相同 principal/key/
请求会精确重放首次成功响应；同 key 不同请求返回
`409 IDEMPOTENCY_KEY_REUSED`。源或目标存在活动 Sync Run、revision/CAS 冲突、目标身份已
存在或已由其他迁移退休时返回稳定 `409`。

提交后旧地址被永久记录为 retired。旧地址的 lookup/upsert/delete/batch/Sync Run item
返回 `409 EXTERNAL_IDENTITY_RELOCATED`，防止延迟事件重建重复文档；只有同一文档的显式
反向 relocation 才会原子解除目标旧 marker。响应只在调用方仍具备目标 ACL 时披露目标
Collection key。

### `GET /api/v1/rag/documents/by-external-id`

按外部身份查询当前普通文档，不要求外部系统把内部 ID 作为自己的身份：

```text
GET /api/v1/rag/documents/by-external-id?collectionKey=customer-42%3Amanual%3Av3&sourceNamespace=cms-main&externalId=cms%3Aarticle%3A10001
```

响应沿用普通文档详情结构，并包含 `externalId`、`sourceRevision`、
`sourceDeletedAt`、处理状态和 embedding freshness。未授权 Collection 返回 `403`，
不存在的身份返回 `404`。

### `DELETE /api/v1/rag/documents/by-external-id`

记录外部来源删除，但保留稳定身份：

```text
DELETE /api/v1/rag/documents/by-external-id
  ?collectionKey=customer-42%3Amanual%3Av3
  &sourceNamespace=cms-main
  &externalId=cms%3Aarticle%3A10001
  &sourceRevision=etag%3Adeleted-9
  &expectedSourceRevision=etag%3A8b4d9f
```

该操作创建 tombstone（`enabled=false`、设置 `sourceDeletedAt`），返回 `DELETED`。
重放同一个删除版本返回 `UNCHANGED`。之后使用与 tombstone 不同的后续
`sourceRevision` upsert 可以恢复同一个内部 `documentId`。服务不比较 revision 的大小
或新旧；旧删除版本不能再次作为 upsert 重放。旧的
`DELETE /documents/{documentId}` 仍然是硬删除，语义不同。

### 推荐同步模式

1. 为每个 connector 固定 `sourceNamespace`，并从来源对象的不可变身份生成稳定 `externalId`。
2. 每次 upsert 和删除都携带来源当前的 opaque revision。
3. 保存响应中的 revision 和内部 ID 仅用于诊断；后续调用继续使用外部身份。
4. 如果投递可能重复或乱序，使用 `expectedSourceRevision`。遇到 `409` 时重新读取
   来源再同步，不要把它当成创建失败。
5. 将 `embeddingFresh=false` 或 `embeddingStatus=FAILED` 视为需要运维重试的状态；
   重放相同请求是安全的。
6. 每个 connector 使用独立 API Key，并限制到它负责的 Collection；不要把 root key
   分发给外部 connector。
7. 首次导入前固定 Collection 投放规则；不要通过修改普通 upsert 的 `collectionKey`
   模拟原子移动。

完整的增量投递、重试、checkpoint、dead-letter 和上线检查见
[外部文档同步 Client 指南](external-document-sync-client-guide-zh-CN.md)。可运行参考实现
位于 `examples/external-sync-client/`。

---

## 外部快照同步 Run

权威快照对账默认关闭，通过 `RAG_DOCUMENT_SYNC_RUNS_ENABLED=true` 开启。一个 run 绑定一个
`collectionKey + sourceNamespace`；lease token 通过 `X-RAG-Sync-Lease` 传入，但数据库只
保存其 SHA-256 hash。Run item 只保存身份、fingerprint、状态和错误信息，绝不保存正文、
JSONB payload 或 lease 明文。

### `POST /api/v1/rag/document-sync-runs`

开始一个 run，或者精确重放已有 run：

```json
{
  "collectionKey": "customer-42:catalog:v1",
  "sourceNamespace": "cms-main",
  "clientRunId": "catalog-cut-2026-08-19T12:00:00Z",
  "snapshotMode": "ONLINE_CUT",
  "missingPolicy": "TOMBSTONE",
  "leaseSeconds": 900
}
```

`snapshotMode` 与 `missingPolicy` 必须显式给出。`ONLINE_CUT` 只有在 connector 建立来源
一致性 cut 后才能使用 `TOMBSTONE`。`OFFLINE_MANIFEST` 只允许 `NONE`；reference client
对静态 manifest 使用这一安全组合。`EXCLUSIVE_OFFLINE + TOMBSTONE` 是危险的显式选项，
还必须发送 `"confirmExclusiveOffline": true`；这个字段在其他 mode/policy 组合中都会被
拒绝。一个 Collection 和 namespace 同时最多一个 active run。同 `clientRunId` 重放必须
使用相同 lease 和契约；不同 lease 或契约返回 `409`。每个 run mutation 都会重新检查当前
API Key 的 Collection ACL；lease token 不能绕过后续收紧的 ACL。

### `POST /api/v1/rag/document-sync-runs/{runId}/batch-upsert`

发送最多 100 个有界 item；Collection 和 namespace 继承自 run，item 必须包含稳定的
`externalId` 和 opaque `sourceRevision`，并使用已有 TEXT 或 JSON_RECORD 表示。精确重放
幂等；如果 item 在快照边界之后已被更新，返回 `SKIPPED_NEWER_MUTATION`，不会被旧快照覆盖。
失败 item 可用相同 fingerprint 重试。

### `GET /api/v1/rag/document-sync-runs/{runId}/items`

返回当前 run 已持久化的低敏 item 回执，适用于 batch 响应丢失后的恢复、失败项重试和
终态审计。该端点需要 `RAG_READ`，并重新验证 `collectionKey`、`sourceNamespace`、
run binding 与 Collection ACL；不需要也不接受 lease token。

```http
GET /api/v1/rag/document-sync-runs/{runId}/items
    ?collectionKey=customer-42:catalog:v1
    &sourceNamespace=cms-main
    &status=FAILED
    &limit=100
    &cursor=<opaque>
```

`status` 可选，取值为 `APPLIED`、`UNCHANGED`、`SKIPPED_NEWER_MUTATION` 或 `FAILED`。
`limit` 默认为 100，范围为 1–200。`cursor` 是最多 1024 字符、与 run 和 status filter
绑定的不透明 keyset cursor；它不是授权 token，Client 不应解析或记录它。响应始终带
`Cache-Control: no-store`。

```json
{
  "runId": "2e3be660-4c08-4d07-9607-7ccca4c0ae4e",
  "runStatus": "ACTIVE",
  "statusFilter": "FAILED",
  "items": [
    {
      "externalId": "record-42",
      "documentKind": "JSON_RECORD",
      "status": "FAILED",
      "documentId": null,
      "sourceRevision": "opaque-r7",
      "errorCode": "BAD_REQUEST",
      "error": "jsonbPayload is required",
      "seenAt": "2026-08-26T13:55:00Z"
    }
  ],
  "currentSummary": {
    "total": 101,
    "applied": 96,
    "unchanged": 2,
    "skippedNewerMutation": 1,
    "failed": 2
  },
  "limit": 100,
  "hasMore": false,
  "nextCursor": null
}
```

`currentSummary` 是 ledger 中每个唯一 item 的当前状态分布，不受本页或 `status` 过滤影响；
它与 run 响应中的累计处理计数语义不同。回执不返回 item fingerprint、正文、JSONB
payload、metadata、lease/hash、credential 或 provider 信息。`error` 在写入和读取时都会
脱敏并限制为 500 字符。

终态 run 的 cursor 遍历稳定。active run 仍可接收新 item 或更新失败项的 `seenAt`，
因此遍历只提供最终一致观察，可能重复或暂时遗漏；Client 应按 `externalId` 去重，并在
run 进入 `COMPLETED`、`ABORTED` 或 `EXPIRED` 后从无 cursor 起点重新完整扫描。

### `POST /api/v1/rag/document-sync-runs/{runId}/preview-missing`

返回有界的身份摘要、candidate fingerprint、按文档类型统计的数量，以及被更新 mutation
保护的对象数量。`complete` 必须携带 preview token；token 绑定当前 candidate fingerprint。

### `POST /api/v1/rag/document-sync-runs/{runId}/complete`

```json
{
  "previewToken": "preview 返回的 token",
  "confirmMissingCount": 1
}
```

当 `missingPolicy=TOMBSTONE` 时，preview 之后 candidate 数量必须保持不变。绝对数量/百分比
删除阈值用于防止不完整 manifest 造成大面积删除；超过阈值时必须显式提交相同的
`confirmMissingCount`。Reconciliation tombstone 会设置 `enabled=false` 和
`deletionOrigin=RECONCILIATION`，不会伪造 source revision。后续来源 upsert 或显式来源删除
仍走正常外部 CAS 路径。

如果当前 run 仍有状态为 `FAILED` 的 item，`missingPolicy=TOMBSTONE` 的 complete 会返回
`409 SYNC_RUN_INCOMPLETE`，不会执行任何 missing tombstone；client 必须先用相同 fingerprint
重试失败 item，或 abort 该 run。`missingPolicy=NONE` 的 run 可以在保留失败 item 的情况下
完成，因为它不会根据 missing 推断删除。

### `POST /api/v1/rag/document-sync-runs/{runId}/abort`

终止 active run。过期 lease 通过条件更新 fencing，不使用悲观数据库锁。
`GET /{runId}` 和 `GET /` 提供授权后的 run 状态和历史。

## 本地版本恢复

版本恢复默认关闭，通过 `RAG_DOCUMENT_VERSION_RESTORE_ENABLED=true` 开启。它只允许本地文档
和 `snapshotCompleteness=FULL` 的版本；外部文档仍由来源 connector 管理。

### `POST /api/v1/rag/documents/{documentId}/versions/{versionNumber}/restore`

```json
{
  "expectedDocumentRevision": 7,
  "embeddingPolicy": "ASYNC",
  "visibilityMode": "KEEP_CURRENT"
}
```

请求使用当前 document revision 作为 CAS token。恢复成功后创建新的业务 revision 和新的
`RESTORE` 版本，不回拨或删除后续历史。`visibilityMode=SNAPSHOT` 同时恢复快照的 enabled
状态；`KEEP_CURRENT` 保留当前可见性。正文变化的恢复会进入正常的新 generation 派生路径；
只恢复 metadata 时不会调用 embedding provider。

---

## Documents — 文档管理

### `POST /api/v1/rag/documents`

创建文档。使用 `collectionKey` 关联 Collection；deprecated 的 `collectionId` 继续兼容。
同时提供两者时，必须指向同一个活动 Collection。

```json
{
  "title": "Introduction to Spring AI",
  "content": "Spring AI is...",
  "source": "manual",
  "documentType": "text",
  "metadata": {},
  "collectionKey": "customer-42:manual:v3"
}
```

| 字段 | 类型 | 必填 | 说明 |
|-------|------|----------|-------------|
| `title` | string | ✅ | 文档标题 |
| `content` | string | ✅ | 文档正文 |
| `source` | string | | 来源标识 |
| `documentType` | string | | 文档类型 |
| `metadata` | object | | 扩展元数据 |
| `collectionKey` | string | | 推荐的稳定 Collection key |
| `collectionId` | long | | deprecated 数字兼容字段 |

文档详情、列表、版本、Collection-document 及创建响应在保留数字 ID 的同时，会在返回
Collection 身份的位置增加 `collectionKey`。

---

### `GET /api/v1/rag/documents`

分页文档查询。

| 参数 | 类型 | 默认值 | 说明 |
|-----------|------|---------|-------------|
| `offset` | int | 0 | 跳过的文档数；按 `limit` 对齐并回显实际生效值 |
| `limit` | int | 20 | 最多返回的文档数；上限 200 |
| `title` | string | | 可选，按标题过滤 |
| `documentType` | string | | 可选，按文档类型过滤 |
| `processingStatus` | string | | 可选，按处理状态过滤 |
| `enabled` | boolean | | 可选，按启用状态过滤 |
| `collectionId` | long | | 已废弃的 Collection 数字 ID 过滤 |
| `collectionKey` | string | | 推荐的稳定 Collection key 过滤 |
| `createdAfter` | timestamp | | `createdAt` 下界 |
| `createdBefore` | timestamp | | `createdAt` 上界 |

---

### `GET /api/v1/rag/documents/{id}`

按内部 ID 返回正文、metadata、`documentRevision` 和 lifecycle。`lifecycle.searchability`
为 `READY`、`KEYWORD_ONLY`、`INDEXING`、`FAILED`、`NOT_REQUESTED` 或 `DISABLED`。
请分别检查 `localIndexStatus` 和 `embeddingStatus`；`embeddingFresh=false` 不等于
关键词检索不可用。受限 Key 若不拥有该文档所属 Collection，返回与“文档不存在”相同的
`404`（不是 `403` 或 `200`），避免通过状态码探测其他 Collection 的 `documentId`。

**兼容性**：受限调用方原先可能收到 `403`；现在必须把 `404` 视为“不存在或不可见”。
不受限调用方与未启用认证的部署行为不变。见 [接口兼容门禁](api-compatibility-zh-CN.md#已显式接受的语义变更)。

---

### `GET /api/v1/rag/documents/{id}/chunks/preview`

当前文档快照的只读分块预览，复用生产分块入口；不会写索引、调用 Embedding 或 LLM。
需要 `RAG_READ` 和该文档所在 Collection 的访问权限。参数 `offset` 默认0且非负，
`limit` 默认20，范围1–100。输入超过 `rag.chunk.preview-max-chars` 返回400。

响应含 `documentId`、`documentRevision`、`documentKind`、`profile`、`chunkerVersion`、
`totalChunks`、`offset`、`limit`、`hasMore`、`diagnostics` 与当前页 `chunks`。
每块含 `index/text/startPos/endPos/kind/titlePath/generatedChars`；原文范围采用 UTF-16
`[startPos,endPos)`，生成的标题/表头不属于原文区间。kind 为 TEXT/CODE/FORMULA/TABLE，
兼容策略为 LEGACY，结构化记录为 JSON_RECORD。

diagnostics 提供 `valid/originalChars/coveredNonWhitespaceChars/minPayloadChars/maxPayloadChars/`
`generatedChars/overlapChars/warnings/violations`；覆盖排除生成上下文和 overlap 的重复。
legacy 仅报告问题，不提供 v3 的严格保证；JSON_RECORD 的 `single-record` 不套用文本尺寸上限。
预览标识当前正文 revision，不代表已持久化索引；修改正文或 Profile 后须重新获取预览。
默认v3；自动迁移期间旧文档显示实际仍服务的Profile/version，成功切换后显示新版本。

错误：404不存在、403无权限；400的稳定code包括 `CHUNK_PREVIEW_INVALID_PAGE`、
`CHUNK_PREVIEW_INPUT_LIMIT`、`CHUNK_INPUT_LIMIT`、`CHUNK_COUNT_LIMIT`、
`CHUNK_ATOMIC_BLOCK_TOO_LARGE`、`CHUNK_VALIDATION_FAILED`。错误摘要不包含文档正文。
Profile启用与重索引/回滚边界见[分块配置](configuration-zh-CN.md#文档分块配置)。

---

### `PATCH /api/v1/rag/documents/{id}`

只用于本地管理文档的 presence-aware merge patch。必须发送
`expectedDocumentRevision`；可修改 `title`、`content`、`source`、`metadata` 和
`collectionKey`。未知字段或没有任何可变字段返回 `400`。

```json
{
  "expectedDocumentRevision": 3,
  "content": "更新后的正文",
  "embeddingPolicy": "ASYNC"
}
```

正文变化会在同一事务中增加 revision、记录完整快照、使旧派生结果 stale 并排队新任务。
只改标题、来源、metadata 或 Collection 不会调用 embedding provider。
显式 `expectedDocumentRevision` 已过期时返回 `409 DOCUMENT_REVISION_CONFLICT`；两个请求
同时通过前置校验、但在提交阶段发生乐观锁竞争时返回 `409 CONCURRENT_MODIFICATION`。
客户端对两者都应重新读取文档及最新 revision 后再决定是否重试，不能自动覆盖。

### `POST /api/v1/rag/documents/{id}/disable`

请求体为 `{"expectedDocumentRevision":4}`。禁用立即使文档退出全部检索并取消活动任务，
但保留正文、版本和派生数据以便恢复。

### `POST /api/v1/rag/documents/{id}/restore`

请求体包含 `expectedDocumentRevision` 和可选 `embeddingPolicy`。如果当前正文的派生结果
仍 fresh，恢复后直接 `READY`；否则按策略重建。

---

### `DELETE /api/v1/rag/documents/{id}`

本地文档永久删除。必须使用 query parameter
`expectedDocumentRevision`，并级联清理版本、状态和任务。外部托管文档必须通过来源
tombstone 端点操作，不能使用本地 PATCH/disable/restore/permanent-delete。

---

### `GET /api/v1/rag/documents/stats`

获取文档统计（总数、已向量化数等）。

---

### `POST /api/v1/rag/documents/{id}/embed`

为指定文档生成 embedding 向量。

上游故障时仍返回 `200`，但响应体 `status=FAILED`，并带 `failureClass`、`failureDetails`
（`origin`/`reason`/`retryable`/`retryAfterMs`/`upstreamStatus`/`upstreamMessage`）与 `retryable`；同时回写
`X-RAG-Failure-Class` 头。提交阶段遇到版本或 Collection 并发冲突返回 `409 CONFLICT`，
不会返回堆栈型 500。旧向量保持不变。

---

## Embedding Jobs — 持久化重嵌入任务

持久化、可取消和可重试的 embedding/reindex worker 默认开启，因为正文 mutation 的
`SYNC`/`ASYNC` 都依赖持久化任务。显式关闭后，正文 mutation 无法调度并返回
`503 EMBEDDING_JOBS_DISABLED`；读请求和不影响派生输入的更新仍可用。

### `POST /api/v1/rag/embedding-jobs`

按显式 document IDs 或 Collection scope 创建任务，两者必须二选一。成功返回
`202 Accepted`。同一 document/Profile/content hash 的活动任务会合并，并在 item 上
返回 `coalesced=true`。

```json
{
  "collectionScopeMode": "SELECTED_COLLECTIONS",
  "collectionKeys": ["customer-42:manual:v3"],
  "force": false,
  "maxAttempts": 3
}
```

Collection scope 最多展开 1000 个 enabled 文档；也可改为
`{"documentIds":[1,2,3],"force":true}`。所有目标都执行 API Key Collection ACL。

### 查询与控制

| 端点 | 说明 |
|------|------|
| `GET /api/v1/rag/embedding-jobs/{id}` | 获取一个授权可见的任务 |
| `GET /api/v1/rag/embedding-jobs?batchId=&status=&collectionKey=&page=0&size=50` | 分页过滤任务；先按 Collection ACL 过滤再 LIMIT |
| `GET /api/v1/rag/collections/embedding-readiness?collectionKey=` | Collection 就绪分类：fresh/queued/running/failed/stale，互斥计数 |
| `POST /api/v1/rag/embedding-jobs/{id}/cancel` | 请求取消 |
| `POST /api/v1/rag/embedding-jobs/{id}/retry?maxAttempts=4` | 重试 `FAILED`、`STALE` 或 `CANCELLED` 任务 |

状态为 `QUEUED`、`RUNNING`、`SUCCEEDED`、`FAILED`、`CANCELLED`、`STALE`。任务表不复制
文档正文，只记录 document/Profile/content hash/version、lease、重试和终态信息。

## 文档处理运行账本

Processing Run 是一次文档派生请求的可授权历史记录，固定包含
`PARSING → CHUNKING → EMBEDDING → INDEXING → FINALIZING` 五个 stage。它是
Embedding Job 的解释层，不替换 Job 的 lease、generation、自动重试或提交 fencing。
创建和重试入口仍是既有 embedding/job、文档 mutation、PDF-to-RAG 和外部同步调用；本批不新增
重复的公开 create API，也不为直接同步/SSE 调用强制创建 Run。

| 端点 | 语义 |
|------|------|
| `GET /api/v1/rag/document-processing-runs/{runId}` | 获取完整 Run 与五阶段时间线；不可见资源统一按 not found 处理 |
| `GET /api/v1/rag/document-processing-runs?documentId=&collectionKey=&status=&deadLettered=&page=0&size=50` | 按文档、Collection ACL、状态和死信筛选；`size` 限制 1–200，按 `createdAt DESC, runId DESC` 稳定分页 |
| `POST /api/v1/rag/document-processing-runs/{runId}/cancel` | queued 任务立即取消；running 任务记录取消请求，由 worker 在安全边界收尾；重复调用幂等 |
| `POST /api/v1/rag/document-processing-runs/{runId}/retry?maxAttempts=4` | 对 `FAILED`、`DEAD_LETTERED`、`CANCELLED`、可重试 `STALE` 创建新 Run/Job；合流时返回 `coalesced=true` |

Run 状态为 `QUEUED`、`RUNNING`、`COMPLETED`、`FAILED`、`CANCELLED`、`STALE`、
`DEAD_LETTERED`；stage 状态为 `PENDING`、`RUNNING`、`SUCCEEDED`、`FAILED`、
`SKIPPED`、`CANCELLED`、`STALE`。手动 retry 不复活旧 Run，而是用 `supersedesRunId` 保留历史。
`DocumentLifecycleResponse.processing` 提供当前文档的轻量摘要，包括 `runId`、状态、活动 stage、
执行次数、retryable、死信标记和短错误；禁用文档返回 `processing=null`。

新账本受 `rag.document-processing.enabled` 控制，关闭时这些新接口返回
`503 EMBEDDING_JOBS_DISABLED`，旧 Embedding Job API 仍可用。接口只返回 hash、计数、机器码和
最多 500 字符的脱敏错误，不返回正文、chunk、向量、lease owner/token 或 provider secret。

## Collection 派生完整性与受控修复

`GET /api/v1/rag/collections/derivation-readiness?collectionKey=` 返回活动 Profile 下的集合级
互斥摘要：`READY`、`KEYWORD_ONLY`、`INDEXING`、`NOT_REQUESTED`、
`LOCAL_UNAVAILABLE` 和 `CORRUPT`。分类会核对当前 local generation 的连续 chunk、hash、
chunker、文本/位置，以及向量与 local chunk 的一一对应和固定维度；旧
`embedding-readiness` 也复用相同物理真相源，不再只凭 state 和行数判定 fresh。

`GET /api/v1/rag/collections/derivation-readiness/documents` 接受 `collectionKey`、可选
`bucket`、`page` 和 `size`。`size` 限制为 1–100；响应不包含正文、metadata、JSON payload、
chunk 文本或向量，只返回受控状态、计数、最多 500 字符错误和推荐动作。

有副作用的修复默认关闭，通过 `RAG_DOCUMENT_DERIVATION_REPAIR_ENABLED=true` 开启：

| 端点 | 语义 |
|------|------|
| `POST /api/v1/rag/collections/derivation-repairs/preview` | 按 bucket/vector condition 生成最多 100 项的稳定计划；明文 token 只在本响应返回，数据库仅保存 hash |
| `POST /api/v1/rag/collections/derivation-repairs/apply` | 校验 `repairId + Collection + token + fingerprint + owner + ACL` 后执行；local 重建与 vector 排队使用独立短事务 |
| `GET /api/v1/rag/collections/derivation-repairs/{repairId}` | 中断或重启后读取持久化逐项结果和 embedding job ID；每次重新校验 owner 与 Collection ACL |

preview 默认 15 分钟内开始 apply，单个 operation 最长 1 小时，终态保留 24 小时。apply
不会同步循环调用 provider；它复用正式 local chunk 路径，并只把需要的 vector 工作持久化
入队。文档 revision/hash/Collection/可见性在 preview 后变化时该项返回
`SKIPPED_CHANGED`，不会对新状态执行旧计划。

---

---

### `POST /api/v1/rag/documents/batch`

批量创建文档。顶层 `collectionKey` 是所有 item 的默认 Collection；item 也可提供自己的
key。item 级身份覆盖默认值，但仍执行 ID/key 一致性和 ACL 校验。`embed=true` 表示在同一
请求中完成 embedding。可选 `embeddingPolicy` 覆盖 `embed`：`SYNC` / `ASYNC` /
`SKIP`。`ASYNC` 在同一事务入队并返回 `embeddingJobId`。

```json
{
  "collectionKey": "customer-42:manual:v3",
  "embed": true,
  "force": false,
  "documents": [
    { "title": "doc1", "content": "content 1" },
    {
      "title": "doc2",
      "content": "content 2",
      "collectionKey": "customer-42:faq:v1"
    }
  ]
}
```

顶层和 item 的 deprecated `collectionId` 字段继续兼容。
`POST /documents/batch/create-and-embed` 已 deprecated；请使用本端点并设置
`embed=true`。

---

### `DELETE /api/v1/rag/documents/batch`

批量删除文档。

```json
{
  "documentIds": [1, 2, 3]
}
```

---

### `POST /api/v1/rag/documents/batch/embed`

批量向量化文档（文档必须已存在）。

```json
{
  "documentIds": [1, 2, 3]
}
```

---

### `POST /api/v1/rag/documents/batch/embed/stream`

以 SSE 流式批量向量化文档，并实时推送进度事件。

**SSE 事件：**
- `progress` — `BatchEmbedProgressEvent`，含当前文档下标、文档总数、阶段（PREPARING/CHUNKING/EMBEDDING/STORING/COMPLETED/FAILED）、成功/命中缓存/失败计数
- `done` — 结束确认，含总数与状态
- `error` — 错误详情（校验失败时）

**请求体：**
```json
{
  "ids": [1, 2, 3]
}
```

**SSE progress 事件示例：**
```json
{
  "currentDocIndex": 2,
  "totalDocs": 10,
  "currentDocId": 42,
  "phase": "EMBEDDING",
  "current": 5,
  "total": 10,
  "message": "Document 3/10: Generating embedding for chunk 5/10",
  "successCount": 1,
  "failedCount": 0,
  "cachedCount": 1
}
```

---

### `POST /api/v1/rag/documents/upload`

一步完成文本文件上传与向量化。适合前端直接提交文件。

**Content-Type:** `multipart/form-data`

| 参数 | 类型 | 必填 | 说明 |
|-----------|------|----------|-------------|
| `files` | MultipartFile[] | ✅ | 文件列表（最多 100 个） |
| `collectionKey` | string | 否 | 推荐的目标 Collection key |
| `collectionId` | long | 否 | deprecated 数字 Collection ID |
| `force` | boolean | 否 | `true` = 强制重新向量化 |

**支持的文件类型：** txt / md / json / xml / html / csv / log

**响应：**

```json
{
  "processed": 10,
  "success": 10,
  "failed": 0,
  "results": [
    {
      "filename": "Product Manual.txt",
      "documentId": 1,
      "title": "Product Manual",
      "embedded": true,
      "chunks": 5,
      "error": null
    }
  ]
}
```

---

<a id="pdf-与文件产物-api"></a>

### PDF 与文件产物 API

`POST /api/v1/rag/files/pdf` 转换一个 PDF，并把原始文件、`default.md` 和提取资源保存到
`fs_files` 中新的 UUID 路径下。它不会创建可检索的 RAG 文档。历史兼容表单字段
`collection` 当前会被忽略，也不是 RAG `collectionKey`。

`GET /api/v1/rag/files/tree?path=...` 返回直接文件和合成目录。每个条目包含：

| 字段 | 类型 | 说明 |
|------|------|------|
| `name` | string | 最后一个路径段 |
| `path` | string | 完整虚拟路径 |
| `type` | string | `file` 或 `directory` |
| `mimeType` | string/null | 文件 MIME 类型；目录为 null |
| `size` | long | 文件字节数；目录为 0 |
| `createdAt` | timestamp/null | 文件存储时间；目录取其后代文件中的最新时间 |

`POST /api/v1/rag/files/{uuid}/embed` 读取 `{uuid}/default.md`，按稳定来源
`pdf-import:{uuid}/default.md` 创建或复用 RAG 文档，并触发 embedding。相同 UUID/source
重复调用会复用同一逻辑文档；不同 UUID 即使转换内容相同也创建不同文档。内容哈希继续用于
判断 embedding 新鲜度，不再承担 PDF 文件身份。`POST /api/v1/rag/files/pdf-to-rag`
合并导入和注册到 RAG。

数据层关系和 WebUI 行为见
[文件管理、PDF 导入与 RAG 联动](file-management-and-pdf-rag-zh-CN.md)。

#### PDF-to-RAG Collection 范围

以下 multipart 端点推荐使用 `collectionKey`，同时兼容 deprecated 的 `collectionId`：

- `POST /api/v1/rag/files/pdf-to-rag`
- `POST /api/v1/rag/files/{uuid}/embed`

`/pdf-to-rag` 的 `embed=false` 立即返回 JSON；`embed=true` 或省略 `embed` 时返回 SSE
进度流。`/{uuid}/embed` 的 `embed=sync` 返回 JSON，`embed=sse` 或省略时返回 SSE。
同时提供两个 Collection 标识时，两者必须一致。

`POST /api/v1/rag/files/pdf` 的历史兼容 `collection` 参数与此无关，且当前会被忽略；
导入始终使用 UUID 目录。它不是 RAG Collection 身份。

---

### `GET /api/v1/rag/documents/{id}/versions`

获取文档版本历史（`content_hash` 变化时自动记录，最新在前）。

| 参数 | 类型 | 默认值 | 说明 |
|-----------|------|---------|-------------|
| `page` | int | 0 | 页码 |
| `size` | int | 20 | 每页条数 |

**响应：**

```json
{
  "documentId": 1,
  "totalVersions": 5,
  "page": 0,
  "size": 20,
  "versions": [
    {
      "versionNumber": 5,
      "contentHash": "a1b2c3...",
      "title": "Introduction to Spring AI",
      "size": 2048,
      "changeType": "CONTENT_CHANGED",
      "createdAt": "2026-04-03T00:30:00Z"
    }
  ]
}
```

---

### `GET /api/v1/rag/documents/{id}/versions/{versionNumber}`

获取文档的指定版本（含内容快照）。

**响应：**

```json
{
  "versionNumber": 3,
  "contentHash": "d4e5f6...",
  "title": "Introduction to Spring AI",
  "content": "Full content of version 3...",
  "size": 1024,
  "changeType": "INITIAL",
  "createdAt": "2026-04-02T10:00:00Z"
}
```

---

## Collections — 知识库管理

### `POST /api/v1/rag/collections`

创建 Collection。`collectionKey` 必填并遵循前述身份契约。重复 key 返回 `409`，
软删除 Collection 保留的 key 也视为重复。

```json
{
  "collectionKey": "medical-knowledge-base",
  "name": "Medical Knowledge Base",
  "description": "Medical domain document collection",
  "embeddingModel": "BAAI/bge-m3",
  "dimensions": 1024,
  "enabled": true,
  "metadata": {}
}
```

响应同时包含内部 `id` 和外部 `collectionKey`。

自动化 provisioning 应为一个逻辑创建命令生成一个 `Idempotency-Key`，并在超时、响应
丢失、进程重启或切换到另一服务实例重试时复用同一个 key：

```http
POST /api/v1/rag/collections
Idempotency-Key: collection-create-20260826-0001
```

- 不带 header 的请求保持旧合同，成功返回 `200`。
- keyed 首次创建返回 `201`。
- 同一认证 owner 的精确 replay 返回 `200` 和
  `X-RAG-Idempotent-Replay: true`。
- 同 owner/key 携带不同有效创建语义时返回
  `409 IDEMPOTENCY_KEY_REUSED`。
- 非法 header 返回 `400 IDEMPOTENCY_KEY_INVALID`。
- keyed provisioning 被关闭或账本不可置信时 fail closed 返回 `503`，绝不退化为
  无幂等创建。

replay 返回 operation 绑定 Collection 的当前状态和当前文档数，因此会反映后续 update；
软删除后返回 `deleted=true`，但不会恢复或重建 Collection。replay 也不会重复写
Collection 创建审计。key 按服务端派生的 provisioning owner 隔离；数据库只保存 key
hash 和规范化请求 fingerprint，不保存原始 key 或请求体。

---

### `GET /api/v1/rag/collections`

分页 Collection 查询。

| 参数 | 类型 | 默认值 | 说明 |
|-----------|------|---------|-------------|
| `offset` | int | 0 | 跳过的 Collection 数；按 `limit` 对齐并回显实际生效值 |
| `limit` | int | 20 | 最多返回的 Collection 数；上限 200 |
| `name` | string | | 可选，按 Collection 名称过滤 |
| `query` | string | | 对名称或原样存储 key 执行不区分大小写的子串匹配 |
| `enabled` | boolean | | 可选，按启用状态过滤 |

受限 API Key 只能看到允许范围内的 Collection。

---

### By-Key 生命周期路由

以下为推荐的生命周期端点。`collectionKey` 位于 query parameter，必须进行 URL 编码：

- `GET /api/v1/rag/collections/by-key?collectionKey=...`
- `PUT /api/v1/rag/collections/by-key?collectionKey=...`
- `DELETE /api/v1/rag/collections/by-key?collectionKey=...`
- `POST /api/v1/rag/collections/by-key/restore?collectionKey=...`
- `GET /api/v1/rag/collections/by-key/documents?collectionKey=...`
- `POST /api/v1/rag/collections/by-key/documents?collectionKey=...`
- `GET /api/v1/rag/collections/by-key/export?collectionKey=...`

更新请求体只包含可变字段：`name`、`description`、`embeddingModel`、`dimensions`、
`enabled` 和 `metadata`。更新请求体出现 `collectionKey` 时返回 `400`，不支持重命名。

删除为软删除，并解除普通旧文档关联，但不会删除文档或 embedding。若 Collection 中
存在非空 `externalId` 的外部托管文档，则返回 `409`，因为解绑会破坏
`collectionKey + sourceNamespace + externalId` 稳定身份。需要永久删除整个 Collection
内容时，使用下方受保护的 preview/apply；不要用普通软删除模拟 purge。key 仍保持占用；
恢复沿用原 key，且不会自动恢复普通旧文档关联。

---

### 受保护的 Collection 清理与退役

该能力默认关闭。先读取
`GET /api/v1/rag/integration-capabilities`，只有
`features.optional.collectionPurge=true` 时才显示或调用。允许的身份是 environment root
或数据库 `ADMIN`；auth-disabled 模式还必须显式开启本地开发开关，且 Servlet 直接来源
必须是 loopback。该判断不信任 `Forwarded` 或 `X-Forwarded-For`。

先创建短期预览：

```http
POST /api/v1/rag/collections/by-key/purge/preview?collectionKey=customer-42%3Amanual%3Av3
```

响应不包含正文，但会返回待删除的文档、embedding、version、关键词派生、feedback、
审计和受影响 Chat 会话计数，以及一次性 `confirmationToken`、`fingerprint`、
Collection version、Chat commit fence version 和两个过期时间。调用方不得记录或持久化
明文 token。

确认实时计划未变化后提交：

```json
{
  "collectionKey": "customer-42:manual:v3",
  "previewId": "33333333-3333-4333-8333-333333333333",
  "confirmationToken": "returned-only-by-preview",
  "fingerprint": "sha256",
  "expectedCollectionVersion": 7,
  "expectedChatCommitFenceVersion": 12
}
```

```http
POST /api/v1/rag/collections/by-key/purge
```

apply 在一个事务中重新校验 owner、token、fingerprint、版本、活动 Sync Run/repair、
有效 Chat lease 和完整引用索引。计划改变、存在活动写入或超过配置上限时返回 `409`，
不会部分删除。成功结果为 `status=RETIRED`，并返回删除文档数、`deletedAt`、`purgedAt`
和最终 Collection version。结果保留窗口内精确重试同一 preview 会返回相同最小结果；
窗口外返回稳定的 preview unavailable/expired 冲突。

清理会物理删除 Collection 下全部本地、外部和 JSON 文档，以及它们的 embedding、任务、
版本、关键词分块和派生状态。引用目标文档的 feedback 会整体删除；曾引用目标文档的持久化
Chat 会话会按 owner/session 整体删除 history、Spring AI memory、summary 和 turn replay，
避免保留回答或工具结果中的正文摘录。精确归属的 Document/Collection 内容审计也会删除。

Collection 行保留为最小退役 tombstone：ID、永久 `collectionKey`、技术 embedding profile、
版本和时间保留，name 固定化，description/metadata 清空。key 永久不能复用；这不是稳定
标识匿名化。`fs_files` 属于独立文件子系统，没有可靠 Collection 外键，因此不会根据文件名
或路径猜测并删除。退役后 restore、写入、显式检索/Chat、导出和 clone 返回
`409 COLLECTION_ALREADY_RETIRED`；未显式指定 Collection 的检索只排除退役 tombstone。

主要错误：

- `403 COLLECTION_PURGE_FORBIDDEN`
- `409 COLLECTION_PURGE_CONFLICT`
- `409 COLLECTION_PURGE_PREVIEW_EXPIRED`
- `409 COLLECTION_PURGE_CONFIRMATION_INVALID`
- `409 COLLECTION_ALREADY_RETIRED`
- `503 COLLECTION_PURGE_DISABLED`

#### 大集合异步清理

同步 preview/apply 路径和既有 `200` 响应保持不变。大集合使用单独的有界扫描与持久化
Operation：

```http
POST /api/v1/rag/collections/by-key/purge/async/preview?collectionKey=customer-42%3Amanual%3Av3
POST /api/v1/rag/collections/by-key/purge/async
```

异步 preview 仍是同步 HTTP 请求；默认最多扫描 1,000,000 个文档、10,000,000 条派生/引用行，
默认 deadline 为 60 秒、单条 SQL timeout 为 10 秒。它只流式计数和计算 fingerprint，不把全部
目标 ID 装入 JVM，也不会在部分扫描后签发 token。超限返回 `422
COLLECTION_PURGE_ASYNC_PREVIEW_LIMIT_EXCEEDED`；全局/owner admission 满载返回 `429` 和
`Retry-After`；扫描超过 deadline 返回 `503 COLLECTION_PURGE_PREVIEW_TIMEOUT` 和
`Retry-After`。调用方须将该 endpoint 的 read/request timeout 设为实际配置的 preview deadline
加至少 15 秒；默认配置示例使用 150 秒，不要提高其他请求的全局 timeout。

Apply 使用与同步 API 相同的请求 JSON，额外要求单一 `Idempotency-Key` 请求头。对同一个逻辑
请求重试必须复用同一 key；同 key 搭配不同请求返回 `409 IDEMPOTENCY_KEY_REUSED`。受理返回
`202`、`Location`、`Retry-After` 和 `LongRunningOperationResponse`：

```http
POST /api/v1/rag/collections/by-key/purge/async
Idempotency-Key: 4c695a13-8f0a-4e0c-92e0-ff2a59c26c43
```

```json
{
  "operationId": "33333333-3333-4333-8333-333333333333",
  "operationKind": "COLLECTION_PURGE",
  "status": "QUEUED",
  "statusUrl": "/api/v1/rag/operations/33333333-3333-4333-8333-333333333333",
  "resultUrl": "/api/v1/rag/operations/33333333-3333-4333-8333-333333333333/result"
}
```

通过 receipt 的 `statusUrl` 轮询，通过 `resultUrl` 读取完成结果；也可调用
`POST /api/v1/rag/operations/{operationId}/cancel`。只允许在 destructive Collection fence
提交前取消；fence 后操作会继续恢复执行。旧同步 apply 收到异步 preview 时返回稳定的
`409 COLLECTION_PURGE_ASYNC_PREVIEW_REQUIRES_ASYNC_APPLY`，不会误入同步删除事务。
owner 隔离、确认 token、权限与 Collection 版本检查对异步路径同样生效。

Python/Node 最小客户端示例位于 `examples/client-sdk/python/collection_purge_async.py` 和
`examples/client-sdk/node/collection-purge-async.mjs`。示例为异步 preview 单独设置 150 秒超时，
其他请求使用较短 timeout；不要打印或持久化明文 `confirmationToken`。

---

### `POST /api/v1/rag/collections/clone`

使用稳定的源 key 和目标 key 克隆 Collection：

```json
{
  "sourceCollectionKey": "customer-42:manual:v3",
  "collectionKey": "customer-42:manual:v4"
}
```

目标 key 必填且必须未被占用。文档以待处理状态复制，embedding 不会复制。受限 API Key
不能创建、导入或克隆 Collection。

---

### Collection 文档

列出文档：

```http
GET /api/v1/rag/collections/by-key/documents?collectionKey=customer-42%3Amanual%3Av3
```

把一个已有文档关联到 Collection：

```json
{
  "documentId": 1,
  "expectedDocumentRevision": 3
}
```

请求地址：

```http
POST /api/v1/rag/collections/by-key/documents?collectionKey=customer-42%3Amanual%3Av3
```

`rag_documents.collection_id` 是单值外键，因此该操作对已经属于其他 Collection 的普通
文档表现为重关联/迁移，不需要重新嵌入。调用方必须同时有原文档和目标 Collection 的访问
权。`expectedDocumentRevision` 必填且必须等于文档当前公开 revision；过期写入返回 `409`。
`externalId` 非空的外部托管文档会返回 `409`；此类文档必须继续通过稳定的
`collectionKey + sourceNamespace + externalId` 同步，不能用兼容关联接口改变身份命名空间。

---

### Collection 导出与导入

导出地址：

```http
GET /api/v1/rag/collections/by-key/export?collectionKey=customer-42%3Amanual%3Av3
```

**响应：**

```json
{
  "collectionKey": "customer-42:manual:v3",
  "name": "Medical Knowledge Base",
  "description": "Medical domain document collection",
  "embeddingModel": "BAAI/bge-m3",
  "dimensions": 1024,
  "enabled": true,
  "metadata": {},
  "documents": [
    {
      "title": "doc1",
      "content": "...",
      "source": "manual",
      "documentType": "text",
      "metadata": {},
      "size": 1024
    }
  ],
  "exportedAt": "2026-04-03T00:00:00Z",
  "documentCount": 10
}
```

导出是**流式响应**：服务端按 `(collection_id, id)` 游标每 200 条分批读取并边写边发，
内存占用不随 `documents` 行数线性增长。响应结构与上例一致，客户端无需改动。
辅助响应头：

| Header | 含义 |
|--------|------|
| `X-Rag-Export-Batch-Size` | 固定 `200` |
| `X-Rag-Export-Documents` | 流开始前统计的文档数（快照） |
| `X-Rag-Export-Planned-Batches` | `ceil(documentCount / 200)` |

`documentCount` 与 `X-Rag-Export-Documents` 都是开始时刻的快照；导出期间并发删除
文档时，实际写出的 `documents` 可能略少，但响应始终是完整合法的 JSON。

---

### `POST /api/v1/rag/collections/import`

从导出的 JSON 数据创建新 Collection 并导入文档。`collectionKey` 必填。导出结果保留
源 key，而 key 全局唯一，因此作为第二个 Collection 导入前必须修改 key。

**请求体：** 使用 `/export` 返回的 JSON，并设置目标 `collectionKey`。

**响应：**

```json
{
  "id": 5,
  "collectionKey": "customer-42:manual:import-2026-08",
  "name": "Medical Knowledge Base",
  "importedDocuments": 10,
  "documentCount": 10
}
```

导入是**内容级重建**，不是数据库级恢复：

- 导出 JSON 只含 Collection 元数据与文档正文/元数据/来源标识，**不含 chunk 文本和
  embedding 向量**；导入按 `EmbeddingPolicy.SKIP` 写入文档，不会自动分块或向量化。
- 需要等价检索结果时，导入后显式调用
  `POST /api/v1/rag/documents/embed-vector-reembed?embeddingPolicy=SYNC` 完成分块与重嵌入。
  同一 embedding 模型和确定性向量下，同一 query 的 top-k、分数可与源 Collection 对齐；
  验收脚本 `scripts/verify-collection-export-roundtrip-e2e.py` 逐项比对文档数、chunk
  指纹、向量维度与检索结果。
- 外部身份 `(sourceNamespace, externalId)` 全局唯一。在**同一个库**里重建时，必须把导入
  文档的 `sourceNamespace` 改成新值（脚本用 `roundtrip-copy`），否则导入会命中源文档并
  更新/迁移它，得不到独立副本；跨库重建可保留原 namespace。
- 因此 `/export` 是数据导出/迁移入口，**不是可恢复备份**。灾难恢复（含 chunk、向量、
  审计、权限）走 [`scripts/rag-backup.py`](backup-restore-zh-CN.md)。

---

### Deprecated 数字 Collection 路由

以下兼容路由继续可用，但在 OpenAPI 中标记为 deprecated：

- `GET`、`PUT`、`DELETE /api/v1/rag/collections/{id}`
- `POST /api/v1/rag/collections/{id}/restore`
- `POST /api/v1/rag/collections/{id}/clone?collectionKey=...`
- `GET /api/v1/rag/collections/{id}/documents`
- `POST /api/v1/rag/collections/{id}/documents`
- `GET /api/v1/rag/collections/{id}/export`

这些路由与推荐路由使用相同的 ACL、不可变、软删除和目标 key 规则。`GET /{id}`
对受限 Key 的不可见 ID 返回 `404`（与不存在 ID 一致），用于阻断数字 ID 枚举。
受限调用方原先可能收到 `403`，现在必须把 `404` 视为“不存在或不可见”；不受限
调用方与未启用认证的部署行为不变。

---

## Evaluation — 检索评估

### `POST /api/v1/rag/evaluation/evaluate`

执行单条检索评估。

---

### `POST /api/v1/rag/evaluation/batch`

执行批量评估。

---

### `GET /api/v1/rag/evaluation/metrics/calculate`

计算检索指标（Precision、Recall、MRR 等）。

---

### `GET /api/v1/rag/evaluation/report`

获取评估报告。

---

### `GET /api/v1/rag/evaluation/history`

获取评估历史。

---

### `GET /api/v1/rag/evaluation/metrics/aggregated`

获取聚合指标。

---

### `POST /api/v1/rag/evaluation/feedback`

提交用户反馈。

```json
{
  "query": "What is RAG?",
  "feedbackType": "helpful",
  "comment": "Accurate answer",
  "rating": 5
}
```

---

### `GET /api/v1/rag/evaluation/feedback/stats`

获取反馈统计。

---

### `GET /api/v1/rag/evaluation/feedback/history`

获取反馈历史。

---

### `GET /api/v1/rag/evaluation/feedback/type/{feedbackType}`

按类型查询反馈。

---

## 受管质量套件

默认可用；设置 `RAG_EVALUATION_MANAGED_SUITES_ENABLED=false` 可关闭。关闭时返回
`503 EVALUATION_SUITES_DISABLED`。suite version 一经创建不可变；相关文档必须使用
`collectionKey + sourceNamespace + externalId`，不得使用内部文档 ID 作为长期基准。
省略 `sourceNamespace` 时兼容为 `default`。

| 端点 | 说明 |
|------|------|
| `POST /api/v1/rag/evaluation/suites` | 创建套件 |
| `GET /api/v1/rag/evaluation/suites` | 列出当前 principal 的套件 |
| `GET /api/v1/rag/evaluation/suites/{suiteKey}` | 查询当前 principal 拥有的单个套件 |
| `POST /api/v1/rag/evaluation/suites/{suiteKey}/versions` | 导入不可变 version |
| `POST /api/v1/rag/evaluation/runs` | 创建 PENDING run |
| `GET /api/v1/rag/evaluation/runs/{runId}` | 查询 run 与 case 结果 |
| `GET /api/v1/rag/evaluation/runs/compare` | 比较同一 version 的两次 run |
| `POST /api/v1/rag/evaluation/semantic` | 可选 Spring AI FactChecking/Relevancy 适配；不可用时 `DISABLED` |
| `POST /api/v1/rag/evaluation/semantic/batch` | 同一适配器的有界批量接口 |

citation 校验检查请求级 `[cN]` 与兼容 `[SN]` token。compare 在 embedding profile、代码修订或语料快照
不同时标记 `environmentDrift`，不把漂移报告成质量提升。

用例定义按 version 不可变保存。旧用例省略 `task` 时保持 `RETRIEVAL`，因此已有请求和 suite
定义无需迁移；答案级用例可以增量添加 `task: "KNOWLEDGE_QA"`、`requiredFacts`、
`forbiddenFacts`、`evidenceExpectation` 和可选 `judge` 字段，`scope` 与外部身份字段不变。
其中 `evidenceExpectation` 支持 `SUFFICIENT` 与 `INSUFFICIENT`，后者允许 `relevant` 为空。

`KNOWLEDGE_QA` 只在主动创建 Evaluation Run 时调用真实 `KNOWLEDGE` Chat。来源覆盖、必要/禁止
事实、证据不足声明和 citation 合法性组成确定性 hard gate；judge 的状态、模型、分数和错误
只作为辅助 metrics，不能单独宣布通过。case metrics 还记录 `retrievalExecuted`、延迟、usage
和失败原因；compare 对同一 version 的两次 run 返回数字指标 delta。返回结构采用增量扩展，
不删除或改名既有字段。

QA case metrics增量提供 `actualModel`（provider报告型号；缺失时采用配置型号）、`modelRef`（路由别名）、
`modelAttribution`（`PROVIDER_RESPONSE` / `CONFIGURED_DEFAULT` / `UNKNOWN`）、`modelDefaults`（非敏感采样/长度配置默认值）与 `evidenceAssessment`（包括安全回答是否应用），
同样提供`modelSafetyRefusal`布尔值，不包含答案正文。模型或完整配置是否一致由多轮质量门禁进一步检查；既有compare的
`environmentDrift`仍只承诺代码、embedding profile和语料快照范围。见[质量验收](quality-production-acceptance-zh-CN.md)。

---

## A/B Tests — 实验管理

### `GET /api/v1/rag/ab/experiments`

分页列出**全部状态**的实验，按创建时间倒序。查询参数 `page`（默认 0）与 `size`
（默认 20，上限 200）。返回分页信封
`{ items, page, size, totalElements, totalPages }`。

Batch 932 新增。此前 WebUI 的实验列表页调的就是这条路径，而**服务端没有任何处理器**，
于是整页对真实服务器全是 404。信封而不是裸数组，是因为数组说不出"这一页之外还有
多少个实验"——而停在页大小上的列表读起来就像"就这些"。

刻意**不是** `GET /experiments/running` 的别名：列表页要显示 DRAFT / PAUSED / STOPPED
的徽标，用运行中子集回答等于把用户刚建的实验悄悄藏起来。

每个 item 含 `sampleCount`：该实验**已记录**的结果条数。`minSampleSize` 是配置的目标
下限，两个数含义不同，不要互换。列表用一次分组查询取回整页计数，不是每行一次。

### `GET /api/v1/rag/ab/experiments/{id}`

按 id 获取单个实验。实验不存在时返回 `404 NOT_FOUND`。

Batch 932 新增，理由同上：详情页调的是这条路径，此前也没有处理器。

### `POST /api/v1/rag/ab/experiments`

创建 A/B 实验。

### `PUT /api/v1/rag/ab/experiments/{id}`

更新实验。

### `POST /api/v1/rag/ab/experiments/{id}/start`

启动实验。

### `POST /api/v1/rag/ab/experiments/{id}/pause`

暂停实验。

### `POST /api/v1/rag/ab/experiments/{id}/stop`

停止实验。

### `GET /api/v1/rag/ab/experiments/running`

获取运行中的实验。

### `GET /api/v1/rag/ab/experiments/{id}/variant`

获取实验分组分配。

### `POST /api/v1/rag/ab/experiments/{id}/results`

记录实验结果。

### `GET /api/v1/rag/ab/experiments/{id}/analysis`

获取实验分析报告。

### `GET /api/v1/rag/ab/experiments/{id}/results`

获取实验结果列表。

---

## 时间戳 — 同一个问题，四种线上形状

这里每一个回答"什么时候发生"的字段，WebUI 一律声明成 `string`，而 API 为它发出
**四种**不同的线上形状。2026-10-06（Batch 938）在 `spring-ai-rag-api` 上量过，
按 Java 时间类型字段计数：

| Java 类型 | 字段数 | JSON 形状 | 带偏移量？ |
|---|---|---|---|
| `LocalDateTime` | 73 | `2026-10-06T19:34:31` | **不带** |
| `OffsetDateTime` | 31 | `2026-10-06T19:34:31+08:00` | 带 |
| `ZonedDateTime` | 15 | `2026-10-06T19:34:31+08:00` | 带 |
| `Instant` | 8 | `2026-10-06T11:34:31Z` | 带（UTC） |

`ApiPrincipalResponse.createdAt`、`ApiKeyResponse.createdAt`、
`DocumentVersionResponse.createdAt` 及其同类都是 `LocalDateTime`，到达前端时**完全没有
时区**。ECMAScript 把这种值按**浏览器所在**时区解析，于是同一个字段在上海的读者和在
柏林的读者那里渲染成不同的结果，而它本来的含义取决于服务器 JVM 当时在哪个时区。

WebUI 在不猜测的前提下把它处理到最好：`src/utils/time.ts` 解析四种形状，读不出来的值
渲染成 `—` 而不是字符串 `Invalid Date`。**但它无法凭空恢复一个从未被发送过的偏移量。**
让偏移量上线是一次牵动外部业务客户端（`docs/business-client-integration.md`）的 API
变更，所以这里把它记为需要人来拍板的事，而不是在一个 WebUI 批次里顺手改掉。

不管字段是哪种 Java 类型，**服务端时钟语义固定为 UTC**（见
[configuration-zh-CN.md](configuration-zh-CN.md#时区与时间语义)）：`LocalDateTime` 字段
是无偏移的 UTC 墙上时间，`Instant` 字段带 `Z`。JSON 中不会出现服务器本地时区偏移。
日期/时间查询参数同时接受 `2026-11-04T10:00:00Z` 与 `2026-11-04T10:00:00+00:00`。

## Alerts — 监控与告警

本节全部路由属于 operator 管理面。允许 environment root、数据库 `ADMIN`、legacy static，
以及关闭认证时的 direct loopback；数据库 `NORMAL` principal 会在读取告警数据前收到通用
`403 FORBIDDEN`。

### `GET /api/v1/rag/alerts/active`

返回所有 active 告警，最多 `limit` 条（默认 200，上限 1000），按 `firedAt DESC, id DESC`
稳定排序。未解决告警会持续累积，因此该端点有硬上限而不是无界返回。V57 的
`API_PRINCIPAL_EXPIRY` 受管告警会输出服务端权威
`conditionState` 和低敏 `metrics`：

```json
[{
  "id": 42,
  "alertType": "API_PRINCIPAL_EXPIRY",
  "alertName": "Managed API principal expiry",
  "message": "Managed API principal rag_p_example is in WARNING phase and expires at 2026-09-20T00:00+08:00[Asia/Shanghai]",
  "severity": "WARNING",
  "status": "ACTIVE",
  "conditionState": "WARNING",
  "metrics": {
    "principalId": "rag_p_example",
    "principalRole": "NORMAL",
    "expiresAt": "2026-09-20T00:00+08:00[Asia/Shanghai]",
    "timeZone": "Asia/Shanghai",
    "phase": "WARNING",
    "secondsRemaining": 1987200,
    "policyVersion": 3
  },
  "firedAt": "2026-08-27T12:00:00+08:00"
}]
```

同一 principal 同时最多一条 active 到期告警；阶段在原行上升级。expiry 延期出窗口或
principal 吊销后自动解决。响应不包含 raw credential、hash、principal name、Collection
allow-list、quota 或业务 payload。时间字段名是 `firedAt`，不是 `triggeredAt`。

### `GET /api/v1/rag/alerts/notification-deliveries`

按 keyset 游标查询 V58 durable provider delivery receipt。可选参数：

- `status`：`PENDING`、`IN_PROGRESS`、`RETRY_WAIT`、`DELIVERED`、`FAILED`、
  `SUPERSEDED`；
- `provider`：`EMAIL` 或 `DINGTALK`；
- `alertId`：正整数；
- `limit`：1–100，默认 50；
- `cursor`：上页返回的不透明 `nextCursor`，与当前过滤条件绑定。

```json
{
  "notificationsEnabled": true,
  "durableDeliveryEnabled": true,
  "configuredProviders": ["DINGTALK"],
  "items": [{
    "id": "8abf1f68-7ed4-4fca-b33e-2c9cb22c8d87",
    "alertId": 42,
    "notificationVersion": 2,
    "provider": "DINGTALK",
    "status": "DELIVERED",
    "attemptCount": 2,
    "attemptBudget": 8,
    "manualRetryCount": 0,
    "nextAttemptAt": "2026-08-28T09:00:00+08:00",
    "lastErrorCode": null,
    "lastHttpStatus": 200,
    "lastAttemptAt": "2026-08-28T09:00:31+08:00",
    "deliveredAt": "2026-08-28T09:00:31+08:00",
    "createdAt": "2026-08-28T09:00:00+08:00",
    "updatedAt": "2026-08-28T09:00:31+08:00"
  }],
  "limit": 50,
  "hasMore": false,
  "nextCursor": null
}
```

envelope 的三个模式字段使空页仍可区分全局通知关闭、兼容直发、未配置 provider 和
durable mode 暂无 receipt。响应不返回 provider endpoint、收件人、payload、lease、
secret、错误正文或堆栈。

### `POST /api/v1/rag/alerts/notification-deliveries/{deliveryId}/retry`

对 `FAILED` delivery 增加一个当前配置大小的 attempt budget 周期并重新入队；
`attemptCount` 不清零。`PENDING`、`RETRY_WAIT`、`IN_PROGRESS` 返回当前 receipt，
不会重复入队。`DELIVERED`、`SUPERSEDED`、provider 不可用，或 managed source
状态已经过期时返回 `409 ALERT_NOTIFICATION_DELIVERY_CONFLICT`；过期 managed receipt
会先持久化为 `SUPERSEDED`。成功与幂等响应均为 `200`。

### `GET /api/v1/rag/alerts/history`

查询告警历史；支持现有时间、severity 和 alert type 过滤。

### `GET /api/v1/rag/alerts/stats`

获取告警统计。

### `POST /api/v1/rag/alerts/{alertId}/resolve`

解决告警。

### `POST /api/v1/rag/alerts/silence`

静默告警。

### `POST /api/v1/rag/alerts/fire`

手动触发告警（用于测试）。

### `GET /api/v1/rag/alerts/slos`

获取全部 SLO 定义。

### `GET /api/v1/rag/alerts/slos/{sloName}`

获取指定 SLO 的详情，必填 query parameter `startDate`/`endDate`（ISO-8601
date-time）。日期无法解析返回 `400`；`sloName` 无对应配置时仍返回 `200` 与零值状态，
而不是 404。

### `POST /api/v1/rag/alerts/slos`

创建新的 SLO 配置。

**请求体：**
```json
{
  "sloName": "latency_p99",
  "sloType": "LATENCY",
  "targetValue": 200.0,
  "unit": "ms",
  "description": "P99 latency should be under 200ms",
  "enabled": true
}
```

**响应：** `201 Created` with created SLO config.

### `PUT /api/v1/rag/alerts/slos/configs/{sloName}`

更新已有 SLO 配置。

**请求体：** Same as POST.

**响应：** `200 OK` with updated SLO config, or `404 Not Found`.

### `DELETE /api/v1/rag/alerts/slos/configs/{sloName}`

删除 SLO 配置。

**响应：** `204 No Content`, or `404 Not Found`.

### `GET /api/v1/rag/alerts/slos/configs`

列出全部 SLO 配置。

**响应：** Array of SLO config objects.

### `GET /api/v1/rag/alerts/silence-schedules`

列出全部静默计划。

### `POST /api/v1/rag/alerts/silence-schedules`

创建新的静默计划。

**请求体：**
```json
{
  "name": "weekend-maintenance",
  "alertKey": "high-latency",
  "silenceType": "RECURRING",
  "startTime": "2026-04-10T02:00:00+08:00",
  "endTime": "2026-04-10T04:00:00+08:00",
  "description": "Scheduled maintenance window",
  "enabled": true
}
```

**响应：** `201 Created` with created schedule.

### `GET /api/v1/rag/alerts/silence-schedules/{name}`

获取指定静默计划。

### `PUT /api/v1/rag/alerts/silence-schedules/{name}`

更新静默计划。

### `DELETE /api/v1/rag/alerts/silence-schedules/{name}`

删除静默计划。

**响应：** `204 No Content`.

---

## Health — 健康检查

### `GET /api/v1/rag/health`

服务健康检查。

**响应：**

```json
{
  "status": "UP",
  "timestamp": "2026-08-15T16:00:00Z",
  "components": {
    "database": "UP",
    "pgvector": "UP",
    "tables": "UP",
    "cache": "UP"
  }
}
```

详细组件接口为 `GET /api/v1/rag/health/components`，会返回相同的组件名称以及延迟、
扩展、表计数和缓存详情。

---

## Cache — 缓存监控

### `GET /api/v1/rag/cache/stats`

获取 embedding 缓存统计。

**响应：**

```json
{
  "hitCount": 1523,
  "missCount": 478,
  "hitRate": 0.761,
  "totalRequests": 2001,
  "cacheSize": 342,
  "timestamp": "2026-04-03T10:00:00Z"
}
```

### `DELETE /api/v1/rag/cache/invalidate`

管理端点：清空 embedding Caffeine 缓存，强制后续 embedding 请求重新调用远端 API。

**响应：**

```json
{
  "cleared": 42,
  "message": "Cache invalidated"
}
```

**字段说明：**

| 字段 | 类型 | 说明 |
|-------|------|-------------|
| `cleared` | int | 已清理的缓存条目数 |
| `message` | string | 人类可读的状态说明 |

---

## Metrics — RAG 指标监控

### `GET /api/v1/rag/metrics`

获取 RAG 服务关键指标摘要（请求数、成功率、检索结果数、token 消耗量）。

**响应：**

```json
{
  "totalRequests": 1523,
  "successfulRequests": 1498,
  "failedRequests": 25,
  "successRate": 0.984,
  "totalRetrievalResults": 8764,
  "totalLlmTokens": 245321
}
```

**字段说明：**

| 字段 | 类型 | 说明 |
|-------|------|-------------|
| `totalRequests` | long | 服务启动以来的请求总数 |
| `successfulRequests` | long | 成功请求数（LLM 正常返回） |
| `failedRequests` | long | 失败请求数（LLM 调用异常） |
| `successRate` | double | 成功率（成功/总数） |
| `totalRetrievalResults` | long | 累计检索结果数 |
| `totalLlmTokens` | long | 累计 LLM token 消耗量 |

---

### `GET /api/v1/rag/usage`

按包含边界的 UTC 日期范围聚合持久化模型调用用量。本端点要求
`RAG_READ`。普通数据库 principal 只能查询自身事件；ADMIN 或
environment root 可以查询全部 principal，或通过 `principalId` 查询指定
principal。

默认范围为最近 30 个 UTC 日历日，最大范围为 366 天。`from` 和 `to`
使用 `YYYY-MM-DD`，两端都包含。成本是调用开始时捕获的模型价格快照
计算出的配置估算，不是 provider 账单、计费记录或 hard-limit 结算数据。

**查询参数：**

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `from` | date | 否 | UTC 起始日期（包含）；默认取 `to` 往前 30 天 |
| `to` | date | 否 | UTC 结束日期（包含）；默认取当前 UTC 日期 |
| `principalId` | string | 否 | 查询主体；只有 ADMIN/root 可以选择其他主体 |
| `tenantScope` | string | 否 | `current` / `TENANT`：附带当前租户聚合。只按请求上下文中的租户聚合，
  不接受任意租户 ID；无租户上下文时 fail-closed 拒绝。省略时不返回租户聚合（向后兼容） |

响应携带 `tenantTotals` 仅当 `tenantScope` 非空；无租户上下文时返回 403。
租户聚合只按当前租户过滤，永远不会包含其他租户的数据。

**响应：**

```json
{
  "recordingEnabled": true,
  "localLostEventsSinceStart": 0,
  "scope": {
    "type": "SELF",
    "principalId": "rag_p_service"
  },
  "from": "2026-08-01",
  "to": "2026-08-27",
  "totals": {
    "logicalExecutionCount": 12,
    "invocationCount": 18,
    "succeededCount": 16,
    "failedCount": 1,
    "cancelledCount": 1,
    "promptTokens": 12500,
    "completionTokens": 3800,
    "totalTokens": 16300,
    "usageAvailableCount": 17,
    "usageUnavailableCount": 1,
    "pricingUnavailableCount": 2,
    "costUnavailableCount": 3
  },
  "costs": [
    {
      "unit": "CONFIGURED_MODEL_COST",
      "configuredCost": 0.24560000,
      "invocationCount": 18,
      "costAvailableCount": 15
    }
  ],
  "byModel": [
    {
      "modelRef": "openrouter/example-model",
      "totals": {}
    }
  ],
  "byPurpose": [
    {
      "purpose": "CHAT",
      "totals": {}
    }
  ],
  "byMode": [
    {
      "mode": "KNOWLEDGE",
      "totals": {}
    }
  ],
  "byDay": [
    {
      "day": "2026-08-27",
      "totals": {}
    }
  ]
}
```

每个嵌套 `totals` 对象与顶层 `totals` 使用相同字段。
`byModel`、`byPurpose`、`byMode` 和 `byDay` 按稳定的升序返回。
purpose 值为 `CHAT`、`QUERY_TRANSFORM`、`QUERY_EXPAND`、`SUMMARY`；
mode 值为 `PLAIN`、`KNOWLEDGE`、`AGENT`。

`localLostEventsSinceStart` 统计当前进程因有界 recorder 超时、被拒绝或
数据库失败而无法确认记账的事件。它是进程本地指标，不等同于全局持久化
的丢失事件计数。provider 没有返回 usage 或模型没有配置价格时，对应
计数会增加，token/cost 不会被猜测为零。账本不会保存 prompt、answer、
工具 payload、凭据或异常正文。

---
### `GET /api/v1/rag/metrics/slow-queries`

获取数据库连接池（HikariCP）的慢查询统计。返回聚合统计与最近的慢查询记录。

### `GET /api/v1/rag/metrics/slo`

按端点返回 API SLO 合规情况，统计窗口为滑动窗口。给出 p50/p95/p99 延迟与相对
各端点阈值的合规百分比。

需要 `rag.slo.enabled = true`。

**统计范围：** 报告只覆盖 SLO 阈值表（`rag.slo.thresholds`）里列出的端点——默认为
`rag.search.post`、`rag.search.get`、`rag.chat.ask`、`rag.chat.stream` 和
`rag.documents.embed`——而**不是**全部被计时的端点。拦截器会测量全部 81 个
`@Timed` 端点，但不在阈值表里的端点不会出现在本报告中；因此要新增一条 SLO 目标，
必须同时为它加上阈值。

`POST /api/v1/rag/chat/ask` 与其别名 `POST /api/v1/rag/chat` 统一计入
`rag.chat.ask`：二者是同一个操作，共用一个计时器，这样分流到两个 URL 上的流量会
按同一个阈值判定，而不是表现成两条互不相干的流。

**响应：**

```json
{
  "enabled": true,
  "windowSeconds": 300,
  "endpoints": [
    {
      "endpoint": "rag.search.post",
      "method": "POST",
      "thresholdMs": 500,
      "compliancePercent": 98.5,
      "requestCount": 1523,
      "sloCount": 1500,
      "breachCount": 23,
      "stats": {
        "p50Ms": 45.2,
        "p95Ms": 380.5,
        "p99Ms": 490.0,
        "minMs": 12.3,
        "maxMs": 1200.5,
        "avgMs": 87.4
      }
    }
  ]
}
```

**字段说明：**

| 字段 | 类型 | 说明 |
|------|------|------|
| `enabled` | boolean | SLO 追踪是否启用 |
| `windowSeconds` | int | 滑动时间窗口大小（秒） |
| `endpoints[].endpoint` | string | 端点标识（如 `rag.search.post`） |
| `endpoints[].method` | string \| null | 本次统计所依据请求上**实际观测到**的 HTTP 方法。它取自真实请求，不从端点名反推——端点名并不遵循"方法后缀"约定（`rag.documents.embed` 是 POST，`rag.collection.update` 是 PUT）。窗口内没有任何流量时为 `null`：没观测到，就不声称。 |
| `endpoints[].thresholdMs` | long | SLO 阈值（毫秒） |
| `endpoints[].compliancePercent` | double | 达标请求占比（0–100）。窗口内无流量的端点会报 `100`，这**不能**当作健康的证据——请一并检查 `requestCount`。 |
| `endpoints[].requestCount` | int | 窗口内请求总数 |
| `endpoints[].sloCount` | int | 达标请求数 |
| `endpoints[].breachCount` | int | 违反 SLO 的请求数 |

## Models — 运行时选模

### `GET /api/v1/rag/models`

获取可写入 `ChatRequest.model` 的 provider/model 引用。

**响应：**

```json
{
  "multiModelEnabled": true,
  "defaultProvider": "minimax",
  "defaultModel": "minimax/MiniMax-M2.7",
  "availableProviders": ["openrouter", "minimax"],
  "fallbackChain": ["openrouter/xiaomi/mimo-v2-pro"],
  "models": [
    {
      "ref": "openrouter/xiaomi/mimo-v2-pro",
      "provider": "openrouter",
      "providerName": "OpenRouter",
      "modelId": "xiaomi/mimo-v2-pro",
      "name": "MiMo V2 Pro",
      "apiType": "openai-completions",
      "available": true,
      "reasoning": false,
      "contextWindow": 600000,
      "maxTokens": 32000,
      "capabilities": {
        "streaming": true,
        "toolCalling": true
      },
      "source": "configured"
    },
    {
      "ref": "minimax/MiniMax-M2.7",
      "provider": "minimax",
      "providerName": "MiniMax",
      "modelId": "MiniMax-M2.7",
      "name": "MiniMax M2.7",
      "apiType": "anthropic-messages",
      "available": true,
      "reasoning": false,
      "contextWindow": 200000,
      "maxTokens": 8192,
      "capabilities": {
        "streaming": true,
        "toolCalling": false
      },
      "source": "configured"
    }
  ]
}
```

已配置但缺少凭据的模型仍会返回，并带有 `available: false` 和
`unavailableReason`。

`available` 是**配置事实**，不是可用性事实。它在**不联系 provider** 的情况下算出：
provider 已启用、`baseUrl` 非空、`apiType` 受支持、声明的上下文限额为正、
且 API key 解析成非空字符串。**被 provider 用 401 拒绝掉的密钥同样报 `available: true`**
——在这里，一个写错的或已吊销的凭据和一个能用的凭据没有区别。探活意味着每列一次
模型就要真打一次 provider，所以这是有意为之：把 `available` 当成"已配置"，
让第一次真实请求去发现真相。

有一种情况在**列模型时就能认出来**：**没被解析掉的占位符**。一个不走 Spring binder
的 provider 配置文件（例如 `MultiModelConfigLoader` 直接读的 `.dev/models.json`）可以把
`"apiKey": "${SOME_KEY}"` 原样带进来，而 `Environment.resolvePlaceholders` 对解析不到的
占位符是**原样保留**的——它非空，所以"是否为空"的检查会放它过关。这种 provider 会被报成
`available: false`，并带上
`unavailableReason: "provider API key placeholder ${SOME_KEY} was not resolved"`，
**说出是哪个变量**，而不是把字面文本当凭据发给 provider。

只是**含有** `$` 的密钥仍然是密钥，不受影响。

该行为由
`ConfiguredChatModelFactoryTest#unresolvedPlaceholderApiKey_isNotAvailableAndTheReasonNamesTheVariable`
与 `#presentApiKey_isReportedAvailableWithoutContactingTheProvider` 钉住。

省略 `capabilities.streaming` 时为兼容旧配置默认按 `true` 处理。
`capabilities.toolCalling` 默认 `false`，只有在具体上游模型/端点验证支持后才应显式
开启。`AGENT` 模式要求 Tool Calling；WebUI 也使用该字段禁用不兼容选择。

### `GET /api/v1/rag/models/{provider}`

获取 provider 摘要及其模型级条目。

**路径参数：**

| 参数 | 类型 | 说明 |
|------|------|------|
| `provider` | string | Provider 标识，例如 `openrouter` 或 `minimax` |

**Provider 存在时：**

```json
{
  "available": true,
  "details": {
    "provider": "openrouter",
    "available": true,
    "displayName": "OpenRouter",
    "models": [
      {
        "ref": "openrouter/xiaomi/mimo-v2-pro",
        "modelId": "xiaomi/mimo-v2-pro",
        "available": true,
        "capabilities": {
          "streaming": true,
          "toolCalling": true
        }
      }
    ]
  }
}
```

**Provider 不存在：** `404 Not Found`

### `POST /api/v1/rag/models/compare`

并行比较多个模型引用的响应。

**请求体：**

```json
{
  "query": "解释量子计算的基本原理",
  "providers": [
    "openrouter/xiaomi/mimo-v2-pro",
    "minimax/MiniMax-M2.7"
  ],
  "timeoutSeconds": 30
}
```

| 字段 | 类型 | 必填 | 说明 |
|------|------|------|------|
| `query` | string | ✅ | 问题文本 |
| `providers` | string[] | ✅ | 要比较的 provider 或 `provider/model` 引用 |
| `timeoutSeconds` | int | ❌ | 单模型超时秒数，默认 30 |

**响应：**

```json
{
  "query": "解释量子计算的基本原理",
  "providers": [
    "openrouter/xiaomi/mimo-v2-pro",
    "minimax/MiniMax-M2.7"
  ],
  "results": [
    {
      "modelName": "openrouter/xiaomi/mimo-v2-pro",
      "success": true,
      "response": "Quantum computing is...",
      "latencyMs": 1200,
      "promptTokens": 50,
      "completionTokens": 180,
      "totalTokens": 230,
      "error": null
    },
    {
      "modelName": "minimax/MiniMax-M2.7",
      "success": true,
      "response": "The core of quantum computing is...",
      "latencyMs": 950,
      "promptTokens": 50,
      "completionTokens": 165,
      "totalTokens": 215,
      "error": null
    }
  ]
}
```

### `GET /api/v1/rag/metrics/models`

获取每个模型的调用次数和错误率。


用滑动时间窗口获取各端点的 API SLO 达标指标。跟踪 p50/p95/p99 延迟，以及相对各端点阈值的达标百分比。

**响应：**

```json
{
  "multiModelEnabled": true,
  "models": [
    {
      "provider": "openai",
      "calls": 1523,
      "errors": 25,
      "errorRate": 0.016,
      "displayName": "OpenAI (DeepSeek/Compatible)"
    },
    {
      "provider": "minimax",
      "calls": 234,
      "errors": 3,
      "errorRate": 0.013,
      "displayName": "MiniMax"
    }
  ]
}
```

---

## Client Errors — WebUI 错误上报

### `POST /api/v1/rag/client-errors`

接收并记录 WebUI 上报的客户端错误，用于服务端聚合与分析。供 WebUI ErrorBoundary 组件调用。

**请求体：**

```json
{
  "errorType": "Error",
  "errorMessage": "Cannot read properties of undefined",
  "stackTrace": "TypeError: Cannot read properties of undefined\n    at Chat.render (Chat.tsx:42:10)",
  "componentStack": "at Chat (Chat.tsx:38)\nat App (App.tsx:12)",
  "pageUrl": "/webui/chat",
  "sessionId": "sess-abc123",
  "userId": null
}
```

**字段说明：**

| 字段 | 类型 | 必填 | 说明 |
|-------|------|----------|-------------|
| `errorType` | string | 是 | 错误类型（如 `Error`、`TypeError`、`ReferenceError`） |
| `errorMessage` | string | 是 | 错误消息文本 |
| `stackTrace` | string | 否 | JavaScript 调用栈（最多 8192 字符） |
| `componentStack` | string | 否 | React 组件栈（最多 4096 字符） |
| `pageUrl` | string | 否 | 发生错误的页面 URL（最多 512 字符） |
| `sessionId` | string | 否 | WebUI 会话标识（最多 64 字符） |
| `userId` | string | 否 | 已认证用户 ID（最多 64 字符） |

**响应：** `202 Accepted` (empty body)

---

### `GET /api/v1/rag/client-errors/count`

获取已记录的客户端错误总数。

**响应：**

```json
{
  "count": 42
}
```

**响应字段：**

| 字段 | 类型 | 说明 |
|-------|------|-------------|
| `count` | integer | 已记录的客户端错误总数 |

## 数据治理——保留策略与脱敏审计

### `GET /api/v1/rag/data-governance/policy`

返回当前调用方可见的低敏数据治理策略，包括脱敏规则版本、保留天数、有界清理上限和能力。
响应不会包含 provider 凭据、数据库细节、Prompt、文档正文或其他 principal 的数据。

该策略默认启用。策略还会以增量字段返回 `erasure` 和 `coordinatorVersion`；旧客户端可以忽略
它们。默认保留：审计日志 400 天、客户端错误 30 天、检索评估 400 天、聊天历史按
`rag.memory.message-ttl-days`、检索诊断 7 天、LLM 用量 400 天、集成观测 90 天、预算
reservation 30 天。自动清理由唯一的 central coordinator 触发；每个批次最多删除 500 行，
每个类别每次最多执行 10 批。

### `POST /api/v1/rag/data-governance/erasures/preview`

为当前 principal 创建短期、无正文的数据擦除预览。请求体可为空对象，也可以只指定一个受限
范围：`targetPrincipalId`（仅管理员可指定其他 principal）、`sessionId`、`traceId`。响应返回
`operationId`、各类别计数、短期 `confirmationToken`、scope `fingerprint` 和过期时间；不返回
prompt、回答、文档正文或密钥。

### `GET /api/v1/rag/data-governance/erasures/{operationId}`

返回同一 owner 可见的低敏擦除状态，包括已完成类别、剩余类别和稳定错误码。
`operationId` 不存在（或不属于该 owner）返回 `404 NOT_FOUND`。

### `POST /api/v1/rag/data-governance/erasures/{operationId}/apply`

请求体：`operationId`、`confirmationToken`、`fingerprint`。服务端校验 owner、预览有效期、确认
hash 和路径/正文 operation id；重复 apply 返回同一终态，部分失败只重试未完成类别。审计日志
不由普通擦除 API 删除，仍按保留期清理。

### `GET /api/v1/rag/audit-logs`

返回 environment root 或数据库 `ADMIN` principal 可访问的脱敏分页审计视图。响应刻意省略已存储
的 `details`，不会返回 Prompt、provider payload、secret、hash 或文档正文。

支持的查询参数：

| 参数 | 类型 | 默认值 | 约束 |
|------|------|--------|------|
| `page` | integer | `0` | `0`–`1000000` |
| `size` | integer | `50` | `1`–`200` |
| `operation` | string | — | 最长 128 字符 |
| `entityType` | string | — | 最长 128 字符 |
| `entityId` | string | — | 最长 128 字符 |
| `from` / `to` | ISO-8601 instant | — | 时间范围最多 31 天 |

### 错误可靠性字段

原生 JSON 错误保留所有历史字段，并可增量包含 `failureClass`。尚未提交的原生错误响应还会
增加 `X-RAG-Failure-Class`。稳定值包括 `CLIENT_REQUEST`、`AUTHENTICATION`、`AUTHORIZATION`、
`NOT_FOUND`、`CONFLICT`、`RATE_LIMITED`、`DEPENDENCY_UNAVAILABLE`、`TIMEOUT` 和 `INTERNAL`。

已有 `X-Trace-Id` 仍是 HTTP 层的关联保证；body 中的 `traceId` 为兼容性继续允许为空。原生
SSE 的 `error` event 增加 `failureClass`，因为 `200` 流式响应提交后不能再修改响应头。
OpenAI-compatible 错误 JSON 不增加非标准字段。
