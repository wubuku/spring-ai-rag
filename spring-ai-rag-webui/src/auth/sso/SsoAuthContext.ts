import { createContext, useContext } from 'react';
import type { WorkspaceRole } from '../ApiKeyAuthContext';
import type { SsoSession } from './ssoApi';

/** probing → disabled/anonymous/authenticated；旧后端或无 Cookie 时不会误判为已登录。 */
export type SsoStatus = 'probing' | 'disabled' | 'anonymous' | 'authenticated';

export interface SsoAuthContextValue {
  status: SsoStatus;
  enabled: boolean;
  session: SsoSession | null;
  workspaceRole: WorkspaceRole | null;
  loginUrl: string;
  refresh: () => Promise<void>;
  logout: () => Promise<void>;
  switchTenant: (tenantId: string) => Promise<void>;
}

export const SsoAuthContext = createContext<SsoAuthContextValue | null>(null);

export function useSsoAuth(): SsoAuthContextValue {
  const context = useContext(SsoAuthContext);
  if (!context) {
    throw new Error('useSsoAuth must be used within SsoAuthProvider');
  }
  return context;
}

/** 页面级可选读取：独立组件测试可省略 Provider，生产路由由 Provider 包裹。 */
export function useOptionalSsoAuth(): SsoAuthContextValue | null {
  return useContext(SsoAuthContext);
}
