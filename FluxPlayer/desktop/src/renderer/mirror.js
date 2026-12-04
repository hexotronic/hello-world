'use strict';
/* global MirrorProtocol, flux, C, V, S, setS, ensureAudio, feedback, renderPanel, panel, panelState, devices, devName, $, esc, actx, gainNode, current */
// Bildschirm live spiegeln: Senden (WebCodecs-Encoder auf dem fertigen Bild) und Empfangen (VideoDecoder + WebAudio),
// Übertragungs-Einstellungen und Info-Anzeigen.

const MP = MirrorProtocol;
let mirror = null; // aktive Sende-Spiegelung
let mirrorView = null; // aktive Empfangs-Ansicht

/** Aktuelle Übertragungs-Einstellungen (geprüft, mit Standardwerten). */
function streamS() { return MP.streamSettings(S.stream); }

// ------------------------------------------------------------------ Senden
async function startTap(m) {
  if (!actx || !gainNode) return;
  try {
    await actx.audioWorklet.addModule('player/mirror-tap.js');
    m.tap = new AudioWorkletNode(actx, 'mirror-tap', { numberOfInputs: 1, numberOfOutputs: 1, outputChannelCount: [2] });
    m.sink = actx.createGain();
    m.sink.gain.value = 0;
    gainNode.connect(m.tap).connect(m.sink).connect(actx.destination);
    m.tap.port.onmessage = (e) => {
      const f = e.data.pcm;
      const pcm = new Int16Array(f.length);
      for (let i = 0; i < f.length; i++) pcm[i] = Math.max(-32768, Math.min(32767, Math.round(f[i] * 32767)));
      // Zeitstempel = wann dieser Ton aus dem Lautsprecher kommt (gleiche Uhr wie die Bilder) -> lippensynchron beim Empfänger
      let heard = performance.now();
      const o = actx.getOutputTimestamp ? actx.getOutputTimestamp() : null;
      if (o && o.contextTime > 0 && o.performanceTime > 0) heard = o.performanceTime + (e.data.t - o.contextTime) * 1000;
      flux.mirror.audio(Math.round(heard * 1000), new Uint8Array(pcm.buffer));
    };
    m.audio = { rate: actx.sampleRate, channels: 2, format: 's16le' };
  } catch (e) { console.warn('Ton-Abgriff nicht möglich', e); }
}

function stopTap(m) {
  try { if (m.tap) { gainNode.disconnect(m.tap); m.tap.disconnect(); m.sink.disconnect(); } } catch (_) { /* egal */ }
  m.tap = null;
  m.audio = null;
}

function sendMirrorConfig(m) {
  flux.mirror.config({
    video: { codec: m.cfg.codec.startsWith('avc') ? 'avc' : 'vp8', width: m.w, height: m.h, fps: m.st.fps, bitrate: m.cfg.bitrate },
    audio: m.audio, title: current ? current.title : 'FluxPlayer'
  });
}

function setEncoderSize(m, cfg) {
  m.cfg = cfg;
  m.w = cfg.width;
  m.h = cfg.height;
  m.off = new OffscreenCanvas(m.w, m.h);
  m.ctx = m.off.getContext('2d', { alpha: false });
  m.gov = new MP.BitrateGovernor(cfg.bitrate, Math.min(2_000_000, cfg.bitrate));
}

async function startMirror(deviceId) {
  if (!('VideoEncoder' in window)) throw new Error('Live-Kodierung wird nicht unterstützt.');
  if (mirror) await stopMirror();
  ensureAudio();
  const st = streamS();
  const cfg = await MP.pickEncoderConfig(C.width, C.height, st);
  const { key } = await flux.mirror.start(current ? current.title : 'FluxPlayer');
  const m = {
    key, st, frames: 0, needKey: true, last: 0, clients: 0, targets: [], tick: 0, prevCall: 0, renderMs: 16.7, lastKey: 0, audio: null,
    stats: { enc: new MP.RateMeter(), bytes: new MP.RateMeter(), keyframes: 0, skipped: 0, backlog: 0, started: performance.now() }
  };
  setEncoderSize(m, cfg);
  m.encoder = new VideoEncoder({
    output: (chunk) => {
      const data = new Uint8Array(chunk.byteLength);
      chunk.copyTo(data);
      const now = performance.now();
      m.stats.enc.add(now);
      m.stats.bytes.add(now, data.length);
      if (chunk.type === 'key') m.stats.keyframes++;
      flux.mirror.video(chunk.timestamp, chunk.type === 'key', data);
    },
    error: (e) => { feedback('Spiegelung: ' + e.message, 4000); stopMirror(); }
  });
  m.encoder.configure(cfg);
  // Ton nach Lautstärke/Lippensynchron-Verzögerung abgreifen
  if (st.sendAudio) await startTap(m);
  sendMirrorConfig(m);
  mirror = m;
  if (deviceId) {
    try {
      await inviteMirror(deviceId);
    } catch (e) {
      await stopMirror(); // ohne Empfänger nicht weiterkodieren
      throw e;
    }
  }
  dirtyFrame();
  updateMirrorBadge();
  return m;
}

/** Geänderte Einstellungen sofort auf eine laufende Spiegelung anwenden. */
async function applyMirrorSettings() {
  const m = mirror;
  if (!m) return;
  const st = streamS();
  const old = m.st;
  m.st = st;
  const enc = ['fps', 'resolution', 'bitrate', 'codec', 'encoderMode'].some((k) => old[k] !== st[k]);
  if (enc) {
    let cfg;
    try { cfg = await MP.pickEncoderConfig(C.width, C.height, st); } catch (e) { feedback(e.message, 4000); m.st = old; return; }
    if (mirror !== m) return;
    setEncoderSize(m, cfg);
    try { m.encoder.configure(cfg); } catch (e) { feedback('Spiegelung: ' + e.message, 4000); }
    m.needKey = true;
  }
  if (st.sendAudio && !m.tap) await startTap(m);
  else if (!st.sendAudio && m.tap) stopTap(m);
  if (enc || old.sendAudio !== st.sendAudio) sendMirrorConfig(m);
  dirtyFrame();
}

async function inviteMirror(deviceId) {
  if (!mirror) throw new Error('Keine Spiegelung aktiv.');
  await flux.mirror.invite(deviceId);
  if (!mirror.targets.includes(deviceId)) mirror.targets.push(deviceId);
  panelState.msg = '✓ Spiegelt an ' + devName(deviceId);
}

async function stopMirror() {
  const m = mirror;
  if (!m) return;
  mirror = null;
  try { m.encoder.close(); } catch (_) { /* schon zu */ }
  stopTap(m);
  await flux.mirror.stop();
  updateMirrorBadge();
  if (panel === 'cast') renderPanel();
}

function dirtyFrame() { if (typeof window.markDirty === 'function') window.markDirty(); }

/** Nach jedem gezeichneten Bild aufgerufen (app.js). */
function mirrorCapture(now) {
  const m = mirror;
  if (!m || m.encoder.state !== 'configured') return;
  // gleichmäßiger Takt: jedes N-te gezeichnete Bild (144 Hz bei 60 fps -> jedes 3. = 48 fps) statt zeitbasiert
  const dt = now - m.prevCall;
  m.prevCall = now;
  if (dt > 2 && dt < 100) m.renderMs = m.renderMs * 0.9 + dt * 0.1;
  const stride = dt >= 100 ? 1 : MP.mirrorStride(1000 / m.renderMs, m.st.fps);
  if (++m.tick % stride !== 0 && !m.needKey) return;
  if (m.encoder.encodeQueueSize > 2) { m.stats.skipped++; return; } // Encoder überlastet -> Bild auslassen
  m.last = now;
  m.ctx.drawImage(C, 0, 0, m.w, m.h);
  const frame = new VideoFrame(m.off, { timestamp: Math.round(now * 1000) });
  // Schlüsselbilder sind groß (Lastspitze im WLAN) -> nur im eingestellten Abstand oder auf Anfrage der Empfänger
  const key = m.needKey || now - m.lastKey > m.st.keyframeSec * 1000;
  if (key) m.lastKey = now;
  m.needKey = false;
  m.encoder.encode(frame, { keyFrame: key });
  frame.close();
  m.frames++;
}

function updateMirrorBadge() {
  const b = $('#live-badge');
  if (!b) return;
  const share = typeof screenShare !== 'undefined' ? screenShare : null;
  b.hidden = !mirror && !share;
  if (mirror) b.textContent = `● LIVE${mirror.clients ? ' · ' + mirror.clients : ''}`;
  else if (share) b.textContent = share.control ? '● LIVE · gesteuert' : '● LIVE · Bildschirm';
}

flux.on('mirror:need-key', () => { if (mirror) { mirror.needKey = true; dirtyFrame(); } });
// Stau beim Empfänger: Bitrate anpassen statt Bilder zu verwerfen
flux.on('mirror:backlog', (bytes) => {
  const m = mirror;
  if (!m || m.encoder.state !== 'configured') return;
  m.stats.backlog = bytes;
  if (!m.st.adaptive) return;
  const rate = m.gov.update(bytes, performance.now());
  if (rate) {
    m.cfg = { ...m.cfg, bitrate: rate };
    try { m.encoder.configure(m.cfg); m.needKey = true; } catch (_) { /* nächstes Mal */ }
  }
});
flux.on('mirror:clients', (n) => {
  if (!mirror) return;
  mirror.clients = n;
  updateMirrorBadge();
  if (panel === 'cast') renderPanel();
});

// ------------------------------------------------------------------ Empfangen
async function openMirrorView(info) {
  closeMirrorView(true);
  const el = $('#mirror');
  const canvas = $('#mirror-canvas');
  const ctx2d = canvas.getContext('2d', { alpha: false });
  const st = streamS();
  const view = {
    abort: new AbortController(), decoder: null, decoded: 0, audioPackets: 0, from: info.from, title: info.title, url: info.url, ended: false,
    waitKey: true, keyRequests: 0, st, cfg: null, audioCfg: null, state: 'Verbinde…', started: performance.now(), connectedAt: 0,
    stats: { rx: new MP.RateMeter(), shown: new MP.RateMeter(), bytes: new MP.RateMeter(), audio: new MP.RateMeter(), keyframes: 0, lastKey: 0, skipped: 0, late: 0, discarded: 0, resets: 0, audioDropped: 0 }
  };
  mirrorView = view;
  if (!V.paused) V.pause();
  el.hidden = false;
  view.remote = !!info.input;
  view.platform = info.platform;
  view.remoteReady = info.ready === false ? false : undefined;
  if (info.input && typeof attachRemoteInput === 'function') view.detach = attachRemoteInput(view, info);
  if (!view.remote) canvas.style.objectFit = st.fit === 'cover' ? 'cover' : 'contain';
  const label = () => (info.kind === 'screen' ? (view.remote ? '🖱 Fernsteuerung: ' : 'Bildschirm von ') + info.from : `Live von ${info.from}`);
  $('#mirror-title').textContent = label() + (info.title && info.kind !== 'screen' ? ' – ' + info.title : '');
  const setState = (t) => { view.state = t; $('#mirror-state').textContent = t; };
  setState('Verbinde…');
  let actxM = null;
  let nextTime = 0;
  // Ausgleichspuffer: Bilder nach Sender-Zeitstempel gleichmäßig anzeigen statt sofort (WLAN-Schwankungen)
  const clock = new MP.PlayoutClock(MP.clockOptions(st));
  view.clock = clock;
  const queue = []; // {frame, due}
  view.queue = queue;
  const show = () => {
    if (mirrorView !== view) { for (const q of queue) q.frame.close(); queue.length = 0; return; }
    const now = performance.now();
    let pick = null;
    if (view.st.dropLate) {
      // alle fälligen Bilder: nur das neueste zeigen (Verzögerung bleibt klein)
      while (queue.length && queue[0].due <= now) {
        if (pick) { pick.frame.close(); view.stats.skipped++; }
        pick = queue.shift();
      }
    } else if (queue.length && queue[0].due <= now) {
      pick = queue.shift(); // jedes Bild zeigen, auch verspätet (holt langsam auf)
    }
    if (pick) {
      const f = pick.frame;
      if (now - pick.due > 34) view.stats.late++;
      if (canvas.width !== f.displayWidth || canvas.height !== f.displayHeight) { canvas.width = f.displayWidth; canvas.height = f.displayHeight; }
      ctx2d.drawImage(f, 0, 0);
      f.close();
      view.decoded++;
      view.stats.shown.add(now);
      if (view.decoded === 1) setState(info.kind === 'screen' && !view.remote && info.platform ? 'nur ansehen' : view.remote && view.remoteReady === false ? 'Steuerung wartet' : '');
    }
    requestAnimationFrame(show);
  };
  requestAnimationFrame(show);
  // Nach verworfenen Bildern sofort ein Schlüsselbild anfordern (sonst bis zum nächsten regulären warten)
  let lastKeyReq = 0;
  const requestKey = () => {
    view.waitKey = true;
    const now = performance.now();
    if (now - lastKeyReq < 500) return;
    lastKeyReq = now;
    view.keyRequests++;
    fetch(info.url + '/key', { method: 'POST', signal: view.abort.signal }).catch(() => {});
  };
  const parser = new MP.MirrorParser();
  const handle = (p) => {
    if (p.type === 'C') {
      view.cfg = p.config.video;
      view.audioCfg = p.config.audio;
      if (p.config.remote && view.remote) {
        // das geteilte Gerät meldet, ob Eingaben gerade wirklich ausgeführt werden (Handy: Bedienungshilfe an?)
        const was = view.remoteReady;
        view.remoteReady = p.config.remote.ready !== false;
        const note = $('#mirror-note');
        clearTimeout(view.noteTimer);
        note.classList.toggle('ok', view.remoteReady);
        if (!view.remoteReady) {
          note.textContent = p.config.remote.note || 'Steuerung am Gerät noch nicht aktiv.';
          note.hidden = false;
          setState('Steuerung wartet');
        } else if (was === false) {
          // kurz bestätigen (über der Live-Ansicht – die normale Rückmeldung läge dahinter)
          setState('');
          note.textContent = '✓ Steuerung aktiv';
          note.hidden = false;
          view.noteTimer = setTimeout(() => { if (mirrorView === view) note.hidden = true; }, 2500);
        } else note.hidden = true;
      }
      if (p.config.title && info.kind !== 'screen') $('#mirror-title').textContent = `${label()} – ${p.config.title}`;
      if (view.decoder) { try { view.decoder.close(); } catch (_) { /* egal */ } view.decoder = null; }
      view.waitKey = true;
    } else if (p.type === 'V') {
      const now = performance.now();
      view.stats.rx.add(now);
      if (p.key) { view.stats.keyframes++; view.stats.lastKey = now; }
      if (!view.decoder) {
        if (!p.key || !view.cfg) return;
        view.decoder = new VideoDecoder({
          output: (frame) => {
            const due = clock.time(frame.timestamp) ?? performance.now();
            queue.push({ frame, due });
            if (queue.length > 30) { queue.shift().frame.close(); view.stats.discarded++; } // Notbremse
          },
          error: (e) => { setState('Fehler: ' + e.message); view.decoder = null; view.stats.resets++; requestKey(); }
        });
        const codec = view.cfg.codec === 'avc' ? MP.avcCodecString(p.frame) : 'vp8';
        view.codec = codec;
        view.decoder.configure({ codec, optimizeForLatency: true, hardwareAcceleration: 'no-preference' });
      }
      // Rückstand? Dann bis zum nächsten Schlüsselbild nichts dekodieren (geringe Verzögerung)
      if (view.decoder.decodeQueueSize > 6 && !p.key) { view.stats.discarded++; requestKey(); return; }
      if (view.waitKey && !p.key) { view.stats.discarded++; return; }
      view.waitKey = false;
      clock.arrive(p.ts, now);
      view.decoder.decode(new EncodedVideoChunk({ type: p.key ? 'key' : 'delta', timestamp: p.ts, data: p.frame }));
    } else if (p.type === 'A' && view.audioCfg) {
      view.audioPackets++;
      view.stats.audio.add(performance.now());
      if (!view.st.playAudio) return;
      const ac = view.audioCfg;
      if (!actxM) { actxM = new AudioContext(); view.actx = actxM; }
      const ch = ac.channels || 2;
      const s16 = new Int16Array(p.data.buffer, p.data.byteOffset, Math.floor(p.data.byteLength / 2));
      const frames = Math.floor(s16.length / ch);
      if (!frames) return;
      const buf = actxM.createBuffer(ch, frames, ac.rate);
      for (let c = 0; c < ch; c++) {
        const out = buf.getChannelData(c);
        for (let i = 0; i < frames; i++) out[i] = s16[i * ch + c] / 32768;
      }
      // Ton im selben Takt wie das Bild (gemeinsame Uhr) – lückenlos aneinander, bei Abweichung neu ausrichten
      const now = actxM.currentTime;
      const due = (clock.time(p.ts) ?? clock.arrive(p.ts, performance.now())) + view.st.audioOffsetMs;
      let at = now + (due - performance.now()) / 1000;
      const ahead = nextTime - now;
      if (Math.abs(at - nextTime) < 0.04 || (at < nextTime && ahead < 0.3)) at = nextTime; // lückenlos, nie überlappend
      else if (at < nextTime) { view.stats.audioDropped++; return; } // viel zu viel Ton vorgemerkt -> Stück auslassen
      if (at < now + 0.01) at = now + 0.01;
      const src = actxM.createBufferSource();
      src.buffer = buf;
      src.connect(actxM.destination);
      src.start(at);
      nextTime = at + buf.duration;
    } else if (p.type === 'E') {
      view.ended = true;
      setState('Spiegelung beendet');
      setTimeout(() => { if (mirrorView === view) closeMirrorView(); }, 1500);
    }
  };
  try {
    const res = await fetch(info.url, { signal: view.abort.signal, cache: 'no-store' });
    if (!res.ok) throw new Error(res.status === 404 ? 'Spiegelung ist schon beendet.' : 'Fehler ' + res.status);
    view.connectedAt = performance.now();
    const reader = res.body.getReader();
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      view.stats.bytes.add(performance.now(), value.byteLength);
      for (const p of parser.push(value)) handle(p);
      if (view.ended) break;
    }
    if (!view.ended && mirrorView === view) setState('Verbindung beendet');
  } catch (e) {
    if (mirrorView === view && e.name !== 'AbortError') setState('Verbindung unterbrochen: ' + e.message);
  }
}

/** Empfangs-Einstellungen sofort übernehmen (Puffer, Ton, Bild). */
function applyViewSettings() {
  const v = mirrorView;
  if (!v) return;
  v.st = streamS();
  const o = MP.clockOptions(v.st);
  v.clock.setLimits(o.min, o.max);
  if (!v.remote) $('#mirror-canvas').style.objectFit = v.st.fit === 'cover' ? 'cover' : 'contain';
}

function closeMirrorView(silent) {
  const v = mirrorView;
  mirrorView = null;
  if (v) {
    try { if (v.detach) v.detach(); } catch (_) { /* egal */ }
    try { v.abort.abort(); } catch (_) { /* egal */ }
    try { if (v.decoder) v.decoder.close(); } catch (_) { /* egal */ }
    try { if (v.actx) v.actx.close(); } catch (_) { /* egal */ }
  }
  $('#mirror').hidden = true;
  $('#mirror-info').hidden = true;
  $('#mirror-note').hidden = true;
  if (!silent) dirtyFrame();
}

flux.on('lan:mirror', (info) => {
  openMirrorView(info);
  feedback('Live-Bild von ' + info.from, 2000);
});

// ------------------------------------------------------------------ Info-Anzeigen
const fmtRate = (bps) => (bps >= 1e6 ? (bps / 1e6).toFixed(1) + ' Mbit/s' : Math.round(bps / 1e3) + ' kbit/s');
const fmtDur = (ms) => { const s = Math.floor(ms / 1000); return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`; };
const codecName = (c) => (!c ? '–' : c.startsWith('avc') ? 'H.264 (' + c + ')' : c.toUpperCase());
const PRESET_NAMES = { latency: 'Geringe Latenz', balanced: 'Ausgewogen', smooth: 'Flüssig', quality: 'Beste Qualität', custom: 'Eigene' };

function kvTable(groups) {
  return groups.filter(Boolean).map(([title, rows]) => `<div class="kv-sec">${esc(title)}</div><table class="kv">${rows.filter(Boolean).map(([k, v, warn]) => `<tr><td>${esc(k)}</td><td class="${warn ? 'warn' : ''}">${esc(String(v))}</td></tr>`).join('')}</table>`).join('');
}

/** Live-Werte der empfangenen Übertragung. */
function receiveInfo(v) {
  const now = performance.now();
  const s = v.stats;
  const st = v.st;
  const cfg = v.cfg || {};
  const rx = s.rx.rate(now);
  const shown = s.shown.rate(now);
  return [
    ['Verbindung', [
      ['Von', v.from],
      ['Status', v.state || (v.ended ? 'Beendet' : 'Verbunden')],
      ['Dauer', v.connectedAt ? fmtDur(now - v.connectedAt) : '–'],
      ['Adresse', (v.url || '').replace(/\/mirror\/.*/, '')]
    ]],
    ['Video', [
      ['Codec', codecName(v.codec)],
      ['Auflösung', cfg.width ? `${cfg.width}×${cfg.height}` : '–'],
      ['Sender-fps (Ziel)', cfg.fps || '–'],
      ['Empfangen', rx.toFixed(1) + ' fps', cfg.fps && rx < cfg.fps * 0.8],
      ['Angezeigt', shown.toFixed(1) + ' fps', cfg.fps && shown < cfg.fps * 0.8],
      ['Datenrate', fmtRate(s.bytes.rate(now) * 8)],
      ['Ziel-Bitrate (Sender)', cfg.bitrate ? fmtRate(cfg.bitrate) : '–'],
      ['Schlüsselbilder', `${s.keyframes}${s.lastKey ? ` (zuletzt vor ${((now - s.lastKey) / 1000).toFixed(0)} s)` : ''}`]
    ]],
    ['Puffer', [
      ['Modus', st.bufferMode === 'fixed' ? `Fest ${st.bufferMs} ms` : `Automatisch ${st.bufferMin}–${st.bufferMax} ms`],
      ['Aktuell', Math.round(v.clock.delay) + ' ms'],
      ['Wartende Bilder', v.queue ? v.queue.length : 0],
      ['Verspätete Bilder', st.dropLate ? 'überspringen' : 'trotzdem zeigen']
    ]],
    ['Aussetzer', [
      ['Übersprungen (veraltet)', s.skipped, s.skipped > 0],
      ['Verspätet angezeigt', s.late, s.late > 0],
      ['Verworfen (Rückstand)', s.discarded, s.discarded > 0],
      ['Schlüsselbild angefordert', v.keyRequests, v.keyRequests > 0],
      ['Decoder neu gestartet', s.resets, s.resets > 0]
    ]],
    v.remote ? ['Fernsteuerung', [['Gesendete Eingaben', v.inputEvents || 0], ['Gerät', v.platform === 'android' ? 'Android' : 'PC']]] : null,
    ['Ton', [
      ['Format', v.audioCfg ? `${(v.audioCfg.rate / 1000).toFixed(1)} kHz, ${v.audioCfg.channels} Kanäle` : 'kein Ton'],
      ['Pakete', s.audio.rate(now).toFixed(0) + ' /s'],
      ['Wiedergabe', st.playAudio ? 'an' : 'aus'],
      ['Ton-Versatz', (st.audioOffsetMs > 0 ? '+' : '') + st.audioOffsetMs + ' ms'],
      ['Ausgelassen', s.audioDropped, s.audioDropped > 0]
    ]]
  ];
}

/** Live-Werte der eigenen Spiegelung (Sender). */
function sendInfo(m) {
  const now = performance.now();
  const s = m.stats;
  const enc = s.enc.rate(now);
  return [
    ['Senden', [
      ['Profil', PRESET_NAMES[m.st.preset] || m.st.preset],
      ['Empfänger', m.clients],
      ['Dauer', fmtDur(now - s.started)],
      ['Codec', codecName(m.cfg.codec) + (m.cfg.latencyMode === 'quality' ? ', Qualität' : ', Echtzeit')],
      ['Auflösung', `${m.w}×${m.h}`],
      ['Bildrate', `${enc.toFixed(1)} / ${m.st.fps} fps`, enc < m.st.fps * 0.7 && enc > 0],
      ['Bitrate Ziel', fmtRate(m.cfg.bitrate) + (m.st.adaptive ? ' (automatisch)' : '')],
      ['Bitrate tatsächlich', fmtRate(s.bytes.rate(now) * 8)],
      ['Schlüsselbilder', `${s.keyframes} (alle ${m.st.keyframeSec} s + auf Anfrage)`],
      ['Ausgelassen (Encoder voll)', s.skipped, s.skipped > 0],
      ['Stau im Netz', Math.round(s.backlog / 1024) + ' KB', s.backlog > 400000],
      ['Ton', m.audio ? `${(m.audio.rate / 1000).toFixed(1)} kHz` : 'aus']
    ]]
  ];
}

function toggleMirrorInfo() {
  const box = $('#mirror-info');
  box.hidden = !box.hidden;
  refreshInfo();
}

function refreshInfo() {
  const box = $('#mirror-info');
  if (box && !box.hidden && mirrorView) box.innerHTML = `<div class="kv-head"><b>Stream-Info</b><button class="icon" data-act="mirror-info" title="Schließen">✕</button></div>` + kvTable(receiveInfo(mirrorView));
  const sbox = document.getElementById('mirror-send-info');
  if (sbox && mirror) sbox.innerHTML = kvTable(sendInfo(mirror));
}
setInterval(refreshInfo, 500);

// ------------------------------------------------------------------ Einstellungen „Übertragung“
function setStream(next) {
  setS({ stream: next });
  applyMirrorSettings();
  applyViewSettings();
}

function streamHtml() {
  const st = streamS();
  const chipS = (key, value, label) => `<button class="chip ${st[key] === value ? 'on' : ''}" data-act="stream-set" data-key="${key}" data-value="${esc(JSON.stringify(value))}">${label}</button>`;
  const swS = (key, title, desc) => `<label class="switch"><div class="grow"><div>${title}</div>${desc ? `<div class="desc">${desc}</div>` : ''}</div><input type="checkbox" data-stream-bool="${key}" ${st[key] ? 'checked' : ''}></label>`;
  const slider = (key, title, min, max, step, fmt) => `<div class="sec">${title}: <span id="stream-${key}-lbl">${fmt(st[key])}</span></div><div class="slider-row"><input type="range" min="${min}" max="${max}" step="${step}" value="${st[key]}" data-stream-num="${key}"></div>`;
  let h = `<div class="desc">Wie die Live-Spiegelung übertragen wird. Senden-Werte gelten, wenn <b>dieser PC</b> sein Bild schickt (sofort, auch während der Übertragung); Empfangen-Werte, wenn dieser PC ein Live-Bild zeigt. Das Handy hat eigene Einstellungen.</div>`;
  h += `<div class="sec">Profil</div><div class="chips">` + ['latency', 'balanced', 'smooth', 'quality'].map((p) => `<button class="chip ${st.preset === p ? 'on' : ''}" data-act="stream-preset" data-value="${p}">${PRESET_NAMES[p]}</button>`).join('') +
    (st.preset === 'custom' ? `<button class="chip on">Eigene</button>` : '') + `</div>`;
  h += `<div class="desc">Geringe Latenz: kleiner Puffer, 720p · Ausgewogen: Standard · Flüssig: großer Puffer, jedes Bild wird gezeigt · Beste Qualität: Originalauflösung, höhere Bitrate</div>`;

  h += `<div class="sec big">Senden (dieser PC)</div>`;
  h += `<div class="sec">Bildrate</div><div class="chips">` + MP.STREAM_CHOICES.fps.map((f) => chipS('fps', f, f + ' fps')).join('') + `</div>`;
  h += `<div class="desc">Höchstens so viele Bilder pro Sekunde; bei 120/144-Hz-Monitoren wird gleichmäßig jedes 2./3. Bild genommen.</div>`;
  h += `<div class="sec">Auflösung</div><div class="chips">` + MP.STREAM_CHOICES.resolution.map((r) => chipS('resolution', r, r ? (r === 2160 ? '4K' : r + 'p') : 'Original')).join('') + `</div>`;
  h += slider('bitrate', 'Bitrate', 0, 80, 1, (v) => (v ? v + ' Mbit/s' : 'Automatisch (' + fmtRate(MP.autoBitrate(...MP.encodeSize(C.width || 1920, C.height || 1080, st.resolution), st.fps, st.encoderMode)) + ')'));
  h += swS('adaptive', 'Bitrate automatisch anpassen', 'Bei Stau im WLAN runter, bei ruhiger Leitung wieder hoch');
  h += slider('keyframeSec', 'Schlüsselbild-Abstand', 1, 30, 1, (v) => v + ' s');
  h += `<div class="desc">Schlüsselbilder sind groß (Lastspitzen). Größerer Abstand = gleichmäßiger; Empfänger fordern bei Bedarf ohnehin eins an.</div>`;
  h += `<div class="sec">Codec</div><div class="chips">${chipS('codec', 'auto', 'Automatisch')}${chipS('codec', 'h264', 'H.264')}${chipS('codec', 'vp8', 'VP8 (Software)')}</div>`;
  h += `<div class="sec">Encoder</div><div class="chips">${chipS('encoderMode', 'realtime', 'Echtzeit')}${chipS('encoderMode', 'quality', 'Qualität')}</div>`;
  h += swS('sendAudio', 'Ton übertragen', '');

  h += `<div class="sec big">Empfangen (Anzeige auf diesem PC)</div>`;
  h += `<div class="sec">Puffer</div><div class="chips">${chipS('bufferMode', 'auto', 'Automatisch')}${chipS('bufferMode', 'fixed', 'Fest')}</div>`;
  if (st.bufferMode === 'fixed') {
    h += slider('bufferMs', 'Puffer', 0, 1000, 5, (v) => v + ' ms');
    h += `<div class="desc">Feste Verzögerung. Mehr Puffer = robuster gegen WLAN-Schwankungen, aber träger.</div>`;
  } else {
    h += slider('bufferMs', 'Start', 0, 1000, 5, (v) => v + ' ms');
    h += slider('bufferMin', 'Minimum', 0, 1000, 5, (v) => v + ' ms');
    h += slider('bufferMax', 'Maximum', 20, 2000, 10, (v) => v + ' ms');
    h += `<div class="desc">Wächst bei verspäteten Bildern bis zum Maximum und schrumpft bei ruhigem Netz langsam bis zum Minimum.</div>`;
  }
  h += swS('dropLate', 'Verspätete Bilder überspringen', 'An: geringe Verzögerung. Aus: jedes Bild wird gezeigt, holt nach Aussetzern langsam auf');
  h += slider('audioOffsetMs', 'Ton-Versatz', -500, 500, 5, (v) => (v > 0 ? '+' : '') + v + ' ms' + (v > 0 ? ' (Ton später)' : v < 0 ? ' (Ton früher)' : ''));
  h += swS('playAudio', 'Ton abspielen', '');
  h += `<div class="sec">Bild</div><div class="chips">${chipS('fit', 'contain', 'Einpassen')}${chipS('fit', 'cover', 'Füllen (Ränder abschneiden)')}</div>`;
  h += `<div style="margin-top:14px"><button class="btn small" data-act="stream-preset" data-value="balanced">Auf Standard zurücksetzen</button></div>`;
  return h;
}

/** Schieberegler: Wert live speichern und Beschriftung aktualisieren (Panel erst beim Loslassen neu zeichnen). */
function streamInput(el) {
  const key = el.dataset.streamNum;
  const next = MP.setStreamValue(streamS(), key, +el.value);
  S.stream = next; // ohne setS: kein Neuzeichnen beim Ziehen
  const lbl = document.getElementById('stream-' + key + '-lbl');
  if (lbl) lbl.textContent = key === 'bitrate' ? (next.bitrate ? next.bitrate + ' Mbit/s' : 'Automatisch') : key === 'keyframeSec' ? next[key] + ' s' : (key === 'audioOffsetMs' && next[key] > 0 ? '+' : '') + next[key] + ' ms';
}

function streamAction(act, d) {
  if (act === 'stream-preset') setStream(MP.applyStreamPreset(streamS(), d.value));
  else if (act === 'stream-set') setStream(MP.setStreamValue(streamS(), d.key, JSON.parse(d.value)));
  else if (act === 'stream-bool') setStream(MP.setStreamValue(streamS(), d.key, d.value));
  else if (act === 'stream-commit') setStream(streamS());
  renderPanel();
}

window.mirrorState = () => ({
  sending: mirror ? { frames: mirror.frames, clients: mirror.clients, codec: mirror.cfg.codec, size: [mirror.w, mirror.h], fps: mirror.st.fps, bitrate: mirror.cfg.bitrate } : null,
  receiving: mirrorView ? { decoded: mirrorView.decoded, audio: mirrorView.audioPackets, ended: mirrorView.ended, bufferMs: mirrorView.clock ? Math.round(mirrorView.clock.delay) : null, keyRequests: mirrorView.keyRequests, codec: mirrorView.codec } : null
});
