'use strict';
// NAS im Heimnetz finden: mDNS/Bonjour (_smb._tcp, _device-info._tcp – UGOS meldet sich so für Time Machine/Finder),
// danach ein kurzer Blick auf Port 445 im eigenen /24-Netz (findet jede SMB-Freigabe, auch ohne Bonjour).
// Jedes Gerät wird kurz angefragt: Name aus der NTLM-Begrüßung, UGOS-Weboberfläche (Port 9999) = UGREEN-NAS,
// WebDAV (5005/5006).
const dgram = require('dgram');
const net = require('net');
const os = require('os');
const http = require('http');
const https = require('https');
const { SmbClient } = require('./smb');

const MDNS = { address: '224.0.0.251', port: 5353 };
const SERVICES = ['_smb._tcp.local', '_device-info._tcp.local', '_webdav._tcp.local', '_webdavs._tcp.local', '_adisk._tcp.local'];
const T = { A: 1, PTR: 12, TXT: 16, AAAA: 28, SRV: 33, ANY: 255 };
const UGOS_PORTS = { http: 9999, https: 9443 };
const WEBDAV_PORTS = { http: 5005, https: 5006 };

// ------------------------------------------------------------------ DNS-Nachrichten (RFC 1035 / 6762)
function encodeName(name) {
  const parts = String(name).replace(/\.$/, '').split('.');
  const out = [];
  for (const p of parts) { const b = Buffer.from(p, 'utf8'); out.push(Buffer.from([b.length]), b); }
  out.push(Buffer.from([0]));
  return Buffer.concat(out);
}

function query(names, id = 0) {
  const h = Buffer.alloc(12);
  h.writeUInt16BE(id, 0);
  h.writeUInt16BE(names.length, 4);
  const qs = names.map((n) => Buffer.concat([encodeName(n), Buffer.from([0, T.PTR, 0, 1])]));
  return Buffer.concat([h, ...qs]);
}

function readName(b, off) {
  const labels = [];
  let jumped = false; let end = off; let guard = 0;
  for (;;) {
    if (off >= b.length || guard++ > 128) throw new Error('DNS: ungültiger Name');
    const len = b[off];
    if (len === 0) { off++; break; }
    if ((len & 0xc0) === 0xc0) {
      if (!jumped) end = off + 2;
      off = ((len & 0x3f) << 8) | b[off + 1];
      jumped = true;
      continue;
    }
    labels.push(b.subarray(off + 1, off + 1 + len).toString('utf8'));
    off += 1 + len;
  }
  return { name: labels.join('.'), end: jumped ? end : off };
}

function parse(b) {
  const qd = b.readUInt16BE(4); const an = b.readUInt16BE(6); const ns = b.readUInt16BE(8); const ar = b.readUInt16BE(10);
  let off = 12;
  for (let i = 0; i < qd; i++) { off = readName(b, off).end + 4; }
  const records = [];
  for (let i = 0; i < an + ns + ar; i++) {
    const n = readName(b, off); off = n.end;
    const type = b.readUInt16BE(off); const len = b.readUInt16BE(off + 8);
    const data = off + 10;
    const r = { name: n.name, type };
    if (type === T.PTR) r.value = readName(b, data).name;
    else if (type === T.SRV) r.value = { port: b.readUInt16BE(data + 4), target: readName(b, data + 6).name };
    else if (type === T.A && len === 4) r.value = [...b.subarray(data, data + 4)].join('.');
    else if (type === T.TXT) {
      const kv = {};
      for (let o = data; o < data + len;) {
        const l = b[o]; const s = b.subarray(o + 1, o + 1 + l).toString('utf8'); o += 1 + l;
        if (!s) continue;
        const eq = s.indexOf('=');
        if (eq > 0) kv[s.slice(0, eq).toLowerCase()] = s.slice(eq + 1); else kv[s.toLowerCase()] = '';
      }
      r.value = kv;
    }
    records.push(r);
    off = data + len;
  }
  return records;
}

/** mDNS-Abfrage (Legacy-Unicast: Antwort direkt an unseren Port, kein Port 5353 nötig) */
function mdns({ timeout = 1800, targets } = {}) {
  return new Promise((resolve) => {
    const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
    const records = [];
    const done = () => { try { sock.close(); } catch (_) { /* egal */ } resolve(records); };
    sock.on('message', (msg, rinfo) => { try { for (const r of parse(msg)) records.push({ ...r, from: rinfo.address }); } catch (_) { /* kaputtes Paket */ } });
    sock.on('error', done);
    sock.bind(0, () => {
      const pkt = query(SERVICES, 0);
      const send = (address, port) => sock.send(pkt, port, address, () => {});
      if (targets && targets.length) { for (const t of targets) send(t.address, t.port); } else {
        try { sock.setMulticastTTL(255); } catch (_) { /* egal */ }
        for (const ip of localIPv4().map((a) => a.address)) {
          try { sock.setMulticastInterface(ip); send(MDNS.address, MDNS.port); } catch (_) { /* Schnittstelle weg */ }
        }
        send(MDNS.address, MDNS.port);
      }
      setTimeout(done, timeout);
    });
  });
}

/** mDNS-Einträge zu Geräten zusammenfassen: {address, name, host, model, services} */
function devicesFromRecords(records) {
  const srv = new Map(); const txt = new Map(); const a = new Map(); const ptr = [];
  for (const r of records) {
    if (r.type === T.PTR) ptr.push(r);
    else if (r.type === T.SRV) srv.set(r.name.toLowerCase(), r.value);
    else if (r.type === T.TXT) txt.set(r.name.toLowerCase(), { ...(txt.get(r.name.toLowerCase()) || {}), ...r.value });
    else if (r.type === T.A) a.set(r.name.toLowerCase(), r.value);
  }
  const out = new Map();
  for (const p of ptr) {
    const inst = p.value;
    const service = p.name.split('.')[0].replace(/^_/, '');
    const s = srv.get(inst.toLowerCase());
    const address = (s && a.get(s.target.toLowerCase())) || p.from;
    if (!address) continue;
    const name = inst.split('._')[0];
    const d = out.get(address) || { address, name, host: s ? s.target.replace(/\.$/, '') : '', model: '', services: {} };
    if (service === 'smb' || !d.name) d.name = name;
    d.services[service] = s ? s.port : true;
    const t = txt.get(inst.toLowerCase());
    if (t && t.model) d.model = t.model;
    if (t && service.startsWith('webdav') && t.path) d.webdavPath = t.path;
    out.set(address, d);
  }
  return [...out.values()];
}

// ------------------------------------------------------------------ Netz-Helfer
function localIPv4() {
  const out = [];
  for (const list of Object.values(os.networkInterfaces())) {
    for (const x of list || []) if (x.family === 'IPv4' && !x.internal && x.netmask) out.push(x);
  }
  return out;
}

const privateIp = (ip) => /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.)/.test(ip);

function tcpOpen(host, port, timeout = 450) {
  return new Promise((resolve) => {
    const s = net.connect({ host, port });
    const end = (ok) => { s.destroy(); resolve(ok); };
    s.setTimeout(timeout, () => end(false));
    s.once('connect', () => end(true));
    s.once('error', () => end(false));
  });
}

async function pool(items, n, fn) {
  const out = []; let i = 0;
  await Promise.all(Array.from({ length: Math.min(n, items.length) }, async () => { while (i < items.length) { const k = i++; out[k] = await fn(items[k]); } }));
  return out;
}

/** Port 445 im eigenen /24-Netz abklopfen (nur private Netze) */
async function scanSubnets({ timeout = 450, extra = [] } = {}) {
  const ips = new Set(extra);
  for (const a of localIPv4()) {
    if (!privateIp(a.address)) continue;
    const p = a.address.split('.');
    for (let i = 1; i < 255; i++) { const ip = `${p[0]}.${p[1]}.${p[2]}.${i}`; if (ip !== a.address) ips.add(ip); }
  }
  const list = [...ips];
  const open = await pool(list, 96, (ip) => tcpOpen(ip, 445, timeout));
  return list.filter((_, i) => open[i]);
}

function httpGet(url, timeout = 1500) {
  return new Promise((resolve) => {
    const mod = url.startsWith('https:') ? https : http;
    const req = mod.get(url, { timeout, rejectUnauthorized: false, headers: { 'User-Agent': 'FluxPlayer' } }, (res) => {
      let body = '';
      res.setEncoding('utf8');
      res.on('data', (d) => { if (body.length < 65536) body += d; });
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body }));
      res.on('error', () => resolve(null));
    });
    req.on('timeout', () => { req.destroy(); resolve(null); });
    req.on('error', () => resolve(null));
  });
}

const UGREEN_RE = /\b(ugreen|nasync|ugos|dxp\d{3,4}[a-z]*|dh\d{4}[a-z]*)\b/i;
const MODEL_RE = /\b(DXP\d{3,4}T?(?:\s?(?:Plus|Pro))?|DH\d{4}(?:\s?(?:Plus|Pro))?)\b/i;

/** Ist das eine UGOS-Weboberfläche? (UGREEN-NAS: Port 9999 bzw. 9443) */
async function ugosCheck(host, ports = UGOS_PORTS) {
  for (const [proto, port] of [['http', ports.http], ['https', ports.https]]) {
    if (!port || !(await tcpOpen(host, port, 700))) continue;
    const r = await httpGet(`${proto}://${host.includes(':') ? `[${host}]` : host}:${port}/`);
    if (!r) continue;
    const text = `${r.headers.server || ''} ${r.body}`;
    if (UGREEN_RE.test(text)) {
      const m = text.match(MODEL_RE);
      return { web: `${proto}://${host}:${port}/`, model: m ? m[1].toUpperCase().replace(/\s*(PLUS|PRO)$/, ' $1').replace(' PLUS', ' Plus').replace(' PRO', ' Pro') : '' };
    }
  }
  return null;
}

/**
 * Ein Gerät genauer ansehen: SMB-Name (NTLM-Begrüßung, ohne Anmeldung), UGOS, WebDAV-Ports
 * @param {string} host
 */
async function probe(host, o = {}) {
  const port = o.smbPort || 445;
  const out = { address: host, smb: false, name: '', dnsName: '', serverGuid: '', ugreen: false, model: '', web: '', webdav: {} };
  const [smbOpen, ugos, dav, davs] = await Promise.all([
    tcpOpen(host, port, o.timeout || 1500),
    o.skipUgos ? null : ugosCheck(host, o.ugosPorts),
    tcpOpen(host, (o.webdavPorts || WEBDAV_PORTS).http, 700),
    tcpOpen(host, (o.webdavPorts || WEBDAV_PORTS).https, 700)
  ]);
  if (smbOpen) {
    out.smb = true;
    try { Object.assign(out, await new SmbClient({ host, port, timeout: 4000 }).peek()); } catch (_) { /* nur Port offen */ }
  }
  if (dav) out.webdav.http = (o.webdavPorts || WEBDAV_PORTS).http;
  if (davs) out.webdav.https = (o.webdavPorts || WEBDAV_PORTS).https;
  if (ugos) { out.ugreen = true; out.model = ugos.model; out.web = ugos.web; }
  if (!out.ugreen && UGREEN_RE.test(`${out.name} ${out.dnsName}`)) out.ugreen = true;
  const m = `${out.name} ${out.dnsName}`.match(MODEL_RE);
  if (!out.model && m) out.model = m[1].toUpperCase();
  return out;
}

/**
 * NAS suchen. onDevice(d) meldet jedes Gerät, sobald es bekannt ist.
 * @param {{timeout?:number, mdnsTargets?:Array, scan?:boolean, extra?:string[], smbPort?:number, onDevice?:Function}} o
 */
async function discover(o = {}) {
  const found = new Map();
  const report = (d) => {
    const prev = found.get(d.address) || {};
    const merged = { ...prev, ...Object.fromEntries(Object.entries(d).filter(([, v]) => v !== '' && v !== undefined && v !== null)) };
    merged.services = { ...(prev.services || {}), ...(d.services || {}) };
    merged.webdav = { ...(prev.webdav || {}), ...(d.webdav || {}) };
    found.set(d.address, merged);
    if (o.onDevice) o.onDevice(merged);
  };
  const [records, scanned] = await Promise.all([
    mdns({ timeout: o.timeout || 1800, targets: o.mdnsTargets }),
    o.scan === false ? [] : scanSubnets({ extra: o.extra || [] })
  ]);
  const viaMdns = devicesFromRecords(records).filter((d) => d.services.smb || d.services.webdav || d.services.webdavs || UGREEN_RE.test(`${d.name} ${d.model}`));
  for (const d of viaMdns) report({ address: d.address, name: d.name, host: d.host, model: d.model, services: d.services, ugreen: UGREEN_RE.test(`${d.name} ${d.host} ${d.model}`) });
  const hosts = [...new Set([...viaMdns.map((d) => d.address), ...scanned, ...(o.extra || [])])];
  await pool(hosts, 8, async (h) => {
    const p = await probe(h, { smbPort: o.smbPort, ugosPorts: o.ugosPorts, webdavPorts: o.webdavPorts });
    if (p.smb || p.ugreen || p.webdav.http || p.webdav.https) {
      const prev = found.get(h);
      report({ ...p, name: (prev && prev.name) || p.name || p.dnsName || h });
    }
  });
  return [...found.values()].sort((a, b) => (b.ugreen - a.ugreen) || String(a.name).localeCompare(String(b.name), 'de'));
}

module.exports = { discover, probe, mdns, devicesFromRecords, parse, query, encodeName, scanSubnets, ugosCheck, tcpOpen, localIPv4, UGREEN_RE, MODEL_RE, T };
