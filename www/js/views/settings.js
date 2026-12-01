// Einstellungen, Sicherung, Import, Speicher.
import { app } from '../app.js';
import { h, topbar, btn, segmented, field, toggle, dialog, confirmDialog, toast, pickFiles } from '../ui.js';
import { icon } from '../icons.js';
import { saveSettings, getMeta, setMeta, listDecks, wipeAll, raw } from '../db.js';
import { setDayStartHour } from '../srs.js';
import { setNameMode, setPhotoNameMode, DEFAULT_LIFE_FORMS, DEFAULT_USES } from '../plants.js';
import { exportBackup, importBackup, parseTextImport, importTextCards, exportPhotosZip } from '../backup.js';
import { createSampleDeck } from '../sample.js';
import { forgetAll } from '../images.js';
import { fmtDate, fmtBytes, norm } from '../util.js';
import { isNative } from '../native.js';
import { SPEECH_LANGS, speechSupported } from '../speech.js';
import { cloudSection } from './cloudsection.js';
import { FEATURE_GROUPS, isOn } from '../features.js';
import { FACT_KEYS } from '../plantfacts.js';

const VERSION = '2.4.1';

export default async function settingsView(params = {}) {
  const s = app.settings;
  const [lastBackup, decks, cardCount] = await Promise.all([getMeta('lastBackup'), listDecks(), raw.count('cards')]);
  const root = h('div', { class: 'page settings' });

  const update = async patch => {
    app.settings = await saveSettings(patch);
    if ('theme' in patch) app.applyTheme(app.settings.theme);
    if ('dayStartHour' in patch) setDayStartHour(app.settings.dayStartHour);
    if ('nameMode' in patch) setNameMode(app.settings.nameMode);
    if ('photoNameMode' in patch) setPhotoNameMode(app.settings.photoNameMode);
    if ('off' in patch) await app.refreshSettings();
  };

  /** Bereich ein- oder ausschalten (siehe features.js); gleichnamige Schalter auf der Seite mitziehen. */
  const setFeature = async (key, on) => {
    const off = new Set(app.settings.off || []);
    if (on) off.delete(key); else off.add(key);
    await update({ off: [...off] });
    root.querySelectorAll(`input[data-feature="${key}"]`).forEach(el => { el.checked = on; });
  };
  const featureToggle = (key, label, id, hint) => {
    const t = toggle(label, isOn(key), v => setFeature(key, v), { id, hint });
    t.querySelector('input').dataset.feature = key;
    return t;
  };

  /** Bearbeitbare Auswahlliste (Lebensformen, Verwendungszwecke). */
  function listEditor(key, defaults, what) {
    const box = h('div', { class: 'list-editor' });
    const render = () => {
      const list = app.settings[key] || [];
      const input = h('input', { class: 'input', id: 'add-' + key, placeholder: `Neue ${what}`, autocomplete: 'off', enterkeyhint: 'done' });
      const add = async () => {
        const v = input.value.trim();
        if (!v) return;
        if (list.some(x => norm(x) === norm(v))) { toast(`„${v}“ steht schon in der Liste`); return; }
        await update({ [key]: [...list, v] });
        render();
        box.querySelector('input')?.focus();
      };
      input.addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); add(); } });
      box.replaceChildren(
        h('div', { class: 'chip-row' }, list.map((x, i) => h('span', { class: 'chip removable' }, x,
          h('button', {
            type: 'button', class: 'chip-x', 'aria-label': `„${x}“ entfernen`,
            onclick: async () => { await update({ [key]: list.filter((_, k) => k !== i) }); render(); },
          }, icon('close', 14))))),
        h('div', { class: 'add-row' }, input, btn('Hinzufügen', add)),
        h('button', {
          type: 'button', class: 'link small', onclick: async () => {
            if (await confirmDialog('Standardliste wiederherstellen?', 'Eigene Einträge dieser Liste werden entfernt. An deinen Karten ändert sich nichts.', { ok: 'Wiederherstellen', danger: false })) {
              await update({ [key]: [...defaults] });
              render();
            }
          },
        }, 'Standardliste wiederherstellen'));
    };
    render();
    return box;
  }

  // Speicherinfo
  const storageInfo = h('p', { class: 'muted small' }, 'Speicher wird ermittelt …');
  (async () => {
    try {
      const est = await navigator.storage?.estimate?.();
      const persisted = await navigator.storage?.persisted?.();
      const photos = await raw.count('photos');
      storageInfo.textContent = `${cardCount} Karten, ${photos} Fotos` +
        (est ? ` · belegt ${fmtBytes(est.usage)} von ca. ${fmtBytes(est.quota)}` : '') +
        (persisted === true ? ' · dauerhaft gespeichert' : persisted === false ? ' · Browser darf Daten bei Platzmangel löschen' : '');
    } catch {
      storageInfo.textContent = `${cardCount} Karten`;
    }
  })();

  async function doImport() {
    const [file] = await pickFiles({ accept: isNative ? '' : '.json,application/json', multiple: false });
    if (!file) return;
    const mode = await dialog({
      title: 'Sicherung einspielen',
      body: h('div', null,
        h('p', null, `Datei: ${file.name} (${fmtBytes(file.size)})`),
        h('p', { class: 'muted' }, 'Zusammenführen behält deine Karten und ergänzt bzw. aktualisiert sie. Ersetzen löscht vorher alles.')),
      actions: [
        { label: 'Abbrechen', value: null },
        { label: 'Ersetzen', value: 'replace', kind: 'danger' },
        { label: 'Zusammenführen', value: 'merge', kind: 'primary' },
      ],
    });
    if (!mode) return;
    if (mode === 'replace' && !(await confirmDialog('Wirklich alles ersetzen?', 'Alle aktuellen Stapel, Karten und Fotos werden gelöscht und durch die Sicherung ersetzt.', { ok: 'Ersetzen' }))) return;
    const stop = toast('Sicherung wird eingespielt …', { duration: 120000 });
    try {
      const r = await importBackup(file, mode);
      await app.refreshSettings();
      stop();
      toast(`Eingespielt: ${r.decks} Stapel, ${r.cards} Karten, ${r.photos} Fotos`);
      app.go('home', {}, { replace: true });
    } catch (err) {
      stop();
      toast('Import fehlgeschlagen: ' + (err?.message || err), { duration: 6000 });
    }
  }

  async function textImport() {
    if (!decks.length) { toast('Lege zuerst einen Stapel an.'); return; }
    let type = 'plant';
    let deckId = decks[0].id;
    const area = h('textarea', { class: 'input mono', rows: 7, id: 'imp-text', placeholder: 'Spitzwegerich;Plantago lanceolata;Plantaginaceae (Wegerichgewächse);Schmale Blätter mit Längsnerven\nBrennnessel;Urtica dioica;Urticaceae (Brennnesselgewächse);Brennhaare, gegenständige Blätter' });
    const preview = h('p', { class: 'muted small' });
    const refresh = () => {
      const rows = parseTextImport(area.value, type);
      preview.textContent = rows.length ? `${rows.length} Karten erkannt. Erste: ${type === 'plant' ? rows[0].deName + (rows[0].latinName ? ' / ' + rows[0].latinName : '') : rows[0].front}` : 'Noch keine Zeilen erkannt.';
    };
    area.addEventListener('input', refresh);
    const formatHint = h('p', { class: 'field-hint' });
    const setHint = () => {
      formatHint.textContent = type === 'plant'
        ? 'Pro Zeile: Deutscher Name ; Botanischer Name ; Familie ; Merkmale ; Schlagwörter'
        : 'Pro Zeile: Vorderseite ; Rückseite ; Schlagwörter';
      area.placeholder = type === 'plant' ? area.placeholder : 'Was heißt „folium“?;Blatt\nWas ist ein Rhizom?;Unterirdischer Spross';
    };
    setHint();
    refresh();
    const ok = await dialog({
      title: 'Karten aus Text importieren',
      cls: 'wide',
      body: h('div', { class: 'form' },
        field('Stapel', h('select', { class: 'input', id: 'imp-deck', value: deckId, onchange: e => { deckId = e.target.value; } }, decks.map(d => h('option', { value: d.id }, d.name)))),
        h('div', { class: 'field' }, h('span', { class: 'field-label' }, 'Kartentyp'), segmented([
          { value: 'plant', label: 'Pflanze' }, { value: 'basic', label: 'Standard' },
        ], type, v => { type = v; setHint(); refresh(); })),
        formatHint,
        area,
        h('div', { class: 'row-gap' }, btn('Textdatei wählen', async () => {
          const [f] = await pickFiles({ accept: '.txt,.csv,.tsv,text/*', multiple: false });
          if (f) { area.value = await f.text(); refresh(); }
        }, { iconName: 'upload' })),
        preview),
      actions: [{ label: 'Abbrechen', value: false }, { label: 'Importieren', value: true, kind: 'primary' }],
    });
    if (!ok) return;
    const rows = parseTextImport(area.value, type);
    if (!rows.length) { toast('Keine Zeilen zum Importieren.'); return; }
    const n = await importTextCards(rows, deckId, type);
    toast(`${n} Karten importiert`);
  }

  async function wipe() {
    if (!(await confirmDialog('Alle Daten löschen?', 'Alle Stapel, Karten, Fotos und der Lernverlauf werden unwiderruflich gelöscht. Erstelle vorher eine Sicherung.', { ok: 'Alles löschen' }))) return;
    await wipeAll();
    forgetAll();
    await setMeta('seeded', true);
    app.settings = await saveSettings({});
    toast('Alle Daten gelöscht');
    app.go('home', {}, { replace: true });
  }

  const native = isNative;
  const cloud = cloudSection();

  root.append(
    topbar({ title: 'Einstellungen', back: () => app.back() }),
    h('div', { class: 'settings-body' },
      h('section', { class: 'set-sec' },
        h('h2', { class: 'section-h' }, 'Darstellung'),
        h('div', { class: 'field' }, h('span', { class: 'field-label' }, 'Farbschema'), segmented([
          { value: 'system', label: 'System' }, { value: 'light', label: 'Hell' }, { value: 'dark', label: 'Dunkel' },
        ], s.theme, v => update({ theme: v }), { id: 'set-theme' })),
        h('div', { class: 'field' }, h('span', { class: 'field-label' }, 'Hauptname für Pflanzen'), segmented([
          { value: 'de', label: 'Deutsch' }, { value: 'la', label: 'Botanisch (Latein)' },
        ], s.nameMode, v => update({ nameMode: v }), { id: 'set-namemode' }),
          h('span', { class: 'field-hint' }, 'Gilt für Listen und Sortierung, die Rückseite beim Lernen, Tipps, Zufallsfotos, Training und die Reihenfolge beim Erfassen. Ein eigener Kartenname hat in Listen weiterhin Vorrang.'))),

      h('section', { class: 'set-sec', id: 'photos' },
        h('h2', { class: 'section-h' }, 'Fotos'),
        h('div', { class: 'field' }, h('span', { class: 'field-label' }, 'Fotos benennen nach'), segmented([
          { value: '', label: 'Wie Hauptname' }, { value: 'de', label: 'Deutsch' }, { value: 'la', label: 'Botanisch' },
        ], s.photoNameMode || '', v => update({ photoNameMode: v }), { id: 'set-photoname' }),
          h('span', { class: 'field-hint' }, 'Fotos heißen dann z. B. „Löwenzahn 3“ bzw. „Taraxacum officinale 3“ – im Vollbild nach dem Aufdecken, beim Teilen eines Fotos und im ZIP-Export.')),
        featureToggle('quick', 'Schnell-Erfassung', 'set-quick', 'Viele Fotos auf einmal auswählen und nacheinander benennen oder einer Pflanze zuordnen. Ausgeschaltet verschwinden der Knopf auf der Startseite, die Kachel im Stapel und der Menüpunkt im Editor.'),
        native
          ? toggle('Originalfotos in der Galerie umbenennen', s.renameOriginals !== false, v => update({ renameOriginals: v }), {
            id: 'set-rename',
            hint: 'Gilt für Fotos, die du bei „Fotos schnell erfassen“ aus der Galerie wählst. Am Ende fragt Android einmal um Erlaubnis. Kamera-Fotos und reine Cloud-Fotos (z. B. nur in Google Fotos) lassen sich nicht umbenennen.',
          })
          : h('p', { class: 'muted small' }, 'Originalfotos in der Galerie umbenennen geht nur in der Android-App.'),
        h('div', { class: 'btn-col' },
          btn('Alle Fotos als ZIP exportieren', () => exportPhotosZip(), { iconName: 'download' }))),

      h('section', { class: 'set-sec', id: 'facts' },
        h('h2', { class: 'section-h' }, 'Steckbrief'),
        toggle('Familie & Steckbrief automatisch ergänzen', s.autoFacts !== false, v => update({ autoFacts: v }), {
          id: 'set-autofacts',
          hint: 'Nach Eingabe des botanischen oder deutschen Namens sucht die App bei iNaturalist und in der deutschen Wikipedia und füllt leere Felder. Bei der Schnell-Erfassung geschieht das im Hintergrund. Braucht Internet.',
        }),
        h('h3', { class: 'form-h' }, 'Diese Angaben ergänzen'),
        h('p', { class: 'muted small' }, 'Was du ausschaltest, lässt die automatische Suche leer – auch wenn sie etwas findet.'),
        h('div', { class: 'feature-group', id: 'fact-switches' }, FACT_KEYS.map(([key, label]) => {
          const fieldOff = key !== 'deName' && key !== 'latinName' && !isOn('field:' + key);
          return toggle(label, !(s.factsOff || []).includes(key), async v => {
            const off = new Set(app.settings.factsOff || []);
            if (v) off.delete(key); else off.add(key);
            await update({ factsOff: [...off] });
          }, { id: 'fact-' + key, hint: fieldOff ? 'Feld ist unter „Bereiche ein- und ausschalten“ ausgeblendet und wird deshalb nicht ergänzt.' : null });
        }))),

      h('section', { class: 'set-sec', id: 'lists' },
        h('h2', { class: 'section-h' }, 'Auswahllisten'),
        h('p', { class: 'muted' }, 'Diese Einträge tippst du beim Anlegen einer Pflanzenkarte einfach an. Entfernen ändert nichts an bestehenden Karten.'),
        h('h3', { class: 'form-h' }, 'Lebensformen'),
        listEditor('lifeForms', DEFAULT_LIFE_FORMS, 'Lebensform'),
        h('h3', { class: 'form-h' }, 'Verwendungszwecke'),
        listEditor('usesList', DEFAULT_USES, 'Verwendung')),

      h('section', { class: 'set-sec', id: 'features' },
        h('h2', { class: 'section-h' }, 'Bereiche ein- und ausschalten'),
        h('p', { class: 'muted' }, 'Was du nicht brauchst, blendest du hier aus. Deine Daten bleiben dabei erhalten und sind nach dem Wiedereinschalten wieder da.'),
        FEATURE_GROUPS.map(g => h('div', { class: 'feature-group' },
          h('h3', { class: 'form-h' }, g.title),
          g.items.map(it => featureToggle(it.key, it.label, 'feat-' + it.key.replace(':', '-'), it.hint)))),
        (app.settings.off || []).length ? h('button', {
          type: 'button', class: 'link small', onclick: async () => { await update({ off: [] }); app.reload(); },
        }, 'Alle Bereiche wieder einschalten') : null),

      h('section', { class: 'set-sec' },
        h('h2', { class: 'section-h' }, 'Lernen'),
        field('Neuer Lerntag beginnt um', h('select', { class: 'input', id: 'set-daystart', value: String(s.dayStartHour), onchange: e => update({ dayStartHour: +e.target.value }) },
          [0, 1, 2, 3, 4, 5, 6].map(x => h('option', { value: String(x) }, `${x}:00 Uhr`))), 'Wer abends spät lernt, zählt so noch zum selben Tag.'),
        field('Lernkarten vorziehen (Minuten)', h('select', { class: 'input', id: 'set-ahead', value: String(s.learnAheadMin), onchange: e => update({ learnAheadMin: +e.target.value }) },
          [0, 5, 10, 20, 30, 60].map(x => h('option', { value: String(x) }, x ? `bis zu ${x} Min.` : 'nicht vorziehen'))), 'Wenn sonst nichts mehr offen ist, kommen Lernkarten etwas früher dran.'),
        field('Vorlesestimme', h('select', { class: 'input', id: 'set-voice', value: s.speechLang, onchange: e => update({ speechLang: e.target.value }) },
          h('option', { value: 'de-DE' }, 'Deutsch'), h('option', { value: 'it-IT' }, 'Italienisch (nah an Kirchenlatein)'), h('option', { value: 'en-GB' }, 'Englisch')),
          'Für botanische Namen gibt es meist keine lateinische Stimme. Italienisch klingt oft passender.'),
        field('Spracherkennung (Mikrofon)', h('select', { class: 'input', id: 'set-speechin', value: s.speechInLang || 'de-DE', onchange: e => update({ speechInLang: e.target.value }) },
          SPEECH_LANGS.map(l => h('option', { value: l.value }, l.label))),
          speechSupported()
            ? 'Für „Foto → Name sprechen“ im Training und das Mikrofon beim Eintippen. Botanische Namen: Italienisch erkennt sie oft besser. Ähnlich klingende Erkennungen zählen trotzdem.'
            : 'Spracherkennung ist hier nicht verfügbar – in der Android-App und in Chrome auf dem Handy schon.'),
        h('p', { class: 'muted small' }, 'Tageslimits, Lernschritte und „Antwort eintippen“ stellst du pro Stapel ein (Stapel öffnen → Optionen).')),

      cloud.el,

      h('section', { class: 'set-sec' },
        h('h2', { class: 'section-h' }, 'Sichern & Übertragen'),
        h('p', { class: 'muted' }, 'Sicherung als Datei: zum Verschicken, zum Umziehen in den Browser oder als zusätzliche Kopie.'),
        h('p', { class: 'small' }, lastBackup ? `Letzte Sicherung: ${fmtDate(lastBackup)}` : 'Noch keine Sicherung erstellt.'),
        h('div', { class: 'btn-col' },
          btn(native ? 'Sicherung erstellen & teilen' : 'Sicherung herunterladen', () => exportBackup(), { kind: 'primary', iconName: 'download' }),
          btn('Sicherung einspielen', doImport, { iconName: 'upload' }),
          btn('Karten aus Text importieren', textImport, { iconName: 'stack' })),
        storageInfo,
        h('div', { class: 'btn-col' },
          btn('Speicher dauerhaft machen', async () => {
            const ok = await navigator.storage?.persist?.();
            toast(ok ? 'Der Browser behält die Daten jetzt dauerhaft.' : 'Der Browser hat abgelehnt. Tipp: App zum Startbildschirm hinzufügen.');
          }, { kind: 'ghost' }))),

      h('section', { class: 'set-sec' },
        h('h2', { class: 'section-h' }, 'Sonstiges'),
        h('div', { class: 'btn-col' },
          btn('Beispielstapel „Wiesenpflanzen“ laden', async () => { await createSampleDeck(); toast('Beispielstapel angelegt'); }, { iconName: 'leaf' }),
          btn('Alle Daten löschen', wipe, { kind: 'danger', iconName: 'trash' }))),

      h('section', { class: 'set-sec about' },
        h('h2', { class: 'section-h' }, 'Über Florakarten'),
        h('p', null, `Version ${VERSION}. Offline-Karteikarten mit Wiederholung in wachsenden Abständen, Zufallsfotos und Pflanzen-Extras. Für den privaten Gebrauch.`),
        h('p', { class: 'muted small' }, 'Tastatur beim Lernen: Leertaste = aufdecken / Gut, 1–4 = Bewertung, H = Tipp, M = markieren, P = nur ein Foto / alle Fotos, E = bearbeiten, Z = rückgängig.'))));

  return {
    el: root,
    tab: 'home',
    destroy: cloud.destroy,
    afterMount: () => { if (params.focus === 'cloud') cloud.el.scrollIntoView({ block: 'start' }); },
  };
}
