// Player-Bausteine ohne Oberfläche: Zeiteingabe, Untertitel (SRT/VTT/ASS), Kapitel, Sprachen, Equalizer,
// Wiedergabeliste, „Weiterschauen“, Einstellungs-Suche und Tastenkürzel. Läuft im Renderer und in Node (Tests).
(function (root) {
  'use strict';

  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));

  // ------------------------------------------------------------------ Zeit
  /** Sekunden -> „1:02:03“ / „2:03“ */
  function fmtClock(s) {
    if (!Number.isFinite(s) || s < 0) s = 0;
    s = Math.floor(s);
    const h = Math.floor(s / 3600); const m = Math.floor((s % 3600) / 60); const x = s % 60;
    return (h ? h + ':' + String(m).padStart(2, '0') : m) + ':' + String(x).padStart(2, '0');
  }

  /**
   * Zeiteingabe für „Gehe zu“: „1:23:45“, „23:45“, „90“ (Sekunden), „1h20m“, „5m“, „45%“, relativ „+30“ / „-1:00“.
   * ctx = {duration, current}. Ergebnis in Sekunden (auf 0…Dauer begrenzt) oder null.
   */
  function parseClock(input, ctx = {}) {
    let s = String(input == null ? '' : input).trim().toLowerCase().replace(/\s+/g, '');
    if (!s) return null;
    const dur = Number.isFinite(ctx.duration) && ctx.duration > 0 ? ctx.duration : Infinity;
    let rel = 0;
    if (/^[+-]/.test(s)) { rel = s[0] === '+' ? 1 : -1; s = s.slice(1); }
    let v = null;
    let m;
    if ((m = /^(\d+(?:[.,]\d+)?)%$/.exec(s))) {
      if (!Number.isFinite(dur)) return null;
      v = dur * Math.min(100, parseFloat(m[1].replace(',', '.'))) / 100;
    } else if ((m = /^(\d+):(\d{1,2}):(\d{1,2})(?:[.,](\d+))?$/.exec(s))) {
      v = (+m[1]) * 3600 + (+m[2]) * 60 + (+m[3]) + (m[4] ? +('0.' + m[4]) : 0);
    } else if ((m = /^(\d+):(\d{1,2})(?:[.,](\d+))?$/.exec(s))) {
      v = (+m[1]) * 60 + (+m[2]) + (m[3] ? +('0.' + m[3]) : 0);
    } else if ((m = /^(?:(\d+)h)?(?:(\d+)m(?:in)?)?(?:(\d+)s?)?$/.exec(s)) && /[hm]/.test(s)) {
      v = (+(m[1] || 0)) * 3600 + (+(m[2] || 0)) * 60 + (+(m[3] || 0));
    } else if ((m = /^(\d+(?:[.,]\d+)?)s?$/.exec(s))) {
      v = parseFloat(m[1].replace(',', '.'));
    }
    if (v === null || !Number.isFinite(v)) return null;
    if (rel) v = (Number(ctx.current) || 0) + rel * v;
    return clamp(v, 0, Number.isFinite(dur) ? dur : Math.max(0, v));
  }

  // ------------------------------------------------------------------ Untertitel
  const escHtml = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

  /** Untertiteltext -> sicheres HTML: alles maskiert, nur <i>/<b>/<u> bleiben (kursiv bei Liedern, Rückblenden …) */
  function subHtml(text) {
    return escHtml(text)
      .replace(/&lt;(\/?)([ibu])&gt;/gi, (_m, close, tag) => `<${close}${tag.toLowerCase()}>`)
      .replace(/&lt;\/?(font|span|c|v|ruby|rt|lang)\b.*?&gt;/gi, '')
      .replace(/\n/g, '<br>');
  }

  /** Nicht geschlossene <i>/<b>/<u> schließen, damit eine kaputte Zeile nicht den Rest kursiv macht */
  function balanceTags(html) {
    let out = html;
    for (const t of ['i', 'b', 'u']) {
      const open = (out.match(new RegExp(`<${t}>`, 'g')) || []).length;
      const close = (out.match(new RegExp(`</${t}>`, 'g')) || []).length;
      for (let k = close; k < open; k++) out += `</${t}>`;
      for (let k = open; k < close; k++) out = `<${t}>` + out;
    }
    return out;
  }

  function srtTime(s) {
    const m = /(?:(\d+):)?(\d+):(\d+)(?:[.,](\d+))?/.exec(s);
    if (!m) return NaN;
    return (+(m[1] || 0)) * 3600 + (+m[2]) * 60 + (+m[3]) + (m[4] ? (+m[4]) / Math.pow(10, m[4].length) : 0);
  }

  function parseSrtVtt(text) {
    const out = [];
    for (const block of text.replace(/\r\n?/g, '\n').split(/\n[ \t]*\n+/)) {
      const lines = block.split('\n');
      const i = lines.findIndex((l) => l.includes('-->'));
      if (i < 0) continue;
      const [a, b] = lines[i].split('-->');
      const start = srtTime(a); const end = srtTime(b);
      if (!Number.isFinite(start) || !Number.isFinite(end)) continue;
      let raw = lines.slice(i + 1).join('\n').trim();
      // oben: {\an8} in SRT, oder WebVTT „line:10%“ bzw. „line:0“ (Zeilennummer von oben)
      const lm = /\bline:\s*(-?\d+(?:\.\d+)?)(%?)/.exec(lines[i].split('-->')[1] || '');
      const top = /\{\\an[789]\}/.test(raw) || (lm ? (lm[2] ? +lm[1] < 40 : +lm[1] >= 0 && +lm[1] < 6) : false);
      raw = raw.replace(/\{\\[^}]*\}/g, '');
      if (!raw) continue;
      out.push({ start, end: Math.max(end, start + 0.05), text: raw.replace(/<[^>]+>/g, ''), html: balanceTags(subHtml(raw)), top: !!top });
    }
    return out;
  }

  /** ASS/SSA: Zeilen „Dialogue:“; Formatierungen {\…} entfernt, \N = Umbruch, {\an8}/Stil oben = oben anzeigen */
  function parseAss(text) {
    const out = [];
    const lines = text.replace(/\r\n?/g, '\n').split('\n');
    let fmt = null;
    let styleFmt = null;
    const topStyles = new Set();
    let section = '';
    for (const line of lines) {
      const sec = /^\s*\[([^\]]+)\]/.exec(line);
      if (sec) { section = sec[1].toLowerCase(); continue; }
      if (/^format:/i.test(line)) {
        const f = line.slice(7).split(',').map((x) => x.trim().toLowerCase());
        if (section.includes('styles')) styleFmt = f; else if (section.includes('events')) fmt = f;
        continue;
      }
      if (/^style:/i.test(line) && styleFmt) {
        const v = line.slice(6).split(',').map((x) => x.trim());
        const al = +v[styleFmt.indexOf('alignment')];
        // ASS: 7–9 oben (SSA: 5–7 oben)
        if (al >= 7 || (al >= 5 && al <= 7 && styleFmt.length < 23)) topStyles.add((v[styleFmt.indexOf('name')] || '').toLowerCase());
        continue;
      }
      if (!/^dialogue:/i.test(line)) continue;
      const f = fmt || ['layer', 'start', 'end', 'style', 'name', 'marginl', 'marginr', 'marginv', 'effect', 'text'];
      const body = line.slice(line.indexOf(':') + 1);
      const parts = body.split(',');
      const ti = f.indexOf('text');
      if (ti < 0 || parts.length < f.length) continue;
      const val = (k) => (parts[f.indexOf(k)] || '').trim();
      let raw = parts.slice(ti).join(',');
      const start = srtTime(val('start')); const end = srtTime(val('end'));
      if (!Number.isFinite(start) || !Number.isFinite(end)) continue;
      // Zeichnungen (\p1) und reine Effektzeilen überspringen
      if (/\{[^}]*\\p[1-9]/.test(raw)) continue;
      const top = /\{[^}]*\\an[789]/.test(raw) || /\{[^}]*\\a[567](?!\d)/.test(raw) || topStyles.has(val('style').toLowerCase());
      const italic = /^\{[^}]*\\i1/.test(raw);
      raw = raw.replace(/\{[^}]*\}/g, '').replace(/\\N/gi, '\n').replace(/\\h/g, ' ').trim();
      if (!raw) continue;
      const html = subHtml(raw);
      out.push({ start, end: Math.max(end, start + 0.05), text: raw, html: italic ? `<i>${html}</i>` : html, top, layer: +val('layer') || 0 });
    }
    // gleiche Zeile mehrfach (Karaoke-/Schatten-Ebenen) nur einmal
    const seen = new Set();
    return out.filter((c) => { const k = c.start + '|' + c.end + '|' + c.text; if (seen.has(k)) return false; seen.add(k); return true; });
  }

  /** Untertitel lesen (Format aus der Endung oder dem Inhalt), nach Startzeit sortiert */
  function parseSubtitles(text, format) {
    const t = String(text || '').replace(/^﻿/, '');
    const ass = format === 'ass' || format === 'ssa' || /^\s*\[Script Info\]/im.test(t) || /^Dialogue:/m.test(t);
    const cues = ass ? parseAss(t) : parseSrtVtt(t);
    return cues.sort((a, b) => a.start - b.start || a.end - b.end);
  }

  /** Alle Zeilen, die zum Zeitpunkt t sichtbar sind (sortierte Liste; Überlappungen erlaubt) */
  function activeCues(cues, t) {
    if (!cues || !cues.length) return [];
    // erste Zeile mit Start > t (binäre Suche), dann rückwärts die laufenden sammeln
    let lo = 0; let hi = cues.length;
    while (lo < hi) { const mid = (lo + hi) >> 1; if (cues[mid].start <= t) lo = mid + 1; else hi = mid; }
    const out = [];
    for (let i = lo - 1; i >= 0 && out.length < 6; i--) {
      if (cues[i].end >= t) out.unshift(cues[i]);
      else if (t - cues[i].start > 600) break; // lange Zeilen (bis 10 min) berücksichtigen
    }
    return out;
  }

  /** Untertitel-Versatz in Schritten: Zeile nach vorn/hinten bis zur nächsten Zeile verschieben (wie mpv „sub-step“) */
  function shiftToNeighbour(cues, t, dir) {
    if (!cues || !cues.length) return 0;
    const cur = activeCues(cues, t)[0];
    if (dir > 0) { const n = cues.find((c) => c.start > t + 0.01 && c !== cur); return n ? t - n.start : 0; }
    const p = [...cues].reverse().find((c) => c.start < (cur ? cur.start : t) - 0.01);
    return p ? t - p.start : 0;
  }

  // ------------------------------------------------------------------ Kapitel
  function chapterAt(chapters, t) {
    if (!chapters || !chapters.length) return -1;
    for (let i = chapters.length - 1; i >= 0; i--) if (t >= chapters[i].start - 0.05) return i;
    return -1;
  }
  const INTRO_RE = /\b(intro|opening|vorspann|recap|rückblick|previously|zuvor|cold open)\b|^op\d*$|^op\s|^prologue$/i;
  const CREDITS_RE = /\b(credits?|abspann|ending|outro|end ?roll|nachspann)\b|^ed\d*$|^ed\s/i;
  /** Kapitel zum Überspringen? 'intro' | 'credits' | null */
  /**
   * Countdown „Nächstes Video“: von wann bis wann er läuft (Sekunden). Mit Abspann-Kapitel im letzten Teil ab dessen
   * Beginn (n Sekunden, dann geht es weiter – der Rest des Abspanns wird übersprungen), sonst die letzten n Sekunden.
   * n ≤ 0 (aus) oder zu kurze Videos (unter 1 min bzw. 3·n): null.
   */
  function upNextWindow(dur, chapters, n) {
    if (!(n > 0) || !(dur > 0) || dur < Math.max(60, n * 3)) return null;
    const list = chapters || [];
    for (let i = list.length - 1; i >= 0; i--) {
      const c = list[i];
      if (skipKind(c.title) === 'credits' && c.start >= dur * 0.6 && c.start <= dur - n) {
        return { start: c.start, end: Math.min(dur, c.start + n), credits: true };
      }
    }
    return { start: dur - n, end: dur, credits: false };
  }

  function skipKind(title) {
    const t = String(title || '').trim();
    if (!t) return null;
    if (INTRO_RE.test(t)) return 'intro';
    if (CREDITS_RE.test(t)) return 'credits';
    return null;
  }

  // ------------------------------------------------------------------ Sprachen
  const LANG = {
    de: ['de', 'ger', 'deu', 'deutsch', 'german'], en: ['en', 'eng', 'englisch', 'english'], fr: ['fr', 'fre', 'fra', 'französisch', 'french', 'francais', 'français'],
    es: ['es', 'spa', 'spanisch', 'spanish', 'español'], it: ['it', 'ita', 'italienisch', 'italian'], ja: ['ja', 'jpn', 'japanisch', 'japanese'],
    nl: ['nl', 'dut', 'nld', 'niederländisch', 'dutch'], pl: ['pl', 'pol', 'polnisch', 'polish'], pt: ['pt', 'por', 'portugiesisch', 'portuguese'],
    ru: ['ru', 'rus', 'russisch', 'russian'], tr: ['tr', 'tur', 'türkisch', 'turkish'], zh: ['zh', 'chi', 'zho', 'chinesisch', 'chinese'],
    ko: ['ko', 'kor', 'koreanisch', 'korean'], ar: ['ar', 'ara', 'arabisch', 'arabic'], sv: ['sv', 'swe', 'schwedisch', 'swedish']
  };
  const LANG_NAME = { de: 'Deutsch', en: 'Englisch', fr: 'Französisch', es: 'Spanisch', it: 'Italienisch', ja: 'Japanisch', nl: 'Niederländisch', pl: 'Polnisch', pt: 'Portugiesisch', ru: 'Russisch', tr: 'Türkisch', zh: 'Chinesisch', ko: 'Koreanisch', ar: 'Arabisch', sv: 'Schwedisch' };
  /** „ger“, „Deutsch“, „de-DE“ -> „de“ (unbekannt: kleingeschrieben zurück) */
  function normLang(s) {
    const k = String(s || '').trim().toLowerCase().split(/[-_]/)[0];
    if (!k || k === 'und') return '';
    for (const [code, names] of Object.entries(LANG)) if (names.includes(k)) return code;
    return k;
  }
  function langName(s) { const c = normLang(s); return LANG_NAME[c] || (c ? c.toUpperCase() : ''); }
  /**
   * Beste Spur nach Sprachwunsch („de,en“). tracks = [{lang, forced, default}]. Erzwungene Untertitel nur, wenn
   * opts.forced. Ergebnis: Index oder -1.
   */
  function pickTrack(tracks, prefs, opts = {}) {
    const want = String(prefs || '').split(/[,;\s]+/).map(normLang).filter(Boolean);
    let best = -1; let bestScore = Infinity;
    (tracks || []).forEach((t, i) => {
      if (!opts.forced && t.forced) return;
      const r = want.indexOf(normLang(t.lang));
      const score = (r < 0 ? (opts.anyLang ? 100 : Infinity) : r * 10) - (t.default ? 1 : 0);
      if (score < bestScore) { bestScore = score; best = i; }
    });
    return Number.isFinite(bestScore) ? best : -1;
  }

  // ------------------------------------------------------------------ Equalizer
  const EQ_BANDS = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];
  const EQ_PRESETS = {
    flat: { label: 'Neutral', g: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0] },
    voice: { label: 'Sprache klarer', g: [-4, -3, -2, 0, 2, 4, 5, 4, 1, 0] },
    bass: { label: 'Mehr Bass', g: [6, 5, 4, 2, 0, 0, 0, 0, 0, 0] },
    cinema: { label: 'Kino', g: [4, 3, 1, 0, -1, 0, 1, 2, 3, 2] },
    music: { label: 'Musik', g: [3, 2, 1, 0, -1, -1, 0, 1, 2, 3] },
    treble: { label: 'Mehr Höhen', g: [0, 0, 0, 0, 0, 1, 2, 4, 5, 5] },
    laptop: { label: 'Kleine Lautsprecher', g: [-6, -4, -1, 2, 3, 3, 2, 1, 0, -1] }
  };
  function eqLabel(f) { return f >= 1000 ? (f / 1000) + 'k' : String(f); }
  /** Gespeicherte Bänder prüfen (10 Werte, −12…+12 dB) */
  function eqGains(v) { return EQ_BANDS.map((_, i) => clamp(Number((v || [])[i]) || 0, -12, 12)); }

  /**
   * „Lautstärke angleichen“: langsame Verstärkungsregelung auf einen Zielpegel. rmsDb = gemessener Pegel (dBFS),
   * Stille (< −55 dB) lässt die Verstärkung stehen. Ergebnis: neue Verstärkung (0,25…4 = −12…+12 dB).
   */
  function agcGain(gain, rmsDb, dt, target = -20) {
    if (!Number.isFinite(rmsDb) || rmsDb < -55) return gain;
    const want = clamp(Math.pow(10, (target - rmsDb) / 20), 0.25, 4);
    // lauter werden langsam (3 s), leiser schnell (0,4 s) – keine Pegelsprünge nach oben
    const tau = want < gain ? 0.4 : 3;
    const k = 1 - Math.exp(-Math.max(0, dt) / tau);
    return clamp(gain + (want - gain) * k, 0.25, 4);
  }

  // ------------------------------------------------------------------ Wiedergabeliste
  /**
   * Nächstes Video: dir +1/−1. Zufall: noch nicht gespieltes zufällig (rand()), Liste wiederholen: am Ende von vorn.
   * Ergebnis: Index oder −1.
   */
  function nextIndex(len, cur, opts = {}) {
    if (!len) return -1;
    const dir = opts.dir < 0 ? -1 : 1;
    if (opts.shuffle && dir > 0 && len > 1) {
      const played = new Set(opts.played || []);
      played.add(cur);
      let pool = [];
      for (let i = 0; i < len; i++) if (!played.has(i)) pool.push(i);
      if (!pool.length) {
        if (!opts.loop) return -1;
        pool = [];
        for (let i = 0; i < len; i++) if (i !== cur) pool.push(i);
      }
      return pool[Math.floor((opts.rand || Math.random)() * pool.length) % pool.length];
    }
    const n = cur + dir;
    if (n >= 0 && n < len) return n;
    if (opts.loop) return (n + len) % len;
    return -1;
  }

  // ------------------------------------------------------------------ Titel & Bibliothek
  /** Dateiname -> lesbarer Titel für die Untertitel-Suche („Film.Name.2019.1080p.BluRay.x264-GRP“ -> „Film Name 2019“) */
  function cleanTitle(name) {
    let s = String(name || '').replace(/\.[a-z0-9]{2,4}$/i, '');
    s = s.replace(/\[[^\]]*\]|\([^)]*(?:rip|1080|720|2160|x26|hevc|web)[^)]*\)/gi, ' ');
    s = s.replace(/[._]+/g, ' ');
    const cut = /\b(2160p|1080p|720p|480p|4k|uhd|hdr|blu-?ray|bdrip|brrip|web-?dl|webrip|hdtv|dvdrip|x26[45]|h\.?26[45]|hevc|xvid|aac|ac3|dts|remux|proper|repack|german|deutsch|dl|multi)\b/i.exec(s);
    if (cut && cut.index > 2) s = s.slice(0, cut.index);
    return s.replace(/-[a-z0-9]+$/i, (m) => (cut ? '' : m)).replace(/\s+/g, ' ').trim();
  }

  /**
   * „Weiterschauen“: angefangene, nicht fertige Videos aus dem Verlauf. positions[src] = Sekunden,
   * fileState[src].dur = Dauer, watched[src] = fertig gesehen.
   */
  function continueList(recent, positions, fileState, watched, max = 8) {
    const out = [];
    for (const r of recent || []) {
      const pos = (positions || {})[r.src];
      if (!(pos > 0) || (watched || {})[r.src]) continue;
      const dur = ((fileState || {})[r.src] || {}).dur || 0;
      out.push({ ...r, pos, dur, frac: dur > 0 ? clamp(pos / dur, 0, 1) : 0, left: dur > 0 ? Math.max(0, dur - pos) : 0 });
      if (out.length >= max) break;
    }
    return out;
  }

  /** Speicherbare Zustände je Datei begrenzen (älteste zuerst weg) */
  function pruneMap(map, max) {
    const keys = Object.keys(map || {});
    if (keys.length <= max) return map || {};
    const out = {};
    for (const k of keys.slice(keys.length - max)) out[k] = map[k];
    return out;
  }

  // ------------------------------------------------------------------ Mediathek
  const LIB_SORTS = { name: 'Name', new: 'Neueste zuerst', recent: 'Zuletzt gesehen', size: 'Größe', length: 'Länge' };
  const NEW_DAYS = 14;

  /** Suchtext tolerant vergleichen (Groß/Klein, Umlaute, Punkte/Unterstriche) */
  function libNorm(s) {
    return String(s || '').toLowerCase().replace(/ä/g, 'ae').replace(/ö/g, 'oe').replace(/ü/g, 'ue').replace(/ß/g, 'ss')
      .normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/[._\-\s()[\]]+/g, ' ').trim();
  }

  /** Lesbarer Ordnername relativ zum Mediathek-Ordner („Serien › Staffel 1“) */
  function libDirTitle(dir, root) {
    const gd = gdParse(root);
    if (gd) { const d = gdParse(dir); return dir === root || !d ? gd.name || 'Google Drive' : `${gd.name || 'Google Drive'} › ${d.name}`; }
    const nas = /^nas:\/\//i.test(root);
    const dec = (x) => { if (!nas) return x; try { return decodeURIComponent(x); } catch (_) { return x; } };
    const sep = /\\/.test(dir) && !nas ? '\\' : '/';
    const split = (x) => String(x).split(nas ? '/' : /[\\/]/).filter(Boolean);
    const rootName = dec(split(nas ? String(root).replace(/^nas:\/\/[^/]+/i, '') : root).pop() || String(root));
    if (dir === root) return rootName;
    const rel = split(String(dir).slice(String(root).length)).map(dec);
    return [rootName].concat(rel).join(' › ') || dec(dir.split(sep).pop());
  }

  /**
   * Ansicht der Mediathek: Filter (Suche, Ordner, nur ungesehen), Sortierung und Gruppen je Unterordner.
   * ctx: {positions, watched, fileState, meta, now}; Rückgabe {groups:[{dir,title,items}], count, total}
   */
  function libraryView(items, opts = {}, ctx = {}) {
    const q = libNorm(opts.q);
    const now = ctx.now || Date.now();
    const pos = ctx.positions || {};
    const watched = ctx.watched || {};
    const fs = ctx.fileState || {};
    const meta = ctx.meta || {};
    const opened = ctx.opened || {};
    const list = [];
    for (const it of items || []) {
      if (opts.folder && opts.folder !== 'all' && it.root !== opts.folder) continue;
      if (q && !q.split(' ').every((w) => libNorm(it.name + ' ' + it.dir).includes(w))) continue;
      const dur = (fs[it.path] || {}).dur || (meta[it.path] || {}).d || 0;
      const p = pos[it.path] || 0;
      const isWatched = !!watched[it.path];
      if (opts.unwatched && isWatched) continue;
      list.push({
        ...it, dur, pos: p, watched: isWatched,
        frac: dur > 0 && p > 0 && !isWatched ? clamp(p / dur, 0, 1) : 0,
        isNew: !isWatched && !(p > 0) && !opened[it.path] && now - it.mtime < NEW_DAYS * 86400000,
        lastSeen: typeof watched[it.path] === 'number' ? watched[it.path] : (opened[it.path] || 0)
      });
    }
    const byName = (a, b) => a.name.localeCompare(b.name, 'de', { numeric: true, sensitivity: 'base' });
    const sort = LIB_SORTS[opts.sort] ? opts.sort : 'name';
    const cmp = {
      name: byName,
      new: (a, b) => b.mtime - a.mtime || byName(a, b),
      recent: (a, b) => b.lastSeen - a.lastSeen || b.mtime - a.mtime,
      size: (a, b) => b.size - a.size || byName(a, b),
      length: (a, b) => b.dur - a.dur || byName(a, b)
    }[sort];
    list.sort(cmp);
    // Nach Name: je Unterordner gruppieren (Serien/Staffeln); sonst eine durchgehende Liste
    let groups;
    if (sort === 'name' && !q) {
      const m = new Map();
      for (const it of list) {
        if (!m.has(it.dir)) m.set(it.dir, { dir: it.dir, title: libDirTitle(it.dir, it.root), items: [] });
        m.get(it.dir).items.push(it);
      }
      groups = [...m.values()].sort((a, b) => a.title.localeCompare(b.title, 'de', { numeric: true, sensitivity: 'base' }));
    } else groups = list.length ? [{ dir: '', title: '', items: list }] : [];
    return { groups, count: list.length, total: (items || []).length };
  }

  /** Videos desselben Ordners in natürlicher Reihenfolge (Wiedergabeliste beim Klick auf eine Karte) */
  function libFolderList(items, file) {
    const it = (items || []).find((x) => x.path === file);
    if (!it) return { list: [file], index: 0 };
    const list = items.filter((x) => x.dir === it.dir).sort((a, b) => a.name.localeCompare(b.name, 'de', { numeric: true, sensitivity: 'base' })).map((x) => x.path);
    return { list, index: list.indexOf(file) };
  }

  // ------------------------------------------------------------------ Medienserver im Heimnetz (DLNA)
  const DLNA_EXT = {
    'video/mp4': 'mp4', 'video/x-m4v': 'm4v', 'video/quicktime': 'mov', 'video/webm': 'webm', 'video/x-matroska': 'mkv', 'video/x-mkv': 'mkv',
    'video/matroska': 'mkv', 'video/avi': 'avi', 'video/x-msvideo': 'avi', 'video/msvideo': 'avi', 'video/divx': 'avi', 'video/x-ms-wmv': 'wmv',
    'video/x-ms-asf': 'asf', 'video/x-flv': 'flv', 'video/mpeg': 'mpg', 'video/mp2t': 'ts', 'video/vnd.dlna.mpeg-tts': 'ts', 'video/3gpp': '3gp',
    'video/ogg': 'ogv', 'audio/mpeg': 'mp3', 'audio/mp3': 'mp3', 'audio/mp4': 'm4a', 'audio/x-m4a': 'm4a', 'audio/aac': 'aac', 'audio/flac': 'flac',
    'audio/x-flac': 'flac', 'audio/ogg': 'ogg', 'audio/wav': 'wav', 'audio/x-wav': 'wav', 'audio/l16': 'wav', 'audio/x-ms-wma': 'wma'
  };
  /** Dateiname mit passender Endung für die Abspiel-Entscheidung (Server-Adressen haben oft keine) */
  function dlnaNameFor(mime, url) {
    const m = String(mime || '').toLowerCase().split(';')[0].trim();
    if (DLNA_EXT[m]) return 'medienserver.' + DLNA_EXT[m];
    const e = (/\.([a-z0-9]{2,5})(?:[?#]|$)/i.exec(String(url || '')) || [])[1];
    return e ? 'medienserver.' + e.toLowerCase() : 'medienserver';
  }
  const DLNA_SORTS = { server: 'Wie auf dem Server', name: 'Name', date: 'Neueste zuerst', length: 'Länge' };
  /** Ordnerinhalt filtern (alle Wörter, Umlaute egal), sortieren und mit Fortschritt/Gesehen versehen */
  function dlnaView(listing, opts = {}, ctx = {}) {
    const words = fold(opts.q).split(/\s+/).filter(Boolean);
    const match = (t) => { const f = fold(t); return words.every((w) => f.includes(w)); };
    const nat = (a, b) => a.title.localeCompare(b.title, 'de', { numeric: true, sensitivity: 'base' });
    const folders = ((listing && listing.containers) || []).filter((c) => match(c.title));
    const items = ((listing && listing.items) || []).filter((i) => match(i.title)).map((i) => {
      const pos = (ctx.positions || {})[i.url] || 0;
      const watched = !!(ctx.watched || {})[i.url];
      return { ...i, pos, watched, frac: !watched && i.duration > 0 && pos > 0 ? Math.min(1, pos / i.duration) : 0 };
    });
    const sort = DLNA_SORTS[opts.sort] ? opts.sort : 'server';
    if (sort === 'name') { folders.sort(nat); items.sort(nat); }
    else if (sort === 'date') items.sort((a, b) => String(b.date || '').localeCompare(String(a.date || '')) || nat(a, b));
    else if (sort === 'length') items.sort((a, b) => (b.duration || 0) - (a.duration || 0) || nat(a, b));
    const total = ((listing && listing.containers) || []).length + ((listing && listing.items) || []).length;
    return { folders, items, total, count: folders.length + items.length };
  }
  /** „192.168.178.1:49000“ aus der Beschreibungs-Adresse */
  function dlnaHost(location) { try { return new URL(location).host; } catch (_) { return ''; } }

  // ------------------------------------------------------------------ NAS (UGREEN & Co.)
  const NAS_SORTS = { name: 'Name', date: 'Neueste zuerst', size: 'Größe' };
  /** Ordnerinhalt eines NAS filtern/sortieren, mit Fortschritt/Gesehen (Schlüssel = nas://…) */
  function nasView(listing, opts = {}, ctx = {}) {
    const words = fold(opts.q).split(/\s+/).filter(Boolean);
    const match = (t) => { const f = fold(t); return words.every((w) => f.includes(w)); };
    const nat = (a, b) => a.name.localeCompare(b.name, 'de', { numeric: true, sensitivity: 'base' });
    const sort = NAS_SORTS[opts.sort] ? opts.sort : 'name';
    const folders = ((listing && listing.folders) || []).filter((f) => match(f.name));
    const all = ((listing && listing.files) || []).filter((f) => f.kind === 'video' || f.kind === 'audio');
    const items = all.filter((f) => match(f.name)).map((f) => {
      const pos = (ctx.positions || {})[f.src] || 0;
      const watched = !!(ctx.watched || {})[f.src];
      const dur = ((ctx.meta || {})[f.src] || {}).d || 0;
      return { ...f, title: f.name.replace(/\.[^.]+$/, ''), pos, watched, dur, frac: !watched && pos > 0 && dur > 0 ? Math.min(1, pos / dur) : 0 };
    });
    folders.sort(sort === 'date' ? (a, b) => (b.mtime || 0) - (a.mtime || 0) || nat(a, b) : nat);
    if (sort === 'date') items.sort((a, b) => (b.mtime || 0) - (a.mtime || 0) || nat(a, b));
    else if (sort === 'size') items.sort((a, b) => (b.size || 0) - (a.size || 0) || nat(a, b));
    else items.sort(nat);
    const subs = ((listing && listing.files) || []).filter((f) => f.kind === 'sub').length;
    return { folders, items, subs, total: ((listing && listing.folders) || []).length + all.length, count: folders.length + items.length };
  }
  /** nas://id/Freigabe/Ordner/Datei.mkv → {id, segs} (Namen dekodiert) */
  function nasParse(src) {
    const m = /^nas:\/\/([^/]+)\/?(.*)$/i.exec(String(src || ''));
    if (!m) return null;
    const dec = (x) => { try { return decodeURIComponent(x); } catch (_) { return x; } };
    return { id: dec(m[1]), segs: m[2] ? m[2].split('/').filter(Boolean).map(dec) : [] };
  }
  /** Gegenstück zu nasParse – kodiert nur, was in einem Pfadsegment stören würde (wie im Hauptprozess) */
  function nasSrc(id, segs) {
    const enc = (s) => String(s).replace(/[%/?#\\\x00-\x1f]/g, (c) => encodeURIComponent(c));
    return `nas://${enc(id)}/${(segs || []).map(enc).join('/')}`;
  }
  /** Anzeigename einer nas://-Quelle (letzter Teil, ohne Endung) */
  function nasTitle(src) { const p = nasParse(src); return p && p.segs.length ? p.segs[p.segs.length - 1].replace(/\.[^.]+$/, '') : ''; }
  /** gdrive://konto/ID~Schlüssel/Name → {acct, id, rk, name} */
  function gdParse(src) {
    const m = /^gdrive:\/\/([^/]+)\/([^/]+)\/?(.*)$/i.exec(String(src || ''));
    if (!m) return null;
    const dec = (x) => { try { return decodeURIComponent(x); } catch (_) { return x; } };
    const [id, rk = ''] = dec(m[2]).split('~');
    return { acct: dec(m[1]), id, rk, name: dec(m[3].replace(/\/+$/, '')) };
  }
  function gdSrc(acct, id, rk, name) {
    const enc = (s) => String(s).replace(/[%/?#\\\x00-\x1f]/g, (c) => encodeURIComponent(c));
    return `gdrive://${enc(acct)}/${id}${rk ? '~' + rk : ''}/${enc(name || '')}`;
  }
  /** Anzeigename einer gdrive://-Quelle (ohne Endung) */
  function gdTitle(src) { const p = gdParse(src); return p ? p.name.replace(/\.[^.]+$/, '') : ''; }
  /** Untertitel unter einem Gerät: „SMB · 192.168.1.20 · DXP4800 Plus“ */
  function nasDeviceMeta(d) {
    if (!d) return '';
    const where = d.proto === 'webdav' ? (() => { try { return new URL(d.url).host; } catch (_) { return d.host || ''; } })() : d.host + (d.port && d.port !== 445 ? ':' + d.port : '');
    return [d.proto === 'webdav' ? (/^https:/i.test(d.url || '') ? 'WebDAV (HTTPS)' : 'WebDAV') : 'SMB', where, d.model || '', d.guest ? 'Gast' : d.user || ''].filter(Boolean).join(' · ');
  }

  // ------------------------------------------------------------------ Einstellungen durchsuchen
  /** [Kategorie, Titel, Suchbegriffe] – Kategorien siehe SETTINGS_CATS */
  const SETTINGS_CATS = [
    ['playback', 'Wiedergabe', 'play'], ['subs', 'Untertitel', 'subs'], ['audio', 'Ton & Equalizer', 'eq'], ['picture', 'Bild & Zoom', 'image'],
    ['framegen', 'Frame-Generierung', 'motion'], ['upscaler', 'Upscaler', 'hd'], ['enhance', 'Video verbessern', 'sparkle'],
    ['controls', 'Bedienung & Tasten', 'keyboard'], ['appearance', 'Darstellung', 'palette'], ['network', 'Netzwerk (FluxLink)', 'wifi'], ['vpn', 'VPN', 'shield'],
    ['stream', 'Übertragung', 'cast'], ['about', 'Über FluxPlayer', 'info']
  ];
  const SETTINGS_INDEX = [
    ['playback', 'Springen', 'sprungweite pfeiltasten vor zurück sekunden seek'], ['playback', 'Tempo beim Öffnen', 'geschwindigkeit standard speed'],
    ['playback', 'Wiedergabe fortsetzen', 'resume weiterschauen position merken'], ['playback', 'Nächstes Video automatisch', 'autoplay ordner liste countdown nächste folge serie'],
    ['playback', 'Wiederholen', 'loop schleife repeat'], ['playback', 'Zufällige Reihenfolge', 'shuffle mischen'], ['playback', 'Intro überspringen', 'kapitel vorspann skip'],
    ['playback', 'Verlauf', 'zuletzt geöffnet history privat löschen'], ['playback', 'Weiterschauen abgleichen', 'sync handy pc gekoppelt fluxlink fortsetzen synchronisieren'], ['playback', 'Je Video merken', 'tonspur untertitel versatz pro datei'],
    ['playback', 'Schnappschuss', 'screenshot bild speichern png jpeg'], ['playback', 'Formate (Kompatibilitätsmodus)', 'ffmpeg avi wmv mkv hevc dts ac3 codec format abspielen'],
    ['subs', 'Untertitel automatisch laden', 'srt ass neben dem video ordner subs'], ['subs', 'Bevorzugte Sprachen', 'deutsch englisch sprache tonspur'],
    ['subs', 'Größe', 'schriftgröße untertitel'], ['subs', 'Farbe', 'untertitel farbe gelb'], ['subs', 'Kontur/Schatten', 'outline'],
    ['subs', 'Untertitel-Hintergrund', 'box kasten'], ['subs', 'Abstand vom unteren Rand', 'position höhe'], ['subs', 'Untertitel-Versatz', 'sync verzögerung delay'],
    ['subs', 'Zweiter Untertitel', 'zwei sprachen dual'],
    ['audio', 'Lautstärke', 'maximal 200 boost verstärkung'], ['audio', 'Equalizer', 'eq bass höhen klang'], ['audio', 'Nachtmodus', 'dynamik leise laut kompressor'],
    ['audio', 'Lautstärke angleichen', 'normalisieren normalize pegel'], ['audio', 'Dialog verstärken', 'stimmen sprache dialog boost leise dialoge verständlich'], ['audio', 'Ton-Versatz', 'audio delay lippensynchron bluetooth kopfhörer verzögerung'], ['audio', 'Ton automatisch angleichen', 'frame generierung verzögerung sync'],
    ['picture', 'Zoom', 'vergrößern'], ['picture', 'Seitenverhältnis', '16:9 4:3 21:9 strecken füllen aspect'], ['picture', 'Bildeinstellungen', 'helligkeit kontrast sättigung gamma'],
    ['framegen', 'Modus', 'frame generierung interpolation flüssig 60 fps'], ['framegen', 'Qualität der Bewegungsschätzung', 'qualität ultra'], ['framegen', 'Artefakt-Schutz', 'geisterbilder ghosting'],
    ['framegen', 'Zeilensprung entfernen', 'deinterlace interlaced'], ['framegen', 'Ziel-Bildrate', 'fps hz monitor'], ['framegen', 'Downscaler – Ressourcen sparen', 'render auflösung leistung'],
    ['framegen', 'Statistik einblenden', 'stats fps'],
    ['upscaler', 'NVIDIA RTX Video', 'rtx vsr super resolution treiber nvidia'], ['upscaler', 'Upscaler', 'hochrechnen schärfer anime4k ki'], ['upscaler', 'Schärfe', 'sharpness'],
    ['upscaler', 'Hochrechnen auf', 'faktor'], ['upscaler', 'Weitere Upscaler herunterladen', 'katalog ravu nnedi3 fsrcnnx artcnn'],
    ['enhance', 'Video verbessern', 'real-esrgan real-cugan vorberechnen ki youtube link'],
    ['controls', 'Mausrad', 'scrollen lautstärke zoom spulen wheel'], ['controls', 'Gedrückt halten', 'schneller 2x vorspulen hold'], ['controls', 'Rechtsklick', 'kontextmenü'],
    ['controls', 'Tastenkürzel', 'shortcuts tastatur hotkeys'], ['controls', 'Steuerleiste ausblenden nach', 'automatisch verstecken'],
    ['appearance', 'Design', 'dunkel hell amoled theme farbe'], ['appearance', 'Akzentfarbe', 'farbe'], ['appearance', 'Ecken', 'rundung radius'],
    ['appearance', 'Größe der Bedienelemente', 'skalierung ui groß'], ['appearance', 'Schrift', 'font'], ['appearance', 'Steuerleiste', 'kompakt groß'],
    ['network', 'FluxLink', 'handy android wlan koppeln netzwerk'], ['network', 'Freigegebene Ordner', 'teilen bibliothek'], ['network', 'Windows-Firewall', 'freigabe blockiert'],
    ['vpn', 'VPN-Status', 'vpn wireguard tailscale nordvpn verbunden sicher'], ['vpn', 'Web-Videos nur mit VPN', 'vpn sperre internet webseiten schutz killswitch'],
    ['stream', 'Übertragung', 'spiegeln bitrate puffer live'], ['about', 'Version', 'über info lizenz']
  ];
  const fold = (s) => String(s || '').toLowerCase().replace(/ä/g, 'ae').replace(/ö/g, 'oe').replace(/ü/g, 'ue').replace(/ß/g, 'ss');
  /** Treffer für die Einstellungs-Suche: alle Wörter müssen vorkommen; Titel-Treffer zuerst */
  function searchSettings(query, max = 12) {
    const words = fold(query).split(/\s+/).filter(Boolean);
    if (!words.length) return [];
    const hits = [];
    for (const [cat, title, kw] of SETTINGS_INDEX) {
      const t = fold(title); const all = t + ' ' + fold(kw) + ' ' + fold((SETTINGS_CATS.find((c) => c[0] === cat) || [])[1]);
      if (!words.every((w) => all.includes(w))) continue;
      const score = words.reduce((s, w) => s + (t.startsWith(w) ? 0 : t.includes(w) ? 1 : 3), 0);
      hits.push({ cat, title, score });
    }
    return hits.sort((a, b) => a.score - b.score).slice(0, max);
  }

  // ------------------------------------------------------------------ Tastenkürzel
  const SHORTCUTS = [
    ['Wiedergabe', 'Leertaste / K', 'Abspielen / Pause'], ['Wiedergabe', '← / →', 'Springen (Umschalt: großer Sprung)'], ['Wiedergabe', 'Strg + ← / →', 'Vorheriges / nächstes Kapitel'],
    ['Wiedergabe', ', / .', 'Ein Bild zurück / vor (pausiert)'], ['Wiedergabe', 'Pos1 / Ende', 'Anfang / Ende'], ['Wiedergabe', '0 – 9', 'Zu 0 % … 90 % springen'],
    ['Wiedergabe', 'Strg + G', 'Gehe zu Zeit'], ['Wiedergabe', 'L', 'A-B-Wiederholung setzen / löschen'],
    ['Wiedergabe', 'B / Umschalt + B', 'Lesezeichen setzen / Liste'],
    ['Wiedergabe', 'Strg + B, Strg + Umschalt + B', 'Nächstes / vorheriges Lesezeichen'], ['Wiedergabe', '+ / −', 'Schneller / langsamer'],
    ['Wiedergabe', 'Backspace', 'Normale Geschwindigkeit'], ['Wiedergabe', 'Maustaste halten', 'Solange gedrückt schneller (2×)'], ['Wiedergabe', 'N / P, Bild ab / auf', 'Nächstes / vorheriges Video'],
    ['Ton & Untertitel', '↑ / ↓, Mausrad', 'Lautstärke'], ['Ton & Untertitel', 'M', 'Ton aus / an'], ['Ton & Untertitel', 'A', 'Nächste Tonspur'],
    ['Ton & Untertitel', 'V', 'Untertitel wechseln / aus'], ['Ton & Untertitel', 'Y / X', 'Untertitel 100 ms früher / später'],
    ['Bild', 'F, Enter, Doppelklick', 'Vollbild'], ['Bild', 'Strg + Mausrad', 'Zoom an der Mausposition'], ['Bild', 'Z', 'Zoom zurücksetzen'],
    ['Bild', 'G', 'Frame-Generierung umschalten'], ['Bild', 'U', 'Upscaler an / aus'], ['Bild', 'S', 'Schnappschuss (Strg + C: in die Zwischenablage)'],
    ['Bild', 'I', 'Statistik'],
    ['Fenster', 'Strg + O', 'Datei öffnen'], ['Fenster', 'Strg + L', 'Wiedergabeliste'], ['Fenster', 'Strg + ,', 'Einstellungen'],
    ['Fenster', 'Strg + M', 'Mini-Player'], ['Fenster', 'Strg + T', 'Immer im Vordergrund'], ['Fenster', 'Rechtsklick', 'Schnellmenü'],
    ['Fenster', '? / F1', 'Diese Übersicht'], ['Fenster', 'Esc', 'Menü schließen / Vollbild verlassen']
  ];

  // ------------------------------------------------------------------ „Web-Videos nur mit VPN“
  /** Adresse im eigenen Netz (Heimnetz, Mesh-VPN, eigenes Gerät)? */
  function isPrivateHost(host) {
    const h = String(host || '').toLowerCase().replace(/^\[|\]$/g, '').replace(/\.$/, '');
    if (!h) return true;
    const p = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(h);
    if (p) {
      const [a, b] = [Number(p[1]), Number(p[2])];
      return a === 10 || a === 127 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168) || (a === 169 && b === 254) ||
        (a === 100 && (b & 0xc0) === 64) || a === 0;
    }
    if (h.includes(':')) return h === '::1' || /^f[cd][0-9a-f]{2}:/.test(h) || /^fe[89ab][0-9a-f]:/.test(h) || /^::ffff:(10|127|192\.168)\./.test(h);
    if (!h.includes('.')) return true; // „nas“, „localhost“, Rechnername
    return /\.(local|lan|home|internal|intranet|localdomain|fritz\.box|box|nord|ts\.net|home\.arpa)$/.test(h);
  }
  /**
   * Kommt die Quelle aus dem Internet (Webseite, Stream-Link)? Lokale Dateien, NAS, DLNA und Adressen im
   * Heimnetz/Mesh-VPN zählen nicht dazu – die sollen auch ohne VPN laufen.
   */
  function isWebSource(src, kind) {
    if (kind && kind !== 'url') return false;
    const s = String(src || '').trim();
    const m = /^([a-z][a-z0-9+.-]*):\/\/([^/?#]*)/i.exec(s);
    if (!m) return false;
    const scheme = m[1].toLowerCase();
    if (!['http', 'https', 'rtmp', 'rtmps', 'rtsp', 'rtsps', 'mms', 'mmsh', 'srt', 'ftp', 'hls', 'udp', 'rtp', 'ytdl'].includes(scheme)) return false;
    if (scheme === 'udp' || scheme === 'rtp') return false; // Multicast im Heimnetz (z. B. IPTV vom Router)
    const host = m[2].replace(/^[^@]*@/, '').replace(/:\d+$/, '').replace(/^\[(.*)\]$/, '$1');
    return !isPrivateHost(host);
  }

  // ------------------------------------------------------------------ Qualitätsstufen (HLS)
  /** „2160p (4K)“, „1080p60“, „720p“ */
  function qualityLabel(height, fps) {
    const p = height + 'p' + (fps > 32 ? Math.round(fps) : '');
    return height >= 2000 ? p + ' (4K)' : height >= 1400 ? p + ' (2K)' : p;
  }
  /** Kurz für den Knopf: „4K“, „1080p“ */
  function qualityShort(height) { return height >= 2000 ? '4K' : height + 'p'; }
  function fmtBitrate(b) { return !(b > 0) ? '' : b >= 1e6 ? (b / 1e6).toFixed(1).replace('.', ',') + ' Mbit/s' : Math.round(b / 1000) + ' kbit/s'; }
  /**
   * Wählbare Stufen eines Streams (hls.js-Levels): je Höhe die mit der höchsten Bitrate, absteigend.
   * Weniger als zwei verschiedene Höhen -> [] (dann kein Knopf). index = Index in levels.
   */
  function qualityLevels(levels) {
    const best = new Map();
    (levels || []).forEach((l, index) => {
      if (!l) return;
      const res = l.attrs && /x(\d+)$/.exec(String(l.attrs.RESOLUTION || ''));
      const height = l.height || (res ? +res[1] : 0);
      if (!(height > 0)) return;
      const bitrate = l.bitrate || 0;
      const fps = l.frameRate || (l.attrs && +l.attrs['FRAME-RATE']) || 0;
      const b = best.get(height);
      if (!b || bitrate > b.bitrate) best.set(height, { index, height, bitrate, fps });
    });
    const out = [...best.values()].sort((a, b) => b.height - a.height);
    return out.length >= 2 ? out.map((x) => ({ ...x, label: qualityLabel(x.height, x.fps), detail: fmtBitrate(x.bitrate) })) : [];
  }

  const api = {
    isPrivateHost, isWebSource, qualityLevels, qualityLabel, qualityShort,
    fmtClock, parseClock, subHtml, balanceTags, parseSubtitles, activeCues, shiftToNeighbour, chapterAt, skipKind, upNextWindow,
    normLang, langName, pickTrack, EQ_BANDS, EQ_PRESETS, eqLabel, eqGains, agcGain, nextIndex, cleanTitle, continueList, pruneMap,
    LIB_SORTS, libNorm, libDirTitle, libraryView, libFolderList, dlnaNameFor, DLNA_SORTS, dlnaView, dlnaHost, NAS_SORTS, nasView, nasParse, nasSrc, nasTitle, nasDeviceMeta, gdParse, gdSrc, gdTitle,
    SETTINGS_CATS, SETTINGS_INDEX, searchSettings, SHORTCUTS
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.PlayerFeatures = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
