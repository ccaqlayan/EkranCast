#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
EkranCast Tahta hizli goruntuleyici (Pardus / Linux; GTK3 + GStreamer).

Tabletin /usbvideo H.264 akisini (Wi-Fi ya da USB kablo) kendi penceresinde cozer ve gosterir; Chrome gerekmez.
Yedek yol Chrome'dur: bu program hata koduyla kapanirsa ekrancast-usb.sh ayni adresi Chrome'da acar.

Kullanim:
  ekrancast-goruntu.py ADRES               Goruntuleyici (ADRES: http://IP:PORT/#a=ANAHTAR&t=TAHTA...)
  ekrancast-goruntu.py --hat-sinama        Hangi cozucu ve ekran cikisi kullanilacak? (Sorun giderme yazar)
  ekrancast-goruntu.py --ag-sinama ADRES [SN]  Yalnizca ag: baglanir, saniyedeki kareyi yazar (GTK gerekmez)
  ekrancast-goruntu.py --sinama [KAYIT]    Ic sinamalar (KAYIT: Windows goruntuleyicisinin ornek akis kaydi)

Cikis kodlari: 0 normal (ya da "Chrome'da ac"), 1 cokme, 2 cozucu / ekran cikisi yok ya da goruntu cozulemiyor,
3 ag sinamasinda kare gelmedi, 4 tablet desteklemiyor (eski surum). 0 disinda betik Chrome'u acar.
python3.7 uyumlu. GTK ve GStreamer yalnizca pencere acilirken yuklenir.
"""
import base64
import hashlib
import json
import os
import re
import socket
import struct
import subprocess
import sys
import threading
import time
import urllib.parse

DIR = os.path.dirname(os.path.realpath(__file__))
STATE_DIR = os.path.join(os.environ.get("XDG_STATE_HOME") or os.path.expanduser("~/.local/state"), "ekrancast-usb")
LOG = os.path.join(STATE_DIR, "kayit.txt")
JETON_DOSYASI = os.path.join(STATE_DIR, "goruntuleyici.json")
PID_DOSYASI = os.path.join(STATE_DIR, "goruntuleyici.pid")
BETIK = os.path.join(DIR, "ekrancast-usb.sh")
USB_PORT = 38080

CIKIS_NORMAL = 0
CIKIS_COKME = 1
CIKIS_COZUCU_YOK = 2
CIKIS_KARE_YOK = 3
CIKIS_DESTEKLENMIYOR = 4

# Yazilim cozucu once (tahtalardaki donanim cozuculeri bozuk olabiliyor; 1.0.41'deki ders). openh264dec yok:
# tablet High profil gonderir, openh264 yalnizca Constrained Baseline cozer.
COZUCULER = ["avdec_h264", "vah264dec", "vaapih264dec"]
# ximagesink yok: olceklemez (goruntu kosede kucuk kalir); sonraki secenek gtksink olcekler.
X11_CIKISLARI = ["xvimagesink", "glimagesink"]

_kayit_kilidi = threading.Lock()


def kayit(metin):
    with _kayit_kilidi:
        try:
            os.makedirs(STATE_DIR, exist_ok=True)
            with open(LOG, "a", encoding="utf-8") as f:
                f.write(time.strftime("%Y-%m-%d %H:%M:%S") + " Goruntuleyici: " + metin + "\n")
        except Exception:
            pass


def surum_oku():
    try:
        with open(os.path.join(DIR, "ekrancast-kablosuz.py"), encoding="utf-8") as f:
            m = re.search(r'SURUM\s*=\s*"([0-9.]+)"', f.read())
            return m.group(1) if m else "?"
    except Exception:
        return "?"


# ---------------------------------------------------------------- adres, cerceve, jeton (GTK'siz sinanir)
def adres_coz(adres):
    """http://HOST:PORT/#a=ANAHTAR&tam=1&t=TAHTA -> dict (host, port, anahtar, tahta, usb) ya da None."""
    if not adres or not isinstance(adres, str):
        return None
    try:
        u = urllib.parse.urlsplit(adres)
        if u.scheme != "http" or not u.hostname:
            return None
        port = u.port or 80
    except ValueError:
        return None
    parca = urllib.parse.parse_qs(u.fragment)
    host = u.hostname
    return {
        "host": host,
        "port": port,
        "anahtar": (parca.get("a") or [None])[0],
        "tahta": (parca.get("t") or [None])[0],
        "usb": (host == "localhost" or host.startswith("127.")) and port == USB_PORT,
    }


def cerceve_coz(c):
    """/usbvideo ikili cercevesi: [bayrak 1][pts 8 BE][Annex-B] -> (anahtar, pts) ya da None."""
    if c is None or len(c) <= 9:
        return None
    return (c[0] & 1) == 1, struct.unpack(">Q", bytes(c[1:9]))[0]


def ws_cerceve(op, veri, maske):
    """Istemciden giden (maskeli) WebSocket cercevesi (RFC 6455)."""
    n = len(veri)
    bas = bytearray([0x80 | op])
    if n < 126:
        bas.append(0x80 | n)
    elif n <= 0xFFFF:
        bas.append(0x80 | 126)
        bas += struct.pack(">H", n)
    else:
        bas.append(0x80 | 127)
        bas += struct.pack(">Q", n)
    bas += maske
    govde = bytearray(veri)
    for i in range(n):
        govde[i] ^= maske[i & 3]
    return bytes(bas + govde)


def jeton_oku(anahtar, dosya=None):
    try:
        with open(dosya or JETON_DOSYASI, encoding="utf-8") as f:
            n = json.load(f).get(anahtar) or {}
        return n.get("j"), n.get("a")
    except Exception:
        return None, None


def jeton_yaz(anahtar, j=None, a=None, dosya=None):
    dosya = dosya or JETON_DOSYASI
    try:
        try:
            with open(dosya, encoding="utf-8") as f:
                kok = json.load(f)
            if not isinstance(kok, dict):
                kok = {}
        except Exception:
            kok = {}
        n = kok.get(anahtar) if isinstance(kok.get(anahtar), dict) else {}
        if j:
            n["j"] = j
        if a:
            n["a"] = a
        kok[anahtar] = n
        os.makedirs(os.path.dirname(dosya), exist_ok=True)
        gecici = dosya + ".yeni"
        with open(gecici, "w", encoding="utf-8") as f:
            json.dump(kok, f)
        os.chmod(gecici, 0o600)
        os.replace(gecici, dosya)
    except Exception as e:
        kayit("jeton yazilamadi: %s" % e)


def kayit_dosyasi_oku(yol):
    """Windows goruntuleyicisinin ornek kaydi: [4 bayt BE uzunluk][veri]...; ilki usb_video_config."""
    with open(yol, "rb") as f:
        tum = f.read()
    parcalar, o = [], 0
    while o + 4 <= len(tum):
        n = struct.unpack(">I", tum[o:o + 4])[0]
        o += 4
        parcalar.append(tum[o:o + n])
        o += n
    return parcalar


# ---------------------------------------------------------------- WebSocket istemcisi
class WsIstemci(object):
    METIN = 1
    IKILI = 2
    EN_BUYUK = 32 * 1024 * 1024

    def __init__(self, sock):
        self.sock = sock
        self.okuyucu = sock.makefile("rb", buffering=65536)
        self.yazma_kilidi = threading.Lock()
        self.kapandi = False

    @classmethod
    def baglan(cls, host, port, yol, kullanici_araci, zaman_asimi=5.0):
        sock = socket.create_connection((host, port), timeout=zaman_asimi)
        try:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 1 << 20)
            anahtar = base64.b64encode(os.urandom(16)).decode("ascii")
            istek = ("GET %s HTTP/1.1\r\nHost: %s:%d\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                     "Sec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\nUser-Agent: %s\r\n\r\n"
                     % (yol, host, port, anahtar, kullanici_araci))
            sock.sendall(istek.encode("ascii"))
            yanit = b""
            while b"\r\n\r\n" not in yanit:
                p = sock.recv(1)
                if not p:
                    raise IOError("Baglanti kapandi (el sikisma)")
                yanit += p
                if len(yanit) > 16384:
                    raise IOError("El sikisma yaniti cok uzun")
            ilk = yanit.split(b"\r\n", 1)[0].decode("latin-1")
            if " 101" not in ilk:
                raise IOError("WebSocket kabul edilmedi: " + ilk.strip())
            bekl = base64.b64encode(hashlib.sha1((anahtar + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                                                 .encode("ascii")).digest())
            if bekl not in yanit:
                raise IOError("WebSocket kabul anahtari tutmadi")
            sock.settimeout(None)
            return cls(sock)
        except Exception:
            sock.close()
            raise

    def zaman_asimi(self, sn):
        self.sock.settimeout(sn)

    def _tam(self, n):
        b = self.okuyucu.read(n)
        if b is None or len(b) < n:
            raise IOError("Baglanti kapandi")
        return b

    def oku(self):
        """Bir sonraki veri iletisi: (tur, bytes). Parcalari birlestirir, ping'e yanit verir; kapaninca IOError."""
        parca, ilk_tur = None, 0
        while True:
            h = self._tam(2)
            fin = (h[0] & 0x80) != 0
            op = h[0] & 0x0F
            maskeli = (h[1] & 0x80) != 0
            n = h[1] & 0x7F
            if n == 126:
                n = struct.unpack(">H", self._tam(2))[0]
            elif n == 127:
                n = struct.unpack(">Q", self._tam(8))[0]
            if n > self.EN_BUYUK:
                raise IOError("Ileti cok buyuk: %d" % n)
            maske = self._tam(4) if maskeli else None
            veri = self._tam(n) if n else b""
            if maske:
                v = bytearray(veri)
                for i in range(len(v)):
                    v[i] ^= maske[i & 3]
                veri = bytes(v)
            if op == 8:
                try:
                    self._gonder(8, b"")
                except Exception:
                    pass
                raise IOError("Tablet baglantiyi kapatti")
            if op == 9:
                self._gonder(10, veri)
                continue
            if op == 10:
                continue
            if op == 0:
                if parca is None:
                    raise IOError("Beklenmeyen devam parcasi")
                parca += veri
                if fin:
                    return ilk_tur, bytes(parca)
                continue
            if fin:
                return op, veri
            ilk_tur, parca = op, bytearray(veri)

    def _gonder(self, op, veri):
        if self.kapandi:
            raise IOError("Baglanti kapali")
        c = ws_cerceve(op, veri, os.urandom(4))
        with self.yazma_kilidi:
            self.sock.sendall(c)

    def gonder_metin(self, metin):
        self._gonder(1, metin.encode("utf-8"))

    def kapat(self):
        if self.kapandi:
            return
        self.kapandi = True
        try:
            self.sock.shutdown(socket.SHUT_RDWR)
        except Exception:
            pass
        try:
            self.sock.close()
        except Exception:
            pass


# ---------------------------------------------------------------- tablet baglantisi
class Baglanti(object):
    """/ws denetim (onay, ping) ve /usbvideo goruntu kanali. Geri cagirmalar arka plan is parcacigindan gelir."""

    def __init__(self, adres, durum=None, ayar=None, cerceve=None, kopukluk=None, desteklenmiyor=None):
        self.adres = adres
        self.anahtar_adi = "%s:%d" % (adres["host"], adres["port"])
        self.ua = "EkranCastTahta/%s (Linux)" % surum_oku()
        self.cb_durum = durum or (lambda m, h: None)
        self.cb_ayar = ayar or (lambda w, h, c: None)
        self.cb_cerceve = cerceve or (lambda v, k, p: None)
        self.cb_kopukluk = kopukluk or (lambda: None)
        self.cb_desteklenmiyor = desteklenmiyor or (lambda: None)
        self.bitti = threading.Event()
        self.yetki = threading.Event()
        self.denetim = None
        self.goruntu = None
        self.jeton = None
        self.yayin = ""
        self.rtt = -1
        self.alinan = 0
        self.bayt = 0
        self.hic_baglanmadi = True
        self.reddedildi = None
        self.son_anahtar_istegi = 0.0

    def baslat(self):
        for hedef, ad in ((self._denetim_dongusu, "denetim"), (self._goruntu_dongusu, "goruntu")):
            t = threading.Thread(target=hedef, name=ad)
            t.daemon = True
            t.start()

    def _sorgu(self):
        j, a = jeton_oku(self.anahtar_adi)
        j = self.jeton or j
        erisim = self.adres["anahtar"] or a
        q = []
        if erisim:
            q.append("a=" + urllib.parse.quote(erisim, safe=""))
        if j:
            q.append("j=" + urllib.parse.quote(j, safe=""))
        if self.adres["tahta"]:
            q.append("t=" + urllib.parse.quote(self.adres["tahta"], safe=""))
        return ("?" + "&".join(q)) if q else ""

    def _denetim_dongusu(self):
        deneme = 0
        while not self.bitti.is_set():
            ws = None
            try:
                self.cb_durum("Tablete kabloyla bağlanılıyor…" if self.adres["usb"]
                              else "Tablete bağlanılıyor (%s)…" % self.adres["host"], False)
                ws = WsIstemci.baglan(self.adres["host"], self.adres["port"], "/ws" + self._sorgu(), self.ua)
                ws.zaman_asimi(8.0)  # 1,5 sn'de bir pong gelir; 8 sn sessizlik = kopuk baglanti
                self.denetim = ws
                deneme = 0
                t = threading.Thread(target=self._ping_dongusu, args=(ws,))
                t.daemon = True
                t.start()
                while not self.bitti.is_set():
                    tur, veri = ws.oku()
                    if tur == WsIstemci.METIN:
                        self._ileti(veri.decode("utf-8", "replace"))
            except Exception as e:
                if self.bitti.is_set():
                    break
                kayit("denetim kanali: %s" % e)
            finally:
                self.denetim = None
                self.yetki.clear()
                if ws:
                    ws.kapat()
                g = self.goruntu
                if g:
                    g.kapat()
            if self.bitti.is_set():
                break
            if self.reddedildi:
                self.cb_durum(self.reddedildi, True)
                break
            deneme += 1
            bekle = 1.5 if self.adres["usb"] else (1.0 if deneme <= 1 else 2.0 if deneme == 2 else 5.0)
            self.cb_durum("Kablo bağlantısı bekleniyor… (tablette EkranCast açık olmalı)" if self.adres["usb"] else
                          "Tablete ulaşılamıyor, yeniden deneniyor… (tablet aynı ağda ve EkranCast açık olmalı)", True)
            if self.bitti.wait(bekle):
                break

    def _ping_dongusu(self, ws):
        while not self.bitti.is_set() and self.denetim is ws:
            try:
                ws.gonder_metin(json.dumps({"type": "ping", "ts": int(time.time() * 1000), "rtt": max(0, self.rtt)}))
            except Exception:
                return
            if self.bitti.wait(1.5):
                return

    def _ileti(self, metin):
        try:
            n = json.loads(metin)
        except ValueError:
            return
        if not isinstance(n, dict):
            return
        tur = n.get("type")
        if tur == "auth_ok":
            j = n.get("j")
            if j:
                self.jeton = j
                jeton_yaz(self.anahtar_adi, j, self.adres["anahtar"])
            self.hic_baglanmadi = False
            self.yetki.set()
            self.cb_durum("Bağlandı. Görüntü bekleniyor…", False)
            kayit("tablet onayi tamam (%s)" % ("USB" if self.adres["usb"] else "Wi-Fi"))
        elif tur == "auth_pending":
            self.cb_durum("Tabletten izin bekleniyor: tablette çıkan soruya \"İzin ver\" deyin.", False)
        elif tur == "auth_denied":
            # Reddedilen/atilan goruntuleyici yeniden baglanmaz (tablete soru yagmasin).
            neden = n.get("reason") or ""
            m = {"atildi": "Tablet bu tahtayı yayından çıkardı.",
                 "zaman_asimi": "Tabletten yanıt gelmedi.",
                 "cok_fazla_istek": "Çok sık denendi; bir dakika bekleyin."}.get(neden, "Tablet bağlantıya izin vermedi.")
            self.reddedildi = m + " Yeniden izlemek için bu pencereyi kapatıp yeniden bağlanın (tablette izin istenir)."
            kayit("tablet izin vermedi (%s)" % neden)
            self.cb_durum(self.reddedildi, True)
        elif tur == "lan_address":
            if n.get("key"):
                jeton_yaz(self.anahtar_adi, None, n.get("key"))
        elif tur == "broadcast_status":
            self.yayin = n.get("status") or ""
        elif tur == "pong":
            ts = n.get("ts") or 0
            simdi = int(time.time() * 1000)
            if ts and 0 <= simdi - ts < 60000:
                self.rtt = simdi - ts

    def gonder(self, veri):
        ws = self.denetim
        if ws is None or not self.yetki.is_set():
            return False
        try:
            ws.gonder_metin(json.dumps(veri))
            return True
        except Exception:
            return False

    def _goruntu_dongusu(self):
        hic_acilmadi, reddedilme = True, 0
        while not self.bitti.is_set():
            while not self.yetki.wait(1.0):
                if self.bitti.is_set():
                    return
            ws = None
            try:
                ws = WsIstemci.baglan(self.adres["host"], self.adres["port"], "/usbvideo" + self._sorgu(), self.ua)
                self.goruntu = ws
                hic_acilmadi, reddedilme = False, 0
                self.cb_kopukluk()
                self.anahtar_kare_iste()
                while not self.bitti.is_set():
                    tur, veri = ws.oku()
                    if tur == WsIstemci.IKILI:
                        c = cerceve_coz(veri)
                        if c is None:
                            continue
                        self.alinan += 1
                        self.bayt += len(veri)
                        self.cb_cerceve(veri, c[0], c[1])
                    elif tur == WsIstemci.METIN:
                        try:
                            n = json.loads(veri.decode("utf-8", "replace"))
                        except ValueError:
                            continue
                        if isinstance(n, dict) and n.get("type") == "usb_video_config":
                            self.cb_ayar(int(n.get("width") or 0), int(n.get("height") or 0), n.get("codec") or "")
            except Exception as e:
                if self.bitti.is_set():
                    return
                kayit("goruntu kanali: %s" % e)
                # Eski tablet surumunde /usbvideo yok (el sikisma 404): hizli goruntuleyici calisamaz.
                if hic_acilmadi and "kabul edilmedi" in str(e) and self.yetki.is_set():
                    reddedilme += 1
                    if reddedilme >= 3:
                        self.cb_desteklenmiyor()
                        return
            finally:
                self.goruntu = None
                if ws:
                    ws.kapat()
            if self.bitti.wait(0.5):
                return

    def anahtar_kare_iste(self):
        simdi = time.time()
        if simdi - self.son_anahtar_istegi < 0.3:
            return
        self.son_anahtar_istegi = simdi
        ws = self.goruntu
        if ws:
            try:
                ws.gonder_metin('{"type":"usb_keyframe"}')
            except Exception:
                pass

    def kapat(self):
        self.bitti.set()
        for ws in (self.denetim, self.goruntu):
            if ws:
                ws.kapat()


# ---------------------------------------------------------------- GStreamer hatti
def gst_yukle():
    import gi
    gi.require_version("Gst", "1.0")
    from gi.repository import Gst
    Gst.init(None)
    return Gst


def _ozellik(eleman, ad, deger):
    """Surume gore olmayan ozellik eski GStreamer'da cokertir: yalnizca varsa ayarla."""
    try:
        if eleman.find_property(ad) is not None:
            eleman.set_property(ad, deger)
            return True
    except Exception:
        pass
    return False


def hat_olustur(Gst, cozucu_adi, cikis_adi):
    """appsrc ! h264parse ! cozucu ! videoconvert ! [BGRx] ! cikis. Eleman yoksa None."""
    ad_listesi = ["appsrc", "h264parse", cozucu_adi, "videoconvert", cikis_adi]
    e = [Gst.ElementFactory.make(a, None) for a in ad_listesi]
    if any(x is None for x in e):
        return None
    src, parse, coz, conv, cikis = e
    hat = Gst.Pipeline.new("ekrancast")
    src.set_property("caps", Gst.Caps.from_string("video/x-h264,stream-format=byte-stream,alignment=au"))
    _ozellik(src, "is-live", True)
    _ozellik(src, "format", Gst.Format.TIME)
    _ozellik(src, "do-timestamp", True)
    _ozellik(src, "block", False)
    _ozellik(src, "max-bytes", 8 * 1024 * 1024)
    if cozucu_adi == "avdec_h264" and coz.find_property("thread-type") is not None:
        try:
            # Kare (frame) is parcaciklari birkac kare gecikme ekler; dilim (slice) eklemez.
            Gst.util_set_object_arg(coz, "thread-type", "slice")
        except Exception:
            pass
    _ozellik(cikis, "sync", False)          # zamani bekleme: gelen kare hemen gosterilsin (gecikme birikmez)
    _ozellik(cikis, "qos", False)
    _ozellik(cikis, "handle-events", False)  # X penceresinin fare olaylari GTK'de kalsin
    _ozellik(cikis, "force-aspect-ratio", True)
    zincir = [src, parse, coz, conv]
    if cikis_adi == "appsink":
        filtre = Gst.ElementFactory.make("capsfilter", None)
        if filtre is None:
            return None
        filtre.set_property("caps", Gst.Caps.from_string("video/x-raw,format=BGRx"))
        zincir.append(filtre)
        _ozellik(cikis, "emit-signals", True)
        _ozellik(cikis, "max-buffers", 1)
        _ozellik(cikis, "drop", True)
    zincir.append(cikis)
    for x in zincir:
        hat.add(x)
    for a, b in zip(zincir, zincir[1:]):
        if not a.link(b):
            return None
    return {"hat": hat, "src": src, "cikis": cikis, "cozucu": cozucu_adi, "cikis_adi": cikis_adi}


# ---------------------------------------------------------------- olcum karti
def _sayi(x, basamak=1):
    """Turkce ondalik: 0,1"""
    return ("%." + str(basamak) + "f") % x if basamak else "%d" % x


def olcum_kutulari(o):
    """Olcum kartindaki kutucuklar: [(anahtar, deger, aciklama, seviye)]; seviye "", "uyari" ya da "kotu".
    o: baglanti, gelen, gosterilen, mbit, rtt, dalga, atlanan, hata, cozucu, cikis, islemci (None = bilinmiyor)."""
    cizim = "işlemciyle çizim" if o["cikis"] in ("gtksink", "appsink") else "ekran kartıyla çizim"
    rtt = o["rtt"]
    kutular = [
        ("baglanti", o["baglanti"], "bağlantı", ""),
        ("kare", "%d / %d" % (o["gelen"], o["gosterilen"]), "gelen / gösterilen kare/sn",
         "uyari" if o["gelen"] >= 5 and o["gosterilen"] < o["gelen"] * 0.8 else ""),
        ("veri", _sayi(o["mbit"]).replace(".", ","), "veri (Mbit/sn)", ""),
        ("rtt", ("%d ms" % rtt) if rtt is not None and rtt >= 0 else "–", "gidiş-dönüş",
         "kotu" if rtt is not None and rtt > 250 else "uyari" if rtt is not None and rtt > 100 else ""),
        ("dalga", "%d ms" % o["dalga"], "gecikme dalgası", "uyari" if o["dalga"] > 150 and o["gelen"] >= 8 else ""),
        ("hata", "%d / %d" % (o["atlanan"], o["hata"]), "atlanan / hata", "kotu" if o["hata"] > 0 else ""),
        ("yol", o["cozucu"], cizim + " (" + o["cikis"] + ")", ""),
        ("islemci", ("%%%d" % o["islemci"]) if o["islemci"] is not None else "–", "işlemci (tüm çekirdekler)",
         "kotu" if (o["islemci"] or 0) > 85 else "uyari" if (o["islemci"] or 0) > 60 else ""),
    ]
    return kutular


def orta_deger(dizi):
    """Gecikme dalgasi icin orta deger (ortalama tek gecikmis kareyle sisiyordu). Bos dizide 0."""
    if not dizi:
        return 0
    d = sorted(dizi)
    n = len(d)
    return d[n // 2] if n % 2 else (d[n // 2 - 1] + d[n // 2]) / 2


def durgun_ekran_mi(gelen, mbit):
    """Tablet ekrani durgunken az kare gonderir; olcumdeki yuksek gecikme dalgasi o zaman yaniltici olabilir."""
    return 0 < gelen < 8 and mbit < 0.5


class IslemciOlcer(object):
    """Bu surecin (tum is parcaciklari) islemci kullanimi, tum cekirdeklerin yuzdesi olarak."""

    def __init__(self):
        self.cekirdek = max(1, os.cpu_count() or 1)
        self.onceki = None

    def oku(self):
        try:
            t = os.times()
            simdi = (time.monotonic(), t.user + t.system)
        except Exception:
            return None
        o, self.onceki = self.onceki, simdi
        if o is None or simdi[0] - o[0] <= 0:
            return None
        return max(0, min(100, int(round((simdi[1] - o[1]) / (simdi[0] - o[0]) / self.cekirdek * 100))))


def cairo_var():
    try:
        import cairo  # noqa: F401
        return True
    except Exception:
        return False


def cikis_sirasi(x11):
    zorla = os.environ.get("EKRANCAST_CIKIS")
    sira = [s.strip() for s in zorla.split(",") if s.strip()] if zorla else \
        (X11_CIKISLARI if x11 else []) + ["gtksink", "appsink"]
    # appsink (son care) goruntuyu cairo ile cizer: python3-cairo yoksa kullanilamaz
    return [s for s in sira if s != "appsink" or cairo_var()]


def hat_sec(Gst, x11):
    """Hazir (READY) olabilen ilk cozucu + cikis ciftini bulur. (secim, denenenler)"""
    denenen = []
    zorla_coz = os.environ.get("EKRANCAST_COZUCU")
    cozuculer = [zorla_coz] if zorla_coz else COZUCULER
    for coz in cozuculer:
        if Gst.ElementFactory.find(coz) is None:
            denenen.append("%s: yok" % coz)
            continue
        for cikis in cikis_sirasi(x11):
            if Gst.ElementFactory.find(cikis) is None:
                denenen.append("%s: yok" % cikis)
                continue
            h = None
            try:
                h = hat_olustur(Gst, coz, cikis)
                if h is None:
                    denenen.append("%s+%s: baglanamadi" % (coz, cikis))
                    continue
                r = h["hat"].set_state(Gst.State.READY)
                if r == Gst.StateChangeReturn.FAILURE:
                    denenen.append("%s+%s: hazir olamadi" % (coz, cikis))
                    h["hat"].set_state(Gst.State.NULL)
                    continue
                h["hat"].set_state(Gst.State.NULL)
                return (coz, cikis), denenen
            except Exception as e:
                denenen.append("%s+%s: %s" % (coz, cikis, e))
                if h:
                    try:
                        h["hat"].set_state(Gst.State.NULL)
                    except Exception:
                        pass
    return None, denenen


def x11_neden(ortam=None, yukle=None):
    """X11 gommesi kullanilabiliyorsa None, degilse nedeni (sorun giderme icin). Secimi degistirmez."""
    ortam = os.environ if ortam is None else ortam
    if ortam.get("XDG_SESSION_TYPE", "").lower() == "wayland":
        return "Wayland oturumu"
    if not ortam.get("DISPLAY"):
        return "DISPLAY tanimli degil"
    if yukle is None:
        def yukle(ad, surum):
            import gi
            gi.require_version(ad, surum)
            getattr(__import__("gi.repository", fromlist=[ad]), ad)
    for ad, surum, paket in (("GstVideo", "1.0", "gir1.2-gst-plugins-base-1.0"), ("GdkX11", "3.0", "gir1.2-gtk-3.0")):
        try:
            yukle(ad, surum)
        except Exception:
            return "%s tanimi yok (paket %s)" % (ad, paket)
    return None


def x11_mi():
    return x11_neden() is None


def hat_sinama():
    try:
        Gst = gst_yukle()
    except Exception as e:
        print("GStreamer (python): YOK (%s)" % e)
        print("Hizli goruntuleyici: KULLANILAMAZ (goruntu Chrome'da acilir)")
        return CIKIS_COZUCU_YOK
    neden = x11_neden()
    x11 = neden is None
    secim, denenen = hat_sec(Gst, x11)
    print("GStreamer %s, X11 gomme: %s" % (Gst.version_string(), "var" if x11 else "yok (%s)" % neden))
    for d in denenen:
        print("  " + d)
    if secim:
        print("Hizli goruntuleyici: KULLANILABILIR (cozucu %s, ekran %s)" % secim)
        return CIKIS_NORMAL
    print("Hizli goruntuleyici: KULLANILAMAZ (goruntu Chrome'da acilir). BT icin paketler: gstreamer1.0-libav "
          "gir1.2-gstreamer-1.0 gir1.2-gst-plugins-base-1.0 gstreamer1.0-plugins-base gstreamer1.0-gtk3")
    return CIKIS_COZUCU_YOK


# ---------------------------------------------------------------- pencere
def pencere_calistir(adres_metni):
    adres = adres_coz(adres_metni)
    if adres is None:
        kayit("adres gecersiz")
        return CIKIS_COKME
    try:
        Gst = gst_yukle()
    except Exception as e:
        kayit("GStreamer yok: %s" % e)
        return CIKIS_COZUCU_YOK
    import gi
    gi.require_version("Gtk", "3.0")
    gi.require_version("Gdk", "3.0")
    from gi.repository import Gdk, GLib, Gtk
    try:
        gi.require_version("GdkPixbuf", "2.0")
        from gi.repository import GdkPixbuf
    except Exception:
        GdkPixbuf = None

    x11 = x11_mi()
    secim, denenen = hat_sec(Gst, x11)
    if secim is None:
        kayit("kullanilabilir cozucu/ekran cikisi yok: " + "; ".join(denenen))
        return CIKIS_COZUCU_YOK
    kayit("acildi (%s) cozucu %s, ekran %s" % ("USB" if adres["usb"] else "Wi-Fi " + adres["host"], secim[0], secim[1]))
    gomulu_x11 = secim[1] in X11_CIKISLARI
    if gomulu_x11:
        gi.require_version("GstVideo", "1.0")
        gi.require_version("GdkX11", "3.0")
        from gi.repository import GstVideo, GdkX11  # noqa: F401
    cairo = None
    if secim[1] == "appsink":
        import cairo

    css = Gtk.CssProvider()
    css.load_from_data(b"""
        window.ekrancast-goruntu, .ekrancast-video { background-color: #000000; }
        .serit { background-color: #0f172a; padding: 6px 12px; }
        .serit label { color: #e5edf7; font-size: 15pt; }
        .serit label.hata { color: #fca5a5; }
        .olcum-kart { background-color: rgba(15, 23, 42, 0.92); border-radius: 20px; padding: 16px 22px;
                      border: 1px solid rgba(148, 163, 184, 0.35); }
        .olcum-kart label.baslik { color: #ffffff; font-size: 17pt; font-weight: bold; }
        .olcum-kart label.not { color: #fde68a; font-size: 13pt; }
        .olcum-kart .kutu { background-color: rgba(30, 41, 59, 0.9); border-radius: 14px; padding: 10px 16px; }
        .olcum-kart label.deger { color: #ffffff; font-size: 24pt; font-weight: bold; }
        .olcum-kart label.deger.uyari { color: #fde68a; }
        .olcum-kart label.deger.kotu { color: #fca5a5; }
        .olcum-kart label.aciklama { color: #94a3b8; font-size: 12pt; }
        .olcum-kart button { background-image: none; background-color: #1e293b; color: #ffffff; border: none;
                             border-radius: 12px; padding: 8px 22px; font-size: 18pt; }
        .serit button { background-image: none; background-color: #1e293b; color: #ffffff; border: none;
                        border-radius: 9px; padding: 10px 18px; font-size: 15pt; margin-left: 8px; }
        .serit button.vurgu { background-color: #00e5ff; color: #00141a; }
    """)
    Gtk.StyleContext.add_provider_for_screen(Gdk.Screen.get_default(), css, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)

    durum = {"kod": CIKIS_NORMAL, "bitiyor": False}
    olcum = {"gosterilen": 0, "itilen": 0, "atlanan": 0, "hata": 0, "son_kare": 0.0,
             "birikme": [], "en_az_fark": None, "en_az_zaman": 0.0}
    anahtar_bekle = [True]
    hatlar = {}

    pencere = Gtk.Window(title="EkranCast Tahta – Görüntü")
    pencere.get_style_context().add_class("ekrancast-goruntu")
    try:
        pencere.set_icon_from_file(os.path.join(DIR, "ekrancast.png"))
    except Exception:
        pass
    kok = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
    pencere.add(kok)

    serit = Gtk.Box(spacing=8)
    serit.get_style_context().add_class("serit")
    durum_yazi = Gtk.Label(label="Bağlanılıyor…", xalign=0.0)
    try:
        gi.require_version("Pango", "1.0")
        from gi.repository import Pango
        durum_yazi.set_ellipsize(Pango.EllipsizeMode.END)  # uzun durum yazisi dugmeleri itmesin
    except Exception:
        durum_yazi.set_line_wrap(True)
    serit.pack_start(durum_yazi, True, True, 0)

    # Olcum karti: dokunmatik, buyuk yazili; ust serit gizlense de acik kalir (tahtada klavye/F2 yok).
    olcum_kart = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12)
    olcum_kart.get_style_context().add_class("olcum-kart")
    olcum_kart.set_halign(Gtk.Align.CENTER)
    olcum_kart.set_valign(Gtk.Align.END)
    olcum_kart.set_margin_bottom(24)
    olcum_kart.set_no_show_all(True)
    kart_ust = Gtk.Box(spacing=16)
    kart_baslik = Gtk.Label(label="Ölçüm (her saniye)", xalign=0.0)
    kart_baslik.get_style_context().add_class("baslik")
    kart_ust.pack_start(kart_baslik, False, False, 0)
    kart_not = Gtk.Label(label="", xalign=0.0)
    kart_not.get_style_context().add_class("not")
    kart_ust.pack_start(kart_not, True, True, 0)
    kart_kapat = Gtk.Button(label="✕")
    kart_kapat.set_can_focus(False)
    kart_ust.pack_end(kart_kapat, False, False, 0)
    olcum_kart.pack_start(kart_ust, False, False, 0)
    kart_izgara = Gtk.Grid(column_spacing=12, row_spacing=12)
    kart_izgara.set_column_homogeneous(True)
    olcum_kart.pack_start(kart_izgara, False, False, 0)
    kart_degerler = {}
    for i, (anahtar, _d, aciklama, _s) in enumerate(olcum_kutulari({
            "baglanti": "", "gelen": 0, "gosterilen": 0, "mbit": 0.0, "rtt": None, "dalga": 0, "atlanan": 0,
            "hata": 0, "cozucu": secim[0], "cikis": secim[1], "islemci": None})):
        kutu = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        kutu.get_style_context().add_class("kutu")
        deger = Gtk.Label(label="–", xalign=0.0)
        deger.get_style_context().add_class("deger")
        acik = Gtk.Label(label=aciklama, xalign=0.0)
        acik.get_style_context().add_class("aciklama")
        kutu.pack_start(deger, False, False, 0)
        kutu.pack_start(acik, False, False, 0)
        kart_izgara.attach(kutu, i % 4, i // 4, 1, 1)
        kart_degerler[anahtar] = (deger, acik)
    for c in olcum_kart.get_children():
        c.show_all()

    seritte = Gtk.Revealer()
    seritte.add(serit)
    seritte.set_reveal_child(True)
    seritte.set_transition_duration(150)
    kok.pack_start(seritte, False, False, 0)

    son_hareket = [time.time()]

    def bitir(kod):
        if durum["bitiyor"]:
            return
        durum["bitiyor"] = True
        durum["kod"] = kod
        bag.kapat()
        try:
            hatlar["h"]["hat"].set_state(Gst.State.NULL)
        except Exception:
            pass
        Gtk.main_quit()

    def chromda_ac():
        kayit("kullanici Chrome'a gecti")
        bag.kapat()
        time.sleep(0.3)
        try:
            subprocess.Popen(["bash", BETIK, "--chrome", adres_metni], stdin=subprocess.DEVNULL,
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
        except Exception as e:
            kayit("Chrome acilamadi: %s" % e)
        bitir(CIKIS_NORMAL)

    def olcum_degistir():
        if olcum_kart.get_visible():
            olcum_kart.hide()
        else:
            olcum_kart.show()

    kart_kapat.connect("clicked", lambda _b: olcum_kart.hide())

    for metin, is_, vurgu in (("Chrome'da aç", chromda_ac, False), ("Ölçüm", olcum_degistir, False),
                              ("Küçült", pencere.iconify, False), ("Kapat", lambda: bitir(CIKIS_NORMAL), True)):
        b = Gtk.Button(label=metin)
        b.set_can_focus(False)
        if vurgu:
            b.get_style_context().add_class("vurgu")
        b.connect("clicked", lambda _b, f=is_: f())
        serit.pack_start(b, False, False, 0)

    # Goruntu alani
    son_resim = {"yuzey": None, "w": 0, "h": 0, "veri": None, "bekliyor": False}
    if secim[1] == "gtksink":
        h0 = hat_olustur(Gst, secim[0], secim[1])
        alan = h0["cikis"].get_property("widget")
        hatlar["h"] = h0
    else:
        alan = Gtk.DrawingArea()
        if gomulu_x11:
            alan.set_double_buffered(False)
    alan.get_style_context().add_class("ekrancast-video")
    alan.set_hexpand(True)
    alan.set_vexpand(True)
    if gomulu_x11:
        # Gomulu X penceresi GTK katmanlarinin ustunde kalir: kart goruntunun altina yerlesir.
        kok.pack_start(alan, True, True, 0)
        olcum_kart.set_margin_top(8)
        olcum_kart.set_margin_bottom(8)
        kok.pack_start(olcum_kart, False, False, 0)
    else:
        katman = Gtk.Overlay()
        katman.add(alan)
        katman.add_overlay(olcum_kart)
        kok.pack_start(katman, True, True, 0)

    def alan_ciz(w, cr):
        gen, yuk = w.get_allocated_width(), w.get_allocated_height()
        cr.set_source_rgb(0, 0, 0)
        cr.paint()
        y = son_resim["yuzey"]
        if y is not None and son_resim["w"] > 0:
            o = min(gen / float(son_resim["w"]), yuk / float(son_resim["h"]))
            cr.translate((gen - son_resim["w"] * o) / 2.0, (yuk - son_resim["h"] * o) / 2.0)
            cr.scale(o, o)
            cr.set_source_surface(y, 0, 0)
            cr.get_source().set_filter(cairo.FILTER_BILINEAR if cairo else 0)
            cr.paint()
        elif gomulu_x11 and "h" in hatlar:
            try:
                hatlar["h"]["cikis"].expose()
            except Exception:
                pass
        return True

    if secim[1] != "gtksink":
        alan.connect("draw", alan_ciz)

    def kare_ulasti(*_a):
        olcum["gosterilen"] += 1
        olcum["son_kare"] = time.time()
        return Gst.PadProbeReturn.OK

    def ornek_geldi(sink):
        ornek = sink.emit("pull-sample")
        if ornek is None:
            return Gst.FlowReturn.OK
        tampon = ornek.get_buffer()
        yapi = ornek.get_caps().get_structure(0)
        w, h = yapi.get_value("width"), yapi.get_value("height")
        ok, bilgi = tampon.map(Gst.MapFlags.READ)
        if ok:
            try:
                veri = bytearray(bilgi.data)
            finally:
                tampon.unmap(bilgi)
            adim = len(veri) // h if h else w * 4
            son_resim["veri"] = veri
            son_resim["yuzey"] = cairo.ImageSurface.create_for_data(veri, cairo.FORMAT_RGB24, w, h, adim)
            son_resim["w"], son_resim["h"] = w, h
            if not son_resim["bekliyor"]:
                son_resim["bekliyor"] = True

                def ciz():
                    son_resim["bekliyor"] = False
                    alan.queue_draw()
                    return False
                GLib.idle_add(ciz)
        olcum["gosterilen"] += 1
        olcum["son_kare"] = time.time()
        return Gst.FlowReturn.OK

    def hata_iletisi(_bus, ileti):
        hata, ayrinti = ileti.parse_error()
        olcum["hata"] += 1
        kayit("GStreamer hatasi: %s (%s)" % (hata.message, (ayrinti or "")[:200]))
        if olcum["gosterilen"] == 0 or olcum["hata"] > 5:
            bitir(CIKIS_COZUCU_YOK)
        else:
            hatti_yeniden_baslat()

    def hatti_hazirla():
        h = hatlar.get("h") or hat_olustur(Gst, secim[0], secim[1])
        hatlar["h"] = h
        if secim[1] == "appsink":
            h["cikis"].connect("new-sample", ornek_geldi)
        else:
            pad = h["cikis"].get_static_pad("sink")
            pad.add_probe(Gst.PadProbeType.BUFFER, kare_ulasti)
        if gomulu_x11:
            # GTK3'te DrawingArea'nin penceresi istemci tarafli olabilir; X penceresi kimligi icin yerel olmali.
            gw = alan.get_window()
            gw.ensure_native()
            h["cikis"].set_window_handle(gw.get_xid())
        bus = h["hat"].get_bus()
        bus.add_signal_watch()
        bus.connect("message::error", hata_iletisi)
        h["hat"].set_state(Gst.State.PLAYING)

    def hatti_yeniden_baslat():
        kayit("hat yeniden baslatiliyor")
        h = hatlar["h"]
        h["hat"].set_state(Gst.State.NULL)
        anahtar_bekle[0] = True
        h["hat"].set_state(Gst.State.PLAYING)
        bag.anahtar_kare_iste()

    # ---- ag geri cagirmalari (arka plan is parcacigi)
    durum_metni = {"m": "Bağlanılıyor…", "h": False}

    def ag_durum(metin, hata):
        durum_metni["m"], durum_metni["h"] = metin, hata

        def uygula():
            durum_yazi.set_text(metin)
            ctx = durum_yazi.get_style_context()
            (ctx.add_class if hata else ctx.remove_class)("hata")
            if bag.reddedildi:
                alan.hide()  # atildi/reddedildi: son kare ekranda donup kalmasin
                seritte.set_reveal_child(True)
            return False
        GLib.idle_add(uygula)

    kalite_gonderildi = [False]

    def ag_ayar(w, h, codec):
        kayit("goruntu ayari %dx%d %s" % (w, h, codec))
        anahtar_bekle[0] = True
        if adres["usb"] and not kalite_gonderildi[0]:
            kalite_gonderildi[0] = True  # bir kez (Chrome sayfasindaki usbQualitySent gibi)
            bag.gonder({"type": "stream_config", "resolutionScale": 100, "fps": 30, "quality": 100})

    def ag_cerceve(veri, anahtar, pts):
        simdi = time.monotonic() * 1e6
        fark = simdi - pts
        if olcum["en_az_fark"] is None or simdi - olcum["en_az_zaman"] > 10e6:
            olcum["en_az_fark"], olcum["en_az_zaman"] = fark, simdi
        olcum["en_az_fark"] = min(olcum["en_az_fark"], fark)
        olcum["birikme"].append(fark - olcum["en_az_fark"])
        # Hat geride kaldiysa (itilen - gosterilen buyuk) ara kareleri at, anahtar kare iste: gecikme birikmez.
        geride = olcum["itilen"] - olcum["gosterilen"] > 8 and olcum["gosterilen"] > 0
        if (anahtar_bekle[0] or geride) and not anahtar:
            olcum["atlanan"] += 1
            bag.anahtar_kare_iste()
            return
        if anahtar and geride:
            olcum["itilen"] = olcum["gosterilen"]
        anahtar_bekle[0] = False
        h = hatlar.get("h")
        if h is None:
            return
        try:
            tampon = Gst.Buffer.new_wrapped(bytes(veri[9:]))
        except Exception:
            tampon = Gst.Buffer.new_allocate(None, len(veri) - 9, None)
            tampon.fill(0, bytes(veri[9:]))
        h["src"].emit("push-buffer", tampon)
        olcum["itilen"] += 1

    def ag_kopukluk():
        anahtar_bekle[0] = True

    def ag_desteklenmiyor():
        kayit("tablet /usbvideo kabul etmiyor (eski surum?)")
        GLib.idle_add(lambda: (bitir(CIKIS_DESTEKLENMIYOR), False)[1])

    bag = Baglanti(adres, ag_durum, ag_ayar, ag_cerceve, ag_kopukluk, ag_desteklenmiyor)

    # ---- olaylar
    def hareket(*_a):
        son_hareket[0] = time.time()
        if not seritte.get_reveal_child():
            seritte.set_reveal_child(True)
        gw = pencere.get_window()
        if gw is not None:
            gw.set_cursor(None)
        return False

    pencere.add_events(Gdk.EventMask.POINTER_MOTION_MASK | Gdk.EventMask.BUTTON_PRESS_MASK |
                       Gdk.EventMask.TOUCH_MASK)
    alan.add_events(Gdk.EventMask.POINTER_MOTION_MASK | Gdk.EventMask.BUTTON_PRESS_MASK | Gdk.EventMask.TOUCH_MASK)
    for w in (pencere, alan):
        w.connect("motion-notify-event", hareket)
        w.connect("button-press-event", hareket)
        w.connect("touch-event", hareket)

    def tus(_w, olay):
        if olay.keyval == Gdk.KEY_Escape:
            bitir(CIKIS_NORMAL)
        elif olay.keyval == Gdk.KEY_F2:
            olcum_degistir()
        return False

    pencere.connect("key-press-event", tus)
    pencere.connect("delete-event", lambda *_a: (bitir(CIKIS_NORMAL), True)[1])

    # ---- saniyelik is: durum seridi, olcum, bekci
    onceki = {"alinan": 0, "gosterilen": 0, "bayt": 0, "kayit": 0}
    islemci_olcer = IslemciOlcer()
    bekci = {"alinan": -1, "gosterilen": -1, "sn": 0}

    def saniyelik():
        if durum["bitiyor"]:
            return False
        simdi = time.time()
        goruntu_var = olcum["gosterilen"] > 0 and simdi - olcum["son_kare"] < 2.5
        if not goruntu_var:
            if not seritte.get_reveal_child():
                seritte.set_reveal_child(True)
            if (not bag.hic_baglanmadi and durum_metni["m"].startswith("Bağlandı") and bag.yayin
                    and bag.yayin != "LIVE"):
                durum_yazi.set_text("Yayın tablette duraklatıldı." if bag.yayin == "PAUSED"
                                    else "Tablette yayın kapalı. Tablette yayını başlatın.")
            else:
                durum_yazi.set_text(durum_metni["m"])
        else:
            durum_yazi.set_text("Wi-Fi " + adres["host"] if not adres["usb"] else "USB kablo")
            if seritte.get_reveal_child() and simdi - son_hareket[0] > 3:
                seritte.set_reveal_child(False)
                gw = pencere.get_window()
                if gw is not None:
                    try:
                        gw.set_cursor(Gdk.Cursor.new_for_display(gw.get_display(), Gdk.CursorType.BLANK_CURSOR))
                    except Exception:
                        pass
        al, gs, by = bag.alinan, olcum["gosterilen"], bag.bayt
        ornek, olcum["birikme"] = olcum["birikme"], []
        birikme = int(orta_deger(ornek) / 1000)
        islemci = islemci_olcer.oku()
        gelen, gosterilen_sn, mbit = al - onceki["alinan"], gs - onceki["gosterilen"], (by - onceki["bayt"]) * 8 / 1e6
        satir = ("alınan %d/sn  gösterilen %d/sn  veri %.1f Mbit/sn  birikme %d ms  gidiş-dönüş %d ms  "
                 "atlanan %d  hata %d  %s+%s  işlemci %s" % (gelen, gosterilen_sn, mbit, birikme, bag.rtt,
                                                           olcum["atlanan"], olcum["hata"], secim[0], secim[1],
                                                           ("%%%d" % islemci) if islemci is not None else "-"))
        if olcum_kart.get_visible():
            for anahtar, deger, _a, seviye in olcum_kutulari({
                    "baglanti": "USB kablo" if adres["usb"] else "Wi-Fi " + adres["host"], "gelen": gelen,
                    "gosterilen": gosterilen_sn, "mbit": mbit, "rtt": bag.rtt, "dalga": birikme,
                    "atlanan": olcum["atlanan"], "hata": olcum["hata"], "cozucu": secim[0], "cikis": secim[1],
                    "islemci": islemci}):
                etiket = kart_degerler[anahtar][0]
                etiket.set_text(deger)
                ctx = etiket.get_style_context()
                for s in ("uyari", "kotu"):
                    (ctx.add_class if s == seviye else ctx.remove_class)(s)
            kart_not.set_text("Ekran durgun: tablet az kare gönderir, bu normaldir." if durgun_ekran_mi(gelen, mbit)
                              else "")
        onceki["kayit"] += 1
        if onceki["kayit"] >= 15 and goruntu_var:
            onceki["kayit"] = 0
            kayit("olcum: " + satir)
        onceki["alinan"], onceki["gosterilen"], onceki["bayt"] = al, gs, by

        # Bekci: kareler geliyor ama ekrana ulasmiyorsa
        geliyor = bekci["alinan"] >= 0 and al > bekci["alinan"]
        ulasiyor = bekci["gosterilen"] >= 0 and gs > bekci["gosterilen"]
        bekci["alinan"], bekci["gosterilen"] = al, gs
        if not geliyor or ulasiyor:
            bekci["sn"] = 0
        else:
            bekci["sn"] += 1
            if gs == 0 and bekci["sn"] >= 8:
                kayit("kareler geliyor ama gosterilemiyor (%d kare); Chrome'a donuluyor" % al)
                bitir(CIKIS_COZUCU_YOK)
                return False
            if gs > 0 and bekci["sn"] == 4:
                hatti_yeniden_baslat()
            if bekci["sn"] >= 12:
                bekci["sn"] = 0
        return True

    def acilinca():
        try:
            hatti_hazirla()
        except Exception as e:
            kayit("hat kurulamadi: %s" % e)
            bitir(CIKIS_COZUCU_YOK)
            return False
        bag.baslat()
        GLib.timeout_add(1000, saniyelik)
        return False

    pencere.show_all()
    pencere.fullscreen()
    try:
        pencere.present()
    except Exception:
        pass
    if gomulu_x11:
        alan.realize()
    GLib.idle_add(acilinca)
    Gtk.main()
    kayit("kapandi (kod %d)" % durum["kod"])
    return durum["kod"]


# ---------------------------------------------------------------- ag sinamasi (GTK'siz)
def ag_sinama(adres_metni, sure=10):
    adres = adres_coz(adres_metni)
    if adres is None:
        print("Adres gecersiz")
        return CIKIS_COKME
    sayac = {"kare": 0, "anahtar": 0, "ayar": None}

    def cerceve(veri, anahtar, pts):
        sayac["kare"] += 1
        if anahtar:
            sayac["anahtar"] += 1

    def ayar(w, h, c):
        sayac["ayar"] = "%dx%d %s" % (w, h, c)

    b = Baglanti(adres, durum=lambda m, h: print(("HATA: " if h else "") + m), ayar=ayar, cerceve=cerceve)
    b.baslat()
    onceki = 0
    for _ in range(int(sure)):
        time.sleep(1)
        print("kare %d/sn  toplam %d  anahtar %d  veri %.1f Mbit  rtt %d ms  yayin %s  ayar %s"
              % (sayac["kare"] - onceki, sayac["kare"], sayac["anahtar"], b.bayt * 8 / 1e6, b.rtt, b.yayin or "-",
                 sayac["ayar"]))
        onceki = sayac["kare"]
    b.kapat()
    return CIKIS_NORMAL if sayac["kare"] > 0 else CIKIS_KARE_YOK


# ---------------------------------------------------------------- ic sinamalar
def sinama(kayit_yolu=None):
    import tempfile
    hata = [0]

    def bekle(k, ad):
        print(("GECTI  " if k else "KALDI  ") + ad)
        if not k:
            hata[0] += 1

    a = adres_coz("http://192.168.1.5:8080/#a=abc123&tam=1&t=T%201&h=eHg")
    bekle(a and a["host"] == "192.168.1.5" and a["port"] == 8080 and a["anahtar"] == "abc123" and
          a["tahta"] == "T 1" and not a["usb"], "adres (Wi-Fi)")
    a = adres_coz("http://localhost:38080/#tam=1&t=x")
    bekle(a and a["usb"] and a["anahtar"] is None and a["tahta"] == "x", "adres (USB)")
    bekle(adres_coz("javascript:alert(1)") is None and adres_coz(None) is None and adres_coz("http://") is None,
          "gecersiz adres")
    c = bytes([1, 0, 0, 0, 0, 0, 0, 1, 2, 0, 0, 0, 1, 0x65])
    bekle(cerceve_coz(c) == (True, 0x0102), "cerceve basligi (anahtar, pts)")
    bekle(cerceve_coz(bytes([0]) + c[1:]) == (False, 0x0102), "cerceve basligi (ara kare)")
    bekle(cerceve_coz(bytes(9)) is None, "bos cerceve reddedilir")
    f = ws_cerceve(1, b"abc", b"\x01\x02\x03\x04")
    bekle(len(f) == 9 and f[0] == 0x81 and f[1] == 0x83 and f[6] == ord("a") ^ 1 and f[8] == ord("c") ^ 3,
          "WebSocket kisa cerceve")
    f = ws_cerceve(2, bytes(200), b"\x09\x09\x09\x09")
    bekle(f[1] == 0xFE and f[2:4] == b"\x00\xc8" and len(f) == 208, "WebSocket orta cerceve")
    f = ws_cerceve(2, bytes(70000), b"\x00\x00\x00\x00")
    bekle(f[1] == 0xFF and f[2:10] == struct.pack(">Q", 70000) and len(f) == 70014, "WebSocket uzun cerceve")

    # WebSocket okuma: yerel soket ciftiyle sunucu cerceveleri (parcali ileti, ping, 16/64 bit boy)
    s1, s2 = socket.socketpair()
    ws = WsIstemci(s1)

    def sunucu_cercevesi(op, veri, fin=True):
        n = len(veri)
        b0 = (0x80 if fin else 0) | op
        if n < 126:
            return bytes([b0, n]) + veri
        if n <= 0xFFFF:
            return bytes([b0, 126]) + struct.pack(">H", n) + veri
        return bytes([b0, 127]) + struct.pack(">Q", n) + veri

    buyuk = os.urandom(70000)
    s2.sendall(sunucu_cercevesi(9, b"p") + sunucu_cercevesi(2, b"\x01" * 300) +
               sunucu_cercevesi(1, b'{"a":', fin=False) + sunucu_cercevesi(0, b"1}") + sunucu_cercevesi(2, buyuk))
    r1 = ws.oku()
    r2 = ws.oku()
    r3 = ws.oku()
    pong = s2.recv(16)
    bekle(r1 == (2, b"\x01" * 300), "WebSocket okuma (16 bit boy)")
    bekle(r2 == (1, b'{"a":1}'), "WebSocket okuma (parcali ileti)")
    bekle(r3 == (2, buyuk), "WebSocket okuma (64 bit boy)")
    bekle(len(pong) >= 7 and pong[0] == 0x8A, "ping'e pong")
    ws.kapat()
    s2.close()

    with tempfile.TemporaryDirectory() as d:
        y = os.path.join(d, "j.json")
        bekle(jeton_oku("x", y) == (None, None), "jeton deposu: dosya yoksa bos")
        jeton_yaz("h:1", "J1", "A1", y)
        jeton_yaz("h:1", None, "A2", y)
        bekle(jeton_oku("h:1", y) == ("J1", "A2"), "jeton deposu: yaz/oku")

    o = {"baglanti": "Wi-Fi 10.0.0.5", "gelen": 30, "gosterilen": 30, "mbit": 4.25, "rtt": 10, "dalga": 20,
         "atlanan": 0, "hata": 0, "cozucu": "avdec_h264", "cikis": "gtksink", "islemci": 23}
    k = {a: (d, ac, s) for a, d, ac, s in olcum_kutulari(o)}
    bekle(len(k) == 8 and k["kare"][0] == "30 / 30" and k["veri"][0] == "4,2" and k["rtt"][0] == "10 ms"
          and k["islemci"][0] == "%23" and all(v[2] == "" for v in k.values()), "olcum karti: normal degerler")
    bekle("işlemciyle" in k["yol"][1] and "ekran kartıyla" in dict((a, ac) for a, d, ac, s in olcum_kutulari(
        dict(o, cikis="xvimagesink")))["yol"], "olcum karti: cizim yolu aciklamasi")
    o2 = dict(o, gosterilen=10, rtt=300, hata=2, islemci=90, dalga=400)
    k2 = {a: s for a, d, ac, s in olcum_kutulari(o2)}
    bekle(k2["kare"] == "uyari" and k2["rtt"] == "kotu" and k2["hata"] == "kotu" and k2["islemci"] == "kotu"
          and k2["dalga"] == "uyari", "olcum karti: sorunlu degerler renkli")
    k3 = {a: (d, s) for a, d, ac, s in olcum_kutulari(dict(o, gelen=4, gosterilen=4, mbit=0.1, dalga=488,
                                                             rtt=-1, islemci=None))}
    bekle(k3["dalga"][1] == "" and k3["rtt"][0] == "–" and k3["islemci"][0] == "–" and durgun_ekran_mi(4, 0.1)
          and not durgun_ekran_mi(30, 4.0) and not durgun_ekran_mi(0, 0.0), "olcum karti: durgun ekran")
    bekle(orta_deger([]) == 0 and orta_deger([5, 900, 7]) == 7 and orta_deger([4, 8, 2, 6]) == 5,
          "gecikme dalgasi: orta deger")
    io_ = IslemciOlcer()
    bekle(io_.oku() is None, "islemci olcer: ilk okuma bos")
    sum(i * i for i in range(200000))
    v = io_.oku()
    bekle(v is None or 0 <= v <= 100, "islemci olcer: 0-100")

    def eksik(yok):
        def yukle(ad, surum):
            if ad == yok:
                raise ValueError(ad)
        return yukle
    x = {"DISPLAY": ":0", "XDG_SESSION_TYPE": "x11"}
    bekle(x11_neden(x, eksik(None)) is None, "x11 nedeni: hepsi var")
    bekle(x11_neden({"DISPLAY": ":0", "XDG_SESSION_TYPE": "wayland"}, eksik(None)) == "Wayland oturumu"
          and x11_neden({}, eksik(None)) == "DISPLAY tanimli degil", "x11 nedeni: oturum")
    bekle("gir1.2-gst-plugins-base-1.0" in x11_neden(x, eksik("GstVideo"))
          and "GdkX11" in x11_neden(x, eksik("GdkX11")), "x11 nedeni: eksik paket")

    if kayit_yolu:
        p = kayit_dosyasi_oku(kayit_yolu)
        ayar = json.loads(p[0].decode("utf-8"))
        kareler = [cerceve_coz(x) for x in p[1:]]
        bekle(ayar.get("type") == "usb_video_config" and ayar.get("width", 0) > 0, "ornek kayit: ayar")
        bekle(len(kareler) > 10 and all(k is not None for k in kareler) and kareler[0][0], "ornek kayit: %d kare, ilki anahtar"
              % len(kareler))
        ptsler = [k[1] for k in kareler]
        bekle(all(b >= a for a, b in zip(ptsler, ptsler[1:])), "ornek kayit: pts artan")
        bekle(p[1][9:14] == b"\x00\x00\x00\x01\x67", "ornek kayit: anahtar kare SPS ile basliyor")
    print("SONUC: hepsi gecti" if hata[0] == 0 else "SONUC: %d sinama kaldi" % hata[0])
    return 0 if hata[0] == 0 else 1


def main():
    arg = sys.argv[1:]
    if not arg:
        print(__doc__)
        return CIKIS_COKME
    if arg[0] == "--sinama":
        return sinama(arg[1] if len(arg) > 1 else None)
    if arg[0] == "--hat-sinama":
        return hat_sinama()
    if arg[0] == "--ag-sinama":
        return ag_sinama(arg[1] if len(arg) > 1 else None, float(arg[2]) if len(arg) > 2 else 10)
    try:
        os.makedirs(STATE_DIR, exist_ok=True)
        with open(PID_DOSYASI, "w") as f:
            f.write(str(os.getpid()))
    except Exception:
        pass
    try:
        return pencere_calistir(arg[0])
    except Exception as e:
        import traceback
        kayit("HATA: %s\n%s" % (e, traceback.format_exc()))
        return CIKIS_COKME
    finally:
        try:
            with open(PID_DOSYASI) as f:
                if f.read().strip() == str(os.getpid()):
                    os.remove(PID_DOSYASI)
        except Exception:
            pass


if __name__ == "__main__":
    sys.exit(main())
