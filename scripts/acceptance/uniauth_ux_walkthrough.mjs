/**
 * UniAuth × Spring AI RAG 用户体验级走查（真实浏览器，GUI-only 操作）。
 *
 * 只用可见文字 / role / label 定位控件；不直接调用任何接口绕过 GUI。
 * 唯一的网络断言是对页面自身发出的 /api/auth/sso/session 响应做只读观察。
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(HERE, '../..');
const WEBUI_DIR = path.join(ROOT, 'spring-ai-rag-webui');
const require = createRequire(path.join(WEBUI_DIR, 'package.json'));
const { chromium } = require('playwright');

const OUT_DIR = path.join(ROOT, 'docs/acceptance/2026-12-06-uniauth-ux');
const SHOT_DIR = path.join(OUT_DIR, 'shots');
const REPORT_PATH = path.join(OUT_DIR, 'report.json');

function readState() {
  const statePath = path.join(ROOT, '.acceptance/state.env');
  if (!fs.existsSync(statePath)) return {};
  const out = {};
  for (const line of fs.readFileSync(statePath, 'utf8').split('\n')) {
    const match = /^([A-Z0-9_]+)=(.*)$/.exec(line);
    if (match) out[match[1]] = match[2];
  }
  return out;
}

const state = readState();
const RAG_BASE = (process.env.RAG_BASE || state.RAG_BASE || 'http://localhost:18181').replace(/\/$/, '');
const USER = process.env.SSO_USER || state.SSO_USER || 'rag-alice';
const PASSWORD = process.env.SSO_PASSWORD || state.SSO_PASSWORD || 'UXaccept-Pass123!';

const report = {
  startedAt: new Date().toISOString(),
  ragBase: RAG_BASE,
  user: USER,
  mode: 'real-browser-gui-only',
  viewportDesktop: { width: 1440, height: 900 },
  viewportMobile: { width: 375, height: 812 },
  steps: [],
  console_errors: [],
  page_errors: [],
  key_requests: [],
  verdict: 'INCOMPLETE',
};

function record(step, id, detail = {}) {
  report.steps.push({ step, shot: id ? path.relative(ROOT, path.join(SHOT_DIR, id)) : null, ...detail });
}

async function shot(page, id) {
  const target = path.join(SHOT_DIR, id);
  fs.mkdirSync(path.dirname(target), { recursive: true });
  await page.screenshot({ path: target, fullPage: false });
  console.log(`  shot: ${path.relative(ROOT, target)}`);
}

async function assertVisible(locator, what) {
  await locator.waitFor({ state: 'visible', timeout: 30_000 });
  const count = await locator.count();
  if (count < 1) throw new Error(`未找到可见元素：${what}`);
}

async function main() {
  fs.mkdirSync(SHOT_DIR, { recursive: true });
  const browser = await chromium.launch({ headless: true });
  const context = await browser.newContext({
    locale: 'zh-CN',
    viewport: report.viewportDesktop,
    ignoreHTTPSErrors: false,
  });
  const page = await context.newPage();

  page.on('console', msg => {
    if (msg.type() === 'error') report.console_errors.push(msg.text());
  });
  page.on('pageerror', err => report.page_errors.push(String(err)));
  page.on('response', res => {
    const url = res.url();
    if (url.includes('/api/auth/sso/') || url.includes('/oauth2/') || url.includes('/login')) {
      report.key_requests.push({ method: res.request().method(), status: res.status(), url });
    }
  });

  try {
    // 1) 匿名解锁页：SSO 按钮 + 备选 API Key 表单
    console.log('[1/6] 匿名解锁页');
    await page.goto(`${RAG_BASE}/webui/unlock`, { waitUntil: 'networkidle' });
    const ssoButton = page.getByRole('button', { name: '使用单点登录' });
    await assertVisible(ssoButton, '使用单点登录按钮');
    await assertVisible(page.getByLabel(/API Key/), '备选 API Key 表单');
    await shot(page, '01-rag-unlock-sso-button.png');
    record(1, '01-rag-unlock-sso-button.png', { result: 'SSO 按钮与备选表单均可见' });

    // 2) 点击 SSO → 真实 UniAuth 登录页
    console.log('[2/6] UniAuth 登录页');
    await Promise.all([
      page.waitForURL(url => /\/login([?]|$)/.test(new URL(url).pathname + new URL(url).search)
        || new URL(url).pathname.endsWith('/login'), { timeout: 45_000 }),
      ssoButton.click(),
    ]);
    const username = page.getByPlaceholder('用户名');
    await assertVisible(username, 'UniAuth 用户名字段');
    await assertVisible(page.getByPlaceholder('密码'), 'UniAuth 密码字段');
    await shot(page, '02-uniauth-login-page.png');
    record(2, '02-uniauth-login-page.png', { result: '已跳转到真实 UniAuth 登录页', url: page.url() });

    // 3) 填写账号 → 回调 → RAG 主界面 + 只读观察 session 探测
    console.log('[3/6] 登录并回到 RAG');
    let probeStatus = 0;
    let probeBody = null;
    const probePromise = page.waitForResponse(async res => {
      if (!res.url().includes('/api/auth/sso/session')) return false;
      probeStatus = res.status();
      try { probeBody = await res.json(); } catch { probeBody = null; }
      return true;
    }, { timeout: 60_000 }).catch(() => null);

    await username.fill(USER);
    await page.getByPlaceholder('密码').fill(PASSWORD);
    await page.locator('form').getByRole('button', { name: '登录', exact: true }).click();
    await probePromise;
    await page.waitForURL(url => new URL(url).pathname.startsWith('/webui'), { timeout: 60_000 });
    await page.waitForLoadState('networkidle');
    if (probeStatus !== 200 || !probeBody || probeBody.authenticated !== true) {
      throw new Error(`SSO 探测未通过：status=${probeStatus}, body=${JSON.stringify(probeBody)}`);
    }
    await shot(page, '03-rag-after-sso-main.png');
    record(3, '03-rag-after-sso-main.png', {
      result: '回调后进入 /webui/，session 探测 200 且 authenticated=true',
      probeStatus,
      authenticated: probeBody.authenticated,
      subject: probeBody.subject,
      tenantId: probeBody.tenantId,
    });

    // 4) 真实点击客户侧主导航
    console.log('[4/6] 主导航冒烟');
    const navChecks = [];
    const navTargets = [
      { label: '知识库', path: '/webui/collections' },
      { label: '文档', path: '/webui/documents' },
      { label: '检索', path: '/webui/search' },
    ];
    for (const { label, path: expected } of navTargets) {
      const link = page.getByRole('link', { name: label, exact: true });
      await assertVisible(link, `导航 ${label}`);
      await link.click();
      await page.waitForURL(url => new URL(url).pathname === expected, { timeout: 20_000 });
      await page.locator('main').waitFor({ state: 'visible' });
      await page.waitForLoadState('networkidle');
      navChecks.push({ label, pathname: new URL(page.url()).pathname, rendered: (await page.locator('main').count()) > 0 });
      if (label === '文档') await shot(page, '04-rag-core-views.png');
    }
    if (navChecks.some(item => !item.rendered)) throw new Error('主视图未正常渲染');
    record(4, '04-rag-core-views.png', { result: '知识库/文档/检索均可点击并渲染（截图停在文档视图）', navChecks });

    // 5) 375px 移动端零横向溢出
    console.log('[5/6] 375px 移动端');
    const mobile = await context.newPage();
    mobile.on('pageerror', err => report.page_errors.push(`[mobile] ${String(err)}`));
    await mobile.setViewportSize(report.viewportMobile);
    await mobile.goto(`${RAG_BASE}/webui/`, { waitUntil: 'networkidle' });
    const metrics = await mobile.evaluate(() => ({
      scrollWidth: document.documentElement.scrollWidth,
      innerWidth: window.innerWidth,
    }));
    if (metrics.scrollWidth > metrics.innerWidth + 1) {
      throw new Error(`375px 视口存在横向溢出：scrollWidth=${metrics.scrollWidth} > ${metrics.innerWidth}`);
    }
    await shot(mobile, '05-rag-mobile-375.png');
    record(5, '05-rag-mobile-375.png', { result: '零横向溢出', metrics });
    await mobile.close();

    // 6) SSO 登出 → 回到未登录页
    console.log('[6/6] SSO 登出');
    await page.getByRole('button', { name: '登出单点登录' }).click();
    await page.waitForURL(url => new URL(url).pathname.endsWith('/webui/unlock'), { timeout: 45_000 });
    await assertVisible(page.getByRole('button', { name: '使用单点登录' }), '登出后的 SSO 按钮');
    await shot(page, '06-rag-after-logout.png');
    record(6, '06-rag-after-logout.png', { result: '已回到未登录/解锁页，SSO 会话注销生效' });

    report.verdict = 'PASS';
  } catch (error) {
    report.verdict = 'FAIL';
    report.failure = String(error && error.stack ? error.stack : error);
    console.error(report.failure);
    process.exitCode = 1;
  } finally {
    report.finishedAt = new Date().toISOString();
    fs.writeFileSync(REPORT_PATH, JSON.stringify(report, null, 2) + '\n');
    console.log(`report: ${path.relative(ROOT, REPORT_PATH)} (${report.verdict})`);
    await browser.close();
  }
}

main().catch(error => {
  console.error(error);
  fs.mkdirSync(SHOT_DIR, { recursive: true });
  report.verdict = 'FAIL';
  report.failure = String(error);
  report.finishedAt = new Date().toISOString();
  fs.writeFileSync(REPORT_PATH, JSON.stringify(report, null, 2) + '\n');
  process.exitCode = 1;
});
