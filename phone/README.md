# The phone app

Written in Kotlin. It runs in the browser, installs on Android and iOS, works with no
internet, and keeps its data in SQLite on the phone.

- `src/commonMain`: everything but the screens, so that native apps can use it too. `Shop.kt` has the rules, with
  `Spending.kt`, `Bills.kt` and `Contacts.kt` for what is bought, sent and to whom. `Setup.kt` is how far a new device is, `Qr.kt` draws QR codes, `Till.kt` is the till at work (who is signed in, storing, sharing), `Server.kt` talks to `mii/api.py`, and `Device.kt` lists what a phone or browser has to offer.
- `src/jsMain`: the screens, and the browser as a `Device` (`Browser.kt`). `Welcome.kt` has the pages of a new device and the way out of a phone's browser, and `Place.kt` knows which kind of device it is. `BillView.kt` is the page behind a link to a bill.
- `src/jvmTest`: the till on a real SQLite file, with several phones and a small server.
- `web`: page, styles, SQLite worker and offline worker.
- `site`: what the website needs around the app. `index.html` is the landing page, `privacy.html`, `support.html` and `terms.html` go to `/privacy`, `/support` and `/terms`, and `opener.html` is the page at `/pos`.
- `scripts`: `logo.py` draws the logo and the icons and `shots.mjs` takes the landing page's screenshots. `website.py` puts all of this online.
- `native`: the app for Android and iPhone, with one set of screens for both. See `native/README.md`.
- `e2e`: full sales in a phone-sized browser, including one with no internet. `setup.spec.js` has the three kinds of device. Most tests open `127.0.0.1`, which is a site of its own to the app; `localhost` counts as mii.bantoo.app.

## Commands

You need Java 17 or later, Node 20 or later, and Gradle 8.14.

    npm install
    npx playwright install chromium
    npm run build     # makes dist/, and the copy in ../mii/phone_app that has to be committed
    npm start         # http://localhost:4173/pos
    npm test          # rules, then browser tests on the built app
    MII_SERVER=stand-in npx playwright test    # also those that need a server

## Putting it online

The app lives at `/pos` on https://mii.bantoo.app. After `npm run build` is committed and pulled on the server, this puts the
app's files and the four pages in `site/` on the website. Run it from the bench's `sites` folder. Without `--put` it only says what would change:

    ../env/bin/python ../apps/mii/phone/scripts/website.py mii.bantoo.app --put

## Limits

- A shop from before version 0.15, or one that was restored from a backup on a phone, is only on that phone until it is shared (More > Share this shop). Save a backup every day.
- The PIN tells users apart. It does not encrypt anything.
