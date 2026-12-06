'use strict';
// VPN-Status (Windows/Linux) und „Web-Videos nur mit VPN“: Erkennung der Tunnel-Adapter, Beobachter, Web-Adressen.
const test = require('node:test');
const assert = require('node:assert');
const { detect, VpnMonitor } = require('../src/main/vpn');
const F = require('../src/renderer/player/features');
const fixtures = require('./fixtures/web-urls.json');

const v4 = (address, mac = '00:15:5d:01:02:03') => ({ address, netmask: '255.255.255.0', family: 'IPv4', mac, internal: false });
const v6 = (address, mac = '00:15:5d:01:02:03') => ({ address, netmask: 'ffff:ffff:ffff:ffff::', family: 'IPv6', mac, internal: false });
const lo = { 'Loopback Pseudo-Interface 1': [{ address: '127.0.0.1', family: 'IPv4', mac: '00:00:00:00:00:00', internal: true }] };
const ZERO = '00:00:00:00:00:00';
const home = { ...lo, WLAN: [v4('192.168.178.23', 'a4:5e:60:11:22:33'), v6('fe80::1', 'a4:5e:60:11:22:33')] };

test('kein VPN: WLAN, Hyper-V, Teredo, getrennter TAP-Adapter (nur 169.254.x.x)', () => {
  const ifaces = {
    ...home,
    'vEthernet (WSL)': [v4('172.29.16.1', '00:15:5d:aa:bb:cc')],
    'Teredo Tunneling Pseudo-Interface': [v6('2001:0:2851:782c::1', ZERO)],
    'OpenVPN TAP-Windows6': [v4('169.254.12.7', '00:ff:aa:bb:cc:dd')],
    docker0: [v4('172.17.0.1', '02:42:ac:11:00:02')]
  };
  assert.deepEqual(detect(ifaces, { __win: true }), []);
});

test('Windows: Tailscale, NordLynx (Meshnet), WireGuard-Tunnel mit eigenem Namen, OpenVPN', () => {
  assert.deepEqual(detect({ ...home, Tailscale: [v4('100.101.102.103', ZERO)] }, { __win: true }).map((v) => [v.label, v.mesh]), [['Tailscale', true]]);
  assert.deepEqual(detect({ ...home, NordLynx: [v4('10.5.0.2', ZERO)] }, { __win: true }).map((v) => v.label), ['NordVPN']);
  // WireGuard-App: Adapter heißt wie der Tunnel – Beschreibung verrät ihn, sonst: keine MAC-Adresse + IPv4
  const fritz = { ...home, Fritzbox: [v4('192.168.179.201', ZERO)] };
  assert.deepEqual(detect(fritz, { __win: true, Fritzbox: 'WireGuard Tunnel' }).map((v) => [v.name, v.label, v.addresses[0]]), [['Fritzbox', 'WireGuard', '192.168.179.201']]);
  assert.deepEqual(detect(fritz, { __win: true }).map((v) => v.label), ['VPN']);
  assert.deepEqual(detect({ ...home, 'Ethernet 3': [v4('10.8.0.6', '00:ff:12:34:56:78')] }, { __win: true, 'Ethernet 3': 'TAP-Windows Adapter V9' }).map((v) => v.label), ['OpenVPN']);
  // Windows-eigenes VPN (Einwahl, IKEv2): Verbindung trägt den vergebenen Namen, keine MAC-Adresse
  assert.deepEqual(detect({ ...home, 'Büro': [v4('10.200.1.15', ZERO)] }, { __win: true }).map((v) => v.name), ['Büro']);
});

test('Linux/macOS: wg0, tun0, tailscale0, utun3', () => {
  for (const n of ['wg0', 'tun0', 'tailscale0', 'utun3']) assert.equal(detect({ ...home, [n]: [v4('10.66.0.2', ZERO)] }).length, 1, n);
  assert.equal(detect({ ...home, eth0: [v4('10.66.0.2', ZERO)] }).length, 0, 'eth0 ohne Hinweis ist kein VPN');
});

test('Beobachter meldet Verbinden und Trennen genau einmal, Windows-Beschreibung nur bei Änderung', async () => {
  let ifaces = home;
  let descCalls = 0;
  const m = new VpnMonitor({ interfaces: () => ifaces, descriptions: async () => { descCalls++; return { __win: true }; } });
  const events = [];
  m.on('change', (st, how) => events.push([st.on, st.label, how.first, how.toggled]));
  await m.check();
  await m.check();
  ifaces = { ...home, Tailscale: [v4('100.80.1.2', ZERO)] };
  await m.check();
  const since = m.state.since;
  await m.check();
  ifaces = home;
  await m.check();
  assert.deepEqual(events, [[false, '', true, false], [true, 'Tailscale', false, true], [false, '', false, true]]);
  assert.equal(descCalls, 3, 'nur bei geänderten Verbindungen');
  assert.ok(since > 0);
});

test('„Web-Videos nur mit VPN“: Internet vs. Heimnetz (gemeinsame Testfälle mit Android)', () => {
  for (const [url, web] of fixtures.cases) assert.equal(F.isWebSource(url), web, url);
  assert.equal(F.isWebSource('https://example.com/a.mp4', 'dlna'), false, 'DLNA ist Heimnetz');
  assert.equal(F.isWebSource('https://example.com/a.mp4', 'url'), true);
});
