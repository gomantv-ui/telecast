// TeleCast – detecta peticiones de vídeo (HLS, DASH, MP4…) de cada pestaña
// y guarda la URL junto con las cabeceras que usó Chrome (Referer, Cookie…)
// para que la tele pueda pedir el mismo vídeo.

const MEDIA_EXT = /\.(m3u8|mpd|mp4|webm|mkv|m4v|mov)(\?|#|$)/i;
const SKIP_EXT = /\.(ts|m4s|m4a|aac|mp3|vtt|srt|key|jpe?g|png|webp|gif|svg|ico|js|css|json|html?|woff2?)(\?|#|$)/i;
const CT_MEDIA = /(mpegurl|dash\+xml|^video\/)/i;
const KEEP = ["referer", "origin", "user-agent", "cookie", "authorization"];
const MAX_PER_TAB = 40;

const pending = new Map();
let chain = Promise.resolve();

function guessType(url, ct) {
  if (/\.m3u8(\?|#|$)/i.test(url) || /mpegurl/i.test(ct)) return "hls";
  if (/\.mpd(\?|#|$)/i.test(url) || /dash\+xml/i.test(ct)) return "dash";
  return "file";
}

chrome.webRequest.onBeforeSendHeaders.addListener(
  (d) => {
    if (d.tabId < 0 || SKIP_EXT.test(d.url) || d.url.startsWith("blob:")) return;
    const headers = {};
    for (const h of d.requestHeaders || []) {
      const n = h.name.toLowerCase();
      if (KEEP.includes(n) || n.startsWith("x-")) headers[h.name] = h.value;
    }
    pending.set(d.requestId, headers);
    if (pending.size > 800) pending.delete(pending.keys().next().value);
  },
  { urls: ["<all_urls>"] },
  ["requestHeaders", "extraHeaders"]
);

chrome.webRequest.onHeadersReceived.addListener(
  (d) => {
    const headers = pending.get(d.requestId) || {};
    pending.delete(d.requestId);
    if (d.tabId < 0 || SKIP_EXT.test(d.url) || d.statusCode >= 400) return;
    const ct = ((d.responseHeaders || []).find((h) => h.name.toLowerCase() === "content-type") || {}).value || "";
    if (/mp2t|audio\//i.test(ct)) return; // trozos .ts / audio suelto
    const byExt = MEDIA_EXT.test(d.url);
    const byCt = CT_MEDIA.test(ct);
    if (!byExt && !byCt && d.type !== "media") return;
    addMedia(d.tabId, {
      url: d.url.split("#")[0],
      type: guessType(d.url, ct),
      headers,
      from: d.initiator || "",
      time: Date.now()
    });
  },
  { urls: ["<all_urls>"] },
  ["responseHeaders", "extraHeaders"]
);

chrome.webRequest.onErrorOccurred.addListener((d) => pending.delete(d.requestId), { urls: ["<all_urls>"] });

function addMedia(tabId, item) {
  chain = chain
    .then(async () => {
      const key = "tab_" + tabId;
      const list = (await chrome.storage.session.get(key))[key] || [];
      if (list.some((x) => x.url === item.url)) return;
      list.push(item);
      while (list.length > MAX_PER_TAB) list.shift();
      await chrome.storage.session.set({ [key]: list });
      chrome.action.setBadgeBackgroundColor({ tabId, color: "#E50914" }).catch(() => {});
      chrome.action.setBadgeText({ tabId, text: String(list.length) }).catch(() => {});
    })
    .catch(() => {});
}

function clearTab(tabId) {
  chain = chain
    .then(async () => {
      await chrome.storage.session.remove("tab_" + tabId);
      chrome.action.setBadgeText({ tabId, text: "" }).catch(() => {});
    })
    .catch(() => {});
}

// Página nueva en la pestaña -> lista nueva
chrome.webNavigation.onCommitted.addListener((d) => {
  if (d.frameId === 0) clearTab(d.tabId);
});
chrome.tabs.onRemoved.addListener((tabId) => clearTab(tabId));
