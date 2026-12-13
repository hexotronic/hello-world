/*
 * VidGrab – Hintergrundskript (Firefox: Hintergrundseite, Chromium: Service Worker).
 * Beobachtet die Netzwerkantworten aller Tabs, erkennt Video-Dateien und
 * Streaming-Manifeste und hält pro Tab eine Liste für das Popup bereit.
 */
'use strict';

const V = globalThis.VidGrab;
const IS_CHROMIUM = !!(globalThis.VidGrabCompat && globalThis.VidGrabCompat.isChromium);

// Ein Service Worker (Chromium) wird nach ~30 s Leerlauf beendet – dann ginge die Liste
// verloren. Deshalb dort jeden Tab in storage.session sichern und beim Start wiederherstellen.
const IS_SERVICE_WORKER = typeof ServiceWorkerGlobalScope !== 'undefined' && globalThis instanceof ServiceWorkerGlobalScope;
const PERSIST = IS_SERVICE_WORKER && !!(browser.storage && browser.storage.session);

const MAX_ITEMS_PER_TAB = 300;
const MAX_ANALYSES_PER_TAB = 40;
const ANALYZE_TIMEOUT_MS = 8000;
const MAX_MANIFEST_CHARS = 2000000;

/** @type {Map<number, TabState>} */
const tabs = new Map();
let settings = Object.assign({}, V.DEFAULT_SETTINGS);
let nextId = 1;

function newTabState(pageUrl) {
  return {
    pageUrl: pageUrl || '',
    pageTitle: '',
    items: new Map(), // normalisierte URL -> Eintrag
    variantOf: new Map(), // Varianten-URL -> Master-URL
    analyses: 0,
    updateTimer: null,
  };
}

function getTab(tabId) {
  let t = tabs.get(tabId);
  if (!t) {
    t = newTabState('');
    tabs.set(tabId, t);
  }
  return t;
}

function resetTab(tabId, pageUrl) {
  const old = tabs.get(tabId);
  if (old && old.updateTimer) clearTimeout(old.updateTimer);
  tabs.set(tabId, newTabState(pageUrl));
  scheduleUpdate(tabId);
}

// ---------------------------------------------------------------- Einstellungen

const settingsLoaded = browser.storage.local.get(V.DEFAULT_SETTINGS).then((s) => {
  settings = Object.assign({}, V.DEFAULT_SETTINGS, s);
  for (const id of tabs.keys()) updateBadge(id);
}).catch(() => {});

browser.storage.onChanged.addListener((changes, area) => {
  if (area !== 'local') return;
  for (const key of Object.keys(changes)) settings[key] = changes[key].newValue;
  for (const id of tabs.keys()) updateBadge(id);
});

// Bis 1.2.x war „höchstens 1080p“ voreingestellt. Beim Update auf den neuen Standard
// („höchste Qualität“) zurücksetzen.
browser.runtime.onInstalled.addListener((details) => {
  if (details.reason !== 'update' || !details.previousVersion) return;
  const [major, minor] = details.previousVersion.split('.').map(Number);
  if (major < 1 || (major === 1 && minor < 3)) {
    browser.storage.local.remove('maxHeight').catch(() => {});
  }
});

// ------------------------------------------------------- Sichern (Service Worker)

const TAB_KEY = 'tab:';
let restored = !PERSIST;

function saveTab(tabId) {
  if (!PERSIST) return;
  const t = tabs.get(tabId);
  if (!t) return;
  browser.storage.session.set({
    [TAB_KEY + tabId]: {
      pageUrl: t.pageUrl,
      pageTitle: t.pageTitle,
      analyses: t.analyses,
      items: [...t.items.values()],
      variantOf: [...t.variantOf.entries()],
    },
  }).catch(() => {});
}

async function restore() {
  const all = await browser.storage.session.get(null).catch(() => ({}));
  for (const [key, saved] of Object.entries(all || {})) {
    if (!key.startsWith(TAB_KEY) || !saved) continue;
    const tabId = Number(key.slice(TAB_KEY.length));
    if (tabs.has(tabId)) continue;
    const t = newTabState(saved.pageUrl);
    t.pageTitle = saved.pageTitle || '';
    t.analyses = saved.analyses || 0;
    t.variantOf = new Map(saved.variantOf || []);
    for (const item of saved.items || []) {
      t.items.set(item.url, item);
      nextId = Math.max(nextId, (item.id || 0) + 1);
    }
    tabs.set(tabId, t);
    // Analysen, die beim Beenden des Workers noch liefen, neu starten
    for (const item of t.items.values()) {
      if (item.analysis && item.analysis.pending) {
        item.analysis = null;
        t.analyses = Math.max(0, t.analyses - 1);
        analyze(tabId, t, item);
      }
    }
  }
}

const ready = PERSIST ? Promise.all([settingsLoaded, restore()]) : Promise.resolve();
// Erst umschalten, wenn *alles* bereit ist: Dieser Callback läuft vor allen wartenden
// Ereignissen (gleiche Mikrotask-Runde), sodass die Reihenfolge der Ereignisse erhalten bleibt.
ready.then(() => {
  restored = true;
});

/** Ereignisse erst verarbeiten, wenn der Zustand wiederhergestellt ist (nur Service Worker). */
function whenReady(fn) {
  return (...args) => (restored ? fn(...args) : ready.then(() => fn(...args)));
}

// ------------------------------------------------------------------- Einträge

function addItem(tabId, data) {
  const url = V.normalizeUrl(data.url);
  if (!url || !data.kind) return;
  const t = getTab(tabId);
  let item = t.items.get(url);
  let changed = false;

  if (!item) {
    if (t.items.size >= MAX_ITEMS_PER_TAB) return;
    const masterUrl = t.variantOf.get(url) || null;
    item = {
      id: nextId++,
      url,
      kind: data.kind,
      ext: data.ext || '',
      mime: data.mime || '',
      size: data.size || null,
      sources: [data.source],
      referer: data.referer || t.pageUrl || '',
      title: V.filenameFromUrl(url),
      firstSeen: Date.now(),
      analysis: null,
      isVariant: !!masterUrl,
      masterUrl,
    };
    t.items.set(url, item);
    changed = true;
    // Bekannte Varianten nicht erneut abrufen – der Master liefert schon alles.
    if ((item.kind === 'hls' || item.kind === 'dash') && !item.isVariant && settings.analyzeManifests) {
      analyze(tabId, t, item);
    }
  } else {
    if (!item.sources.includes(data.source)) {
      item.sources.push(data.source);
      changed = true;
    }
    // Netzwerkdaten sind genauer als DOM-Vermutungen
    if (data.source === 'net' && data.mime && item.mime !== data.mime) {
      item.mime = data.mime;
      if (item.kind !== data.kind && data.kind) item.kind = data.kind;
      changed = true;
      if ((item.kind === 'hls' || item.kind === 'dash') && !item.analysis && settings.analyzeManifests) {
        analyze(tabId, t, item);
      }
    }
    if (data.size && (!item.size || data.size > item.size)) {
      item.size = data.size;
      changed = true;
    }
    if (!item.referer && data.referer) item.referer = data.referer;
  }
  if (changed) scheduleUpdate(tabId);
}

async function analyze(tabId, t, item) {
  if (t.analyses >= MAX_ANALYSES_PER_TAB) return;
  t.analyses++;
  item.analysis = { pending: true };
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), ANALYZE_TIMEOUT_MS);
  try {
    const resp = await fetch(item.url, { credentials: 'include', signal: ctrl.signal });
    if (!resp.ok) throw new Error('HTTP ' + resp.status);
    const text = (await resp.text()).slice(0, MAX_MANIFEST_CHARS);
    const result = item.kind === 'hls' ? V.parseHls(text, resp.url || item.url) : V.parseDash(text);
    item.analysis = result || { failed: true };
    if (result && result.isMaster) {
      const children = result.variants.map((v) => v.url).concat(result.renditions.map((r) => r.url));
      for (const child of children) {
        const key = V.normalizeUrl(child);
        if (!key || key === item.url) continue;
        t.variantOf.set(key, item.url);
        const existing = t.items.get(key);
        if (existing) {
          existing.isVariant = true;
          existing.masterUrl = item.url;
        }
      }
    }
  } catch (e) {
    item.analysis = { failed: true };
  } finally {
    clearTimeout(timer);
  }
  if (tabs.get(tabId) === t) scheduleUpdate(tabId);
}

function snapshot(tabId) {
  const t = tabs.get(tabId);
  if (!t) return { pageUrl: '', pageTitle: '', items: [] };
  return {
    pageUrl: t.pageUrl,
    pageTitle: t.pageTitle,
    items: [...t.items.values()],
  };
}

// ------------------------------------------------------------- Badge & Popup

function scheduleUpdate(tabId) {
  const t = tabs.get(tabId);
  if (!t || t.updateTimer) return;
  t.updateTimer = setTimeout(() => {
    t.updateTimer = null;
    saveTab(tabId);
    updateBadge(tabId);
    browser.runtime.sendMessage({ type: 'media-updated', tabId }).catch(() => {});
  }, 150);
}

function updateBadge(tabId) {
  const t = tabs.get(tabId);
  let count = 0;
  if (t) {
    for (const item of t.items.values()) if (!V.hiddenReason(item, settings)) count++;
  }
  const action = browser.action || browser.browserAction; // MV3 bzw. MV2
  if (!action) return;
  try {
    action.setBadgeText({ tabId, text: count ? String(count) : '' }).catch(() => {});
    if (action.setBadgeBackgroundColor) action.setBadgeBackgroundColor({ tabId, color: '#e65100' }).catch(() => {});
  } catch (e) { /* Tab existiert nicht mehr */ }
}

// --------------------------------------------------------------- Netzwerk

function headerMap(headers) {
  const map = {};
  for (const h of headers || []) map[h.name.toLowerCase()] = h.value || '';
  return map;
}

browser.webRequest.onBeforeRequest.addListener(
  whenReady((details) => {
    if (details.tabId >= 0) resetTab(details.tabId, details.url);
  }),
  { urls: ['<all_urls>'], types: ['main_frame'] }
);

browser.webRequest.onHeadersReceived.addListener(
  whenReady((details) => {
    if (details.tabId < 0) return; // z. B. unsere eigenen Manifest-Abrufe
    if (details.statusCode < 200 || details.statusCode >= 300) return;
    const h = headerMap(details.responseHeaders);
    const c = V.classify(details.url, h['content-type']);
    if (!c) return;
    const isManifest = c.kind === 'hls' || c.kind === 'dash';
    addItem(details.tabId, {
      url: details.url,
      kind: c.kind,
      ext: c.ext,
      mime: c.mime,
      size: isManifest ? null : V.parseSize(h['content-range'], h['content-length'], details.statusCode),
      source: 'net',
      // Firefox: documentUrl; Chromium kennt nur die Herkunft (initiator). Leer = Seitenadresse.
      referer: details.type === 'main_frame' ? ''
        : (details.documentUrl || details.originUrl || (details.frameId === 0 ? '' : details.initiator) || ''),
    });
  }),
  {
    urls: ['<all_urls>'],
    types: IS_CHROMIUM
      ? ['main_frame', 'sub_frame', 'media', 'object', 'xmlhttprequest', 'other']
      : ['main_frame', 'sub_frame', 'media', 'object', 'object_subrequest', 'xmlhttprequest', 'other'],
  },
  ['responseHeaders']
);

// ------------------------------------------------------------------- Tabs

browser.tabs.onRemoved.addListener(whenReady((tabId) => {
  const t = tabs.get(tabId);
  if (t && t.updateTimer) clearTimeout(t.updateTimer);
  tabs.delete(tabId);
  if (PERSIST) browser.storage.session.remove(TAB_KEY + tabId).catch(() => {});
}));

browser.tabs.onUpdated.addListener(whenReady((tabId, changeInfo) => {
  if (changeInfo.title) {
    const t = tabs.get(tabId);
    if (t) {
      t.pageTitle = changeInfo.title;
      scheduleUpdate(tabId);
    }
  }
}));

// -------------------------------------------------------------- Nachrichten

async function downloadM3u(msg) {
  const text = V.buildM3u(msg);
  if (!browser.downloads || !browser.downloads.download) return { ok: false, text };
  // Service Worker kennen kein URL.createObjectURL -> dort eine data:-Adresse
  const useBlob = typeof URL.createObjectURL === 'function';
  const url = useBlob
    ? URL.createObjectURL(new Blob([text], { type: 'audio/x-mpegurl' }))
    : 'data:audio/x-mpegurl;charset=utf-8,' + encodeURIComponent(text);
  try {
    await browser.downloads.download({
      url,
      filename: V.safeFilename(msg.title) + '.m3u',
      conflictAction: 'uniquify',
    });
    return { ok: true };
  } catch (e) {
    return { ok: false, text };
  } finally {
    if (useBlob) setTimeout(() => URL.revokeObjectURL(url), 60000);
  }
}

// ------------------------------------------------------------- YouTube-Seiten

/**
 * YouTube & Co. liefern keine abspielbare Datei – der Seitenlink geht an einen Player, der das
 * Video selbst lädt. YouTube wechselt Videos ohne Neuladen; pro Frame gilt nur der neueste Link.
 */
function addPageItem(tabId, sender, msg) {
  const url = V.youtubeWatchUrl(msg.url);
  if (!url) return;
  const t = getTab(tabId);
  const frameKey = String(sender.frameId || 0);
  for (const [key, item] of t.items) {
    if (item.kind === 'page' && item.frameKey === frameKey && key !== url) t.items.delete(key);
  }
  const title = V.cleanPageTitle(msg.title);
  const existing = t.items.get(url);
  if (existing) {
    if (title && existing.title !== title) {
      existing.title = title;
      scheduleUpdate(tabId);
    }
    return;
  }
  t.items.set(url, {
    id: nextId++,
    url,
    kind: 'page',
    ext: '',
    mime: '',
    size: null,
    sources: ['page'],
    referer: '',
    title: title || 'YouTube-Video',
    firstSeen: Date.now(),
    analysis: null,
    isVariant: false,
    masterUrl: null,
    frameKey,
  });
  scheduleUpdate(tabId);
}

// ------------------------------------------------------- Windows-Helfer (PC)

const NATIVE_HOST = 'vidgrab.player';
let nativeCache = { at: 0, value: null };

/** Ist der Windows-Helfer installiert? (Ergebnis 30 s zwischengespeichert) */
async function nativePing(force) {
  if (!browser.runtime.sendNativeMessage) return { ok: false, reason: 'unsupported' };
  if (!force && nativeCache.value && Date.now() - nativeCache.at < 30000) return nativeCache.value;
  let value;
  try {
    const res = await browser.runtime.sendNativeMessage(NATIVE_HOST, { action: 'ping' });
    value = res && res.ok ? { ok: true, version: res.version || '', players: res.players || {} } : { ok: false, reason: 'answer' };
  } catch (e) {
    value = { ok: false, reason: 'missing' };
  }
  nativeCache = { at: Date.now(), value };
  return value;
}

/** Lässt den Windows-Helfer VLC/mpv/… mit der Adresse starten. */
async function nativePlay(msg) {
  if (typeof msg.url !== 'string' || !V.normalizeUrl(msg.url)) return { ok: false, error: 'Ungültige Adresse' };
  const isPage = msg.kind === 'page';
  const payload = {
    action: 'play',
    player: settings.desktopPlayer || 'vlc',
    // Eigenes Programm: Pfad nötig; FluxPlayer: optional (sonst sucht der Helfer selbst)
    playerPath: ['custom', 'fluxplayer'].includes(settings.desktopPlayer) ? String(settings.desktopPlayerPath || '') : '',
    url: msg.url,
    kind: String(msg.kind || 'video'),
    title: String(msg.title || '').replace(/[\u0000-\u001f"]/g, ' ').slice(0, 200),
    // Bei YouTube-Links lädt der Player selbst – dort keine fremden Header mitschicken
    referer: isPage ? '' : String(msg.referer || ''),
    userAgent: isPage ? '' : String(msg.userAgent || ''),
    // Bildverbesserung – der Helfer übersetzt das in Optionen für VLC bzw. mpv
    enhance: {
      superResolution: !!settings.rtxSuperResolution,
      hdr: !!settings.rtxHdr,
      smoothMotion: !!settings.smoothMotion,
    },
  };
  try {
    const res = await browser.runtime.sendNativeMessage(NATIVE_HOST, payload);
    return res && typeof res === 'object' ? res : { ok: false, error: 'Keine Antwort vom Windows-Helfer' };
  } catch (e) {
    nativeCache = { at: 0, value: null };
    return { ok: false, error: 'Windows-Helfer nicht gefunden – bitte installieren.' };
  }
}

/** Startet den Player über den Haupt-Frame des Tabs (Videos in iframes). */
async function openInTop(sender, msg) {
  if (!sender.tab || typeof msg.url !== 'string') return false;
  const t = tabs.get(sender.tab.id);
  const target = V.launchTarget(msg.kind, settings);
  const intent = V.buildIntentUrl(msg.url, {
    pkg: target.pkg,
    mime: target.mime,
    title: (t && t.pageTitle) || sender.tab.title || '',
  });
  if (!intent) return false;
  await browser.tabs.sendMessage(sender.tab.id, { type: 'vidgrab-open', url: intent }, { frameId: 0 });
  return true;
}

VidGrabCompat.addMessageListener(whenReady((msg, sender) => {
  if (!msg || typeof msg.type !== 'string') return undefined;
  switch (msg.type) {
    case 'dom-media': {
      if (!sender.tab || sender.tab.id < 0 || !Array.isArray(msg.items)) return undefined;
      const tabId = sender.tab.id;
      if (msg.pageTitle && sender.frameId === 0) getTab(tabId).pageTitle = String(msg.pageTitle);
      for (const m of msg.items.slice(0, 100)) {
        const c = m && typeof m.url === 'string' ? V.classifyDom(m.url, m.tag) : null;
        if (!c) continue;
        addItem(tabId, { url: m.url, kind: c.kind, ext: c.ext, mime: c.mime, source: 'dom', referer: sender.url || '' });
      }
      return undefined;
    }
    case 'page-media':
      if (sender.tab && sender.tab.id >= 0 && typeof msg.url === 'string') addPageItem(sender.tab.id, sender, msg);
      return undefined;
    case 'native-ping':
      return nativePing(!!msg.force);
    case 'native-play':
      return nativePlay(msg);
    case 'get-media':
      return Promise.resolve(snapshot(msg.tabId));
    case 'clear': {
      const old = tabs.get(msg.tabId) || {};
      resetTab(msg.tabId, old.pageUrl || '');
      getTab(msg.tabId).pageTitle = old.pageTitle || '';
      return Promise.resolve(true);
    }
    case 'download-m3u':
      return downloadM3u(msg);
    case 'best-media': {
      // Knopf am Video: bester Stream des Tabs (wenn das Video selbst nur blob: abspielt)
      const t = sender.tab ? tabs.get(sender.tab.id) : null;
      if (!t) return Promise.resolve({ item: null, pageTitle: '' });
      return Promise.resolve({ item: V.pickBest([...t.items.values()], settings), pageTitle: t.pageTitle });
    }
    case 'open-in-top':
      return openInTop(sender, msg);
    case 'open-list':
      if (!sender.tab) return undefined;
      return browser.tabs
        .create({ url: browser.runtime.getURL('src/popup/popup.html') + '?tabId=' + sender.tab.id })
        .then(() => true);
    default:
      return undefined;
  }
}));
