'use strict';
/* global ic, flux, S, $, esc, fmtSize, setS, feedback, hydrateIcons, fmtLeft, playList, showView, startView, mediaStatus, toast */
// Umwandeln & verkleinern: Videos stapelweise in MP4 (H.264), kleiner (H.265), Handy-Größe, eine Zielgröße oder nur den Ton
// umwandeln. Die Warteschlange läuft im Hauptprozess (src/main/convert.js) – auch weiter, während man etwas anschaut.

const conv = { info: null, jobs: [], dl: null, error: '' };

const CONV_HEIGHTS = [[0, 'Original'], [2160, '4K (2160p)'], [1440, '1440p'], [1080, '1080p'], [720, '720p'], [480, '480p']];
const CONV_QUALITY = [['best', 'Sehr hoch (größer)'], ['high', 'Hoch (empfohlen)'], ['small', 'Kleiner (sichtbar weicher)']];
const CONV_SIZES = [8, 10, 25, 50, 100, 500];

function convOpts() { return { preset: 'small', quality: 'high', height: 0, targetMB: 25, hw: true, outDir: '', ...(S.convOpts || {}) }; }
function setConvOpts(patch) { setS({ convOpts: { ...convOpts(), ...patch } }); }

async function showConvert() {
  if (!conv.info) {
    try { conv.info = await flux.convert.info(); conv.jobs = conv.info.jobs || []; } catch (e) { conv.error = e.message; }
  }
  renderConvert();
}

/** Beim Start: wurde eine Umwandlung unterbrochen (Absturz, Beenden, Pause)? Dann mit „Fortsetzen“ anbieten. */
async function convStartupNotice() {
  let info;
  try { info = await flux.convert.info(); } catch (_) { return; }
  if (!conv.info) { conv.info = info; conv.jobs = info.jobs || []; }
  updateConvBadge();
  const open = (info.jobs || []).filter((j) => j.state === 'paused' || j.held || (j.state === 'error' && j.resumable));
  if (!open.length) return;
  const j = open[0];
  const text = open.length === 1
    ? `Umwandeln von „${j.name}“ wurde bei ${Math.round((j.progress || 0) * 100)} % unterbrochen – der Zwischenstand ist gespeichert.`
    : `${open.length} Umwandlungen wurden unterbrochen – der Zwischenstand ist gespeichert.`;
  toast(text, { label: 'Fortsetzen', ms: 15000, queue: true, fn: async () => { await flux.convert.resume(); showView('convert'); } });
}

let convUnsub = null;
function initConvert() {
  if (!convUnsub) {
    convUnsub = flux.on('convert:update', (jobs) => {
      const before = conv.jobs;
      conv.jobs = jobs;
      // fertig gewordene melden, auch wenn die Ansicht nicht offen ist
      for (const j of jobs) {
        const b = before.find((x) => x.id === j.id);
        if (b && b.state === 'run' && j.state === 'done' && !convVisible()) feedback('Umgewandelt: ' + j.name, 2200);
      }
      if (startView === 'convert') renderConvQueue(); else updateConvBadge();
    });
  }
  setTimeout(convStartupNotice, 1200);
  document.addEventListener('change', (e) => {
    const id = e.target.id;
    if (id === 'conv-quality') setConvOpts({ quality: e.target.value });
    else if (id === 'conv-height') setConvOpts({ height: Number(e.target.value) || 0 });
    else if (id === 'conv-hw') setConvOpts({ hw: !!e.target.checked });
    else if (id === 'conv-mb') { setConvOpts({ targetMB: Math.max(1, Number(String(e.target.value).replace(',', '.')) || 25) }); renderConvOpts(); }
    else return;
  });
  // Dateien in die Ansicht ziehen = zur Warteschlange
  document.addEventListener('dragover', (e) => {
    const v = $('#conv-view');
    if (!v || v.hidden || !(e.dataTransfer && [...e.dataTransfer.types].includes('Files'))) return;
    e.preventDefault();
    v.classList.add('drop');
  }, true);
  document.addEventListener('dragleave', (e) => { const v = $('#conv-view'); if (v && (!e.relatedTarget || !v.contains(e.relatedTarget))) v.classList.remove('drop'); }, true);
  document.addEventListener('drop', (e) => {
    const v = $('#conv-view');
    if (!v || v.hidden || !(e.dataTransfer && e.dataTransfer.files.length)) return;
    e.preventDefault();
    e.stopPropagation();
    v.classList.remove('drop');
    const paths = [...e.dataTransfer.files].map((f) => flux.files.pathOf(f)).filter(Boolean);
    if (paths.length) convAdd(paths);
  }, true);
}

function convVisible() { const st = $('#start'); return startView === 'convert' && !!st && !st.hidden; }

function updateConvBadge() {
  const b = document.querySelector('.lib-nav [data-act="conv-show"]');
  if (!b) return;
  const n = conv.jobs.filter((j) => j.state === 'run' || j.state === 'wait' || j.state === 'paused').length;
  b.classList.toggle('busy', conv.jobs.some((j) => j.state === 'run'));
  b.dataset.badge = n ? String(n) : '';
}

function renderConvert() {
  const el = $('#conv-view');
  if (!el) return;
  const avail = conv.info && conv.info.available;
  el.innerHTML = `<div class="lib-head"><h1>Umwandeln &amp; verkleinern</h1><span class="spacer"></span>` +
    (avail ? `<button class="btn small" data-act="conv-add-folder">${ic('folder')}Ordner</button>` +
      `<button class="btn small primary" data-act="conv-add-files">${ic('add')}Videos hinzufügen</button>` : '') + `</div>` +
    `<div id="conv-body"></div>`;
  hydrateIcons(el);
  const body = $('#conv-body');
  if (!avail) {
    const st = mediaStatus || {};
    body.innerHTML = `<div class="lib-empty">${ic('compress')}<h2>Dafür wird FFmpeg gebraucht</h2>` +
      `<p>Zum Umwandeln nutzt FluxPlayer FFmpeg – dasselbe Werkzeug wie der Kompatibilitätsmodus. Einmalig ca. 90 MB von GitHub (FFmpeg-Builds von BtbN, GPL).</p>` +
      (conv.dl !== null ? `<p>Wird geladen … ${Math.round(conv.dl * 100)} %</p>` : st.canDownload !== false ? `<button class="btn primary" data-act="conv-ffmpeg">${ic('download')}FFmpeg laden</button>` : '<p>FFmpeg im PATH installieren.</p>') +
      (conv.error ? `<p class="err">${esc(conv.error)}</p>` : '') + `</div>`;
    hydrateIcons(body);
    return;
  }
  body.innerHTML = `<div class="conv-presets" id="conv-presets"></div><div class="conv-opts" id="conv-opts"></div><div id="conv-queue"></div>`;
  renderConvOpts();
  renderConvQueue();
}

function renderConvOpts() {
  const pe = $('#conv-presets');
  const oe = $('#conv-opts');
  if (!pe || !oe || !conv.info) return;
  const o = convOpts();
  const presets = conv.info.presets || {};
  pe.innerHTML = Object.entries(presets).map(([k, p]) => `<button class="conv-preset${o.preset === k ? ' on' : ''}" data-act="conv-preset" data-preset="${k}">` +
    `<b>${esc(p.label)}</b><span>${esc(p.desc)}</span></button>`).join('');
  const p = presets[o.preset] || {};
  let h = '';
  if (!p.audioOnly && o.preset !== 'size') {
    h += `<label>Qualität <select id="conv-quality" class="field">${CONV_QUALITY.map(([k, l]) => `<option value="${k}"${o.quality === k ? ' selected' : ''}>${l}</option>`).join('')}</select></label>`;
  }
  if (!p.audioOnly) {
    const def = o.preset === 'phone' && !o.height ? 720 : o.height;
    h += `<label>Auflösung höchstens <select id="conv-height" class="field">${CONV_HEIGHTS.map(([k, l]) => `<option value="${k}"${def === k ? ' selected' : ''}>${l}</option>`).join('')}</select></label>`;
  }
  if (o.preset === 'size') {
    h += `<label>Zielgröße <input id="conv-mb" class="field num" type="text" inputmode="decimal" value="${o.targetMB}"> MB</label>` +
      `<span class="chips">${CONV_SIZES.map((n) => `<button class="chip${o.targetMB === n ? ' on' : ''}" data-act="conv-mb" data-mb="${n}">${n} MB</button>`).join('')}</span>`;
  }
  if (!p.audioOnly) h += `<label class="check"><input id="conv-hw" type="checkbox"${o.hw ? ' checked' : ''}> Grafikkarte nutzen (viel schneller)</label>`;
  h += `<div class="conv-dest">${ic('folder')}<span>Speichern: <b>${o.outDir ? esc(o.outDir) : 'neben dem Original'}</b></span>` +
    `<button class="btn small" data-act="conv-dir">Ordner wählen</button>${o.outDir ? `<button class="btn small" data-act="conv-dir-reset">Neben dem Original</button>` : ''}</div>`;
  oe.innerHTML = h;
  hydrateIcons(oe);
}

function convStateText(j) {
  const pct = Math.round((j.progress || 0) * 100);
  switch (j.state) {
    case 'wait': return j.held ? 'Wartet (angehalten)' : 'Wartet';
    case 'paused': return (j.interrupted ? `Unterbrochen bei ${pct} %` : `Angehalten bei ${pct} %`) + ' · Zwischenstand gespeichert';
    case 'run': {
      if (j.stage === 'seek') return `${pct} % · Fortsetzen: suche die Stelle in der Quelle …`;
      if (j.stage === 'mux') return 'Zusammenfügen mit Ton …';
      const pass = j.passes > 1 ? ` · Durchgang ${j.pass} von ${j.passes}` : '';
      const sp = j.speed ? ` · ${String(j.speed.toFixed(1)).replace('.', ',')}× Echtzeit` : '';
      const eta = j.eta ? ` · noch ${fmtLeft(j.eta)}` : '';
      return `${Math.round(j.progress * 100)} %${pass}${sp}${eta}`;
    }
    case 'done': {
      const pct = j.sizeIn && j.sizeOut ? Math.round((1 - j.sizeOut / j.sizeIn) * 100) : null;
      return `Fertig · ${fmtSize(j.sizeIn)} → ${fmtSize(j.sizeOut)}` + (pct !== null ? (pct > 0 ? ` (−${pct} %)` : ` (+${-pct} %)`) : '');
    }
    case 'cancelled': return 'Abgebrochen';
    case 'error': return 'Fehler: ' + j.error + (j.resumable ? ' · fertige Abschnitte sind gespeichert' : '');
    default: return '';
  }
}

function convEncoderName(e) {
  if (!e) return '';
  if (/nvenc/.test(e)) return 'NVIDIA-Grafikkarte';
  if (/qsv/.test(e)) return 'Intel-Grafik';
  if (/amf/.test(e)) return 'AMD-Grafikkarte';
  if (e === 'aac') return '';
  return 'Prozessor';
}

function renderConvQueue() {
  updateConvBadge();
  const el = $('#conv-queue');
  if (!el) return;
  const jobs = conv.jobs;
  if (!jobs.length) {
    el.innerHTML = `<div class="conv-drop">${ic('compress')}<h2>Videos hierher ziehen</h2><p>oder oben „Videos hinzufügen“. Auch aus der Mediathek: Rechtsklick → „Umwandeln / verkleinern“. ` +
      `Die Umwandlung läuft weiter, während du etwas anschaust.</p></div>`;
    hydrateIcons(el);
    return;
  }
  const active = jobs.some((j) => j.state === 'run' || j.state === 'wait' || j.state === 'paused');
  const running = jobs.some((j) => j.state === 'run');
  const held = jobs.some((j) => j.state === 'paused' || j.held);
  const finished = jobs.some((j) => !['run', 'wait', 'paused'].includes(j.state));
  let h = '';
  if (jobs.some((j) => j.state === 'paused' && j.interrupted)) {
    h += `<div class="conv-note">${ic('history')}<div><b>Die Umwandlung wurde unterbrochen</b> (Absturz oder Beenden). Fertige Abschnitte sind gespeichert – ` +
      `„Fortsetzen“ macht an der letzten fertigen Stelle weiter.</div><button class="btn small primary" data-act="conv-resume">${ic('play')}Fortsetzen</button></div>`;
  }
  h += `<div class="conv-head"><h2>Warteschlange</h2><span class="lib-count">${jobs.length}</span><span class="spacer"></span>` +
    (running ? `<button class="btn small" data-act="conv-pause" title="Anhalten – fertige Abschnitte bleiben, später weitermachen (auch nach einem Neustart)">${ic('pause')}Pausieren</button>` : '') +
    (held ? `<button class="btn small primary" data-act="conv-resume">${ic('play')}Fortsetzen</button>` : '') +
    (active ? `<button class="btn small" data-act="conv-cancel-all">Alle abbrechen</button>` : '') +
    (finished ? `<button class="btn small" data-act="conv-clear">Erledigte entfernen</button>` : '') + `</div><div class="conv-list">`;
  for (const j of jobs) {
    const enc = j.state === 'run' || j.state === 'done' || j.state === 'paused' ? convEncoderName(j.encoder) : '';
    h += `<div class="conv-job ${j.state}" data-id="${esc(j.id)}">` +
      `<div class="grow"><div class="name" title="${esc(j.file)}">${esc(j.name)}</div>` +
      `<div class="meta">${esc(j.label)}${enc ? ' · ' + esc(enc) : ''} · <span class="st">${esc(convStateText(j))}</span></div>` +
      (j.state === 'run' || j.state === 'paused' ? `<div class="cbar"><i style="width:${(j.progress * 100).toFixed(1)}%"></i></div>` : '') +
      (j.warn ? `<div class="warn">${ic('warn')}${esc(j.warn)}</div>` : '') + `</div>` +
      (j.state === 'done' ? `<button class="icon" data-act="conv-play" data-id="${esc(j.id)}" title="Abspielen">${ic('play')}</button>` +
        `<button class="icon" data-act="conv-reveal" data-id="${esc(j.id)}" title="Im Explorer zeigen">${ic('folderOpen')}</button>` : '') +
      (j.state === 'error' && j.resumable ? `<button class="btn small" data-act="conv-retry" data-id="${esc(j.id)}">Erneut versuchen</button>` : '') +
      (j.state === 'run' || j.state === 'wait' || j.state === 'paused' ? `<button class="icon x" data-act="conv-cancel" data-id="${esc(j.id)}" title="${j.state === 'paused' ? 'Verwerfen (Zwischenstand löschen)' : 'Abbrechen'}">${ic('close')}</button>`
        : `<button class="icon x" data-act="conv-remove" data-id="${esc(j.id)}" title="Aus der Liste entfernen">${ic('delete')}</button>`) + `</div>`;
  }
  el.innerHTML = h + `</div>`;
  hydrateIcons(el);
}

async function convAdd(files) {
  try {
    await flux.convert.add(files, convOpts());
    if (startView !== 'convert') showView('convert');
  } catch (e) {
    feedback(String(e.message || e).replace(/^Error invoking remote method '[^']+': (Error: )?/, ''), 2500);
  }
}

/** Aktionen (aus onActionExtra); true = erledigt */
async function onConvAction(a, d) {
  switch (a) {
    case 'conv-show': showView('convert'); return true;
    case 'conv-preset': setConvOpts({ preset: d.preset }); renderConvOpts(); return true;
    case 'conv-mb': setConvOpts({ targetMB: Number(d.mb) || 25 }); renderConvOpts(); return true;
    case 'conv-add-files': { const f = await flux.dialogs.openFiles(); if (f && f.length) convAdd(f); return true; }
    case 'conv-add-folder': {
      const r = await flux.dialogs.openFolderVideos();
      if (r && r.files && r.files.length) convAdd(r.files);
      else if (r) feedback('In diesem Ordner sind keine Videos', 1500);
      return true;
    }
    case 'conv-dir': { const dir = await flux.dialogs.openFolder(); if (dir) { setConvOpts({ outDir: dir }); renderConvOpts(); } return true; }
    case 'conv-dir-reset': setConvOpts({ outDir: '' }); renderConvOpts(); return true;
    case 'conv-cancel': await flux.convert.cancel(d.id); return true;
    case 'conv-cancel-all': await flux.convert.cancel(); return true;
    case 'conv-pause': await flux.convert.pause(); feedback('Angehalten – fertige Abschnitte sind gespeichert', 1800); return true;
    case 'conv-resume': await flux.convert.resume(); if (startView !== 'convert') showView('convert'); return true;
    case 'conv-retry': await flux.convert.resume(d.id); return true;
    case 'conv-remove': await flux.convert.remove(d.id); return true;
    case 'conv-clear': await flux.convert.remove(); return true;
    case 'conv-reveal': { const j = conv.jobs.find((x) => x.id === d.id); if (j && j.out) flux.snapshot.show(j.out); return true; }
    case 'conv-play': {
      const j = conv.jobs.find((x) => x.id === d.id);
      if (j && j.out) playList([{ src: j.out, title: j.out.split(/[\\/]/).pop().replace(/\.[^.]+$/, ''), kind: 'file' }], 0);
      return true;
    }
    case 'conv-ffmpeg': {
      conv.dl = 0;
      conv.error = '';
      renderConvert();
      const off = flux.on('media:download-progress', (p) => { conv.dl = p; renderConvert(); });
      try {
        await flux.media.download();
        conv.info = null;
      } catch (e) { conv.error = 'FFmpeg konnte nicht geladen werden: ' + String(e.message || e).replace(/^Error invoking remote method '[^']+': (Error: )?/, ''); }
      if (typeof off === 'function') off();
      conv.dl = null;
      showConvert();
      return true;
    }
    default: return false;
  }
}
