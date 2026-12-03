import { expect, test } from '@playwright/test';

const rootKey = process.env.MVP_ROOT_API_KEY;
const tenantKey = process.env.MVP_TENANT_API_KEY;

if (!rootKey || !tenantKey) {
  throw new Error('MVP_ROOT_API_KEY and MVP_TENANT_API_KEY are required');
}

test('tenant credential is rejected before operator console unlocks', async ({ page }) => {
  await page.goto('/');
  await page.getByTestId('operator-api-key').fill(tenantKey!);
  await page.getByTestId('operator-unlock-submit').click();
  await expect(page.getByTestId('operator-api-key')).toBeVisible();
  await expect(page.getByText(/无权访问控制台|白名单/)).toBeVisible();
});

test('root credential unlocks the real STRICT operator console', async ({ page }) => {
  await page.goto('/');
  await page.getByTestId('operator-api-key').fill(rootKey!);
  await page.getByTestId('operator-unlock-submit').click();

  await expect(page.getByTestId('tenant-mode-badge')).toContainText(/STRICT|严格多租户/);
  await expect(page.getByTestId('operator-identity')).toBeVisible();
  await expect(page.getByTestId('nav-tenants')).toBeVisible();

  await page.getByTestId('nav-tenants').click();
  await expect(page.getByTestId('tenant-row-acme')).toContainText('acme');
  await expect(page.getByTestId('tenant-row-beta')).toContainText('beta');
});
