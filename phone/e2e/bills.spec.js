// Split payments, bills that are changed, sent and printed, purchases and petty cash. The server is the stand-in, and nothing
// really goes out: the share sheet, the print window and other pages are caught.
import { test, expect } from '@playwright/test';
import { readFile } from 'node:fs/promises';

test.skip(process.env.MII_SERVER !== 'stand-in', 'needs the stand-in server');

const button = (page, name) => page.getByRole('button', { name, exact: true });
const dialog = (page) => page.getByRole('dialog');
const tile = (page, name) => page.locator('.tile', { hasText: name });
const total = (page) => page.locator('#total');
const toast = (page) => page.locator('.toast');
const choice = (page, name) => dialog(page).getByRole('button', { name });

async function unlock(page, pin) { for (const digit of pin) await button(page, digit).click(); }

/** A till with Coke for K15, Nshima for K45.50, Cash and Airtel. */
async function start(page) {
  await page.addInitScript(() => {
    window.sent = []; window.printed = []; window.opened = [];
    window.print = () => window.printed.push((document.querySelector('.paper') ?? document.body).innerText);
    window.open = (url) => { window.opened.push(url); return {}; };
    navigator.canShare = () => true;
    navigator.share = async ({ files, text }) => { window.sent.push({ name: files?.[0].name, pdf: files ? await files[0].text() : null, text }); };
  });
  page.on('pageerror', (e) => { throw e; });
  await page.goto('/pos');
  await page.getByLabel('Name').fill('Adam');
  await unlock(page, '1234');
  await button(page, 'Start').click();
  for (const [name, price, category] of [['Coke', '15', 'Drinks'], ['Nshima', '45.50', 'Food']]) {
    await button(page, 'Items').click();
    await button(page, 'Add item').click();
    await page.getByLabel('Item name').fill(name);
    await page.getByLabel('Selling price').fill(price);
    await page.getByLabel('Category').fill(category);
    await button(page, 'Save').click();
  }
  await button(page, 'More').click();
  await button(page, 'Add payment method').click();
  await button(page, 'Save').click();
  await button(page, 'Add payment method').click();
  await button(page, 'Mobile money').click();
  await button(page, 'Airtel').click();
  await page.getByLabel('Phone number').fill('0977000111');
  await button(page, 'Save').click();
  await expect(dialog(page)).toHaveCount(0);
  await button(page, 'Sell').click();
}

async function share(page, name) {
  await button(page, 'More').click();
  await button(page, 'Share this shop').click();
  await page.getByLabel('Shop name').fill(name);
  await page.getByLabel('Name of this phone').fill('Till');
  await button(page, 'Start sharing').click();
  await expect(page.locator('.code')).toHaveText(/\w{4}$/);
  await button(page, 'Close').click();
  await button(page, 'Sell').click();
}

/** Leaves a bill of one Coke and one Nshima unpaid. */
async function owes(page, name) {
  await button(page, 'Sell').click();
  await tile(page, 'Coke').click();
  await tile(page, 'Nshima').click();
  await button(page, 'Pay').click();
  await choice(page, /^Unpaid/).click();
  await page.getByLabel('Name').fill(name);
  await button(page, 'Continue').click();
  await expect(toast(page)).toContainText(`Unpaid: K60.50, ${name}`);
}

async function bills(page) {
  await button(page, 'Report').click();
  await button(page, 'Unpaid bills').click();
}

async function contact(page, name, phone, email) {
  await button(page, `Contact of ${name}`).click();
  await page.getByLabel('WhatsApp number').fill(phone);
  await page.getByLabel('E-mail').fill(email);
  await button(page, 'Save').click();
  await expect(button(page, `Contact of ${name}`)).toBeVisible();
}

const sent = (page) => page.evaluate(() => window.sent);

test('the count sits on the corner of its tile, and next to the price in a list', async ({ page }) => {
  await start(page);
  const coke = tile(page, 'Coke');
  await coke.click();
  await coke.click();
  await expect(page.locator('.tile em')).toHaveText('2');
  const at = async () => page.evaluate(() => {
    const em = document.querySelector('.tile em').getBoundingClientRect(), t = document.querySelector('.tile.on').getBoundingClientRect();
    return { right: Math.round(em.right - t.right), top: Math.round(em.top - t.top), height: Math.round(em.height), tile: Math.round(t.height) };
  });
  expect(await at()).toMatchObject({ right: 4, top: -6, height: 24 });
  await page.screenshot({ path: 'test-results/counter.png' });
  await button(page, 'Drinks').click();
  expect(await at()).toMatchObject({ right: 4, top: -6, height: 24 });
  await button(page, 'Show as a list').click();
  await expect(page.locator('.rows .tile em')).toBeVisible();
  const row = await at();
  expect(Math.abs(row.top * 2 + row.height - row.tile)).toBeLessThanOrEqual(2); // in the middle of its row
  expect(row.right).toBeLessThanOrEqual(0);
});

test('one bill is paid in several ways', async ({ page }) => {
  await start(page);
  await tile(page, 'Coke').click();
  await tile(page, 'Nshima').click();
  await button(page, 'Pay').click();
  await choice(page, /^Split/).click();
  await expect(dialog(page)).toContainText('K60.50 left to pay');
  await page.getByLabel('Amount').fill('20');
  await choice(page, /^Airtel/).click();
  await expect(dialog(page)).toContainText('K40.50 left to pay');
  await page.getByLabel('Amount').fill('100');
  await choice(page, /^Airtel/).click();
  await expect(toast(page)).toContainText('Only K40.50 is left to pay');
  await page.screenshot({ path: 'test-results/split.png' });
  await button(page, 'Remove Airtel 0977000111 K20').click();
  await expect(dialog(page)).toContainText('K60.50 left to pay');
  await page.getByLabel('Amount').fill('20');
  await choice(page, /^Airtel/).click();
  await page.getByLabel('Amount').fill('50');
  await choice(page, 'Cash').click();
  await expect(toast(page)).toContainText('Paid K60.50, Airtel 0977000111 + Cash. Change K9.50');
  await button(page, 'Report').click();
  await expect(page.getByRole('row', { name: /^Cash/ })).toHaveText('CashK40.50');
  await expect(page.getByRole('row', { name: /^Airtel/ })).toHaveText('Airtel 0977000111K20');
  await page.reload();
  await unlock(page, '1234');
  await button(page, 'Not today').click();
  await button(page, 'Report').click();
  await expect(page.getByRole('row', { name: /^Cash/ })).toHaveText('CashK40.50');
});

test('an admin changes a bill that is owed, and a waiter can only take the money', async ({ page }) => {
  await start(page);
  await owes(page, 'Mary');
  await bills(page);
  await page.screenshot({ path: 'test-results/unpaid.png' });
  await button(page, 'Open the bill of K60.50 of Mary').click();
  await button(page, 'Edit bill').click();
  await button(page, 'One more Coke').click();
  await button(page, 'One less Nshima').click();
  await page.getByLabel('Add an item').fill('nsh');
  await button(page, 'Add Nshima').click();
  await button(page, 'Add Coke').click();
  await expect(dialog(page).locator('.total')).toHaveText('TotalK90.50');
  await page.screenshot({ path: 'test-results/edit-bill.png' });
  await button(page, 'Save changes').click();
  await expect(toast(page)).toContainText('The bill is now K90.50');
  await expect(dialog(page)).toContainText('3 × Coke');
  await button(page, 'Close').click();
  await button(page, 'Stock').click();
  await expect(page.getByRole('button', { name: /^Coke/ })).toContainText('-3 in stock');
  await button(page, 'More').click();
  await button(page, 'Add user').click();
  await page.getByLabel('Name').fill('John');
  await unlock(page, '1111');
  await button(page, 'Save').click();
  await button(page, 'Lock').click();
  await button(page, 'Switch user').click();
  await choice(page, 'John').click();
  await unlock(page, '1111');
  await button(page, 'Not today').click();
  await button(page, 'Report').click();
  await expect(button(page, 'Unpaid bills')).toHaveCount(0);
  await page.getByRole('tab', { name: 'Sales' }).click();
  await page.getByRole('button', { name: /^Mary/ }).click();
  await expect(button(page, 'Share bill')).toBeVisible();
  await expect(button(page, 'Edit bill')).toHaveCount(0);
  await button(page, 'Take payment').click();
  await choice(page, 'Cash').click();
  await expect(toast(page)).toContainText('Paid K90.50, Cash');
  await button(page, 'Stock').click();
  await expect(button(page, 'Purchases')).toHaveCount(0);
});

test('an open bill goes out as a PDF with a link that follows it', async ({ page, browser }) => {
  await start(page);
  await share(page, 'Mii Restaurant');
  await tile(page, 'Coke').click();
  await button(page, 'Later').click();
  await page.getByLabel('Name').fill('Mary');
  await button(page, 'Continue').click();
  await page.getByRole('button', { name: /^Mary/ }).click();
  await page.screenshot({ path: 'test-results/cart.png' });
  await button(page, 'Share this bill').click();
  await page.getByLabel('Message').fill('Anything else?');
  await page.screenshot({ path: 'test-results/share-bill.png' });
  await choice(page, /^WhatsApp/).click();
  await expect.poll(async () => (await sent(page)).length).toBe(1);
  const [{ name, pdf, text }] = await sent(page);
  expect(name).toMatch(/^bill-\w+\.pdf$/);
  expect(pdf).toContain('(Mary)');
  expect(text).toContain('*Mii Restaurant*\nHello Mary,\nAnything else?\n\nSo far: K15');
  const link = text.match(/http\S+\/b\/\S+/)[0];

  const guest = await (await browser.newContext({ viewport: { width: 390, height: 844 } })).newPage();
  const errors = [];
  guest.on('pageerror', (e) => errors.push(e.message));
  guest.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });
  await guest.goto(link);
  await expect(guest.locator('.bill')).toContainText('Still open');
  await expect(guest.locator('.bill .sum')).toHaveText('TotalK15');
  await expect(guest.locator('body')).not.toContainText('Mary'); // whoever has the link could be somebody else
  await guest.screenshot({ path: 'test-results/live-bill.png', fullPage: true });
  await button(page, 'Close').click();
  await tile(page, 'Nshima').click();
  await expect(total(page)).toHaveText('K60.50');
  const look = () => guest.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
  await expect.poll(async () => { await look(); return guest.locator('.bill .sum').textContent(); }).toBe('TotalK60.50');
  await button(page, 'Pay').click();
  await choice(page, 'Cash').click();
  await expect.poll(async () => { await look(); return guest.locator('.state').textContent(); }).toBe('Paid by Cash');
  expect(errors).toEqual([]);

  // Stopped on the till, it is gone for whoever has it.
  await button(page, 'Report').click();
  await page.getByRole('tab', { name: 'Sales' }).click();
  await page.getByRole('button', { name: /^Mary/ }).click();
  await button(page, 'Send receipt').click();
  await button(page, 'Stop the live link').click();
  await expect(toast(page)).toContainText('no longer opens');
  await expect.poll(async () => { await look(); return guest.locator('main').textContent(); }).toContain("This bill can't be opened");
  await guest.context().close();
});

test('without internet a bill still goes out, and can be printed', async ({ page, context }) => {
  await start(page);
  await tile(page, 'Nshima').click();
  await context.setOffline(true);
  await button(page, 'Share this bill').click();
  await choice(page, /^WhatsApp/).click();
  await expect(toast(page)).toContainText('Without the link: No connection.');
  await expect.poll(async () => (await sent(page))[0]?.text).toBe('Here is your bill. Thank you.\n\nSo far: K45.50');
  await choice(page, /^Print On/).click();
  const [paper] = await page.evaluate(() => window.printed);
  expect(paper).toContain('Nshima');
  expect(paper).toContain('This is not a tax invoice.');
  // Only the bill is on the paper, and not the till behind it.
  await page.emulateMedia({ media: 'print' });
  await expect(page.locator('.paper')).toBeVisible();
  await expect(page.locator('#app')).toBeHidden();
  await expect(dialog(page)).toBeHidden();
  await page.screenshot({ path: 'test-results/paper.png' });
});

test('everyone who owes gets their own bills, one chat at a time or all by e-mail', async ({ page, request }) => {
  await start(page);
  await share(page, 'Mail');
  await owes(page, 'Mary');
  await owes(page, 'John');
  await owes(page, 'Eve');
  await owes(page, 'Mary');
  await bills(page);
  await expect(dialog(page).locator('section')).toHaveCount(3);
  await button(page, 'Contact of Mary').click();
  await page.getByLabel('WhatsApp number').fill('12');
  await button(page, 'Save').click();
  await expect(toast(page)).toContainText('Enter the number with its country code');
  await button(page, 'Close').click();
  await button(page, 'Unpaid bills').click();
  await contact(page, 'Mary', '0977123456', 'mary@example.com');
  await contact(page, 'John', '', 'john@example.com');
  await page.getByLabel(/^Eve/).uncheck();
  await page.getByLabel('Message').fill('Please pay by Friday.');
  await page.screenshot({ path: 'test-results/unpaid-bills.png' });
  await button(page, 'WhatsApp, one by one').click();

  await expect(dialog(page)).toContainText('1 of 2 · 2 bills · K121');
  await page.screenshot({ path: 'test-results/one-by-one.png' });
  await expect(button(page, 'Next customer')).toHaveCount(0);
  await button(page, 'Only the message, to +260977123456').click();
  const [url] = await page.evaluate(() => window.opened);
  expect(new URL(url).pathname).toBe('/260977123456');
  expect(new URL(url).searchParams.get('text')).toContain('Hello Mary,\nPlease pay by Friday.\n\nTo pay: K121 for 2 bills');
  await button(page, 'Open WhatsApp for Mary').click();
  await expect.poll(async () => (await sent(page)).length).toBe(1);
  const [parcel] = await sent(page);
  expect(parcel.pdf).toContain('(Mary)');
  expect(parcel.pdf).not.toContain('John');
  await button(page, 'Next customer').click();
  await button(page, 'Skip John').click();
  await expect(dialog(page)).toContainText('WhatsApp was opened for Mary.');
  await button(page, 'OK').click();

  await button(page, 'More').click();
  await expect(page.locator('main')).toContainText('Up to date', { timeout: 15000 });
  await bills(page);
  await button(page, 'E-mail all').click();
  await expect(dialog(page).getByRole('status').first()).toHaveText('On the way.');
  await page.screenshot({ path: 'test-results/emails.png' });
  const { message } = await (await request.post('/api/method/mii.api.outbox', { data: {} })).json();
  const mine = message.mails.map((m) => `${m.to} ${m.sales} ${m.message}`).sort();
  expect(mine).toEqual(['john@example.com 1 Please pay by Friday.', 'mary@example.com 2 Please pay by Friday.']);
});

test('in a shop the receipt prints and goes out by itself, and each can be turned off', async ({ page }) => {
  await start(page);
  const printed = () => page.evaluate(() => window.printed.length);
  const sell = async () => { await button(page, 'Sell').click(); await tile(page, 'Coke').click(); await button(page, 'Pay').click(); await choice(page, 'Cash').click(); };
  await sell();
  await expect(toast(page)).toContainText('Paid K15');
  await page.waitForTimeout(300);
  expect(await printed()).toBe(0);
  await button(page, 'More').click();
  await page.getByRole('button', { name: /^Restaurant/ }).click();
  await button(page, 'Retail').click();
  for (const name of [/^Print/, /^WhatsApp/, /^E-mail/]) await expect(page.getByLabel(name)).toBeChecked();
  await page.screenshot({ path: 'test-results/receipts.png' });
  await button(page, 'Save').click();
  await sell();
  await expect.poll(printed).toBe(1);
  await expect(dialog(page)).toHaveCount(0); // a walk-in has no number

  await owes(page, 'Mary');
  await bills(page);
  await contact(page, 'Mary', '0977123456', '');
  await button(page, 'Open the bill of K60.50 of Mary').click();
  await button(page, 'Take payment').click();
  await choice(page, 'Cash').click();
  await expect(page.getByRole('dialog', { name: 'Receipt for Mary' })).toBeVisible();
  await expect(button(page, 'Undo')).toBeVisible();
  await page.screenshot({ path: 'test-results/receipt.png' });
  await button(page, 'Send on WhatsApp').click();
  await expect.poll(async () => (await sent(page))[0]?.text).toContain('Paid: K60.50');
  await expect.poll(printed).toBe(2);
  await button(page, 'More').click();
  await page.getByRole('button', { name: /^Retail/ }).click();
  await page.getByLabel(/^Print/).uncheck();
  await button(page, 'Save').click();
  await expect(dialog(page)).toHaveCount(0);
  await expect(page.getByRole('button', { name: /^Retail/ })).toContainText('WhatsApp, E-mail');
  await sell();
  await page.waitForTimeout(300);
  expect(await printed()).toBe(2);
});

test('what is bought adds to the stock, and can be cancelled', async ({ page }) => {
  await start(page);
  await button(page, 'Stock').click();
  await button(page, 'Purchases').click();
  await button(page, 'New purchase').click();
  await page.getByLabel('Supplier').fill('Shoprite');
  await button(page, 'Add Coke').click();
  await page.getByLabel('How many').fill('24');
  await page.getByLabel('Cost of one').fill('9');
  await expect(dialog(page).locator('.total')).toHaveText('TotalK216');
  await page.screenshot({ path: 'test-results/purchase.png' });
  await button(page, 'Add to stock').click();
  await expect(toast(page)).toContainText('Choose how it was paid');
  await button(page, 'Not paid yet').click();
  await button(page, 'Add to stock').click();
  await expect(page.getByRole('button', { name: /^Coke/ })).toContainText('24 left');
  await button(page, 'Report').click();
  await page.getByRole('tab', { name: 'Stock' }).click();
  await expect(page.getByRole('row', { name: /^Coke/ })).toHaveText('Coke024024');
  await button(page, 'Stock').click();
  await button(page, 'Purchases').click();
  await choice(page, /^Shoprite/).click();
  await dialog(page).getByRole('button', { name: 'Cash', exact: true }).click();
  await button(page, 'Mark as paid').click();
  await expect(toast(page)).toContainText('Paid K216');
  await button(page, 'Purchases').click();
  await choice(page, /^Shoprite.*Cash/).click();
  await button(page, 'Cancel this purchase').click();
  await button(page, 'Cancel purchase').click();
  await expect(page.getByRole('button', { name: /^Coke/ })).toContainText('0 left');
});

test('petty cash leaves the drawer, and is in the report', async ({ page }) => {
  await start(page);
  await button(page, 'Report').click();
  await button(page, 'Start shift').click();
  await page.getByLabel('Cash you start with').fill('100');
  await dialog(page).getByRole('button', { name: 'Start shift' }).click();
  await button(page, 'More').click();
  await button(page, 'Record an expense').click();
  await page.getByLabel('Amount').fill('25');
  await button(page, 'Transport').click();
  await page.getByLabel('Note').fill('Taxi to the market');
  await dialog(page).getByRole('button', { name: 'Cash', exact: true }).click();
  await page.screenshot({ path: 'test-results/expense.png' });
  await button(page, 'Save').click();
  await expect(toast(page)).toContainText('K25 recorded');
  await expect(page.locator('main')).toContainText('Spent today: K25');
  await page.screenshot({ path: 'test-results/more.png' });
  await button(page, 'Report').click();
  await expect(page.getByRole('row', { name: /^Transport/ })).toHaveText('TransportK25');
  await button(page, 'Close shift').click();
  await page.getByLabel('Cash you counted').fill('75');
  await expect(dialog(page)).toContainText('cash paid out K25, so K75.');
  await expect(dialog(page)).toContainText('Right');
  await button(page, 'Close').click();
  await button(page, 'More').click();
  await button(page, 'See all').click();
  await choice(page, /^Transport/).click();
  await button(page, 'Cancel this expense').click();
  await expect(page.locator('main')).toContainText('Nothing spent today.');
});

test('a new item starts as a copy of another', async ({ page }) => {
  await start(page);
  await button(page, 'Items').click();
  await page.getByRole('button', { name: /^Coke/ }).click();
  await button(page, 'Make a new item like Coke').click();
  await expect(page.getByLabel('Item name')).toHaveValue('Coke');
  await expect(page.getByLabel('Selling price')).toHaveValue('15');
  await expect(page.getByLabel('Category')).toHaveValue('Drinks');
  await button(page, 'Save').click();
  await expect(toast(page)).toContainText('Coke is already an item');
  await page.getByLabel('Item name').fill('Coke Zero');
  await button(page, 'Save').click();
  await expect(page.getByRole('button', { name: /^Coke/ })).toHaveCount(2);
  await expect(page.getByRole('button', { name: /^Coke Zero/ })).toContainText('K15');
});
