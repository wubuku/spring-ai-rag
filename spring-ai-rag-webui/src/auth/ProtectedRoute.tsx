import { Navigate, Outlet, useLocation } from 'react-router-dom';
import { useApiKeyAuth } from './ApiKeyAuthContext';
import { useOptionalSsoAuth } from './sso/SsoAuthContext';

const TENANT_USER_ALLOWED_PREFIXES = [
  '/chat',
  '/search',
  '/collections',
  '/documents',
  '/files',
];

export function tenantUserCanAccess(pathname: string): boolean {
  return TENANT_USER_ALLOWED_PREFIXES.some(prefix =>
    pathname === prefix || pathname.startsWith(`${prefix}/`));
}

export function ProtectedRoute() {
  const { isUnlocked, workspaceRole } = useApiKeyAuth();
  const sso = useOptionalSsoAuth();
  const location = useLocation();

  // SSO 会话同样算已认证；API Key 凭据优先，避免 SSO 角色覆盖 root/管理员权限。
  const ssoAuthenticated = sso?.status === 'authenticated';
  const effectiveRole = workspaceRole ?? (ssoAuthenticated ? sso.workspaceRole : null);

  if (!isUnlocked && !ssoAuthenticated) {
    return (
      <Navigate
        to="/unlock"
        replace
        state={{ from: `${location.pathname}${location.search}` }}
      />
    );
  }

  if (effectiveRole === 'TENANT_USER' && !tenantUserCanAccess(location.pathname)) {
    return <Navigate to="/chat" replace />;
  }

  return <Outlet />;
}
