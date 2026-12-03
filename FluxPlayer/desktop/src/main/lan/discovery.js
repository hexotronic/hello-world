'use strict';
const dgram = require('dgram');
const os = require('os');
const { EventEmitter } = require('events');
const { PROTOCOL, DISCOVERY_PORT, BEACON_MS, EXPIRE_MS } = require('./protocol');

/** Broadcast-Adressen aller aktiven IPv4-Netze (plus 255.255.255.255). */
function broadcastAddresses() {
  const out = new Set(['255.255.255.255']);
  for (const list of Object.values(os.networkInterfaces())) {
    for (const a of list || []) {
      if (a.family !== 'IPv4' || a.internal || !a.netmask) continue;
      const ip = a.address.split('.').map(Number);
      const mask = a.netmask.split('.').map(Number);
      out.add(ip.map((b, i) => (b | (~mask[i] & 255)) & 255).join('.'));
    }
  }
  return [...out];
}

/** 100.64.0.0/10: Adressbereich von NordVPN Meshnet (und Tailscale) – unicast erreichbar, aber kein Broadcast. */
function isMeshAddress(ip) {
  const p = String(ip || '').split('.').map(Number);
  return p.length === 4 && p[0] === 100 && (p[1] & 0xc0) === 64;
}

const isIPv4 = (s) => /^\d{1,3}(\.\d{1,3}){3}$/.test(String(s || ''));
const maskBits = (m) => String(m || '').split('.').reduce((n, b) => n + ((Number(b) >>> 0).toString(2).match(/1/g) || []).length, 0);
const inNet = (a, peer) => {
  if (!a.netmask || !isIPv4(peer)) return false;
  const ip = a.address.split('.').map(Number);
  const m = a.netmask.split('.').map(Number);
  const p = peer.split('.').map(Number);
  return ip.every((b, i) => (b & m[i]) === (p[i] & m[i]));
};

/** Eigene IPv4-Adressen (für Freigabe-Links an andere Geräte). */
function localAddresses(ifaces = os.networkInterfaces()) {
  const out = [];
  for (const [iface, list] of Object.entries(ifaces || {})) {
    for (const a of list || []) if ((a.family === 'IPv4' || a.family === 4) && !a.internal) out.push({ address: a.address, netmask: a.netmask, iface });
  }
  return out;
}

/** Eigene Meshnet-Adressen ({address, iface, nord}) – leer, wenn kein Meshnet/Tailscale aktiv ist. */
function meshAddresses(list = localAddresses()) {
  return list.filter((a) => isMeshAddress(a.address)).map((a) => ({ address: a.address, iface: a.iface || '', nord: /nord/i.test(a.iface || '') }));
}

/** Liegt [host] direkt im lokalen Netz (WLAN/LAN, nicht Meshnet/VPN-Tunnel)? */
function isDirectLan(host, list = localAddresses()) {
  return !isMeshAddress(host) && list.some((a) => !isMeshAddress(a.address) && maskBits(a.netmask) < 32 && inNet(a, host));
}

/**
 * Eigene Adresse, unter der [peerHost] dieses Gerät erreicht (für Links, die die Gegenstelle abrufen soll):
 * passendes Netz (längstes Präfix), bei Meshnet-Geräten (100.64.0.0/10 oder *.nord) die eigene Meshnet-Adresse.
 */
function addressFor(peerHost, list = localAddresses()) {
  const host = String(peerHost || '').trim();
  let best = null;
  let bestBits = -1;
  for (const a of list) {
    const n = maskBits(a.netmask);
    if (inNet(a, host) && n > bestBits) { best = a.address; bestBits = n; }
  }
  if (best) return best;
  if (isMeshAddress(host) || /\.nord\.?$/i.test(host)) {
    const mesh = list.find((a) => isMeshAddress(a.address));
    if (mesh) return mesh.address;
  }
  return (list.find((a) => !isMeshAddress(a.address)) || list[0] || { address: '127.0.0.1' }).address;
}

/**
 * FluxLink-Gerätesuche per UDP.
 * options: id, hello() -> {name, platform, version, port}, listenPort, sendPort, targets() (Standard: Broadcast),
 * unicast() -> bekannte Adressen (gekoppelte Geräte): bekommen zusätzlich direkt eine Anfrage – so werden Geräte
 * auch dort gefunden, wo kein Broadcast ankommt (NordVPN Meshnet, Tailscale, WLAN mit Broadcast-Sperre).
 */
class Discovery extends EventEmitter {
  constructor(options) {
    super();
    this.o = options;
    this.peers = new Map();
    this.sock = null;
    this.timer = null;
  }

  start() {
    return new Promise((resolve) => {
      const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
      this.sock = sock;
      sock.on('error', (e) => { this.emit('error', e); });
      sock.on('message', (msg, rinfo) => this._onMessage(msg, rinfo));
      sock.bind(this.o.listenPort ?? DISCOVERY_PORT, () => {
        try { sock.setBroadcast(true); } catch (_) { /* egal */ }
        this.announce('query');
        this.timer = setInterval(() => { this.announce('hello'); this._expire(); }, this.o.interval || BEACON_MS);
        resolve();
      });
    });
  }

  stop() {
    clearInterval(this.timer);
    this.timer = null;
    try { this.sock && this.sock.close(); } catch (_) { /* schon zu */ }
    this.sock = null;
  }

  message(type) {
    const h = this.o.hello();
    return Buffer.from(JSON.stringify({ flux: PROTOCOL, type, id: this.o.id, name: h.name, platform: h.platform, version: h.version, port: h.port }));
  }

  announce(type = 'hello') {
    if (!this.sock) return;
    const port = this.o.sendPort ?? DISCOVERY_PORT;
    const msg = this.message(type);
    const targets = this.o.targets ? this.o.targets() : broadcastAddresses();
    for (const t of targets) this.sock.send(msg, port, t, () => {});
    // bekannte Geräte direkt fragen (Antwort kommt als „hello“ zurück)
    const query = this.message('query');
    for (const t of this.unicastTargets()) {
      try { this.sock.send(query, port, t, () => {}); } catch (_) { /* Adresse ungültig */ }
    }
  }

  /** Adressen für direkte Anfragen: von außen bekannte (gekoppelte) und von Hand hinzugefügte Geräte. */
  unicastTargets() {
    let known = [];
    try { known = this.o.unicast ? this.o.unicast() : []; } catch (_) { known = []; }
    const manual = [...this.peers.values()].filter((p) => p.manual).map((p) => p.host);
    return [...new Set([...known, ...manual].map((h) => String(h || '').trim()).filter(Boolean))];
  }

  _onMessage(buf, rinfo) {
    let m;
    try { m = JSON.parse(buf.toString('utf8')); } catch (_) { return; }
    if (!m || m.flux !== PROTOCOL || !m.id || m.id === this.o.id) return;
    if (m.type === 'query' && this.sock) {
      this.sock.send(this.message('hello'), rinfo.port, rinfo.address, () => {});
    }
    if (m.type !== 'hello' && m.type !== 'query') return;
    const port = Number(m.port);
    if (!(port > 0 && port < 65536)) return;
    const prev = this.peers.get(m.id);
    let host = rinfo.address;
    // dasselbe Gerät im WLAN und über Meshnet: die direkte WLAN-Adresse behalten (schneller, kein Tunnel)
    if (prev && prev.host !== host && Date.now() - prev.lastSeen < EXPIRE_MS) {
      const local = this.o.local ? this.o.local() : localAddresses();
      if (isDirectLan(prev.host, local) && !isDirectLan(host, local)) host = prev.host;
    }
    const peer = {
      id: String(m.id), name: String(m.name || 'Gerät').slice(0, 80), platform: String(m.platform || ''),
      version: String(m.version || ''), host, port, lastSeen: Date.now(), manual: false
    };
    this.peers.set(m.id, peer);
    if (!prev || prev.host !== peer.host || prev.port !== peer.port || prev.name !== peer.name) this.emit('change', this.list());
  }

  /** Von Hand per IP hinzugefügtes Gerät (aus /api/info). */
  addManual(info, host, port) {
    this.peers.set(info.id, {
      id: info.id, name: info.name, platform: info.platform, version: info.version, host, port, lastSeen: Date.now(), manual: true
    });
    this.emit('change', this.list());
  }

  _expire() {
    const now = Date.now();
    let changed = false;
    for (const [id, p] of this.peers) {
      if (!p.manual && now - p.lastSeen > EXPIRE_MS) { this.peers.delete(id); changed = true; }
    }
    if (changed) this.emit('change', this.list());
  }

  list() {
    return [...this.peers.values()].sort((a, b) => a.name.localeCompare(b.name));
  }
}

/** Aktive VPN-Adapter (NordVPN „NordLynx“, OpenVPN/TAP, WireGuard …) – stören oft das lokale Netz. */
function vpnAdapters(ifaces = os.networkInterfaces()) {
  const re = /nordlynx|nordvpn|openvpn|wireguard|wintun|tap-?windows|^tap|^tun|proton|mullvad|expressvpn|surfshark|cyberghost|windscribe|vpn/i;
  return Object.entries(ifaces)
    .filter(([name, list]) => re.test(name) && (list || []).some((a) => a.family === 'IPv4' && !a.internal))
    .map(([name]) => name);
}

module.exports = { Discovery, broadcastAddresses, localAddresses, addressFor, vpnAdapters, meshAddresses, isMeshAddress, isDirectLan };
