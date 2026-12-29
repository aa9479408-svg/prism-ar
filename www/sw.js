const CACHE_NAME = 'esmail-ar-v6-8-ota-shell';
const ASSETS = ['./', './index.html', './game.html', './manifest.json', './icon-192.png', './icon-512.png'];

self.addEventListener('install', e => {
  e.waitUntil(caches.open(CACHE_NAME).then(c => c.addAll(ASSETS)).catch(() => {}));
  self.skipWaiting();
});

self.addEventListener('activate', e => {
  e.waitUntil(
    caches.keys().then(ks => Promise.all(ks.filter(k => k !== CACHE_NAME).map(k => caches.delete(k))))
  );
  self.clients.claim();
});

self.addEventListener('fetch', e => {
  try {
    const url = new URL(e.request.url);
    if (url.origin !== self.location.origin) return; // Never intercept GitHub OTA / external requests
  } catch { return; }
  e.respondWith(caches.match(e.request).then(r => r || fetch(e.request)));
});
