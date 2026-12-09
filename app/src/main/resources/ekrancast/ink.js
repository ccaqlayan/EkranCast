/*
 * EkranCast tahta kalemi (izleme sayfasinda calisir).
 *
 * Temel kurallar:
 *  - Iki tuval var: "base" bitmis cizgileri tutar ve yalnizca bir sey degisince cizilir; "top" her karede
 *    yalnizca o an cizilen cizgileri, gecici (lazer) cizgileri ve imlecleri cizer. Boylece kalemin hizi
 *    tahtadaki cizgi sayisindan bagimsizdir.
 *  - Ekran ustu katmanda (layer "") tablet butun cizgileri kendi ekranina cizer, yani hepsi videoda vardir.
 *    Tahta kendi kalem cizgilerini ayrica net olarak ustune cizer (tablet onlari biraz ince cizer, altta kalir).
 *    Tabletin cizgileri ve bitmis fosforlu cizgiler yalnizca videodan gorunur (ikinci kopya cizilmez).
 *  - Beyaz/kara tahta sayfalari (layer "p1", "p2"...) yalnizca tahtalarda cizilir; tablet onlari cizmez.
 */
(function () {
  'use strict';

  var HOLD_MS = 2200;
  var FADE_MS = 1000;
  var TOTAL_EPHEMERAL_MS = HOLD_MS + FADE_MS;
  var MAX_CANVAS_PIXELS = 2560 * 1440;
  var MAX_ACTIVE_POINTERS = 10;
  var MIN_POINT_DIST_PX = 1.2;
  /**
   * Yazarken tablete "tahta yaziyor" bildirimi: yenileme araligi ve kalem kalktiktan sonra bitis bildirimi (ms).
   * Goruntunun dusuk kare hizinda kalma suresini (Ayarlar, varsayilan 2 sn) tablet sayar; burada yalnizca kisa bekleme.
   */
  var INK_BUSY_KEEPALIVE_MS = 2000;
  var INK_BUSY_RELEASE_MS = 150;
  var NET_FLUSH_MS = 40;
  var ERASE_FLUSH_MS = 120;
  var PALM_CONTACT_PX = 120;
  var SNAP_HOLD_MS = 600;
  var SNAP_SLOP_PX = 7;
  var HISTORY_LIMIT = 60;
  var LASER_COLOR = '#FF2D2D';
  var WIDTH_PRESETS = [3, 5, 9, 14];
  var ERASER_SIZES = [14, 28, 52];
  var STORAGE_KEY = 'ekrancast.kalem.v1';
  var SHAPES = ['LINE', 'ARROW', 'RECT', 'ELLIPSE'];
  /*
   * Devir: tahta, bitmis cizginin yerel kopyasini kaldirir ve videodaki (tabletin cizdigi) kopyaya birakir.
   * Fosforlu icin her zaman acik (iki yari saydam kopya ust uste koyulasir). Kalem icin kapali: net yerel
   * kopya kalir. Videodaki kopya yerel kopyanin altindan tasarsa bunu true yapmak yeterlidir.
   */
  var PEN_HANDOFF = false;

  function clamp(v, lo, hi) { return v < lo ? lo : (v > hi ? hi : v); }
  function newId() { return 'b_' + Date.now().toString(36) + '_' + Math.random().toString(36).slice(2, 8); }
  function round5(v) { return Math.round(v * 100000) / 100000; }

  /* 1 euro filtresi: yavas harekette titremeyi keser, hizli harekette gecikme yaratmaz. */
  function OneEuro(minCutoff, beta) {
    this.minCutoff = minCutoff; this.beta = beta; this.dCutoff = 1.0;
    this.x = null; this.dx = 0; this.t = 0;
  }
  OneEuro.prototype.alpha = function (cutoff, dt) {
    var tau = 1 / (2 * Math.PI * cutoff);
    return 1 / (1 + tau / dt);
  };
  OneEuro.prototype.filter = function (v, tMs) {
    if (this.x === null) { this.x = v; this.t = tMs; return v; }
    var dt = (tMs - this.t) / 1000;
    if (!(dt > 0)) dt = 1 / 120;
    this.t = tMs;
    var dRaw = (v - this.x) / dt;
    var aD = this.alpha(this.dCutoff, dt);
    this.dx += aD * (dRaw - this.dx);
    var cutoff = this.minCutoff + this.beta * Math.abs(this.dx);
    var a = this.alpha(cutoff, dt);
    this.x += a * (v - this.x);
    return this.x;
  };

  function create(deps) {
    var top = deps.canvas;
    var base = deps.baseCanvas;
    // Not: { desynchronized: true } kullanilmaz. Chrome bu tuvali ayri bir ekran katmanina koyuyor ve
    // altindaki video (tablet goruntusu) bir sey ustune acilana kadar siyah kaliyordu.
    var tctx = top.getContext('2d');
    var bctx = base.getContext('2d');

    var W = 1, H = 1, pxScale = 1;
    var rectLeft = 0, rectTop = 0;

    var strokes = new Map();      // id -> cizgi
    var liveSet = new Set();      // ust tuvalde cizilen cizgi kimlikleri
    var live = new Map();         // pointerId -> etkin islem
    var undoStack = [];
    var redoStack = [];
    var offlineErased = new Set();
    var pendingErase = [];
    var baseDirty = false;
    var loopRunning = false;
    var netTimer = null;
    var frozenAt = 0;
    var pages = ['p1'];
    var pageIdx = 0;
    var mode = 'screen';          // screen | white | black
    var hoverEraser = null;
    var mirrorOn = false;         // tablet tahta cizgilerini kendi ekranina ciziyor mu (videoda var mi)

    var state = {
      tool: 'PEN',
      shape: 'LINE',
      eraserMode: 'stroke',
      eraserSize: 1,
      colors: { PEN: '#DC2626', HIGHLIGHTER: '#FACC15' },
      widths: { PEN: 5, HIGHLIGHTER: 9 },
      recent: [],
      pattern: 'plain',
      speedWidth: true,
      smartShape: true,
      palmReject: true,
      palmErase: false
    };
    loadState();

    function loadState() {
      try {
        var raw = window.localStorage.getItem(STORAGE_KEY);
        if (!raw) return;
        var saved = JSON.parse(raw);
        if (!saved || typeof saved !== 'object') return;
        ['tool', 'shape', 'eraserMode', 'pattern'].forEach(function (k) {
          if (typeof saved[k] === 'string') state[k] = saved[k];
        });
        ['speedWidth', 'smartShape', 'palmReject', 'palmErase'].forEach(function (k) {
          if (typeof saved[k] === 'boolean') state[k] = saved[k];
        });
        if (typeof saved.eraserSize === 'number') state.eraserSize = clamp(saved.eraserSize | 0, 0, 2);
        if (saved.colors) {
          if (typeof saved.colors.PEN === 'string') state.colors.PEN = saved.colors.PEN;
          if (typeof saved.colors.HIGHLIGHTER === 'string') state.colors.HIGHLIGHTER = saved.colors.HIGHLIGHTER;
        }
        if (saved.widths) {
          if (typeof saved.widths.PEN === 'number') state.widths.PEN = clamp(saved.widths.PEN, 2, 18);
          if (typeof saved.widths.HIGHLIGHTER === 'number') state.widths.HIGHLIGHTER = clamp(saved.widths.HIGHLIGHTER, 2, 18);
        }
        if (Array.isArray(saved.recent)) state.recent = saved.recent.filter(function (c) { return typeof c === 'string'; }).slice(0, 3);
        if (['PEN', 'HIGHLIGHTER', 'ERASER', 'LASER'].indexOf(state.tool) < 0) state.tool = 'PEN';
        if (SHAPES.indexOf(state.shape) < 0) state.shape = 'LINE';
      } catch (_) {}
    }
    function saveState() {
      try { window.localStorage.setItem(STORAGE_KEY, JSON.stringify(state)); } catch (_) {}
    }

    function currentLayer() { return mode === 'screen' ? '' : pages[pageIdx]; }
    function inkToolKey() { return state.tool === 'HIGHLIGHTER' ? 'HIGHLIGHTER' : 'PEN'; }
    function currentColor() { return state.colors[inkToolKey()]; }
    function currentWidthNorm() { return state.widths[inkToolKey()] / 900; }
    function online() { return deps.isOnline ? deps.isOnline() : true; }
    function send(obj) {
      if (!online()) return false;
      deps.sendJson(obj);
      return true;
    }
    // Tahtada yazarken tablet goruntu kare hizini dusurur (tahta islemcisi yazmaya ayrilir).
    var inkBusyOn = false, inkBusyKeepTimer = null, inkBusyOffTimer = null;
    function hasLiveFree() {
      var any = false;
      live.forEach(function (c) { if (c.type === 'free') any = true; });
      return any;
    }
    function inkBusyStart() {
      if (inkBusyOffTimer) { clearTimeout(inkBusyOffTimer); inkBusyOffTimer = null; }
      if (!inkBusyOn) inkBusyOn = send({ type: 'ink_busy', on: true });
      if (inkBusyOn && !inkBusyKeepTimer) {
        inkBusyKeepTimer = setInterval(function () {
          if (hasLiveFree()) send({ type: 'ink_busy', on: true });
        }, INK_BUSY_KEEPALIVE_MS);
      }
    }
    function inkBusyStop() {
      if (!inkBusyOn || inkBusyOffTimer || hasLiveFree()) return;
      inkBusyOffTimer = setTimeout(function () {
        inkBusyOffTimer = null;
        if (hasLiveFree()) return;
        if (inkBusyKeepTimer) { clearInterval(inkBusyKeepTimer); inkBusyKeepTimer = null; }
        inkBusyOn = false;
        send({ type: 'ink_busy', on: false });
      }, INK_BUSY_RELEASE_MS);
    }
    function handoffDelay() {
      var rtt = deps.getRtt ? (deps.getRtt() || 150) : 150;
      return clamp(350 + rtt * 2, 400, 1500);
    }

    /* ---------- Hangi cizgi nerede cizilir ---------- */

    function drawnLocally(s, now) {
      if ((s.layer || '') !== currentLayer()) return false;
      if (s.layer) return true;
      if (frozenAt && s.t0 >= frozenAt) return true;
      if (s.author !== 'BROWSER') {
        // Tabletin kalem cizgisi videoda var ama video sikistirmasi ince cizginin rengini soluklastiriyor
        // (kirmizi pembe gorunuyordu). Tahta ayni cizgiyi gercek renginde ustune cizer. Fosforlu cizilmez:
        // iki yari saydam kopya ust uste koyulasir.
        return s.tool !== 'HIGHLIGHTER';
      }
      if (usesHandoff(s) && s.done && (!s.handoffAt || now >= s.handoffAt)) return false;
      return true;
    }
    /** Bu cizgi bitince videodaki kopyaya devredilir mi? Tablet cizgileri yansitmiyorsa hicbir cizgi devredilmez. */
    function usesHandoff(s) {
      if (s.layer || !mirrorOn || frozenAt) return false;
      return s.tool === 'HIGHLIGHTER' || PEN_HANDOFF;
    }
    function setMirror(on) {
      on = !!on;
      if (on === mirrorOn) return;
      mirrorOn = on;
      var now = performance.now();
      if (on) {
        // Yansitma yeni acildi: devredilecek cizgiler video kopyasi gelene kadar ust tuvalde kalir.
        strokes.forEach(function (s) {
          if (!s.layer && s.done && !s.ephemeral && s.author === 'BROWSER' && usesHandoff(s)) {
            s.handoffAt = now + handoffDelay();
            liveSet.add(s.id);
          }
        });
      }
      baseDirty = true;
      kick();
    }
    function belongsOnBase(s, now) {
      return s.done && !s.ephemeral && !liveSet.has(s.id) && drawnLocally(s, now);
    }

    /* ---------- Cizim ---------- */

    function strokeBaseWidth(s) {
      return Math.max(1.5, (s.normalizedWidth || 0.005) * Math.min(W, H));
    }

    function drawStroke(ctx, s, alphaMul) {
      var pts = s.points;
      var n = pts.length;
      if (!n) return;
      var hl = s.tool === 'HIGHLIGHTER';
      var bw = strokeBaseWidth(s);
      // Tablet cizgisinin videodaki bulanik kopyasini tamamen ortmek icin biraz kalin cizilir.
      if (s.author === 'TABLET' && !hl) bw = bw * 1.08 + 1.2;
      var lw = hl ? bw * 2.4 : bw;
      ctx.lineCap = 'round';
      ctx.lineJoin = 'round';
      ctx.strokeStyle = s.colorHex || '#DC2626';
      ctx.fillStyle = s.colorHex || '#DC2626';
      ctx.globalAlpha = (hl ? 0.36 : 1) * alphaMul;
      var i;
      if (n === 1) {
        ctx.beginPath();
        ctx.arc(pts[0].x * W, pts[0].y * H, (lw * (hl ? 1 : (pts[0].p || 1))) / 2, 0, Math.PI * 2);
        ctx.fill();
      } else if (s.kind === 'poly') {
        ctx.lineWidth = lw;
        ctx.beginPath();
        ctx.moveTo(pts[0].x * W, pts[0].y * H);
        for (i = 1; i < n; i++) ctx.lineTo(pts[i].x * W, pts[i].y * H);
        ctx.stroke();
      } else if (!hl && s.varp) {
        var px = pts[0].x * W, py = pts[0].y * H, pp = pts[0].p || 1;
        for (i = 1; i < n; i++) {
          var cx = pts[i].x * W, cy = pts[i].y * H, cp = pts[i].p || 1;
          var mx = (i < n - 1) ? ((pts[i].x + pts[i + 1].x) * 0.5) * W : cx;
          var my = (i < n - 1) ? ((pts[i].y + pts[i + 1].y) * 0.5) * H : cy;
          ctx.lineWidth = Math.max(1.2, lw * clamp((pp + cp) * 0.5, 0.22, 1.8));
          ctx.beginPath();
          ctx.moveTo(px, py);
          ctx.quadraticCurveTo(cx, cy, mx, my);
          ctx.stroke();
          px = mx; py = my; pp = cp;
        }
      } else {
        ctx.lineWidth = lw;
        ctx.beginPath();
        ctx.moveTo(pts[0].x * W, pts[0].y * H);
        for (i = 1; i < n - 1; i++) {
          ctx.quadraticCurveTo(
            pts[i].x * W, pts[i].y * H,
            ((pts[i].x + pts[i + 1].x) * 0.5) * W, ((pts[i].y + pts[i + 1].y) * 0.5) * H
          );
        }
        ctx.lineTo(pts[n - 1].x * W, pts[n - 1].y * H);
        ctx.stroke();
      }
      ctx.globalAlpha = 1;
    }

    function drawLaser(ctx, s, alphaMul) {
      // Lazer: genis yari saydam hale + parlak cekirdek (golge/blur kullanilmaz).
      var halo = { points: s.points, tool: 'PEN', kind: s.kind, colorHex: s.colorHex, normalizedWidth: s.normalizedWidth * 2.6, varp: false };
      drawStroke(ctx, halo, 0.28 * alphaMul);
      drawStroke(ctx, s, alphaMul);
    }

    function ephemeralFactor(s, now) {
      if (!s.ephemeral || !s.completedAt) return 1;
      var el = now - s.completedAt;
      if (el <= HOLD_MS) return 1;
      if (el >= TOTAL_EPHEMERAL_MS) return 0;
      return Math.max(0, 1 - (el - HOLD_MS) / FADE_MS);
    }

    var baseDraws = 0;
    function redrawBase() {
      baseDirty = false;
      baseDraws++;
      bctx.setTransform(pxScale, 0, 0, pxScale, 0, 0);
      bctx.clearRect(0, 0, W, H);
      var now = performance.now();
      strokes.forEach(function (s) {
        if (belongsOnBase(s, now)) drawStroke(bctx, s, 1);
      });
    }

    function commitToBase(s) {
      liveSet.delete(s.id);
      if (baseDirty) return;
      if (belongsOnBase(s, performance.now())) drawStroke(bctx, s, 1);
    }

    function kick() {
      if (loopRunning) return;
      loopRunning = true;
      requestAnimationFrame(frame);
    }

    /*
     * Parca parca cizim: yalnizca bu tahtada cizilen kalem cizgileri surerken ust tuval her karede silinip
     * cizgiler bastan cizilmez; yalnizca yeni gelen noktalar eklenir. Zayif akilli tahtalarda (Chrome'un
     * ekran kartini kullanamadigi Pardus tahtalari) tum tuvali her karede silip yeniden cizmek ve ekrana
     * aktarmak kareleri geciktiriyordu. Yeni parcalar parmagin dokundugu noktalar arasinda duz cizilir
     * (tahmin ya da uzatma yok); kalem kalkinca cizgi bugunku yumusak haliyle kalici tuvale gecer.
     */
    var topIncremental = false;

    function canDrawIncrementally(now) {
      if (!live.size || hoverEraser) return false;
      var ids = new Set();
      var ok = true;
      live.forEach(function (c) {
        if (c.type !== 'free' || c.s.tool !== 'PEN' || c.s.ephemeral || !liveSet.has(c.s.id) ||
            !strokes.has(c.s.id) || !drawnLocally(c.s, now)) ok = false;
        else ids.add(c.s.id);
      });
      if (!ok) return false;
      liveSet.forEach(function (id) { if (!ids.has(id)) ok = false; });
      return ok;
    }

    function drawNewSegments(c) {
      var s = c.s;
      var pts = s.points;
      var n = pts.length;
      var from = Math.max(1, c.drawnTo || 0);
      c.drawnTo = n;
      if (n < 2 || from >= n) return;
      var bw = strokeBaseWidth(s);
      tctx.lineCap = 'round';
      tctx.lineJoin = 'round';
      tctx.strokeStyle = s.colorHex || '#DC2626';
      tctx.globalAlpha = 1;
      var k;
      if (s.varp) {
        for (k = from; k < n; k++) {
          tctx.lineWidth = Math.max(1.2, bw * clamp(((pts[k - 1].p || 1) + (pts[k].p || 1)) * 0.5, 0.22, 1.8));
          tctx.beginPath();
          tctx.moveTo(pts[k - 1].x * W, pts[k - 1].y * H);
          tctx.lineTo(pts[k].x * W, pts[k].y * H);
          tctx.stroke();
        }
      } else {
        tctx.lineWidth = bw;
        tctx.beginPath();
        tctx.moveTo(pts[from - 1].x * W, pts[from - 1].y * H);
        for (k = from; k < n; k++) tctx.lineTo(pts[k].x * W, pts[k].y * H);
        tctx.stroke();
      }
    }

    // Performans olcumu (yalnizca "Performans olcumu" paneli calisirken dolu; cizimi degistirmez).
    var perf = null;
    function perfStart() {
      perf = { t0: performance.now(), work: [], lat: [], pend: [], ev: {}, moves: 0, coalesced: 0, activeMs: 0, lastMove: 0 };
    }
    function perfStop() {
      var p = perf;
      perf = null;
      if (!p) return null;
      return {
        durationMs: performance.now() - p.t0, work: p.work, lat: p.lat, ev: p.ev,
        moves: p.moves, coalesced: p.coalesced, activeMs: p.activeMs, rawUpdate: hasRawUpdate,
        canvas: { w: top.width, h: top.height, cssW: W, cssH: H, scale: pxScale }
      };
    }

    function frame() {
      if (!perf) { frameBody(); return; }
      var t = performance.now();
      frameBody();
      if (!perf) return;
      var e = performance.now();
      perf.work.push(e - t);
      for (var i = 0; i < perf.pend.length; i++) {
        var d = e - perf.pend[i];
        if (d >= 0 && d < 2000) perf.lat.push(d);
      }
      perf.pend.length = 0;
    }

    function frameBody() {
      var now = performance.now();
      var more = false;

      if (baseDirty) redrawBase();

      tctx.setTransform(pxScale, 0, 0, pxScale, 0, 0);

      if (topIncremental && canDrawIncrementally(now)) {
        // Yalnizca yeni noktalar: tuval silinmez, ekrana yalnizca kucuk bir alan aktarilir.
        live.forEach(function (c) { drawNewSegments(c); });
        live.forEach(function (c) {
          if (!c.snapChecked && state.smartShape && c.s.tool === 'PEN' && !c.s.ephemeral &&
              now - c.holdSince >= SNAP_HOLD_MS) {
            c.snapChecked = true;
            trySnap(c);
          }
        });
        var fxOn = deps.drawFx && deps.drawFx(tctx, W, H, now);
        topIncremental = !fxOn && canDrawIncrementally(now);
        requestAnimationFrame(frame);
        return;
      }

      tctx.clearRect(0, 0, W, H);

      // Ust tuval: suren, gecici ve devir bekleyen cizgiler.
      var drop = null;
      liveSet.forEach(function (id) {
        var s = strokes.get(id);
        if (!s) { (drop || (drop = [])).push(id); return; }
        if (!s.done && !s.mine && now - (s.lastUpd || 0) > 6000) {
          // Baska tahtadan gelen ve bitisi hic ulasmayan cizgi: bitmis say.
          finishRemote(s, now);
          more = true;
          return;
        }
        if (s.ephemeral) {
          var f = ephemeralFactor(s, now);
          if (f <= 0.005 && s.done) { strokes.delete(id); (drop || (drop = [])).push(id); return; }
          if (drawnLocally(s, now)) drawLaser(tctx, s, f);
          more = true;
          return;
        }
        if (s.done) {
          // Devir bekleyen fosforlu cizgi: video kopyasi gelince yerel kopya kaldirilir.
          if (s.handoffAt && now >= s.handoffAt) { (drop || (drop = [])).push(id); return; }
          if (drawnLocally(s, now)) drawStroke(tctx, s, 1);
          more = true;
          return;
        }
        if (drawnLocally(s, now)) drawStroke(tctx, s, 1);
        if (!s.mine) more = true;
      });
      if (drop) drop.forEach(function (id) { liveSet.delete(id); });

      // Etkin islemler: kalem ucu tahmini, sekil onizleme, silgi imleci, basili tutunca duzeltme.
      live.forEach(function (c) {
        more = true;
        if (c.type === 'free') {
          if (!c.snapChecked && state.smartShape && c.s.tool === 'PEN' && !c.s.ephemeral &&
              now - c.holdSince >= SNAP_HOLD_MS) {
            c.snapChecked = true;
            trySnap(c);
          }
        } else if (c.type === 'shape') {
          var prev = buildShapeStroke(c, 'preview');
          if (prev) drawStroke(tctx, prev, 1);
        } else if (c.type === 'erase') {
          drawEraserCursor(c.x, c.y, c.r);
        }
      });
      if (hoverEraser && !live.size) {
        drawEraserCursor(hoverEraser.x, hoverEraser.y, hoverEraser.r);
      }

      var fxActive = deps.drawFx && deps.drawFx(tctx, W, H, now);
      if (fxActive) more = true;

      // Tam cizimden sonra: yalnizca bu tahtanin kalem cizgileri suruyorsa sonraki karelerde parca parca cizilir.
      topIncremental = !fxActive && canDrawIncrementally(now);
      if (topIncremental) live.forEach(function (c) { c.drawnTo = c.s.points.length; });

      if (more) {
        requestAnimationFrame(frame);
      } else {
        loopRunning = false;
      }
    }

    function drawEraserCursor(x, y, r) {
      tctx.save();
      tctx.globalAlpha = 0.9;
      tctx.lineWidth = 2;
      tctx.strokeStyle = (mode === 'white') ? '#334155' : '#FFFFFF';
      tctx.fillStyle = (mode === 'white') ? 'rgba(51,65,85,0.10)' : 'rgba(255,255,255,0.14)';
      tctx.beginPath();
      tctx.arc(x, y, r, 0, Math.PI * 2);
      tctx.fill();
      tctx.stroke();
      tctx.restore();
    }

    /* ---------- Giris ---------- */

    function refreshRect() {
      var r = top.getBoundingClientRect();
      rectLeft = r.left; rectTop = r.top;
    }
    function evPx(ev) {
      return { x: clamp(ev.clientX - rectLeft, 0, W), y: clamp(ev.clientY - rectTop, 0, H) };
    }
    function isPenEraserButton(e) {
      return e.pointerType === 'pen' && ((e.buttons & 32) !== 0 || e.button === 5 || (e.buttons & 2) !== 0);
    }
    function penActive() {
      var found = false;
      live.forEach(function (c) { if (c.pointerType === 'pen') found = true; });
      return found;
    }

    function pointerDown(e) {
      if (live.has(e.pointerId)) return;
      if (live.size >= MAX_ACTIVE_POINTERS) return;
      if (e.pointerType === 'mouse' && e.button !== 0) return;
      refreshRect();
      closePopovers();
      var p = evPx(e);
      var tool = isPenEraserButton(e) ? 'ERASER' : state.tool;

      if (e.pointerType === 'touch') {
        if (penActive()) return; // kalem kullanilirken parmak/el cizgi baslatmaz
        var contact = Math.max(e.width || 0, e.height || 0);
        if (state.palmReject && contact >= PALM_CONTACT_PX) {
          if (!state.palmErase) return;
          startErase(e, p, 'area', clamp(contact * 0.5, 30, 140));
          return;
        }
      }

      if (tool === 'ERASER') {
        startErase(e, p, state.eraserMode, ERASER_SIZES[state.eraserSize]);
      } else if (tool === 'SHAPE') {
        live.set(e.pointerId, { type: 'shape', pointerType: e.pointerType, shape: state.shape, a: p, b: p, fixed: false });
        kick();
      } else {
        startFree(e, p, tool);
      }
    }

    function startFree(e, p, tool) {
      var laser = tool === 'LASER';
      var hl = tool === 'HIGHLIGHTER';
      var now = performance.now();
      var s = {
        id: newId(),
        author: 'BROWSER',
        tool: hl ? 'HIGHLIGHTER' : 'PEN',
        colorHex: laser ? LASER_COLOR : currentColor(),
        normalizedWidth: laser ? (6 / 900) : currentWidthNorm(),
        ephemeral: laser,
        layer: currentLayer(),
        kind: '',
        points: [],
        done: false,
        mine: true,
        synced: true,
        varp: false,
        t0: now
      };
      var pt0 = { x: round5(p.x / W), y: round5(p.y / H), p: pressureOf(e, 1) };
      s.points.push(pt0);
      strokes.set(s.id, s);
      liveSet.add(s.id);
      var c = {
        type: 'free', pointerType: e.pointerType, s: s,
        // Fare ve kalem titremez: suzulmez (gecikme olmaz). Kizilotesi/kapasitif dokunmada hafif suzgec.
        fx: e.pointerType === 'touch' ? new OneEuro(2.4, 0.04) : null,
        fy: e.pointerType === 'touch' ? new OneEuro(2.4, 0.04) : null,
        lx: p.x, ly: p.y, lt: e.timeStamp || now, vp: 1,
        pending: [], tip: p,
        pathLen: 0, holdX: p.x, holdY: p.y, holdSince: now, snapChecked: false
      };
      if (c.fx) { c.fx.filter(p.x, c.lt); c.fy.filter(p.y, c.lt); }
      live.set(e.pointerId, c);
      inkBusyStart();
      if (!send({
        type: 'stroke_start', id: s.id, author: 'BROWSER', tool: s.tool, colorHex: s.colorHex,
        normalizedWidth: s.normalizedWidth, ephemeral: s.ephemeral, layer: s.layer, kind: '',
        x: pt0.x, y: pt0.y, p: pt0.p
      })) s.synced = false;
      kick();
    }

    function pressureOf(ev, fallback) {
      if (ev.pointerType === 'pen' && typeof ev.pressure === 'number' && ev.pressure > 0) {
        return clamp(0.28 + ev.pressure * 1.22, 0.25, 1.72);
      }
      return fallback;
    }

    function addFreePoint(c, ev) {
      var raw = evPx(ev);
      var t = ev.timeStamp || performance.now();
      c.tip = raw;
      var fx = c.fx ? c.fx.filter(raw.x, t) : raw.x;
      var fy = c.fy ? c.fy.filter(raw.y, t) : raw.y;

      var hd = Math.hypot(raw.x - c.holdX, raw.y - c.holdY);
      if (hd > SNAP_SLOP_PX) {
        c.holdX = raw.x; c.holdY = raw.y; c.holdSince = performance.now(); c.snapChecked = false;
      }

      var d = Math.hypot(fx - c.lx, fy - c.ly);
      if (d < MIN_POINT_DIST_PX) return;
      var s = c.s;
      var p = 1;
      if (s.tool === 'PEN' && !s.ephemeral) {
        if (ev.pointerType === 'pen' && typeof ev.pressure === 'number' && ev.pressure > 0) {
          p = pressureOf(ev, 1);
        } else if (state.speedWidth) {
          var dt = Math.max(1, t - c.lt);
          var target = clamp(1.16 - 0.13 * (d / dt), 0.76, 1.16);
          c.vp += (target - c.vp) * 0.22;
          p = Math.round(c.vp * 100) / 100;
        }
      }
      c.pathLen += d;
      c.lx = fx; c.ly = fy; c.lt = t;
      if (s.points.length >= 5800) return;
      var pt = { x: round5(fx / W), y: round5(fy / H), p: p };
      s.points.push(pt);
      if (Math.abs(p - 1) > 0.03) s.varp = true;
      c.pending.push(pt.x, pt.y, pt.p);
      scheduleNetFlush();
    }

    function pointerMove(e, fromRaw) {
      var c = live.get(e.pointerId);
      if (!c) {
        if (state.tool === 'ERASER' && e.pointerType !== 'touch' && !deps.isTouchMode()) {
          refreshRect();
          var hp = evPx(e);
          hoverEraser = { x: hp.x, y: hp.y, r: ERASER_SIZES[state.eraserSize] };
          kick();
        }
        return;
      }
      if (c.type === 'free') {
        // pointerrawupdate destekleniyorsa serbest cizim noktalarini yalnizca oradan al (cift nokta olmasin).
        if (hasRawUpdate && !fromRaw) return;
        var evs = e.getCoalescedEvents ? e.getCoalescedEvents() : null;
        if (!evs || !evs.length) evs = [e];
        for (var i = 0; i < evs.length; i++) addFreePoint(c, evs[i]);
        if (perf) {
          perf.moves++;
          perf.coalesced += evs.length;
          perf.ev[e.pointerType || '?'] = (perf.ev[e.pointerType || '?'] || 0) + 1;
          var mt = e.timeStamp || performance.now();
          if (perf.lastMove && mt - perf.lastMove < 150) perf.activeMs += mt - perf.lastMove;
          perf.lastMove = mt;
          for (var j = 0; j < evs.length; j++) if (evs[j].timeStamp > 0) perf.pend.push(evs[j].timeStamp);
        }
      } else if (c.type === 'shape') {
        if (!c.fixed) c.b = evPx(e);
      } else if (c.type === 'erase') {
        var list = e.getCoalescedEvents ? e.getCoalescedEvents() : null;
        if (!list || !list.length) list = [e];
        for (var k = 0; k < list.length; k++) {
          var ep = evPx(list[k]);
          eraseSweep(c, ep.x, ep.y);
        }
      }
    }

    function pointerUp(e) {
      var c = live.get(e.pointerId);
      if (!c) return;
      live.delete(e.pointerId);
      if (c.type === 'free') { endFree(c); inkBusyStop(); }
      else if (c.type === 'shape') endShape(c);
      else if (c.type === 'erase') endErase(c);
      kick();
    }

    function cancelAll() {
      var ids = [];
      live.forEach(function (_c, id) { ids.push(id); });
      ids.forEach(function (id) { pointerUp({ pointerId: id }); });
    }

    function endFree(c) {
      var s = c.s;
      var now = performance.now();
      // Suzgec gecikmesini kapat: kalemin gercek son konumunu ekle.
      if (c.tip && Math.hypot(c.tip.x - c.lx, c.tip.y - c.ly) > 0.8 && s.points.length < 5800) {
        var last = s.points[s.points.length - 1];
        var pt = { x: round5(c.tip.x / W), y: round5(c.tip.y / H), p: last ? last.p : 1 };
        s.points.push(pt);
        c.pending.push(pt.x, pt.y, pt.p);
      }
      flushPoints(c);
      s.done = true;
      s.completedAt = now;
      if (!send({ type: 'stroke_end', id: s.id })) s.synced = false;
      if (s.ephemeral) return;                       // ust tuvalde solup silinir
      pushHistory({ add: [s], remove: [] });
      if (usesHandoff(s)) {
        s.handoffAt = now + handoffDelay();           // video kopyasi gelene kadar ust tuvalde kalir
        return;
      }
      commitToBase(s);
    }

    /* ---------- Ag: toplu nokta gonderimi ---------- */

    function flushPoints(c) {
      if (!c.pending.length) return;
      var pts = c.pending;
      c.pending = [];
      if (!send({ type: 'stroke_points', id: c.s.id, pts: pts })) c.s.synced = false;
    }
    function scheduleNetFlush() {
      if (netTimer) return;
      netTimer = setTimeout(function () {
        netTimer = null;
        live.forEach(function (c) { if (c.type === 'free') flushPoints(c); });
      }, NET_FLUSH_MS);
    }
    function sendStrokeSet(s) {
      var flat = [];
      for (var i = 0; i < s.points.length; i++) flat.push(s.points[i].x, s.points[i].y, s.points[i].p || 1);
      var ok = send({
        type: 'stroke_set', id: s.id, author: 'BROWSER', tool: s.tool, colorHex: s.colorHex,
        normalizedWidth: s.normalizedWidth, ephemeral: false, layer: s.layer || '', kind: s.kind || '', pts: flat
      });
      s.synced = ok;
      return ok;
    }
    function sendErase(id) {
      if (!send({ type: 'stroke_erase', id: id })) offlineErased.add(id);
    }

    /* ---------- Sekiller ve akilli duzeltme ---------- */

    function shapePoints(shape, a, b, lw) {
      var out = [];
      function add(x, y) { out.push({ x: round5(clamp(x / W, 0, 1)), y: round5(clamp(y / H, 0, 1)), p: 1 }); }
      if (shape === 'LINE') {
        add(a.x, a.y); add(b.x, b.y);
      } else if (shape === 'ARROW') {
        var ang = Math.atan2(b.y - a.y, b.x - a.x);
        var len = Math.hypot(b.x - a.x, b.y - a.y);
        var head = clamp(lw * 4.2, 14, Math.max(14, len * 0.45));
        add(a.x, a.y); add(b.x, b.y);
        add(b.x - head * Math.cos(ang - 0.47), b.y - head * Math.sin(ang - 0.47));
        add(b.x, b.y);
        add(b.x - head * Math.cos(ang + 0.47), b.y - head * Math.sin(ang + 0.47));
      } else if (shape === 'RECT') {
        add(a.x, a.y); add(b.x, a.y); add(b.x, b.y); add(a.x, b.y); add(a.x, a.y);
      } else {
        var cx = (a.x + b.x) / 2, cy = (a.y + b.y) / 2;
        var rx = Math.abs(b.x - a.x) / 2, ry = Math.abs(b.y - a.y) / 2;
        for (var i = 0; i <= 72; i++) {
          var t = (i / 72) * Math.PI * 2;
          add(cx + rx * Math.cos(t), cy + ry * Math.sin(t));
        }
      }
      return out;
    }

    function buildShapeStroke(c, id) {
      if (Math.hypot(c.b.x - c.a.x, c.b.y - c.a.y) < 4) return null;
      var norm = c.widthNorm || currentWidthNorm();
      var color = c.colorHex || currentColor();
      var tool = c.tool || (state.tool === 'HIGHLIGHTER' ? 'HIGHLIGHTER' : 'PEN');
      return {
        id: id, author: 'BROWSER', tool: tool, colorHex: color, normalizedWidth: norm,
        ephemeral: false, layer: currentLayer(), kind: 'poly', varp: false,
        points: shapePoints(c.shape, c.a, c.b, Math.max(1.5, norm * Math.min(W, H))),
        done: true, mine: true, synced: false, t0: performance.now()
      };
    }

    function endShape(c) {
      var s = buildShapeStroke(c, newId());
      if (!s) return;
      addFinishedStroke(s);
      pushHistory({ add: [s], remove: [] });
    }

    function addFinishedStroke(s) {
      strokes.set(s.id, s);
      sendStrokeSet(s);
      if (usesHandoff(s)) {
        s.handoffAt = performance.now() + handoffDelay();
        liveSet.add(s.id);
      } else {
        commitToBase(s);
      }
      kick();
    }

    function trySnap(c) {
      // Kalemi kaldirmadan 0,6 sn beklenince: duz cizgi, dikdortgen ya da elips.
      var s = c.s;
      var pts = s.points;
      if (pts.length < 4) return;
      var minX = 1e9, minY = 1e9, maxX = -1e9, maxY = -1e9, area = 0;
      for (var i = 0; i < pts.length; i++) {
        var x = pts[i].x * W, y = pts[i].y * H;
        if (x < minX) minX = x; if (x > maxX) maxX = x;
        if (y < minY) minY = y; if (y > maxY) maxY = y;
        var j = (i + 1) % pts.length;
        area += x * (pts[j].y * H) - (pts[j].x * W) * y;
      }
      area = Math.abs(area) / 2;
      var first = { x: pts[0].x * W, y: pts[0].y * H };
      var tip = c.tip || { x: c.lx, y: c.ly };
      var diag = Math.hypot(maxX - minX, maxY - minY);
      var gap = Math.hypot(tip.x - first.x, tip.y - first.y);
      if (diag < 40) return;
      var shape = null, a = null, b = null, fixed = true;
      if (gap < Math.max(26, diag * 0.2) && c.pathLen > diag * 1.6) {
        var boxArea = Math.max(1, (maxX - minX) * (maxY - minY));
        shape = (area / boxArea > 0.87) ? 'RECT' : 'ELLIPSE';
        a = { x: minX, y: minY }; b = { x: maxX, y: maxY };
      } else if (c.pathLen < gap * 1.22) {
        shape = 'LINE'; a = first; b = tip; fixed = false;
      }
      if (!shape) return;
      // Serbest cizgiyi geri cek; yerine sekil gelir (kalem kalkinca kesinlesir).
      strokes.delete(s.id);
      liveSet.delete(s.id);
      if (s.synced) sendErase(s.id);
      c.type = 'shape';
      c.shape = shape; c.a = a; c.b = b; c.fixed = fixed;
      c.colorHex = s.colorHex; c.widthNorm = s.normalizedWidth; c.tool = 'PEN';
    }

    /* ---------- Silgi ---------- */

    function strokeBounds(s) {
      if (s.bb) return s.bb;
      var minX = 1e9, minY = 1e9, maxX = -1e9, maxY = -1e9;
      for (var i = 0; i < s.points.length; i++) {
        var p = s.points[i];
        if (p.x < minX) minX = p.x; if (p.x > maxX) maxX = p.x;
        if (p.y < minY) minY = p.y; if (p.y > maxY) maxY = p.y;
      }
      s.bb = { minX: minX, minY: minY, maxX: maxX, maxY: maxY };
      return s.bb;
    }

    function distToSeg(px, py, ax, ay, bx, by) {
      var dx = bx - ax, dy = by - ay;
      var l2 = dx * dx + dy * dy;
      if (l2 <= 1e-9) return Math.hypot(px - ax, py - ay);
      var t = clamp(((px - ax) * dx + (py - ay) * dy) / l2, 0, 1);
      return Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
    }

    function startErase(e, p, eraseMode, r) {
      hoverEraser = null;
      var c = {
        type: 'erase', pointerType: e.pointerType, mode: eraseMode, r: r,
        x: p.x, y: p.y, removed: new Map(), added: new Map(), lastFlush: performance.now()
      };
      live.set(e.pointerId, c);
      eraseAt(c, p.x, p.y);
      kick();
    }

    function eraseSweep(c, x, y) {
      var d = Math.hypot(x - c.x, y - c.y);
      var step = Math.max(2, c.r * 0.5);
      var n = Math.max(1, Math.ceil(d / step));
      var sx = c.x, sy = c.y;
      for (var i = 1; i <= n; i++) eraseAt(c, sx + (x - sx) * (i / n), sy + (y - sy) * (i / n));
      c.x = x; c.y = y;
      var now = performance.now();
      if (now - c.lastFlush > ERASE_FLUSH_MS) { c.lastFlush = now; flushEraseSync(); }
    }

    function eraseAt(c, x, y) {
      var layer = currentLayer();
      var hits = null;
      strokes.forEach(function (s) {
        if ((s.layer || '') !== layer || !s.done || s.ephemeral) return;
        var half = strokeBaseWidth(s) * (s.tool === 'HIGHLIGHTER' ? 1.2 : 0.5);
        var reach = c.r + half;
        var bb = strokeBounds(s);
        if (x < bb.minX * W - reach || x > bb.maxX * W + reach || y < bb.minY * H - reach || y > bb.maxY * H + reach) return;
        var pts = s.points, hit = false, i;
        if (pts.length === 1) {
          hit = Math.hypot(pts[0].x * W - x, pts[0].y * H - y) <= reach;
        } else {
          for (i = 0; i < pts.length - 1; i++) {
            if (distToSeg(x, y, pts[i].x * W, pts[i].y * H, pts[i + 1].x * W, pts[i + 1].y * H) <= reach) { hit = true; break; }
          }
        }
        if (hit) (hits || (hits = [])).push(s);
      });
      if (!hits) return;
      hits.forEach(function (s) {
        var pieces = (c.mode === 'area') ? splitStroke(s, x, y, c.r + strokeBaseWidth(s) * 0.35) : [];
        removeForErase(c, s);
        pieces.forEach(function (piece) {
          strokes.set(piece.id, piece);
          c.added.set(piece.id, piece);
        });
      });
      baseDirty = true;
    }

    function removeForErase(c, s) {
      strokes.delete(s.id);
      liveSet.delete(s.id);
      if (c.added.has(s.id)) c.added.delete(s.id); else c.removed.set(s.id, s);
      if (s.synced !== false) pendingErase.push(s.id);
    }

    function splitStroke(s, cx, cy, r) {
      // Cizgiyi sik noktalara ayir, dairenin icindekileri at, kalan parcalari yeni cizgiler yap.
      var src = s.points;
      var dense = [];
      var maxSeg = Math.max(2, r * 0.45);
      for (var i = 0; i < src.length; i++) {
        var a = src[i];
        dense.push(a);
        if (i < src.length - 1) {
          var b = src[i + 1];
          var len = Math.hypot((b.x - a.x) * W, (b.y - a.y) * H);
          var extra = Math.floor(len / maxSeg);
          for (var k = 1; k <= extra; k++) {
            var t = k / (extra + 1);
            dense.push({ x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t, p: (a.p || 1) + ((b.p || 1) - (a.p || 1)) * t });
          }
        }
      }
      var pieces = [];
      var run = [];
      function closeRun() {
        if (run.length >= 2 || (run.length === 1 && src.length === 1)) {
          pieces.push({
            id: newId(), author: 'BROWSER', tool: s.tool, colorHex: s.colorHex, normalizedWidth: s.normalizedWidth,
            ephemeral: false, layer: s.layer || '', kind: s.kind || '', varp: !!s.varp,
            points: run.map(function (p) { return { x: round5(p.x), y: round5(p.y), p: Math.round((p.p || 1) * 100) / 100 }; }),
            done: true, mine: true, synced: false, t0: s.t0
          });
        }
        run = [];
      }
      for (var j = 0; j < dense.length; j++) {
        var inside = Math.hypot(dense[j].x * W - cx, dense[j].y * H - cy) <= r;
        if (inside) closeRun(); else run.push(dense[j]);
      }
      closeRun();
      return pieces;
    }

    function flushEraseSync() {
      if (pendingErase.length) {
        var ids = pendingErase;
        pendingErase = [];
        ids.forEach(sendErase);
      }
      live.forEach(function (c) {
        if (c.type !== 'erase') return;
        c.added.forEach(function (piece) {
          if (piece.synced === false && strokes.has(piece.id)) sendStrokeSet(piece);
        });
      });
    }

    function endErase(c) {
      if (pendingErase.length) {
        var ids = pendingErase;
        pendingErase = [];
        ids.forEach(sendErase);
      }
      var added = [];
      c.added.forEach(function (piece) {
        if (!strokes.has(piece.id)) return;
        added.push(piece);
        if (piece.synced === false) sendStrokeSet(piece);
      });
      var removed = [];
      c.removed.forEach(function (s) { removed.push(s); });
      if (added.length || removed.length) {
        pushHistory({ add: added, remove: removed });
        baseDirty = true;
      }
    }

    /* ---------- Geri al / yinele / temizle ---------- */

    function pushHistory(action) {
      undoStack.push(action);
      if (undoStack.length > HISTORY_LIMIT) undoStack.shift();
      redoStack.length = 0;
      updateUi();
    }

    function applyAction(toDelete, toRestore) {
      toDelete.forEach(function (s) {
        if (!strokes.has(s.id)) return;
        strokes.delete(s.id);
        liveSet.delete(s.id);
        sendErase(s.id);
      });
      toRestore.forEach(function (s) {
        s.done = true;
        s.handoffAt = 0;
        s.bb = null;
        strokes.set(s.id, s);
        sendStrokeSet(s);
        if (usesHandoff(s)) {
          s.handoffAt = performance.now() + handoffDelay();
          liveSet.add(s.id);
        }
      });
      baseDirty = true;
      kick();
    }

    function undo() {
      if (live.size) return;
      var a = undoStack.pop();
      if (!a) return;
      if (a.cleared !== undefined) restoreCleared(a); else applyAction(a.add, a.remove);
      redoStack.push(a);
      updateUi();
    }
    function redo() {
      if (live.size) return;
      var a = redoStack.pop();
      if (!a) return;
      if (a.cleared !== undefined) doClearLayer(a.cleared, false); else applyAction(a.remove, a.add);
      undoStack.push(a);
      updateUi();
    }

    function doClearLayer(layer, record) {
      var removed = [];
      strokes.forEach(function (s) {
        if ((s.layer || '') === layer) removed.push(s);
      });
      removed.forEach(function (s) { strokes.delete(s.id); liveSet.delete(s.id); });
      send(layer ? { type: 'layer_clear', layer: layer } : { type: 'canvas_clear' });
      if (record && removed.length) pushHistory({ cleared: layer, add: [], remove: removed });
      baseDirty = true;
      kick();
    }
    function restoreCleared(a) { applyAction([], a.remove); }

    // Temizle tek dokunusta siler; "Geri Al" sayfadaki butun cizgileri tek adimda geri getirir.
    function requestClear() {
      clearCurrentPage('Sayfa temizlendi. Geri Al ile geri getirebilirsiniz.');
    }

    function clearCurrentPage(toastText) {
      var layer = currentLayer();
      var had = false;
      strokes.forEach(function (st) { if ((st.layer || '') === layer) had = true; });
      doClearLayer(layer, true);
      if (had && toastText) deps.showToast(toastText);
      updateUi();
    }

    /* ---------- Sunucudan gelen iletiler ---------- */

    function flatToPoints(arr) {
      var out = [];
      if (!Array.isArray(arr)) return out;
      for (var i = 0; i + 1 < arr.length; i += 3) {
        out.push({ x: Number(arr[i]) || 0, y: Number(arr[i + 1]) || 0, p: typeof arr[i + 2] === 'number' ? arr[i + 2] : 1 });
      }
      return out;
    }
    function hasVarP(points) {
      for (var i = 0; i < points.length; i++) if (Math.abs((points[i].p || 1) - 1) > 0.03) return true;
      return false;
    }
    function noteLayer(layer) {
      if (!layer || !/^p\d+$/.test(layer)) return;
      if (pages.indexOf(layer) < 0) {
        pages.push(layer);
        pages.sort(function (a, b) { return Number(a.slice(1)) - Number(b.slice(1)); });
        pageIdx = clamp(pageIdx, 0, pages.length - 1);
        updateUi();
      }
    }

    function finishRemote(s, now) {
      s.done = true;
      if (s.ephemeral) { s.completedAt = now; return; }
      if (usesHandoff(s)) {
        s.handoffAt = now + handoffDelay();
        return;
      }
      commitToBase(s);
    }

    function onMessage(msg) {
      var now = performance.now();
      var s;
      switch (msg.type) {
        case 'canvas_snapshot': {
          var keep = [];
          strokes.forEach(function (old) {
            if (old.mine && old.done && !old.ephemeral && old.synced === false) keep.push(old);
          });
          strokes.clear();
          liveSet.clear();
          undoStack.length = 0;
          redoStack.length = 0;
          (Array.isArray(msg.strokes) ? msg.strokes : []).forEach(function (raw) {
            if (!raw || !raw.id || offlineErased.has(raw.id)) return;
            var points = Array.isArray(raw.points) ? raw.points.map(function (p) {
              return { x: Number(p.x) || 0, y: Number(p.y) || 0, p: typeof p.p === 'number' ? p.p : 1 };
            }) : [];
            var st = {
              id: raw.id, author: raw.author || 'TABLET', tool: raw.tool || 'PEN', colorHex: raw.colorHex || '#DC2626',
              normalizedWidth: raw.normalizedWidth || 0.005, ephemeral: Boolean(raw.ephemeral),
              layer: raw.layer || '', kind: raw.kind || '', points: points, varp: hasVarP(points),
              done: raw.done !== false, mine: false, synced: true, t0: 0, lastUpd: now
            };
            if (st.ephemeral) { st.done = true; st.completedAt = now; }
            noteLayer(st.layer);
            strokes.set(st.id, st);
            if (st.ephemeral || !st.done) liveSet.add(st.id);
          });
          // Baglanti yokken cizilenleri ve silinenleri sunucuya ilet.
          offlineErased.forEach(function (id) { send({ type: 'stroke_erase', id: id }); });
          offlineErased.clear();
          keep.forEach(function (old) {
            strokes.set(old.id, old);
            sendStrokeSet(old);
          });
          baseDirty = true;
          updateUi();
          kick();
          return true;
        }
        case 'stroke_start': {
          var p0 = { x: msg.x, y: msg.y, p: typeof msg.p === 'number' ? msg.p : 1 };
          s = {
            id: msg.id, author: msg.author || 'TABLET', tool: msg.tool || 'PEN', colorHex: msg.colorHex || '#DC2626',
            normalizedWidth: msg.normalizedWidth || 0.005, ephemeral: Boolean(msg.ephemeral),
            layer: msg.layer || '', kind: msg.kind || '', points: [p0], varp: Math.abs(p0.p - 1) > 0.03,
            done: false, mine: false, synced: true, t0: now, lastUpd: now
          };
          noteLayer(s.layer);
          strokes.set(s.id, s);
          liveSet.add(s.id);
          kick();
          return true;
        }
        case 'stroke_point': {
          s = strokes.get(msg.id);
          if (s) {
            var np = { x: msg.x, y: msg.y, p: typeof msg.p === 'number' ? msg.p : 1 };
            s.points.push(np);
            if (Math.abs(np.p - 1) > 0.03) s.varp = true;
            s.lastUpd = now; s.bb = null;
            kick();
          }
          return true;
        }
        case 'stroke_points': {
          s = strokes.get(msg.id);
          if (s) {
            var add = flatToPoints(msg.pts);
            for (var i = 0; i < add.length; i++) s.points.push(add[i]);
            if (hasVarP(add)) s.varp = true;
            s.lastUpd = now; s.bb = null;
            kick();
          }
          return true;
        }
        case 'stroke_end': {
          s = strokes.get(msg.id);
          if (s && !s.done) { finishRemote(s, now); kick(); }
          return true;
        }
        case 'stroke_set': {
          var pts = flatToPoints(msg.pts);
          var existed = strokes.has(msg.id);
          s = {
            id: msg.id, author: msg.author || 'BROWSER', tool: msg.tool || 'PEN', colorHex: msg.colorHex || '#DC2626',
            normalizedWidth: msg.normalizedWidth || 0.005, ephemeral: false,
            layer: msg.layer || '', kind: msg.kind || '', points: pts, varp: hasVarP(pts),
            done: true, mine: false, synced: true, t0: now, lastUpd: now
          };
          noteLayer(s.layer);
          strokes.set(s.id, s);
          liveSet.delete(s.id);
          if (usesHandoff(s)) {
            s.handoffAt = now + handoffDelay();
            liveSet.add(s.id);
          } else if (existed) {
            baseDirty = true;
          } else {
            commitToBase(s);
          }
          kick();
          return true;
        }
        case 'stroke_erase': {
          if (strokes.delete(msg.id)) {
            liveSet.delete(msg.id);
            baseDirty = true;
            kick();
          }
          return true;
        }
        case 'ink_mirror': {
          setMirror(msg.on === true);
          return true;
        }
        case 'canvas_clear':
        case 'layer_clear': {
          var layer = msg.type === 'canvas_clear' ? '' : (msg.layer || '');
          var gone = [];
          strokes.forEach(function (st) { if ((st.layer || '') === layer) gone.push(st); });
          gone.forEach(function (st) { strokes.delete(st.id); liveSet.delete(st.id); });
          // Tabletten (ya da baska tahtadan) gelen temizlik de geri alinabilsin.
          if (gone.length) pushHistory({ cleared: layer, add: [], remove: gone });
          baseDirty = true;
          kick();
          return true;
        }
        case 'board_clear': {
          // Tablet "yuzen sil" dugmesi: tahtada o an gorunen sayfa temizlenir (ekran ya da beyaz/kara tahta sayfasi).
          clearCurrentPage('Tablet sayfayı temizledi. Geri Al ile geri getirebilirsiniz.');
          return true;
        }
      }
      return false;
    }

    /* ---------- Boyut, modlar, sayfalar ---------- */

    function resize(cssW, cssH) {
      var nw = Math.max(1, cssW), nh = Math.max(1, cssH);
      var dpr = window.devicePixelRatio || 1;
      var ns = Math.min(dpr, Math.sqrt(MAX_CANVAS_PIXELS / (nw * nh)));
      if (!(ns > 0)) ns = 1;
      // Boyut degismediyse hicbir sey yapma: bu islev canli yayinda saniyede birkac kez cagrilir.
      if (nw === W && nh === H && ns === pxScale) return;
      W = nw; H = nh; pxScale = ns;
      topIncremental = false; // tuval boyutu degisince icerigi silinir: sonraki kare tam cizilir
      [top, base, deps.freezeCanvas].forEach(function (cv) {
        if (!cv) return;
        var w = Math.max(1, Math.round(W * pxScale)), h = Math.max(1, Math.round(H * pxScale));
        if (cv === deps.freezeCanvas && frozenAt) return; // donmus kareyi silme
        if (cv.width !== w) cv.width = w;
        if (cv.height !== h) cv.height = h;
      });
      refreshRect();
      baseDirty = true;
      kick();
    }

    function applyBoardBackground() {
      var bg = deps.boardBg;
      if (!bg) return;
      bg.className = '';
      if (mode === 'screen') { bg.style.display = 'none'; return; }
      bg.style.display = 'block';
      bg.classList.add(mode === 'white' ? 'board-white' : 'board-black');
      if (state.pattern !== 'plain') bg.classList.add('board-' + state.pattern);
    }

    function setMode(next) {
      if (mode === next) return;
      cancelAll();
      if (frozenAt) setFrozen(false);
      mode = next;
      // Zemin rengiyle ayni renkteki kalem gorunmez; karsit renge cevir.
      var pen = (state.colors.PEN || '').toUpperCase();
      if (mode === 'white' && pen === '#FFFFFF') state.colors.PEN = '#111827';
      if (mode === 'black' && pen === '#111827') state.colors.PEN = '#FFFFFF';
      applyBoardBackground();
      baseDirty = true;
      updateUi();
      kick();
    }

    function gotoPage(idx) {
      cancelAll();
      pageIdx = clamp(idx, 0, pages.length - 1);
      baseDirty = true;
      updateUi();
      kick();
    }
    function addPage() {
      var max = 0;
      pages.forEach(function (p) { max = Math.max(max, Number(p.slice(1)) || 0); });
      pages.push('p' + (max + 1));
      gotoPage(pages.length - 1);
    }

    function setFrozen(on) {
      var fc = deps.freezeCanvas;
      if (!fc) return;
      if (on) {
        if (mode !== 'screen') return;
        var v = deps.video;
        if (!v || !v.videoWidth) { deps.showToast('Dondurmak için önce tablet görüntüsünün gelmesi gerekiyor.'); return; }
        fc.width = Math.max(1, Math.round(W * pxScale));
        fc.height = Math.max(1, Math.round(H * pxScale));
        fc.getContext('2d').drawImage(v, 0, 0, fc.width, fc.height);
        fc.style.display = 'block';
        frozenAt = performance.now();
      } else {
        fc.style.display = 'none';
        frozenAt = 0;
        baseDirty = true;
      }
      updateUi();
      kick();
    }

    /* ---------- PNG kaydetme ---------- */

    function renderLayerInto(ctx, layer, w, h) {
      var keepW = W, keepH = H;
      W = w; H = h;
      strokes.forEach(function (s) {
        if ((s.layer || '') === layer && s.done && !s.ephemeral) drawStroke(ctx, s, 1);
      });
      W = keepW; H = keepH;
    }

    function drawBoardBackground(ctx, w, h, boardMode) {
      ctx.fillStyle = boardMode === 'white' ? '#FFFFFF' : '#0F3D2E';
      ctx.fillRect(0, 0, w, h);
      if (state.pattern === 'plain') return;
      var step = 40 * (w / Math.max(1, W));
      ctx.strokeStyle = boardMode === 'white' ? 'rgba(15,23,42,0.13)' : 'rgba(255,255,255,0.14)';
      ctx.lineWidth = Math.max(1, w / 1920);
      ctx.beginPath();
      for (var y = step; y < h; y += step) { ctx.moveTo(0, y); ctx.lineTo(w, y); }
      if (state.pattern === 'grid') {
        for (var x = step; x < w; x += step) { ctx.moveTo(x, 0); ctx.lineTo(x, h); }
      }
      ctx.stroke();
    }

    function downloadCanvas(cv, name) {
      cv.toBlob(function (blob) {
        if (!blob) { deps.showToast('Görüntü kaydedilemedi.'); return; }
        var url = URL.createObjectURL(blob);
        var a = document.createElement('a');
        a.href = url;
        a.download = name;
        document.body.appendChild(a);
        a.click();
        a.remove();
        setTimeout(function () { URL.revokeObjectURL(url); }, 4000);
      }, 'image/png');
    }

    function stamp() {
      var d = new Date();
      function z(n) { return (n < 10 ? '0' : '') + n; }
      return d.getFullYear() + z(d.getMonth() + 1) + z(d.getDate()) + '-' + z(d.getHours()) + z(d.getMinutes()) + z(d.getSeconds());
    }

    function saveCurrent() {
      var cv = document.createElement('canvas');
      var v = deps.video;
      var w, h;
      if (mode === 'screen') {
        if (!frozenAt && (!v || !v.videoWidth)) { deps.showToast('Kaydedilecek görüntü yok.'); return; }
        w = base.width; h = base.height;
        cv.width = w; cv.height = h;
        var c2 = cv.getContext('2d');
        if (frozenAt) c2.drawImage(deps.freezeCanvas, 0, 0, w, h); else c2.drawImage(v, 0, 0, w, h);
        c2.drawImage(base, 0, 0, w, h);
        c2.drawImage(top, 0, 0, w, h);
        downloadCanvas(cv, 'EkranCast-' + stamp() + '.png');
      } else {
        savePage(pageIdx, 'EkranCast-sayfa' + (pageIdx + 1) + '-' + stamp() + '.png');
      }
    }
    function savePage(idx, name) {
      var cv = document.createElement('canvas');
      cv.width = base.width; cv.height = base.height;
      var c2 = cv.getContext('2d');
      drawBoardBackground(c2, cv.width, cv.height, mode);
      renderLayerInto(c2, pages[idx], cv.width, cv.height);
      downloadCanvas(cv, name);
    }
    function saveAllPages() {
      if (mode === 'screen') { saveCurrent(); return; }
      var st = stamp();
      pages.forEach(function (_p, idx) {
        setTimeout(function () { savePage(idx, 'EkranCast-sayfa' + (idx + 1) + '-' + st + '.png'); }, idx * 350);
      });
    }

    /* ---------- Arac cubugu ---------- */

    var bar = deps.toolbar;
    var openPopover = null;

    function q(sel) { return bar ? bar.querySelector(sel) : null; }
    function qa(sel) { return bar ? Array.prototype.slice.call(bar.querySelectorAll(sel)) : []; }

    function closePopovers() {
      if (!openPopover) return;
      openPopover.classList.remove('open');
      openPopover = null;
    }

    function togglePopover(name, anchor) {
      var pop = document.getElementById('inkPop-' + name);
      if (!pop) return;
      if (openPopover === pop) { closePopovers(); return; }
      closePopovers();
      pop.classList.add('open');
      openPopover = pop;
      // Yer: cubuk dikeyse yanina, yataysa ustune ya da altina; ekrana sigdir.
      var r = anchor.getBoundingClientRect();
      var pw = pop.offsetWidth, ph = pop.offsetHeight;
      var vw = window.innerWidth, vh = window.innerHeight;
      var left, topPx;
      if (bar.classList.contains('vertical')) {
        left = (r.left > vw / 2) ? r.left - pw - 10 : r.right + 10;
        topPx = r.top + r.height / 2 - ph / 2;
      } else {
        left = r.left + r.width / 2 - pw / 2;
        topPx = (r.top > vh / 2) ? r.top - ph - 12 : r.bottom + 12;
      }
      pop.style.left = Math.round(clamp(left, 8, Math.max(8, vw - pw - 8))) + 'px';
      pop.style.top = Math.round(clamp(topPx, 8, Math.max(8, vh - ph - 8))) + 'px';
    }

    function selectTool(tool, anchor) {
      var same = state.tool === tool && !deps.isTouchMode();
      state.tool = tool;
      hoverEraser = null;
      deps.onDrawToolSelected();
      saveState();
      updateUi();
      // Secili araca yeniden dokununca ayarlari acilir (Fatih kalemindeki gibi).
      if (same && anchor) {
        if (tool === 'PEN' || tool === 'HIGHLIGHTER') togglePopover('width', anchor);
        else if (tool === 'ERASER') togglePopover('eraser', anchor);
        else if (tool === 'SHAPE') togglePopover('shape', anchor);
      } else {
        closePopovers();
      }
    }

    function setColor(hex) {
      var key = inkToolKey();
      hex = String(hex || '').toUpperCase();
      if (!/^#[0-9A-F]{6}$/.test(hex)) return;
      state.colors[key] = hex;
      var fixed = qa('[data-ink-color]').map(function (el) { return el.getAttribute('data-ink-color').toUpperCase(); });
      if (fixed.indexOf(hex) < 0) {
        state.recent = [hex].concat(state.recent.filter(function (c) { return c !== hex; })).slice(0, 3);
      }
      if (state.tool === 'ERASER' || state.tool === 'LASER' || deps.isTouchMode()) {
        state.tool = 'PEN';
        deps.onDrawToolSelected();
      }
      saveState();
      updateUi();
    }

    function updateUi() {
      if (!bar) return;
      var touchMode = deps.isTouchMode();
      qa('[data-ink-tool]').forEach(function (b) {
        b.classList.toggle('active', !touchMode && b.getAttribute('data-ink-tool') === state.tool);
      });
      var color = currentColor();
      document.querySelectorAll('[data-ink-color]').forEach(function (el) {
        el.classList.toggle('active', el.getAttribute('data-ink-color').toUpperCase() === color.toUpperCase());
      });
      var dot = document.getElementById('inkColorDot');
      if (dot) dot.style.background = color;
      var custom = document.getElementById('customColor');
      if (custom) custom.value = color;
      var recentRow = document.getElementById('inkRecentRow');
      if (recentRow) {
        recentRow.innerHTML = '';
        state.recent.forEach(function (hex) {
          var el = document.createElement('div');
          el.className = 'swatch' + (hex.toUpperCase() === color.toUpperCase() ? ' active' : '');
          el.style.background = hex;
          el.title = 'Son kullanılan renk';
          el.addEventListener('click', function () { setColor(hex); });
          recentRow.appendChild(el);
        });
        recentRow.parentElement.style.display = state.recent.length ? 'flex' : 'none';
      }
      var widthVal = state.widths[inkToolKey()];
      document.querySelectorAll('[data-ink-width]').forEach(function (el) {
        el.classList.toggle('active', WIDTH_PRESETS[Number(el.getAttribute('data-ink-width'))] === widthVal);
      });
      var slider = document.getElementById('strokeScale');
      if (slider) slider.value = String(widthVal);
      document.querySelectorAll('[data-ink-eraser-mode]').forEach(function (el) {
        el.classList.toggle('active', el.getAttribute('data-ink-eraser-mode') === state.eraserMode);
      });
      document.querySelectorAll('[data-ink-eraser-size]').forEach(function (el) {
        el.classList.toggle('active', Number(el.getAttribute('data-ink-eraser-size')) === state.eraserSize);
      });
      document.querySelectorAll('[data-ink-shape]').forEach(function (el) {
        el.classList.toggle('active', el.getAttribute('data-ink-shape') === state.shape);
      });
      document.querySelectorAll('[data-ink-mode]').forEach(function (el) {
        el.classList.toggle('active', el.getAttribute('data-ink-mode') === mode);
      });
      document.querySelectorAll('[data-ink-pattern]').forEach(function (el) {
        el.classList.toggle('active', el.getAttribute('data-ink-pattern') === state.pattern);
      });
      document.querySelectorAll('[data-ink-setting]').forEach(function (el) {
        el.classList.toggle('active', !!state[el.getAttribute('data-ink-setting')]);
      });
      var pageBox = document.getElementById('inkPageBox');
      if (pageBox) pageBox.style.display = mode === 'screen' ? 'none' : 'flex';
      var patBox = document.getElementById('inkPatternBox');
      if (patBox) patBox.style.display = mode === 'screen' ? 'none' : 'flex';
      var pageLabel = document.getElementById('inkPageLabel');
      if (pageLabel) pageLabel.textContent = (pageIdx + 1) + ' / ' + pages.length;
      var freezeBtn = document.getElementById('inkFreezeBtn');
      if (freezeBtn) {
        freezeBtn.classList.toggle('active', !!frozenAt);
        freezeBtn.style.display = mode === 'screen' ? '' : 'none';
        setLabel(freezeBtn, frozenAt ? 'Canlıya Dön' : 'Görüntüyü Dondur');
      }
      var saveAll = document.getElementById('inkSaveAllBtn');
      if (saveAll) saveAll.style.display = mode === 'screen' ? 'none' : '';
      var undoBtn = document.getElementById('btnUndo');
      if (undoBtn) undoBtn.classList.toggle('disabled', !undoStack.length);
      var redoBtn = document.getElementById('btnRedo');
      if (redoBtn) redoBtn.classList.toggle('disabled', !redoStack.length);
      var clearBtn = document.getElementById('btnClear');
      if (clearBtn) {
        setLabel(clearBtn, 'Temizle');
      }
      var boardBtn = document.getElementById('inkBoardBtn');
      if (boardBtn) {
        boardBtn.classList.toggle('active', mode !== 'screen' || !!frozenAt);
        setLabel(boardBtn, mode === 'screen' ? 'Tahta' : (mode === 'white' ? 'Beyaz' : 'Kara'));
      }
      top.style.cursor = touchMode ? '' : (state.tool === 'ERASER' ? 'none' : 'crosshair');
    }

    function setLabel(btn, text) {
      var span = btn.querySelector('.tl');
      if (span) span.textContent = text; else btn.textContent = text;
    }

    function bindUi() {
      if (!bar) return;
      qa('[data-ink-tool]').forEach(function (b) {
        b.addEventListener('click', function () { selectTool(b.getAttribute('data-ink-tool'), b); });
      });
      document.querySelectorAll('[data-ink-color]').forEach(function (el) {
        el.addEventListener('click', function () { setColor(el.getAttribute('data-ink-color')); });
      });
      var custom = document.getElementById('customColor');
      if (custom) custom.addEventListener('input', function (e) { setColor(e.target.value); });
      document.querySelectorAll('[data-ink-pop]').forEach(function (el) {
        el.addEventListener('click', function () { togglePopover(el.getAttribute('data-ink-pop'), el); });
      });
      document.querySelectorAll('[data-ink-width]').forEach(function (el) {
        el.addEventListener('click', function () {
          state.widths[inkToolKey()] = WIDTH_PRESETS[Number(el.getAttribute('data-ink-width'))];
          saveState(); updateUi();
        });
      });
      var slider = document.getElementById('strokeScale');
      if (slider) slider.addEventListener('input', function (e) {
        state.widths[inkToolKey()] = clamp(Number(e.target.value) || 5, 2, 18);
        saveState(); updateUi();
      });
      document.querySelectorAll('[data-ink-eraser-mode]').forEach(function (el) {
        el.addEventListener('click', function () { state.eraserMode = el.getAttribute('data-ink-eraser-mode'); saveState(); updateUi(); });
      });
      document.querySelectorAll('[data-ink-eraser-size]').forEach(function (el) {
        el.addEventListener('click', function () { state.eraserSize = Number(el.getAttribute('data-ink-eraser-size')); saveState(); updateUi(); });
      });
      document.querySelectorAll('[data-ink-shape]').forEach(function (el) {
        el.addEventListener('click', function () {
          state.shape = el.getAttribute('data-ink-shape');
          state.tool = 'SHAPE';
          deps.onDrawToolSelected();
          saveState(); updateUi(); closePopovers();
        });
      });
      document.querySelectorAll('[data-ink-mode]').forEach(function (el) {
        el.addEventListener('click', function () { setMode(el.getAttribute('data-ink-mode')); });
      });
      document.querySelectorAll('[data-ink-pattern]').forEach(function (el) {
        el.addEventListener('click', function () {
          state.pattern = el.getAttribute('data-ink-pattern');
          saveState(); applyBoardBackground(); updateUi();
        });
      });
      document.querySelectorAll('[data-ink-setting]').forEach(function (el) {
        el.addEventListener('click', function () {
          var k = el.getAttribute('data-ink-setting');
          state[k] = !state[k];
          saveState(); updateUi();
        });
      });
      function on(id, fn) { var el = document.getElementById(id); if (el) el.addEventListener('click', fn); }
      on('btnUndo', undo);
      on('btnRedo', redo);
      on('btnClear', requestClear);
      on('inkPagePrev', function () { gotoPage(pageIdx - 1); });
      on('inkPageNext', function () { gotoPage(pageIdx + 1); });
      on('inkPageAdd', addPage);
      on('inkFreezeBtn', function () { setFrozen(!frozenAt); });
      on('inkSaveBtn', function () { saveCurrent(); closePopovers(); });
      on('inkSaveAllBtn', function () { saveAllPages(); closePopovers(); });

      // Cizim surerken cubuga degen el dugmeleri tetiklemesin.
      bar.addEventListener('click', function (e) {
        if (live.size) { e.stopPropagation(); e.preventDefault(); }
      }, true);

      window.addEventListener('keydown', function (e) {
        if (!(e.ctrlKey || e.metaKey)) return;
        var k = (e.key || '').toLowerCase();
        if (k === 'z' && !e.shiftKey) { e.preventDefault(); undo(); }
        else if (k === 'y' || (k === 'z' && e.shiftKey)) { e.preventDefault(); redo(); }
      });
    }

    /* ---------- Baslangic ---------- */

    var hasRawUpdate = ('onpointerrawupdate' in top);
    if (hasRawUpdate) {
      top.addEventListener('pointerrawupdate', function (e) {
        if (deps.isTouchMode()) return;
        var c = live.get(e.pointerId);
        if (c && c.type === 'free') pointerMove(e, true);
      });
    }
    ['contextmenu', 'selectstart', 'dragstart'].forEach(function (name) {
      top.addEventListener(name, function (e) { e.preventDefault(); });
    });
    top.addEventListener('pointerleave', function () { if (hoverEraser) { hoverEraser = null; kick(); } });

    bindUi();
    applyBoardBackground();
    updateUi();

    return {
      resize: resize,
      pointerDown: pointerDown,
      pointerMove: function (e) { pointerMove(e, false); },
      pointerUp: pointerUp,
      cancelAll: cancelAll,
      onMessage: onMessage,
      requestRender: kick,
      refreshUi: updateUi,
      closePopovers: closePopovers,
      isBusy: function () { return live.size > 0; },
      perfStart: perfStart,
      perfStop: perfStop,
      debugState: function () {
        return { mirror: mirrorOn, baseDraws: baseDraws, strokes: strokes.size, live: live.size, liveSet: liveSet.size, mode: mode, page: pageIdx, pages: pages.length, undo: undoStack.length, redo: redoStack.length, tool: state.tool };
      }
    };
  }

  window.EkranInk = { create: function (deps) { var api = create(deps); window.EkranInk.last = api; return api; } };
})();
