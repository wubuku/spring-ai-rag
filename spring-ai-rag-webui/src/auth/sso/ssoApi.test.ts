import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ssoApi, SSO_BASE_URL } from './ssoApi';

function response(body: unknown, status = 200, ok = status >= 200 && status < 300): Response {
  return {
    ok,
    status,
    json: vi.fn().mockResolvedValue(body),
  } as unknown as Response;
}

describe('ssoApi', () => {
  beforeEach(() => {
    vi.stubGlobal('fetch', vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('keeps the old mode when the endpoint is missing or reports SSO disabled', async () => {
    vi.mocked(fetch).mockResolvedValueOnce(response({}, 404));
    await expect(ssoApi.probe()).resolves.toBeNull();

    vi.mocked(fetch).mockResolvedValueOnce(response({ sso_enabled: false }));
    await expect(ssoApi.probe()).resolves.toBeNull();

    vi.mocked(fetch).mockResolvedValueOnce(response({}, 503));
    await expect(ssoApi.probe()).resolves.toBeNull();
  });

  it('distinguishes enabled-but-anonymous from authenticated sessions', async () => {
    vi.mocked(fetch).mockResolvedValueOnce(response({ sso_enabled: true, authenticated: false }));
    const anonymous = await ssoApi.probe();
    expect(anonymous).toEqual({ enabled: true, session: null });

    vi.mocked(fetch).mockResolvedValueOnce(response({
      sso_enabled: true,
      authenticated: true,
      subject: 'user-1',
      tenantId: 'tenant-a',
      roles: ['NORMAL'],
      availableTenants: ['tenant-a', 'tenant-b'],
      csrfToken: 'csrf-token',
    }));
    const authenticated = await ssoApi.probe();
    expect(authenticated?.session?.tenantId).toBe('tenant-a');
    expect(authenticated?.session?.availableTenants).toEqual(['tenant-a', 'tenant-b']);
  });

  it('fails closed when an authenticated response has no CSRF token', async () => {
    vi.mocked(fetch).mockResolvedValueOnce(response({
      sso_enabled: true,
      authenticated: true,
      subject: 'user-1',
      tenantId: 'tenant-a',
    }));
    await expect(ssoApi.probe()).resolves.toEqual({ enabled: true, session: null });
  });

  it('uses HttpOnly cookies and an in-memory CSRF header for writes', async () => {
    const setItem = vi.spyOn(Storage.prototype, 'setItem');
    vi.mocked(fetch).mockResolvedValue(response({}));

    await ssoApi.logout('csrf-token');
    expect(fetch).toHaveBeenCalledWith(`${SSO_BASE_URL}/logout`, {
      method: 'POST',
      credentials: 'include',
      headers: {
        Accept: 'application/json',
        'Content-Type': 'application/json',
        'X-CSRF-Token': 'csrf-token',
      },
      body: undefined,
    });

    await ssoApi.switchTenant('tenant-b', 'csrf-token');
    expect(fetch).toHaveBeenLastCalledWith(`${SSO_BASE_URL}/switch-tenant`, {
      method: 'POST',
      credentials: 'include',
      headers: {
        Accept: 'application/json',
        'Content-Type': 'application/json',
        'X-CSRF-Token': 'csrf-token',
      },
      body: JSON.stringify({ tenantId: 'tenant-b' }),
    });
    expect(setItem).not.toHaveBeenCalled();
  });

  it('rejects failed writes so the UI can show an error', async () => {
    vi.mocked(fetch).mockResolvedValue(response({}, 403));
    await expect(ssoApi.logout('stale')).rejects.toThrow('SSO_/logout_FAILED');
  });
});
