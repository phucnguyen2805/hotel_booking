const CACHE = "hotel-booking-v10";
const SHELL = ["/css/style.css", "/js/ui.js", "/js/auth.js"];
// Chỉ cache tài nguyên tĩnh. Không cache response API (lịch sử đặt phòng, dữ liệu quản trị...)
// để dữ liệu cá nhân không nằm lại trong Cache Storage của trình duyệt.
const STATIC = /\.(html|css|js|png|jpg|jpeg|webp|gif|svg|ico|json)$/i;

self.addEventListener("install", event => {
  event.waitUntil(caches.open(CACHE).then(cache => cache.addAll(SHELL)).then(() => self.skipWaiting()));
});

self.addEventListener("activate", event => {
  event.waitUntil(
    caches.keys().then(keys => Promise.all(keys.filter(k => k !== CACHE).map(k => caches.delete(k))))
      .then(() => self.clients.claim())
  );
});

self.addEventListener("fetch", event => {
  if (event.request.method !== "GET") return;
  const url = new URL(event.request.url);
  if (url.origin !== self.location.origin || !(url.pathname === "/" || STATIC.test(url.pathname))) return;
  event.respondWith(
    fetch(event.request).then(response => {
      const copy = response.clone();
      caches.open(CACHE).then(cache => cache.put(event.request, copy)).catch(() => {});
      return response;
    }).catch(() => caches.match(event.request))
  );
});
