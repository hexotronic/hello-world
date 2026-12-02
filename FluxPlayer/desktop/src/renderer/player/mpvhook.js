// mpv-User-Shader-Interpreter – JavaScript-Gegenstück zu app/src/main/java/.../render/MpvHook.kt.
// Erzeugt zeichengleich dieselben GLSL-ES-3.00-Programme (geprüft in test/mpvhook.test.js).
(function (root) {
  'use strict';

  const HIGHP_VEC2 = /(^|[^\w.])vec2(\s+[A-Za-z_]\w*\s*[=;,)])/g;

  // Format -> [interne Konstante, Format, Typ, Bytes pro Pixel]; 16-Bit-Floats kommen wie in mpv als 32-Bit-Floats
  const TEXTURE_FORMATS = {
    rgba16f: [0x881A, 0x1908, 0x1406, 16], rgba32f: [0x8814, 0x1908, 0x1406, 16], rgba8: [0x8058, 0x1908, 0x1401, 4],
    rg16f: [0x822F, 0x8227, 0x1406, 8], rg32f: [0x8230, 0x8227, 0x1406, 8], rg8: [0x822B, 0x8227, 0x1401, 2],
    r16f: [0x822D, 0x1903, 0x1406, 4], r32f: [0x822E, 0x1903, 0x1406, 4], r8: [0x8229, 0x1903, 0x1401, 1]
  };
  const CHECK_OUTPUT = [1280, 720];

  function parseShader(text) {
    const passes = [];
    const textures = [];
    const errors = [];
    let cur = null;
    let inHeader = false;
    let started = false;
    let body = [];

    function reset() {
      cur = { desc: '', hook: '', binds: [], save: '', width: '', height: '', unsupported: [], offset: null, align: false,
        texName: null, texSize: '', texFormat: '', texFilter: '', texBorder: '' };
      body = [];
    }
    function flush() {
      if (started) {
        if (cur.texName !== null) {
          const t = buildTexture(cur.texName, cur.texSize, cur.texFormat, cur.texFilter, cur.texBorder, body.join(''));
          if (typeof t === 'string') errors.push(t); else textures.push(t);
        } else {
          passes.push({ hook: cur.hook, desc: cur.desc, binds: cur.binds.slice(), save: cur.save, width: cur.width, height: cur.height,
            body: body.join('').trim(), unsupported: cur.unsupported.slice(), offset: cur.offset, alignOffset: cur.align });
        }
      }
      reset();
    }
    reset();
    for (const raw of String(text).split(/\r\n|\n|\r/)) {
      const line = raw.replace(/\s+$/, '');
      if (line.startsWith('//!')) {
        if (!inHeader) { flush(); inHeader = true; started = true; }
        const rest = line.substring(3);
        const sp = rest.indexOf(' ');
        const key = (sp < 0 ? rest : rest.substring(0, sp)).toUpperCase();
        const value = sp < 0 ? '' : rest.substring(sp + 1).trim();
        switch (key) {
          case 'DESC': cur.desc = value; break;
          case 'HOOK': cur.hook = value; break;
          case 'BIND': cur.binds.push(value); break;
          case 'SAVE': cur.save = value; break;
          case 'WIDTH': cur.width = value; break;
          case 'HEIGHT': cur.height = value; break;
          case 'TEXTURE': cur.texName = value; break;
          case 'SIZE': cur.texSize = value; break;
          case 'FORMAT': cur.texFormat = value; break;
          case 'FILTER': cur.texFilter = value; break;
          case 'BORDER': cur.texBorder = value; break;
          case 'OFFSET':
            if (value.toUpperCase() === 'ALIGN') cur.align = true;
            else {
              const v = value.split(/\s+/).map(Number).filter((x) => !Number.isNaN(x));
              if (v.length === 2) cur.offset = v; else cur.unsupported.push('OFFSET ' + value);
            }
            break;
          case 'COMPONENTS': case 'WHEN': break;
          default: cur.unsupported.push(key);
        }
      } else {
        inHeader = false;
        if (started) body.push(raw + '\n');
      }
    }
    flush();
    const texNames = new Set(textures.map((t) => t.name));
    const fixed = passes.map((p) => {
      const h = p.hook || 'MAIN';
      const sizeRef = p.binds.find((b) => b !== 'HOOKED' && !texNames.has(b)) || h;
      return { ...p, hook: h, save: p.save || h, width: p.width || sizeRef + '.w', height: p.height || sizeRef + '.h' };
    });
    return { passes: fixed, textures, errors };
  }

  function buildTexture(name, size, format, filter, border, hex) {
    const dims = size.split(/\s+/).filter(Boolean).map((x) => parseInt(x, 10)).filter((x) => !Number.isNaN(x));
    if (dims.length !== 2 || dims[0] <= 0 || dims[1] <= 0) return `Textur ${name}: nur 2D-Texturen werden unterstützt (SIZE ${size}).`;
    const fmt = format.toLowerCase();
    const info = TEXTURE_FORMATS[fmt];
    if (!info) return `Textur ${name}: Format „${format}“ wird nicht unterstützt.`;
    if (border && !/^(clamp|repeat)$/i.test(border)) return `Textur ${name}: Rand „${border}“ wird nicht unterstützt.`;
    const expected = dims[0] * dims[1] * info[3];
    const clean = hex.replace(/\s+/g, '');
    if (/[^0-9a-fA-F]/.test(clean)) return `Textur ${name}: Daten sind kein Hex-Text.`;
    if (clean.length / 2 > expected) return `Textur ${name}: zu viele Daten.`;
    if (clean.length / 2 !== expected) return `Textur ${name}: Datenlänge passt nicht zu SIZE/FORMAT (${Math.floor(clean.length / 2)} statt ${expected} Byte).`;
    const data = new Uint8Array(expected);
    for (let i = 0; i < expected; i++) data[i] = parseInt(clean.substr(i * 2, 2), 16);
    return { name, width: dims[0], height: dims[1], format: fmt, linear: /^linear$/i.test(filter), repeat: /^repeat$/i.test(border), data, isFloat32: fmt.endsWith('32f') };
  }

  function evalSize(expr, sizes) {
    const st = [];
    for (const tok of String(expr).trim().split(/\s+/)) {
      if (tok === '+' || tok === '-' || tok === '*' || tok === '/') {
        const b = st.pop();
        const a = st.pop();
        st.push(tok === '+' ? a + b : tok === '-' ? a - b : tok === '*' ? a * b : a / b);
      } else if (tok.endsWith('.w') || tok.endsWith('.width')) {
        const n = tok.substring(0, tok.lastIndexOf('.'));
        if (!sizes[n]) throw new Error('Unbekannte Textur ' + n);
        st.push(sizes[n][0]);
      } else if (tok.endsWith('.h') || tok.endsWith('.height')) {
        const n = tok.substring(0, tok.lastIndexOf('.'));
        if (!sizes[n]) throw new Error('Unbekannte Textur ' + n);
        st.push(sizes[n][1]);
      } else {
        const v = Number(tok);
        if (Number.isNaN(v)) throw new Error('Ungültiger Ausdruck ' + tok);
        st.push(v);
      }
    }
    return Math.round(st.pop());
  }

  function validate(text) {
    let shader;
    try { shader = parseShader(text); } catch (_) { return 'Datei konnte nicht gelesen werden.'; }
    const passes = shader.passes;
    if (!passes.length) return 'Keine mpv-Shader-Passes (//!HOOK) gefunden.';
    if (shader.errors.length) return shader.errors[0];
    const hook = passes[0].hook;
    if (hook !== 'MAIN' && hook !== 'LUMA') return `Nur Shader für MAIN oder LUMA werden unterstützt (gefunden: ${hook}).`;
    if (passes.some((p) => p.hook !== hook)) return 'Shader mit mehreren Hook-Zielen werden nicht unterstützt.';
    const unsupported = [...new Set(passes.flatMap((p) => p.unsupported))];
    if (unsupported.length) {
      const compute = unsupported.includes('COMPUTE') ? ' – Compute-Shader (z. B. CuNNy, neue ArtCNN-Versionen) laufen hier nicht; ArtCNN gibt es im Katalog als passende Version' : '';
      return `Nicht unterstützte Direktiven: ${unsupported.join(', ')}${compute}.`;
    }
    const texNames = new Set(shader.textures.map((t) => t.name));
    const known = new Set([hook, 'HOOKED', ...texNames]);
    const sizes = { [hook]: [640, 360], HOOKED: [640, 360], OUTPUT: CHECK_OUTPUT };
    let outW = 640;
    for (const p of passes) {
      const missing = p.binds.filter((b) => !known.has(b));
      if (missing.length) return `Unbekannte Texturen: ${missing.join(', ')}.`;
      let w;
      let h;
      try { w = evalSize(p.width, sizes); } catch (_) { return `Größenangabe nicht auswertbar: ${p.width}`; }
      try { h = evalSize(p.height, sizes); } catch (_) { return `Größenangabe nicht auswertbar: ${p.height}`; }
      if (w <= 0 || h <= 0 || w > 640 * 8) return 'Ungültige Ausgabegröße.';
      if (texNames.has(p.save)) return `Ein Pass überschreibt die eingebettete Textur ${p.save}.`;
      known.add(p.save);
      if (p.save === hook) { outW = w; sizes[hook] = [w, h]; sizes.HOOKED = [w, h]; } else sizes[p.save] = [w, h];
      if (!p.body.includes('hook()')) return 'Pass ohne hook()-Funktion.';
    }
    if (!passes.some((p) => p.save === hook)) return `Der Shader schreibt kein Ergebnis zurück (${hook}).`;
    if (outW <= 640) return 'Das ist kein Upscaler (Ausgabe nicht größer als Eingabe).';
    return null;
  }

  function needsHighp(pass) {
    return pass.body.includes('intBitsToFloat') || pass.body.includes('exp(');
  }

  function fragmentSource(pass, fp16 = true, textures = []) {
    let sb = '#version 300 es\n';
    sb += fp16 ? 'precision mediump float;\nprecision highp int;\nprecision mediump sampler2D;\n'
      : 'precision highp float;\nprecision highp int;\nprecision highp sampler2D;\n';
    sb += 'uniform highp vec2 uOutSize;\nout vec4 fragColor;\n';
    for (const name of pass.binds) {
      const t = textures.find((x) => x.name === name);
      if (t) { sb += `uniform ${t.isFloat32 ? 'highp ' : ''}sampler2D ${name};\n`; continue; }
      sb += `uniform sampler2D ${name}_raw;\n`;
      sb += `uniform highp vec2 ${name}_size;\n`;
      sb += `uniform highp vec2 ${name}_pt;\n`;
      sb += `#define ${name}_pos (gl_FragCoord.xy / uOutSize)\n`;
      sb += `#define ${name}_tex(pos) texture(${name}_raw, (pos))\n`;
      sb += `#define ${name}_texOff(off) ${name}_tex(${name}_pos + ${name}_pt * vec2(off))\n`;
      sb += `#define ${name}_mul 1.0\n`;
    }
    const hooked = pass.hook;
    if (pass.binds.includes(hooked) && !pass.binds.includes('HOOKED')) {
      for (const s of ['raw', 'size', 'pt', 'pos', 'mul']) sb += `#define HOOKED_${s} ${hooked}_${s}\n`;
      sb += `#define HOOKED_tex(pos) ${hooked}_tex(pos)\n#define HOOKED_texOff(off) ${hooked}_texOff(off)\n`;
    }
    const body = fp16 ? pass.body.replace(HIGHP_VEC2, (m, a, b) => a + 'highp vec2' + b) : pass.body;
    sb += body + '\n';
    sb += 'void main() {\n    fragColor = hook();\n}\n';
    return sb;
  }

  /**
   * Führt einen mpv-Hook-Upscaler mit WebGL2 aus (Gegenstück zu HookUpscaler.kt).
   * gfx: {gl, program(vs, fs), drawQuad(), vs, lumaIn, lumaCombine, blit}
   */
  class HookRunner {
    constructor(shader, gfx) {
      this.shader = shader;
      this.g = gfx;
      const gl = gfx.gl;
      this.gl = gl;
      this.passes = shader.passes;
      this.hook = this.passes.length ? this.passes[0].hook : 'MAIN';
      this.targets = new Map();
      this.userTex = new Map();
      this.outputOffset = [0, 0];
      for (const t of shader.textures) this.userTex.set(t.name, this._upload(t));
      this.programs = this.passes.map((p) => {
        const prog = gfx.program(gfx.vs, fragmentSource(p, !needsHighp(p), shader.textures));
        return {
          prog,
          out: gl.getUniformLocation(prog, 'uOutSize'),
          binds: p.binds.map((n) => this.userTex.has(n)
            ? { tex: gl.getUniformLocation(prog, n), size: null, pt: null }
            : { tex: gl.getUniformLocation(prog, n + '_raw'), size: gl.getUniformLocation(prog, n + '_size'), pt: gl.getUniformLocation(prog, n + '_pt') })
        };
      });
      if (this.hook === 'LUMA') {
        this.progLumaIn = gfx.program(gfx.vs, gfx.lumaIn);
        this.progCombine = gfx.program(gfx.vs, gfx.lumaCombine);
      }
      this.ok = this.passes.length > 0 && this.passes.some((p) => p.save === this.hook);
    }

    _upload(t) {
      const gl = this.gl;
      const f = TEXTURE_FORMATS[t.format];
      const tex = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D, tex);
      gl.texStorage2D(gl.TEXTURE_2D, 1, f[0], t.width, t.height);
      gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1);
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
      const view = f[2] === gl.FLOAT ? new Float32Array(t.data.buffer, t.data.byteOffset, t.data.byteLength / 4) : t.data;
      gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, t.width, t.height, f[1], f[2], view);
      gl.pixelStorei(gl.UNPACK_ALIGNMENT, 4);
      const linearOk = t.linear && (!t.isFloat32 || gl.getExtension('OES_texture_float_linear'));
      const filt = linearOk ? gl.LINEAR : gl.NEAREST;
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, filt);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, filt);
      const wrap = t.repeat ? gl.REPEAT : gl.CLAMP_TO_EDGE;
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, wrap);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, wrap);
      return tex;
    }

    outputSize(w, h, tw = w * 2, th = h * 2) {
      const sizes = { [this.hook]: [w, h], HOOKED: [w, h], OUTPUT: [tw, th] };
      let out = [w, h];
      for (const p of this.passes) {
        const s = [evalSize(p.width, sizes), evalSize(p.height, sizes)];
        if (p.save === this.hook) { out = s; sizes[this.hook] = s; sizes.HOOKED = s; } else sizes[p.save] = s;
      }
      return out;
    }

    _target(name, w, h) {
      const key = `${name}@${w}x${h}`;
      let t = this.targets.get(key);
      if (t) return t;
      const gl = this.gl;
      const tex = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D, tex);
      gl.texStorage2D(gl.TEXTURE_2D, 1, gl.RGBA16F, w, h);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      const fbo = gl.createFramebuffer();
      gl.bindFramebuffer(gl.FRAMEBUFFER, fbo);
      gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tex, 0);
      t = { tex, fbo, w, h };
      this.targets.set(key, t);
      return t;
    }

    /** Rechnet srcTex (RGB, w×h) hoch und schreibt nach outFbo (Größe = outputSize). */
    run(srcTex, w, h, outFbo, tw = w * 2, th = h * 2) {
      const gl = this.gl;
      this.outputOffset = [0, 0];
      if (!this.ok) return;
      gl.disable(gl.BLEND);
      const sizes = {};
      const texs = {};
      let input = srcTex;
      if (this.hook === 'LUMA') {
        const y = this._target('__Y_IN', w, h);
        gl.bindFramebuffer(gl.FRAMEBUFFER, y.fbo);
        gl.viewport(0, 0, w, h);
        gl.useProgram(this.progLumaIn);
        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D, srcTex);
        gl.uniform1i(gl.getUniformLocation(this.progLumaIn, 'uSrc'), 0);
        this.g.drawQuad();
        input = y.tex;
      }
      sizes[this.hook] = [w, h]; texs[this.hook] = input;
      sizes.HOOKED = [w, h]; texs.HOOKED = input;
      sizes.OUTPUT = [tw, th];
      for (const [n, id] of this.userTex) texs[n] = id;
      let outW = w;
      let outH = h;
      let offX = 0;
      let offY = 0;
      this.passes.forEach((p, i) => {
        const ow = evalSize(p.width, sizes);
        const oh = evalSize(p.height, sizes);
        const isOut = p.save === this.hook;
        const tgt = isOut && this.hook === 'MAIN' && i === this.passes.length - 1 ? null
          : this._target(isOut ? '__OUT_' + i : p.save, ow, oh);
        gl.bindFramebuffer(gl.FRAMEBUFFER, tgt ? tgt.fbo : outFbo);
        gl.viewport(0, 0, ow, oh);
        const pr = this.programs[i];
        gl.useProgram(pr.prog);
        gl.uniform2f(pr.out, ow, oh);
        p.binds.forEach((name, j) => {
          const tex = texs[name];
          if (!tex) throw new Error('Textur ' + name + ' fehlt');
          gl.activeTexture(gl.TEXTURE0 + j);
          gl.bindTexture(gl.TEXTURE_2D, tex);
          gl.uniform1i(pr.binds[j].tex, j);
          const sz = sizes[name];
          // jeden Wert einzeln setzen: Faltungen nutzen meist nur _pt (Nachbarabstand), nicht _size –
          // früher hing _pt an _size, blieb dann 0 und jedes Netz sah nur den eigenen Pixel
          if (sz && pr.binds[j].size) gl.uniform2f(pr.binds[j].size, sz[0], sz[1]);
          if (sz && pr.binds[j].pt) gl.uniform2f(pr.binds[j].pt, 1 / sz[0], 1 / sz[1]);
        });
        this.g.drawQuad();
        if (tgt) {
          const key = isOut ? this.hook : p.save;
          sizes[key] = [ow, oh]; texs[key] = tgt.tex;
          if (isOut) { sizes.HOOKED = [ow, oh]; texs.HOOKED = tgt.tex; }
        }
        if (isOut) {
          outW = ow; outH = oh;
          if (p.alignOffset) { offX = 0; offY = 0; } else if (p.offset) { offX += p.offset[0] / ow; offY += p.offset[1] / oh; }
        }
      });
      const result = texs[this.hook];
      if (this.hook === 'LUMA') {
        gl.bindFramebuffer(gl.FRAMEBUFFER, outFbo);
        gl.viewport(0, 0, outW, outH);
        gl.useProgram(this.progCombine);
        gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, srcTex);
        gl.activeTexture(gl.TEXTURE1); gl.bindTexture(gl.TEXTURE_2D, result);
        gl.uniform1i(gl.getUniformLocation(this.progCombine, 'uSrc'), 0);
        gl.uniform1i(gl.getUniformLocation(this.progCombine, 'uLuma'), 1);
        gl.uniform2f(gl.getUniformLocation(this.progCombine, 'uOutSize'), outW, outH);
        gl.uniform2f(gl.getUniformLocation(this.progCombine, 'uLumaOff'), offX, offY);
        this.g.drawQuad();
      } else {
        if (this.passes[this.passes.length - 1].save !== this.hook) {
          if (!this.progCopy) this.progCopy = this.g.program(this.g.vs, this.g.blit);
          gl.bindFramebuffer(gl.FRAMEBUFFER, outFbo);
          gl.viewport(0, 0, outW, outH);
          gl.useProgram(this.progCopy);
          gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, result);
          gl.uniform1i(gl.getUniformLocation(this.progCopy, 'uTex'), 0);
          this.g.drawQuad();
        }
        this.outputOffset = [offX, offY];
      }
    }

    releaseTargets() {
      for (const t of this.targets.values()) { this.gl.deleteFramebuffer(t.fbo); this.gl.deleteTexture(t.tex); }
      this.targets.clear();
    }

    release() {
      this.releaseTargets();
      for (const id of this.userTex.values()) this.gl.deleteTexture(id);
      this.userTex.clear();
      for (const p of this.programs || []) this.gl.deleteProgram(p.prog);
      this.ok = false;
    }
  }

  const api = { parseShader, parse: (t) => parseShader(t).passes, validate, evalSize, needsHighp, fragmentSource, HookRunner, TEXTURE_FORMATS };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.MpvHook = api;
})(typeof self !== 'undefined' ? self : this);
