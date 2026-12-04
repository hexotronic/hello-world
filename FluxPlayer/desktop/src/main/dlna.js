'use strict';
// Medienserver im Heimnetz (DLNA/UPnP): Fritz!Box, NAS, Windows-Medienfreigabe, Jellyfin, Plex, Kodi, MiniDLNA …
// Suche per SSDP (UDP 1900), Gerätebeschreibung per HTTP, Ordner per ContentDirectory „Browse“ (SOAP).
// Ohne Fremdbibliotheken; ein kleiner XML-Leser reicht für Gerätebeschreibung, SOAP-Antwort und DIDL-Lite.
const dgram = require('dgram');
const http = require('http');
const https = require('https');
const os = require('os');

const SSDP_ADDR = '239.255.255.250';
const SSDP_PORT = 1900;
const MEDIA_SERVER = 'urn:schemas-upnp-org:device:MediaServer:1';
const CONTENT_DIRECTORY = 'urn:schemas-upnp-org:service:ContentDirectory:1';
const MAX_BODY = 8 * 1024 * 1024;

// ------------------------------------------------------------------ XML
const ENTITIES = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'" };

function decodeEntities(s) {
  if (s.indexOf('&') < 0) return s;
  return s.replace(/&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);/g, (m, e) => {
    if (e[0] === '#') {
      const n = e[1] === 'x' || e[1] === 'X' ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10);
      try { return Number.isFinite(n) ? String.fromCodePoint(n) : m; } catch (_) { return m; }
    }
    return Object.prototype.hasOwnProperty.call(ENTITIES, e) ? ENTITIES[e] : m;
  });
}

/** Lokaler Name ohne Namensraum-Präfix („dc:title“ → „title“) */
function local(name) { const i = name.indexOf(':'); return i >= 0 ? name.slice(i + 1) : name; }

/**
 * Einfacher, fehlertoleranter XML-Leser: liefert {name, attrs, children, text} (Namen ohne Präfix).
 * Kommentare, Verarbeitungsanweisungen, DOCTYPE und CDATA werden verstanden; kaputte Stellen überspringt er.
 */
function parseXml(src) {
  const s = String(src || '');
  const root = { name: '#root', attrs: {}, children: [], text: '' };
  const stack = [root];
  let i = 0;
  const top = () => stack[stack.length - 1];
  while (i < s.length) {
    const lt = s.indexOf('<', i);
    if (lt < 0) { top().text += decodeEntities(s.slice(i)); break; }
    if (lt > i) top().text += decodeEntities(s.slice(i, lt));
    if (s.startsWith('<!--', lt)) { const e = s.indexOf('-->', lt + 4); i = e < 0 ? s.length : e + 3; continue; }
    if (s.startsWith('<![CDATA[', lt)) { const e = s.indexOf(']]>', lt + 9); top().text += s.slice(lt + 9, e < 0 ? s.length : e); i = e < 0 ? s.length : e + 3; continue; }
    if (s[lt + 1] === '?' || s[lt + 1] === '!') { const e = s.indexOf('>', lt); i = e < 0 ? s.length : e + 1; continue; }
    const gt = findTagEnd(s, lt);
    if (gt < 0) break;
    const body = s.slice(lt + 1, gt);
    i = gt + 1;
    if (body[0] === '/') {
      const name = local(body.slice(1).trim());
      for (let k = stack.length - 1; k > 0; k--) {
        if (stack[k].name === name) { stack.length = k; break; }
      }
      continue;
    }
    const selfClose = body.endsWith('/');
    const inner = selfClose ? body.slice(0, -1) : body;
    const m = /^([^\s/>]+)/.exec(inner);
    if (!m) continue;
    const node = { name: local(m[1]), attrs: {}, children: [], text: '' };
    const re = /([^\s=]+)\s*=\s*("([^"]*)"|'([^']*)')/g;
    let a;
    while ((a = re.exec(inner.slice(m[1].length)))) node.attrs[local(a[1])] = decodeEntities(a[3] !== undefined ? a[3] : a[4]);
    top().children.push(node);
    if (!selfClose) stack.push(node);
  }
  return root;
}

function findTagEnd(s, from) {
  let q = null;
  for (let k = from + 1; k < s.length; k++) {
    const c = s[k];
    if (q) { if (c === q) q = null; } else if (c === '"' || c === "'") q = c; else if (c === '>') return k;
  }
  return -1;
}

function child(n, name) { return n ? n.children.find((c) => c.name === name) || null : null; }
function children(n, name) { return n ? n.children.filter((c) => c.name === name) : []; }
function textOf(n, name) { const c = child(n, name); return c ? c.text.trim() : ''; }
/** Erster Knoten mit diesem Namen (Tiefensuche) */
function find(n, name) {
  if (!n) return null;
  if (n.name === name) return n;
  for (const c of n.children) { const r = find(c, name); if (r) return r; }
  return null;
}
function findAll(n, name, out = []) {
  if (!n) return out;
  if (n.name === name) out.push(n);
  for (const c of n.children) findAll(c, name, out);
  return out;
}

function xmlEscape(s) { return String(s).replace(/[<>&"']/g, (c) => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', '"': '&quot;', "'": '&apos;' }[c])); }

// ------------------------------------------------------------------ SSDP
function mSearch(st, mx = 2) {
  return `M-SEARCH * HTTP/1.1\r\nHOST: ${SSDP_ADDR}:${SSDP_PORT}\r\nMAN: "ssdp:discover"\r\nMX: ${mx}\r\nST: ${st}\r\nUSER-AGENT: FluxPlayer UPnP/1.1\r\n\r\n`;
}

/** Antwort/Ankündigung → {location, st, usn, server} (nur Medienserver) oder null */
function parseSsdp(buf) {
  const text = String(buf);
  const lines = text.split(/\r?\n/);
  if (!/^(HTTP\/1\.[01] 200|NOTIFY \* HTTP)/i.test(lines[0] || '')) return null;
  const h = {};
  for (const l of lines.slice(1)) {
    const k = l.indexOf(':');
    if (k > 0) h[l.slice(0, k).trim().toLowerCase()] = l.slice(k + 1).trim();
  }
  if (/byebye/i.test(h.nts || '')) return null;
  const st = h.st || h.nt || '';
  if (!/MediaServer|ContentDirectory/i.test(st)) return null;
  if (!/^https?:\/\//i.test(h.location || '')) return null;
  return { location: h.location, st, usn: h.usn || '', server: h.server || '' };
}

/** IPv4-Adressen der Netzwerkkarten (ohne Loopback) – auf jeder wird gesucht */
function localV4(ifaces = os.networkInterfaces()) {
  const out = [];
  for (const list of Object.values(ifaces || {})) {
    for (const a of list || []) {
      const v4 = a.family === 'IPv4' || a.family === 4;
      if (v4 && !a.internal && a.address) out.push(a.address);
    }
  }
  return out;
}

/**
 * Medienserver suchen. Ruft onServer(server) für jeden neu gefundenen Server auf und liefert am Ende alle.
 * opts.targets: zusätzliche Unicast-Ziele [{address, port}] (Tests, bekannte Server); opts.multicast=false: nur diese.
 */
function discover(opts = {}) {
  const timeout = opts.timeout || 3000;
  const seen = new Map();
  const found = [];
  const sockets = [];
  return new Promise((resolve) => {
    let done = false;
    const finish = () => {
      if (done) return;
      done = true;
      for (const s of sockets) { try { s.close(); } catch (_) { /* egal */ } }
      Promise.all([...seen.values()]).then(() => resolve(found));
    };
    const onMessage = (msg) => {
      const r = parseSsdp(msg);
      if (!r || seen.has(r.location)) return;
      seen.set(r.location, describe(r.location, { timeout: Math.max(1500, timeout - 300) }).then((srv) => {
        if (done && !opts.late) return;
        if (found.some((x) => x.id === srv.id)) return; // gleiches Gerät über mehrere Karten
        found.push(srv);
        if (opts.onServer) opts.onServer(srv);
      }).catch(() => {}));
    };
    const binds = opts.multicast === false ? ['0.0.0.0'] : ['0.0.0.0', ...(opts.interfaces || localV4())];
    const sts = [MEDIA_SERVER, CONTENT_DIRECTORY];
    for (const addr of binds) {
      const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
      sockets.push(sock);
      sock.on('error', () => { try { sock.close(); } catch (_) { /* egal */ } });
      sock.on('message', onMessage);
      sock.bind({ address: addr, port: 0 }, () => {
        const send = (host, port) => {
          for (const st of sts) {
            const b = Buffer.from(mSearch(st));
            sock.send(b, 0, b.length, port, host, () => {});
          }
        };
        try {
          if (opts.multicast !== false) {
            if (addr !== '0.0.0.0') { try { sock.setMulticastInterface(addr); } catch (_) { /* egal */ } }
            sock.setMulticastTTL(2);
            send(SSDP_ADDR, SSDP_PORT);
            // UDP geht gern verloren: nach kurzer Zeit noch einmal fragen
            setTimeout(() => { if (!done) send(SSDP_ADDR, SSDP_PORT); }, 600);
          }
          if (addr === '0.0.0.0') for (const t of opts.targets || []) send(t.address, t.port || SSDP_PORT);
        } catch (_) { /* Karte ohne Multicast */ }
      });
    }
    setTimeout(finish, timeout);
  });
}

// ------------------------------------------------------------------ HTTP
function request(url, { method = 'GET', headers = {}, body = null, timeout = 8000 } = {}) {
  return new Promise((resolve, reject) => {
    let u;
    try { u = new URL(url); } catch (_) { return reject(new Error('Ungültige Adresse: ' + url)); }
    const mod = u.protocol === 'https:' ? https : http;
    const req = mod.request(u, { method, headers: { 'User-Agent': 'FluxPlayer/3 UPnP/1.1 DLNADOC/1.50', ...headers }, timeout, rejectUnauthorized: false }, (res) => {
      const chunks = [];
      let n = 0;
      res.on('data', (c) => {
        n += c.length;
        if (n > MAX_BODY) { req.destroy(new Error('Antwort zu groß')); return; }
        chunks.push(c);
      });
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks).toString('utf8') }));
      res.on('error', reject);
    });
    req.on('timeout', () => req.destroy(new Error('Zeitüberschreitung')));
    req.on('error', reject);
    if (body) req.write(body);
    req.end();
  });
}

function resolveUrl(base, rel) {
  if (!rel) return '';
  try { return new URL(rel, base).toString(); } catch (_) { return ''; }
}

/** Gerätebeschreibung lesen → Server {id, name, model, manufacturer, icon, location, controlUrl} */
async function describe(location, opts = {}) {
  const r = await request(location, { timeout: opts.timeout || 5000 });
  if (r.status !== 200) throw new Error(`Gerätebeschreibung: HTTP ${r.status}`);
  return parseDescription(r.body, location);
}

function parseDescription(xml, location) {
  const doc = parseXml(xml);
  const base = textOf(find(doc, 'root'), 'URLBase') || location;
  // Gerät mit ContentDirectory finden (auch eingebettete Geräte)
  const devices = findAll(doc, 'device');
  let dev = null;
  let svc = null;
  for (const d of devices) {
    const list = child(d, 'serviceList');
    for (const s of children(list, 'service')) {
      if (/ContentDirectory/i.test(textOf(s, 'serviceType'))) { dev = d; svc = s; break; }
    }
    if (svc) break;
  }
  if (!dev || !svc) throw new Error('Kein Medienserver (ContentDirectory fehlt)');
  const icons = children(child(dev, 'iconList'), 'icon').map((ic) => ({
    url: resolveUrl(base, textOf(ic, 'url')), w: Number(textOf(ic, 'width')) || 0, mime: textOf(ic, 'mimetype')
  })).filter((x) => x.url);
  // größtes PNG/JPEG bis 256 px
  icons.sort((a, b) => score(b) - score(a));
  function score(x) { return (x.w <= 256 ? x.w : 256 - (x.w - 256) / 10) + (/png/i.test(x.mime) ? 1 : 0); }
  const udn = textOf(dev, 'UDN') || location;
  return {
    id: udn.replace(/^uuid:/i, ''),
    name: textOf(dev, 'friendlyName') || new URL(location).host,
    model: [textOf(dev, 'modelName'), textOf(dev, 'modelNumber')].filter(Boolean).join(' '),
    manufacturer: textOf(dev, 'manufacturer'),
    icon: icons.length ? icons[0].url : '',
    location,
    controlUrl: resolveUrl(base, textOf(svc, 'controlURL')),
    serviceType: textOf(svc, 'serviceType') || CONTENT_DIRECTORY
  };
}

// ------------------------------------------------------------------ ContentDirectory
function soapEnvelope(serviceType, action, args) {
  const inner = Object.entries(args).map(([k, v]) => `<${k}>${xmlEscape(v)}</${k}>`).join('');
  return '<?xml version="1.0" encoding="utf-8"?>\n' +
    '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">' +
    `<s:Body><u:${action} xmlns:u="${serviceType}">${inner}</u:${action}></s:Body></s:Envelope>`;
}

/** Eine Seite eines Ordners → {containers, items, total, returned} */
async function browse(server, objectId = '0', { start = 0, count = 200, timeout = 10000 } = {}) {
  const st = server.serviceType || CONTENT_DIRECTORY;
  const body = soapEnvelope(st, 'Browse', {
    ObjectID: objectId, BrowseFlag: 'BrowseDirectChildren', Filter: '*', StartingIndex: String(start), RequestedCount: String(count), SortCriteria: ''
  });
  const r = await request(server.controlUrl, {
    method: 'POST', body, timeout,
    headers: { 'Content-Type': 'text/xml; charset="utf-8"', SOAPACTION: `"${st}#Browse"`, 'Content-Length': Buffer.byteLength(body) }
  });
  const doc = parseXml(r.body);
  if (r.status !== 200) {
    const desc = textOf(find(doc, 'UPnPError'), 'errorDescription') || textOf(find(doc, 'Fault'), 'faultstring');
    throw new Error(`Server antwortet mit Fehler ${r.status}${desc ? ': ' + desc : ''}`);
  }
  const resp = find(doc, 'BrowseResponse');
  const didl = textOf(resp, 'Result');
  const parsed = parseDidl(didl, server.controlUrl);
  return { ...parsed, total: Number(textOf(resp, 'TotalMatches')) || 0, returned: Number(textOf(resp, 'NumberReturned')) || parsed.containers.length + parsed.items.length };
}

/** Ganzer Ordner (seitenweise, bis max Einträge) */
async function browseAll(server, objectId = '0', { max = 3000, page = 200 } = {}) {
  const containers = [];
  const items = [];
  let start = 0;
  let total = 0;
  for (let guard = 0; guard < 100; guard++) {
    const r = await browse(server, objectId, { start, count: page });
    containers.push(...r.containers);
    items.push(...r.items);
    total = Math.max(total, r.total);
    start += r.returned;
    if (!r.returned || start >= total || containers.length + items.length >= max) break;
  }
  // abgeschnitten nur, wenn Seiten fehlen (Bilder u. Ä. zählen beim Server mit, werden hier aber ausgelassen)
  return { containers, items, total, truncated: start < total };
}

/** „H:MM:SS.mmm“ → Sekunden */
function parseDuration(s) {
  const m = /^(\d+):(\d{1,2}):(\d{1,2}(?:\.\d+)?)/.exec(String(s || '').trim());
  if (!m) return 0;
  return Number(m[1]) * 3600 + Number(m[2]) * 60 + Number(m[3]);
}

/** protocolInfo „http-get:*:video/mp4:DLNA.ORG_PN=…;DLNA.ORG_CI=1“ → {mime, converted} */
function parseProtocolInfo(p) {
  const parts = String(p || '').split(':');
  const mime = (parts[2] || '').toLowerCase();
  const extra = parts.slice(3).join(':');
  return { proto: (parts[0] || '').toLowerCase(), mime, converted: /DLNA\.ORG_CI=1/i.test(extra) };
}

/** Beste Datei eines Eintrags: unverändertes Original vor umgewandelter Fassung, dann höchste Auflösung */
function pickResource(list, kind = 'video') {
  const cands = list.filter((r) => r.url && r.proto !== 'rtsp-rtp-udp' && (r.mime.startsWith(kind + '/') || (!r.mime && kind === 'video')));
  if (!cands.length) return null;
  const px = (r) => { const m = /^(\d+)x(\d+)$/.exec(r.resolution || ''); return m ? Number(m[1]) * Number(m[2]) : 0; };
  cands.sort((a, b) => (a.converted - b.converted) || (px(b) - px(a)) || ((b.size || 0) - (a.size || 0)));
  return cands[0];
}

const SUB_MIME = /^(text\/(srt|vtt|plain|x-subrip|x-ssa|x-ass)|application\/x-subrip|smi\/caption|text\/smi)/i;

function parseDidl(xml, base) {
  const doc = parseXml(xml);
  const root = find(doc, 'DIDL-Lite') || doc;
  const containers = [];
  const items = [];
  for (const n of root.children) {
    const title = textOf(n, 'title') || '(ohne Titel)';
    const cls = textOf(n, 'class');
    if (n.name === 'container') {
      containers.push({ id: n.attrs.id || '', parentId: n.attrs.parentID || '', title, count: n.attrs.childCount !== undefined ? Number(n.attrs.childCount) : -1, cls });
    } else if (n.name === 'item') {
      const res = children(n, 'res').map((r) => ({
        url: resolveUrl(base, r.text.trim()), ...parseProtocolInfo(r.attrs.protocolInfo),
        size: Number(r.attrs.size) || 0, duration: parseDuration(r.attrs.duration), resolution: r.attrs.resolution || '', bitrate: Number(r.attrs.bitrate) || 0
      }));
      const kind = /audioItem/i.test(cls) ? 'audio' : /imageItem/i.test(cls) ? 'image' : /videoItem/i.test(cls) ? 'video'
        : res.some((r) => r.mime.startsWith('video/')) ? 'video' : res.some((r) => r.mime.startsWith('audio/')) ? 'audio' : 'other';
      if (kind !== 'video' && kind !== 'audio') continue;
      const best = pickResource(res, kind);
      if (!best) continue;
      const art = textOf(n, 'albumArtURI') || textOf(n, 'icon');
      // Untertitel: eigene res-Einträge oder Samsung/Plex-Erweiterungen
      const subRes = res.find((r) => SUB_MIME.test(r.mime));
      const cap = child(n, 'CaptionInfoEx') || child(n, 'CaptionInfo');
      items.push({
        id: n.attrs.id || '', parentId: n.attrs.parentID || '', title, kind, cls,
        url: best.url, mime: best.mime, size: best.size, duration: best.duration, resolution: best.resolution,
        thumb: resolveUrl(base, art), subtitle: subRes ? subRes.url : cap ? resolveUrl(base, cap.text.trim()) : '',
        date: textOf(n, 'date'), episode: Number(textOf(n, 'episodeNumber')) || 0, season: Number(textOf(n, 'episodeSeason')) || 0
      });
    }
  }
  return { containers, items };
}

/** Eingabe „192.168.1.5:8200“, „http://nas:8200/rootDesc.xml“ … → Kandidaten für die Beschreibungs-Adresse */
function manualCandidates(input) {
  const raw = String(input || '').trim();
  if (!raw) return [];
  if (/^https?:\/\//i.test(raw)) {
    const u = new URL(raw);
    if (u.pathname && u.pathname !== '/') return [u.toString()];
    return COMMON_PATHS.map((p) => new URL(p, u).toString());
  }
  const host = raw.replace(/\/.*$/, '');
  const hasPort = /^[^:]+:\d+$/.test(host) || /^\[[^\]]+\]:\d+$/.test(host);
  const ports = hasPort ? [null] : COMMON_PORTS;
  const out = [];
  for (const port of ports) {
    const h = port ? `${host}:${port}` : host;
    for (const p of COMMON_PATHS) out.push(`http://${h}${p}`);
  }
  return out;
}
// MiniDLNA/ReadyMedia 8200, Fritz!Box 49000, Jellyfin 8096, Plex 32469, Serviio 8895, Universal Media Server 5001, Gerbera 49152
const COMMON_PORTS = [8200, 49000, 8096, 32469, 8895, 5001, 49152, 9000, 50001];
const COMMON_PATHS = ['/rootDesc.xml', '/description.xml', '/dms/description.xml', '/dlna/description.xml', '/DeviceDescription.xml', '/'];

/** Server über eine eingegebene Adresse finden (erste Beschreibung, die passt) */
async function describeManual(input, opts = {}) {
  const cands = manualCandidates(input);
  if (!cands.length) throw new Error('Bitte eine Adresse eingeben');
  let lastErr = null;
  // parallel in kleinen Gruppen, damit es nicht ewig dauert
  for (let i = 0; i < cands.length; i += 6) {
    const batch = cands.slice(i, i + 6);
    const res = await Promise.allSettled(batch.map((c) => describe(c, { timeout: opts.timeout || 2500 })));
    const ok = res.find((r) => r.status === 'fulfilled');
    if (ok) return ok.value;
    lastErr = res.map((r) => r.reason).find(Boolean) || lastErr;
  }
  throw new Error('Unter dieser Adresse wurde kein Medienserver gefunden' + (lastErr ? ` (${lastErr.message})` : ''));
}

module.exports = {
  SSDP_ADDR, SSDP_PORT, MEDIA_SERVER, CONTENT_DIRECTORY,
  parseXml, decodeEntities, mSearch, parseSsdp, localV4, discover, request, describe, parseDescription, describeManual, manualCandidates,
  soapEnvelope, browse, browseAll, parseDidl, parseDuration, parseProtocolInfo, pickResource
};
