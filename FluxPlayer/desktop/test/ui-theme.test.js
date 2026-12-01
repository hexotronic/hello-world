'use strict';
const test = require('node:test');
const assert = require('node:assert');
const T = require('../src/renderer/player/ui-theme');

test('Darstellung: Paletten, Akzent, Kontrast', () => {
  for (const b of Object.keys(T.BASES)) {
    for (const [, a] of T.ACCENTS) {
      const p = T.palette(b, a);
      assert.equal(p.base, b);
      assert.ok(T.contrast(p.text, p.bg) >= 7, `Text lesbar (${b})`);
      assert.ok(T.contrast(p.accentText, p.surface) >= 2.9, `Akzent als Text lesbar (${b}, ${a})`);
      assert.ok(T.contrast(p.onAccent, p.accent) >= 3, `Text auf Akzent lesbar (${b}, ${a})`);
    }
  }
  const d = T.palette('dark', '#ff7a3d');
  assert.equal(d.onAccent, '#141414', 'wie bisher: dunkle Schrift auf Orange');
  assert.equal(T.palette('unbekannt', 'kaputt').accent, T.DEFAULT_ACCENT);
  assert.equal(T.palette('unbekannt', 'kaputt').base, 'dark');
  assert.equal(T.normalizeHex('ABC'), '#aabbcc');
  assert.equal(T.normalizeHex('#12345'), null);
  assert.equal(T.hsvToHex(0, 1, 1), '#ff0000');
  assert.equal(T.hsvToHex(120, 1, 0.5), '#008000');
  assert.equal(T.mix('#000000', '#ffffff', 0.5), '#808080');
});

test('Eigene Werte: Zahlen, Seitenverhältnis, Grenzen', () => {
  assert.equal(T.parseNumber('1,75'), 1.75);
  assert.equal(T.parseNumber(' 2.5 × '), 2.5);
  assert.equal(T.parseNumber('75 fps'), 75);
  assert.equal(T.parseNumber('120%'), 120);
  assert.equal(T.parseNumber('-250 ms'), -250);
  assert.equal(T.parseNumber('1,2,3'), null);
  assert.equal(T.parseNumber(''), null);
  assert.equal(T.parseNumber('abc'), null);
  assert.equal(T.parseRatio('16:9'), 16 / 9);
  assert.equal(T.parseRatio('2,39:1'), 2.39);
  assert.equal(T.parseRatio('2.39'), 2.39);
  assert.equal(T.parseRatio('4/3'), 4 / 3);
  assert.equal(T.parseRatio('16:0'), null);
  assert.equal(T.parseRatio('50'), null);
  assert.equal(T.customValue('1,7', 0.25, 8, 0.05), 1.7);
  assert.equal(T.customValue('99', 0.25, 8, 0.05), 8);
  assert.equal(T.customValue('0,3333', 0.0625, 16, 0.01), 0.33);
  assert.equal(T.customValue('75', 10, 240, 1), 75);
  assert.equal(T.customValue('x', 0, 1, 0.1), null);
});
