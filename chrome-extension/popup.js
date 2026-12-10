// TeleCast – ventana de la extensión: lista de vídeos detectados + mando a distancia de la tele
const PORT = 8765;
const $ = (id) => document.getElementById(id);

let host = "";
let tab = null;
let lastStatus = null;
let dragging = false;
let pollTimer = null;

// ------------------------------------------------------------------ conexión con la tele

async function api(path, body) {
  if (!host) throw new Error("Falta la IP de la tele");
  const opts = { signal: AbortSignal.timeout(4000) };
  if (body !== undefined) {
    opts.method = "POST";
    opts.headers = { "Content-Type": "text/plain" }; // evita la petición previa CORS
    opts.body = JSON.stringify(body);
  }
  const r = await fetch(`http://${host}:${PORT}${path}`, opts);
  const j = await r.json().catch(() => ({}));
  if (!r.ok) throw new Error(j.error || `HTTP ${r.status}`);
  return j;
}

const cmd = (action, value) => api("/cmd", { action, value }).catch((e) => toast(e.message));

function setTvState(ok, text) {
  const el = $("tvState");
  el.textContent = text;
  el.className = "pill " + (ok ? "on" : "off");
}

// ------------------------------------------------------------------ utilidades

function toast(msg, ms = 2500) {
  const t = $("toast");
  t.textContent = msg;
  t.hidden = false;
  clearTimeout(toast._t);
  toast._t = setTimeout(() => (t.hidden = true), ms);
}

function fmt(ms) {
  if (!ms || ms < 0) return "0:00";
  const s = Math.floor(ms / 1000), h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), x = s % 60;
  const p = (n) => String(n).padStart(2, "0");
  return h ? `${h}:${p(m)}:${p(x)}` : `${m}:${p(x)}`;
}

function shortName(url) {
  try {
    const u = new URL(url);
    const last = u.pathname.split("/").filter(Boolean).pop() || u.hostname;
    return { name: decodeURIComponent(last).slice(0, 60), host: u.hostname };
  } catch {
    return { name: url.slice(0, 60), host: "" };
  }
}

// ------------------------------------------------------------------ vídeos de la pestaña

// Se ejecuta DENTRO de la página (y de sus iframes)
function probeVideos() {
  return [...document.querySelectorAll("video")].map((v) => ({
    src: v.currentSrc || v.src || "",
    t: v.currentTime || 0,
    d: isFinite(v.duration) ? v.duration : 0,
    playing: !v.paused && !v.ended,
    area: (v.clientWidth || 0) * (v.clientHeight || 0),
    page: location.href
  }));
}
function pauseVideos() {
  document.querySelectorAll("video").forEach((v) => { try { v.pause(); } catch (e) {} });
}

async function runInFrames(func) {
  try {
    const res = await chrome.scripting.executeScript({ target: { tabId: tab.id, allFrames: true }, func });
    return res.flatMap((r) => r.result || []);
  } catch {
    return [];
  }
}

async function getPageVideos() {
  const vids = await runInFrames(probeVideos);
  // El vídeo "principal": el que suena o, si no, el más grande
  vids.sort((a, b) => (b.playing - a.playing) || (b.area - a.area));
  return vids;
}

async function loadList() {
  const key = "tab_" + tab.id;
  const detected = (await chrome.storage.session.get(key))[key] || [];
  const vids = await getPageVideos();

  // Vídeos <video src="https://..."> directos (no blob:) que no hayan salido en la red
  const direct = vids
    .filter((v) => /^https?:/i.test(v.src) && !detected.some((d) => d.url === v.src))
    .map((v) => ({ url: v.src, type: "direct", headers: { Referer: v.page }, from: v.page }));

  const items = [...detected, ...direct];
  const list = $("list");
  list.innerHTML = "";
  $("emptyHint").hidden = items.length > 0;

  // Recomendado: el primer HLS/DASH (suele ser la lista maestra con todas las calidades)
  const bestIdx = Math.max(0, items.findIndex((i) => i.type === "hls" || i.type === "dash"));

  items.forEach((item, idx) => {
    const { name, host: h } = shortName(item.url);
    const li = document.createElement("li");
    if (idx === bestIdx) li.className = "best";
    const label = { hls: "HLS", dash: "DASH", file: "MP4", direct: "VIDEO" }[item.type] || item.type;
    li.innerHTML = `<span class="tag ${item.type}">${label}</span>
      <div class="info"><div class="name"></div><div class="sub"></div></div>
      <button class="primary">▶ Tele</button>`;
    li.querySelector(".name").textContent = (idx === bestIdx ? "⭐ " : "") + name;
    li.querySelector(".sub").textContent = h;
    li.title = item.url;
    li.querySelector("button").onclick = () => sendToTv(item, vids[0]);
    list.appendChild(li);
  });
}

async function sendToTv(item, mainVideo) {
  if (!host) {
    $("settings").hidden = false;
    return toast("Primero pon la IP de la tele");
  }
  const opts = await chrome.storage.local.get({ optResume: true, optPause: true });
  const headers = { ...(item.headers || {}) };
  const hasHeader = (n) => Object.keys(headers).some((k) => k.toLowerCase() === n);
  if (!hasHeader("user-agent")) headers["User-Agent"] = navigator.userAgent;
  if (!hasHeader("referer") && item.from) headers["Referer"] = item.from.endsWith("/") ? item.from : item.from + "/";

  const body = {
    url: item.url,
    title: tab.title || "Vídeo",
    type: item.type === "direct" ? "" : item.type,
    headers,
    position: opts.optResume && mainVideo ? mainVideo.t : 0
  };
  try {
    await api("/play", body);
    toast("Enviado a la tele ✔");
    if (opts.optPause) runInFrames(pauseVideos);
    startPolling();
  } catch (e) {
    toast("No llego a la tele: " + e.message, 4000);
  }
}

// ------------------------------------------------------------------ mando a distancia

function fillSelect(sel, data) {
  if (!data) return;
  const sig = JSON.stringify(data.options);
  if (sel.dataset.sig !== sig) {
    sel.innerHTML = "";
    for (const o of data.options) {
      const opt = document.createElement("option");
      opt.value = o.id;
      opt.textContent = o.label;
      sel.appendChild(opt);
    }
    sel.dataset.sig = sig;
  }
  if (document.activeElement !== sel) sel.value = data.current;
  sel.disabled = data.options.length <= 1;
}

function renderStatus(s) {
  lastStatus = s;
  const active = s.state && s.state !== "idle";
  $("remote").hidden = !active;
  setTvState(true, active ? { playing: "▶ reproduciendo", paused: "⏸ en pausa", buffering: "cargando…", ended: "terminado", error: "error" }[s.state] || s.state : "conectada");
  if (!active) return;

  $("nowTitle").textContent = s.title || "";
  const dur = s.duration || 0;
  if (!dragging) {
    $("seek").value = dur ? Math.round((s.position / dur) * 1000) : 0;
    $("tPos").textContent = fmt(s.position);
  }
  $("seek").disabled = !dur || s.live;
  $("tDur").textContent = s.live ? "EN DIRECTO" : fmt(dur);
  $("playpause").textContent = s.state === "playing" ? "⏸" : "▶";

  fillSelect($("selQuality"), s.quality);
  fillSelect($("selAudio"), s.audio);
  fillSelect($("selSubs"), s.subs);
  if (document.activeElement !== $("selSpeed")) $("selSpeed").value = String(s.speed);
  if (document.activeElement !== $("selResize")) $("selResize").value = s.resize;

  $("tvError").hidden = !s.error;
  $("tvError").textContent = s.error || "";
}

async function poll() {
  try {
    renderStatus(await api("/status"));
  } catch {
    $("remote").hidden = true;
    setTvState(false, host ? "tele no conectada" : "sin configurar");
  }
}

function startPolling() {
  clearInterval(pollTimer);
  poll();
  pollTimer = setInterval(poll, 1000);
}

// ------------------------------------------------------------------ arranque

async function init() {
  [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
  const st = await chrome.storage.local.get({ host: "", optResume: true, optPause: true });
  host = st.host;
  $("host").value = host;
  $("optResume").checked = st.optResume;
  $("optPause").checked = st.optPause;
  if (!host) $("settings").hidden = false;

  $("gear").onclick = () => ($("settings").hidden = !$("settings").hidden);
  $("save").onclick = async () => {
    host = $("host").value.trim().replace(/^https?:\/\//, "").replace(/[:/].*$/, "");
    $("host").value = host;
    await chrome.storage.local.set({ host });
    toast("Guardado");
    startPolling();
  };
  $("test").onclick = async () => {
    host = $("host").value.trim().replace(/^https?:\/\//, "").replace(/[:/].*$/, "");
    try {
      const i = await api("/info");
      toast(`Conectado con ${i.device || "la tele"} ✔`);
    } catch (e) {
      toast("No responde. ¿Está abierta la app TeleCast en la tele y en la misma WiFi?", 4500);
    }
  };
  $("optResume").onchange = (e) => chrome.storage.local.set({ optResume: e.target.checked });
  $("optPause").onchange = (e) => chrome.storage.local.set({ optPause: e.target.checked });

  document.querySelectorAll("[data-rel]").forEach((b) => (b.onclick = () => cmd("seekRel", Number(b.dataset.rel))));
  $("playpause").onclick = () => cmd("toggle");
  $("stop").onclick = () => cmd("stop");
  document.querySelectorAll("select[data-action]").forEach((sel) => {
    sel.onchange = () => { cmd(sel.dataset.action, sel.value); sel.blur(); };
  });

  const seek = $("seek");
  seek.oninput = () => {
    dragging = true;
    if (lastStatus) $("tPos").textContent = fmt((seek.value / 1000) * lastStatus.duration);
  };
  seek.onchange = () => {
    if (lastStatus && lastStatus.duration) cmd("seek", Math.round((seek.value / 1000) * lastStatus.duration));
    setTimeout(() => (dragging = false), 800);
  };

  $("manualSend").onclick = () => {
    const url = $("manualUrl").value.trim();
    if (!/^https?:\/\//i.test(url)) return toast("Pega un enlace que empiece por http");
    const type = /\.m3u8/i.test(url) ? "hls" : /\.mpd/i.test(url) ? "dash" : "file";
    sendToTv({ url, type, headers: {}, from: "" }, null);
  };

  await loadList();
  startPolling();
}

init();
