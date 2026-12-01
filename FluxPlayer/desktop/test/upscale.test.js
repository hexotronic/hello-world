'use strict';
// Upscaler-Automatik: Inhaltserkennung (gleiche Bilder und Werte wie ContentDetectorTest.kt) und Zoom-Ausschnitt.
const test = require('node:test');
const assert = require('node:assert');
const { ContentDetector, ZoomRoi } = require('../src/renderer/player/flux-renderer.js');

const [w, h] = ContentDetector.SIZE;
const img = (f) => { const a = new Uint8Array(w * h); for (let i = 0; i < a.length; i++) a[i] = f(i % w, Math.floor(i / w), i); return a; };
const inR = (v, a, b) => v >= a && v <= b;
const anime = () => img((x, y) => {
  const inBox = inR(x, 20, 60) && inR(y, 10, 40) || inR(x, 80, 110) && inR(y, 30, 60);
  const outline = (x === 20 || x === 60) && inR(y, 10, 40) || (y === 10 || y === 40) && inR(x, 20, 60) || (x === 80 || x === 110) && inR(y, 30, 60);
  return outline ? 20 : inBox ? 120 : 200;
});
const film = () => img((x, y, i) => 80 + (i * 7919 % 97));
const dark = () => img((x, y, i) => 10 + (i * 31 % 3));

test('Kennzahlen wie Android', () => {
  const near = (a, b) => assert.ok(Math.abs(a - b) < 1e-4, `${a} ≈ ${b}`);
  const a = ContentDetector.stats(anime(), w, h);
  const f = ContentDetector.stats(film(), w, h);
  const d = ContentDetector.stats(dark(), w, h);
  near(a[0], 0.9489); near(a[1], 0.0511);
  near(f[0], 0); near(f[1], 1);
  near(d[0], 1); near(d[1], 0);
});

test('Entscheidung mit Hysterese und Mindestproben', () => {
  const c = new ContentDetector();
  assert.equal(c.push(anime(), w, h), false);
  assert.equal(c.push(anime(), w, h), false, 'erst nach 3 Proben');
  assert.equal(c.push(anime(), w, h), true);
  assert.equal(c.known, true);
  assert.equal(c.push(film(), w, h), true, 'ein Texturbild kippt nicht sofort');
  assert.equal(c.push(film(), w, h), false);
  c.reset();
  for (let i = 0; i < 4; i++) assert.equal(c.push(dark(), w, h), false, 'dunkle Szene ist kein Anime');
  c.reset();
  for (let i = 0; i < 4; i++) assert.equal(c.push(film(), w, h), false);
});

test('Zoom-Ausschnitt: kleine Hysterese, Quelle reicht', () => {
  const rect = [-0.5, -0.5, 1.5, 1.5];
  const r = ZoomRoi.update([0, 0, 1, 1], rect, 1920, 1080);
  assert.strictEqual(ZoomRoi.update(r, [-0.53, -0.53, 1.53, 1.53], 1920, 1080), r);
  assert.notStrictEqual(ZoomRoi.update(r, [-0.65, -0.65, 1.65, 1.65], 1920, 1080), r);
  assert.equal(ZoomRoi.sourceSuffices(rect, 3840, 2160, 1920, 1080), true);
  assert.equal(ZoomRoi.sourceSuffices(rect, 1920, 1080, 1920, 1080), false);
});
