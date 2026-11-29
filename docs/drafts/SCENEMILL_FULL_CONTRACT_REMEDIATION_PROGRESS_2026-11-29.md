# Scenemill 全量真实 HTTP 契约修复进度账本（Spring AI RAG 侧）

> 关联规划：[SCENEMILL_FULL_CONTRACT_REMEDIATION_PLAN_2026-11-29.md](SCENEMILL_FULL_CONTRACT_REMEDIATION_PLAN_2026-11-29.md)
> 本文件是本轮实施唯一进度账本；规划是冻结的 3/3 v1.1 基线。

## 0. 基线与环境

- 分支：`feature/material-rag-full-contract-fix`
- worktree：`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag-material-rag-full-contract-fix`
- 基线 commit：`fafaac235bd106395b2bcc535d31ee7e75753c6a`（当前 `main`，已含 3/3 规划）
- 主工作区：`/Users/yangjiefeng/Documents/wubuku/spring-ai-rag`；本轮禁止在 `main` 改业务代码
- 禁止项：Flyway 迁移、`.env*`、版本号、WebUI、CI workflow、悲观锁、伪造 `$.code`
- 当前状态：实施启动，WP-RAG-1 待开始

## 1. 工作包进度

| WP | 状态 | 关键验证 | 证据 |
|---|---|---|---|
| WP-RAG-1 | 待开始 | BPP 时序 + STRICT app 角色 HTTP + SINGLE 回归 | 待补 |
| WP-RAG-2 | 待开始 | stale expected / DELETE CAS 全矩阵 | 待补 |
| WP-RAG-3 | 待开始 | Seam fixture + E2E 脚本 | 待补 |
| WP-RAG-4 | 待开始 | 文档、全量门禁、红绿证明 | 待补 |

## 2. 本地 checkpoint

| 日期 | Commit | 说明 |
|---|---|---|
| 2026-11-29 | 待创建 | 初始化进度账本 |

## 3. 验证记录

待各 WP 完成后追加实际执行命令、结果与证据路径。

## 4. 红绿证明

RG-RAG-1 / RG-RAG-2 / RG-RAG-3 按规划 §6.2 执行，临时造红后必须还原；结果待补。

## 5. 恢复入口与已知限制

- 恢复时先 `git -C <worktree> status` 与本文件对照；不要切 `main` 改业务代码。
- 所有真实 PostgreSQL 测试必须使用一次性容器与 `NOSUPERUSER NOBYPASSRLS` app 角色。
- 外部 SceneMill 仓联调所需的 `<rag-fixed-sha>` 在 WP-RAG-4 完成后填入。
