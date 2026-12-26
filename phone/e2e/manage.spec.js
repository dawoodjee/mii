// The management app, with made-up answers of the server. What the server does with them is in mii/test_office.py.
import { readFile } from 'node:fs/promises';
import { expect, test } from '@playwright/test';

const row = (id, name, status, more) => ({ id, name, status, plan: status === 'none' ? null : status === 'free' ? 'Free' : 'Private', until: null, founder: false, since: '2026-12-20', currency: 'ZMW', phones: 1, seen: 120, ...more });
const late = row('t1', 'Late Payer', 'waiting');
const shops = [late, row('t2', 'Mama <b>Kitchen</b>', 'free'), row('t3', 'Corner', 'none', { seen: null }), row('t4', 'Old', 'deleted')];
const detail = { ...late, list: [{ id: 'p1', name: 'Till', seen: 60, about: '' }], agreed: [{ plan: 'Private', who: 'Mary', at: '2026-12-20 10:00', words: 'We analyse nothing.' }], payments: [], erpnext: null, deleted: [] };
const payment = { id: 'm1', team: 't1', shop: 'Late Payer', plan: 'Private', amount: 'K28,000', reference: 'MP1', until: null, at: '2026-12-26 10:00', undone: false };
const offer = { modified: 'x', ask: false, how_to_pay: '', contact: '', places: 100, taken: 1, plans: [{ title: 'Free', price: '', support: 'Email', words: 'All', free: true }, { title: 'Private', price: '$1,000', support: '', words: 'Nothing', free: false }] };
const answers = {
  'office.today': { shops: 3, new: 1, active: 2, phones: 3, paid: 0, free: 1, none: 1, ask: false, places: 100, places_left: 99, waiting: [late], ending: [], ended: [], erpnext: [], how_to_pay: false },
  'office.shops': shops, 'office.shop': detail,
  'office.pay': { ...detail, status: 'paid', founder: true, payments: [payment] },
  'office.undo_payment': { ...detail, payments: [{ ...payment, undone: true }] },
  'office.subscribers': { shops: [late], payments: [payment], places: 100, places_left: 99 },
  'office.settings': offer, 'office.save_settings': { ...offer, ask: true, how_to_pay: 'Send it to 1' },
  'office.insights': {
    shops: 2, stay: [{ days: 7, of: 2, shops: 1 }, { days: 30, of: 0, shops: 0 }], stuck: [{ step: 'Made a sale', shops: 1 }], features: [{ name: 'Taxes', with: 1, with_still: 1, without: 1, without_still: 0 }],
    failures: [{ version: '', device: '', failed: 2, used: 9, shops: 1 }],
    selling: { sales: 4, currency: 'ZMW', average: 1250.5, hours: Array.from({ length: 24 }, (_, h) => (h === 12 ? 4 : 0)), days: [0, 0, 0, 0, 4, 0, 0], paid: [{ name: 'Cash', sales: 3 }, { name: 'Unpaid', sales: 1 }], waited: 2.4, settled: 1, categories: [{ name: 'Meals', amount: 5000 }], prices: [{ item: 'coke', shops: 3, price: 17.5, low: 15, high: 20 }], enough: 3 },
  },
};

const asked = [];
test.beforeEach(async ({ page }) => {
  asked.length = 0;
  await page.route('**/manage**', async (route) => {
    const path = new URL(route.request().url()).pathname;
    const type = { js: 'text/javascript', mjs: 'text/javascript', css: 'text/css', png: 'image/png' }[path.split('.').pop()] ?? 'text/html';
    await route.fulfill({ body: await readFile(`../mii/manage_app${path === '/manage' ? '/index.html' : path.slice(7)}`), contentType: type });
  });
  await page.route('**/api/method/mii.*', async (route) => {
    const method = route.request().url().split('/mii.')[1];
    asked.push([method, route.request().postDataJSON()]);
    if (method === 'office.delete_shop') return route.fulfill({ status: 417, json: { exc_type: 'ValidationError', _server_messages: JSON.stringify([JSON.stringify({ message: "Type the shop's name exactly to confirm" })]) } });
    await route.fulfill({ json: { message: answers[method] } });
  });
});
const button = (page, name) => page.getByRole('button', { name, exact: true });
const dialog = (page) => page.getByRole('dialog');

test('a payment is recorded for the shop that waits for it, and undone', async ({ page }) => {
  await page.goto('/manage');
  await expect(page.locator('.stats')).toContainText('99');
  await page.getByRole('button', { name: /Late Payer/ }).click();
  await expect(page.getByRole('heading', { name: 'Late Payer' })).toBeVisible();
  await button(page, 'Record a payment').click();
  await dialog(page).getByLabel('What came in').fill('K28,000');
  await dialog(page).getByLabel('Reference').fill('MP1');
  await button(page, 'Save').click();
  await expect(page.locator('.toast')).toHaveText('Late Payer has paid');
  expect(asked.at(-1)).toEqual(['office.pay', { team: 't1', amount: 'K28,000', reference: 'MP1', until: null }]);
  await expect(page.locator('.state')).toHaveText('Private, paid once');
  await button(page, 'Undo the payment of K28,000').click();
  await button(page, 'Undo').click();
  await expect(page.locator('.undone')).toContainText('K28,000');
  await expect(button(page, 'Record a payment')).toBeVisible();
});

test('shops are found by name and by plan, and a name is never HTML', async ({ page }) => {
  await page.goto('/manage#Shops');
  await expect(page.locator('.item')).toHaveCount(3);
  await expect(page.locator('main')).toContainText('Mama <b>Kitchen</b>');
  await button(page, 'Free 1').click();
  await expect(page.locator('.item')).toHaveCount(1);
  await button(page, 'All 3').click();
  await page.getByLabel('Search').fill('corn');
  await expect(page.locator('.item')).toHaveText(/Corner.*last seen never/);
  await page.locator('.item').click();
  await expect(page).toHaveURL(/#shop\/t3$/);
  await page.goBack();
  await expect(page.getByLabel('Search')).toHaveValue('corn');
});

test('deleting a shop says what the server refused', async ({ page }) => {
  await page.goto('/manage#shop/t1');
  await button(page, 'Delete this shop').click();
  await dialog(page).getByRole('button', { name: 'Delete this shop' }).click();
  await expect(page.locator('.toast')).toHaveText("Type the shop's name exactly to confirm");
  await expect(dialog(page)).toBeVisible();
});

test('asking shops to choose a plan is confirmed first', async ({ page }) => {
  await page.goto('/manage#Settings');
  await page.getByLabel('Ask shops to choose a plan').check();
  await button(page, 'Save').click();
  await expect(dialog(page)).toContainText('"How to pay" is still empty');
  expect(asked.map(([m]) => m)).toEqual(['office.settings']);
  await button(page, 'Start asking').click();
  await expect(page.locator('.toast')).toHaveText('Saved');
  expect(asked.at(-1)[1]).toMatchObject({ modified: 'x', ask: 1, places: '100', offers: [{ title: 'Free' }, { title: 'Private', price: '$1,000' }] });
});

test('the insights fit a phone and say what they are based on', async ({ page }) => {
  await page.goto('/manage#Insights');
  await expect(page.getByRole('region', { name: 'Do shops stay?' })).toContainText('50%, 1 of 2');
  await expect(page.getByRole('region', { name: 'Do shops stay?' })).toContainText('Too early');
  await expect(page.getByRole('region', { name: 'How customers pay' })).toContainText('within 2 days');
  await expect(page.getByRole('region', { name: 'Usual prices' })).toContainText('K17.50');
  await button(page, '30 days').click();
  await expect.poll(() => asked.at(-1)).toEqual(['office.insights', { days: 30 }]);
  for (const name of ['Today', 'Shops', 'Subscribers', 'Insights', 'Settings']) {
    await button(page, name).click();
    await expect(page.getByRole('heading', { level: 1, name })).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth - innerWidth)).toBe(0);
    await expect(button(page, 'Settings')).toBeInViewport({ ratio: 1 });
  }
});
