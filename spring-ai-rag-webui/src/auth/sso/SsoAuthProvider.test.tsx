import { act, render, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { SsoAuthProvider } from './SsoAuthProvider';
import { useSsoAuth, type SsoAuthContextValue } from './SsoAuthContext';
import { ssoApi, type SsoSession } from './ssoApi';

vi.mock('./ssoApi', () => ({
  ssoApi: {
    loginUrl: '/api/auth/sso/login',
    probe: vi.fn(),
    logout: vi.fn(),
    switchTenant: vi.fn(),
  },
}));

const session: SsoSession = {
  subject: 'user-1',
  tenantId: 'tenant-a',
  roles: ['NORMAL'],
  availableTenants: ['tenant-a', 'tenant-b'],
  csrfToken: 'csrf-token',
};

let captured: SsoAuthContextValue | null = null;

function Probe() {
  captured = useSsoAuth();
  return null;
}

function renderProvider() {
  return render(<SsoAuthProvider><Probe /></SsoAuthProvider>);
}

describe('SsoAuthProvider', () => {
  beforeEach(() => {
    vi.mocked(ssoApi.probe).mockReset();
    vi.mocked(ssoApi.logout).mockReset();
    vi.mocked(ssoApi.switchTenant).mockReset();
    captured = null;
  });

  it('probes once on startup and stays disabled when SSO is absent', async () => {
    vi.mocked(ssoApi.probe).mockResolvedValue(null);
    renderProvider();
    await waitFor(() => expect(captured?.status).toBe('disabled'));
    expect(captured?.enabled).toBe(false);
    expect(captured?.session).toBeNull();
    expect(ssoApi.probe).toHaveBeenCalledTimes(1);
  });

  it('exposes the login entry for an enabled but anonymous session', async () => {
    vi.mocked(ssoApi.probe).mockResolvedValue({ enabled: true, session: null });
    renderProvider();
    await waitFor(() => expect(captured?.status).toBe('anonymous'));
    expect(captured?.enabled).toBe(true);
    expect(captured?.loginUrl).toBe('/api/auth/sso/login');
  });

  it('maps SSO roles to a tenant workspace role without root authority', async () => {
    vi.mocked(ssoApi.probe).mockResolvedValue({ enabled: true, session });
    renderProvider();
    await waitFor(() => expect(captured?.status).toBe('authenticated'));
    expect(captured?.workspaceRole).toBe('TENANT_USER');
    expect(captured?.session?.csrfToken).toBe('csrf-token');
  });

  it('clears the in-memory session on logout', async () => {
    vi.mocked(ssoApi.probe).mockResolvedValue({ enabled: true, session });
    vi.mocked(ssoApi.logout).mockResolvedValue(undefined);
    renderProvider();
    await waitFor(() => expect(captured?.status).toBe('authenticated'));

    await act(async () => { await captured!.logout(); });
    expect(ssoApi.logout).toHaveBeenCalledWith('csrf-token');
    expect(captured?.status).toBe('anonymous');
    expect(captured?.session).toBeNull();
  });

  it('refreshes state after switching tenants so the rotated CSRF token is used', async () => {
    vi.mocked(ssoApi.probe)
      .mockResolvedValueOnce({ enabled: true, session })
      .mockResolvedValueOnce({
        enabled: true,
        session: { ...session, tenantId: 'tenant-b', csrfToken: 'new-csrf' },
      });
    vi.mocked(ssoApi.switchTenant).mockResolvedValue(undefined);
    renderProvider();
    await waitFor(() => expect(captured?.session?.tenantId).toBe('tenant-a'));

    await act(async () => { await captured!.switchTenant('tenant-b'); });
    expect(ssoApi.switchTenant).toHaveBeenCalledWith('tenant-b', 'csrf-token');
    expect(captured?.session?.tenantId).toBe('tenant-b');
    expect(captured?.session?.csrfToken).toBe('new-csrf');
  });
});
