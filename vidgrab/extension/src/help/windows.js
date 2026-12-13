/* VidGrab – Hilfeseite Windows-Helfer: zeigt, ob der Helfer erreichbar ist. */
'use strict';

(function () {
  const status = document.getElementById('status');

  async function check() {
    status.textContent = 'Prüfe …';
    const res = await browser.runtime.sendMessage({ type: 'native-ping', force: true }).catch(() => null);
    if (res && res.ok) {
      const names = { vlc: 'VLC', mpv: 'mpv', fluxplayer: 'FluxPlayer' };
      const found = Object.entries(res.players || {}).filter(([, ok]) => ok).map(([name]) => names[name] || name);
      status.textContent = '✓ Windows-Helfer ist installiert' + (res.version ? ' (Version ' + res.version + ')' : '') + '. '
        + (found.length ? 'Gefunden: ' + found.join(', ') + '.' : 'Noch kein Player gefunden – bitte VLC installieren.');
      status.classList.remove('error');
    } else {
      status.textContent = 'Windows-Helfer nicht gefunden. Bitte die Schritte unten ausführen und den Browser neu starten.';
      status.classList.add('error');
    }
  }

  document.getElementById('recheck').addEventListener('click', check);
  check();
})();
