// What was earned, the cash in the drawer, and Fi, on the smallest phone. The server is the stand-in, so nothing leaves this computer.
import { test, expect } from '@playwright/test';
import { startAlone } from './start.js';

test.skip(process.env.MII_SERVER !== 'stand-in', 'needs the stand-in server');
test.use({ viewport: { width: 320, height: 640 } });

const button = (page, name) => page.getByRole('button', { name, exact: true });
const dialog = (page) => page.getByRole('dialog');
const tab = (page, name) => page.getByRole('tab', { name, exact: true });
const row = (page, name) => page.locator('main tr', { hasText: name });

async function look(page, name) {
  const wide = await page.evaluate(() => [...document.querySelectorAll('.page, .panel, .parts')].filter((e) => e.scrollWidth > e.clientWidth + 1).map((e) => `${e.className} ${e.scrollWidth}`));
  expect(wide, name).toEqual([]);
  await page.screenshot({ path: `test-results/finance-${name}.png` });
}

async function shop(page) {
  page.on('pageerror', (e) => { throw e; });
  await startAlone(page);
  for (const [name, price, cost] of [['Coke', '15', '9'], ['Nshima', '45', '']]) {
    await button(page, 'Items').click();
    await button(page, 'Add item').click();
    await page.getByLabel('Item name').fill(name);
    await page.getByLabel('Selling price').fill(price);
    await page.getByLabel('Category').fill('Food');
    await page.getByLabel('Opening stock (optional)').fill('20');
    await page.getByLabel('Order price (optional)').fill(cost);
    await button(page, 'Save').click();
  }
  await button(page, 'More').click();
  await button(page, 'Add payment method').click();
  await button(page, 'Save').click();
  await expect(dialog(page)).toHaveCount(0);
}

async function sell(page, name, times) {
  await button(page, 'Sell').click();
  for (let i = 0; i < times; i++) await page.locator('.tile', { hasText: name }).click();
  await page.getByRole('button', { name: /^Pay/ }).click();
  await dialog(page).getByRole('button', { name: /^Cash/ }).click();
  await expect(dialog(page)).toHaveCount(0);
}

test('the profit, the drawer and what a file says', async ({ page }) => {
  await shop(page);
  await button(page, 'Report').click();
  await button(page, 'Start shift').click();
  await page.getByLabel('Cash you start with').fill('100');
  await dialog(page).getByRole('button', { name: 'Start shift' }).click();
  await sell(page, 'Coke', 3);
  await sell(page, 'Nshima', 1);
  await button(page, 'Report').click();
  await button(page, 'Cash in or out').click();
  await page.getByLabel('Amount').fill('500');
  await button(page, 'To the bank').click();
  await button(page, 'Save').click();
  await expect(page.locator('.toast')).toContainText('Only K190 should be in the drawer');
  await page.getByLabel('Amount').fill('60');
  await look(page, 'cash');
  await button(page, 'Save').click();
  await expect(dialog(page)).toHaveCount(0);
  await button(page, 'Close shift').first().click();
  await page.getByLabel('Cash you counted').fill('125');
  await expect(dialog(page)).toContainText('K5 short');
  await expect(dialog(page)).toContainText('taken out K60, so K130');
  await look(page, 'close');
  await dialog(page).getByRole('button', { name: 'Close shift' }).click();
  await page.locator('main .list .item', { hasText: 'K5 short' }).click();
  await dialog(page).getByText('Cash put in and taken out').click();
  await expect(dialog(page)).toContainText('To the bank, -K60');
  await look(page, 'shift');
  await button(page, 'Close').click();

  await tab(page, 'Profit').click();
  await expect(row(page, 'Gross profit').first()).toContainText('K18');
  await expect(row(page, 'Margin').first()).toContainText('40%');
  await expect(page.locator('main')).toContainText('did not know what 1 piece cost');
  await look(page, 'profit');
  for (const name of ['Sold without a known cost', 'By item', 'After expenses', 'Stock value', 'Cash', 'How this is worked out']) await page.locator('summary').getByText(name, { exact: true }).click();
  await expect(page.locator('main')).toContainText('K153'); // 17 that cost K9
  await expect(row(page, 'Taken out')).toContainText('-K60');
  await look(page, 'profit-open');
  await page.screenshot({ path: 'test-results/finance-all.png', fullPage: true });
  await page.locator('summary').getByText('Cash', { exact: true }).scrollIntoViewIfNeeded();
  await look(page, 'profit-cash');

  const text = async (profit) => {
    await button(page, 'Share this report').click();
    if (profit) await page.getByLabel('Add profit and stock value').check();
    const saved = page.waitForEvent('download');
    await dialog(page).getByRole('button', { name: /^PDF/ }).click();
    const parts = [];
    for await (const part of await (await saved).createReadStream()) parts.push(part);
    return Buffer.concat(parts).toString('latin1');
  };
  expect(await text(false)).not.toContain('Gross profit');
  expect(await text(true)).toContain('Gross profit');

  // Someone who is no admin sees neither the profit nor what things cost.
  await button(page, 'More').click();
  await button(page, 'Add user').click();
  await page.getByLabel('Name').fill('Mary');
  for (const digit of '5678') await dialog(page).getByRole('button', { name: digit, exact: true }).click();
  await button(page, 'Save').click();
  await expect(dialog(page)).toHaveCount(0);
  await button(page, 'Lock').click();
  await button(page, 'Switch user').click();
  await dialog(page).getByRole('button', { name: 'Mary' }).click();
  for (const digit of '5678') await button(page, digit).click();
  await button(page, 'Not today').click();
  await button(page, 'Report').click();
  await expect(tab(page, 'Items')).toBeVisible();
  await expect(tab(page, 'Profit')).toHaveCount(0);
  await button(page, 'Share this report').click();
  await expect(page.getByLabel('Add profit and stock value')).toHaveCount(0);
  await button(page, 'Close').click();
  await button(page, 'Stock').click();
  await page.locator('main').getByRole('button', { name: /^Coke/ }).click();
  await expect(page.getByLabel('Order price (optional)')).toHaveValue('');
});

test('Fi is connected with a link, and only an admin can send sums to it', async ({ page }) => {
  await shop(page);
  await button(page, 'Share this shop').click();
  await page.getByLabel('Shop name').fill('Mii Restaurant');
  await dialog(page).getByRole('button', { name: 'Start sharing' }).click();
  await expect(dialog(page)).toContainText('Recovery code');
  await button(page, 'Close').click();
  await button(page, 'Connect Fi').click();
  await page.getByLabel('Link from Fi').fill('abc');
  await button(page, 'Connect').click();
  await expect(page.locator('.toast')).toContainText('Paste the whole link');
  await page.getByLabel('Link from Fi').fill('fi://link?site=https%3A%2F%2Ffi.example.com&code=abc123');
  await look(page, 'fi-connect');
  await button(page, 'Connect').click();
  const fi = page.getByRole('region', { name: 'Fi', exact: true });
  await expect(fi).toContainText('Test books');
  await expect(fi).toContainText('Up to date');
  await fi.scrollIntoViewIfNeeded();
  await look(page, 'fi');
  await button(page, 'What is sent').click();
  await page.getByLabel('Purchases').uncheck();
  await look(page, 'fi-sent');
  await button(page, 'Save').click();
  await sell(page, 'Coke', 2);
  await button(page, 'Report').click();
  const sent = page.waitForRequest((r) => r.url().endsWith('send_fi_report'));
  await button(page, 'Share this report').click();
  await dialog(page).getByRole('button', { name: /^Fi/ }).click();
  const { sums, period } = (await sent).postDataJSON();
  expect([period, sums.sales, sums.costOfGoods, sums.grossProfit]).toEqual(['day', 3000, 1800, 1200]);
  await expect(page.locator('.toast')).toContainText('Sent to Fi');
  await button(page, 'More').click();
  await button(fi, 'Disconnect').click();
  await dialog(page).getByRole('button', { name: 'Disconnect' }).click();
  await expect(button(page, 'Connect Fi')).toBeVisible();
});
