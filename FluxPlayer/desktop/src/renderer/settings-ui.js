'use strict';
/* global UiTheme, PlayerFeatures, ic, flux, rememberFile, S, setS, V, D, zoom, clampPan, updateRect, setSpeed, speedLabel, renderPanel, panelState, esc, chip, sw, feedback, resetZoom, dirtyFrame */
// Darstellung (Designs, Farben, Größen) und eigene Werte für alle Einstellungen, die Zahlen sind.

const UT = UiTheme;

/** Einstellungen mit frei wählbarem Wert: Grenzen, Schritt, Einheit; get/set, wenn der Wert nicht direkt in S steht. */
const CUSTOM_VALUES = {
  speed: { title: 'Geschwindigkeit', min: 0.0625, max: 16, step: 0.01, unit: '×', get: () => V.playbackRate || 1, set: (v) => setSpeed(v) },
  defaultSpeed: { title: 'Tempo beim Öffnen', min: 0.0625, max: 16, step: 0.01, unit: '×' },
  upscaleFactor: { title: 'Hochrechnen auf', min: 1.1, max: 8, step: 0.05, unit: '×' },
  fpsCap: { title: 'Ziel-Bildrate', min: 10, max: 500, step: 1, unit: 'fps' },
  renderScale: { title: 'Render-Auflösung', min: 25, max: 100, step: 1, unit: '%' },
  seekStep: { title: 'Sprungweite', min: 1, max: 600, step: 1, unit: 's' },
  seekBig: { title: 'Großer Sprung (Umschalt)', min: 2, max: 3600, step: 1, unit: 's' },
  nextCountdown: { title: 'Countdown bis zum nächsten Video', min: 0, max: 120, step: 1, unit: 's' },
  zoom: {
    title: 'Zoom', min: 25, max: 1000, step: 1, unit: '%', get: () => Math.round(zoom.s * 100),
    set: (v) => { zoom.s = v / 100; if (zoom.s <= 1) { zoom.x = 0; zoom.y = 0; } clampPan(); updateRect(); }
  },
  sharpness: { title: 'Schärfe', min: 0, max: 100, step: 1, unit: '%', get: () => Math.round((S.sharpness || 0) * 100), set: (v) => setS({ sharpness: v / 100 }) },
  aspectCustom: { title: 'Seitenverhältnis', ratio: true, set: (v) => { setS({ aspect: 'CUSTOM', aspectCustom: v }); resetZoom(); } },
  shareBanner: { title: 'Hinweis-Leiste beim Teilen zeigen für', min: 1, max: 600, step: 1, unit: 's', get: () => S.shareBannerSec ?? 5, set: (v) => setS({ shareBannerSec: Math.round(v) }) },
  controlsHide: { title: 'Steuerleiste ausblenden nach', min: 0.5, max: 60, step: 0.5, unit: 's', get: () => (S.controlsHideMs || 2600) / 1000, set: (v) => setS({ controlsHideMs: Math.round(v * 1000) }) },
  // je Ausgabegerät gemerkt (Bluetooth-Kopfhörer brauchen meist „Ton früher“); ohne erkanntes Gerät allgemein
  audioDelayMs: {
    title: 'Ton-Versatz', min: -1000, max: 1000, step: 10, unit: 'ms',
    get: () => (typeof currentAudioDelay === 'function' ? currentAudioDelay() : S.audioDelayMs || 0),
    set: (v) => {
      const key = typeof audioOut !== 'undefined' ? audioOut.key : '';
      if (key) setS({ audioDelays: AudioFx.withDelay(S.audioDelays, key, v) }); else setS({ audioDelayMs: AudioFx.clampDelay(v) });
    }
  },
  subDelayMs: { title: 'Untertitel-Versatz', min: -60000, max: 60000, step: 50, unit: 'ms', set: (v) => { setS({ subDelayMs: Math.round(v) }); if (typeof rememberFile === 'function') rememberFile({ subDelayMs: Math.round(v) }); } },
  sub2Size: { title: 'Zweiter Untertitel', min: 40, max: 200, step: 5, unit: '%' },
  holdSpeed: { title: 'Tempo beim Gedrückthalten', min: 0, max: 16, step: 0.05, unit: '×' },
  subSize: { title: 'Untertitel-Größe', min: 40, max: 300, step: 5, unit: '%' },
  subPosition: { title: 'Abstand vom unteren Rand', min: 0, max: 70, step: 1, unit: '%' },
  subBgOpacity: { title: 'Untertitel-Hintergrund', min: 0, max: 100, step: 5, unit: '%' },
  radius: { title: 'Ecken-Rundung', min: 0, max: 28, step: 1, unit: 'px' },
  uiScale: { title: 'Größe der Bedienelemente', min: 70, max: 160, step: 5, unit: '%' },
  panelOpacity: { title: 'Deckkraft der Panels', min: 50, max: 100, step: 1, unit: '%' },
  volumeMax: { title: 'Maximale Lautstärke', min: 100, max: 400, step: 10, unit: '%' },
  volumeStep: { title: 'Lautstärke-Schritt (↑/↓)', min: 1, max: 50, step: 1, unit: '%' },
  screenshotQuality: { title: 'JPEG-Qualität', min: 30, max: 100, step: 1, unit: '%' }
};

const KNOWN_RATIOS = [[16 / 9, '16:9'], [4 / 3, '4:3'], [21 / 9, '21:9'], [16 / 10, '16:10'], [3 / 2, '3:2'], [5 / 4, '5:4'], [1, '1:1'], [9 / 16, '9:16']];
function ratioLabel(v) {
  if (!(v > 0)) return '–';
  const k = KNOWN_RATIOS.find(([r]) => Math.abs(r - v) < 0.002);
  return k ? k[1] : fmtNum(Number(v.toFixed(3))) + ':1';
}

/** Zahl deutsch formatieren (Komma), mit Einheit. */
function fmtNum(v, unit) {
  if (typeof v !== 'number' || !Number.isFinite(v)) return '–';
  const s = String(Number(v.toFixed(4))).replace('.', ',');
  if (!unit) return s;
  return unit === '×' ? s + '×' : s + ' ' + unit;
}

function customGet(key) { const c = CUSTOM_VALUES[key]; return c.get ? c.get() : S[key]; }
function customSet(key, v) { const c = CUSTOM_VALUES[key]; if (c.set) c.set(v); else setS({ [key]: v }); }

/**
 * Auswahl-Chips mit „Eigener Wert…“. options = [[Wert, Beschriftung]]. Ist der aktuelle Wert keine der Vorgaben,
 * erscheint er als markierter „✎“-Chip. Klick darauf öffnet die Eingabe.
 */
function valueChips(key, options, opts = {}) {
  const cur = customGet(key);
  const eq = opts.eq || ((a, b) => typeof a === 'number' && typeof b === 'number' && Math.abs(a - b) < 1e-6);
  const known = options.some(([v]) => eq(v, cur));
  const c = CUSTOM_VALUES[key];
  const own = !known && cur !== undefined && cur !== null && opts.customActive !== false;
  let h = `<div class="chips">` + options.map(([v, l]) => chip(eq(v, cur) && opts.customActive !== true, 'value-set', `data-key="${key}" data-value="${v}"`, l)).join('');
  h += chip(own || opts.customActive === true, 'custom-open', `data-key="${key}" title="Eigenen Wert eingeben"`, own || opts.customActive === true ? '✎ ' + esc(c.ratio ? ratioLabel(cur) : fmtNum(cur, c.unit)) : '✎ Eigener Wert…');
  h += `</div>`;
  if (panelState.custom === key) h += customEditor(key);
  return h;
}

/** Schieberegler mit Wertanzeige und Stift für exakte Eingabe. */
function valueSlider(key, smin, smax, sstep, desc) {
  const c = CUSTOM_VALUES[key];
  const cur = customGet(key);
  let h = `<div class="sec">${esc(c.title)}: <span id="vs-${key}">${esc(fmtNum(cur, c.unit))}</span><button class="icon pen" data-act="custom-open" data-key="${key}" title="Wert eingeben">✎</button></div>`;
  h += `<div class="slider-row"><input type="range" min="${smin}" max="${smax}" step="${sstep}" value="${cur}" data-value-key="${key}"></div>`;
  if (desc) h += `<div class="desc">${desc}</div>`;
  if (panelState.custom === key) h += customEditor(key);
  return h;
}

function customEditor(key) {
  const c = CUSTOM_VALUES[key];
  const cur = customGet(key);
  const val = c.ratio ? (cur > 0 ? ratioLabel(cur) : '') : String(cur ?? '').replace('.', ',');
  return `<div class="custom-row"><input id="custom-input" class="field" data-key="${key}" value="${esc(val)}" inputmode="decimal" spellcheck="false" autocomplete="off">` +
    `<span class="unit">${esc(c.unit || '')}</span><button class="btn small primary" data-act="custom-apply" data-key="${key}">Übernehmen</button><button class="icon" data-act="custom-cancel" title="Abbrechen">✕</button></div>` +
    `<div class="desc">${c.ratio ? 'z. B. 2,39:1 · 16:10 · 1,9 (zwischen 0,2 und 5)' : `Erlaubt: ${esc(fmtNum(c.min, c.unit))} bis ${esc(fmtNum(c.max, c.unit))} · Komma oder Punkt`}` +
    `${panelState.customError ? ` · <span class="err-inline">${esc(panelState.customError)}</span>` : ''}</div>`;
}

function applyCustom(key) {
  const el = document.getElementById('custom-input');
  const c = CUSTOM_VALUES[key];
  if (!el || !c) return;
  const v = c.ratio ? UT.parseRatio(el.value) : UT.customValue(el.value, c.min, c.max, c.step);
  if (v === null) { panelState.customError = 'Ungültiger Wert'; renderPanel(); return; }
  panelState.custom = null;
  panelState.customError = null;
  customSet(key, v);
  feedback(`${c.title}: ${c.ratio ? ratioLabel(v) : fmtNum(v, c.unit)}`, 1200);
  renderPanel();
}

function customAction(act, d) {
  if (act === 'custom-open') {
    panelState.custom = panelState.custom === d.key ? null : d.key;
    panelState.customError = null;
    renderPanel().then(() => { const el = document.getElementById('custom-input'); if (el) { el.focus(); el.select(); } });
  } else if (act === 'custom-apply') applyCustom(d.key);
  else if (act === 'custom-cancel') { panelState.custom = null; panelState.customError = null; renderPanel(); }
  else if (act === 'value-set') { panelState.custom = null; customSet(d.key, Number(d.value)); renderPanel(); }
}

// Eingabefeld: Enter übernimmt, Esc bricht ab
document.addEventListener('keydown', (e) => {
  if (e.target && e.target.id === 'custom-input') {
    if (e.key === 'Enter') { e.preventDefault(); applyCustom(e.target.dataset.key); } else if (e.key === 'Escape') { panelState.custom = null; renderPanel(); }
    e.stopPropagation();
  }
}, true);

/** Schieberegler mit data-value-key: Wert live setzen und Anzeige aktualisieren. */
function valueInput(el) {
  const key = el.dataset.valueKey;
  const c = CUSTOM_VALUES[key];
  const v = Number(el.value);
  customSet(key, v);
  const lbl = document.getElementById('vs-' + key);
  if (lbl) lbl.textContent = fmtNum(v, c.unit);
}

// ------------------------------------------------------------------ Darstellung anwenden
function rgba(hex, a) { const [r, g, b] = UT.hexToRgb(hex); return `rgba(${r}, ${g}, ${b}, ${a})`; }

const FONTS = {
  segoe: ['Segoe UI (Standard)', '"Segoe UI", system-ui, sans-serif'],
  bahnschrift: ['Bahnschrift (modern)', 'Bahnschrift, "Segoe UI", system-ui, sans-serif'],
  verdana: ['Verdana (breit, gut lesbar)', 'Verdana, "Segoe UI", sans-serif'],
  georgia: ['Georgia (klassisch)', 'Georgia, "Times New Roman", serif'],
  mono: ['Consolas (technisch)', 'Consolas, "Cascadia Mono", monospace']
};
const SUB_COLORS = [['#ffffff', 'Weiß'], ['#ffe14d', 'Gelb'], ['#9fe6ff', 'Hellblau'], ['#b6ff9f', 'Hellgrün'], ['#ffb3d1', 'Rosa']];

/** Alle Darstellungs-Einstellungen als CSS-Variablen/Klassen setzen (wirkt sofort). */
function applyTheme() {
  const p = UT.palette(S.themeBase, S.accent);
  const r = document.documentElement.style;
  const vars = {
    '--bg': p.bg, '--surface': p.surface, '--surface2': p.surface2, '--surface3': p.surface3, '--line': p.line, '--text': p.text,
    '--muted': p.muted, '--accent': p.accent, '--accent-dim': p.accentDim, '--on-accent': p.onAccent, '--accent-text': p.accentText, '--error': p.error,
    '--radius': (S.radius ?? 12) + 'px',
    '--chip-radius': (S.radius ?? 12) <= 2 ? '3px' : '999px',
    '--ui-scale': String((S.uiScale || 100) / 100),
    '--panel-bg': rgba(p.surface, (S.panelOpacity ?? 97) / 100),
    '--panel-blur': S.blur === false ? 'none' : 'blur(14px)',
    '--hover': p.light ? 'rgba(0, 0, 0, .06)' : 'rgba(255, 255, 255, .07)',
    '--start-glow': UT.mix(p.accent, p.bg, p.light ? 0.82 : 0.78),
    '--font': (FONTS[S.font] || FONTS.segoe)[1],
    // Untertitel
    '--sub-scale': String((S.subSize || 100) / 100),
    '--sub-color': UT.normalizeHex(S.subColor) || '#ffffff',
    '--sub-bg': `rgba(0, 0, 0, ${(S.subBgOpacity ?? 35) / 100})`,
    '--sub-bottom': (S.subPosition ?? 9) + '%',
    '--sub-weight': String(S.subWeight || 600),
    '--sub2-scale': String((S.sub2Size || 85) / 100),
    '--sub-shadow': S.subOutline === false ? 'none' : '0 0 4px #000, 0 2px 3px #000, 0 0 2px #000'
  };
  for (const [k, v] of Object.entries(vars)) r.setProperty(k, v);
  document.documentElement.style.colorScheme = p.light ? 'light' : 'dark';
  const b = document.body.classList;
  b.toggle('theme-light', p.light);
  b.toggle('controls-compact', S.controlSize === 'compact');
  b.toggle('controls-large', S.controlSize === 'large');
  b.toggle('no-labels', S.showLabels === false);
  b.toggle('plain-start', S.startGlow === false);
}

// ------------------------------------------------------------------ Panel „Darstellung“
function appearanceHtml() {
  const p = UT.palette(S.themeBase, S.accent);
  let h = `<div class="desc">Wirkt sofort. Die Leisten über dem Video bleiben immer dunkel, damit das Bild nicht überstrahlt wird.</div>`;
  h += `<div class="sec">Design</div><div class="swatches">` + Object.entries(UT.BASES).map(([id, b]) =>
    `<button class="swatch base ${p.base === id ? 'on' : ''}" data-act="theme-base" data-value="${id}" title="${esc(b.label)}"><span style="background:${b.bg};border-color:${b.line}"><i style="background:${b.surface2}"></i><i style="background:${p.accent}"></i></span>${esc(b.label)}</button>`).join('') + `</div>`;
  h += `<div class="sec">Akzentfarbe</div><div class="swatches">` + UT.ACCENTS.map(([name, hex]) =>
    `<button class="swatch dot ${p.accent === hex ? 'on' : ''}" data-act="theme-accent" data-value="${hex}" title="${esc(name)}"><span style="background:${hex}"></span></button>`).join('') +
    `<label class="swatch dot custom ${UT.ACCENTS.some(([, x]) => x === p.accent) ? '' : 'on'}" title="Eigene Farbe"><span style="background:conic-gradient(red, yellow, lime, cyan, blue, magenta, red)"></span><input type="color" id="accent-picker" value="${p.accent}"></label></div>`;
  h += `<div class="custom-row"><span class="desc" style="margin:0">Farbcode</span><input id="accent-hex" class="field mono" value="${p.accent}" maxlength="7" spellcheck="false"><button class="btn small" data-act="theme-accent-hex">Übernehmen</button></div>`;
  h += `<div class="sec">Ecken</div>` + valueChips('radius', [[0, 'Eckig'], [6, 'Leicht'], [12, 'Standard'], [20, 'Rund']]);
  h += `<div class="sec">Größe der Bedienelemente</div>` + valueChips('uiScale', [[85, 'Klein'], [100, 'Normal'], [115, 'Groß'], [130, 'Sehr groß']]);
  h += `<div class="sec">Schrift</div><div class="chips">` + Object.entries(FONTS).map(([id, [label]]) => chip((S.font || 'segoe') === id, 'set', `data-key="font" data-value="${id}"`, esc(label))).join('') + `</div>`;
  h += `<div class="sec">Steuerleiste</div><div class="chips">` + [['compact', 'Kompakt'], ['normal', 'Normal'], ['large', 'Groß']].map(([v, l]) => chip((S.controlSize || 'normal') === v, 'set', `data-key="controlSize" data-value="${v}"`, l)).join('') + `</div>`;
  h += sw('showLabels', 'Beschriftungen anzeigen', 'Text neben den Symbolen oben („Senden“, „Netzwerk“)');
  h += valueSlider('panelOpacity', 60, 100, 1, 'Wie stark das Video hinter Panels durchscheint.');
  h += sw('blur', 'Hintergrund unscharf', 'Video hinter Panels weichzeichnen (Milchglas)');
  h += sw('startGlow', 'Farbverlauf auf der Startseite', 'Leuchten in der Akzentfarbe');
  h += `<div style="margin-top:14px"><button class="btn small" data-act="theme-reset">Standard-Design wiederherstellen</button></div>`;
  return h;
}

function themeAction(act, d) {
  if (act === 'theme-base') setS({ themeBase: d.value });
  else if (act === 'theme-accent') setS({ accent: d.value });
  else if (act === 'theme-accent-hex') {
    const v = UT.normalizeHex((document.getElementById('accent-hex') || {}).value);
    if (!v) { feedback('Ungültiger Farbcode (z. B. #4d8dff)', 1800); return; }
    setS({ accent: v });
  } else if (act === 'theme-reset') {
    setS({ themeBase: 'dark', accent: UT.DEFAULT_ACCENT, radius: 12, uiScale: 100, font: 'segoe', controlSize: 'normal', showLabels: true, controlsHideMs: 2600, panelOpacity: 97, blur: true, startGlow: true });
  }
  renderPanel();
}

document.addEventListener('input', (e) => {
  if (e.target && e.target.id === 'accent-picker') {
    setS({ accent: e.target.value });
    const hex = document.getElementById('accent-hex');
    if (hex) hex.value = e.target.value;
  }
  if (e.target && e.target.id === 'sub-color-picker') setS({ subColor: e.target.value });
});
document.addEventListener('change', (e) => { if (e.target && (e.target.id === 'accent-picker' || e.target.id === 'sub-color-picker')) renderPanel(); });

// ------------------------------------------------------------------ Einstellungen „Wiedergabe“
function playbackHtml() {
  let h = `<div class="sec">Springen</div>` + valueChips('seekStep', [[5, '5 s'], [10, '10 s'], [15, '15 s'], [30, '30 s'], [60, '60 s']]);
  h += `<div class="desc">←/→ und die Knöpfe neben „Abspielen“. Mit Umschalt oder Strg+← / → ohne Kapitel:</div>` + valueChips('seekBig', [[30, '30 s'], [60, '1 min'], [120, '2 min'], [300, '5 min']]);
  h += `<div class="sec">Tempo beim Öffnen</div><div class="chips">${chip(S.keepSpeed !== false, 'set', 'data-key="keepSpeed" data-value="true"', 'Letztes beibehalten')}${chip(S.keepSpeed === false, 'set', 'data-key="keepSpeed" data-value="false"', 'Fester Wert')}</div>`;
  if (S.keepSpeed === false) h += valueChips('defaultSpeed', [[1, '1×'], [1.25, '1,25×'], [1.5, '1,5×'], [2, '2×']]);
  h += `<div class="sec">Fortsetzen &amp; Liste</div>`;
  h += sw('resume', 'Wiedergabe fortsetzen', 'An der zuletzt gesehenen Stelle weitermachen (mit Knopf „Von vorn“)');
  h += sw('autoNext', 'Nächstes Video automatisch', 'Am Ende das nächste Video im Ordner/der Liste starten');
  if (S.autoNext !== false) {
    h += `<div class="desc">Countdown „Nächstes Video in … s“ mit „Jetzt ansehen“ und „Abbrechen“ – bei Serien ab dem Abspann-Kapitel:</div>` +
      valueChips('nextCountdown', [[0, 'Sofort'], [5, '5 s'], [10, '10 s'], [15, '15 s'], [20, '20 s']]);
  }
  h += sw('shuffle', 'Zufällige Reihenfolge', 'Die Wiedergabeliste gemischt abspielen – jedes Video einmal');
  h += `<div class="sec">Wiederholen</div><div class="chips">` + [['off', 'Aus'], ['one', 'Dieses Video'], ['all', 'Ganze Liste']].map(([v, l]) => chip((S.loopMode || 'off') === v, 'set', `data-key="loopMode" data-value="${v}"`, l)).join('') + `</div>`;
  h += sw('skipIntro', '„Intro überspringen“ anbieten', 'Bei Kapiteln wie „Intro“, „Opening“, „Rückblick“ oder „Abspann“ einen Knopf zum Überspringen zeigen');
  h += `<div class="sec">Merken</div>`;
  h += sw('rememberPerFile', 'Einstellungen je Video merken', 'Gewählte Untertitel, Tonspur und Untertitel-Versatz für jede Datei speichern');
  h += sw('history', 'Verlauf speichern', '„Weiterschauen“ und „Zuletzt geöffnet“ auf der Startseite');
  if (S.history !== false) h += sw('syncContinue', 'Weiterschauen mit gekoppelten Geräten abgleichen', 'Am Handy weiterschauen, wo du am PC aufgehört hast – und umgekehrt (FluxLink, im selben Netzwerk)');
  h += `<div class="btn-line"><button class="btn small" data-act="history-clear">Verlauf jetzt leeren</button></div>`;
  h += `<div class="sec big">Formate (Kompatibilitätsmodus)</div>`;
  const ms = mediaStatus;
  h += `<div class="desc">${ms && ms.available ? `FFmpeg ist bereit${ms.source === 'path' ? ' (aus dem System-PATH)' : ''} – AVI, WMV, FLV, MPEG, TS, VOB, RMVB, HEVC, ProRes, DivX/Xvid und Ton wie AC3/DTS/TrueHD werden beim Abspielen umgewandelt.`
    : 'Noch nicht eingerichtet: Ohne FFmpeg spielt der eingebaute Player nur MP4/MKV/WebM mit H.264, VP9, AV1 und Ton wie AAC, MP3, Opus, FLAC.'}</div>`;
  if (!ms || ms.canDownload) {
    h += sw('ffmpegAuto', 'FFmpeg bei Bedarf automatisch laden', 'Sobald ein Video es braucht, einmalig ca. 90 MB von GitHub laden (FFmpeg-Builds von BtbN, GPL) – ohne extra Klick');
    if (ms && !ms.available) h += `<div class="btn-line"><button class="btn small" data-act="ffmpeg-setup">FFmpeg jetzt laden</button></div>`;
  }
  h += `<div class="sec big">Schnappschuss (Taste S)</div><div class="chips">` +
    [['folder', 'In „Bilder\\FluxPlayer“ speichern'], ['ask', 'Jedes Mal fragen'], ['copy', 'In die Zwischenablage']].map(([v, l]) => chip((S.snapshotMode || 'folder') === v, 'set', `data-key="snapshotMode" data-value="${v}"`, l)).join('') + `</div>`;
  h += `<div class="desc">Strg+C kopiert das aktuelle Bild immer in die Zwischenablage.</div>`;
  h += `<div class="sec">Format</div><div class="chips">${chip((S.screenshotFormat || 'png') === 'png', 'set', 'data-key="screenshotFormat" data-value="png"', 'PNG (verlustfrei)')}${chip(S.screenshotFormat === 'jpg', 'set', 'data-key="screenshotFormat" data-value="jpg"', 'JPEG (klein)')}</div>`;
  if (S.screenshotFormat === 'jpg') h += valueSlider('screenshotQuality', 30, 100, 1);
  return h;
}

// ------------------------------------------------------------------ Einstellungen „Untertitel“
const SUB_LANG_PRESETS = [['de,en', 'Deutsch, dann Englisch'], ['en,de', 'Englisch, dann Deutsch'], ['de', 'Nur Deutsch'], ['en', 'Nur Englisch']];
function subsSettingsHtml() {
  let h = sw('subAuto', 'Untertitel automatisch laden', 'Dateien neben dem Video (Film.de.srt, Ordner „Subs“) und – bei fremdsprachigem Ton – eingebettete Spuren in deiner Sprache');
  h += `<div class="sec">Bevorzugte Sprachen</div><div class="chips">` + SUB_LANG_PRESETS.map(([v, l]) => chip((S.subLangs || 'de,en') === v, 'set', `data-key="subLangs" data-value="${v}"`, l)).join('') + `</div>`;
  h += `<div class="sec">Größe</div>` + valueChips('subSize', [[75, 'Klein'], [100, 'Normal'], [130, 'Groß'], [170, 'Sehr groß']]);
  const cur = (UT.normalizeHex(S.subColor) || '#ffffff');
  h += `<div class="sec">Farbe</div><div class="swatches">` + SUB_COLORS.map(([hex, name]) =>
    `<button class="swatch dot ${cur === hex ? 'on' : ''}" data-act="set" data-key="subColor" data-value="${hex}" title="${esc(name)}"><span style="background:${hex}"></span></button>`).join('') +
    `<label class="swatch dot custom ${SUB_COLORS.some(([x]) => x === cur) ? '' : 'on'}" title="Eigene Farbe"><span style="background:conic-gradient(red, yellow, lime, cyan, blue, magenta, red)"></span><input type="color" id="sub-color-picker" value="${cur}"></label></div>`;
  h += `<div class="sec">Schrift</div><div class="chips">` + [[400, 'Normal'], [600, 'Halbfett'], [800, 'Fett']].map(([v, l]) => chip((S.subWeight || 600) === v, 'set', `data-key="subWeight" data-value="${v}"`, l)).join('') + `</div>`;
  h += sw('subOutline', 'Kontur/Schatten', 'Dunkle Kontur – lesbar auch auf hellem Bild');
  h += valueSlider('subBgOpacity', 0, 100, 5);
  h += valueSlider('subPosition', 0, 40, 1, 'Wie weit über dem unteren Bildrand die Untertitel stehen.');
  h += valueSlider('sub2Size', 50, 150, 5, 'Größe des zweiten Untertitels (oben) im Verhältnis zum ersten.');
  h += valueSlider('subDelayMs', -5000, 5000, 50, 'Positiv = Untertitel später (wenn sie zu früh kommen). Tasten Y / X: ±0,1 s.');
  h += `<div class="sub-preview"><span>So sehen Untertitel aus</span></div>`;
  return h;
}

// ------------------------------------------------------------------ Einstellungen „Ton & Equalizer“
function audioSettingsHtml() {
  const PF = PlayerFeatures;
  const g = PF.eqGains(S.eqGains);
  let h = `<div class="sec">Lautstärke</div>` + valueChips('volumeMax', [[100, 'Bis 100 %'], [150, '150 %'], [200, '200 %'], [300, '300 %']]);
  h += `<div class="desc">Schritt mit ↑/↓ (Mausrad: halber Schritt):</div>` + valueChips('volumeStep', [[5, '5 %'], [10, '10 %'], [20, '20 %']]);
  h += `<div class="sec">Leise Stimmen, laute Explosionen?</div>`;
  h += sw('nightMode', 'Nachtmodus (Dynamik begrenzen)', 'Laute Stellen leiser, leise lauter – Dialoge verständlich, ohne die Nachbarn zu wecken');
  h += sw('normalize', 'Lautstärke angleichen', 'Gleicht Unterschiede zwischen Videos und Szenen langsam aus (automatische Verstärkung)');
  h += `<div class="sec">Dialog verstärken</div><div class="chips">` + AudioFx.DIALOG_IDS.map((id) => chip((S.dialog || 'off') === id, 'set', `data-key="dialog" data-value="${id}"`, esc(AudioFx.DIALOG[id].label))).join('') + `</div>`;
  h += `<div class="desc">Hebt Stimmen im Sprachbereich an und nimmt Musik und Effekte an den Seiten zurück – gut bei leisen Dialogen. 5.1-Ton wird dafür auf Stereo gemischt.</div>`;
  h += `<div class="sec big">Equalizer</div>`;
  h += sw('eqOn', 'Equalizer an', '10 Bänder von 31 Hz bis 16 kHz');
  h += `<div class="chips">` + Object.entries(PF.EQ_PRESETS).map(([id, p]) => chip(S.eqOn && S.eqPreset === id, 'eq-preset', `data-id="${id}"`, esc(p.label))).join('') +
    chip(S.eqOn && S.eqPreset === 'custom', 'eq-preset', 'data-id="custom"', 'Eigene') + `</div>`;
  h += `<div class="eq ${S.eqOn ? '' : 'off'}">` + PF.EQ_BANDS.map((f, i) =>
    `<div class="band"><span class="v" id="eq-v-${i}">${g[i] > 0 ? '+' : ''}${g[i]}</span><input type="range" min="-12" max="12" step="1" value="${g[i]}" data-eq="${i}" aria-label="${PF.eqLabel(f)}"><span class="f">${PF.eqLabel(f)}</span></div>`).join('') + `</div>`;
  h += `<div class="desc">Regler in dB. Ziehen schaltet auf „Eigene“.</div>`;
  h += `<div class="sec big">Synchronität</div>`;
  const dev = typeof audioOut !== 'undefined' ? audioOut.key : '';
  const own = dev && S.audioDelays && Object.prototype.hasOwnProperty.call(S.audioDelays, dev);
  h += `<div class="desc">Ausgabegerät: <b>${esc(dev || 'nicht erkannt')}</b>${dev ? (own ? ' – eigener Versatz gemerkt' : ' – Versatz wird für dieses Gerät gemerkt') : ''}</div>`;
  h += valueSlider('audioDelayMs', -800, 800, 10, 'Negativ = Ton früher (dafür wird das Bild verzögert) – Bluetooth-Kopfhörer brauchen meist −150 bis −300 ms. Positiv = Ton später.' +
    (rtxOn && !rtxFg ? ' Bei NVIDIA RTX Video (ohne Frame-Generierung) lässt sich das Bild nicht verzögern – dort wirkt nur „Ton später“.' : ''));
  if (dev && !own && AudioFx.isBluetooth(dev) && !currentAudioDelay()) h += `<div class="desc">Bluetooth erkannt: Kommt der Ton zu spät, den Regler nach links ziehen – mit dem Testsignal geht es am genauesten.</div>`;
  const testing = typeof avTestOn === 'function' && avTestOn();
  h += `<div class="btn-line"><button class="btn small" data-act="av-test">${testing ? 'Testsignal beenden' : 'Testsignal (Blitz + Piepton)'}</button>` +
    (own ? `<button class="btn small" data-act="av-delay-reset">Für dieses Gerät zurücksetzen</button>` : '') + `</div>`;
  if (testing) h += `<div class="av-test"><div id="av-dot" class="dot"></div><div class="desc">Blitz und Piepton sollen gleichzeitig kommen. Piept es nach dem Blitz, den Regler nach links ziehen.</div></div>`;
  h += sw('audioSync', 'Ton automatisch angleichen', 'Verzögert den Ton um die Bildpuffer-Zeit der Frame-Generierung');
  return h;
}

// ------------------------------------------------------------------ Einstellungen „Bedienung & Tasten“
function controlsHtml() {
  let h = `<div class="sec">Mausrad über dem Video</div><div class="chips">` + [['zoom', 'Zoom'], ['volume', 'Lautstärke'], ['seek', 'Spulen (±5 s)']].map(([v, l]) => chip((S.wheelAction || 'zoom') === v, 'set', `data-key="wheelAction" data-value="${v}"`, l)).join('') + `</div>`;
  h += `<div class="desc">${(S.wheelAction || 'zoom') === 'zoom' ? 'Strg+Mausrad = Lautstärke' : 'Strg+Mausrad = Zoom'}, Umschalt+Mausrad = Spulen. Zoom folgt dem Mauszeiger, Taste Z setzt ihn zurück.</div>`;
  h += `<div class="sec">Maustaste gedrückt halten</div>` + valueChips('holdSpeed', [[0, 'Nichts'], [1.5, '1,5×'], [2, '2×'], [3, '3×']]);
  h += `<div class="desc">Solange die linke Maustaste auf dem Video gedrückt ist, läuft es schneller – loslassen = normales Tempo.</div>`;
  h += sw('rightClickMenu', 'Rechtsklick öffnet das Schnellmenü', 'Untertitel, Ton, Kapitel, Schlaf-Timer usw. mit einem Klick erreichbar');
  h += `<div class="sec">Zeitleiste</div>`;
  h += sw('seekPreview', 'Vorschaubild beim Überfahren', 'Zeigt das Bild an der Stelle unter dem Mauszeiger (nicht im Kompatibilitätsmodus)');
  h += sw('showRemaining', 'Restzeit statt Gesamtdauer', 'Auch per Klick auf die Zeitanzeige umschaltbar');
  h += `<div class="sec">Steuerleiste ausblenden nach</div>` + valueChips('controlsHide', [[1.5, '1,5 s'], [2.6, '2,6 s'], [4, '4 s'], [8, '8 s']]);
  h += `<div class="btn-line"><button class="btn small" data-act="panel" data-panel="keys">${ic('keyboard')}Alle Tastenkürzel anzeigen</button></div>`;
  return h;
}

// ------------------------------------------------------------------ „Über FluxPlayer“
async function aboutHtml() {
  let info = {};
  try { info = await flux.app.info(); } catch (_) { /* egal */ }
  return `<div class="about"><div class="logo">${ic('play')}</div><div><div class="name">FluxPlayer</div><div class="meta">Version ${esc(info.version || '?')} · ${esc(info.platform === 'win32' ? 'Windows' : info.platform || '')}</div></div></div>` +
    `<div class="desc">Videoplayer mit Frame-Generierung, Upscalern (Shader, KI, NVIDIA RTX Video), Kompatibilitätsmodus, FluxLink (Handy ↔ PC), Spiegeln und Fernsteuerung.</div>` +
    `<div class="sec">Enthaltene Software</div><table class="kv">` +
    [['Electron / Chromium', 'MIT / BSD'], ['Anime4K (Shader)', 'MIT'], ['hls.js', 'Apache-2.0'], ['Material Icons', 'Apache-2.0'], ['FFmpeg (nur wenn geladen)', 'GPL'], ['Real-ESRGAN / Real-CUGAN (nur wenn geladen)', 'BSD-3 / MIT']]
      .map(([k, v]) => `<tr><td>${esc(k)}</td><td>${esc(v)}</td></tr>`).join('') + `</table>` +
    `<div class="btn-line"><button class="btn small" data-act="panel" data-panel="keys">${ic('keyboard')}Tastenkürzel</button><button class="btn small" data-act="panel" data-panel="appearance">${ic('palette')}Darstellung</button></div>`;
}

window.applyTheme = applyTheme;
