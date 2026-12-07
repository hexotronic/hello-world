'use strict';
// FluxPlayer für Windows – Hauptprozess (Fenster, Einstellungen, FluxLink, Dateien, Downloads)
const { app, BrowserWindow, ipcMain, dialog, session, shell, Menu, powerSaveBlocker, desktopCapturer, screen, clipboard, nativeImage, safeStorage } = require('electron');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { Settings } = require('./settings');
const { MediaTool, readHeadTail } = require('./media/ffmpeg');
const TP = require('../renderer/player/transcode-plan');
const { Enhancer } = require('./media/enhance');
const extras = require('./player-extras');
const libScan = require('./library-scan');
const clips = require('./clip-export');
const convert = require('./convert');
const dlna = require('./dlna');
const { NasManager, isNas } = require('./nas');
const { GDrive, isGdrive } = require('./gdrive');
const { PartyHost, PartyClient } = require('./party');
const PartyP = require('../renderer/player/party-protocol');
const nasDiscover = require('./nas/discover');
const TranscodePlan = require('../renderer/player/transcode-plan');
const { PairingStore } = require('./lan/pairing');
const { FluxServer } = require('./lan/server');
const { Discovery, addressFor, localAddresses, vpnAdapters, meshAddresses, isMeshAddress } = require('./lan/discovery');
const { FolderLibrary } = require('./lan/library');
const ContinueSync = require('../renderer/player/continue-sync');
const { client, request: lanRequest } = require('./lan/client');
const MpvHook = require('../renderer/player/mpvhook');
const firewall = require('./firewall');
const { VpnMonitor } = require('./vpn');
const PF = require('../renderer/player/features');
const VPN_BLOCK = 'Kein VPN verbunden – Videos von Webseiten starten nur mit VPN (Einstellung „Web-Videos nur mit VPN“).';
const { ScreenHost } = require('./remote/host');
const { WinInjector, RecordingInjector } = require('./remote/inject-win');
const RP = require('../renderer/player/remote-protocol');

const VERSION = require('../../package.json').version;
// eigener Datenordner (Tests, portable Nutzung)
if (process.env.FLUX_USER_DATA) app.setPath('userData', process.env.FLUX_USER_DATA);
const userData = app.getPath('userData');
const settings = new Settings(path.join(userData, 'settings.json'));
const store = new PairingStore(path.join(userData, 'fluxlink.json'));
const upscalerDir = path.join(userData, 'upscalers');
const library = new FolderLibrary(() => settings.get('sharedFolders'));
let win = null;
let server = null; // FluxLink (LAN)
let localServer = null; // nur 127.0.0.1: eigene Wiedergabe lokaler Dateien
let discovery = null;
const isFile = (a) => { try { return !a.startsWith('-') && fs.statSync(a).isFile(); } catch (_) { return false; } };
let pendingOpen = process.argv.slice(1).filter(isFile);
const statusWaiters = new Map();
let statusSeq = 0;
let blocker = null;

function deviceName() {
  return settings.get('deviceName') || os.hostname() || 'Windows-PC';
}
function info() { return { name: deviceName(), platform: 'windows', version: VERSION }; }

// ------------------------------------------------------------------ FluxLink
async function startLan(force) {
  if (server || (!force && !settings.get('lanEnabled'))) return;
  server = new FluxServer({
    store, library, info, remote: (p) => remoteUrl(p), party: () => partyHost,
    onCast: async (p, from) => {
      if (!win) return false;
      win.webContents.send('lan:cast', { ...p, from: from.name });
      if (win.isMinimized()) win.restore();
      win.show(); win.focus();
      return true;
    },
    onControl: async (p) => { if (win) win.webContents.send('lan:control', p); },
    onRemote: (from) => screenHost.request(from),
    onMirror: async (p, from) => {
      if (!win) return false;
      win.webContents.send('lan:mirror', { ...p, from: from.name });
      if (win.isMinimized()) win.restore();
      win.show(); win.focus();
      return true;
    },
    continueList: () => continueItems(),
    getStatus: () => new Promise((resolve) => {
      if (!win) return resolve({ state: 'idle' });
      const id = ++statusSeq;
      const timer = setTimeout(() => { statusWaiters.delete(id); resolve({ state: 'idle' }); }, 1500);
      statusWaiters.set(id, (st) => { clearTimeout(timer); resolve(st); });
      win.webContents.send('lan:status-request', id);
    })
  });
  screenHost = createScreenHost();
  server.on('paired', (c) => {
    if (win) win.webContents.send('lan:paired', c);
    sendDevices();
    if (c.mutual && c.id) setTimeout(() => checkReach(String(c.id)).catch(() => {}), 300);
  });
  try {
    await server.start();
  } catch (e) {
    server = null;
    if (win) win.webContents.send('lan:error', 'Netzwerk-Dienst konnte nicht starten: ' + e.message);
    return;
  }
  // gekoppelte Geräte zusätzlich direkt anfragen – über Meshnet/Tailscale kommt kein Broadcast an
  discovery = new Discovery({ id: store.deviceId, hello: () => ({ ...info(), port: server.port }), unicast: () => store.peers().flatMap((p) => [p.host, ...(p.hosts || [])]) });
  discovery.on('change', () => sendDevices());
  discovery.on('error', () => {});
  try { await discovery.start(); } catch (_) { /* UDP gesperrt – manuell per IP geht weiter */ }
}

function stopLan() {
  if (partyHost && partyHost.active) { partyHost.end('Der Gastgeber hat FluxLink ausgeschaltet'); }
  if (screenHost) screenHost.stop('FluxLink aus');
  screenHost = null;
  if (discovery) discovery.stop();
  if (server) server.stop();
  discovery = null;
  server = null;
  sendDevices();
}

function devices() {
  const found = discovery ? discovery.list() : [];
  const paired = store.peers();
  const out = new Map();
  for (const p of found) {
    const known = store.peer(p.id);
    if (known && (known.host !== p.host || known.port !== p.port)) store.setPeer(p.id, { host: p.host, port: p.port, hosts: rememberHost(known, p.host) });
    const rc = reach.get(p.id);
    out.set(p.id, { id: p.id, name: p.name, platform: p.platform, host: p.host, port: p.port, online: true, paired: !!known, reachable: rc ? rc.ok : null });
  }
  for (const p of paired) if (!out.has(p.id)) out.set(p.id, { id: p.id, name: p.name, platform: p.platform, host: p.host, port: p.port, online: false, paired: true });
  return [...out.values()].sort((a, b) => (b.online - a.online) || a.name.localeCompare(b.name));
}

/** Bekannte Adressen eines Geräts (neueste zuerst), z. B. WLAN und Meshnet – damit es nach einem Neustart überall gefunden wird. */
function rememberHost(known, host) {
  return [...new Set([host, known.host, ...(known.hosts || [])].filter(Boolean))].slice(0, 4);
}

function sendDevices() { if (win) win.webContents.send('lan:devices', devices()); }

// Erreicht das andere Gerät diesen PC? (Windows-Firewall blockiert oft eingehende Verbindungen)
const reach = new Map(); // Geräte-ID -> {ok, error, at}
const MESH_HINT = 'Das Gerät erreicht diesen PC über Meshnet nicht. In NordVPN unter Meshnet bei diesem PC für das andere Gerät „Fernzugriff“ (eingehende Verbindungen) erlauben und im Netzwerk-Panel „Windows-Firewall freigeben“ klicken.';
const FIREWALL_HINT = 'Das Gerät erreicht diesen PC nicht – vermutlich blockiert die Windows-Firewall. Im Netzwerk-Panel auf „Windows-Firewall freigeben“ klicken.';

async function checkReach(id) {
  if (!server) return null;
  const t = peerTarget(id);
  const url = `http://${addressFor(t.host)}:${server.port}/api/info`;
  let r = null;
  try { r = await client.probe(t, url); } catch (e) { r = e.status === 401 ? null : { ok: false, error: 'Gerät antwortet nicht' }; }
  if (r) reach.set(id, { ok: !!r.ok, error: r.error || '', at: Date.now() });
  sendDevices();
  return r;
}

/** Vor Spiegeln/Senden lokaler Dateien: das andere Gerät muss diesen PC erreichen. */
async function requireReach(id) {
  const r = await checkReach(id);
  if (r && r.ok === false) {
    const vpn = vpnAdapters();
    if (isMeshAddress(peerTarget(id).host) || /\.nord\.?$/i.test(peerTarget(id).host)) throw new Error(MESH_HINT);
    throw new Error(vpn.length ? `Das Gerät erreicht diesen PC nicht – das VPN (${vpn.join(', ')}) blockiert das lokale Netz. In NordVPN „Unsichtbar im LAN“ ausschalten bzw. „LAN-Erkennung“ erlauben (oder FluxPlayer im Split-Tunneling ausnehmen); sonst „Windows-Firewall freigeben“.` : FIREWALL_HINT);
  }
}

/** „192.168.1.20“, „100.64.1.2:47821“, „pc-name.nord“ oder „http://…/“ -> {host, port} */
function parseHostInput(input) {
  const t = String(input || '').trim().replace(/^[a-z]+:\/\//i, '').replace(/\/.*$/, '');
  const [host, p] = t.split(':');
  return { host: (host || '').trim(), port: Number(p) || 47821 };
}

function syncContinueOn() { return settings.get('syncContinue') !== false && settings.get('history') !== false; }
/** Für /api/continue: hier angefangene (und kürzlich fertig gesehene) Videos */
function continueItems() {
  if (!syncContinueOn()) return [];
  return ContinueSync.localItems(settings.get(), (p) => library.idIfShared(p));
}

function peerTarget(id) {
  const p = store.peer(id);
  if (!p) throw new Error('Gerät ist nicht gekoppelt.');
  return { host: p.host, port: p.port, token: p.token };
}

async function withPeer(id, fn) {
  try {
    return await fn(peerTarget(id));
  } catch (e) {
    if (e.status === 401) { store.removePeer(id); sendDevices(); throw new Error('Kopplung abgelaufen – bitte neu koppeln.'); }
    throw e;
  }
}

// ------------------------------------------------------------------ Ganzer Bildschirm teilen / Fernsteuerung
let screenHost = null;
let capture = null; // laufende Bildschirm-Aufnahme {win, hub, stats, resolve, reject}
const inputs = new Map(); // Eingabekanäle zu fremden Bildschirmen (URL -> Kanal)

function createScreenHost() {
  const h = new ScreenHost({
    server,
    name: deviceName,
    consent: askRemoteConsent,
    capture: startCapture,
    injector: () => (process.platform === 'win32' ? new WinInjector() : new RecordingInjector()),
    indicator: showIndicator
  });
  const push = () => { if (win) win.webContents.send('screen:state', screenState()); };
  h.on('started', push);
  h.on('stopped', push);
  h.on('clients', push);
  return h;
}

function screenState() {
  const s = screenHost ? screenHost.state() : null;
  return s ? { ...s, stats: capture ? capture.stats : null } : null;
}

/**
 * Nutzer am PC fragen (bis 60 s), bevor ein anderes Gerät diesen PC sehen und steuern darf.
 * Geräte, für die „künftig ohne Nachfrage“ angekreuzt wurde, dürfen direkt (Liste im Netzwerk-Panel).
 * Liefert true, false oder 'timeout'.
 */
async function askRemoteConsent(from) {
  const forced = process.env.FLUX_TEST_REMOTE_CONSENT; // nur für automatische Tests
  const trusted = settings.get('remoteTrusted') || [];
  if (from.id && trusted.some((t) => t.id === from.id)) return true;
  if (forced) return forced === 'allow' ? true : forced === 'timeout' ? 'timeout' : false;
  const name = from.name || 'Ein Gerät';
  if (win) { if (win.isMinimized()) win.restore(); win.show(); win.flashFrame(true); }
  const abort = new AbortController();
  const timer = setTimeout(() => abort.abort(), 60000);
  try {
    const r = await dialog.showMessageBox(win && win.isVisible() ? win : undefined, {
      type: 'question', buttons: ['Ablehnen', 'Erlauben'], defaultId: 0, cancelId: 0, noLink: true, title: 'FluxPlayer – Fernsteuerung',
      message: `„${name}“ möchte diesen PC sehen und mit Maus und Tastatur steuern.`,
      detail: 'Nur erlauben, wenn du das selbst angefordert hast. Geteilt wird der ganze Hauptbildschirm (auch andere Programme). Beenden jederzeit über die Leiste oben am Bildschirm.',
      checkboxLabel: `„${name}“ künftig ohne Nachfrage erlauben (z. B. vom Sofa aus steuern)`,
      checkboxChecked: false,
      signal: abort.signal
    });
    if (abort.signal.aborted) return 'timeout';
    if (r.response === 1 && r.checkboxChecked && from.id) {
      settings.set({ remoteTrusted: [...trusted.filter((t) => t.id !== from.id), { id: from.id, name }] });
    }
    return r.response === 1;
  } catch (_) {
    return abort.signal.aborted ? 'timeout' : false;
  } finally {
    clearTimeout(timer);
    if (win) win.flashFrame(false);
  }
}

/** Hauptbildschirm in einem unsichtbaren Fenster aufnehmen und in den Hub kodieren. */
async function startCapture({ hub, title }) {
  const display = screen.getPrimaryDisplay();
  const sources = await desktopCapturer.getSources({ types: ['screen'], thumbnailSize: { width: 0, height: 0 } });
  const source = sources.find((s) => s.display_id === String(display.id)) || sources[0];
  if (!source) throw new Error('Kein Bildschirm gefunden.');
  const ses = session.fromPartition('flux-capture');
  ses.setDisplayMediaRequestHandler((_req, cb) => cb(process.platform === 'win32' ? { video: source, audio: 'loopback' } : { video: source }));
  const cw = new BrowserWindow({
    show: false, width: 320, height: 200, skipTaskbar: true,
    webPreferences: { preload: path.join(__dirname, 'capture-preload.js'), partition: 'flux-capture', contextIsolation: true, nodeIntegration: false, sandbox: true, backgroundThrottling: false }
  });
  const c = { win: cw, hub, stats: null };
  capture = c;
  const ready = new Promise((resolve, reject) => { c.resolve = resolve; c.reject = reject; });
  const needKey = () => { if (!cw.isDestroyed()) cw.webContents.send('capture:need-key'); };
  hub.on('need-key', needKey);
  const backlog = setInterval(() => { if (!cw.isDestroyed()) cw.webContents.send('capture:backlog', hub.backlog()); }, 500);
  const timeout = setTimeout(() => c.reject(new Error('Zeitüberschreitung beim Start der Aufnahme')), 20000);
  const stop = async () => {
    clearInterval(backlog);
    clearTimeout(timeout);
    hub.removeListener('need-key', needKey);
    if (capture === c) capture = null;
    if (!cw.isDestroyed()) cw.destroy();
  };
  cw.loadFile(path.join(__dirname, '../renderer/capture.html'), { query: { st: JSON.stringify(settings.get('stream') || {}), audio: '1', title } });
  let info;
  try { info = await ready; } catch (e) { await stop(); throw e; }
  clearTimeout(timeout);
  const b = display.bounds;
  const rect = process.platform === 'win32' ? screen.dipToScreenRect(null, b) : { x: Math.round(b.x * display.scaleFactor), y: Math.round(b.y * display.scaleFactor), width: Math.round(b.width * display.scaleFactor), height: Math.round(b.height * display.scaleFactor) };
  return { width: info.width, height: info.height, rect, stop };
}

const fromCapture = (e) => capture && !capture.win.isDestroyed() && e.sender === capture.win.webContents;
ipcMain.on('capture:ready', (e, info) => { if (fromCapture(e)) capture.resolve(info); });
ipcMain.on('capture:error', (e, msg) => {
  if (!fromCapture(e)) return;
  capture.reject(new Error(msg));
  if (screenHost && screenHost.active) {
    screenHost.stop('Aufnahme beendet');
    if (win) win.webContents.send('lan:error', 'Bildschirm teilen: ' + msg);
  }
});
ipcMain.on('capture:config', (e, cfg) => { if (fromCapture(e)) capture.hub.setConfig(cfg); });
ipcMain.on('capture:video', (e, ts, key, data) => { if (fromCapture(e)) capture.hub.video(ts, key, data); });
ipcMain.on('capture:audio', (e, ts, data) => { if (fromCapture(e)) capture.hub.audio(ts, data); });
ipcMain.on('capture:stats', (e, s) => { if (fromCapture(e)) capture.stats = s; });
ipcMain.on('screen:stop-click', () => { if (screenHost) screenHost.stop('beendet'); });

/**
 * Leiste oben am Bildschirm „… sieht/steuert diesen PC“ mit „Beenden“. Erscheint beim Start und bei jeder neuen
 * Verbindung und blendet sich nach „shareBannerSec“ Sekunden aus (0 = immer sichtbar); bleibt, solange die Maus darauf ist.
 */
let indicatorWin = null;
let indicatorCtl = null;
function showIndicator({ from, control }) {
  const wa = screen.getPrimaryDisplay().workArea;
  const w = 460;
  const iw = new BrowserWindow({
    x: Math.round(wa.x + (wa.width - w) / 2), y: wa.y + 8, width: w, height: 46, frame: false, resizable: false, minimizable: false, maximizable: false,
    alwaysOnTop: true, skipTaskbar: true, show: false, backgroundColor: '#1d1d22', title: 'FluxPlayer – Bildschirm wird geteilt',
    webPreferences: { preload: path.join(__dirname, 'capture-preload.js'), contextIsolation: true, nodeIntegration: false, sandbox: true }
  });
  iw.setAlwaysOnTop(true, 'screen-saver');
  // nicht mit aufnehmen: das andere Gerät sieht die Leiste nicht (Windows 10 2004+; ältere zeigen dort ein schwarzes Feld)
  iw.setContentProtection(true);
  // shareBannerSec: Sekunden sichtbar; 0 = immer; < 0 = aus (nur auf Wunsch über „Leiste einblenden“, dann 5 s)
  const raw = () => { const v = Number(settings.get('shareBannerSec')); return Number.isFinite(v) ? v : 5; };
  let forced = false;
  const sec = () => (raw() < 0 ? (forced ? 5 : -1) : raw());
  let timer = null;
  let hover = false;
  const arm = (ms) => {
    clearTimeout(timer);
    if (sec() === 0 || hover) return;
    timer = setTimeout(() => { if (!iw.isDestroyed() && !hover) iw.hide(); }, ms);
  };
  const show = (force = false) => {
    if (iw.isDestroyed()) return;
    forced = force;
    if (sec() < 0) return; // Leiste ausgeschaltet
    if (!iw.isVisible()) iw.showInactive();
    iw.webContents.send('indicator:ping', sec());
    arm(sec() * 1000);
  };
  let ready = false;
  iw.loadFile(path.join(__dirname, '../renderer/indicator.html'), { query: { from: from || '', control: control ? '1' : '0', sec: String(Math.max(0, sec())) } });
  iw.once('ready-to-show', () => { ready = true; show(); });
  indicatorWin = iw;
  indicatorCtl = {
    hover: (on) => { hover = on; if (on) clearTimeout(timer); else arm(2000); },
    ping: (force) => { if (ready) show(!!force); }
  };
  iw.on('closed', () => { clearTimeout(timer); if (indicatorWin === iw) { indicatorWin = null; indicatorCtl = null; } });
  return {
    close: () => { clearTimeout(timer); if (!iw.isDestroyed()) iw.destroy(); },
    ping: () => indicatorCtl && indicatorWin === iw && indicatorCtl.ping()
  };
}
ipcMain.on('indicator:hover', (e, on) => { if (indicatorWin && !indicatorWin.isDestroyed() && e.sender === indicatorWin.webContents && indicatorCtl) indicatorCtl.hover(!!on); });
ipcMain.on('screen:show-indicator', (e) => { if (win && e.sender === win.webContents && indicatorCtl) indicatorCtl.ping(true); });

// ------------------------------------------------------------------ Absturz-Wiederherstellung
let playSession = null; // zuletzt gemeldeter Wiedergabestand (Liste, Position, Pause)
let restoreSession = null; // nach einem Neuladen wiederherzustellen
// „FluxPlayer neu starten“ nach wiederholten Grafikabstürzen: Stand über den Neustart retten (höchstens 2 min alt)
const restoreFile = path.join(userData, 'restore.json');
try {
  const r = JSON.parse(fs.readFileSync(restoreFile, 'utf8'));
  if (r && Array.isArray(r.items) && r.items.length && Date.now() - (r.at || 0) < 120000) restoreSession = r;
} catch (_) { /* kein gespeicherter Stand */ }
try { fs.unlinkSync(restoreFile); } catch (_) { /* nichts zu löschen */ }
let recoverTimes = [];
let gpuCrashTimes = [];
function allowRecover() {
  const now = Date.now();
  recoverTimes = recoverTimes.filter((t) => now - t < 60000);
  if (recoverTimes.length >= 3) return false; // Absturzschleife: lieber stehen lassen
  recoverTimes.push(now);
  return true;
}
const recentGpuCrashes = () => { const now = Date.now(); gpuCrashTimes = gpuCrashTimes.filter((t) => now - t < 180000); return gpuCrashTimes.length; };
ipcMain.on('app:session', (e, s) => { if (win && e.sender === win.webContents) playSession = s && typeof s === 'object' ? s : null; });
// Grafikprozess abgestürzt (Treiber-Reset, z. B. durch ein riesiges Overlay): Fenster informieren, es baut sich neu auf
app.on('child-process-gone', (_e, d) => {
  if (d.type !== 'GPU' || d.reason === 'clean-exit') return;
  gpuCrashTimes.push(Date.now());
  if (win && !win.isDestroyed()) win.webContents.send('gpu:crashed', { reason: d.reason, recent: recentGpuCrashes() });
});

// ------------------------------------------------------------------ Fenster
let windowModes = null;
let boundsTimer = null;
function createWindow() {
  windowModes = new extras.WindowModes(screen);
  // zuletzt benutzte Fenstergröße und -position (nur wenn noch auf einem Bildschirm)
  const saved = extras.restoreBounds(settings.get('winBounds'), screen);
  win = new BrowserWindow({
    width: saved ? saved.width : 1280, height: saved ? saved.height : 760, ...(saved && saved.x !== undefined ? { x: saved.x, y: saved.y } : {}),
    minWidth: 640, minHeight: 400, backgroundColor: '#000000', title: 'FluxPlayer',
    icon: path.join(__dirname, '../../build/icon.png'),
    autoHideMenuBar: true,
    webPreferences: { preload: path.join(__dirname, 'preload.js'), contextIsolation: true, nodeIntegration: false, sandbox: true, backgroundThrottling: false }
  });
  Menu.setApplicationMenu(null);
  if (saved && saved.max) win.maximize();
  const saveBounds = () => {
    clearTimeout(boundsTimer);
    boundsTimer = setTimeout(() => { if (win && !win.isDestroyed() && !win.isFullScreen()) settings.set({ winBounds: windowModes.boundsToSave(win) }); }, 600);
  };
  for (const ev of ['resize', 'move', 'maximize', 'unmaximize']) win.on(ev, saveBounds);
  win.on('close', () => { if (!win.isFullScreen()) settings.set({ winBounds: windowModes.boundsToSave(win) }); });
  win.loadFile(path.join(__dirname, '../renderer/index.html'));
  win.on('closed', () => { win = null; });
  win.webContents.setWindowOpenHandler(({ url }) => { if (/^https?:/.test(url)) shell.openExternal(url); return { action: 'deny' }; });
  win.webContents.on('will-navigate', (e) => e.preventDefault());
  // Oberfläche abgestürzt (weißes Fenster): neu laden und an derselben Stelle weiterspielen – aber nicht endlos
  win.webContents.on('render-process-gone', (_e, d) => {
    if (d.reason === 'clean-exit') return;
    if (!allowRecover()) return;
    restoreSession = { ...(playSession || {}), reason: 'renderer' };
    setTimeout(() => { if (win && !win.isDestroyed()) win.webContents.reload(); }, 300);
  });
  win.on('enter-full-screen', () => win.webContents.send('window:fullscreen', true));
  win.on('leave-full-screen', () => win.webContents.send('window:fullscreen', false));
}

app.commandLine.appendSwitch('autoplay-policy', 'no-user-gesture-required');
// NvidiaVpSuperResolution: RTX Video Super Resolution des NVIDIA-Treibers für direkt angezeigte Videos (Modus „RTX Video“)
app.commandLine.appendSwitch('enable-features', 'PlatformHEVCDecoderSupport,NvidiaVpSuperResolution');
// Tonspuren wählbar (video.audioTracks) – mehrsprachige MKV/MP4
app.commandLine.appendSwitch('enable-blink-features', 'AudioVideoTracks');
// Nach einem Absturz des Grafiktreibers sperrt Chromium sonst WebGL für die App – die Frame-Generierung käme erst nach
// einem Neustart zurück. Der Player stellt seinen Kontext selbst wieder her (webglcontextlost/-restored).
app.disableDomainBlockingFor3DAPIs();

const single = app.requestSingleInstanceLock();
if (!single) app.quit();
app.on('second-instance', (_e, argv) => {
  const files = argv.slice(1).filter(isFile);
  if (win) {
    if (files.length) win.webContents.send('open-files', files);
    if (win.isMinimized()) win.restore();
    win.focus();
  }
});

app.whenReady().then(async () => {
  // Internet-Videos ohne CORS-Freigabe: Antwort-Header ergänzen, damit WebGL die Bilder lesen darf
  session.defaultSession.webRequest.onHeadersReceived((details, cb) => {
    const h = { ...details.responseHeaders };
    for (const k of Object.keys(h)) if (k.toLowerCase() === 'access-control-allow-origin') delete h[k];
    h['Access-Control-Allow-Origin'] = ['*'];
    cb({ responseHeaders: h });
  });
  // „Web-Videos nur mit VPN“: ohne VPN gar keine Verbindung zu Internet-Adressen – geprüft vor jedem Verbindungsaufbau
  // (Video, Stream-Teile, Webseiten), Heimnetz/Mesh-VPN/Dateien ausgenommen
  session.defaultSession.webRequest.onBeforeRequest({ urls: ['http://*/*', 'https://*/*', 'ws://*/*', 'wss://*/*'] }, (details, cb) => {
    if (!settings.get('vpnOnlyWeb') || !PF.isWebSource(details.url)) return cb({});
    vpnAllowsWeb().then((ok) => {
      if (!ok) vpnBlocked++;
      cb(ok ? {} : { cancel: true });
    }, () => cb({ cancel: true }));
  });
  createWindow();
  startVpn();
  await startLan();
});
app.on('window-all-closed', () => { settings.flush(); if (converter) converter.shutdown(); if (enhancer) enhancer.shutdown(); if (mediaTool) mediaTool.stopAll(); for (const ch of inputs.values()) ch.close(); stopLan(); if (localServer) localServer.stop(); if (nasMgr) nasMgr.close(); if (gdMgr) gdMgr.close(); if (partyClient) partyClient.leave().catch(() => {}); app.quit(); });

// ------------------------------------------------------------------ VPN-Status (solange FluxPlayer offen ist)
let vpnMon = null;
function startVpn() {
  // Test-Haken: FLUX_TEST_IFACES=<JSON-Datei> liest die Netzwerkverbindungen aus dieser Datei (VPN an/aus simulieren)
  const fake = process.env.FLUX_TEST_IFACES;
  vpnMon = new VpnMonitor(fake ? { interfaces: () => JSON.parse(fs.readFileSync(fake, 'utf8')), descriptions: async () => ({}), interval: 400 } : {});
  vpnMon.on('change', (st, how) => { if (win && !win.isDestroyed()) win.webContents.send('vpn:changed', st, how); });
  vpnMon.start();
}

// ------------------------------------------------------------------ IPC
/** NVIDIA-Karte vorhanden? RTX (Tensor-Kerne, ab 20er-Serie) laut Name; ohne Namen unbekannt (null). */
function gpuSummary(devices) {
  const nv = devices.find((d) => d.vendorId === 0x10de);
  const name = nv ? String(nv.deviceString || '') : '';
  return { nvidia: !!nv, rtx: nv ? (name ? /\bRTX\b/i.test(name) : null) : false, name, nvidiaActive: !!(nv && nv.active) };
}

const handle = (ch, fn) => ipcMain.handle(ch, async (_e, ...args) => fn(...args));
handle('vpn:state', () => (vpnMon ? vpnMon.check() : { on: false, list: [], label: '', since: 0 }));
handle('vpn:blocked', () => vpnBlocked);
let vpnBlocked = 0; // Zähler verweigerter Verbindungen (Anzeige, Tests)
/** Jetzt gerade ein VPN verbunden? (liest die Netzwerkverbindungen frisch – nicht nur den letzten Stand) */
async function vpnAllowsWeb() { return !!(vpnMon && (await vpnMon.check()).on); }
/** Hauptprozess (FFmpeg, yt-dlp): Web-Adressen ohne VPN gar nicht erst öffnen */
async function vpnGuard(src) {
  if (settings.get('vpnOnlyWeb') && PF.isWebSource(String(src || '')) && !(await vpnAllowsWeb())) { vpnBlocked++; throw new Error(VPN_BLOCK); }
}

// Kompatibilitätsmodus (AVI, WMV, FLV, TS, MPEG, AC3/DTS …) über FFmpeg
let mediaTool = null;
const media = () => {
  if (mediaTool) return mediaTool;
  mediaTool = new MediaTool(app.getPath('userData'));
  mediaTool.resolve = (f) => (isRemote(f) ? remoteUrl(f) : f); // NAS-/Drive-Dateien liest FFmpeg über die lokale Brücke
  return mediaTool;
};
handle('media:status', () => media().refresh());
handle('media:probe', async (file, opts) => { await vpnGuard(file); return media().available ? media().probe(file, opts || {}) : null; });
handle('media:open', async (file, plan) => { await vpnGuard(file); return media().open(file, plan); });
handle('media:close', (url) => media().close(url));
// ohne FFmpeg: Codecs aus Kopf/Ende der Datei, damit statt schwarzem Bild/stummem Ton ein klarer Hinweis kommt
handle('media:sniff', async (file) => {
  const f = String(file || '');
  try {
    await vpnGuard(f);
    const src = isRemote(f) ? await remoteUrl(f) : f;
    return TP.sniff(...(await readHeadTail(src)));
  } catch (_) { return []; }
});
handle('media:download', () => media().download((p) => { if (win) win.webContents.send('media:download-progress', p); }));

// „Video verbessern“: KI-Hochrechnung vorab (Real-ESRGAN / Real-CUGAN über Vulkan)
let enhancer = null;
const enh = () => {
  if (!enhancer) {
    enhancer = new Enhancer(media(), app.getPath('userData'), process.env.FLUX_OUT_DIR || path.join(app.getPath('videos'), 'FluxPlayer'));
    enhancer.on('progress', (v) => { if (win) win.webContents.send('enhance:progress', v); });
  }
  return enhancer;
};
// Grafikkarte (für den Modus „NVIDIA RTX Video“). FLUX_FAKE_GPU simuliert eine Karte in Tests.
handle('gpu:info', async () => {
  if (process.env.FLUX_FAKE_GPU) return gpuSummary([{ vendorId: 0x10de, active: true, deviceString: process.env.FLUX_FAKE_GPU }]);
  // „basic“ ist kurz nach dem Start manchmal noch leer – dann die vollständige Abfrage (wartet auf den GPU-Prozess)
  for (const level of ['basic', 'complete']) {
    try { const s = gpuSummary((await app.getGPUInfo(level)).gpuDevice || []); if (s.nvidia || level === 'complete') return s; } catch (_) { /* nächste Stufe */ }
  }
  return gpuSummary([]);
});
// GPU-Prozess neu gestartet oder Infos ergänzt (z. B. nach Treiber-Reset): Fenster neu prüfen lassen
app.on('gpu-info-update', () => { for (const w of BrowserWindow.getAllWindows()) if (!w.isDestroyed()) w.webContents.send('gpu:changed'); });
// Diagnose für „NVIDIA RTX Video“: Treiber, Overlays (DirectComposition), Hardware-Dekodierung je Codec
handle('gpu:diag', async () => {
  let info = {};
  try { info = await app.getGPUInfo('complete'); } catch (_) { /* egal */ }
  const devices = info.gpuDevice || [];
  const nv = devices.find((d) => d.vendorId === 0x10de);
  const fake = process.env.FLUX_FAKE_GPU;
  const dv = fake ? (process.env.FLUX_FAKE_DRIVER || '32.0.15.6094') : nv ? String(nv.driverVersion || '') : '';
  // Windows-Treiberversion 32.0.15.6094 -> NVIDIA 560.94
  const parts = dv.split('.').map(Number);
  const nvidiaDriver = parts.length === 4 && parts.every(Number.isFinite) ? ((parts[2] % 10) * 10000 + parts[3]) / 100 : null;
  const ov = info.overlayInfo || (info.auxAttributes && info.auxAttributes.overlayInfo) || null;
  const profiles = (info.videoDecodeAcceleratorSupportedProfile || []).map((p) => String(p.profile || '').toLowerCase());
  let status = {};
  try { status = app.getGPUFeatureStatus(); } catch (_) { /* egal */ }
  return {
    nvidiaDriver, overlays: ov ? { directComposition: ov.directComposition, supportsOverlays: ov.supportsOverlays, nv12: ov.nv12OverlaySupport } : null,
    decodeProfiles: profiles, videoDecode: status.video_decode || null, compositing: status.gpu_compositing || null
  };
});
handle('enhance:status', () => { media().refresh(); return enh().status(); });
handle('enhance:plan', async (source, opts) => { await vpnGuard(source); return enh().preview(source, opts || {}); });
handle('enhance:download', (tool) => enh().download(tool, (p) => { if (win) win.webContents.send('enhance:download-progress', { tool, p }); }));
handle('enhance:start', async (file, opts) => {
  // „Web-Videos nur mit VPN“: auch das Vorberechnen aus Links (yt-dlp/FFmpeg) erst mit VPN
  await vpnGuard(file);
  return enh().start(file, opts || {});
});
handle('enhance:cancel', () => enh().cancel());
handle('enhance:pause', () => enh().pause());
handle('enhance:resume', (id) => enh().resume(String(id || '')));
handle('enhance:discard', (id) => enh().discard(String(id || '')));
// Vorschau während der Berechnung: fertige Abschnitte und Ton
handle('enhance:segment', (id, i) => enh().segment(id, i));
handle('enhance:audio', (id, from, to, withInit) => enh().audio(id, from, to, withInit));
handle('enhance:reveal', (file) => { if (file && fs.existsSync(file)) shell.showItemInFolder(file); });

handle('app:info', () => { const restore = restoreSession; restoreSession = null; return { version: VERSION, platform: process.platform, pending: pendingOpen.splice(0), restore, gpuCrashes: recentGpuCrashes() }; });
// Oberfläche bekommt nach einem Grafikabsturz keinen WebGL-Kontext zurück: Fenster neu laden, Wiedergabe wiederherstellen
handle('app:relaunch', (session) => {
  const s = session && typeof session === 'object' ? session : playSession;
  try { if (s && Array.isArray(s.items) && s.items.length) fs.writeFileSync(restoreFile, JSON.stringify({ ...s, reason: 'relaunch', at: Date.now() })); } catch (_) { /* ohne Fortsetzen neu starten */ }
  setTimeout(() => { app.relaunch(); app.exit(0); }, 50);
  return true;
});
handle('app:recover', (reason) => {
  if (!win || win.isDestroyed() || !allowRecover()) return false;
  restoreSession = { ...(playSession || {}), reason: String(reason || 'gpu') };
  setTimeout(() => { if (win && !win.isDestroyed()) win.webContents.reload(); }, 100);
  return true;
});
handle('settings:get', () => settings.get());
handle('settings:set', (patch) => {
  const before = settings.get();
  const after = settings.set(patch);
  if ('lanEnabled' in patch && patch.lanEnabled !== before.lanEnabled) { if (patch.lanEnabled) startLan(); else stopLan(); }
  if ('sharedFolders' in patch) library.invalidate();
  if ('deviceName' in patch && discovery) discovery.announce('hello');
  return after;
});
handle('window:fullscreen', (on) => { if (win) win.setFullScreen(on === undefined ? !win.isFullScreen() : !!on); return win ? win.isFullScreen() : false; });
handle('window:title', (t) => { if (win) win.setTitle(t ? `${t} – FluxPlayer` : 'FluxPlayer'); });
handle('power:keepAwake', (on) => {
  if (on && blocker === null) blocker = powerSaveBlocker.start('prevent-display-sleep');
  if (!on && blocker !== null) { powerSaveBlocker.stop(blocker); blocker = null; }
});
handle('dialog:openFolderVideos', async () => {
  const r = await dialog.showOpenDialog(win, { properties: ['openDirectory'] });
  if (r.canceled || !r.filePaths[0]) return null;
  return { dir: r.filePaths[0], files: extras.listVideos(r.filePaths[0], TranscodePlan.VIDEO_EXT) };
});
handle('dialog:openFiles', async () => {
  const r = await dialog.showOpenDialog(win, {
    properties: ['openFile', 'multiSelections'],
    filters: [{ name: 'Videos und Musik', extensions: [...new Set([...TranscodePlan.NATIVE_EXT, ...TranscodePlan.FFMPEG_EXT, 'm3u', 'm3u8'])] }, { name: 'Alle Dateien', extensions: ['*'] }]
  });
  return r.canceled ? [] : r.filePaths;
});
handle('dialog:openSubtitle', async () => {
  const r = await dialog.showOpenDialog(win, { properties: ['openFile'], filters: [{ name: 'Untertitel', extensions: extras.SUB_EXT }] });
  if (r.canceled || !r.filePaths[0]) return null;
  return extras.readSubtitle(r.filePaths[0]);
});
// Player-Extras: Untertitel neben dem Video, eingebettete Untertitel, Ordner, Vorschaubilder, Schnappschüsse, Mini-Player
const thumbs = new extras.Thumbs(path.join(userData, 'thumbs'));
handle('files:subtitlesFor', (file) => (isRemote(file) ? rem(file).subtitlesFor(String(file)) : isFile(String(file)) ? extras.findSubtitles(String(file)) : []));
handle('files:readSubtitle', async (file) => {
  if (!isRemote(file)) return extras.readSubtitle(String(file));
  if (!extras.SUB_EXT.includes(TranscodePlan.extOf(String(file)))) throw new Error('Keine Untertiteldatei');
  return { name: path.basename(String(file)), path: String(file), format: TranscodePlan.extOf(String(file)), text: extras.decodeText(await rem(file).readFile(String(file), 20 << 20)) };
});
handle('files:listVideos', (dir) => extras.listVideos(String(dir), TranscodePlan.VIDEO_EXT));
handle('media:extractSubtitle', async (file, index, codec) => {
  await vpnGuard(file);
  if (!media().available) throw new Error('Eingebettete Untertitel brauchen den Kompatibilitätsmodus (FFmpeg)');
  return Promise.resolve(isRemote(file) ? remoteUrl(String(file)) : String(file)).then((f) => extras.extractSubtitle(media().loc.ffmpeg, f, index, codec));
});
// Mediathek: Ordner durchsuchen, abgelegte Ordner auflösen, Vorschaubilder per FFmpeg (für AVI & Co.)
handle('library:scan', async (folders) => {
  const all = Array.isArray(folders) ? folders.map(String) : [];
  const r = await libScan.scanFolders(all.filter((f) => !isRemote(f)), TranscodePlan.VIDEO_EXT);
  // NAS-/Drive-Ordner (nas://…, gdrive://…) übers Netz durchsuchen; nicht erreichbar = wie ein fehlender Ordner
  for (const root of all.filter(isRemote)) {
    try {
      for (const x of await rem(root).scan(root, { max: 5000 })) r.items.push({ path: x.src, name: x.name.replace(/\.[^.]+$/, ''), dir: x.folder, root, size: x.size, mtime: x.mtime });
    } catch (_) { r.missing.push(root); }
  }
  return r;
});
handle('files:expand', (paths) => libScan.expandPaths(Array.isArray(paths) ? paths.map(String) : [], TranscodePlan.VIDEO_EXT));
handle('library:thumb', async (file) => {
  if (!media().available || !(isFile(String(file)) || isRemote(file))) return null;
  const r = await libScan.ffmpegThumb(media().loc, isRemote(file) ? await remoteUrl(String(file)) : String(file));
  thumbs.save(String(file), r.dataUrl);
  return r;
});
// Ausschnitt speichern (MP4/GIF/Ton) und Wiedergabeliste als M3U
/** Speichern-Dialog; für automatische Tests (FLUX_SAVE_TO) ohne Dialog direkt in diesen Ordner */
function saveDialog(o) {
  if (process.env.FLUX_SAVE_TO) return Promise.resolve({ canceled: false, filePath: path.join(process.env.FLUX_SAVE_TO, path.basename(o.defaultPath)) });
  return dialog.showSaveDialog(win, o);
}
let clipExporter = null; // nach app ready (braucht userData)
const clipper = () => clipExporter || (clipExporter = new clips.ClipExporter(path.join(app.getPath('userData'), 'clip-pending.json')));
// Medienserver im Heimnetz (DLNA/UPnP)
const httpUrl = (u) => /^https?:\/\//i.test(String(u || ''));
const dlnaServer = (s) => {
  if (!s || !httpUrl(s.controlUrl)) throw new Error('Ungültiger Medienserver');
  return { id: String(s.id || ''), name: String(s.name || ''), controlUrl: String(s.controlUrl), serviceType: String(s.serviceType || dlna.CONTENT_DIRECTORY) };
};
handle('dlna:discover', async () => {
  // Test-Haken: FLUX_DLNA_TARGETS="127.0.0.1:1900,…" fragt nur diese Adressen (ohne Multicast)
  const targets = String(process.env.FLUX_DLNA_TARGETS || '').split(',').filter(Boolean).map((t) => { const [address, port] = t.split(':'); return { address, port: Number(port) || 1900 }; });
  const found = await dlna.discover({
    timeout: Number(process.env.FLUX_DLNA_TIMEOUT) || 3500, targets, multicast: targets.length ? false : undefined,
    onServer: (srv) => { if (win) win.webContents.send('dlna:found', srv); }
  });
  // von Hand hinzugefügte Server (z. B. über VPN/Meshnet, wo die Suche nicht hinkommt) ebenfalls prüfen
  const known = (settings.get('dlnaManual') || []).filter((m) => !found.some((f) => f.location === m.location));
  const again = await Promise.allSettled(known.map((m) => dlna.describe(m.location, { timeout: 2500 })));
  for (const r of again) if (r.status === 'fulfilled' && !found.some((f) => f.id === r.value.id)) { found.push(r.value); if (win) win.webContents.send('dlna:found', r.value); }
  return found;
});
handle('dlna:add', async (input) => {
  const srv = await dlna.describeManual(input);
  const list = (settings.get('dlnaManual') || []).filter((m) => m.id !== srv.id);
  settings.set({ dlnaManual: [...list, { id: srv.id, name: srv.name, location: srv.location }].slice(-20) });
  return srv;
});
handle('dlna:forget', (id) => { settings.set({ dlnaManual: (settings.get('dlnaManual') || []).filter((m) => m.id !== id) }); });
handle('dlna:browse', (server, objectId) => dlna.browseAll(dlnaServer(server), String(objectId || '0'), { max: 5000 }));
handle('dlna:text', async (url) => {
  if (!httpUrl(url)) throw new Error('Ungültige Adresse');
  const r = await dlna.request(url, { timeout: 8000 });
  if (r.status !== 200) throw new Error(`HTTP ${r.status}`);
  return r.body.slice(0, 4 * 1024 * 1024);
});

handle('clip:export', async (opts) => {
  if (!media().available) throw new Error('Ausschnitte speichern braucht den Kompatibilitätsmodus (FFmpeg)');
  const file = String((opts || {}).file || '');
  if (!isFile(file) && !isRemote(file)) throw new Error('Nur lokale Dateien, NAS- und Drive-Dateien');
  const ext = clips.outExt(opts.format, file);
  const fmt = (t) => { const s = Math.floor(t); return `${Math.floor(s / 3600) ? Math.floor(s / 3600) + '-' : ''}${String(Math.floor(s / 60) % 60).padStart(2, '0')}-${String(s % 60).padStart(2, '0')}`; };
  let base = path.basename(file, path.extname(file));
  if (isRemote(file)) { try { base = decodeURIComponent(base); } catch (_) { /* wie es ist */ } }
  const name = `${base} (${fmt(opts.start)} bis ${fmt(opts.end)}).${ext}`.replace(/[\\/:*?"<>|]+/g, '_');
  const dir = opts.format === 'gif' ? app.getPath('pictures') : app.getPath('videos');
  const r = await saveDialog({ defaultPath: path.join(dir, name), filters: [{ name: clips.FORMATS[opts.format] ? clips.FORMATS[opts.format].label : 'Video', extensions: [ext] }] });
  if (r.canceled || !r.filePath) return null;
  if (path.resolve(r.filePath) === path.resolve(file)) throw new Error('Bitte einen anderen Dateinamen wählen');
  const input = isRemote(file) ? await remoteUrl(file) : file;
  return clipper().run(media().loc.ffmpeg, { ...opts, file, input }, r.filePath, (f) => { if (win) win.webContents.send('clip:progress', f); });
});
handle('clip:cancel', () => clipper().cancel());
// nach einem Absturz: unterbrochenes Speichern (halbe Datei ist schon gelöscht) einmal zum Wiederholen anbieten
handle('clip:pending', () => clipper().takePending());
handle('clip:redo', () => {
  if (!media().available) throw new Error('Ausschnitte speichern braucht den Kompatibilitätsmodus (FFmpeg)');
  const p = clipper().offer;
  return Promise.resolve(p && isRemote(p.file) ? remoteUrl(p.file) : undefined)
    .then((input) => clipper().redo(media().loc.ffmpeg, (f) => { if (win) win.webContents.send('clip:progress', f); }, input));
});
// Umwandeln & verkleinern (Stapel)
let converter = null;
function getConverter() {
  if (converter) return converter;
  const m = media();
  if (!m.available) throw new Error('Umwandeln braucht FFmpeg (Kompatibilitätsmodus)');
  const pick = convert.encoderPicker(m.loc.ffmpeg);
  converter = new convert.Converter({
    ffmpeg: m.loc.ffmpeg,
    ffprobe: m.loc.ffprobe,
    probe: (f) => m.probe(f, { deinterlace: false }),
    encoder: (codec, hw) => (process.env.FLUX_CONVERT_SW ? Promise.resolve(convert.SW[codec]) : pick(codec, hw)),
    // Quellen auf dem NAS: über die Brücke lesen, Größe/Datum übers Netz, Ergebnis lokal speichern
    resolve: (f) => remoteUrl(f),
    stat: (f) => rem(f).stat(f),
    remoteOutDir: path.join(app.getPath('videos'), 'FluxPlayer')
  }, app.getPath('userData'));
  converter.on('update', (list) => { if (win && !win.isDestroyed()) win.webContents.send('convert:update', list); });
  return converter;
}
/** Zwischenstand vom letzten Mal (Absturz/Beenden)? Dann die Warteschlange gleich laden, damit sie sichtbar ist */
function savedConvertQueue() {
  try { return JSON.parse(fs.readFileSync(path.join(app.getPath('userData'), 'convert', 'queue.json'), 'utf8')).jobs.length > 0; } catch (_) { return false; }
}
handle('convert:info', () => {
  const m = media();
  if (!converter && m.available && savedConvertQueue()) getConverter();
  return { available: m.available, presets: convert.PRESETS, jobs: converter ? converter.list() : [], seg: convert.SEG };
});
handle('convert:add', (files, opts) => {
  const list = (Array.isArray(files) ? files : []).map(String).filter((f) => isFile(f) || isRemote(f));
  if (!list.length) throw new Error('Keine Dateien zum Umwandeln');
  const o = opts || {};
  const clean = {
    preset: convert.PRESETS[o.preset] ? o.preset : 'compat',
    quality: ['best', 'high', 'small'].includes(o.quality) ? o.quality : 'high',
    height: [0, 2160, 1440, 1080, 720, 480].includes(Number(o.height)) ? Number(o.height) : 0,
    targetMB: Math.max(1, Math.min(100000, Number(o.targetMB) || 25)),
    hw: o.hw !== false,
    outDir: typeof o.outDir === 'string' && o.outDir && fs.existsSync(o.outDir) ? o.outDir : ''
  };
  return getConverter().add(list, clean);
});
handle('convert:list', () => (converter ? converter.list() : []));
handle('convert:cancel', (id) => (converter ? (id ? converter.cancel(String(id)) : converter.cancelAll()) : false));
handle('convert:remove', (id) => { if (converter) converter.remove(id ? String(id) : undefined); return true; });
handle('convert:pause', () => (converter ? converter.pause() : false));
handle('convert:resume', (id) => (converter ? converter.resume(id ? String(id) : undefined) : false));
handle('dialog:savePlaylist', async (items) => {
  const list = (Array.isArray(items) ? items : []).filter((x) => x && x.src);
  if (!list.length) return null;
  const r = await saveDialog({ defaultPath: path.join(app.getPath('videos'), 'Wiedergabeliste.m3u8'), filters: [{ name: 'Wiedergabeliste', extensions: ['m3u8', 'm3u'] }] });
  if (r.canceled || !r.filePath) return null;
  const text = '#EXTM3U\n' + list.map((x) => `#EXTINF:-1,${String(x.title || '').replace(/[\r\n]+/g, ' ')}\n${x.src}`).join('\n') + '\n';
  fs.writeFileSync(r.filePath, text, 'utf8');
  return r.filePath;
});
handle('thumbs:save', (key, dataUrl) => thumbs.save(key, dataUrl));
handle('thumbs:get', (keys) => thumbs.get(keys));
handle('thumbs:remove', (key) => thumbs.remove(key));
handle('snapshot:save', (dataUrl, name) => {
  const dir = path.join(app.getPath('pictures'), 'FluxPlayer');
  fs.mkdirSync(dir, { recursive: true });
  const safe = String(name || 'FluxPlayer.png').replace(/[\\/:*?"<>|]+/g, '_').slice(0, 120);
  const ext = path.extname(safe) || '.png';
  let file = path.join(dir, path.basename(safe, ext) + ext);
  for (let i = 2; fs.existsSync(file) && i < 1000; i++) file = path.join(dir, `${path.basename(safe, ext)} (${i})${ext}`);
  fs.writeFileSync(file, Buffer.from(String(dataUrl).split(',')[1], 'base64'));
  return file;
});
handle('clipboard:image', (dataUrl) => { clipboard.writeImage(nativeImage.createFromDataURL(String(dataUrl))); return true; });
handle('shell:showItem', (file) => { if (fs.existsSync(String(file))) shell.showItemInFolder(String(file)); });
handle('window:mini', (on, aspect) => {
  const r = windowModes.setMini(win, !!on, Number(aspect));
  if (win) win.webContents.send('window:mini', r);
  return r;
});
handle('window:onTop', (on) => {
  if (!win) return false;
  if (windowModes.mini) return true; // der Mini-Player bleibt oben
  win.setAlwaysOnTop(!!on, on ? 'floating' : undefined);
  return win.isAlwaysOnTop();
});
handle('dialog:openFolder', async () => {
  const r = await dialog.showOpenDialog(win, { properties: ['openDirectory'] });
  return r.canceled ? null : r.filePaths[0];
});
handle('dialog:saveSnapshot', async (dataUrl, name) => {
  const r = await dialog.showSaveDialog(win, { defaultPath: path.join(app.getPath('pictures'), name || 'FluxPlayer.png'), filters: [{ name: 'PNG', extensions: ['png'] }] });
  if (r.canceled || !r.filePath) return null;
  fs.writeFileSync(r.filePath, Buffer.from(String(dataUrl).split(',')[1], 'base64'));
  return r.filePath;
});
handle('files:siblings', (file) => {
  // weitere Videos im selben Ordner (für Weiter/Zurück) – auch auf dem NAS
  if (isRemote(file)) return rem(file).siblings(String(file)).catch(() => [String(file)]);
  try {
    const dir = path.dirname(file);
    return fs.readdirSync(dir).filter((f) => TranscodePlan.VIDEO_EXT.includes(TranscodePlan.extOf(f)))
      .sort((a, b) => a.localeCompare(b, 'de', { numeric: true })).map((f) => path.join(dir, f));
  } catch (_) { return [file]; }
});
handle('files:readPlaylist', (file) => {
  const text = fs.readFileSync(file, 'utf8');
  const base = path.dirname(file);
  return text.split(/\r?\n/).map((l) => l.trim()).filter((l) => l && !l.startsWith('#'))
    .map((l) => (/^[a-z]+:\/\//i.test(l) ? l : path.resolve(base, l)));
});
// lokale Datei über einen nur lokal erreichbaren Server abspielen (Range-Anfragen, WebGL-tauglich)
handle('files:url', async (file) => {
  if (isRemote(file)) return remoteUrl(String(file));
  if (!localServer) {
    localServer = new FluxServer({ store, library: null, info, port: 0, host: '127.0.0.1', remote: (p) => remoteUrl(p) });
    await localServer.start();
  }
  return localServer.shareUrl(localServer.shareFile(file, path.basename(file)), '127.0.0.1');
});

// NAS (UGREEN & Co.): einrichten, suchen, durchsuchen – Dateien laufen als nas://… durch den ganzen Player
let nasMgr = null;
/** Schlüsselspeicher in einer eigenen Datei (Windows: per DPAPI ans Benutzerkonto gebunden) */
function secretFile(name) {
  const file = path.join(app.getPath('userData'), name);
  let data = {};
  try { data = JSON.parse(fs.readFileSync(file, 'utf8')) || {}; } catch (_) { data = {}; }
  const save = () => { const tmp = file + '.tmp'; fs.writeFileSync(tmp, JSON.stringify(data)); fs.renameSync(tmp, file); };
  const canEncrypt = () => { try { return safeStorage.isEncryptionAvailable(); } catch (_) { return false; } };
  return {
    // Windows: per DPAPI an das Benutzerkonto gebunden verschlüsselt
    get: (id) => {
      const v = data[id];
      try {
        if (typeof v === 'string' && v.startsWith('enc:')) return safeStorage.decryptString(Buffer.from(v.slice(4), 'base64'));
        if (typeof v === 'string' && v.startsWith('b64:')) return Buffer.from(v.slice(4), 'base64').toString('utf8');
      } catch (_) { /* nicht lesbar (anderes Konto) */ }
      return '';
    },
    set: (id, pw) => {
      if (!pw) delete data[id];
      else data[id] = canEncrypt() ? 'enc:' + safeStorage.encryptString(pw).toString('base64') : 'b64:' + Buffer.from(pw).toString('base64');
      save();
    }
  };
}
/** Test-Haken: FLUX_NAS_SCAN=0, FLUX_NAS_EXTRA=ip,…, FLUX_NAS_SMB_PORT, FLUX_NAS_MDNS=ip:port, FLUX_NAS_UGOS_PORT, FLUX_NAS_TIMEOUT */
function nasOpts() {
  const env = process.env; const o = {};
  if (env.FLUX_NAS_SCAN === '0') o.scan = false;
  if (env.FLUX_NAS_EXTRA) o.extra = env.FLUX_NAS_EXTRA.split(',').filter(Boolean);
  if (env.FLUX_NAS_SMB_PORT) o.smbPort = Number(env.FLUX_NAS_SMB_PORT);
  if (env.FLUX_NAS_MDNS) o.mdnsTargets = env.FLUX_NAS_MDNS.split(',').map((t) => { const [address, port] = t.split(':'); return { address, port: Number(port) }; });
  if (env.FLUX_NAS_UGOS_PORT) o.ugosPorts = { http: Number(env.FLUX_NAS_UGOS_PORT) };
  if (env.FLUX_NAS_TIMEOUT) o.timeout = Number(env.FLUX_NAS_TIMEOUT);
  return o;
}
function nas() {
  if (nasMgr) return nasMgr;
  nasMgr = new NasManager({
    store: { get: () => settings.get('nas') || [], set: (list) => settings.set({ nas: list }) },
    secrets: secretFile('nas-secrets.json'), videoExt: TranscodePlan.VIDEO_EXT, discoverOpts: nasOpts()
  });
  return nasMgr;
}
// Google Drive: Anmeldung mit eigener App-Kennung, Freigabe-Links – Dateien laufen als gdrive://… durch den ganzen Player
let gdMgr = null;
function gdrive() {
  if (gdMgr) return gdMgr;
  // Test-Haken: FLUX_GDRIVE_BASE=http://127.0.0.1:port (nachgebauter Server), FLUX_GDRIVE_BROWSER=fetch (Anmeldung ohne Browser)
  const base = process.env.FLUX_GDRIVE_BASE;
  gdMgr = new GDrive({
    store: { get: () => settings.get('gdrive') || {}, set: (o) => settings.set({ gdrive: o }) },
    secrets: secretFile('gdrive-secrets.json'), videoExt: TranscodePlan.VIDEO_EXT,
    endpoints: base ? { auth: base + '/o/oauth2/v2/auth', token: base + '/token', revoke: base + '/revoke', api: base + '/drive/v3', download: base + '/download', web: base } : undefined,
    openExternal: process.env.FLUX_GDRIVE_BROWSER === 'fetch' ? async (u) => { await (await fetch(u)).text(); } : (u) => shell.openExternal(u)
  });
  gdMgr.on('changed', () => { if (win && !win.isDestroyed()) win.webContents.send('gdrive:changed', gdMgr.state()); });
  return gdMgr;
}
const isRemote = (f) => isNas(f) || isGdrive(f);
const rem = (f) => (isGdrive(f) ? gdrive() : nas());
const remoteUrl = (f) => rem(f).url(String(f));
async function gdResult(fn) {
  try { return { ok: true, ...(await fn()) }; } catch (e) { return { ok: false, error: e.message, code: e.code || '' }; }
}
const gdId = (x) => String(x || '').slice(0, 200);
handle('gdrive:state', () => gdrive().state());
handle('gdrive:setClient', (id, secret) => gdResult(() => ({ state: gdrive().setClient(String(id || '').slice(0, 300), secret === null || secret === undefined ? null : String(secret).slice(0, 300)) })));
handle('gdrive:login', () => gdResult(async () => ({ account: await gdrive().login() })));
handle('gdrive:cancelLogin', () => gdrive().cancelLogin());
handle('gdrive:logout', (acct) => gdrive().logout(gdId(acct)));
handle('gdrive:list', (acct, id, rk) => gdResult(() => gdrive().list(gdId(acct), gdId(id) || 'root', gdId(rk))));
handle('gdrive:openLink', (link, acct) => gdResult(() => gdrive().openLink(String(link || '').slice(0, 2000), acct ? gdId(acct) : undefined)));
handle('gdrive:forgetLink', (src) => gdrive().forgetLink(String(src || '')));
handle('gdrive:thumb', (src) => gdrive().thumb(String(src || '')).catch(() => null));

// ------------------------------------------------------------------ Gemeinsam schauen
// Gastgeber: Runde im eigenen FluxLink-Server (läuft für die Runde auch, wenn FluxLink sonst aus ist).
// Gast: verbindet sich direkt mit dem Gastgeber (Heimnetz oder Meshnet/Tailscale).
let partyHost = null;
let partyClient = null;
const partySend = (ch, v) => { if (win && !win.isDestroyed()) win.webContents.send(ch, v); };

function partyAddresses() {
  const list = localAddresses();
  const mesh = meshAddresses(list).map((a) => a.address);
  const lan = list.map((a) => a.address).filter((a) => !mesh.includes(a) && !/^169\.254\./.test(a));
  return [...mesh.map((a) => ({ host: a, mesh: true })), ...lan.map((a) => ({ host: a, mesh: false }))];
}

function hostView() {
  if (!partyHost || !partyHost.active) return null;
  const addrs = partyAddresses();
  let invite = '';
  try { invite = PartyP.makeInvite(addrs.length ? addrs.map((a) => a.host) : ['127.0.0.1'], server ? server.port : 0, partyHost.key); } catch (_) { /* ohne Netz */ }
  const snap = partyHost.snapshot(null);
  return { role: 'host', key: partyHost.key, invite, addresses: addrs, port: server ? server.port : 0, ...snap, waiting: [...partyHost.waiting] };
}

function guestView() {
  if (!partyClient || partyClient.closed || !partyClient.hello) return null;
  const h = partyClient.hello;
  return { role: 'guest', ...h, offset: partyClient.offset, rtt: partyClient.rtt, base: partyClient.base, mediaUrl: partyClient.mediaUrl(), subUrls: (h.media.subs || []).map((s) => ({ ...s, url: partyClient.subUrl(s.i) })) };
}

const partyName = () => PartyP.cleanName(settings.get('partyName'), deviceName());

function ensurePartyHost() {
  if (partyHost) return partyHost;
  partyHost = new PartyHost({ name: () => partyName(), platform: 'windows', isPaired: (t) => store.clientForToken(t) });
  partyHost.on('command', (c) => partySend('party:command', c));
  partyHost.on('event', (ev) => partySend('party:event', { role: 'host', ev }));
  let t = null;
  partyHost.on('changed', () => { clearTimeout(t); t = setTimeout(() => partySend('party:view', hostView()), 30); });
  return partyHost;
}

/** geteiltes Video prüfen: Datei, NAS/Drive oder Internet-Adresse; Untertitel nur als Dateien (keine beliebigen Pfade) */
function partyMedia(media) {
  const m = { ...(media || {}) };
  if (typeof m.src !== 'string') m.src = '';
  if (!m.src && !/^https?:\/\//i.test(m.url || '')) throw new Error('Dieses Video kann nicht geteilt werden.');
  if (m.src && !isRemote(m.src) && !isFile(m.src)) throw new Error('Datei nicht gefunden.');
  m.subs = (Array.isArray(m.subs) ? m.subs : []).filter((x) => x && typeof x.path === 'string' && (isRemote(x.path) || isFile(x.path)) && /\.(srt|vtt|ass|ssa)$/i.test(x.path))
    .map((x) => ({ ...x, name: path.basename(String(x.path).replace(/^.*[\\/]/, '')) }));
  return m;
}

handle('party:start', async (media, state, opts) => {
  if (partyClient && !partyClient.closed) throw new Error('Du bist gerade Gast in einer Runde – erst verlassen.');
  const m = partyMedia(media);
  await startLan(true);
  if (!server) throw new Error('Netzwerk-Dienst konnte nicht starten.');
  ensurePartyHost().start(m, state || {}, opts || {});
  return hostView();
});
handle('party:end', () => {
  if (partyHost) partyHost.end();
  if (!settings.get('lanEnabled')) stopLan();
  return null;
});
handle('party:setMedia', (media, state) => { if (partyHost && partyHost.active) partyHost.setMedia(partyMedia(media), state || {}); return hostView(); });
handle('party:update', (st) => (partyHost && partyHost.active ? partyHost.update(st || {}) : false));
handle('party:hostStatus', (st) => { if (partyHost) partyHost.hostStatus(st || {}); });
handle('party:rights', (r) => {
  if (!partyHost || !partyHost.active) return null;
  if (r && 'all' in r) partyHost.setAllControl(!!r.all);
  if (r && 'autoWait' in r) partyHost.setAutoWait(!!r.autoWait);
  if (r && r.id) partyHost.setControl(String(r.id), !!r.control);
  return hostView();
});
handle('party:kick', (id) => { if (partyHost) partyHost.kick(String(id)); return hostView(); });
handle('party:say', async (text) => {
  if (partyHost && partyHost.active) return !!partyHost.say(text);
  if (partyClient && !partyClient.closed) { await partyClient.act('chat', { text: String(text || '') }); return true; }
  return false;
});
handle('party:react', async (emoji) => {
  if (partyHost && partyHost.active) return partyHost.react(String(emoji));
  if (partyClient && !partyClient.closed) { await partyClient.act('react', { emoji: String(emoji) }); return true; }
  return false;
});
handle('party:act', async (type, payload) => {
  if (!partyClient || partyClient.closed) throw new Error('Keine Runde.');
  if (!['play', 'pause', 'seek', 'rate', 'status'].includes(type)) throw new Error('Unbekannte Aktion.');
  return partyClient.act(type, payload || {});
});
handle('party:join', async (invite) => {
  const inv = PartyP.parseInvite(String(invite || ''));
  if (!inv) throw new Error('Das ist keine FluxPlayer-Einladung.');
  if (partyHost && partyHost.active) throw new Error('Du leitest gerade eine Runde – erst beenden.');
  if (partyClient) partyClient.close();
  const c = new PartyClient({
    name: partyName(), platform: 'windows', device: store.deviceId,
    // eigenes Gerät (gekoppelt): ohne Einschränkung dabei
    pairedToken: (h) => { const p = store.peers().find((x) => x.host === h || (x.hosts || []).includes(h)); return p ? p.token : null; }
  });
  partyClient = c;
  for (const t of ['hello', 'state', 'members', 'rights', 'chat', 'react', 'media', 'offline', 'online']) c.on(t, (ev) => { if (partyClient === c) partySend('party:event', { role: 'guest', ev: { type: t === 'offline' || t === 'online' ? t : ev.type || t, ...(ev || {}) } }); });
  c.on('end', (r) => { if (partyClient === c) { partyClient = null; partySend('party:event', { role: 'guest', ev: { type: 'end', ...r } }); } });
  try { await c.join(inv); } catch (e) { if (partyClient === c) partyClient = null; c.close(); throw e; }
  return guestView();
});
handle('party:leave', async () => { const c = partyClient; partyClient = null; if (c) await c.leave(); return null; });
handle('party:view', () => hostView() || guestView());
handle('party:clock', () => (partyClient ? { offset: partyClient.offset, rtt: partyClient.rtt } : null));
// eigene Geräte mit laufender Runde (ohne Einladung beitreten)
handle('party:nearby', async () => {
  const out = [];
  await Promise.all(devices().filter((d) => d.paired && d.online).map(async (d) => {
    try {
      const t = peerTarget(d.id);
      const r = await lanRequest('GET', t.host, t.port, '/api/party', { token: t.token, timeout: 2500 });
      if (r.status === 200 && r.json && r.json.active && PartyP.KEY_RE.test(r.json.key)) out.push({ id: d.id, name: d.name, title: String(r.json.title || ''), invite: PartyP.makeInvite([t.host], t.port, r.json.key) });
    } catch (_) { /* nicht erreichbar */ }
  }));
  return out;
});
/** Fehler strukturiert an die Oberfläche (Zertifikat-Rückfrage braucht Fingerabdruck & Co.) */
async function nasResult(fn) {
  try { return { ok: true, ...(await fn()) }; } catch (e) {
    return { ok: false, error: e.message, code: e.code || '', cert: e.cert ? { fingerprint: e.cert.fingerprint, subject: e.cert.subject, validTo: e.cert.validTo, pem: e.cert.pem } : null };
  }
}
function nasEntry(x) {
  const e = x && typeof x === 'object' ? x : {};
  const out = {};
  for (const k of ['id', 'proto', 'host', 'url', 'user', 'domain', 'name', 'model', 'web']) if (typeof e[k] === 'string') out[k] = e[k].slice(0, 500);
  if (Number(e.port) > 0 && Number(e.port) < 65536) out.port = Number(e.port);
  if (typeof e.ugreen === 'boolean') out.ugreen = e.ugreen;
  if (e.trust && typeof e.trust.pem === 'string' && /BEGIN CERTIFICATE/.test(e.trust.pem)) out.trust = { fingerprint: String(e.trust.fingerprint || ''), pem: e.trust.pem };
  return out;
}
handle('nas:devices', () => nas().devices());
handle('nas:discover', () => nasDiscover.discover({ ...nasOpts(), onDevice: (d) => { if (win && !win.isDestroyed()) win.webContents.send('nas:found', d); } }));
handle('nas:probe', (host) => nasDiscover.probe(String(host || '').trim().replace(/^\\\\|^smb:\/\//i, '').split(/[\\/]/)[0].replace(/:\d+$/, ''), { smbPort: nasOpts().smbPort, ugosPorts: nasOpts().ugosPorts }));
handle('nas:add', (entry, password) => nasResult(async () => ({ entry: await nas().add(nasEntry(entry), password === null || password === undefined ? null : String(password)) })));
handle('nas:rename', (id, name) => nas().update(String(id), { name: String(name || '').slice(0, 80) }));
handle('nas:remove', (id) => nas().remove(String(id)));
handle('nas:list', (id, segs) => nasResult(() => nas().list(String(id), (Array.isArray(segs) ? segs : []).map(String))));

// FluxLink
handle('lan:me', () => ({
  id: store.deviceId, name: deviceName(), code: store.code, port: server ? server.port : 0, running: !!(server && discovery),
  addresses: localAddresses().map((a) => a.address), clients: store.clients(), vpn: vpnAdapters(),
  mesh: process.env.FLUX_FAKE_MESH ? [{ address: process.env.FLUX_FAKE_MESH, iface: 'NordLynx', nord: true }] : meshAddresses() // FLUX_FAKE_MESH nur für Tests
}));
handle('lan:regenerateCode', () => store.regenerateCode());
handle('lan:devices', () => { if (discovery) discovery.announce('query'); return devices(); });
handle('lan:addManual', async (input) => {
  const { host, port } = parseHostInput(input);
  if (!host) throw new Error('Bitte eine IP-Adresse oder einen Gerätenamen eingeben.');
  const i = await client.info(host, port);
  if (discovery) discovery.addManual(i, host, port);
  sendDevices();
  return devices().find((d) => d.id === i.id);
});
handle('lan:pair', async (id, code) => {
  const d = devices().find((x) => x.id === id);
  if (!d) throw new Error('Gerät nicht gefunden.');
  // gegenseitig koppeln: das Handy bekommt gleich ein Token für diesen PC mit
  const back = server ? { token: store.addClient(d.id, d.name, d.platform), port: server.port } : undefined;
  const r = await client.pair(d, code, { id: store.deviceId, name: deviceName(), platform: 'windows' }, back);
  const peerId = r.id || d.id;
  store.setPeer(peerId, { name: r.name || d.name, platform: r.platform || d.platform, token: r.token, host: d.host, port: d.port });
  sendDevices();
  const rc = await checkReach(peerId).catch(() => null);
  return { reachable: rc ? rc.ok : null };
});
handle('lan:forget', (id) => { store.removePeer(id); reach.delete(id); sendDevices(); });
handle('lan:check', (id) => checkReach(id));
handle('firewall:status', () => firewall.status());
handle('firewall:allow', async () => {
  const r = await firewall.allow();
  // danach Erreichbarkeit neu prüfen
  for (const d of devices()) if (d.online && d.paired) checkReach(d.id).catch(() => {});
  return r;
});
handle('lan:removeClient', (id) => { store.removeClient(id); return store.clients(); });
handle('lan:library', (id) => withPeer(id, (t) => client.library(t)));
// „Weiterschauen“ abgleichen: angefangene Videos aller erreichbaren gekoppelten Geräte
handle('lan:continue', async () => {
  if (!syncContinueOn()) return [];
  const peers = devices().filter((d) => d.paired && d.online);
  const got = await Promise.all(peers.map(async (d) => {
    try { return { id: d.id, name: d.name, platform: d.platform, items: await client.continueList(peerTarget(d.id)) }; } catch (_) { return null; }
  }));
  return got.filter(Boolean);
});
handle('lan:mediaUrl', (id, itemId) => client.mediaUrl(peerTarget(id), itemId));
handle('lan:status', (id) => withPeer(id, (t) => client.status(t)));
handle('lan:control', (id, payload) => withPeer(id, (t) => client.control(t, payload)));
handle('lan:cast', async (id, payload) => {
  const t = peerTarget(id);
  let url = payload.url;
  if (payload.path) {
    if (!server) throw new Error('FluxLink ist ausgeschaltet.');
    await requireReach(id);
    url = server.shareUrl(server.shareFile(payload.path, payload.title), addressFor(t.host));
  }
  return withPeer(id, (tt) => client.cast(tt, { url, title: payload.title || '', position: Math.round(payload.position || 0) }));
});
// Bildschirm live spiegeln (Sender): Oberfläche kodiert, Hauptprozess verteilt an die Empfänger
let mirrorSession = null;
handle('mirror:start', (title) => {
  if (!server) throw new Error('FluxLink ist ausgeschaltet.');
  if (mirrorSession) { clearInterval(mirrorSession.timer); server.endMirror(mirrorSession.key); }
  const { key, hub } = server.createMirror();
  hub.on('need-key', () => { if (win) win.webContents.send('mirror:need-key'); });
  hub.on('clients', (n) => { if (win) win.webContents.send('mirror:clients', n); });
  const timer = setInterval(() => { if (win && mirrorSession) win.webContents.send('mirror:backlog', hub.backlog()); }, 500);
  mirrorSession = { key, hub, title: title || 'FluxPlayer', timer };
  return { key };
});
handle('mirror:invite', async (id) => {
  if (!mirrorSession) throw new Error('Keine Spiegelung aktiv.');
  await requireReach(id);
  const t = peerTarget(id);
  const url = server.mirrorUrl(mirrorSession.key, addressFor(t.host));
  return withPeer(id, (tt) => client.mirror(tt, { url, title: mirrorSession.title }));
});
handle('mirror:stop', () => {
  if (mirrorSession) clearInterval(mirrorSession.timer);
  if (mirrorSession && server) server.endMirror(mirrorSession.key);
  mirrorSession = null;
});
ipcMain.on('mirror:config', (_e, cfg) => { if (mirrorSession) mirrorSession.hub.setConfig(cfg); });
ipcMain.on('mirror:video', (_e, ts, key, data) => { if (mirrorSession) mirrorSession.hub.video(ts, key, data); });
ipcMain.on('mirror:audio', (_e, ts, data) => { if (mirrorSession) mirrorSession.hub.audio(ts, data); });
ipcMain.on('lan:status-reply', (_e, id, st) => { const w = statusWaiters.get(id); if (w) { statusWaiters.delete(id); w(st); } });

// Ganzen Bildschirm mit einem Gerät teilen (selbst angestoßen; control = Steuerung durch das Gerät erlauben)
handle('screen:share', async (id, control) => {
  if (!screenHost || !server) throw new Error('FluxLink ist ausgeschaltet.');
  await requireReach(id); // das Gerät muss diesen PC erreichen, um das Bild abzuholen
  const name = (store.peer(id) || {}).name || 'Gerät';
  const fresh = !screenHost.active;
  const s = fresh ? await screenHost.start({ control: !!control, from: name }) : screenHost.session;
  const t = peerTarget(id);
  const host = addressFor(t.host);
  const payload = { url: server.mirrorUrl(s.key, host), title: s.title, kind: 'screen', platform: 'windows' };
  if (s.control) payload.input = `http://${host}:${server.port}/remote/${s.key}/input`;
  try {
    await withPeer(id, (tt) => client.mirror(tt, payload));
  } catch (e) {
    if (fresh) await screenHost.stop('Gerät nicht erreichbar');
    throw e;
  }
  return screenState();
});
handle('screen:stop', async () => { if (screenHost) await screenHost.stop('beendet'); return null; });
handle('screen:state', () => screenState());
// Fremden Bildschirm fernsteuern: dort zustimmen lassen, dann Live-Bild + Eingabekanal
handle('remote:connect', async (id) => {
  const r = await withPeer(id, (t) => client.remote(t));
  return { ...r, from: (store.peer(id) || {}).name || 'Gerät', kind: 'screen' };
});
handle('remote:open', (url) => {
  if (!/^http:\/\/[^/\s]+\/remote\/[0-9a-f]{32}\/input$/.test(String(url))) throw new Error('Ungültige Adresse.');
  if (!inputs.has(url)) inputs.set(url, client.openInput(url));
  return true;
});
ipcMain.on('remote:input', (_e, url, events) => {
  const ch = inputs.get(url);
  if (!ch || !Array.isArray(events)) return;
  const list = events.slice(0, 200).map(RP.normalizeEvent).filter(Boolean);
  if (list.length) ch.send(list);
});
handle('remote:trusted', () => settings.get('remoteTrusted') || []);
handle('remote:untrust', (id) => { settings.set({ remoteTrusted: (settings.get('remoteTrusted') || []).filter((t) => t.id !== id) }); return settings.get('remoteTrusted'); });
handle('remote:close', (url) => { const ch = inputs.get(url); if (ch) ch.close(); inputs.delete(url); });

// Upscaler (heruntergeladene/eigene mpv-Shader)
handle('upscalers:list', () => {
  try { return fs.readdirSync(upscalerDir).filter((f) => f.endsWith('.glsl')).sort(); } catch (_) { return []; }
});
handle('upscalers:read', (name) => fs.readFileSync(path.join(upscalerDir, path.basename(name)), 'utf8'));
handle('upscalers:delete', (name) => { fs.rmSync(path.join(upscalerDir, path.basename(name)), { force: true }); });
handle('upscalers:import', async () => {
  const r = await dialog.showOpenDialog(win, { properties: ['openFile'], filters: [{ name: 'mpv-Shader', extensions: ['glsl', 'hook'] }] });
  if (r.canceled || !r.filePaths[0]) return null;
  const text = fs.readFileSync(r.filePaths[0], 'utf8');
  const err = MpvHook.validate(text);
  if (err) throw new Error('Läuft in diesem Player nicht: ' + err);
  const name = path.basename(r.filePaths[0]).replace(/[^A-Za-z0-9._+-]/g, '_').replace(/\.hook$/, '').replace(/(\.glsl)?$/, '.glsl');
  fs.mkdirSync(upscalerDir, { recursive: true });
  fs.writeFileSync(path.join(upscalerDir, name), text);
  return name;
});
handle('upscalers:download', async (url, fileName) => {
  const target = normalizeUrl(url);
  if (!/^https?:\/\//.test(target)) throw new Error('Bitte eine Internet-Adresse (https://…) angeben.');
  const res = await fetch(target, { headers: { 'User-Agent': 'FluxPlayer' }, redirect: 'follow' });
  if (!res.ok) throw new Error(`Server antwortet mit Fehler ${res.status}.`);
  const len = Number(res.headers.get('content-length') || 0);
  if (len > 12 * 1024 * 1024) throw new Error('Datei zu groß (max. 12 MB).');
  const text = await res.text();
  if ((res.headers.get('content-type') || '').includes('html') || text.trimStart().startsWith('<')) {
    throw new Error('Das ist eine Webseite, kein Shader. Öffne die Datei auf der Seite und nimm den Link „Raw“ bzw. „Download“.');
  }
  const err = MpvHook.validate(text);
  if (err) throw new Error('Läuft in diesem Player nicht: ' + err);
  let name = fileName || decodeURIComponent(target.split('?')[0].split('#')[0].replace(/\/+$/, '').split('/').pop() || 'upscaler');
  name = name.replace(/[^A-Za-z0-9._+-]/g, '_').replace(/\.hook$/, '');
  if (!name.endsWith('.glsl')) name += '.glsl';
  fs.mkdirSync(upscalerDir, { recursive: true });
  fs.writeFileSync(path.join(upscalerDir, name), text);
  return name;
});
handle('shell:open', (url) => { if (/^https?:\/\//.test(url)) shell.openExternal(url); });

/** GitHub-/Gist-/GitLab-/Codeberg-Seitenlinks in Datei-Links umwandeln (wie UpscalerDownloader.kt). */
function normalizeUrl(input) {
  let url = String(input || '').trim();
  const m0 = /(https?:\/\/[^\s"'<>]+)/i.exec(url);
  if (m0) url = m0[1];
  url = url.split('#')[0];
  let m = /^https?:\/\/github\.com\/([^/]+)\/([^/]+)\/(?:blob|raw)\/(.+)$/.exec(url);
  if (m) return `https://raw.githubusercontent.com/${m[1]}/${m[2]}/${m[3].split('?')[0]}`;
  m = /^https?:\/\/gist\.github\.com\/([^/]+)\/([0-9a-fA-F]+)\/?$/.exec(url);
  if (m) return `https://gist.githubusercontent.com/${m[1]}/${m[2]}/raw`;
  m = /^https?:\/\/gitlab\.com\/(.+?)\/-\/blob\/(.+)$/.exec(url);
  if (m) return `https://gitlab.com/${m[1]}/-/raw/${m[2]}`;
  m = /^https?:\/\/codeberg\.org\/([^/]+)\/([^/]+)\/src\/(.+)$/.exec(url);
  if (m) return `https://codeberg.org/${m[1]}/${m[2]}/raw/${m[3]}`;
  return url;
}

module.exports = { normalizeUrl };
