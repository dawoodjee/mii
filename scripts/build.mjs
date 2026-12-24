// Collects the compiled Kotlin, the page files and SQLite into dist/, ready to upload as plain files.
import { createHash } from 'node:crypto';
import { cpSync, mkdirSync, readdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { join, relative } from 'node:path';

const kotlin = 'build/compileSync/js/main/productionExecutable/kotlin';
const sqlite = 'node_modules/@sqlite.org/sqlite-wasm/dist';
rmSync('dist', { recursive: true, force: true });
mkdirSync('dist/sqlite', { recursive: true });
cpSync('web', 'dist', { recursive: true });
cpSync(kotlin, 'dist/kotlin', { recursive: true, filter: (f) => !f.endsWith('.map') });
cpSync(join(sqlite, 'sqlite3.wasm'), 'dist/sqlite/sqlite3.wasm');
cpSync(join(sqlite, readdirSync(sqlite).find((f) => f.startsWith('sqlite3-bundler-friendly'))), 'dist/sqlite/sqlite3.mjs');

const walk = (dir) => readdirSync(dir, { withFileTypes: true }).flatMap((e) => (e.isDirectory() ? walk(join(dir, e.name)) : [join(dir, e.name)]));
// Many web servers send .mjs with the wrong type, and browsers then refuse to run it.
for (const f of walk('dist').filter((f) => f.endsWith('.mjs'))) {
  writeFileSync(f, readFileSync(f, 'utf8').replace(/(\bfrom\s*|\bimport\s*)(['"])(\.\/[^'"]+)\.mjs\2/g, '$1$2$3.js$2'));
  renameSync(f, f.replace(/\.mjs$/, '.js'));
}

const files = walk('dist').filter((f) => !f.endsWith('sw.js')).sort();
const hash = createHash('sha256');
for (const f of files) hash.update(f).update(readFileSync(f));
hash.update(readFileSync('dist/sw.js'));
const names = files.map((f) => relative('dist', f).replaceAll('\\', '/'));
writeFileSync('dist/sw.js', readFileSync('dist/sw.js', 'utf8')
  .replace('__VERSION__', hash.digest('hex').slice(0, 12)).replace('__FILES__', JSON.stringify(names)));
console.log(names.length + ' files in dist/');
