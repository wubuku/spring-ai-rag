import { expect, test } from '@playwright/test';

test.describe('Embeddable Digital Twin Widget E2E (WP7)', () => {
  test('mounts Shadow DOM widget, loads public config, and answers via mocked public chat API', async ({ page }) => {
    await page.route('**/public/widgets/wgt-ludi/config', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          widgetKey: 'wgt-ludi',
          displayName: '路迪数字分身',
          welcomeMessage: '你好，欢迎提问！',
          disclaimerText: 'AI 数字分身回复，仅供参考。',
          showCitations: true,
          theme: {},
        }),
      });
    });

    await page.route('**/public/widgets/wgt-ludi/chat', async (route) => {
      const payload = route.request().postDataJSON();
      expect(payload.message).toBe('AI 编程的本质是什么？');
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          answer: '以清晰边界和自动化门禁驱动工程迭代。',
          sessionId: 'wgt-sess-1',
          disclaimer: 'AI 数字分身回复，仅供参考。',
        }),
      });
    });

    await page.goto('/webui/');
    await page.evaluate(() => {
      const script = document.createElement('script');
      script.src = '/webui/widget.js';
      script.setAttribute('data-widget-key', 'wgt-ludi');
      script.setAttribute('data-api-base', window.location.origin);
      document.body.appendChild(script);
    });

    const fab = page.getByRole('button', { name: 'Open AI Digital Twin Chat' });
    await expect(fab).toBeVisible();
    await fab.click();

    await expect(page.getByRole('dialog', { name: 'Digital Twin Chat' })).toBeVisible();
    await expect(page.getByText('路迪数字分身')).toBeVisible();
    await expect(page.getByText('AI 数字分身回复，仅供参考。')).toBeVisible();

    await page.getByPlaceholder('输入你的问题...').fill('AI 编程的本质是什么？');
    await page.getByRole('button', { name: '发送' }).click();

    await expect(page.getByText('以清晰边界和自动化门禁驱动工程迭代。')).toBeVisible();
  });

  test('applies L1 dark theme design tokens when data-theme="dark" is set', async ({ page }) => {
    await page.route('**/public/widgets/wgt-dark/config', async (route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          widgetKey: 'wgt-dark',
          displayName: '暗色主题数字分身',
          welcomeMessage: '暗色模式已就绪',
          disclaimerText: 'AI 数字分身回复，仅供参考。',
          showCitations: true,
          theme: {},
        }),
      });
    });

    await page.goto('/webui/');
    await page.evaluate(() => {
      const script = document.createElement('script');
      script.src = '/webui/widget.js';
      script.setAttribute('data-widget-key', 'wgt-dark');
      script.setAttribute('data-api-base', window.location.origin);
      script.setAttribute('data-theme', 'dark');
      document.body.appendChild(script);
    });

    await page.getByRole('button', { name: 'Open AI Digital Twin Chat' }).click();
    const dialog = page.getByRole('dialog', { name: 'Digital Twin Chat' });
    await expect(dialog).toBeVisible();

    const colors = await dialog.evaluate((el) => {
      const style = getComputedStyle(el);
      return {
        backgroundColor: style.backgroundColor,
        color: style.color,
      };
    });
    // Canonical L1 dark tokens: --color-surface (#151c24) & --color-text (#e6ebf0)
    expect(colors.backgroundColor).toBe('rgb(21, 28, 36)');
    expect(colors.color).toBe('rgb(230, 235, 240)');
  });
});
