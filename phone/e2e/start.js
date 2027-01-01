// Ways to get to a till. A device that is new to Mii has to be set up first.
import { expect } from '@playwright/test';

const button = (page, name) => page.getByRole('button', { name, exact: true });

/** A backup of a shop where nothing was sold yet, which is the way to a till that is on one phone only. */
export const emptyShop = { app: 'Mii POS', version: 1, currency: 'ZMW', tables: { customer: [['walk-in', 'Walk-in', 0]] } };

/** Restores [backup] on the first page. Its totals are shown first, with [about] in them. */
export async function restoreFile(page, backup, about = '') {
  await button(page, 'Restore a shop or backup').click();
  const chooser = page.waitForEvent('filechooser');
  await page.getByRole('button', { name: /^Restore a backup/ }).click();
  await (await chooser).setFiles({ name: 'mii-pos.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify(backup)) });
  await expect(page.locator('.notice')).toContainText(about);
  await button(page, 'Restore').click();
}

export async function addYourself(page, name, pin, send) {
  await page.getByLabel('Your name').fill(name);
  for (const digit of pin) await button(page, digit).click();
  await button(page, send).click();
}

/** Opens Mii on a phone that does not share its shop, and signs [name] in. */
export async function startAlone(page, name = 'Adam', pin = '1234', address = '/pos') {
  await page.goto(address);
  await restoreFile(page, emptyShop);
  await addYourself(page, name, pin, 'Start');
  await expect(button(page, 'Walk-in')).toBeVisible();
}
