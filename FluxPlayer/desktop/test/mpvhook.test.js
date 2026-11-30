'use strict';
// Gleichheitstest: desktop/src/renderer/player/mpvhook.js muss exakt dieselben Shader erzeugen wie MpvHook.kt.
// Vergleichsdaten: app/build/shaders/ai_*.json (von MpvHookTest geschrieben). Optional FLUX_CANDIDATES=<Ordner>.
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const MpvHook = require('../src/renderer/player/mpvhook');
const UPSCALERS = require('../src/generated/flux-upscalers');

const dumpDir = path.join(__dirname, '../../app/build/shaders');

function compare(name, text) {
  const file = path.join(dumpDir, `ai_${name}.json`);
  if (!fs.existsSync(file)) return false;
  const expected = JSON.parse(fs.readFileSync(file, 'utf8'));
  const exp = Array.isArray(expected) ? { passes: expected, textures: [] } : expected;
  assert.equal(MpvHook.validate(text), null, name + ' gültig');
  const sh = MpvHook.parseShader(text);
  assert.equal(sh.passes.length, exp.passes.length, name + ' Passes');
  sh.passes.forEach((p, i) => {
    const e = exp.passes[i];
    assert.equal(p.hook, e.hook);
    assert.deepEqual(p.binds, e.binds);
    assert.equal(p.save, e.save);
    assert.equal(p.width, e.width);
    assert.equal(p.height, e.height);
    if ('offset' in e) assert.deepEqual(p.offset, e.offset, name + ' Versatz');
    if ('align' in e) assert.equal(p.alignOffset, e.align);
    assert.equal(MpvHook.fragmentSource(p, !MpvHook.needsHighp(p), sh.textures), e.fs, `${name} Pass ${i} (Shader-Quelle)`);
    if (e.fs32) assert.equal(MpvHook.fragmentSource(p, false, sh.textures), e.fs32, `${name} Pass ${i} (FP32)`);
  });
  assert.equal(sh.textures.length, (exp.textures || []).length);
  sh.textures.forEach((t, i) => {
    const e = exp.textures[i];
    assert.equal(t.name, e.name);
    assert.equal(t.width, e.w);
    assert.equal(t.height, e.h);
    assert.equal(t.linear, e.linear);
    assert.equal(Buffer.from(t.data).toString('base64'), e.b64, name + ' Texturdaten');
  });
  return true;
}

test('eingebaute Anime4K-Modelle: identisch zu Kotlin', (t) => {
  let n = 0;
  for (const [asset, text] of Object.entries(UPSCALERS)) {
    const name = path.basename(asset, '.glsl');
    if (compare(name, text)) n++;
  }
  if (n === 0) t.skip('keine Kotlin-Dumps (erst ./gradlew testDebugUnitTest ausführen)');
  else assert.equal(n, Object.keys(UPSCALERS).length);
});

test('Katalog-Kandidaten (RAVU, NNEDI3, FSRCNNX, Anime4K): identisch zu Kotlin', (t) => {
  const dir = process.env.FLUX_CANDIDATES;
  if (!dir) return t.skip('FLUX_CANDIDATES nicht gesetzt');
  let n = 0;
  for (const f of fs.readdirSync(dir)) {
    if (!/\.(glsl|hook)$/.test(f)) continue;
    const text = fs.readFileSync(path.join(dir, f), 'utf8');
    const name = 'cand_' + f.replace(/\.(glsl|hook)$/, '');
    if (MpvHook.validate(text) !== null) {
      assert.match(MpvHook.validate(text), /COMPUTE/, f + ' darf nur wegen Compute abgelehnt werden');
      continue;
    }
    if (compare(name, text)) n++;
  }
  assert.ok(n > 0);
});

test('Ablehnungen und Größen', () => {
  assert.match(MpvHook.validate('nur Text'), /Keine mpv-Shader/);
  assert.match(MpvHook.validate('//!HOOK MAIN\n//!BIND MAIN\nvec4 hook() { return MAIN_tex(MAIN_pos); }\n'), /kein Upscaler/);
  assert.match(MpvHook.validate('//!HOOK MAIN\n//!BIND MAIN\n//!COMPUTE 8 8\n//!WIDTH MAIN.w 2 *\nvoid hook() {}\n'), /COMPUTE/);
  assert.equal(MpvHook.evalSize('MAIN.w 2 *', { MAIN: [854, 480] }), 1708);
  assert.equal(MpvHook.evalSize('OUTPUT.h', { OUTPUT: [1920, 1080] }), 1080);
});
