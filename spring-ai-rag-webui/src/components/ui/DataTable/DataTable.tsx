import type { TableHTMLAttributes } from 'react';
import styles from './DataTable.module.css';

export interface DataTableProps extends TableHTMLAttributes<HTMLTableElement> {
  /** Wrap the table in the shared bordered, horizontally scrollable surface. */
  framed?: boolean;
  /** Turn cells with data-label into stacked cards on phones. */
  mobileCards?: boolean;
}

/**
 * 统一数据表的表头、行高、间距与 hover。列宽和业务单元格仍由页面决定。
 * 保留原生 table 语义，移动端已有的 data-label 卡片规则可继续生效。
 */
export function DataTable({ framed = false, mobileCards = false, className, ...rest }: DataTableProps) {
  const table = (
    <table
      className={[styles.dataTable, className].filter(Boolean).join(' ')}
      data-mobile-cards={mobileCards ? 'true' : undefined}
      {...rest}
    />
  );

  if (!framed) return table;
  return <div className={styles.frame}>{table}</div>;
}

