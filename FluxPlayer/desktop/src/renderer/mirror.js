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
  const m = { key, w, h, cfg, frames: 0, needKey: true, last: 0, clients: 0, targets: [], off: new OffscreenCanvas(w, h) };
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
        const f = e.data;
        const pcm = new Int16Array(f.length);
        for (let i = 0; i < f.length; i++) pcm[i] = Math.max(-32768, Math.min(32767, Math.round(f[i] * 32767)));
        flux.mirror.audio(Math.round(performance.now() * 1000), new Uint8Array(pcm.buffer));
      };
      audio = { rate: actx.sampleRate, channels: 2, format: 's16le' };
    } catch (e) { console.warn('Ton-Abgriff nicht möglich', e); }
  }
  flux.mirror.config({ video: { codec: cfg.codec.startsWith('avc') ? 'avc' : 'vp8', width: w, height: h, fps: MIRROR_FPS }, audio, title: current ? current.title : 'FluxPlayer' });
  mirror = m;
  if (deviceId) await inviteMirror(deviceId);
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
  if (now - m.last < 1000 / MIRROR_FPS - 1 && !m.needKey) return;
  if (m.encoder.encodeQueueSize > 2) { m.needKey = m.needKey || false; return; } // Encoder überlastet -> Bild auslassen
  m.last = now;
  m.ctx.drawImage(C, 0, 0, m.w, m.h);
  const frame = new VideoFrame(m.off, { timestamp: Math.round(now * 1000) });
  const key = m.needKey || m.frames % (MIRROR_FPS * 2) === 0;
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
  const view = { abort: new AbortController(), decoder: null, decoded: 0, audioPackets: 0, from: info.from, title: info.title, ended: false };
  mirrorView = view;
  if (!V.paused) V.pause();
  el.hidden = false;
  $('#mirror-title').textContent = `Live von ${info.from}${info.title ? ' – ' + info.title : ''}`;
  $('#mirror-state').textContent = 'Verbinde…';
  let audioCfg = null;
  let actxM = null;
  let nextTime = 0;
  let videoCfg = null;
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
            if (canvas.width !== frame.displayWidth || canvas.height !== frame.displayHeight) { canvas.width = frame.displayWidth; canvas.height = frame.displayHeight; }
            ctx2d.drawImage(frame, 0, 0);
            frame.close();
            view.decoded++;
            if (view.decoded === 1) $('#mirror-state').textContent = '';
          },
          error: (e) => { $('#mirror-state').textContent = 'Fehler: ' + e.message; view.decoder = null; }
        });
        const codec = videoCfg.codec === 'avc' ? MirrorProtocol.avcCodecString(p.frame) : 'vp8';
        view.decoder.configure({ codec, optimizeForLatency: true, hardwareAcceleration: 'no-preference' });
      }
      // Rückstand? Dann bis zum nächsten Schlüsselbild nichts dekodieren (geringe Verzögerung)
      if (view.decoder.decodeQueueSize > 6 && !p.key) return;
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
      const now = actxM.currentTime;
      if (nextTime < now + 0.04 || nextTime > now + 0.35) nextTime = now + 0.08; // Puffer klein halten
      const src = actxM.createBufferSource();
      src.buffer = buf;
      src.connect(actxM.destination);
      src.start(nextTime);
      nextTime += buf.duration;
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
  receiving: mirrorView ? { decoded: mirrorView.decoded, audio: mirrorView.audioPackets, ended: mirrorView.ended } : null
});
