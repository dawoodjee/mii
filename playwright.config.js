import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: 'e2e',
  workers: 2,
  use: { baseURL: 'http://localhost:4173', viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true },
  webServer: { command: 'node scripts/serve.mjs', url: 'http://localhost:4173/mii/app', reuseExistingServer: true },
});
