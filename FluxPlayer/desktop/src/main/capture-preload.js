'use strict';
// Brücke für das unsichtbare Aufnahmefenster (ganzer Bildschirm) und das Hinweisfenster „wird geteilt“.
const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('cap', {
  config: (cfg) => ipcRenderer.send('capture:config', cfg),
  video: (ts, key, data) => ipcRenderer.send('capture:video', ts, key, data),
  audio: (ts, data) => ipcRenderer.send('capture:audio', ts, data),
  ready: (info) => ipcRenderer.send('capture:ready', info),
  error: (msg) => ipcRenderer.send('capture:error', msg),
  stats: (s) => ipcRenderer.send('capture:stats', s),
  stopSharing: () => ipcRenderer.send('screen:stop-click'),
  hover: (on) => ipcRenderer.send('indicator:hover', !!on),
  on: (channel, fn) => {
    if (!['capture:need-key', 'capture:backlog', 'indicator:ping'].includes(channel)) return;
    ipcRenderer.on(channel, (_e, ...args) => fn(...args));
  }
});
