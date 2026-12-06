import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useApiKeyAuth, type ApiKeyAuthContextValue } from '../auth/ApiKeyAuthContext';
import { useOptionalSsoAuth, type SsoAuthContextValue } from '../auth/sso/SsoAuthContext';
import { Unlock } from './Unlock';

vi.mock('../auth/ApiKeyAuthContext', () => ({ useApiKeyAuth: vi.fn() }));
vi.mock('../auth/sso/SsoAuthContext', () => ({ useOptionalSsoAuth: vi.fn() }));

const locked: ApiKeyAuthContextValue = {
  identity: null,
  workspaceRole: null,
  isUnlocked: false,
  unlock: vi.fn(),
  logout: vi.fn(),
};

const ssoBase: SsoAuthContextValue = {
  status: 'anonymous',
  enabled: true,
  session: null,
  workspaceRole: null,
  loginUrl: '/api/auth/sso/login',
  refresh: vi.fn(),
  logout: vi.fn(),
  switchTenant: vi.fn(),
};

function renderUnlock() {
  return render(
    <MemoryRouter initialEntries={['/unlock']}>
      <Unlock />
    </MemoryRouter>,
  );
}

describe('Unlock with SSO', () => {
  beforeEach(() => {
    vi.mocked(useApiKeyAuth).mockReturnValue(locked);
    vi.mocked(useOptionalSsoAuth).mockReturnValue(ssoBase);
  });

  it('offers the SSO entry only when the probe confirmed SSO is enabled', () => {
    renderUnlock();
    expect(screen.getByTestId('sso-login')).toBeInTheDocument();
  });

  it('shows no SSO entry on the legacy path', () => {
    vi.mocked(useOptionalSsoAuth).mockReturnValue({
      ...ssoBase, status: 'disabled', enabled: false,
    });
    renderUnlock();
    expect(screen.queryByTestId('sso-login')).not.toBeInTheDocument();
  });
});
