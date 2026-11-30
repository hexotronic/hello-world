'use strict';
const test = require('node:test');
const assert = require('node:assert');
const fw = require('../src/main/firewall');

test('Firewall-Auswertung: öffentliches Netz ohne Freigabe / mit Sperre / freigegeben', () => {
  // typisch nach „Zugriff zulassen“ nur für private Netzwerke: Erlauben privat, Blockieren öffentlich
  const prompt = [
    { action: 'Allow', enabled: 'True', profile: 'Private' },
    { action: 'Block', enabled: 'True', profile: 'Public' }
  ];
  const fwOn = [{ name: 'Public', enabled: 'True' }, { name: 'Private', enabled: 'True' }, { name: 'Domain', enabled: 'True' }];
  let r = fw.evaluate({ rules: prompt, categories: ['Public'], profiles: fwOn });
  assert.equal(r.state, 'blocked');
  assert.match(r.reason, /öffentlichen Netzwerk/);
  assert.equal(fw.evaluate({ rules: prompt, categories: ['Private'], profiles: fwOn }).state, 'ok');
  // keine Regel -> blockiert (Windows blockiert eingehend standardmäßig)
  assert.equal(fw.evaluate({ rules: [], categories: ['Private'], profiles: fwOn }).state, 'blocked');
  // unsere Regel (alle Profile)
  assert.equal(fw.evaluate({ rules: [{ action: 'Allow', enabled: 'True', profile: 'Any' }], categories: ['Public'], profiles: fwOn }).state, 'ok');
  // Firewall für das Profil ausgeschaltet -> ok
  assert.equal(fw.evaluate({ rules: [], categories: ['Public'], profiles: [{ name: 'Public', enabled: 'False' }] }).state, 'ok');
  // mehrere Profile in einer Regel, Einzelwerte statt Listen (ConvertTo-Json)
  assert.equal(fw.evaluate({ rules: { action: 'Allow', enabled: 'True', profile: 'Private, Public' }, categories: 'Public', profiles: fwOn }).state, 'ok');
  assert.equal(fw.evaluate({ rules: [], categories: ['DomainAuthenticated'], profiles: [{ name: 'Domain', enabled: 'True' }] }).state, 'blocked');
  assert.equal(fw.evaluate(null).state, 'unknown');
});

test('Firewall-Skripte: Pfade mit Leerzeichen, Umlauten und Apostroph', () => {
  const exe = "C:\\Users\\Jürgen O'Neil\\FluxPlayer 1.8.1\\FluxPlayer.exe";
  const cmd = fw.allowScript(exe, 'C:\\Temp\\ok.txt');
  assert.match(cmd, /^@echo off\r\nchcp 65001/);
  assert.ok(cmd.includes(`delete rule name=all program="${exe}"`));
  assert.ok(cmd.includes(`add rule name="FluxPlayer (FluxLink)" dir=in action=allow program="${exe}" enable=yes profile=any`));
  assert.ok(cmd.includes('if %errorlevel%==0 echo ok>"C:\\Temp\\ok.txt"'));
  const ps = fw.statusScript(exe);
  assert.ok(ps.includes("$p = 'C:\\Users\\Jürgen O''Neil\\FluxPlayer 1.8.1\\FluxPlayer.exe'"), 'Apostroph für PowerShell verdoppelt');
  assert.match(ps, /ConvertTo-Json -Compress/);
});
