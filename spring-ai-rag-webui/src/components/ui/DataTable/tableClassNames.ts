import styles from './DataTable.module.css';

/** CSS module class names for existing CSS-grid row lists. */
export const dataGridClassNames = {
  table: styles.gridTable,
  header: styles.gridHeader,
  row: styles.gridRow,
} as const;

/** Apply shared table chrome to an existing wrapper and native table. */
export const dataTableClassNames = {
  frame: styles.frame,
  table: styles.dataTable,
} as const;
