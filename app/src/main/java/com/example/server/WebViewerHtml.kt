package com.example.server

object WebViewerHtml {

  private fun res(name: String): String =
    WebViewerHtml::class.java.getResourceAsStream("/ekrancast/" + name)
      ?.bufferedReader(Charsets.UTF_8)
      ?.use { it.readText() }
      ?: error("EkranCast kaynak dosyasi bulunamadi: " + name)

  /** Kalem motoru (ink.js), arac cubugu ve stilleri src/main/resources/ekrancast altindadir. */
  private val cachedHtml: String by lazy {
    template()
      .replace("/*__INK_CSS__*/", res("ink.css"))
      .replace("<!--__INK_TOOLBAR__-->", res("ink_toolbar.html"))
      .replace("<!--__INK_POPOVERS__-->", res("ink_popovers.html"))
      .replace("/*__INK_JS__*/", res("ink.js"))
  }

  fun buildHtml(): String = cachedHtml

  private fun template(): String = """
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
    /* Baglanti bilgileri ve ayarlar: tablet goruntusunun sagindaki bosluga dikey panel olarak yerlesir. */
    header {
      position: fixed; right: 8px; top: 50%; transform: translateY(-50%);
      width: 132px; max-height: calc(100vh - 16px);
      padding: 10px 8px; border-radius: 14px;
      display: flex; flex-direction: column; align-items: stretch; gap: 8px;
      background: var(--surface);
      border: 1px solid var(--border);
      box-shadow: 0 12px 32px rgba(0, 0, 0, 0.55);
      backdrop-filter: blur(14px);
      z-index: 20;
      overflow-y: auto; overflow-x: hidden;
      scrollbar-width: none;
    }
    header::-webkit-scrollbar { display: none; }
    header.hidden-topbar {
      display: none !important;
    }
    /* Tam ekran: menuden ayri, sag ustte yari saydam tek simge. */
    #fullscreenBtn {
      position: fixed; top: 8px; right: 8px;
      width: 40px; height: 40px; padding: 0; border-radius: 10px;
      display: inline-flex; align-items: center; justify-content: center;
      background: rgba(19, 26, 38, 0.55);
      border: 1px solid rgba(148, 163, 184, 0.35);
      color: var(--text);
      font-size: 20px; line-height: 1;
      cursor: pointer;
      z-index: 33;
      opacity: 0.45;
      transition: opacity 0.18s ease, background 0.18s ease;
    }
    #fullscreenBtn:hover, #fullscreenBtn:active, #fullscreenBtn.active:hover {
      opacity: 1;
      background: rgba(0, 229, 255, 0.18);
    }
    #topbarRestoreBtn {
      position: fixed; bottom: 8px; right: 8px;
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
      display: flex; align-items: center; justify-content: center; gap: 7px;
      font-weight: 700; font-size: 13px; letter-spacing: -0.02em;
    }
    .brand-icon {
      width: 26px; height: 26px; border-radius: 7px;
      background: linear-gradient(135deg, rgba(0,229,255,0.22), rgba(255,59,92,0.22));
      border: 1px solid var(--primary);
      display: grid; place-items: center; color: var(--primary);
      font-size: 13px;
    }
    .telemetry {
      display: flex; flex-direction: column; align-items: stretch; gap: 6px; font-size: 11px;
      font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    }
    .telemetry .badge {
      justify-content: center; text-align: center;
      white-space: normal; line-height: 1.25;
    }
    .telemetry button.tool-btn {
      width: 100%; height: auto; min-height: 32px; padding: 5px 6px;
      justify-content: center; text-align: center;
      white-space: normal; line-height: 1.2;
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
      position: fixed; top: 12px; right: 152px;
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

    #perfPanel {
      position: fixed; top: 12px; left: 50%; transform: translateX(-50%);
      width: min(560px, calc(100vw - 24px)); max-height: calc(100vh - 24px); overflow-y: auto;
      padding: 14px 18px; border-radius: 16px;
      background: rgba(19, 26, 38, 0.97); border: 1px solid var(--border);
      box-shadow: 0 18px 46px rgba(0, 0, 0, 0.65);
      z-index: 45; display: none; flex-direction: column; gap: 10px;
      color: var(--text); font-size: 15px;
    }
    #perfPanel.open { display: flex; }
    #perfPanel.running { width: auto; padding: 8px 16px; }
    #perfPanel .pf-title { font-weight: 700; font-size: 17px; }
    #perfPanel .pf-text { color: var(--muted); line-height: 1.45; }
    #perfPanel .pf-count { font-weight: 700; font-size: 20px; color: var(--primary); text-align: center; }
    #perfPanel table { border-collapse: collapse; width: 100%; }
    #perfPanel td { padding: 5px 6px; border-top: 1px solid var(--border); vertical-align: top; }
    #perfPanel td:first-child { color: var(--muted); white-space: nowrap; }
    #perfPanel td:last-child { font-family: monospace; font-size: 14px; }
    #perfPanel .pf-bad { color: #F87171; font-weight: 700; }
    #perfPanel .pf-ok { color: #34D399; font-weight: 700; }
    #perfPanel .pf-btns { display: flex; gap: 8px; justify-content: flex-end; }
    #perfPanel button {
      padding: 9px 16px; border-radius: 10px; border: 1px solid var(--border);
      background: rgba(28, 38, 56, 0.9); color: var(--text); font-size: 15px; font-weight: 600; cursor: pointer;
    }
    #perfPanel button.pf-primary { background: var(--primary); border-color: var(--primary); color: #00141A; }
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
    /* Varsayilan: tablet goruntusunun solundaki bosluga dikey yerlesir; surukleyince serbest kalir. */
    .toolbar.docked-left {
      left: 8px; top: 50%; bottom: auto; transform: translateY(-50%);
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
/*__INK_CSS__*/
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
        <button class="tool-btn" id="btnAudioToggle" title="Tablet Video/Medya Sesini Tahtaya Aktar">🔇 Ses: Kapalı</button>
        <button class="tool-btn stop-live-btn" id="btnStopBroadcast" title="Tablet Ekran Yayınını Durdur">⏹ Yayını Durdur</button>
        <button class="tool-btn" id="btnStreamQuality" title="Görüntü Aktarım & Hız Ayarları">⚙ Görüntü</button>
        <button class="tool-btn nav-btn" id="btnHideTopbar" title="Paneli Gizle (Sadece Tablet Ekranı Görünsün)">▸ Paneli Gizle</button>
      </div>
    </header>

    <button id="fullscreenBtn" title="Tam Ekran" aria-label="Tam Ekran">⛶</button>
    <button id="topbarRestoreBtn" title="Paneli Göster">◂ Menü</button>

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

    <div id="perfPanel" role="dialog" aria-label="Performans ölçümü"></div>

    <div id="toastBanner"></div>

    <div id="stageArea">
      <div id="videoContainer" style="width: 960px; height: 600px;">
        <video id="remoteVideo" autoplay playsinline muted></video>
        <canvas id="freezeCanvas"></canvas>
        <div id="boardBg"></div>
        <canvas id="inkBase"></canvas>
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

    <div class="toolbar vertical docked-left" id="mainToolbar">
      <div class="drag-handle" id="toolbarDragHandle" title="Paneli Taşı (Sağa/Sola Taşıyınca Dikey Olur)">⠿</div>

<!--__INK_TOOLBAR__-->
    </div>
  </div>

<!--__INK_POPOVERS__-->
  <script>
/*__INK_JS__*/
  </script>
  <script>
    (() => {
      const HOLD_MS = 2200;
      const FADE_MS = 1000;
      const TOTAL_EPHEMERAL_MS = HOLD_MS + FADE_MS;

      const video = document.getElementById('remoteVideo');
      const stageArea = document.getElementById('stageArea');
      const videoContainer = document.getElementById('videoContainer');
      const canvas = document.getElementById('inkCanvas');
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

      // Ayni noktaya 400 ms icinde gelen ikinci "tiklama" (tahtanin cift bildirimi) dugmelere ulasmaz.
      let lastClickAt = -1e9, lastClickX = -999, lastClickY = -999;
      document.addEventListener('click', (e) => {
        const now = performance.now();
        if (now - lastClickAt < 400 && Math.hypot(e.clientX - lastClickX, e.clientY - lastClickY) < 24) {
          e.stopImmediatePropagation();
          e.preventDefault();
          return;
        }
        lastClickAt = now; lastClickX = e.clientX; lastClickY = e.clientY;
      }, true);

      // Kalem motoru: cizim, silgi, sekiller, geri al/yinele, tahta sayfalari (resources/ekrancast/ink.js).
      const ink = window.EkranInk.create({
        canvas: canvas,
        baseCanvas: document.getElementById('inkBase'),
        freezeCanvas: document.getElementById('freezeCanvas'),
        boardBg: document.getElementById('boardBg'),
        video: video,
        toolbar: mainToolbar,
        sendJson: (payload) => sendJson(payload),
        showToast: (text) => showToast(text),
        isOnline: () => !!ws && ws.readyState === WebSocket.OPEN,
        getRtt: () => lastRttMs,
        drawFx: (c, w, h, now) => drawTouchFx(c, w, h, now),
        isTouchMode: () => currentTool === 'TOUCH',
        onDrawToolSelected: () => selectToolMode('DRAW')
      });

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
        const minTop = 6;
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
          if (mainToolbar.classList.contains('docked-left')) {
            // Sol kenardan ayrilinca serbest konuma gecer; goruntu solda yer ayirmayi birakir.
            mainToolbar.classList.remove('docked-left');
            mainToolbar.style.transform = 'none';
            mainToolbar.style.left = Math.round(rect.left) + 'px';
            mainToolbar.style.top = Math.round(rect.top) + 'px';
            mainToolbar.style.bottom = 'auto';
          }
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
        toolbarHiddenAt = performance.now();
        const pillW = toolbarRestoreBtn.offsetWidth || 150;
        const pillH = toolbarRestoreBtn.offsetHeight || 36;
        const minTop = 6;
        const left = Math.max(6, Math.min(window.innerWidth - pillW - 6, rect.left + (rect.width - pillW) / 2));
        const top = Math.max(minTop, Math.min(window.innerHeight - pillH - 6, rect.top + (rect.height - pillH) / 2));
        toolbarRestoreBtn.style.transform = 'none';
        toolbarRestoreBtn.style.bottom = 'auto';
        toolbarRestoreBtn.style.left = Math.round(left) + 'px';
        toolbarRestoreBtn.style.top = Math.round(top) + 'px';
        fitStageContainer();
      });

      let toolbarHiddenAt = 0;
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
            const minTop = 6;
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
          if (!moved && performance.now() - toolbarHiddenAt >= 700) {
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

      // Akilli tahtalar bazen tek dokunusu iki kez bildirir. Gizle dugmesi ile "geri getir" dugmesi ayni
      // yerde ciktigi icin ikinci dokunus az once gizlenen bari geri aciyordu: kisa sure ikinci islem yok sayilir.
      const TOGGLE_GUARD_MS = 700;
      let topbarToggledAt = -1e9;

      // Show / Hide Topbar + Draggable Restore Pill
      function setTopbarHidden(hidden) {
        if (performance.now() - topbarToggledAt < TOGGLE_GUARD_MS) return;
        topbarToggledAt = performance.now();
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
            topbarRestoreBtn.style.bottom = 'auto';
            topbarRestoreBtn.style.transform = 'none';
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
        videoContainer.classList.toggle('edge-to-edge', topbarHidden);
        // Solda kenetli kalem cubugu, sagda panel icin yer ayrilir; goruntu kalan alana ortalanir.
        const toolbarDocked = mainToolbar.classList.contains('docked-left') && !mainToolbar.classList.contains('hidden-dock');
        const reserveLeft = toolbarDocked ? Math.ceil(mainToolbar.getBoundingClientRect().width) + 16 : 0;
        const reserveRight = topbarHidden ? 0 : Math.ceil(mainHeader.getBoundingClientRect().width) + 16;
        stageArea.style.paddingLeft = reserveLeft + 'px';
        stageArea.style.paddingRight = reserveRight + 'px';
        const margin = topbarHidden && !toolbarDocked ? 0 : 8;
        const padW = stageArea.clientWidth - reserveLeft - reserveRight - margin;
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

        ink.resize(Math.round(targetW), Math.round(targetH));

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

      // Dokunmatik kontrol geri bildirimi (dalga ve surukleme izi); kalem motorunun ust tuvaline cizilir.
      function drawTouchFx(c, w, h, now) {
        for (let i = touchRipples.length - 1; i >= 0; i--) {
          if (now - touchRipples[i].startedAt >= 420) touchRipples.splice(i, 1);
        }
        for (let i = touchDragTrail.length - 1; i >= 0; i--) {
          if (now - (touchDragTrail[i].ts || 0) >= 240) touchDragTrail.splice(i, 1);
        }
        if (touchDragTrail.length > 1) {
          c.save();
          c.strokeStyle = '#10B981';
          c.globalAlpha = 0.65;
          c.lineWidth = 3.5;
          c.lineCap = 'round';
          c.lineJoin = 'round';
          c.setLineDash([6, 6]);
          c.beginPath();
          c.moveTo(touchDragTrail[0].x * w, touchDragTrail[0].y * h);
          for (let i = 1; i < touchDragTrail.length; i++) {
            c.lineTo(touchDragTrail[i].x * w, touchDragTrail[i].y * h);
          }
          c.stroke();
          c.restore();
        }
        for (const r of touchRipples) {
          const progress = Math.min(1, (now - r.startedAt) / 420);
          c.save();
          c.strokeStyle = r.color;
          c.globalAlpha = (1 - progress) * 0.85;
          c.lineWidth = 2.5;
          c.beginPath();
          c.arc(r.x * w, r.y * h, 8 + progress * 26, 0, Math.PI * 2);
          c.stroke();
          c.restore();
        }
        return touchRipples.length > 0 || touchDragTrail.length > 0;
      }

      function ensureAnimationLoop() { ink.requestRender(); }
      function renderStrokes() { ink.requestRender(); }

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

        ink.pointerDown(e);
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

        ink.pointerMove(e);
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

        if (e) ink.pointerUp(e); else ink.cancelAll();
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

      // Yalnizca "Dokunmatik" modu burada yonetilir; cizim araclarini kalem motoru yonetir.
      function selectToolMode(toolName) {
        currentTool = toolName;
        const isTouch = toolName === 'TOUCH';
        const touchBtn = document.getElementById('btnTouch');
        if (touchBtn) touchBtn.classList.toggle('touch-active', isTouch);
        canvas.classList.toggle('touch-mode', isTouch);
        if (isTouch) {
          ink.cancelAll();
          ink.closePopovers();
          if (!remoteTouchEnabled) {
            showToast('Uzaktan dokunma için tablette EkranCast içinden Erişilebilirlik iznini açın.');
          }
        }
        ink.refreshUi();
      }

      document.querySelectorAll('[data-tool]').forEach(btn => {
        btn.addEventListener('click', () => selectToolMode(btn.dataset.tool));
      });

      // ---- Performans olcumu: yalnizca okur; ayar degistirmez, bir yere gondermez. ----
      const PERF_SECONDS = 10;
      const perfPanel = document.getElementById('perfPanel');
      let perfRun = null;

      function perfEsc(s) {
        return String(s).replace(/[&<>"]/g, ch => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[ch]));
      }
      function perfStats(arr) {
        if (!arr || !arr.length) return null;
        const a = arr.slice().sort((x, y) => x - y);
        const q = p => a[Math.min(a.length - 1, Math.floor(p * a.length))];
        return { n: a.length, med: q(0.5), p95: q(0.95), max: a[a.length - 1] };
      }
      function perfMs(v) { return v == null || !isFinite(v) ? '-' : (v < 10 ? v.toFixed(1) : Math.round(v)) + ' ms'; }
      function perfTag(bad, text) { return '<span class="' + (bad ? 'pf-bad' : 'pf-ok') + '">' + perfEsc(text) + '</span>'; }

      function perfGpuInfo() {
        try {
          const c = document.createElement('canvas');
          const gl = c.getContext('webgl') || c.getContext('experimental-webgl');
          if (!gl) return { renderer: 'WebGL yok', software: true };
          const ext = gl.getExtension('WEBGL_debug_renderer_info');
          const renderer = ext ? gl.getParameter(ext.UNMASKED_RENDERER_WEBGL) : gl.getParameter(gl.RENDERER);
          const lose = gl.getExtension('WEBGL_lose_context');
          if (lose) lose.loseContext();
          const software = /swiftshader|llvmpipe|softpipe|software|basic render/i.test(String(renderer));
          return { renderer: String(renderer), software: software };
        } catch (_) {
          return { renderer: 'okunamadı', software: null };
        }
      }

      async function perfVideoSnapshot() {
        const out = { t: performance.now() };
        if (usbVideoActive()) out.usb = Object.assign({}, usbStats);
        try {
          if (pc) {
            const rep = await pc.getStats();
            rep.forEach(r => {
              if (r.type === 'inbound-rtp' && (r.kind === 'video' || r.mediaType === 'video')) {
                out.decoded = r.framesDecoded; out.dropped = r.framesDropped; out.received = r.framesReceived;
                out.decodeTime = r.totalDecodeTime; out.w = r.frameWidth; out.h = r.frameHeight;
                out.impl = r.decoderImplementation; out.powerEff = r.powerEfficientDecoder;
                out.jbDelay = r.jitterBufferDelay; out.jbCount = r.jitterBufferEmittedCount;
              }
            });
          }
        } catch (_) {}
        try {
          const vq = video.getVideoPlaybackQuality ? video.getVideoPlaybackQuality() : null;
          if (vq) { out.vqTotal = vq.totalVideoFrames; out.vqDropped = vq.droppedVideoFrames; }
        } catch (_) {}
        return out;
      }

      function perfRenderIntro() {
        perfPanel.className = 'open';
        perfPanel.innerHTML =
          '<div class="pf-title">Performans ölçümü</div>' +
          '<div class="pf-text">Başlat\'a basın, sonra ' + PERF_SECONDS + ' saniye tahtaya her zamanki gibi yazı yazın. ' +
          'Kalem normal çalışır. Bitince çıkan tablonun fotoğrafını gönderin. Hiçbir ayar değişmez.</div>' +
          '<div class="pf-btns"><button id="perfCloseBtn">Kapat</button><button id="perfStartBtn" class="pf-primary">Başlat</button></div>';
        document.getElementById('perfCloseBtn').onclick = perfClose;
        document.getElementById('perfStartBtn').onclick = perfBegin;
      }

      function perfClose() {
        if (perfRun) { perfTeardown(perfRun); ink.perfStop(); perfRun = null; }
        perfPanel.className = '';
        perfPanel.innerHTML = '';
      }

      /* Teshis araclari (yalnizca olcum suresince): uzun kare gozlemcisi, video kare geri cagrisi, sayfa isi olcer. */
      function perfTeardown(run) {
        run.stopped = true;
        if (run.loafObs) { try { run.loafObs.disconnect(); } catch (_) {} run.loafObs = null; }
        if (run.vfHandle != null && video.cancelVideoFrameCallback) {
          try { video.cancelVideoFrameCallback(run.vfHandle); } catch (_) {}
        }
        run.vfHandle = null;
        if (run.mc) { run.mc.port1.onmessage = null; try { run.mc.port1.close(); } catch (_) {} run.mc = null; }
        if (run.probeT) { clearTimeout(run.probeT); run.probeT = 0; }
      }

      /* Ana is parcacigi mesguliyeti: 5 ms'lik zamanlayici gec kaldikca o aralik "mesgul" sayilir. */
      function perfStartBusyProbe(run) {
        run.blocks = [];
        let expect = performance.now() + 5;
        const probe = () => {
          if (perfRun !== run || run.stopped) return;
          const t = performance.now();
          if (t - expect > 6) run.blocks.push([expect, t]);
          expect = t + 5;
          run.probeT = setTimeout(probe, 5);
        };
        run.probeT = setTimeout(probe, 5);
      }

      function perfBusyIn(run, a, b) {
        let s = 0;
        const bl = run.blocks || [];
        for (let i = 0; i < bl.length; i++) {
          const x = Math.max(a, bl[i][0]), y = Math.min(b, bl[i][1]);
          if (y > x) s += y - x;
        }
        return s;
      }

      function perfLoafEntry(e) {
        let script = 0, top = null;
        (e.scripts || []).forEach((s) => {
          script += s.duration || 0;
          if (!top || s.duration > top.d) top = { d: s.duration || 0, name: s.invoker || s.sourceFunctionName || s.invokerType || '?' };
        });
        const render = e.renderStart ? Math.max(0, e.startTime + e.duration - e.renderStart) : 0;
        return { d: e.duration, script: script, render: render, top: top };
      }

      function perfStartProbes(run) {
        // Sayfa isi: kare basinda gonderilen ileti, o karenin cizim/boyama isi bitince islenir.
        try {
          run.mc = new MessageChannel();
          run.mc.port1.onmessage = (ev) => {
            if (perfRun !== run || run.stopped) return;
            const f = run.frames[ev.data];
            if (f && f.mainT0) f.main = performance.now() - f.mainT0;
          };
        } catch (_) { run.mc = null; }
        // Uzun kareler (> 50 ms): Chrome 123+.
        try {
          const types = (window.PerformanceObserver && PerformanceObserver.supportedEntryTypes) || [];
          if (types.indexOf('long-animation-frame') >= 0) {
            run.loaf = [];
            run.loafObs = new PerformanceObserver((list) => {
              if (perfRun !== run || run.stopped) return;
              list.getEntries().forEach((e) => run.loaf.push(perfLoafEntry(e)));
            });
            run.loafObs.observe({ type: 'long-animation-frame' });
          }
        } catch (_) { run.loaf = null; run.loafObs = null; }
        // Video karelerinin ekrana gelisi (WebRTC ve USB ayni video ogesine yazar).
        if (video.requestVideoFrameCallback) {
          run.vf = { n: 0, gaps: [], lat: [], lastPres: 0 };
          const onVf = (now, md) => {
            if (perfRun !== run || run.stopped) return;
            const vf = run.vf;
            vf.n++;
            const pres = md.expectedDisplayTime || md.presentationTime || now;
            if (vf.lastPres) vf.gaps.push(pres - vf.lastPres);
            vf.lastPres = pres;
            if (md.receiveTime > 0 && md.expectedDisplayTime > 0) {
              const d = md.expectedDisplayTime - md.receiveTime;
              if (d >= 0 && d < 5000) vf.lat.push(d);
            }
            run.vfHandle = video.requestVideoFrameCallback(onVf);
          };
          try { run.vfHandle = video.requestVideoFrameCallback(onVf); } catch (_) { run.vf = null; }
        }
      }

      async function perfBegin() {
        if (perfRun) { perfTeardown(perfRun); ink.perfStop(); perfRun = null; }
        if (currentTool === 'TOUCH') selectToolMode('DRAW');
        const run = { stopped: false, intervals: [], frames: [], last: 0, shownLeft: -1, gpu: perfGpuInfo() };
        perfRun = run;
        run.v0 = await perfVideoSnapshot();
        if (perfRun !== run) return;
        ink.perfStart();
        perfStartProbes(run);
        perfStartBusyProbe(run);
        run.t0 = performance.now();
        perfPanel.className = 'open running';
        perfPanel.innerHTML = '<div class="pf-count" id="perfCount">Yazın… ' + PERF_SECONDS + '</div>';
        const tick = (now) => {
          if (run.stopped) return;
          const startedAt = performance.now();
          if (run.last) {
            const iv = now - run.last;
            run.intervals.push(iv);
            const f = { iv: iv, down: ink.isBusy(), main: null, mainT0: startedAt, t: now };
            run.frames.push(f);
            if (run.mc) run.mc.port2.postMessage(run.frames.length - 1);
          }
          run.last = now;
          const left = Math.max(0, Math.ceil(PERF_SECONDS - (now - run.t0) / 1000));
          // Sayac yalnizca saniye degisince yazilir (her karede yazmak zayif tahtada olcumu bozar).
          if (left !== run.shownLeft) {
            run.shownLeft = left;
            const el = document.getElementById('perfCount');
            if (el) el.textContent = 'Yazın… ' + left;
          }
          if (now - run.t0 >= PERF_SECONDS * 1000) { perfFinish(run); return; }
          requestAnimationFrame(tick);
        };
        requestAnimationFrame(tick);
      }

      async function perfFinish(run) {
        // Son karenin sayfa isi iletisi ve bekleyen uzun kare kayitlari gelsin.
        run.stopped = true;
        if (run.loafObs && run.loafObs.takeRecords) {
          try {
            const pending = run.loafObs.takeRecords();
            if (run.loaf) pending.forEach((e) => run.loaf.push(perfLoafEntry(e)));
          } catch (_) {}
        }
        perfTeardown(run);
        const ip = ink.perfStop();
        const v1 = await perfVideoSnapshot();
        if (perfRun !== run) return;
        perfRun = null;
        perfRenderResult(run, ip, run.v0, v1);
      }

      function perfRenderResult(run, ip, v0, v1) {
        const rows = [];
        const row = (k, v) => rows.push('<tr><td>' + perfEsc(k) + '</td><td>' + v + '</td></tr>');
        const gpu = run.gpu;
        row('Grafik', gpu.software == null ? perfEsc(gpu.renderer)
          : perfTag(gpu.software, gpu.software ? 'YAZILIM (ekran kartı kullanılmıyor)' : 'Ekran kartı') + '<br>' + perfEsc(gpu.renderer));

        const iv = perfStats(run.intervals);
        let diag = null;
        if (iv) {
          const hz = 1000 / iv.med;
          const thr = iv.med * 1.7;
          const longN = run.intervals.filter(x => x > thr).length;
          const pct = 100 * longN / run.intervals.length;
          const fr = run.frames;
          const part = (down) => {
            const all = fr.filter(f => f.down === down);
            const bad = all.filter(f => f.iv > thr).length;
            return { n: all.length, pct: all.length ? 100 * bad / all.length : null };
          };
          const dn = part(true), up = part(false);
          const pctTxt = (p) => p.pct == null ? '-' : '%' + p.pct.toFixed(1) + ' (' + p.n + ' kare)';
          row('Ekran yenileme', Math.round(hz) + ' kare/sn · en uzun ' + perfMs(iv.max) + ' · takılan ' +
            perfTag(pct > 5, longN + ' kare (%' + pct.toFixed(1) + ')') +
            '<br>kalem değerken ' + perfEsc(pctTxt(dn)) + ' · kalkıkken ' + perfEsc(pctTxt(up)));

          // Sayfa isi: her karenin cizim/boyama isi; takilan kare araliginda ana is parcacigi ne kadar mesguldu.
          const mains = fr.map(f => f.main).filter(v => v != null);
          const before = [];
          for (let i = 1; i < fr.length; i++) {
            if (fr[i].iv > thr) before.push(perfBusyIn(run, fr[i].t - fr[i].iv, fr[i].t));
          }
          const ms = perfStats(mains), mb = perfStats(before);
          row('Sayfa işi (kare başına)', ms
            ? 'orta ' + perfMs(ms.med) + ' · %95 ' + perfTag(ms.p95 > iv.med * 0.6, perfMs(ms.p95)) +
              '<br>takılan karelerde ana iş parçacığı meşgul orta ' + perfMs(mb ? mb.med : null)
            : 'ölçülemedi');
          diag = { pct: pct, med: iv.med, before: mb ? mb.med : null, dn: dn, up: up };
        }

        if (run.loaf) {
          const lf = run.loaf;
          if (!lf.length) {
            row('Uzun kareler (>50 ms)', perfTag(false, 'yok'));
          } else {
            const maxD = Math.max.apply(null, lf.map(x => x.d));
            const sc = lf.reduce((a, x) => a + x.script, 0);
            const rd = lf.reduce((a, x) => a + x.render, 0);
            const names = {};
            lf.forEach(x => { if (x.top) names[x.top.name] = (names[x.top.name] || 0) + x.top.d; });
            const topName = Object.keys(names).sort((a, b) => names[b] - names[a])[0];
            row('Uzun kareler (>50 ms)', perfTag(lf.length > 3, lf.length + ' adet') + ' · en uzun ' + perfMs(maxD) +
              '<br>betik ' + perfMs(sc) + ' · boyama ' + perfMs(rd) +
              (topName ? '<br>en çok: ' + perfEsc(String(topName).slice(0, 60)) : ''));
          }
          if (diag) diag.loafN = lf.length;
        } else {
          row('Uzun kareler (>50 ms)', 'desteklenmiyor');
        }
        const wk = ip && perfStats(ip.work);
        row('Kalem çizim işi (kare başına)', wk
          ? 'orta ' + perfMs(wk.med) + ' · %95 ' + perfTag(wk.p95 > 8, perfMs(wk.p95)) + ' · en kötü ' + perfMs(wk.max)
          : 'ölçülmedi (yazı yazılmadı)');
        const lt = ip && perfStats(ip.lat);
        row('Dokunmadan çizime (tahta içi)', lt
          ? 'orta ' + perfTag(lt.med > 25, perfMs(lt.med)) + ' · %95 ' + perfMs(lt.p95) + ' · en kötü ' + perfMs(lt.max) +
            '<br><span class="pf-text">+ ekrana yansıması yaklaşık 1–2 kare</span>'
          : '-');
        if (ip) {
          const types = Object.keys(ip.ev).map(k => k + ' ' + ip.ev[k]).join(', ') || '-';
          const rate = ip.activeMs > 200 ? Math.round(ip.coalesced * 1000 / ip.activeMs) : null;
          const perMove = ip.moves ? (ip.coalesced / ip.moves).toFixed(1) : '-';
          row('Dokunma olayları', perfEsc(types) + '<br>' + (rate != null ? rate + ' nokta/sn' : '-') +
            ' · olay başına ' + perMove + ' nokta · ham olay: ' + (ip.rawUpdate ? 'var' : 'yok'));
          const cv = ip.canvas;
          row('Tuval', cv.w + '×' + cv.h + ' piksel (' + Math.round(cv.cssW) + '×' + Math.round(cv.cssH) + ' × ' + cv.scale.toFixed(2) + ')');
        }

        if (v0 && v1 && v0.usb && v1.usb) {
          const sec = Math.max(0.5, (v1.t - v0.t) / 1000);
          const u0 = v0.usb, u1 = v1.usb;
          const nDec = u1.decoded - u0.decoded;
          const drop = u1.dropped - u0.dropped;
          const mbps = 8 * (u1.bytes - u0.bytes) / sec / 1e6;
          const dn = u1.decodeN - u0.decodeN;
          const decMs = dn > 0 ? (u1.decodeMsSum - u0.decodeMsSum) / dn : null;
          row('Video (USB kablo)', (nDec / sec).toFixed(1) + ' kare/sn · düşen ' + perfTag(drop > 3, String(drop)) +
            ' · çözme ' + perfTag(decMs != null && decMs > 15, perfMs(decMs)) + '<br>' +
            (video.videoWidth || '?') + '×' + (video.videoHeight || '?') + ' · ' + mbps.toFixed(1) + ' Mbps · ' +
            perfEsc(u1.codec || '?') + ' · ' + perfEsc(u1.hw || '?'));
        } else if (v0 && v1 && v1.decoded != null && v0.decoded != null) {
          const sec = Math.max(0.5, (v1.t - v0.t) / 1000);
          const nDec = v1.decoded - v0.decoded;
          const fps = nDec / sec;
          const drop = (v1.dropped || 0) - (v0.dropped || 0);
          const decMs = nDec > 0 && v1.decodeTime != null ? 1000 * (v1.decodeTime - v0.decodeTime) / nDec : null;
          const jb = v1.jbCount && v0.jbCount != null && v1.jbCount > v0.jbCount
            ? 1000 * (v1.jbDelay - v0.jbDelay) / (v1.jbCount - v0.jbCount) : null;
          const hw = v1.powerEff === true ? 'donanım' : v1.powerEff === false ? 'YAZILIM' : '?';
          row('Video', fps.toFixed(1) + ' kare/sn · düşen ' + perfTag(drop > 3, String(drop)) + ' · çözme ' +
            perfTag(decMs != null && decMs > 15, perfMs(decMs)) + '<br>' + (v1.w || '?') + '×' + (v1.h || '?') +
            ' · çözücü ' + perfTag(hw === 'YAZILIM', hw) + ' (' + perfEsc(v1.impl || '?') + ') · tampon ' + perfMs(jb));
        } else {
          row('Video', 'görüntü yok / ölçülemedi');
        }
        if (v1 && v1.vqTotal != null && v0 && v0.vqTotal != null) {
          let extra = '';
          const vf = run.vf;
          if (vf && vf.n) {
            const g = perfStats(vf.gaps), l = perfStats(vf.lat);
            extra = '<br>' + (l ? 'alındıktan ekrana orta ' + perfMs(l.med) + ' · %95 ' + perfMs(l.p95) + ' · ' : '') +
              'kare arası en uzun ' + perfMs(g ? g.max : null);
          }
          row('Oynatıcı', 'gösterilen ' + (v1.vqTotal - v0.vqTotal) + ' · atlanan ' + (v1.vqDropped - v0.vqDropped) + extra);
        }
        if (diag) {
          // Kaba bir teshis; dayandigi sayilar satirda yazilir ki yanlis karar fotografta gorulsun.
          let src, bad = true;
          if (diag.pct < 5) {
            src = 'takılma yok denecek kadar az'; bad = false;
          } else if (diag.before == null) {
            src = 'belirlenemedi (sayfa işi ölçülemedi)';
          } else if (diag.before > diag.med * 0.6) {
            src = 'sayfa işi (tarayıcının ana iş parçacığı)';
          } else {
            src = 'ekran kartı / ekrana birleştirme (sayfa işi kısa) – chrome://gpu sayfasına bakın';
          }
          let pen = '';
          if (diag.pct >= 5 && diag.dn.pct != null && diag.up.pct != null && diag.up.n >= 20) {
            pen = diag.dn.pct > diag.up.pct * 2 ? 'yazarken artıyor' : 'kalemden bağımsız';
          }
          row('Olası kaynak', perfTag(bad, src) + (pen ? ' · ' + perfEsc(pen) : '') +
            '<br><span class="pf-text">takılan karede meşgul ' + perfMs(diag.before) + ' / kare ' + perfMs(diag.med) +
            ' · takılma %' + diag.pct.toFixed(1) + '</span>');
        }
        if (IS_LOCALHOST) row('USB görüntü durumu', usbStatusHtml());
        const chromeVer = (navigator.userAgent.match(/Chrome\/(\d+)/) || [])[1] || '?';
        row('Cihaz', 'Chrome ' + chromeVer + ' · ' + (navigator.hardwareConcurrency || '?') + ' çekirdek · ' +
          (navigator.deviceMemory ? navigator.deviceMemory + ' GB · ' : '') + 'ekran ' + screen.width + '×' + screen.height +
          ' × ' + (window.devicePixelRatio || 1) + (window.isSecureContext ? ' · güvenli' : ' · http'));

        perfPanel.className = 'open';
        perfPanel.innerHTML =
          '<div class="pf-title">Performans ölçümü – sonuç</div>' +
          '<table>' + rows.join('') + '</table>' +
          '<div class="pf-text">Bu ekranın fotoğrafını çekip gönderin.</div>' +
          '<div class="pf-btns"><button id="perfCloseBtn">Kapat</button><button id="perfAgainBtn" class="pf-primary">Tekrar Ölç</button></div>';
        document.getElementById('perfCloseBtn').onclick = perfClose;
        document.getElementById('perfAgainBtn').onclick = perfBegin;
      }

      document.getElementById('btnPerfTest').addEventListener('click', () => {
        ink.closePopovers();
        perfRenderIntro();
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
          btnAudioToggle.textContent = isAudioStreamEnabled ? '🔊 Ses: Açık' : '🔇 Ses: Kapalı';
        }
        if (btnToolbarAudioToggle) {
          btnToolbarAudioToggle.classList.toggle('touch-active', isAudioStreamEnabled);
          const audioLabel = btnToolbarAudioToggle.querySelector('.tl');
          if (audioLabel) audioLabel.textContent = isAudioStreamEnabled ? 'Ses Açık' : 'Ses';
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
          fullscreenBtn.title = 'Tam Ekrandan Çık';
          fullscreenBtn.setAttribute('aria-label', 'Tam Ekrandan Çık');
          fullscreenBtn.classList.add('active');
        } else {
          fullscreenBtn.title = 'Tam Ekran';
          fullscreenBtn.setAttribute('aria-label', 'Tam Ekran');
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

      // Site uzerinden (koprü) bagliyken tablet goruntuyle ayni yerel yoldan bir veri kanali acar. Kanal aciksa
      // kalem, dokunma ve ping site sunucusuna ugramadan gider; gecikme IP adresiyle baglanmadaki kadar duser.
      const MAX_DIRECT_CHARS = 120000;
      let dc = null;
      let dcReady = false;
      let dcInboundSwitched = false;
      let dcInboundBuffer = [];
      let dcFlushTimer = null;
      let lastWsSendAt = 0;

      function wsSendText(text) {
        if (ws && ws.readyState === WebSocket.OPEN) {
          ws.send(text);
          lastWsSendAt = Date.now();
        }
      }

      function sendJson(payload) {
        const text = JSON.stringify(payload);
        const isWebRtc = typeof payload.type === 'string' && payload.type.indexOf('webrtc_') === 0;
        if (!isWebRtc && dc && dcReady && dc.readyState === 'open' && text.length <= MAX_DIRECT_CHARS) {
          try {
            dc.send(text);
            return;
          } catch (_) {}
        }
        wsSendText(text);
      }

      function transportLabel() {
        if (usbVideoActive()) return 'CANLI • USB kablo';
        if (IS_LOCALHOST) return 'CANLI • USB kablo (görüntü Wi‑Fi)';
        if (dcReady) return 'CANLI • Doğrudan (yerel ağ)';
        if (window.EKRANCAST_WS_URL) return 'CANLI • Site köprüsü';
        return 'CANLI • WebRTC P2P';
      }

      function refreshTransportBadge() {
        if (connBadge.className === 'badge live' && connText.textContent.indexOf('CANLI •') === 0) {
          connText.textContent = transportLabel();
        }
      }

      function dispatchIncoming(raw) {
        try {
          handleSignalingMessage(JSON.parse(raw));
        } catch (_) {}
      }

      // Tablet "dc_switch" isaretini koprüden yollar; ondan once kanaldan gelenler sirayi korumak icin bekletilir.
      function flushDcInbound() {
        if (dcFlushTimer) {
          clearTimeout(dcFlushTimer);
          dcFlushTimer = null;
        }
        if (dcInboundSwitched) return;
        dcInboundSwitched = true;
        const queued = dcInboundBuffer;
        dcInboundBuffer = [];
        queued.forEach(dispatchIncoming);
      }

      function detachDataChannel() {
        if (dcFlushTimer) {
          clearTimeout(dcFlushTimer);
          dcFlushTimer = null;
        }
        dc = null;
        dcReady = false;
        dcInboundSwitched = false;
        dcInboundBuffer = [];
        refreshTransportBadge();
      }

      function attachDataChannel(channel) {
        detachDataChannel();
        dc = channel;
        channel.onopen = () => {
          if (dc !== channel) return;
          // Koprüden giden son ileti gecis isareti; sonrakiler kanaldan.
          wsSendText(JSON.stringify({ type: 'dc_switch' }));
          dcReady = true;
          refreshTransportBadge();
        };
        channel.onclose = () => {
          if (dc === channel) detachDataChannel();
        };
        channel.onmessage = (evt) => {
          if (dc !== channel || typeof evt.data !== 'string') return;
          if (!dcInboundSwitched) {
            if (dcInboundBuffer.length < 500) dcInboundBuffer.push(evt.data);
            if (!dcFlushTimer) dcFlushTimer = setTimeout(flushDcInbound, 1000);
            return;
          }
          dispatchIncoming(evt.data);
        };
      }

      // ---- USB kablo goruntusu ----
      // Tahtadaki "EkranCast USB" programi tabletin portunu kablodan bu bilgisayarin localhost'una yonlendirir
      // (adb forward). Sayfa localhost'tan acildiysa goruntu WebRTC yerine /usbvideo'dan H.264 olarak gelir ve
      // Chrome'un WebCodecs cozucusuyle aninda cozulur (ag, titreme tamponu yok). Desteklenmezse WebRTC'ye donulur.
      const IS_LOCALHOST = location.hostname === 'localhost' || location.hostname === '127.0.0.1';
      const USB_VIDEO_SUPPORTED = IS_LOCALHOST && !window.EKRANCAST_WS_URL &&
        typeof VideoDecoder === 'function' && typeof EncodedVideoChunk === 'function' &&
        typeof MediaStreamTrackGenerator === 'function';
      let usbVideoFailed = false;
      let usbV = null;
      let usbQualitySent = false;
      // Tabletin son bildirdigi cozunurluk olcegi (stream_config); USB'de tahta ekranina gore olcek hesabinda kullanilir.
      let usbLastScale = 0;
      // Cozucu modlari sirayla denenir: Linux'ta donanim cozucusu (VA-API) takilabilir, yazilim cozucusu yedektir.
      const USB_MODES = ['no-preference', 'prefer-software'];
      // Bu tahtada donanim cozucusu bozuksa (ilk karede hata, yazilimla calisiyor) tarayici bunu hatirlar:
      // sonraki baglantida dogrudan yazilimla baslanir, ilk goruntu hatasiz ve daha erken gelir.
      const USB_HW_BAD_KEY = 'ekrancast_usb_donanim_bozuk';
      let usbHwBadSaved = false;
      try { usbHwBadSaved = localStorage.getItem(USB_HW_BAD_KEY) === '1'; } catch (_) {}
      let usbModeIdx = usbHwBadSaved ? 1 : 0;
      let usbHwFailedNow = false;
      const usbStats = { packets: 0, decoded: 0, dropped: 0, bytes: 0, decodeMsSum: 0, decodeN: 0, codec: '', hw: '',
        mode: '', errors: 0, lastError: '', support: '', firstKey: false, firstDecoded: false, firstShown: false, giveUp: '' };

      // ---- Teshis: tahtadaki onemli olaylar tabletteki kayit dosyasina yazilir (adb ile okunur) ----
      const diagLines = [];
      let diagQueue = [];
      let diagReady = false;
      let diagEnvSent = false;
      function sendDiag(text) {
        const line = String(text).slice(0, 380);
        diagLines.push(Math.round(performance.now() / 1000) + 's ' + line);
        if (diagLines.length > 30) diagLines.shift();
        if (diagReady && ws && ws.readyState === WebSocket.OPEN) {
          sendJson({ type: 'diag', m: line });
        } else if (diagQueue.length < 30) {
          diagQueue.push(line);
        }
      }
      // Tablet bu tahtayi kaydetti (ilk durum iletisi geldi): bekleyen teshisler gonderilir.
      function diagOnRegistered() {
        diagReady = true;
        if (!diagEnvSent) {
          diagEnvSent = true;
          const cv = (navigator.userAgent.match(/Chrome\/(\d+)/) || [])[1] || '?';
          sendDiag('acilis: Chrome ' + cv + ' · ' + (navigator.platform || '?') + ' · ekran ' + screen.width + 'x' +
            screen.height + ' dpr ' + (window.devicePixelRatio || 1) + ' · localhost ' + IS_LOCALHOST +
            ' · usbDestek ' + USB_VIDEO_SUPPORTED + ' · VideoDecoder ' + (typeof VideoDecoder) +
            ' · MSTG ' + (typeof MediaStreamTrackGenerator) + ' · guvenli ' + window.isSecureContext +
            ' · kopru ' + !!window.EKRANCAST_WS_URL);
        }
        const q = diagQueue;
        diagQueue = [];
        for (const l of q) sendJson({ type: 'diag', m: l });
      }

      function usbVideoActive() {
        return !!(usbV && usbV.gotConfig);
      }

      function usbStatsLine() {
        return 'paket ' + usbStats.packets + ', cozulen ' + usbStats.decoded + ', atilan ' + usbStats.dropped +
          ', hata ' + usbStats.errors + ', mod ' + (usbStats.mode || '-') +
          ', kuyruk ' + (usbV && usbV.decoder ? usbV.decoder.decodeQueueSize : '-') +
          ', readyState ' + video.readyState + ', video ' + video.videoWidth + 'x' + video.videoHeight +
          ', paused ' + video.paused;
      }

      // Perf panelindeki "USB goruntu durumu" satiri (ogretmen fotografini gonderebilir).
      function usbStatusHtml() {
        if (!USB_VIDEO_SUPPORTED) return perfTag(true, 'bu tarayıcıda USB görüntü yok (WebCodecs)');
        let st = usbVideoFailed ? perfTag(true, 'bırakıldı → görüntü Wi‑Fi') : (usbVideoActive() ? 'açık' : 'kapalı');
        st += ' · mod ' + perfEsc(usbStats.mode || '-') + ' · hata ' + perfTag(usbStats.errors > 0, String(usbStats.errors)) +
          ' · ilk kare çözüldü ' + (usbStats.firstDecoded ? 'evet' : perfTag(true, 'hayır')) +
          ', ekranda ' + (usbStats.firstShown ? 'evet' : perfTag(true, 'hayır'));
        if (usbStats.support) st += '<br><span class="pf-text">destek: ' + perfEsc(usbStats.support) + '</span>';
        if (usbStats.lastError) st += '<br><span class="pf-text">son hata: ' + perfEsc(usbStats.lastError) + '</span>';
        if (usbStats.giveUp) st += '<br><span class="pf-text">neden: ' + perfEsc(usbStats.giveUp) + '</span>';
        return st;
      }

      // Tahta ekranina yetecek olcek: tabletin dogal uzun kenari, son olcek ve gelen ayarin genisliginden bulunur.
      // Goruntu gercekten akarken mi (sayaclar yalnizca o zaman isler)?
      function usbClockRunning() {
        return currentBroadcastStatus === 'LIVE' && !isTabletScreenOff;
      }

      // Saniyede bir: ilk kare gelmediyse cozucu modunu degistir ya da USB goruntusunu birak (Wi-Fi'ye don).
      function usbTick(s) {
        if (usbV !== s) return;
        const now = performance.now();
        if (!usbClockRunning()) {
          // Yayin duraklatildi / tablet ekrani kapali: bekleme suresi sayilmaz.
          if (s.cfgAt) s.cfgAt = now;
          if (s.keySentAt) s.keySentAt = now;
          if (s.decodedAt) s.decodedAt = now;
          return;
        }
        if (!s.shown && s.decodedAt && video.videoWidth > 0) {
          s.shown = true;
          if (!usbStats.firstShown) {
            usbStats.firstShown = true;
            sendDiag('usb ilk kare ekranda: ' + video.videoWidth + 'x' + video.videoHeight);
          }
        }
        if (!s.shown) {
          if (s.keySentAt && !s.decodedAt && now - s.keySentAt > 3000) {
            s.keySentAt = 0;
            if (usbModeIdx < USB_MODES.length - 1) {
              usbNextMode(s, 'anahtar kareden sonra 3 sn cikti yok');
              return;
            }
          }
          if (s.decodedAt && now - s.decodedAt > 3000) {
            usbGiveUp('kare cozuldu ama video bos kaldi (videoWidth 0)');
            return;
          }
          if (s.cfgAt && now - s.cfgAt > 12000) {
            usbGiveUp('12 sn icinde ekrana kare gelmedi');
            return;
          }
        }
        if (now >= s.nextStatAt) {
          const age = now - s.startedAt;
          s.nextStatAt = now + (age < 60000 ? 10000 : 60000);
          sendDiag('usb durum: ' + usbStatsLine());
        }
      }

      function usbNextMode(s, why) {
        let i = usbModeIdx + 1;
        while (i < USB_MODES.length && s.supported && s.supported[USB_MODES[i]] === false) i++;
        if (i >= USB_MODES.length) {
          usbGiveUp('denenecek cozucu modu kalmadi (' + why + ')');
          return;
        }
        if (usbModeIdx === 0 && /hata/.test(why)) usbHwFailedNow = true;
        usbModeIdx = i;
        sendDiag('usb cozucu modu -> ' + USB_MODES[i] + ' (' + why + ')');
        s.needKey = true;
        setTimeout(() => { if (usbV === s && s.cfg) usbOpenDecoder(s); }, 50);
      }

      // USB goruntusu bu tahtada calismiyor: kalem ve ses kabloda kalir, goruntu Wi-Fi'den (WebRTC) gelir.
      function usbGiveUp(reason) {
        if (usbVideoFailed) return;
        usbStats.giveUp = reason;
        sendDiag('usb goruntu birakildi, Wi-Fi goruntusune geciliyor: ' + reason + ' · ' + usbStatsLine());
        usbVideoFailed = true;
        stopUsbVideo();
        if (connBadge.className === 'badge live') connText.textContent = transportLabel();
        showToast("USB görüntüsü bu tahtada çözülemedi; görüntü Wi‑Fi'den geliyor.");
        const sub = document.getElementById('overlaySubtitle');
        if (sub && !emptyOverlay.classList.contains('hidden')) {
          sub.textContent = 'USB görüntüsü bu tahtada çözülemedi; görüntü Wi‑Fi üzerinden bekleniyor…';
        }
        requestWebRtcStream(true);
      }

      // Hangi cozucu modlarinin desteklendigi bir kez sorulur; desteklenmeyen mod atlanir.
      function usbProbeSupport(s) {
        if (s.probed || !VideoDecoder.isConfigSupported || !s.cfg) return;
        s.probed = true;
        s.supported = {};
        const base = { codec: s.cfg.codec, codedWidth: s.cfg.width, codedHeight: s.cfg.height };
        const ask = (mode) => VideoDecoder.isConfigSupported(Object.assign({}, base, { hardwareAcceleration: mode }))
          .then((r) => !!(r && r.supported), () => null);
        Promise.all([ask('prefer-hardware'), ask('prefer-software'), ask('no-preference')]).then((res) => {
          s.supported['prefer-software'] = res[1];
          s.supported['no-preference'] = res[2];
          usbStats.hw = res[0] ? 'donanım olabilir' : 'yazılım';
          usbStats.support = 'donanım ' + res[0] + ', yazılım ' + res[1] + ', serbest ' + res[2];
          sendDiag('usb destek (' + s.cfg.codec + ' ' + s.cfg.width + 'x' + s.cfg.height + '): ' + usbStats.support);
          if (usbV !== s) return;
          if (res[1] === false && res[2] === false) {
            usbGiveUp('tarayici bu H.264 ayarini cozemiyor (' + s.cfg.codec + ')');
          } else if (s.supported[USB_MODES[usbModeIdx]] === false) {
            usbNextMode(s, 'mod desteklenmiyor');
          }
        });
      }

      function usbOpenDecoder(s) {
        try { if (s.decoder && s.decoder.state !== 'closed') s.decoder.close(); } catch (_) {}
        s.decoder = null;
        s.needKey = true;
        s.keySentAt = 0;
        const mode = USB_MODES[usbModeIdx];
        usbStats.mode = mode;
        let dec = null;
        try {
          dec = new VideoDecoder({
            output: (frame) => usbOnDecoded(s, frame),
            error: (e) => usbOnDecodeError(s, dec, e)
          });
          s.decoder = dec;
          dec.configure({
            codec: s.cfg.codec,
            codedWidth: s.cfg.width,
            codedHeight: s.cfg.height,
            optimizeForLatency: true,
            hardwareAcceleration: mode
          });
        } catch (e) {
          usbOnDecodeError(s, dec, e);
          return;
        }
        usbRequestKey(s);
      }

      function startUsbVideo() {
        if (!USB_VIDEO_SUPPORTED || usbVideoFailed) return false;
        if (usbV) {
          if (usbV.gotConfig) usbRequestKey(usbV);
          return true;
        }
        const wsUrl = buildWsUrl();
        const qIdx = wsUrl.indexOf('?');
        const wsPath = qIdx >= 0 ? wsUrl.slice(0, qIdx) : wsUrl;
        const url = wsPath.slice(0, wsPath.lastIndexOf('/ws')) + '/usbvideo' + (qIdx >= 0 ? wsUrl.slice(qIdx) : '');
        const s = { ws: null, decoder: null, gen: null, writer: null, cfg: null, needKey: true, opened: false,
          gotConfig: false, lastKeyReq: 0, writes: 0, submitAt: new Map(), startedAt: performance.now(),
          nextStatAt: performance.now() + 10000, cfgAt: 0, keySentAt: 0, decodedAt: 0, shown: false,
          probed: false, supported: null, tick: null, writeErrLogged: false };
        usbV = s;
        try {
          s.ws = new WebSocket(url);
        } catch (e) {
          usbV = null;
          usbVideoFailed = true;
          sendDiag('usb /usbvideo acilamadi: ' + (e && e.message));
          return false;
        }
        s.tick = setInterval(() => usbTick(s), 1000);
        s.ws.binaryType = 'arraybuffer';
        s.ws.onopen = () => { s.opened = true; sendDiag('usb /usbvideo acildi'); };
        s.ws.onmessage = (evt) => {
          if (usbV !== s) return;
          if (typeof evt.data === 'string') {
            let msg = null;
            try { msg = JSON.parse(evt.data); } catch (_) { return; }
            if (msg && msg.type === 'usb_video_config') usbConfigure(s, msg);
            return;
          }
          usbHandlePacket(s, evt.data);
        };
        s.ws.onclose = (evt) => {
          if (usbV !== s) return;
          const neverOpened = !s.opened;
          sendDiag('usb /usbvideo kapandi: kod ' + (evt && evt.code) + ' ' + ((evt && evt.reason) || '') +
            (neverOpened ? ' (hic acilmadi)' : '') + ' · ' + usbStatsLine());
          stopUsbVideo();
          // Eski tablet surumu (/usbvideo yok) ya da desteklenmeyen durum: WebRTC'ye don.
          if (neverOpened) usbVideoFailed = true;
          if (currentBroadcastStatus === 'LIVE') requestWebRtcStream(true);
        };
        return true;
      }

      function stopUsbVideo() {
        const s = usbV;
        usbV = null;
        if (!s) return;
        if (s.tick) clearInterval(s.tick);
        try { s.ws && s.ws.close(); } catch (_) {}
        try { s.decoder && s.decoder.state !== 'closed' && s.decoder.close(); } catch (_) {}
        try { s.writer && s.writer.close(); } catch (_) {}
        if (s.gen && video.srcObject && video.srcObject.getVideoTracks().indexOf(s.gen) >= 0) {
          video.srcObject = null;
        }
        refreshTransportBadge();
      }

      function usbRequestKey(s) {
        const now = performance.now();
        if (now - s.lastKeyReq < 300) return;
        s.lastKeyReq = now;
        try { s.ws.send('{"type":"usb_keyframe"}'); } catch (_) {}
      }

      function usbEnsureOutput(s) {
        if (s.gen) return;
        s.gen = new MediaStreamTrackGenerator({ kind: 'video' });
        s.writer = s.gen.writable.getWriter();
        if (pc) {
          try { pc.close(); } catch (_) {}
          pc = null;
        }
        video.srcObject = new MediaStream([s.gen]);
        video.play().catch((e) => sendDiag('usb video.play reddedildi: ' + (e && e.name) + ' ' + (e && e.message)));
      }

      function usbConfigure(s, msg) {
        const prev = s.cfg;
        s.cfg = msg;
        s.gotConfig = true;
        s.needKey = true;
        usbStats.codec = msg.codec || '';
        sendDiag('usb ayar geldi: ' + msg.codec + ' ' + msg.width + 'x' + msg.height + ' · mod ' + USB_MODES[usbModeIdx] +
          (prev ? ' (onceki ' + prev.width + 'x' + prev.height + ')' : ''));
        // Bekleme sureleri her yeni ayarda bastan baslar (kalite istegi kodlayiciyi yeniden kurar).
        s.cfgAt = performance.now();
        s.decodedAt = 0;
        usbEnsureOutput(s);
        usbProbeSupport(s);
        usbOpenDecoder(s);
        connBadge.className = 'badge live';
        connText.textContent = transportLabel();
        if (!usbQualitySent && (lastLocalQualityEditAt === 0 || performance.now() - lastLocalQualityEditAt > 2000)) {
          // USB kablo genis: en yuksek netlik (olcek %100, kalite %100) ve 30 kare/sn kendiliginden istenir.
          // Cozunurluk USB'de dusurulmez; 30'un ustu eski tahtalarda yazilimla cozmeye yetismiyor.
          usbQualitySent = true;
          sendDiag('usb kalite istegi: olcek 100, kalite 100, 30 fps (tablet olcegi ' + (usbLastScale || '?') + ', ekran ' +
            screen.width + 'x' + screen.height + ' dpr ' + (window.devicePixelRatio || 1) + ')');
          sendJson({ type: 'stream_config', resolutionScale: 100, fps: 30, quality: 100 });
        }
      }

      function usbOnDecodeError(s, dec, e) {
        if (usbV !== s || (dec && s.decoder !== dec)) return;
        const text = e ? ((e.name || 'Hata') + ': ' + (e.message || String(e))) : 'bilinmeyen hata';
        usbStats.errors++;
        usbStats.lastError = text;
        const now = performance.now();
        s.errTimes = (s.errTimes || []).filter((t) => now - t < 10000);
        s.errTimes.push(now);
        sendDiag('usb cozucu hatasi (' + USB_MODES[usbModeIdx] + '): ' + text);
        try { if (s.decoder && s.decoder.state !== 'closed') s.decoder.close(); } catch (_) {}
        s.decoder = null;
        s.needKey = true;
        if (!s.cfg) return;
        if (usbModeIdx < USB_MODES.length - 1) {
          usbNextMode(s, 'cozucu hatasi');
          return;
        }
        if (s.errTimes.length >= 3) {
          usbGiveUp('yazilim cozucusu de hata veriyor: ' + text);
          return;
        }
        setTimeout(() => { if (usbV === s && s.cfg && !s.decoder) usbOpenDecoder(s); }, 300);
      }

      function usbHandlePacket(s, buf) {
        if (!(buf instanceof ArrayBuffer) || buf.byteLength < 10) return;
        usbStats.packets++;
        usbStats.bytes += buf.byteLength;
        const dv = new DataView(buf);
        const key = (dv.getUint8(0) & 1) === 1;
        const ts = dv.getUint32(1) * 4294967296 + dv.getUint32(5);
        const d = s.decoder;
        if (!d || d.state !== 'configured') return;
        if (s.needKey && !key) { usbStats.dropped++; usbRequestKey(s); return; }
        // Cozucu geride kaldiysa bekletme: anahtar kareye kadar ara kareler atilir.
        if (!key && d.decodeQueueSize > 2) {
          usbStats.dropped++;
          s.needKey = true;
          usbRequestKey(s);
          return;
        }
        s.needKey = false;
        try {
          s.submitAt.set(ts, performance.now());
          if (s.submitAt.size > 60) s.submitAt.clear();
          d.decode(new EncodedVideoChunk({ type: key ? 'key' : 'delta', timestamp: ts, data: new Uint8Array(buf, 9) }));
          if (key && !s.decodedAt && !s.keySentAt) s.keySentAt = performance.now();
          if (key && !usbStats.firstKey) {
            usbStats.firstKey = true;
            sendDiag('usb ilk anahtar kare cozucuye verildi: ' + (buf.byteLength - 9) + ' bayt');
          }
        } catch (e) {
          usbOnDecodeError(s, d, e);
        }
      }

      function usbOnDecoded(s, frame) {
        if (usbV !== s || !s.writer) { frame.close(); return; }
        usbStats.decoded++;
        if (!s.decodedAt) s.decodedAt = performance.now();
        if (!usbStats.firstDecoded) {
          usbStats.firstDecoded = true;
          sendDiag('usb ilk kare cozuldu: ' + frame.codedWidth + 'x' + frame.codedHeight + ' ' + (frame.format || '?') +
            ' · mod ' + USB_MODES[usbModeIdx] + (usbHwBadSaved ? ' (donanim cozucusu bu tahtada bozuk, hatirlandi)' : ''));
          if (usbHwFailedNow && USB_MODES[usbModeIdx] === 'prefer-software' && !usbHwBadSaved) {
            try { localStorage.setItem(USB_HW_BAD_KEY, '1'); usbHwBadSaved = true; } catch (_) {}
          }
        }
        const t0 = s.submitAt.get(frame.timestamp);
        if (t0 !== undefined) {
          usbStats.decodeMsSum += performance.now() - t0;
          usbStats.decodeN++;
          s.submitAt.delete(frame.timestamp);
        }
        if (s.writes > 1) { usbStats.dropped++; frame.close(); return; }
        s.writes++;
        const firstFrame = video.videoWidth === 0;
        s.writer.write(frame).then(() => { s.writes--; }, (e) => {
          s.writes--;
          if (!s.writeErrLogged) {
            s.writeErrLogged = true;
            sendDiag('usb kare videoya yazilamadi: ' + (e && e.name) + ' ' + (e && e.message));
          }
        });
        if (firstFrame) setTimeout(onVideoDimensionsReady, 60);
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
        if (startUsbVideo()) return;
        const now = performance.now();
        if (!force && (now - lastWebRtcRequestAt) < 1800) {
          return;
        }
        lastWebRtcRequestAt = now;
        sendJson({ type: 'webrtc_ready' });
      }

      function setupPeerConnection() {
        detachDataChannel();
        if (pc) {
          try { pc.close(); } catch (_) {}
        }
        remoteDescSet = false;
        pendingRemoteIceCandidates = [];
        pc = new RTCPeerConnection({ iceServers: [] });

        pc.ondatachannel = (event) => {
          if (event.channel && event.channel.label === 'ekrancast') {
            attachDataChannel(event.channel);
          }
        };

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
          sendDiag('webrtc ' + pc.connectionState);
          if (pc.connectionState === 'connected') {
            connBadge.className = 'badge live';
            connText.textContent = transportLabel();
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
            if (usbVideoActive()) break; // goruntu USB kablodan geliyor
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
          case 'auth_pending': {
            showAuthOverlay(
              'Tablette onay bekleniyor...',
              'Tabletteki EkranCast penceresinde "İzin ver" düğmesine dokunun.',
              true
            );
            break;
          }
          case 'auth_ok': {
            if (msg.j) {
              try { authTokenStore().setItem(AUTH_TOKEN_KEY, String(msg.j)); } catch (_) {}
            }
            // Jeton her giriste gelir; "Onay alindi" yalnizca tablette gercekten onaylaninca gosterilir.
            if (msg.onay) showAuthOverlay('Tablete Bağlanılıyor...', 'Onay alındı.', true);
            break;
          }
          case 'auth_denied': {
            authDenied = true;
            let reasonText = 'Tablet bağlantıyı reddetti. Yeniden denemek için sayfayı yenileyin.';
            if (msg.reason === 'zaman_asimi') reasonText = 'Tabletten yanıt gelmedi. Yeniden denemek için sayfayı yenileyin.';
            else if (msg.reason === 'cok_fazla_istek') reasonText = 'Çok sık denendi. Bir dakika bekleyip sayfayı yenileyin.';
            else if (msg.reason === 'mesgul') reasonText = 'Tablette bekleyen başka bağlantı istekleri var. Biraz sonra sayfayı yenileyin.';
            else if (msg.reason === 'atildi') {
              reasonText = 'Yeniden izlemek için sayfayı yenileyin; tablette yeniden izin istenir.';
              try { stopUsbVideo(); } catch (_) {}
            }
            showAuthOverlay(msg.reason === 'atildi' ? 'Tablet bu tahtayı yayından çıkardı' : 'Bağlantıya izin verilmedi', reasonText, false);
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
            if (Number(msg.resolutionScale) > 0) usbLastScale = Number(msg.resolutionScale);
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
            if (!diagReady) diagOnRegistered();
            sendBoardTablets();
            applyBroadcastStatusUi(msg.status || 'READY');
            break;
          }
          case 'tablet_screen': {
            isTabletScreenOff = (msg.on === false);
            applyBroadcastStatusUi(currentBroadcastStatus);
            break;
          }
          case 'lan_address': {
            usbLanFallbackSet(msg);
            break;
          }
          case 'tahta_ad': {
            saveBoardName(typeof msg.ad === 'string' ? msg.ad.slice(0, 16) : '');
            break;
          }
          case 'usb_host': {
            if (msg.on === true) usbReturnFromWifi();
            break;
          }
          case 'canvas_snapshot':
          case 'stroke_start':
          case 'stroke_point':
          case 'stroke_points':
          case 'stroke_end':
          case 'stroke_set':
          case 'stroke_erase':
          case 'canvas_clear':
          case 'ink_mirror':
          case 'board_clear':
          case 'layer_clear': {
            ink.onMessage(msg);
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
          stopUsbVideo();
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

      // Tahta kimligi ve sinif adi (9B ...): tablet bu tahtayi tanisin, onay sorusunda ve listede adiyla gostersin.
      // Kimlik bu tarayicida gizli saklanir. Site (caqlayan.com.tr/baglan) kendi kalici kimligini #t= ile ya da
      // koprü cercevesinde window.EKRANCAST_TAHTA ile verir; o varsa o kullanilir. Ad tabletten gelir (tahta_ad).
      // Kimlik yalnizca etikettir, baglanti iznini etkilemez.
      const BOARD_ID_KEY = 'ekrancast_tahta';
      const BOARD_NAME_KEY = 'ekrancast_tahta_ad';
      let boardIdCache = null;

      function isBoardId(v) {
        return typeof v === 'string' && v.length === 32 && !/[^0-9a-f]/.test(v);
      }

      function boardStore() {
        try {
          const st = window.localStorage;
          st.getItem(BOARD_ID_KEY);
          return st;
        } catch (_) {
          return null;
        }
      }

      function boardId() {
        if (boardIdCache) return boardIdCache;
        const m = /(?:^#|&)t=([0-9a-f]{32})/.exec(location.hash || '');
        const injected = window.EKRANCAST_TAHTA ? window.EKRANCAST_TAHTA.t : null;
        const st = boardStore();
        let id = m ? m[1] : (isBoardId(injected) ? injected : null);
        if (!id && st) {
          let saved = null;
          try { saved = st.getItem(BOARD_ID_KEY); } catch (_) {}
          if (isBoardId(saved)) id = saved;
        }
        if (!id && st && window.crypto && crypto.getRandomValues) {
          const bytes = new Uint8Array(16);
          crypto.getRandomValues(bytes);
          id = Array.prototype.map.call(bytes, (x) => (x < 16 ? '0' : '') + x.toString(16)).join('');
        }
        if (id && st) {
          try { st.setItem(BOARD_ID_KEY, id); } catch (_) {}
        }
        boardIdCache = id;
        return id;
      }

      function boardName() {
        const st = boardStore();
        let n = null;
        if (st) {
          try { n = st.getItem(BOARD_NAME_KEY); } catch (_) {}
        }
        if (!n && window.EKRANCAST_TAHTA && typeof window.EKRANCAST_TAHTA.ad === 'string') n = window.EKRANCAST_TAHTA.ad;
        return n ? String(n).slice(0, 16) : null;
      }

      function saveBoardName(ad) {
        const st = boardStore();
        if (!st) return;
        try {
          if (ad) st.setItem(BOARD_NAME_KEY, ad);
          else st.removeItem(BOARD_NAME_KEY);
        } catch (_) {}
      }

      // Tahtanin hatirladigi tabletler (#h= ya da window.EKRANCAST_TAHTA.h): base64url(JSON [{k, a}]).
      // Tablete bildirilir; tablet "Bu tahtada hatirlanan tabletler" listesini gosterir, silme oradan yapilir.
      const BOARD_TABLETS_KEY = 'ekrancast_tahta_h';
      let boardTabletsRaw = null;
      let boardTabletsSent = false;

      function decodeBoardTablets(raw) {
        if (typeof raw !== 'string' || !raw || raw.length > 6000 || /[^A-Za-z0-9_-]/.test(raw)) return null;
        try {
          let b64 = raw.replace(/-/g, '+').replace(/_/g, '/');
          while (b64.length % 4) b64 += '=';
          const bin = atob(b64);
          const text = decodeURIComponent(escape(bin));
          const arr = JSON.parse(text);
          if (!Array.isArray(arr)) return null;
          const out = [];
          for (let i = 0; i < arr.length && out.length < 20; i++) {
            const o = arr[i];
            if (!o || typeof o.k !== 'string' || !/^[0-9a-f]{12}/.test(o.k) || o.k.length !== 12) continue;
            out.push({ k: o.k, a: typeof o.a === 'string' ? o.a.slice(0, 40) : '' });
          }
          return out;
        } catch (_) {
          return null;
        }
      }

      function readBoardTablets() {
        const m = /(?:^#|&)h=([A-Za-z0-9_-]+)/.exec(location.hash || '');
        const injected = window.EKRANCAST_TAHTA && typeof window.EKRANCAST_TAHTA.h === 'string' ? window.EKRANCAST_TAHTA.h : null;
        let raw = m ? m[1] : injected;
        if (raw && decodeBoardTablets(raw)) {
          try { sessionStorage.setItem(BOARD_TABLETS_KEY, raw); } catch (_) {}
        } else {
          raw = null;
          try { raw = sessionStorage.getItem(BOARD_TABLETS_KEY); } catch (_) {}
          if (raw && !decodeBoardTablets(raw)) raw = null;
        }
        boardTabletsRaw = raw;
      }

      function sendBoardTablets() {
        if (boardTabletsSent || !boardTabletsRaw) return;
        const liste = decodeBoardTablets(boardTabletsRaw);
        if (!liste) return;
        boardTabletsSent = true;
        try { wsSendText(JSON.stringify({ type: 'tahta_tabletler', liste: liste })); } catch (_) {}
      }

      // Adres cubugu temizlenmeden once okunur (#t=, #h=).
      boardId();
      readBoardTablets();

      // Tahta kimligi baska adrese (USB <-> Wi-Fi) gecerken de tasinir: ayni tahta iki kez sayilmaz.
      function boardIdPart() {
        const id = boardId();
        return (id ? '&t=' + id : '') + (boardTabletsRaw ? '&h=' + boardTabletsRaw : '');
      }

      let hasDisconnectedOnce = false;
      const AUTH_TOKEN_KEY = 'ekrancast_j';
      const ACCESS_KEY_KEY = 'ekrancast_a';
      let authDenied = false;

      // Site karekod/kodla yonlendirirken tabletin erisim anahtarini adrese #a= ile ekler; elle yazilan adreste
      // anahtar yoktur, tablette onay istenir ve onaylaninca verilen jeton bu sekme icin saklanir.
      // Anahtar bu sekmeye saklanip adres cubugundan silinir: tahtada adres gorunse de anahtar gorunmez.
      // USB kablo (localhost) sayfasinda onay jetonu sekmeler arasi saklanir: tahtadaki program kablo her takildiginda
      // tarayiciyi yeniden acar, tablet uygulamasi acik kaldikca yeniden onay istenmez. Agdan acilan sayfada sekmeye ozel.
      function authTokenStore() {
        return IS_LOCALHOST ? localStorage : sessionStorage;
      }

      function buildWsUrl() {
        if (window.EKRANCAST_WS_URL) return window.EKRANCAST_WS_URL;
        const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
        const params = [];
        // USB<->Wi-Fi gecisinde sayfa tahtanin jetonunu #j= ile tasir: tablet ayni tahtayi tanir, yeniden onay sormaz.
        const tokenMatch = /(?:^#|&)j=([0-9a-f]{32})/.exec(location.hash || '');
        if (tokenMatch) {
          try { authTokenStore().setItem(AUTH_TOKEN_KEY, tokenMatch[1]); } catch (_) {}
          if (!/(?:^#|&)a=/.test(location.hash || '')) {
            try { history.replaceState(null, '', location.pathname + location.search); } catch (_) {}
          }
        }
        const keyMatch = /(?:^#|&)a=([0-9a-f]{32})/.exec(location.hash || '');
        let accessKey = keyMatch ? keyMatch[1] : null;
        if (accessKey) {
          try { sessionStorage.setItem(ACCESS_KEY_KEY, accessKey); } catch (_) {}
          try { history.replaceState(null, '', location.pathname + location.search); } catch (_) {}
        } else {
          try { accessKey = sessionStorage.getItem(ACCESS_KEY_KEY); } catch (_) {}
        }
        if (accessKey) params.push('a=' + accessKey);
        let token = null;
        try { token = authTokenStore().getItem(AUTH_TOKEN_KEY); } catch (_) {}
        if (token) params.push('j=' + encodeURIComponent(token));
        const bid = boardId();
        if (bid) params.push('t=' + bid);
        const bname = boardName();
        if (bid && bname) params.push('ad=' + encodeURIComponent(bname));
        return proto + '//' + location.host + '/ws' + (params.length ? '?' + params.join('&') : '');
      }

      function showAuthOverlay(titleText, subtitleText, spinning) {
        emptyOverlay.classList.remove('hidden');
        const spinner = document.getElementById('overlaySpinner');
        const badge = document.getElementById('standbySuccessBadge');
        const title = document.getElementById('overlayTitle');
        const subtitle = document.getElementById('overlaySubtitle');
        const hint = document.getElementById('overlayHintBox');
        if (spinner) spinner.style.display = spinning ? 'block' : 'none';
        if (badge) badge.classList.remove('visible');
        if (title) title.textContent = titleText;
        if (subtitle) subtitle.textContent = subtitleText;
        if (hint) hint.classList.remove('visible');
      }

      function connectWebSocket() {
        ws = new WebSocket(buildWsUrl());

        ws.onopen = () => {
          if (hasDisconnectedOnce) {
            hasDisconnectedOnce = false;
            location.reload();
            return;
          }
          if (pingTimer) clearInterval(pingTimer);
          pingTimer = setInterval(() => {
            sendJson({ type: 'ping', ts: Date.now(), rtt: lastRttMs });
            // Ping veri kanalindan giderken koprü bosta kalmasin (site sunucusu bos baglantiyi kapatabilir).
            if (dcReady && Date.now() - lastWsSendAt > 20000) {
              wsSendText(JSON.stringify({ type: 'ka' }));
            }
          }, 1500);
          // Site koprusunde adres parametresi yok: kimlik ilk ileti olarak gider (onaydan once de islenir).
          if (window.EKRANCAST_WS_URL) {
            const bid = boardId();
            if (bid) {
              const hello = { type: 'tahta', t: bid };
              const bname = boardName();
              if (bname) hello.ad = bname;
              try { ws.send(JSON.stringify(hello)); } catch (_) {}
            }
          }
        };

        ws.onmessage = (evt) => {
          if (typeof evt.data === 'string' && evt.data.length < 64 && evt.data.indexOf('"dc_switch"') >= 0) {
            flushDcInbound();
            return;
          }
          dispatchIncoming(evt.data);
        };

        ws.onclose = () => {
          diagReady = false;
          if (authDenied) {
            // Tablet reddetti: kendiliginden yeniden istek gonderilmez (tablete istek yagmasin).
            if (pingTimer) clearInterval(pingTimer);
            connBadge.className = 'badge connecting';
            connText.textContent = 'İzin verilmedi';
            return;
          }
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
          usbConnectionLost();
          setTimeout(reconnectAfterDrop, 1500);
        };
      }

      // Kopukluktan sonra sayfa yenilenir. Yerel ag/USB sayfasi once WebSocket ACMAZ: tableti /health ile yoklar,
      // ulasinca yalnizca yeniler. (Once WebSocket acip hemen yenilemek, tahta onay gerektiriyorsa tablette onay
      // sorusunu bir acip kapatiyordu; ardindan ikinci soru geliyordu.) Site koprusunde eski yol surer.
      function reconnectAfterDrop() {
        if (window.EKRANCAST_WS_URL) { connectWebSocket(); return; }
        if (usbNavigating) return;
        const ctrl = typeof AbortController === 'function' ? new AbortController() : null;
        const timer = setTimeout(() => { if (ctrl) ctrl.abort(); }, 3000);
        fetch('/health?r=' + Date.now(), { cache: 'no-store', signal: ctrl ? ctrl.signal : undefined })
          .then((r) => {
            clearTimeout(timer);
            if (r && r.ok && !usbNavigating) location.reload();
            else setTimeout(reconnectAfterDrop, 1500);
          })
          .catch(() => {
            clearTimeout(timer);
            usbConnectionLost();
            setTimeout(reconnectAfterDrop, 1500);
          });
      }

      // Ders modu: site (caqlayan.com.tr/baglan) tahtayi buraya "tam=1" ile yonlendirdiyse tahtaya ilk dokunusta tam
      // ekrana gecilir (tarayicilar dokunmadan tam ekrana izin vermez). Chrome dokunmatikte izni parmak kalkinca verir
      // (pointerup/touchend), parmak inince (pointerdown) degil; bu yuzden kalkis olaylari dinlenir ve izinli ilk
      // denemeden sonra birakilir (ogretmen tam ekrandan cikarsa sonraki dokunusta yeniden acilmaz). Sayfa yenilense de
      // bu sekme icin hatirlanir. Adres cubugundan silinmeden once okunmali (buildWsUrl adresi temizler).
      (function startLessonMode() {
        if (window.EKRANCAST_WS_URL) return;
        const LESSON_MODE_KEY = 'ekrancast_tam';
        let lessonMode = /(?:^#|&)tam=1/.test(location.hash || '');
        if (lessonMode) {
          try { sessionStorage.setItem(LESSON_MODE_KEY, '1'); } catch (_) {}
        } else {
          try { lessonMode = sessionStorage.getItem(LESSON_MODE_KEY) === '1'; } catch (_) {}
        }
        if (!lessonMode) return;
        const GESTURE_EVENTS = ['pointerup', 'touchend', 'click', 'keydown'];
        const stopListening = () => {
          GESTURE_EVENTS.forEach((type) => document.removeEventListener(type, enterFullscreen, true));
        };
        function enterFullscreen() {
          if (document.fullscreenElement || !document.documentElement.requestFullscreen) {
            stopListening();
            return;
          }
          const activation = navigator.userActivation;
          if (activation && !activation.isActive) return;
          stopListening();
          document.documentElement.requestFullscreen().catch(() => {});
        }
        GESTURE_EVENTS.forEach((type) => document.addEventListener(type, enterFullscreen, true));
      })();

      // USB kablo <-> Wi-Fi: tek pencerede kalinir.
      //  - USB (localhost) sayfasi: tablet Wi-Fi adresini ve anahtari bildirir. Kablo cikinca (ya da bilgisayardaki
      //    program kapaninca) baglanti birkac saniye gelmezse tabletin Wi-Fi adresi yoklanir ve oraya gecilir
      //    ("usb=1" isaretiyle). localhost'tan yerel aga istek tarayicida izin sormaz.
      //  - Bu isaretle acilan Wi-Fi sayfasi: tablet "kablo yeniden takili" deyince localhost'a geri doner.
      //    Bilgisayardaki program acik sayfa gordugu icin yeni pencere acmaz.
      // Isaret adres cubugundan silinmeden once okunmali (buildWsUrl adresi temizler).
      const USB_PAGE_BASE = 'http://localhost:38080/';
      const USB_RETURN_KEY = 'ekrancast_usb_gecis';
      const USB_FALLBACK_AFTER_MS = 3500;
      let usbCameFromCable = false;
      let usbLanFallback = null;
      let usbLostAt = 0;
      let usbLanProbing = false;
      let usbNavigating = false;
      (function readUsbReturnMarker() {
        if (window.EKRANCAST_WS_URL || IS_LOCALHOST) return;
        if (/(?:^#|&)usb=1/.test(location.hash || '')) {
          try { sessionStorage.setItem(USB_RETURN_KEY, '1'); } catch (_) {}
        }
        try { usbCameFromCable = sessionStorage.getItem(USB_RETURN_KEY) === '1'; } catch (_) {}
      })();

      function usbLanFallbackSet(msg) {
        if (!IS_LOCALHOST || window.EKRANCAST_WS_URL) return;
        const ip = String(msg.ip || '');
        const port = Number(msg.port);
        const key = String(msg.key || '');
        if (!/^\d{1,3}(\.\d{1,3}){3}/.test(ip) || !(port >= 1024 && port <= 65535) || !/^[0-9a-f]{32}/.test(key)) return;
        usbLanFallback = { base: 'http://' + ip + ':' + port + '/', key: key };
      }

      function usbAccessKey() {
        try { return sessionStorage.getItem(ACCESS_KEY_KEY); } catch (_) { return null; }
      }

      // Tahtanin tabletteki jetonu adrese eklenir: karsi sayfa ayni tahta sayilir, ikinci tahta gibi onaya dusmez.
      function usbTokenPart() {
        let t = null;
        try { t = authTokenStore().getItem(AUTH_TOKEN_KEY); } catch (_) {}
        return t && t.length === 32 && /^[0-9a-f]{32}/.test(t) ? '&j=' + t : '';
      }

      function usbNavigate(url) {
        if (usbNavigating) return;
        usbNavigating = true;
        showAuthOverlay(url.indexOf(USB_PAGE_BASE) === 0 ? 'USB kabloya geçiliyor…' : 'Kablo çıktı, Wi‑Fi\'ye geçiliyor…',
          'Görüntü birazdan gelir.', true);
        location.replace(url);
      }

      // Wi-Fi sayfasi (kablodan gelmis): kablo yeniden takildi.
      function usbReturnFromWifi() {
        if (IS_LOCALHOST || !usbCameFromCable || window.EKRANCAST_WS_URL) return;
        const key = usbAccessKey();
        usbNavigate(USB_PAGE_BASE + '#' + (key ? 'a=' + key + '&' : '') + 'tam=1' + usbTokenPart() + boardIdPart());
      }

      // USB sayfasi: baglanti koptukca (ws.onclose) cagrilir.
      function usbConnectionLost() {
        if (!IS_LOCALHOST || !usbLanFallback || usbNavigating || window.EKRANCAST_WS_URL) return;
        if (!usbLostAt) usbLostAt = Date.now();
        if (Date.now() - usbLostAt < USB_FALLBACK_AFTER_MS || usbLanProbing) return;
        usbLanProbing = true;
        const target = usbLanFallback;
        const ctrl = typeof AbortController === 'function' ? new AbortController() : null;
        const timer = setTimeout(() => { if (ctrl) ctrl.abort(); }, 2500);
        fetch(target.base + 'health', { mode: 'no-cors', cache: 'no-store', signal: ctrl ? ctrl.signal : undefined })
          .then(() => {
            usbNavigate(target.base + '#a=' + target.key + '&tam=1&usb=1' + usbTokenPart() + boardIdPart());
          })
          .catch(() => {})
          .then(() => { clearTimeout(timer); usbLanProbing = false; });
      }

      // Sagdaki panel (baglanti bilgileri ve ayarlar) gizli baslar; kenardaki "Menu" dugmesiyle acilir.
      // Cift dokunus korumasi ilk "Menu" dokunusunu engellemesin diye sayac sifirlanir.
      topbarToggledAt = -1e9;
      setTopbarHidden(true);
      topbarToggledAt = -1e9;

      fitStageContainer();
      connectWebSocket();
    })();
  </script>
</body>
</html>
  """.trimIndent()
}
