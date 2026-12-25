# Mii POS

A simple till for shops and restaurants, written in Kotlin. It runs in the browser, installs on Android and iOS, works with no
internet, and keeps its data in SQLite on the phone.

- `src/commonMain`: the rules (sales, stock, storage, ERPNext format). No browser code, so native apps can reuse it.
- `src/jsMain`: the screens.
- `web`: page, styles, SQLite worker and offline worker.
- `server`: the Frappe app, which lets phones share a shop and can serve the phone app on any Frappe site.
- `site`: what the website needs around the app. `index.html` is the landing page and `opener.html` is the page at `/pos`.
- `scripts`: `logo.py` draws the logo and the icons and `shots.mjs` takes the landing page's screenshots.
- `e2e`: full sales in a phone-sized browser, including one with no internet.

## Commands

You need Java 17 or later, Node 20 or later, and Gradle 8.14.

    npm install
    npx playwright install chromium
    npm run build     # makes dist/
    npm start         # http://localhost:4173/pos
    npm test          # rules, then browser tests on the built app

## Putting it online

The app lives at `/pos` on https://mii.bantoo.app. Upload the contents of `dist/` to the top of the site, and put the
contents of `site/index.html` in the home page and `site/opener.html` in the page at `/pos`. Upload `sw.js` last: it is what tells phones that there is a new version.

## Limits

- Until a shop is shared (More > Share this shop), its data is only on that phone. Save a backup every day.
- The PIN tells users apart. It does not encrypt anything.
