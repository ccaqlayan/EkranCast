#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
EkranCast kablosuz baglanti yardimcisi (Pardus / Linux tahta). Windows programindaki Kablosuz.cs + YerelSunucu.cs
ile ayni isi yapar; yalnizca python3 standart kutuphanesi (3.7 uyumlu).

- Yalnizca 127.0.0.1:38081'de dinler (agdan erisilemez). Tahtadaki "Tablete baglan" sayfasini (baglan.html) verir.
- Tableti agda bulur (UDP 38091 yayini + kendi /24 aginda 8080 taramasi), karekodla eslesir, hatirlar.
- Guvenlik: anahtar yalnizca dogru kod ve (karekodda) bu tahtanin adresinden istenince verilir; sonraki
  baglantilarda tabletin yaniti tabletin anahtariyla imzalidir ve imzadaki adres baglanilan adresle ayni olmalidir.

Kullanim: ekrancast-kablosuz.py [--sinama]
"""
import base64
import hashlib
import hmac
import json
import os
import random
import re
import secrets
import socket
import sys
import threading
import time
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = 38081
UDP_PORT = 38091
USB_PORT = 38080
EN_COK = 20
SURUM = "1.0.49"
DIR = os.path.dirname(os.path.realpath(__file__))
STATE_DIR = os.path.join(os.environ.get("XDG_STATE_HOME") or os.path.expanduser("~/.local/state"), "ekrancast-usb")
DOSYA = os.path.join(STATE_DIR, "tabletler.json")
LOG = os.path.join(STATE_DIR, "kayit.txt")
USB_DURUM = os.path.join(STATE_DIR, "usb-durum")
USB_DURUMLARI = ("yok", "baglaniyor", "bagli", "uygulama", "izin", "yetki")
HEX32 = re.compile(r"^[0-9a-f]{32}$")
IPV4 = re.compile(r"^(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])){3}$")

# Proxy ayarlari yerel ag isteklerini bozmasin
_acici = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def kayit(metin):
    try:
        os.makedirs(STATE_DIR, exist_ok=True)
        with open(LOG, "a", encoding="utf-8") as f:
            f.write(time.strftime("%Y-%m-%d %H:%M:%S") + " [kablosuz] " + metin + "\n")
    except Exception:
        pass


def http_get(adres, zaman_asimi):
    """(durum, govde) ya da (0, None)."""
    try:
        with _acici.open(adres, timeout=zaman_asimi) as y:
            return y.status, y.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        try:
            return e.code, e.read().decode("utf-8", "replace")
        except Exception:
            return e.code, None
    except Exception:
        return 0, None


def json_nesne(metin):
    try:
        v = json.loads(metin)
        return v if isinstance(v, dict) else None
    except Exception:
        return None


def kim_metni(nonce, tahta, kimlik, ip, port, eski, unut, ad):
    return "|".join(["ekrancast-kim", nonce, tahta, kimlik, ip, str(port), "1" if eski else "0", ",".join(unut), ad])


def imza(anahtar, metin):
    return hmac.new(anahtar.encode("utf-8"), metin.encode("utf-8"), hashlib.sha256).hexdigest()


def usb_durumu(dosya=None):
    """Arka plan izleyicisinin (ekrancast-usb.sh --arka) yazdigi "durum pid"; izleyici calismiyorsa "kapali"."""
    try:
        with open(dosya or USB_DURUM, encoding="utf-8") as f:
            parca = f.read().split()
        durum, pid = parca[0], int(parca[1])
        os.kill(pid, 0)
        return durum if durum in USB_DURUMLARI else "yok"
    except PermissionError:
        return durum if durum in USB_DURUMLARI else "yok"
    except Exception:
        return "kapali"


def rastgele_rakam(n):
    return "".join(str(secrets.randbelow(10)) for _ in range(n))


def yerel_adresler():
    """Varsayilan yoldaki adres once; en cok 3."""
    out = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            s.connect(("10.255.255.255", 1))
            out.append(s.getsockname()[0])
        finally:
            s.close()
    except Exception:
        pass
    try:
        for bilgi in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            out.append(bilgi[4][0])
    except Exception:
        pass
    sonuc = []
    for a in out:
        if a.startswith("127.") or a.startswith("169.254.") or a in sonuc:
            continue
        sonuc.append(a)
    return sonuc[:3]


class Kablosuz(object):
    def __init__(self, dosya):
        self.dosya = dosya
        self.kilit = threading.RLock()
        self.tabletler = []  # dict: kimlik, anahtar, ad, ip, port, son, dogrulandi
        self.tahta = None
        self.eslesme = None
        self.son_yoklama = 0.0
        self.son_tarama = 0.0
        self.adres_mesaji = None
        self.is_ = None
        self.durdur = False
        self.yukle()

    # ------------------------------------------------------------ dosya
    def yukle(self):
        with self.kilit:
            try:
                with open(self.dosya, encoding="utf-8") as f:
                    n = json.load(f)
                t = n.get("tahta")
                if isinstance(t, str) and HEX32.match(t):
                    self.tahta = t
                for k in n.get("tabletler") or []:
                    if not isinstance(k, dict):
                        continue
                    kim, an = k.get("kimlik"), k.get("anahtar")
                    if not (isinstance(kim, str) and isinstance(an, str) and HEX32.match(kim) and HEX32.match(an)):
                        continue
                    self.tabletler.append({"kimlik": kim, "anahtar": an, "ad": k.get("ad") or "", "ip": k.get("ip"),
                                           "port": int(k.get("port") or 8080), "son": int(k.get("son") or 0),
                                           "dogrulandi": 0.0})
            except FileNotFoundError:
                pass
            except Exception as e:
                kayit("Tablet listesi okunamadi: %s" % e)
            if not self.tahta:
                self.tahta = secrets.token_hex(16)
                self.kaydet()

    def kaydet(self):
        with self.kilit:
            try:
                os.makedirs(os.path.dirname(self.dosya), exist_ok=True)
                n = {"surum": 1, "tahta": self.tahta, "tabletler": [
                    {"kimlik": t["kimlik"], "anahtar": t["anahtar"], "ad": t["ad"], "ip": t["ip"], "port": t["port"],
                     "son": t["son"]} for t in self.tabletler]}
                gecici = self.dosya + ".yeni"
                fd = os.open(gecici, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
                with os.fdopen(fd, "w", encoding="utf-8") as f:
                    json.dump(n, f, ensure_ascii=False)
                os.replace(gecici, self.dosya)
            except Exception as e:
                kayit("Tablet listesi yazilamadi: %s" % e)

    # ------------------------------------------------------------ adresler
    @staticmethod
    def cevrimici(t):
        return time.time() - t["dogrulandi"] < 20

    def ozet(self):
        liste = [{"k": t["kimlik"][:12], "a": (t["ad"] or "")[:40]} for t in self.tabletler[:EN_COK]]
        if not liste:
            return ""
        ham = json.dumps(liste, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        return base64.urlsafe_b64encode(ham).decode("ascii").rstrip("=")

    def tahta_eki(self):
        with self.kilit:
            o = self.ozet()
            return "&t=" + self.tahta + ("&h=" + o if o else "")

    def baglanti_adresi(self, t):
        return "http://%s:%d/#a=%s&tam=1%s" % (t["ip"], t["port"], t["anahtar"], self.tahta_eki())

    def usb_adresi(self):
        return "http://localhost:%d/#tam=1%s" % (USB_PORT, self.tahta_eki())

    # ------------------------------------------------------------ API
    def durum(self):
        self.son_yoklama = time.time()
        self.baslat()
        usb = False
        d, g = http_get("http://127.0.0.1:%d/health" % USB_PORT, 0.6)
        if d == 200 and g and '"broadcastStatus"' in g:
            usb = True
        with self.kilit:
            n = {"surum": SURUM, "tahta": self.tahta, "usb": usb, "usbDurum": usb_durumu(), "usbAdres": self.usb_adresi(),
                 "adresler": yerel_adresler(), "adresMesaji": self.adres_mesaji,
                 "tabletler": [{"k": t["kimlik"][:12], "ad": t["ad"] or "EkranCast Tableti",
                                "cevrimici": self.cevrimici(t), "ip": t["ip"]} for t in self.tabletler],
                 "eslesme": None}
            e = self.eslesme
            if e:
                kalan = max(0, int(e["bitis"] - time.time()))
                if kalan == 0 and e["durum"] == "bekliyor":
                    e["durum"] = "hata"
                    e["mesaj"] = "Kodun süresi doldu. Yeni kod alın."
                n["eslesme"] = {"kod": e["kod"], "qr": e["qr"], "kalanSn": kalan, "durum": e["durum"],
                                "mesaj": e["mesaj"], "adres": e["adres"]}
            return n

    def eslesme_baslat(self):
        adresler = yerel_adresler()
        kod = rastgele_rakam(8)
        with self.kilit:
            self.eslesme = {"kod": kod, "adresler": adresler, "bitis": time.time() + 180, "durum": "bekliyor",
                            "qr": "ekrancast:tahta?k=" + kod + ("&m=" + ",".join(adresler) if adresler else ""),
                            "mesaj": "Tablette Tahtaya bağlan'a dokunup karekodu okutun.", "adres": None}
            self.son_tarama = 0.0
        kayit("Kablosuz eslesme basladi (adresler: %s)" % ", ".join(adresler))

    def eslesme_iptal(self):
        with self.kilit:
            self.eslesme = None

    def baglan(self, kisa):
        with self.kilit:
            t = next((x for x in self.tabletler if x["kimlik"][:12] == kisa), None)
        if t is None:
            return {"tamam": False, "hata": "Bu tablet artık hatırlanmıyor."}
        if t["ip"] and self.kim(t["ip"], t["port"], t):
            with self.kilit:
                kayit("Kablosuz baglaniliyor: %s %s:%d" % (t["ad"], t["ip"], t["port"]))
                return {"tamam": True, "adres": self.baglanti_adresi(t)}
        return {"tamam": False, "hata": "Tablete ulaşılamadı. Tablette EkranCast açık mı, aynı Wi-Fi ağında mı?"}

    def adresle_baglan(self, ip):
        if not isinstance(ip, str) or not IPV4.match(ip):
            with self.kilit:
                self.adres_mesaji = "Adres geçersiz."
            return
        with self.kilit:
            self.adres_mesaji = ip + " deneniyor…"

        def calis():
            d, g = http_get("http://%s:8080/health" % ip, 2.5)
            if d != 200 or not g or '"ekrancast"' not in g:
                s = ip + " adresinde EkranCast bulunamadı. Tablette EkranCast açık mı?"
            elif self.adayi_isle(ip, 8080, '"eslesme":true' in g):
                s = ip + " bulundu."
            else:
                s = ip + " adresindeki tablet bu tahtayı tanımıyor. Karekodu okutun."
            with self.kilit:
                self.adres_mesaji = s

        threading.Thread(target=calis, daemon=True).start()

    # ------------------------------------------------------------ arama
    def baslat(self):
        with self.kilit:
            if self.is_ is not None and self.is_.is_alive():
                return
            self.is_ = threading.Thread(target=self.dongu, daemon=True)
            self.is_.start()

    def eslesiyor(self):
        with self.kilit:
            e = self.eslesme
            return bool(e and e["durum"] == "bekliyor" and e["bitis"] > time.time())

    def dongu(self):
        while not self.durdur:
            es = self.eslesiyor()
            if time.time() - self.son_yoklama < 15:
                try:
                    self.tur(es)
                except Exception as e:
                    kayit("Kablosuz arama hatasi: %s" % e)
            time.sleep(0.7 if es else 3)

    def tur(self, es):
        adaylar = {}  # ip -> (port, eslesme bekliyor)
        self.udp_ara(adaylar, es)
        with self.kilit:
            for t in self.tabletler:
                if t["ip"] and (time.time() - t["dogrulandi"] > 8) and t["ip"] not in adaylar:
                    adaylar[t["ip"]] = (t["port"], False)
            eksik = any(not self.cevrimici(t) for t in self.tabletler)
        if (es or eksik) and time.time() - self.son_tarama > (8 if es else 30):
            self.son_tarama = time.time()
            self.tara(adaylar)
        for ip, (port, e) in list(adaylar.items()):
            if self.durdur:
                return
            self.adayi_isle(ip, port, e)

    def adayi_isle(self, ip, port, eslesme_bekliyor):
        kod = None
        with self.kilit:
            e = self.eslesme
            if e and e["durum"] == "bekliyor" and e["bitis"] > time.time():
                kod = e["kod"]
        if kod and eslesme_bekliyor and self.eslestir(ip, port, kod):
            return True
        sonuc = False
        with self.kilit:
            liste = list(self.tabletler)
        for t in liste:
            if self.cevrimici(t) and t["ip"] == ip and time.time() - t["dogrulandi"] < 8:
                sonuc = True
                continue
            if self.kim(ip, port, t):
                sonuc = True
        return sonuc

    def eslesme_mesaji(self, m):
        with self.kilit:
            if self.eslesme:
                self.eslesme["mesaj"] = m

    def eslestir(self, ip, port, kod):
        self.eslesme_mesaji("Tablet bulundu (%s), eşleşiliyor… Kod elle yazıldıysa tablette İzin ver'e dokunun." % ip)
        d, g = http_get("http://%s:%d/masaustu/eslestir?kod=%s&t=%s" % (ip, port, kod, self.tahta), 75)
        if d != 200:
            hata = (json_nesne(g) or {}).get("hata")
            if d in (403, 429):
                if hata == "kaynak":
                    self.eslesme_mesaji("Tablet bu tahtanın adresini doğrulayamadı (%s). Karekodu yeniden okutun." % ip)
                elif hata == "onaylanmadi":
                    self.eslesme_mesaji("Tablette bağlantıya izin verilmedi.")
                else:
                    self.eslesme_mesaji("Kod tutmadı. Yeni kod alıp yeniden deneyin.")
            return False
        n = json_nesne(g) or {}
        kimlik, anahtar = n.get("kimlik"), n.get("anahtar")
        if not (isinstance(kimlik, str) and isinstance(anahtar, str) and HEX32.match(kimlik) and HEX32.match(anahtar)):
            return False
        t = {"kimlik": kimlik, "anahtar": anahtar, "ad": n.get("ad") or "", "ip": ip,
             "port": int(n.get("port") or port), "son": int(time.time() * 1000), "dogrulandi": 0.0}
        with self.kilit:
            self.tabletler = [t] + [x for x in self.tabletler if x["kimlik"] != kimlik]
            del self.tabletler[EN_COK:]
        self.kaydet()
        kayit("Kablosuz eslesildi: %s %s:%d" % (t["ad"], ip, t["port"]))
        dogru = self.kim(ip, t["port"], t)
        with self.kilit:
            if self.eslesme:
                if dogru:
                    self.eslesme.update(durum="tamam", mesaj="Bağlandı: %s. Açılıyor…" % t["ad"],
                                        adres=self.baglanti_adresi(t))
                else:
                    self.eslesme.update(durum="hata", mesaj="Tablet eşleşti ama doğrulanamadı. Listeden BAĞLAN'a dokunun.")
        return True

    def kim(self, ip, port, t):
        nonce = secrets.token_hex(16)
        tahta = self.tahta
        d, g = http_get("http://%s:%d/masaustu/kim?n=%s&t=%s&k=%s" % (ip, port, nonce, tahta, t["kimlik"][:12]), 2.5)
        n = json_nesne(g) if d == 200 else None
        if not n or n.get("tamam") is not True:
            return False
        kimlik, y_ip, y_port = n.get("kimlik"), n.get("ip"), n.get("port")
        eski = n.get("eski") is True
        ad = n.get("ad") if isinstance(n.get("ad"), str) else ""
        unut = [x for x in (n.get("unut") or []) if isinstance(x, str)]
        im = n.get("imza")
        if kimlik != t["kimlik"] or y_ip != ip or y_port != port or not isinstance(im, str):
            return False
        if not hmac.compare_digest(imza(t["anahtar"], kim_metni(nonce, tahta, kimlik, y_ip, y_port, eski, unut, ad)), im):
            return False
        degisti = False
        with self.kilit:
            if eski:
                self.tabletler = [x for x in self.tabletler if x["kimlik"] != t["kimlik"]]
                kayit("Tablet kimligini sifirlamis, eski kayit silindi: %s" % t["ad"])
                degisti = True
            else:
                k = next((x for x in self.tabletler if x["kimlik"] == t["kimlik"]), None)
                if k is not None:
                    if k["ip"] != ip or k["port"] != port or (ad and k["ad"] != ad):
                        degisti = True
                    k["ip"], k["port"] = ip, port
                    if ad:
                        k["ad"] = ad
                    k["dogrulandi"] = time.time()
                    if time.time() * 1000 - k["son"] > 3600000:
                        k["son"] = int(time.time() * 1000)
                        degisti = True
                if unut:
                    once = len(self.tabletler)
                    self.tabletler = [x for x in self.tabletler if x["kimlik"][:12] not in unut]
                    if len(self.tabletler) != once:
                        kayit("Tabletten istenen kayit silme uygulandi (%d)" % (once - len(self.tabletler)))
                        degisti = True
        if degisti:
            self.kaydet()
        return not eski

    def udp_ara(self, adaylar, es):
        with self.kilit:
            kisalar = [t["kimlik"][:12] for t in self.tabletler]
        if not kisalar and not es:
            return
        veri = json.dumps({"t": "ekrancast_ara", "k": kisalar, "e": es}).encode("utf-8")
        try:
            u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            try:
                u.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
                u.settimeout(0.25)
                hedefler = ["255.255.255.255"] + [".".join(a.split(".")[:3]) + ".255" for a in yerel_adresler()]
                for h in hedefler:
                    try:
                        u.sendto(veri, (h, UDP_PORT))
                    except Exception:
                        pass
                bitis = time.time() + 0.6
                while time.time() < bitis:
                    try:
                        yanit, kaynak = u.recvfrom(2048)
                    except socket.timeout:
                        continue
                    n = json_nesne(yanit.decode("utf-8", "replace"))
                    if not n or n.get("t") != "ekrancast_burada":
                        continue
                    port = n.get("port")
                    if isinstance(port, int) and 1024 <= port <= 65535:
                        adaylar[kaynak[0]] = (port, n.get("e") is True)
            finally:
                u.close()
        except Exception as e:
            kayit("UDP arama yapilamadi: %s" % e)

    def tara(self, adaylar):
        for yerel in yerel_adresler()[:2]:
            onek = ".".join(yerel.split(".")[:3]) + "."
            hedefler = [onek + str(i) for i in range(1, 255) if onek + str(i) != yerel and onek + str(i) not in adaylar]
            acik = []
            kilit = threading.Lock()

            def dene(ip):
                s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
                s.settimeout(0.45)
                try:
                    if s.connect_ex((ip, 8080)) == 0:
                        with kilit:
                            acik.append(ip)
                except Exception:
                    pass
                finally:
                    s.close()

            for b in range(0, len(hedefler), 32):
                if self.durdur:
                    return
                isler = [threading.Thread(target=dene, args=(ip,), daemon=True) for ip in hedefler[b:b + 32]]
                for th in isler:
                    th.start()
                for th in isler:
                    th.join(1)
            for ip in acik:
                d, g = http_get("http://%s:8080/health" % ip, 1.5)
                if d == 200 and g and '"ekrancast"' in g:
                    adaylar[ip] = (8080, '"eslesme":true' in g)


MOTOR = None


class Isleyici(BaseHTTPRequestHandler):
    server_version = "EkranCast"
    sys_version = ""

    def log_message(self, *args):
        pass

    def izinli(self, post):
        if self.headers.get("Host") not in ("127.0.0.1:%d" % PORT, "localhost:%d" % PORT):
            return False
        if post and self.headers.get("X-EkranCast") != "1":
            return False
        return True

    def yanitla(self, durum, tur, govde):
        self.send_response(durum)
        self.send_header("Content-Type", tur)
        self.send_header("Content-Length", str(len(govde)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(govde)

    def json_yanit(self, n):
        self.yanitla(200, "application/json; charset=utf-8", json.dumps(n, ensure_ascii=False).encode("utf-8"))

    def dosya(self, ad, tur):
        try:
            with open(os.path.join(DIR, ad), "rb") as f:
                self.yanitla(200, tur, f.read())
        except Exception:
            self.yanitla(404, "text/plain; charset=utf-8", "Yok".encode("utf-8"))

    def do_GET(self):
        if not self.izinli(False):
            return self.yanitla(403, "text/plain; charset=utf-8", b"Yasak")
        yol = self.path.split("?", 1)[0]
        if yol in ("/", "/baglan.html"):
            return self.dosya("baglan.html", "text/html; charset=utf-8")
        if yol == "/qr.js":
            return self.dosya("qr.js", "application/javascript; charset=utf-8")
        if yol == "/ekrancast.png":
            return self.dosya("ekrancast.png", "image/png")
        if yol == "/api/durum":
            return self.json_yanit(MOTOR.durum())
        self.yanitla(404, "text/plain; charset=utf-8", "Bulunamadı".encode("utf-8"))

    def do_POST(self):
        if not self.izinli(True):
            return self.yanitla(403, "text/plain; charset=utf-8", b"Yasak")
        try:
            uz = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            uz = -1
        if uz < 0 or uz > 8192:
            return self.yanitla(400, "text/plain; charset=utf-8", b"Gecersiz")
        govde = json_nesne(self.rfile.read(uz).decode("utf-8", "replace")) or {}
        yol = self.path.split("?", 1)[0]
        if yol == "/api/eslesme/baslat":
            MOTOR.eslesme_baslat()
            return self.json_yanit({"tamam": True})
        if yol == "/api/eslesme/iptal":
            MOTOR.eslesme_iptal()
            return self.json_yanit({"tamam": True})
        if yol == "/api/eslesme/adres":
            MOTOR.adresle_baglan(govde.get("ip"))
            return self.json_yanit({"tamam": True})
        if yol == "/api/baglan":
            k = govde.get("k")
            return self.json_yanit(MOTOR.baglan(k if isinstance(k, str) else ""))
        self.yanitla(404, "text/plain; charset=utf-8", "Bulunamadı".encode("utf-8"))


def sinama():
    hata = []

    def bekle(k, ad):
        print(("GECTI  " if k else "KALDI  ") + ad)
        if not k:
            hata.append(ad)

    bekle(imza("Jefe", "what do ya want for nothing?") ==
          "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", "HMAC-SHA256")
    km = kim_metni("ab" * 16, "0123456789abcdef0123456789abcdef", "72f5f1616572461b06ed97184b8db5c4",
                   "192.168.1.182", 8080, False, ["aaaaaaaaaaaa"], "Öğretmen Tableti")
    bekle(imza("17c2ddae9a40a0367de545e359313861", km) ==
          "0afddb02543c0f00ac87123a2090314d6b085d5850a1d35372acaecf68459bb7", "imza (tablet ve Windows ile ayni)")
    kod = rastgele_rakam(8)
    bekle(len(kod) == 8 and kod.isdigit(), "8 haneli kod")
    import tempfile
    d = os.path.join(tempfile.mkdtemp(), "t.json")
    m = Kablosuz(d)
    bekle(re.match(r"^&t=[0-9a-f]{32}$", m.tahta_eki()) is not None, "tahta kimligi")
    bekle(Kablosuz(d).tahta == m.tahta, "tahta kimligi kalici")
    bekle(oct(os.stat(d).st_mode & 0o777) in ("0o600", "0o666"), "dosya izni")
    m.tabletler.append({"kimlik": "72f5f1616572461b06ed97184b8db5c4", "anahtar": "0" * 32, "ad": "Öğ", "ip": "1.2.3.4",
                        "port": 8080, "son": 0, "dogrulandi": 0.0})
    o = m.ozet()
    bekle(json.loads(base64.urlsafe_b64decode(o + "=" * (-len(o) % 4)).decode("utf-8")) == [{"k": "72f5f1616572", "a": "Öğ"}],
          "hatirlanan ozeti (site ile ayni bicim)")
    m.eslesme_baslat()
    bekle(m.eslesme["qr"].startswith("ekrancast:tahta?k=" + m.eslesme["kod"]), "eslesme karekodu")
    gd = os.path.join(tempfile.mkdtemp(), "usb-durum")
    bekle(usb_durumu(gd) == "kapali", "usb durumu: dosya yok -> kapali")
    with open(gd, "w") as f:
        f.write("izin %d\n" % os.getpid())
    bekle(usb_durumu(gd) == "izin", "usb durumu: izleyici calisiyor")
    with open(gd, "w") as f:
        f.write("bagli 999999999\n")
    bekle(usb_durumu(gd) == "kapali", "usb durumu: izleyici olmus")
    for ad in ("baglan.html", "qr.js"):
        bekle(os.path.getsize(os.path.join(DIR, ad)) > 1000, "dosya " + ad)
    print("SONUC: hepsi gecti" if not hata else "SONUC: %d sinama kaldi" % len(hata))
    return 0 if not hata else 1


def main():
    global MOTOR
    if len(sys.argv) > 1 and sys.argv[1] == "--sinama":
        sys.exit(sinama())
    os.makedirs(STATE_DIR, exist_ok=True)
    MOTOR = Kablosuz(DOSYA)
    try:
        sunucu = ThreadingHTTPServer(("127.0.0.1", PORT), Isleyici)
    except OSError as e:
        kayit("Yerel sayfa sunucusu acilamadi (%d): %s" % (PORT, e))
        sys.exit(1)
    sunucu.daemon_threads = True
    kayit("Yerel sayfa sunucusu acildi: http://127.0.0.1:%d/" % PORT)
    sunucu.serve_forever()


if __name__ == "__main__":
    main()
