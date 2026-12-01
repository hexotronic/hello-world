'use strict';
// Geteilter Bildschirm (ganzer Desktop, auch außerhalb der App) mit optionaler Fernsteuerung.
// Unabhängig von Electron: Aufnahme, Zustimmung, Hinweisfenster und Einspeisung werden von außen übergeben
// (main.js bzw. Tests).
const { EventEmitter } = require('events');
const { toCommands } = require('./inject-win');

const err = (status, message) => Object.assign(new Error(message), { status });

/**
 * options:
 *  server      FluxServer (createMirror/endMirror/mirrorUrl)
 *  capture     async ({hub, title}) -> {width, height, rect, stop()}  – nimmt den Bildschirm auf und füttert den Hub
 *  injector    () -> {start(), send(cmds), stop(), available}
 *  consent     async ({id, name}) -> true | false | 'timeout'        – Nutzer am geteilten Gerät fragen
 *  indicator   ({from, control, stop}) -> {close(), ping()}          – sichtbarer Hinweis „wird geteilt/gesteuert“;
 *                                                                    ping() = erneut zeigen (neuer Empfänger)
 *  name        () -> Gerätename
 */
class ScreenHost extends EventEmitter {
  constructor(options) {
    super();
    this.o = options;
    this.session = null;
    this.pending = false;
  }

  get active() { return !!this.session; }

  /** Gegenstelle bittet um Fernsteuerung (/api/remote). */
  async request(from) {
    if (this.session || this.pending) throw err(409, 'Dieser PC wird gerade schon geteilt.');
    this.pending = true;
    try {
      const ok = await this.o.consent({ id: from.id, name: from.name || 'Ein Gerät' });
      if (ok === 'timeout') throw err(408, 'Am PC hat niemand geantwortet (60 s). Tipp: Beim Erlauben „künftig ohne Nachfrage“ ankreuzen, dann geht es danach direkt vom Handy aus.');
      if (ok !== true) throw err(403, 'Die Fernsteuerung wurde am PC abgelehnt.');
      const s = await this.start({ from: from.name || 'Gerät', control: true, waitForViewer: true });
      return { key: s.key, control: s.control, title: s.title, note: s.control ? '' : 'Eingaben sind auf diesem PC nicht möglich.' };
    } finally {
      this.pending = false;
    }
  }

  /**
   * Teilen starten (selbst angestoßen oder nach Zustimmung). control = Eingaben der Empfänger annehmen.
   * Endet, wenn hier „Beenden“ gedrückt wird oder alle Empfänger weg sind.
   */
  async start({ from = '', control = false, waitForViewer = false } = {}) {
    if (this.session) await this.stop('neu');
    const { key, hub } = this.o.server.createMirror();
    const title = 'Bildschirm von ' + this.o.name();
    const s = { key, hub, from, control: false, title, injector: null, cap: null, indicator: null, had: false, timer: null, events: 0 };
    this.session = s;
    try {
      s.cap = await this.o.capture({ hub, title });
    } catch (e) {
      this.o.server.endMirror(key);
      this.session = null;
      throw err(500, 'Bildschirm-Aufnahme nicht möglich: ' + e.message);
    }
    if (control) {
      try {
        s.injector = this.o.injector().start();
        s.control = s.injector.available !== false;
      } catch (_) { s.injector = null; }
    }
    hub.onInput = (ev) => {
      if (!s.injector || this.session !== s) return;
      s.events++;
      s.injector.send(toCommands(ev, s.cap.rect));
      this.emit('input', ev);
    };
    // ohne Empfänger nicht ewig aufnehmen: 30 s auf den ersten warten, nach dem letzten 4 s Gnadenfrist
    const arm = (ms) => { clearTimeout(s.timer); s.timer = setTimeout(() => { if (this.session === s && hub.count === 0) this.stop('niemand schaut zu'); }, ms); };
    let last = 0;
    hub.on('clients', (n) => {
      if (n > 0) { s.had = true; clearTimeout(s.timer); } else if (s.had) arm(4000);
      // jemand hat sich (neu) verbunden -> Hinweis wieder kurz zeigen
      if (n > last && s.indicator && s.indicator.ping) { try { s.indicator.ping(); } catch (_) { /* egal */ } }
      last = n;
      this.emit('clients', n);
    });
    arm(waitForViewer ? 30000 : 60000);
    s.indicator = this.o.indicator ? this.o.indicator({ from, control: s.control, stop: () => this.stop('beendet') }) : null;
    this.emit('started', { key, control: s.control, from });
    return s;
  }

  async stop(reason = 'beendet') {
    const s = this.session;
    if (!s) return;
    this.session = null;
    clearTimeout(s.timer);
    try { if (s.injector) s.injector.stop(); } catch (_) { /* egal */ }
    try { if (s.cap) await s.cap.stop(); } catch (_) { /* egal */ }
    try { if (s.indicator) s.indicator.close(); } catch (_) { /* egal */ }
    this.o.server.endMirror(s.key);
    this.emit('stopped', { reason });
  }

  state() {
    const s = this.session;
    if (!s) return null;
    const st = { key: s.key, from: s.from, control: s.control, events: s.events, viewers: s.hub.count, width: s.cap && s.cap.width, height: s.cap && s.cap.height };
    if (s.injector && s.injector.commands) st.recent = s.injector.commands.slice(-30); // nur Aufzeichnung (Tests/Linux)
    return st;
  }
}

module.exports = { ScreenHost };
