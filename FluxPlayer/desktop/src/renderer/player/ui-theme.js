// Darstellung (Designs, Akzentfarben) und Eingabe eigener Werte – gleiche Regeln wie ui/theme/ThemeSpec.kt (Android).
(function (root) {
  'use strict';

  /** Grund-Designs: Hintergründe, Flächen, Linien, Text. */
  const BASES = {
    dark: { label: 'Dunkel', light: false, bg: '#0e0f12', surface: '#17181c', surface2: '#22242a', surface3: '#2a2d34', line: '#34363e', text: '#ececef', muted: '#a9acb5' },
    amoled: { label: 'AMOLED-Schwarz', light: false, bg: '#000000', surface: '#0a0a0c', surface2: '#141417', surface3: '#1c1c20', line: '#26262c', text: '#ececef', muted: '#9a9aa3' },
    midnight: { label: 'Mitternachtsblau', light: false, bg: '#0b1020', surface: '#111830', surface2: '#1a2240', surface3: '#222b4d', line: '#2c3760', text: '#e8ecf8', muted: '#a3acc8' },
    graphite: { label: 'Graphit', light: false, bg: '#1c1d21', surface: '#25272c', surface2: '#2f3238', surface3: '#383b42', line: '#454952', text: '#f0f0f2', muted: '#b3b6bd' },
    light: { label: 'Hell', light: true, bg: '#f4f4f6', surface: '#ffffff', surface2: '#ececf0', surface3: '#e2e2e8', line: '#d0d0d8', text: '#18181c', muted: '#5c5f68' }
  };

  /** Akzentfarben zur Auswahl (Standard: Orange wie bisher). */
  const ACCENTS = [
    ['Orange', '#ff7a3d'], ['Rot', '#ff5252'], ['Pink', '#ff5fa2'], ['Violett', '#9b6dff'], ['Indigo', '#6f7cff'],
    ['Blau', '#4d8dff'], ['Türkis', '#3dd9c1'], ['Grün', '#3ccf73'], ['Gelb', '#ffc53d'], ['Silber', '#c8ccd4']
  ];
  const DEFAULT_ACCENT = '#ff7a3d';

  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));

  /** '#abc', 'abc', '#AABBCC' -> '#aabbcc'; sonst null. */
  function normalizeHex(input) {
    if (typeof input !== 'string') return null;
    let s = input.trim().replace(/^#/, '').toLowerCase();
    if (/^[0-9a-f]{3}$/.test(s)) s = s.split('').map((c) => c + c).join('');
    return /^[0-9a-f]{6}$/.test(s) ? '#' + s : null;
  }

  function hexToRgb(hex) {
    const h = normalizeHex(hex) || '#000000';
    return [parseInt(h.slice(1, 3), 16), parseInt(h.slice(3, 5), 16), parseInt(h.slice(5, 7), 16)];
  }

  function rgbToHex(rgb) {
    return '#' + rgb.map((v) => clamp(Math.round(v), 0, 255).toString(16).padStart(2, '0')).join('');
  }

  /** Mischung a -> b (t = 0..1). */
  function mix(a, b, t) {
    const x = hexToRgb(a);
    const y = hexToRgb(b);
    return rgbToHex(x.map((v, i) => v + (y[i] - v) * t));
  }

  /** Relative Leuchtdichte (WCAG). */
  function luminance(hex) {
    const c = hexToRgb(hex).map((v) => {
      const s = v / 255;
      return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    });
    return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
  }

  function contrast(a, b) {
    const la = luminance(a);
    const lb = luminance(b);
    return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
  }

  /** Farbton/Sättigung/Helligkeit (h 0..360, s/v 0..1) -> Hex. */
  function hsvToHex(h, s, v) {
    const hh = (((h % 360) + 360) % 360) / 60;
    const c = v * s;
    const x = c * (1 - Math.abs((hh % 2) - 1));
    const m = v - c;
    const [r, g, b] = hh < 1 ? [c, x, 0] : hh < 2 ? [x, c, 0] : hh < 3 ? [0, c, x] : hh < 4 ? [0, x, c] : hh < 5 ? [x, 0, c] : [c, 0, x];
    return rgbToHex([(r + m) * 255, (g + m) * 255, (b + m) * 255]);
  }

  /**
   * Vollständige Farbpalette aus Grund-Design und Akzentfarbe. Abgeleitet: gedämpfter Akzent (Container),
   * Text auf Akzent (schwarz/weiß nach Helligkeit), Akzent als Textfarbe (bei hellem Design ausreichend dunkel).
   */
  function palette(baseName, accentHex) {
    const base = BASES[baseName] || BASES.dark;
    const accent = normalizeHex(accentHex) || DEFAULT_ACCENT;
    let accentText = accent;
    for (let i = 0; i < 8 && contrast(accentText, base.surface) < 3; i++) accentText = mix(accentText, base.light ? '#000000' : '#ffffff', 0.15);
    return {
      base: BASES[baseName] ? baseName : 'dark',
      light: base.light,
      bg: base.bg, surface: base.surface, surface2: base.surface2, surface3: base.surface3, line: base.line, text: base.text, muted: base.muted,
      accent,
      accentDim: base.light ? mix(accent, '#ffffff', 0.72) : mix(accent, base.bg, 0.55),
      onAccent: contrast(accent, '#141414') >= contrast(accent, '#ffffff') ? '#141414' : '#ffffff',
      accentText,
      error: base.light ? '#c62828' : '#ff6b6b'
    };
  }

  /** Zahl aus Eingabe (deutsches Komma erlaubt, Einheit/×/% am Ende wird ignoriert); null = ungültig. */
  function parseNumber(text) {
    if (typeof text === 'number') return Number.isFinite(text) ? text : null;
    if (typeof text !== 'string') return null;
    const s = text.trim().replace(/\s+/g, '').replace(/(×|x|%|fps|hz|s|ms|dp|px)$/i, '').replace(',', '.');
    if (!/^[-+]?(\d+(\.\d*)?|\.\d+)$/.test(s)) return null;
    const v = Number(s);
    return Number.isFinite(v) ? v : null;
  }

  /** Seitenverhältnis: '16:9', '2,39:1', '2.39', '1.85' -> Zahl (0,2..5); null = ungültig. */
  function parseRatio(text) {
    if (typeof text !== 'string') return null;
    const s = text.trim().replace(/\s+/g, '');
    const m = /^([0-9]+(?:[.,][0-9]+)?)[:/x×]([0-9]+(?:[.,][0-9]+)?)$/i.exec(s);
    let v;
    if (m) {
      const a = Number(m[1].replace(',', '.'));
      const b = Number(m[2].replace(',', '.'));
      if (!(b > 0)) return null;
      v = a / b;
    } else {
      v = parseNumber(s);
    }
    return v !== null && v >= 0.2 && v <= 5 ? v : null;
  }

  /** Eigener Wert: Zahl prüfen, auf [min, max] begrenzen und auf step runden; null = ungültig. */
  function customValue(text, min, max, step) {
    const v = parseNumber(text);
    if (v === null) return null;
    const c = clamp(v, min, max);
    if (!step) return c;
    const r = Math.round(c / step) * step;
    return Number(r.toFixed(6));
  }

  const api = { BASES, ACCENTS, DEFAULT_ACCENT, normalizeHex, hexToRgb, rgbToHex, mix, luminance, contrast, hsvToHex, palette, parseNumber, parseRatio, customValue };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.UiTheme = api;
})(typeof self !== 'undefined' ? self : this);
