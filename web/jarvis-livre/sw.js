/* Jarvis Livre service worker.
   1. Keeps the app's own files so it opens without internet (the model itself is kept by wllama).
   2. Adds the two headers that let the browser use several processor threads (cross-origin isolation),
      which GitHub Pages cannot send by itself. */
const CACHE = "jarvis-livre-v2";
const ARQUIVOS = ["./", "./index.html", "./app.js", "./ferramentas.js", "./manifest.webmanifest", "./icone-192.png", "./icone-512.png", "./wllama/index.js", "./wllama/wllama.wasm"];

self.addEventListener("install", ev => {
  self.skipWaiting();
  ev.waitUntil(caches.open(CACHE).then(c => c.addAll(ARQUIVOS)).catch(() => {}));
});
self.addEventListener("activate", ev => {
  ev.waitUntil((async () => {
    for (const k of await caches.keys()) if (k !== CACHE && k.startsWith("jarvis-livre-")) await caches.delete(k);
    await self.clients.claim();
  })());
});
function isolar(r){
  if (!r || r.status === 0 || r.type === "opaque") return r;
  const h = new Headers(r.headers);
  h.set("Cross-Origin-Embedder-Policy", "require-corp");
  h.set("Cross-Origin-Opener-Policy", "same-origin");
  h.set("Cross-Origin-Resource-Policy", "same-origin");
  return new Response(r.body, {status:r.status, statusText:r.statusText, headers:h});
}
self.addEventListener("fetch", ev => {
  const req = ev.request;
  if (req.method !== "GET" || new URL(req.url).origin !== self.location.origin) return; // model downloads go straight to the network
  ev.respondWith((async () => {
    const cache = await caches.open(CACHE);
    try {
      const r = await fetch(req);
      if (r.ok) cache.put(req, r.clone()).catch(() => {});
      return isolar(r);
    } catch (e) {
      const r = await cache.match(req, {ignoreSearch:true}) || (req.mode === "navigate" ? await cache.match("./index.html") : null);
      return r ? isolar(r) : Response.error();
    }
  })());
});

/* Timer notice: tapping it brings the Jarvis back. */
self.addEventListener("notificationclick", ev => {
  ev.notification.close();
  ev.waitUntil((async () => {
    const abertos = await self.clients.matchAll({type:"window", includeUncontrolled:true});
    if (abertos.length) return abertos[0].focus();
    return self.clients.openWindow("./");
  })());
});
