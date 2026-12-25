import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: 'e2e',
  workers: 2,
  use: {
    // MII_URL runs the tests on a Frappe site that has the app installed.
    baseURL: process.env.MII_URL ?? 'http://localhost:4173', viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true },
  webServer: { command: 'node scripts/serve.mjs', url: 'http://localhost:4173/pos', reuseExistingServer: true },
});
