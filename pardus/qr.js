/*
 * EkranCast karekod ureticisi (tahtadaki "Tablete kablosuz bagla" sayfasi icin).
 * Bayt kipi, hata duzeltme M, surum 1-6 (en cok 106 bayt). Chrome 109 / eski tarayicilarla uyumlu duz JS.
 * Kullanim: EkranCastQR.encode(metin[, maske]) -> { size, modules: [[bool]] }  ;  EkranCastQR.draw(canvas, metin)
 */
(function (root) {
  'use strict';

  // Surum basina (M seviyesi): blok basina hata duzeltme kod sozcugu, blok sayisi, blok basina veri kod sozcugu.
  var VERSIONS = [
    null,
    { ec: 10, blocks: 1, data: 16, align: [] },
    { ec: 16, blocks: 1, data: 28, align: [6, 18] },
    { ec: 26, blocks: 1, data: 44, align: [6, 22] },
    { ec: 18, blocks: 2, data: 32, align: [6, 26] },
    { ec: 24, blocks: 2, data: 43, align: [6, 30] },
    { ec: 16, blocks: 4, data: 27, align: [6, 34] }
  ];

  // GF(256), indirgeyici x^8 + x^4 + x^3 + x^2 + 1
  var EXP = new Array(512);
  var LOG = new Array(256);
  (function () {
    var x = 1;
    for (var i = 0; i < 255; i++) {
      EXP[i] = x;
      LOG[x] = i;
      x <<= 1;
      if (x & 0x100) x ^= 0x11d;
    }
    for (var j = 255; j < 512; j++) EXP[j] = EXP[j - 255];
  })();

  function gmul(a, b) {
    if (a === 0 || b === 0) return 0;
    return EXP[LOG[a] + LOG[b]];
  }

  // (x - a^0)(x - a^1)...(x - a^(n-1)) katsayilari, en yuksek derece basta (bas katsayi 1 atilir).
  function generator(n) {
    var g = [1];
    for (var i = 0; i < n; i++) {
      var next = new Array(g.length + 1);
      for (var k = 0; k < next.length; k++) next[k] = 0;
      for (var j = 0; j < g.length; j++) {
        next[j] ^= g[j];
        next[j + 1] ^= gmul(g[j], EXP[i]);
      }
      g = next;
    }
    return g.slice(1);
  }

  function rsRemainder(data, n) {
    var gen = generator(n);
    var rem = new Array(n);
    for (var i = 0; i < n; i++) rem[i] = 0;
    for (var d = 0; d < data.length; d++) {
      var factor = data[d] ^ rem[0];
      rem.shift();
      rem.push(0);
      for (var k = 0; k < n; k++) rem[k] ^= gmul(gen[k], factor);
    }
    return rem;
  }

  function utf8Bytes(text) {
    var s = unescape(encodeURIComponent(String(text)));
    var out = [];
    for (var i = 0; i < s.length; i++) out.push(s.charCodeAt(i));
    return out;
  }

  function codewords(bytes, v) {
    var info = VERSIONS[v];
    var capacity = info.data * info.blocks;
    var bits = [];
    function put(value, len) {
      for (var i = len - 1; i >= 0; i--) bits.push((value >>> i) & 1);
    }
    put(4, 4); // bayt kipi
    put(bytes.length, 8);
    for (var i = 0; i < bytes.length; i++) put(bytes[i], 8);
    var room = capacity * 8;
    for (var t = 0; t < 4 && bits.length < room; t++) bits.push(0);
    while (bits.length % 8) bits.push(0);
    var data = [];
    for (var b = 0; b < bits.length; b += 8) {
      var x = 0;
      for (var k = 0; k < 8; k++) x = (x << 1) | bits[b + k];
      data.push(x);
    }
    for (var p = 0; data.length < capacity; p++) data.push(p % 2 ? 0x11 : 0xec);

    // Bloklara bol, hata duzeltmeyi hesapla, sutun sutun ic ice yaz.
    var blocks = [];
    var ecs = [];
    for (var bi = 0; bi < info.blocks; bi++) {
      var blk = data.slice(bi * info.data, (bi + 1) * info.data);
      blocks.push(blk);
      ecs.push(rsRemainder(blk, info.ec));
    }
    var out = [];
    for (var c = 0; c < info.data; c++) for (var q = 0; q < info.blocks; q++) out.push(blocks[q][c]);
    for (var e = 0; e < info.ec; e++) for (var r = 0; r < info.blocks; r++) out.push(ecs[r][e]);
    return out;
  }

  function maskBit(mask, r, c) {
    switch (mask) {
      case 0: return (r + c) % 2 === 0;
      case 1: return r % 2 === 0;
      case 2: return c % 3 === 0;
      case 3: return (r + c) % 3 === 0;
      case 4: return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
      case 5: return ((r * c) % 2) + ((r * c) % 3) === 0;
      case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
      default: return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
    }
  }

  function formatBits(mask) {
    var data = (0 << 3) | mask; // M seviyesi = 00
    var rem = data;
    for (var i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
    return ((data << 10) | rem) ^ 0x5412;
  }

  function build(v, cw, mask) {
    var size = 17 + 4 * v;
    var m = [];
    var fn = [];
    for (var y = 0; y < size; y++) {
      m.push(new Array(size));
      fn.push(new Array(size));
      for (var x = 0; x < size; x++) {
        m[y][x] = false;
        fn[y][x] = false;
      }
    }
    function set(x, y, dark) {
      m[y][x] = dark;
      fn[y][x] = true;
    }

    // Zamanlama cizgileri
    for (var i = 0; i < size; i++) {
      set(6, i, i % 2 === 0);
      set(i, 6, i % 2 === 0);
    }
    // Bulucu desenleri (ayirici dahil)
    function finder(cx, cy) {
      for (var dy = -4; dy <= 4; dy++) {
        for (var dx = -4; dx <= 4; dx++) {
          var xx = cx + dx;
          var yy = cy + dy;
          if (xx < 0 || yy < 0 || xx >= size || yy >= size) continue;
          var d = Math.max(Math.abs(dx), Math.abs(dy));
          set(xx, yy, d !== 2 && d !== 4);
        }
      }
    }
    finder(3, 3);
    finder(size - 4, 3);
    finder(3, size - 4);
    // Hizalama desenleri
    var al = VERSIONS[v].align;
    for (var a = 0; a < al.length; a++) {
      for (var b = 0; b < al.length; b++) {
        if ((a === 0 && b === 0) || (a === 0 && b === al.length - 1) || (a === al.length - 1 && b === 0)) continue;
        for (var ay = -2; ay <= 2; ay++) {
          for (var ax = -2; ax <= 2; ax++) {
            set(al[a] + ax, al[b] + ay, Math.max(Math.abs(ax), Math.abs(ay)) !== 1);
          }
        }
      }
    }
    // Bicim bilgisi alanlari (once ayrilir, sonra yazilir)
    function drawFormat(bits) {
      function bit(k) { return ((bits >>> k) & 1) === 1; }
      for (var k = 0; k <= 5; k++) set(8, k, bit(k));
      set(8, 7, bit(6));
      set(8, 8, bit(7));
      set(7, 8, bit(8));
      for (var k2 = 9; k2 < 15; k2++) set(14 - k2, 8, bit(k2));
      for (var k3 = 0; k3 < 8; k3++) set(size - 1 - k3, 8, bit(k3));
      for (var k4 = 8; k4 < 15; k4++) set(8, size - 15 + k4, bit(k4));
      set(8, size - 8, true); // karanlik modul
    }
    drawFormat(0);

    // Veri bitleri: sagdan sola iki sutunluk seritler, zikzak.
    var total = cw.length * 8;
    var idx = 0;
    for (var right = size - 1; right >= 1; right -= 2) {
      if (right === 6) right = 5;
      for (var vert = 0; vert < size; vert++) {
        for (var j = 0; j < 2; j++) {
          var xx2 = right - j;
          var upward = ((right + 1) & 2) === 0;
          var yy2 = upward ? size - 1 - vert : vert;
          if (fn[yy2][xx2]) continue;
          var dark = false;
          if (idx < total) dark = ((cw[idx >>> 3] >>> (7 - (idx & 7))) & 1) === 1;
          idx++;
          m[yy2][xx2] = dark !== maskBit(mask, yy2, xx2);
        }
      }
    }
    drawFormat(formatBits(mask));
    return m;
  }

  // Standart ceza puani (dusuk olan maske secilir).
  function penalty(m) {
    var size = m.length;
    var score = 0;
    var r, c, k;
    for (var pass = 0; pass < 2; pass++) {
      for (r = 0; r < size; r++) {
        var run = 1;
        for (c = 1; c <= size; c++) {
          var cur = c < size ? (pass ? m[c][r] : m[r][c]) : null;
          var prev = pass ? m[c - 1][r] : m[r][c - 1];
          if (cur === prev) {
            run++;
          } else {
            if (run >= 5) score += run - 2;
            run = 1;
          }
        }
      }
    }
    for (r = 0; r < size - 1; r++) {
      for (c = 0; c < size - 1; c++) {
        var v = m[r][c];
        if (v === m[r][c + 1] && v === m[r + 1][c] && v === m[r + 1][c + 1]) score += 3;
      }
    }
    var pat1 = [true, false, true, true, true, false, true, false, false, false, false];
    var pat2 = [false, false, false, false, true, false, true, true, true, false, true];
    for (r = 0; r < size; r++) {
      for (c = 0; c + 11 <= size; c++) {
        var h1 = true, h2 = true, v1 = true, v2 = true;
        for (k = 0; k < 11; k++) {
          if (m[r][c + k] !== pat1[k]) h1 = false;
          if (m[r][c + k] !== pat2[k]) h2 = false;
          if (m[c + k][r] !== pat1[k]) v1 = false;
          if (m[c + k][r] !== pat2[k]) v2 = false;
        }
        score += 40 * ((h1 ? 1 : 0) + (h2 ? 1 : 0) + (v1 ? 1 : 0) + (v2 ? 1 : 0));
      }
    }
    var darkCount = 0;
    for (r = 0; r < size; r++) for (c = 0; c < size; c++) if (m[r][c]) darkCount++;
    var pct = (darkCount * 100) / (size * size);
    score += Math.floor(Math.abs(pct - 50) / 5) * 10;
    return score;
  }

  function encode(text, forcedMask) {
    var bytes = utf8Bytes(text);
    var v = 1;
    while (v <= 6 && VERSIONS[v].data * VERSIONS[v].blocks - 2 < bytes.length) v++;
    if (v > 6) throw new Error('Karekod metni cok uzun: ' + bytes.length + ' bayt');
    var cw = codewords(bytes, v);
    var best = null;
    var bestScore = Infinity;
    for (var mask = 0; mask < 8; mask++) {
      if (forcedMask != null && mask !== forcedMask) continue;
      var m = build(v, cw, mask);
      var s = forcedMask != null ? 0 : penalty(m);
      if (s < bestScore) {
        bestScore = s;
        best = m;
      }
    }
    return { size: best.length, version: v, modules: best };
  }

  // Tuvale ciz: koyu moduller siyah, cevresinde 4 modul bosluk.
  function draw(canvas, text) {
    var qr = encode(text);
    var quiet = 4;
    var n = qr.size + quiet * 2;
    var px = Math.max(1, Math.floor(Math.min(canvas.width, canvas.height) / n));
    var off = Math.floor((Math.min(canvas.width, canvas.height) - px * n) / 2);
    var ctx = canvas.getContext('2d');
    ctx.fillStyle = '#ffffff';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.fillStyle = '#000000';
    for (var y = 0; y < qr.size; y++) {
      for (var x = 0; x < qr.size; x++) {
        if (qr.modules[y][x]) ctx.fillRect(off + (x + quiet) * px, off + (y + quiet) * px, px, px);
      }
    }
    return qr;
  }

  var api = { encode: encode, draw: draw };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else root.EkranCastQR = api;
})(this);
