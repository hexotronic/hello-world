'use strict';
// Mediathek: Ordner durchsuchen (verschachtelt, versteckte/System-Ordner aus, Doppelte), abgelegte Ordner auflösen,
// Ansicht (Suche mit Umlauten, Gruppen je Unterordner, Sortierung, „Neu“, Fortschritt, „Ungesehen“).
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const lib = require('../src/main/library-scan');
const PF = require('../src/renderer/player/features');

const EXT = ['mp4', 'mkv', 'avi'];
const big = Buffer.alloc(40 << 10, 1);

test('Ordner durchsuchen und Ordner auflösen', async () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'flux-lib-'));
  const mk = (rel, data = big) => { const f = path.join(root, rel); fs.mkdirSync(path.dirname(f), { recursive: true }); fs.writeFileSync(f, data); return f; };
  mk('Filme/Urlaub Ägypten.mp4');
  mk('Serien/Staffel 1/Folge 10.mkv');
  mk('Serien/Staffel 1/Folge 2.mkv');
  mk('Serien/Staffel 1/Folge 2.de.srt');
  mk('Alt/kamera.avi');
  mk('.versteckt/geheim.mp4');
  mk('$RECYCLE.BIN/weg.mp4');
  mk('node_modules/x/demo.mp4');
  mk('Filme/leer.mp4', Buffer.alloc(100)); // zu klein -> Rest/Platzhalter
  const r = await lib.scanFolders([root, path.join(root, 'Serien'), path.join(root, 'gibt-es-nicht')], EXT);
  const names = r.items.map((x) => path.relative(root, x.path).split(path.sep).join('/')).sort();
  assert.deepStrictEqual(names, ['Alt/kamera.avi', 'Filme/Urlaub Ägypten.mp4', 'Serien/Staffel 1/Folge 10.mkv', 'Serien/Staffel 1/Folge 2.mkv']);
  assert.deepStrictEqual(r.missing, [path.join(root, 'gibt-es-nicht')]);
  const it = r.items.find((x) => x.name === 'Folge 2');
  assert.equal(it.dir, path.join(root, 'Serien', 'Staffel 1'));
  assert.equal(it.root, root);
  assert.ok(it.size === big.length && it.mtime > 0);
  // Grenze
  const lim = await lib.scanFolders([root], EXT, { maxFiles: 2 });
  assert.equal(lim.items.length, 2);
  assert.equal(lim.truncated, true);
  // Abgelegte Pfade: Ordner -> Videos in natürlicher Reihenfolge, Dateien bleiben
  const ex = lib.expandPaths([path.join(root, 'Serien', 'Staffel 1'), path.join(root, 'Alt', 'kamera.avi'), path.join(root, 'nix')], EXT);
  assert.deepStrictEqual(ex.files.map((f) => path.basename(f)), ['Folge 2.mkv', 'Folge 10.mkv', 'kamera.avi']);
  assert.deepStrictEqual(ex.dirs, [path.join(root, 'Serien', 'Staffel 1')]);
  fs.rmSync(root, { recursive: true, force: true });
});

test('Ansicht: Suche, Gruppen, Sortierung, Neu/Fortschritt/Gesehen', () => {
  const now = Date.UTC(2026, 11, 3);
  const day = 86400000;
  const R = 'C:\\Videos';
  const items = [
    { path: R + '\\Serie\\S1\\Folge 10.mkv', name: 'Folge 10', dir: R + '\\Serie\\S1', root: R, size: 500, mtime: now - day },
    { path: R + '\\Serie\\S1\\Folge 2.mkv', name: 'Folge 2', dir: R + '\\Serie\\S1', root: R, size: 900, mtime: now - 40 * day },
    { path: R + '\\Urlaub_Ägypten.mp4', name: 'Urlaub_Ägypten', dir: R, root: R, size: 700, mtime: now - 50 * day },
    { path: 'D:\\Film.mp4', name: 'Film', dir: 'D:\\', root: 'D:\\', size: 100, mtime: now - 3 * day }
  ];
  const ctx = {
    now,
    positions: { [items[1].path]: 100 },
    fileState: { [items[1].path]: { dur: 400 } },
    meta: { [items[0].path]: { d: 1500 } },
    watched: { 'D:\\Film.mp4': now - day },
    opened: {}
  };
  const v = PF.libraryView(items, { sort: 'name' }, ctx);
  assert.deepStrictEqual(v.groups.map((g) => g.title), ['D:', 'Videos', 'Videos › Serie › S1']);
  const s1 = v.groups[2].items;
  assert.deepStrictEqual(s1.map((x) => x.name), ['Folge 2', 'Folge 10'], 'natürliche Reihenfolge');
  assert.equal(s1[0].frac, 0.25);
  assert.equal(s1[0].isNew, false, 'angefangen = nicht neu');
  assert.equal(s1[1].isNew, true, 'neu und ungesehen');
  assert.equal(s1[1].dur, 1500, 'Dauer aus den Vorschau-Daten');
  assert.equal(v.groups[0].items[0].watched, true);
  // Suche: Umlaute/Unterstriche tolerant, mehrere Wörter
  assert.deepStrictEqual(PF.libraryView(items, { q: 'urlaub aegypten' }, ctx).groups[0].items.map((x) => x.name), ['Urlaub_Ägypten']);
  assert.deepStrictEqual(PF.libraryView(items, { q: 'serie folge 10' }, ctx).groups[0].items.map((x) => x.name), ['Folge 10']);
  // Sortierungen ohne Gruppen
  assert.deepStrictEqual(PF.libraryView(items, { sort: 'new' }, ctx).groups[0].items.map((x) => x.name), ['Folge 10', 'Film', 'Folge 2', 'Urlaub_Ägypten']);
  assert.deepStrictEqual(PF.libraryView(items, { sort: 'size' }, ctx).groups[0].items.map((x) => x.name)[0], 'Folge 2');
  assert.deepStrictEqual(PF.libraryView(items, { sort: 'length' }, ctx).groups[0].items.map((x) => x.name).slice(0, 2), ['Folge 10', 'Folge 2']);
  // Filter: Ordner, nur ungesehen
  assert.equal(PF.libraryView(items, { folder: 'D:\\' }, ctx).count, 1);
  const un = PF.libraryView(items, { unwatched: true }, ctx);
  assert.equal(un.count, 3);
  assert.equal(un.total, 4);
  // Klick auf eine Karte: Ordner als Wiedergabeliste
  assert.deepStrictEqual(PF.libFolderList(items, items[0].path), { list: [items[1].path, items[0].path], index: 1 });
});
