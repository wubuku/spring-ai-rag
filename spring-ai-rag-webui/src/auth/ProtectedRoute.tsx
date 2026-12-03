import { Navigate, Outlet, useLocation } from 'react-router-dom';
import { useApiKeyAuth } from './ApiKeyAuthContext';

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
  const location = useLocation();

  if (!isUnlocked) {
    return (
      <Navigate
        to="/unlock"
        replace
        state={{ from: `${location.pathname}${location.search}` }}
      />
    );
  }

  if (workspaceRole === 'TENANT_USER' && !tenantUserCanAccess(location.pathname)) {
    return <Navigate to="/chat" replace />;
  }

  return <Outlet />;
}
