const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');
const dir = process.argv[2];
const SH = {};
for (const f of fs.readdirSync(dir)) {
  if (f.endsWith('.glsl')) SH[f.replace('.glsl', '')] = fs.readFileSync(path.join(dir, f), 'utf8');
  if (f.startsWith('ai_') && f.endsWith('.json')) { SH.ai = SH.ai || {}; SH.ai[f.slice(3, -5).replace('Anime4K_Upscale_', 'A4K_')] = JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8')); }
}
const harness = fs.readFileSync(path.join(__dirname, 'harness.js'), 'utf8');
if (process.env.FP32) SH.FP32 = true;
if (process.env.NOBENCH) SH.NOBENCH = true;
if (process.env.NOROI) SH.NOROI = true;
if (process.env.NOOFFSET) SH.NOOFFSET = true;
if (process.env.ONLY_AI) for (const k of Object.keys(SH.ai || {})) if (!k.includes(process.env.ONLY_AI)) delete SH.ai[k];
if (process.env.UPSCALE_OLD) SH.upscale_old = fs.readFileSync(process.env.UPSCALE_OLD, 'utf8');
if (process.env.PHOTOS) { SH.photos = {}; for (const f of fs.readdirSync(process.env.PHOTOS)) if (f.endsWith('.rgba')) SH.photos[f.replace('.rgba', '')] = Array.from(fs.readFileSync(path.join(process.env.PHOTOS, f))); }
// UPVARIANTS: optionale Shader-Varianten für Experimente (Umgebungsvariable UPVARIANT)
if (process.env.UPVARIANT === 'noalong' || process.env.UPVARIANT === 'both') SH.upscale = SH.upscale.replace('res = mix(res, 0.5 * (res + along), edge);', '');
if (process.env.UPVARIANT === 'sharpbil' || process.env.UPVARIANT === 'both') SH.upscale = SH.upscale.replace('res = clamp(res + (res - avg) * amount, lo - k, hi + k);', 'res = clamp(res + (res - tex(uv)) * amount * 1.5, lo - k, hi + k);');
if (process.env.UPVARIANT === 'iso') SH.upscale = SH.upscale.replace(/float edge = [^;]+;/, 'float edge = 0.0;');
if (process.env.UPVARIANT === 'noclamp') SH.upscale = SH.upscale.replace(/res = mix\(res, clamp\(res, mn4, mx4\), edge\);/, '');
const scenes = (process.env.SCENES === 'none') ? [] : (process.env.SCENES === 'pro') ? [
  { name: 'Foto-Schwenk 18/-7', kind: 'photoPan', vx: 18, vy: -7, slowmo: true },
  { name: 'Foto-Schwenk schnell 44/10', kind: 'photoPan', vx: 44, vy: 10, slowmo: true },
  { name: 'Foto-Objekt 22/9', kind: 'photoObj', vx: 22, vy: 9, ox: 220, oy: 100, size: 150, slowmo: true },
  { name: 'Foto-Objekt 22/9 +Kante', kind: 'photoObj', vx: 22, vy: 9, ox: 220, oy: 100, size: 150, slowmo: true, boundary: true },
  { name: 'Foto-Schwenk 18/-7 +Kante', kind: 'photoPan', vx: 18, vy: -7, slowmo: true, boundary: true },
  { name: 'Objekt 20/8 +Kante', kind: 'object', vx: 20, vy: 8, ox: 200, oy: 110, size: 140, natural: true, slowmo: true, boundary: true },
  { name: 'Foto-Objekt 22/9', kind: 'photoObj', vx: 22, vy: 9, ox: 220, oy: 100, size: 150, slowmo: true, quality: 'QUALITY' },
  { name: 'Foto-Objekt 22/9', kind: 'photoObj', vx: 22, vy: 9, ox: 220, oy: 100, size: 150, slowmo: true, quality: 'ULTRA' },
  { name: 'Szenenschnitt', kind: 'cut', vx: 0, vy: 0 },
  { name: 'Schwenk 14/-6', kind: 'pan', vx: 14, vy: -6, natural: true, slowmo: true },
  { name: 'Objekt 20/8', kind: 'object', vx: 20, vy: 8, ox: 200, oy: 110, size: 140, natural: true, slowmo: true },
] : [
  { name: 'Schwenk 14/-6', kind: 'pan', vx: 14, vy: -6, natural: true },
  { name: 'Objekt 20/8 Ultra', kind: 'object', vx: 20, vy: 8, ox: 200, oy: 110, size: 140, natural: true, quality: 'ULTRA', slowmo: true },
];
(async () => {
  const args = ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist'];
  if (process.env.EMULATE_PRECISION) args.push('--emulate-shader-precision'); // EMULATE_PRECISION
  const browser = await chromium.launch({ args });
  const page = await browser.newPage();
  page.on('console', m => console.log('console:', m.text()));
  await page.setContent('<html><body></body></html>');
  await page.addScriptTag({ content: harness });
  const res = await page.evaluate(([SH, scenes]) => {
    try { return run(SH, scenes, 'BALANCED'); } catch (e) { return { error: String(e) }; }
  }, [SH, scenes]);
  console.log(JSON.stringify(res, null, 1));
  await browser.close();
})();
