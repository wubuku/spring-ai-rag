import { useHeaderUtilities } from './headerUtilitiesContext';
import styles from './HeaderUtilities.module.css';

/**
 * 页面顶栏右侧占位：内容由 Layout 注入，PageHeader 在面包屑横条里摆放。
 * 本身不读取任何鉴权/主题上下文，因此页面级测试无需补 Provider 或 mock。
 */
export function HeaderUtilities() {
  const content = useHeaderUtilities();
  if (!content) return null;

  return (
    <div className={styles.utilities} data-testid="header-utilities">
      {content}
    </div>
  );
}
