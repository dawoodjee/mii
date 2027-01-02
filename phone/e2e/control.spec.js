// Counting the stock, what is lost, suppliers, bills that are paid in parts, and customers, on the smallest phone. The server is the stand-in.
import { test, expect } from '@playwright/test';
import { startAlone } from './start.js';

test.skip(process.env.MII_SERVER !== 'stand-in', 'needs the stand-in server');
test.use({ viewport: { width: 320, height: 640 } });

const button = (page, name) => page.getByRole('button', { name, exact: true });
const dialog = (page) => page.getByRole('dialog');
const toast = (page) => page.locator('.toast');
const item = (page, name) => page.locator('main').getByRole('button', { name });

/** Nothing may be wider than the phone, and a picture is kept to look at. */
async function look(page, name) {
  const wide = await page.evaluate(() => [...document.querySelectorAll('.page, .panel')].filter((e) => e.scrollWidth > e.clientWidth + 1).map((e) => `${e.className} ${e.scrollWidth}`));
  expect(wide, name).toEqual([]);
  await page.screenshot({ path: `test-results/control-${name}.png` });
}

async function start(page) {
  page.on('pageerror', (e) => { throw e; });
  await startAlone(page);
  for (const [name, price, group] of [['Coke', '15', 'Drinks'], ['Nshima', '45', 'Food']]) {
    await button(page, 'Items').click();
    await button(page, 'Add item').click();
    await page.getByLabel('Item name').fill(name);
    await page.getByLabel('Selling price').fill(price);
    await page.getByLabel('Category').fill(group);
    if (name === 'Coke') { await page.getByLabel('Opening stock (optional)').fill('20'); await page.getByLabel('Order price (optional)').fill('9'); }
    await button(page, 'Save').click();
  }
  await button(page, 'More').click();
  await button(page, 'Add payment method').click();
  await button(page, 'Save').click();
  await expect(dialog(page)).toHaveCount(0);
}

async function sell(page, times) {
  await button(page, 'Sell').click();
  for (let i = 0; i < times; i++) await page.locator('.tile', { hasText: 'Coke' }).click();
}

test('a count can be kept, goes on, and says what is missing', async ({ page }) => {
  await start(page);
  await sell(page, 3);
  await button(page, 'Stock').click();
  await look(page, 'stock');
  await button(page, 'Count stock').click();
  await page.getByLabel('How many Coke').fill('15');
  await expect(dialog(page)).toContainText('Expected 17 · 2 short');
  await page.getByLabel('Find an item').click();
  await look(page, 'count');
  await button(page, 'Close').click();
  await page.reload();
  for (const digit of '1234') await button(page, digit).click();
  await button(page, 'Stock').click();
  await button(page, 'Go on').click();
  await expect(page.getByLabel('How many Coke')).toHaveValue('15');
  await button(page, 'Check the count').click();
  await expect(dialog(page)).toContainText('In stock now 17, then 15');
  await expect(dialog(page)).toContainText('K18 short');
  await look(page, 'check');
  await button(page, 'Save this count').click();
  await expect(item(page, /^Coke/)).toContainText('15 left');
  // Counted for the end of yesterday: what was sold since then still leaves the stock.
  await button(page, 'Count stock').click();
  await page.getByText('Counted at another time').click();
  const yesterday = await page.evaluate(() => { const d = new Date(Date.now() - 86400000); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`; });
  await page.getByLabel('Day').fill(yesterday);
  await page.getByLabel('Day').dispatchEvent('change');
  await expect(page.getByLabel('Time')).toHaveValue('23:59');
  await page.getByLabel('How many Coke').fill('50');
  await page.getByLabel('How many Nshima').fill('0');
  await look(page, 'count-past');
  await button(page, 'Check the count').click();
  await button(page, 'Save this count').click();
  await expect(item(page, /^Coke/)).toContainText('15 left');
  await expect(item(page, /^Nshima/)).toContainText('0 left');
  await item(page, /^Coke/).click();
  await button(page, 'History').click();
  await expect(dialog(page)).toContainText('Counted 50');
  await look(page, 'history');
  await button(page, 'Close').click();
  // What is lost leaves the stock, and a warning makes a shopping list.
  await button(page, 'Lost stock').click();
  await button(page, 'Add Coke').click();
  await page.getByLabel('How many').fill('5');
  await button(page, 'Expired').click();
  await look(page, 'lost');
  await button(page, 'Take it off the stock').click();
  await expect(item(page, /^Coke/)).toContainText('10 left');
  await item(page, /^Coke/).click();
  await page.getByText('Low stock warning').click();
  await page.getByLabel('Warn at').fill('12');
  await button(page, 'Save').click();
  await button(page, 'Shopping list').click();
  await expect(dialog(page)).toContainText('14 × Coke');
  await look(page, 'list');
  await button(page, 'Close').click();
  await button(page, 'Look back').click();
  await dialog(page).getByRole('button', { name: /^Counts/ }).click();
  await look(page, 'counts');
});

test('a bill is paid in parts, and the customer can be looked up', async ({ page }) => {
  await start(page);
  await sell(page, 4);
  await button(page, 'Unpaid').count().then(async (n) => { if (n) await button(page, 'Unpaid').click(); else { await page.getByRole('button', { name: /^Pay/ }).first().click(); await dialog(page).getByRole('button', { name: /^Unpaid/ }).click(); } });
  await page.getByLabel('Name').fill('Mary');
  await page.getByText('Add contact details').click();
  await page.getByLabel('WhatsApp number (optional)').fill('+260 977 123456');
  await look(page, 'name');
  await button(page, 'Continue').click();
  await expect(toast(page)).toContainText('Unpaid: K60, Mary');
  await button(page, 'More').click();
  await button(page, 'See customers').click();
  await page.getByLabel('Find a customer').fill('977');
  await look(page, 'customers');
  await dialog(page).getByRole('button', { name: /^Mary/ }).click();
  await dialog(page).getByRole('button', { name: /No\.|Coke/ }).click();
  await button(page, 'Take payment').click();
  await page.getByText('Only a part now').click();
  await page.getByLabel('Amount now').fill('100');
  await dialog(page).getByRole('button', { name: /^Cash/ }).click();
  await expect(toast(page)).toContainText('Enter a part of K60');
  await page.getByLabel('Amount now').fill('25');
  await look(page, 'part');
  await dialog(page).getByRole('button', { name: /^Cash/ }).click();
  await expect(toast(page)).toContainText('Paid K25, Cash. K35 left');
  await button(page, 'See customers').click();
  await dialog(page).getByRole('button', { name: /^Mary/ }).click();
  await expect(dialog(page)).toContainText('Owes K35');
  await look(page, 'customer');
  await button(page, 'Statement').click();
  await expect(dialog(page)).toContainText('To pay K35');
  await look(page, 'statement');
  await button(page, 'Close').click();
  await button(page, 'See customers').click();
  await dialog(page).getByRole('button', { name: /^Mary/ }).click();
  await page.getByRole('tab', { name: 'Details' }).click();
  await page.getByLabel('May owe at most (optional)').fill('40');
  await look(page, 'details');
  await button(page, 'Save').click();
  await button(page, 'Take payment').click();
  await expect(page.getByLabel('Amount')).toHaveValue('35');
  await dialog(page).getByRole('button', { name: /^Cash/ }).click();
  await expect(dialog(page)).toContainText('Owes nothing');
  await button(page, 'Close').click();
  await button(page, 'Report').click();
  await look(page, 'report');
  await expect(page.locator('main')).toContainText('K60');
});

test('a supplier is paid in parts, and goods go back', async ({ page }) => {
  await start(page);
  await button(page, 'Stock').click();
  await button(page, 'Purchases').click();
  await button(page, 'New purchase').click();
  await page.getByLabel('Supplier').fill('Shoprite');
  await button(page, 'Add Coke').click();
  await page.getByLabel('How many').fill('10');
  await button(page, 'Not paid yet').click();
  await look(page, 'purchase');
  await button(page, 'Add to stock').click();
  await button(page, 'Purchases').click();
  await button(page, 'Suppliers').click();
  await expect(dialog(page)).toContainText('You owe K90');
  await dialog(page).getByRole('button', { name: /^Shoprite/ }).click();
  await button(page, 'Pay Shoprite').click();
  await page.getByLabel('Amount').fill('40');
  await button(page, 'Cash').click();
  await button(page, 'Save payment').click();
  await expect(dialog(page)).toContainText('You owe K50');
  await look(page, 'supplier');
  await dialog(page).getByRole('button', { name: /10 Coke/ }).click();
  await look(page, 'bought');
  await button(page, 'Return goods').click();
  await page.getByLabel(/^Coke/).fill('2');
  await button(page, 'Return them').click();
  await expect(item(page, /^Coke/)).toContainText('28 left');
});
