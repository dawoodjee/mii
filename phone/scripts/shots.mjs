// Takes the landing page's screenshots from the built app, with made-up sales. Run `npm start` first, then this, then build again.
import { chromium } from '@playwright/test';
import { startAlone } from '../e2e/start.js';
import { ANDROID } from '../playwright.config.js';
const b = await chromium.launch();
const p = await (await b.newContext({ baseURL: 'http://127.0.0.1:4173', userAgent: ANDROID, viewport: { width: 390, height: 780 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true })).newPage();
const B = (n) => p.getByRole('button', { name: n, exact: true });
const D = () => p.getByRole('dialog');
await p.clock.install({ time: new Date('2026-12-24T11:05:00') });
await startAlone(p);
await B('Items').click();
for (const [n, price, g, q] of [['Coke 500ml', 15, 'Drinks', 48], ['Fanta 500ml', 15, 'Drinks', 48], ['Mosi', 25, 'Drinks', 60], ['Water 750ml', 8, 'Drinks', 72], ['Chicken & Chips', 85, 'Food', 40], ['T-bone', 120, 'Food', 25], ['Nshima & Bream', 95, 'Food', 30], ['Village chicken', 110, 'Food', 20], ['Beef burger', 75, 'Food', 30], ['Side salad', 30, 'Food', 40]]) {
  await B('Add item').click();
  await p.getByLabel('Item name').fill(n); await p.getByLabel('Selling price').fill('' + price); await p.getByLabel('Category').fill(g);
  await p.getByLabel('Opening stock (optional)').fill('' + q); await p.getByLabel('Order price (optional)').fill('' + Math.round(price * .6));
  await B('Save').click(); await D().waitFor({ state: 'detached' });
}
await B('More').click();
const add = async (type, net, num) => { await B('Add payment method').click(); await B(type).click(); if (net) { await B(net).click(); await p.getByLabel('Phone number').fill(num); } await B('Save').click(); await D().waitFor({ state: 'detached' }); };
await add('Cash'); await add('Mobile money', 'Airtel', '0977 000 000'); await add('Mobile money', 'MTN', '0966 000 000');
const tile = async (g, n, c = 1) => { await B(g).click(); for (let i = 0; i < c; i++) await p.locator('.tile', { hasText: n }).click(); };
const pay = async (m) => { await B('Pay').click(); await D().getByRole('button', { name: m }).click(); await p.clock.runFor(9 * 60000); };
await B('Sell').click();
for (const [list, m] of [[[['Food', 'T-bone', 2], ['Drinks', 'Mosi', 2]], /^Cash/], [[['Food', 'Chicken & Chips', 1], ['Drinks', 'Coke', 1]], /^Airtel/], [[['Food', 'Beef burger', 3], ['Drinks', 'Fanta', 3]], /^MTN/], [[['Food', 'Nshima', 2], ['Drinks', 'Water', 2]], /^Airtel/]]) {
  for (const a of list) await tile(...a); await pay(m);
}
const later = async (n) => { await B('Later').click(); await p.getByLabel('Name').fill(n); await B('Continue').click(); await D().waitFor({ state: 'detached' }); await p.clock.runFor(60000); };
await tile('Food', 'Village', 1); await later('Table 4');
await tile('Food', 'Chicken & Chips', 2); await tile('Drinks', 'Coke', 2); await later('Mary');
await p.getByRole('button', { name: /^Mary/ }).click(); await B('Food').click();
await p.clock.runFor(20000);
await p.screenshot({ path: 'site/shot-sell.png' });
await B('Pay').click(); await p.getByLabel('Cash received').fill('250'); await p.evaluate(() => document.activeElement.blur());
await p.screenshot({ path: 'site/shot-pay.png' });
await B('Close').click(); await B('Report').click(); await p.clock.runFor(20000);
await p.screenshot({ path: 'site/shot-report.png' });
await B('Stock').click();
await p.screenshot({ path: 'site/shot-stock.png' });
// The picture that chats show for a link to the page.
const s = await b.newPage({ baseURL: 'http://localhost:4173', viewport: { width: 1200, height: 630 } });
await s.goto('/');
await s.setContent(`<body style="margin:0;height:630px;display:grid;place-content:center;justify-items:center;gap:10px;text-align:center;color:#263024;background:radial-gradient(90% 110% at 80% 0%,#dcefd0,#ecf2d4 45%,#fafcf7);font:32px/1.4 -apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif">
<img src="/pos/mii-moss.webp" width="540"><b style="font-size:60px;letter-spacing:-.02em">Your phone is the till</b><span style="color:#5a6656">For retail and restaurants. Even offline.</span>`, { waitUntil: 'load' });
await s.screenshot({ path: 'site/share.png' });
await b.close();
