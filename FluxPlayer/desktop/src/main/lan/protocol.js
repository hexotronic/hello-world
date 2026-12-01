'use strict';
// FluxLink v1 – gemeinsame Konstanten (siehe docs/FluxLink.md)

const PROTOCOL = 1;
const DISCOVERY_PORT = 47820;
const HTTP_PORT = 47821;
const HTTP_PORT_MAX = 47830;
const BEACON_MS = 5000;
const EXPIRE_MS = 16000;

const MIME = {
  mp4: 'video/mp4', m4v: 'video/mp4', mov: 'video/quicktime', mkv: 'video/x-matroska', webm: 'video/webm',
  avi: 'video/x-msvideo', ts: 'video/mp2t', m2ts: 'video/mp2t', mts: 'video/mp2t', wmv: 'video/x-ms-wmv',
  flv: 'video/x-flv', '3gp': 'video/3gpp', mpg: 'video/mpeg', mpeg: 'video/mpeg', ogv: 'video/ogg',
  mp3: 'audio/mpeg', m4a: 'audio/mp4', aac: 'audio/aac', flac: 'audio/flac', ogg: 'audio/ogg', opus: 'audio/ogg',
  wav: 'audio/wav', divx: 'video/x-msvideo', asf: 'video/x-ms-asf', vob: 'video/mpeg', rmvb: 'application/vnd.rn-realmedia-vbr',
  rm: 'application/vnd.rn-realmedia', f4v: 'video/mp4', m2v: 'video/mpeg', '3g2': 'video/3gpp2', ogm: 'video/ogg', mxf: 'application/mxf'
};

function extOf(name) {
  const m = /\.([A-Za-z0-9]+)$/.exec(String(name || ''));
  return m ? m[1].toLowerCase() : '';
}

function mimeFor(name) {
  return MIME[extOf(name)] || 'application/octet-stream';
}

function isMediaFile(name) {
  return extOf(name) in MIME;
}

function isVideoFile(name) {
  return mimeFor(name).startsWith('video/');
}

module.exports = { PROTOCOL, DISCOVERY_PORT, HTTP_PORT, HTTP_PORT_MAX, BEACON_MS, EXPIRE_MS, MIME, extOf, mimeFor, isMediaFile, isVideoFile };
