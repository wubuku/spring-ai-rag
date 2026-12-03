import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: './e2e',
  // The default project is the offline mock smoke suite. The real STRICT MVP
  // suite has its own `playwright.mvp-real.config.ts` and is launched by
  // `scripts/verify-multi-tenant-mvp-e2e.sh` after credentials are provisioned.
  testMatch: ['**/operator-console.mock.spec.ts'],
  timeout: 30_000,
  use: {
    baseURL: 'http://127.0.0.1:5175',
    viewport: { width: 1440, height: 900 },
    trace: 'off',
  },
  webServer: {
    command: 'VITE_OPERATOR_CLIENT=mock npm run build && npm run preview:mock -- --host 127.0.0.1',
    url: 'http://127.0.0.1:5175',
    reuseExistingServer: false,
    timeout: 30_000,
  },
});
