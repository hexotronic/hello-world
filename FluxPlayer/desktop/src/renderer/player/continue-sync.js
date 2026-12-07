'use strict';
/**
 * „Weiterschauen“ zwischen PC und Handy (FluxLink, GET /api/continue). Dasselbe Video hat auf beiden Geräten
 * verschiedene Adressen (C:\Videos\… bzw. content://…, oder /media/<id> vom anderen Gerät) – verglichen wird
 * deshalb über einen Schlüssel aus dem Dateinamen (ohne Endung, Groß/Klein, Punkte/Unterstriche egal).
 * Gegenstück für Android: lan/ContinueSync.kt (gleiche Testfälle in test/fixtures/continue-sync.json).
 */
(function (root) {
  const MEDIA_EXT = /\.(mkv|mp4|m4v|avi|mov|wmv|webm|flv|ts|m2ts|mts|mpg|mpeg|vob|ogv|3gp|rmvb|rm|divx|asf|m3u8|mpd|mp3|m4a|flac|ogg|opus|wav|aac)$/i;
  const MIN_POS = 5000; // ms: darunter gilt ein Video als nicht angefangen
  const MAX_ITEMS = 20;

  function decode(s) {
    try { return decodeURIComponent(s); } catch (_) { return s; }
  }

  /** Vergleichsschlüssel: Dateiname ohne Endung, sonst Titel */
  function syncKey(src, title) {
    const s = String(src || '');
    const isUrl = /^[a-z][a-z0-9+.-]*:\/\//i.test(s);
    const path = isUrl ? s.split(/[?#]/)[0] : s;
    let base = '';
    // FluxLink-Adressen (/media/<id>, /cast/<key>) haben keinen Dateinamen
    if (!(isUrl && /\/(media|cast)\/[^/]+$/.test(path))) base = decode(path.split(/[\\/]/).pop() || '');
    let stem = MEDIA_EXT.test(base) ? base.replace(MEDIA_EXT, '') : '';
    if (!stem) stem = String(title || '').trim().replace(MEDIA_EXT, '');
    return stem.normalize('NFC').toLowerCase().replace(/[\s._-]+/g, ' ').trim();
  }

  /** Titel zum Anzeigen: ohne Dateiendung */
  function displayTitle(title) {
    const t = String(title || '').trim();
    return t.replace(MEDIA_EXT, '') || t;
  }

  /** Adresse, die ein anderes Gerät selbst öffnen kann (Internet/Heimnetz), sonst null */
  function sharableUrl(src) {
    const s = String(src || '');
    if (!/^https?:\/\//i.test(s)) return null;
    let u;
    try { u = new URL(s); } catch (_) { return null; }
    const h = u.hostname.replace(/^\[|\]$/g, '').toLowerCase();
    if (h === 'localhost' || /^127\./.test(h) || h === '::1') return null;
    if (/^\/(media|cast|mirror|remote)\//.test(u.pathname)) return null; // kurzlebige FluxLink-Freigaben
    return s;
  }

  /**
   * Einträge für /api/continue aus den Einstellungen am PC: zuletzt geöffnet + Positionen (Sekunden) + Dauer +
   * Zeitpunkt der letzten Position (posAt, ms) bzw. „fertig gesehen“ (watched, ms; done = true).
   * mediaIdFor(path) = Kennung in der freigegebenen Bibliothek oder null.
   */
  function localItems(d, mediaIdFor) {
    const out = [];
    const seen = new Set();
    for (const r of (d && d.recent) || []) {
      const src = r && r.src;
      if (!src || seen.has(src)) continue;
      seen.add(src);
      const key = r.syncKey || syncKey(src, r.title);
      if (!key) continue;
      const dur = Math.round(Number((((d.fileState || {})[src]) || {}).dur || 0) * 1000);
      const doneAt = Number(((d.watched || {})[src]) || 0);
      let it;
      if (doneAt) {
        // fertig gesehen: nur mit bekanntem Zeitpunkt (sonst könnte es eine neuere Position am anderen Gerät verdrängen)
        if (doneAt < 1e12) continue;
        it = { key, title: String(r.title || ''), position: 0, duration: dur, updated: doneAt, done: true };
      } else {
        const pos = Number(((d.positions || {})[src]) || 0) * 1000;
        if (!(pos >= MIN_POS)) continue;
        it = { key, title: String(r.title || ''), position: Math.round(pos), duration: dur, updated: Number(((d.posAt || {})[src]) || 0) };
        if (r.kind === 'file') {
          const id = mediaIdFor ? mediaIdFor(src) : null;
          if (id) it.media = id;
        } else {
          const url = sharableUrl(src);
          if (url) it.url = url;
        }
      }
      out.push(it);
      if (out.length >= MAX_ITEMS) break;
    }
    return out;
  }

  /**
   * Abgleich mit den Einträgen eines anderen Geräts. local: [{key, src, position, duration, updated, done?}] (ms).
   * Ergebnis: updates = neuere Position (oder „fertig gesehen“) für ein Video, das es hier auch gibt;
   * extras = dort angefangene Videos, die dieses Gerät öffnen kann (Bibliothek des anderen Geräts oder Adresse).
   */
  function plan(local, remote) {
    const byKey = new Map();
    for (const l of local || []) if (l && l.key && !byKey.has(l.key)) byKey.set(l.key, l);
    const updates = [];
    const extras = [];
    const done = new Set();
    const list = [...(remote || [])].filter((r) => r && r.key && (r.done || Number(r.position) >= MIN_POS))
      .sort((a, b) => (Number(b.updated) || 0) - (Number(a.updated) || 0));
    for (const r of list) {
      if (done.has(r.key)) continue;
      done.add(r.key);
      const ru = Number(r.updated) || 0;
      const l = byKey.get(r.key);
      if (l) {
        const lu = Number(l.updated) || 0;
        const lp = Number(l.position) || 0;
        // Zeitpunkt hier unbekannt (gespeichert von einer älteren Version): vorhandene Position nicht überschreiben
        if (!lu && lp >= MIN_POS) continue;
        if (ru <= lu + 2000) continue;
        const duration = Math.round(Number(r.duration) || Number(l.duration) || 0);
        if (r.done) {
          if (!l.done) updates.push({ src: l.src, position: 0, duration, updated: ru, done: true });
        } else if (l.done || Math.abs(Number(r.position) - lp) > 3000) {
          updates.push({ src: l.src, position: Math.round(Number(r.position)), duration, updated: ru, done: false });
        }
      } else if (!r.done && (r.media || r.url)) {
        const e = { key: r.key, title: String(r.title || r.key), position: Math.round(Number(r.position)), duration: Math.round(Number(r.duration) || 0), updated: ru };
        if (r.media) e.media = String(r.media); else e.url = String(r.url);
        extras.push(e);
      }
    }
    return { updates, extras };
  }

  const api = { syncKey, displayTitle, sharableUrl, localItems, plan, MIN_POS, MAX_ITEMS };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.ContinueSync = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
