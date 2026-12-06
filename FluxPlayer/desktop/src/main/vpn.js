'use strict';
// VPN-Status: Ist gerade ein VPN-Tunnel verbunden (WireGuard, Tailscale, NordVPN/NordLynx, OpenVPN, Windows-VPN …)?
// Läuft, solange FluxPlayer offen ist: prüft alle paar Sekunden die Netzwerkverbindungen und meldet Änderungen.
const os = require('os');
const { execFile } = require('child_process');
const { EventEmitter } = require('events');

/** Anbieter/Programm an Name oder Adapter-Beschreibung erkennen (Reihenfolge = Vorrang). */
const PROVIDERS = [
  [/tailscale/i, 'Tailscale'],
  [/nordlynx|nordvpn|meshnet/i, 'NordVPN'],
  [/proton/i, 'Proton VPN'],
  [/mullvad/i, 'Mullvad'],
  [/surfshark/i, 'Surfshark'],
  [/expressvpn/i, 'ExpressVPN'],
  [/cyberghost/i, 'CyberGhost'],
  [/windscribe/i, 'Windscribe'],
  [/ipvanish/i, 'IPVanish'],
  [/private internet access|\bpia\b/i, 'Private Internet Access'],
  [/zerotier|^zt[0-9a-z]{6,}/i, 'ZeroTier'],
  [/hamachi/i, 'Hamachi'],
  [/netbird/i, 'NetBird'],
  [/forti/i, 'FortiClient'],
  [/globalprotect|pangp/i, 'GlobalProtect'],
  [/anyconnect|cisco/i, 'Cisco AnyConnect'],
  [/openvpn|tap-?windows|data channel offload/i, 'OpenVPN'],
  [/wireguard|^wg\d*$|^wg[-_]/i, 'WireGuard'],
  [/wintun/i, 'VPN-Tunnel'],
  [/\b(l2tp|pptp|sstp|ikev2|ipsec)\b|wan miniport/i, 'Windows-VPN'],
  [/\bvpn\b|vpn/i, 'VPN']
];
/** sicher kein VPN: virtuelle Maschinen, Docker, IPv6-Übergänge, Bluetooth, Loopback */
const NOT_VPN = /hyper-?v|vethernet|virtualbox|vmware|vmnet|docker|^br-|^veth|wsl|loopback|bluetooth|teredo|isatap|6to4|ip-https|^lo\d*$|npcap|^virbr/i;
/** typische Tunnel-Namen unter Linux/macOS (Windows: Adapter-Beschreibung, s. u.) */
const TUNNEL_NAME = /^(tun|tap|utun|ppp|ipsec|wg|tailscale|zt)\d*/i;

const isV4 = (a) => a.family === 'IPv4' || a.family === 4;
const linkLocal = (a) => (isV4(a) ? a.address.startsWith('169.254.') : /^fe80:/i.test(a.address));
const zeroMac = (a) => !a.mac || /^(00[:-]){5}00$/.test(a.mac);
const isMesh = (ip) => { const p = String(ip || '').split('.').map(Number); return p.length === 4 && p[0] === 100 && (p[1] & 0xc0) === 64; };

function provider(text) {
  for (const [re, name] of PROVIDERS) if (re.test(text)) return name;
  return '';
}

/**
 * VPN-Verbindungen aus os.networkInterfaces() (+ optional Windows-Adapterbeschreibungen {Name: Beschreibung}).
 * Nur Adapter mit echter Adresse zählen – getrennte TAP-Adapter haben bloß 169.254.x.x.
 * Ergebnis: [{ name, label, addresses, mesh }]
 */
function detect(ifaces = os.networkInterfaces(), descriptions = {}) {
  const out = [];
  for (const [name, list] of Object.entries(ifaces || {})) {
    const addrs = (list || []).filter((a) => !a.internal && !linkLocal(a));
    if (!addrs.length) continue;
    const desc = descriptions[name] || '';
    const text = `${name} ${desc}`;
    if (NOT_VPN.test(name) || (desc && NOT_VPN.test(desc))) continue;
    const v4 = addrs.filter(isV4);
    const byName = provider(text);
    // Windows: WireGuard/Wintun-Adapter heißen wie der Tunnel (z. B. „Fritzbox“) – ohne MAC-Adresse und mit IPv4
    const tunnel = TUNNEL_NAME.test(name) || (process.platform === 'win32' || descriptions.__win ? (v4.length > 0 && addrs.every(zeroMac) && !desc) : false);
    if (!byName && !tunnel) continue;
    const mesh = v4.some((a) => isMesh(a.address));
    out.push({
      name,
      label: byName && byName !== 'VPN' ? byName : (mesh ? 'Mesh-VPN' : 'VPN'),
      addresses: (v4.length ? v4 : addrs).map((a) => a.address),
      mesh
    });
  }
  return out.sort((a, b) => a.name.localeCompare(b.name));
}

/** Windows: Name -> Adapterbeschreibung (z. B. „WireGuard Tunnel“, „Tailscale Tunnel“, „TAP-Windows Adapter V9“). */
function windowsDescriptions(run = execFile) {
  return new Promise((resolve) => {
    const ps = 'Get-NetAdapter -IncludeHidden -ErrorAction SilentlyContinue | Select-Object Name,InterfaceDescription | ConvertTo-Json -Compress';
    run('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', ps], { windowsHide: true, timeout: 8000 }, (err, stdout) => {
      if (err) return resolve({});
      try {
        let list = JSON.parse(String(stdout || '').trim() || '[]');
        if (!Array.isArray(list)) list = [list];
        const map = {};
        for (const a of list) if (a && a.Name) map[a.Name] = String(a.InterfaceDescription || '');
        resolve(map);
      } catch (_) { resolve({}); }
    });
  });
}

const signature = (ifaces) => Object.entries(ifaces || {}).map(([n, l]) => n + '=' + (l || []).map((a) => a.address).sort().join(',')).sort().join(';');

/**
 * Beobachter: emit('change', state) bei jeder Änderung.
 * state: { on, list: [{name, label, addresses, mesh}], label, since }
 * opts: interfaces() (Test), descriptions() (Test / Windows), interval
 */
class VpnMonitor extends EventEmitter {
  constructor(opts = {}) {
    super();
    this.interfaces = opts.interfaces || (() => os.networkInterfaces());
    this.descriptions = opts.descriptions || (process.platform === 'win32' ? () => windowsDescriptions() : () => Promise.resolve({}));
    this.interval = opts.interval || 4000;
    this.state = { on: false, list: [], label: '', since: 0 };
    this._sig = null;
    this._desc = {};
    this._timer = null;
    this._busy = false;
  }

  start() {
    if (this._timer) return this;
    this.check();
    this._timer = setInterval(() => this.check(), this.interval);
    if (this._timer.unref) this._timer.unref();
    return this;
  }

  stop() { clearInterval(this._timer); this._timer = null; }

  /** einmal prüfen; Adapterbeschreibungen (Windows) nur neu holen, wenn sich die Verbindungen geändert haben */
  async check() {
    if (this._busy) return this.state;
    this._busy = true;
    try {
      let ifaces;
      try { ifaces = this.interfaces() || {}; } catch (_) { ifaces = {}; }
      const sig = signature(ifaces);
      if (sig === this._sig) return this.state;
      this._sig = sig;
      try { this._desc = (await this.descriptions()) || {}; } catch (_) { this._desc = {}; }
      const list = detect(ifaces, this._desc);
      const key = (l) => l.map((v) => v.name + ':' + v.addresses.join(',')).join('|');
      const on = list.length > 0;
      if (key(list) === key(this.state.list) && on === this.state.on && this.state.since) return this.state;
      const first = !this.state.since;
      const was = this.state.on;
      this.state = {
        on,
        list,
        label: [...new Set(list.map((v) => v.label))].join(', '),
        since: on === was && !first ? this.state.since : Date.now()
      };
      this.emit('change', this.state, { first, toggled: !first && on !== was });
      return this.state;
    } finally { this._busy = false; }
  }
}

module.exports = { detect, provider, windowsDescriptions, VpnMonitor, signature };
