import { test, expect } from '@playwright/test';
import { readFile } from 'node:fs/promises';

const button = (page, name) => page.getByRole('button', { name, exact: true });

async function start(page) {
  await page.goto('/pos');
  await page.getByLabel('Name').fill('Adam');
  await unlock(page, '1234');
  await button(page, 'Start').click();
  await expect(button(page, 'Walk-in')).toBeVisible();
}

async function addItem(page, name, price, category) {
  await button(page, 'Items').click();
  await button(page, 'Add item').click();
  await page.getByLabel('Item name').fill(name);
  await page.getByLabel('Selling price').fill(price);
  await page.getByLabel('Category').fill(category);
  await button(page, 'Save').click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
}

async function unlock(page, pin = '1234') {
  for (const digit of pin) await button(page, digit).click();
}

async function menu(page) {
  await start(page);
  await addItem(page, 'Coke', '15', 'Drinks');
  await addItem(page, 'Nshima', '45.50', 'Food');
  await button(page, 'Sell').click();
}

/** Shares the report that is open, as a file that the browser downloads. */
async function saved(page, kind) {
  await button(page, 'Share this report').click();
  const [file] = await Promise.all([page.waitForEvent('download'), page.getByRole('dialog').getByRole('button', { name: kind }).click()]);
  return file;
}

async function switchTo(page, name) {
  await button(page, 'Switch user').click();
  await page.getByRole('dialog').getByRole('button', { name, exact: true }).click();
}

const part = (page, name) => page.getByRole('tab', { name, exact: true });
const tile = (page, name) => page.locator('.tile', { hasText: name });
const total = (page) => page.locator('#total');

test('sells to a walk-in, and a payment can be undone', async ({ page }) => {
  await menu(page);
  await button(page, 'Drinks').click();
  await tile(page, 'Coke').click();
  await expect(total(page)).toHaveText('K15');
  await button(page, 'One more Coke').click();
  await button(page, 'Food').click();
  await tile(page, 'Nshima').click();
  await expect(total(page)).toHaveText('K75.50');
  // Nothing is set up yet, so Pay asks for a payment method first and never assumes one.
  await button(page, 'Pay').click();
  await button(page, 'Add payment method').click();
  await button(page, 'Mobile money').click();
  await button(page, 'Airtel').click();
  await page.getByLabel('Account title').fill('Mii Restaurant');
  await page.getByLabel('Phone number').fill('0977123456');
  await button(page, 'Save').click();
  await page.getByRole('dialog').getByRole('button', { name: /Airtel.*Mii Restaurant · 0977123456/ }).click();
  await expect(page.getByRole('status')).toContainText('Paid K75.50, Airtel 0977123456');
  await expect(total(page)).toHaveCount(0);
  await button(page, 'Undo').click();
  await expect(total(page)).toHaveText('K75.50');
});

test('Later keeps the sale under a name, and picking the name brings it back', async ({ page }) => {
  await menu(page);
  await button(page, 'Food').click();
  await tile(page, 'Nshima').click();
  await button(page, 'Later').click();
  await page.getByLabel('Name').fill('Mary');
  await button(page, 'Continue').click();
  await expect(page.getByRole('status')).toContainText('Kept open for Mary');
  await expect(total(page)).toHaveCount(0);
  await page.getByRole('button', { name: /^Mary/ }).click();
  await expect(total(page)).toHaveText('K45.50');
  await tile(page, 'Nshima').click();
  await expect(total(page)).toHaveText('K91');
});

test('stock and report follow the sales', async ({ page }) => {
  await menu(page);
  await button(page, 'Stock').click();
  await page.locator('.item', { hasText: 'Coke' }).click();
  await page.getByLabel('Quantity').fill('24');
  await page.getByLabel('Order price (optional)').fill('9');
  await page.getByLabel('Selling price').fill('18');
  await button(page, 'Save').click();
  await expect(page.locator('.item', { hasText: 'Coke' })).toContainText('24 left');
  await button(page, 'Sell').click();
  await button(page, 'Drinks').click();
  await tile(page, 'Coke').click();
  await expect(tile(page, 'Coke')).toContainText('23 left');
  await button(page, 'Pay').click();
  await button(page, 'Add payment method').click();
  await button(page, 'Cash').click();
  await button(page, 'Save').click();
  await page.getByRole('dialog').getByRole('button', { name: 'Cash' }).click();
  await expect(page.getByRole('status')).toContainText('Paid K18, Cash');
  await button(page, 'Report').click();
  await expect(page.locator('.cards')).toHaveText('PaidK181 saleUnpaidK00 salesTotalK181 sale');
  await expect(page.getByRole('row', { name: /^Cash/ })).toHaveText('CashK18');
  await part(page, 'Items').click();
  await expect(page.getByRole('row', { name: /^Coke/ })).toHaveText('Coke × 1K18');
  await part(page, 'Stock').click();
  await expect(page.getByRole('row', { name: /^Coke/ })).toHaveText('Coke24123');
});

test('makes a PDF of the sales with no internet', async ({ page, context }) => {
  await menu(page);
  await button(page, 'Drinks').click();
  await tile(page, 'Coke').click();
  await button(page, 'Pay').click();
  await button(page, 'Add payment method').click();
  await button(page, 'Save').click();
  await page.getByRole('dialog').getByRole('button', { name: 'Cash' }).click();
  await expect(page.getByRole('status')).toContainText('Paid K15');
  await context.setOffline(true);
  await button(page, 'Report').click();
  await page.evaluate(() => { navigator.canShare = undefined; });
  const download = await saved(page, /^PDF/);
  expect(download.suggestedFilename()).toMatch(/^sales-\d{4}-\d\d-\d\d\.pdf$/);
  await expect(page.locator('.toast')).toContainText('PDF saved in your downloads');
  const pdf = await readFile(await download.path(), 'latin1');
  expect(pdf.startsWith('%PDF-1.4')).toBe(true);
  expect(pdf).toContain('(1 x Coke)');
  if (process.env.KEEP_PDF) await download.saveAs(process.env.KEEP_PDF);
});

test('an item can be added with its opening stock', async ({ page }) => {
  await start(page);
  await button(page, 'Items').click();
  await button(page, 'Add item').click();
  await expect(page.getByLabel('Item name')).toHaveAttribute('placeholder', 'Coke 500ml, Chicken & Chips');
  await expect(page.getByLabel('Item code')).toBeDisabled();
  const choices = await page.getByRole('dialog').locator('.pills').boundingBox();
  expect(choices.height).toBeGreaterThanOrEqual(44); // a long form must not squash the category buttons
  await page.getByLabel('Item name').fill('Coke 500ml');
  await expect(page.getByLabel('Item code')).toHaveValue('Coke 500ml');
  await page.getByLabel('Selling price').fill('15');
  await page.getByRole('dialog').getByRole('button', { name: 'Drinks' }).click();
  await page.getByLabel('Opening stock (optional)').fill('24');
  await page.getByLabel('Order price (optional)').fill('nine');
  await button(page, 'Save').click();
  await expect(page.getByRole('status')).toContainText('Enter the order price');
  await page.getByLabel('Order price (optional)').fill('9');
  await button(page, 'Save').click();
  await button(page, 'Sell').click();
  await expect(tile(page, 'Coke 500ml')).toContainText('24 left');
  await page.evaluate(() => { for (let i = 0; i < 26; i++) document.querySelector('.tile').click(); });
  await expect(tile(page, 'Coke 500ml')).toContainText('-2 in stock');
});

test('a sale can be closed unpaid, and settled later', async ({ page }) => {
  await menu(page);
  await button(page, 'Food').click();
  await tile(page, 'Nshima').click();
  await button(page, 'Pay').click();
  await page.getByRole('dialog').getByRole('button', { name: /^Unpaid/ }).click();
  await page.getByLabel('Name').fill('Mary');
  await button(page, 'Continue').click();
  await expect(page.getByRole('status')).toContainText('Unpaid: K45.50, Mary');
  await expect(total(page)).toHaveCount(0);
  await button(page, 'Report').click();
  await expect(page.locator('.cards')).toHaveText('PaidK00 salesUnpaidK45.501 saleTotalK45.501 sale');
  await part(page, 'Sales').click();
  await page.getByRole('button', { name: /^Mary/ }).click();
  await button(page, 'Take payment').click();
  await expect(page.getByRole('dialog').getByRole('button', { name: /^Unpaid/ })).toHaveCount(0);
  await button(page, 'Add payment method').click();
  await button(page, 'Save').click();
  await page.getByRole('dialog').getByRole('button', { name: 'Cash' }).click();
  await expect(page.getByRole('status')).toContainText('Paid K45.50, Cash');
  await expect(page.locator('.cards')).toHaveText('PaidK45.501 saleUnpaidK00 salesTotalK45.501 sale');
  await page.screenshot({ path: 'test-results/report.png' });
});

test('fast taps are all counted', async ({ page }) => {
  await menu(page);
  await button(page, 'Drinks').click();
  await page.evaluate(() => { for (let i = 0; i < 20; i++) document.querySelector('.tile').click(); });
  await expect(total(page)).toHaveText('K300');
});

test('a tap is not lost when the item before it is saved under the finger', async ({ page }) => {
  await menu(page);
  await tile(page, 'Coke').click();
  await expect(total(page)).toHaveText('K15');
  await page.waitForTimeout(100);
  const pay = await button(page, 'Pay').boundingBox();
  await page.mouse.move(pay.x + 40, pay.y + 20);
  await tile(page, 'Nshima').evaluate((e) => e.click());
  await page.mouse.down();
  await page.waitForTimeout(400);
  await page.mouse.up();
  await expect(page.getByRole('dialog')).toHaveAttribute('aria-label', 'How was K60.50 paid?');
  await button(page, 'Close').click();
  await expect(total(page)).toHaveText('K60.50');
});

test('opens and sells with no internet, and remembers after a restart', async ({ page, context }) => {
  await menu(page);
  await page.evaluate(async () => { await navigator.serviceWorker.ready; });
  await expect.poll(() => page.evaluate(() => !!navigator.serviceWorker.controller)).toBe(true);
  await context.setOffline(true);
  await page.reload();
  await unlock(page, '9999');
  await expect(page.getByRole('status')).toContainText('Wrong PIN');
  await unlock(page);
  await button(page, 'Drinks').click();
  await tile(page, 'Coke').click();
  await expect(total(page)).toHaveText('K15');
  await page.reload();
  await unlock(page);
  await expect(total(page)).toHaveText('K15');
});

test('a backup restores on another phone', async ({ page, browser }) => {
  await menu(page);
  await button(page, 'Drinks').click();
  await tile(page, 'Coke').click();
  await button(page, 'More').click();
  await page.evaluate(() => { navigator.canShare = undefined; });
  const [download] = await Promise.all([page.waitForEvent('download'), button(page, 'Save backup').click()]);
  const file = await download.path();
  const saved = JSON.parse(await readFile(file, 'utf8'));
  expect(saved.erpnext['Sales Invoice'][0].customer).toBe('Walk-in');
  expect(JSON.stringify(saved)).not.toContain('pin');

  const other = await (await browser.newContext({ baseURL: 'http://localhost:4173' })).newPage();
  await start(other);
  await button(other, 'More').click();
  const choose = async (path) => {
    const [chooser] = await Promise.all([other.waitForEvent('filechooser'), button(other, 'Restore backup').click()]);
    await chooser.setFiles(path);
  };
  await choose({ name: 'x.json', mimeType: 'application/json', buffer: Buffer.from('{}') });
  await expect(other.getByRole('status')).toContainText('not a Mii POS backup');
  await choose({ name: 'b.json', mimeType: 'application/json', buffer: await readFile(file) });
  await button(other, 'Replace').click();
  await button(other, 'Sell').click();
  await expect(total(other)).toHaveText('K15');
  await other.context().close();
});

async function sellCoke(page, received) {
  await button(page, 'Sell').click();
  await button(page, 'Drinks').click();
  await tile(page, 'Coke').click();
  await button(page, 'Pay').click();
  if (received) await page.getByLabel('Cash received').fill(received);
  await page.getByRole('dialog').getByRole('button', { name: 'Cash' }).click();
}

async function addMethods(page) {
  await button(page, 'More').click();
  await button(page, 'Add payment method').click();
  await button(page, 'Save').click();
  await button(page, 'Add payment method').click();
  await button(page, 'Mobile money').click();
  await button(page, 'MTN').click();
  await page.getByLabel('Phone number').fill('0966000111');
  await button(page, 'Save').click();
}

test('works out the change, and refuses too little cash', async ({ page }) => {
  await menu(page);
  await addMethods(page);
  await sellCoke(page, '10');
  await expect(page.getByRole('dialog')).toContainText('K5 short');
  await page.getByLabel('Cash received').fill('50');
  await expect(page.getByRole('dialog')).toContainText('Change K35');
  await page.screenshot({ path: 'test-results/pay.png' });
  await page.getByRole('dialog').getByRole('button', { name: 'Cash' }).click();
  await expect(page.locator('.toast')).toContainText('Paid K15, Cash. Change K35');
});

test('a paid sale can be corrected, sent as a receipt and opened again', async ({ page }) => {
  await menu(page);
  await addMethods(page);
  await sellCoke(page);
  await button(page, 'Report').click();
  await part(page, 'Sales').click();
  const row = page.getByRole('button', { name: /^Walk-in/ });
  await row.click();
  await page.screenshot({ path: 'test-results/sale.png' });
  await page.evaluate(() => { navigator.canShare = undefined; });
  await button(page, 'Send receipt').click();
  const [download] = await Promise.all([page.waitForEvent('download'), page.getByRole('dialog').getByRole('button', { name: /^PDF/ }).click()]);
  expect(download.suggestedFilename()).toMatch(/^receipt-.*\.pdf$/);
  expect(await readFile(await download.path(), 'latin1')).toContain('(Paid by Cash)');
  await button(page, 'Close').click();
  await row.click();
  await button(page, 'Change payment method').click();
  await page.getByRole('dialog').getByRole('button', { name: /MTN/ }).click();
  await expect(row).toContainText('MTN 0966000111');
  await row.click();
  await button(page, 'Open the sale again').click();
  await expect(total(page)).toHaveText('K15');
});

test('the report goes back a day, and asks for a backup of it', async ({ page }) => {
  await page.clock.setFixedTime(new Date('2026-12-25T20:00:00'));
  await menu(page);
  await addMethods(page);
  await sellCoke(page);
  await button(page, 'Report').click();
  await expect(button(page, 'Day after')).toBeDisabled();
  await expect(button(page, 'Save backup')).toHaveCount(0);
  await page.clock.setFixedTime(new Date('2026-12-26T00:30:00'));
  await button(page, 'Report').click();
  await expect(page.locator('.cards')).toContainText('TotalK00 sales');
  await page.screenshot({ path: 'test-results/remind.png' });
  await button(page, 'Day before').click();
  await expect(page.locator('.days')).toContainText('25 December');
  await expect(page.locator('.cards')).toHaveText('PaidK151 saleUnpaidK00 salesTotalK151 sale');
  await page.screenshot({ path: 'test-results/day.png' });
  await page.evaluate(() => { navigator.canShare = undefined; });
  const pdf = await saved(page, /^PDF/);
  expect(pdf.suggestedFilename()).toBe('sales-2026-12-25.pdf');
  expect(await readFile(await pdf.path(), 'latin1')).toContain('(Paid \\(1\\))');
  await button(page, 'Day after').click();
  await Promise.all([page.waitForEvent('download'), button(page, 'Save backup').click()]);
  await expect(button(page, 'Save backup')).toHaveCount(0);
});

test('a forgotten PIN is replaced by another user, who can also be removed', async ({ page }) => {
  await start(page);
  await button(page, 'More').click();
  await button(page, 'Add user').click();
  await page.getByLabel('Name').fill('Mary');
  await unlock(page, '1111');
  await button(page, 'Save').click();
  await button(page, 'Mary').click();
  await page.getByLabel('Admin').check();
  await expect(page.locator('.toast')).toContainText('Mary is an admin');
  await button(page, 'Mary Admin').click();
  await unlock(page, '2222');
  await button(page, 'Save').click();
  await expect(page.locator('.toast')).toContainText('New PIN saved for Mary');
  await button(page, 'Lock').click();
  await switchTo(page, 'Mary');
  await unlock(page, '1111');
  await expect(page.getByRole('status')).toContainText('Wrong PIN');
  await unlock(page, '2222');
  await button(page, 'More').click();
  await button(page, 'Mary Admin').click();
  await expect(button(page, 'Remove Mary')).toHaveCount(0); // nobody can remove themselves, so one user always remains
  await button(page, 'Close').click();
  await button(page, 'Adam Admin').click();
  await button(page, 'Remove Adam').click();
  await button(page, 'Remove').click();
  await expect(button(page, 'Adam')).toHaveCount(0);
  await expect(page.locator('.version')).toHaveText(/^Mii POS \d+\.\d+\.\d+$/);
});

test('the last sale\'s Undo is gone once the next sale starts', async ({ page }) => {
  await menu(page);
  await addMethods(page);
  await sellCoke(page);
  await expect(button(page, 'Undo')).toBeVisible();
  await tile(page, 'Coke').click();
  await expect(button(page, 'Pay')).toBeVisible();
  await expect(page.locator('.toast')).toHaveCount(0);
  await button(page, 'Later').click();
  await expect(page.getByLabel('Name')).toBeFocused();
});

test('nothing hides behind a phone keyboard', async ({ page }) => {
  await page.goto('/pos');
  await page.getByLabel('Name').fill('Adam');
  await expect(page.locator('input')).toHaveCount(1); // an input for the PIN makes phones offer to save it
  await page.getByLabel('Name').press('Enter'); // closes the keyboard to make room for the PIN
  await expect(page.getByLabel('Name')).not.toBeFocused();
  await expect(page.locator('.toast')).toHaveCount(0);
  await unlock(page, '1234');
  await button(page, 'Start').click();
  await page.evaluate(() => {
    Object.defineProperty(visualViewport, 'height', { value: 420 });
    Object.defineProperty(visualViewport, 'offsetTop', { value: 60 });
    visualViewport.dispatchEvent(new Event('resize'));
  });
  const visible = async (locator) => {
    const box = await locator.boundingBox();
    expect(box.y).toBeGreaterThanOrEqual(60);
    expect(box.y + box.height).toBeLessThanOrEqual(480);
  };
  await button(page, 'New customer').click();
  await visible(page.getByLabel('Name'));
  await visible(button(page, 'Continue'));
});

test('a new version opens by itself on the PIN screen, and waits while someone is selling', async ({ page }) => {
  await menu(page);
  await page.evaluate(async () => { await navigator.serviceWorker.ready; });
  const newVersion = () => page.evaluate(() => { window.old = true; navigator.serviceWorker.dispatchEvent(new Event('controllerchange')); });
  // Asking fails while the page is on its way to the new version, so the polls below ask again.
  const isOld = () => page.evaluate(() => !!window.old);
  await page.reload();
  await newVersion();
  await expect.poll(() => isOld().catch(() => true)).toBe(false);
  await unlock(page);
  await expect(button(page, 'Sell')).toBeVisible();
  await newVersion();
  await expect(page.locator('.toast')).toContainText('New version ready');
  await tile(page, 'Nshima').or(tile(page, 'Coke')).first().click();
  await expect(page.locator('.toast')).toHaveCount(0);
  await button(page, 'More').click();
  await expect(page.locator('.remind')).toContainText('New version ready');
  expect(await isOld()).toBe(true);
  await button(page, 'Lock').click();
  await expect.poll(() => isOld().catch(() => true)).toBe(false);
  await unlock(page);
  await expect(total(page)).toHaveText('K15');
});

test('photos stay inside their tiles, upright and sideways', async ({ page }) => {
  await start(page);
  await button(page, 'Items').click();
  await button(page, 'Add item').click();
  await page.getByLabel('Item name').fill('Chicken & Chips');
  await page.getByLabel('Selling price').fill('85');
  await page.getByLabel('Category').fill('Food');
  const [chooser] = await Promise.all([page.waitForEvent('filechooser'), button(page, 'Add photo').click()]);
  await chooser.setFiles('site/shot-sell.png');
  await expect(page.locator('.preview')).toBeVisible();
  await expect(button(page, 'Change photo')).toBeVisible();
  await button(page, 'Save').click();
  await button(page, 'Sell').click();
  for (const viewport of [{ width: 390, height: 844 }, { width: 844, height: 390 }]) {
    await page.setViewportSize(viewport);
    const box = await page.locator('.tile').boundingBox();
    const last = await page.locator('.tile small').boundingBox();
    expect(last.y + last.height).toBeLessThanOrEqual(box.y + box.height);
    await page.screenshot({ path: `test-results/photo-${viewport.width}.png` });
  }
});

test('an iPhone is told to add the icon first, and a backup restores before anyone is added', async ({ page }) => {
  await menu(page);
  await button(page, 'More').click();
  await page.evaluate(() => { navigator.canShare = undefined; });
  await expect(page.getByText('First tap Share')).toHaveCount(0);
  const [download] = await Promise.all([page.waitForEvent('download'), button(page, 'Save backup').click()]);
  const buffer = await readFile(await download.path());
  const phone = await (await page.context().browser().newContext({ baseURL: 'http://localhost:4173', viewport: { width: 390, height: 844 } })).newPage();
  await phone.addInitScript(() => { Object.defineProperty(navigator, 'standalone', { value: false }); });
  await phone.goto('/pos');
  await expect(phone.getByText('First tap Share')).toBeVisible();
  await phone.screenshot({ path: 'test-results/first.png' });
  const [chooser] = await Promise.all([phone.waitForEvent('filechooser'), button(phone, 'Restore backup').click()]);
  await chooser.setFiles({ name: 'b.json', mimeType: 'application/json', buffer });
  await button(phone, 'Replace').click();
  await expect(phone.getByText('Your items and sales are here')).toBeVisible();
  await phone.getByLabel('Name').fill('Mary');
  await unlock(phone, '2222');
  await button(phone, 'Start').click();
  await button(phone, 'Food').click();
  await expect(tile(phone, 'Nshima')).toBeVisible();
  await phone.context().close();
});

test('a full menu with photos and long names shows every name and price', async ({ page }) => {
  await start(page);
  const photo = 'data:image/png;base64,' + (await readFile('web/mii-moss-192.png')).toString('base64');
  const item = Array.from({ length: 30 }, (_, i) => [`I${i}`, i % 3 ? `Village chicken and chips ${i}` : `Coke ${i}`, 'Food', 'Nos', 8500, i % 2 ? photo : '', 0]);
  const tables = { customer: [['walk-in', 'Walk-in', 0]], item, sale: [], sale_item: [], stock_opening: [], stock_move: [], pay_method: [] };
  await button(page, 'More').click();
  const [chooser] = await Promise.all([page.waitForEvent('filechooser'), button(page, 'Restore backup').click()]);
  await chooser.setFiles({ name: 'b.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify({ tables })) });
  await button(page, 'Replace').click();
  await button(page, 'Sell').click();
  await expect(page.locator('.tile')).toHaveCount(30);
  for (const viewport of [{ width: 390, height: 844 }, { width: 844, height: 390 }, { width: 820, height: 1180 }]) {
    await page.setViewportSize(viewport);
    expect(await page.locator('.tile').evaluateAll((tiles) => tiles.filter((t) => t.scrollHeight > t.clientHeight + 1).length)).toBe(0);
    await page.screenshot({ path: `test-results/menu-${viewport.width}.png` });
  }
});

test('a page left scrolled after turning the phone goes back to the top', async ({ page }) => {
  await menu(page);
  // iPhones do this to a page with nothing to scroll; here the page gets something to scroll first.
  await page.evaluate(() => { document.documentElement.style.overflow = 'auto'; document.body.style.cssText = 'height: 1200px; overflow: visible'; window.scrollTo(0, 62); });
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBe(0);
});

test('the first tab shows the four best sellers of each category, and a category opens as a grid or a list', async ({ page }) => {
  await start(page);
  for (const name of ['Coke', 'Fanta', 'Juice', 'Sprite', 'Water']) await addItem(page, name, '15', 'Drinks');
  for (const group of ['Desserts', 'Specials']) await addItem(page, `One of ${group}`, '20', group);
  await addItem(page, 'Nshima', '45.50', 'Food');
  await button(page, 'Sell').click();
  await expect(button(page, 'Popular')).toHaveAttribute('aria-current', 'true');
  await expect(page.locator('.tile')).toHaveCount(7);
  await expect(tile(page, 'Water')).toHaveCount(0);
  await tile(page, 'Nshima').click();
  await expect(total(page)).toHaveText('K45.50');
  await button(page, 'See all Drinks').click();
  await expect(page.locator('.tile')).toHaveCount(5);
  await tile(page, 'Water').click();
  await expect(total(page)).toHaveText('K60.50');
  const fits = () => page.evaluate(() => document.querySelector('.sell').scrollWidth <= innerWidth);
  expect(await fits()).toBe(true);
  await button(page, 'Show as a list').click();
  await tile(page, 'Water').click();
  expect(await fits()).toBe(true);
  await expect(tile(page, 'Water').locator('em')).toHaveText('2');
  await page.reload();
  await unlock(page);
  await button(page, 'Drinks').click();
  await expect(button(page, 'Show as a grid')).toBeVisible();
});

test('swiping moves between categories, and two fingers open and close one', async ({ page }) => {
  await menu(page);
  const touch = await page.context().newCDPSession(page);
  const send = (type, ...points) => touch.send('Input.dispatchTouchEvent', { type, touchPoints: points.map(([x, y], id) => ({ x, y, id })) });
  const swipe = async (from, to) => { await send('touchStart', [from, 400]); await send('touchMove', [(from + to) / 2, 402]); await send('touchMove', [to, 404]); await send('touchEnd'); };
  const now = page.locator('.groups [aria-current]');
  await expect(now).toHaveText('Popular');
  await swipe(300, 100);
  await expect(now).toHaveText('Drinks');
  await swipe(300, 100);
  await expect(now).toHaveText('Food');
  await swipe(300, 100);
  await expect(now).toHaveText('Food');
  await swipe(100, 300);
  await expect(now).toHaveText('Drinks');
  await send('touchStart', [80, 300], [300, 300]);
  await send('touchMove', [150, 300], [230, 300]);
  await send('touchEnd');
  await expect(now).toHaveText('Popular');
  const food = await page.locator('[data-group=Food]').boundingBox();
  await send('touchStart', [150, food.y + 60], [200, food.y + 60]);
  await send('touchMove', [80, food.y + 60], [300, food.y + 60]);
  await send('touchEnd');
  // Safari can report a tap on the item that is now under the fingers. It is not one.
  await page.locator('.tile').first().dispatchEvent('click');
  await expect(now).toHaveText('Food');
  await page.waitForTimeout(600);
  await expect(total(page)).toHaveCount(0);
  // A tap during the gesture, before the fingers are off, does not count either.
  await send('touchStart', [80, 300], [300, 300]);
  await page.locator('.tile').first().dispatchEvent('click');
  await send('touchMove', [150, 300], [230, 300]);
  await expect(now).toHaveText('Food');
  await send('touchEnd');
  await expect(now).toHaveText('Popular');
  await expect(total(page)).toHaveCount(0);
  // One finger on the items and one on the tabs below, which leaves last: items can be tapped again afterwards.
  await send('touchStart', [80, 300]);
  await send('touchStart', [80, 300], [200, 820]);
  await touch.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [{ x: 200, y: 820, id: 1 }] });
  await send('touchEnd');
  await page.waitForTimeout(600);
  await tile(page, 'Nshima').click();
  await expect(total(page)).toHaveText('K45.50');
});

test('stock can be counted without an order price', async ({ page }) => {
  await menu(page);
  await button(page, 'Stock').click();
  await page.getByRole('button', { name: /^Coke/ }).click();
  await page.getByLabel('Quantity').fill('12');
  await button(page, 'Save').click();
  await expect(page.getByRole('button', { name: /^Coke/ })).toContainText('12 left');
  await expect(page.getByRole('dialog')).toHaveCount(0);
});

test('locks after five minutes out of sight, and a new day replaces today', async ({ page }) => {
  await page.clock.install({ time: new Date('2026-12-24T23:50:00') });
  await menu(page);
  const see = (state) => page.evaluate((s) => {
    Object.defineProperty(document, 'visibilityState', { value: s, configurable: true });
    document.dispatchEvent(new Event('visibilitychange'));
  }, state);
  await see('hidden');
  await page.clock.fastForward(60_000);
  await see('visible');
  await button(page, 'Report').click();
  await expect(page.locator('main')).toContainText('24 December');
  await page.clock.fastForward(12 * 60_000);
  await expect(page.locator('main')).toContainText('25 December');
  await see('hidden');
  await page.clock.fastForward(6 * 60_000);
  await see('visible');
  await expect(button(page, '1')).toBeVisible();
  await unlock(page);
  await expect(button(page, 'Report')).toBeVisible();
});

test('the next field is always in sight above Save while typing', async ({ page }) => {
  await start(page);
  for (const group of ['Breakfast', 'Village chicken', 'Traditional dishes', 'Cold drinks', 'Hot drinks', 'Desserts']) await addItem(page, `One of ${group}`, '20', group);
  await page.setViewportSize({ width: 390, height: 430 }); // about what the keyboard leaves
  await button(page, 'Add item').click();
  const fields = page.getByRole('dialog').locator('input:enabled');
  const count = await fields.count();
  expect(count).toBe(7);
  for (let i = 0; i < count - 1; i++) {
    await fields.nth(i).focus();
    const reachable = await fields.nth(i + 1).evaluate((next) => {
      const r = next.getBoundingClientRect();
      return document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2) === next;
    });
    expect(reachable, `field ${i + 2}`).toBe(true);
  }
});

for (const [phone, height, free] of [['small iPhone', 667, 340], ['iPhone', 844, 480], ['iPhone in Safari', 760, 405]]) {
  // An iPhone keeps the page as tall as it was and only tells how much the keyboard leaves. It does not always count the
  // bar with the arrows on top of it, which is another 44 pixels.
  const inSight = (field) => field.evaluate((e, bottom) => {
    const r = e.getBoundingClientRect();
    return r.y + r.height / 2 < bottom && document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2) === e;
  }, free - 44);
  const showKeyboard = (page) => page.evaluate(() => window.showKeyboard());

  test.describe(`with the keyboard of a ${phone}`, () => {
    test.beforeEach(async ({ page }) => {
      await page.addInitScript((free) => {
        let keyboard = false;
        const view = Object.assign(new EventTarget(), { scale: 1, offsetTop: 0 });
        Object.defineProperty(view, 'height', { get: () => (keyboard ? free : window.innerHeight) });
        Object.defineProperty(window, 'visualViewport', { value: view });
        Object.defineProperty(navigator, 'userAgent', { value: 'iPhone' });
        window.showKeyboard = () => { keyboard = true; view.dispatchEvent(new Event('resize')); };
      }, free);
      await page.setViewportSize({ width: 375, height });
      await start(page);
    });

    test('the arrows reach every field of a new item', async ({ page }) => {
      await button(page, 'Add item').first().click();
      await showKeyboard(page);
      const fields = page.getByRole('dialog').locator('input:enabled');
      expect(await fields.count()).toBe(7);
      for (const [from, to] of [[0, 1], [1, 2], [2, 3], [3, 4], [4, 5], [5, 6], [6, 5], [5, 4], [4, 3], [3, 2], [2, 1], [1, 0]]) {
        await fields.nth(from).focus();
        expect(await inSight(fields.nth(to)), `from field ${from + 1} to ${to + 1}`).toBe(true);
      }
    });

    test('the button does not cover the fields of a shift', async ({ page }) => {
      await button(page, 'Report').click();
      await button(page, 'Start shift').click();
      await showKeyboard(page);
      const dialog = page.getByRole('dialog');
      const fields = dialog.locator('input:enabled');
      await fields.first().focus();
      expect(await inSight(fields.first())).toBe(true);
      await fields.first().fill('100');
      await dialog.getByRole('button', { name: 'Start shift' }).click();
      await button(page, 'Close shift').click();
      await showKeyboard(page);
      expect(await fields.count()).toBe(2);
      await fields.nth(0).focus();
      await page.waitForTimeout(600); // after the app has followed the keyboard
      await fields.nth(0).fill('5');
      await expect(dialog.getByRole('status')).toBeVisible();
      expect(await inSight(dialog.getByRole('status')), 'the result').toBe(true);
      for (const n of [0, 1]) expect(await inSight(fields.nth(n)), `field ${n + 1}`).toBe(true);
      const [note, go] = [await fields.nth(1).boundingBox(), await dialog.getByRole('button', { name: 'Close shift' }).boundingBox()];
      expect(note.y + note.height).toBeLessThanOrEqual(go.y);
    });

    test('the button of a short panel is above the bar', async ({ page }) => {
      await addItem(page, 'Coke', '15', 'Drinks');
      await button(page, 'Sell').click();
      await tile(page, 'Coke').click();
      await button(page, 'Pay').click();
      await page.getByRole('dialog').getByRole('button', { name: /^Unpaid/ }).click();
      await showKeyboard(page);
      const go = page.getByRole('dialog').getByRole('button', { name: 'Continue' });
      await expect(go).toBeVisible();
      const box = await go.boundingBox();
      expect(box.y + box.height).toBeLessThanOrEqual(free - 44);
      expect(await inSight(go)).toBe(true);
    });
  });
}

test('typing a category replaces the one of the item before', async ({ page }) => {
  await start(page);
  await button(page, 'Add item').click();
  await page.getByLabel('Item name').fill('Coke');
  await page.getByLabel('Selling price').fill('20');
  await page.getByLabel('Category').fill('Drinks');
  await button(page, 'Save and add another').click();
  await expect(page.getByLabel('Item name')).toHaveValue('');
  await expect(page.getByLabel('Category')).toHaveValue('Drinks');
  await page.getByLabel('Selling price').focus();
  await page.keyboard.press('Tab');
  await page.keyboard.type('Food');
  await expect(page.getByLabel('Category')).toHaveValue('Food');
  await page.keyboard.press('Tab');
  await expect(page.getByLabel('Unit')).toBeFocused();
});

test('the report puts paid and unpaid next to each other, with a sub-total for each sales person', async ({ page }) => {
  await menu(page);
  const sellAs = async (...taps) => { await button(page, 'Sell').click(); for (const name of taps) await tile(page, name).click(); await button(page, 'Pay').click(); };
  await sellAs('Coke');
  await button(page, 'Add payment method').click();
  await button(page, 'Save').click();
  await page.getByRole('dialog').getByRole('button', { name: 'Cash' }).click();
  await button(page, 'More').click();
  await button(page, 'Add user').click();
  await page.getByLabel('Name').fill('Mary');
  await unlock(page, '5678');
  await button(page, 'Save').click();
  await button(page, 'Lock').click();
  await switchTo(page, 'Mary');
  await unlock(page, '5678');
  await button(page, 'Not today').click();
  await sellAs('Nshima');
  await page.getByRole('dialog').getByRole('button', { name: /^Unpaid/ }).click();
  await page.getByLabel('Name').fill('John');
  await button(page, 'Continue').click();
  await sellAs('Coke', 'Coke');
  await page.getByRole('dialog').getByRole('button', { name: 'Cash' }).click();
  await button(page, 'Report').click();
  await expect(page.locator('.cards')).toHaveText('PaidK452 salesUnpaidK45.501 saleTotalK90.503 sales');
  const rows = (name) => page.getByRole('row', { name });
  await expect(rows(/^Mary K30/)).toHaveText('MaryK30K45.50K75.50');
  await expect(rows(/^Adam K15/)).toHaveText('AdamK15–K15');
  await expect(rows(/^Total K45 K45.50/)).toHaveText('TotalK45K45.50K90.50');
  expect(await page.evaluate(() => document.querySelector('main').scrollWidth <= innerWidth)).toBe(true);
  await page.screenshot({ path: 'test-results/report.png', fullPage: true });
  await part(page, 'Sales').click();
  await expect(rows(/^Sub-total/)).toHaveText(['Sub-totalK30K45.50', 'Sub-totalK15–']);
  expect(await page.evaluate(() => document.querySelector('main').scrollWidth <= innerWidth)).toBe(true);
  await page.screenshot({ path: 'test-results/report-sales.png', fullPage: true });
  await page.evaluate(() => { navigator.canShare = undefined; });
  const pdf = await saved(page, /^PDF/);
  await pdf.saveAs('test-results/report.pdf');
  expect(await readFile('test-results/report.pdf', 'latin1')).toContain('(Sold by Mary)');
});

test('large amounts and long names fit in the report on small and large phones', async ({ page }) => {
  await menu(page);
  await button(page, 'More').click();
  await button(page, 'Add user').click();
  await page.getByLabel('Name').fill('Chimwemwe-Mwansa Mulenga-Kapambwe');
  await unlock(page, '5678');
  await button(page, 'Save').click();
  await button(page, 'Lock').click();
  await switchTo(page, 'Chimwemwe-Mwansa Mulenga-Kapambwe');
  await unlock(page, '5678');
  for (const [name, price] of [['Lunch', '1234.50'], ['Wedding', '1234567.50']]) {
    await addItem(page, name, price, 'Food');
    await button(page, 'Sell').click();
    await tile(page, name).click();
    await button(page, 'Pay').click();
    await page.getByRole('dialog').getByRole('button', { name: /^Unpaid/ }).click();
    await page.getByLabel('Name').fill('Bwalya Construction and Catering');
    await button(page, 'Continue').click();
    await button(page, 'Report').click();
    for (const width of [320, 390, 844]) for (const name of ['Summary', 'Items', 'Sales', 'Stock']) {
      await page.setViewportSize({ width, height: 700 });
      await part(page, name).click();
      const over = await page.evaluate(() => [...document.querySelectorAll('main, .cards, .cards div, .cards strong, table')].filter((e) => e.scrollWidth > e.clientWidth + 1 || e.getBoundingClientRect().right > innerWidth).map((e) => e.className || e.tagName));
      expect(over, `${price}, ${name} at ${width}`).toEqual([]);
      await page.screenshot({ path: `test-results/wide-${price}-${name}-${width}.png`, fullPage: true });
    }
    await page.setViewportSize({ width: 390, height: 844 });
  }
});

test('once a day it offers to keep the sales safe, until the shop is shared', async ({ page }) => {
  const relock = async () => { await button(page, 'More').click(); await button(page, 'Lock').click(); await unlock(page); };
  await page.clock.setFixedTime(new Date('2026-12-25T20:00:00'));
  await menu(page);
  await relock();
  await expect(button(page, 'Lock')).toBeVisible();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await addMethods(page);
  await sellCoke(page);
  await relock();
  await expect(page.getByRole('dialog', { name: 'Keep your sales safe' })).toContainText('your sales are gone');
  await page.screenshot({ path: 'test-results/safety.png' });
  await button(page, 'Not today').click();
  await relock();
  await expect(button(page, 'Lock')).toBeVisible();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await page.clock.setFixedTime(new Date('2026-12-26T08:00:00'));
  await relock();
  await expect(page.getByRole('dialog', { name: 'Keep your sales safe' })).toBeVisible();
});

test('looks for a new version when asked', async ({ page }) => {
  await menu(page);
  await button(page, 'More').click();
  await button(page, 'Check for updates').click();
  await expect(page.getByRole('status')).toContainText('Up to date');
});

test('the currency can be chosen until the first sale', async ({ page }) => {
  await start(page);
  await button(page, 'More').click();
  await page.getByRole('button', { name: /^Zambian kwacha/ }).click();
  await page.getByRole('button', { name: /^Kenyan shilling/ }).click();
  await expect(page.getByRole('button', { name: /^Kenyan shilling/ })).toBeVisible();
  await page.screenshot({ path: 'test-results/currency.png', fullPage: true });
  await addItem(page, 'Chapati', '20', 'Food');
  await page.reload();
  await unlock(page);
  await tile(page, 'Chapati').click();
  await expect(total(page)).toHaveText('KSh20');
  await button(page, 'More').click();
  await expect(page.getByRole('button', { name: /^Kenyan shilling/ })).toHaveCount(0);
});

async function cash(page) {
  await button(page, 'Pay').click();
  const dialog = page.getByRole('dialog');
  if (!await dialog.getByRole('button', { name: 'Cash', exact: true }).count()) {
    await button(page, 'Add payment method').click();
    await button(page, 'Save').click();
  }
  await dialog.getByRole('button', { name: 'Cash', exact: true }).click();
  await expect(page.getByRole('status')).toContainText('Paid');
}

test('a tax is in the price or comes on top, and an item can go without', async ({ page }) => {
  await menu(page);
  await button(page, 'More').click();
  await button(page, 'Add tax').click();
  await page.getByLabel('Rate (%)').fill('16');
  await expect(page.getByRole('dialog')).toContainText('still costs that, with K13.79 tax in it');
  await button(page, 'Save').click();
  await expect(page.locator('.item', { hasText: 'VAT 16%' })).toContainText('In your pricesUsual');
  await button(page, 'Sell').click();
  await tile(page, 'Coke').click();
  await expect(total(page)).toHaveText('K15');
  await cash(page);
  await button(page, 'Report').click();
  await expect(page.getByRole('row', { name: /^VAT 16%/ })).toHaveText('VAT 16% in the totalK2.07');
  await part(page, 'Sales').click();
  await page.getByRole('button', { name: /^Walk-in/ }).click();
  await expect(page.getByRole('dialog')).toContainText('VAT 16% in the total: K2.07');
  await button(page, 'Close').click();

  await button(page, 'More').click();
  await page.locator('.item', { hasText: 'VAT 16%' }).click();
  await button(page, 'Added on top').click();
  await expect(page.getByRole('dialog')).toContainText('then costs K116');
  await button(page, 'Save').click();
  await button(page, 'Items').click();
  await page.locator('.item', { hasText: 'Nshima' }).click();
  await button(page, 'No tax').click();
  await button(page, 'Save').click();
  await button(page, 'Sell').click();
  await tile(page, 'Coke').click();
  await tile(page, 'Nshima').click();
  await expect(page.locator('.cart')).toContainText('VAT 16%K2.40');
  await expect(total(page)).toHaveText('K62.90');
  await cash(page);
  await expect(page.getByRole('status')).toContainText('Paid K62.90');
  await page.reload();
  await unlock(page);
  await button(page, 'Not today').click();
  await button(page, 'Report').click();
  await expect(page.locator('.cards')).toContainText('K77.90');
});

/** Shows this barcode to the camera. */
const showBarcode = (page, code) => page.addInitScript((digits) => {
  const L = ['0001101', '0011001', '0010011', '0111101', '0100011', '0110001', '0101111', '0111011', '0110111', '0001011'];
  const flip = (s) => [...s].map((b) => 1 - b).join(''), turn = (s) => [...s].reverse().join('');
  const sides = ['LLLLLL', 'LLGLGG', 'LLGGLG', 'LLGGGL', 'LGLLGG', 'LGGLLG', 'LGGGLL', 'LGLGLG', 'LGLGGL', 'LGGLGL'][digits[0]];
  const left = [...digits.slice(1, 7)].map((d, i) => (sides[i] === 'L' ? L[d] : turn(flip(L[d])))).join('');
  const bars = '101' + left + '01010' + [...digits.slice(7)].map((d) => flip(L[d])).join('') + '101';
  navigator.mediaDevices.getUserMedia = async () => {
    const canvas = document.createElement('canvas'), pen = canvas.getContext('2d');
    canvas.width = 640; canvas.height = 480;
    const draw = () => {
      pen.fillStyle = '#fff'; pen.fillRect(0, 0, 640, 480);
      pen.fillStyle = '#000'; [...bars].forEach((b, i) => { if (b === '1') pen.fillRect(130 + i * 4, 140, 4, 200); });
    };
    draw(); setInterval(draw, 50);
    return canvas.captureStream(20);
  };
}, code);

test('a barcode is read by the camera, also with no internet, and sells the item', async ({ page, context }) => {
  await showBarcode(page, '5449000000996');
  await start(page);
  await button(page, 'Items').click();
  await button(page, 'Add item').click();
  await page.getByLabel('Item name').fill('Coke 500ml');
  await page.getByLabel('Selling price').fill('15');
  await page.getByLabel('Category').fill('Drinks');
  await button(page, 'Scan the barcode').click();
  await expect(page.getByLabel('Barcode (optional)')).toHaveValue('5449000000996');
  await button(page, 'Save').click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await context.setOffline(true);
  await page.reload();
  await unlock(page);
  await button(page, 'Scan barcodes').click();
  await expect(page.getByRole('dialog').getByRole('status')).toHaveText('Coke 500ml');
  await page.waitForTimeout(1500); // it stays in sight, which is not a second one
  await expect(page.getByRole('dialog')).toContainText('Total K15');
  await button(page, 'Done').click();
  await expect(total(page)).toHaveText('K15');
});

test('a scanner that types sells an item, and offers to add one it does not know', async ({ page }) => {
  await start(page);
  await button(page, 'Items').click();
  await button(page, 'Add item').click();
  await page.getByLabel('Item name').fill('Soap');
  await page.getByLabel('Selling price').fill('20');
  await page.getByLabel('Category').fill('Home');
  await page.getByLabel('Barcode (optional)').click();
  await page.keyboard.type('036000291452\n');
  await expect(page.getByRole('dialog')).toBeVisible(); // the scanner's Enter does not save it yet
  await button(page, 'Save').click();
  await button(page, 'Sell').click();
  await page.keyboard.type('0036000291452\n');
  await page.keyboard.type('0036000291452\n');
  await expect(total(page)).toHaveText('K40');
  await page.keyboard.type('5449000000996\n');
  await expect(page.getByRole('status')).toContainText('No item has the barcode 5449000000996');
  await page.getByRole('status').getByRole('button', { name: 'Add item' }).click();
  await expect(page.getByLabel('Barcode (optional)')).toHaveValue('5449000000996');
  await page.getByLabel('Item name').fill('Coke');
  await page.getByLabel('Selling price').fill('15');
  await page.getByLabel('Barcode (optional)').fill('036000291452');
  await button(page, 'Save').click();
  await expect(page.getByRole('status')).toContainText('Soap already has the barcode');
});

test('a shift says whether the cash is right', async ({ page }) => {
  await menu(page);
  await button(page, 'Report').click();
  await button(page, 'Start shift').click();
  await page.getByLabel('Cash you start with').fill('100');
  await page.getByRole('dialog').getByRole('button', { name: 'Start shift' }).click();
  await button(page, 'Sell').click();
  await tile(page, 'Coke').click();
  await cash(page);
  await button(page, 'Report').click();
  await expect(page.locator('.remind')).toContainText('Your shift since');
  await button(page, 'Close shift').click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).not.toContainText('K115');
  await page.getByLabel('Cash you counted').fill('110');
  await expect(dialog).toContainText('K5 short');
  await expect(dialog).toContainText('Started with K100, cash sales K15, so K115.');
  await page.getByLabel('Note (optional)').fill('K5 for bread');
  await dialog.getByRole('button', { name: 'Close shift' }).click();
  await expect(page.locator('.toast')).toContainText('Shift closed. K5 short');
  await button(page, 'Undo').click();
  await button(page, 'Close shift').click();
  await page.getByLabel('Cash you counted').fill('115');
  await dialog.getByRole('button', { name: 'Close shift' }).click();
  await page.locator('.list .item', { hasText: 'Adam' }).click();
  await expect(page.getByRole('dialog')).toContainText('Cash there should beK115');
  await expect(page.getByRole('dialog')).toContainText('Right');
});

test('a small phone on its side shows the items next to the cart', async ({ page }) => {
  await page.setViewportSize({ width: 667, height: 375 });
  await start(page);
  await addItem(page, 'Coke', '15', 'Drinks');
  await button(page, 'Sell').click();
  await tile(page, 'Coke').click();
  const [items, cart] = [await page.locator('.grid').boundingBox(), await page.locator('.cart').boundingBox()];
  expect(cart.x).toBeGreaterThanOrEqual(items.x + items.width);
  expect(items.height).toBeGreaterThan(120);
  await expect(button(page, 'Pay')).toBeInViewport({ ratio: 1 });
});

test('the PIN screen starts with whoever signed in last, and another can take over', async ({ page }) => {
  await start(page);
  await button(page, 'More').click();
  await button(page, 'Lock').click();
  await expect(page.getByRole('heading', { name: 'Adam' })).toBeVisible();
  await button(page, 'Switch user').click();
  await expect(page.getByRole('dialog')).toContainText('Only Adam uses this phone');
  await button(page, 'Close').click();
  await unlock(page);
  await button(page, 'More').click();
  await button(page, 'Add user').click();
  await page.getByLabel('Name').fill('Mary');
  await unlock(page, '1111');
  await button(page, 'Save').click();
  await button(page, 'Lock').click();
  await switchTo(page, 'Mary');
  const key = await button(page, '5').boundingBox();
  await unlock(page, '9999');
  await expect(page.getByRole('status')).toHaveText('Wrong PIN. Try again.');
  expect(await button(page, '5').boundingBox()).toEqual(key);
  await page.screenshot({ path: 'test-results/pin.png' });
  await unlock(page, '1111');
  await expect(button(page, 'Lock')).toBeVisible();
  await page.reload();
  await expect(page.getByRole('heading', { name: 'Mary' })).toBeVisible();
});

test('the report covers a week or a month, and a day in it can be opened', async ({ page }) => {
  await page.clock.setFixedTime(new Date('2026-12-22T12:00:00'));
  await menu(page);
  await addMethods(page);
  await sellCoke(page);
  await page.clock.setFixedTime(new Date('2026-12-24T12:00:00'));
  await sellCoke(page);
  await sellCoke(page);
  await button(page, 'Report').click();
  await expect(page.locator('.cards')).toContainText('K302 sales');
  await button(page, 'Week').click();
  await expect(page.locator('.days')).toContainText('21 to 27 December 2026');
  await expect(page.locator('.cards')).toContainText('K453 sales');
  await expect(button(page, 'Week after')).toBeDisabled();
  // The week has all that the day has: every sale, and the stock.
  await part(page, 'Sales').click();
  await expect(page.locator('.sale')).toHaveCount(3);
  await part(page, 'Stock').click();
  await expect(page.getByRole('row', { name: /^Coke 0/ })).toHaveText('Coke03-3');
  await part(page, 'Summary').click();
  await page.screenshot({ path: 'test-results/week.png', fullPage: true });
  await button(page, 'Month').click();
  await expect(page.locator('.days')).toContainText('December 2026');
  await button(page, 'Month before').click();
  await expect(page.locator('.cards')).toContainText('K00 sales');
  await button(page, 'Month after').click();
  await button(page, 'Tue 22 Dec').click();
  await expect(page.locator('.days')).toContainText('Tue, 22 December 2026');
  await expect(page.locator('.cards')).toContainText('K151 sale');
  await button(page, 'All').click();
  await expect(page.locator('.cards')).toContainText('K453 sales');
});

test('a report goes out as a message with a link that anyone can open, until it is stopped', async ({ page, browser }) => {
  await menu(page);
  await addMethods(page);
  await sellCoke(page);
  await button(page, 'Report').click();
  await page.evaluate(() => { navigator.share = async ({ text }) => { window.sent = text; }; });
  const send = async () => {
    await button(page, 'Share this report').click();
    await page.evaluate(() => { window.sent = null; });
    await page.getByRole('button', { name: /^WhatsApp/ }).click();
    await expect.poll(() => page.evaluate(() => window.sent)).toBeTruthy();
    return page.evaluate(() => window.sent);
  };
  await button(page, 'Share this report').click();
  await page.screenshot({ path: 'test-results/share.png' });
  await button(page, 'Close').click();
  const text = await send();
  expect(text).toContain('*K15* from 1 sale');
  const link = text.match(/http\S+\/r\/\S+/)[0];
  const other = await (await browser.newContext({ viewport: { width: 390, height: 844 } })).newPage();
  const errors = [];
  other.on('pageerror', (e) => errors.push(e.message));
  other.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });
  await other.goto(link);
  await expect(other.locator('.cards')).toHaveText('PaidK151 saleUnpaidK00 salesTotalK151 sale');
  await expect(other.getByRole('row', { name: /^Coke/ })).toHaveText('Coke × 1K15');
  await expect(other.getByRole('link', { name: 'Try Mii' })).toHaveAttribute('href', 'https://mii.bantoo.app');
  await other.screenshot({ path: 'test-results/link.png', fullPage: true });
  await other.evaluate(() => { navigator.canShare = undefined; });
  const [excel] = await Promise.all([other.waitForEvent('download'), button(other, 'Get this report as an Excel file').click()]);
  expect((await readFile(await excel.path())).subarray(0, 4).toString('latin1')).toBe('PK\x03\x04');
  expect(errors).toEqual([]);
  // Without the whole address there is nothing to read.
  await other.goto(link.split('#')[0]);
  await other.reload();
  await expect(other.locator('main')).toContainText('The link is not complete');
  await button(page, 'Share this report').click();
  await button(page, 'Stop 1 link sent from this phone').click();
  await expect(page.locator('.toast')).toContainText('no longer open');
  await other.goto(link);
  await other.reload();
  await expect(other.locator('main')).toContainText("This report can't be opened");
  // Who owes is in the message, but not behind the link.
  await button(page, 'Sell').click();
  await tile(page, 'Coke').click();
  await button(page, 'Pay').click();
  await page.getByRole('dialog').getByRole('button', { name: /^Unpaid/ }).click();
  await page.getByLabel('Name').fill('Bwalya');
  await button(page, 'Continue').click();
  await button(page, 'Report').click();
  const owed = await send();
  expect(owed).toContain('*Who owes now, K15*\n• Bwalya  K15');
  await other.goto(owed.match(/http\S+\/r\/\S+/)[0]);
  await other.reload();
  await expect(other.locator('.cards')).toContainText('UnpaidK151 sale');
  await expect(other.locator('body')).not.toContainText('Bwalya');
  // Without the link, nothing is sent to the server.
  await button(page, 'Share this report').click();
  await page.getByLabel(/Add a link/).uncheck();
  await button(page, 'Close').click();
  await page.context().setOffline(true);
  await page.evaluate(() => { localStorage['mii-link'] = '1'; });
  expect(await send()).toMatch(/https:\/\/mii\.bantoo\.app$/);
  await expect(page.locator('.toast')).toContainText('Without the link: No connection.');
  await other.context().close();
});

test('a message never covers anything, on small and large screens', async ({ page }) => {
  // Whatever can be read or tapped, and is in sight, has to be outside the message.
  const covered = () => page.evaluate(() => {
    const box = document.querySelector('.toast').getBoundingClientRect();
    const out = (e) => { const r = e.getBoundingClientRect(); return { x: r.x + r.width / 2, y: r.y + r.height / 2, r }; };
    const root = document.querySelector('.sheet') ?? document.querySelector('#app');
    return [...root.querySelectorAll('button, input, h1, h2, p, td, strong, small')].filter((e) => !e.closest('.toast')).filter((e) => {
      const { r } = out(e);
      if (!r.width || r.bottom <= box.top + 1 || r.top >= box.bottom - 1 || r.right <= box.left || r.left >= box.right) return false;
      // A page that scrolls may have more behind its edge. That is out of sight, not covered.
      const scroller = e.closest('.page, .grid, .panel, .center, .cart ul')?.getBoundingClientRect();
      return !scroller || (Math.min(r.bottom, scroller.bottom) > box.top + 1 && Math.max(r.top, scroller.top) < box.bottom - 1);
    }).map((e) => e.textContent || e.tagName);
  });
  await menu(page);
  await addMethods(page);
  for (const [width, height] of [[320, 568], [390, 844], [667, 375], [1024, 768]]) {
    await page.setViewportSize({ width, height });
    await button(page, 'Sell').click();
    await sellCoke(page);
    await expect(page.locator('.toast')).toContainText('Paid');
    expect(await covered(), `after a sale at ${width}`).toEqual([]);
    await button(page, 'Report').click();
    await expect(page.locator('.toast')).toContainText('Paid');
    await page.locator('.page').evaluate((e) => e.scrollTo(0, 9999));
    expect(await covered(), `on the report at ${width}`).toEqual([]);
    await page.screenshot({ path: `test-results/toast-${width}.png` });
    await button(page, 'Items').click();
    await button(page, 'Add item').click();
    await button(page, 'Save').click();
    await expect(page.locator('.toast')).toContainText('Enter the selling price');
    expect(await covered(), `in a panel at ${width}`).toEqual([]);
    await page.screenshot({ path: `test-results/toast-panel-${width}.png` });
    await button(page, 'Close').click();
  }
});
