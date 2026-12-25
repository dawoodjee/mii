# mii, the server side of Mii POS

A small Frappe app (version 16) that lets the phones of one shop share their items and sales. It does not need ERPNext.

It also has the phone app itself. After installing it on a site, open `/pos` there on a phone. The site needs HTTPS, because
browsers only let an app work offline on a safe address. To install, build the phone app first (`npm run build` in the
folder above fills `mii/phone_app`), put this folder in `apps/mii` of the bench, and run `bench --site <site> install-app mii`.

- `mii/api.py`: everything a phone can ask for. A phone proves itself with its own token, so one lost phone can be cut off.
- `mii/mii_pos/doctype`: `Mii Team` (a shop), `Mii Phone` and `Mii Record` (the latest version of each sale, item and so on).
- `mii/pages.py`: serves the phone app at `/pos`.
- `mii/manage.py`: for a System Manager, let a new phone in (on the page of a `Mii Team`), and delete data (on `Mii Settings`, or a
  single sale from the list of `Mii Record`). Deleted records stay in their row until the `Mii Deletion` is put back or deleted for good.
- `mii/test_*.py`: run with `bench --site <site> run-tests --app mii`.

The phones do the joining of changes (see `src/commonMain/kotlin/mii/Sync.kt`). The server only makes sure that a change
started from the latest version, and refuses it otherwise.

## With ERPNext

A shop can use an ERPNext it already has. Sales arrive there as Sales Invoices and Payment Entries. If the shop wants, two
things come back to the phones:

- **Items and prices**: everything with a price in one selling price list, with the customers and the payment methods that
  have an account for the company. ERPNext then decides; the phones can only change a photo or hide an item.
- **Stock** of one warehouse. Every sale from then on is taken out of it, and the phones show what is left.

On the same site: Mii Settings, choose the shop, ERPNext. It works with the rights of the user who connects it, without an
API key. On another site: on a phone, More, ERPNext, with an API key. ERPNext is asked for news every five minutes, after
"Check now", and for the items of each sale. The shop's currency becomes the company's, unless the shop already has sales in
another one.
