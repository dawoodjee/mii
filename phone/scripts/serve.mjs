// Serves dist/ at http://localhost:4173 the way the Frappe server does: site/index.html is the page at
// the top, site/opener.html is the page at /pos, and .html addresses do not work.
// With MII_SERVER=http://localhost:8000 it passes /api on to a Frappe site there called test.localhost (see README.md at the top).
// Without it, it answers /api itself, from memory (stand-in.mjs).
import { createServer, request } from 'node:http';
import { readFile } from 'node:fs/promises';
import { extname, join, normalize } from 'node:path';
import { standIn } from './stand-in.mjs';

const server = process.env.MII_SERVER ?? 'stand-in';
const types = { '.js': 'application/javascript', '.css': 'text/css', '.wasm': 'application/wasm', '.json': 'application/json', '.png': 'image/png' };
createServer(async (req, res) => {
  if (req.url.startsWith('/api/') && server === 'stand-in') return standIn(req, res);
  if (req.url.startsWith('/api/') && server) {
    const headers = { ...req.headers, host: 'test.localhost' };
    const onward = request(server + req.url, { method: req.method, headers }, (r) => { res.writeHead(r.statusCode, r.headers); r.pipe(res); });
    onward.on('error', () => res.writeHead(502).end());
    return req.pipe(onward);
  }
  if (req.url === '/files/mii-pos.apk' && server === 'stand-in') return res.writeHead(200, { 'content-type': 'application/vnd.android.package-archive' }).end('not an app');
  const path = normalize(decodeURIComponent(new URL(req.url, 'http://x').pathname));
  const file = path === '/' ? 'site/index.html' : path === '/pos' ? 'site/opener.html' : path === '/privacy' || path === '/support' || path === '/terms' ? `site${path}.html` : /^\/r\/[a-z0-9]+$/.test(path) ? 'dist/pos/report.txt' : /^\/b\/[a-z0-9]+$/.test(path) ? 'dist/pos/bill.txt' : path.startsWith('/r/files/') ? join('dist/pos', path.slice(9)) : path.endsWith('.html') ? '' : join('dist', path);
  try {
    let body = await readFile(file);
    if (file.startsWith('site/') && path !== '/pos') body = '<!doctype html><meta name="viewport" content="width=device-width">' + body;
    if (file.endsWith('.txt')) res.setHeader('content-security-policy', "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'"); // as in mii/pages.py
    res.writeHead(200, { 'content-type': file.startsWith('site/') ? 'text/html; charset=utf-8' : file.endsWith('.txt') ? 'text/html' : types[extname(file)] ?? 'application/octet-stream', 'x-content-type-options': 'nosniff' });
    res.end(body);
  } catch {
    res.writeHead(404).end();
  }
}).listen(4173, () => console.log('http://localhost:4173/pos'));
