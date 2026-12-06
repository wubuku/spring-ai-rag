import { useCallback, useEffect, useMemo, useState, type ReactNode } from 'react';
import type { WorkspaceRole } from '../ApiKeyAuthContext';
import { SsoAuthContext, type SsoAuthContextValue, type SsoStatus } from './SsoAuthContext';
import { ssoApi, type SsoSession } from './ssoApi';

/** SSO 角色只映射到租户工作台角色，不授予平台 root 权限。 */
function deriveWorkspaceRole(session: SsoSession | null): WorkspaceRole | null {
  if (!session) return null;
  return session.roles.some(role => role.toUpperCase() === 'ADMIN')
    ? 'TENANT_ADMIN' : 'TENANT_USER';
}

export function SsoAuthProvider({ children }: { children: ReactNode }) {
  const [status, setStatus] = useState<SsoStatus>('probing');
  const [session, setSession] = useState<SsoSession | null>(null);

  const refresh = useCallback(async () => {
    const result = await ssoApi.probe();
    if (result === null) {
      setStatus('disabled');
      setSession(null);
      return;
    }
    if (result.session) {
      setSession(result.session);
      setStatus('authenticated');
    } else {
      setSession(null);
      setStatus('anonymous');
    }
  }, []);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const logout = useCallback(async () => {
    if (!session) return;
    await ssoApi.logout(session.csrfToken);
    setSession(null);
    setStatus('anonymous');
  }, [session]);

  const switchTenant = useCallback(async (tenantId: string) => {
    if (!session) return;
    await ssoApi.switchTenant(tenantId, session.csrfToken);
    // 后端轮换 Session ID 与 CSRF token，必须重新探测才能拿到新的内存态。
    await refresh();
  }, [session, refresh]);

  const value = useMemo<SsoAuthContextValue>(() => ({
    status,
    enabled: status === 'anonymous' || status === 'authenticated',
    session,
    workspaceRole: deriveWorkspaceRole(session),
    loginUrl: ssoApi.loginUrl,
    refresh,
    logout,
    switchTenant,
  }), [status, session, refresh, logout, switchTenant]);

  return <SsoAuthContext.Provider value={value}>{children}</SsoAuthContext.Provider>;
}
