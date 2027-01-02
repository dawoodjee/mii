# Mii POS

A till for shops and restaurants: an app on Android, an icon on the Home Screen of an iPhone, and a page in the browser of a computer. It keeps selling with no internet,
and shares sales between phones through your own Frappe site. ERPNext is welcome, but not needed.

- Tap items, take cash, mobile money or card, several of them for one bill, or let a customer pay later, all of it or the rest.
- Share a bill while it is open: as a PDF on WhatsApp, by e-mail, on paper, or as a link to a printable page that follows what is added.
- See who owes, correct their bills, and send each customer their own, by e-mail all at once or on WhatsApp one by one.
- Look a customer up: what they owe, what they paid, a statement up to any day, how much they may owe and when it is overdue.
- Print or send the receipt by itself after a payment. On from the start in a retail shop, off in a restaurant.
- Record purchases, which add to the stock, and petty cash, which comes off the cash that should be in the drawer.
- Count the stock, now or for a past day, and see what is missing and what that costs. What moved after a count is still taken into account.
- Write off lost stock, look back at any day or at one item, and get a shopping list of what runs low.
- Keep suppliers, pay them in parts, return goods, and keep a photo of the receipt.
- Add your sales tax, in the price or on top, and leave out what is exempt.
- Scan barcodes with the camera, or with a scanner that types.
- Open and close a shift to see whether the cash is right, also after change was put in or money went to the bank.
- An admin sees the gross profit, the margin of each item, what the stock is worth, and what is left after expenses.
- Send expenses and purchases to your own Fi, if you want to.
- See the day's sales by person and payment method, and by day, week or month. Send the report as a WhatsApp message with a link, as a PDF or as an Excel file.
- Use the items, prices, customers and stock that your ERPNext already has.
- Several phones can serve the same table. What they sold offline is joined when they are back online.

## Install

Mii needs Frappe 16 and a site with HTTPS, because browsers only let an app work offline on a safe address.

    bench get-app https://github.com/dawoodjee/mii
    bench --site <site> install-app mii

Then open `/pos` of that site on a phone or a computer, and register your shop. On an iPhone, add it to the Home Screen first and
open it from its icon. More > Add a phone shows a QR code with which other devices join. The Android app only works with mii.bantoo.app, so
on a site of your own Android uses its browser. Mii Settings in the Desk is for e-mail, the Android app, connecting ERPNext and deleting test data.
`/manage` is an app for a System Manager, on a phone or a computer: the shops and their phones, plans and payments, and how
shops that agreed to it use Mii.

## Setting up a device

A new device first joins a shop, by scanning the QR code under More > Add a phone or with the 8 digits below it, or registers one, or brings one
back with a recovery code or a backup. An invitation works once, for 10 minutes. Then it gets what the shop has, once, and from then on sells offline too.

- **Android** on mii.bantoo.app: only the app. The landing page downloads the one that is live in Mii Settings (see below).
- **iPhone and iPad**: only from the icon on the Home Screen. Safari shows how to add it.
- **Computer**: a normal browser window, and installing is optional. The shop has to be registered or joined. A line at the bottom says whether all
  sales are synced, and whether the browser protects what it stores.

Devices that had Mii before version 0.15 are never stopped by this. A shop that is still in the browser of a phone goes on there, and is offered to
move: Mii copies all of it to the server, waits until nothing is left, and only then shows the code for the app. Nothing is deleted in the browser, and "Sell here
again" opens it again.

## E-mail

Mii can send bills and receipts by e-mail, without anyone tapping Send. It is set up once, for all shops: add an Email Account in
the Desk with a tick at Default Outgoing. Until then the phones open their own mail app. Mii Settings, E-mail has the rest:

- **Send from**: another outgoing account than the default one. **Send nothing for now** stops all of it.
- **Templates**: the subject and the message, apart for a bill to pay and a receipt, in HTML, with places like `{customer}` and
  `{total}`. What shops and customers typed is always put in as plain text. Preview shows the whole e-mail without sending it.
  Every e-mail ends with a line that it was sent with Mii POS.
- **Limits**: 200 e-mails a day for one shop, 20 on the first day of a new one, and 2000 for all shops together.

A bill only goes to the address that the shop saved for that customer, and only once. Anyone can start a shop, so if one
misuses this, press "Stop its e-mail" on its `Mii Team`. ERPNext adds "Sent via ERPNext" below every e-mail of a site, unless
"Disable Standard Email Footer" is ticked in System Settings.

## Updates for Android

The Android app asks this server for a newer version when it opens, at most every six hours. If there is one, More gets a dot and a
button. The person decides when to download it, and Android asks before it installs. Without a connection nothing is said.

The landing page's download is this same file, from `/api/method/mii.api.android_app`. Without one, the page says that the app is not ready yet.

To offer a version, build and sign it (see [phone/native](phone/native/README.md)), then in the Desk: Mii Settings, Android app, attach
the APK at `Mii POS` or `Mii test`, write what is new, and save. The version and the checksum are read from the file. It is
refused if it is the other app, not signed, signed with another key than the one before, or not a higher version code. To take
it back, clear the file and save. Phones that have it keep it: Android never goes back to an older version, so fix a mistake with
a higher version code.

The app only asks https://mii.bantoo.app and only installs what comes from there. The upload limits of the site and of its web
server have to allow the APK, which is about 8 MB.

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

## Profit and stock value

Under Report, Profit, for admins only. The PDF and the Excel file have it only if an admin ticks "Add profit and stock value".
It is never in the link or the message.

- **What an item costs** is the average of what was paid for the stock that is there (a moving weighted average). A purchase
  is mixed in with what was left at that moment. Goods that go back to a supplier take their own price with them. A stock
  count with an order price starts again from that price. Selling, losing and counting leave the average as it is.
- **A sale costs what its items cost when it was closed.** A later purchase at another price does not change it. Costs are worked out
  from the records each time, so a purchase that is cancelled, backdated or comes in late from another phone corrects old reports too.
- **No known cost**: such sales are left out of the profit and shown on their own, as is such stock. Mii never guesses. Enter an order price
  when you count or buy; it counts from then on.
- **Sales are not receipts.** A sale counts on the day it was closed, paid or not, without the tax. The money that came in is shown
  apart, with its tax and with older bills that were paid now. A bill paid in parts or in several ways is one sale.
- **Expenses** are the petty cash. Buying stock is not an expense, since it counts when it is sold. Paying a supplier is not one either.
  Stock bought as petty cash would count twice, so record it as a purchase.
- **Losses** are what was written off, and what a count of several items found missing, at what it cost then. Setting the stock of a single
  item only corrects it.
- **Cash** of a shift: what it started with, cash sales and cash back from suppliers, and what was put in, less expenses, cash purchases, supplier
  payments and what was taken out. "Cash in or out" is for money that is neither spent nor earned, such as change or cash for the bank. If something
  of a closed shift is corrected, the shift keeps what was counted and says what should have been there.
- Where ERPNext keeps the stock, look there for the profit. Mii then shows only the cash.

## With Fi

Fi keeps receipts and books. A shop that is shared can send its expenses and purchases there. Nothing is sent until an admin connects it:

1. In Fi, choose Link Device and copy the link. It works once, for 10 minutes. Better make a Fi user for this, because the link gives full access to that user's Fi.
2. In Mii, More, Fi, Connect Fi. Paste the link and choose what to send. Only what is recorded from then on is sent, unless you tick "Also what is here already".

- **Expenses** become receipts: what for, the note, amount, day and kind of payment.
- **Purchases** become one invoice each: supplier, invoice number, items and what was paid on it and when. A payment is part of its invoice and never a record
  of its own, so nothing counts twice. Goods that went back are taken off.
- **Reports** go only when an admin taps Share this report, Fi: the sums of a day, week or month, kept apart from receipts. Sending it again replaces it. Later corrections are not
  sent by themselves. This needs the Fi server with `save_business_report`; run `bench migrate` there first.
- **Not sent**: customers, staff, sales one by one, photos, and the shop's own account names and numbers.

The server sends, not the phones, so several phones or a lost answer never make a second record: each has a fixed id in Fi. Changes and cancellations here go there
too, and overwrite what was changed there. What Fi refuses is shown and tried again. Disconnect forgets the key in Mii, but does not end it in Fi; do
that there. The same Fi can be connected again without doubles.

## Limits

- One tax on each item; ERPNext's split of it, such as CGST and SGST, shows as one. If ERPNext still makes another total
  of a sale, that sale is held back and the phone says so.
- **Update the server first, then the phones.** Counts, losses, returns, suppliers, photos and payments in parts are new in version 0.19. An older server does not take them. The same goes for cash that is put in or taken out, and Fi, in version 0.20. Run `bench migrate`.
- A phone with a version before 0.20 does not know cash that was put in or taken out, and expects another amount in the drawer. Update all phones of a shop together.
- A phone with a version before 0.19 shows a bill that was paid in part as owed in full. If it takes the whole amount, no payment is lost: the bill says how much was paid too much. Update all phones of a shop together.
- Where ERPNext keeps the stock, it is counted, written off and returned there, not in Mii.
- Counts, losses, suppliers, returns and photos stay in Mii and are not sent to ERPNext. Each payment of a bill is.
- A photo of a receipt is kept small, about 65 kB, so that it can be shared over a slow connection.
- No phone or browser lets an app print, or send on WhatsApp, without a tap from a person. An iPhone may leave out the message when
  a PDF goes to WhatsApp. The message on its own always works, and can have the link in it.
- A link to a bill is kept up to date by the phone that made it, as long as the app is open there and online.
- An admin is an admin on their own phone. The server does not know users, so this keeps honest people out, not a thief.
- Every phone of a shop has its purchases and expenses. Only an admin is shown the profit, but that is not a lock.
- Purchases and petty cash are not sent to ERPNext, and a shop that takes its stock from ERPNext receives goods there.
- Shifts stay in Mii. They do not become POS Opening and Closing Entries in ERPNext.
- Amounts have two decimals, and quantities are whole numbers.
- On an iPhone the camera needs a barcode reader of 1 MB, which is loaded the first time it is used.
- The PIN tells users apart. It does not encrypt anything.

## How it is made

`phone` has the phone app, written in Kotlin; see its [README](phone/README.md). Its built files are in `mii/phone_app`, so
that a bench can install Mii without Java. The rest is the Frappe app:

- `mii/api.py`: everything a phone can ask for. A phone proves itself with its own token, so one lost phone can be cut off.
- `mii/mii_pos/doctype`: `Mii Team` (a shop), `Mii Phone` and `Mii Record` (the latest version of each sale, item and so on).
- `mii/fi.py`: what goes to Fi. Nothing calls it for a shop that has not connected one.
- `mii/mail.py` and `mii/android.py`: the e-mails that go out, and the Android app that is offered to phones.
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
