'use strict';
// Test-Medienserver (wie MiniDLNA/Fritz!Box): SSDP-Antworten per Unicast, Gerätebeschreibung, ContentDirectory „Browse“
// mit Seiten, DIDL-Lite mit Sonderzeichen, Original- und umgewandelter Datei, Vorschaubild und Untertitel.
// Als Programm gestartet gibt er {"http":…, "ssdp":…} aus (für den Kotlin-Kreuztest) und läuft, bis stdin endet.
const http = require('http');
const dgram = require('dgram');
const fs = require('fs');

const esc = (s) => String(s).replace(/[<>&"']/g, (c) => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', '"': '&quot;', "'": '&apos;' }[c]));

function tree(base, video) {
  const items = {
    0: { containers: [{ id: '1', title: 'Filme', n: 4 }, { id: '2', title: 'Serien', n: 1 }, { id: '9', title: 'Leer', n: 0 }], items: [] },
    1: {
      containers: [], items: [
        { id: '1$1', title: 'Urlaub am Meer', cls: 'object.item.videoItem', res: [
          { mime: 'video/mp4', ci: 1, resolution: '640x360', size: 1000, url: `${base}/media/klein.mp4` },
          { mime: 'video/mp4', ci: 0, resolution: '1920x1080', size: video ? fs.statSync(video).size : 5000, duration: '0:00:02.000', url: `${base}/media/urlaub.mp4` }
        ], art: `${base}/art/urlaub.jpg`, sub: `${base}/sub/urlaub.srt` },
        { id: '1$2', title: 'Tom & Jerry – Größte Hits', cls: 'object.item.videoItem.movie', res: [
          { mime: 'video/x-matroska', ci: 0, resolution: '1280x720', size: 7000, duration: '1:02:03.500', url: `${base}/media/tom.mkv` }] },
        { id: '1$3', title: 'Lied', cls: 'object.item.audioItem.musicTrack', res: [{ mime: 'audio/mpeg', ci: 0, size: 300, duration: '0:03:00', url: `${base}/media/lied.mp3` }] },
        { id: '1$4', title: 'Foto', cls: 'object.item.imageItem.photo', res: [{ mime: 'image/jpeg', ci: 0, size: 100, url: `${base}/media/foto.jpg` }] }
      ]
    },
    2: { containers: [{ id: '3', title: 'Staffel 1', n: 230 }], items: [] },
    3: { containers: [], items: Array.from({ length: 230 }, (_, i) => ({ id: `3$${i + 1}`, title: `Folge ${i + 1}`, cls: 'object.item.videoItem', ep: i + 1,
      res: [{ mime: 'video/mp4', ci: 0, size: 10, duration: '0:22:00', url: `${base}/media/folge${i + 1}.mp4` }] })) },
    9: { containers: [], items: [] }
  };
  return items;
}

function didl(entries, parent) {
  let x = '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns:dlna="urn:schemas-dlna-org:metadata-1-0/" xmlns:sec="http://www.sec.co.kr/">';
  for (const e of entries) {
    if (e.containerEntry) {
      x += `<container id="${esc(e.id)}" parentID="${esc(parent)}" childCount="${e.n}" restricted="1"><dc:title>${esc(e.title)}</dc:title><upnp:class>object.container.storageFolder</upnp:class></container>`;
    } else {
      x += `<item id="${esc(e.id)}" parentID="${esc(parent)}" restricted="1"><dc:title>${esc(e.title)}</dc:title><upnp:class>${e.cls}</upnp:class>`;
      if (e.ep) x += `<upnp:episodeNumber>${e.ep}</upnp:episodeNumber>`;
      if (e.art) x += `<upnp:albumArtURI dlna:profileID="JPEG_TN">${esc(e.art)}</upnp:albumArtURI>`;
      if (e.sub) x += `<sec:CaptionInfoEx sec:type="srt">${esc(e.sub)}</sec:CaptionInfoEx>`;
      for (const r of e.res) {
        x += `<res protocolInfo="http-get:*:${r.mime}:DLNA.ORG_OP=01;DLNA.ORG_CI=${r.ci}"${r.size ? ` size="${r.size}"` : ''}${r.duration ? ` duration="${r.duration}"` : ''}${r.resolution ? ` resolution="${r.resolution}"` : ''}>${esc(r.url)}</res>`;
      }
      x += '</item>';
    }
  }
  return x + '</DIDL-Lite>';
}

function description(name) {
  return `<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0"><specVersion><major>1</major><minor>0</minor></specVersion>
<device><deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType><friendlyName>${esc(name)}</friendlyName>
<manufacturer>Test</manufacturer><modelName>FakeDLNA</modelName><modelNumber>1.0</modelNumber><UDN>uuid:4d696e69-444c-164e-9d41-b827eb000001</UDN>
<iconList><icon><mimetype>image/png</mimetype><width>48</width><height>48</height><depth>24</depth><url>/icons/sm.png</url></icon>
<icon><mimetype>image/png</mimetype><width>120</width><height>120</height><depth>24</depth><url>/icons/lrg.png</url></icon></iconList>
<serviceList><service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType><serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId><controlURL>/ctl/ConnectionMgr</controlURL></service>
<service><serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType><serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId><controlURL>/ctl/ContentDir</controlURL><eventSubURL>/evt/ContentDir</eventSubURL><SCPDURL>/ContentDir.xml</SCPDURL></service></serviceList>
</device></root>`;
}

/** Startet den Server. opts: {name, video (Pfad zu einer echten MP4 für /media/urlaub.mp4), host} */
function startFakeDlna(opts = {}) {
  const host = opts.host || '127.0.0.1';
  const state = { browses: [] };
  return new Promise((resolve) => {
    let base = '';
    const server = http.createServer((req, res) => {
      const u = new URL(req.url, base);
      if (req.method === 'GET' && u.pathname === '/rootDesc.xml') {
        res.writeHead(200, { 'Content-Type': 'text/xml; charset="utf-8"' });
        return res.end(description(opts.name || 'Wohnzimmer-NAS'));
      }
      if (req.method === 'POST' && u.pathname === '/ctl/ContentDir') {
        let body = '';
        req.on('data', (c) => { body += c; });
        req.on('end', () => {
          const get = (k) => { const m = new RegExp(`<${k}>([^<]*)</${k}>`).exec(body); return m ? m[1].replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"') : ''; };
          const id = get('ObjectID');
          const start = Number(get('StartingIndex')) || 0;
          const count = Math.min(Number(get('RequestedCount')) || 1000, 100); // Server liefert höchstens 100 pro Seite
          state.browses.push({ id, start, action: req.headers.soapaction });
          const node = tree(base, opts.video)[id];
          if (!node) {
            res.writeHead(500, { 'Content-Type': 'text/xml' });
            return res.end('<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>701</errorCode><errorDescription>No such object</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>');
          }
          const all = [...node.containers.map((c) => ({ ...c, containerEntry: true })), ...node.items];
          const page = all.slice(start, start + count);
          const result = didl(page, id);
          res.writeHead(200, { 'Content-Type': 'text/xml; charset="utf-8"' });
          res.end(`<?xml version="1.0" encoding="utf-8"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1"><Result>${esc(result)}</Result><NumberReturned>${page.length}</NumberReturned><TotalMatches>${all.length}</TotalMatches><UpdateID>1</UpdateID></u:BrowseResponse></s:Body></s:Envelope>`);
        });
        return;
      }
      if (req.method === 'GET' && u.pathname === '/media/urlaub.mp4' && opts.video) {
        const size = fs.statSync(opts.video).size;
        const m = /bytes=(\d+)-(\d*)/.exec(req.headers.range || '');
        if (m) {
          const a = Number(m[1]);
          const b = m[2] ? Number(m[2]) : size - 1;
          res.writeHead(206, { 'Content-Type': 'video/mp4', 'Content-Range': `bytes ${a}-${b}/${size}`, 'Content-Length': b - a + 1, 'Accept-Ranges': 'bytes' });
          return fs.createReadStream(opts.video, { start: a, end: b }).pipe(res);
        }
        res.writeHead(200, { 'Content-Type': 'video/mp4', 'Content-Length': size, 'Accept-Ranges': 'bytes' });
        return fs.createReadStream(opts.video).pipe(res);
      }
      if (req.method === 'GET' && u.pathname === '/sub/urlaub.srt') {
        res.writeHead(200, { 'Content-Type': 'text/srt; charset=utf-8' });
        return res.end('1\n00:00:00,000 --> 00:00:01,900\nHallo vom Server – Grüße\n');
      }
      if (req.method === 'GET' && (u.pathname.startsWith('/art/') || u.pathname.startsWith('/icons/'))) {
        // 1×1-PNG
        res.writeHead(200, { 'Content-Type': 'image/png' });
        return res.end(Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64'));
      }
      res.writeHead(404); res.end();
    });
    server.listen(opts.port || 0, host, () => {
      base = `http://${host}:${server.address().port}`;
      const ssdp = dgram.createSocket('udp4');
      ssdp.on('message', (msg, rinfo) => {
        const t = String(msg);
        if (!/^M-SEARCH/.test(t)) return;
        const st = (/\r\nST:\s*(.+)\r\n/i.exec(t) || [])[1] || '';
        if (!/MediaServer|ContentDirectory|ssdp:all/i.test(st)) return;
        const reply = `HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: ${base}/rootDesc.xml\r\nSERVER: Linux UPnP/1.0 FakeDLNA/1.0\r\nST: ${st.trim()}\r\nUSN: uuid:4d696e69-444c-164e-9d41-b827eb000001::${st.trim()}\r\n\r\n`;
        ssdp.send(Buffer.from(reply), rinfo.port, rinfo.address);
      });
      ssdp.bind(0, host, () => {
        resolve({
          base, port: server.address().port, ssdpPort: ssdp.address().port, state,
          close: () => new Promise((r) => { try { ssdp.close(); } catch (_) { /* egal */ } server.close(() => r()); server.closeAllConnections && server.closeAllConnections(); })
        });
      });
    });
  });
}

module.exports = { startFakeDlna };

if (require.main === module) {
  startFakeDlna({ name: process.argv[2] || 'Wohnzimmer-NAS' }).then((s) => {
    process.stdout.write(JSON.stringify({ http: s.port, ssdp: s.ssdpPort, base: s.base }) + '\n');
    process.stdin.resume();
    process.stdin.on('end', () => s.close().then(() => process.exit(0)));
  });
}
