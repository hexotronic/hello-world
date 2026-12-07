'use strict';
// Sichere Brücke zwischen Oberfläche und Hauptprozess (kein Node-Zugriff in der Oberfläche).
const { contextBridge, ipcRenderer, webUtils } = require('electron');

const call = (ch) => (...args) => ipcRenderer.invoke(ch, ...args);

contextBridge.exposeInMainWorld('flux', {
  app: { info: call('app:info'), gpu: call('gpu:info'), gpuDiag: call('gpu:diag'), session: (s) => ipcRenderer.send('app:session', s), recover: call('app:recover'), relaunch: call('app:relaunch') },
  settings: { get: call('settings:get'), set: call('settings:set') },
  window: { fullscreen: call('window:fullscreen'), title: call('window:title'), keepAwake: call('power:keepAwake'), mini: call('window:mini'), onTop: call('window:onTop') },
  dialogs: { openFiles: call('dialog:openFiles'), openSubtitle: call('dialog:openSubtitle'), openFolder: call('dialog:openFolder'), openFolderVideos: call('dialog:openFolderVideos'), saveSnapshot: call('dialog:saveSnapshot'), savePlaylist: call('dialog:savePlaylist') },
  files: { url: call('files:url'), siblings: call('files:siblings'), readPlaylist: call('files:readPlaylist'), pathOf: (file) => webUtils.getPathForFile(file),
    subtitlesFor: call('files:subtitlesFor'), readSubtitle: call('files:readSubtitle'), listVideos: call('files:listVideos'), expand: call('files:expand') },
  thumbs: { save: call('thumbs:save'), get: call('thumbs:get'), remove: call('thumbs:remove') },
  library: { scan: call('library:scan'), thumb: call('library:thumb') },
  clip: { export: call('clip:export'), cancel: call('clip:cancel'), pending: call('clip:pending'), redo: call('clip:redo') },
  convert: { info: call('convert:info'), add: call('convert:add'), list: call('convert:list'), cancel: call('convert:cancel'), remove: call('convert:remove'), pause: call('convert:pause'), resume: call('convert:resume') },
  nas: { devices: call('nas:devices'), discover: call('nas:discover'), probe: call('nas:probe'), add: call('nas:add'), rename: call('nas:rename'), remove: call('nas:remove'), list: call('nas:list') },
  party: {
    start: call('party:start'), end: call('party:end'), setMedia: call('party:setMedia'), update: call('party:update'), hostStatus: call('party:hostStatus'),
    rights: call('party:rights'), kick: call('party:kick'), say: call('party:say'), react: call('party:react'), act: call('party:act'),
    join: call('party:join'), leave: call('party:leave'), view: call('party:view'), clock: call('party:clock'), nearby: call('party:nearby')
  },
  gdrive: { state: call('gdrive:state'), setClient: call('gdrive:setClient'), login: call('gdrive:login'), cancelLogin: call('gdrive:cancelLogin'), logout: call('gdrive:logout'), list: call('gdrive:list'), openLink: call('gdrive:openLink'), forgetLink: call('gdrive:forgetLink'), thumb: call('gdrive:thumb') },
  dlna: { discover: call('dlna:discover'), add: call('dlna:add'), forget: call('dlna:forget'), browse: call('dlna:browse'), text: call('dlna:text') },
  snapshot: { save: call('snapshot:save'), copy: call('clipboard:image'), show: call('shell:showItem') },
  lan: {
    me: call('lan:me'), regenerateCode: call('lan:regenerateCode'), devices: call('lan:devices'), addManual: call('lan:addManual'),
    pair: call('lan:pair'), forget: call('lan:forget'), removeClient: call('lan:removeClient'), library: call('lan:library'),
    mediaUrl: call('lan:mediaUrl'), status: call('lan:status'), control: call('lan:control'), cast: call('lan:cast'),
    check: call('lan:check'), continue: call('lan:continue'),
    replyStatus: (id, st) => ipcRenderer.send('lan:status-reply', id, st)
  },
  upscalers: { list: call('upscalers:list'), read: call('upscalers:read'), remove: call('upscalers:delete'), import: call('upscalers:import'), download: call('upscalers:download') },
  vpn: { state: call('vpn:state'), blocked: call('vpn:blocked') },
  openExternal: call('shell:open'),
  firewall: { status: call('firewall:status'), allow: call('firewall:allow') },
  mirror: {
    start: call('mirror:start'), invite: call('mirror:invite'), stop: call('mirror:stop'),
    config: (cfg) => ipcRenderer.send('mirror:config', cfg),
    video: (ts, key, data) => ipcRenderer.send('mirror:video', ts, key, data),
    audio: (ts, data) => ipcRenderer.send('mirror:audio', ts, data)
  },
  media: {
    status: call('media:status'), probe: call('media:probe'), sniff: call('media:sniff'), open: call('media:open'), close: call('media:close'), download: call('media:download'), extractSubtitle: call('media:extractSubtitle')
  },
  enhance: {
    status: call('enhance:status'), plan: call('enhance:plan'), download: call('enhance:download'), start: call('enhance:start'),
    cancel: call('enhance:cancel'), reveal: call('enhance:reveal'), segment: call('enhance:segment'), audio: call('enhance:audio'),
    pause: call('enhance:pause'), resume: call('enhance:resume'), discard: call('enhance:discard')
  },
  screen: { share: call('screen:share'), stop: call('screen:stop'), state: call('screen:state'), showBanner: () => ipcRenderer.send('screen:show-indicator') },
  remote: {
    connect: call('remote:connect'), open: call('remote:open'), close: call('remote:close'),
    trusted: call('remote:trusted'), untrust: call('remote:untrust'),
    input: (url, events) => ipcRenderer.send('remote:input', url, events)
  },
  on: (channel, fn) => {
    const allowed = ['lan:cast', 'lan:control', 'lan:status-request', 'lan:devices', 'lan:paired', 'lan:error', 'lan:mirror', 'mirror:need-key', 'mirror:clients', 'mirror:backlog', 'screen:state', 'open-files', 'window:fullscreen', 'media:download-progress', 'enhance:progress', 'enhance:download-progress', 'gpu:changed', 'gpu:crashed', 'window:mini', 'clip:progress', 'dlna:found', 'convert:update', 'nas:found', 'vpn:changed', 'gdrive:changed', 'party:event', 'party:command', 'party:view'];
    if (!allowed.includes(channel)) return () => {};
    const h = (_e, ...args) => fn(...args);
    ipcRenderer.on(channel, h);
    return () => ipcRenderer.removeListener(channel, h);
  }
});
