import { test, expect } from '@playwright/test';
import { mockAllApiCalls, openProtectedPage } from './api-mocks';

/**
 * 响应式布局与慢/断网加载态。
 *
 * 三档宽度：375（手机）、768（平板）、1440（桌面）。断言：
 *  - 页面级不出现横向滚动条；
 *  - 宽表格由局部滚动容器承载，而不是把整页撑开；
 *  - 375px 下主要按钮触达区不小于 24x24（WCAG 2.5.8）。
 */
const WIDTHS = [375, 768, 1440] as const;

const PAGES: Array<{ name: string; path: string }> = [
  { name: 'dashboard', path: '/webui/dashboard' },
  { name: 'documents', path: '/webui/documents' },
  { name: 'collections', path: '/webui/collections' },
  { name: 'chat', path: '/webui/chat' },
  { name: 'search', path: '/webui/search' },
  { name: 'metrics', path: '/webui/metrics' },
  { name: 'evaluation', path: '/webui/evaluation' },
  { name: 'embeddings', path: '/webui/embeddings' },
  { name: 'alerts', path: '/webui/alerts' },
  { name: 'abtest', path: '/webui/abtest' },
  { name: 'api-keys', path: '/webui/api-keys' },
  { name: 'files', path: '/webui/files' },
  { name: 'settings', path: '/webui/settings' },
];

for (const width of WIDTHS) {
  test.describe(`responsive ${width}px`, () => {
    for (const target of PAGES) {
      test(`${target.name} does not overflow the page or trap table content`, async ({ page }) => {
        await page.setViewportSize({ width, height: 812 });
        await mockAllApiCalls(page);
        page = await openProtectedPage(page, target.path);
        await expect(page.getByText('Loading…', { exact: true })).toHaveCount(0);

        const layout = await page.evaluate(() => {
          const overflowingTables = Array.from(
            document.querySelectorAll('table'),
          ).filter(table => {
            const rect = table.getBoundingClientRect();
            const parent = table.parentElement;
            if (!parent) return false;
            const style = getComputedStyle(parent);
            return (
              rect.width > parent.clientWidth + 1 &&
              !['auto', 'scroll'].includes(style.overflowX)
            );
          }).length;

          return {
            scrollWidth: document.documentElement.scrollWidth,
            innerWidth: window.innerWidth,
            overflowingTables,
          };
        });

        expect(
          layout.scrollWidth,
          'page-level horizontal overflow',
        ).toBeLessThanOrEqual(layout.innerWidth + 1);
        expect(
          layout.overflowingTables,
          'table wider than its non-scrolling container',
        ).toBe(0);
      });
    }
  });
}

test('375px primary controls meet the 24px target size', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 812 });
  await mockAllApiCalls(page);
  page = await openProtectedPage(page, '/webui/dashboard');

  const tooSmall = await page.evaluate(() =>
    Array.from(document.querySelectorAll('button, select'))
      .filter(element => {
        const style = getComputedStyle(element);
        if (style.display === 'none' || style.visibility === 'hidden') return false;
        const rect = element.getBoundingClientRect();
        return rect.width > 0 && rect.height > 0 && (rect.width < 24 || rect.height < 24);
      })
      .map(element => {
        const rect = element.getBoundingClientRect();
        return `${element.tagName.toLowerCase()} "${element.textContent?.trim().slice(0, 30) ?? ''}" ${Math.round(rect.width)}x${Math.round(rect.height)}`;
      }),
  );

  expect(tooSmall).toEqual([]);
});

test('390px chat keeps the page header and composer stable on entry', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await mockAllApiCalls(page);
  page = await openProtectedPage(page, '/webui/chat');

  const header = page.getByRole('heading', { name: 'Chat', exact: true });
  await expect(header).toBeVisible();
  const headerBox = await header.boundingBox();
  expect(headerBox?.y).toBeGreaterThanOrEqual(64);

  const composer = page.getByRole('textbox', { name: 'Message' });
  await expect(composer).toBeVisible();
  const composerBox = await composer.boundingBox();
  expect(composerBox?.height).toBeGreaterThanOrEqual(44);
  expect(composerBox?.y).toBeLessThan(844);
});

test('390px API key rows expose labels and actions without horizontal scrolling', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await mockAllApiCalls(page);
  await page.route('**/api/v1/rag/api-keys/principals', route => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify([{
      principalId: 'rag_p_responsive',
      name: 'Responsive principal',
      role: 'NORMAL',
      capabilities: ['RAG_READ'],
      allowedCollectionKeys: ['sample-collection'],
      requestsPerMinute: 60,
      policyVersion: 1,
      status: 'ACTIVE',
      currentCredentialId: 'rag_k_responsive',
      currentCredentialVersion: 1,
      createdAt: '2026-12-15T00:00:00Z',
      updatedAt: '2026-12-15T00:00:00Z',
    }]),
  }));
  page = await openProtectedPage(page, '/webui/api-keys');

  const firstRow = page.getByTestId('api-principal-row').first();
  await expect(firstRow).toBeVisible();
  await expect(firstRow.getByRole('button', { name: 'Edit', exact: true })).toBeVisible();
  const rowBox = await firstRow.boundingBox();
  expect(rowBox?.width).toBeLessThanOrEqual(390);
  const dimensions = await page.evaluate(() => ({
    scrollWidth: document.documentElement.scrollWidth,
    innerWidth: window.innerWidth,
  }));
  expect(dimensions.scrollWidth).toBeLessThanOrEqual(dimensions.innerWidth + 1);
});

test('documents loading state survives a slow network and resolves', async ({ page }) => {
  await mockAllApiCalls(page);
  let release!: () => void;
  const gate = new Promise<void>(resolve => {
    release = resolve;
  });
  await page.context().route(/\/api\/v1\/rag\/documents.*/, async route => {
    await gate;
    await route.fallback();
  });

  page = await openProtectedPage(page, '/webui/documents');
  const loading = page.getByTestId('documents-loading');
  await expect(loading).toBeVisible();

  release();
  await expect(loading).toHaveCount(0);
  await expect(page.locator('table')).toBeVisible();
});

test('offline documents request ends in an error with a retry action', async ({ page }) => {
  await mockAllApiCalls(page);
  await page.context().route(/\/api\/v1\/rag\/documents.*/, route => route.abort('internetdisconnected'));

  page = await openProtectedPage(page, '/webui/documents');

  // axios 对网络错误重试 3 次（1s/2s/3s），React Query 再重试 1 次，所以断网时
  // 失败态在 10s 量级出现，不是"立刻"但也不会永远挂着。这里断言它有界地结束，
  // 并且错误横幅里带着可操作的"重试"，而不是把用户留在一个永不结束的骨架屏。
  const alert = page
    .getByRole('alert')
    .filter({ hasText: /加载文档失败|Failed to load documents/i });
  await expect(alert).toBeVisible({ timeout: 20_000 });
  await expect(
    alert.getByRole('button', { name: /重试|Retry/i }),
  ).toBeVisible();
  await expect(page.getByTestId('documents-loading')).toHaveCount(0);
});
