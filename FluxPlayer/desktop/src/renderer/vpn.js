'use strict';
// VPN-Status oben rechts (solange FluxPlayer offen ist) und „Web-Videos nur mit VPN“:
// Ist die Einstellung an und kein VPN verbunden, starten Videos von Webseiten/Stream-Links nicht. Fällt das VPN
// während eines Web-Videos weg, wird angehalten (Verbindung zu) – kommt es zurück, geht es an derselben Stelle weiter.
// Heimnetz (NAS, DLNA, FluxLink, Mesh-VPN-Adressen) und Dateien sind ausgenommen.

let vpnState = { on: false, list: [], label: '', since: 0 };
let vpnHeld = null; // { item, pos } – wegen fehlendem VPN angehaltenes Web-Video

function initVpn() {
  flux.vpn.state().then((st) => { vpnState = st; updateVpnBadge(); }).catch(() => {});
  flux.on('vpn:changed', (st, how) => {
    vpnState = st;
    updateVpnBadge();
    if (panel === 'vpn') renderPanel();
    if (!how || !how.toggled) return;
    if (st.on) {
      if (vpnHeld && current === vpnHeld.item) {
        const h = vpnHeld; vpnHeld = null;
        hideError();
        toast(`VPN wieder verbunden (${vpnText(st)}) – es geht weiter`, { ms: 3500 });
        load(index, h.pos);
        return;
      }
      toast(`VPN verbunden: ${vpnText(st)}`, { ms: 3500 });
      return;
    }
    const web = current && vpnIsWeb(current);
    if (web && S.vpnOnlyWeb) { vpnHold('VPN getrennt – das Web-Video wurde angehalten. Es geht automatisch weiter, sobald das VPN wieder verbunden ist.'); return; }
    toast(web ? 'VPN getrennt – dieses Web-Video läuft jetzt ohne VPN' : 'VPN getrennt', { ms: 6000, label: 'VPN-Status', fn: () => openPanel('vpn') });
  });
}

const vpnText = (st) => (st.label || 'VPN') + (st.list && st.list[0] && st.list[0].addresses[0] ? ` · ${st.list[0].addresses[0]}` : '');
/** Quelle aus dem Internet? (Medienserver im Heimnetz nie) */
function vpnIsWeb(item) { return !!item && !item.dlna && PlayerFeatures.isWebSource(item.src, item.kind); }

/** load(): darf dieses Video starten? Sonst Hinweis statt Wiedergabe. */
async function vpnAllowsLoad(item, startPos) {
  if (!S.vpnOnlyWeb || !vpnIsWeb(item)) { vpnHeld = null; return true; }
  try { vpnState = await flux.vpn.state(); updateVpnBadge(); } catch (_) { /* letzter bekannter Stand */ }
  if (vpnState.on) { vpnHeld = null; return true; }
  vpnHeld = { item, pos: startPos };
  $('#loading').hidden = true;
  showError('Kein VPN verbunden – Videos von Webseiten starten nur mit VPN. Sobald das VPN verbunden ist, startet das Video von selbst.',
    '<button class="btn" data-act="panel" data-panel="vpn">VPN-Status</button>');
  return false;
}

/** Web-Video sofort anhalten und die Verbindung kappen (kein Nachladen mehr ohne VPN) */
function vpnHold(msg) {
  const pos = isFinite(V.currentTime) ? V.currentTime : 0;
  savePosition();
  vpnHeld = { item: current, pos };
  V.pause();
  if (hls) { hls.destroy(); hls = null; }
  stopStream();
  V.removeAttribute('src');
  V.load();
  showError(msg, '<button class="btn" data-act="panel" data-panel="vpn">VPN-Status</button>');
}

function updateVpnBadge() {
  const b = $('#vpn-badge');
  if (!b) return;
  const mode = S.vpnBadge || 'always';
  b.hidden = mode === 'off' || (mode === 'on' && !vpnState.on);
  b.classList.toggle('on', !!vpnState.on);
  b.classList.toggle('off', !vpnState.on);
  setIcon(b, vpnState.on ? 'shield' : 'shieldOff');
  const t = vpnState.on ? 'VPN' + (vpnState.label && vpnState.label !== 'VPN' ? ' · ' + vpnState.label : '') : 'Kein VPN';
  const s = b.querySelector('span');
  if (s.textContent !== t) s.textContent = t;
  b.title = vpnState.on ? `VPN verbunden: ${vpnText(vpnState)}` : 'Kein VPN verbunden';
}

function vpnHtml() {
  const st = vpnState;
  const since = st.since ? new Date(st.since).toLocaleTimeString('de-DE', { hour: '2-digit', minute: '2-digit' }) : '';
  let h = `<div class="vpn-state ${st.on ? 'on' : 'off'}">${ic(st.on ? 'shield' : 'shieldOff')}<div><div class="t">${st.on ? 'VPN verbunden' : 'Kein VPN verbunden'}</div>` +
    `<div class="desc">${st.on ? esc(st.label || 'VPN') + (since ? ' · seit ' + since + ' Uhr' : '') : 'Der Internetverkehr läuft direkt über deine Verbindung' + (since ? ' (geprüft seit ' + since + ' Uhr)' : '')}</div></div></div>`;
  if (st.on) {
    h += `<div class="sec">Verbindungen</div>`;
    for (const v of st.list) {
      h += `<div class="card"><div><b>${esc(v.label)}</b> · ${esc(v.name)}</div><div class="desc">${esc(v.addresses.join(', '))}${v.mesh ? ' · Mesh-Netz: Geräte (NAS, Handy, PC) direkt erreichbar' : ''}</div></div>`;
    }
  } else {
    h += `<div class="desc">Für NAS und Handy von unterwegs: VPN zum Heimnetz einschalten (z. B. FRITZ!Box-WireGuard, Tailscale oder NordVPN Meshnet).</div>`;
  }
  h += `<div class="sec">Schutz</div>` + sw('vpnOnlyWeb', 'Web-Videos nur mit VPN',
    'Videos von Webseiten und Stream-Links starten nur, wenn ein VPN verbunden ist. Fällt das VPN weg, wird angehalten – kommt es zurück, geht es weiter. Dateien, NAS, Heimnetz-Server und Handy sind ausgenommen.');
  if (S.vpnOnlyWeb && !st.on && vpnHeld) h += `<div class="msg err">Wartet auf VPN: „${esc(vpnHeld.item.title || '')}“</div>`;
  h += `<div class="sec">Anzeige oben</div>` + `<div class="chips">` +
    [['always', 'Immer'], ['on', 'Nur wenn verbunden'], ['off', 'Aus']].map(([v, l]) => chip((S.vpnBadge || 'always') === v, 'set', `data-key="vpnBadge" data-value="${v}"`, l)).join('') + `</div>`;
  h += `<div class="desc">Erkannt werden WireGuard, Tailscale, NordVPN, OpenVPN, Proton VPN, Mullvad, Surfshark, ZeroTier, Firmen-VPNs (Cisco, FortiClient, GlobalProtect) und das Windows-eigene VPN. ` +
    'Ob wirklich der gesamte Verkehr durchs VPN läuft (oder nur das Heimnetz), stellt die VPN-App ein.</div>';
  return h;
}
