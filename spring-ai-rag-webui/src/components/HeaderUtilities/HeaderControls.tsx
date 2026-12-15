import { useTranslation } from 'react-i18next';
import { ThemeToggle } from '../ThemeToggle';
import styles from './HeaderUtilities.module.css';

export interface HeaderControlsProps {
  /** 当前租户/角色摘要；为空时不展示元数据条。 */
  summary: string;
  /** 悬停显示的完整模式/状态详情。 */
  detail: string;
}

/**
 * 顶栏右侧的实际控件：租户只读元数据 + 主题切换。
 * 由 Layout 依据鉴权状态装配后注入 PageHeader 的顶栏。
 */
export function HeaderControls({ summary, detail }: HeaderControlsProps) {
  const { t } = useTranslation();

  return (
    <>
      {summary && (
        <span
          className={styles.tenant}
          data-testid="header-tenant-info"
          title={detail}
        >
          {summary}
        </span>
      )}
      <div className={styles.theme}>
        <span className={styles.themeLabel}>{t('theme.label')}</span>
        <ThemeToggle compact />
      </div>
    </>
  );
}
