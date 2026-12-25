// Two phones and the real server app. The server allows 10 new shops an hour, so clear its Redis cache between runs.
// MII_SERVER=http://localhost:8000 npx playwright test
import { test as base, expect } from '@playwright/test';

base.describe.configure({ mode: 'parallel' });
base.skip(!process.env.MII_SERVER, 'needs the server app');

const button = (page, name) => page.getByRole('button', { name, exact: true });
const tile = (page, name) => page.locator('.tile', { hasText: name });
const total = (page) => page.locator('#total');
const dialog = (page) => page.getByRole('dialog');

async function open(browser, user) {
  const page = await (await browser.newContext()).newPage();
  page.on('pageerror', (e) => { throw e; });
  await page.goto('/pos');
  await page.getByLabel('Name').fill(user);
  for (const digit of '1234') await button(page, digit).click();
  await button(page, 'Start').click();
  await expect(button(page, 'Walk-in')).toBeVisible();
  return page;
}

async function addItem(page, name, price) {
  await button(page, 'Items').click();
  await button(page, 'Add item').click();
  await page.getByLabel('Item name').fill(name);
  await page.getByLabel('Selling price').fill(price);
  await page.getByLabel('Category').fill('Food');
  await button(page, 'Save').click();
  await expect(dialog(page)).toHaveCount(0);
}

async function addCash(page) {
  await button(page, 'More').click();
  await button(page, 'Add payment method').click();
  await button(page, 'Cash').click();
  await button(page, 'Save').click();
  await expect(dialog(page)).toHaveCount(0);
}

async function share(page) {
  await button(page, 'More').click();
  await button(page, 'Share this shop').click();
  await page.getByLabel('Shop name').fill('Mii Restaurant');
  await page.getByLabel('Name of this phone').fill('Till');
  await button(page, 'Start sharing').click();
  return code(page);
}

async function code(page) {
  await expect(page.locator('.code')).toHaveText(/^\d{4} \d{4}$/);
  const text = await page.locator('.code').textContent();
  await button(page, 'Close').click();
  return text;
}

async function join(page, invite, name = 'Waiter') {
  if (!(await button(page, 'Join with a code').isVisible())) await button(page, 'More').click();
  await button(page, 'Join with a code').click();
  await page.getByLabel('Code').fill(invite);
  await page.getByLabel('Name of this phone').fill(name);
  await button(page, 'Join').click();
}

/** The till with Coke, Nshima and Cash, and a waiter's phone that joined it. */
const test = base.extend({
  phones: async ({ browser }, use) => {
    const [till, waiter] = await Promise.all([open(browser, 'Adam'), open(browser, 'Mary')]);
    await addItem(till, 'Coke', '15');
    await addItem(till, 'Nshima', '45.50');
    await addCash(till);
    const invite = await share(till);
    await join(waiter, invite);
    await button(waiter, 'Sell').click();
    await expect(tile(waiter, 'Nshima')).toBeVisible();
    await button(till, 'Sell').click();
    await use({ till, waiter });
    await till.context().close();
    await waiter.context().close();
  },
});

const payCash = async (page) => {
  await button(page, 'Pay').click();
  await dialog(page).getByRole('button', { name: /^Cash/ }).click();
};

const openFor = async (page, name) => {
  await button(page, 'Later').click();
  await dialog(page).getByLabel('Name').fill(name);
  await button(page, 'Continue').click();
};

test('a second phone gets the menu, and sales from both end up in both reports', async ({ phones: { till, waiter } }) => {
  await tile(till, 'Coke').click();
  await payCash(till);
  await tile(waiter, 'Nshima').click();
  await payCash(waiter);
  for (const page of [till, waiter]) {
    await button(page, 'Report').click();
    await expect(page.locator('main')).toContainText('K60.50', { timeout: 15000 });
    await expect(page.getByRole('row', { name: /^Mary K45.50/ })).toBeVisible();
    await expect(page.getByRole('row', { name: /^Adam K15/ })).toBeVisible();
  }
  // The report that is open follows the other phone by itself, unpaid sales included.
  await button(waiter, 'Sell').click();
  await tile(waiter, 'Coke').click();
  await button(waiter, 'Pay').click();
  await dialog(waiter).getByRole('button', { name: /^Unpaid/ }).click();
  await waiter.getByLabel('Name').fill('John');
  await button(waiter, 'Continue').click();
  await expect(till.getByRole('row', { name: /^Mary K45.50 K15/ })).toBeVisible({ timeout: 15000 });
  await button(waiter, 'More').click();
  await expect(waiter.locator('main')).toContainText('Up to date');
  await expect(waiter.locator('main')).toContainText('Till');
});

test('a phone without internet keeps selling, says what waits, and sends it when it is back', async ({ phones: { till, waiter } }) => {
  await waiter.context().setOffline(true);
  await tile(waiter, 'Nshima').click();
  await payCash(waiter);
  await button(waiter, 'More').click();
  await expect(waiter.locator('main')).toContainText(/No connection.*waiting/);
  await waiter.reload({ waitUntil: 'commit' }).catch(() => {});
  await tile(till, 'Coke').click();
  await payCash(till);
  await waiter.context().setOffline(false);
  await button(till, 'Report').click();
  await expect(till.locator('main')).toContainText('K60.50', { timeout: 20000 });
});

test('adds to one table from two phones at once', async ({ phones: { till, waiter } }) => {
  await tile(till, 'Coke').click();
  await openFor(till, 'Table 5');
  const table = (page) => page.getByRole('button', { name: /Table 5/ });
  await expect(table(waiter)).toBeVisible({ timeout: 15000 });
  await Promise.all([table(till).click(), table(waiter).click()]);
  await Promise.all([tile(till, 'Coke').click(), tile(waiter, 'Nshima').click()]);
  for (const page of [till, waiter]) await expect(total(page)).toHaveText('K75.50', { timeout: 15000 });
});

test('never takes money for a sale that another phone just changed', async ({ phones: { till, waiter } }) => {
  await tile(till, 'Coke').click();
  await openFor(till, 'Table 5');
  const table = (page) => page.getByRole('button', { name: /Table 5/ });
  await expect(table(waiter)).toBeVisible({ timeout: 15000 });
  await table(till).click();
  await button(till, 'Pay').click();
  await table(waiter).click();
  const sent = waiter.waitForResponse((r) => r.url().endsWith('mii.api.sync'));
  await tile(waiter, 'Nshima').click();
  await sent;
  await till.waitForResponse(async (r) => r.url().endsWith('mii.api.sync') && (await r.text()).includes('Nshima'), { timeout: 20000 });
  await expect(dialog(till)).toBeVisible();
  await dialog(till).getByRole('button', { name: /^Cash/ }).click();
  await expect(till.getByRole('status')).toContainText('Another phone changed this sale');
  await expect(total(till)).toHaveText('K60.50');
});

test('a removed phone stops sharing and keeps its sales', async ({ phones: { till, waiter } }) => {
  await button(till, 'More').click();
  await till.getByRole('button', { name: /^Waiter/ }).click();
  await button(till, 'Remove Waiter').click();
  await expect(dialog(till)).toHaveCount(0);
  await button(waiter, 'More').click();
  await expect(button(waiter, 'Share this shop')).toBeVisible({ timeout: 20000 });
  await button(waiter, 'Items').click();
  await expect(waiter.locator('main')).toContainText('Nshima');
});

test('a wrong code is refused, and stopping and joining again doubles nothing', async ({ phones: { till, waiter } }) => {
  await tile(waiter, 'Nshima').click();
  await payCash(waiter);
  await button(till, 'Report').click();
  await expect(till.locator('main')).toContainText('K45.50', { timeout: 15000 });
  await button(waiter, 'More').click();
  await button(waiter, 'Stop sharing').click();
  await dialog(waiter).getByRole('button', { name: 'Stop sharing' }).click();
  await join(waiter, '0000 0000');
  await expect(waiter.getByRole('status').last()).toContainText('wrong or too old');
  await button(waiter, 'Close').click();
  await button(till, 'More').click();
  await button(till, 'Add a phone').click();
  await join(waiter, await code(till), 'Waiter 2');
  await expect(waiter.locator('main')).toContainText('Up to date', { timeout: 15000 });
  for (const page of [waiter, till]) {
    await button(page, 'Report').click();
    await expect(page.locator('main')).toContainText('K45.50');
    await expect(page.locator('main')).not.toContainText('K91');
  }
});

test('sales reach the shop\'s own ERPNext', async ({ phones: { till } }) => {
  base.skip(!process.env.ERP_KEY, 'needs ERP_KEY and ERP_SECRET of a user of the test ERPNext');
  await tile(till, 'Coke').click();
  await payCash(till);
  await button(till, 'More').click();
  await button(till, 'Connect ERPNext').click();
  await till.getByLabel('ERPNext address').fill('http://shop.example.com');
  await till.getByLabel('API key').fill(process.env.ERP_KEY);
  await till.getByLabel('API secret').fill(process.env.ERP_SECRET);
  await button(till, 'Connect').click();
  await expect(till.locator('.toast')).toContainText('Enter the address of your ERPNext');
  await till.getByLabel('ERPNext address').fill('http://127.0.0.1:8000');
  await button(till, 'Connect').click();
  await expect(till.locator('.toast')).toContainText('Connected to');
  await expect(async () => {
    await button(till, 'Check now').click();
    await expect(till.getByRole('region', { name: 'ERPNext' })).toContainText('Up to date.', { timeout: 1500 });
  }).toPass({ timeout: 40000 });
  await till.screenshot({ path: 'test-results/erpnext.png', fullPage: true });
});

test('the code screen says when the other phone has joined', async ({ phones: { till, waiter }, browser }) => {
  await button(till, 'More').click();
  await button(till, 'Add a phone').click();
  await expect(till.locator('.code')).toHaveText(/^\d{4} \d{4}$/);
  const third = await open(browser, 'John');
  await join(third, await till.locator('.code').textContent(), 'Kitchen');
  await expect(till.locator('.toast')).toHaveText('Kitchen joined', { timeout: 10000 });
  await expect(dialog(till)).toHaveCount(0);
  await third.context().close();
});

test('when both phones take the money for one sale, it counts once and the second is told', async ({ phones: { till, waiter } }) => {
  await tile(till, 'Coke').click();
  await openFor(till, 'Table 5');
  const table = (page) => page.getByRole('button', { name: /Table 5/ });
  await expect(table(waiter)).toBeVisible({ timeout: 15000 });
  await waiter.context().setOffline(true);
  await table(waiter).click();
  await button(waiter, 'Pay').click();
  await button(waiter, 'Add payment method').click();
  await button(waiter, 'Mobile money').click();
  await button(waiter, 'Airtel').click();
  await waiter.getByLabel('Phone number').fill('0977123456');
  await button(waiter, 'Save').click();
  await dialog(waiter).getByRole('button', { name: /^Airtel/ }).click();
  const sent = till.waitForResponse((r) => r.url().endsWith('mii.api.sync') && r.request().postData().includes('"closedAt":1'));
  await table(till).click();
  await payCash(till);
  await sent;
  await waiter.context().setOffline(false);
  await expect(waiter.locator('.toast')).toContainText('recorded as Cash by another phone', { timeout: 20000 });
  await button(waiter, 'Report').click();
  await expect(waiter.locator('main')).toContainText('K15');
  await expect(waiter.locator('main')).not.toContainText('K30');
});

test('sales that the server has need no backup, and a sale still waiting does', async ({ phones: { till } }) => {
  await tile(till, 'Coke').click();
  await payCash(till);
  await button(till, 'More').click();
  await expect(till.locator('main')).toContainText('Up to date');
  await till.context().setOffline(true);
  const tomorrow = async () => till.clock.setFixedTime(new Date(Date.now() + 24 * 3600 * 1000));
  await tomorrow();
  await button(till, 'Report').click();
  await expect(till.locator('.days')).toContainText('Today');
  await expect(button(till, 'Save backup')).toHaveCount(0);
  await till.clock.setFixedTime(new Date());
  await button(till, 'Sell').click();
  await tile(till, 'Nshima').click();
  await payCash(till);
  await tomorrow();
  await button(till, 'Report').click();
  await expect(till.locator('main')).toContainText('Some earlier sales are only on this phone.');
  await till.context().setOffline(false);
  await expect(async () => {
    await button(till, 'Sell').click();
    await button(till, 'Report').click();
    await expect(button(till, 'Save backup')).toHaveCount(0, { timeout: 500 });
  }).toPass({ timeout: 40000 });
});
