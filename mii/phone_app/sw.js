// Keeps the whole app on the phone. VERSION and FILES are filled in by scripts/build.mjs.
const VERSION = '1f08820b886d';
const FILES = ["/pos/app.txt","/pos/db-worker.js","/pos/kotlin/kotlin-kotlin-stdlib.js","/pos/kotlin/kotlin_org_jetbrains_kotlin_kotlin_dom_api_compat.js","/pos/kotlin/mii.js","/pos/manifest.json","/pos/mii-moss-192.png","/pos/mii-moss-512.png","/pos/mii-moss.webp","/pos/mii.css","/pos/sqlite/sqlite3.js","/pos/sqlite/sqlite3.wasm"];

self.addEventListener('install', (event) => {
  event.waitUntil((async () => {
    const cache = await caches.open('mii-' + VERSION);
    await Promise.all(FILES.map(async (file) => {
      const response = await fetch(file, { cache: 'reload' });
      if (!response.ok) throw new Error(file + ' ' + response.status);
      await cache.put(file, response);
    }));
    await self.skipWaiting();
  })());
});

self.addEventListener('activate', (event) => {
  event.waitUntil((async () => {
    for (const key of await caches.keys()) if (key.startsWith('mii-') && key !== 'mii-' + VERSION) await caches.delete(key);
    await self.clients.claim();
  })());
});

// A forced reload leaves the page without this worker; the opener page asks for it back.
self.addEventListener('message', (event) => {
  if (event.data === 'claim') event.waitUntil(self.clients.claim());
});

self.addEventListener('fetch', (event) => {
  if (event.request.method !== 'GET') return;
  event.respondWith((async () => {
    const cache = await caches.open('mii-' + VERSION);
    // The server cannot serve .html files here, so the page is stored as text and sent as HTML by this worker.
    if (event.request.mode === 'navigate' && new URL(event.request.url).pathname === '/pos') {
      const page = await cache.match('/pos/app.txt');
      if (page) return new Response(page.body, { headers: { 'content-type': 'text/html; charset=utf-8' } });
    }
    const kept = await cache.match(event.request, { ignoreSearch: true });
    if (kept || !new URL(event.request.url).pathname.startsWith('/pos/scan/')) return kept ?? fetch(event.request);
    // The barcode reader is kept from its first use on, also by later versions of the app.
    const scan = await caches.open('scan'), reader = await scan.match(event.request);
    if (reader) return reader;
    const response = await fetch(event.request);
    if (response.ok) await scan.put(event.request, response.clone());
    return response;
  })());
});
