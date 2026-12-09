#!/usr/bin/env bash
# EkranCast USB kurulumu (yonetici yetkisi gerekmez; yalnizca bu kullanicinin klasorune kurar).
set -e

SRC="$(cd "$(dirname "$(readlink -f "$0")")" && pwd)"
DEST="$HOME/.local/share/ekrancast-usb"
APPS="$HOME/.local/share/applications"
AUTOSTART="$HOME/.config/autostart"

echo "EkranCast USB kuruluyor: $DEST"
mkdir -p "$DEST" "$APPS" "$AUTOSTART"
for f in ekrancast-usb.sh ekrancast-kablosuz.py baglan.html qr.js deneme.sh bekle.html ekrancast.png kaldir.sh bt-usb-izni.sh BENIOKU.txt; do
  if [ -f "$SRC/$f" ]; then cp -f "$SRC/$f" "$DEST/"; fi
done
chmod +x "$DEST/ekrancast-usb.sh" "$DEST/deneme.sh" "$DEST/kaldir.sh" "$DEST/bt-usb-izni.sh" 2>/dev/null || true

# Pakette adb varsa (internetsiz kurulum) onu kullan; yoksa Google'dan indir.
if [ -x "$SRC/platform-tools/adb" ]; then
  mkdir -p "$DEST/platform-tools"
  cp -f "$SRC/platform-tools/adb" "$DEST/platform-tools/adb"
  chmod +x "$DEST/platform-tools/adb"
elif [ ! -x "$DEST/platform-tools/adb" ]; then
  "$DEST/ekrancast-usb.sh" --adb-indir || echo "UYARI: adb indirilemedi; program ilk acilista yeniden deneyecek."
fi

# Menu kisayolu
cat > "$APPS/ekrancast-usb.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=EkranCast USB
Comment=Tableti USB kabloyla ya da kablosuz (karekodla) tahtaya bağla
Exec="$DEST/ekrancast-usb.sh"
Icon=$DEST/ekrancast.png
Terminal=false
Categories=Education;Utility;
EOF

# Uygunluk denemesi kisayolu (terminalde calisir, rapor yazar)
cat > "$APPS/ekrancast-usb-deneme.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=EkranCast USB Denemesi
Comment=Tahtanın tableti USB'den görüp görmediğini dener ve rapor yazar
Exec="$DEST/deneme.sh"
Icon=$DEST/ekrancast.png
Terminal=true
Categories=Education;Utility;
EOF

# Oturum acilinca arka plan izleyicisi kendiliginden baslar (kablo takilinca sayfa acilir).
cat > "$AUTOSTART/ekrancast-usb.desktop" <<EOF
[Desktop Entry]
Type=Application
Name=EkranCast USB (arka plan)
Exec="$DEST/ekrancast-usb.sh" --arka
Icon=$DEST/ekrancast.png
Terminal=false
NoDisplay=true
X-GNOME-Autostart-enabled=true
EOF

# Masaustu kisayolu
DESKTOP_DIR="$(xdg-user-dir DESKTOP 2>/dev/null || echo "$HOME/Masaüstü")"
if [ -d "$DESKTOP_DIR" ]; then
  cp -f "$APPS/ekrancast-usb.desktop" "$DESKTOP_DIR/EkranCast USB.desktop"
  chmod +x "$DESKTOP_DIR/EkranCast USB.desktop"
  gio set "$DESKTOP_DIR/EkranCast USB.desktop" metadata::trusted true 2>/dev/null || true
fi

# Izleyiciyi simdi baslat
nohup "$DEST/ekrancast-usb.sh" --arka >/dev/null 2>&1 &

echo
echo "Kurulum tamam."
echo "- Kablo takılınca EkranCast sayfası kendiliğinden açılır (oturum açılınca arka planda çalışır)."
echo "- Kablosuz: Masaüstü/Menü > EkranCast USB > karekodu tabletle okutun (python3 gerekir)."
echo "- Elle açmak için: Masaüstü/Menü > EkranCast USB"
echo "- Sorun olursa: Menü > EkranCast USB Denemesi (rapor yazar)"
echo "- Kaldırmak için: bash \"$DEST/kaldir.sh\""
