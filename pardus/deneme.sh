#!/usr/bin/env bash
# EkranCast USB uygunluk denemesi: tahtanin tableti USB'den gorup goremedigini dener ve rapor yazar.
# Kurulum gerekmez: zip'i acip bu dosyaya cift tiklayin (ya da: bash deneme.sh).
DIR="$(cd "$(dirname "$(readlink -f "$0")")" && pwd)"
if [ ! -t 1 ] && command -v x-terminal-emulator >/dev/null 2>&1; then
  exec x-terminal-emulator -e bash "$DIR/deneme.sh"
fi
bash "$DIR/ekrancast-usb.sh" --deneme
echo
read -r -p "Kapatmak icin Enter'a basin..." _
