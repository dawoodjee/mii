// Serves dist/ at http://localhost:4173/mii/app the way the Frappe server does: site/opener.html is the page at
// /mii/app, and .html addresses do not work.
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { extname, join, normalize } from 'node:path';

const types = { '.js': 'application/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.json': 'application/json', '.png': 'image/png' };
createServer(async (req, res) => {
  const path = normalize(decodeURIComponent(new URL(req.url, 'http://x').pathname));
  const file = path === '/mii/app' ? 'site/opener.html' : path.startsWith('/mii/') && !path.endsWith('.html') ? join('dist', path.slice(5)) : '';
  try {
    const body = await readFile(file);
    res.writeHead(200, { 'content-type': file === 'site/opener.html' ? 'text/html; charset=utf-8' : types[extname(file)] ?? 'application/octet-stream', 'x-content-type-options': 'nosniff' });
    res.end(body);
  } catch {
    res.writeHead(404).end();
  }
}).listen(4173, () => console.log('http://localhost:4173/mii/app'));
