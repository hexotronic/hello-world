'use strict';
// Baut FluxPlayer für Windows (x64) als portables ZIP – läuft auf Linux, macOS und Windows-CI.
// Ablauf: Electron-Laufzeit für Windows laden -> App in resources/app kopieren -> FluxPlayer.exe mit Icon und
// Versionsinfos (resedit, ohne Wine) -> unnötige Sprachdateien entfernen -> ZIP.
// Aufruf: node build/package-win.js [--electron-zip=<pfad>] [--out=<ordner>]
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');

const ELECTRON_VERSION = '45.3.4';
const root = path.join(__dirname, '..');
const pkg = require(path.join(root, 'package.json'));
const args = Object.fromEntries(process.argv.slice(2).map((a) => a.replace(/^--/, '').split('=')));
const outDir = path.resolve(args.out || path.join(root, 'dist'));
const name = `FluxPlayer-${pkg.version}-win-x64`;
const stage = path.join(outDir, name);

async function download(url, file) {
  const res = await fetch(url, { redirect: 'follow' });
  if (!res.ok) throw new Error(`Download fehlgeschlagen (${res.status}): ${url}`);
  fs.writeFileSync(file, Buffer.from(await res.arrayBuffer()));
}

function copyDir(src, dst, filter = () => true) {
  fs.mkdirSync(dst, { recursive: true });
  for (const e of fs.readdirSync(src, { withFileTypes: true })) {
    const s = path.join(src, e.name);
    const d = path.join(dst, e.name);
    if (!filter(s, e)) continue;
    if (e.isDirectory()) copyDir(s, d, filter); else fs.copyFileSync(s, d);
  }
}

async function main() {
  // 1) Electron-Laufzeit
  let zip = args['electron-zip'];
  if (!zip) {
    const cache = path.join(os.homedir(), '.cache', 'fluxplayer');
    fs.mkdirSync(cache, { recursive: true });
    zip = path.join(cache, `electron-v${ELECTRON_VERSION}-win32-x64.zip`);
    if (!fs.existsSync(zip)) {
      console.log('Lade Electron', ELECTRON_VERSION, 'für Windows …');
      await download(`https://github.com/electron/electron/releases/download/v${ELECTRON_VERSION}/electron-v${ELECTRON_VERSION}-win32-x64.zip`, zip);
    }
  }
  for (const f of ['src/generated/flux-shaders.js', 'src/generated/flux-data.js', 'src/generated/flux-upscalers.js', 'src/renderer/vendor/hls.min.js']) {
    if (!fs.existsSync(path.join(root, f))) throw new Error(`${f} fehlt – erst „./gradlew testDebugUnitTest“ (Export) bzw. „npm install“ ausführen.`);
  }
  fs.rmSync(stage, { recursive: true, force: true });
  fs.mkdirSync(stage, { recursive: true });
  execFileSync('unzip', ['-q', zip, '-d', stage]);

  // 2) App-Dateien
  fs.rmSync(path.join(stage, 'resources', 'default_app.asar'), { force: true });
  const app = path.join(stage, 'resources', 'app');
  copyDir(path.join(root, 'src'), path.join(app, 'src'), (s) => !s.endsWith('.map'));
  fs.mkdirSync(path.join(app, 'build'), { recursive: true });
  fs.copyFileSync(path.join(root, 'build', 'icon.png'), path.join(app, 'build', 'icon.png'));
  fs.writeFileSync(path.join(app, 'package.json'), JSON.stringify({
    name: 'fluxplayer', productName: 'FluxPlayer', version: pkg.version, description: pkg.description, main: 'src/main/main.js', private: true
  }, null, 1));

  // 3) Nur deutsche und englische Oberflächen-Sprachdateien behalten (spart ~40 MB)
  const loc = path.join(stage, 'locales');
  for (const f of fs.readdirSync(loc)) if (!['de.pak', 'en-US.pak'].includes(f)) fs.rmSync(path.join(loc, f));

  // 4) FluxPlayer.exe mit Icon und Versionsinfos
  const ResEdit = require('resedit');
  const exePath = path.join(stage, 'electron.exe');
  const exe = ResEdit.NtExecutable.from(fs.readFileSync(exePath), { ignoreCert: true });
  const res = ResEdit.NtExecutableResource.from(exe);
  const icon = ResEdit.Data.IconFile.from(fs.readFileSync(path.join(root, 'build', 'icon.ico')));
  const groups = ResEdit.Resource.IconGroupEntry.fromEntries(res.entries);
  const groupId = groups.length ? groups[0].id : 1;
  const lang = groups.length ? groups[0].lang : 1033;
  ResEdit.Resource.IconGroupEntry.replaceIconsForResource(res.entries, groupId, lang, icon.icons.map((i) => i.data));
  const vi = ResEdit.Resource.VersionInfo.fromEntries(res.entries)[0] || ResEdit.Resource.VersionInfo.createEmpty();
  const [ma, mi, pa] = pkg.version.split('.').map(Number);
  const vlang = (vi.getAllLanguagesForStringValues()[0]) || { lang: 1033, codepage: 1200 };
  vi.setFileVersion(ma, mi, pa, 0, vlang.lang);
  vi.setProductVersion(ma, mi, pa, 0, vlang.lang);
  vi.setStringValues(vlang, {
    ProductName: 'FluxPlayer', FileDescription: 'FluxPlayer – Video-Player mit Frame-Generierung', CompanyName: 'FluxPlayer',
    InternalName: 'FluxPlayer', OriginalFilename: 'FluxPlayer.exe', LegalCopyright: 'Privater Gebrauch', FileVersion: pkg.version, ProductVersion: pkg.version
  });
  vi.outputToResourceEntries(res.entries);
  res.outputResource(exe);
  fs.writeFileSync(path.join(stage, 'FluxPlayer.exe'), Buffer.from(exe.generate()));
  fs.rmSync(exePath);

  // 5) Kurzanleitung + Lizenzen
  fs.writeFileSync(path.join(stage, 'LIESMICH.txt'), [
    `FluxPlayer ${pkg.version} für Windows (64 Bit)`,
    '',
    'Start: FluxPlayer.exe doppelklicken (keine Installation nötig; der Ordner kann überall liegen).',
    'Windows SmartScreen: „Weitere Informationen“ → „Trotzdem ausführen“ (die Datei ist nicht signiert).',
    'Firewall: Beim ersten Start „Private Netzwerke“ erlauben – sonst findet dich das Handy nicht (FluxLink).',
    '',
    'Verbinden mit dem Handy (FluxLink):',
    '  1. PC und Handy im selben WLAN.',
    '  2. PC: Netzwerk (oben rechts) → Kopplungscode ablesen, Ordner zum Freigeben hinzufügen.',
    '  3. Handy: FluxPlayer → Tab „Geräte“ → PC antippen → Code eingeben.',
    '  4. Danach: PC-Videos auf dem Handy streamen, Handy-Videos am PC abspielen,',
    '     „An Gerät senden“ in beide Richtungen, Fernbedienung.',
    '',
    'Tasten: Leertaste Pause · ←/→ springen · ↑/↓ Lautstärke · +/− Geschwindigkeit · F Vollbild ·',
    '        Mausrad Zoom · Z Zoom zurück · G Frame-Gen-Modus · U Upscaler · I Statistik · S Schnappschuss',
    '',
    'Beste Bildqualität am PC:',
    '  - NVIDIA RTX Video (RTX 20er-Serie und neuer): Menü → Upscaler → „RTX Video Super Resolution“, dazu im Treiber',
    '    NVIDIA App → System → Video → RTX Video Enhancement → Super Resolution einschalten.',
    '  - Video verbessern: Menü → „Video verbessern (KI, vorberechnet)“ – lädt beim ersten Mal Real-ESRGAN bzw.',
    '    Real-CUGAN (je ≈ 45 MB, ncnn/Vulkan) und speichert „Name (verbessert 1440p).mkv“ neben dem Original.',
    '    Auch mit Links (YouTube & Co. über yt-dlp, direkte Video-Adressen und Streams über FFmpeg).',
    '',
    'Einstellungen, Upscaler und geladene Programme (FFmpeg, Real-ESRGAN, Real-CUGAN) liegen in %APPDATA%\\FluxPlayer.',
    'Lizenzen: Electron/Chromium (LICENSE, LICENSES.chromium.html), Anime4K (MIT, resources\\app\\src\\generated),',
    'hls.js (Apache-2.0, resources\\app\\src\\renderer\\vendor). Bei Bedarf geladen: FFmpeg (GPL), Real-ESRGAN (BSD-3),',
    'Real-CUGAN ncnn (MIT), yt-dlp (Unlicense), Upscaler aus dem Katalog (Lizenz jeweils im Katalog angegeben).'
  ].join('\r\n'));

  // 6) ZIP
  const zipOut = path.join(outDir, `${name}.zip`);
  fs.rmSync(zipOut, { force: true });
  execFileSync('zip', ['-q', '-r', '-9', zipOut, name], { cwd: outDir });
  const mb = (fs.statSync(zipOut).size / 1048576).toFixed(1);
  console.log(`Fertig: ${zipOut} (${mb} MB)`);
}

main().catch((e) => { console.error(e.message || e); process.exit(1); });
