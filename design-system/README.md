# `@spring-ai-rag/design-system`（L1 + L2 共享层）

框架无关的设计令牌（L1）与静态设计/无障碍门禁（L2）共享层，同时服务于 `spring-ai-rag-webui`（React 19 + CSS Modules）和 `spring-ai-rag-operator-console`（React 18 + Tailwind CSS v4）。

## 目录结构

- `tokens/tokens.json`：全仓唯一规范设计令牌事实源（冲突项以 Operator Console 为准：`warning` 亮色 `#b06400`、`on-error` 暗色 `#1b0b0a`、字体栈含 `'PingFang SC'` 与等宽字体栈）。
- `scripts/build-tokens.mjs`：确定性生成器，同步输出各应用自包含产物（保证独立 Docker 构建不依赖父目录上下文）：
  - `spring-ai-rag-webui/src/styles/tokens.css`
  - `spring-ai-rag-webui/src/design-system/tokens.generated.ts`
  - `spring-ai-rag-webui/public/widget.js`（内联 Shadow DOM 令牌块）
  - `spring-ai-rag-operator-console/src/styles/tokens.generated.css`
- `scripts/gates/check-design-system.mjs`：L2 设计系统门禁（11 类规则，支持 `--app <dir>`）。
- `scripts/gates/check-a11y-forms.mjs`：L2 表单/按钮/对话框无障碍门禁（6 类规则，支持 `--app <dir>`）。
- `scripts/gates/check-reduced-motion.mjs`：L2 减少动效门禁（支持 `--app <dir>`）。

## 常用命令

```bash
# 重新生成全部前端应用的 L1 令牌产物
npm --prefix design-system run tokens:build

# 校验所有应用产物与 tokens.json 一致，并运行双端 L2 共享门禁
npm --prefix design-system run check:all
```
