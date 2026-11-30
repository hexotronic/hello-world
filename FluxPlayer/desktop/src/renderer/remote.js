'use strict';
/* global RemoteProtocol, flux, $, esc, panel, panelState, renderPanel, feedback, devices, mirrorView, openMirrorView */
// Fernsteuerung in der Live-Ansicht: Maus, Mausrad und Tastatur gehen an das geteilte Gerät.
// Außerdem: eigenen ganzen Bildschirm teilen und andere Geräte fernsteuern (Panel „Senden“).

const RPr = RemoteProtocol;
let screenShare = null; // Zustand des eigenen geteilten Bildschirms (vom Hauptprozess)

/** Eingaben aus der Live-Ansicht an das Gerät schicken; liefert eine Funktion zum Lösen. */
function attachRemoteInput(view, info) {
  const canvas = $('#mirror-canvas');
  const el = $('#mirror');
  const url = info.input;
  el.classList.add('remote');
  canvas.style.objectFit = 'contain';
  canvas.tabIndex = 0;
  flux.remote.open(url).catch((e) => feedback('Fernsteuerung: ' + e.message, 4000));
  view.inputEvents = 0;
  const queue = [];
  let move = null;
  const held = new Set();
  const flush = () => {
    if (move) { queue.push(move); move = null; }
    if (!queue.length) return;
    view.inputEvents += queue.length;
    flux.remote.input(url, queue.splice(0));
  };
  const pos = (e) => RPr.relPos(RPr.containRect(canvas.getBoundingClientRect(), canvas.width, canvas.height), e.clientX, e.clientY);
  const btn = (e) => (e.button === 1 ? 1 : e.button === 2 ? 2 : 0);
  const onMove = (e) => { move = { t: 'move', ...pos(e) }; };
  const onDown = (e) => {
    e.preventDefault();
    canvas.focus();
    move = null;
    queue.push({ t: 'down', b: btn(e), ...pos(e) });
    try { canvas.setPointerCapture(e.pointerId); } catch (_) { /* egal */ }
    flush();
  };
  const onUp = (e) => { e.preventDefault(); move = null; queue.push({ t: 'up', b: btn(e), ...pos(e) }); flush(); };
  const onWheel = (e) => {
    e.preventDefault();
    e.stopPropagation();
    const k = e.deltaMode === 1 ? 1 / 3 : e.deltaMode === 2 ? 1 : 1 / 100; // Zeilen/Seiten/Pixel -> Rastungen
    const ev = RPr.normalizeEvent({ t: 'wheel', dx: e.deltaX * k, dy: e.deltaY * k, ...pos(e) });
    if (ev) { queue.push(ev); flush(); }
  };
  const block = (e) => e.preventDefault();
  const active = (e) => mirrorView === view && !panel && !(e.target && e.target.matches && e.target.matches('input, textarea, select'));
  const onKey = (down) => (e) => {
    if (!active(e)) return;
    e.preventDefault();
    e.stopImmediatePropagation();
    const evs = RPr.keyboardEvents(e, down);
    for (const k of evs) if (k.t === 'key') { if (k.down) held.add(k.key); else held.delete(k.key); }
    queue.push(...evs);
    flush();
  };
  const releaseAll = () => { for (const k of held) queue.push({ t: 'key', key: k, down: false }); held.clear(); flush(); };
  const kd = onKey(true);
  const ku = onKey(false);
  canvas.addEventListener('pointermove', onMove);
  canvas.addEventListener('pointerdown', onDown);
  canvas.addEventListener('pointerup', onUp);
  canvas.addEventListener('wheel', onWheel, { passive: false });
  canvas.addEventListener('contextmenu', block);
  window.addEventListener('keydown', kd, true);
  window.addEventListener('keyup', ku, true);
  window.addEventListener('blur', releaseAll);
  const timer = setInterval(flush, 16); // Mausbewegungen gebündelt (~60/s)
  // Android: Navigationstasten
  const nav = $('#mirror-nav');
  nav.innerHTML = info.platform === 'android'
    ? `<button class="btn small" data-act="remote-nav" data-a="back" title="Zurück">◀</button><button class="btn small" data-act="remote-nav" data-a="home" title="Startbildschirm">●</button><button class="btn small" data-act="remote-nav" data-a="recents" title="Zuletzt verwendet">▢</button>`
    : '';
  view.nav = (a) => { queue.push({ t: 'nav', a }); flush(); };
  return () => {
    releaseAll();
    clearInterval(timer);
    canvas.removeEventListener('pointermove', onMove);
    canvas.removeEventListener('pointerdown', onDown);
    canvas.removeEventListener('pointerup', onUp);
    canvas.removeEventListener('wheel', onWheel);
    canvas.removeEventListener('contextmenu', block);
    window.removeEventListener('keydown', kd, true);
    window.removeEventListener('keyup', ku, true);
    window.removeEventListener('blur', releaseAll);
    nav.innerHTML = '';
    el.classList.remove('remote');
    flux.remote.close(url).catch(() => {});
  };
}

/** Anderes Gerät fernsteuern: dort fragen, nach Zustimmung Live-Bild mit Steuerung öffnen. */
async function remoteConnect(id) {
  const name = (devices.find((d) => d.id === id) || {}).name || 'Gerät';
  panelState.msg = `Warte auf Bestätigung auf ${name} … (bis 60 s)`;
  renderPanel();
  try {
    const r = await flux.remote.connect(id);
    panelState.msg = r.control ? `✓ ${name} wird ferngesteuert` : `✓ Bildschirm von ${name} (nur ansehen${r.note ? ' – ' + r.note : ''})`;
    openMirrorView({ url: r.url, input: r.control ? r.input : null, title: r.title, from: name, platform: r.platform, kind: 'screen' });
  } catch (e) {
    panelState.msg = '✗ ' + e.message;
  }
  renderPanel();
}

async function screenShareTo(id) {
  panelState.msg = 'Bildschirm-Aufnahme startet …';
  renderPanel();
  try {
    screenShare = await flux.screen.share(id, !!panelState.screenControl);
    panelState.msg = '✓ Bildschirm wird geteilt';
  } catch (e) {
    panelState.msg = '✗ ' + e.message;
  }
  renderPanel();
}

/** Panel „Senden“: ganzen Bildschirm teilen und andere Geräte fernsteuern. */
function screenSectionHtml() {
  const online = devices.filter((d) => d.online && d.paired);
  let h = `<div class="sec">Ganzen Bildschirm teilen</div><div class="desc">Zeigt den kompletten Hauptbildschirm dieses PCs – auch andere Programme, Desktop und Spiele – live auf dem anderen Gerät (mit PC-Ton). Oben am Bildschirm erscheint solange eine Leiste mit „Beenden“.</div>`;
  const s = screenShare;
  if (s) {
    const st = s.stats;
    h += `<div class="remote"><b>● Bildschirm wird geteilt</b><div class="desc">${s.control ? 'Steuerung erlaubt' : 'Nur ansehen'}${s.from ? ' · mit ' + esc(s.from) : ''}${st ? ` · ${st.width}×${st.height} · ${st.fps.toFixed(0)} fps · ${(st.bitrate / 1e6).toFixed(1)} Mbit/s` : ''}${s.events ? ` · ${s.events} Eingaben` : ''}</div>` +
      `<div style="margin-top:8px"><button class="btn small primary" data-act="screen-stop">Teilen beenden</button></div></div>`;
  } else if (!online.length) {
    h += `<div class="desc">Erst ein Gerät koppeln (Netzwerk).</div>`;
  } else {
    h += `<label class="switch"><div class="grow"><div>Steuerung erlauben</div><div class="desc">Das andere Gerät darf Maus und Tastatur dieses PCs bedienen</div></div><input type="checkbox" id="screen-control" ${panelState.screenControl ? 'checked' : ''}></label>`;
    for (const d of online) h += `<div class="row" style="cursor:default"><span class="dot on"></span><div class="grow name">${esc(d.name)}</div><button class="btn small primary" data-act="screen-share" data-id="${esc(d.id)}">Teilen</button></div>`;
  }
  h += `<div class="sec">Anderes Gerät fernsteuern</div><div class="desc">Dessen Bildschirm hier sehen und mit Maus und Tastatur bedienen. Das Gerät fragt vorher nach. Handys brauchen dafür einmalig die Bedienungshilfe „FluxPlayer Fernsteuerung“.</div>`;
  for (const d of online) h += `<div class="row" style="cursor:default"><span class="dot on"></span><div class="grow name">${esc(d.name)}</div><button class="btn small" data-act="remote-connect" data-id="${esc(d.id)}">Fernsteuern</button></div>`;
  return h;
}

flux.on('screen:state', (s) => {
  screenShare = s;
  if (panel === 'cast') renderPanel();
});
flux.screen.state().then((s) => { screenShare = s; }).catch(() => {});
document.addEventListener('change', (e) => { if (e.target.id === 'screen-control') panelState.screenControl = e.target.checked; });
