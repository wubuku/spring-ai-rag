import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { useOptionalSsoAuth, type SsoAuthContextValue } from './SsoAuthContext';
import { SsoLoginButton, SsoSessionPanel } from './SsoStatus';

vi.mock('./SsoAuthContext', () => ({
  useOptionalSsoAuth: vi.fn(),
  useSsoAuth: vi.fn(),
}));

const authenticated: SsoAuthContextValue = {
  status: 'authenticated',
  enabled: true,
  session: {
    subject: 'user-1',
    tenantId: 'tenant-a',
    roles: ['NORMAL'],
    availableTenants: ['tenant-a', 'tenant-b'],
    csrfToken: 'csrf-token',
  },
  workspaceRole: 'TENANT_USER',
  loginUrl: '/api/auth/sso/login',
  refresh: vi.fn().mockResolvedValue(undefined),
  logout: vi.fn().mockResolvedValue(undefined),
  switchTenant: vi.fn().mockResolvedValue(undefined),
};

describe('SSO status controls', () => {
  beforeEach(() => {
    vi.mocked(useOptionalSsoAuth).mockReset();
    vi.mocked(authenticated.logout).mockClear();
    vi.mocked(authenticated.switchTenant).mockClear();
  });

  it('shows a login entry only while enabled and anonymous', () => {
    vi.mocked(useOptionalSsoAuth).mockReturnValue({
      ...authenticated,
      status: 'anonymous',
      session: null,
      workspaceRole: null,
    });
    const first = render(<SsoLoginButton />);
    expect(screen.getByTestId('sso-login')).toBeInTheDocument();
    first.unmount();

    vi.mocked(useOptionalSsoAuth).mockReturnValue({
      ...authenticated, status: 'disabled', session: null, workspaceRole: null,
    });
    render(<SsoLoginButton />);
    expect(screen.queryByTestId('sso-login')).not.toBeInTheDocument();
  });

  it('shows subject/tenant state, switches tenants, and logs out', async () => {
    vi.mocked(useOptionalSsoAuth).mockReturnValue(authenticated);
    render(<SsoSessionPanel />);

    expect(screen.getByTestId('sso-session')).toBeInTheDocument();
    expect(screen.getByText('sso.session')).toBeInTheDocument();

    await act(async () => {
      fireEvent.change(screen.getByTestId('sso-tenant-select'), {
        target: { value: 'tenant-b' },
      });
      fireEvent.click(screen.getByRole('button', { name: 'sso.switch' }));
    });
    expect(authenticated.switchTenant).toHaveBeenCalledWith('tenant-b');
    await waitFor(() => expect(screen.getByTestId('sso-logout')).not.toBeDisabled());

    await act(async () => {
      fireEvent.click(screen.getByTestId('sso-logout'));
    });
    expect(authenticated.logout).toHaveBeenCalledTimes(1);
  });

  it('hides the tenant switch for single-tenant users', () => {
    vi.mocked(useOptionalSsoAuth).mockReturnValue({
      ...authenticated,
      session: { ...authenticated.session!, availableTenants: ['tenant-a'] },
    });
    render(<SsoSessionPanel />);
    expect(screen.queryByTestId('sso-tenant-select')).not.toBeInTheDocument();
    expect(screen.getByTestId('sso-logout')).toBeInTheDocument();
  });
});
