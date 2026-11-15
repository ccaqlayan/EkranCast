package com.example.server

object WebViewerHtml {

  fun buildHtml(): String = """
<!DOCTYPE html>
<html lang="tr">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
  <title>EkranCast • Canlı Ekran, Çizim & Dokunmatik Kontrol</title>
  <style>
    :root {
      --bg: #0B0F17;
      --surface: rgba(19, 26, 38, 0.92);
      --surface-solid: #131A26;
      --border: rgba(42, 57, 82, 0.85);
      --primary: #00E5FF;
      --accent: #FF3B5C;
      --emerald: #10B981;
      --amber: #FACC15;
      --text: #F1F5F9;
      --muted: #94A3B8;
    }
    * { box-sizing: border-box; margin: 0; padding: 0; user-select: none; -webkit-user-select: none; }
    html, body {
      width: 100%; height: 100%; overflow: hidden;
      background: radial-gradient(circle at 50% 20%, #151E2E 0%, #0B0F17 70%);
      color: var(--text);
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    }
    #app {
      position: relative; width: 100vw; height: 100vh;
      display: flex; flex-direction: column;
    }
    header {
      height: 50px; padding: 0 14px;
      display: flex; align-items: center; justify-content: space-between;
      background: var(--surface);
      border-bottom: 1px solid var(--border);
      backdrop-filter: blur(14px);
      z-index: 20;
      flex-shrink: 0;
    }
    header.hidden-topbar {
      display: none !important;
    }
    #topbarRestoreBtn {
      position: fixed; top: 8px; right: 12px;
      height: 32px; padding: 0 12px; border-radius: 999px;
      background: rgba(19, 26, 38, 0.78);
      border: 1px solid var(--primary);
      color: var(--text);
      font-size: 12px; font-weight: 700;
      display: none; align-items: center; gap: 6px;
      box-shadow: 0 8px 24px rgba(0, 0, 0, 0.55);
      backdrop-filter: blur(12px);
      cursor: pointer;
      z-index: 32;
      opacity: 0.58;
      transition: opacity 0.18s ease, background 0.18s ease, transform 0.18s ease;
    }
    #topbarRestoreBtn.visible {
      display: inline-flex;
    }
    #topbarRestoreBtn:hover, #topbarRestoreBtn:active {
      opacity: 1;
      background: rgba(0, 229, 255, 0.18);
    }
    .brand {
      display: flex; align-items: center; gap: 10px;
      font-weight: 700; font-size: 15px; letter-spacing: -0.02em;
    }
    .brand-icon {
      width: 26px; height: 26px; border-radius: 7px;
      background: linear-gradient(135deg, rgba(0,229,255,0.22), rgba(255,59,92,0.22));
      border: 1px solid var(--primary);
      display: grid; place-items: center; color: var(--primary);
      font-size: 13px;
    }
    .telemetry {
      display: flex; align-items: center; gap: 6px; font-size: 11.5px;
      font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
      flex-wrap: nowrap;
      overflow-x: auto;
      scrollbar-width: none;
    }
    .telemetry::-webkit-scrollbar { display: none; }
    .badge {
      display: inline-flex; align-items: center; gap: 6px;
      padding: 4px 9px; border-radius: 999px;
      background: rgba(28, 38, 56, 0.9);
      border: 1px solid var(--border);
      color: var(--muted);
      white-space: nowrap;
      flex-shrink: 0;
    }
    .badge.live { color: #fff; border-color: rgba(16,185,129,0.5); background: rgba(16,185,129,0.16); }
    .badge.connecting { color: #FACC15; border-color: rgba(250,204,21,0.45); }
    .dot {
      width: 8px; height: 8px; border-radius: 50%; background: #FACC15;
    }
    .badge.live .dot {
      background: var(--emerald);
      box-shadow: 0 0 10px var(--emerald);
      animation: pulse 1.8s infinite;
    }
    @keyframes pulse {
      0%, 100% { opacity: 1; transform: scale(1); }
      50% { opacity: 0.45; transform: scale(0.85); }
    }
    #stageArea {
      position: relative; flex: 1; width: 100%; overflow: hidden;
      display: flex; align-items: center; justify-content: center;
    }
    #videoContainer {
      position: relative;
      display: flex; align-items: center; justify-content: center;
      box-shadow: 0 24px 60px rgba(0, 0, 0, 0.65);
      border-radius: 8px;
      overflow: hidden;
      background: #05070B;
      border: 1px solid rgba(42, 57, 82, 0.65);
    }
    #videoContainer.edge-to-edge {
      border-radius: 0;
      border: none;
      box-shadow: none;
    }
    #remoteVideo {
      display: block;
      width: 100%; height: 100%;
      object-fit: fill;
      pointer-events: none;
    }
    #inkCanvas {
      position: absolute; inset: 0;
      width: 100%; height: 100%;
      touch-action: none;
      cursor: crosshair;
      z-index: 5;
    }
    #inkCanvas.touch-mode {
      cursor: pointer;
    }
    #emptyOverlay {
      position: absolute; inset: 0;
      display: flex; flex-direction: column; align-items: center; justify-content: center;
      gap: 14px; text-align: center; padding: 28px;
      background: rgba(11, 15, 23, 0.78);
      z-index: 4;
      pointer-events: none;
      transition: opacity 0.25s ease;
    }
    #emptyOverlay.hidden { opacity: 0; pointer-events: none; }
    .standby-card {
      max-width: 520px;
      padding: 24px 28px;
      border-radius: 20px;
      background: rgba(19, 26, 38, 0.92);
      border: 1px solid rgba(16, 185, 129, 0.45);
      box-shadow: 0 20px 50px rgba(0, 0, 0, 0.55);
      display: flex; flex-direction: column; align-items: center; gap: 12px;
    }
    .standby-pill {
      display: none;
      align-items: center; gap: 8px;
      padding: 6px 14px; border-radius: 999px;
      background: rgba(16, 185, 129, 0.18);
      border: 1px solid var(--emerald);
      color: #34D399;
      font-size: 12px; font-weight: 700; letter-spacing: 0.03em;
    }
    .standby-pill.visible { display: inline-flex; }
    .standby-hint {
      display: none;
      margin-top: 4px;
      padding: 10px 14px;
      border-radius: 12px;
      background: rgba(0, 229, 255, 0.09);
      border: 1px solid rgba(0, 229, 255, 0.28);
      color: var(--text);
      font-size: 12px;
      line-height: 1.45;
    }
    .standby-hint.visible { display: block; }
    .spinner {
      width: 38px; height: 38px; border-radius: 50%;
      border: 3px solid rgba(0, 229, 255, 0.2);
      border-top-color: var(--primary);
      animation: spin 0.85s linear infinite;
    }
    @keyframes spin { to { transform: rotate(360deg); } }

    #toastBanner {
      position: fixed; top: 58px; left: 50%; transform: translateX(-50%) translateY(-10px);
      padding: 10px 18px; border-radius: 12px;
      background: rgba(19, 26, 38, 0.96);
      border: 1px solid rgba(250, 204, 21, 0.65);
      color: var(--amber);
      font-size: 13px; font-weight: 600;
      box-shadow: 0 12px 32px rgba(0, 0, 0, 0.5);
      z-index: 40;
      opacity: 0; pointer-events: none;
      transition: opacity 0.2s ease, transform 0.2s ease;
    }
    #toastBanner.visible {
      opacity: 1;
      transform: translateX(-50%) translateY(0);
    }

    #qualityPanel {
      position: fixed; top: 56px; right: 16px;
      width: 310px; padding: 14px 16px;
      border-radius: 16px;
      background: rgba(19, 26, 38, 0.96);
      border: 1px solid var(--border);
      box-shadow: 0 18px 46px rgba(0, 0, 0, 0.65);
      backdrop-filter: blur(16px);
      z-index: 35;
      display: none;
      flex-direction: column;
      gap: 11px;
    }
    #qualityPanel.open { display: flex; }
    .q-row {
      display: flex; flex-direction: column; gap: 5px;
      font-size: 12px; color: var(--muted);
    }
    .q-header {
      display: flex; justify-content: space-between; align-items: center;
      font-weight: 600; color: var(--text);
    }
    .q-presets {
      display: grid; grid-template-columns: repeat(3, 1fr); gap: 6px;
    }
    .q-preset-btn {
      padding: 7px 6px; border-radius: 9px;
      border: 1px solid var(--border);
      background: rgba(28, 38, 56, 0.85);
      color: var(--text); font-size: 11px; font-weight: 600;
      cursor: pointer; text-align: center;
    }
    .q-preset-btn:hover { border-color: var(--primary); color: var(--primary); }

    .toolbar {
      position: fixed; bottom: 6px; left: 50%; transform: translateX(-50%);
      display: flex; align-items: center; gap: 4px;
      flex-wrap: nowrap; white-space: nowrap; justify-content: flex-start;
      padding: 5px 8px; border-radius: 13px;
      background: var(--surface);
      border: 1px solid var(--border);
      box-shadow: 0 12px 32px rgba(0, 0, 0, 0.55);
      backdrop-filter: blur(16px);
      z-index: 30;
      max-width: calc(100vw - 12px);
      overflow-x: auto;
      scrollbar-width: none;
      transition: border-color 0.18s ease, box-shadow 0.18s ease;
    }
    .toolbar::-webkit-scrollbar {
      display: none;
    }
    .toolbar.dragging {
      border-color: var(--primary);
      box-shadow: 0 20px 50px rgba(0, 229, 255, 0.22);
    }
    .toolbar.hidden-dock {
      display: none !important;
    }
    .toolbar.vertical {
      flex-direction: column;
      flex-wrap: nowrap;
      align-items: stretch;
      padding: 9px 7px;
      max-height: calc(100vh - 20px);
      overflow-y: auto;
      overflow-x: hidden;
      width: auto;
    }
    .toolbar.vertical .divider {
      width: 100%; height: 1px; margin: 2px 0;
    }
    .toolbar.vertical .swatches {
      display: grid;
      grid-template-columns: repeat(2, 1fr);
      gap: 5px;
      justify-items: center;
    }
    .toolbar.vertical .width-group {
      flex-direction: column;
      gap: 3px;
    }
    .toolbar.vertical button.tool-btn {
      justify-content: center;
      padding: 0 8px;
      font-size: 11.5px;
    }
    .drag-handle {
      cursor: grab;
      color: var(--muted);
      font-size: 14px;
      line-height: 1;
      padding: 5px 6px;
      border-radius: 7px;
      display: inline-flex;
      align-items: center;
      justify-content: center;
      background: rgba(28, 38, 56, 0.55);
      border: 1px dashed rgba(148, 163, 184, 0.35);
      touch-action: none;
      flex-shrink: 0;
    }
    .drag-handle:hover {
      color: var(--primary);
      border-color: var(--primary);
    }
    .drag-handle:active {
      cursor: grabbing;
    }
    #toolbarRestoreBtn {
      position: fixed; bottom: 8px; left: 50%; transform: translateX(-50%);
      height: 36px; padding: 0 14px; border-radius: 999px;
      background: var(--surface);
      border: 1.5px solid var(--primary);
      color: var(--text);
      font-size: 12px; font-weight: 700;
      display: none; align-items: center; gap: 6px;
      box-shadow: 0 12px 28px rgba(0, 0, 0, 0.6);
      backdrop-filter: blur(14px);
      cursor: grab;
      z-index: 31;
      touch-action: none;
    }
    #toolbarRestoreBtn.visible {
      display: inline-flex;
    }
    #toolbarRestoreBtn:hover {
      background: rgba(0, 229, 255, 0.16);
    }
    .divider { width: 1px; height: 20px; background: var(--border); margin: 0 2px; flex-shrink: 0; }
    button.tool-btn {
      height: 30px; padding: 0 8px; border-radius: 8px;
      border: 1px solid transparent;
      background: rgba(28, 38, 56, 0.75);
      color: var(--text); font-size: 11.5px; font-weight: 600;
      display: inline-flex; align-items: center; gap: 4px;
      cursor: pointer; transition: all 0.15s ease;
      white-space: nowrap;
      flex-shrink: 0;
    }
    button.tool-btn:hover { background: rgba(42, 57, 82, 0.9); }
    button.tool-btn.active {
      background: rgba(0, 229, 255, 0.16);
      border-color: var(--primary);
      color: var(--primary);
    }
    button.tool-btn.touch-active {
      background: rgba(16, 185, 129, 0.18);
      border-color: var(--emerald);
      color: var(--emerald);
    }
    button.tool-btn.ephemeral-active {
      background: rgba(250, 204, 21, 0.16);
      border-color: var(--amber);
      color: var(--amber);
    }
    button.tool-btn.nav-btn {
      padding: 0 6px;
      font-size: 11px;
      color: var(--muted);
    }
    button.tool-btn.nav-btn:hover {
      color: var(--text);
      border-color: rgba(16, 185, 129, 0.45);
    }
    button.tool-btn.danger:hover {
      background: rgba(255, 59, 92, 0.2);
      border-color: var(--accent);
      color: #FF8095;
    }
    button.tool-btn.stop-live-btn {
      background: rgba(255, 59, 92, 0.24);
      border-color: rgba(255, 59, 92, 0.85);
      color: #FF94A6;
      display: inline-flex;
      font-weight: 700;
    }
    button.tool-btn.stop-live-btn.standby {
      opacity: 0.72;
    }
    button.tool-btn.stop-live-btn:hover {
      background: var(--accent);
      border-color: var(--accent);
      color: #FFFFFF;
      opacity: 1;
    }
    .swatches { display: flex; align-items: center; gap: 4px; flex-shrink: 0; }
    .swatch {
      width: 18px; height: 18px; border-radius: 50%;
      border: 1.5px solid rgba(255,255,255,0.25);
      cursor: pointer; transition: transform 0.14s ease, border-color 0.14s ease;
      flex-shrink: 0;
    }
    .swatch.active {
      transform: scale(1.16);
      border-color: #fff;
      box-shadow: 0 0 0 1.5px var(--primary);
    }
    #customColor {
      width: 20px; height: 20px; border: none; padding: 0;
      background: transparent; cursor: pointer; border-radius: 50%;
      flex-shrink: 0;
    }
    .width-group {
      display: flex; align-items: center; gap: 4px;
      font-size: 11px; color: var(--muted); padding: 0 2px;
      flex-shrink: 0;
    }
    input[type="range"] {
      width: 50px; accent-color: var(--primary); cursor: pointer;
    }
    #qualityPanel input[type="range"] {
      width: 100%;
    }
  </style>
</head>
<body>
  <div id="app">
    <header id="mainHeader">
      <div class="brand">
        <div class="brand-icon">✎</div>
        <span>EkranCast</span>
      </div>
      <div class="telemetry">
        <div id="connBadge" class="badge connecting">
          <span class="dot"></span>
          <span id="connText">Bağlanıyor...</span>
        </div>
        <div id="touchStatusBadge" class="badge">🖱 Kontrol: Kapalı</div>
        <div id="rttBadge" class="badge">-- ms</div>
        <div id="resBadge" class="badge">WebRTC LAN</div>
        <button class="tool-btn" id="btnAudioToggle" title="Tablet Video/Medya Sesini Tahtaya Aktar">🔇 Tablet Sesi: Kapalı</button>
        <button class="tool-btn stop-live-btn" id="btnStopBroadcast" title="Tablet Ekran Yayınını Durdur">⏹ Yayını Durdur</button>
        <button class="tool-btn" id="btnStreamQuality" title="Görüntü Aktarım & Hız Ayarları">⚙ Görüntü Ayarları</button>
        <button class="tool-btn" id="fullscreenBtn" title="Tam Ekran">⛶ Tam Ekran</button>
        <button class="tool-btn nav-btn" id="btnHideTopbar" title="Üst Barı Gizle (Sadece Tablet Ekranı Görünsün)">▴ Üst Barı Gizle</button>
      </div>
    </header>

    <button id="topbarRestoreBtn" title="Üst Barı Göster">▾ Üst Barı Göster</button>

    <div id="qualityPanel">
      <div class="q-header">
        <span>Görüntü Aktarım & Hız Ayarları</span>
        <span id="qBitrateLabel" style="color: var(--primary); font-family: monospace;">~2.5 Mbps</span>
      </div>
      <div class="q-presets">
        <button class="q-preset-btn" id="presetFast">⚡ Hızlı / Az Veri</button>
        <button class="q-preset-btn" id="presetBalanced">⚖️ Dengeli</button>
        <button class="q-preset-btn" id="presetCrisp">💎 Yüksek Netlik</button>
      </div>
      <div class="q-row">
        <div class="q-header">
          <span>Çözünürlük Ölçeği</span>
          <span id="qScaleVal">%75</span>
        </div>
        <input type="range" id="qScaleInput" min="40" max="100" step="5" value="75" />
      </div>
      <div class="q-row">
        <div class="q-header">
          <span>Kare Hızı (FPS)</span>
          <span id="qFpsVal">30 FPS</span>
        </div>
        <input type="range" id="qFpsInput" min="15" max="60" step="5" value="30" />
      </div>
      <div class="q-row">
        <div class="q-header">
          <span>Görüntü / JPEG Kalitesi</span>
          <span id="qQualityVal">%75</span>
        </div>
        <input type="range" id="qQualityInput" min="30" max="100" step="5" value="75" />
      </div>
    </div>

    <div id="toastBanner"></div>

    <div id="stageArea">
      <div id="videoContainer" style="width: 960px; height: 600px;">
        <video id="remoteVideo" autoplay playsinline muted></video>
        <canvas id="inkCanvas"></canvas>
        <div id="emptyOverlay">
          <div class="standby-card" id="standbyCard">
            <div class="spinner" id="overlaySpinner"></div>
            <div class="standby-pill" id="standbySuccessBadge">✓ BAĞLANTI BAŞARIYLA KURULDU</div>
            <div style="font-weight: 700; font-size: 18px;" id="overlayTitle">Tablete Bağlanılıyor...</div>
            <div style="color: var(--muted); font-size: 13.5px; line-height: 1.5;" id="overlaySubtitle">WebRTC düşük gecikmeli yerel ağ bağlantısı kuruluyor</div>
            <div class="standby-hint" id="overlayHintBox">
              💡 <b>Canlı Tahta Hazır:</b> Yayın başlatılmadan önce de bu ekranda veya tablette canlı çizim yapabilirsiniz. Tabletten <b>"Yayını Başlat"</b> tuşuna basıldığı anda ekran görüntüsü otomatik olarak buraya yansıyacaktır.
            </div>
          </div>
        </div>
      </div>
    </div>

    <button id="toolbarRestoreBtn" title="Araç Panelini Göster (Sürüklenebilir)">
      <span>⠿</span>
      <span>🛠 Araçları Göster</span>
    </button>

    <div class="toolbar" id="mainToolbar">
      <div class="drag-handle" id="toolbarDragHandle" title="Paneli Taşı (Sağa/Sola Taşıyınca Dikey Olur)">⠿</div>

      <button class="tool-btn" data-tool="TOUCH" id="btnTouch" title="Tableti Dokunmatik Olarak Kontrol Et">🖱 Dokunmatik</button>
      <button class="tool-btn nav-btn" id="btnNavBack" title="Geri Tuşu">◁ Geri</button>
      <button class="tool-btn nav-btn" id="btnNavHome" title="Ana Ekran">○ Ana</button>
      <button class="tool-btn nav-btn" id="btnNavRecents" title="Son Uygulamalar">▢ Son</button>

      <div class="divider"></div>

      <button class="tool-btn active" data-tool="PEN" id="btnPen">✒ Kalem</button>
      <button class="tool-btn" data-tool="HIGHLIGHTER" id="btnHighlighter">🖍 Fosforlu</button>
      <button class="tool-btn" data-tool="ERASER" id="btnEraser">⌫ Silgi</button>
      <button class="tool-btn" id="btnEphemeral" title="Geçici / Kendiliğinden Solan Çizim Modu">📌 Kalıcı</button>

      <div class="divider"></div>

      <div class="swatches" id="swatchRow">
        <div class="swatch active" data-color="#FF3B5C" style="background:#FF3B5C" title="Sinyal Kırmızı"></div>
        <div class="swatch" data-color="#1D4ED8" style="background:#1D4ED8" title="Koyu Mavi"></div>
        <div class="swatch" data-color="#00E5FF" style="background:#00E5FF" title="Elektrik Mavi"></div>
        <div class="swatch" data-color="#FACC15" style="background:#FACC15" title="Fosforlu Sarı"></div>
        <div class="swatch" data-color="#10B981" style="background:#10B981" title="Zümrüt Yeşil"></div>
        <div class="swatch" data-color="#FB923C" style="background:#FB923C" title="Canlı Turuncu"></div>
        <div class="swatch" data-color="#FFFFFF" style="background:#FFFFFF" title="Saf Beyaz"></div>
        <input type="color" id="customColor" value="#FF3B5C" title="Özel Renk Seçici" />
      </div>

      <div class="divider"></div>

      <div class="width-group">
        <span>Kalınlık</span>
        <input type="range" id="strokeScale" min="2" max="18" value="5" />
      </div>

      <div class="divider"></div>

      <button class="tool-btn" id="btnUndo" title="Geri Al (Ctrl+Z)">↶ Geri Al</button>
      <button class="tool-btn danger" id="btnClear" title="Tüm Çizimleri Temizle">🗑 Temizle</button>
      <button class="tool-btn" id="btnToolbarAudioToggle" title="Tablet Video/Medya Sesini Tahtaya Aktar">🔇 Ses</button>
      <button class="tool-btn stop-live-btn" id="btnToolbarStopBroadcast" title="Tablet Ekran Yayınını Durdur">⏹ Durdur</button>
      <button class="tool-btn nav-btn" id="btnHideToolbar" title="Araç Panelini Gizle">▾ Gizle</button>
    </div>
  </div>

  <script>
    (() => {
      const HOLD_MS = 2200;
      const FADE_MS = 1000;
      const TOTAL_EPHEMERAL_MS = HOLD_MS + FADE_MS;

      const video = document.getElementById('remoteVideo');
      const stageArea = document.getElementById('stageArea');
      const videoContainer = document.getElementById('videoContainer');
      const canvas = document.getElementById('inkCanvas');
      const ctx = canvas.getContext('2d');
      const emptyOverlay = document.getElementById('emptyOverlay');
      const connBadge = document.getElementById('connBadge');
      const connText = document.getElementById('connText');
      const touchStatusBadge = document.getElementById('touchStatusBadge');
      const rttBadge = document.getElementById('rttBadge');
      const resBadge = document.getElementById('resBadge');
      const btnEphemeral = document.getElementById('btnEphemeral');
      const toastBanner = document.getElementById('toastBanner');
      const qualityPanel = document.getElementById('qualityPanel');
      const qScaleInput = document.getElementById('qScaleInput');
      const qFpsInput = document.getElementById('qFpsInput');
      const qQualityInput = document.getElementById('qQualityInput');
      const qScaleVal = document.getElementById('qScaleVal');
      const qFpsVal = document.getElementById('qFpsVal');
      const qQualityVal = document.getElementById('qQualityVal');
      const qBitrateLabel = document.getElementById('qBitrateLabel');

      const mainHeader = document.getElementById('mainHeader');
      const btnHideTopbar = document.getElementById('btnHideTopbar');
      const topbarRestoreBtn = document.getElementById('topbarRestoreBtn');
      const fullscreenBtn = document.getElementById('fullscreenBtn');
      const mainToolbar = document.getElementById('mainToolbar');
      const toolbarDragHandle = document.getElementById('toolbarDragHandle');
      const btnHideToolbar = document.getElementById('btnHideToolbar');
      const toolbarRestoreBtn = document.getElementById('toolbarRestoreBtn');

      let ws = null;
      let pc = null;
      let pingTimer = null;
      let toastTimer = null;
      let lastRttMs = null;
      let videoAspect = 16 / 10;
      let animLoopRunning = false;
      let remoteTouchEnabled = false;

      const strokes = new Map();
      const touchRipples = [];
      let touchDragTrail = [];

      let currentTool = 'PEN';
      let currentColor = '#FF3B5C';
      let isEphemeralMode = false;
      let widthSliderValue = 5;
      let activeStrokeId = null;
      let isPointerDown = false;

      let touchStartPt = null;
      let touchStartPx = null;
      let touchStartTime = 0;
      let touchLongPressTimer = null;
      let touchLongPressFired = false;
      let touchMovedBeyondSlop = false;
      let touchStreamStarted = false;
      let lastTouchStreamSentAt = 0;
      let lastSentTouchPt = null;
      let lastCandidateTouchPt = null;
      let lastTouchDir = null;
      let touchPinchActive = false;
      let lastPinchSentAt = 0;
      const activeTouchPointers = new Map();
      let lastWheelDispatchAt = 0;

      // Draggable & Auto-Vertical Morphing Toolbar State
      let toolbarCustomPos = null; // { left, top }

      function updateToolbarOrientationAndClamp(centerX, targetLeft, targetTop) {
        const vw = window.innerWidth;
        const vh = window.innerHeight;
        const sideThreshold = vw * 0.22;
        const shouldBeVertical = (centerX < sideThreshold) || (centerX > vw - sideThreshold);

        if (shouldBeVertical) {
          mainToolbar.classList.add('vertical');
        } else {
          mainToolbar.classList.remove('vertical');
        }

        const rect = mainToolbar.getBoundingClientRect();
        const w = rect.width || 120;
        const h = rect.height || 44;
        const minTop = mainHeader.classList.contains('hidden-topbar') ? 6 : 54;
        const clampedLeft = Math.max(6, Math.min(vw - w - 6, targetLeft));
        const clampedTop = Math.max(minTop, Math.min(vh - h - 6, targetTop));

        mainToolbar.style.transform = 'none';
        mainToolbar.style.bottom = 'auto';
        mainToolbar.style.left = Math.round(clampedLeft) + 'px';
        mainToolbar.style.top = Math.round(clampedTop) + 'px';
        toolbarCustomPos = { left: clampedLeft, top: clampedTop, centerX: clampedLeft + w / 2 };
      }

      (function initToolbarDrag() {
        let dragging = false;
        let offsetX = 0;
        let offsetY = 0;

        toolbarDragHandle.addEventListener('pointerdown', (e) => {
          e.preventDefault();
          e.stopPropagation();
          toolbarDragHandle.setPointerCapture(e.pointerId);
          const rect = mainToolbar.getBoundingClientRect();
          dragging = true;
          offsetX = e.clientX - rect.left;
          offsetY = e.clientY - rect.top;
          mainToolbar.classList.add('dragging');
        });

        toolbarDragHandle.addEventListener('pointermove', (e) => {
          if (!dragging) return;
          const newLeft = e.clientX - offsetX;
          const newTop = e.clientY - offsetY;
          updateToolbarOrientationAndClamp(e.clientX, newLeft, newTop);
        });

        function stopToolbarDrag() {
          if (!dragging) return;
          dragging = false;
          mainToolbar.classList.remove('dragging');
        }
        toolbarDragHandle.addEventListener('pointerup', stopToolbarDrag);
        toolbarDragHandle.addEventListener('pointercancel', stopToolbarDrag);
      })();

      // Show / Hide Toolbar + Draggable Restore Pill
      btnHideToolbar.addEventListener('click', () => {
        const rect = mainToolbar.getBoundingClientRect();
        mainToolbar.classList.add('hidden-dock');
        toolbarRestoreBtn.classList.add('visible');
        const pillW = toolbarRestoreBtn.offsetWidth || 150;
        const pillH = toolbarRestoreBtn.offsetHeight || 36;
        const minTop = mainHeader.classList.contains('hidden-topbar') ? 6 : 54;
        const left = Math.max(6, Math.min(window.innerWidth - pillW - 6, rect.left + (rect.width - pillW) / 2));
        const top = Math.max(minTop, Math.min(window.innerHeight - pillH - 6, rect.top + (rect.height - pillH) / 2));
        toolbarRestoreBtn.style.transform = 'none';
        toolbarRestoreBtn.style.bottom = 'auto';
        toolbarRestoreBtn.style.left = Math.round(left) + 'px';
        toolbarRestoreBtn.style.top = Math.round(top) + 'px';
        fitStageContainer();
      });

      (function initRestoreButtonDragAndClick() {
        let downX = 0, downY = 0, startLeft = 0, startTop = 0;
        let moved = false, active = false;

        toolbarRestoreBtn.addEventListener('pointerdown', (e) => {
          e.preventDefault();
          toolbarRestoreBtn.setPointerCapture(e.pointerId);
          const rect = toolbarRestoreBtn.getBoundingClientRect();
          downX = e.clientX;
          downY = e.clientY;
          startLeft = rect.left;
          startTop = rect.top;
          moved = false;
          active = true;
        });

        toolbarRestoreBtn.addEventListener('pointermove', (e) => {
          if (!active) return;
          const dx = e.clientX - downX;
          const dy = e.clientY - downY;
          if (Math.hypot(dx, dy) > 6) moved = true;
          if (moved) {
            const pillW = toolbarRestoreBtn.offsetWidth || 150;
            const pillH = toolbarRestoreBtn.offsetHeight || 36;
            const minTop = mainHeader.classList.contains('hidden-topbar') ? 6 : 54;
            const left = Math.max(6, Math.min(window.innerWidth - pillW - 6, startLeft + dx));
            const top = Math.max(minTop, Math.min(window.innerHeight - pillH - 6, startTop + dy));
            toolbarRestoreBtn.style.transform = 'none';
            toolbarRestoreBtn.style.bottom = 'auto';
            toolbarRestoreBtn.style.left = Math.round(left) + 'px';
            toolbarRestoreBtn.style.top = Math.round(top) + 'px';
          }
        });

        toolbarRestoreBtn.addEventListener('pointerup', (e) => {
          if (!active) return;
          active = false;
          if (!moved) {
            const pillRect = toolbarRestoreBtn.getBoundingClientRect();
            toolbarRestoreBtn.classList.remove('visible');
            mainToolbar.classList.remove('hidden-dock');
            if (toolbarCustomPos || moved) {
              const cx = pillRect.left + pillRect.width / 2;
              updateToolbarOrientationAndClamp(cx, pillRect.left, pillRect.top);
            }
            fitStageContainer();
          }
        });
      })();

      // Show / Hide Topbar + Draggable Restore Pill
      function setTopbarHidden(hidden) {
        if (hidden) {
          mainHeader.classList.add('hidden-topbar');
          topbarRestoreBtn.classList.add('visible');
          qualityPanel.classList.remove('open');
        } else {
          mainHeader.classList.remove('hidden-topbar');
          topbarRestoreBtn.classList.remove('visible');
        }
        fitStageContainer();
      }

      btnHideTopbar.addEventListener('click', () => setTopbarHidden(true));

      (function initTopbarRestoreDragAndClick() {
        let downX = 0, downY = 0, startLeft = 0, startTop = 0;
        let moved = false, active = false;

        topbarRestoreBtn.addEventListener('pointerdown', (e) => {
          e.preventDefault();
          topbarRestoreBtn.setPointerCapture(e.pointerId);
          const rect = topbarRestoreBtn.getBoundingClientRect();
          downX = e.clientX;
          downY = e.clientY;
          startLeft = rect.left;
          startTop = rect.top;
          moved = false;
          active = true;
        });

        topbarRestoreBtn.addEventListener('pointermove', (e) => {
          if (!active) return;
          const dx = e.clientX - downX;
          const dy = e.clientY - downY;
          if (Math.hypot(dx, dy) > 6) moved = true;
          if (moved) {
            const pillW = topbarRestoreBtn.offsetWidth || 140;
            const pillH = topbarRestoreBtn.offsetHeight || 32;
            const left = Math.max(6, Math.min(window.innerWidth - pillW - 6, startLeft + dx));
            const top = Math.max(6, Math.min(window.innerHeight - pillH - 6, startTop + dy));
            topbarRestoreBtn.style.right = 'auto';
            topbarRestoreBtn.style.left = Math.round(left) + 'px';
            topbarRestoreBtn.style.top = Math.round(top) + 'px';
          }
        });

        topbarRestoreBtn.addEventListener('pointerup', () => {
          if (!active) return;
          active = false;
          if (!moved) {
            setTopbarHidden(false);
          }
        });
      })();

      let qualityDebounceTimer = null;
      let lastLocalQualityEditAt = 0;

      function updateQualityUiLabels(scale, fps, quality) {
        qScaleInput.value = scale;
        qFpsInput.value = fps;
        qQualityInput.value = quality;
        qScaleVal.textContent = '%' + scale;
        qFpsVal.textContent = fps + ' FPS';
        qQualityVal.textContent = '%' + quality;
        const qNorm = quality / 100;
        const sNorm = scale / 100;
        const fNorm = Math.min(1.5, Math.max(0.45, fps / 30));
        const mbps = Math.max(0.35, Math.min(6.5, 5.2 * qNorm * qNorm * (0.45 + 0.55 * sNorm) * fNorm));
        qBitrateLabel.textContent = '~' + mbps.toFixed(1) + ' Mbps';
      }

      function sendStreamQualityConfig(scale, fps, quality, immediate) {
        lastLocalQualityEditAt = performance.now();
        updateQualityUiLabels(scale, fps, quality);
        if (qualityDebounceTimer) {
          clearTimeout(qualityDebounceTimer);
          qualityDebounceTimer = null;
        }
        const dispatch = () => {
          sendJson({
            type: 'stream_config',
            resolutionScale: Number(scale),
            fps: Number(fps),
            quality: Number(quality)
          });
        };
        if (immediate) {
          dispatch();
        } else {
          qualityDebounceTimer = setTimeout(dispatch, 80);
        }
      }

      document.getElementById('btnStreamQuality').addEventListener('click', () => {
        qualityPanel.classList.toggle('open');
      });

      [qScaleInput, qFpsInput, qQualityInput].forEach(inp => {
        inp.addEventListener('input', () => {
          sendStreamQualityConfig(qScaleInput.value, qFpsInput.value, qQualityInput.value, false);
        });
        inp.addEventListener('change', () => {
          sendStreamQualityConfig(qScaleInput.value, qFpsInput.value, qQualityInput.value, true);
        });
      });

      document.getElementById('presetFast').addEventListener('click', () => {
        sendStreamQualityConfig(50, 30, 50, true);
      });
      document.getElementById('presetBalanced').addEventListener('click', () => {
        sendStreamQualityConfig(75, 30, 75, true);
      });
      document.getElementById('presetCrisp').addEventListener('click', () => {
        sendStreamQualityConfig(100, 30, 95, true);
      });

      function showToast(message) {
        toastBanner.textContent = message;
        toastBanner.classList.add('visible');
        if (toastTimer) clearTimeout(toastTimer);
        toastTimer = setTimeout(() => {
          toastBanner.classList.remove('visible');
        }, 3600);
      }

      function updateRemoteStatusBadge(enabled) {
        remoteTouchEnabled = Boolean(enabled);
        if (remoteTouchEnabled) {
          touchStatusBadge.className = 'badge live';
          touchStatusBadge.textContent = '🖱 Kontrol: Aktif';
        } else {
          touchStatusBadge.className = 'badge';
          touchStatusBadge.textContent = '🖱 Kontrol: İzin Gerekli';
        }
      }

      function spawnTouchRipple(normPt, colorHex) {
        touchRipples.push({
          x: normPt.x,
          y: normPt.y,
          color: colorHex || '#10B981',
          startedAt: performance.now()
        });
        ensureAnimationLoop();
      }

      function fitStageContainer() {
        const topbarHidden = mainHeader.classList.contains('hidden-topbar');
        const margin = topbarHidden ? 0 : 12;
        videoContainer.classList.toggle('edge-to-edge', topbarHidden);
        const padW = stageArea.clientWidth - margin;
        const padH = stageArea.clientHeight - margin;
        if (padW <= 0 || padH <= 0) return;

        let targetW = padW;
        let targetH = targetW / videoAspect;
        if (targetH > padH) {
          targetH = padH;
          targetW = targetH * videoAspect;
        }
        videoContainer.style.width = Math.round(targetW) + 'px';
        videoContainer.style.height = Math.round(targetH) + 'px';

        const dpr = window.devicePixelRatio || 1;
        canvas.width = Math.max(1, Math.round(targetW * dpr));
        canvas.height = Math.max(1, Math.round(targetH * dpr));
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
        renderStrokes();

        if (toolbarCustomPos && !mainToolbar.classList.contains('hidden-dock')) {
          updateToolbarOrientationAndClamp(toolbarCustomPos.centerX, toolbarCustomPos.left, toolbarCustomPos.top);
        }
      }

      function onVideoDimensionsReady() {
        if (video.videoWidth > 0 && video.videoHeight > 0) {
          if (currentBroadcastStatus !== 'PAUSED') {
            currentBroadcastStatus = 'LIVE';
          }
          const btnTopStop = document.getElementById('btnStopBroadcast');
          const btnBarStop = document.getElementById('btnToolbarStopBroadcast');
          if (btnTopStop) btnTopStop.classList.remove('standby');
          if (btnBarStop) btnBarStop.classList.remove('standby');
          videoAspect = video.videoWidth / video.videoHeight;
          resBadge.textContent = video.videoWidth + '×' + video.videoHeight;
          if (!isTabletScreenOff && currentBroadcastStatus !== 'PAUSED') {
            emptyOverlay.classList.add('hidden');
          }
          fitStageContainer();
        }
      }

      window.addEventListener('resize', fitStageContainer);
      video.addEventListener('loadedmetadata', onVideoDimensionsReady);
      video.addEventListener('loadeddata', onVideoDimensionsReady);
      video.addEventListener('playing', onVideoDimensionsReady);
      video.addEventListener('timeupdate', onVideoDimensionsReady);
      video.addEventListener('resize', onVideoDimensionsReady);

      function computeEphemeralFactor(stroke, now) {
        if (!stroke.ephemeral || !stroke.completedAt) return 1.0;
        const elapsed = now - stroke.completedAt;
        if (elapsed <= HOLD_MS) return 1.0;
        if (elapsed >= TOTAL_EPHEMERAL_MS) return 0.0;
        return Math.max(0, 1 - (elapsed - HOLD_MS) / FADE_MS);
      }

      function ensureAnimationLoop() {
        if (animLoopRunning) return;
        animLoopRunning = true;
        function step() {
          let needsMoreFrames = false;
          const now = performance.now();

          for (const [id, s] of strokes.entries()) {
            if (s.ephemeral) {
              if (s.completedAt && (now - s.completedAt) >= TOTAL_EPHEMERAL_MS) {
                strokes.delete(id);
              } else {
                needsMoreFrames = true;
              }
            }
          }

          for (let i = touchRipples.length - 1; i >= 0; i--) {
            if (now - touchRipples[i].startedAt >= 420) {
              touchRipples.splice(i, 1);
            } else {
              needsMoreFrames = true;
            }
          }

          for (let i = touchDragTrail.length - 1; i >= 0; i--) {
            if (now - (touchDragTrail[i].ts || 0) >= 240) {
              touchDragTrail.splice(i, 1);
            }
          }
          if (touchDragTrail.length > 0) needsMoreFrames = true;

          renderStrokes();
          if (needsMoreFrames) {
            requestAnimationFrame(step);
          } else {
            animLoopRunning = false;
          }
        }
        requestAnimationFrame(step);
      }

      function renderStrokes() {
        const w = videoContainer.clientWidth;
        const h = videoContainer.clientHeight;
        ctx.clearRect(0, 0, w, h);
        const minDim = Math.min(w, h);
        const now = performance.now();

        for (const stroke of strokes.values()) {
          if ((stroke.author || 'TABLET') === 'TABLET') continue;
          const pts = stroke.points;
          if (!pts || pts.length === 0) continue;

          const fadeFactor = computeEphemeralFactor(stroke, now);
          if (fadeFactor <= 0.005) continue;

          ctx.save();
          ctx.lineCap = 'round';
          ctx.lineJoin = 'round';
          ctx.strokeStyle = stroke.colorHex || '#FF3B5C';
          ctx.fillStyle = stroke.colorHex || '#FF3B5C';
          const baseWidth = Math.max(2, (stroke.normalizedWidth || 0.005) * minDim);
          const isHighlighter = stroke.tool === 'HIGHLIGHTER';

          if (isHighlighter) {
            ctx.globalAlpha = 0.36 * fadeFactor;
            ctx.lineWidth = baseWidth * 2.4;
          } else {
            ctx.globalAlpha = 1.0 * fadeFactor;
            ctx.lineWidth = baseWidth;
          }

          if (pts.length === 1) {
            const pScale = isHighlighter ? 1.0 : (pts[0].p || 1.0);
            ctx.beginPath();
            ctx.arc(pts[0].x * w, pts[0].y * h, (ctx.lineWidth * pScale) / 2, 0, Math.PI * 2);
            ctx.fill();
          } else {
            const hasPressureVariation = !isHighlighter && pts.some(pt => Math.abs((pt.p || 1.0) - 1.0) > 0.03);
            if (hasPressureVariation) {
              let prevX = pts[0].x * w;
              let prevY = pts[0].y * h;
              let prevP = pts[0].p || 1.0;
              for (let i = 1; i < pts.length; i++) {
                const curX = pts[i].x * w;
                const curY = pts[i].y * h;
                const curP = pts[i].p || 1.0;
                const midX = (i < pts.length - 1) ? ((pts[i].x + pts[i + 1].x) * 0.5) * w : curX;
                const midY = (i < pts.length - 1) ? ((pts[i].y + pts[i + 1].y) * 0.5) * h : curY;
                const segP = Math.max(0.22, Math.min(1.8, (prevP + curP) * 0.5));
                ctx.lineWidth = Math.max(1.5, baseWidth * segP);
                ctx.beginPath();
                ctx.moveTo(prevX, prevY);
                ctx.quadraticCurveTo(curX, curY, midX, midY);
                ctx.stroke();
                prevX = midX;
                prevY = midY;
                prevP = curP;
              }
            } else {
              ctx.beginPath();
              ctx.moveTo(pts[0].x * w, pts[0].y * h);
              for (let i = 1; i < pts.length - 1; i++) {
                const midX = ((pts[i].x + pts[i + 1].x) / 2) * w;
                const midY = ((pts[i].y + pts[i + 1].y) / 2) * h;
                ctx.quadraticCurveTo(pts[i].x * w, pts[i].y * h, midX, midY);
              }
              const last = pts[pts.length - 1];
              ctx.lineTo(last.x * w, last.y * h);
              ctx.stroke();
            }
          }
          ctx.restore();
        }

        if (touchDragTrail.length > 1) {
          ctx.save();
          ctx.strokeStyle = '#10B981';
          ctx.globalAlpha = 0.65;
          ctx.lineWidth = 3.5;
          ctx.lineCap = 'round';
          ctx.lineJoin = 'round';
          ctx.setLineDash([6, 6]);
          ctx.beginPath();
          ctx.moveTo(touchDragTrail[0].x * w, touchDragTrail[0].y * h);
          for (let i = 1; i < touchDragTrail.length; i++) {
            ctx.lineTo(touchDragTrail[i].x * w, touchDragTrail[i].y * h);
          }
          ctx.stroke();
          ctx.restore();
        }

        for (const r of touchRipples) {
          const progress = Math.min(1, (now - r.startedAt) / 420);
          const radius = 8 + progress * 26;
          ctx.save();
          ctx.strokeStyle = r.color;
          ctx.globalAlpha = (1 - progress) * 0.85;
          ctx.lineWidth = 2.5;
          ctx.beginPath();
          ctx.arc(r.x * w, r.y * h, radius, 0, Math.PI * 2);
          ctx.stroke();
          ctx.restore();
        }
      }

      function getNormalizedPoint(evt) {
        const rect = canvas.getBoundingClientRect();
        const x = Math.min(1, Math.max(0, (evt.clientX - rect.left) / Math.max(1, rect.width)));
        const y = Math.min(1, Math.max(0, (evt.clientY - rect.top) / Math.max(1, rect.height)));
        let p = 1.0;
        if (evt.pointerType === 'pen' && typeof evt.pressure === 'number' && evt.pressure > 0) {
          p = Math.max(0.25, Math.min(1.72, 0.28 + evt.pressure * 1.22));
        }
        return { x, y, p, px: evt.clientX - rect.left, py: evt.clientY - rect.top };
      }

      function isPenEraserButton(evt) {
        return evt.pointerType === 'pen' && ((evt.buttons & 32) !== 0 || evt.button === 5 || (evt.buttons & 2) !== 0);
      }

      function distToSegment(p, a, b) {
        const dx = b.x - a.x, dy = b.y - a.y;
        const lenSq = dx * dx + dy * dy;
        if (lenSq <= 1e-8) return Math.hypot(p.x - a.x, p.y - a.y);
        const t = Math.min(1, Math.max(0, ((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq));
        return Math.hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy));
      }

      function eraseLocalAt(pt) {
        let changed = false;
        for (const [id, s] of strokes.entries()) {
          if ((s.author || 'TABLET') !== 'BROWSER') continue;
          const pts = s.points;
          if (!pts || pts.length === 0) continue;
          const radius = Math.max(0.022, (s.normalizedWidth || 0.005) * 0.8);
          let hit = false;
          if (pts.length === 1) {
            hit = Math.hypot(pts[0].x - pt.x, pts[0].y - pt.y) <= radius;
          } else {
            for (let i = 0; i < pts.length - 1; i++) {
              if (distToSegment(pt, pts[i], pts[i + 1]) <= radius) { hit = true; break; }
            }
          }
          if (hit) {
            strokes.delete(id);
            sendJson({ type: 'stroke_erase', id });
            changed = true;
          }
        }
        if (changed) renderStrokes();
      }

      function decimatePoints(pts, maxCount) {
        if (pts.length <= maxCount) return pts;
        const result = [pts[0]];
        const step = (pts.length - 1) / (maxCount - 1);
        for (let i = 1; i < maxCount - 1; i++) {
          result.push(pts[Math.round(i * step)]);
        }
        result.push(pts[pts.length - 1]);
        return result;
      }

      canvas.addEventListener('pointerdown', (e) => {
        e.preventDefault();
        try { canvas.setPointerCapture(e.pointerId); } catch (_) {}
        const pt = getNormalizedPoint(e);

        if (currentTool === 'TOUCH') {
          if (!remoteTouchEnabled) {
            showToast('Tablette EkranCast içinden "Tarayıcıdan Dokunmatik Kontrol (Ayarları Aç)" iznini etkinleştirin.');
          }
          activeTouchPointers.set(e.pointerId, {
            startX: pt.x,
            startY: pt.y,
            anchorX: pt.x,
            anchorY: pt.y,
            curX: pt.x,
            curY: pt.y,
            px: pt.px,
            py: pt.py
          });

          if (activeTouchPointers.size >= 2) {
            // Two-finger pinch zoom gesture started
            touchPinchActive = true;
            if (touchLongPressTimer) {
              clearTimeout(touchLongPressTimer);
              touchLongPressTimer = null;
            }
            if (touchStreamStarted) {
              sendJson({ type: 'remote_touch_stream', phase: 'END', x: pt.x, y: pt.y });
              touchStreamStarted = false;
            }
            touchDragTrail = [];
            for (const pState of activeTouchPointers.values()) {
              pState.anchorX = pState.curX;
              pState.anchorY = pState.curY;
            }
            renderStrokes();
            return;
          }

          isPointerDown = true;
          touchPinchActive = false;
          touchStartPt = { x: pt.x, y: pt.y };
          touchStartPx = { x: pt.px, y: pt.py };
          touchStartTime = performance.now();
          touchLongPressFired = false;
          touchMovedBeyondSlop = false;
          touchStreamStarted = false;
          lastTouchStreamSentAt = 0;
          lastSentTouchPt = { x: pt.x, y: pt.y };
          lastCandidateTouchPt = { x: pt.x, y: pt.y };
          lastTouchDir = null;
          touchDragTrail = [{ x: pt.x, y: pt.y, ts: touchStartTime }];

          if (touchLongPressTimer) clearTimeout(touchLongPressTimer);
          touchLongPressTimer = setTimeout(() => {
            if (isPointerDown && currentTool === 'TOUCH' && !touchMovedBeyondSlop && !touchPinchActive && activeTouchPointers.size === 1) {
              touchLongPressFired = true;
              spawnTouchRipple(touchStartPt, '#00E5FF');
              sendJson({ type: 'remote_long_press', x: touchStartPt.x, y: touchStartPt.y });
            }
          }, 520);
          return;
        }

        isPointerDown = true;
        if (currentTool === 'ERASER' || isPenEraserButton(e)) {
          eraseLocalAt(pt);
          return;
        }

        const id = 'b_' + Date.now().toString(36) + '_' + Math.random().toString(36).slice(2, 7);
        activeStrokeId = id;
        const normWidth = widthSliderValue / 900;
        const stroke = {
          id,
          author: 'BROWSER',
          tool: currentTool,
          colorHex: currentColor,
          normalizedWidth: normWidth,
          ephemeral: isEphemeralMode,
          completedAt: null,
          points: [{ x: pt.x, y: pt.y, p: pt.p }]
        };
        strokes.set(id, stroke);
        renderStrokes();
        if (isEphemeralMode) ensureAnimationLoop();

        sendJson({
          type: 'stroke_start',
          id,
          author: 'BROWSER',
          tool: currentTool,
          colorHex: currentColor,
          normalizedWidth: normWidth,
          ephemeral: isEphemeralMode,
          x: pt.x,
          y: pt.y,
          p: pt.p
        });
      });

      canvas.addEventListener('pointermove', (e) => {
        if (currentTool === 'TOUCH') {
          if (!activeTouchPointers.has(e.pointerId)) return;
          const latestPt = getNormalizedPoint(e);
          const pInfo = activeTouchPointers.get(e.pointerId);
          pInfo.curX = latestPt.x;
          pInfo.curY = latestPt.y;

          // Two-finger pinch zoom in / zoom out
          if (activeTouchPointers.size >= 2) {
            touchPinchActive = true;
            const pts = Array.from(activeTouchPointers.values());
            const p1 = pts[0];
            const p2 = pts[1];
            const prevDist = Math.hypot(p2.anchorX - p1.anchorX, p2.anchorY - p1.anchorY);
            const curDist = Math.hypot(p2.curX - p1.curX, p2.curY - p1.curY);
            const now = performance.now();
            if (Math.abs(curDist - prevDist) >= 0.016 && (now - lastPinchSentAt) >= 85) {
              lastPinchSentAt = now;
              sendJson({
                type: 'remote_pinch',
                f1sx: p1.anchorX,
                f1sy: p1.anchorY,
                f1ex: p1.curX,
                f1ey: p1.curY,
                f2sx: p2.anchorX,
                f2sy: p2.anchorY,
                f2ex: p2.curX,
                f2ey: p2.curY,
                durationMs: 95
              });
              p1.anchorX = p1.curX;
              p1.anchorY = p1.curY;
              p2.anchorX = p2.curX;
              p2.anchorY = p2.curY;
            }
            return;
          }

          if (!isPointerDown || touchPinchActive) return;

          const coalesced = e.getCoalescedEvents ? e.getCoalescedEvents() : [e];
          for (const ev of coalesced) {
            const pt = getNormalizedPoint(ev);
            if (touchStartPx && Math.hypot(pt.px - touchStartPx.x, pt.py - touchStartPx.y) >= 6) {
              touchMovedBeyondSlop = true;
              if (touchLongPressTimer) {
                clearTimeout(touchLongPressTimer);
                touchLongPressTimer = null;
              }
            }

            if (touchMovedBeyondSlop && !touchLongPressFired && touchStartPt) {
              const now = performance.now();
              if (!touchStreamStarted) {
                touchStreamStarted = true;
                lastTouchStreamSentAt = now;
                lastSentTouchPt = { x: pt.x, y: pt.y };
                lastCandidateTouchPt = { x: pt.x, y: pt.y };
                const dx0 = pt.x - touchStartPt.x;
                const dy0 = pt.y - touchStartPt.y;
                const len0 = Math.hypot(dx0, dy0);
                lastTouchDir = len0 > 1e-4 ? { x: dx0 / len0, y: dy0 / len0 } : null;
                sendJson({
                  type: 'remote_touch_stream',
                  phase: 'START',
                  startX: touchStartPt.x,
                  startY: touchStartPt.y,
                  x: pt.x,
                  y: pt.y
                });
                touchDragTrail.push({ x: pt.x, y: pt.y, ts: now });
                ensureAnimationLoop();
              } else {
                const refPt = lastCandidateTouchPt || lastSentTouchPt || touchStartPt;
                const segDx = pt.x - refPt.x;
                const segDy = pt.y - refPt.y;
                const segLen = Math.hypot(segDx, segDy);

                // Detect sharp direction change (e.g. bottom corner of a checkmark ✓)
                let sharpTurn = false;
                if (segLen >= 0.0012 && lastTouchDir) {
                  const nx = segDx / segLen;
                  const ny = segDy / segLen;
                  const dot = lastTouchDir.x * nx + lastTouchDir.y * ny;
                  if (dot < 0.85) {
                    sharpTurn = true;
                  }
                }

                if (sharpTurn && lastCandidateTouchPt && lastSentTouchPt) {
                  const cDist = Math.hypot(
                    lastCandidateTouchPt.x - lastSentTouchPt.x,
                    lastCandidateTouchPt.y - lastSentTouchPt.y
                  );
                  if (cDist >= 0.001) {
                    sendJson({
                      type: 'remote_touch_stream',
                      phase: 'MOVE',
                      x: lastCandidateTouchPt.x,
                      y: lastCandidateTouchPt.y
                    });
                    lastSentTouchPt = { x: lastCandidateTouchPt.x, y: lastCandidateTouchPt.y };
                  }
                }

                const distFromSent = lastSentTouchPt
                  ? Math.hypot(pt.x - lastSentTouchPt.x, pt.y - lastSentTouchPt.y)
                  : 1.0;

                if (distFromSent >= 0.0015 && (sharpTurn || (now - lastTouchStreamSentAt) >= 14)) {
                  const totalDx = pt.x - (lastSentTouchPt ? lastSentTouchPt.x : touchStartPt.x);
                  const totalDy = pt.y - (lastSentTouchPt ? lastSentTouchPt.y : touchStartPt.y);
                  const totalLen = Math.hypot(totalDx, totalDy);
                  if (totalLen > 1e-4) {
                    lastTouchDir = { x: totalDx / totalLen, y: totalDy / totalLen };
                  }
                  lastTouchStreamSentAt = now;
                  lastSentTouchPt = { x: pt.x, y: pt.y };
                  sendJson({
                    type: 'remote_touch_stream',
                    phase: 'MOVE',
                    x: pt.x,
                    y: pt.y
                  });
                  touchDragTrail.push({ x: pt.x, y: pt.y, ts: now });
                  if (touchDragTrail.length > 24) touchDragTrail.shift();
                  ensureAnimationLoop();
                }
                lastCandidateTouchPt = { x: pt.x, y: pt.y };
              }
            }
          }
          return;
        }

        if (!isPointerDown) return;

        const forceEraser = isPenEraserButton(e);
        const events = e.getCoalescedEvents ? e.getCoalescedEvents() : [e];
        for (const ev of events) {
          const pt = getNormalizedPoint(ev);
          if (currentTool === 'ERASER' || forceEraser) {
            if (activeStrokeId) {
              sendJson({ type: 'stroke_end', id: activeStrokeId });
              activeStrokeId = null;
            }
            eraseLocalAt(pt);
          } else if (activeStrokeId && strokes.has(activeStrokeId)) {
            const s = strokes.get(activeStrokeId);
            const last = s.points[s.points.length - 1];
            if (!last || Math.hypot(pt.x - last.x, pt.y - last.y) >= 0.0007) {
              s.points.push({ x: pt.x, y: pt.y, p: pt.p });
              sendJson({ type: 'stroke_point', id: activeStrokeId, x: pt.x, y: pt.y, p: pt.p });
            }
          }
        }
        if (currentTool !== 'ERASER' && !forceEraser) renderStrokes();
      });

      function endPointer(e) {
        if (currentTool === 'TOUCH') {
          if (e && activeTouchPointers.has(e.pointerId)) {
            activeTouchPointers.delete(e.pointerId);
          } else if (!e) {
            activeTouchPointers.clear();
          }

          if (touchLongPressTimer) {
            clearTimeout(touchLongPressTimer);
            touchLongPressTimer = null;
          }

          if (touchPinchActive) {
            if (activeTouchPointers.size === 0) {
              touchPinchActive = false;
              isPointerDown = false;
              touchStartPt = null;
              touchDragTrail = [];
              renderStrokes();
            }
            return;
          }

          if (!isPointerDown) return;
          isPointerDown = false;

          const endPt = e ? getNormalizedPoint(e) : (lastCandidateTouchPt || touchStartPt);
          touchDragTrail = [];
          renderStrokes();

          if (touchStreamStarted) {
            const finalPt = endPt || lastCandidateTouchPt || touchStartPt || { x: 0.5, y: 0.5 };
            sendJson({
              type: 'remote_touch_stream',
              phase: 'END',
              x: finalPt.x,
              y: finalPt.y
            });
            touchStreamStarted = false;
          } else if (!touchLongPressFired && touchStartPt) {
            spawnTouchRipple(touchStartPt, '#10B981');
            sendJson({ type: 'remote_tap', x: touchStartPt.x, y: touchStartPt.y });
          }

          touchStartPt = null;
          lastSentTouchPt = null;
          lastCandidateTouchPt = null;
          lastTouchDir = null;
          return;
        }

        if (!isPointerDown) return;
        isPointerDown = false;

        if (activeStrokeId) {
          const s = strokes.get(activeStrokeId);
          if (s && s.ephemeral) {
            s.completedAt = performance.now();
            ensureAnimationLoop();
          }
          sendJson({ type: 'stroke_end', id: activeStrokeId });
          activeStrokeId = null;
        }
      }
      canvas.addEventListener('pointerup', endPointer);
      canvas.addEventListener('pointercancel', endPointer);
      canvas.addEventListener('lostpointercapture', endPointer);
      window.addEventListener('pointerup', endPointer);
      window.addEventListener('pointercancel', endPointer);
      window.addEventListener('blur', () => endPointer(null));

      canvas.addEventListener('wheel', (e) => {
        if (currentTool !== 'TOUCH') return;
        e.preventDefault();
        const now = performance.now();
        if (now - lastWheelDispatchAt < 120) return;
        lastWheelDispatchAt = now;

        const pt = getNormalizedPoint(e);
        if (e.ctrlKey || e.metaKey) {
          // Trackpad pinch or Ctrl+Wheel zoom in/out
          const zoomOut = e.deltaY > 0;
          const startSpan = zoomOut ? 0.16 : 0.05;
          const endSpan = zoomOut ? 0.05 : 0.16;
          const cx = Math.min(0.82, Math.max(0.18, pt.x));
          const cy = Math.min(0.82, Math.max(0.18, pt.y));
          sendJson({
            type: 'remote_pinch',
            f1sx: cx - startSpan,
            f1sy: cy - startSpan * 0.6,
            f1ex: cx - endSpan,
            f1ey: cy - endSpan * 0.6,
            f2sx: cx + startSpan,
            f2sy: cy + startSpan * 0.6,
            f2ex: cx + endSpan,
            f2ey: cy + endSpan * 0.6,
            durationMs: 110
          });
          return;
        }

        const deltaNorm = Math.sign(e.deltaY) * 0.22;
        const startY = Math.min(0.88, Math.max(0.12, pt.y));
        const endY = Math.min(0.94, Math.max(0.06, startY - deltaNorm));
        if (Math.abs(endY - startY) < 0.03) return;

        sendJson({
          type: 'remote_swipe',
          durationMs: 140,
          points: [
            { x: pt.x, y: startY },
            { x: pt.x, y: endY }
          ]
        });
      }, { passive: false });

      function selectToolMode(toolName) {
        currentTool = toolName;
        document.querySelectorAll('[data-tool]').forEach(b => {
          b.classList.remove('active');
          b.classList.remove('touch-active');
        });
        const btn = document.querySelector('[data-tool="' + toolName + '"]');
        if (btn) {
          btn.classList.add(toolName === 'TOUCH' ? 'touch-active' : 'active');
        }
        if (toolName === 'TOUCH') {
          canvas.classList.add('touch-mode');
          if (!remoteTouchEnabled) {
            showToast('Uzaktan dokunma için tablette EkranCast içinden Erişilebilirlik iznini açın.');
          }
        } else {
          canvas.classList.remove('touch-mode');
        }
      }

      document.querySelectorAll('[data-tool]').forEach(btn => {
        btn.addEventListener('click', () => selectToolMode(btn.dataset.tool));
      });

      document.getElementById('btnNavBack').addEventListener('click', () => {
        sendJson({ type: 'remote_nav', action: 'BACK' });
      });
      document.getElementById('btnNavHome').addEventListener('click', () => {
        sendJson({ type: 'remote_nav', action: 'HOME' });
      });
      document.getElementById('btnNavRecents').addEventListener('click', () => {
        sendJson({ type: 'remote_nav', action: 'RECENTS' });
      });

      btnEphemeral.addEventListener('click', () => {
        isEphemeralMode = !isEphemeralMode;
        if (isEphemeralMode) {
          btnEphemeral.classList.add('ephemeral-active');
          btnEphemeral.textContent = '⏱ Geçici (3sn)';
        } else {
          btnEphemeral.classList.remove('ephemeral-active');
          btnEphemeral.textContent = '📌 Kalıcı';
        }
      });

      document.querySelectorAll('.swatch').forEach(sw => {
        sw.addEventListener('click', () => {
          currentColor = sw.dataset.color;
          document.getElementById('customColor').value = currentColor;
          document.querySelectorAll('.swatch').forEach(s => s.classList.remove('active'));
          sw.classList.add('active');
          if (currentTool === 'ERASER' || currentTool === 'TOUCH') {
            selectToolMode('PEN');
          }
        });
      });

      document.getElementById('customColor').addEventListener('input', (e) => {
        currentColor = e.target.value;
        document.querySelectorAll('.swatch').forEach(s => s.classList.remove('active'));
        if (currentTool === 'ERASER' || currentTool === 'TOUCH') {
          selectToolMode('PEN');
        }
      });

      document.getElementById('strokeScale').addEventListener('input', (e) => {
        widthSliderValue = Number(e.target.value);
      });

      document.getElementById('btnUndo').addEventListener('click', () => {
        sendJson({ type: 'stroke_undo' });
      });

      document.getElementById('btnClear').addEventListener('click', () => {
        strokes.clear();
        renderStrokes();
        sendJson({ type: 'canvas_clear' });
      });

      function triggerRemoteStopBroadcast() {
        applyAudioStreamUi(false);
        sendJson({ type: 'stop_broadcast' });
        applyBroadcastStatusUi('READY');
        showToast('Ekran yayını durduruldu.');
      }

      document.getElementById('btnStopBroadcast').addEventListener('click', triggerRemoteStopBroadcast);
      document.getElementById('btnToolbarStopBroadcast').addEventListener('click', triggerRemoteStopBroadcast);

      const btnAudioToggle = document.getElementById('btnAudioToggle');
      const btnToolbarAudioToggle = document.getElementById('btnToolbarAudioToggle');
      let isAudioStreamEnabled = false;
      let audioCtx = null;
      let nextAudioPlayTime = 0;
      let autoplayNoticeShown = false;

      function ensureAudioContext() {
        const AudioContextClass = window.AudioContext || window.webkitAudioContext;
        if (!AudioContextClass) return null;
        if (!audioCtx) {
          try {
            audioCtx = new AudioContextClass({ sampleRate: 24000 });
          } catch (_) {
            audioCtx = new AudioContextClass();
          }
        }
        if (audioCtx && audioCtx.state === 'suspended') {
          audioCtx.resume().catch(() => {});
        }
        return audioCtx;
      }

      window.addEventListener('pointerdown', () => {
        if (audioCtx && audioCtx.state === 'suspended') {
          audioCtx.resume().catch(() => {});
        }
      }, { passive: true });

      function applyAudioStreamUi(enabled) {
        isAudioStreamEnabled = Boolean(enabled);
        if (!isAudioStreamEnabled) {
          nextAudioPlayTime = 0;
        }
        if (btnAudioToggle) {
          btnAudioToggle.classList.toggle('touch-active', isAudioStreamEnabled);
          btnAudioToggle.textContent = isAudioStreamEnabled ? '🔊 Tablet Sesi: Açık' : '🔇 Tablet Sesi: Kapalı';
        }
        if (btnToolbarAudioToggle) {
          btnToolbarAudioToggle.classList.toggle('touch-active', isAudioStreamEnabled);
          btnToolbarAudioToggle.textContent = isAudioStreamEnabled ? '🔊 Ses Açık' : '🔇 Ses';
        }
      }

      function toggleRemoteAudioStream() {
        ensureAudioContext();
        const desired = !isAudioStreamEnabled;
        applyAudioStreamUi(desired);
        sendJson({ type: 'set_audio_stream', enabled: desired });
        if (desired) {
          showToast('🔊 Tablet video sesi tahtaya aktarılıyor (Tablet sessize alındı)');
        } else {
          showToast('🔇 Tablet sesi aktarımı kapatıldı');
        }
      }

      if (btnAudioToggle) btnAudioToggle.addEventListener('click', toggleRemoteAudioStream);
      if (btnToolbarAudioToggle) btnToolbarAudioToggle.addEventListener('click', toggleRemoteAudioStream);

      function playIncomingPcmBase64(base64Pcm, sampleRate) {
        if (!isAudioStreamEnabled || !base64Pcm) return;
        const ctxAudio = ensureAudioContext();
        if (!ctxAudio) return;
        if (ctxAudio.state === 'suspended') {
          ctxAudio.resume().catch(() => {});
          if (!autoplayNoticeShown) {
            autoplayNoticeShown = true;
            showToast('🔊 Tablet sesi aktif — sesi duymak için tahta ekranına bir kez dokunun.');
          }
          return;
        }
        try {
          const bin = atob(base64Pcm);
          const byteLen = bin.length;
          const sampleCount = byteLen >> 1;
          if (sampleCount <= 0) return;
          const sr = Number(sampleRate) || 24000;
          const audioBuffer = ctxAudio.createBuffer(1, sampleCount, sr);
          const channel = audioBuffer.getChannelData(0);
          for (let i = 0; i < sampleCount; i++) {
            const lo = bin.charCodeAt(i * 2);
            const hi = bin.charCodeAt(i * 2 + 1);
            let val = (hi << 8) | lo;
            if (val >= 0x8000) val -= 0x10000;
            channel[i] = val / 32768.0;
          }
          const source = ctxAudio.createBufferSource();
          source.buffer = audioBuffer;
          source.connect(ctxAudio.destination);
          const now = ctxAudio.currentTime;
          if (nextAudioPlayTime < now + 0.008) {
            nextAudioPlayTime = now + 0.045;
          } else if (nextAudioPlayTime > now + 0.28) {
            nextAudioPlayTime = now + 0.055;
          }
          source.start(nextAudioPlayTime);
          nextAudioPlayTime += audioBuffer.duration;
        } catch (_) {}
      }

      fullscreenBtn.addEventListener('click', () => {
        if (!document.fullscreenElement) {
          document.documentElement.requestFullscreen().catch(() => {});
        } else {
          document.exitFullscreen().catch(() => {});
        }
      });

      document.addEventListener('fullscreenchange', () => {
        if (document.fullscreenElement) {
          fullscreenBtn.textContent = '⛶ Normal Ekran';
          fullscreenBtn.classList.add('active');
        } else {
          fullscreenBtn.textContent = '⛶ Tam Ekran';
          fullscreenBtn.classList.remove('active');
        }
        setTimeout(fitStageContainer, 60);
      });

      window.addEventListener('keydown', (e) => {
        if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'z') {
          e.preventDefault();
          sendJson({ type: 'stroke_undo' });
        }
      });

      function sendJson(payload) {
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(JSON.stringify(payload));
        }
      }

      let remoteDescSet = false;
      let pendingRemoteIceCandidates = [];
      let currentBroadcastStatus = 'READY';
      let isTabletScreenOff = false;
      let lastWebRtcRequestAt = 0;
      let liveWatchdogTimer = null;

      function requestWebRtcStream(force) {
        if (isTabletScreenOff || currentBroadcastStatus === 'PAUSED') {
          return;
        }
        const now = performance.now();
        if (!force && (now - lastWebRtcRequestAt) < 1800) {
          return;
        }
        lastWebRtcRequestAt = now;
        sendJson({ type: 'webrtc_ready' });
      }

      function setupPeerConnection() {
        if (pc) {
          try { pc.close(); } catch (_) {}
        }
        remoteDescSet = false;
        pendingRemoteIceCandidates = [];
        pc = new RTCPeerConnection({ iceServers: [] });

        pc.ontrack = (event) => {
          if (event.receiver) {
            if ('playoutDelayHint' in event.receiver) event.receiver.playoutDelayHint = 0;
            if ('jitterBufferTarget' in event.receiver) event.receiver.jitterBufferTarget = 0;
          }
          if (event.streams && event.streams[0]) {
            video.srcObject = event.streams[0];
          } else {
            const ms = new MediaStream([event.track]);
            video.srcObject = ms;
          }
          if (event.track) {
            event.track.onunmute = () => {
              video.play().catch(() => {});
              onVideoDimensionsReady();
            };
          }
          video.play().catch(() => {});
          onVideoDimensionsReady();
        };

        pc.onicecandidate = (event) => {
          if (event.candidate) {
            sendJson({
              type: 'webrtc_ice',
              sdpMid: event.candidate.sdpMid || '0',
              sdpMLineIndex: event.candidate.sdpMLineIndex || 0,
              candidate: event.candidate.candidate
            });
          }
        };

        pc.onconnectionstatechange = () => {
          if (!pc) return;
          if (pc.connectionState === 'connected') {
            connBadge.className = 'badge live';
            connText.textContent = 'CANLI • WebRTC P2P';
            video.play().catch(() => {});
            onVideoDimensionsReady();
          } else if (pc.connectionState === 'failed') {
            if (currentBroadcastStatus === 'LIVE' && !isTabletScreenOff) {
              connBadge.className = 'badge connecting';
              connText.textContent = 'Yeniden Bağlanıyor...';
              requestWebRtcStream(false);
            }
          }
        };
      }

      async function handleSignalingMessage(msg) {
        switch (msg.type) {
          case 'webrtc_offer': {
            lastWebRtcRequestAt = performance.now();
            setupPeerConnection();
            await pc.setRemoteDescription(new RTCSessionDescription({ type: 'offer', sdp: msg.sdp }));
            remoteDescSet = true;
            while (pendingRemoteIceCandidates.length > 0) {
              const cand = pendingRemoteIceCandidates.shift();
              try {
                await pc.addIceCandidate(new RTCIceCandidate(cand));
              } catch (_) {}
            }
            const answer = await pc.createAnswer();
            await pc.setLocalDescription(answer);
            sendJson({ type: 'webrtc_answer', sdp: answer.sdp });
            break;
          }
          case 'webrtc_ice': {
            if (msg.candidate) {
              const candInit = {
                sdpMid: msg.sdpMid || '0',
                sdpMLineIndex: msg.sdpMLineIndex || 0,
                candidate: msg.candidate
              };
              if (pc && remoteDescSet) {
                try {
                  await pc.addIceCandidate(new RTCIceCandidate(candInit));
                } catch (_) {}
              } else {
                pendingRemoteIceCandidates.push(candInit);
              }
            }
            break;
          }
          case 'pong': {
            const rtt = Math.max(1, Date.now() - Number(msg.ts || Date.now()));
            lastRttMs = rtt;
            rttBadge.textContent = rtt + ' ms';
            break;
          }
          case 'remote_status': {
            updateRemoteStatusBadge(msg.enabled);
            if (!msg.enabled && currentTool === 'TOUCH') {
              showToast('Tablette EkranCast içinden Erişilebilirlik izni etkinleştirildiğinde dokunmatik kontrol çalışır.');
            }
            break;
          }
          case 'stream_config': {
            if (performance.now() - lastLocalQualityEditAt > 350) {
              updateQualityUiLabels(
                msg.resolutionScale || 75,
                msg.fps || 30,
                msg.quality || 75
              );
            }
            break;
          }
          case 'broadcast_status': {
            applyBroadcastStatusUi(msg.status || 'READY');
            break;
          }
          case 'tablet_screen': {
            isTabletScreenOff = (msg.on === false);
            applyBroadcastStatusUi(currentBroadcastStatus);
            break;
          }
          case 'canvas_snapshot': {
            strokes.clear();
            let anyEphemeral = false;
            if (Array.isArray(msg.strokes)) {
              const now = performance.now();
              for (const s of msg.strokes) {
                s.author = s.author || 'TABLET';
                if (s.ephemeral) {
                  s.completedAt = now;
                  anyEphemeral = true;
                }
                strokes.set(s.id, s);
              }
            }
            renderStrokes();
            if (anyEphemeral) ensureAnimationLoop();
            break;
          }
          case 'stroke_start': {
            strokes.set(msg.id, {
              id: msg.id,
              author: msg.author || 'TABLET',
              tool: msg.tool || 'PEN',
              colorHex: msg.colorHex || '#FF3B5C',
              normalizedWidth: msg.normalizedWidth || 0.005,
              ephemeral: Boolean(msg.ephemeral),
              completedAt: null,
              points: [{ x: msg.x, y: ptY(msg), p: typeof msg.p === 'number' ? msg.p : 1.0 }]
            });
            renderStrokes();
            if (msg.ephemeral) ensureAnimationLoop();
            break;
          }
          case 'stroke_point': {
            const s = strokes.get(msg.id);
            if (s) {
              s.points.push({ x: msg.x, y: msg.y, p: typeof msg.p === 'number' ? msg.p : 1.0 });
              renderStrokes();
            }
            break;
          }
          case 'stroke_end': {
            const s = strokes.get(msg.id);
            if (s && s.ephemeral) {
              s.completedAt = performance.now();
              ensureAnimationLoop();
            }
            break;
          }
          case 'stroke_erase': {
            if (strokes.delete(msg.id)) {
              renderStrokes();
            }
            break;
          }
          case 'canvas_clear': {
            strokes.clear();
            renderStrokes();
            break;
          }
          case 'audio_state': {
            applyAudioStreamUi(msg.enabled);
            if (!msg.enabled && msg.reason === 'permission_required') {
              showToast('Ses aktarımı için tablette EkranCast içinden "Video Sesini Tahtaya Aktar" düğmesine bir kez dokunarak ses iznini onaylayın.');
            } else if (!msg.enabled && msg.reason === 'unsupported') {
              showToast('Bu cihazın Android sürümü cihaz içi ses yakalamayı desteklemiyor.');
            }
            break;
          }
          case 'audio_frame': {
            playIncomingPcmBase64(msg.pcm, msg.sr);
            break;
          }
        }
      }

      function ptY(msg) { return typeof msg.y === 'number' ? msg.y : 0; }

      function applyBroadcastStatusUi(status) {
        currentBroadcastStatus = status;
        const spinner = document.getElementById('overlaySpinner');
        const badge = document.getElementById('standbySuccessBadge');
        const title = document.getElementById('overlayTitle');
        const subtitle = document.getElementById('overlaySubtitle');
        const hint = document.getElementById('overlayHintBox');
        const btnTopStop = document.getElementById('btnStopBroadcast');
        const btnBarStop = document.getElementById('btnToolbarStopBroadcast');
        const isBroadcastActive = (status === 'LIVE' || status === 'STARTING' || status === 'PAUSED');
        if (btnTopStop) btnTopStop.classList.toggle('standby', !isBroadcastActive);
        if (btnBarStop) btnBarStop.classList.toggle('standby', !isBroadcastActive);

        if (liveWatchdogTimer) {
          clearInterval(liveWatchdogTimer);
          liveWatchdogTimer = null;
        }

        if (status === 'PAUSED') {
          applyAudioStreamUi(false);
          connBadge.className = 'badge live';
          connText.textContent = '⏸ TABLET KİLİTLİ • Yayın Duraklatıldı';
          emptyOverlay.classList.remove('hidden');
          spinner.style.display = 'none';
          badge.classList.add('visible');
          title.textContent = 'Tablet kilitlendi. Yayını sürdürmek için tabletin kilidini açın.';
          subtitle.textContent = 'Tahta ile bağlantı açık tutuluyor. Tabletin kilidi açılıp "Yayını Sürdür" onaylandığında yayın kaldığı yerden devam eder.';
          hint.classList.remove('visible');
          return;
        }

        if (isTabletScreenOff) {
          connBadge.className = 'badge live';
          connText.textContent = '🌙 EKRAN KAPALI • Bağlantı Aktif';
          emptyOverlay.classList.remove('hidden');
          spinner.style.display = 'none';
          badge.classList.add('visible');
          title.textContent = 'Tabletin ekranı kapalı. Açınca yayın kaldığı yerden devam eder.';
          subtitle.textContent = 'Tahta ile bağlantı açık tutuluyor. Tablet ekranı açıldığında görüntü otomatik olarak devam edecektir.';
          hint.classList.remove('visible');
          return;
        }

        if (status === 'LIVE') {
          connBadge.className = 'badge live';
          connText.textContent = 'CANLI • Ekran Yayını Aktif';
          if (video.videoWidth > 0 && video.srcObject) {
            emptyOverlay.classList.add('hidden');
          } else {
            emptyOverlay.classList.remove('hidden');
            spinner.style.display = 'block';
            badge.classList.add('visible');
            title.textContent = 'Ekran Yayını Bağlanıyor...';
            subtitle.textContent = 'Tablet ekran akışı başlatıldı, görüntü aktarılıyor...';
            hint.classList.remove('visible');
            requestWebRtcStream(false);
          }
          liveWatchdogTimer = setInterval(() => {
            if (currentBroadcastStatus === 'LIVE' && !isTabletScreenOff && (!video.srcObject || video.videoWidth === 0)) {
              requestWebRtcStream(false);
            }
          }, 3200);
        } else if (status === 'STARTING') {
          connBadge.className = 'badge live';
          connText.textContent = '✓ TABLETE BAĞLANDI • Yayın Başlatılıyor';
          emptyOverlay.classList.remove('hidden');
          spinner.style.display = 'block';
          badge.classList.add('visible');
          title.textContent = 'Tablet Ekran Yayını Başlatılıyor...';
          subtitle.textContent = 'Tablette ekran paylaşım izni onaylanıyor...';
          hint.classList.remove('visible');
        } else {
          // READY (Standby: connected to tablet app, waiting for user to press Start Broadcast)
          applyAudioStreamUi(false);
          if (pc) {
            try { pc.close(); } catch (_) {}
            pc = null;
          }
          remoteDescSet = false;
          pendingRemoteIceCandidates = [];
          if (video.srcObject) {
            video.srcObject = null;
          }
          resBadge.textContent = 'WebRTC LAN';
          connBadge.className = 'badge live';
          connText.textContent = '✓ TABLETE BAĞLANDI • Yayın Bekleniyor';
          emptyOverlay.classList.remove('hidden');
          spinner.style.display = 'none';
          badge.classList.add('visible');
          title.textContent = 'Tablete Başarıyla Bağlanıldı!';
          subtitle.textContent = 'Henüz ekran yayını başlatılmadı. Tablet ekranını buraya yansıtmak için tabletteki EkranCast uygulamasından "Yayını Başlat" butonuna dokunun.';
          hint.classList.add('visible');
        }
      }

      let hasDisconnectedOnce = false;

      function connectWebSocket() {
        const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
        ws = new WebSocket(window.EKRANCAST_WS_URL || (proto + '//' + location.host + '/ws'));

        ws.onopen = () => {
          if (hasDisconnectedOnce) {
            hasDisconnectedOnce = false;
            location.reload();
            return;
          }
          if (pingTimer) clearInterval(pingTimer);
          pingTimer = setInterval(() => {
            sendJson({ type: 'ping', ts: Date.now(), rtt: lastRttMs });
          }, 1500);
        };

        ws.onmessage = (evt) => {
          try {
            const msg = JSON.parse(evt.data);
            handleSignalingMessage(msg);
          } catch (_) {}
        };

        ws.onclose = () => {
          hasDisconnectedOnce = true;
          if (liveWatchdogTimer) {
            clearInterval(liveWatchdogTimer);
            liveWatchdogTimer = null;
          }
          connBadge.className = 'badge connecting';
          connText.textContent = 'Bağlantı Bekleniyor...';
          emptyOverlay.classList.remove('hidden');
          const spinner = document.getElementById('overlaySpinner');
          const badge = document.getElementById('standbySuccessBadge');
          const title = document.getElementById('overlayTitle');
          const subtitle = document.getElementById('overlaySubtitle');
          const hint = document.getElementById('overlayHintBox');
          if (spinner) spinner.style.display = 'block';
          if (badge) badge.classList.remove('visible');
          if (title) title.textContent = 'Tablete Yeniden Bağlanılıyor...';
          if (subtitle) subtitle.textContent = 'Tablette EkranCast uygulamasının açık olduğundan emin olun.';
          if (hint) hint.classList.remove('visible');
          if (pingTimer) clearInterval(pingTimer);
          setTimeout(connectWebSocket, 1500);
        };
      }

      fitStageContainer();
      connectWebSocket();
    })();
  </script>
</body>
</html>
  """.trimIndent()
}
