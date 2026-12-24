// Runs SQLite in a worker and keeps the database in the browser's private file storage (OPFS).
import { t as sqlite3InitModule } from './sqlite/sqlite3.js';

const ready = (async () => {
  const sqlite3 = await sqlite3InitModule();
  const pool = await sqlite3.installOpfsSAHPoolVfs({ name: 'mii', directory: '.mii-pos' });
  const db = new pool.OpfsSAHPoolDb('/mii.db');
  // A power cut must not lose a sale that was shown as paid.
  db.exec('PRAGMA journal_mode = TRUNCATE; PRAGMA synchronous = FULL;');
  return db;
})();

onmessage = async ({ data: { id, statements } }) => {
  try {
    const db = await ready;
    const rows = db.transaction(() =>
      statements.map(([sql, bind]) => db.exec({ sql, bind: bind.length ? bind : undefined, rowMode: 'array', returnValue: 'resultRows' })));
    postMessage({ id, rows });
  } catch (error) {
    postMessage({ id, error: String(error?.message ?? error) });
  }
};
