#!/usr/bin/env bash
# EkranCast Tahta (Pardus / Linux tahta; eski adi EkranCast USB)
# Tableti USB kabloyla tahtaya baglar: tabletteki EkranCast sunucusunu "adb forward" ile bu bilgisayarin
# localhost:38080 adresine yonlendirir ve tarayicida acar. Goruntu, kalem ve dokunma kablodan gider; ag gerekmez.
#
# Kullanim:
#   ekrancast-usb.sh            Arka plan izleyicisini baslatir (calismiyorsa); kablo takili degilse karsilama
#                               penceresini (GTK) acar, pencere acilamazsa tarayicidaki baglan sayfasini.
#   ekrancast-usb.sh --ac ADRES Goruntuyu acar: hizli goruntuleyici (ekrancast-goruntu.py; GStreamer), olmazsa Chrome.
#   ekrancast-usb.sh --chrome ADRES  Goruntuyu her zaman Chrome'da acar (yedek yol; acik goruntuleyiciyi kapatir).
#   ekrancast-usb.sh --arka     Arka plan izleyicisi (oturum acilinca kendiliginden calisir).
#   ekrancast-usb.sh --deneme   Uygunluk denemesi: her adimi yazar, kayit dosyasi birakir.
#   ekrancast-usb.sh --adb-indir  Google'in resmi platform-tools paketinden adb'yi indirir.
#
# Yonetici (sudo) yetkisi gerektirmez. Tablette bir kez: Gelistirici secenekleri > USB hata ayiklama acik,
# Samsung'da Ayarlar > Guvenlik > Otomatik Engelleyici kapali; ilk takista "Bu bilgisayara izin ver" onaylanir.

set -u

DIR="$(cd "$(dirname "$(readlink -f "$0")")" && pwd)"
ADB="${EKRANCAST_ADB:-$DIR/platform-tools/adb}"
APP_ID="com.aistudio.ekrancast.v8k2mp"
LOCAL_PORT="${EKRANCAST_USB_PORT:-38080}"
TABLET_PORTS="8080 8081 8082 8888 9090"
PAGE_URL="http://localhost:${LOCAL_PORT}/#tam=1"
WAIT_PAGE="$DIR/bekle.html"
# Kablosuz baglanti yardimcisi (python3): yalnizca 127.0.0.1'de dinler, "Tablete baglan" sayfasini verir.
WIRELESS="$DIR/ekrancast-kablosuz.py"
WIRELESS_URL="http://127.0.0.1:38081/"
# Karsilama penceresi (python3 + GTK3). Yoksa ya da acilamazsa tarayicidaki baglan sayfasi acilir.
NATIVE="$DIR/ekrancast-tahta.py"
APP_NAME="EkranCast Tahta"
ADB_ZIP_URL="https://dl.google.com/android/repository/platform-tools-latest-linux.zip"
STATE_DIR="${XDG_STATE_HOME:-$HOME/.local/state}/ekrancast-usb"
LOG="$STATE_DIR/kayit.txt"
LOCK="$STATE_DIR/arka.lock"
# Izleyicinin USB durumu (karsilama penceresi gosterir): "durum pid"
USB_STATE="$STATE_DIR/usb-durum"
# Bu dosya varsa goruntu kiosk (tam ekran, cikis Alt+F4) acilir
KIOSK_FLAG="$STATE_DIR/kiosk"
NATIVE_READY="$STATE_DIR/tahta-hazir"
# Hizli goruntuleyici (Asama 2). Hata koduyla kapanirsa ayni adres Chrome'da acilir.
VIEWER="$DIR/ekrancast-goruntu.py"
VIEWER_PID="$STATE_DIR/goruntuleyici.pid"
# Bu dosya varsa goruntu hep Chrome'da acilir (karsilama penceresi > Ayarlar)
CHROME_FLAG="$STATE_DIR/chrome"

# Kendi adb sunucumuz (5038): baska bir programin (or. CastSlate) adb'siyle surum kavgasi olmasin.
export ANDROID_ADB_SERVER_PORT="${ANDROID_ADB_SERVER_PORT:-5038}"

mkdir -p "$STATE_DIR"

log() {
  echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG"
  # Kayit dosyasi buyumesin
  if [ "$(wc -c < "$LOG" 2>/dev/null || echo 0)" -gt 400000 ]; then
    tail -n 2000 "$LOG" > "$LOG.tmp" && mv "$LOG.tmp" "$LOG"
  fi
}

notify() {
  log "BILDIRIM: $1"
  if command -v notify-send >/dev/null 2>&1; then
    notify-send -a "$APP_NAME" -i "$DIR/ekrancast.png" "$APP_NAME" "$1" >/dev/null 2>&1 || true
  fi
}

http_get() {
  if command -v curl >/dev/null 2>&1; then
    curl -fs --max-time 2 "$1" 2>/dev/null
  elif command -v wget >/dev/null 2>&1; then
    wget -q -T 2 -O - "$1" 2>/dev/null
  elif command -v python3 >/dev/null 2>&1; then
    python3 - "$1" <<'PY' 2>/dev/null
import sys, urllib.request
print(urllib.request.urlopen(sys.argv[1], timeout=2).read().decode())
PY
  else
    return 1
  fi
}

download_adb() {
  local tmp
  tmp="$(mktemp -d)" || return 1
  echo "adb indiriliyor: $ADB_ZIP_URL"
  if command -v curl >/dev/null 2>&1; then
    curl -fL --max-time 300 -o "$tmp/pt.zip" "$ADB_ZIP_URL" || { rm -rf "$tmp"; return 1; }
  elif command -v wget >/dev/null 2>&1; then
    wget -q -T 60 -O "$tmp/pt.zip" "$ADB_ZIP_URL" || { rm -rf "$tmp"; return 1; }
  else
    echo "curl ya da wget bulunamadi."
    rm -rf "$tmp"
    return 1
  fi
  if command -v unzip >/dev/null 2>&1; then
    unzip -q -o "$tmp/pt.zip" 'platform-tools/adb' -d "$DIR" || { rm -rf "$tmp"; return 1; }
  elif command -v python3 >/dev/null 2>&1; then
    python3 -c 'import sys,zipfile; zipfile.ZipFile(sys.argv[1]).extract("platform-tools/adb", sys.argv[2])' \
      "$tmp/pt.zip" "$DIR" || { rm -rf "$tmp"; return 1; }
  else
    echo "unzip ya da python3 bulunamadi."
    rm -rf "$tmp"
    return 1
  fi
  chmod +x "$ADB"
  rm -rf "$tmp"
  echo "adb hazir: $("$ADB" version 2>/dev/null | head -n 1)"
}

ensure_adb() {
  [ -x "$ADB" ] && return 0
  download_adb >> "$LOG" 2>&1 || return 1
}

# Chrome'un uygulama penceresi (adres cubugu yok) ya da kiosk. Tarayici sayfalari (baglan, bekle) normal pencerede.
open_url() {
  local url="$1" mode="${2:-app}" b
  for b in google-chrome google-chrome-stable chromium chromium-browser; do
    if command -v "$b" >/dev/null 2>&1; then
      if [ "$mode" = "app" ] && [ -f "$KIOSK_FLAG" ]; then
        nohup "$b" --kiosk "$url" >/dev/null 2>&1 &
      elif [ "$mode" = "app" ]; then
        nohup "$b" --app="$url" >/dev/null 2>&1 &
      else
        nohup "$b" --new-window "$url" >/dev/null 2>&1 &
      fi
      return 0
    fi
  done
  nohup xdg-open "$url" >/dev/null 2>&1 &
}

# Hizli goruntuleyici calisiyor mu? (pid dosyasini goruntuleyici yazar, kapanirken siler)
viewer_running() {
  local pid
  pid="$(cat "$VIEWER_PID" 2>/dev/null)"
  [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && grep -q 'ekrancast-goruntu' "/proc/$pid/cmdline" 2>/dev/null
}

stop_viewer() {
  local pid i
  viewer_running || return 0
  pid="$(cat "$VIEWER_PID" 2>/dev/null)"
  kill "$pid" 2>/dev/null
  for i in 1 2 3 4 5 6 7 8 9 10; do
    kill -0 "$pid" 2>/dev/null || return 0
    sleep 0.2
  done
  kill -9 "$pid" 2>/dev/null
}

# Goruntuyu ac: hizli goruntuleyici; yoksa, ayar Chrome ise ya da goruntuleyici kendi hata koduyla kapanirsa Chrome.
# Bilerek kapatilan goruntuleyici (TERM/KILL/INT: 143/137/130) Chrome acmaz; cokme (139 vb.) acar.
open_view() {
  local url="$1"
  if [ -f "$CHROME_FLAG" ] || [ ! -f "$VIEWER" ] || ! command -v python3 >/dev/null 2>&1; then
    open_url "$url"
    return 0
  fi
  stop_viewer
  (
    python3 "$VIEWER" "$url" >> "$LOG" 2>&1
    rc=$?
    case "$rc" in
      0|130|137|143) ;;
      *)
        log "Hizli goruntuleyici kod $rc ile kapandi; Chrome'da aciliyor"
        case "$rc" in
          2) notify "Hızlı görüntüleyici bu tahtada çalışamadı; görüntü Chrome'da açıldı." ;;
          4) notify "Tablet uygulaması eski; görüntü Chrome'da açıldı. Tableti güncelleyin." ;;
          *) notify "Hızlı görüntüleyici kapandı; görüntü Chrome'da açıldı." ;;
        esac
        open_url "$url"
        ;;
    esac
  ) </dev/null >/dev/null 2>&1 &
  disown 2>/dev/null || true
}

# Karsilama penceresinin gosterdigi USB durumu; yalnizca degisince yazilir.
USB_STATE_LAST=""
usb_state() {
  [ "$1" = "$USB_STATE_LAST" ] && return 0
  USB_STATE_LAST="$1"
  echo "$1 $$" > "$USB_STATE.tmp" 2>/dev/null && mv -f "$USB_STATE.tmp" "$USB_STATE" 2>/dev/null
}

# Ilk satirdaki cihaz: "SERI DURUM"
first_device() {
  "$ADB" devices 2>/dev/null | sed -n '2,$p' | grep -v '^[[:space:]]*$' | head -n 1
}

health() {
  http_get "http://127.0.0.1:${LOCAL_PORT}/health"
}

# Tabletin hangi portta calistigini bulur ve yonlendirmeyi kurar. Basarirsa portu yazar.
forward_to_tablet() {
  local serial="$1" p body
  for p in $TABLET_PORTS; do
    "$ADB" -s "$serial" forward "tcp:${LOCAL_PORT}" "tcp:${p}" >/dev/null 2>&1 || continue
    body="$(health)"
    if echo "$body" | grep -q '"broadcastStatus"'; then
      echo "$p"
      return 0
    fi
  done
  "$ADB" -s "$serial" forward --remove "tcp:${LOCAL_PORT}" >/dev/null 2>&1
  return 1
}

launch_app_on_tablet() {
  "$ADB" -s "$1" shell monkey -p "$APP_ID" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
}

other_adb_users() {
  pgrep -fa 'CastSlateHost' 2>/dev/null | head -n 1
}

run_daemon() {
  exec 9>> "$LOCK"
  if ! flock -n 9; then
    exit 0 # zaten calisiyor
  fi
  log "Arka plan izleyicisi basladi (yerel port ${LOCAL_PORT})"
  # Izleyici neden kapandi? Karsilama penceresi "USB izleyicisi calismiyor" gosterirse nedeni kayitta olsun.
  trap 'log "Arka plan izleyicisi kapandi (cikis kodu $?)"' EXIT
  trap 'log "Arka plan izleyicisi TERM sinyaliyle durduruldu"; exit 143' TERM
  trap 'log "Arka plan izleyicisi INT sinyaliyle durduruldu"; exit 130' INT
  start_wireless_if_needed
  if ! ensure_adb; then
    log "adb hazirlanamadi (indirme ya da acma basarisiz); izleyici duruyor"
    # Karsilama penceresinin kendiliginden yeniden baslattigi izleyici derste ekrana tekrar tekrar bildirim cikarmasin.
    [ "${EKRANCAST_OTOMATIK:-}" = "1" ] || notify "adb indirilemedi. İnternet bağlantısını kontrol edip programı yeniden açın."
    exit 1
  fi
  "$ADB" start-server >/dev/null 2>&1
  usb_state yok

  local connected="" last_state="" notified="" fail=0 launched="" line serial st port body
  while true; do
    line="$(first_device)"
    serial="$(echo "$line" | awk '{print $1}')"
    st="$(echo "$line" | awk '{print $2}')"

    if [ -z "$serial" ]; then
      usb_state yok
      if [ -n "$connected" ]; then
        log "Kablo cikti ($connected)"
        "$ADB" forward --remove "tcp:${LOCAL_PORT}" >/dev/null 2>&1
        connected=""
      fi
      last_state=""
      notified=""
      launched=""
      sleep 1
      continue
    fi

    case "$st" in
      device)
        if [ -z "$connected" ]; then
          usb_state baglaniyor
          if port="$(forward_to_tablet "$serial")"; then
            connected="$serial"
            usb_state bagli
            fail=0
            log "Baglandi: $serial -> tablet portu $port"
            notify "Tablet USB kabloyla bağlandı."
            # Acik bir sayfa yoksa tarayiciyi ac. Acik sekme kendiliginden yeniden baglanir; kablo cikinca Wi-Fi'ye
            # gecmis sayfa da (EkranCast 1.0.31+) kablo takilinca buraya doner. Gecip baglanmasi birkac saniye
            # surebilir: 10 sn boyunca saniyede bir bakilir, yeni pencere yalnizca hic sayfa yoksa acilir.
            page_open=""
            for _ in 1 2 3 4 5 6 7 8 9 10; do
              sleep 1
              if health | grep -q '"usbViewers":[1-9]'; then
                page_open=1
                break
              fi
            done
            [ -z "$page_open" ] && ! viewer_running && open_view "$PAGE_URL"
          else
            if [ "$launched" != "$serial" ]; then
              launched="$serial"
              usb_state uygulama
              log "EkranCast yanit vermiyor; tablette uygulama aciliyor"
              notify "Tablette EkranCast açılıyor…"
              launch_app_on_tablet "$serial"
              sleep 3
            elif [ "$notified" != "app" ]; then
              notified="app"
              notify "Tablette EkranCast uygulamasını açın."
            fi
          fi
        else
          # Bagli: tablet uygulamasi yeniden baslarsa (baska port) yonlendirme yenilenir.
          if [ -z "$(health)" ]; then
            fail=$((fail + 1))
            if [ "$fail" -ge 3 ]; then
              log "Tunel yanit vermiyor; yeniden kuruluyor"
              connected=""
              usb_state baglaniyor
              fail=0
            fi
          else
            fail=0
          fi
        fi
        ;;
      unauthorized)
        usb_state izin
        if [ "$notified" != "auth" ]; then
          notified="auth"
          notify "Tablette çıkan 'USB hata ayıklamaya izin verilsin mi?' sorusunu 'Her zaman izin ver' işaretleyerek onaylayın."
        fi
        ;;
      no)
        # "no permissions": bu kullanici USB aygitina erisemiyor (udev izni yok).
        usb_state yetki
        if [ "$notified" != "perm" ]; then
          notified="perm"
          notify "Bu kullanıcının USB izni yok. BT sorumlusu bir kez 'bt-usb-izni.sh' betiğini yönetici olarak çalıştırmalı."
        fi
        ;;
      *)
        if [ "$st" != "$last_state" ]; then
          log "Cihaz durumu: $st"
        fi
        ;;
    esac
    last_state="$st"
    sleep 1
  done
}

wireless_up() {
  http_get "${WIRELESS_URL}api/durum" 2>/dev/null | grep -q '"tahta"'
}

# Kablosuz yardimci calismiyorsa baslatir (python3 yoksa sessizce gecer: USB yine calisir).
start_wireless_if_needed() {
  command -v python3 >/dev/null 2>&1 || return 1
  [ -f "$WIRELESS" ] || return 1
  if ! (echo > /dev/tcp/127.0.0.1/38081) 2>/dev/null; then
    nohup python3 "$WIRELESS" >/dev/null 2>&1 &
    log "Kablosuz yardimci baslatildi"
  fi
  return 0
}

start_daemon_if_needed() {
  # Kilit bossa izleyici calismiyor demektir (alt kabuk kilidi alip hemen birakir).
  if ( flock -n 9 ) 9>> "$LOCK" 2>/dev/null; then
    nohup "$DIR/ekrancast-usb.sh" --arka >/dev/null 2>&1 &
    sleep 1
  fi
}

# Karsilama penceresini acar. Pencere hazir isaretini birakirsa 0; acilamazsa (GTK yok, cokme) 1.
launch_native() {
  [ -f "$NATIVE" ] || return 1
  local start pid i
  start="$(date +%s)"
  nohup python3 "$NATIVE" >> "$LOG" 2>&1 &
  pid=$!
  for i in $(seq 1 40); do
    sleep 0.5
    if [ -f "$NATIVE_READY" ] && [ "$(stat -c %Y "$NATIVE_READY" 2>/dev/null || echo 0)" -ge "$start" ]; then
      return 0
    fi
    if ! kill -0 "$pid" 2>/dev/null; then
      # Pencere zaten aciksa ikinci kopya onu one getirip hemen cikar (hazir isareti yenilenir).
      sleep 0.3
      if [ -f "$NATIVE_READY" ] && [ "$(stat -c %Y "$NATIVE_READY" 2>/dev/null || echo 0)" -ge "$start" ]; then
        return 0
      fi
      log "Karsilama penceresi acilamadi; tarayicidaki baglan sayfasi aciliyor"
      return 1
    fi
  done
  return 0 # yavas tahta: pencere hala aciliyor
}

run_open() {
  start_daemon_if_needed
  # Kablo takili ve goruntu sayfasi kapaliysa dogrudan goruntu acilir.
  local h
  h="$(health)"
  if echo "$h" | grep -q '"broadcastStatus"' && ! echo "$h" | grep -q '"usbViewers":[1-9]' && ! viewer_running; then
    open_view "$PAGE_URL"
    return
  fi
  if start_wireless_if_needed; then
    launch_native && return
    # Tablete baglan sayfasi (hatirlanan tabletler + karekod; kablo takilinca USB'ye gecer)
    local i
    for i in 1 2 3 4 5 6 7 8 9 10; do
      if wireless_up; then
        open_url "$WIRELESS_URL" page
        return
      fi
      sleep 0.5
    done
    log "Kablosuz yardimci yanit vermedi; bekleme sayfasi aciliyor"
  fi
  open_url "file://$WAIT_PAGE" page
}

# Karsilama penceresinden: goruntuyu ac (yalnizca http adresleri).
run_ac() {
  case "${1:-}" in
    http://*) open_view "$1" ;;
    *) echo "Gecersiz adres" >&2; return 1 ;;
  esac
}

# Yedek yol: goruntuyu Chrome'da ac (acik hizli goruntuleyici koltugu bosaltsin diye once kapatilir).
run_chrome() {
  case "${1:-}" in
    http://*) stop_viewer; open_url "$1" ;;
    *) echo "Gecersiz adres" >&2; return 1 ;;
  esac
}

# Hizli goruntuleyici (Asama 2) icin tahtadaki kutuphaneler. Yalnizca okur, bir sey kurmaz.
probe_native() {
  echo "-- Yerel pencere ve goruntu kutuphaneleri (Asama 2 yoklamasi)"
  echo "Masaustu: ${XDG_CURRENT_DESKTOP:-?}  Oturum: ${XDG_SESSION_TYPE:-?}"
  if ! command -v python3 >/dev/null 2>&1; then
    echo "python3: YOK"
    return
  fi
  python3 - <<'PY' 2>&1
import sys
print("python3: %d.%d.%d" % sys.version_info[:3])
try:
    import gi
    print("python3-gi: var (%s)" % getattr(gi, "__version__", "?"))
except Exception as e:
    print("python3-gi: YOK (%s)" % e)
    gi = None
if gi:
    try:
        gi.require_version("Gtk", "3.0")
        from gi.repository import Gtk
        print("GTK: %d.%d.%d" % (Gtk.get_major_version(), Gtk.get_minor_version(), Gtk.get_micro_version()))
    except Exception as e:
        print("GTK 3: YOK (%s)" % e)
    try:
        gi.require_version("Gst", "1.0")
        from gi.repository import Gst
        Gst.init(None)
        print("GStreamer: %s" % Gst.version_string())
        for ad in ["appsrc", "h264parse", "avdec_h264", "vaapih264dec", "vah264dec", "openh264dec", "v4l2h264dec",
                   "videoconvert", "xvimagesink", "glimagesink", "gtksink", "gtkglsink", "ximagesink",
                   "audioconvert", "audioresample", "pulsesink", "alsasink"]:
            print("  %-14s %s" % (ad, "var" if Gst.ElementFactory.find(ad) else "YOK"))
    except Exception as e:
        print("GStreamer (python): YOK (%s)" % e)
try:
    import tkinter
    print("tkinter: var")
except Exception:
    print("tkinter: YOK")
PY
  echo "-- Hizli goruntuleyici"
  if [ -f "$CHROME_FLAG" ]; then
    echo "Ayar: goruntu hep Chrome'da aciliyor (karsilama penceresi > Ayarlar)"
  fi
  if [ -f "$VIEWER" ]; then
    timeout 20 python3 "$VIEWER" --hat-sinama 2>&1
  else
    echo "ekrancast-goruntu.py: YOK"
  fi
  echo "Ses araclari: pacat=$(command -v pacat >/dev/null && echo var || echo yok) aplay=$(command -v aplay >/dev/null && echo var || echo yok)"
  echo "libavcodec: $({ /sbin/ldconfig -p 2>/dev/null || ldconfig -p 2>/dev/null; } | grep -c 'libavcodec.so') kayit"
  echo "VA-API: $(ls /usr/lib/x86_64-linux-gnu/dri/ 2>/dev/null | grep -c '_drv_video.so') surucu"
  if command -v lspci >/dev/null 2>&1; then
    echo "Ekran karti: $(lspci 2>/dev/null | grep -iE 'vga|3d|display' | head -n 2 | tr '\n' ' ')"
  fi
  echo
}

# ---- Uygunluk denemesi (Asama 0) ----
run_test() {
  local out="$STATE_DIR/deneme-$(date '+%Y%m%d-%H%M%S').txt"
  {
    echo "=== EkranCast Tahta uygunluk denemesi ==="
    date
    echo
    echo "-- Sistem"
    (. /etc/os-release 2>/dev/null && echo "$PRETTY_NAME") || uname -a
    echo "Kullanici: $(id -un)  Gruplar: $(id -Gn)"
    for b in google-chrome google-chrome-stable chromium chromium-browser; do
      command -v "$b" >/dev/null 2>&1 && echo "Tarayici: $("$b" --version 2>/dev/null)"
    done
    echo "Araclar: curl=$(command -v curl >/dev/null && echo var || echo yok) wget=$(command -v wget >/dev/null && echo var || echo yok) unzip=$(command -v unzip >/dev/null && echo var || echo yok) python3=$(command -v python3 >/dev/null && echo var || echo yok) notify-send=$(command -v notify-send >/dev/null && echo var || echo yok)"
    echo "USB izin kurallari: $(ls /etc/udev/rules.d/ /lib/udev/rules.d/ /usr/lib/udev/rules.d/ 2>/dev/null | grep -iE 'android|adb|mtp|uaccess' | tr '\n' ' ')"
    other="$(other_adb_users)"
    [ -n "$other" ] && echo "UYARI: CastSlate calisiyor; iki program ayni tableti ayni anda kullanamaz: $other"
    echo
    probe_native
    echo "-- adb"
    if ensure_adb; then
      "$ADB" version | head -n 1
    else
      echo "HATA: adb indirilemedi (internet?). Ayrintilar: $LOG"
    fi
    if command -v lsusb >/dev/null 2>&1; then
      echo "USB aygitlari (Samsung/Android):"
      lsusb | grep -iE '04e8|samsung|android|google' || echo "  (bulunamadi - kablo takili mi? veri kablosu mu?)"
    fi
    "$ADB" start-server >/dev/null 2>&1
    sleep 1
    echo "adb devices -l:"
    "$ADB" devices -l
    line="$(first_device)"
    serial="$(echo "$line" | awk '{print $1}')"
    st="$(echo "$line" | awk '{print $2}')"
    echo
    case "$st" in
      device)
        echo "SONUC: Tablet goruldu ve izin var (device)."
        echo "Tablet: $("$ADB" -s "$serial" shell getprop ro.product.model 2>/dev/null | tr -d '\r') / Android $("$ADB" -s "$serial" shell getprop ro.build.version.release 2>/dev/null | tr -d '\r')"
        if port="$(forward_to_tablet "$serial")"; then
          echo "Tunel: localhost:${LOCAL_PORT} -> tablet:${port}  ACIK"
          echo "Saglik: $(health)"
        else
          echo "EkranCast yanit vermedi; tablette aciliyor..."
          launch_app_on_tablet "$serial"
          sleep 4
          if port="$(forward_to_tablet "$serial")"; then
            echo "Tunel: localhost:${LOCAL_PORT} -> tablet:${port}  ACIK"
            echo "Saglik: $(health)"
          else
            echo "HATA: Tablette EkranCast'e ulasilamadi. Uygulamayi acip denemeyi yineleyin."
          fi
        fi
        ;;
      unauthorized)
        echo "SONUC: Tablet goruldu ama izin bekleniyor. Tablette 'USB hata ayiklamaya izin ver' sorusunu onaylayip denemeyi yineleyin."
        ;;
      no)
        echo "SONUC: 'no permissions' - bu kullanicinin USB izni yok. BT sorumlusu bir kez 'sudo bash bt-usb-izni.sh' calistirmali."
        ;;
      "")
        echo "SONUC: Tablet gorulmedi. Kontrol: veri kablosu, tablette USB hata ayiklama acik, Otomatik Engelleyici kapali."
        ;;
      *)
        echo "SONUC: Beklenmeyen durum: $st"
        ;;
    esac
  } 2>&1 | tee "$out"
  echo
  echo "Bu rapor kaydedildi: $out"
  if [ "${EKRANCAST_DENEME_SAYFA:-1}" != "0" ] && grep -q 'ACIK' "$out"; then
    echo "Tarayicida acilan sayfada yayini baslatip Diger > Performans Olcumu ile 10 sn olcum yapin."
    open_url "$PAGE_URL"
  fi
}

case "${1:-}" in
  --arka) run_daemon ;;
  --deneme) run_test ;;
  --adb-indir) download_adb ;;
  --ac) run_ac "${2:-}" ;;
  --chrome) run_chrome "${2:-}" ;;
  *) run_open ;;
esac
