'use strict';
/* global cap */
const q = new URLSearchParams(location.search);
const from = q.get('from') || '';
document.getElementById('t').textContent = q.get('control') === '1'
  ? (from ? `${from} sieht und steuert diesen PC` : 'Bildschirm wird geteilt – Steuerung erlaubt')
  : (from ? `Bildschirm wird mit ${from} geteilt` : 'Bildschirm wird geteilt');
document.getElementById('stop').addEventListener('click', () => cap.stopSharing());
