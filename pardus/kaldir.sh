#!/usr/bin/env bash
# EkranCast Tahta'yi (eski adi EkranCast USB) kaldirir (yalnizca bu kullanicinin dosyalari).
DEST="$HOME/.local/share/ekrancast-usb"
export ANDROID_ADB_SERVER_PORT=5038

pkill -f "ekrancast-usb.sh --arka" 2>/dev/null
pkill -f "ekrancast-kablosuz.py" 2>/dev/null
pkill -f "ekrancast-tahta.py" 2>/dev/null
pkill -f "ekrancast-goruntu.py" 2>/dev/null
rm -f "$HOME/.local/share/applications/ekrancast-usb-deneme.desktop"
if [ -x "$DEST/platform-tools/adb" ]; then
  "$DEST/platform-tools/adb" forward --remove-all >/dev/null 2>&1
  "$DEST/platform-tools/adb" kill-server >/dev/null 2>&1
fi
rm -f "$HOME/.local/share/applications/ekrancast-usb.desktop" \
      "$HOME/.local/share/applications/ekrancast-usb-deneme.desktop" \
      "$HOME/.config/autostart/ekrancast-usb.desktop"
DESKTOP_DIR="$(xdg-user-dir DESKTOP 2>/dev/null || echo "$HOME/Masaüstü")"
rm -f "$DESKTOP_DIR/EkranCast USB.desktop" "$DESKTOP_DIR/EkranCast Tahta.desktop"
rm -rf "$DEST"
echo "EkranCast Tahta kaldırıldı. (Kayıtlar: ${XDG_STATE_HOME:-$HOME/.local/state}/ekrancast-usb)"
