import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { Outlet, NavLink, useLocation, useNavigationType } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import {
  Bell,
  Bot,
  ChartColumn,
  CircleCheck,
  Dna,
  FileText,
  FlaskConical,
  KeyRound,
  LayoutDashboard,
  Library,
  LogOut,
  Menu,
  MessageSquare,
  Package,
  PanelLeftClose,
  PanelLeftOpen,
  Search,
  Settings,
  X,
  type LucideIcon,
} from 'lucide-react';
import { ErrorBoundary } from '../ErrorBoundary';
import { ThemeToggle } from '../ThemeToggle';
import { UpdateAvailableBanner } from '../UpdateAvailableBanner/UpdateAvailableBanner';
import { IconButton } from '../ui/IconButton';
import { Tooltip } from '../ui/Tooltip';
import { useApiKeyAuth } from '../../auth/ApiKeyAuthContext';
import { useOptionalSsoAuth } from '../../auth/sso/SsoAuthContext';
import { SsoSessionPanel } from '../../auth/sso/SsoStatus';
import {
  readWorkspaceState,
  rememberRoute,
  rememberedRoute,
  writeWorkspaceState,
  type TopLevelRoute,
} from '../../utils/workspaceState';
import styles from './Layout.module.css';

// Navigation icons come from one tree-shaken icon set. Emoji rendered at
// different metrics and weights across platforms, which made the sidebar
// unstable; every icon is decorative and the link text carries the name.
const NAV_GROUPS: {
  labelKey: string;
  items: { to: string; labelKey: string; Icon: LucideIcon }[];
}[] = [
  {
    labelKey: 'nav.groupWorkspace',
    items: [
      { to: '/dashboard', labelKey: 'nav.dashboard', Icon: LayoutDashboard },
      { to: '/digital-twins', labelKey: 'nav.digitalTwins', Icon: Bot },
      { to: '/chat', labelKey: 'nav.chat', Icon: MessageSquare },
      { to: '/search', labelKey: 'nav.search', Icon: Search },
    ],
  },
  {
    labelKey: 'nav.groupKnowledge',
    items: [
      { to: '/documents', labelKey: 'nav.documents', Icon: FileText },
      { to: '/collections', labelKey: 'nav.collections', Icon: Library },
      { to: '/files', labelKey: 'nav.files', Icon: Package },
      { to: '/embeddings', labelKey: 'nav.embeddings', Icon: Dna },
    ],
  },
  {
    labelKey: 'nav.groupOperations',
    items: [
      { to: '/metrics', labelKey: 'nav.metrics', Icon: ChartColumn },
      { to: '/evaluation', labelKey: 'nav.evaluation', Icon: CircleCheck },
      { to: '/abtest', labelKey: 'nav.abtest', Icon: FlaskConical },
      { to: '/alerts', labelKey: 'nav.alerts', Icon: Bell },
    ],
  },
  {
    labelKey: 'nav.groupGovernance',
    items: [
      { to: '/api-keys', labelKey: 'nav.apiKeys', Icon: KeyRound },
      { to: '/settings', labelKey: 'nav.settings', Icon: Settings },
    ],
  },
];

const TENANT_USER_NAV_PATHS = new Set([
  '/chat',
  '/search',
  '/collections',
  '/documents',
  '/files',
]);

const MOBILE_BREAKPOINT = 768;
const SIDEBAR_LAYOUT_STATE_KEY = 'sidebar-layout';
const DEFAULT_SIDEBAR_WIDTH = 220;
const MIN_SIDEBAR_WIDTH = 180;
const MAX_SIDEBAR_WIDTH = 360;
const COLLAPSED_SIDEBAR_WIDTH = 64;

interface SidebarLayoutState {
  width: number;
  collapsed: boolean;
}

function clampSidebarWidth(width: number): number {
  return Math.min(Math.max(Math.round(width), MIN_SIDEBAR_WIDTH), MAX_SIDEBAR_WIDTH);
}

function isSidebarLayoutState(value: unknown): value is SidebarLayoutState {
  if (!value || typeof value !== 'object') return false;
  const candidate = value as { width?: unknown; collapsed?: unknown };
  return (
    Number.isInteger(candidate.width) &&
    Number(candidate.width) >= MIN_SIDEBAR_WIDTH &&
    Number(candidate.width) <= MAX_SIDEBAR_WIDTH &&
    typeof candidate.collapsed === 'boolean'
  );
}

export function Layout() {
  const { t } = useTranslation();
  const { identity, workspaceRole, logout } = useApiKeyAuth();
  const sso = useOptionalSsoAuth();
  // SSO 主体只映射到租户角色；API Key 身份存在时优先保留既有导航语义。
  const effectiveRole = workspaceRole ?? (sso?.status === 'authenticated'
    ? sso.workspaceRole : null);
  const location = useLocation();
  const navigationType = useNavigationType();
  const mainRef = useRef<HTMLElement>(null);
  const mobileMenuButtonRef = useRef<HTMLButtonElement>(null);
  const mobileDrawerWasOpenRef = useRef(false);
  // 每条浏览历史记录（location.key）各自记住滚动位置。前进/后退（POP）
  // 回到一条旧记录时恢复；普通跳转（PUSH/REPLACE）回到顶部。
  const activeHistoryKeyRef = useRef(location.key);
  const scrollPositionsRef = useRef<Map<string, number>>(new Map());
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const [isMobile, setIsMobile] = useState(window.innerWidth < MOBILE_BREAKPOINT);
  const [sidebarWidth, setSidebarWidth] = useState(
    () => readWorkspaceState(SIDEBAR_LAYOUT_STATE_KEY, isSidebarLayoutState)?.width ?? DEFAULT_SIDEBAR_WIDTH,
  );
  const [sidebarCollapsed, setSidebarCollapsed] = useState(
    () => readWorkspaceState(SIDEBAR_LAYOUT_STATE_KEY, isSidebarLayoutState)?.collapsed ?? false,
  );
  const [isResizingSidebar, setIsResizingSidebar] = useState(false);
  const resizeStateRef = useRef<{
    pointerId: number;
    startX: number;
    startWidth: number;
  } | null>(null);
  // Bumped after each route memory write so nav link hrefs re-read the
  // freshly stored query instead of rendering a stale snapshot.
  const [routeMemoryVersion, setRouteMemoryVersion] = useState(0);

  useEffect(() => {
    const handleResize = () => {
      const mobile = window.innerWidth < MOBILE_BREAKPOINT;
      setIsMobile(mobile);
      if (!mobile) {
        setSidebarOpen(false); // Close sidebar when resizing to desktop
      }
    };

    window.addEventListener('resize', handleResize);
    return () => window.removeEventListener('resize', handleResize);
  }, []);

  useEffect(() => {
    writeWorkspaceState(SIDEBAR_LAYOUT_STATE_KEY, {
      width: sidebarWidth,
      collapsed: sidebarCollapsed,
    });
  }, [sidebarWidth, sidebarCollapsed]);

  useEffect(() => {
    // The trigger is unmounted while the drawer is open so it cannot paint
    // above the backdrop. Remounting alone drops focus; restore it on close
    // for keyboard and screen-reader users, without stealing focus on initial
    // page load or after resizing from desktop.
    if (!isMobile) {
      mobileDrawerWasOpenRef.current = false;
      return;
    }
    if (sidebarOpen) {
      mobileDrawerWasOpenRef.current = true;
      return;
    }
    if (!mobileDrawerWasOpenRef.current) return;
    mobileDrawerWasOpenRef.current = false;
    const frame = window.requestAnimationFrame(() => mobileMenuButtonRef.current?.focus());
    return () => window.cancelAnimationFrame(frame);
  }, [isMobile, sidebarOpen]);

  useEffect(() => {
    rememberRoute(location.pathname, location.search);
    setRouteMemoryVersion(version => version + 1);
  }, [location.pathname, location.search]);

  // 记录当前历史条目的滚动位置。滚动容器是 <main>；window 只在页面
  // 本身可滚动时才有值，两处都记以防不同布局下滚动条落在不同元素上。
  useEffect(() => {
    const main = mainRef.current;
    if (!main) return;
    const record = () => {
      scrollPositionsRef.current.set(activeHistoryKeyRef.current, main.scrollTop);
    };
    main.addEventListener('scroll', record, { passive: true });
    return () => main.removeEventListener('scroll', record);
  }, []);

  useLayoutEffect(() => {
    const main = mainRef.current;
    if (!main) return;

    const restore = navigationType === 'POP'
      ? scrollPositionsRef.current.get(location.key) ?? 0
      : 0;

    const apply = () => {
      main.scrollTop = restore;
      main.scrollLeft = 0;
      document.documentElement.scrollTop = 0;
      document.documentElement.scrollLeft = 0;
      document.body.scrollTop = 0;
      document.body.scrollLeft = 0;
    };
    activeHistoryKeyRef.current = location.key;
    apply();
    // 后退/前进时页面数据可能来自缓存并同步渲染，也可能要等一拍才撑开高度；
    // 再补一帧让 `scrollTop = restore` 不被较小的瞬时高度截断。
    const frame = window.requestAnimationFrame(apply);
    return () => window.cancelAnimationFrame(frame);
  }, [location.key, location.pathname, location.search, navigationType]);

  // Close sidebar when navigating on mobile
  const handleNavClick = () => {
    if (isMobile) {
      setSidebarOpen(false);
    }
  };

  const handleResizerPointerDown = useCallback((
    event: React.PointerEvent<HTMLDivElement>,
  ) => {
    if (event.button !== 0) return;
    event.preventDefault();
    event.currentTarget.setPointerCapture?.(event.pointerId);
    resizeStateRef.current = {
      pointerId: event.pointerId,
      startX: event.clientX,
      startWidth: sidebarWidth,
    };
    setIsResizingSidebar(true);
  }, [sidebarWidth]);

  const handleResizerPointerMove = useCallback((
    event: React.PointerEvent<HTMLDivElement>,
  ) => {
    const resizeState = resizeStateRef.current;
    if (!resizeState || resizeState.pointerId !== event.pointerId) return;
    setSidebarWidth(clampSidebarWidth(resizeState.startWidth + event.clientX - resizeState.startX));
  }, []);

  const stopSidebarResize = useCallback((
    event: React.PointerEvent<HTMLDivElement>,
  ) => {
    const resizeState = resizeStateRef.current;
    if (!resizeState || resizeState.pointerId !== event.pointerId) return;
    if (event.currentTarget.hasPointerCapture?.(event.pointerId)) {
      event.currentTarget.releasePointerCapture(event.pointerId);
    }
    resizeStateRef.current = null;
    setIsResizingSidebar(false);
  }, []);

  const handleResizerKeyDown = useCallback((
    event: React.KeyboardEvent<HTMLDivElement>,
  ) => {
    const step = event.shiftKey ? 48 : 16;
    let nextWidth: number | null = null;
    if (event.key === 'ArrowLeft') nextWidth = sidebarWidth - step;
    if (event.key === 'ArrowRight') nextWidth = sidebarWidth + step;
    if (event.key === 'Home') nextWidth = MIN_SIDEBAR_WIDTH;
    if (event.key === 'End') nextWidth = MAX_SIDEBAR_WIDTH;
    if (nextWidth === null) return;
    event.preventDefault();
    setSidebarWidth(clampSidebarWidth(nextWidth));
  }, [sidebarWidth]);

  const rememberedRouteFor = (route: string) => {
    // routeMemoryVersion 仅作为依赖，确保 sessionStorage 更新后重算 href。
    void routeMemoryVersion;
    return rememberedRoute(route as TopLevelRoute);
  };

  const isCollapsedDesktop = !isMobile && sidebarCollapsed;
  const tenantReadOnlySummary = identity
    ? t('tenant.readOnly', {
      tenantId: identity.tenantId ?? 'default',
      mode: identity.tenantMode ?? 'SINGLE',
      status: identity.tenantStatus ?? 'ACTIVE',
      role: effectiveRole ?? 'TENANT_USER',
      restrictedCollectionCount:
        identity.allowedCollectionKeys?.length ?? 0,
    })
    : '';
  const tenantReadOnlyDetail = identity
    ? t('tenant.readOnlyDetail', {
      tenantId: identity.tenantId ?? 'default',
      mode: identity.tenantMode ?? 'SINGLE',
      status: identity.tenantStatus ?? 'ACTIVE',
      role: effectiveRole ?? 'TENANT_USER',
      restrictedCollectionCount:
        identity.allowedCollectionKeys?.length ?? 0,
    })
    : '';

  return (
    <div className={`${styles.layout} ${isResizingSidebar ? styles.resizing : ''}`}>
      {/* Mobile overlay */}
      {isMobile && sidebarOpen && (
        // 纯点击遮罩：关闭侧栏的可键盘路径是侧栏内的 IconButton，
        // 这个 div 只是鼠标用户的点外面快捷方式，对读屏没有任何信息量。
        <div className={styles.overlay} onClick={() => setSidebarOpen(false)} aria-hidden="true" />
      )}

      <aside
        id="app-sidebar"
        inert={isMobile && !sidebarOpen}
        data-collapsed={isCollapsedDesktop ? 'true' : undefined}
        style={!isMobile ? { width: isCollapsedDesktop ? COLLAPSED_SIDEBAR_WIDTH : sidebarWidth } : undefined}
        className={`${styles.sidebar} ${isCollapsedDesktop ? styles.sidebarCollapsed : ''} ${isMobile && sidebarOpen ? styles.sidebarOpen : ''}`}
      >
        <div className={styles.sidebarHeader}>
          {!isCollapsedDesktop && <div className={styles.logo}>spring-ai-rag</div>}
          {isMobile ? (
            <IconButton
              label={t('nav.closeSidebar', 'Close sidebar')}
              variant="ghost"
              onClick={() => setSidebarOpen(false)}
            >
              <X size={18} aria-hidden="true" />
            </IconButton>
          ) : (
            <IconButton
              data-testid="sidebar-collapse-toggle"
              label={sidebarCollapsed
                ? t('nav.expandSidebar', 'Expand sidebar')
                : t('nav.collapseSidebar', 'Collapse sidebar')}
              variant="ghost"
              aria-expanded={!sidebarCollapsed}
              aria-controls="app-sidebar"
              onClick={() => setSidebarCollapsed(collapsed => !collapsed)}
            >
              {sidebarCollapsed
                ? <PanelLeftOpen size={18} aria-hidden="true" />
                : <PanelLeftClose size={18} aria-hidden="true" />}
            </IconButton>
          )}
        </div>
        <div className={styles.themeToggle}>
          <ThemeToggle compact={isCollapsedDesktop} />
        </div>
        <nav className={styles.nav}>
          {NAV_GROUPS.map(group => {
            const items = group.items.filter(({ to }) =>
              effectiveRole !== 'TENANT_USER' || TENANT_USER_NAV_PATHS.has(to)
            );
            if (items.length === 0) return null;
            return (
              <section key={group.labelKey} className={styles.navGroup}>
                {!isCollapsedDesktop && (
                  <p className={styles.navGroupLabel}>{t(group.labelKey)}</p>
                )}
                {items.map(({ to, labelKey, Icon }) => (
                  <NavLink
                    key={to}
                    to={rememberedRouteFor(to)}
                    className={({ isActive }) => `${styles.navItem} ${isActive ? styles.active : ''}`}
                    title={isCollapsedDesktop ? t(labelKey) : undefined}
                    onClick={handleNavClick}
                  >
                    <Icon className={styles.icon} size={18} aria-hidden="true" />
                    <span className={isCollapsedDesktop ? styles.visuallyHidden : styles.navLabel}>
                      {t(labelKey)}
                    </span>
                  </NavLink>
                ))}
              </section>
            );
          })}
        </nav>
        {identity && !isCollapsedDesktop && (
          // WP9：只读展示当前凭据绑定的租户与角色，弱化为轻量元数据条；悬停查看完整模式/状态详情。
          <div
            className={styles.tenantInfo}
            data-testid="tenant-info"
            title={tenantReadOnlyDetail}
          >
            {tenantReadOnlySummary}
          </div>
        )}
        {!identity && !isCollapsedDesktop && sso?.status === 'authenticated' && <SsoSessionPanel />}
        <div className={styles.consoleActions}>
          <button
            type="button"
            className={styles.logoutBtn}
            title={isCollapsedDesktop ? t('unlock.logout') : undefined}
            onClick={logout}
          >
            <LogOut size={16} aria-hidden="true" />
            <span className={isCollapsedDesktop ? styles.visuallyHidden : undefined}>
              {t('unlock.logout')}
            </span>
          </button>
        </div>
      </aside>

      {!isMobile && !sidebarCollapsed && (
        <div
          className={styles.sidebarResizer}
          data-testid="sidebar-resizer"
          role="separator"
          aria-label={t('nav.resizeSidebar', 'Resize navigation sidebar')}
          aria-orientation="vertical"
          aria-valuemin={MIN_SIDEBAR_WIDTH}
          aria-valuemax={MAX_SIDEBAR_WIDTH}
          aria-valuenow={sidebarWidth}
          tabIndex={0}
          onPointerDown={handleResizerPointerDown}
          onPointerMove={handleResizerPointerMove}
          onPointerUp={stopSidebarResize}
          onPointerCancel={stopSidebarResize}
          onKeyDown={handleResizerKeyDown}
          onDoubleClick={() => setSidebarWidth(DEFAULT_SIDEBAR_WIDTH)}
        />
      )}

      <div className={styles.mainWrapper}>
        {isMobile && !sidebarOpen && (
          <Tooltip content={t('nav.openSidebar', 'Open sidebar')} placement="bottom">
            <IconButton
              ref={mobileMenuButtonRef}
              className={styles.menuBtn}
              label={t('nav.openSidebar', 'Open sidebar')}
              variant="secondary"
              aria-expanded={sidebarOpen}
              aria-controls="app-sidebar"
              onClick={() => setSidebarOpen(true)}
            >
              <Menu size={18} aria-hidden="true" />
            </IconButton>
          </Tooltip>
        )}
        <UpdateAvailableBanner />
        <main ref={mainRef} className={styles.main}>
          <ErrorBoundary resetKey={location.pathname}>
            <Outlet />
          </ErrorBoundary>
        </main>
      </div>
    </div>
  );
}
