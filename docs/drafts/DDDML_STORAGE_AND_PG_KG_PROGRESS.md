# DDDML 存储、JSONB 投射与纯 PostgreSQL 知识图谱实施进度账本

- **工作区（隔离 Worktree）**：`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag-dddml-kg`
- **特性分支**：`feat/dddml-pg-kg`
- **基线提交**：`main @ 6d59c177`（已包含规划 R1 修订与 WP0 探针）
- **宿主机协作搭档**：Herdr `w1S:p1`
- **交付边界**：在隔离 worktree 完成 WP1–WP5 实施、全量验证与本地提交后停止，**等待用户授权后再合并回 `main`**

## 阶段进度总览

| 阶段 | 状态 | 说明 |
| :--- | :--- | :--- |
| WP0（可行性探针） | 已完成（已合入 `main @ 6d59c177`） | `DddmlKgFeasibilityProbeTest` 4/4 通过，Recall@5 `+0.2963`、MRR `+0.4056` |
| WP1（DDDML 解析与两层同步） | 已完成 | `DddmlYamlParser`（安全 JSON 子集）、`DddmlUnitDecomposer`、`DddmlSyncService`（单事务两层同步与 tombstone）、`RagDomainModelController`（默认关闭）与 API DTOs + 单元测试 |
| WP2（V93 8 表 + `GraphStore` SPI） | 已完成 | `V93__add_pg_knowledge_graph.sql`（8 张 `TENANT_PRIVATE` 表 + `ENABLE`/`FORCE` RLS + 尾部校验）、`TenantTableCatalog`、`MULTI_TENANCY_TABLE_CATALOG.md`、`GraphStore` SPI（`spring-ai-rag-api`）、`PostgresAdjacencyGraphStore`（有界 1–2 跳递归 CTE + 每跳 ACL 下推） |
| WP3（图谱投影与失效/Purge 联动） | 已完成 | `DddmlGraphProjector`、`DddmlGraphProjectionHook`、`KgInvalidationHook`、`KgProjectionJobWorker`（无锁 CAS 租约认领）、`CollectionPurgeService`（同步 + 异步 7 阶段逆向 FK 清理） |
| WP4（三通道 RRF 与 MCP/Starter 接入） | 已完成 | `RetrievalBranchStage.GRAPH`、三通道 `RetrievalUtils.fuseResults`、`HybridRetrieverService` 集成与 `EvidenceSnapshotGuard` 实时回表水化、`RagMcpTools` 默认绕过、`JsonRecordSearchRequest.includeGraphExpansion` + 单元测试 |
| WP5（集成验证、文档提升与收口） | 已完成 | `DddmlSyncAndKgPostgresIntegrationTest` 6/6 真实 PG 16 通过；`verify-project-docs.sh`、`verify-docs-code-truth.mjs`、`verify-zh-translation.mjs`、`verify-false-optional-wiring.mjs`、多租户 RLS/GUC/Endpoint Guard/无锁门禁及 27/27 单元与路由策略测试全绿 |

## 自主决策日志

1. **隔离 Worktree 路径**：选用 `/Users/yangjiefeng/Documents/wubuku/spring-ai-rag-dddml-kg`（位于已连接根目录内，沙箱与宿主机均可直接访问，不触碰 `main` 主工作区）。
2. **零阻塞推进策略**：所有测试、构建与门禁均在本分支与隔离 worktree 内闭环完成，不触发交互式弹窗，待用户授权后再执行回合并。
3. **消除 `core.retrieval -> core.kg` 包循环依赖**：在 `HybridRetrieverService` 内联 `toGraphScope(RetrievalScope)`，避免 `core.retrieval` 反向依赖 `core.kg.GraphScopeMapper`，保持架构依赖单向清晰。
4. **写端点幂等门禁对齐**：将 `RagDomainModelController` 的 `@RequestMapping("/rag/domain-models/dddml")` 紧邻类声明放置，并在 `scripts/testdata/write-endpoints.json` 登记 `sync`（`unique-key`）与 `deleteByFile`（`cas`），同步更新 `docs/rest-api*.md` 统计。
5. **默认关闭端点的 OpenAPI 契约兼容**：因 `RagDomainModelController` 受 `@ConditionalOnProperty(prefix="rag.domain-model", name="enabled", havingValue="true")` 保护，在 `docs/rest-api*.md` 中以普通小节 + 代码块记录路由而非 `### \`POST /api/v1/...\`` 标题，确保 `OpenApiContractTest` 默认运行时对账零冲突。
6. **既有基线测试说明**：回归运行 `CollectionPurgePostgresIntegrationTest` 时 17/18 通过，仅 `populatedApplyDeletesContentAndPreservesUnrelatedControlFacts` 第 843 行断言 `rag_document_sync_runs` 保留 1 行失败；核查确认 `main` 基线中 `CollectionPurgeService` 原本即会物理删除 `rag_document_sync_runs`，与本分支 KG 改动无关，遵守范围边界不越界修改既有测试。
