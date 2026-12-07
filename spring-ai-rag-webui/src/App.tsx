import { BrowserRouter, Routes, Route, Navigate } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { lazy, Suspense } from 'react';
import { useTranslation } from 'react-i18next';
import { Layout } from './components/Layout/Layout';
import { ToastProvider } from './components/Toast';
import { ApiKeyAuthProvider } from './auth/ApiKeyAuthProvider';
import { SsoAuthProvider } from './auth/sso/SsoAuthProvider';
import { ProtectedRoute } from './auth/ProtectedRoute';
import { useApiKeyAuth } from './auth/ApiKeyAuthContext';
import { ThemeProvider } from './design-system/ThemeProvider';
import { STALE_TIME_MS } from './utils/timing';

// Route-level code splitting: each page becomes a separate chunk.
// Lazy-loaded pages are split into their own JS files by Vite,
// dramatically reducing the initial bundle size (721KB → per-route chunks).
const Dashboard = lazy(() => import('./pages/Dashboard').then(m => ({ default: m.Dashboard })));
const Documents = lazy(() => import('./pages/Documents').then(m => ({ default: m.Documents })));
const Collections = lazy(() => import('./pages/Collections').then(m => ({ default: m.Collections })));
const Chat = lazy(() => import('./pages/Chat').then(m => ({ default: m.Chat })));
const Search = lazy(() => import('./pages/Search').then(m => ({ default: m.Search })));
const Metrics = lazy(() => import('./pages/Metrics').then(m => ({ default: m.Metrics })));
const Alerts = lazy(() => import('./pages/Alerts').then(m => ({ default: m.Alerts })));
const ABTest = lazy(() => import('./pages/ABTest').then(m => ({ default: m.ABTest })));
const ApiKeys = lazy(() => import('./pages/ApiKeys').then(m => ({ default: m.ApiKeys })));
const Settings = lazy(() => import('./pages/Settings').then(m => ({ default: m.Settings })));
const Files = lazy(() => import('./pages/Files').then(m => ({ default: m.Files })));
const Evaluation = lazy(() => import('./pages/Evaluation').then(m => ({ default: m.Evaluation })));
const Embeddings = lazy(() => import('./pages/Embeddings').then(m => ({ default: m.Embeddings })));
const DigitalTwins = lazy(() => import('./pages/DigitalTwins').then(m => ({ default: m.DigitalTwins })));
const NotFound = lazy(() => import('./pages/NotFound').then(m => ({ default: m.NotFound })));
// 解锁页只在未登录时出现，代码和样式都不该进入登录后的首屏。
const Unlock = lazy(() => import('./pages/Unlock').then(m => ({ default: m.Unlock })));

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: STALE_TIME_MS,
      retry: 1,
    },
  },
});

/**
 * Fallback rendered while a lazy page chunk is loading.
 * Simple spinner for minimal JS overhead during initial load.
 */
function PageFallback() {
  const { t } = useTranslation();
  return (
    <div
      style={{
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        minHeight: '320px',
        color: 'var(--color-text-muted)',
        fontSize: '0.875rem',
        gap: '0.5rem',
      }}
    >
      <span>{t('common.loading')}</span>
    </div>
  );
}

function WorkspaceHome() {
  const { workspaceRole } = useApiKeyAuth();
  return <Navigate to={workspaceRole === 'TENANT_USER' ? 'chat' : 'dashboard'} replace />;
}

export default function App() {
  return (
    <ThemeProvider>
      <QueryClientProvider client={queryClient}>
        <ToastProvider>
          <BrowserRouter basename="/webui">
            <ApiKeyAuthProvider>
            <SsoAuthProvider>
            <Routes>
              <Route
                path="/unlock"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Unlock />
                  </Suspense>
                }
              />
              <Route element={<ProtectedRoute />}>
                <Route path="/" element={<Layout />}>
                  <Route index element={<WorkspaceHome />} />
              <Route
                path="dashboard"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Dashboard />
                  </Suspense>
                }
              />
              <Route
                path="documents"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Documents />
                  </Suspense>
                }
              />
              <Route
                path="collections"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Collections />
                  </Suspense>
                }
              />
              <Route
                path="chat"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Chat />
                  </Suspense>
                }
              />
              <Route
                path="chat/:sessionId"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Chat />
                  </Suspense>
                }
              />
              <Route
                path="search"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Search />
                  </Suspense>
                }
              />
              <Route
                path="metrics"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Metrics />
                  </Suspense>
                }
              />
              <Route
                path="evaluation"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Evaluation />
                  </Suspense>
                }
              />
              <Route
                path="embeddings"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Embeddings />
                  </Suspense>
                }
              />
              <Route
                path="alerts"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Alerts />
                  </Suspense>
                }
              />
              <Route
                path="abtest"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <ABTest />
                  </Suspense>
                }
              />
              <Route
                path="abtest/:experimentId"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <ABTest />
                  </Suspense>
                }
              />
              <Route
                path="api-keys"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <ApiKeys />
                  </Suspense>
                }
              />
              <Route
                path="digital-twins"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <DigitalTwins />
                  </Suspense>
                }
              />
              <Route
                path="digital-twins/:profileKey"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <DigitalTwins />
                  </Suspense>
                }
              />
              <Route
                path="files"
                element={
                  <Suspense fallback={<PageFallback />}>
                    <Files />
                  </Suspense>
                }
              />
                  <Route
                    path="settings"
                    element={
                      <Suspense fallback={<PageFallback />}>
                        <Settings />
                      </Suspense>
                    }
                  />
                  {/* 未知路径保留在受保护布局内：导航仍可用，用户能自己走出去，
                      而不是被静默重定向到一个并不相关的页面。 */}
                  <Route
                    path="*"
                    element={
                      <Suspense fallback={<PageFallback />}>
                        <NotFound />
                      </Suspense>
                    }
                  />
                </Route>
              </Route>
            </Routes>
            </SsoAuthProvider>
          </ApiKeyAuthProvider>
        </BrowserRouter>
      </ToastProvider>
      </QueryClientProvider>
    </ThemeProvider>
  );
}
