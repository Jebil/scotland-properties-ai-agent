const CACHE_NAME = 'scotland-properties-shell-v14';
const SHELL_ASSETS = [
  '/',
  '/index.html',
  '/vendor/tailwind.min.css?v=4',
  '/vendor/alpine.min.js',
  '/css/ui-polish.css?v=4',
  '/css/dark-mode.css?v=4',
  '/css/card-carousel.css?v=1',
  '/js/state.js?v=10',
  '/js/api.js?v=10',
  '/js/map.js?v=10',
  '/js/workflow.js?v=10',
  '/js/chat.js?v=10',
  '/js/app.js?v=10',
  '/manifest.json',
  '/img/icon.svg',
  '/img/icon-192.png',
  '/img/icon-512.png'
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE_NAME).then((cache) => cache.addAll(SHELL_ASSETS)).catch(() => {})
  );
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys().then((keys) =>
      Promise.all(keys.filter((k) => k !== CACHE_NAME).map((k) => caches.delete(k)))
    )
  );
  self.clients.claim();
});

self.addEventListener('fetch', (event) => {
  const req = event.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  if (url.pathname.startsWith('/api/') || url.pathname.startsWith('/property-media/')) {
    event.respondWith(fetch(req));
    return;
  }
  event.respondWith(
    fetch(req)
      .then((res) => {
        const cacheControl = (res.headers.get('Cache-Control') || '').toLowerCase();
        if (res.ok && !res.redirected && res.type === 'basic'
            && url.origin === self.location.origin
            && !cacheControl.includes('no-store')) {
          const copy = res.clone();
          caches.open(CACHE_NAME).then((c) => c.put(req, copy)).catch(() => {});
        }
        return res;
      })
      .catch(() => caches.match(req).then((cached) => cached || new Response('Offline', { status: 503 })))
  );
});
