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

/** Eigene IPv4-Adressen (für Freigabe-Links an andere Geräte). */
function localAddresses() {
  const out = [];
  for (const list of Object.values(os.networkInterfaces())) {
    for (const a of list || []) if (a.family === 'IPv4' && !a.internal) out.push({ address: a.address, netmask: a.netmask });
  }
  return out;
}

/** Eigene Adresse im selben Netz wie [peerIp] (für Links, die die Gegenstelle abrufen soll). */
function addressFor(peerIp) {
  const p = String(peerIp || '').split('.').map(Number);
  for (const a of localAddresses()) {
    const ip = a.address.split('.').map(Number);
    const m = a.netmask.split('.').map(Number);
    if (p.length === 4 && ip.every((b, i) => (b & m[i]) === (p[i] & m[i]))) return a.address;
  }
  return (localAddresses()[0] || { address: '127.0.0.1' }).address;
}

/**
 * FluxLink-Gerätesuche per UDP.
 * options: id, hello() -> {name, platform, version, port}, listenPort, sendPort, targets() (Standard: Broadcast).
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
    const msg = this.message(type);
    const targets = this.o.targets ? this.o.targets() : broadcastAddresses();
    for (const t of targets) this.sock.send(msg, this.o.sendPort ?? DISCOVERY_PORT, t, () => {});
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
    const peer = {
      id: String(m.id), name: String(m.name || 'Gerät').slice(0, 80), platform: String(m.platform || ''),
      version: String(m.version || ''), host: rinfo.address, port, lastSeen: Date.now(), manual: false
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

module.exports = { Discovery, broadcastAddresses, localAddresses, addressFor, vpnAdapters };
