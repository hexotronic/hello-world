// Baut die Chromium-Variante (Manifest V3): dist/chromium/ (entpackt) + dist/vidgrab-chromium-<version>.zip
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const root = path.join(__dirname, '..');
const src = path.join(root, 'extension');
const out = path.join(root, 'dist', 'chromium');
const manifest = JSON.parse(fs.readFileSync(path.join(src, 'manifest.chromium.json'), 'utf8'));
const firefox = JSON.parse(fs.readFileSync(path.join(src, 'manifest.json'), 'utf8'));
if (manifest.version !== firefox.version) {
  throw new Error(`Versionen unterschiedlich: manifest.json ${firefox.version}, manifest.chromium.json ${manifest.version}`);
}

fs.rmSync(out, { recursive: true, force: true });
fs.cpSync(src, out, {
  recursive: true,
  filter: (p) => !['manifest.json', 'manifest.chromium.json'].includes(path.basename(p)) || path.dirname(p) !== src,
});
fs.writeFileSync(path.join(out, 'manifest.json'), JSON.stringify(manifest, null, 2) + '\n');

const zip = path.join(root, 'dist', `vidgrab-chromium-${manifest.version}.zip`);
fs.rmSync(zip, { force: true });
execFileSync('zip', ['-r', '-X', '-q', zip, '.'], { cwd: out });
console.log('Chromium-Variante fertig:', path.relative(root, out), '+', path.relative(root, zip));
