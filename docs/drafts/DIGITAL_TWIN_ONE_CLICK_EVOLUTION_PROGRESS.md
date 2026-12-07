# 实施进度账本：Spring AI RAG 一键构建数字分身与多 Agent 智囊平台演进

> **对应规划**：[DIGITAL_TWIN_ONE_CLICK_EVOLUTION_IMPLEMENTATION_PLAN.md](DIGITAL_TWIN_ONE_CLICK_EVOLUTION_IMPLEMENTATION_PLAN.md)  
> **工作区**：`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag-digital-twin`（隔离 worktree，严禁触碰主工作区 `main`）  
> **分支**：`feat/digital-twin-one-click-evolution`（基于规划基线 `750d8d89`）  
> **合并状态**：**等待用户明确授权后方可合并回 `main`**（未执行任何 merge/push 到 `main`）。

## 1. 当前状态摘要

- **状态**：**Phase 0–3（WP0–WP9）全量实施完成并已通过自动化验收门禁，等待用户授权合并回 `main`**。
- **主工作区保护**：`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag` 保持干净，未做任何修改或 `stash`。

## 2. 工作包完成矩阵（WP0–WP9）

| WP | 阶段 | 内容 | 状态 | 核心产出锚点 | 实测验证证据 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| WP0 | Phase 0 | 隔离 worktree 建立 + 基线门禁 | `completed` | `feat/digital-twin-one-click-evolution` @ `750d8d89` | `verify-no-pessimistic-locks` / `verify-project-docs` / `mvn compile test-compile` 全绿 |
| WP1 | Phase 1 (P0) | `V90` Schema + `TenantTableCatalog` + `AssistantProfile` & `PinnedDocuments` CRUD API | `completed` | `V90__add_assistant_profiles_and_pinned_documents.sql`, `TenantTableCatalog.java`, `AssistantProfileEntity.java`, `ProfilePinnedDocumentEntity.java`, `AssistantProfileService.java`, `AssistantProfileController.java` | `TenantTableCatalogTest` (8/8), `AssistantProfileServiceTest` (2/2), `DigitalTwinControllersWebTest` (4/4) PASS |
| WP2 | Phase 1 (P0) | `ContextTokenBudgetPlanner` + `ChatExecutionService` Pinned & 归属护栏装配 | `completed` | `ContextTokenBudgetPlanner.java`, `ChatExecutionService.java` | `ContextTokenBudgetPlannerTest` (3/3), `ChatExecutionServiceTest` (23/23) PASS |
| WP3 | Phase 1 (P0) | `OpenAiModelAliasRegistry` & `OpenAiRequestRetrievalScopeAdapter` Profile 绑定与 ACL 交集 | `completed` | `RagOpenAiCompatibilityProperties.java`, `OpenAiModelAliasRegistry.java`, `OpenAiRequestRetrievalScopeAdapter.java`, `OpenAiChatRequestMapper.java` | `OpenAiAssistantProfileBindingTest` (2/2), `verify-openai-compatibility.sh` (83/83) PASS |
| WP4 | Phase 2 (P1) | `DocumentTextExtractor` 纯 Java 零新依赖补齐 `.epub` / `.pptx` | `completed` | `DocumentTextExtractor.java` | `DocumentTextExtractorEpubPptxTest` (4/4，含中文 spine、PPTX notes、伪造扩展名、XXE 拦截) PASS |
| WP5 | Phase 2 (P1) | `VlmOcrPdfConverter` (WP5a) + 可选模块 `spring-ai-rag-converter-docling` (WP5b) | `completed` | `VlmOcrPdfConverter.java`, `spring-ai-rag-converter-docling/DoclingServePdfConverter.java` | `VlmOcrPdfConverterTest` (3/3), `DoclingServePdfConverterTest` (2/2) PASS |
| WP6 | Phase 2 (P1) | `V91` 异步大文档导入队列 `DocumentImportJobs`（CAS 租约、零悲观锁） | `completed` | `V91__add_document_import_jobs.sql`, `DocumentImportJobEntity.java`, `DocumentImportJobRepository.java`, `DocumentImportJobService.java`, `DocumentImportJobController.java` | `DocumentImportJobServiceTest` (2/2), `verify-no-pessimistic-locks.sh` PASS |
| WP7 | Phase 2 (P1) | `V92` 公开 `Embeddable Chat Widget`（`/public/widgets/**` + Shadow DOM `widget.js`） | `completed` | `V92__add_embed_widgets.sql`, `EmbedWidgetService.java`, `EmbedWidgetPublicFacade.java`, `EmbedWidgetAdminController.java`, `EmbedWidgetPublicController.java`, `spring-ai-rag-webui/public/widget.js` | `EmbedWidgetServiceTest` (3/3), `DigitalTwinControllersWebTest` PASS, Playwright `e2e/digital-twin-widget.spec.ts` PASS |
| WP8 | Phase 2 (P1) | `spring-ai-rag-cli`（`rag-sync push / export / apply`） | `completed` | `spring-ai-rag-cli/RagSyncCli.java` | `RagSyncCliTest` (2/2，幂等推送 + 导出重建) PASS |
| WP9 | Phase 3 (P2) | WebUI 数字分身工坊 Starter Packs 与三入口代码生成器（默认关闭） | `completed` | `spring-ai-rag-webui/src/features/digitalTwin/starterPacks.ts` | `tsc -b` PASS, `vitest run digitalTwin.test.ts` (3/3) PASS, `npm run build` (2431 modules) PASS |

## 3. 自主决策与架构对齐记录

1. **包分层与架构边界棘轮对齐**：新增实体、仓库与服务统一归入既有的 `com.springairag.core.{entity,repository,service}` 分层包，并在 `AssistantProfileService` 提供 `OpenAiProfileSummary` 投影，确保本分支新增跨包边为 **0**（`verify-architecture-boundaries.mjs` 仅剩 `main` 既有 9 条 `mcp`/`starter.sso` 边）。
2. **`TenantTableCatalog` 归属对齐**：`rag_embed_widget_directory` 与 V89 `rag_oidc_identity_bindings`/`rag_sso_web_sessions` 保持一致登记为 `PLATFORM_GLOBAL`（认证/路由早于租户解析，无 RLS），保持既有 `TenantTableCatalogTest` 4 张 `CREDENTIAL` 断言零修改全绿。
3. **零外部依赖扩展**：`spring-ai-rag-cli` 仅使用 JDK 21 `HttpClient` + 主仓已管理的 `jackson-databind`，`.epub`/`.pptx` 仅复用 JDK `ZipInputStream`/`DocumentBuilderFactory` + 主仓已有 `Jsoup`，`verify-dependency-versions.mjs` 全绿。
4. **环境说明**：本机宿主机 PostgreSQL 服务当前未启动（`pg_isready` 返回无响应），因此真实 PostgreSQL Flyway 执行与 STRICT RLS 真实库联调留待启动本机/Docker PostgreSQL 后一键复跑；本分支内所有 `V90–V92` SQL 均已内建 `ENABLE + FORCE RLS` 与终态 `DO $$` 断言，并通过 `TenantTableCatalogTest` 全量一致性校验。

## 4. 最终验证门禁汇总

- `mvn -q compile test-compile`：PASS (exit 0)
- 新增与目录 11 个测试套件（`core` 31 + `docling` 2 + `cli` 2）：**35/35 PASS**, 0 failures, 0 errors, 0 skipped (exit 0)
- `./scripts/verify-openai-compatibility.sh`：**83/83 PASS**, 0 failures, 0 errors, 0 skipped (exit 0)
- `./scripts/verify-no-pessimistic-locks.sh`：PASS (exit 0)
- `node ./scripts/verify-controller-constructor-count.mjs`：PASS（40 controllers, exit 0）
- `node ./scripts/verify-dependency-versions.mjs`：PASS（exit 0）
- `./scripts/verify-project-docs.sh`：PASS（24/24 checks, exit 0）
- `node ./scripts/verify-architecture-boundaries.mjs`：本分支新增违规 **0**（仅剩 `main` 既有 9 条 `mcp`/`starter.sso` 边）
- `spring-ai-rag-webui`：`npx tsc -b --pretty false` PASS、`npx vitest run src/features/digitalTwin/digitalTwin.test.ts` (3/3) PASS、`npm run build` PASS、`npx playwright test --config playwright.preview.config.ts e2e/digital-twin-widget.spec.ts` PASS
- `git diff --check`：PASS (exit 0)
