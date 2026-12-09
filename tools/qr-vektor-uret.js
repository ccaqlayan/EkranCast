// pardus/qr.js karekod ureticisinin cikisini tablet okuyucusuyla (QrCodeFrameDecoder) capraz sinamak icin
// app/src/test/resources/qr_vektorleri.txt dosyasini uretir: her surum (1-6) x her maske (0-7).
// Calistirma: node tools/qr-vektor-uret.js
const fs = require('fs');
const path = require('path');
const qr = require('../pardus/qr.js');
const texts = [
  'ekrancast:9B',
  'ekrancast:tahta?k=12345678',
  'ekrancast:tahta?k=87654321&m=10.0.0.5',
  'ekrancast:tahta?k=00000000&m=192.168.1.50,10.0.0.5',
  'ekrancast:tahta?k=11223344&m=192.168.100.150,172.16.254.1',
  'ekrancast:tahta?k=99887766&m=192.168.100.150,172.16.254.101,10.200.30.4',
  'ekrancast:tahta?k=55555555&m=192.168.100.150,172.16.254.101,10.200.30.4&x=' + 'ab'.repeat(11),
  'Türkçe ğüşıöç 9B',
];
const lines = [];
for (const t of texts) {
  for (let mask = 0; mask < 8; mask++) {
    const r = qr.encode(t, mask);
    lines.push([Buffer.from(t, 'utf8').toString('base64'), r.version, mask, r.modules.map(row => row.map(b => (b ? '1' : '0')).join('')).join('/')].join('\t'));
  }
  const auto = qr.encode(t);
  lines.push([Buffer.from(t, 'utf8').toString('base64'), auto.version, -1, auto.modules.map(row => row.map(b => (b ? '1' : '0')).join('')).join('/')].join('\t'));
}
const out = path.join(__dirname, '..', 'app', 'src', 'test', 'resources', 'qr_vektorleri.txt');
fs.writeFileSync(out, lines.join('\n') + '\n');
console.log(lines.length + ' vektor, surumler: ' + [...new Set(lines.map(l => l.split('\t')[1]))].join(','));
