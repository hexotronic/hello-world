'use strict';
/* global PartyProtocol, flux, S, $, V, esc, ic, fmtTime, feedback, toast, current, panel, openPanel, renderPanel, playList, setS,
   speedLabel, shortError, closeMedia, stream, hydrateIcons */
// „Gemeinsam schauen“: Dieser PC teilt sein Video (Gastgeber) oder schaut bei jemandem mit (Gast, über eine Einladung).
// Netz, Sitzung und Rechte laufen im Hauptprozess (src/main/party/); hier: Panel, Chat und Reaktionen im Bild und der
// Abgleich des Players (Gäste folgen der Uhr des Gastgebers, kleine Abweichungen über ein unhörbar verändertes Tempo).

const PP = PartyProtocol;
const party = {
  view: null, // Stand aus dem Hauptprozess: {role: 'host'|'guest', members, media, state, you, …}
  state: null, // Wiedergabe beim Gastgeber {v, playing, pos, rate, at}
  chat: [],
  nearby: null, // laufende Runden auf eigenen (gekoppelten) Geräten
  nearbyBusy: false,
  invite: '',
  msg: '',
  busy: false,
  offline: false,
  waiting: null, // Namen, auf die gerade gewartet wird (Puffern)
  // Gast
  item: null, // geladener Wiedergabeeintrag
  ready: false, // Bedienung erst nach dem ersten Abgleich als Nutzeraktion werten
  ticks: 0,
  hold: 0, // bis dahin kein Abgleich (eigene Aktion unterwegs)
  selfSeek: null, // Ziel des letzten Sprungs durch den Abgleich
  selfRate: null,
  seekAt: 0, // Zeitpunkt des letzten Abgleich-Sprungs
  nextSeek: 0, // frühestens dann wieder springen
  seekLatency: 0.4, // gemessene Dauer eines Sprungs (s) – so weit voraus springen
  seekTimer: null,
  buffering: false,
  statusAt: 0,
  clockAt: 0,
  // Gastgeber
  hostSrc: '',
  hostBuf: false
};
const PARTY_ACTION = { play: 'weiter', pause: 'Pause', resume: 'weiter', seek: 'springt', rate: 'Tempo' };

function partyActive() { return !!party.view; }
function partyIsHost() { return !!party.view && party.view.role === 'host'; }
function partyGuestOn() { return !!party.view && party.view.role === 'guest' && !!party.item && current === party.item; }
function partyErr(e) { return typeof shortError === 'function' ? shortError(e) : String((e && e.message) || e); }
function partyMyId() { return party.view && party.view.you ? party.view.you.id : 'host'; }

// ------------------------------------------------------------------ Was lässt sich teilen?
function partyNameOf(src) {
  const last = String(src || '').split(/[\\/]/).pop().split('?')[0];
  try { return decodeURIComponent(last) || 'video'; } catch (_) { return last || 'video'; }
}
/** Wiedergabeeintrag → {ok, media} (für party:start/setMedia) oder {ok: false, why} */
function partyShareable(it) {
  if (!it) return { ok: false, why: 'Öffne zuerst das Video, das ihr zusammen schauen wollt.' };
  if (it.party) return { ok: false, why: 'Du bist gerade Gast in einer Runde.' };
  const base = { title: it.title || partyNameOf(it.src), duration: isFinite(V.duration) ? V.duration : 0 };
  if (it.kind === 'file' || /^(nas|gdrive):\/\//i.test(it.src)) {
    const subs = (typeof subList !== 'undefined' ? subList : []).filter((x) => x.kind === 'file' && x.path).map((x) => ({ label: x.label, lang: x.lang || '', path: x.path }));
    return { ok: true, media: { ...base, src: it.src, name: partyNameOf(it.src), subs } };
  }
  if (it.kind === 'url' && /^https?:\/\//i.test(it.src) && !it.dlna && !it.remote && !/\/(cast|media)\//.test(it.src)) {
    return { ok: true, web: true, media: { ...base, url: it.src, name: partyNameOf(it.src), subs: [] } };
  }
  return { ok: false, why: it.dlna ? 'Videos vom Heimnetz-Server lassen sich nicht teilen – öffne die Datei direkt.' : 'Dieses Video lässt sich nicht teilen (Vorschau, Spiegelung oder fremdes Gerät).' };
}
function partyPlayerState() { return { playing: !V.paused && !V.ended, pos: V.currentTime || 0, rate: V.playbackRate || 1 }; }

// ------------------------------------------------------------------ Stand aus dem Hauptprozess
function partySetView(v) {
  const was = party.view;
  party.view = v || null;
  if (!v) { partyStopped(was); return; }
  party.state = v.state || party.state;
  if (Array.isArray(v.chat)) party.chat = v.chat.slice(-100);
  party.offline = false;
  partyStartTimers();
  partyBadge();
  partyRefresh();
}

function partyStopped(was) {
  // Gast: leicht angepasstes Abgleich-Tempo zurück auf das echte Tempo
  if (party.item && current === party.item && party.state && party.selfRate !== null) V.playbackRate = party.state.rate || 1;
  party.state = null; party.waiting = null; party.hostSrc = ''; party.ready = false; party.offline = false;
  partyWait(null);
  partyStopTimers();
  party.selfRate = null; party.selfSeek = null;
  partyBadge();
  if (was) partyRefresh();
}

function partyStartTimers() {
  if (!party.syncTimer) party.syncTimer = setInterval(partyTick, 400);
}
function partyStopTimers() { clearInterval(party.syncTimer); party.syncTimer = null; }

function partyBadge() {
  const b = $('#party-badge');
  if (!b) return;
  b.hidden = !party.view;
  if (!party.view) return;
  const n = (party.view.members || []).length;
  b.querySelector('span').textContent = (party.view.role === 'host' ? 'Runde' : 'Zu Gast') + ' · ' + n + (party.offline ? ' · getrennt' : '');
  b.classList.toggle('warn', !!party.offline);
}

/** Panel neu zeichnen, ohne Eingaben (Chat, Einladung) zu verlieren */
async function partyRefresh() {
  if (panel !== 'party') return;
  const keep = {};
  for (const id of ['party-chat', 'party-invite', 'party-name']) {
    const el = document.getElementById(id);
    if (el) keep[id] = { v: el.value, f: document.activeElement === el, s: el.selectionStart };
  }
  await renderPanel();
  for (const [id, k] of Object.entries(keep)) {
    const el = document.getElementById(id);
    if (!el) continue;
    el.value = k.v;
    if (k.f) { el.focus(); try { el.setSelectionRange(k.s, k.s); } catch (_) { /* egal */ } }
  }
  const log = $('#party-log');
  if (log) log.scrollTop = log.scrollHeight;
}

// ------------------------------------------------------------------ Ereignisse
flux.on('party:view', (v) => { if (v || partyIsHost()) partySetView(v); });
flux.on('party:command', partyCommand);
flux.on('party:event', ({ role, ev }) => {
  if (!ev || !party.view || party.view.role !== role) return;
  switch (ev.type) {
    case 'chat': partyChat(ev.msg); break;
    case 'react': partyFloat(ev.emoji, ev.name, ev.from); break;
    case 'state': partyOnState(ev); break;
    case 'members': case 'rights':
      if (role === 'guest') partyPull();
      break;
    case 'media': if (role === 'guest') partyPull(true); break;
    case 'offline': party.offline = true; partyBadge(); feedback('Verbindung zum Gastgeber unterbrochen – verbinde neu …', 2500); partyRefresh(); break;
    case 'online': party.offline = false; partyBadge(); feedback('Wieder verbunden', 1200); partyPull(); break;
    case 'end': partyEnded(ev); break;
    default:
  }
});

/** Gast: aktuellen Stand holen (Mitglieder, Rechte; bei neuem Video neu laden) */
async function partyPull(reload) {
  const v = await flux.party.view().catch(() => null);
  if (!v || v.role !== 'guest') return;
  const newMedia = reload || !party.view || !party.view.media || v.media.v !== party.view.media.v;
  partySetView(v);
  if (newMedia) { feedback('Neues Video: ' + v.media.title, 2200); partyLoadGuest(); }
}

function partyOnState(ev) {
  if (!ev.state) return;
  if (!party.state || ev.state.v >= party.state.v) party.state = ev.state;
  if (party.view) party.view.state = party.state;
  if (ev.action === 'wait') partyWait(ev.waiting || []);
  else partyWait(null);
  const by = ev.by || {};
  if (party.view.role === 'guest' && by.id && by.id !== partyMyId() && PARTY_ACTION[ev.action] && ev.action !== 'resume') {
    const what = ev.action === 'seek' ? 'springt zu ' + fmtTime(ev.state.pos) : ev.action === 'rate' ? 'Tempo ' + speedLabel(ev.state.rate) : PARTY_ACTION[ev.action];
    feedback(`${by.name}: ${what}`, 1300);
  }
  if (ev.action === 'resume') feedback('Alle bereit – weiter', 1200);
  party.hold = 0;
}

function partyEnded(ev) {
  const was = party.view;
  const wasItem = party.item && current === party.item;
  party.view = null;
  partyStopped(was);
  if (wasItem) {
    V.pause();
    toast(ev.kicked ? 'Du wurdest aus der Runde entfernt.' : 'Runde vorbei: ' + (ev.reason || 'Der Gastgeber hat beendet.'), { label: 'Schließen', fn: () => closeMedia(), ms: 12000 });
  }
  party.item = null;
}

/** Gastgeber: Steuerung von Gästen (oder Warten auf Puffernde) auf den eigenen Player anwenden */
function partyCommand(c) {
  if (!partyIsHost() || !c) return;
  if (current && current.src === party.hostSrc) {
    if (c.type === 'seek') V.currentTime = c.pos;
    else if (c.type === 'play') { if (Math.abs(V.currentTime - c.pos) > 0.6) V.currentTime = c.pos; V.play().catch(() => {}); } else if (c.type === 'pause') { V.pause(); if (Math.abs(V.currentTime - c.pos) > 0.6) V.currentTime = c.pos; } else if (c.type === 'rate' && c.rate > 0) V.playbackRate = c.rate;
  }
  if (c.auto && c.type === 'pause') partyWait(c.waiting || []);
  else if (c.auto && c.type === 'play') { partyWait(null); feedback('Alle bereit – weiter', 1200); } else if (c.by && c.by.id !== 'host') {
    const what = c.type === 'seek' ? 'springt zu ' + fmtTime(c.pos) : c.type === 'rate' ? 'Tempo ' + speedLabel(c.rate) : PARTY_ACTION[c.type] || c.type;
    feedback(`${c.by.name}: ${what}`, 1300);
  }
}

// ------------------------------------------------------------------ Im Bild: Chat, Reaktionen, Warten
function partyChat(msg) {
  if (!msg) return;
  if (party.chat.some((x) => x.n === msg.n)) return;
  party.chat.push(msg);
  if (party.chat.length > 100) party.chat.shift();
  partyBubble(msg);
  const log = $('#party-log');
  if (log) { log.insertAdjacentHTML('beforeend', partyMsgHtml(msg)); log.scrollTop = log.scrollHeight; }
}

function partyBubble(msg) {
  const box = $('#party-layer .pl-chat');
  if (!box || S.partyOverlay === false) return;
  const el = document.createElement('div');
  el.className = 'pl-msg' + (msg.system ? ' sys' : '');
  el.innerHTML = msg.system ? esc(msg.text) : `<b style="color:${PP.colorFor(msg.from)}">${esc(msg.name)}</b>${esc(msg.text)}`;
  box.appendChild(el);
  while (box.children.length > 6) box.firstChild.remove();
  const ms = Math.min(14000, 6000 + msg.text.length * 60);
  setTimeout(() => { el.classList.add('out'); setTimeout(() => el.remove(), 700); }, ms);
}

function partyFloat(emoji, name, from) {
  const box = $('#party-layer .pl-react');
  if (!box || !PP.REACTIONS.includes(emoji)) return;
  if (box.children.length > 24) box.firstChild.remove();
  const el = document.createElement('div');
  el.className = 'pl-float';
  el.style.left = Math.round(Math.random() * 70) + 'px';
  el.innerHTML = `${esc(emoji)}<small style="color:${PP.colorFor(from)}">${esc(name || '')}</small>`;
  box.appendChild(el);
  setTimeout(() => el.remove(), 3400);
}

function partyWait(names) {
  party.waiting = names && names.length ? names : null;
  const el = $('#party-layer .pl-wait');
  if (!el) return;
  el.hidden = !party.waiting;
  if (party.waiting) el.textContent = 'Warte auf ' + party.waiting.join(', ') + ' (lädt noch) …';
}

// ------------------------------------------------------------------ Gastgeber
async function partyStart() {
  const sh = partyShareable(current);
  if (!sh.ok) { party.msg = '✗ ' + sh.why; partyRefresh(); return; }
  party.busy = true; party.msg = ''; partyRefresh();
  try {
    const v = await flux.party.start(sh.media, partyPlayerState(), { allControl: S.partyAllControl !== false, autoWait: S.partyAutoWait !== false });
    party.hostSrc = current.src;
    partySetView(v);
    let copied = false;
    try { await navigator.clipboard.writeText(v.invite); copied = true; } catch (_) { /* kein Zugriff */ }
    feedback(copied ? 'Runde gestartet – Einladung kopiert' : 'Runde gestartet', 2200);
  } catch (e) { party.msg = '✗ ' + partyErr(e); }
  party.busy = false;
  partyRefresh();
}

function partyHostReport(force) {
  if (!partyIsHost() || !current || current.src !== party.hostSrc || !V.src && !stream) return;
  flux.party.update({ ...partyPlayerState(), force: !!force }).catch(() => {});
}

function partyHostBuffering(b) {
  if (!partyIsHost() || b === party.hostBuf) return;
  party.hostBuf = b;
  flux.party.hostStatus({ buffering: b }).catch(() => {});
}

/** nach dem Laden eines Videos (player-ui.js onMediaReady): Gastgeber teilt das neue Video, Gast bekommt Untertitel */
function partyMediaReady() {
  if (!partyIsHost() || !current || current.src === party.hostSrc) return;
  const sh = partyShareable(current);
  if (!sh.ok) { toast('Dieses Video kann nicht geteilt werden – die Gäste sehen weiter das vorige.', { ms: 6000 }); return; }
  party.hostSrc = current.src;
  flux.party.setMedia(sh.media, partyPlayerState()).then((v) => { if (v) partySetView(v); }).catch((e) => feedback('Teilen fehlgeschlagen: ' + partyErr(e), 3000));
}

// ------------------------------------------------------------------ Gast
async function partyJoin(text) {
  const inv = PP.parseInvite(text);
  if (!inv) { party.msg = '✗ Das ist keine FluxPlayer-Einladung (sie sieht so aus: http://100.x.y.z:PORT/party/…).'; partyRefresh(); return; }
  if (panel !== 'party') openPanel('party');
  party.busy = true; party.msg = ''; partyRefresh();
  try {
    const v = await flux.party.join(text);
    partySetView(v);
    feedback('Verbunden mit ' + ((v.host && v.host.name) || 'Gastgeber'), 1800);
    partyLoadGuest();
    party.invite = '';
  } catch (e) { party.msg = '✗ ' + partyErr(e); }
  party.busy = false;
  partyRefresh();
}

function partyLoadGuest() {
  const v = party.view;
  if (!v || v.role !== 'guest' || !v.mediaUrl) return;
  const item = { src: v.mediaUrl, title: v.media.title || 'Gemeinsam schauen', kind: 'url', party: true, partySubs: v.subUrls || [] };
  party.item = item;
  party.ready = false; party.ticks = 0; party.selfSeek = null; party.selfRate = null; party.nextSeek = 0; party.hold = 0;
  party.seekLatency = 0.4;
  const st = party.state || v.state;
  playList([item], 0, PP.predict(st, Date.now() + (v.offset || 0)), { exact: true, paused: !st.playing });
}

/** Abgleich (Gast), alle 400 ms */
function partyTick() {
  if (!party.view) return;
  const now = Date.now();
  if (partyIsHost()) {
    // Gastgeber: Stand regelmäßig melden (verteilt wird nur bei echter Abweichung)
    if (now - party.statusAt > 2000) { party.statusAt = now; if (!V.paused) partyHostReport(false); }
    return;
  }
  if (!partyGuestOn() || !party.state) return;
  if (now - party.clockAt > 30000) { party.clockAt = now; flux.party.clock().then((c) => { if (c && party.view) { party.view.offset = c.offset; party.view.rtt = c.rtt; } }).catch(() => {}); }
  if (now - party.statusAt > 10000) partySendStatus();
  if (V.readyState < 1 || V.error || now < party.hold) return;
  const st = party.state;
  let expected = PP.predict(st, now + (party.view.offset || 0));
  if (isFinite(V.duration) && V.duration > 0) expected = Math.min(expected, Math.max(0, V.duration - 0.05));
  if (st.playing && V.paused && !V.ended) V.play().catch(() => {});
  if (!st.playing && !V.paused) V.pause();
  if (!V.seeking && !party.buffering) {
    const adv = PP.syncAdvice(expected, V.currentTime, st.playing, st.rate);
    if (adv.seek !== null && now >= party.nextSeek) {
      // beim Abspielen so weit voraus springen, wie ein Sprung dauert
      const target = st.playing ? Math.min(adv.seek + party.seekLatency * st.rate, isFinite(V.duration) ? V.duration - 0.05 : Infinity) : adv.seek;
      party.selfSeek = target; party.seekAt = now; party.nextSeek = now + 2500;
      V.currentTime = target;
    }
    const rate = adv.seek !== null ? st.rate : adv.rate;
    if (Math.abs(V.playbackRate - rate) > 0.0005) { party.selfRate = rate; V.playbackRate = rate; }
  }
  if (++party.ticks >= 3 && V.readyState >= 2) party.ready = true;
}

function partySeekDone() {
  if (!party.seekAt || !partyGuestOn()) return;
  const took = (Date.now() - party.seekAt) / 1000;
  party.seekAt = 0;
  party.seekLatency = Math.max(0.1, Math.min(5, party.seekLatency * 0.5 + took * 0.5));
  party.nextSeek = Date.now() + 1500;
}

function partySendStatus() {
  party.statusAt = Date.now();
  flux.party.act('status', { buffering: party.buffering, pos: V.currentTime || 0 }).catch(() => {});
}

/** Bedienung durch den Gast selbst (Taste, Leiste, Medientasten …) an den Gastgeber geben */
function partyGuestUser(kind) {
  if (!partyGuestOn() || !party.ready || !party.state) return;
  const st = party.state;
  const expected = PP.predict(st, Date.now() + (party.view.offset || 0));
  let type = null;
  const payload = {};
  if (kind === 'play' && !st.playing) { type = 'play'; payload.pos = V.currentTime; } else if (kind === 'pause' && st.playing && !V.ended) { type = 'pause'; payload.pos = V.currentTime; } else if (kind === 'seeking') {
    if (party.selfSeek !== null && Math.abs(V.currentTime - party.selfSeek) < 0.35) { party.selfSeek = null; return; }
    if (Math.abs(V.currentTime - expected) < 1) return; // kleine Sprünge (Lücken im Stream) regelt der Abgleich
    type = 'seek'; payload.pos = V.currentTime;
  } else if (kind === 'rate') {
    if (party.selfRate !== null && Math.abs(V.playbackRate - party.selfRate) < 0.0005) return;
    if (Math.abs(V.playbackRate - st.rate) < 0.0005) return;
    type = 'rate'; payload.rate = V.playbackRate;
  }
  if (!type) return;
  const you = party.view.you || {};
  if (!you.control) {
    party.hold = 0; // Abgleich stellt den Stand des Gastgebers wieder her
    feedback('Nur der Gastgeber steuert gerade', 1500);
    return;
  }
  party.hold = Date.now() + 3000;
  const send = () => flux.party.act(type, payload).then((r) => {
    if (r && r.state && (!party.state || r.state.v >= party.state.v)) party.state = r.state;
    party.hold = 0;
  }).catch((e) => { party.hold = 0; feedback(partyErr(e), 2000); });
  if (type === 'seek') { clearTimeout(party.seekTimer); party.seekTimer = setTimeout(() => { payload.pos = V.currentTime; send(); }, 250); } else send();
}

function partyOnPlayer(kind) {
  if (!party.view) return;
  if (partyIsHost()) { partyHostReport(kind === 'seeking'); return; }
  partyGuestUser(kind);
}

function partyBufferingChanged(b) {
  if (partyIsHost()) { partyHostBuffering(b); return; }
  if (!partyGuestOn() || b === party.buffering) return;
  party.buffering = b;
  partySendStatus();
}

V.addEventListener('play', () => partyOnPlayer('play'));
V.addEventListener('pause', () => partyOnPlayer('pause'));
V.addEventListener('seeking', () => partyOnPlayer('seeking'));
V.addEventListener('ratechange', () => partyOnPlayer('rate'));
V.addEventListener('waiting', () => partyBufferingChanged(true));
V.addEventListener('playing', () => { partyBufferingChanged(false); partySeekDone(); });
V.addEventListener('canplay', () => { partyBufferingChanged(false); });
V.addEventListener('seeked', () => { if (V.paused) partySeekDone(); });

async function partyLeave() {
  const wasItem = party.item && current === party.item;
  const was = party.view;
  party.view = null;
  await flux.party.leave().catch(() => {});
  partyStopped(was);
  party.item = null;
  if (wasItem) closeMedia();
}

// ------------------------------------------------------------------ Panel
function partyOpened() {
  party.msg = '';
  if (!party.view) partyLoadNearby();
  else flux.party.view().then((v) => { if (v) partySetView(v); }).catch(() => {});
}

async function partyLoadNearby() {
  if (party.nearbyBusy) return;
  party.nearbyBusy = true;
  try { party.nearby = await flux.party.nearby(); } catch (_) { party.nearby = []; }
  party.nearbyBusy = false;
  partyRefresh();
}

function partyMsgHtml(m) {
  if (m.system) return `<div class="pm sys">${esc(m.text)}</div>`;
  return `<div class="pm"><b style="color:${PP.colorFor(m.from)}">${esc(m.name)}</b> ${esc(m.text)}</div>`;
}

function partyChatHtml() {
  return `<div class="sec">Chat</div><div id="party-log" class="party-log">${party.chat.map(partyMsgHtml).join('') || '<div class="pm sys">Noch keine Nachrichten.</div>'}</div>` +
    `<div class="party-row"><input id="party-chat" type="text" maxlength="${PP.MAX_CHAT}" placeholder="Nachricht … (Enter sendet)" spellcheck="true" autocomplete="off"><button class="btn small primary" data-act="party-say">${ic('chat')}Senden</button></div>` +
    `<div class="party-reacts">${PP.REACTIONS.map((e) => `<button class="react" data-act="party-react" data-e="${e}" title="Reaktion senden">${e}</button>`).join('')}</div>` +
    `<label class="switch"><div class="grow"><div>Chat im Bild</div><div class="desc">Nachrichten erscheinen kurz unten links über dem Video (Taste C öffnet den Chat)</div></div><input type="checkbox" data-set-bool="partyOverlay" ${S.partyOverlay !== false ? 'checked' : ''}></label>`;
}

function partyMembersHtml(host) {
  const v = party.view;
  return `<div class="sec">Dabei (${v.members.length})</div>` + v.members.map((m) => {
    const tags = [m.host ? 'Gastgeber' : m.own ? 'eigenes Gerät' : 'Gast', m.platform === 'android' ? 'Android' : m.platform === 'windows' ? 'Windows' : ''];
    if (!m.online) tags.push('getrennt');
    if (m.buffering) tags.push('lädt …');
    if (!m.host && !v.allControl) tags.push(m.control ? 'darf steuern' : 'schaut nur');
    const me = m.id === partyMyId() ? ' (du)' : '';
    let tail = '';
    if (host && !m.host) {
      if (!v.allControl) tail += `<button class="chip ${m.control ? 'on' : ''}" data-act="party-ctl" data-id="${esc(m.id)}" data-on="${m.control ? '0' : '1'}" title="Darf Wiedergabe steuern">${m.control ? 'Steuert' : 'Nur schauen'}</button>`;
      tail += `<button class="icon" data-act="party-kick" data-id="${esc(m.id)}" data-name="${esc(m.name)}" title="Aus der Runde entfernen">${ic('close')}</button>`;
    }
    return `<div class="party-mem"><span class="dot" style="background:${PP.colorFor(m.id)}"></span><div class="grow"><div class="name">${esc(m.name)}${me}</div><div class="meta">${esc(tags.filter(Boolean).join(' · '))}</div></div>${tail}</div>`;
  }).join('');
}

function partyHtml() {
  const v = party.view;
  const msg = party.msg ? `<div class="msg ${party.msg.startsWith('✗') ? 'err' : ''}">${esc(party.msg.replace(/^✗ /, ''))}</div>` : '';
  if (!v) {
    const sh = partyShareable(current);
    let h = `<div class="desc">Alle sehen dasselbe Video im Gleichtakt – mit Chat und Reaktionen im Bild. Läuft direkt zwischen den Geräten: im Heimnetz oder über NordVPN Meshnet / Tailscale, ohne fremden Server. Gäste sehen nur das geteilte Video, nicht deine Mediathek.</div>` + msg;
    h += `<div class="sec">Video teilen</div>`;
    if (sh.ok) {
      h += `<div class="card"><div class="t">${esc(current.title)}</div>${sh.web ? '<div class="desc">Kommt aus dem Internet – jeder Gast lädt es selbst.</div>' : '<div class="desc">Die Gäste streamen das Video von diesem PC.</div>'}` +
        `<button class="btn primary" data-act="party-start" ${party.busy ? 'disabled' : ''}>${ic('group')}Runde starten &amp; Einladung kopieren</button></div>`;
    } else h += `<div class="desc">${esc(sh.why)}</div>`;
    h += `<div class="sec">Einladung annehmen</div><div class="party-row"><input id="party-invite" type="text" placeholder="Einladung einfügen (http://…/party/…)" spellcheck="false" autocomplete="off" value="${esc(party.invite)}"><button class="btn small primary" data-act="party-join" ${party.busy ? 'disabled' : ''}>Beitreten</button></div>`;
    if (party.busy) h += `<div class="desc"><span class="spinner" style="width:14px;height:14px;border-width:2px;display:inline-block;vertical-align:middle"></span> Verbinde …</div>`;
    h += `<div class="sec">Eigene Geräte</div>`;
    if (party.nearbyBusy && !party.nearby) h += `<div class="desc">Suche laufende Runden auf gekoppelten Geräten …</div>`;
    else if (party.nearby && party.nearby.length) {
      h += party.nearby.map((n) => `<div class="party-mem"><span class="dot" style="background:${PP.colorFor(n.id)}"></span><div class="grow"><div class="name">${esc(n.name)}</div><div class="meta">${esc(n.title || 'Runde läuft')}</div></div><button class="btn small" data-act="party-join-near" data-inv="${esc(n.invite)}">Mitschauen</button></div>`).join('');
    } else h += `<div class="desc">Keine laufende Runde auf deinen gekoppelten Geräten. <button class="btn small" data-act="party-nearby">Erneut suchen</button></div>`;
    h += `<div class="sec">Dein Name in der Runde</div><div class="party-row"><input id="party-name" type="text" maxlength="${PP.MAX_NAME}" placeholder="Gerätename" value="${esc(S.partyName || '')}" spellcheck="false" autocomplete="off"><button class="btn small" data-act="party-name">Speichern</button></div>`;
    return h;
  }
  if (v.role === 'host') {
    const mesh = (v.addresses || []).filter((a) => a.mesh);
    let h = msg + `<div class="card"><div class="t">${ic('group')} ${esc(v.title || 'Runde')}</div><div class="desc">Einladung an Freunde schicken (Messenger, Mail). Sie sehen nur dieses Video – nicht deine Mediathek oder andere Dateien.</div>` +
      `<div class="party-row"><input id="party-inv-out" type="text" readonly value="${esc(v.invite)}"><button class="btn small primary" data-act="party-copy">${ic('copy')}Kopieren</button></div>` +
      `<div class="desc">Erreichbar über: ${(v.addresses || []).map((a) => `${esc(a.host)} (${a.mesh ? 'Meshnet/Tailscale' : 'Heimnetz'})`).join(', ') || 'nur dieser PC'} · Port ${v.port}</div>` +
      (mesh.length ? '' : `<div class="msg">Kein Meshnet/Tailscale aktiv: Die Einladung klappt nur im selben Heimnetz. Für Freunde woanders: NordVPN Meshnet oder Tailscale auf beiden Seiten einschalten (und euch dort verbinden), dann hier neu kopieren.</div>`) + `</div>`;
    if (party.waiting) h += `<div class="msg">Warte auf ${esc(party.waiting.join(', '))} … <button class="btn small" data-act="toggle">Trotzdem weiter</button></div>`;
    h += `<div class="sec">Rechte</div>` +
      `<label class="switch"><div class="grow"><div>Alle dürfen steuern</div><div class="desc">Pause, Spulen und Tempo für alle – aus: nur du und die Gäste, die du freigibst</div></div><input type="checkbox" data-act="party-all" ${v.allControl ? 'checked' : ''}></label>` +
      `<label class="switch"><div class="grow"><div>Bei Puffern auf alle warten</div><div class="desc">Lädt bei jemandem das Video länger als 2 s nach, halten alle kurz an</div></div><input type="checkbox" data-act="party-wait" ${v.autoWait ? 'checked' : ''}></label>`;
    h += partyMembersHtml(true) + partyChatHtml();
    h += `<div class="btn-line"><button class="btn" data-act="party-end">${ic('stop')}Runde beenden</button></div>`;
    return h;
  }
  // Gast
  const you = v.you || {};
  let h = msg + `<div class="card"><div class="t">Zu Gast bei ${esc((v.host && v.host.name) || 'Gastgeber')}</div><div class="desc">${esc(v.media ? v.media.title : '')}${v.media && v.media.url ? ' · direkt aus dem Internet' : ''}</div>` +
    `<div class="desc">${party.offline ? '⚠ Verbindung unterbrochen – verbinde neu …' : `Verbunden · Uhrenabgleich ±${Math.max(1, Math.round((v.rtt || 0) / 2))} ms`}</div>` +
    (you.control ? '' : `<div class="desc">Nur der Gastgeber (und freigegebene Gäste) steuern – du schaust mit.</div>`) + `</div>`;
  if (party.waiting) h += `<div class="msg">Warte auf ${esc(party.waiting.join(', '))} …${you.control ? ' <button class="btn small" data-act="toggle">Trotzdem weiter</button>' : ''}</div>`;
  if (party.item && current !== party.item) h += `<div class="msg">Du schaust gerade etwas anderes. <button class="btn small" data-act="party-reload">Zurück zur Runde</button></div>`;
  h += partyMembersHtml(false) + partyChatHtml();
  h += `<div class="btn-line"><button class="btn" data-act="party-leave">${ic('back')}Runde verlassen</button></div>`;
  return h;
}

/** Aktionen (aus onActionExtra); true = erledigt */
async function onPartyAction(a, d, el) {
  switch (a) {
    case 'party-start': await partyStart(); return true;
    case 'party-join': { const t = (($('#party-invite') || {}).value || '').trim(); party.invite = t; await partyJoin(t); return true; }
    case 'party-join-near': await partyJoin(d.inv); return true;
    case 'party-nearby': party.nearby = null; partyRefresh(); await partyLoadNearby(); return true;
    case 'party-copy': {
      const t = party.view && party.view.invite;
      if (!t) return true;
      try { await navigator.clipboard.writeText(t); feedback('Einladung kopiert', 1400); } catch (_) { const i = $('#party-inv-out'); if (i) { i.focus(); i.select(); } }
      return true;
    }
    case 'party-say': await partySay(); return true;
    case 'party-react': {
      const e = d.e;
      await flux.party.react(e).catch((x) => feedback(partyErr(x), 1800)); // erscheint über den Gastgeber bei allen (auch hier)
      return true;
    }
    case 'party-all': {
      const on = el.checked;
      setS({ partyAllControl: on });
      const v = await flux.party.rights({ all: on }).catch(() => null);
      if (v) partySetView(v);
      return true;
    }
    case 'party-wait': {
      const on = el.checked;
      setS({ partyAutoWait: on });
      const v = await flux.party.rights({ autoWait: on }).catch(() => null);
      if (v) partySetView(v);
      return true;
    }
    case 'party-ctl': { const v = await flux.party.rights({ id: d.id, control: d.on === '1' }).catch(() => null); if (v) partySetView(v); return true; }
    case 'party-kick': {
      const id = d.id;
      toast(`${d.name || 'Gast'} entfernen? Von diesem Gerät geht es bis zum Ende der Runde nicht mehr.`, {
        label: 'Entfernen', ms: 8000, fn: async () => { const v = await flux.party.kick(id).catch(() => null); if (v) partySetView(v); }
      });
      return true;
    }
    case 'party-end': await flux.party.end().catch(() => {}); partySetView(null); feedback('Runde beendet', 1200); return true;
    case 'party-leave': await partyLeave(); feedback('Runde verlassen', 1200); partyRefresh(); return true;
    case 'party-reload': partyLoadGuest(); return true;
    case 'party-name': { const n = (($('#party-name') || {}).value || '').trim(); setS({ partyName: n ? PP.cleanName(n) : '' }); feedback('Name gespeichert', 1000); return true; }
    default: return false;
  }
}

async function partySay() {
  const inp = $('#party-chat');
  const t = PP.cleanChat(inp ? inp.value : '');
  if (!t) return;
  try {
    const ok = await flux.party.say(t);
    if (ok && inp) inp.value = '';
  } catch (e) { feedback(partyErr(e), 2000); }
}

document.addEventListener('keydown', (e) => {
  if (e.key !== 'Enter' || e.isComposing) return;
  const id = e.target && e.target.id;
  if (id === 'party-chat') { e.preventDefault(); partySay(); } else if (id === 'party-invite') { e.preventDefault(); onPartyAction('party-join', {}); } else if (id === 'party-name') { e.preventDefault(); onPartyAction('party-name', {}); }
});
document.addEventListener('input', (e) => { if (e.target && e.target.id === 'party-invite') party.invite = e.target.value; });

// nach einem Neustart des Fensters (z. B. GPU-Absturz): laufende Runde wieder anzeigen
flux.party.view().then((v) => {
  if (!v) return;
  partySetView(v);
  if (v.role === 'guest') partyLoadGuest(); // Gast-Video wird beim Absturz-Fortsetzen bewusst nicht gemerkt (sessionData)
}).catch(() => {});
if (typeof hydrateIcons === 'function') hydrateIcons();
