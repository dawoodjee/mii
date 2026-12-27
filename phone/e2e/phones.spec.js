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

/** The test ERPNext can have several companies. */
async function chooseIfAsked(page, name, submit) {
  const choice = dialog(page).getByRole('button', { name, exact: true });
  await expect(choice.or(page.locator('.toast', { hasText: 'Connected to' })).first()).toBeVisible({ timeout: 15000 });
  if (!await choice.isVisible()) return;
  await choice.click();
  await button(page, submit).click();
  await expect(page.locator('.toast')).toContainText('Connected to');
}

/** The recovery code that each page was shown. */
const recoveryOf = new WeakMap();

async function share(page) {
  await button(page, 'More').click();
  await button(page, 'Share this shop').click();
  await page.getByLabel('Shop name').fill('Mii Restaurant');
  await page.getByLabel('Name of this phone').fill('Till');
  await button(page, 'Start sharing').click();
  await expect(page.locator('.code')).toHaveText(/^(\w{4} ){3}\w{4}$/);
  recoveryOf.set(page, await page.locator('.code').textContent());
  await button(page, 'Close').click();
  await expect(page.locator('main')).toContainText('Recovery code made just now.');
  await button(page, 'Add a phone').click();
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
  await chooseIfAsked(till, process.env.ERP_COMPANY ?? 'Mii Restaurant', 'Connect');
  await expect(async () => {
    await button(till, 'Check now').click();
    await expect(till.getByRole('region', { name: 'ERPNext' })).toContainText('Up to date.', { timeout: 1500 });
  }).toPass({ timeout: 40000 });
  await till.screenshot({ path: 'test-results/erpnext.png', fullPage: true });
});

test('with ERPNext the items, prices and stock come from there', async ({ phones: { till, waiter } }) => {
  base.skip(!process.env.ERP_KEY, 'needs ERP_KEY and ERP_SECRET of a user of the test ERPNext');
  const erp = async (path, method, data) => {
    const answer = await till.request.fetch(`/api/resource/${path}`, { method, data, headers: { Authorization: `token ${process.env.ERP_KEY}:${process.env.ERP_SECRET}` } });
    expect(answer.ok(), await answer.text()).toBe(true);
    return (await answer.json()).data;
  };
  const tag = Date.now().toString(36);
  const [company] = await erp('Company?filters=[["default_currency","=","ZMW"]]&fields=["name"]', 'GET');
  const list = await erp('Price List', 'POST', { price_list_name: `Till ${tag}`, selling: 1, enabled: 1, currency: 'ZMW' });
  const shelf = await erp('Warehouse', 'POST', { warehouse_name: `Shelf ${tag}`, company: company.name });
  const item = await erp('Item', 'POST', { item_code: `Fanta ${tag}`, item_group: 'Products', stock_uom: 'Nos' });
  const price = await erp('Item Price', 'POST', { item_code: item.name, price_list: list.name, price_list_rate: 12.5 });
  const entry = { stock_entry_type: 'Material Receipt', company: company.name, docstatus: 1 };
  await erp('Stock Entry', 'POST', { ...entry, items: [{ item_code: item.name, t_warehouse: shelf.name, qty: 10, basic_rate: 5 }] });

  await button(till, 'More').click();
  await button(till, 'Connect ERPNext').click();
  await till.getByLabel('ERPNext address').fill('http://127.0.0.1:8000');
  await till.getByLabel('API key').fill(process.env.ERP_KEY);
  await till.getByLabel('API secret').fill(process.env.ERP_SECRET);
  await button(till, 'Connect').click();
  await chooseIfAsked(till, company.name, 'Connect');
  await till.getByRole('button', { name: /^Items and prices/ }).click();
  await button(till, "Use ERPNext's items").click();
  await dialog(till).getByRole('button', { name: list.name }).click();
  await button(till, "Use ERPNext's items").click();
  await till.getByRole('button', { name: /^Stock ?Mii/ }).click();
  await button(till, "Use ERPNext's stock").click();
  await dialog(till).getByRole('button', { name: shelf.name }).click();
  await button(till, "Use ERPNext's stock").click();
  await expect(till.getByRole('region', { name: 'ERPNext' })).toContainText(shelf.name);
  await till.screenshot({ path: 'test-results/erpnext-choices.png', fullPage: true });

  await button(waiter, 'Sell').click();
  await button(waiter, 'Products').click({ timeout: 30000 });
  await expect(tile(waiter, item.name)).toContainText('K12.50');
  await expect(tile(waiter, item.name)).toContainText('10 left', { timeout: 30000 });
  await tile(waiter, item.name).click();
  await tile(waiter, item.name).click();
  await payCash(waiter);
  await expect(tile(waiter, item.name)).toContainText('8 left');
  await expect.poll(async () => (await erp(`Bin?filters=[["item_code","=","${item.name}"]]&fields=["actual_qty"]`, 'GET'))[0].actual_qty, { timeout: 30000 }).toBe(8);
  await expect(tile(waiter, item.name)).toContainText('8 left');

  await erp(`Item Price/${price.name}`, 'PUT', { price_list_rate: 13 });
  await button(till, 'Check now').click();
  await expect(tile(waiter, item.name)).toContainText('K13', { timeout: 30000 });
  await button(waiter, 'Items').click();
  await waiter.getByRole('button', { name: new RegExp(item.name) }).click();
  await expect(waiter.getByLabel('Selling price')).toBeDisabled();
  await expect(dialog(waiter)).toContainText('come from ERPNext');
  await waiter.screenshot({ path: 'test-results/erpnext-item.png' });
  await button(waiter, 'Close').click();
  await button(waiter, 'Stock').click();
  await expect(waiter.locator('main')).toContainText('8 left');
  await waiter.screenshot({ path: 'test-results/erpnext-stock.png' });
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
  // With its number, because a button of the form that is just closing is called Airtel too.
  await dialog(waiter).getByRole('button', { name: /^Airtel ?0977/ }).click();
  const sent = till.waitForResponse((r) => r.url().endsWith('mii.api.sync') && r.request().postData().includes('"closedAt":1'));
  await table(till).click();
  await payCash(till);
  await sent;
  await waiter.context().setOffline(false);
  await expect(waiter.locator('.toast')).toContainText('as Cash. Paid twice?', { timeout: 20000 });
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
  await expect(till.locator('main')).toContainText('Some sales are only on this phone.');
  await till.context().setOffline(false);
  await expect(async () => {
    await button(till, 'Sell').click();
    await button(till, 'Report').click();
    await expect(button(till, 'Save backup')).toHaveCount(0, { timeout: 500 });
  }).toPass({ timeout: 40000 });
});

test('a new phone gets everything back with the recovery code after all phones are lost', async ({ phones: { till, waiter }, browser }) => {
  await tile(waiter, 'Nshima').click();
  await payCash(waiter);
  await tile(till, 'Coke').click();
  await openFor(till, 'John');
  for (const page of [till, waiter]) {
    await button(page, 'More').click();
    await expect(page.locator('main')).toContainText('Up to date');
    await expect(page.locator('main')).toContainText('Recovery code made just now.');
  }
  await till.context().setOffline(true);
  await waiter.context().setOffline(true);
  const fresh = await open(browser, 'Adam');
  await join(fresh, recoveryOf.get(till), 'New till');
  await button(fresh, 'Report').click();
  await expect(fresh.locator('main')).toContainText('K45.50', { timeout: 15000 });
  await expect(fresh.locator('main')).toContainText('Still open: 1 sale, K15');
  await button(fresh, 'More').click();
  await button(fresh, 'Make a new one').click();
  await fresh.screenshot({ path: 'test-results/recovery-renew.png' });
  await button(fresh, 'Make a new code').click();
  await expect(fresh.locator('.code')).toHaveText(/^(\w{4} ){3}\w{4}$/);
  await fresh.screenshot({ path: 'test-results/recovery.png' });
  const late = await open(browser, 'Thief');
  await join(late, recoveryOf.get(till), 'Old code');
  await expect(late.getByRole('status').last()).toContainText('wrong or too old');
  await fresh.context().close();
  await late.context().close();
});

test('test data deleted on the server disappears from an open report, and comes back', async ({ phones: { till, waiter }, request }) => {
  base.skip(!process.env.ERP_KEY, 'needs ERP_KEY and ERP_SECRET of an administrator');
  test.slow();
  const headers = { Authorization: `token ${process.env.ERP_KEY}:${process.env.ERP_SECRET}`, Host: 'test.localhost' };
  const admin = async (method, data) => {
    const answer = await request.post(`${process.env.MII_SERVER}/api/method/mii.manage.${method}`, { headers, data });
    expect(answer.status(), method).toBe(200);
    return (await answer.json()).message;
  };
  await tile(till, 'Coke').click();
  await payCash(till);
  await tile(waiter, 'Nshima').click();
  await payCash(waiter);
  await button(till, 'Report').click();
  await expect(till.locator('.cards')).toContainText('K60.50', { timeout: 15000 });
  // An administrator deletes one sale in Frappe's own list.
  const rest = async (path) => (await (await request.get(`/api/resource/${path}`, { headers })).json()).data;
  const [sale] = await rest(`Mii Record?fields=["name","team"]&filters=[["what","=","45.50, Paid, Mary: 1 Nshima"]]&order_by=creation desc&limit=1`);
  const { team } = sale;
  expect((await request.delete(`${process.env.MII_SERVER}/api/resource/Mii Record/${sale.name}`, { headers })).status()).toBe(202);
  const [{ name: deletion }] = await rest(`Mii Deletion?filters=[["team","=","${team}"]]`);
  await expect(till.locator('.cards')).toContainText('K151 sale', { timeout: 15000 });
  await expect(till.locator('main')).not.toContainText('Mary');
  await admin('put_back', { deletion });
  await expect(till.locator('.cards')).toContainText('K60.50', { timeout: 15000 });
  // The users go from both phones, once: whoever adds themselves again stays.
  await admin('delete', { team, users: 1, confirm: 'Mii Restaurant' });
  for (const page of [till, waiter]) await expect(page.locator('main')).toContainText('Add yourself', { timeout: 15000 });
  await till.getByLabel('Name').fill('Ruth');
  for (const digit of '4321') await button(till, digit).click();
  await button(till, 'Start').click();
  await expect(till.locator('.cards')).toContainText('K60.50');
  await till.waitForTimeout(6000);
  await till.reload();
  await expect(till.locator('main')).toContainText('Ruth');
  // Everything else goes too, down to an empty menu.
  const { upto } = await admin('shop_data', { team });
  const all = { sale: 'all', item: 'all', customer: 'all', method: 'all', stock: 'all' };
  await admin('delete', { team, picks: all, upto, confirm: 'Mii Restaurant' });
  for (const digit of '4321') await button(till, digit).click();
  await button(till, 'Sell').click();
  await expect(till.locator('main, .sell').first()).toContainText('Add your menu', { timeout: 15000 });
});

test('a shop chooses what may be done with its data, and nothing is counted before', async ({ browser }) => {
  base.skip(process.env.MII_SERVER !== 'stand-in', 'the stand-in server asks a shop with the name Plans');
  const page = await open(browser, 'Mary');
  const uses = [];
  page.on('request', (r) => { if (r.url().endsWith('mii.api.sync')) uses.push(r.postDataJSON().use ?? null); });
  await button(page, 'More').click();
  await button(page, 'Share this shop').click();
  await page.getByLabel('Shop name').fill('Plans');
  await page.getByLabel('Name of this phone').fill('Till');
  await button(page, 'Start sharing').click();
  await expect(page.locator('.code')).toHaveText(/^(\w{4} ){3}\w{4}$/);
  await button(page, 'Close').click();
  const free = dialog(page).getByRole('region', { name: 'Free' });
  await expect(free).toContainText('names of customers and staff', { timeout: 15000 });
  await expect(dialog(page).getByRole('region', { name: 'Private' })).toContainText('K100 a month');
  await expect(dialog(page)).toContainText('Founder places left: 12.');
  await button(page, 'Not now').click();
  await expect(dialog(page)).toHaveCount(0);
  await expect(page.locator('main')).toContainText('Nothing is analysed until you choose.');
  await button(page, 'Report').click();
  await button(page, 'More').click();
  await expect.poll(() => uses.length).toBeGreaterThan(1);
  expect(uses.filter(Boolean)).toEqual([]);

  await page.getByRole('button', { name: /^Choose a plan/ }).click();
  await button(page, 'Agree and use for free').click();
  await expect(page.locator('main')).toContainText('Tap to see what we do with your data.');
  await button(page, 'Report').click();
  await expect.poll(() => uses.filter(Boolean).at(-1)?.counts, { timeout: 15000 }).toEqual({ Report: 1 });

  await button(page, 'More').click();
  await page.getByRole('button', { name: /^Free/ }).click();
  await button(page, 'Choose Private').click();
  await expect(dialog(page)).toContainText('0977 000 000');
  await button(page, 'OK').click();
  await expect(page.locator('main')).toContainText('Waiting for your payment. Nothing is analysed.');
  uses.length = 0;
  await button(page, 'Report').click();
  await expect.poll(() => uses.length, { timeout: 15000 }).toBeGreaterThan(0);
  expect(uses.filter(Boolean)).toEqual([]);
  await page.context().close();
});
