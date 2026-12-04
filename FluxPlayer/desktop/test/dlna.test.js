'use strict';
// Medienserver im Heimnetz (DLNA/UPnP): XML-Leser, SSDP, Gerätebeschreibung, Ordner mit Seiten, Auswahl der Datei.
const test = require('node:test');
const assert = require('node:assert');
const D = require('../src/main/dlna');
const { startFakeDlna } = require('./fixtures/fake-dlna');

test('XML-Leser: Namensräume, Entitäten, CDATA, Kommentare, kaputte Stellen', () => {
  const doc = D.parseXml('<?xml version="1.0"?><!-- x --><a:root xmlns:a="u"><dc:title>Tom &amp; Jerry &#228;&#x00FC; &lt;b&gt;</dc:title>' +
    '<x attr=\'1 &quot;2&quot;\' other="z"/><![CDATA[<roh>]]><y>eins<z>zwei</z></y><kaputt></root>');
  const root = doc.children[0];
  assert.equal(root.name, 'root');
  assert.equal(root.children[0].name, 'title');
  assert.equal(root.children[0].text, 'Tom & Jerry äü <b>');
  assert.equal(root.children[1].attrs.attr, '1 "2"');
  assert.match(root.text, /<roh>/);
  assert.equal(root.children[2].children[0].text, 'zwei');
  assert.equal(D.decodeEntities('&unbekannt; &#99999999;'), '&unbekannt; &#99999999;');
});

test('SSDP: Suche, Antworten auswerten (nur Medienserver, keine Abmeldungen)', () => {
  const m = D.mSearch(D.MEDIA_SERVER);
  assert.match(m, /^M-SEARCH \* HTTP\/1\.1\r\n/);
  assert.match(m, /MAN: "ssdp:discover"/);
  assert.match(m, /\r\nST: urn:schemas-upnp-org:device:MediaServer:1\r\n/);
  assert.ok(m.endsWith("\r\n\r\n"));
  const ok = D.parseSsdp('HTTP/1.1 200 OK\r\nLocation: http://192.168.178.1:49000/MediaServerDevDesc.xml\r\nST: urn:schemas-upnp-org:device:MediaServer:1\r\nUSN: uuid:x\r\n\r\n');
  assert.equal(ok.location, 'http://192.168.178.1:49000/MediaServerDevDesc.xml');
  assert.equal(D.parseSsdp('HTTP/1.1 200 OK\r\nLOCATION: http://1.2.3.4/x.xml\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n'), null);
  assert.equal(D.parseSsdp('NOTIFY * HTTP/1.1\r\nLOCATION: http://1.2.3.4/x.xml\r\nNT: urn:schemas-upnp-org:device:MediaServer:1\r\nNTS: ssdp:byebye\r\n\r\n'), null);
  assert.ok(D.parseSsdp('NOTIFY * HTTP/1.1\r\nLOCATION: http://1.2.3.4/x.xml\r\nNT: urn:schemas-upnp-org:service:ContentDirectory:1\r\nNTS: ssdp:alive\r\n\r\n'));
  assert.equal(D.parseSsdp('HTTP/1.1 200 OK\r\nLOCATION: file:///etc/passwd\r\nST: urn:schemas-upnp-org:device:MediaServer:1\r\n\r\n'), null);
  assert.deepEqual(D.localV4({ eth0: [{ family: 'IPv4', address: '192.168.1.5', internal: false }, { family: 'IPv6', address: 'fe80::1', internal: false }], lo: [{ family: 'IPv4', address: '127.0.0.1', internal: true }] }), ['192.168.1.5']);
});

test('Dauer, protocolInfo und beste Datei', () => {
  assert.equal(D.parseDuration('1:02:03.500'), 3723.5);
  assert.equal(D.parseDuration('0:00:02'), 2);
  assert.equal(D.parseDuration(''), 0);
  assert.deepEqual(D.parseProtocolInfo('http-get:*:video/mp4:DLNA.ORG_PN=AVC;DLNA.ORG_CI=1'), { proto: 'http-get', mime: 'video/mp4', converted: true });
  const best = D.pickResource([
    { url: 'a', mime: 'video/mp4', converted: true, resolution: '1920x1080' },
    { url: 'b', mime: 'video/mp4', converted: false, resolution: '640x360' },
    { url: 'c', mime: 'video/mp4', converted: false, resolution: '1280x720' },
    { url: 'd', mime: 'text/srt', converted: false }
  ]);
  assert.equal(best.url, 'c', 'Original vor Umwandlung, dann höchste Auflösung');
});

test('Adresse von Hand: Kandidaten', () => {
  assert.deepEqual(D.manualCandidates('http://nas:8200/rootDesc.xml'), ['http://nas:8200/rootDesc.xml']);
  const c = D.manualCandidates('192.168.178.1:49000');
  assert.ok(c.includes('http://192.168.178.1:49000/rootDesc.xml'));
  assert.ok(c.every((x) => x.startsWith('http://192.168.178.1:49000/')));
  const d = D.manualCandidates('nas.local');
  assert.ok(d.includes('http://nas.local:8200/rootDesc.xml'));
  assert.ok(d.includes('http://nas.local:49000/description.xml'));
  assert.deepEqual(D.manualCandidates('  '), []);
});

test('Testserver: finden, beschreiben, Ordner mit Seiten durchsuchen', async () => {
  const srv = await startFakeDlna({ name: 'Wohnzimmer-NAS & Co' });
  try {
    const seen = [];
    const found = await D.discover({ timeout: 1500, multicast: false, targets: [{ address: '127.0.0.1', port: srv.ssdpPort }], onServer: (s) => seen.push(s.name) });
    assert.equal(found.length, 1, 'beide Suchbegriffe antworten, aber nur ein Server');
    const s = found[0];
    assert.deepEqual(seen, ['Wohnzimmer-NAS & Co']);
    assert.equal(s.id, '4d696e69-444c-164e-9d41-b827eb000001');
    assert.equal(s.controlUrl, srv.base + '/ctl/ContentDir');
    assert.equal(s.icon, srv.base + '/icons/lrg.png');
    assert.equal(s.model, 'FakeDLNA 1.0');

    const root = await D.browseAll(s, '0');
    assert.deepEqual(root.containers.map((c) => [c.id, c.title, c.count]), [['1', 'Filme', 4], ['2', 'Serien', 1], ['9', 'Leer', 0]]);
    assert.match(srv.state.browses[0].action, /ContentDirectory:1#Browse/);

    const filme = await D.browseAll(s, '1');
    assert.equal(filme.items.length, 3, 'Bilder werden ausgelassen');
    assert.equal(filme.truncated, false, 'ausgelassene Bilder sind kein abgeschnittener Ordner');
    const [urlaub, tom, lied] = filme.items;
    assert.equal(urlaub.url, srv.base + '/media/urlaub.mp4', 'Original statt umgewandelter Fassung');
    assert.equal(urlaub.resolution, '1920x1080');
    assert.equal(urlaub.thumb, srv.base + '/art/urlaub.jpg');
    assert.equal(urlaub.subtitle, srv.base + '/sub/urlaub.srt');
    assert.equal(tom.title, 'Tom & Jerry – Größte Hits');
    assert.equal(tom.mime, 'video/x-matroska');
    assert.equal(tom.duration, 3723.5);
    assert.equal(lied.kind, 'audio');

    const staffel = await D.browseAll(s, '3');
    assert.equal(staffel.items.length, 230, 'alle Seiten (Server liefert je 100)');
    assert.equal(staffel.items[229].title, 'Folge 230');
    assert.equal(staffel.items[229].episode, 230);
    assert.equal(staffel.truncated, false);
    const kurz = await D.browseAll(s, '3', { max: 150, page: 100 });
    assert.equal(kurz.truncated, true);

    await assert.rejects(D.browse(s, 'gibtsnicht'), /Fehler 500: No such object/);
    const manual = await D.describeManual(srv.base.replace('http://', ''));
    assert.equal(manual.id, s.id);
    await assert.rejects(D.describeManual('127.0.0.1:1'), /kein Medienserver/);
  } finally {
    await srv.close();
  }
});
