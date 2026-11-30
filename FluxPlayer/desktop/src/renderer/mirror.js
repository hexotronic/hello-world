'use strict';
/* global MirrorProtocol, flux, C, V, R, ensureAudio, feedback, renderPanel, panel, panelState, devices, devName, $, esc, actx, gainNode, current */
// Bildschirm live spiegeln: Senden (WebCodecs-Encoder auf dem fertigen Bild) und Empfangen (VideoDecoder + WebAudio).

const MIRROR_FPS = 60;
let mirror = null; // aktive Sende-Spiegelung
let mirrorView = null; // aktive Empfangs-Ansicht

// ------------------------------------------------------------------ Senden
async function pickEncoderConfig(w, h) {
  const base = { width: w, height: h, bitrate: w * h > 1.5e6 ? 12_000_000 : 8_000_000, framerate: MIRROR_FPS, latencyMode: 'realtime' };
  const tries = [
    { ...base, codec: 'avc1.64002A', avc: { format: 'annexb' }, hardwareAcceleration: 'prefer-hardware' },
    { ...base, codec: 'avc1.64002A', avc: { format: 'annexb' } },
    { ...base, codec: 'avc1.42E02A', avc: { format: 'annexb' } },
    { ...base, codec: 'vp8', bitrate: 6_000_000 }
  ];
  for (const cfg of tries) {
    try { if ((await VideoEncoder.isConfigSupported(cfg)).supported) return cfg; } catch (_) { /* nächste */ }
  }
  throw new Error('Diese Grafikkarte/Windows-Version kann kein Live-Video kodieren.');
}

function encoderSize() {
  let w = C.width;
  let h = C.height;
  const k = Math.min(1, 1920 / w, 1080 / h);
  w = Math.max(64, Math.round(w * k / 2) * 2);
  h = Math.max(64, Math.round(h * k / 2) * 2);
  return [w, h];
}

async function startMirror(deviceId) {
  if (!('VideoEncoder' in window)) throw new Error('Live-Kodierung wird nicht unterstützt.');
  if (mirror) await stopMirror();
  ensureAudio();
  const [w, h] = encoderSize();
  const cfg = await pickEncoderConfig(w, h);
  const { key } = await flux.mirror.start(current ? current.title : 'FluxPlayer');
  const m = {
    key, w, h, cfg, frames: 0, needKey: true, last: 0, clients: 0, targets: [], off: new OffscreenCanvas(w, h),
    tick: 0, prevCall: 0, renderMs: 16.7, lastKey: 0, gov: new MirrorProtocol.BitrateGovernor(cfg.bitrate)
  };
  m.ctx = m.off.getContext('2d', { alpha: false });
  m.encoder = new VideoEncoder({
    output: (chunk) => {
      const data = new Uint8Array(chunk.byteLength);
      chunk.copyTo(data);
      flux.mirror.video(chunk.timestamp, chunk.type === 'key', data);
    },
    error: (e) => { feedback('Spiegelung: ' + e.message, 4000); stopMirror(); }
  });
  m.encoder.configure(cfg);
  // Ton nach Lautstärke/Lippensynchron-Verzögerung abgreifen
  let audio = null;
  if (actx && gainNode) {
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
      audio = { rate: actx.sampleRate, channels: 2, format: 's16le' };
    } catch (e) { console.warn('Ton-Abgriff nicht möglich', e); }
  }
  flux.mirror.config({ video: { codec: cfg.codec.startsWith('avc') ? 'avc' : 'vp8', width: w, height: h, fps: MIRROR_FPS }, audio, title: current ? current.title : 'FluxPlayer' });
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
  try { if (m.tap) { gainNode.disconnect(m.tap); m.tap.disconnect(); m.sink.disconnect(); } } catch (_) { /* egal */ }
  await flux.mirror.stop();
  updateMirrorBadge();
  if (panel === 'cast') renderPanel();
}

function dirtyFrame() { if (typeof window.markDirty === 'function') window.markDirty(); }

/** Nach jedem gezeichneten Bild aufgerufen (app.js). */
function mirrorCapture(now) {
  const m = mirror;
  if (!m || m.encoder.state !== 'configured') return;
  // gleichmäßiger Takt: jedes N-te gezeichnete Bild (144 Hz -> jedes 3. = 48 fps) statt zeitbasiert
  const dt = now - m.prevCall;
  m.prevCall = now;
  if (dt > 2 && dt < 100) m.renderMs = m.renderMs * 0.9 + dt * 0.1;
  const stride = dt >= 100 ? 1 : MirrorProtocol.mirrorStride(1000 / m.renderMs, MIRROR_FPS);
  if (++m.tick % stride !== 0 && !m.needKey) return;
  if (m.encoder.encodeQueueSize > 2) return; // Encoder überlastet -> Bild auslassen
  m.last = now;
  m.ctx.drawImage(C, 0, 0, m.w, m.h);
  const frame = new VideoFrame(m.off, { timestamp: Math.round(now * 1000) });
  // Schlüsselbilder sind groß (Lastspitze im WLAN) -> nur alle 10 s oder auf Anfrage neuer/zurückgefallener Empfänger
  const key = m.needKey || now - m.lastKey > 10000;
  if (key) m.lastKey = now;
  m.needKey = false;
  m.encoder.encode(frame, { keyFrame: key });
  frame.close();
  m.frames++;
}

function updateMirrorBadge() {
  const b = $('#live-badge');
  if (!b) return;
  b.hidden = !mirror;
  if (mirror) b.textContent = `● LIVE${mirror.clients ? ' · ' + mirror.clients : ''}`;
}

flux.on('mirror:need-key', () => { if (mirror) { mirror.needKey = true; dirtyFrame(); } });
// Stau beim Empfänger: Bitrate anpassen statt Bilder zu verwerfen
flux.on('mirror:backlog', (bytes) => {
  const m = mirror;
  if (!m || m.encoder.state !== 'configured') return;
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
  const view = { abort: new AbortController(), decoder: null, decoded: 0, audioPackets: 0, from: info.from, title: info.title, ended: false, waitKey: true, keyRequests: 0 };
  mirrorView = view;
  if (!V.paused) V.pause();
  el.hidden = false;
  $('#mirror-title').textContent = `Live von ${info.from}${info.title ? ' – ' + info.title : ''}`;
  $('#mirror-state').textContent = 'Verbinde…';
  let audioCfg = null;
  let actxM = null;
  let nextTime = 0;
  let videoCfg = null;
  // Ausgleichspuffer: Bilder nach Sender-Zeitstempel gleichmäßig anzeigen statt sofort (WLAN-Schwankungen)
  const clock = new MirrorProtocol.PlayoutClock({ start: 70, min: 50, max: 250 });
  view.clock = clock;
  const queue = []; // {frame, due}
  const show = () => {
    if (mirrorView !== view) { for (const q of queue) q.frame.close(); queue.length = 0; return; }
    const now = performance.now();
    let pick = null;
    while (queue.length && queue[0].due <= now) {
      if (pick) pick.frame.close(); // älteres fälliges Bild überspringen
      pick = queue.shift();
    }
    if (pick) {
      const f = pick.frame;
      if (canvas.width !== f.displayWidth || canvas.height !== f.displayHeight) { canvas.width = f.displayWidth; canvas.height = f.displayHeight; }
      ctx2d.drawImage(f, 0, 0);
      f.close();
      view.decoded++;
      if (view.decoded === 1) $('#mirror-state').textContent = '';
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
  const parser = new MirrorProtocol.MirrorParser();
  const handle = (p) => {
    if (p.type === 'C') {
      videoCfg = p.config.video;
      audioCfg = p.config.audio;
      if (p.config.title) $('#mirror-title').textContent = `Live von ${info.from} – ${p.config.title}`;
      if (view.decoder) { try { view.decoder.close(); } catch (_) { /* egal */ } view.decoder = null; }
    } else if (p.type === 'V') {
      if (!view.decoder) {
        if (!p.key || !videoCfg) return;
        view.decoder = new VideoDecoder({
          output: (frame) => {
            const due = clock.time(frame.timestamp) ?? performance.now();
            queue.push({ frame, due });
            if (queue.length > 30) queue.shift().frame.close(); // Notbremse
          },
          error: (e) => { $('#mirror-state').textContent = 'Fehler: ' + e.message; view.decoder = null; requestKey(); }
        });
        const codec = videoCfg.codec === 'avc' ? MirrorProtocol.avcCodecString(p.frame) : 'vp8';
        view.decoder.configure({ codec, optimizeForLatency: true, hardwareAcceleration: 'no-preference' });
      }
      // Rückstand? Dann bis zum nächsten Schlüsselbild nichts dekodieren (geringe Verzögerung)
      if (view.decoder.decodeQueueSize > 6 && !p.key) { requestKey(); return; }
      if (view.waitKey && !p.key) return;
      view.waitKey = false;
      clock.arrive(p.ts, performance.now());
      view.decoder.decode(new EncodedVideoChunk({ type: p.key ? 'key' : 'delta', timestamp: p.ts, data: p.frame }));
    } else if (p.type === 'A' && audioCfg) {
      view.audioPackets++;
      if (!actxM) { actxM = new AudioContext(); view.actx = actxM; }
      const ch = audioCfg.channels || 2;
      const s16 = new Int16Array(p.data.buffer, p.data.byteOffset, Math.floor(p.data.byteLength / 2));
      const frames = Math.floor(s16.length / ch);
      if (!frames) return;
      const buf = actxM.createBuffer(ch, frames, audioCfg.rate);
      for (let c = 0; c < ch; c++) {
        const out = buf.getChannelData(c);
        for (let i = 0; i < frames; i++) out[i] = s16[i * ch + c] / 32768;
      }
      // Ton im selben Takt wie das Bild (gemeinsame Uhr) – lückenlos aneinander, bei Abweichung neu ausrichten
      const now = actxM.currentTime;
      const due = clock.time(p.ts) ?? clock.arrive(p.ts, performance.now());
      let at = now + (due - performance.now()) / 1000;
      const ahead = nextTime - now;
      if (Math.abs(at - nextTime) < 0.04 || (at < nextTime && ahead < 0.3)) at = nextTime; // lückenlos, nie überlappend
      else if (at < nextTime) return; // viel zu viel Ton vorgemerkt -> Stück auslassen
      if (at < now + 0.01) at = now + 0.01;
      const src = actxM.createBufferSource();
      src.buffer = buf;
      src.connect(actxM.destination);
      src.start(at);
      nextTime = at + buf.duration;
    } else if (p.type === 'E') {
      view.ended = true;
      $('#mirror-state').textContent = 'Spiegelung beendet';
      setTimeout(() => { if (mirrorView === view) closeMirrorView(); }, 1500);
    }
  };
  try {
    const res = await fetch(info.url, { signal: view.abort.signal, cache: 'no-store' });
    if (!res.ok) throw new Error(res.status === 404 ? 'Spiegelung ist schon beendet.' : 'Fehler ' + res.status);
    const reader = res.body.getReader();
    for (;;) {
      const { value, done } = await reader.read();
      if (done) break;
      for (const p of parser.push(value)) handle(p);
      if (view.ended) break;
    }
  } catch (e) {
    if (mirrorView === view && e.name !== 'AbortError') $('#mirror-state').textContent = 'Verbindung unterbrochen: ' + e.message;
  }
}

function closeMirrorView(silent) {
  const v = mirrorView;
  mirrorView = null;
  if (v) {
    try { v.abort.abort(); } catch (_) { /* egal */ }
    try { if (v.decoder) v.decoder.close(); } catch (_) { /* egal */ }
    try { if (v.actx) v.actx.close(); } catch (_) { /* egal */ }
  }
  $('#mirror').hidden = true;
  if (!silent) dirtyFrame();
}

flux.on('lan:mirror', (info) => {
  openMirrorView(info);
  feedback('Live-Bild von ' + info.from, 2000);
});

window.mirrorState = () => ({
  sending: mirror ? { frames: mirror.frames, clients: mirror.clients, codec: mirror.cfg.codec, size: [mirror.w, mirror.h] } : null,
  receiving: mirrorView ? { decoded: mirrorView.decoded, audio: mirrorView.audioPackets, ended: mirrorView.ended, bufferMs: mirrorView.clock ? Math.round(mirrorView.clock.delay) : null, keyRequests: mirrorView.keyRequests } : null
});
