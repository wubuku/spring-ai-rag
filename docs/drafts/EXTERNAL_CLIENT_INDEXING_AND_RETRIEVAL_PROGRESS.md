# 面向 N:1 共享集合与 JSONB 过滤外部客户的索引与检索加固进度

> 权威规划：[EXTERNAL_CLIENT_INDEXING_AND_RETRIEVAL_PLAN.md](EXTERNAL_CLIENT_INDEXING_AND_RETRIEVAL_PLAN.md)（v1 冻结基线，3/3 系统检查通过）
> 本文件是本轮实施唯一进度账本；每完成一个工作包先落盘更新，再推进下一包。

## 0. 基线与环境

- 分支：`feat/external-client-indexing-hardening`
- worktree：`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag-ext-client-indexing`
- 基线 commit：`f5e2445a8584a890d1a3fec3b24296c17181ddd5`（`main`）
- 迁移水位：V1–V86；本轮新增 `V87`、`V88`，均为纯事务内 DDL
- 禁止项：Flyway `CONCURRENTLY`、悲观锁/`SKIP LOCKED`/advisory lock、REST 契约字段变更、
  `.env*`/版本号/WebUI/CI 改动、硬编码特定外部业务产品名（Rule #18）
- 当前状态：WP1 待开始

## 1. 工作包进度

| WP | 主题 | 状态 | 关键实测 |
|---|---|---|---|
| WP1 | 僵尸索引/列清理 + HNSW 归属统一 + 批量向量写入 | 待开始 | 待补 |
| WP2 | 墓碑/禁用文档派生索引同步清理 | 待开始 | 待补 |
| WP3 | 高选择性过滤自适应双路径 + `hnsw.ef_search` | 待开始 | 待补 |
| WP4 | JSONB 复合 GIN + 全文检索与空结果探针优化 | 待开始 | 待补 |
| WP5 | 压测门禁扩展与双语文档同步 | 待开始 | 待补 |

## 2. 本地 checkpoint

| 日期 | Commit | 说明 |
|---|---|---|
| 2026-11-30 | 待创建 | 初始化进度账本 |

## 3. 验证记录

待各工作包完成后追加实际执行命令、结果与证据位置。

## 4. 红绿证明

按规划 §7.1 逐条执行“先红后绿”；结果待补。

## 5. 恢复入口与已知限制

- 恢复时先 `git -C <worktree> status` 与本文件对照；不要在 `main` 上改业务代码。
- 所有真实 PostgreSQL 验证使用一次性容器与独立端口，不连接共享 dev 库。
