// Collects the compiled Kotlin, the page files and SQLite into dist/, ready to upload as plain files:
// sw.js at the top of the site, everything else under /pos/.
import { createHash } from 'node:crypto';
import { cpSync, mkdirSync, readdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { join, relative } from 'node:path';

const kotlin = 'build/compileSync/js/main/productionExecutable/kotlin';
const sqlite = 'node_modules/@sqlite.org/sqlite-wasm/dist';
rmSync('dist', { recursive: true, force: true });
mkdirSync('dist/pos/sqlite', { recursive: true });
cpSync('web', 'dist/pos', { recursive: true });
// At the top, so that it may answer for /pos itself and not only for what is below it.
renameSync('dist/pos/sw.js', 'dist/sw.js');
cpSync(kotlin, 'dist/pos/kotlin', { recursive: true, filter: (f) => !f.endsWith('.map') });
cpSync(join(sqlite, 'sqlite3.wasm'), 'dist/pos/sqlite/sqlite3.wasm');
cpSync(join(sqlite, readdirSync(sqlite).find((f) => f.startsWith('sqlite3-bundler-friendly'))), 'dist/pos/sqlite/sqlite3.mjs');
// Reads barcodes on phones that can't do it themselves. It is large, so a phone gets it the first time it scans.
mkdirSync('dist/pos/scan');
cpSync('node_modules/zxing-wasm/dist/iife/reader/index.js', 'dist/pos/scan/reader.js');
cpSync('node_modules/zxing-wasm/dist/reader/zxing_reader.wasm', 'dist/pos/scan/reader.wasm');

const walk = (dir) => readdirSync(dir, { withFileTypes: true }).flatMap((e) => (e.isDirectory() ? walk(join(dir, e.name)) : [join(dir, e.name)]));
// Many web servers send .mjs with the wrong type, and browsers then refuse to run it.
for (const f of walk('dist').filter((f) => f.endsWith('.mjs'))) {
  writeFileSync(f, readFileSync(f, 'utf8').replace(/(\bfrom\s*|\bimport\s*)(['"])(\.\/[^'"]+)\.mjs\2/g, '$1$2$3.js$2'));
  renameSync(f, f.replace(/\.mjs$/, '.js'));
}

const files = walk('dist').filter((f) => !f.endsWith('sw.js') && !f.includes('/start-') && !f.includes('/scan/') && !f.endsWith('/report.txt') && !f.endsWith('/bill.txt')).sort(); // iPhones keep their own copy of the start pictures
const hash = createHash('sha256');
for (const f of files) hash.update(f).update(readFileSync(f));
hash.update(readFileSync('dist/sw.js'));
const names = files.map((f) => '/' + relative('dist', f).replaceAll('\\', '/'));
writeFileSync('dist/sw.js', readFileSync('dist/sw.js', 'utf8')
  .replace('__VERSION__', hash.digest('hex').slice(0, 12)).replace('__FILES__', JSON.stringify(names)));
// The same files again inside the Frappe app, for people who install it on their own site.
const inFrappe = '../mii/phone_app';
rmSync(inFrappe, { recursive: true, force: true });
cpSync('dist', inFrappe, { recursive: true });
writeFileSync(join(inFrappe, 'opener.html'), '<!doctype html>\n<meta charset="utf-8">\n<meta name="viewport" content="width=device-width">\n<title>Mii POS</title>\n' + readFileSync('site/opener.html', 'utf8'));
// The management app at /manage. It is only in the Frappe app, which checks who may open it (mii/pages.py).
const manage = '../mii/manage_app';
rmSync(manage, { recursive: true, force: true });
cpSync('manage/web', manage, { recursive: true });
cpSync('manage/build/compileSync/js/main/productionExecutable/kotlin', join(manage, 'kotlin'), { recursive: true, filter: (f) => !f.endsWith('.map') });
cpSync('web/mii.css', join(manage, 'mii.css'));
cpSync('web/mii-moss-192.png', join(manage, 'icon.png'));
// The landing page's pictures. They are not in FILES, because the app does not need them offline.
for (const f of readdirSync('site').filter((f) => f.endsWith('.png'))) cpSync(join('site', f), join('dist/pos', f));
const { version } = JSON.parse(readFileSync('package.json', 'utf8'));
if (!readFileSync('site/index.html', 'utf8').includes(`Version ${version}<`)) throw new Error(`The landing page's footer should say Version ${version}`);
console.log(names.length + ' files in dist/');
