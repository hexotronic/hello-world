// FluxPlayer für Windows – GPU-Pipeline (WebGL2). Port von app/src/main/java/.../render/FrameGenRenderer.kt:
// Bildannahme -> Upscaler (klassisch/KI, Zoom-Ausschnitt) -> Bewegungsschätzung -> Zwischenbilder -> Anzeige.
// Shader kommen unverändert aus der Android-App (src/generated/flux-shaders.js).
(function (root) {
  'use strict';

  const MpvHook = root.MpvHook || (typeof require !== 'undefined' ? require('./mpvhook') : null);

  const SLOT_COUNT = 6;
  // PC: bis 4K (1440p-/4K-Aufnahmen behalten ihre Details, auch im Zoom); Android bleibt bei 1920/2560
  const MAX_FRAME_DIM = 3840;
  const MAX_UPSCALED_DIM = 3840;
  const MAX_AI_DIM = 4096;
  const MAX_ROI_FACTOR = 8;
  const ROI_SCREEN_SCALE = 1.25;
  const DOWNSCALE_STEP = 1.25;
  const MAX_LINK_GAP = 0.15; // s Medienzeit
  const MIN_INTERP = 0.003;
  const MAX_LEVELS = 16;
  const FULL = [0, 0, 1, 1];

  const QUALITIES = {
    PERFORMANCE: { fineLod: 4, coarseLod: 6, bidirectional: false, label: 'Leistung' },
    BALANCED: { fineLod: 3, coarseLod: 5, bidirectional: false, label: 'Ausgewogen' },
    QUALITY: { fineLod: 2, coarseLod: 5, bidirectional: false, label: 'Qualität' },
    ULTRA: { fineLod: 1, coarseLod: 5, bidirectional: true, label: 'Ultra' },
    CUSTOM: { fineLod: 2, coarseLod: 5, bidirectional: false, label: 'Eigene' }
  };
  const QUALITY_ORDER = ['PERFORMANCE', 'BALANCED', 'QUALITY', 'ULTRA'];
  const AI_MODES = { AI_S: 1, AI_M: 1, AI_L: 1, AI_VL: 1, AI_M_DENOISE: 1, CUSTOM: 1, REAL: 1 };
  /** KI-Modus? „EXT:<id>“ = geladenes schweres Netz aus dem Katalog (PC-Automatik über KI VL hinaus) */
  const isAiMode = (m) => !!AI_MODES[m] || String(m).startsWith('EXT:');
  const MODEL_ASSETS = {
    AI_S: 'upscalers/Anime4K_Upscale_CNN_x2_S.glsl', AI_M: 'upscalers/Anime4K_Upscale_CNN_x2_M.glsl',
    AI_L: 'upscalers/Anime4K_Upscale_CNN_x2_L.glsl', AI_VL: 'upscalers/Anime4K_Upscale_CNN_x2_VL.glsl',
    AI_M_DENOISE: 'upscalers/Anime4K_Upscale_Denoise_CNN_x2_M.glsl'
  };
  const UPSCALER_LABELS = {
    OFF: 'Aus', BICUBIC: 'Bikubisch', EDGE: 'Kantenadaptiv', AI_S: 'KI S', AI_M: 'KI M', AI_L: 'KI L', AI_VL: 'KI VL',
    AI_M_DENOISE: 'KI M + Entrauschen', CUSTOM: 'Eigener Upscaler', REAL: 'Realfilm-KI'
  };

  // ------------------------------------------------------------------ Zoom-Ausschnitt (Port von ZoomRoi.kt)
  const ZoomRoi = {
    MARGIN: 0.12,
    KEEP: 1.08, // wie ZoomRoi.kt: alter Ausschnitt höchstens 8 % größer als nötig (sonst weich vergrößert)
    isFull: (r) => r[0] <= 1e-4 && r[1] <= 1e-4 && r[2] >= 0.9999 && r[3] >= 0.9999,
    visible(rect) {
      const rw = rect[2] - rect[0];
      const rh = rect[3] - rect[1];
      if (rw <= 0 || rh <= 0) return FULL.slice();
      const c = (v) => Math.min(1, Math.max(0, v));
      const u0 = c((0 - rect[0]) / rw);
      const u1 = c((1 - rect[0]) / rw);
      const v0 = c((rect[3] - 1) / rh);
      const v1 = c(rect[3] / rh);
      return [u0, v0, u1 - u0, v1 - v0];
    },
    /** wie ZoomRoi.kt: Quelle hat schon genug Pixel für den Bildschirm -> Original 1:1 statt Ausschnitt */
    sourceSuffices(rect, srcW, srcH, viewW, viewH) {
      return srcW >= (rect[2] - rect[0]) * viewW * 0.95 && srcH >= (rect[3] - rect[1]) * viewH * 0.95;
    },
    contains: (r, v) => v[0] >= r[0] - 1e-4 && v[1] >= r[1] - 1e-4 && v[0] + v[2] <= r[0] + r[2] + 1e-4 && v[1] + v[3] <= r[1] + r[3] + 1e-4,
    update(current, rect, srcW, srcH) {
      const vis = ZoomRoi.visible(rect);
      if (vis[2] >= 0.8 && vis[3] >= 0.8) return FULL.slice();
      const m = ZoomRoi.MARGIN;
      if (!ZoomRoi.isFull(current) && ZoomRoi.contains(current, vis) &&
        current[2] <= vis[2] * (1 + 2 * m) * ZoomRoi.KEEP && current[3] <= vis[3] * (1 + 2 * m) * ZoomRoi.KEEP) return current;
      const x0 = Math.max(0, vis[0] - vis[2] * m);
      const y0 = Math.max(0, vis[1] - vis[3] * m);
      const x1 = Math.min(1, vis[0] + vis[2] * (1 + m));
      const y1 = Math.min(1, vis[1] + vis[3] * (1 + m));
      const ax0 = Math.floor(x0 * srcW) / srcW;
      const ay0 = Math.floor(y0 * srcH) / srcH;
      const ax1 = Math.ceil(x1 * srcW) / srcW;
      const ay1 = Math.ceil(y1 * srcH) / srcH;
      return [ax0, ay0, Math.max(ax1 - ax0, 1 / srcW), Math.max(ay1 - ay0, 1 / srcH)];
    },
    sourceSize: (r, w, h) => [Math.max(8, Math.round(r[2] * w)), Math.max(8, Math.round(r[3] * h))]
  };

  // ------------------------------------------------------------------ Inhalt erkennen (Port von ContentDetector.kt)
  /**
   * Anime/Zeichentrick oder Film/Spiel? Die KI-Upscaler (Anime4K) helfen nur bei flächigen Bildern mit klaren
   * Linien – bei Spielen, Filmen und natürlichen Texturen bringen sie nichts oder zeichnen weich.
   * Kennzahlen aus einem kleinen Vorschaubild (128×72, Helligkeit): Anteil glatter Stellen und harter Kanten.
   */
  class ContentDetector {
    constructor() { this.reset(); }
    reset() { this.flat = 0; this.edge = 0; this.samples = 0; this.anime = false; }
    static stats(luma, w, h) {
      let flat = 0, edge = 0, n = 0;
      for (let y = 0; y < h - 1; y++) for (let x = 0; x < w - 1; x++) {
        const i = y * w + x;
        const g = Math.max(Math.abs(luma[i + 1] - luma[i]), Math.abs(luma[i + w] - luma[i]));
        if (g <= 2) flat++;
        if (g >= 24) edge++;
        n++;
      }
      return n ? [flat / n, edge / n] : [0, 0];
    }
    /** Neue Probe; liefert die aktuelle Einschätzung (true = Anime/Zeichentrick). */
    push(luma, w, h) {
      const [f, e] = ContentDetector.stats(luma, w, h);
      const a = this.samples === 0 ? 1 : 0.3;
      this.flat = this.flat * (1 - a) + f * a;
      this.edge = this.edge * (1 - a) + e * a;
      this.samples++;
      if (this.samples >= ContentDetector.MIN_SAMPLES) {
        if (!this.anime && this.flat >= 0.72 && this.edge >= 0.02) this.anime = true;
        else if (this.anime && (this.flat < 0.62 || this.edge < 0.01)) this.anime = false;
      }
      return this.anime;
    }
    get known() { return this.samples >= ContentDetector.MIN_SAMPLES; }
  }
  ContentDetector.MIN_SAMPLES = 3;
  ContentDetector.SIZE = [128, 72];

  // ------------------------------------------------------------------ Automatik (Port von UpscaleCalibrator.kt)
  class Calibrator {
    constructor() { this.costs = {}; this.samples = {}; this.key = ''; }
    reset(key) { if (key !== this.key) { this.key = key; this.costs = {}; this.samples = {}; } }
    cost(m, mp = 1) { return this.costs[m] === undefined ? null : this.costs[m] * mp; }
    calibrated(m) { return (this.samples[m] || 0) >= 3; }
    record(m, ms, mp = 1) {
      const n = this.samples[m] || 0;
      this.samples[m] = n + 1;
      if (n === 0) return;
      const per = ms / Math.max(0.01, mp);
      this.costs[m] = this.costs[m] === undefined ? per : this.costs[m] * 0.7 + per * 0.3;
    }
    markTooSlow(m, budget, mp = 1) {
      this.samples[m] = 3;
      this.costs[m] = Math.max(this.costs[m] || 0, budget * 2 / Math.max(0.01, mp));
    }
    choose(budget, aiOk, downgrade, mp = 1, ladder = Calibrator.LADDER) {
      const LADDER = ladder;
      let best = 'EDGE';
      for (const m of LADDER.slice(1)) {
        if (!aiOk) break;
        const c = this.costs[m] === undefined ? null : this.costs[m] * mp;
        if (c === null || !this.calibrated(m)) {
          if (downgrade > 0) break;
          const prev = best === 'EDGE' ? 0 : (this.costs[best] || 0) * mp;
          const growth = m === 'AI_VL' ? 3.5 : m === 'AI_M' ? 2.2 : String(m).startsWith('EXT:') ? 2.5 : 1;
          if (best !== 'EDGE' && prev * growth > budget * 1.2) break;
          return m;
        }
        if (c <= budget) best = m; else break;
      }
      return LADDER[Math.max(0, LADDER.indexOf(best) - Math.max(0, downgrade))];
    }
  }

  Calibrator.LADDER = ['EDGE', 'AI_S', 'AI_M', 'AI_VL'];
  /** Filme & Spiele mit geladenem Realfilm-Modell (RAVU-Lite AR …) */
  Calibrator.LADDER_REAL = ['EDGE', 'REAL'];

  const COPY_FS = `#version 300 es
precision highp float;
uniform sampler2D uTex;
uniform vec2 uOutSize;
uniform vec2 uOff;
out vec4 fragColor;
void main() {
    vec2 uv = gl_FragCoord.xy / uOutSize;
    vec4 c = texture(uTex, uv + vec2(-uOff.x, -uOff.y)) + texture(uTex, uv + vec2(uOff.x, -uOff.y)) +
             texture(uTex, uv + vec2(-uOff.x, uOff.y)) + texture(uTex, uv + uOff);
    fragColor = vec4(c.rgb * 0.25, 1.0);
}
`;

  class FluxRenderer {
    /**
     * @param canvas HTMLCanvasElement
     * @param opt {shaders, upscalers (Asset -> Text), onError(msg)}
     */
    constructor(canvas, opt) {
      this.canvas = canvas;
      this.S = opt.shaders;
      this.assets = opt.upscalers || {};
      this.onError = opt.onError || (() => {});
      const gl = canvas.getContext('webgl2', { alpha: false, antialias: false, depth: false, stencil: false, premultipliedAlpha: false, preserveDrawingBuffer: false, powerPreference: 'high-performance' });
      if (!gl) throw new Error('WebGL2 wird von dieser Grafikkarte nicht unterstützt.');
      this.gl = gl;
      // gespeicherte Daten (Bewegungsfeld, Zustände) nicht durch Dithering verfälschen (manche Treiber rastern 8-Bit-Ziele)
      gl.disable(gl.DITHER);
      this.floatTargets = !!gl.getExtension('EXT_color_buffer_float');
      gl.getExtension('OES_texture_float_linear');
      // Einstellungen
      this.mode = 'MOTION';
      this.quality = 'BALANCED';
      this.slowMoBoost = true;
      this.upscaler = 'EDGE';
      this.upscalerAuto = true;
      this.upscaleFactor = 0; // 0 = Auto (Anzeige)
      this.sharpness = 0.3;
      this.zoomUpscale = true;
      this.downscaleToDisplay = true;
      this.displayRect = [0, 0, 1, 1];
      this.adjustments = [0, 1, 1, 1];
      this.customShader = null; // {name, text}
      this.contentFps = 0;
      this.speed = 1;
      // Zustand
      this.videoW = 0; this.videoH = 0;
      this.slots = Array.from({ length: SLOT_COUNT }, () => ({ tex: null, fbo: null, flowTex: null, flowFbo: null, bwdTex: null, bwdFbo: null, cutTex: null, cutFbo: null, confTex: null, confFbo: null, confValid: false, roi: FULL.slice(), valid: false, flowValid: false, bwdValid: false, cutValid: false, linked: false, ts: 0, seq: 0 }));
      this.frameW = 0; this.frameH = 0; this.frameLevels = 1;
      this.srcTex = null; this.srcFbo = null; this.srcW = 0; this.srcH = 0; this.srcValid = false;
      this.videoTex = gl.createTexture();
      // Bildverzögerung (Ton kommt z. B. über Bluetooth später): Videobilder in Originalgröße puffern und erst
      // nach videoDelay Sekunden in die Pipeline geben
      this.videoDelay = 0; this.delayQueue = []; this.delayPool = [];
      this.levelTex = []; this.levelFbo = [];
      this.seq = 0; this.lastIngest = null; this.displayed = null; this.discontinuity = false;
      this.interval = 0; // Medienzeit zwischen Bildern (EMA)
      this.vsyncMs = 16.7; this.lastDraw = 0;
      this.roi = FULL.slice(); this.appliedRoi = FULL.slice();
      this.calibrator = new Calibrator(); this.autoChosen = 'EDGE'; this.autoDowngrade = 0; this.measureCounter = 0;
      /** Inhalt für die Automatik: 'auto' (erkennen), 'film' (Film & Spiele) oder 'anime' (Anime & Zeichentrick) */
      this.contentType = 'auto';
      /** KI auch bei Filmen & Spielen (sonst nur bei Anime/Zeichentrick) */
      this.aiForFilm = true;
      /** Artefakt-Schutz der Zwischenbilder (0 aus, 1 normal, 2 stark) */
      this.artifactMask = 1;
      /** Zeilensprung (alte Camcorder, DV, DVD, 1080i) erkennen und Halbbilder trennen */
      this.deinterlace = true;
      // Deinterlacer: Rohbild im Wechsel (Bewegungsvergleich), Kamm-Anteil (Mipmap), Zustand 1×1 im Wechsel
      this.raw = [{ tex: null, fbo: null }, { tex: null, fbo: null }]; this.rawIdx = 0; this.rawW = 0; this.rawH = 0; this.rawPrevValid = false;
      this.comb = { tex: null, fbo: null }; this.deintOut = { tex: null, fbo: null };
      this.deintState = [{ tex: null, fbo: null }, { tex: null, fbo: null }]; this.stateIdx = 0; this.deintReset = true;
      this._deintRead = { at: 0, on: false };
      /** Geladenes Realfilm-Modell {name, text} für Filme & Spiele in der Automatik (null = Anime4K) */
      this.realModel = null; this.realFailed = null;
      /** Schwere Anime-Netze aus dem Katalog [{id, name, text}] (aufsteigend nach Aufwand); die Automatik nimmt sie
       * nach KI VL, wenn die Grafikkarte sie im Zeitbudget schafft (z. B. ArtCNN am PC) */
      this.animePlus = []; this.extFailed = {};
      this.detector = new ContentDetector(); this.detectCount = 0;
      this.ai = null; this.aiFor = null; this.aiFailed = false;
      this.roiTex = null; this.roiFbo = null; this.roiW = 0; this.roiH = 0;
      this.aiOut = [{ tex: null, fbo: null, w: 0, h: 0 }, { tex: null, fbo: null, w: 0, h: 0 }];
      this.applied = '';
      this.upscaleInfo = '';
      this.note = '';
      this.lastLag = 0;
      this.stats = { srcFps: 0, outFps: 0, generatedPct: 0, active: '–', frame: '', flow: '', upscaler: '', lagMs: 0 };
      this._sw = { start: 0, frames: 0, unique: 0, draws: 0, generated: 0, lastSeq: -1, lastT: -1, ingests: 0 };
      // Programme
      this.uniforms = new Map();
      this.quad = gl.createBuffer();
      gl.bindBuffer(gl.ARRAY_BUFFER, this.quad);
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
      this.vao = gl.createVertexArray();
      gl.bindVertexArray(this.vao);
      gl.enableVertexAttribArray(0);
      gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
      const S = this.S;
      this.pCopy = this.program(S.vs, COPY_FS);
      this.pDisplay = this.program(S.vs, S.display);
      this.pUpscale = this.program(S.vs, S.upscale);
      this.pBlit = this.program(S.vs, S.blit);
      this.pCut = this.program(S.vs, S.cut);
      this.pConf = S.conf ? this.program(S.vs, S.conf) : null;
      try {
        this.pComb = S.comb ? this.program(S.vs, S.comb) : null;
        this.pDeintState = S.deintState ? this.program(S.vs, S.deintState) : null;
        this.pDeint = S.deint ? this.program(S.vs, S.deint) : null;
      } catch (e) {
        this.pComb = this.pDeintState = this.pDeint = null;
      }
      this.pMedian = this.program(S.vs, S.median);
      this.pBoundary = this.program(S.vs, S.boundary);
      // Verdeckungen auffüllen (aufgedeckte Bereiche ohne Treffer); fehlt der Shader, entfällt der Durchgang
      try { this.pFill = S.fill ? this.program(S.vs, S.fill) : null; } catch (e) { this.pFill = null; }
      this.pCoarse = {}; this.pRefine = {};
      this.motionOk = true;
      this.activeQuality = null;
    }

    // ------------------------------------------------------------------ Hilfen
    program(vs, fs) {
      const gl = this.gl;
      const mk = (type, src) => {
        const s = gl.createShader(type);
        gl.shaderSource(s, src);
        gl.compileShader(s);
        if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error('Shader: ' + gl.getShaderInfoLog(s));
        return s;
      };
      const p = gl.createProgram();
      gl.attachShader(p, mk(gl.VERTEX_SHADER, vs));
      gl.attachShader(p, mk(gl.FRAGMENT_SHADER, fs));
      gl.bindAttribLocation(p, 0, 'aPos');
      gl.linkProgram(p);
      if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error('Programm: ' + gl.getProgramInfoLog(p));
      return p;
    }
    u(p, name) {
      let m = this.uniforms.get(p);
      if (!m) { m = new Map(); this.uniforms.set(p, m); }
      if (!m.has(name)) m.set(name, this.gl.getUniformLocation(p, name));
      return m.get(name);
    }
    drawQuad() {
      const gl = this.gl;
      gl.bindVertexArray(this.vao);
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    }
    bind(unit, tex) { const gl = this.gl; gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, tex); }
    texture(w, h, levels, mip, linear) {
      const gl = this.gl;
      const t = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D, t);
      gl.texStorage2D(gl.TEXTURE_2D, levels, gl.RGBA8, w, h);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, mip ? gl.LINEAR_MIPMAP_LINEAR : linear ? gl.LINEAR : gl.NEAREST);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, linear || mip ? gl.LINEAR : gl.NEAREST);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      return t;
    }
    fbo(tex) {
      const gl = this.gl;
      const f = gl.createFramebuffer();
      gl.bindFramebuffer(gl.FRAMEBUFFER, f);
      gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 0);
      return f;
    }
    del(tex, fbo) { if (fbo) this.gl.deleteFramebuffer(fbo); if (tex) this.gl.deleteTexture(tex); }
    levelsFor(size) { let l = 1; let s = size; while (s > 1) { s >>= 1; l++; } return Math.min(l, MAX_LEVELS); }
    get motionMode() { return this.mode === 'MOTION' || this.mode === 'MOTION_PRO'; }
    surface() { return [Math.max(1, this.canvas.width), Math.max(1, this.canvas.height)]; }

    // ------------------------------------------------------------------ Einstellungen
    setVideoSize(w, h) {
      if (w === this.videoW && h === this.videoH) return;
      this.videoW = w; this.videoH = h;
      this.resetContent();
      this.markDiscontinuity();
    }
    /** Neues Video: Inhalt neu erkennen. */
    resetContent() { this.detector.reset(); this.detectCount = 0; this.deintReset = true; }
    /** Anime/Zeichentrick (gewählt oder erkannt)? */
    get contentAnime() { return this.contentType === 'anime' || (this.contentType === 'auto' && this.detector.anime); }
    /** Darf die Automatik die KI nehmen? Bei Anime immer, bei Filmen/Spielen nur mit „KI auch bei Filmen & Spielen“. */
    get aiAllowed() { return this.contentAnime || this.aiForFilm; }
    /** Filme & Spiele mit geladenem (und funktionierendem) Realfilm-Modell -> RAVU & Co. statt Anime4K */
    get useReal() { return !!this.realModel && this.realFailed !== this.realModel.name && !this.contentAnime; }
    get contentLabel() {
      if (this.contentType === 'anime') return 'Anime';
      if (this.contentType === 'film') return 'Film/Spiel';
      return this.detector.known ? (this.detector.anime ? 'erkannt: Anime' : 'erkannt: Film/Spiel') : 'Inhalt wird erkannt…';
    }
    /** Vorschaubild 128×72 aus dem Quellbild lesen und einordnen (am Anfang dicht, dann alle ~2 s). */
    detectContent() {
      const gl = this.gl;
      const [tw, th] = ContentDetector.SIZE;
      if (!this.thumbTex) { this.thumbTex = this.texture(tw, th, 1, false, true); this.thumbFbo = this.fbo(this.thumbTex); }
      gl.bindFramebuffer(gl.FRAMEBUFFER, this.thumbFbo);
      gl.viewport(0, 0, tw, th);
      this.upscalePass(this.srcTex, tw, th, 0, 0);
      const px = new Uint8Array(tw * th * 4);
      gl.readPixels(0, 0, tw, th, gl.RGBA, gl.UNSIGNED_BYTE, px);
      const L = new Uint8Array(tw * th);
      for (let i = 0; i < L.length; i++) L[i] = (77 * px[i * 4] + 150 * px[i * 4 + 1] + 29 * px[i * 4 + 2]) >> 8;
      this.detector.push(L, tw, th);
    }
    markDiscontinuity() {
      this.discontinuity = true;
      if (this.delayQueue) this.dropDelayed();
      for (const s of this.slots) if (s !== this.displayed) s.valid = false;
    }
    /** Eigene Qualitätsstufe: fineLod 0–4 (feinste Stufe des Bewegungsfelds), coarseLod 3–7, bidirektional. */
    set customQuality(c) {
      if (!c) return;
      const fineLod = Math.max(0, Math.min(4, Math.round(Number(c.fineLod))));
      const coarseLod = Math.max(fineLod + 1, Math.min(7, Math.round(Number(c.coarseLod))));
      const next = { fineLod: Number.isFinite(fineLod) ? fineLod : 2, coarseLod: Number.isFinite(coarseLod) ? coarseLod : 5, bidirectional: !!c.bidirectional, label: 'Eigene' };
      const q = QUALITIES.CUSTOM;
      if (q.fineLod === next.fineLod && q.coarseLod === next.coarseLod && q.bidirectional === next.bidirectional) return;
      QUALITIES.CUSTOM = next;
      if (this.flowFor === 'CUSTOM') this.flowFor = null; // Bewegungsfeld neu anlegen
    }
    get customQuality() { return { ...QUALITIES.CUSTOM }; }
    effectiveQuality() {
      const q = this.quality;
      if (!this.slowMoBoost || !this.motionMode) return q;
      if (this.speed <= 0.3) return 'ULTRA';
      if (this.speed <= 0.6 && QUALITY_ORDER.indexOf(q) < QUALITY_ORDER.indexOf('QUALITY')) return 'QUALITY';
      return q;
    }
    effectiveUpscaler() {
      if (this.upscaler === 'OFF') return 'OFF';
      if (this.upscalerAuto) return this.autoChosen;
      return this.upscaler;
    }
    baseSourceSize() {
      let vw = this.videoW || 1280;
      let vh = this.videoH || 720;
      const s = Math.min(1, MAX_FRAME_DIM / Math.max(vw, vh));
      return [Math.max(2, Math.round(vw * s)), Math.max(2, Math.round(vh * s))];
    }
    sourceSize() {
      const base = this.baseSourceSize();
      if (!this.downscaleToDisplay || !ZoomRoi.isFull(this.roi)) return base;
      const [sw, sh] = this.surface();
      const r = this.displayRect;
      const onW = (r[2] - r[0]) * sw;
      const onH = (r[3] - r[1]) * sh;
      if (onW < 8 || onH < 8) return base;
      const ratio = Math.min(base[0] / onW, base[1] / onH);
      if (ratio < DOWNSCALE_STEP) return base;
      const k = Math.min(8, Math.floor(Math.log(ratio) / Math.log(DOWNSCALE_STEP)));
      if (k <= 0) return base;
      const f = Math.pow(DOWNSCALE_STEP, -k);
      return [Math.max(16, Math.round(base[0] * f)), Math.max(16, Math.round(base[1] * f))];
    }
    targetSizeFor(sw, sh, factor) {
      let f = factor;
      if (!factor) {
        const [w, h] = this.surface();
        f = Math.min(Math.max(w, h) / Math.max(sw, sh), Math.min(w, h) / Math.min(sw, sh));
      }
      f = Math.min(4, Math.max(1, f));
      if (f < 1.05) return [sw, sh];
      let tw = Math.round(sw * f);
      let th = Math.round(sh * f);
      const m = Math.max(tw, th);
      if (m > MAX_UPSCALED_DIM) { const k = MAX_UPSCALED_DIM / m; tw = Math.round(tw * k); th = Math.round(th * k); }
      return [Math.max(sw, tw), Math.max(sh, th)];
    }
    targetSize(sw, sh) {
      if (this.effectiveUpscaler() === 'OFF') return [sw, sh];
      const factor = this.upscalerAuto ? 0 : this.upscaleFactor;
      if (ZoomRoi.isFull(this.roi)) return this.targetSizeFor(sw, sh, factor);
      const rs = ZoomRoi.sourceSize(this.roi, sw, sh);
      const [w, h] = this.surface();
      let tw = Math.min(Math.round(w * ROI_SCREEN_SCALE), MAX_UPSCALED_DIM);
      let th = Math.min(Math.round(h * ROI_SCREEN_SCALE), MAX_UPSCALED_DIM);
      const cap = factor || MAX_ROI_FACTOR;
      let steps = 0;
      while (steps < 16 && Math.sqrt(tw * th / (rs[0] * rs[1])) > cap * 1.001) {
        tw = Math.max(8, Math.round(tw / 1.25)); th = Math.max(8, Math.round(th / 1.25)); steps++;
      }
      return [tw, th];
    }
    upscaleBudgetMs() {
      const fps = this.contentFps > 1 ? this.contentFps : 30;
      const iv = 1000 / (fps * Math.max(0.01, this.speed));
      let b = Math.min(0.4 * iv, 12);
      if (this.mode !== 'OFF' && this.playing) b = Math.min(b, 0.6 * this.vsyncMs);
      return Math.max(b, 2.5);
    }
    aiWorkMp(input, targetW) {
      const mp = input[0] * input[1] / 1e6;
      return targetW > input[0] * 2 * 1.15 && Math.max(input[0], input[1]) * 4 <= MAX_AI_DIM ? mp * 5 : mp;
    }

    // ------------------------------------------------------------------ Aufbau pro Bild
    prepare() {
      const q = this.effectiveQuality();
      if (q !== this.activeQuality) this.buildMotion(q);
      // Zoom-Ausschnitt
      const base = this.baseSourceSize();
      const [vw, vh] = this.surface();
      this.roi = this.zoomUpscale && this.upscaler !== 'OFF' && !ZoomRoi.sourceSuffices(this.displayRect, base[0], base[1], vw, vh)
        ? ZoomRoi.update(this.roi, this.displayRect, base[0], base[1]) : FULL.slice();
      // Automatik
      if (this.upscalerAuto && this.upscaler !== 'OFF') {
        this.calibrator.reset(`${this.videoW}x${this.videoH}`);
        const src = this.sourceSize();
        const full = ZoomRoi.isFull(this.roi);
        const needs = full ? this.targetSizeFor(src[0], src[1], 0)[0] > src[0] : true;
        const rs = ZoomRoi.sourceSize(this.roi, src[0], src[1]);
        // KI bei Anime immer; bei Filmen/Spielen nur, wenn erlaubt (schärfer, feine Naturtexturen wirken leicht gemalt)
        const aiOk = this.floatTargets && !this.aiFailed && this.aiAllowed;
        this.autoChosen = needs ? this.calibrator.choose(this.upscaleBudgetMs(), aiOk, this.autoDowngrade, this.aiWorkMp(rs, this.targetSize(src[0], src[1])[0]),
          this.useReal ? Calibrator.LADDER_REAL : this.animeLadder()) : 'EDGE';
      }
      this.ensureFrameTextures();
      if (this.flowFor !== this.activeQuality) this.allocateFlow();
      this.applySettingsIfChanged();
    }

    buildMotion(q) {
      this.activeQuality = q;
      try {
        if (!this.pCoarse[q]) this.pCoarse[q] = this.program(this.S.vs, this.S.coarse[q]);
        if (!this.pRefine[q]) this.pRefine[q] = this.program(this.S.vs, this.S.refine[q]);
        this.motionOk = true;
      } catch (e) {
        this.motionOk = false;
        this.onError('Bewegungsinterpolation wird von der Grafikkarte nicht unterstützt – nutze Überblendung.');
      }
      for (const s of this.slots) { s.flowValid = false; s.bwdValid = false; }
    }

    ensureFrameTextures() {
      const gl = this.gl;
      const [sw, sh] = this.sourceSize();
      if (sw !== this.srcW || sh !== this.srcH || !this.srcTex) {
        const restore = this.srcValid && this.srcTex && this.videoReady;
        this.del(this.srcTex, this.srcFbo);
        this.srcTex = this.texture(sw, sh, 1, false, true);
        this.srcFbo = this.fbo(this.srcTex);
        this.srcW = sw; this.srcH = sh;
        this.srcValid = false;
        if (restore) { this.copyVideoToSource(); this.srcValid = true; }
        if (this.ai) this.ai.releaseTargets();
      }
      const [w, h] = this.targetSize(sw, sh);
      if (w === this.frameW && h === this.frameH && this.slots[0].tex) return;
      for (const s of this.slots) {
        this.del(s.tex, s.fbo); this.del(s.cutTex, s.cutFbo); this.del(s.confTex, s.confFbo);
        s.tex = s.fbo = s.cutTex = s.cutFbo = s.confTex = s.confFbo = null;
        s.valid = s.flowValid = s.bwdValid = s.cutValid = s.confValid = false;
      }
      this.frameW = w; this.frameH = h;
      this.frameLevels = this.levelsFor(Math.max(w, h));
      const ratio = w / ZoomRoi.sourceSize(this.roi, this.srcW, this.srcH)[0];
      this.meLodOffset = Math.max(0, Math.floor(Math.log2(ratio) + 0.25));
      let cutLod = 0;
      while ((w >> (cutLod + 1)) >= 48 && cutLod + 1 < this.frameLevels) cutLod++;
      this.cutLod = cutLod;
      this.cutW = Math.max(1, w >> cutLod); this.cutH = Math.max(1, h >> cutLod);
      this.cutLevels = this.levelsFor(Math.max(this.cutW, this.cutH));
      for (const s of this.slots) {
        s.tex = this.texture(w, h, this.frameLevels, true, true); s.fbo = this.fbo(s.tex);
        s.cutTex = this.texture(this.cutW, this.cutH, this.cutLevels, true, true); s.cutFbo = this.fbo(s.cutTex);
        s.confTex = this.texture(this.cutW, this.cutH, this.cutLevels, true, true); s.confFbo = this.fbo(s.confTex);
      }
      this.lastIngest = null;
      this.displayed = null;
      this.allocateFlow();
      if (this.srcValid) {
        const slot = this.slots[0];
        this.processInto(slot);
        slot.ts = this.srcTs; slot.seq = ++this.seq; slot.valid = true; slot.linked = false;
        this.lastIngest = slot;
      }
      this.applied = this.settingsKey();
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    }

    allocateFlow() {
      for (let i = 0; i < MAX_LEVELS; i++) { this.del(this.levelTex[i], this.levelFbo[i]); this.levelTex[i] = this.levelFbo[i] = null; }
      this.del(this.coarseTex, this.coarseFbo); this.del(this.fineTmpTex, this.fineTmpFbo); this.del(this.fineTmp2Tex, this.fineTmp2Fbo);
      for (const s of this.slots) { this.del(s.flowTex, s.flowFbo); this.del(s.bwdTex, s.bwdFbo); s.flowTex = s.flowFbo = s.bwdTex = s.bwdFbo = null; s.flowValid = s.bwdValid = false; }
      const q = QUALITIES[this.activeQuality || 'BALANCED'];
      const W = this.frameW; const H = this.frameH;
      if (!W) return;
      let cl = q.coarseLod + this.meLodOffset;
      while (cl > 1 && (Math.min(W, H) >> cl) < 4) cl--;
      cl = Math.max(1, Math.min(cl, this.frameLevels - 1));
      const fl = Math.max(0, Math.min(q.fineLod + this.meLodOffset, cl - 1));
      this.coarseLod = cl; this.fineLod = fl;
      this.fineW = Math.max(1, W >> fl); this.fineH = Math.max(1, H >> fl);
      this.coarseW = Math.max(1, W >> cl); this.coarseH = Math.max(1, H >> cl);
      this.coarseTex = this.texture(this.coarseW, this.coarseH, 1, false, false); this.coarseFbo = this.fbo(this.coarseTex);
      for (let lod = cl - 1; lod > fl; lod--) {
        this.levelTex[lod] = this.texture(Math.max(1, W >> lod), Math.max(1, H >> lod), 1, false, false);
        this.levelFbo[lod] = this.fbo(this.levelTex[lod]);
      }
      this.fineTmpTex = this.texture(this.fineW, this.fineH, 1, false, false); this.fineTmpFbo = this.fbo(this.fineTmpTex);
      this.fineTmp2Tex = this.texture(this.fineW, this.fineH, 1, false, false); this.fineTmp2Fbo = this.fbo(this.fineTmp2Tex);
      for (const s of this.slots) {
        s.flowTex = this.texture(this.fineW, this.fineH, 1, false, false); s.flowFbo = this.fbo(s.flowTex);
        if (q.bidirectional) { s.bwdTex = this.texture(this.fineW, this.fineH, 1, false, false); s.bwdFbo = this.fbo(s.bwdTex); }
      }
      this.flowFor = this.activeQuality;
    }

    settingsKey() {
      return [this.effectiveUpscaler(), this.sharpness, this.upscaleFactor, this.customShader ? this.customShader.name : '', this.realModel ? this.realModel.name : '', this.roi.join(','), this.animePlus.map((m) => m.id).join('+')].join('|');
    }

    applySettingsIfChanged() {
      const key = this.settingsKey();
      if (key === this.applied) return;
      const roiChanged = this.roi.join(',') !== (this.applied.split('|')[4] || '');
      this.applied = key;
      const last = this.lastIngest;
      if (this.srcValid && last && last.valid) {
        this.processInto(last);
        last.flowValid = last.bwdValid = false;
        if (roiChanged) { last.linked = false; last.cutValid = false; }
      }
    }

    // ------------------------------------------------------------------ Bildannahme
    /** Neues Videobild (aus requestVideoFrameCallback). mediaTime in Sekunden. */
    ingest(source, mediaTime) {
      if (!this.videoW) return;
      const q = this.delayQueue;
      if (this.videoDelay > 0.001 && this.playing) {
        // Sprung (Spulen) oder Lücke: Puffer verwerfen, sonst zeigt die Anzeige kurz Bilder von vorher
        const lastQ = q.length ? q[q.length - 1].ts : null;
        if (lastQ !== null && (mediaTime <= lastQ || mediaTime - lastQ > Math.max(1, this.videoDelay * 2))) this.dropDelayed();
        const e = this.delayPool.pop() || { tex: this.gl.createTexture() };
        if (!this.upload(e.tex, source)) { this.delayPool.push(e); return; }
        e.ts = mediaTime;
        q.push(e);
        // Speicher begrenzen (~400 MB): ältestes Bild sofort zeigen (dann etwas weniger Verzögerung)
        const limit = Math.max(4, Math.floor(400e6 / Math.max(1, this.videoW * this.videoH * 4)));
        while (q.length > limit) this.feedDelayed(q.shift());
        return;
      }
      if (q.length) this.flushDelayed();
      if (!this.upload(this.videoTex, source)) return;
      this.processVideo(mediaTime);
    }

    /** Videobild in eine Textur laden; false, wenn die Quelle keinen Zugriff erlaubt */
    upload(tex, source) {
      const gl = this.gl;
      gl.bindTexture(gl.TEXTURE_2D, tex);
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true);
      try {
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, source);
      } catch (e) {
        gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
        this.onError('Videobild kann nicht gelesen werden (Quelle erlaubt keinen Zugriff).');
        return false;
      }
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      return true;
    }

    /** Gepuffertes Bild in die Pipeline geben (Textur tauschen statt kopieren) */
    feedDelayed(e) {
      const t = this.videoTex;
      this.videoTex = e.tex;
      e.tex = t;
      this.delayPool.push(e);
      this.processVideo(e.ts);
    }
    /** Alle gepufferten Bilder bis Medienzeit `upTo` einspeisen */
    pumpDelayed(upTo) {
      const q = this.delayQueue;
      while (q.length && q[0].ts <= upTo) this.feedDelayed(q.shift());
    }
    flushDelayed() { this.pumpDelayed(Infinity); }
    dropDelayed() { while (this.delayQueue.length) this.delayPool.push(this.delayQueue.shift()); }
    /** Gepufferte Bilder (für Tests/Statistik) */
    get delayedFrames() { return this.delayQueue.length; }

    /** Bild aus this.videoTex verarbeiten (Quelle kopieren, hochrechnen, Bewegungsfeld) */
    processVideo(mediaTime) {
      this.videoReady = true;
      this.prepare();
      const ts = mediaTime;
      const prev = this.lastIngest;
      let linked = !!(prev && prev.valid);
      if (this.discontinuity) { linked = false; this.discontinuity = false; }
      if (prev && prev.valid) {
        const dt = ts - prev.ts;
        if (dt <= 0) {
          for (const s of this.slots) if (s.valid && s !== this.displayed && s.ts >= ts) s.valid = false;
          linked = false;
        } else if (dt > this.maxLinkGap()) linked = false;
      }
      if (prev && prev.roi.join(',') !== this.roi.join(',')) linked = false;
      const slot = this.pickSlot(prev);
      this.copySource();
      this.srcValid = true;
      this.srcTs = ts;
      if (this.upscalerAuto && this.upscaler !== 'OFF' && this.contentType === 'auto' && (!this.aiForFilm || this.realModel)) {
        const n = this.detectCount++;
        if (n < 12 ? n % 4 === 1 : n % 60 === 0) this.detectContent();
      }
      this.processInto(slot);
      slot.ts = ts; slot.seq = ++this.seq; slot.valid = true; slot.linked = linked;
      slot.flowValid = slot.bwdValid = slot.cutValid = slot.confValid = false;
      if (linked && prev) {
        const dt = ts - prev.ts;
        this.interval = this.interval === 0 ? dt : this.interval * 0.8 + dt * 0.2;
        if (this.mode !== 'OFF') this.computeCut(prev, slot);
        if (this.motionMode && this.motionOk) {
          this.flow(prev, slot, true);
          if (QUALITIES[this.activeQuality].bidirectional) this.flow(prev, slot, false);
        }
      }
      this.lastIngest = slot;
      this._sw.ingests++;
    }

    /** Deinterlacer anwendbar? (eingeschaltet, Shader da, Videohöhe wie bei Halbbild-Formaten bis 1080i) */
    deintPossible() {
      return !!(this.deinterlace && this.pDeint && this.pComb && this.pDeintState && this.videoH > 0 && this.videoH <= 1100);
    }

    /**
     * Neues Videobild in die Quelltextur: direkt oder über den Deinterlacer. Halbbilder lassen sich nur in voller
     * Zeilenzahl trennen – ist die Quelle auf Anzeigegröße verkleinert, wird erst in voller Größe getrennt, dann verkleinert.
     */
    copySource() {
      const gl = this.gl;
      if (!this.deintPossible()) {
        this.copyVideoToSource();
        if (this.raw[0].tex) this.releaseDeint();
        this.rawPrevValid = false;
        return;
      }
      const [bw, bh] = this.baseSourceSize();
      const direct = this.srcW === bw && this.srcH === bh;
      this.ensureDeint(bw, bh, !direct);
      const cur = this.rawIdx;
      const prev = 1 - cur;
      this.copyVideoToSource(this.raw[cur].fbo, bw, bh);
      // 1) Kamm-Anteil (je zwei Zeilen ein Wert, nur bewegte), Mittelwert per Mipmap
      const ch = Math.max(1, bh >> 1);
      gl.bindFramebuffer(gl.FRAMEBUFFER, this.comb.fbo);
      gl.viewport(0, 0, bw, ch);
      gl.useProgram(this.pComb);
      this.bind(0, this.raw[cur].tex);
      this.bind(1, this.raw[prev].tex);
      gl.uniform1i(this.u(this.pComb, 'uCur'), 0);
      gl.uniform1i(this.u(this.pComb, 'uPrev'), 1);
      gl.uniform1i(this.u(this.pComb, 'uPrevOn'), this.rawPrevValid ? 1 : 0);
      this.drawQuad();
      this.bind(0, this.comb.tex);
      gl.generateMipmap(gl.TEXTURE_2D);
      // 2) Zustand mit Nachlauf
      const next = 1 - this.stateIdx;
      gl.bindFramebuffer(gl.FRAMEBUFFER, this.deintState[next].fbo);
      gl.viewport(0, 0, 1, 1);
      gl.useProgram(this.pDeintState);
      this.bind(0, this.comb.tex);
      this.bind(1, this.deintState[this.stateIdx].tex);
      gl.uniform1i(this.u(this.pDeintState, 'uComb'), 0);
      gl.uniform1i(this.u(this.pDeintState, 'uState'), 1);
      gl.uniform1i(this.u(this.pDeintState, 'uReset'), this.deintReset ? 1 : 0);
      this.deintReset = false;
      this.drawQuad();
      this.stateIdx = next;
      // 3) Halbbilder trennen -> Quelltextur (bzw. Zwischentextur in voller Größe, dann verkleinern)
      gl.bindFramebuffer(gl.FRAMEBUFFER, direct ? this.srcFbo : this.deintOut.fbo);
      gl.viewport(0, 0, bw, bh);
      gl.useProgram(this.pDeint);
      this.bind(0, this.raw[cur].tex);
      this.bind(1, this.raw[prev].tex);
      this.bind(2, this.deintState[this.stateIdx].tex);
      gl.uniform1i(this.u(this.pDeint, 'uCur'), 0);
      gl.uniform1i(this.u(this.pDeint, 'uPrev'), 1);
      gl.uniform1i(this.u(this.pDeint, 'uState'), 2);
      gl.uniform1i(this.u(this.pDeint, 'uPrevOn'), this.rawPrevValid ? 1 : 0);
      this.drawQuad();
      if (!direct) this.copyVideoToSource(this.srcFbo, this.srcW, this.srcH, this.deintOut.tex, bw);
      gl.activeTexture(gl.TEXTURE0);
      this.rawPrevValid = true;
      this.rawIdx = prev;
    }

    ensureDeint(w, h, needOut) {
      if (this.rawW !== w || this.rawH !== h || !this.raw[0].tex) {
        this.releaseDeint();
        for (let i = 0; i < 2; i++) {
          this.raw[i].tex = this.texture(w, h, 1, false, false); this.raw[i].fbo = this.fbo(this.raw[i].tex);
          this.deintState[i].tex = this.texture(1, 1, 1, false, false); this.deintState[i].fbo = this.fbo(this.deintState[i].tex);
        }
        const ch = Math.max(1, h >> 1);
        this.comb.tex = this.texture(w, ch, this.levelsFor(Math.max(w, ch)), true, true);
        this.comb.fbo = this.fbo(this.comb.tex);
        this.rawW = w; this.rawH = h;
        this.rawPrevValid = false;
        this.deintReset = true;
      }
      if (needOut && !this.deintOut.tex) { this.deintOut.tex = this.texture(w, h, 1, false, true); this.deintOut.fbo = this.fbo(this.deintOut.tex); }
    }

    releaseDeint() {
      for (const r of this.raw.concat(this.deintState, [this.comb, this.deintOut])) { this.del(r.tex, r.fbo); r.tex = r.fbo = null; }
      this.rawW = this.rawH = 0;
    }

    /**
     * Zustand des Deinterlacers: {on, score} (Anteil gekämmter Stellen im letzten Bild). Liest 1 Pixel von der GPU –
     * nur für Statistik/Tests, höchstens alle 400 ms (außer force).
     */
    deinterlaceState(force = false) {
      const now = typeof performance !== 'undefined' ? performance.now() : Date.now();
      if (!force && now - this._deintRead.at < 400) return this._deintRead;
      const gl = this.gl;
      const st = this.deintState[this.stateIdx];
      let r = { at: now, on: false, score: 0, level: 0 };
      if (this.deintPossible() && st.fbo && this.rawPrevValid) {
        const px = new Uint8Array(4);
        gl.bindFramebuffer(gl.FRAMEBUFFER, st.fbo);
        gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px);
        gl.bindFramebuffer(gl.FRAMEBUFFER, null);
        r = { at: now, on: px[0] > 32, level: px[0] / 255, score: px[1] / 255 };
      }
      this._deintRead = r;
      return r;
    }

    /** Videobild (oder eine andere Textur der Breite inW) nach target kopieren, beim Verkleinern mit 4 Abtastpunkten. */
    copyVideoToSource(target, w = this.srcW, h = this.srcH, tex = this.videoTex, inW = this.videoW) {
      const gl = this.gl;
      gl.bindFramebuffer(gl.FRAMEBUFFER, target || this.srcFbo);
      gl.viewport(0, 0, w, h);
      gl.useProgram(this.pCopy);
      this.bind(0, tex);
      gl.uniform1i(this.u(this.pCopy, 'uTex'), 0);
      gl.uniform2f(this.u(this.pCopy, 'uOutSize'), w, h);
      const down = inW > w * 1.3;
      gl.uniform2f(this.u(this.pCopy, 'uOff'), down ? 0.25 / w : 0, down ? 0.25 / h : 0);
      this.drawQuad();
    }

    pickSlot(prev) {
      let best = null;
      const shown = this.displayed;
      const next = shown ? this.successor(shown) : null;
      for (const s of this.slots) {
        if (s === prev || s === shown || s === next) continue;
        if (!s.valid) return s;
        if (!best || s.seq < best.seq) best = s;
      }
      return best || this.slots.find((s) => s !== prev);
    }

    expectedInterval() {
      const sp = Math.max(0.01, this.speed);
      if (this.contentFps > 1 && this.contentFps < 400) return 1 / this.contentFps;
      return this.interval || 1 / 30;
    }
    maxLinkGap() { return Math.max(MAX_LINK_GAP, Math.min(5, this.expectedInterval() * 2.5)); }

    // ------------------------------------------------------------------ Hochrechnen
    processInto(slot) {
      const gl = this.gl;
      const mode = this.effectiveUpscaler();
      const sharp = Math.min(1, Math.max(0, this.sharpness));
      const sroi = this.roi.slice();
      slot.roi = sroi;
      const fullRoi = ZoomRoi.isFull(sroi);
      const rs = ZoomRoi.sourceSize(sroi, this.srcW, this.srcH);
      const upscaling = !fullRoi || this.frameW !== this.srcW || this.frameH !== this.srcH;
      const isAi = isAiMode(mode);
      const workMp = isAi ? this.aiWorkMp(rs, this.frameW) : this.frameW * this.frameH / 1e6;
      this.lastWorkMp = workMp;
      let done = false;
      let note = '';
      const measure = mode !== 'OFF' && (upscaling || sharp > 0) && (!this.calibrator.calibrated(mode) || ++this.measureCounter % 90 === 0);
      const t0 = performance.now();
      if (measure) this.sync();
      const tStart = performance.now();
      if (isAi && upscaling) {
        const net = this.ensureAi(mode);
        if (net) {
          try { this.runAi(net, slot, sharp, sroi); done = true; } catch (e) {
            console.warn('KI-Upscaler fehlgeschlagen', e);
            net.release(); this.ai = null; this.aiFor = null;
            if (mode === 'REAL') this.realFailed = this.realModel && this.realModel.name;
            else if (mode.startsWith('EXT:')) this.extFailed[mode.slice(4)] = true;
            else if (mode !== 'CUSTOM') this.aiFailed = true;
            note = 'KI-Fehler → Kantenadaptiv';
          }
        } else note = 'KI nicht verfügbar → Kantenadaptiv';
      }
      if (!done) {
        if (mode === 'OFF' || (!upscaling && sharp <= 0)) this.blit(this.srcTex, slot.fbo, this.frameW, this.frameH);
        else {
          gl.bindFramebuffer(gl.FRAMEBUFFER, slot.fbo);
          gl.viewport(0, 0, this.frameW, this.frameH);
          this.upscalePass(this.srcTex, this.frameW, this.frameH, mode === 'BICUBIC' ? 0 : 1, sharp, sroi);
        }
      }
      if (measure && (done || !isAi || !upscaling)) {
        this.sync(slot.fbo);
        this.calibrator.record(mode, performance.now() - tStart, workMp);
      }
      void t0;
      this.note = note;
      const cost = done || !isAi ? this.calibrator.cost(mode, workMp) : null;
      const budget = this.upscaleBudgetMs();
      let info = '';
      if (this.upscalerAuto && mode !== 'OFF') info += `Automatisch${this.aiForFilm && this.contentType === 'auto' ? '' : ' (' + this.contentLabel + ')'}: ${this.modeLabel(mode)} · `;
      if (mode === 'CUSTOM' && this.customShader) info += this.customShader.name + ' · ';
      if (mode === 'REAL' && this.realModel) info += this.realModel.name + ' · ';
      if (!fullRoi) info += 'Zoom-Ausschnitt ';
      info += `${rs[0]}×${rs[1]} → ${this.frameW}×${this.frameH}`;
      if (this.frameW !== rs[0]) info += ` (×${(this.frameW / rs[0]).toFixed(2).replace('.', ',')})`;
      if (cost !== null) {
        info += ` · ${cost.toFixed(1).replace('.', ',')} ms/Bild`;
        if (cost > budget) info += ` – zu langsam (Budget ${Math.round(budget)} ms)`;
      }
      if (note) info += ' · ' + note;
      this.upscaleInfo = info;
      this.bind(0, slot.tex);
      gl.generateMipmap(gl.TEXTURE_2D);
    }

    /** Wartet auf die GPU (1-Pixel-Lesen) – nur für Zeitmessungen. */
    sync(fbo) {
      const gl = this.gl;
      const px = new Uint8Array(4);
      gl.bindFramebuffer(gl.FRAMEBUFFER, fbo || this.srcFbo);
      gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, px);
    }

    blit(src, fbo, w, h) {
      const gl = this.gl;
      gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
      gl.viewport(0, 0, w, h);
      // Quelle kann kleiner sein als das Ziel (Upscaler aus, Ausschnitt) -> bikubisch statt 1:1
      if (w === this.srcW && h === this.srcH && src === this.srcTex) {
        gl.useProgram(this.pBlit);
        this.bind(0, src);
        gl.uniform1i(this.u(this.pBlit, 'uTex'), 0);
        this.drawQuad();
      } else this.upscalePass(src, w, h, 0, 0);
    }

    upscalePass(src, w, h, kernel, sharp, rect) {
      const gl = this.gl;
      const p = this.pUpscale;
      gl.useProgram(p);
      this.bind(0, src);
      gl.uniform1i(this.u(p, 'uSrc'), 0);
      gl.uniform4f(this.u(p, 'uRect'), 0, 0, w, h);
      const r = rect || FULL;
      gl.uniform4f(this.u(p, 'uSrcRect'), r[0], r[1], r[2], r[3]);
      gl.uniform1i(this.u(p, 'uKernel'), kernel);
      gl.uniform1f(this.u(p, 'uSharp'), sharp);
      this.drawQuad();
    }

    /** Anime-Leiter der Automatik: Anime4K bis VL, danach geladene schwere Netze (ArtCNN …) */
    animeLadder() {
      if (!this.animePlus.length) return Calibrator.LADDER;
      return Calibrator.LADDER.concat(this.animePlus.filter((m) => !this.extFailed[m.id]).map((m) => 'EXT:' + m.id));
    }

    modeLabel(mode) {
      if (String(mode).startsWith('EXT:')) { const m = this.animePlus.find((x) => 'EXT:' + x.id === mode); return m ? m.name : mode.slice(4); }
      return UPSCALER_LABELS[mode] || mode;
    }

    modelText(mode) {
      if (String(mode).startsWith('EXT:')) { const m = this.animePlus.find((x) => 'EXT:' + x.id === mode); return m ? m.text : null; }
      if (mode === 'CUSTOM') return this.customShader ? this.customShader.text : null;
      if (mode === 'REAL') return this.realModel ? this.realModel.text : null;
      return this.assets[MODEL_ASSETS[mode]] || null;
    }

    ensureAi(mode) {
      const key = mode === 'CUSTOM' ? 'CUSTOM:' + (this.customShader ? this.customShader.name : '')
        : mode === 'REAL' ? 'REAL:' + (this.realModel ? this.realModel.name : '') : mode;
      if (this.aiFor === key) return this.ai;
      if (this.ai) this.ai.release();
      this.ai = null;
      this.aiFor = key;
      if (!this.floatTargets) return null;
      const text = this.modelText(mode);
      if (!text) return null;
      try {
        const net = new MpvHook.HookRunner(MpvHook.parseShader(text), {
          gl: this.gl, program: (vs, fs) => this.program(vs, fs), drawQuad: () => this.drawQuad(),
          vs: this.S.vs, lumaIn: this.S.lumaIn, lumaCombine: this.S.lumaCombine, blit: this.S.blit
        });
        if (!net.ok) throw new Error('kein Ergebnis');
        this.ai = net;
        return net;
      } catch (e) {
        console.warn('KI-Upscaler kann nicht gebaut werden', e);
        if (mode === 'REAL') { this.realFailed = this.realModel && this.realModel.name; return null; } // dann wieder Anime4K
        if (mode.startsWith('EXT:')) { this.extFailed[mode.slice(4)] = true; return null; } // dann KI VL
        this.onError(mode === 'CUSTOM' ? 'Eigener Upscaler läuft auf dieser Grafikkarte nicht – nutze Kantenadaptiv.' : 'KI-Upscaler wird nicht unterstützt – nutze Kantenadaptiv.');
        if (mode !== 'CUSTOM') this.aiFailed = true;
        return null;
      }
    }

    aiTarget(i, w, h) {
      const t = this.aiOut[i];
      if (!t.tex || t.w !== w || t.h !== h) {
        this.del(t.tex, t.fbo);
        t.tex = this.texture(w, h, 1, false, true); t.fbo = this.fbo(t.tex); t.w = w; t.h = h;
      }
      return t;
    }

    runAi(net, slot, sharp, sroi) {
      const gl = this.gl;
      let input = this.srcTex;
      const full = ZoomRoi.isFull(sroi);
      const rs = full ? [this.srcW, this.srcH] : ZoomRoi.sourceSize(sroi, this.srcW, this.srcH);
      let iw = rs[0];
      let ih = rs[1];
      let o1 = net.outputSize(iw, ih, this.frameW, this.frameH);
      const cap = Math.min(MAX_AI_DIM, Math.max(this.frameW, this.frameH) * 1.5);
      const big = Math.max(o1[0], o1[1]);
      if (big > cap) { const k = cap / big; iw = Math.max(8, Math.floor(iw * k)); ih = Math.max(8, Math.floor(ih * k)); }
      if (!full || iw !== rs[0] || ih !== rs[1]) {
        if (!this.roiTex || this.roiW !== iw || this.roiH !== ih) {
          this.del(this.roiTex, this.roiFbo);
          this.roiTex = this.texture(iw, ih, 1, false, true); this.roiFbo = this.fbo(this.roiTex); this.roiW = iw; this.roiH = ih;
        }
        gl.bindFramebuffer(gl.FRAMEBUFFER, this.roiFbo);
        gl.viewport(0, 0, iw, ih);
        this.upscalePass(this.srcTex, iw, ih, 0, 0, full ? null : sroi);
        input = this.roiTex;
        o1 = net.outputSize(iw, ih, this.frameW, this.frameH);
      }
      const t1 = this.aiTarget(0, o1[0], o1[1]);
      net.run(input, iw, ih, t1.fbo, this.frameW, this.frameH);
      let offX = net.outputOffset[0];
      let offY = net.outputOffset[1];
      let cur = t1.tex;
      let cw = o1[0];
      let ch = o1[1];
      if (this.frameW > cw * 1.15) {
        const o2 = net.outputSize(cw, ch, this.frameW, this.frameH);
        if (Math.max(o2[0], o2[1]) <= MAX_AI_DIM) {
          const t2 = this.aiTarget(1, o2[0], o2[1]);
          net.run(t1.tex, cw, ch, t2.fbo, this.frameW, this.frameH);
          offX += net.outputOffset[0]; offY += net.outputOffset[1];
          cur = t2.tex; cw = o2[0]; ch = o2[1];
        }
      }
      const shifted = offX !== 0 || offY !== 0;
      if (cw === this.frameW && ch === this.frameH && sharp <= 0 && !shifted) {
        gl.bindFramebuffer(gl.FRAMEBUFFER, slot.fbo);
        gl.viewport(0, 0, this.frameW, this.frameH);
        gl.useProgram(this.pBlit);
        this.bind(0, cur);
        gl.uniform1i(this.u(this.pBlit, 'uTex'), 0);
        this.drawQuad();
      } else {
        gl.bindFramebuffer(gl.FRAMEBUFFER, slot.fbo);
        gl.viewport(0, 0, this.frameW, this.frameH);
        this.upscalePass(cur, this.frameW, this.frameH, 0, sharp, shifted ? [offX, offY, 1, 1] : null);
      }
    }

    // ------------------------------------------------------------------ Bewegung
    computeCut(a, b) {
      const gl = this.gl;
      gl.bindFramebuffer(gl.FRAMEBUFFER, b.cutFbo);
      gl.viewport(0, 0, this.cutW, this.cutH);
      gl.useProgram(this.pCut);
      this.bind(0, a.tex); this.bind(1, b.tex);
      gl.uniform1i(this.u(this.pCut, 'uA'), 0);
      gl.uniform1i(this.u(this.pCut, 'uB'), 1);
      gl.uniform1i(this.u(this.pCut, 'uLod'), this.cutLod);
      this.drawQuad();
      this.bind(0, b.cutTex);
      gl.generateMipmap(gl.TEXTURE_2D);
      b.cutValid = true;
    }

    /** Bewegungsfeld (vorwärts: Raster von B, gesucht in A; rückwärts umgekehrt). */
    flow(a, b, forward) {
      const gl = this.gl;
      const q = this.activeQuality;
      const searchIn = forward ? a : b;
      const grid = forward ? b : a;
      const cl = this.coarseLod;
      const fl = this.fineLod;
      let p = this.pCoarse[q];
      gl.bindFramebuffer(gl.FRAMEBUFFER, this.coarseFbo);
      gl.viewport(0, 0, this.coarseW, this.coarseH);
      gl.useProgram(p);
      this.bind(0, searchIn.tex); this.bind(1, grid.tex);
      gl.uniform1i(this.u(p, 'uPrev'), 0); gl.uniform1i(this.u(p, 'uCurr'), 1); gl.uniform1i(this.u(p, 'uLod'), cl);
      this.drawQuad();
      p = this.pRefine[q];
      gl.useProgram(p);
      let pred = this.coarseTex;
      const temporal = forward && a.flowValid && a.flowTex;
      for (let lod = cl - 1; lod >= fl; lod--) {
        const outFbo = lod === fl ? this.fineTmpFbo : this.levelFbo[lod];
        const outTex = lod === fl ? this.fineTmpTex : this.levelTex[lod];
        gl.bindFramebuffer(gl.FRAMEBUFFER, outFbo);
        gl.viewport(0, 0, Math.max(1, this.frameW >> lod), Math.max(1, this.frameH >> lod));
        this.bind(0, searchIn.tex); this.bind(1, grid.tex); this.bind(2, pred); this.bind(3, temporal ? a.flowTex : pred);
        gl.uniform1i(this.u(p, 'uPrev'), 0); gl.uniform1i(this.u(p, 'uCurr'), 1); gl.uniform1i(this.u(p, 'uPred'), 2);
        gl.uniform1i(this.u(p, 'uTemporal'), 3); gl.uniform1i(this.u(p, 'uUseTemporal'), temporal ? 1 : 0);
        gl.uniform1i(this.u(p, 'uLod'), lod);
        this.drawQuad();
        pred = outTex;
      }
      const boundary = QUALITIES[q].bidirectional || this.mode === 'MOTION_PRO';
      const fill = !!this.pFill && this.artifactMask > 0;
      const target = forward ? b.flowFbo : b.bwdFbo;
      // Median -> [Grenzen] -> [Verdeckungen auffüllen] -> Ziel (Zwischenstände wechseln zwischen fineTmp2 und fineTmp)
      gl.bindFramebuffer(gl.FRAMEBUFFER, boundary || fill ? this.fineTmp2Fbo : target);
      gl.viewport(0, 0, this.fineW, this.fineH);
      gl.useProgram(this.pMedian);
      this.bind(0, this.fineTmpTex);
      gl.uniform1i(this.u(this.pMedian, 'uFlow'), 0);
      this.drawQuad();
      let last = this.fineTmp2Tex;
      if (boundary) {
        p = this.pBoundary;
        gl.bindFramebuffer(gl.FRAMEBUFFER, fill ? this.fineTmpFbo : target);
        gl.viewport(0, 0, this.fineW, this.fineH);
        gl.useProgram(p);
        this.bind(0, searchIn.tex); this.bind(1, grid.tex); this.bind(2, this.fineTmp2Tex);
        gl.uniform1i(this.u(p, 'uPrev'), 0); gl.uniform1i(this.u(p, 'uCurr'), 1); gl.uniform1i(this.u(p, 'uPred'), 2); gl.uniform1i(this.u(p, 'uLod'), fl);
        this.drawQuad();
        last = this.fineTmpTex;
      }
      if (fill) {
        // zwei Durchgänge: erster -> anderer Zwischenspeicher, zweiter (reicht frisch gesetzte Vektoren weiter) -> Ziel
        p = this.pFill;
        gl.useProgram(p);
        gl.viewport(0, 0, this.fineW, this.fineH);
        gl.uniform1i(this.u(p, 'uPrev'), 0); gl.uniform1i(this.u(p, 'uCurr'), 1); gl.uniform1i(this.u(p, 'uFlow'), 2); gl.uniform1i(this.u(p, 'uLod'), fl);
        this.bind(0, searchIn.tex); this.bind(1, grid.tex);
        const mid = last === this.fineTmpTex ? [this.fineTmp2Tex, this.fineTmp2Fbo] : [this.fineTmpTex, this.fineTmpFbo];
        gl.bindFramebuffer(gl.FRAMEBUFFER, mid[1]);
        this.bind(2, last);
        this.drawQuad();
        gl.bindFramebuffer(gl.FRAMEBUFFER, target);
        this.bind(2, mid[0]);
        this.drawQuad();
      }
      if (forward) b.flowValid = true; else b.bwdValid = true;
      if (forward && this.artifactMask > 0) this.computeConf(a, b);
    }

    /** Güte des Bewegungsfelds (für die Notbremse in der Anzeige), Mittelwert per Mipmap */
    computeConf(a, b) {
      if (!this.pConf || !b.confFbo || !b.flowTex) return;
      const gl = this.gl;
      gl.bindFramebuffer(gl.FRAMEBUFFER, b.confFbo);
      gl.viewport(0, 0, this.cutW, this.cutH);
      gl.useProgram(this.pConf);
      this.bind(0, a.tex); this.bind(1, b.tex); this.bind(2, b.flowTex);
      gl.uniform1i(this.u(this.pConf, 'uA'), 0); gl.uniform1i(this.u(this.pConf, 'uB'), 1);
      gl.uniform1i(this.u(this.pConf, 'uFlow'), 2); gl.uniform1i(this.u(this.pConf, 'uLod'), this.cutLod);
      this.drawQuad();
      this.bind(0, b.confTex);
      gl.generateMipmap(gl.TEXTURE_2D);
      b.confValid = true;
    }

    // ------------------------------------------------------------------ Anzeige
    successor(s) {
      for (const n of this.slots) if (n.valid && n.seq === s.seq + 1) return n.linked ? n : null;
      return null;
    }
    predecessor(s) {
      for (const n of this.slots) if (n.valid && n.seq === s.seq - 1) return n;
      return null;
    }

    /** Anzeigeverzögerung (Medienzeit), damit das nächste Bild schon vorliegt. */
    lag() {
      if (this.mode === 'OFF' || !this.playing) return 0;
      return this.expectedInterval() * 1.05 + 0.012 * Math.max(0.05, this.speed);
    }

    select(pos) {
      const last = this.lastIngest;
      if (!last || !last.valid) return null;
      if (!this.playing || this.mode === 'OFF') {
        this.displayed = last;
        this.lastLag = 0;
        return { a: last, b: null, t: 0 };
      }
      const lag = this.lag();
      this.lastLag = lag;
      const target = pos - lag;
      let start = last;
      while (start.linked) { const p = this.predecessor(start); if (!p) break; start = p; }
      let a = start;
      let cur = start;
      while (cur) {
        if (cur.ts <= target) a = cur;
        if (cur.ts > target) break;
        cur = this.successor(cur);
      }
      this.displayed = a;
      const b = this.successor(a);
      let t = 0;
      if (b && b.ts > target && a.ts <= target) {
        const dt = b.ts - a.ts;
        const dtReal = dt / Math.max(0.01, this.speed) * 1000;
        if (dt >= MIN_INTERP && dt <= this.maxLinkGap() && dtReal > this.vsyncMs * 1.15) t = Math.min(1, Math.max(0, (target - a.ts) / dt));
      }
      return { a, b, t };
    }

    screenRect() {
      const [W, H] = this.surface();
      const r = this.displayRect;
      const x = r[0] * W;
      const yTop = r[1] * H;
      const w = Math.max(1, (r[2] - r[0]) * W);
      const h = Math.max(1, (r[3] - r[1]) * H);
      return [x, H - (yTop + h), w, h];
    }

    /**
     * Zeichnet ein Bild. pos = aktuelle Wiedergabeposition (s), playing, speed.
     * Liefert true, wenn etwas gezeichnet wurde.
     */
    render(pos, playing, speed, now = performance.now()) {
      const gl = this.gl;
      if (this.lastDraw) {
        const dt = now - this.lastDraw;
        if (dt > 4 && dt < 50) this.vsyncMs = this.vsyncMs * 0.95 + dt * 0.05;
      }
      this.lastDraw = now;
      this.playing = playing;
      this.speed = speed || 1;
      const [W, H] = this.surface();
      if (this.videoReady) this.prepare();
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      gl.viewport(0, 0, W, H);
      gl.clearColor(0, 0, 0, 1);
      gl.clear(gl.COLOR_BUFFER_BIT);
      // Bildverzögerung: fällige Bilder einspeisen; in der Pause alles (Standbild = aktuelle Stelle)
      const delay = playing ? Math.max(0, this.videoDelay) : 0;
      if (this.delayQueue.length) this.pumpDelayed(playing ? pos - delay : Infinity);
      const sel = this.videoReady ? this.select(pos - delay) : null;
      if (!sel) { this.updateStats(now, false, false); return false; }
      const generated = !!sel.b && sel.t > 0.02 && sel.t < 0.98;
      const shown = sel.b && sel.t >= 0.98 ? sel.b : sel.a;
      this.displayPass(sel, shown, generated);
      const key = generated ? sel.t : -1;
      const changed = shown.seq !== this._sw.lastSeq || key !== this._sw.lastT;
      this._sw.lastSeq = shown.seq; this._sw.lastT = key;
      this.updateStats(now, changed, generated);
      return true;
    }

    displayPass(sel, shown, generated) {
      const gl = this.gl;
      if (generated && sel.b && this.motionMode && this.motionOk && !sel.b.flowValid && this.artifactMask > 0) {
        // Bewegungsfeld fehlt gerade (z. B. Upscaler eben umgestellt): lieber das nähere Originalbild als
        // eine Überblendung – die sieht wie ein Geisterbild aus
        shown = sel.t < 0.5 ? sel.a : sel.b;
        generated = false;
      }
      const p = this.pDisplay;
      gl.useProgram(p);
      const r = this.screenRect();
      gl.uniform4f(this.u(p, 'uRect'), r[0], r[1], r[2], r[3]);
      const roi = generated ? sel.a.roi : shown.roi;
      gl.uniform4f(this.u(p, 'uRoi'), roi[0], roi[1], Math.max(1e-4, roi[2]), Math.max(1e-4, roi[3]));
      const adj = this.adjustments;
      gl.uniform4f(this.u(p, 'uAdj'), adj[0], adj[1], adj[2], Math.max(0.1, adj[3]));
      gl.uniform1i(this.u(p, 'uAdjOn'), adj[0] !== 0 || adj[1] !== 1 || adj[2] !== 1 || adj[3] !== 1 ? 1 : 0);
      gl.uniform1i(this.u(p, 'uA'), 0); gl.uniform1i(this.u(p, 'uB'), 1);
      gl.uniform1i(this.u(p, 'uFlow'), 2); gl.uniform1i(this.u(p, 'uFlowB'), 3); gl.uniform1i(this.u(p, 'uCut'), 4);
      gl.uniform1i(this.u(p, 'uPro'), this.mode === 'MOTION_PRO' ? 1 : 0);
      gl.uniform1i(this.u(p, 'uMask'), this.artifactMask);
      const b = sel.b;
      const cutOn = generated && b && b.cutValid;
      this.bind(4, cutOn ? b.cutTex : shown.tex);
      const confOn = generated && b && b.confValid && b.confTex;
      this.bind(5, confOn ? b.confTex : shown.tex);
      gl.uniform1i(this.u(p, 'uConf'), 5);
      gl.uniform1i(this.u(p, 'uConfOn'), confOn ? 1 : 0);
      gl.uniform1i(this.u(p, 'uCutOn'), cutOn ? 1 : 0);
      if (!generated || !b) {
        this.bind(0, shown.tex); this.bind(1, shown.tex); this.bind(2, shown.flowTex || shown.tex); this.bind(3, shown.flowTex || shown.tex);
        gl.uniform1i(this.u(p, 'uMode'), 0); gl.uniform1i(this.u(p, 'uDual'), 0); gl.uniform1f(this.u(p, 'uT'), 0);
      } else {
        const motion = this.motionMode && this.motionOk && b.flowValid;
        const dual = motion && QUALITIES[this.activeQuality].bidirectional && b.bwdValid && b.bwdTex;
        this.bind(0, sel.a.tex); this.bind(1, b.tex);
        this.bind(2, b.flowTex); this.bind(3, dual ? b.bwdTex : b.flowTex);
        gl.uniform1i(this.u(p, 'uMode'), motion ? 2 : 1);
        gl.uniform1i(this.u(p, 'uDual'), dual ? 1 : 0);
        gl.uniform1f(this.u(p, 'uT'), sel.t);
        this.activeLabel = dual ? 'Bewegung (bidirektional)' : motion && this.mode === 'MOTION_PRO' ? 'Bewegung Pro' : motion ? 'Bewegung' : 'Überblendung';
      }
      this.drawQuad();
    }

    updateStats(now, changed, generated) {
      const w = this._sw;
      if (!w.start) { w.start = now; return; }
      w.draws++;
      if (changed) w.unique++;
      if (generated) w.generated++;
      const el = now - w.start;
      if (el < 500) return;
      const q = this.activeQuality || this.quality;
      this.stats = {
        srcFps: this.playing && this.interval > 0 ? (1 / this.interval) * this.speed : 0,
        inFps: w.ingests * 1000 / el,
        outFps: w.unique * 1000 / el,
        generatedPct: w.draws ? Math.round(w.generated * 100 / w.draws) : 0,
        active: this.mode === 'OFF' ? 'Aus' : w.generated === 0 ? 'Bereit' : this.activeLabel || '–',
        frame: `${this.frameW}×${this.frameH}`,
        source: `${this.srcW}×${this.srcH}`,
        flow: `${this.fineW}×${this.fineH}`,
        quality: QUALITIES[q] ? QUALITIES[q].label : q,
        boosted: q !== this.quality,
        upscaler: this.upscaler === 'OFF' ? 'Aus' : (this.upscalerAuto ? 'Auto: ' : '') + this.modeLabel(this.effectiveUpscaler()),
        lagMs: Math.round(this.lastLag / Math.max(0.01, this.speed) * 1000),
        vsyncHz: Math.round(1000 / this.vsyncMs)
      };
      w.start = now; w.draws = 0; w.unique = 0; w.generated = 0; w.ingests = 0;
    }

    /** Aktuelles Bild als ImageData (bei Zoom-Ausschnitt nur der sichtbare Teil). */
    snapshot() {
      const gl = this.gl;
      const s = this.displayed;
      if (!s || !s.valid) return null;
      const w = this.frameW; const h = this.frameH;
      const px = new Uint8Array(w * h * 4);
      gl.bindFramebuffer(gl.FRAMEBUFFER, s.fbo);
      gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, px);
      // umdrehen (GL: unten zuerst)
      const row = w * 4;
      const flipped = new Uint8ClampedArray(px.length);
      for (let y = 0; y < h; y++) flipped.set(px.subarray((h - 1 - y) * row, (h - y) * row), y * row);
      let img = { width: w, height: h, data: flipped };
      if (!ZoomRoi.isFull(s.roi)) {
        const vis = ZoomRoi.visible(this.displayRect);
        const r = s.roi;
        const c = (v) => Math.min(1, Math.max(0, v));
        const rx0 = c((vis[0] - r[0]) / r[2]); const rx1 = c((vis[0] + vis[2] - r[0]) / r[2]);
        const ry0 = c((vis[1] - r[1]) / r[3]); const ry1 = c((vis[1] + vis[3] - r[1]) / r[3]);
        const x = Math.round(rx0 * w); const y = Math.round((1 - ry1) * h);
        const cw = Math.max(1, Math.round((rx1 - rx0) * w)); const ch = Math.max(1, Math.round((ry1 - ry0) * h));
        const out = new Uint8ClampedArray(cw * ch * 4);
        for (let yy = 0; yy < ch; yy++) out.set(flipped.subarray(((y + yy) * w + x) * 4, ((y + yy) * w + x + cw) * 4), yy * cw * 4);
        const [SW, SH] = this.surface();
        const d = this.displayRect;
        img = { width: cw, height: ch, data: out, aspect: (vis[2] * (d[2] - d[0]) * SW) / Math.max(1e-6, vis[3] * (d[3] - d[1]) * SH) };
      }
      return img;
    }
  }

  const api = { FluxRenderer, ZoomRoi, Calibrator, ContentDetector, QUALITIES, UPSCALER_LABELS };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else Object.assign(root, api);
})(typeof self !== 'undefined' ? self : this);
