#!/usr/bin/env bash
# YALNIZCA GEREKIRSE, BT sorumlusu tarafindan BIR KEZ yonetici olarak calistirilir:  sudo bash bt-usb-izni.sh
# "EkranCast USB Denemesi" raporu "no permissions" diyorsa, oturum acan kullanicinin Android tablete (adb arayuzu)
# erismesine izin veren bir udev kurali ekler. Baska hicbir sey degistirmez.
set -e
if [ "$(id -u)" -ne 0 ]; then
  echo "Yonetici olarak calistirin: sudo bash $0"
  exit 1
fi
RULE=/etc/udev/rules.d/51-ekrancast-android.rules
cat > "$RULE" <<'EOF'
# EkranCast USB: oturum acan kullanici Android cihazlarin adb arayuzune erisebilsin.
SUBSYSTEM=="usb", ENV{DEVTYPE}=="usb_device", ENV{ID_USB_INTERFACES}=="*:ff4201:*", MODE="0660", TAG+="uaccess"
# Samsung
SUBSYSTEM=="usb", ATTR{idVendor}=="04e8", MODE="0660", TAG+="uaccess"
EOF
udevadm control --reload-rules
udevadm trigger --subsystem-match=usb
echo "Kural eklendi: $RULE  (Tableti cikarip yeniden takin.)"
