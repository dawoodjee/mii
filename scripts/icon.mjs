// Draws the app icon from site/mii.svg, the logo. Run: node scripts/icon.mjs
import { readFileSync } from 'node:fs';
import { chromium } from '@playwright/test';

const logo = readFileSync('site/mii.svg', 'utf8');
const browser = await chromium.launch();
for (const size of [512, 192]) {
  const page = await browser.newPage({ viewport: { width: size, height: size } });
  await page.setContent(`<style>body { margin: 0; height: 100vh; display: grid; place-items: center; background: #56603c; color: #fafbf6 } svg { width: 66% }</style>${logo}`);
  await page.screenshot({ path: `web/mii-round-${size}.png` });
}
await browser.close();
