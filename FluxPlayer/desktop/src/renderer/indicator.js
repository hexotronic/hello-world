'use strict';
/* global cap */
const q = new URLSearchParams(location.search);
const from = q.get('from') || '';
document.getElementById('t').textContent = q.get('control') === '1'
  ? (from ? `${from} sieht und steuert diesen PC` : 'Bildschirm wird geteilt – Steuerung erlaubt')
  : (from ? `Bildschirm wird mit ${from} geteilt` : 'Bildschirm wird geteilt');
document.getElementById('stop').addEventListener('click', () => cap.stopSharing());
// Ablaufbalken: zeigt, wann sich die Leiste ausblendet (Maus darauf = bleibt)
const bar = document.getElementById('left');
function countdown(sec) {
  bar.style.transition = 'none';
  bar.style.transform = 'scaleX(1)';
  bar.hidden = !(sec > 0);
  if (!(sec > 0)) return;
  void bar.offsetWidth;
  bar.style.transition = `transform ${sec}s linear`;
  bar.style.transform = 'scaleX(0)';
}
countdown(Number(q.get('sec')) || 0);
cap.on('indicator:ping', (sec) => countdown(sec));
document.body.addEventListener('mouseenter', () => { cap.hover(true); bar.style.transition = 'none'; bar.style.transform = 'scaleX(1)'; });
document.body.addEventListener('mouseleave', () => { cap.hover(false); if (!bar.hidden) { void bar.offsetWidth; bar.style.transition = 'transform 2s linear'; bar.style.transform = 'scaleX(0)'; } });
