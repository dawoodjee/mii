import { defineConfig } from '@playwright/test';

// Most tests are a phone with Android's browser on a site of its own, where Mii still sells in the browser: see Place.kt.
// To the app, localhost is mii.bantoo.app, and setup.spec.js says which device it wants.
export const ANDROID = 'Mozilla/5.0 (Linux; Android 16; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/147.0.0.0 Mobile Safari/537.36';

export default defineConfig({
  testDir: 'e2e',
  workers: 2,
  use: {
    // MII_URL runs the tests on a Frappe site that has the app installed.
    baseURL: process.env.MII_URL ?? 'http://127.0.0.1:4173', userAgent: ANDROID, viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true },
  webServer: { command: 'node scripts/serve.mjs', url: 'http://127.0.0.1:4173/pos', reuseExistingServer: true },
});
