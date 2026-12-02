'use strict';
// „RTX Video + Frame-Generierung“ (experimentell)
// NVIDIA RTX Video greift nur bei echten Videos im Overlay – nicht bei einem WebGL-Canvas. Darum: FluxPlayer erzeugt die
// Zwischenbilder in Originalgröße, kodiert sie live (WebCodecs, H.264 über den Hardware-Encoder) und spielt das Ergebnis
// über MediaSource in einem zweiten Video-Element ab. Dieses Video ist für Chromium/den Treiber ein ganz normales Video
// (Hardware-Dekodierung, Overlay) – RTX Video rechnet es hoch. Kosten: Kodierung (hohe Bitrate) und etwas Verzögerung;
// der Ton wird um die gemessene Verzögerung nachgezogen.

class RtxFrameGen {
  /** view: sichtbares Video-Element, canvas: Quelle (WebGL-Canvas des Renderers) */
  constructor(canvas, view, { onError, avcLevel } = {}) {
    this.canvas = canvas;
    this.view = view;
    this.onError = onError || (() => {});
    this.avcLevel = avcLevel || (() => 0x33);
    this.gen = 0;
    this.state = 'idle';
    this.size = [0, 0];
    this.queue = [];
    this.held = null;
    this.ts = 0;
    this.lastNow = null;
    this.lastKeyTs = -1e12;
    this.needKey = true;
    this.jump = false;
    this.latestTs = 0;
    this.seq = 0;
    this.delayS = 0;
    this.counters = { captured: 0, encoded: 0, skipped: 0, bytes: 0, appended: 0, jumps: 0 };
    this.meter = { frames: [], bytes: [] };
    this.onViewError = () => { if (this.state !== 'idle' && this.url && this.view.getAttribute('src') === this.url) this.fail(new Error('Wiedergabe: ' + (this.view.error ? this.view.error.message || this.view.error.code : '?'))); };
    view.addEventListener('error', this.onViewError);
  }

  static supported() { return typeof VideoEncoder !== 'undefined' && typeof MediaSource !== 'undefined' && typeof VideoFrame !== 'undefined'; }

  /** Kodiergröße: Originalgröße (gerade Werte), höchstens 1440 Zeilen – darüber rechnet RTX Video ohnehin nicht. */
  static encodeSize(vw, vh) {
    let w = vw; let h = vh;
    if (h > 1440) { w = w * 1440 / h; h = 1440; }
    return [Math.max(16, Math.round(w / 2) * 2), Math.max(16, Math.round(h / 2) * 2)];
  }

  /** Hohe Bitrate, damit RTX Video keine Kompressionsartefakte mit hochrechnet. */
  static bitrate(w, h, fps) { return Math.round(Math.min(80e6, Math.max(4e6, w * h * fps * 0.15))); }

  /** Encoder + MediaSource für diese Größe (neu) aufsetzen. */
  async ensure(w, h, fps) {
    if (this.state === 'failed') return;
    if ((this.state === 'ready' || this.state === 'starting') && this.size[0] === w && this.size[1] === h) return;
    const gen = ++this.gen;
    this.teardown();
    this.state = 'starting';
    this.size = [w, h];
    try {
      const cfg = await RtxFrameGen.pickConfig(w, h, fps, this.avcLevel);
      if (gen !== this.gen) return;
      this.cfg = cfg;
      this.encoder = new VideoEncoder({ output: (chunk, meta) => this.onChunk(chunk, meta, gen), error: (e) => { if (gen === this.gen) this.fail(e); } });
      this.encoder.configure(cfg);
      const ms = new MediaSource();
      this.ms = ms;
      this.url = URL.createObjectURL(ms);
      this.view.src = this.url;
      await new Promise((resolve, reject) => { ms.addEventListener('sourceopen', resolve, { once: true }); setTimeout(() => reject(new Error('MediaSource öffnet nicht')), 5000); });
      if (gen !== this.gen) return;
      this.sb = ms.addSourceBuffer(`video/mp4; codecs="${cfg.codec}"`);
      this.sb.mode = 'segments';
      this.sb.addEventListener('updateend', () => { if (gen === this.gen) { this.control(); this.pump(); } });
      this.queue = []; this.held = null; this.lastEnd = null; this.initDone = false; this.needKey = true; this.started = false; this.jump = false;
      this.state = 'ready';
    } catch (e) {
      if (gen === this.gen) this.fail(e);
    }
  }

  static async pickConfig(w, h, fps, avcLevel) {
    const lv = avcLevel(w, h, fps).toString(16).toUpperCase().padStart(2, '0');
    const base = { width: w, height: h, framerate: fps, bitrate: RtxFrameGen.bitrate(w, h, fps), latencyMode: 'realtime', avc: { format: 'avc' } };
    for (const codec of ['avc1.6400' + lv, 'avc1.4D00' + lv, 'avc1.42E0' + lv]) {
      if (!MediaSource.isTypeSupported(`video/mp4; codecs="${codec}"`)) continue;
      for (const hw of ['prefer-hardware', 'no-preference']) {
        const cfg = { ...base, codec, hardwareAcceleration: hw };
        try { if ((await VideoEncoder.isConfigSupported(cfg)).supported) return cfg; } catch (_) { /* nächste */ }
      }
    }
    throw new Error('Live-Kodierung (H.264) wird hier nicht unterstützt');
  }

  /** Nach jedem gezeichneten Bild (gleicher Takt wie die Anzeige) */
  capture(now, playing) {
    if (this.state !== 'ready' || !this.encoder || this.encoder.state !== 'configured') return;
    const frameMs = 1000 / (this.cfg.framerate || 60);
    // eigene Zeitachse: läuft nur, solange gezeichnet wird – Pausen erzeugen keine Lücke im Puffer
    const dt = playing && this.lastNow != null ? Math.min(100, Math.max(1, now - this.lastNow)) : frameMs;
    this.lastNow = playing ? now : null;
    this.ts += dt * 1000;
    this.latestTs = this.ts;
    if (this.encoder.encodeQueueSize > 2) { this.counters.skipped++; return; } // Encoder überlastet -> Bild auslassen
    let frame;
    try { frame = new VideoFrame(this.canvas, { timestamp: Math.round(this.ts) }); } catch (e) { this.fail(e); return; }
    const key = this.needKey || this.ts - this.lastKeyTs > 2e6;
    if (key) { this.lastKeyTs = this.ts; this.needKey = false; }
    try { this.encoder.encode(frame, { keyFrame: key }); } catch (e) { frame.close(); this.fail(e); return; }
    frame.close();
    this.counters.captured++;
    this.paused = !playing;
  }

  /** Wiedergabe angehalten/fortgesetzt (jedes Anzeigebild aufgerufen) */
  setPlaying(playing) {
    if (playing || this.paused) return;
    this.paused = true;
    this.lastNow = null;
    if (this.held) { this.emit(this.held, 1e6 / ((this.cfg && this.cfg.framerate) || 60)); this.held = null; this.pump(); }
    if (!this.view.paused) this.view.pause();
  }

  onChunk(chunk, meta, gen) {
    if (gen !== this.gen || this.state !== 'ready') return;
    if (meta && meta.decoderConfig && meta.decoderConfig.description) {
      const d = meta.decoderConfig.description;
      const avcC = d instanceof ArrayBuffer ? new Uint8Array(d) : new Uint8Array(d.buffer, d.byteOffset, d.byteLength);
      const sig = Array.from(avcC).join(',');
      if (sig !== this.avcSig) {
        this.avcSig = sig;
        this.queue.push(FMP4.initSegment({ width: this.size[0], height: this.size[1], avcC: avcC.slice() }));
        this.initDone = true;
      }
    }
    if (!this.initDone) { this.fail(new Error('Encoder liefert keine H.264-Konfiguration')); return; }
    const data = new Uint8Array(chunk.byteLength);
    chunk.copyTo(data);
    this.counters.encoded++;
    this.counters.bytes += data.length;
    const now = performance.now();
    // Takt der fertigen Bilder (für den Abstand zur Live-Kante: langsamer/ruckeliger Encoder -> etwas mehr Puffer)
    if (this.lastOut) this.outMs = this.outMs ? this.outMs * 0.9 + Math.min(500, now - this.lastOut) * 0.1 : now - this.lastOut;
    this.lastOut = now;
    this.meter.frames.push(now); this.meter.bytes.push([now, data.length]);
    const cur = { time: chunk.timestamp, key: chunk.type === 'key', data };
    // ein Bild zurückhalten, bis das nächste da ist – dann ist seine Dauer genau bekannt (keine Lücken im Puffer)
    if (this.held) this.emit(this.held, Math.max(1000, cur.time - this.held.time));
    this.held = cur;
    // in der Pause sofort zeigen (z. B. nach dem Spulen)
    if (this.paused) { this.emit(this.held, 1e6 / (this.cfg.framerate || 60)); this.held = null; }
    this.pump();
  }

  emit(f, duration) {
    // lückenlos: beginnt das Bild später als das vorige endet (ausgelassene Bilder, Pause), rückt sein Anfang an
    // dieses Ende – eine Lücke im Puffer hielte die Wiedergabe an
    const start = this.lastEnd != null && f.time > this.lastEnd && f.time - this.lastEnd < 5e6 ? this.lastEnd : f.time;
    const dur = Math.max(1000, f.time + duration - start);
    this.lastEnd = start + dur;
    this.queue.push(FMP4.fragment({ seq: ++this.seq, time: start, duration: dur, key: f.key, data: f.data }));
    if (f.key && this.jump) { this.jumpTo = start / 1e6; this.jump = false; }
    this.lastFrame = start / 1e6;
  }

  pump() {
    const sb = this.sb;
    if (!sb || sb.updating || this.state !== 'ready' || this.ms.readyState !== 'open') return;
    if (this.queue.length) {
      let n = 0;
      for (const q of this.queue) n += q.length;
      const buf = new Uint8Array(n);
      let o = 0;
      for (const q of this.queue) { buf.set(q, o); o += q.length; }
      this.queue = [];
      try { sb.appendBuffer(buf); this.counters.appended++; } catch (e) {
        if (e.name === 'QuotaExceededError') { this.evict(true); this.queue.unshift(buf); } else this.fail(e);
      }
      return;
    }
    this.evict(false);
  }

  /** Alte Bilder freigeben (nur ein paar Sekunden behalten) */
  evict(force) {
    const sb = this.sb;
    if (!sb || sb.updating || !sb.buffered.length) return;
    const t = this.view.currentTime;
    if (force || t - sb.buffered.start(0) > 6) { try { sb.remove(0, Math.max(0, t - (force ? 0.5 : 3))); } catch (_) { /* egal */ } }
  }

  /** Abstand zur Live-Kante regeln: dicht dran bleiben, ohne dass das Bild ausläuft. */
  control() {
    const v = this.view;
    const b = this.sb && this.sb.buffered;
    if (!b || !b.length) return;
    const end = b.end(b.length - 1);
    const start = b.start(b.length - 1);
    if (!this.started) {
      this.started = true;
      v.currentTime = start;
      v.play().catch(() => {});
      return;
    }
    if (this.jumpTo != null) {
      v.currentTime = this.jumpTo; this.jumpTo = null; this.counters.jumps++;
      return;
    }
    if (this.paused) {
      // Standbild (Pause, Spulen): das neueste Bild zeigen
      if (!v.paused) v.pause();
      if (this.lastFrame != null && Math.abs(v.currentTime - this.lastFrame) > 0.001) v.currentTime = Math.max(start, this.lastFrame + 0.001);
      return;
    }
    if (v.paused) v.play().catch(() => {});
    if (v.currentTime < start - 0.01) { v.currentTime = start; return; }
    const lag = end - v.currentTime;
    if (lag > 0.6 && !this.jump) { this.jump = true; this.needKey = true; return; } // zu weit zurück: beim nächsten Schlüsselbild aufholen
    const target = Math.min(0.4, Math.max(0.06, 2.5 * (this.outMs || 16) / 1000));
    const rate = lag > target + 0.03 ? 1 + Math.min(0.15, (lag - target) * 0.5) : 1;
    if (Math.abs(v.playbackRate - rate) > 0.005) v.playbackRate = rate;
  }

  /** Verzögerung des angezeigten Bildes gegenüber dem gezeichneten (Sekunden, geglättet) – für den Ton */
  delay() {
    if (this.state !== 'ready' || !this.started || this.view.paused) return this.delayS;
    const d = Math.max(0, Math.min(1.5, this.latestTs / 1e6 - this.view.currentTime));
    this.delayS = this.delayS === 0 ? d : this.delayS * 0.95 + d * 0.05;
    return this.delayS;
  }

  stats() {
    const now = performance.now();
    this.meter.frames = this.meter.frames.filter((t) => now - t < 1000);
    this.meter.bytes = this.meter.bytes.filter((e) => now - e[0] < 1000);
    const q = this.view.getVideoPlaybackQuality ? this.view.getVideoPlaybackQuality() : null;
    return {
      state: this.state, size: this.size.slice(), codec: this.cfg ? this.cfg.codec : null,
      hardware: this.cfg ? this.cfg.hardwareAcceleration === 'prefer-hardware' : null,
      fps: this.meter.frames.length, mbps: this.meter.bytes.reduce((n, e) => n + e[1], 0) * 8 / 1e6,
      delayMs: Math.round(this.delayS * 1000), shown: q ? q.totalVideoFrames : 0, dropped: q ? q.droppedVideoFrames : 0,
      ...this.counters
    };
  }

  fail(e) {
    if (this.state === 'failed') return;
    this.state = 'failed';
    this.teardown();
    this.onError(e && e.message ? e.message : String(e));
  }

  teardown() {
    if (this.encoder) { try { this.encoder.close(); } catch (_) { /* schon zu */ } }
    this.encoder = null;
    this.sb = null;
    this.ms = null;
    if (this.url) { this.view.removeAttribute('src'); try { this.view.load(); } catch (_) { /* egal */ } URL.revokeObjectURL(this.url); }
    this.url = null;
    this.avcSig = null;
    this.started = false;
  }

  destroy() {
    this.gen++;
    this.teardown();
    this.state = 'idle';
    this.view.removeEventListener('error', this.onViewError);
  }
}

if (typeof module !== 'undefined' && module.exports) module.exports = { RtxFrameGen };
