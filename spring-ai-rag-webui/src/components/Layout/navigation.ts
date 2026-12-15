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
  MessageSquare,
  Package,
  Search,
  Settings,
  type LucideIcon,
} from 'lucide-react';

export interface NavigationItem {
  to: string;
  labelKey: string;
  Icon: LucideIcon;
}

export interface NavigationGroup {
  labelKey: string;
  items: NavigationItem[];
}

export const NAV_GROUPS: NavigationGroup[] = [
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

export const TENANT_USER_NAV_PATHS = new Set([
  '/chat',
  '/search',
  '/collections',
  '/documents',
  '/files',
]);
