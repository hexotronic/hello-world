// FluxLink-Spiegelung: Paketformat (siehe docs/FluxLink.md). Läuft im Hauptprozess (Node) und in der Oberfläche.
(function (root) {
  'use strict';

  const MAGIC = [0x46, 0x4c, 0x58, 0x4d]; // "FLXM"
  const VERSION = 1;
  const HEADER = 13; // Typ + Länge + Zeitstempel
  const MAX_PACKET = 16 * 1024 * 1024;

  function header() { return new Uint8Array([...MAGIC, VERSION]); }

  /** Paket bauen: type = 'C' | 'V' | 'A' | 'E', ts in Mikrosekunden, payload Uint8Array. */
  function packet(type, ts, payload) {
    const data = payload || new Uint8Array(0);
    const out = new Uint8Array(HEADER + data.length);
    const dv = new DataView(out.buffer);
    out[0] = type.charCodeAt(0);
    dv.setUint32(1, data.length);
    const t = Math.max(0, Math.floor(ts || 0));
    dv.setUint32(5, Math.floor(t / 4294967296));
    dv.setUint32(9, t >>> 0);
    out.set(data, HEADER);
    return out;
  }

  function configPacket(cfg, ts) { return packet('C', ts, new TextEncoder().encode(JSON.stringify(cfg))); }
  function videoPacket(ts, key, frame) {
    const p = new Uint8Array(frame.length + 1);
    p[0] = key ? 1 : 0;
    p.set(frame, 1);
    return packet('V', ts, p);
  }

  /** Liest einen Datenstrom stückweise und liefert vollständige Pakete. */
  class MirrorParser {
    constructor() { this.buf = new Uint8Array(0); this.ok = false; }
    push(chunk) {
      const c = chunk instanceof Uint8Array ? chunk : new Uint8Array(chunk);
      const merged = new Uint8Array(this.buf.length + c.length);
      merged.set(this.buf, 0);
      merged.set(c, this.buf.length);
      let pos = 0;
      const out = [];
      if (!this.ok) {
        if (merged.length < 5) { this.buf = merged; return out; }
        for (let i = 0; i < 4; i++) if (merged[i] !== MAGIC[i]) throw new Error('Kein FluxLink-Spiegelstrom');
        if (merged[4] !== VERSION) throw new Error('Spiegel-Version ' + merged[4] + ' wird nicht unterstützt');
        this.ok = true;
        pos = 5;
      }
      const dv = new DataView(merged.buffer, merged.byteOffset, merged.byteLength);
      while (merged.length - pos >= HEADER) {
        const len = dv.getUint32(pos + 1);
        if (len > MAX_PACKET) throw new Error('Paket zu groß');
        if (merged.length - pos < HEADER + len) break;
        const type = String.fromCharCode(merged[pos]);
        const ts = dv.getUint32(pos + 5) * 4294967296 + dv.getUint32(pos + 9);
        const data = merged.slice(pos + HEADER, pos + HEADER + len);
        const p = { type, ts, data };
        if (type === 'C') p.config = JSON.parse(new TextDecoder().decode(data));
        if (type === 'V') { p.key = (data[0] & 1) === 1; p.frame = data.subarray(1); }
        out.push(p);
        pos += HEADER + len;
      }
      this.buf = merged.slice(pos);
      return out;
    }
  }

  /** H.264-Codec-Kennung für WebCodecs aus dem SPS eines Annex-B-Schlüsselbilds (z. B. avc1.640028). */
  function avcCodecString(frame) {
    for (let i = 0; i + 4 < frame.length; i++) {
      const three = frame[i] === 0 && frame[i + 1] === 0 && frame[i + 2] === 1;
      if (!three) continue;
      const nal = frame[i + 3];
      if ((nal & 0x1f) === 7 && i + 6 < frame.length) {
        const hex = (b) => b.toString(16).padStart(2, '0').toUpperCase();
        return 'avc1.' + hex(frame[i + 4]) + hex(frame[i + 5]) + hex(frame[i + 6]);
      }
    }
    return 'avc1.42E01F';
  }

  /** Jedes wievielte gerenderte Bild gesendet wird: gleichmäßiger Takt ≤ maxFps (144 Hz -> jedes 3. = 48 fps). */
  function mirrorStride(displayHz, maxFps = 60) {
    if (!(displayHz > 0)) return 1;
    return Math.max(1, Math.ceil(displayHz / (maxFps + 0.5)));
  }

  /**
   * Ausgleichspuffer für den Empfang: bildet Sender-Zeitstempel (µs) auf die lokale Uhr (ms) ab.
   * Startet mit `start` ms Puffer, wird bei verspäteten Bildern größer (bis `max`) und bei ruhigem Netz
   * langsam wieder kleiner (bis `min`).
   */
  class PlayoutClock {
    constructor(opts = {}) {
      this.min = opts.min ?? 50;
      this.max = opts.max ?? 250;
      this.delay = opts.start ?? 80;
      this.offset = null; // lokale Zeit = ts/1000 + offset
      this.calm = 0;
    }
    /** Ankunft eines Pakets mit Zeitstempel ts (µs) zur lokalen Zeit now (ms). Liefert die Anzeigezeit. */
    arrive(ts, now) {
      const base = now - ts / 1000; // für dieses Paket: Ankunft ohne Puffer
      if (this.offset === null) this.offset = base + this.delay;
      const due = ts / 1000 + this.offset;
      const slack = due - now; // so viel Zeit bleibt bis zur Anzeige
      if (slack < 5) {
        // zu spät: Puffer vergrößern (Sprung auf die tatsächliche Verspätung + Reserve)
        const grow = Math.min(this.max - this.delay, 5 - slack + 15);
        if (grow > 0) { this.delay += grow; this.offset += grow; }
        this.calm = 0;
      } else if (slack > this.delay + 40) {
        // Uhr läuft auseinander (z. B. Sender pausiert): neu verankern
        this.offset = base + this.delay;
        this.calm = 0;
      } else if (++this.calm > 300 && this.delay > this.min) {
        // ~5 s ruhig: Puffer um 5 ms verkleinern
        this.delay -= 5; this.offset -= 5; this.calm = 0;
      }
      return ts / 1000 + this.offset;
    }
    time(ts) { return this.offset === null ? null : ts / 1000 + this.offset; }
    /** Grenzen ändern (Einstellungen); der aktuelle Puffer wird in den neuen Bereich geschoben. */
    setLimits(min, max) {
      this.min = min;
      this.max = Math.max(min, max);
      const d = Math.min(this.max, Math.max(this.min, this.delay));
      if (this.offset !== null) this.offset += d - this.delay;
      this.delay = d;
    }
  }

  /** Bitraten-Regler: bei Stau im Sendepuffer runter, bei ruhiger Leitung langsam wieder hoch. */
  class BitrateGovernor {
    constructor(max, min = 2_000_000) { this.max = max; this.min = min; this.rate = max; this.calmMs = 0; this.lastChange = 0; }
    /** backlog = größter ungesendeter Rückstand eines Empfängers (Bytes); liefert neue Bitrate oder null. */
    update(backlog, now, dt = 500) {
      if (now - this.lastChange < 1500) return null;
      if (backlog > 400_000 && this.rate > this.min) {
        this.rate = Math.max(this.min, Math.round(this.rate * 0.7));
        this.lastChange = now; this.calmMs = 0;
        return this.rate;
      }
      if (backlog < 60_000) this.calmMs += dt; else this.calmMs = 0;
      if (this.calmMs >= 6000 && this.rate < this.max) {
        this.rate = Math.min(this.max, Math.round(this.rate * 1.15));
        this.lastChange = now; this.calmMs = 0;
        return this.rate;
      }
      return null;
    }
  }

  // ---------------------------------------------------------------- Übertragungs-Einstellungen
  // Gleiche Namen, Profile und Grenzen wie in der Android-App (lan/StreamSettings.kt).
  const STREAM_DEFAULTS = {
    preset: 'balanced',
    // Senden
    fps: 60, resolution: 1080, bitrate: 0, adaptive: true, keyframeSec: 10, codec: 'auto', encoderMode: 'realtime', sendAudio: true,
    // Empfangen
    bufferMode: 'auto', bufferMs: 70, bufferMin: 50, bufferMax: 250, audioOffsetMs: 0, playAudio: true, dropLate: true, fit: 'contain'
  };
  const STREAM_PRESETS = {
    latency: { fps: 60, resolution: 720, bitrate: 0, adaptive: true, keyframeSec: 4, encoderMode: 'realtime', bufferMode: 'auto', bufferMs: 30, bufferMin: 15, bufferMax: 120, dropLate: true },
    balanced: { fps: 60, resolution: 1080, bitrate: 0, adaptive: true, keyframeSec: 10, encoderMode: 'realtime', bufferMode: 'auto', bufferMs: 70, bufferMin: 50, bufferMax: 250, dropLate: true },
    smooth: { fps: 60, resolution: 1080, bitrate: 0, adaptive: true, keyframeSec: 10, encoderMode: 'realtime', bufferMode: 'auto', bufferMs: 150, bufferMin: 120, bufferMax: 500, dropLate: false },
    quality: { fps: 60, resolution: 0, bitrate: 0, adaptive: true, keyframeSec: 10, encoderMode: 'quality', bufferMode: 'auto', bufferMs: 150, bufferMin: 100, bufferMax: 400, dropLate: true }
  };
  const STREAM_CHOICES = {
    fps: [15, 24, 30, 48, 60, 90, 120],
    resolution: [480, 720, 1080, 1440, 2160, 0], // kürzere Bildseite; 0 = Original (bis 4K)
    codec: ['auto', 'h264', 'vp8'],
    encoderMode: ['realtime', 'quality'],
    bufferMode: ['auto', 'fixed'],
    fit: ['contain', 'cover']
  };
  const RANGES = { fps: [10, 120], bitrate: [0, 100], keyframeSec: [1, 30], bufferMs: [0, 1000], bufferMin: [0, 1000], bufferMax: [20, 2000], audioOffsetMs: [-500, 500] };

  const clampN = (v, [a, b], d) => { const n = Number(v); return Number.isFinite(n) ? Math.min(b, Math.max(a, Math.round(n))) : d; };

  /** Gespeicherte Werte prüfen und mit Standardwerten auffüllen. */
  function streamSettings(raw) {
    const r = raw && typeof raw === 'object' ? raw : {};
    const s = { ...STREAM_DEFAULTS };
    for (const k of Object.keys(RANGES)) if (k in r) s[k] = clampN(r[k], RANGES[k], STREAM_DEFAULTS[k]);
    if ('resolution' in r && STREAM_CHOICES.resolution.includes(Number(r.resolution))) s.resolution = Number(r.resolution);
    for (const k of ['codec', 'encoderMode', 'bufferMode', 'fit']) if (STREAM_CHOICES[k].includes(r[k])) s[k] = r[k];
    for (const k of ['adaptive', 'sendAudio', 'playAudio', 'dropLate']) if (typeof r[k] === 'boolean') s[k] = r[k];
    if (s.bufferMin > s.bufferMax) s.bufferMin = s.bufferMax;
    s.preset = presetOf(s);
    return s;
  }

  /** Name des Profils, dem die Werte entsprechen, sonst 'custom'. */
  function presetOf(s) {
    for (const [name, p] of Object.entries(STREAM_PRESETS)) if (Object.keys(p).every((k) => s[k] === p[k])) return name;
    return 'custom';
  }

  function applyStreamPreset(s, name) {
    const p = STREAM_PRESETS[name];
    return p ? streamSettings({ ...s, ...p }) : streamSettings(s);
  }

  function setStreamValue(s, key, value) { return streamSettings({ ...s, [key]: value }); }

  /** Bitrate nach Bildgröße und fps (ca. 0,12 Bit pro Pixel), „Qualität“ 1,6-fach. */
  function autoBitrate(w, h, fps, mode) {
    const q = mode === 'quality';
    return Math.round(Math.min(q ? 80e6 : 50e6, Math.max(2e6, w * h * fps * 0.12 * (q ? 1.6 : 1))));
  }

  function targetBitrate(s, w, h, fps) { return s.bitrate > 0 ? s.bitrate * 1e6 : autoBitrate(w, h, fps, s.encoderMode); }

  /**
   * Kodiergröße: kürzere Seite ≤ resolution (0 = bis 2160), längere ≤ resolution·16/9 und ≤ 4096,
   * nie größer als die Quelle; Vielfache von align (Android-Encoder: 16).
   */
  function encodeSize(w, h, resolution, align = 2) {
    const res = resolution > 0 ? resolution : 2160;
    const short = Math.min(w, h);
    const long = Math.max(w, h);
    const k = Math.min(1, res / short, (res * 16) / 9 / long, 4096 / long);
    const fit = (v) => Math.max(align * 8, Math.floor((v * k) / align) * align);
    return [fit(w), fit(h)];
  }

  /** Einstellungen für den Ausgleichspuffer: fest = min = max = Start. */
  function clockOptions(s) {
    if (s.bufferMode === 'fixed') return { start: s.bufferMs, min: s.bufferMs, max: s.bufferMs };
    return { start: Math.min(s.bufferMax, Math.max(s.bufferMin, s.bufferMs)), min: s.bufferMin, max: s.bufferMax };
  }

  /** H.264-Level passend zu Bildgröße und fps (4.2 reicht bis 1080p60, darüber 5.x). */
  function avcLevel(w, h, fps) {
    const mbs = Math.ceil(w / 16) * Math.ceil(h / 16);
    const levels = [[0x2a, 8704, 522240], [0x32, 22080, 589824], [0x33, 36864, 983040], [0x34, 36864, 2073600]];
    for (const [lv, fs, mbps] of levels) if (mbs <= fs && mbs * fps <= mbps) return lv;
    return 0x34;
  }

  /** Passende WebCodecs-Encoder-Konfiguration (nur in der Oberfläche); probiert kleinere Größen, wenn nötig. */
    async function pickEncoderConfig(srcW, srcH, st) {
    const sizes = [];
    for (const r of [st.resolution, 1080, 720, 480]) {
      const sz = encodeSize(srcW, srcH, r, 2);
      if (!sizes.some((s) => s[0] === sz[0] && s[1] === sz[1]) && (!sizes.length || sz[0] * sz[1] < sizes[0][0] * sizes[0][1])) sizes.push(sz);
    }
    for (const [w, h] of sizes) {
      const base = { width: w, height: h, bitrate: targetBitrate(st, w, h, st.fps), framerate: st.fps, latencyMode: st.encoderMode === 'quality' ? 'quality' : 'realtime' };
      const lv = avcLevel(w, h, st.fps).toString(16).toUpperCase();
      const avc = [
        { ...base, codec: 'avc1.6400' + lv, avc: { format: 'annexb' }, hardwareAcceleration: 'prefer-hardware' },
        { ...base, codec: 'avc1.6400' + lv, avc: { format: 'annexb' } },
        { ...base, codec: 'avc1.42E0' + lv, avc: { format: 'annexb' } }
      ];
      const vp8 = [{ ...base, codec: 'vp8' }];
      const tries = st.codec === 'vp8' ? vp8 : st.codec === 'h264' ? avc : [...avc, ...vp8];
      for (const cfg of tries) {
        try { if ((await VideoEncoder.isConfigSupported(cfg)).supported) return cfg; } catch (_) { /* nächste */ }
      }
    }
    throw new Error(st.codec === 'vp8' ? 'VP8 wird hier nicht unterstützt – Codec auf „Automatisch“ stellen.' : 'Diese Grafikkarte/Windows-Version kann kein Live-Video kodieren.');
  }

  /** Zählt Ereignisse der letzten Sekunde (fps, Bytes/s) für die Info-Anzeige. */
  class RateMeter {
    constructor(windowMs = 1000) { this.w = windowMs; this.ev = []; this.total = 0; }
    add(now, amount = 1) { this.ev.push([now, amount]); this.total += amount; this._trim(now); }
    rate(now) { this._trim(now); return (this.ev.reduce((n, e) => n + e[1], 0) * 1000) / this.w; }
    _trim(now) { while (this.ev.length && now - this.ev[0][0] > this.w) this.ev.shift(); }
  }

  const api = {
    MAGIC, VERSION, header, packet, configPacket, videoPacket, MirrorParser, avcCodecString, mirrorStride, PlayoutClock, BitrateGovernor,
    STREAM_DEFAULTS, STREAM_PRESETS, STREAM_CHOICES, streamSettings, presetOf, applyStreamPreset, setStreamValue, autoBitrate, targetBitrate,
    encodeSize, clockOptions, RateMeter, avcLevel, pickEncoderConfig
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.MirrorProtocol = api;
})(typeof self !== 'undefined' ? self : this);
