# Mii POS

A till on your phone for shops and restaurants. It opens from an icon on the Home Screen, keeps selling with no internet,
and shares sales between phones through your own Frappe site. ERPNext is welcome, but not needed.

- Tap items, take cash, mobile money or card, or let a customer pay later.
- Add your sales tax, in the price or on top, and leave out what is exempt.
- Scan barcodes with the camera, or with a scanner that types.
- Open and close a shift to see whether the cash is right.
- See the day's sales by person and payment method, and by day, week or month. Send the report as a WhatsApp message with a link, as a PDF or as an Excel file.
- Use the items, prices, customers and stock that your ERPNext already has.
- Several phones can serve the same table. What they sold offline is joined when they are back online.

## Install

Mii needs Frappe 16 and a site with HTTPS, because browsers only let an app work offline on a safe address.

    bench get-app https://github.com/dawoodjee/mii
    bench --site <site> install-app mii

Then open `/pos` of that site on a phone, add it to the Home Screen, and start selling. More > Share this shop lets other
phones join. Mii Settings in the Desk is for connecting ERPNext and for deleting test data.
`/manage` is an app for a System Manager, on a phone or a computer: the shops and their phones, plans and payments, and how
shops that agreed to it use Mii.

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

Barcodes come along with the items. If the company has a default Sales Taxes and Charges Template with only taxes On Net
Total, it is used on the phones, with the item tax templates of items and item groups. Otherwise the taxes set up on a phone
are sent to the company's tax account.

## Limits

- One tax on each item; ERPNext's split of it, such as CGST and SGST, shows as one. If ERPNext still makes another total
  of a sale, that sale is held back and the phone says so.
- Shifts stay in Mii. They do not become POS Opening and Closing Entries in ERPNext.
- Amounts have two decimals, and quantities are whole numbers.
- On an iPhone the camera needs a barcode reader of 1 MB, which is loaded the first time it is used.
- The PIN tells users apart. It does not encrypt anything.

## How it is made

`phone` has the phone app, written in Kotlin; see its [README](phone/README.md). Its built files are in `mii/phone_app`, so
that a bench can install Mii without Java. The rest is the Frappe app:

- `mii/api.py`: everything a phone can ask for. A phone proves itself with its own token, so one lost phone can be cut off.
- `mii/mii_pos/doctype`: `Mii Team` (a shop), `Mii Phone` and `Mii Record` (the latest version of each sale, item and so on).
- `mii/pages.py`: serves the phone app at `/pos`.
- `mii/office.py` and `mii/insight.py`: what the management app at `/manage` asks for. Its screens are in `phone/manage`.
- `mii/manage.py`: for a System Manager, let a new phone in (on the page of a `Mii Team`), and delete data (on `Mii Settings`, or a
  single sale from the list of `Mii Record`). Deleted records stay in their row until the `Mii Deletion` is put back or deleted for good.
- `mii/test_*.py`: run with `bench --site <site> run-tests --app mii`.

The phones do the joining of changes (see `phone/src/commonMain/kotlin/mii/Sync.kt`). The server only makes sure that a change
started from the latest version, and refuses it otherwise.

## Help

[Support](https://mii.bantoo.app/support), [privacy](https://mii.bantoo.app/privacy) and [terms](https://mii.bantoo.app/terms), or write to adam.dawoodjee+mii@gmail.com.

## Licence

[GPL-3.0](license.txt), like ERPNext.
