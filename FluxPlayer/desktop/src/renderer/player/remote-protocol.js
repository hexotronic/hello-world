// FluxLink-Fernsteuerung: Eingabe-Ereignisse (siehe docs/FluxLink.md). Läuft im Hauptprozess (Node) und in der Oberfläche.
(function (root) {
  'use strict';

  /** Sondertasten (Namen wie KeyboardEvent.key); einzelne Zeichen a–z, 0–9 usw. sind zusätzlich erlaubt. */
  const KEYS = [
    'Enter', 'Backspace', 'Tab', 'Escape', 'Delete', 'Insert', 'Home', 'End', 'PageUp', 'PageDown',
    'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Shift', 'Control', 'Alt', 'AltGraph', 'Meta', 'CapsLock',
    'ContextMenu', 'PrintScreen', 'Pause', 'NumLock', 'ScrollLock', ' ',
    'F1', 'F2', 'F3', 'F4', 'F5', 'F6', 'F7', 'F8', 'F9', 'F10', 'F11', 'F12',
    'AudioVolumeUp', 'AudioVolumeDown', 'AudioVolumeMute', 'MediaPlayPause', 'MediaTrackNext', 'MediaTrackPrevious'
  ];
  const NAV = ['back', 'home', 'recents', 'notifications'];
  const MAX_TEXT = 500;

  const num = (v) => (typeof v === 'number' && Number.isFinite(v) ? v : null);
  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));

  /**
   * Prüft ein Eingabe-Ereignis und bringt es in Normalform; null = ungültig.
   * Koordinaten x/y sind relativ zum geteilten Bildschirm (0..1), dx/dy bei 'rel' ebenso,
   * bei 'wheel' in Rastungen (1 = ein Mausrad-Klick, positiv = nach unten/rechts).
   */
  function normalizeEvent(e) {
    if (!e || typeof e !== 'object') return null;
    const x = num(e.x);
    const y = num(e.y);
    const pos = x !== null && y !== null ? { x: clamp(x, 0, 1), y: clamp(y, 0, 1) } : null;
    switch (e.t) {
      case 'move':
        return pos ? { t: 'move', ...pos } : null;
      case 'rel': {
        const dx = num(e.dx);
        const dy = num(e.dy);
        return dx === null || dy === null ? null : { t: 'rel', dx: clamp(dx, -1, 1), dy: clamp(dy, -1, 1) };
      }
      case 'down':
      case 'up': {
        const b = e.b === undefined ? 0 : e.b;
        if (b !== 0 && b !== 1 && b !== 2) return null;
        return { t: e.t, b, ...(pos || {}) };
      }
      case 'wheel': {
        const dx = num(e.dx) || 0;
        const dy = num(e.dy) || 0;
        if (!dx && !dy) return null;
        return { t: 'wheel', dx: clamp(dx, -50, 50), dy: clamp(dy, -50, 50), ...(pos || {}) };
      }
      case 'key': {
        const k = typeof e.key === 'string' ? e.key : '';
        const single = [...k].length === 1;
        if (!single && !KEYS.includes(k)) return null;
        return { t: 'key', key: single ? k.toLowerCase() : k, down: e.down !== false };
      }
      case 'text': {
        if (typeof e.s !== 'string' || !e.s) return null;
        // Steuerzeichen außer Zeilenumbruch/Tab entfernen
        const s = [...e.s.replace(/[\u0000-\u0008\u000b-\u001f\u007f]/g, '')].slice(0, MAX_TEXT).join('');
        return s ? { t: 'text', s } : null;
      }
      case 'nav':
        return NAV.includes(e.a) ? { t: 'nav', a: e.a } : null;
      default:
        return null;
    }
  }

  /** Zerlegt einen Datenstrom in Zeilen (NDJSON); unvollständige Reste bleiben bis zum nächsten Stück. */
  class LineSplitter {
    constructor(max = 64 * 1024) { this.rest = ''; this.max = max; this.dec = new TextDecoder(); }
    push(chunk) {
      const text = this.rest + (typeof chunk === 'string' ? chunk : this.dec.decode(chunk, { stream: true }));
      const lines = text.split('\n');
      this.rest = lines.pop();
      if (this.rest.length > this.max) throw new Error('Zeile zu lang');
      return lines.map((l) => l.trim()).filter(Boolean);
    }
  }

  /** Liest NDJSON-Zeilen und liefert gültige Ereignisse (auch mehrere je Zeile als Array). */
  function eventsFromLine(line) {
    let v;
    try { v = JSON.parse(line); } catch (_) { return []; }
    const list = Array.isArray(v) ? v : [v];
    return list.slice(0, 200).map(normalizeEvent).filter(Boolean);
  }

  /**
   * Tastendruck in der Ansicht -> Ereignisse. Druckbare Zeichen ohne Strg/Alt/Win werden als Text
   * geschickt (Tastaturlayout des Senders zählt), alles andere als Taste. AltGr-Zeichen (@, €, {) gelten als Text.
   */
  function keyboardEvents(ev, down) {
    const key = ev.key || '';
    const altGr = !!(ev.altGraph || (ev.getModifierState && ev.getModifierState('AltGraph')));
    const printable = [...key].length === 1;
    if (printable && (altGr || (!ev.ctrlKey && !ev.altKey && !ev.metaKey))) return down ? [{ t: 'text', s: key }] : [];
    if (key === 'Dead' || key === 'Unidentified' || key === 'Process') return [];
    const e = normalizeEvent({ t: 'key', key: key === 'OS' ? 'Meta' : key, down });
    return e ? [e] : [];
  }

  /** Inhaltsfläche eines Bildes mit object-fit: contain in einem Element (für Mauskoordinaten). */
  function containRect(box, w, h) {
    if (!w || !h || !box.width || !box.height) return { left: box.left, top: box.top, width: box.width, height: box.height };
    const k = Math.min(box.width / w, box.height / h);
    const cw = w * k;
    const ch = h * k;
    return { left: box.left + (box.width - cw) / 2, top: box.top + (box.height - ch) / 2, width: cw, height: ch };
  }

  /** Mausposition (clientX/Y) -> 0..1 im Inhalt; außerhalb wird auf den Rand begrenzt. */
  function relPos(rect, cx, cy) {
    return { x: clamp((cx - rect.left) / rect.width, 0, 1), y: clamp((cy - rect.top) / rect.height, 0, 1) };
  }

  const api = { KEYS, NAV, normalizeEvent, LineSplitter, eventsFromLine, keyboardEvents, containRect, relPos };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.RemoteProtocol = api;
})(typeof self !== 'undefined' ? self : this);
