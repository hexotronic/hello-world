/* VidGrab – Einstellungen (werden sofort gespeichert). */
'use strict';

(async function () {
  const V = window.VidGrab;
  const form = document.getElementById('form');
  const player = document.getElementById('player');
  const customWrap = document.getElementById('custom-wrap');
  const chooserHint = document.getElementById('chooser-hint');
  const pkgError = document.getElementById('pkg-error');
  const status = document.getElementById('status');

  for (const p of V.PLAYERS) player.append(new Option(p.name, p.id));
  player.append(new Option('Eigene App (Paketname eingeben)', 'custom'));
  const maxHeight = document.getElementById('maxHeight');
  const youtubeApp = document.getElementById('youtubeApp');
  for (const a of V.YOUTUBE_APPS) youtubeApp.append(new Option(a.name, a.id));
  const desktopPlayer = document.getElementById('desktopPlayer');
  for (const p of V.DESKTOP_PLAYERS) desktopPlayer.append(new Option(p.name, p.id));
  const desktopPathWrap = document.getElementById('desktop-path-wrap');
  const isAndroid = /Android/i.test(navigator.userAgent);
  document.getElementById('desktop-fieldset').hidden = isAndroid;
  document.getElementById('rtx-fieldset').hidden = isAndroid;
  document.getElementById('helper-help').addEventListener('click', () => {
    browser.tabs.create({ url: browser.runtime.getURL('src/help/windows.html') });
  });
  if (!isAndroid) {
    const status = document.getElementById('helper-status');
    browser.runtime.sendMessage({ type: 'native-ping', force: true }).then((res) => {
      if (res && res.ok) {
        const names = { vlc: 'VLC', mpv: 'mpv', fluxplayer: 'FluxPlayer' };
        const found = Object.entries(res.players || {}).filter(([, ok]) => ok).map(([name]) => names[name] || name);
        status.textContent = '✓ Windows-Helfer ist installiert' + (res.version ? ' (Version ' + res.version + ')' : '')
          + (found.length ? '. Gefunden: ' + found.join(', ') + '.' : '. Kein Player gefunden – VLC installieren oder Pfad angeben.');
      } else {
        status.textContent = 'Windows-Helfer nicht gefunden. Ohne ihn kann VidGrab am PC nur Links kopieren.';
      }
    }).catch(() => {});
  }
  for (const q of V.QUALITY_LIMITS) maxHeight.append(new Option(q.name, String(q.value)));

  const s = Object.assign({}, V.DEFAULT_SETTINGS, await browser.storage.local.get(V.DEFAULT_SETTINGS));
  player.value = s.player;
  if (player.value !== s.player) player.value = V.DEFAULT_SETTINGS.player;
  form.customPackage.value = s.customPackage;
  form.customName.value = s.customName || '';
  youtubeApp.value = s.youtubeApp;
  if (youtubeApp.value !== s.youtubeApp) youtubeApp.value = V.DEFAULT_SETTINGS.youtubeApp;
  desktopPlayer.value = s.desktopPlayer;
  if (desktopPlayer.value !== s.desktopPlayer) desktopPlayer.value = V.DEFAULT_SETTINGS.desktopPlayer;
  form.desktopPlayerPath.value = s.desktopPlayerPath || '';
  form.rtxSuperResolution.checked = !!s.rtxSuperResolution;
  form.rtxHdr.checked = !!s.rtxHdr;
  form.smoothMotion.checked = !!s.smoothMotion;
  maxHeight.value = String(s.maxHeight);
  if (maxHeight.value !== String(s.maxHeight)) maxHeight.value = String(V.DEFAULT_SETTINGS.maxHeight);
  for (const r of form.querySelectorAll('input[name="launchMethod"]')) r.checked = r.value === s.launchMethod;
  if (window.VidGrabCompat.isChromium) {
    // Chromium startet Apps nur aus einem Fingertipp heraus – die Methode „über die Seite“ entfällt.
    const tabRadio = form.querySelector('input[name="launchMethod"][value="tab"]');
    tabRadio.closest('label').hidden = true;
    if (tabRadio.checked) form.querySelector('input[name="launchMethod"][value="popup"]').checked = true;
  }
  form.showOverlay.checked = s.showOverlay !== false;
  form.showAudio.checked = !!s.showAudio;
  form.showVariants.checked = !!s.showVariants;
  form.analyzeManifests.checked = !!s.analyzeManifests;
  form.minSizeMB.value = s.minSizeMB;
  function updateVisibility() {
    customWrap.hidden = player.value !== 'custom';
    const flux = desktopPlayer.value === 'fluxplayer';
    desktopPathWrap.hidden = desktopPlayer.value !== 'custom' && !flux;
    document.getElementById('desktop-path-label').textContent = flux ? 'Pfad zu FluxPlayer.exe (optional)' : 'Pfad zum Programm';
    document.getElementById('desktop-path-hint').hidden = !flux;
    document.getElementById('flux-hint').hidden = !flux;
    form.desktopPlayerPath.placeholder = flux ? 'C:\\Users\\…\\FluxPlayer\\FluxPlayer.exe' : 'C:\\Program Files\\MeinPlayer\\player.exe';
    chooserHint.hidden = player.value !== '';
    const pkg = form.customPackage.value.trim();
    pkgError.hidden = !pkg || V.isValidPackage(pkg);
  }
  updateVisibility();
  form.customPackage.addEventListener('input', updateVisibility);

  let statusTimer = null;
  async function save() {
    updateVisibility();
    const checked = form.querySelector('input[name="launchMethod"]:checked');
    const min = parseFloat(String(form.minSizeMB.value).replace(',', '.'));
    await browser.storage.local.set({
      player: player.value,
      customPackage: form.customPackage.value.trim(),
      customName: form.customName.value.trim().slice(0, 30),
      youtubeApp: youtubeApp.value,
      desktopPlayer: desktopPlayer.value,
      desktopPlayerPath: form.desktopPlayerPath.value.trim(),
      rtxSuperResolution: form.rtxSuperResolution.checked,
      rtxHdr: form.rtxHdr.checked,
      smoothMotion: form.smoothMotion.checked,
      launchMethod: checked ? checked.value : V.DEFAULT_SETTINGS.launchMethod,
      showOverlay: form.showOverlay.checked,
      maxHeight: Number(maxHeight.value) || 0,
      showAudio: form.showAudio.checked,
      showVariants: form.showVariants.checked,
      analyzeManifests: form.analyzeManifests.checked,
      minSizeMB: Number.isFinite(min) && min >= 0 ? min : V.DEFAULT_SETTINGS.minSizeMB,
    });
    status.textContent = 'Gespeichert ✓';
    clearTimeout(statusTimer);
    statusTimer = setTimeout(() => (status.textContent = ''), 1800);
  }

  form.addEventListener('change', save);
  form.addEventListener('submit', (e) => {
    e.preventDefault();
    save();
  });
})();
