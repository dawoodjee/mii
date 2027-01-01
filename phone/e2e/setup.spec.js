// How a device gets to Mii: the landing page, registering and joining a shop, and moving out of a phone's browser.
import { readFile } from 'node:fs/promises';
import { expect, test } from '@playwright/test';
import { readBarcodes } from 'zxing-wasm/reader';
import { ANDROID } from '../playwright.config.js';
import { addYourself, emptyShop, restoreFile } from './start.js';

test.skip(process.env.MII_SERVER !== 'stand-in', 'needs the stand-in server');
// To the app, this is the same as mii.bantoo.app.
test.use({ baseURL: 'http://localhost:4173' });

const COMPUTER = { userAgent: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/147.0.0.0 Safari/537.36', viewport: { width: 1280, height: 860 }, isMobile: false, hasTouch: false };
const IPHONE = { userAgent: 'Mozilla/5.0 (iPhone; CPU iPhone OS 26_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Mobile/15E148 Safari/604.1', viewport: { width: 390, height: 844 } };

const button = (page, name) => page.getByRole('button', { name, exact: true });
const heading = (page, name) => page.getByRole('heading', { name, exact: true });
const tile = (page, name) => page.locator('.tile', { hasText: name });
const digits = async (page) => { await expect(page.locator('.code')).toHaveText(/^\d{4} \d{4}$/); return (await page.locator('.code').textContent()).replace(' ', ''); };

/** What a camera reads in the QR code that is on the page. */
async function read(locator) {
  const [found] = await readBarcodes(new Uint8Array(await locator.screenshot()), { formats: ['QRCode'] });
  return found?.text;
}

const open = async (browser, device, prepare) => {
  const page = await (await browser.newContext(device)).newPage();
  page.on('pageerror', (e) => { throw e; });
  await page.addInitScript(() => {
    if (!/iPhone/.test(navigator.userAgent)) return;
    Object.defineProperty(navigator, 'standalone', { get: () => localStorage.getItem('test-safari') !== '1' });
  });
  if (prepare) await page.addInitScript(prepare);
  return page;
};

/** Registers a shop on a device that is new, up to where it can sell. */
async function register(page, shop = 'Mango Market') {
  await page.goto('/pos');
  await page.getByRole('button', { name: /^Register a new shop/ }).click();
  await page.getByLabel('Shop name').fill(shop);
  await page.getByLabel('Business type').selectOption('Restaurant');
  await page.getByLabel('Currency').selectOption('USD');
  await button(page, 'Continue').click();
  await addYourself(page, 'Alex', '1234', 'Register shop');
  await expect(heading(page, 'Save your recovery code')).toBeVisible();
  await expect(page.locator('.code')).toHaveText(/^(\w{4} ){3}\w{4}$/);
  const recovery = await page.locator('.code').textContent();
  await button(page, 'I’ve saved my code').click();
  await expect(page.locator('.notice')).toHaveText('✓ All sales synced');
  await button(page, 'Start selling').click();
  return recovery;
}

async function addItem(page, name, price) {
  await button(page, 'Items').click();
  await button(page, 'Add item').click();
  await page.getByLabel('Item name').fill(name);
  await page.getByLabel('Selling price').fill(price);
  await page.getByLabel('Category').fill('Food');
  await button(page, 'Save').click();
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await button(page, 'Sell').click();
}

/** Leaves a sale of [name] unpaid under a customer, which syncs. */
async function sell(page, name, customer) {
  await tile(page, name).first().click();
  await button(page, 'Later').click();
  await page.getByLabel('Name').fill(customer);
  await button(page, 'Continue').click();
  await expect(page.getByRole('status')).toContainText(`Kept open for ${customer}`);
}

async function invite(page) {
  await button(page, 'More').click();
  await button(page, 'Add a phone').click();
  return digits(page);
}

test('the landing page shows each device how to get Mii', async ({ browser }) => {
  const phone = await open(browser, { userAgent: ANDROID });
  await phone.goto('/');
  await expect(heading(phone, 'Your till, on Android.')).toBeVisible();
  await expect(phone.getByRole('link', { name: 'Already installed? Open Mii ↗' })).toHaveAttribute('href', /^intent:\/\/open#Intent;scheme=mii;package=com\.adawoodjee\.mii;S\.browser_fallback_url=http%3A%2F%2Flocalhost%3A4173%2F%3Fandroid%3Dmissing;end$/);
  await phone.screenshot({ path: 'test-results/site-android.png' });
  const [download] = await Promise.all([phone.waitForEvent('download'), phone.getByRole('link', { name: 'Download Mii for Android' }).click()]);
  expect(download.url()).toContain('.apk');
  await expect(heading(phone, 'Install Mii POS')).toBeVisible();
  await phone.screenshot({ path: 'test-results/site-install.png' });
  await button(phone, 'Back').click();
  await expect(heading(phone, 'Your till, on Android.')).toBeVisible();
  await phone.goto('/?android=missing');
  await expect(phone.locator('#mii-news')).toContainText('Download it here');
  await phone.goto('/?android=later');
  await expect(phone.locator('#mii-news')).toContainText('not ready');

  const iphone = await open(browser, IPHONE, () => localStorage.setItem('test-safari', '1'));
  await iphone.goto('/');
  await expect(heading(iphone, 'Put Mii on your Home Screen')).toBeVisible();
  await iphone.getByText('Can’t find the option?').click();
  await expect(iphone.getByText('Look under More or View More')).toBeVisible();
  await expect(iphone.getByRole('link', { name: 'Open desktop till' })).toBeHidden();
  await expect(iphone.locator('link[rel=manifest]')).toHaveAttribute('href', '/pos/manifest.json');
  await iphone.screenshot({ path: 'test-results/site-iphone.png' });

  const computer = await open(browser, COMPUTER);
  await computer.goto('/');
  await expect(heading(computer, 'Sell on this computer')).toBeVisible();
  expect(await read(computer.locator('.code'))).toBe('https://mii.bantoo.app/');
  await computer.screenshot({ path: 'test-results/site-desktop.png' });
  await button(computer, 'Android').click();
  await expect(computer.getByRole('link', { name: 'Download Mii for Android' })).toBeVisible();
  await expect(computer.getByText('Already installed?')).toBeHidden();
  await computer.screenshot({ path: 'test-results/site-desktop-android.png' });
  await button(computer, 'Desktop').click();
  await computer.getByRole('link', { name: 'Open desktop till' }).click();
  await expect(heading(computer, 'Which shop is this for?')).toBeVisible();
  for (const page of [phone, iphone, computer]) await page.context().close();
});

test('the icon of the landing page opens the till', async ({ browser }) => {
  const page = await open(browser, IPHONE);
  await page.goto('/');
  await expect(heading(page, 'Which shop is this for?')).toBeVisible();
  expect(new URL(page.url()).pathname).toBe('/pos');
  await page.context().close();
});

test('a computer registers a shop, sells offline, and says what is not synced', async ({ browser }) => {
  const page = await open(browser, COMPUTER);
  await register(page);
  await expect(page.locator('.safety')).toContainText('All sales synced');
  await addItem(page, 'Burger', '9.50');
  await expect(tile(page, 'Burger')).toContainText('$9.50');
  await page.context().setOffline(true);
  await sell(page, 'Burger', 'Mary');
  await expect(page.locator('.safety')).toContainText('1 sale not synced', { timeout: 15000 });
  await page.screenshot({ path: 'test-results/computer.png' });
  // Closed and opened without internet: straight to the PIN, and the sale is there.
  await page.reload();
  for (const digit of '1234') await button(page, digit).click();
  await expect(page.getByRole('button', { name: /^Mary/ })).toBeVisible();
  await expect(page.locator('.safety')).toContainText('1 sale not synced');
  await page.context().setOffline(false);
  await expect(page.locator('.safety')).toContainText('All sales synced', { timeout: 20000 });
  await page.context().close();
});

test('a computer does not sell before its shop has synced once', async ({ browser }) => {
  const till = await open(browser, COMPUTER), page = await open(browser, COMPUTER);
  await register(till);
  await addItem(till, 'Burger', '9.50');
  const code = await invite(till);
  let down = true;
  await page.route('**/api/method/mii.api.sync', (route) => (down ? route.abort() : route.continue()));
  await page.goto('/pos');
  await page.getByRole('button', { name: /^Join a shop/ }).click();
  await button(page, 'Enter 8-digit code instead').click();
  await page.getByLabel('Invite code').fill('123');
  await button(page, 'Continue').click();
  await expect(page.getByRole('status')).toContainText('Enter the 8 digits');
  await page.getByLabel('Invite code').fill(code === '00000000' ? '11111111' : '00000000');
  await button(page, 'Continue').click();
  await expect(page.getByRole('status')).toContainText('wrong or too old');
  await page.getByLabel('Invite code').fill(code);
  await page.screenshot({ path: 'test-results/setup-code.png' });
  await button(page, 'Continue').click();
  await expect(heading(page, 'Mango Market')).toBeVisible();
  await page.screenshot({ path: 'test-results/setup-person.png' });
  await addYourself(page, 'Ben', '2222', 'Join shop');
  await expect(heading(page, 'Getting your shop')).toBeVisible();
  await expect(page.getByText('has to sync once')).toBeVisible({ timeout: 15000 });
  // Opening it again is no way around it.
  await page.reload();
  for (const digit of '2222') await button(page, digit).click();
  await expect(heading(page, 'Getting your shop')).toBeVisible();
  await expect(button(page, 'Sell')).toHaveCount(0);
  down = false;
  await button(page, 'Try again').click();
  await expect(tile(page, 'Burger')).toBeVisible({ timeout: 15000 });
  // The code worked once.
  const late = await open(browser, COMPUTER);
  await late.goto('/pos');
  await late.getByRole('button', { name: /^Join a shop/ }).click();
  await button(late, 'Enter 8-digit code instead').click();
  await late.getByLabel('Invite code').fill(code);
  await button(late, 'Continue').click();
  await expect(late.getByRole('status')).toContainText('wrong or too old');
  for (const p of [till, page, late]) await p.context().close();
});

test('a phone joins by scanning the QR code of a computer', async ({ browser }) => {
  const till = await open(browser, COMPUTER);
  await register(till);
  await addItem(till, 'Burger', '9.50');
  const code = await invite(till);
  await till.waitForTimeout(600); // the panel comes in
  await till.screenshot({ path: 'test-results/invite.png' });
  expect(await read(till.locator('.qr'))).toBe(`http://localhost:4173/pos#join=${code}`);
  await till.screenshot({ path: 'test-results/invite.png' });
  const picture = (await till.locator('.qr').screenshot()).toString('base64');
  // The camera of the phone sees what is on the screen of the computer.
  const phone = await open(browser, IPHONE, () => {
    navigator.mediaDevices.getUserMedia = async () => {
      const canvas = Object.assign(document.createElement('canvas'), { width: 640, height: 480 }), pen = canvas.getContext('2d');
      const draw = () => { pen.fillStyle = '#889'; pen.fillRect(0, 0, 640, 480); if (window.seen) pen.drawImage(window.seen, 170, 90, 300, 300); requestAnimationFrame(draw); };
      draw();
      return canvas.captureStream(15);
    };
  });
  await phone.goto('/pos');
  await expect(heading(phone, 'Which shop is this for?')).toBeVisible();
  await phone.screenshot({ path: 'test-results/setup-first.png' });
  await phone.getByRole('button', { name: /^Join a shop/ }).click();
  await expect(heading(phone, 'Scan to join')).toBeVisible();
  await phone.waitForTimeout(500);
  await phone.screenshot({ path: 'test-results/setup-scan.png' });
  await phone.evaluate((data) => new Promise((done) => { const image = new Image(); image.onload = () => { window.seen = image; done(); }; image.src = 'data:image/png;base64,' + data; }), picture);
  await expect(heading(phone, 'Mango Market')).toBeVisible({ timeout: 15000 });
  await addYourself(phone, 'Mary', '2222', 'Join shop');
  await expect(heading(phone, 'Your till is ready')).toBeVisible({ timeout: 15000 });
  await phone.screenshot({ path: 'test-results/setup-ready.png' });
  await button(phone, 'Start selling').click();
  await sell(phone, 'Burger', 'John');
  await button(till, 'Close').click();
  await expect(till.locator('main')).toContainText("Mary's iPhone", { timeout: 15000 });
  await button(till, 'Sell').click();
  await expect(till.getByRole('button', { name: /^John/ })).toBeVisible({ timeout: 15000 });
  for (const page of [till, phone]) await page.context().close();
});

test('a recovery code brings a shop back on a new phone', async ({ browser }) => {
  const till = await open(browser, COMPUTER);
  const recovery = await register(till);
  await addItem(till, 'Burger', '9.50');
  await sell(till, 'Burger', 'Mary');
  await expect(till.locator('.safety')).toContainText('All sales synced', { timeout: 15000 });
  await till.context().close();
  const phone = await open(browser, IPHONE);
  await phone.goto('/pos');
  await button(phone, 'Restore a shop or backup').click();
  await phone.getByRole('button', { name: /^Recovery code/ }).click();
  await phone.getByLabel('Private recovery code').fill(recovery);
  await button(phone, 'Continue').click();
  await expect(heading(phone, 'Mango Market')).toBeVisible();
  await addYourself(phone, 'Alex', '1234', 'Open my till');
  await button(phone, 'Start selling').click();
  await expect(phone.getByRole('button', { name: /^Mary/ })).toBeVisible();
  await phone.context().close();
});

const backup = { ...emptyShop, currency: 'USD', tables: { customer: [['walk-in', 'Walk-in', 0], ['c1', 'Mary', 5]], item: [['i1', 'Burger', 'Food', 'Nos', 950, '', 0]],
  sale: [['s1', 'c1', 1767225600000, null, 'u1', null, null, 'Alex']], sale_item: [['s1', 0, 'i1', 'Burger', 'Nos', 950, 2, null, null, null]] } };

test('a backup that is restored on a computer becomes a shop that syncs', async ({ browser }) => {
  const page = await open(browser, COMPUTER);
  await page.goto('/pos');
  await restoreFile(page, backup, '1 item and 1 sale');
  await expect(heading(page, 'Name your shop')).toBeVisible();
  await expect(page.getByLabel('Currency')).toHaveCount(0); // what was sold is in dollars
  await page.reload();
  await expect(page.getByText('1 item and 1 sale')).toBeVisible(); // still here, and nothing can replace it
  await expect(button(page, 'Restore a shop or backup')).toHaveCount(0);
  await page.getByRole('button', { name: /^Register a new shop/ }).click();
  await page.getByLabel('Shop name').fill('Back Again');
  await button(page, 'Continue').click();
  await addYourself(page, 'Alex', '1234', 'Register shop');
  await button(page, 'I’ve saved my code').click();
  await expect(page.locator('.notice')).toHaveText('✓ All sales synced', { timeout: 15000 });
  await button(page, 'Start selling').click();
  await expect(page.getByRole('button', { name: /^Mary/ })).toContainText('$19');
  await page.context().close();
});

test('Safari on an iPhone only says how to add the icon', async ({ browser }) => {
  const page = await open(browser, IPHONE, () => localStorage.setItem('test-safari', '1'));
  await page.goto('/pos#join=12345678');
  await expect(heading(page, 'Put Mii on your Home Screen')).toBeVisible();
  await expect(page.getByText('Invited to a shop?')).toBeVisible();
  expect(page.url()).not.toContain('12345678');
  await expect(page.getByText('Join a shop', { exact: true })).toHaveCount(0);
  await button(page, 'Can’t find the option?').click();
  await expect(page.getByText('Look under More or View More')).toBeVisible();
  await page.screenshot({ path: 'test-results/setup-safari.png' });
  await page.context().close();
});

test('a new Android phone is sent to the app, along with its invitation', async ({ browser }) => {
  const page = await open(browser, { userAgent: ANDROID });
  await page.goto('/pos#join=12345678');
  await expect(heading(page, 'Your till, on Android.')).toBeVisible();
  expect(new URL(page.url()).pathname).toBe('/');
  expect(page.url()).not.toContain('12345678');
  await expect(page.getByRole('link', { name: 'Already installed? Open Mii and join ↗' })).toHaveAttribute('href', /^intent:\/\/join\/12345678#Intent;/);
  await expect(page.getByText('Move your shop to the app')).toBeHidden();
  await page.context().close();
});

test('a shop in Safari keeps selling, moves to the icon, and loses nothing', async ({ browser }) => {
  const page = await open(browser, IPHONE);
  await page.goto('/pos');
  await restoreFile(page, backup);
  await addYourself(page, 'Alex', '1234', 'Start');
  await expect(button(page, 'Walk-in')).toBeVisible();
  await page.evaluate(() => localStorage.setItem('test-safari', '1'));
  await page.reload();
  for (const digit of '1234') await button(page, digit).click();
  // It is offered, and can wait.
  await expect(page.getByRole('dialog')).toContainText('Move Mii to your Home Screen');
  await page.screenshot({ path: 'test-results/move.png' });
  await button(page, 'Not today').click();
  await button(page, 'Food').click();
  await tile(page, 'Burger').click();
  await expect(page.locator('#total')).toHaveText('$9.50');
  await button(page, 'More').click();
  await button(page, 'Move').click();
  await page.getByLabel('Shop name').fill('Safari Shop');
  await button(page, 'Copy my shop').click();
  // The walk-in's open sale is only on this phone, so it is settled first.
  await expect(page.getByRole('dialog')).toContainText('A walk-in sale is still open');
  await button(page, 'Close').click();
  await button(page, 'Sell').click();
  await button(page, 'Later').click();
  await page.getByLabel('Name').fill('John');
  await button(page, 'Continue').click();
  await button(page, 'More').click();
  await button(page, 'Move').click();
  const code = await digits(page);
  await page.screenshot({ path: 'test-results/move-code.png' });

  const icon = await open(browser, IPHONE);
  await icon.goto('/pos');
  await icon.getByRole('button', { name: /^Join a shop/ }).click();
  await button(icon, 'Enter 8-digit code instead').click();
  await icon.getByLabel('Invite code').fill(code);
  await button(icon, 'Continue').click();
  await addYourself(icon, 'Alex', '1234', 'Join shop');
  await button(icon, 'Start selling').click();
  await expect(icon.getByRole('button', { name: /^Mary/ })).toContainText('$19');
  await expect(icon.getByRole('button', { name: /^John/ })).toContainText('$9.50');

  await expect(heading(page, 'Your shop is in the app')).toBeVisible({ timeout: 15000 });
  await page.screenshot({ path: 'test-results/moved.png' });
  await page.reload();
  await expect(heading(page, 'Your shop is in the app')).toBeVisible();
  await button(page, 'Sell here again').click();
  for (const digit of '1234') await button(page, digit).click();
  await expect(page.getByRole('button', { name: /^Mary/ })).toBeVisible();
  for (const p of [page, icon]) await p.context().close();
});
