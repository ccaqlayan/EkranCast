#!/usr/bin/env bash
# EkranCast USB (Pardus / Linux tahta)
# Tableti USB kabloyla tahtaya baglar: tabletteki EkranCast sunucusunu "adb forward" ile bu bilgisayarin
# localhost:38080 adresine yonlendirir ve tarayicida acar. Goruntu, kalem ve dokunma kablodan gider; ag gerekmez.
#
# Kullanim:
#   ekrancast-usb.sh            Arka plan izleyicisini baslatir (calismiyorsa) ve sayfayi acar.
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
ADB_ZIP_URL="https://dl.google.com/android/repository/platform-tools-latest-linux.zip"
STATE_DIR="${XDG_STATE_HOME:-$HOME/.local/state}/ekrancast-usb"
LOG="$STATE_DIR/kayit.txt"
LOCK="$STATE_DIR/arka.lock"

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
    notify-send -a "EkranCast USB" -i "$DIR/ekrancast.png" "EkranCast USB" "$1" >/dev/null 2>&1 || true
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

open_url() {
  local url="$1" b
  for b in google-chrome google-chrome-stable chromium chromium-browser; do
    if command -v "$b" >/dev/null 2>&1; then
      nohup "$b" --new-window "$url" >/dev/null 2>&1 &
      return 0
    fi
  done
  nohup xdg-open "$url" >/dev/null 2>&1 &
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
  start_wireless_if_needed
  if ! ensure_adb; then
    notify "adb indirilemedi. İnternet bağlantısını kontrol edip programı yeniden açın."
    exit 1
  fi
  "$ADB" start-server >/dev/null 2>&1

  local connected="" last_state="" notified="" fail=0 launched="" line serial st port body
  while true; do
    line="$(first_device)"
    serial="$(echo "$line" | awk '{print $1}')"
    st="$(echo "$line" | awk '{print $2}')"

    if [ -z "$serial" ]; then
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
          if port="$(forward_to_tablet "$serial")"; then
            connected="$serial"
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
            [ -z "$page_open" ] && open_url "$PAGE_URL"
          else
            if [ "$launched" != "$serial" ]; then
              launched="$serial"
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
              fail=0
            fi
          else
            fail=0
          fi
        fi
        ;;
      unauthorized)
        if [ "$notified" != "auth" ]; then
          notified="auth"
          notify "Tablette çıkan 'USB hata ayıklamaya izin verilsin mi?' sorusunu 'Her zaman izin ver' işaretleyerek onaylayın."
        fi
        ;;
      no)
        # "no permissions": bu kullanici USB aygitina erisemiyor (udev izni yok).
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

run_open() {
  start_daemon_if_needed
  if echo "$(health)" | grep -q '"broadcastStatus"'; then
    open_url "$PAGE_URL"
    return
  fi
  # Tablete baglan sayfasi (hatirlanan tabletler + karekod; kablo takilinca USB'ye gecer)
  if start_wireless_if_needed; then
    local i
    for i in 1 2 3 4 5 6 7 8 9 10; do
      if wireless_up; then
        open_url "$WIRELESS_URL"
        return
      fi
      sleep 0.5
    done
    log "Kablosuz yardimci yanit vermedi; bekleme sayfasi aciliyor"
  fi
  open_url "file://$WAIT_PAGE"
}

# ---- Uygunluk denemesi (Asama 0) ----
run_test() {
  local out="$STATE_DIR/deneme-$(date '+%Y%m%d-%H%M%S').txt"
  {
    echo "=== EkranCast USB uygunluk denemesi ==="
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
  if grep -q 'ACIK' "$out"; then
    echo "Tarayicida acilan sayfada yayini baslatip Diger > Performans Olcumu ile 10 sn olcum yapin."
    open_url "$PAGE_URL"
  fi
}

case "${1:-}" in
  --arka) run_daemon ;;
  --deneme) run_test ;;
  --adb-indir) download_adb ;;
  *) run_open ;;
esac
