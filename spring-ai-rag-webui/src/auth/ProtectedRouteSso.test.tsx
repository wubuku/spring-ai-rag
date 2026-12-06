import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useApiKeyAuth, type ApiKeyAuthContextValue } from './ApiKeyAuthContext';
import { ProtectedRoute } from './ProtectedRoute';
import { useOptionalSsoAuth, type SsoAuthContextValue } from './sso/SsoAuthContext';

vi.mock('./ApiKeyAuthContext', () => ({ useApiKeyAuth: vi.fn() }));
vi.mock('./sso/SsoAuthContext', () => ({ useOptionalSsoAuth: vi.fn() }));

const apiKeyLocked: ApiKeyAuthContextValue = {
  identity: null,
  workspaceRole: null,
  isUnlocked: false,
  unlock: vi.fn(),
  logout: vi.fn(),
};

const ssoBase: SsoAuthContextValue = {
  status: 'authenticated',
  enabled: true,
  session: {
    subject: 'user-1',
    tenantId: 'tenant-a',
    roles: ['NORMAL'],
    availableTenants: ['tenant-a'],
    csrfToken: 'csrf-token',
  },
  workspaceRole: 'TENANT_ADMIN',
  loginUrl: '/api/auth/sso/login',
  refresh: vi.fn(),
  logout: vi.fn(),
  switchTenant: vi.fn(),
};

function renderAt(path: string) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route element={<ProtectedRoute />}>
          <Route path="/dashboard" element={<div>DASHBOARD</div>} />
          <Route path="/chat" element={<div>CHAT</div>} />
        </Route>
        <Route path="/unlock" element={<div>UNLOCK</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('ProtectedRoute with SSO', () => {
  beforeEach(() => {
    vi.mocked(useApiKeyAuth).mockReturnValue(apiKeyLocked);
    vi.mocked(useOptionalSsoAuth).mockReturnValue(ssoBase);
  });

  it('lets an SSO-authenticated admin through without an API key', () => {
    renderAt('/dashboard');
    expect(screen.getByText('DASHBOARD')).toBeInTheDocument();
    expect(screen.queryByText('UNLOCK')).not.toBeInTheDocument();
  });

  it('keeps the unlock flow when SSO is disabled or anonymous', () => {
    vi.mocked(useOptionalSsoAuth).mockReturnValue({
      ...ssoBase, status: 'disabled', enabled: false, session: null, workspaceRole: null,
    });
    renderAt('/dashboard');
    expect(screen.getByText('UNLOCK')).toBeInTheDocument();
  });

  it('still narrows navigation for an SSO tenant user', () => {
    vi.mocked(useOptionalSsoAuth).mockReturnValue({
      ...ssoBase, workspaceRole: 'TENANT_USER',
    });
    renderAt('/dashboard');
    expect(screen.getByText('CHAT')).toBeInTheDocument();
  });
});
