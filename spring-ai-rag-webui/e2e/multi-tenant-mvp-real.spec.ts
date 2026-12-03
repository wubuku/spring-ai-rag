import { expect, test } from '@playwright/test';

const acmeAdminKey = process.env.MVP_ACME_ADMIN_KEY;
const acmeUserKey = process.env.MVP_ACME_USER_KEY;

if (!acmeAdminKey || !acmeUserKey) {
  throw new Error('MVP_ACME_ADMIN_KEY and MVP_ACME_USER_KEY are required');
}

async function unlock(page: import('@playwright/test').Page, key: string) {
  await page.goto('/webui/');
  await page.getByTestId('root-api-key').fill(key);
  await page.getByRole('button', { name: /Unlock|解锁/ }).click();
  await expect(page.getByTestId('tenant-info')).toBeVisible();
}

async function navigationPaths(page: import('@playwright/test').Page): Promise<string[]> {
  return page.getByRole('link').evaluateAll(nodes =>
    nodes.map(node => new URL(node.getAttribute('href') ?? '/', location.href).pathname),
  );
}

test('tenant admin lands on dashboard with scoped workspace navigation', async ({ page }) => {
  await unlock(page, acmeAdminKey!);
  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByTestId('tenant-info')).toContainText(/TENANT_ADMIN/);
  await expect(page.getByTestId('tenant-quota-cards')).toBeVisible();

  const paths = await navigationPaths(page);
  expect(paths).toContain('/webui/api-keys');
  expect(paths).toContain('/webui/alerts');
});

test('tenant user is confined to business routes', async ({ page }) => {
  await unlock(page, acmeUserKey!);
  await expect(page).toHaveURL(/\/chat$/);
  await expect(page.getByTestId('tenant-info')).toContainText(/TENANT_USER/);

  const paths = await navigationPaths(page);
  expect(paths).toContain('/webui/collections');
  expect(paths).not.toContain('/webui/dashboard');
  expect(paths).not.toContain('/webui/api-keys');

  await page.getByRole('button', { name: /Sign out|Log out|退出工作台/ }).click();
  await page.waitForURL(/\/webui\/unlock$/);
  await expect(page.getByTestId('root-api-key')).toBeVisible();
  await page.getByTestId('root-api-key').fill(acmeUserKey!);
  await page.getByRole('button', { name: /Unlock|解锁/ }).click();
  await expect(page).toHaveURL(/\/chat$/);
});

test('acme workspace exposes its collection without beta data', async ({ page }) => {
  await unlock(page, acmeUserKey!);
  await page.getByRole('link', { name: /Collections|知识库/ }).click();
  await expect(page).toHaveURL(/\/collections$/);
  await expect(page.getByText('Acme shared collection')).toBeVisible();
  await expect(page.getByText('Beta private collection')).toHaveCount(0);
});
