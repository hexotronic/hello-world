// Läuft im Browser. SHADERS wird vom Node-Skript injiziert.
function run(SHADERS, scenes, quality) {
  const out = { compile: {}, scenes: [] };
  const canvas = document.createElement('canvas');
  canvas.width = 16; canvas.height = 16;
  const gl = canvas.getContext('webgl2', { antialias: false });
  if (!gl) return { error: 'kein WebGL2' };
  out.renderer = gl.getParameter(gl.RENDERER);

  function compile(type, src, name) {
    const s = gl.createShader(type);
    gl.shaderSource(s, src); gl.compileShader(s);
    if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(name + ': ' + gl.getShaderInfoLog(s));
    return s;
  }
  function program(vsSrc, fsSrc, name) {
    const p = gl.createProgram();
    gl.attachShader(p, compile(gl.VERTEX_SHADER, vsSrc, name + '.vs'));
    gl.attachShader(p, compile(gl.FRAGMENT_SHADER, fsSrc, name + '.fs'));
    gl.bindAttribLocation(p, 0, 'aPos');
    gl.linkProgram(p);
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) throw new Error(name + ' link: ' + gl.getProgramInfoLog(p));
    out.compile[name] = 'ok';
    return p;
  }
  const progs = {};
  for (const q of ['PERFORMANCE', 'BALANCED', 'QUALITY', 'ULTRA']) {
    progs['coarse_' + q] = program(SHADERS.vs_es3, SHADERS['coarse_' + q], 'coarse_' + q);
    progs['refine_' + q] = program(SHADERS.vs_es3, SHADERS['refine_' + q], 'refine_' + q);
  }
  progs.median = program(SHADERS.vs_es3, SHADERS.median, 'median');
  progs.display = program(SHADERS.vs_es3, SHADERS.display, 'display');
  progs.upscale = program(SHADERS.vs_es3, SHADERS.upscale, 'upscale');
  progs.boundary = program(SHADERS.vs_es3, SHADERS.boundary, 'boundary');
  if (SHADERS.blit) progs.blit = program(SHADERS.vs_es3, SHADERS.blit, 'blit');
  if (SHADERS.cut) progs.cut = program(SHADERS.vs_es3, SHADERS.cut, 'cut');
  if (SHADERS.flow_up) progs.flowUp = program(SHADERS.vs_es3, SHADERS.flow_up, 'flow_up');
  // Foto als Szenenquelle (bilinear, Randwerte geklemmt)
  const photo = SHADERS.photos && SHADERS.photos.test2 ? SHADERS.photos.test2 : null;
  function P(x, y) {
    x = Math.min(638.999, Math.max(0, x)); y = Math.min(358.999, Math.max(0, y));
    const x0 = Math.floor(x), y0 = Math.floor(y), fx = x - x0, fy = y - y0;
    const r = [0, 0, 0];
    for (let c = 0; c < 3; c++) {
      const g = (xx, yy) => photo[(yy * 640 + xx) * 4 + c];
      r[c] = ((g(x0, y0) * (1 - fx) + g(x0 + 1, y0) * fx) * (1 - fy) + (g(x0, y0 + 1) * (1 - fx) + g(x0 + 1, y0 + 1) * fx) * fy) / 255;
    }
    return r;
  }
  // AI_MODELS: mpv-Hook-Passes, wie sie der Kotlin-Interpreter erzeugt
  const floatExt = gl.getExtension('EXT_color_buffer_float');
  out.floatTargets = !!floatExt;
  const aiNets = {};
  for (const [name, spec] of Object.entries(SHADERS.ai || {})) {
    const passes = Array.isArray(spec) ? spec : spec.passes;
    const net = passes.map((p, i) => ({ ...p, prog: program(SHADERS.vs_es3, SHADERS.FP32 && p.fs32 ? p.fs32 : p.fs, name + '_pass' + i) }));
    // eingebettete Texturen (//!TEXTURE) hochladen
    net.textures = {};
    for (const t of (spec.textures || [])) {
      const bin = atob(t.b64), bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      const F = { rgba16f: [gl.RGBA16F, gl.RGBA, gl.FLOAT, Float32Array], rgba32f: [gl.RGBA32F, gl.RGBA, gl.FLOAT, Float32Array],
        rgba8: [gl.RGBA8, gl.RGBA, gl.UNSIGNED_BYTE, Uint8Array], r16f: [gl.R16F, gl.RED, gl.FLOAT, Float32Array],
        rg16f: [gl.RG16F, gl.RG, gl.FLOAT, Float32Array], r32f: [gl.R32F, gl.RED, gl.FLOAT, Float32Array], r8: [gl.R8, gl.RED, gl.UNSIGNED_BYTE, Uint8Array] }[t.format];
      const tx = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, tx);
      gl.texStorage2D(gl.TEXTURE_2D, 1, F[0], t.w, t.h);
      gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1);
      gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, t.w, t.h, F[1], F[2], new F[3](bytes.buffer));
      gl.pixelStorei(gl.UNPACK_ALIGNMENT, 4);
      const filt = t.linear && !t.format.endsWith('32f') ? gl.LINEAR : gl.NEAREST;
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, filt); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, filt);
      const wrap = t.repeat ? gl.REPEAT : gl.CLAMP_TO_EDGE;
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, wrap); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, wrap);
      net.textures[t.name] = tx;
    }
    aiNets[name] = net;
  }
  function evalSize(expr, sizes) {
    const st = [];
    for (const t of expr.trim().split(/\s+/)) {
      if ('+-*/'.includes(t) && t.length === 1) { const b = st.pop(), a = st.pop(); st.push(t === '+' ? a + b : t === '-' ? a - b : t === '*' ? a * b : a / b); }
      else if (t.endsWith('.w')) st.push(sizes[t.slice(0, -2)][0]);
      else if (t.endsWith('.h')) st.push(sizes[t.slice(0, -2)][1]);
      else st.push(parseFloat(t));
    }
    return Math.round(st.pop());
  }
  const aiTargets = {};
  function aiTarget(key, w, h) {
    const k = key + '@' + w + 'x' + h;
    if (aiTargets[k]) return aiTargets[k];
    const t = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, t);
    gl.texStorage2D(gl.TEXTURE_2D, 1, gl.RGBA16F, w, h);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    return (aiTargets[k] = { t, f: fbo(t) });
  }
  if (SHADERS.luma_in) { progs.lumaIn = program(SHADERS.vs_es3, SHADERS.luma_in, 'luma_in'); progs.lumaComb = program(SHADERS.vs_es3, SHADERS.luma_combine, 'luma_combine'); }
  function netOutSize(net, w, h, tw, th) {
    const hook = net[0].hook || 'MAIN';
    const sizes = { [hook]: [w, h], HOOKED: [w, h], OUTPUT: [tw, th] };
    let out = [w, h];
    for (const p of net) {
      const s2 = [evalSize(p.width, sizes), evalSize(p.height, sizes)];
      if (p.save === hook) { out = s2; sizes[hook] = s2; sizes.HOOKED = s2; } else sizes[p.save] = s2;
    }
    return out;
  }
  function resample(src, dstFbo, w, h, rect) {
    const p = progs.upscale; gl.bindFramebuffer(gl.FRAMEBUFFER, dstFbo); gl.viewport(0, 0, w, h); gl.useProgram(p);
    bind(0, src); gl.uniform1i(u(p, 'uSrc'), 0); gl.uniform4f(u(p, 'uRect'), 0, 0, w, h);
    gl.uniform4f(u(p, 'uSrcRect'), rect[0], rect[1], rect[2], rect[3]); gl.uniform1i(u(p, 'uKernel'), 0); gl.uniform1f(u(p, 'uSharp'), 0); draw();
  }
  function runAi(net, srcTex, w, h, outFbo, tw, th) {
    tw = tw || w * 2; th = th || h * 2;
    let offX = 0, offY = 0;
    const hook = net[0].hook || 'MAIN';
    let input = srcTex;
    if (hook === 'LUMA') {
      const y = aiTarget('__Y_IN', w, h);
      gl.bindFramebuffer(gl.FRAMEBUFFER, y.f); gl.viewport(0, 0, w, h); gl.useProgram(progs.lumaIn);
      bind(0, srcTex); gl.uniform1i(u(progs.lumaIn, 'uSrc'), 0); draw();
      input = y.t;
    }
    const sizes = { [hook]: [w, h], HOOKED: [w, h], OUTPUT: [tw, th] }, texs = { [hook]: input, HOOKED: input, ...net.textures };
    let outW = w, outH = h;
    for (let i = 0; i < net.length; i++) {
      const p = net[i];
      const ow = evalSize(p.width, sizes), oh = evalSize(p.height, sizes);
      const isOut = p.save === hook;
      const tgt = (isOut && hook === 'MAIN' && i === net.length - 1) ? null : aiTarget(isOut ? '__OUT_' + i : p.save, ow, oh);
      if (isOut) { outW = ow; outH = oh; }
      gl.bindFramebuffer(gl.FRAMEBUFFER, tgt ? tgt.f : outFbo); gl.viewport(0, 0, ow, oh); gl.useProgram(p.prog);
      gl.uniform2f(u(p.prog, 'uOutSize'), ow, oh);
      p.binds.forEach((name, j) => {
        bind(j, texs[name]);
        if (net.textures[name]) { gl.uniform1i(u(p.prog, name), j); return; }
        gl.uniform1i(u(p.prog, name + '_raw'), j);
        gl.uniform2f(u(p.prog, name + '_size'), sizes[name][0], sizes[name][1]);
        gl.uniform2f(u(p.prog, name + '_pt'), 1 / sizes[name][0], 1 / sizes[name][1]);
      });
      draw();
      if (tgt) { const k = isOut ? hook : p.save; sizes[k] = [ow, oh]; texs[k] = tgt.t; if (isOut) { sizes.HOOKED = [ow, oh]; texs.HOOKED = tgt.t; } }
      if (isOut && !SHADERS.NOOFFSET) { if (p.align) { offX = 0; offY = 0; } else if (p.offset) { offX += p.offset[0] / ow; offY += p.offset[1] / oh; } }
    }
    if (hook === 'LUMA') {
      gl.bindFramebuffer(gl.FRAMEBUFFER, outFbo); gl.viewport(0, 0, outW, outH); gl.useProgram(progs.lumaComb);
      bind(0, srcTex); bind(1, texs.LUMA);
      gl.uniform1i(u(progs.lumaComb, 'uSrc'), 0); gl.uniform1i(u(progs.lumaComb, 'uLuma'), 1); gl.uniform2f(u(progs.lumaComb, 'uOutSize'), outW, outH);
      gl.uniform2f(u(progs.lumaComb, 'uLumaOff'), offX, offY);
      draw();
      return [0, 0];
    }
    return [offX, offY];
  }
  if (SHADERS.upscale_old) progs.upscaleOld = program(SHADERS.vs_es3, SHADERS.upscale_old, 'upscale_old');

  const vbo = gl.createBuffer();
  gl.bindBuffer(gl.ARRAY_BUFFER, vbo);
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
  function draw() {
    gl.bindBuffer(gl.ARRAY_BUFFER, vbo);
    gl.enableVertexAttribArray(0);
    gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
  }
  function tex(w, h, levels, mip, data) {
    const t = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, t);
    gl.texStorage2D(gl.TEXTURE_2D, levels, gl.RGBA8, w, h);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, mip ? gl.LINEAR_MIPMAP_LINEAR : gl.NEAREST);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, mip ? gl.LINEAR : gl.NEAREST);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    if (data) {
      gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, data);
      if (mip) gl.generateMipmap(gl.TEXTURE_2D);
    }
    return t;
  }
  function fbo(t) {
    const f = gl.createFramebuffer();
    gl.bindFramebuffer(gl.FRAMEBUFFER, f);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t, 0);
    if (gl.checkFramebufferStatus(gl.FRAMEBUFFER) !== gl.FRAMEBUFFER_COMPLETE) throw new Error('fbo');
    return f;
  }
  function bind(unit, t) { gl.activeTexture(gl.TEXTURE0 + unit); gl.bindTexture(gl.TEXTURE_2D, t); }
  function u(p, n) { return gl.getUniformLocation(p, n); }
  function read(f, w, h) {
    gl.bindFramebuffer(gl.FRAMEBUFFER, f);
    const px = new Uint8Array(w * h * 4);
    gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, px);
    return px;
  }
  const decode = (hi, lo) => ((hi / 255 + (lo / 255) / 255) - 0.5);

  // ---- prozedurales Muster (stetig, damit Ground-Truth bei Subpixel-Verschiebung exakt ist)
  function makeNoise(seed, gw, gh) {
    let s = seed;
    const rnd = () => { s = (s * 1664525 + 1013904223) >>> 0; return s / 4294967296; };
    const g = new Float32Array(gw * gh * 3);
    for (let i = 0; i < g.length; i++) g[i] = rnd();
    return { g, gw, gh };
  }
  function sampleNoise(n, x, y, cell) {
    const fx = x / cell, fy = y / cell;
    let x0 = Math.floor(fx), y0 = Math.floor(fy);
    const tx = fx - x0, ty = fy - y0;
    const sx = tx * tx * (3 - 2 * tx), sy = ty * ty * (3 - 2 * ty);
    const at = (xx, yy, c) => {
      xx = ((xx % n.gw) + n.gw) % n.gw; yy = ((yy % n.gh) + n.gh) % n.gh;
      return n.g[(yy * n.gw + xx) * 3 + c];
    };
    const r = [0, 0, 0];
    for (let c = 0; c < 3; c++) {
      const a = at(x0, y0, c) * (1 - sx) + at(x0 + 1, y0, c) * sx;
      const b = at(x0, y0 + 1, c) * (1 - sx) + at(x0 + 1, y0 + 1, c) * sx;
      r[c] = a * (1 - sy) + b * sy;
    }
    return r;
  }
  let NATURAL = false;
  function pattern(n1, n2, x, y) {
    if (NATURAL) {
      const r = [0, 0, 0]; let wsum = 0;
      const cells = [160, 80, 40, 20, 10, 5];
      cells.forEach((cell, k) => {
        const w = Math.pow(0.6, k);
        const v = sampleNoise(k % 2 ? n2 : n1, x + k * 37, y - k * 53, cell);
        r[0] += w * v[0]; r[1] += w * v[1]; r[2] += w * v[2]; wsum += w;
      });
      return [r[0] / wsum, r[1] / wsum, r[2] / wsum].map(v => Math.min(1, Math.max(0, (v - 0.5) * 2.2 + 0.5)));
    }
    const a = sampleNoise(n1, x, y, 23);
    const b = sampleNoise(n2, x, y, 7);
    return [0.65 * a[0] + 0.35 * b[0], 0.65 * a[1] + 0.35 * b[1], 0.65 * a[2] + 0.35 * b[2]];
  }

  const W = 640, H = 360;
  const nb1 = makeNoise(11, 64, 64), nb2 = makeNoise(29, 128, 128);
  const no1 = makeNoise(77, 64, 64), no2 = makeNoise(91, 128, 128);

  function render(scene, t) {
    const img = new Uint8Array(W * H * 4);
    const vx = scene.vx * t, vy = scene.vy * t;
    for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
      let c;
      if (scene.kind === 'photoPan') {
        c = P(0.75 * (x - vx) + 80, 0.75 * (y - vy) + 45);
      } else if (scene.kind === 'photoObj') {
        const cx = scene.ox + vx + scene.size / 2, cy = scene.oy + vy + scene.size / 2;
        const inside = Math.hypot(x - cx, y - cy) < scene.size / 2;
        c = inside ? P(0.75 * (x - scene.ox - vx) + 420, 0.75 * (y - scene.oy - vy) + 150) : P(0.75 * x + 80, 0.75 * y + 45);
        if (inside) c = [Math.min(1, c[0] * 1.2 + 0.05), c[1] * 0.85, c[2] * 0.8];
      } else if (scene.kind === 'cut') {
        c = t < 0.5 ? P(0.75 * x + 80, 0.75 * y + 45) : P(0.75 * (639 - x) + 60, 0.75 * (359 - y) + 40);
      } else if (scene.kind === 'pan') {
        c = pattern(nb1, nb2, x - vx + 1000, y - vy + 1000);
      } else {
        const ox = scene.ox + vx, oy = scene.oy + vy;
        if (x >= ox && x < ox + scene.size && y >= oy && y < oy + scene.size) {
          c = pattern(no1, no2, x - ox, y - oy);
          c = [c[0] * 0.5 + 0.5, c[1] * 0.4, c[2] * 0.3];
        } else c = pattern(nb1, nb2, x + 1000, y + 1000);
      }
      const i = (y * W + x) * 4;
      img[i] = Math.round(c[0] * 255); img[i + 1] = Math.round(c[1] * 255); img[i + 2] = Math.round(c[2] * 255); img[i + 3] = 255;
    }
    return img;
  }
  function psnr(a, b, mask) {
    let se = 0, n = 0;
    for (let y = 8; y < H - 8; y++) for (let x = 8; x < W - 8; x++) {
      if (mask && !mask(x, y)) continue;
      const i = (y * W + x) * 4;
      for (let c = 0; c < 3; c++) { const d = a[i + c] - b[i + c]; se += d * d; n++; }
    }
    const mse = se / n;
    return mse === 0 ? 99 : 10 * Math.log10(255 * 255 / mse);
  }

  let levels = 1, s = Math.max(W, H); while (s > 1) { s >>= 1; levels++; }
  const Q = { PERFORMANCE: [4, 6, false], BALANCED: [3, 5, false], QUALITY: [2, 4, false], ULTRA: [1, 5, true] };

  for (const scene of scenes) {
    NATURAL = !!scene.natural;
    const q = scene.quality || quality;
    let cl = Q[q][1];
    while (cl > 1 && (Math.min(W, H) >> cl) < 4) cl--;
    const fl = Math.max(0, Math.min(Q[q][0], cl - 1));
    const bidi = Q[q][2] && scene.dual !== false;
    const fw = W >> fl, fh = H >> fl, cw = W >> cl, ch = H >> cl;
    const A = render(scene, 0), B = render(scene, 1), GT = render(scene, 0.5);
    const tA = tex(W, H, levels, true, A), tB = tex(W, H, levels, true, B);
    const tCoarse = tex(cw, ch, 1, false), fCoarse = fbo(tCoarse);
    const tFine = tex(fw, fh, 1, false), fFine = fbo(tFine);
    const tFlow = tex(fw, fh, 1, false), fFlow = fbo(tFlow);
    const tOut = tex(W, H, 1, false), fOut = fbo(tOut);

    const t0 = performance.now();
    const lvl = {};
    for (let lod = cl - 1; lod > fl; lod--) { const t = tex(W >> lod, H >> lod, 1, false); lvl[lod] = { t, f: fbo(t) }; }
    const tBwd = tex(fw, fh, 1, false), fBwd = fbo(tBwd);
    const tFine2 = tex(fw, fh, 1, false), fFine2 = fbo(tFine2);
    function estimate(searchIn, grid, temporalTex, outFbo) {
      let p = progs['coarse_' + q];
      gl.bindFramebuffer(gl.FRAMEBUFFER, fCoarse); gl.viewport(0, 0, cw, ch); gl.useProgram(p);
      bind(0, searchIn); bind(1, grid);
      gl.uniform1i(u(p, 'uPrev'), 0); gl.uniform1i(u(p, 'uCurr'), 1); gl.uniform1i(u(p, 'uLod'), cl);
      draw();
      p = progs['refine_' + q];
      gl.useProgram(p);
      let pred = tCoarse;
      for (let lod = cl - 1; lod >= fl; lod--) {
        const out = lod === fl ? { t: tFine, f: fFine } : lvl[lod];
        gl.bindFramebuffer(gl.FRAMEBUFFER, out.f); gl.viewport(0, 0, W >> lod, H >> lod);
        bind(0, searchIn); bind(1, grid); bind(2, pred); bind(3, temporalTex || pred);
        gl.uniform1i(u(p, 'uPrev'), 0); gl.uniform1i(u(p, 'uCurr'), 1); gl.uniform1i(u(p, 'uPred'), 2);
        gl.uniform1i(u(p, 'uTemporal'), 3); gl.uniform1i(u(p, 'uUseTemporal'), temporalTex ? 1 : 0);
        gl.uniform1i(u(p, 'uLod'), lod);
        draw();
        pred = out.t;
      }
      p = progs.median;
      const useBoundary = bidi || !!scene.boundary;
      gl.bindFramebuffer(gl.FRAMEBUFFER, useBoundary ? fFine2 : outFbo); gl.viewport(0, 0, fw, fh); gl.useProgram(p);
      bind(0, tFine); gl.uniform1i(u(p, 'uFlow'), 0);
      draw();
      if (useBoundary) {
        p = progs.boundary;
        gl.bindFramebuffer(gl.FRAMEBUFFER, outFbo); gl.viewport(0, 0, fw, fh); gl.useProgram(p);
        bind(0, searchIn); bind(1, grid); bind(2, tFine2);
        gl.uniform1i(u(p, 'uPrev'), 0); gl.uniform1i(u(p, 'uCurr'), 1); gl.uniform1i(u(p, 'uPred'), 2); gl.uniform1i(u(p, 'uLod'), fl);
        draw();
      }
    }
    estimate(tA, tB, null, fFlow);
    if (scene.temporal) {
      gl.bindFramebuffer(gl.READ_FRAMEBUFFER, fFlow); gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, fFine2);
      gl.blitFramebuffer(0, 0, fw, fh, 0, 0, fw, fh, gl.COLOR_BUFFER_BIT, gl.NEAREST);
      estimate(tA, tB, tFine2, fFlow);
    }
    if (bidi) estimate(tB, tA, null, fBwd);
    // Pro: kantengenaues Feld (4x feiner) und Szenenschnitt-Wert
    let tFlowHi = null;
    if (progs.flowUp && fl >= 2) {
      const ol = Math.max(1, fl - 2);
      const tHi = tex(W >> ol, H >> ol, 1, false), fHi = fbo(tHi);
      const p = progs.flowUp;
      gl.bindFramebuffer(gl.FRAMEBUFFER, fHi); gl.viewport(0, 0, W >> ol, H >> ol); gl.useProgram(p);
      bind(0, tFlow); bind(1, tB);
      gl.uniform1i(u(p, 'uFlow'), 0); gl.uniform1i(u(p, 'uGuide'), 1); gl.uniform1i(u(p, 'uOutLod'), ol); gl.uniform1i(u(p, 'uFlowLod'), fl);
      draw();
      tFlowHi = tHi;
    }
    let cutLod = 0; while ((W >> (cutLod + 1)) >= 48) cutLod++;
    const cw2 = W >> cutLod, ch2 = H >> cutLod;
    let cl2 = 1, mm = Math.max(cw2, ch2); while (mm > 1) { mm >>= 1; cl2++; }
    const tCut = tex(cw2, ch2, cl2, true), fCut = fbo(tCut);
    { const p = progs.cut; gl.bindFramebuffer(gl.FRAMEBUFFER, fCut); gl.viewport(0, 0, cw2, ch2); gl.useProgram(p);
      bind(0, tA); bind(1, tB); gl.uniform1i(u(p, 'uA'), 0); gl.uniform1i(u(p, 'uB'), 1); gl.uniform1i(u(p, 'uLod'), cutLod); draw();
      gl.bindTexture(gl.TEXTURE_2D, tCut); gl.generateMipmap(gl.TEXTURE_2D); }
    const fTop = gl.createFramebuffer(); gl.bindFramebuffer(gl.FRAMEBUFFER, fTop);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, tCut, cl2 - 1);
    const topPx = new Uint8Array(4); gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, topPx);
    const cutScore = topPx[0] / 255;
    const flowPx = read(fFlow, fw, fh);
    const mePx = (performance.now() - t0);

    // Fluss auswerten (Erwartung: F = -v, in Pixeln)
    const ex = -scene.vx, ey = -scene.vy;
    let good = 0, total = 0, sumx = 0, sumy = 0;
    for (let y = 1; y < fh - 1; y++) for (let x = 1; x < fw - 1; x++) {
      const px = (x + 0.5) * (W / fw), py = (y + 0.5) * (H / fh);
      if (scene.kind === 'object') {
        const inside = px >= scene.ox + 12 && px < scene.ox + scene.size - 12 && py >= scene.oy + 12 && py < scene.oy + scene.size - 12;
        if (!inside) continue;
      }
      const i = (y * fw + x) * 4;
      const fx = decode(flowPx[i], flowPx[i + 1]) * W, fy = decode(flowPx[i + 2], flowPx[i + 3]) * H;
      total++; sumx += fx; sumy += fy;
      if (Math.abs(fx - ex) < 1.5 && Math.abs(fy - ey) < 1.5) good++;
    }

    // pro: false | true (Schnitt+Hi+Maske) | {cut, hi, mask}
    function displayAt(mode, tt, dual, pro) {
      const o = pro === true ? { cut: 1, hi: 1, mask: 1 } : (pro || { cut: 0, hi: 0, mask: 0 });
      const p = progs.display;
      gl.bindFramebuffer(gl.FRAMEBUFFER, fOut); gl.viewport(0, 0, W, H); gl.useProgram(p);
      bind(0, tA); bind(1, tB); bind(2, o.hi && tFlowHi ? tFlowHi : tFlow); bind(3, tBwd); bind(4, tCut);
      gl.uniform1i(u(p, 'uCut'), 4); gl.uniform1i(u(p, 'uPro'), o.mask ? 1 : 0); gl.uniform1i(u(p, 'uCutOn'), o.cut ? 1 : 0);
      gl.uniform1i(u(p, 'uA'), 0); gl.uniform1i(u(p, 'uB'), 1); gl.uniform1i(u(p, 'uFlow'), 2);
      gl.uniform1i(u(p, 'uFlowB'), 3); gl.uniform1i(u(p, 'uDual'), dual ? 1 : 0);
      gl.uniform4f(u(p, 'uRect'), 0, 0, W, H); gl.uniform4f(u(p, 'uRoi'), 0, 0, 1, 1); gl.uniform4f(u(p, 'uSrcRect'), 0, 0, 1, 1);
      gl.uniform1f(u(p, 'uT'), tt); gl.uniform1i(u(p, 'uMode'), mode);
      gl.uniform4f(u(p, 'uAdj'), 0, 1, 1, 1); gl.uniform1i(u(p, 'uAdjOn'), 0);
      draw();
      return read(fOut, W, H);
    }
    const motion = displayAt(2, 0.5, false), blend = displayAt(1, 0.5, false), single = displayAt(0, 0.5, false);
    const dualImg = bidi ? displayAt(2, 0.5, true) : null;
    const proImg = displayAt(2, 0.5, false, { cut: 1, hi: 0, mask: 1 });
    const cutOnlyImg = displayAt(2, 0.5, false, { cut: 1, hi: 0, mask: 0 });
    let slowStd = 0, slowPro = 0, slowK = 0, cutStd = null, cutPro = null;
    if (scene.slowmo) {
      for (const tt of [0.1, 0.25, 0.4, 0.6, 0.75, 0.9]) {
        const g = render(scene, tt);
        slowStd += psnr(displayAt(2, tt, false, false), g, null); slowPro += psnr(displayAt(2, tt, false, { cut: 1, hi: 0, mask: 1 }), g, null); slowK++;
      }
    }
    if (scene.kind === 'cut') {
      cutStd = 0; cutPro = 0;
      for (const tt of [0.25, 0.75]) {
        const g = render(scene, tt);
        cutStd += psnr(displayAt(2, tt, false, false), g, null) / 2; cutPro += psnr(displayAt(2, tt, false, true), g, null) / 2;
      }
    }
    // Zeitlupe: viele Zwischenzeitpunkte gegen Ground Truth
    let slowSum = 0, slowN = 0;
    if (false) {
      for (const tt of [0.1, 0.25, 0.4, 0.6, 0.75, 0.9]) {
        const img = displayAt(2, tt, bidi);
        slowSum += psnr(img, render(scene, tt), null); slowN++;
      }
    }
    const mask = scene.kind === 'photoObj'
      ? (x, y) => x >= scene.ox - 12 && x < scene.ox + scene.size + scene.vx + 12 && y >= scene.oy - 12 && y < scene.oy + scene.size + scene.vy + 12
      : scene.kind === 'object'
      ? (x, y) => x >= scene.ox - 10 && x < scene.ox + scene.size + scene.vx + 10 && y >= scene.oy - 10 && y < scene.oy + scene.size + scene.vy + 10
      : null;
    // DEBUG_IMAGES: Ausschnitte für visuelle Kontrolle
    if (scene.debug) {
      const crop = (img) => {
        const cx = scene.ox - 40, cy = scene.oy - 40, cwid = scene.size + scene.vx + 80, chei = scene.size + scene.vy + 80;
        const cv = document.createElement('canvas'); cv.width = cwid; cv.height = chei;
        const ctx = cv.getContext('2d'); const id = ctx.createImageData(cwid, chei);
        for (let y = 0; y < chei; y++) for (let x = 0; x < cwid; x++) {
          const si = ((cy + y) * W + (cx + x)) * 4, di = ((chei - 1 - y) * cwid + x) * 4;
          for (let c = 0; c < 4; c++) id.data[di + c] = img[si + c];
        }
        ctx.putImageData(id, 0, 0); return cv.toDataURL('image/png');
      };
      const errImg = (img) => { const e = new Uint8Array(img.length); for (let i = 0; i < img.length; i += 4) { const d = Math.max(Math.abs(img[i]-GT[i]), Math.abs(img[i+1]-GT[i+1]), Math.abs(img[i+2]-GT[i+2])); e[i] = Math.min(255, d*4); e[i+1] = Math.min(255, d*4); e[i+2] = Math.min(255, d*4); e[i+3] = 255; } return e; };
      out.debug = out.debug || {};
      out.debug[scene.name + '_' + q] = { gt: crop(GT), single: crop(motion), dual: dualImg ? crop(dualImg) : null, blend: crop(blend),
        errSingle: crop(errImg(motion)), errDual: dualImg ? crop(errImg(dualImg)) : null };
    }
    out.scenes.push({
      name: scene.name + (scene.natural ? ' [natürlich]' : ' [Rauschen]') + (scene.temporal ? ' +zeitl.' : ''), quality: q, bidi, flowSize: fw + 'x' + fh, coarseSize: cw + 'x' + ch,
      expected: [ex, ey], meanFlow: [+(sumx / total).toFixed(2), +(sumy / total).toFixed(2)],
      flowAccuracy: +(100 * good / total).toFixed(1),
      psnrMotion: +psnr(motion, GT, mask).toFixed(2), psnrBlend: +psnr(blend, GT, mask).toFixed(2),
      psnrRepeat: +psnr(single, GT, mask).toFixed(2), meMs: +mePx.toFixed(1),
      psnrDual: dualImg ? +psnr(dualImg, GT, mask).toFixed(2) : null,
      psnrSlowmoAvg: slowN ? +(slowSum / slowN).toFixed(2) : null,
      psnrPro: +psnr(proImg, GT, mask).toFixed(2), psnrCutOnly: +psnr(cutOnlyImg, GT, mask).toFixed(2), cutScore: +cutScore.toFixed(3),
      slowStd: slowK ? +(slowStd / slowK).toFixed(2) : null, slowPro: slowK ? +(slowPro / slowK).toFixed(2) : null,
      cutStd: cutStd != null ? +cutStd.toFixed(2) : null, cutPro: cutPro != null ? +cutPro.toFixed(2) : null
    });
  }
  // ---------------------------------------------------------------- Upscaler
  out.upscale = [];
  function upTest(name, img, aliased, noise) {
    // 2x verkleinern (Box), wieder auf W x H hochrechnen, mit Original vergleichen
    const w2 = W / 2, h2 = H / 2;
    const small = new Uint8Array(w2 * h2 * 4);
    for (let y = 0; y < h2; y++) for (let x = 0; x < w2; x++) for (let c = 0; c < 4; c++) {
      const i = (a, b) => ((b * W + a) * 4 + c);
      small[(y * w2 + x) * 4 + c] = aliased ? img[i(2 * x, 2 * y)] : Math.round((img[i(2 * x, 2 * y)] + img[i(2 * x + 1, 2 * y)] + img[i(2 * x, 2 * y + 1)] + img[i(2 * x + 1, 2 * y + 1)]) / 4);
    }
    if (noise) {
      let sd = 12345;
      const rnd = () => { sd = (sd * 1664525 + 1013904223) >>> 0; return sd / 4294967296; };
      for (let i = 0; i < small.length; i += 4) {
        const g = Math.sqrt(-2 * Math.log(rnd() + 1e-9)) * Math.cos(2 * Math.PI * rnd()) * noise;
        for (let c = 0; c < 3; c++) small[i + c] = Math.max(0, Math.min(255, Math.round(small[i + c] + g)));
      }
    }
    const tS = tex(w2, h2, 1, false, small);
    gl.bindTexture(gl.TEXTURE_2D, tS);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    const tO = tex(W, H, 1, false), fO = fbo(tO);
    const res = { name };
    // bilinear über Display-Shader (Modus 0)
    let p = progs.display;
    gl.bindFramebuffer(gl.FRAMEBUFFER, fO); gl.viewport(0, 0, W, H); gl.useProgram(p);
    bind(0, tS); bind(1, tS); bind(2, tS); bind(3, tS);
    gl.uniform1i(u(p, 'uA'), 0); gl.uniform1i(u(p, 'uB'), 1); gl.uniform1i(u(p, 'uFlow'), 2); gl.uniform1i(u(p, 'uFlowB'), 3);
    gl.uniform4f(u(p, 'uRect'), 0, 0, W, H); gl.uniform4f(u(p, 'uRoi'), 0, 0, 1, 1); gl.uniform4f(u(p, 'uSrcRect'), 0, 0, 1, 1); gl.uniform1i(u(p, 'uMode'), 0); gl.uniform1i(u(p, 'uDual'), 0);
    gl.uniform1f(u(p, 'uT'), 0); gl.uniform4f(u(p, 'uAdj'), 0, 1, 1, 1); gl.uniform1i(u(p, 'uAdjOn'), 0);
    draw();
    res.bilinear = +psnr(read(fO, W, H), img, null).toFixed(2);
    p = progs.upscale;
    for (const [label, kernel, sharp] of [['bikubisch', 0, 0], ['bikubisch+schärfe0.3', 0, 0.3], ['kantenadaptiv', 1, 0], ['kantenadaptiv+schärfe0.3', 1, 0.3]]) {
      gl.bindFramebuffer(gl.FRAMEBUFFER, fO); gl.viewport(0, 0, W, H); gl.useProgram(p);
      bind(0, tS); gl.uniform1i(u(p, 'uSrc'), 0);
      gl.uniform4f(u(p, 'uRect'), 0, 0, W, H); gl.uniform4f(u(p, 'uRoi'), 0, 0, 1, 1); gl.uniform4f(u(p, 'uSrcRect'), 0, 0, 1, 1); gl.uniform1i(u(p, 'uKernel'), kernel); gl.uniform1f(u(p, 'uSharp'), sharp);
      draw();
      res[label] = +psnr(read(fO, W, H), img, null).toFixed(2);
    }
    for (const [name, net] of Object.entries(aiNets)) {
      const os = netOutSize(net, w2, h2, W, H);
      if (os[0] === W && os[1] === H) {
        const off = runAi(net, tS, w2, h2, fO, W, H);
        if (off && (off[0] || off[1])) { // Versatz (MAIN) beim Abtasten ausgleichen
          const tT = aiTarget('__psnr_tmp', W, H); runAi(net, tS, w2, h2, tT.f, W, H);
          resample(tT.t, fO, W, H, [off[0], off[1], 1, 1]);
        }
      } else {
        // 3x/4x-Modelle: Ergebnis auf W x H zurückrechnen (wie die App beim Einpassen in den Slot)
        const tT = aiTarget('__psnr_big', os[0], os[1]);
        const off = runAi(net, tS, w2, h2, tT.f, W, H);
        resample(tT.t, fO, W, H, [off[0], off[1], 1, 1]);
      }
      res['KI ' + name] = +psnr(read(fO, W, H), img, null).toFixed(2);
    }
    out.upscale.push(res);
  }
  // BENCH: Upscaler-Kosten 854x480 -> 2400x1080 (relativ, SwiftShader)
  out.bench = {};
  if (!SHADERS.NOBENCH) {
    const sw = 854, sh = 480, dw = 2400, dh = 1080;
    const data = new Uint8Array(sw * sh * 4);
    for (let i = 0; i < data.length; i++) data[i] = (i * 2654435761 >>> 24) & 255;
    const tS = tex(sw, sh, 1, false, data);
    gl.bindTexture(gl.TEXTURE_2D, tS);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    const tD = tex(dw, dh, 1, false), fD = fbo(tD);
    const one = new Uint8Array(4);
    const variants = [['alt (16 Texel, Arrays)', progs.upscaleOld], ['neu', progs.upscale]];
    for (const [label, p] of variants) {
      if (!p) continue;
      for (const [kname, kernel, sharp] of [['bikubisch', 0, 0], ['kantenadaptiv+schärfe', 1, 0.3]]) {
        gl.bindFramebuffer(gl.FRAMEBUFFER, fD); gl.viewport(0, 0, dw, dh); gl.useProgram(p);
        bind(0, tS); gl.uniform1i(u(p, 'uSrc'), 0);
        gl.uniform4f(u(p, 'uRect'), 0, 0, dw, dh); gl.uniform4f(u(p, 'uSrcRect'), 0, 0, 1, 1); gl.uniform1i(u(p, 'uKernel'), kernel); gl.uniform1f(u(p, 'uSharp'), sharp);
        draw(); gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, one);
        const n = 4, t0 = performance.now();
        for (let i = 0; i < n; i++) draw();
        gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, one);
        out.bench[label + ' / ' + kname] = +((performance.now() - t0) / n).toFixed(1);
      }
    }
    for (const [name, net] of Object.entries(aiNets)) {
      const tO2 = tex(sw * 2, sh * 2, 1, false), fO2 = fbo(tO2);
      runAi(net, tS, sw, sh, fO2); gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, one);
      const t0 = performance.now();
      for (let i = 0; i < 2; i++) runAi(net, tS, sw, sh, fO2);
      gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, one);
      out.bench['KI ' + name + ' (einmal pro Videobild, 854x480 -> 1708x960)'] = +((performance.now() - t0) / 2).toFixed(1);
    }
    if (progs.blit) {
      const p = progs.blit;
      gl.bindFramebuffer(gl.FRAMEBUFFER, fD); gl.useProgram(p); bind(0, tD);
      const tC = tex(dw, dh, 1, false), fC = fbo(tC);
      gl.bindFramebuffer(gl.FRAMEBUFFER, fC); bind(0, tD); gl.uniform1i(u(p, 'uTex'), 0);
      draw(); gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, one);
      const t0 = performance.now(); for (let i = 0; i < 4; i++) draw();
      gl.readPixels(0, 0, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, one);
      out.bench['Kopie aus Zwischenspeicher'] = +((performance.now() - t0) / 4).toFixed(1);
    }
  }
  NATURAL = true;
  upTest('natürliches Muster', render({ kind: 'pan', vx: 0, vy: 0 }, 0));
  // harte Kanten: gedrehtes Quadrat + Kreis + Linien (geglättet)
  const edges = new Uint8Array(W * H * 4);
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    let v = 0;
    const ss = 4;
    for (let sy = 0; sy < ss; sy++) for (let sx = 0; sx < ss; sx++) {
      const px = x + (sx + 0.5) / ss, py = y + (sy + 0.5) / ss;
      const rx = (px - 200) * Math.cos(0.4) + (py - 180) * Math.sin(0.4), ry = -(px - 200) * Math.sin(0.4) + (py - 180) * Math.cos(0.4);
      let inside = Math.abs(rx) < 90 && Math.abs(ry) < 90;
      if (Math.hypot(px - 470, py - 180) < 110) inside = !inside;
      if (Math.abs((px * 0.3 + py) % 40 - 20) < 3 && px > 380) inside = !inside;
      v += inside ? 1 : 0;
    }
    v /= ss * ss;
    const i = (y * W + x) * 4;
    edges[i] = Math.round(30 + 200 * v); edges[i + 1] = Math.round(40 + 180 * v); edges[i + 2] = Math.round(60 + 140 * v); edges[i + 3] = 255;
  }
  upTest('harte Kanten', edges);
  // harte Kanten ohne Antialiasing in der Quelle (Treppen) – Referenz bleibt das glatte Original
  upTest('Treppen-Quelle', edges, true);
  for (const [pname, data] of Object.entries(SHADERS.photos || {})) {
    const img = new Uint8Array(data);
    upTest('Foto ' + pname, img, false, 0);
    upTest('Foto ' + pname + ' verrauscht', img, false, 6);
  }
  // ---------------------------------------------------------------- Zoom-Ausschnitt (ROI)
  // Original T (640x360) -> Quelle S = T/4 (160x90). Bildschirm 320x180 zeigt 2x Zoom auf die Mitte,
  // Referenz = Mitte von T 1:1. Alt: ganzes Bild auf Bildschirmgröße hochrechnen, dann vergrößern.
  // Neu: nur den Ausschnitt (+12 % Rand) direkt auf Bildschirmschärfe hochrechnen.
  out.roi = [];
  function roiTest(name, T, d) {
    // d = 4: Quelle halb so groß wie der Bildschirm; d = 2: Quelle so groß wie der Bildschirm (vorher kein Upscaling)
    const sw = W / d, sh = H / d, dw = W / 2, dh = H / 2;
    const S = new Uint8Array(sw * sh * 4);
    for (let y = 0; y < sh; y++) for (let x = 0; x < sw; x++) for (let c = 0; c < 4; c++) {
      let a = 0; for (let j = 0; j < d; j++) for (let i = 0; i < d; i++) a += T[((d * y + j) * W + d * x + i) * 4 + c];
      S[(y * sw + x) * 4 + c] = Math.round(a / (d * d));
    }
    const ref = new Uint8Array(dw * dh * 4);
    for (let y = 0; y < dh; y++) for (let x = 0; x < dw; x++) for (let c = 0; c < 4; c++) ref[(y * dw + x) * 4 + c] = T[((y + H / 4) * W + x + W / 4) * 4 + c];
    const lin = (t) => { gl.bindTexture(gl.TEXTURE_2D, t); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR); gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR); return t; };
    const tS = lin(tex(sw, sh, 1, false, S));
    const ps = (a, b, w, h) => { let se = 0, n = 0; for (let y = 4; y < h - 4; y++) for (let x = 4; x < w - 4; x++) for (let c = 0; c < 3; c++) { const i = (y * w + x) * 4 + c, d = a[i] - b[i]; se += d * d; n++; } return se === 0 ? 99 : +(10 * Math.log10(65025 * n / se)).toFixed(2); };
    // wie ZoomRoi.update: sichtbar [0.25, 0.25, 0.5, 0.5], 12 % Rand, an Quellpixel ausgerichtet
    const x0 = Math.floor((0.25 - 0.06) * sw), x1 = Math.ceil((0.75 + 0.06) * sw), y0 = Math.floor((0.25 - 0.06) * sh), y1 = Math.ceil((0.75 + 0.06) * sh);
    const roi = [x0 / sw, y0 / sh, (x1 - x0) / sw, (y1 - y0) / sh], cw = x1 - x0, ch = y1 - y0;
    const tw = Math.round(dw * 1.25), th = Math.round(dh * 1.25); // feste Größe nach Bildschirm
    const tOut = tex(dw, dh, 1, false), fOut = fbo(tOut);
    const up = (src, outF, w, h, rect, kernel, sharp) => {
      const p = progs.upscale; gl.bindFramebuffer(gl.FRAMEBUFFER, outF); gl.viewport(0, 0, w, h); gl.useProgram(p);
      bind(0, src); gl.uniform1i(u(p, 'uSrc'), 0); gl.uniform4f(u(p, 'uRect'), 0, 0, w, h);
      gl.uniform4f(u(p, 'uSrcRect'), rect[0], rect[1], rect[2], rect[3]); gl.uniform1i(u(p, 'uKernel'), kernel); gl.uniform1f(u(p, 'uSharp'), sharp); draw();
    };
    const show = (slot, r) => {
      const p = progs.display; gl.bindFramebuffer(gl.FRAMEBUFFER, fOut); gl.viewport(0, 0, dw, dh); gl.useProgram(p);
      bind(0, slot); bind(1, slot); bind(2, slot); bind(3, slot);
      gl.uniform1i(u(p, 'uA'), 0); gl.uniform1i(u(p, 'uB'), 1); gl.uniform1i(u(p, 'uFlow'), 2); gl.uniform1i(u(p, 'uFlowB'), 3);
      gl.uniform4f(u(p, 'uRect'), -dw / 2, -dh / 2, dw * 2, dh * 2); // 2x Zoom auf die Mitte
      gl.uniform4f(u(p, 'uRoi'), r[0], r[1], r[2], r[3]); gl.uniform1i(u(p, 'uMode'), 0); gl.uniform1i(u(p, 'uDual'), 0);
      gl.uniform1f(u(p, 'uT'), 0); gl.uniform4f(u(p, 'uAdj'), 0, 1, 1, 1); gl.uniform1i(u(p, 'uAdjOn'), 0); draw();
      return read(fOut, dw, dh);
    };
    const res = { name: name + (d === 2 ? ' (Quelle = Bildschirmgröße)' : ' (Quelle = halbe Bildschirmgröße)'), crop: cw + 'x' + ch, slot: tw + 'x' + th };
    // 1:1-Ausschnitt muss verlustfrei sein
    const tCrop = lin(tex(cw, ch, 1, false)), fCrop = fbo(tCrop);
    up(tS, fCrop, cw, ch, roi, 0, 0);
    const cr = read(fCrop, cw, ch); let maxd = 0;
    for (let y = 0; y < ch; y++) for (let x = 0; x < cw; x++) for (let c = 0; c < 3; c++) maxd = Math.max(maxd, Math.abs(cr[(y * cw + x) * 4 + c] - S[((y + y0) * sw + x + x0) * 4 + c]));
    res.cropMaxDiff = maxd;
    const tFull = lin(tex(dw, dh, 1, false)), fFull = fbo(tFull);
    const tRoi = lin(tex(tw, th, 1, false)), fRoi = fbo(tRoi);
    for (const [label, kernel, sharp] of [['bikubisch', 0, 0], ['kantenadaptiv+schärfe0.3', 1, 0.3]]) {
      up(tS, fFull, dw, dh, [0, 0, 1, 1], kernel, sharp);
      res[label + ' alt'] = ps(show(tFull, [0, 0, 1, 1]), ref, dw, dh);
      up(tS, fRoi, tw, th, roi, kernel, sharp);
      res[label + ' neu'] = ps(show(tRoi, roi), ref, dw, dh);
    }
    for (const [nname, net] of Object.entries(aiNets)) {
      if (nname.startsWith('cand_')) continue;
      // alt: KI 2x auf das ganze Bild (nur wenn die Quelle kleiner als der Bildschirm ist), dann vergrößert
      if (d === 4) {
        runAi(net, tS, sw, sh, fFull);
        res['KI ' + nname + ' alt'] = ps(show(tFull, [0, 0, 1, 1]), ref, dw, dh);
      }
      // neu: KI nur auf den Ausschnitt (2x, bei Bedarf zweimal), dann auf die Slot-Größe
      const t1 = lin(tex(cw * 2, ch * 2, 1, false)), f1 = fbo(t1);
      runAi(net, tCrop, cw, ch, f1);
      let cur = t1;
      if (tw > cw * 2 * 1.15) {
        const t2 = lin(tex(cw * 4, ch * 4, 1, false)), f2 = fbo(t2);
        runAi(net, t1, cw * 2, ch * 2, f2); cur = t2;
      }
      up(cur, fRoi, tw, th, [0, 0, 1, 1], 0, 0);
      res['KI ' + nname + ' neu'] = ps(show(tRoi, roi), ref, dw, dh);
    }
    out.roi.push(res);
  }
  NATURAL = true;
  for (const d of (SHADERS.NOROI ? [] : [2, 4])) {
    roiTest('natürliches Muster', render({ kind: 'pan', vx: 0, vy: 0 }, 0), d);
    for (const [pname, data] of Object.entries(SHADERS.photos || {})) roiTest('Foto ' + pname, new Uint8Array(data), d);
  }
  return out;
}
