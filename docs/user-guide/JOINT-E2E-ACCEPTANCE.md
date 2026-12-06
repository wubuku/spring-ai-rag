# Spring AI RAG + UniAuth 用户体验级联合验收（客户/最终用户版）

本指南用于**客户侧租户工作台**的真实浏览器验收：从匿名解锁页经 UniAuth 单点登录进入
RAG 主界面，检查客户侧主视图、移动端适配与登出闭环。

> 范围声明：本验收**不包含** `spring-ai-rag-operator-console`（平台运营方控制台）。
> 运营方控制台继续使用 environment root 凭据，不接入租户级 SSO。
> 验收环境使用隔离端口与独立数据库；不会触碰 8081，也不会停止任何共享进程。

## 一、启动与停止

在仓库根目录执行：

```bash
./scripts/acceptance/joint-acceptance.sh start
./scripts/acceptance/joint-acceptance.sh url
```

`start` 会依次完成：

1. 选择与共享服务不冲突的隔离端口（UniAuth 默认 `19001`，RAG 默认 `18181`；被占用时自动向后寻找空闲端口并打印实际值）。
2. 创建独立 PostgreSQL 库 `spring_ai_rag_ux_accept` 与 `uniauth_rag_ux_accept`。
3. 启动隔离 UniAuth，自动注册 OIDC 客户端 `rag-ux-accept`，
   回调地址 `http://localhost:<RAG端口>/api/auth/sso/callback`；准备测试用户 `rag-alice`。
4. 启动**包含 `spring-ai-rag-starter` 的** RAG 后端，配置 SSO 开关、`post-login-redirect=/webui/`、HttpOnly Cookie。
5. 写入 `(issuer, subject) → tenant_id` 身份绑定，否则 STRICT 模式会返回 `403 OIDC_IDENTITY_UNBOUND`。
6. 打印 WebUI 地址、探测地址、UniAuth 地址与登录账号。

停止只结束本脚本自己启动的进程（按 PID 文件 + 命令行双重核对）：

```bash
./scripts/acceptance/joint-acceptance.sh stop
```

> 若要复用已健康的 UniAuth（例如 `http://127.0.0.1:19000`），先导出 `UNIAUTH_URL` 再 `start`。
> UniAuth 对本地 HTTP 回调只允许 `localhost` 主机名，因此本环境统一使用 `localhost`，
> 不使用 `127.0.0.1` 作为 issuer/redirect_uri 主机。

## 二、人工验收步骤与判定标准

用浏览器打开 `url` 命令输出的 `WEBUI_URL`（默认 `http://localhost:18181/webui/unlock`），
语言选择中文；测试账号：`rag-alice`，密码：`UXaccept-Pass123!`。

| 步骤 | 操作 | 预期可见现象 | 判定标准 |
|------|------|--------------|----------|
| 1 | 匿名访问 `/webui/unlock` | 页面出现「使用单点登录」按钮，同时保留 API Key 备选登录表单 | 两个入口都可见；未登录时没有用户/租户状态 |
| 2 | 点击「使用单点登录」 | 浏览器整页跳转到 UniAuth 登录页，显示「用户名」「密码」输入框与「登录」按钮 | 跳转目标为真实 UniAuth，不是 RAG 自造页面 |
| 3 | 填入 `rag-alice` / `UXaccept-Pass123!` 并点击「登录」 | 回调后自动进入 `/webui/` 主界面；侧栏显示用户与租户状态 | `/api/auth/sso/session` 返回 200 且 `authenticated:true`；没有停在 IdP 或回调页 |
| 4 | 依次点击左侧「知识库」「文档」「检索」 | 各主视图正常渲染、无空白页或报错横幅 | 三个导航都能进入且页面主体存在 |
| 5 | 将窗口宽度调到 375px（或用移动端视口） | 页面内容自适应，没有横向滚动条 | `scrollWidth <= innerWidth`，文字与控件不被截断 |
| 6 | 点击侧栏「登出单点登录」 | 回到未登录/解锁页，「使用单点登录」按钮再次出现 | SSO 会话确实注销；刷新页面不会自动回到已登录态 |

## 三、本次走查截图与逐张肉眼识图记录（2026-12-06）

自动化走查使用真实 Chromium，仅通过可见文字/role/label 操作控件，不调用接口绕过 GUI；
关键请求状态、console 错误与页面错误记录在 `report.json`（`verdict: PASS`）。

| 截图 | 内容 | 肉眼识图核对结论 |
|------|------|------------------|
| [01-rag-unlock-sso-button.png](../acceptance/2026-12-06-uniauth-ux/shots/01-rag-unlock-sso-button.png) | 匿名解锁页：SSO 按钮 + 备选登录表单 | 「解锁知识库工作台」居中清晰，API Key 备选输入、「解锁」与「使用单点登录」主按钮完整可读、无错位 |
| [02-uniauth-login-page.png](../acceptance/2026-12-06-uniauth-ux/shots/02-uniauth-login-page.png) | 点击 SSO 后跳转的真实 UniAuth 登录页 | 真实 UniAuth React 登录页，用户名、密码与绿色「登录」按钮布局完整 |
| [03-rag-after-sso-main.png](../acceptance/2026-12-06-uniauth-ux/shots/03-rag-after-sso-main.png) | 登录后回到 RAG `/webui/` 主界面 | 回调进入「RAG 对话」主界面，左侧栏底部显示 `单点登录用户: ... · 租户: default · TENANT_USER` 与「登出单点登录」按钮，无重叠无乱码 |
| [04-rag-core-views.png](../acceptance/2026-12-06-uniauth-ux/shots/04-rag-core-views.png) | 客户侧知识库/文档/检索主视图冒烟 | 知识库/文档/检索三个主视图均可切换并渲染主体（含上传区、搜索框、知识库筛选与侧栏状态） |
| [05-rag-mobile-375.png](../acceptance/2026-12-06-uniauth-ux/shots/05-rag-mobile-375.png) | 375px 移动端视口零横向溢出 | 汉堡菜单、检索范围堆叠选项卡、模型下拉与输入框均在 375px 内整齐排布，零横向溢出 |
| [06-rag-after-logout.png](../acceptance/2026-12-06-uniauth-ux/shots/06-rag-after-logout.png) | 登出后回到未登录/解锁页 | 点击「登出单点登录」后 `POST /api/auth/sso/logout` 返回 200，干净回到未登录解锁页且「使用单点登录」再次可见 |

报告：[report.json](../acceptance/2026-12-06-uniauth-ux/report.json)

### 本轮走查发现并修复的真实缺陷

1. **SSO 回调 CSRF Token 不一致（`RagOidcSsoController.java`）**：回调时为浏览器 `rag_csrf` Cookie 与数据库 `rag_sso_web_sessions` 生成了两个不同的随机 CSRF Token，导致登出等写操作失败；已统一为同一个 Token，复测 `POST /api/auth/sso/logout` 返回 `200`。
2. **WebUI 静态资源未同步**：同步最新 `spring-ai-rag-webui/dist/` 到 `spring-ai-rag-core/src/main/resources/static/webui/`，确保内置静态站点包含最新 SSO 入口与登出按钮。

## 四、失败时先看哪里

- `start` 打印的端口不是默认值：说明默认端口被共享进程占用，脚本已自动避让，继续用 `url` 输出的地址即可。
- 卡在 UniAuth 登录页：检查 `UNIAUTH_URL` 复用模式是否缺少客户端注册；自启模式会自动注册。
- 登录后 `403 OIDC_IDENTITY_UNBOUND`：身份绑定未写入，检查 `rag_oidc_identity_bindings` 的 issuer/subject。
- 页面样式仍是旧版：重新执行 `npm run build` 并同步 `dist/` 到 `spring-ai-rag-core/src/main/resources/static/webui/`。
