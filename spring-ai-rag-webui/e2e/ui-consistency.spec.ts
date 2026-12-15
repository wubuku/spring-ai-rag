import { test, expect, type Page } from '@playwright/test';
import { mockAllApiCalls, openProtectedPage } from './api-mocks';

async function mockPrincipals(page: Page) {
  await page.route('**/api/v1/rag/api-keys/principals', route => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify([
        {
          principalId: 'rag_p_ui_1',
          name: 'UI consistency one',
          role: 'NORMAL',
          capabilities: ['RAG_READ'],
          status: 'ACTIVE',
          currentCredentialId: 'rag_k_ui_1',
          currentCredentialVersion: 1,
        },
        {
          principalId: 'rag_p_ui_2',
          name: 'UI consistency two',
          role: 'NORMAL',
          capabilities: ['RAG_READ'],
          status: 'ACTIVE',
          currentCredentialId: 'rag_k_ui_2',
          currentCredentialVersion: 1,
        },
    ]),
  }));
}

async function mockEvaluationHistory(page: Page) {
  await page.route('**/api/v1/rag/evaluation/history**', route => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify([
      { id: 1, query: 'UI consistency query', mrr: 1, ndcg: 1, hitRate: 1, createdAt: '2026-12-15T00:00:00Z' },
      { id: 2, query: 'Second consistency query', mrr: 0.8, ndcg: 0.9, hitRate: 1, createdAt: '2026-12-15T01:00:00Z' },
    ]),
  }));
}

interface TableMetrics {
  headerHeight: number;
  headerBackground: string;
  headerFontSize: string;
  rowHeight: number;
  cellPadding: string;
  borderColor: string;
}

async function measureFirstTable(page: Page): Promise<TableMetrics> {
  return page.evaluate(() => {
    const header = document.querySelector('thead th, [class*="tableHead"]') as HTMLElement;
    const row = document.querySelector('tbody tr, [data-testid="api-principal-row"]') as HTMLElement;
    const cell = (row?.getAttribute('data-testid') === 'api-principal-row'
      ? row
      : row?.querySelector('td')) as HTMLElement;
    if (!header || !row || !cell) throw new Error('Expected a rendered table');
    const headerStyle = getComputedStyle(header);
    const cellStyle = getComputedStyle(cell);
    return {
      headerHeight: Math.round(header.getBoundingClientRect().height),
      headerBackground: headerStyle.backgroundColor,
      headerFontSize: headerStyle.fontSize,
      rowHeight: Math.round(row.getBoundingClientRect().height),
      cellPadding: cellStyle.padding,
      borderColor: headerStyle.borderBottomColor,
    };
  });
}

test('core list pages share table and command-control geometry', async ({ page }) => {
  await page.setViewportSize({ width: 1600, height: 1000 });
  await mockAllApiCalls(page);
  await mockPrincipals(page);
  await mockEvaluationHistory(page);

  const samples: Array<{ path: string; heading: string }> = [
    { path: '/webui/documents', heading: 'Documents' },
    { path: '/webui/api-keys', heading: 'API Keys' },
    { path: '/webui/evaluation?tab=history', heading: 'Evaluation & Feedback' },
    { path: '/webui/collections', heading: 'Collections' },
  ];
  const metrics: TableMetrics[] = [];

  for (const target of samples) {
    const route = target.path.split('?')[0].replace(/^\/webui/, '');
    if (metrics.length === 0) {
      await openProtectedPage(page, target.path);
    } else {
    await page.locator(`nav a[href^="/webui${route}"]`).first().click();
    }
    if (target.path.includes('?')) {
      await page.getByRole('tab', { name: 'History', exact: true }).click();
    }
    await expect(page.getByRole('heading', { name: target.heading, exact: true })).toBeVisible();
    await expect(page.locator('tbody tr, [data-testid="api-principal-row"]').first()).toBeVisible();
    metrics.push(await measureFirstTable(page));

    const pageButtons = await page.locator('header button').evaluateAll(buttons =>
      buttons.map(button => Math.round(button.getBoundingClientRect().height))
        .filter(height => height > 0));
    for (const height of pageButtons) expect(height, `${target.path} header action`).toBe(32);
  }

  for (const [index, current] of metrics.slice(1).entries()) {
    const path = samples[index + 1].path;
    expect(current.headerHeight, path).toBe(metrics[0].headerHeight);
    expect(current.headerBackground, path).toBe(metrics[0].headerBackground);
    expect(current.headerFontSize, path).toBe(metrics[0].headerFontSize);
    expect(current.cellPadding, path).toBe(metrics[0].cellPadding);
    expect(current.borderColor, path).toBe(metrics[0].borderColor);
  }
});

test('documents mobile cards keep labels and values on separate grid tracks', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await mockAllApiCalls(page);
  await openProtectedPage(page, '/webui/documents');

  const rows = page.locator('tbody tr');
  await expect(rows.first()).toBeVisible();
  const collisions = await rows.evaluateAll(elements => elements.flatMap(row => {
    const cells = [...row.querySelectorAll('td')] as HTMLElement[];
    return cells.flatMap(cell => {
      const labelStyle = getComputedStyle(cell, '::before');
      if (!labelStyle.content || labelStyle.content === 'none') return [];
      const labelWidth = parseFloat(labelStyle.width || '0');
      const paddingLeft = parseFloat(getComputedStyle(cell).paddingLeft);
      const range = document.createRange();
      const textNode = [...cell.childNodes].find(node => node.nodeType === Node.TEXT_NODE && node.textContent?.trim());
      if (textNode) range.selectNodeContents(textNode);
      else if (cell.firstElementChild) range.selectNodeContents(cell.firstElementChild);
      const valueRect = range.getBoundingClientRect();
      const labelEnd = cell.getBoundingClientRect().left + paddingLeft + (Number.isFinite(labelWidth) ? labelWidth : 96) + 8;
      return valueRect.left < labelEnd - 2
        ? [{ label: labelStyle.content, valueLeft: valueRect.left, labelEnd }]
        : [];
    });
  }));

  expect(collisions).toEqual([]);
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  expect(overflow).toBeLessThanOrEqual(1);
});
