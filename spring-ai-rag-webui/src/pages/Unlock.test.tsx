import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Routes, Route } from 'react-router-dom';
import { Unlock } from './Unlock';
import {
  ApiKeyAuthContext,
  type ApiKeyAuthContextValue,
  type WorkspaceRole,
} from '../auth/ApiKeyAuthContext';
import { ApiRequestError } from '../api/client';

const mockUnlock = vi.fn();

function renderUnlock(options?: {
  isUnlocked?: boolean;
  from?: string;
  workspaceRole?: WorkspaceRole | null;
}) {
  const value: ApiKeyAuthContextValue = {
    identity: null,
    workspaceRole: options?.workspaceRole ?? null,
    isUnlocked: options?.isUnlocked ?? false,
    unlock: mockUnlock,
    logout: vi.fn(),
  };
  return render(
    <ApiKeyAuthContext.Provider value={value}>
      <MemoryRouter
        initialEntries={[
          {
            pathname: '/unlock',
            state: options?.from ? { from: options.from } : undefined,
          },
        ]}
      >
        <Routes>
          <Route path="/unlock" element={<Unlock />} />
          <Route path="/dashboard" element={<div>dashboard-page</div>} />
          <Route path="/chat" element={<div>chat-page</div>} />
          <Route path="/collections" element={<div>collections-page</div>} />
        </Routes>
      </MemoryRouter>
    </ApiKeyAuthContext.Provider>,
  );
}

describe('Unlock', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('redirects to dashboard immediately when already unlocked on entry', () => {
    renderUnlock({ isUnlocked: true, workspaceRole: 'ROOT' });
    expect(screen.getByText('dashboard-page')).toBeInTheDocument();
    expect(screen.queryByTestId('root-api-key')).not.toBeInTheDocument();
  });

  it('redirects an already-unlocked tenant user to chat', () => {
    renderUnlock({ isUnlocked: true, workspaceRole: 'TENANT_USER' });
    expect(screen.getByText('chat-page')).toBeInTheDocument();
    expect(screen.queryByTestId('root-api-key')).not.toBeInTheDocument();
  });

  it('keeps tenant admins on the dashboard when already unlocked', () => {
    renderUnlock({ isUnlocked: true, workspaceRole: 'TENANT_ADMIN' });
    expect(screen.getByText('dashboard-page')).toBeInTheDocument();
  });

  it('renders the unlock form with password input and disabled submit when empty', () => {
    renderUnlock();

    const input = screen.getByTestId('root-api-key');
    expect(input).toHaveAttribute('type', 'password');
    expect(input).toHaveAccessibleName('unlock.rootApiKey');

    expect(screen.getByRole('button', { name: 'unlock.submit' })).toBeDisabled();
  });

  it('submits the key and returns to the originating page after unlock', async () => {
    const user = userEvent.setup();
    mockUnlock.mockResolvedValueOnce('ROOT');
    renderUnlock({ from: '/collections' });

    await user.type(screen.getByTestId('root-api-key'), 'root-key-1');
    await user.click(screen.getByRole('button', { name: 'unlock.submit' }));

    expect(mockUnlock).toHaveBeenCalledWith('root-key-1');
    expect(await screen.findByText('collections-page')).toBeInTheDocument();
    expect(screen.queryByTestId('root-api-key')).not.toBeInTheDocument();
  });

  it('navigates to dashboard when no origin was recorded', async () => {
    const user = userEvent.setup();
    mockUnlock.mockResolvedValueOnce('ROOT');
    renderUnlock();

    await user.type(screen.getByTestId('root-api-key'), 'root-key-2');
    await user.click(screen.getByRole('button', { name: 'unlock.submit' }));

    expect(await screen.findByText('dashboard-page')).toBeInTheDocument();
  });
  it('navigates to chat when a tenant user unlocks without an origin', async () => {
    const user = userEvent.setup();
    mockUnlock.mockResolvedValueOnce('TENANT_USER');
    renderUnlock();

    await user.type(screen.getByTestId('root-api-key'), 'tenant-user-key');
    await user.click(screen.getByRole('button', { name: 'unlock.submit' }));

    expect(await screen.findByText('chat-page')).toBeInTheDocument();
    expect(screen.queryByTestId('root-api-key')).not.toBeInTheDocument();
  });

  it('shows an alert and keeps the form when the key is rejected', async () => {
    const user = userEvent.setup();
    mockUnlock.mockRejectedValueOnce(new Error('rejected'));
    renderUnlock();

    await user.type(screen.getByTestId('root-api-key'), 'bad-key');
    await user.click(screen.getByRole('button', { name: 'unlock.submit' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('unlock.invalidKey');
    expect(screen.getByTestId('root-api-key')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByTestId('root-api-key')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'unlock.submit' })).toBeEnabled();
  });

  it('maps suspended and disabled tenant states to distinct messages', async () => {
    const user = userEvent.setup();
    mockUnlock.mockRejectedValueOnce(new Error('TENANT_SUSPENDED'));
    const view = renderUnlock();
    await user.type(screen.getByTestId('root-api-key'), 'tenant-key');
    await user.click(screen.getByRole('button', { name: 'unlock.submit' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('unlock.tenantSuspended');
    view.unmount();

    const disabledView = renderUnlock();
    mockUnlock.mockRejectedValueOnce(new Error('TENANT_DISABLED'));
    await user.type(screen.getByTestId('root-api-key'), 'tenant-key');
    await user.click(screen.getByRole('button', { name: 'unlock.submit' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('unlock.tenantDisabled');
    disabledView.unmount();

    const inactiveView = renderUnlock();
    mockUnlock.mockRejectedValueOnce(new ApiRequestError('TENANT_INACTIVE', {
      status: 403,
      reason: 'TENANT_INACTIVE',
    }));
    await user.type(screen.getByTestId('root-api-key'), 'tenant-key');
    await user.click(screen.getByRole('button', { name: 'unlock.submit' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('unlock.tenantInactive');
    inactiveView.unmount();
  });
});
