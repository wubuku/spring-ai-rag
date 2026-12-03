import { createContext, useContext } from 'react';
import type { ApiKeyIdentity } from '../api/auth';

export type WorkspaceRole = 'ROOT' | 'TENANT_ADMIN' | 'TENANT_USER';

export interface ApiKeyAuthContextValue {
  identity: ApiKeyIdentity | null;
  workspaceRole: WorkspaceRole | null;
  isUnlocked: boolean;
  unlock: (credential: string) => Promise<WorkspaceRole>;
  logout: () => void;
}

export const ApiKeyAuthContext = createContext<ApiKeyAuthContextValue | null>(null);

export function useApiKeyAuth(): ApiKeyAuthContextValue {
  const context = useContext(ApiKeyAuthContext);
  if (!context) {
    throw new Error('useApiKeyAuth must be used within ApiKeyAuthProvider');
  }
  return context;
}

/** 页面级可选读取：独立组件测试可省略 Provider，生产路由仍由 Provider 包裹。 */
export function useOptionalApiKeyAuth(): ApiKeyAuthContextValue | null {
  return useContext(ApiKeyAuthContext);
}
