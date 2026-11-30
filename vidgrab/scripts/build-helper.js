// Packt den Windows-Helfer: dist/vidgrab-windows-helfer.zip
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const root = path.join(__dirname, '..');
const src = path.join(root, 'windows-helper');
const zip = path.join(root, 'dist', 'vidgrab-windows-helfer.zip');
fs.mkdirSync(path.dirname(zip), { recursive: true });
fs.rmSync(zip, { force: true });
const files = fs.readdirSync(src).sort();
execFileSync('zip', ['-X', '-q', zip, ...files], { cwd: src });
console.log('Windows-Helfer fertig:', path.relative(root, zip), '(' + files.join(', ') + ')');
