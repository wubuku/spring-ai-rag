/**
 * 宿主层 OIDC BFF 的浏览器客户端。
 *
 * 这里刻意不用 apiClient：全局 axios 拦截器会在 401 时清空 API Key 并写入过期提示，
 * 而 SSO 探测的 401/404 恰恰是「未开启 / 未登录」的正常状态，不能污染既有凭据链路。
 * 所有请求只带 HttpOnly Cookie（credentials: include）；CSRF token 由调用方从内存传入，
 * 绝不写入 localStorage / sessionStorage。
 */

export const SSO_BASE_URL = '/api/auth/sso';

export interface SsoSession {
  subject: string;
  tenantId: string;
  roles: string[];
  availableTenants: string[];
  /** 只在内存中保存，写入请求时通过 X-CSRF-Token 回传。 */
  csrfToken: string;
}

export interface SsoProbe {
  sso_enabled: boolean;
  authenticated: boolean;
  subject?: string;
  tenantId?: string;
  roles?: string[];
  availableTenants?: string[];
  csrfToken?: string;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function parseSession(value: SsoProbe): SsoSession | null {
  if (!value.authenticated) return null;
  if (typeof value.subject !== 'string' || typeof value.tenantId !== 'string'
      || typeof value.csrfToken !== 'string' || !value.csrfToken) {
    // authenticated=true 却没有 CSRF token 时按未登录处理（fail closed）。
    return null;
  }
  return {
    subject: value.subject,
    tenantId: value.tenantId,
    roles: Array.isArray(value.roles) ? value.roles.filter(r => typeof r === 'string') : [],
    availableTenants: Array.isArray(value.availableTenants)
      ? value.availableTenants.filter(t => typeof t === 'string')
      : [value.tenantId],
    csrfToken: value.csrfToken,
  };
}

/** 探测返回 null 表示「SSO 未启用」：旧后端 404、非 2xx 或 sso_enabled=false 都fail closed。 */
async function probe(): Promise<{ enabled: true; session: SsoSession | null } | null> {
  let response: Response;
  try {
    response = await fetch(`${SSO_BASE_URL}/session`, {
      method: 'GET',
      credentials: 'include',
      headers: { Accept: 'application/json' },
    });
  } catch {
    return null;
  }
  if (!response.ok) return null;
  let body: unknown;
  try {
    body = await response.json();
  } catch {
    return null;
  }
  if (!isRecord(body) || body.sso_enabled !== true) return null;
  const probe = body as unknown as SsoProbe;
  return { enabled: true, session: parseSession(probe) };
}

async function post(path: string, csrfToken: string, body?: unknown): Promise<void> {
  const response = await fetch(`${SSO_BASE_URL}${path}`, {
    method: 'POST',
    credentials: 'include',
    headers: {
      Accept: 'application/json',
      'Content-Type': 'application/json',
      'X-CSRF-Token': csrfToken,
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  if (!response.ok) {
    throw new Error(`SSO_${path}_FAILED`);
  }
}

export const ssoApi = {
  /** 登录是整页跳转：授权码流程由 BFF 完成，前端看不到任何 token。 */
  loginUrl: `${SSO_BASE_URL}/login`,
  probe,
  logout: (csrfToken: string) => post('/logout', csrfToken),
  switchTenant: (tenantId: string, csrfToken: string) =>
    post('/switch-tenant', csrfToken, { tenantId }),
};
