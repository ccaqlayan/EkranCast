#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
EkranCast Tahta karsilama penceresi (Pardus / Linux, GTK3).

Tam ekran, dokunmatik tahtaya uygun pencere: hatirlanan tabletler (BAGLAN), yeni tablet icin karekod,
USB durumu, ayarlar ve sorun giderme. Eslesme/arama/imza mantigi pencerede degil, ayni klasordeki
ekrancast-kablosuz.py yardimcisindadir (127.0.0.1:38081); pencere onun API'sini kullanir.
Goruntu hizli goruntuleyicide (ekrancast-goruntu.py) acilir, olmazsa Chrome'da: ekrancast-usb.sh --ac ADRES.
"Chrome'da" dugmeleri her zaman Chrome'u acar: ekrancast-usb.sh --chrome ADRES.

Kullanim: ekrancast-tahta.py [--sinama [qr_vektorleri.txt]]
python3.7 uyumlu. GTK (python3-gi) yalnizca pencere acilirken yuklenir; yoksa cikis kodu 3 (betik eski sayfayi acar).
"""
import json
import os
import re
import socket
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request

DIR = os.path.dirname(os.path.realpath(__file__))
sys.path.insert(0, DIR)
import ekrancast_qr  # noqa: E402

AD = "EkranCast Tahta"
UYGULAMA_KIMLIGI = "tr.com.caqlayan.ekrancast.tahta"
API = "http://127.0.0.1:38081"
STATE_DIR = os.path.join(os.environ.get("XDG_STATE_HOME") or os.path.expanduser("~/.local/state"), "ekrancast-usb")
LOG = os.path.join(STATE_DIR, "kayit.txt")
HAZIR = os.path.join(STATE_DIR, "tahta-hazir")
KIOSK = os.path.join(STATE_DIR, "kiosk")
CHROME = os.path.join(STATE_DIR, "chrome")
AUTOSTART = os.path.join(os.path.expanduser("~/.config/autostart"), "ekrancast-usb.desktop")
BETIK = os.path.join(DIR, "ekrancast-usb.sh")
YARDIMCI = os.path.join(DIR, "ekrancast-kablosuz.py")
IPV4 = re.compile(r"^(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])){3}$")

# Tema (koyu): zemin, kart, vurgu ve durum renkleri
ZEMIN = "#0f172a"
KART = "#1e293b"
KART_IC = "#0f172a"
CIZGI = "#334155"
YAZI = "#e5edf7"
SOLUK = "#94a3b8"
VURGU = "#00e5ff"
YESIL = "#22c55e"
SARI = "#facc15"
GRI = "#94a3b8"
KIRMIZI = "#fca5a5"

_acici = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def kayit(metin):
    try:
        os.makedirs(STATE_DIR, exist_ok=True)
        with open(LOG, "a", encoding="utf-8") as f:
            f.write(time.strftime("%Y-%m-%d %H:%M:%S") + " [pencere] " + metin + "\n")
    except Exception:
        pass


def surum_oku():
    try:
        with open(YARDIMCI, encoding="utf-8") as f:
            m = re.search(r'^SURUM = "([0-9.]+)"', f.read(), re.M)
            return m.group(1) if m else ""
    except Exception:
        return ""


# ---------------------------------------------------------------- yardimci API
def api_get(yol, zaman_asimi=2.0):
    try:
        with _acici.open(API + yol, timeout=zaman_asimi) as y:
            v = json.loads(y.read().decode("utf-8", "replace"))
            return v if isinstance(v, dict) else None
    except Exception:
        return None


def api_post(yol, govde=None, zaman_asimi=10.0):
    veri = json.dumps(govde or {}).encode("utf-8")
    istek = urllib.request.Request(API + yol, data=veri, method="POST",
                                   headers={"X-EkranCast": "1", "Content-Type": "application/json"})
    try:
        with _acici.open(istek, timeout=zaman_asimi) as y:
            v = json.loads(y.read().decode("utf-8", "replace"))
            return v if isinstance(v, dict) else None
    except Exception:
        return None


def yardimci_calisiyor():
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.settimeout(0.5)
    try:
        return s.connect_ex(("127.0.0.1", 38081)) == 0
    except Exception:
        return False
    finally:
        s.close()


def yardimciyi_baslat():
    if yardimci_calisiyor() or not os.path.isfile(YARDIMCI):
        return
    try:
        subprocess.Popen([sys.executable or "python3", YARDIMCI], stdin=subprocess.DEVNULL,
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
        kayit("Kablosuz yardimci pencereden baslatildi")
    except Exception as e:
        kayit("Kablosuz yardimci baslatilamadi: %s" % e)


# Izleyici hep kapaniyorsa (orn. adb indirilemiyor) her dakika denenmez: 1, 5, 15 dk arayla en cok 5 kez.
IZLEYICI_ARALIKLAR_SN = (60.0, 300.0, 900.0)
IZLEYICI_EN_COK = 5
_izleyici_son = [None]
_izleyici_deneme = [0]


def izleyici_baslatilmali(d, son, simdi, deneme=0):
    """Yardimci "USB izleyicisi calismiyor" diyorsa izleyici yeniden baslatilir (artan arayla, sinirli sayida)."""
    if not d or d.get("usb") or d.get("usbDurum") != "kapali" or deneme >= IZLEYICI_EN_COK:
        return False
    if son is None:
        return True
    return simdi - son >= IZLEYICI_ARALIKLAR_SN[min(deneme - 1, len(IZLEYICI_ARALIKLAR_SN) - 1)] if deneme else True


def izleyiciyi_baslat(d):
    """USB arka plan izleyicisini (ekrancast-usb.sh --arka) ayrik baslatir. Cift calismayi betigin kilidi engeller."""
    simdi = time.monotonic()
    if not izleyici_baslatilmali(d, _izleyici_son[0], simdi, _izleyici_deneme[0]) or not os.path.isfile(BETIK):
        return False
    _izleyici_son[0] = simdi
    _izleyici_deneme[0] += 1
    try:
        # EKRANCAST_OTOMATIK: kendiliginden baslatilan izleyici adb hatasinda ekrana bildirim cikarmaz (yalniz kayit).
        subprocess.Popen(["bash", BETIK, "--arka"], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL, start_new_session=True, env=dict(os.environ, EKRANCAST_OTOMATIK="1"))
        kayit("USB izleyicisi calismiyordu; pencereden yeniden baslatildi (%d. deneme)" % _izleyici_deneme[0])
        return True
    except Exception as e:
        kayit("USB izleyicisi baslatilamadi: %s" % e)
        return False


def goruntuyu_ac(adres, chrome=False):
    """Goruntuyu acar: hizli goruntuleyici (olmazsa Chrome) ya da chrome=True ise dogrudan Chrome. Secimi betik yapar."""
    if not adres or not adres.startswith("http"):
        return False
    try:
        subprocess.Popen(["bash", BETIK, "--chrome" if chrome else "--ac", adres], stdin=subprocess.DEVNULL,
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
        return True
    except Exception as e:
        kayit("Goruntu acilamadi: %s" % e)
        return False


# ---------------------------------------------------------------- gorunum modeli (GTK'siz sinanir)
USB_METINLERI = {
    "bagli": ("Tablet kabloyla bağlı", "yesil"),
    "yok": ("USB: tablet takılı değil", "gri"),
    "izin": ("USB: tablette izin sorusunu onaylayın", "sari"),
    "yetki": ("USB izni yok (BT sorumlusu bt-usb-izni.sh)", "sari"),
    "uygulama": ("USB: tablette EkranCast açılıyor…", "gri"),
    "baglaniyor": ("USB: tablet bağlanıyor…", "gri"),
    "kapali": ("USB izleyicisi çalışmıyor", "sari"),
}


def kod_yaz(k):
    return k[:4] + " " + k[4:] if isinstance(k, str) and len(k) == 8 else (k or "-")


def gorunum(d):
    """/api/durum yanitindan ekranda gosterilecekleri hesaplar."""
    if not d:
        return {"ulasilamadi": True}
    usb_durum = d.get("usbDurum") or "yok"
    if d.get("usb"):
        usb_durum = "bagli"
    metin, renk = USB_METINLERI.get(usb_durum, USB_METINLERI["yok"])
    tabletler = []
    for t in d.get("tabletler") or []:
        if not isinstance(t, dict) or not isinstance(t.get("k"), str):
            continue
        acik = t.get("cevrimici") is True
        tabletler.append({
            "k": t["k"],
            "ad": t.get("ad") or "EkranCast Tableti",
            "cevrimici": acik,
            "alt": ("Hazır · " + str(t.get("ip") or "")) if acik else "Çevrimdışı (tablette EkranCast kapalı ya da başka ağda)",
        })
    e = d.get("eslesme")
    es = None
    if isinstance(e, dict):
        kalan = int(e.get("kalanSn") or 0)
        es = {
            "kod": kod_yaz(e.get("kod")),
            "qr": e.get("qr") or "",
            "kalan": ("Kod %d dakika geçerli" % max(1, (kalan + 59) // 60)) if kalan > 0 else "Kodun süresi doldu",
            "kalanSn": kalan,
            "durum": e.get("durum") or "",
            "mesaj": e.get("mesaj") or "",
            "hata": e.get("durum") == "hata",
            "adres": e.get("adres"),
        }
    return {
        "ulasilamadi": False,
        "usb": {"metin": metin, "renk": renk, "serit": usb_durum == "bagli"},
        "usbAdres": d.get("usbAdres"),
        "tabletler": tabletler,
        "eslesme": es,
        "adresler": ", ".join(d.get("adresler") or []) or "-",
        "adresMesaji": d.get("adresMesaji") or "",
        "surum": d.get("surum") or "",
    }


def kod_yenilensin_mi(g, gorunur, son_istek, tamam_zamani, simdi):
    """Pencere ondeyken karekod hep gecerli kalsin: yoksa, suresi dolduysa ya da eslesme bitip 10 sn gectiyse."""
    if not gorunur or g.get("ulasilamadi") or simdi - son_istek < 5:
        return False
    e = g.get("eslesme")
    if e is None:
        return True
    if e["kalanSn"] <= 0:
        return True
    if e["durum"] == "tamam" and tamam_zamani and simdi - tamam_zamani > 10:
        return True
    return False


def ip_gecerli(ip):
    return isinstance(ip, str) and IPV4.match(ip) is not None


def autostart_icerigi():
    return ("[Desktop Entry]\nType=Application\nName=%s (arka plan)\nExec=\"%s\" --arka\nIcon=%s\n"
            "Terminal=false\nNoDisplay=true\nX-GNOME-Autostart-enabled=true\n"
            % (AD, BETIK, os.path.join(DIR, "ekrancast.png")))


# ---------------------------------------------------------------- sinama
def sinama(vektor_yolu=None):
    hata = []

    def bekle(k, ad):
        print(("GECTI  " if k else "KALDI  ") + ad)
        if not k:
            hata.append(ad)

    if vektor_yolu is None:
        aday = os.path.join(DIR, "..", "app", "src", "test", "resources", "qr_vektorleri.txt")
        vektor_yolu = aday if os.path.isfile(aday) else None
    if vektor_yolu:
        gecen, toplam, ilk = ekrancast_qr.vektorleri_sina(vektor_yolu)
        bekle(toplam > 0 and gecen == toplam, "karekod vektorleri qr.js ile birebir (%d/%d) %s" % (gecen, toplam, ilk or ""))
    r = ekrancast_qr.encode("ekrancast:tahta?k=12345678&m=192.168.1.50")
    bekle(r["size"] == 17 + 4 * r["version"], "karekod boyutu")

    bekle(gorunum(None) == {"ulasilamadi": True}, "yardimciya ulasilamadi")
    d = {"surum": "1.0.42", "usb": False, "usbDurum": "izin", "usbAdres": "http://localhost:38080/#tam=1",
         "adresler": ["192.168.1.50"], "adresMesaji": None, "tabletler": [], "eslesme": None}
    g = gorunum(d)
    bekle(g["tabletler"] == [] and g["eslesme"] is None, "bos liste")
    bekle(g["usb"]["renk"] == "sari" and not g["usb"]["serit"], "usb izin bekleniyor (sari)")
    d["usb"] = True
    bekle(gorunum(d)["usb"]["serit"] and gorunum(d)["usb"]["renk"] == "yesil", "usb bagli seridi")
    d["usb"] = False
    d["usbDurum"] = "bilinmeyen"
    bekle(gorunum(d)["usb"]["renk"] == "gri", "bilinmeyen usb durumu")
    d["tabletler"] = [{"k": "72f5f1616572", "ad": "Öğretmen", "cevrimici": True, "ip": "192.168.1.182"},
                      {"k": "aaaaaaaaaaaa", "ad": "", "cevrimici": False, "ip": None}]
    g = gorunum(d)
    bekle(g["tabletler"][0]["alt"] == "Hazır · 192.168.1.182" and g["tabletler"][0]["cevrimici"], "cevrimici tablet")
    bekle(g["tabletler"][1]["ad"] == "EkranCast Tableti" and not g["tabletler"][1]["cevrimici"], "cevrimdisi tablet")
    d["eslesme"] = {"kod": "48291375", "qr": "ekrancast:tahta?k=48291375", "kalanSn": 170, "durum": "bekliyor",
                    "mesaj": "m", "adres": None}
    g = gorunum(d)
    bekle(g["eslesme"]["kod"] == "4829 1375" and g["eslesme"]["kalan"] == "Kod 3 dakika geçerli", "eslesme kodu")
    bekle(not kod_yenilensin_mi(g, True, 0, None, 100), "gecerli kod yenilenmez")
    bekle(not kod_yenilensin_mi(gorunum(dict(d, eslesme=None)), False, 0, None, 100), "gizliyken yenilenmez")
    bekle(kod_yenilensin_mi(gorunum(dict(d, eslesme=None)), True, 0, None, 100), "kod yoksa yenilenir")
    bekle(not kod_yenilensin_mi(gorunum(dict(d, eslesme=None)), True, 98, None, 100), "5 sn icinde tekrar istenmez")
    d["eslesme"] = dict(d["eslesme"], kalanSn=0, durum="hata", mesaj="Kodun süresi doldu. Yeni kod alın.")
    g = gorunum(d)
    bekle(g["eslesme"]["hata"] and g["eslesme"]["kalan"] == "Kodun süresi doldu", "suresi dolan kod")
    bekle(kod_yenilensin_mi(g, True, 0, None, 100), "suresi dolan kod yenilenir")
    d["eslesme"] = dict(d["eslesme"], kalanSn=100, durum="tamam", adres="http://1.2.3.4:8080/#a=x")
    g = gorunum(d)
    bekle(not kod_yenilensin_mi(g, True, 0, 95, 100) and kod_yenilensin_mi(g, True, 0, 80, 100), "eslesme bitince yenilenir")
    bekle(ip_gecerli("192.168.1.20") and not ip_gecerli("192.168.1") and not ip_gecerli("300.1.1.1"), "adres denetimi")
    bekle(("Exec=\"%s\" --arka" % BETIK) in autostart_icerigi(), "oturum acilisi kisayolu")
    k = {"usb": False, "usbDurum": "kapali"}
    bekle(izleyici_baslatilmali(k, None, 5.0), "izleyici kapali: baslatilir")
    bekle(not izleyici_baslatilmali(k, 5.0, 30.0, 1) and izleyici_baslatilmali(k, 5.0, 66.0, 1), "izleyici en cok dakikada bir")
    bekle(not izleyici_baslatilmali(k, 5.0, 200.0, 2) and izleyici_baslatilmali(k, 5.0, 306.0, 2)
          and not izleyici_baslatilmali(k, 5.0, 600.0, 3) and izleyici_baslatilmali(k, 5.0, 906.0, 4),
          "izleyici: artan aralik (1, 5, 15 dk)")
    bekle(not izleyici_baslatilmali(k, 5.0, 99999.0, IZLEYICI_EN_COK), "izleyici: en cok 5 deneme")
    bekle(not izleyici_baslatilmali({"usb": False, "usbDurum": "yok"}, None, 5.0)
          and not izleyici_baslatilmali({"usb": True, "usbDurum": "kapali"}, None, 5.0)
          and not izleyici_baslatilmali(None, None, 5.0), "izleyici calisiyorsa dokunulmaz")
    print("SONUC: hepsi gecti" if not hata else "SONUC: %d sinama kaldi" % len(hata))
    return 0 if not hata else 1


# ---------------------------------------------------------------- GTK penceresi
def pencereyi_calistir():
    try:
        import gi
        gi.require_version("Gtk", "3.0")
        gi.require_version("Gdk", "3.0")
        from gi.repository import Gdk, GdkPixbuf, Gio, GLib, Gtk, Pango
    except Exception as e:
        kayit("GTK yuklenemedi (python3-gi yok?): %s" % e)
        return 3

    def css(olcek):
        def p(x):
            return "%dpx" % max(1, int(round(x * olcek)))

        return ("""
window.ekrancast, window.ekrancast.background { background-color: %(ZEMIN)s; color: %(YAZI)s; }
.ekrancast label { color: %(YAZI)s; }
.ekrancast .baslik { font-size: %(b1)s; font-weight: 800; }
.ekrancast .h2 { font-size: %(h2)s; font-weight: 800; }
.ekrancast .soluk { color: %(SOLUK)s; font-size: %(kucuk)s; }
.ekrancast .metin { font-size: %(metin)s; }
.ekrancast .kart { background-color: %(KART)s; border: 1px solid %(CIZGI)s; border-radius: %(r22)s; padding: %(p26)s; }
.ekrancast .tablet { background-color: %(KART_IC)s; border: 1px solid %(CIZGI)s; border-radius: %(r16)s; padding: %(p16)s; }
.ekrancast .tablet-ad { font-size: %(tad)s; font-weight: 700; }
.ekrancast .kod { font-size: %(kod)s; font-weight: 800; letter-spacing: %(ls)s; }
.ekrancast .durum { color: %(VURGU)s; font-size: %(metin)s; }
.ekrancast .hata { color: %(KIRMIZI)s; }
.ekrancast .usb-hap { background-color: %(KART)s; border: 1px solid %(CIZGI)s; border-radius: 999px; padding: %(p8)s %(p18)s; }
.ekrancast .usb-serit { background-color: #0f2a1d; border: 1px solid #166534; border-radius: %(r18)s; padding: %(p14)s %(p24)s; }
.ekrancast button { background-image: none; background-color: %(VURGU)s; color: #00141a; border: 0; border-radius: %(r14)s;
  padding: %(p12)s %(p26)s; min-height: %(btn)s; font-size: %(metin)s; font-weight: 800; box-shadow: none; text-shadow: none; }
.ekrancast button label { color: #00141a; }
.ekrancast button:hover { background-color: #5ff0ff; }
.ekrancast button:disabled { background-color: #155e6b; }
.ekrancast button.ikincil { background-color: #1e2a40; border: 1px solid %(CIZGI)s; }
.ekrancast button.ikincil label { color: %(YAZI)s; }
.ekrancast button.ikincil:hover { background-color: #27354f; }
.ekrancast entry { background-image: none; background-color: %(KART_IC)s; color: %(YAZI)s; border: 1px solid %(CIZGI)s;
  border-radius: %(r12)s; padding: %(p10)s %(p14)s; min-height: %(btn)s; font-size: %(metin)s; caret-color: %(VURGU)s; }
.ekrancast textview, .ekrancast textview text { background-color: %(KART_IC)s; color: %(YAZI)s; font-family: monospace; font-size: %(kucuk)s; }
.ekrancast scrolledwindow, .ekrancast viewport, .ekrancast list, .ekrancast list row { background-color: transparent; border: 0; }
.ekrancast switch { min-height: %(sw)s; }
""" % {"ZEMIN": ZEMIN, "YAZI": YAZI, "SOLUK": SOLUK, "KART": KART, "KART_IC": KART_IC, "CIZGI": CIZGI,
                "VURGU": VURGU, "KIRMIZI": KIRMIZI,
                "b1": p(34), "h2": p(27), "kucuk": p(18), "metin": p(21), "tad": p(23), "kod": p(52), "ls": p(6),
                "r22": p(22), "r18": p(18), "r16": p(16), "r14": p(14), "r12": p(12),
                "p26": p(26), "p24": p(24), "p18": p(18), "p16": p(16), "p14": p(14), "p12": p(12), "p10": p(10), "p8": p(8),
                "btn": p(60), "sw": p(30)}).encode("utf-8")

    def ekran_yuksekligi():
        try:
            ekran = Gdk.Display.get_default()
            mon = ekran.get_primary_monitor() or ekran.get_monitor(0)
            return mon.get_geometry().height
        except Exception:
            try:
                return Gdk.Screen.get_default().get_height()
            except Exception:
                return 1080

    def etiket(metin, sinif=None, sar=True, xalign=0.0):
        e = Gtk.Label(label=metin)
        e.set_xalign(xalign)
        if sar:
            e.set_line_wrap(True)
            e.set_line_wrap_mode(Pango.WrapMode.WORD_CHAR)
        if sinif:
            for s in sinif.split():
                e.get_style_context().add_class(s)
        return e

    def dugme(metin, ikincil=False, tikla=None):
        b = Gtk.Button(label=metin)
        if ikincil:
            b.get_style_context().add_class("ikincil")
        if tikla:
            b.connect("clicked", lambda *_: tikla())
        return b

    class Pencere(Gtk.ApplicationWindow):
        def __init__(self, app):
            Gtk.ApplicationWindow.__init__(self, application=app, title=AD)
            self.get_style_context().add_class("ekrancast")
            try:
                self.set_icon_from_file(os.path.join(DIR, "ekrancast.png"))
            except Exception:
                pass
            self.olcek = max(0.6, min(2.6, ekran_yuksekligi() / 1080.0))
            saglayici = Gtk.CssProvider()
            saglayici.load_from_data(css(self.olcek))
            Gtk.StyleContext.add_provider_for_screen(Gdk.Screen.get_default(), saglayici,
                                                     Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)
            self.gorunur = True
            self.son = None
            self.son_imza = None
            self.qr = None
            self.qr_metin = None
            self.son_kod_istegi = 0.0
            self.tamam_zamani = None
            self.acilan_adres = None
            self.usb_once = None
            self.bekleyen = None  # BAGLAN'a basilan tablet
            self.durdur = False
            self.connect("window-state-event", self.durum_degisti)
            self.connect("delete-event", lambda *_: (self.kapat(), True)[1])
            self.kur()
            self.fullscreen()
            threading.Thread(target=self.yokla_dongu, daemon=True).start()

        def p(self, x):
            return max(1, int(round(x * self.olcek)))

        # ------------------------------------------------ arayuz
        def kur(self):
            kok = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=self.p(20))
            kok.set_border_width(self.p(28))
            self.add(kok)

            ust = Gtk.Box(spacing=self.p(16))
            try:
                pb = GdkPixbuf.Pixbuf.new_from_file_at_scale(os.path.join(DIR, "ekrancast.png"), self.p(56), self.p(56), True)
                ust.pack_start(Gtk.Image.new_from_pixbuf(pb), False, False, 0)
            except Exception:
                pass
            ust.pack_start(etiket(AD, "baslik", sar=False), False, False, 0)
            bosluk = Gtk.Box()
            ust.pack_start(bosluk, True, True, 0)
            hap = Gtk.Box(spacing=self.p(10))
            hap.get_style_context().add_class("usb-hap")
            self.usb_nokta = Gtk.DrawingArea()
            self.usb_nokta.set_size_request(self.p(16), self.p(16))
            self.usb_nokta_renk = GRI
            self.usb_nokta.connect("draw", self.nokta_ciz)
            hap.pack_start(self.usb_nokta, False, False, 0)
            self.usb_etiket = etiket("USB", "metin", sar=False)
            hap.pack_start(self.usb_etiket, False, False, 0)
            hap.set_valign(Gtk.Align.CENTER)
            ust.pack_start(hap, False, False, 0)
            ust.pack_start(dugme("Küçült", True, self.iconify), False, False, 0)
            ust.pack_start(dugme("Kapat", True, self.kapat), False, False, 0)
            kok.pack_start(ust, False, False, 0)

            self.usb_serit = Gtk.Box(spacing=self.p(18))
            self.usb_serit.get_style_context().add_class("usb-serit")
            self.usb_serit.pack_start(etiket("Tablet kabloyla bağlı. Görüntü kablodan gelir; Wi-Fi gerekmez.", "metin"), True, True, 0)
            self.usb_serit.pack_start(dugme("Chrome'da aç", True, lambda: self.usb_ac(True)), False, False, 0)
            self.usb_serit.pack_start(dugme("GÖRÜNTÜYÜ AÇ", False, self.usb_ac), False, False, 0)
            self.usb_serit.set_no_show_all(True)
            kok.pack_start(self.usb_serit, False, False, 0)

            govde = Gtk.Box(spacing=self.p(24), homogeneous=True)
            kok.pack_start(govde, True, True, 0)

            # Sol: hatirlanan tabletler
            sol = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=self.p(14))
            sol.get_style_context().add_class("kart")
            sol.pack_start(etiket("Hatırlanan tabletler", "h2"), False, False, 0)
            kaydir = Gtk.ScrolledWindow()
            kaydir.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
            self.liste = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=self.p(12))
            kaydir.add(self.liste)
            sol.pack_start(kaydir, True, True, 0)
            sol.pack_start(etiket("Daha önce bağlanan tablet aynı ağda görününce BAĞLAN düğmesi çıkar. "
                                  "Hatırlanan tableti silmek için tablette: Bağlı tahtalar → Bu tahtada hatırlanan "
                                  "tabletler → Sil.", "soluk"), False, False, 0)
            govde.pack_start(sol, True, True, 0)

            # Sag: yeni tablet
            sag = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=self.p(14))
            sag.get_style_context().add_class("kart")
            sag.pack_start(etiket("Yeni tablet bağla", "h2"), False, False, 0)
            sag.pack_start(etiket("Tablette EkranCast'te Tahtaya bağlan'a dokunup bu karekodu okutun.", "soluk"), False, False, 0)
            satir = Gtk.Box(spacing=self.p(26))
            self.qr_alani = Gtk.DrawingArea()
            kenar = self.p(330)
            self.qr_alani.set_size_request(kenar, kenar)
            self.qr_alani.connect("draw", self.qr_ciz)
            satir.pack_start(self.qr_alani, False, False, 0)
            bilgi = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=self.p(8))
            bilgi.set_valign(Gtk.Align.CENTER)
            bilgi.pack_start(etiket("Okunmazsa tablette bu kodu yazın:", "soluk"), False, False, 0)
            self.kod = etiket("-", "kod", sar=False)
            bilgi.pack_start(self.kod, False, False, 0)
            self.adres = etiket("Bu tahtanın adresi: -", "soluk")
            bilgi.pack_start(self.adres, False, False, 0)
            self.kalan = etiket("", "soluk")
            bilgi.pack_start(self.kalan, False, False, 0)
            bilgi.pack_start(dugme("Yeni kod", True, self.yeni_kod), False, False, self.p(6))
            satir.pack_start(bilgi, True, True, 0)
            sag.pack_start(satir, False, False, 0)
            self.es_durum = etiket("", "durum")
            sag.pack_start(self.es_durum, False, False, 0)
            sag.pack_start(Gtk.Box(), True, True, 0)
            adr = Gtk.Box(spacing=self.p(12))
            self.ip = Gtk.Entry()
            self.ip.set_placeholder_text("Tablet adresi (ör. 192.168.1.20)")
            self.ip.connect("activate", lambda *_: self.adresle())
            adr.pack_start(self.ip, True, True, 0)
            adr.pack_start(dugme("Adresle bağlan", True, self.adresle), False, False, 0)
            sag.pack_start(adr, False, False, 0)
            self.adres_mesaji = etiket("", "soluk")
            sag.pack_start(self.adres_mesaji, False, False, 0)
            govde.pack_start(sag, True, True, 0)

            alt = Gtk.Box(spacing=self.p(14))
            alt.pack_start(dugme("Ayarlar", True, self.ayarlar), False, False, 0)
            alt.pack_start(dugme("Sorun giderme", True, self.sorun_giderme), False, False, 0)
            alt.pack_start(Gtk.Box(), True, True, 0)
            self.surum = etiket("", "soluk", sar=False)
            alt.pack_start(self.surum, False, False, 0)
            kok.pack_start(alt, False, False, 0)

        def nokta_ciz(self, alan, cr):
            w = alan.get_allocated_width()
            h = alan.get_allocated_height()
            r = min(w, h) / 2.0
            renk = Gdk.RGBA()
            renk.parse(self.usb_nokta_renk)
            cr.set_source_rgba(renk.red, renk.green, renk.blue, 1)
            cr.arc(w / 2.0, h / 2.0, r, 0, 6.2832)
            cr.fill()
            return False

        def qr_ciz(self, alan, cr):
            w = alan.get_allocated_width()
            h = alan.get_allocated_height()
            kenar = min(w, h)
            yr = kenar * 0.05
            # beyaz, yuvarlak koseli zemin
            cr.set_source_rgb(1, 1, 1)
            cr.new_sub_path()
            cr.arc(kenar - yr, yr, yr, -1.5708, 0)
            cr.arc(kenar - yr, kenar - yr, yr, 0, 1.5708)
            cr.arc(yr, kenar - yr, yr, 1.5708, 3.1416)
            cr.arc(yr, yr, yr, 3.1416, 4.7124)
            cr.close_path()
            cr.fill()
            if not self.qr:
                return False
            n = self.qr["size"] + 8
            px = int(kenar // n)
            if px < 1:
                return False
            ofs = int((kenar - px * n) // 2) + 4 * px
            cr.set_source_rgb(0, 0, 0)
            for y, satir in enumerate(self.qr["modules"]):
                for x, koyu in enumerate(satir):
                    if koyu:
                        cr.rectangle(ofs + x * px, ofs + y * px, px, px)
            cr.fill()
            return False

        def tablet_karti(self, t):
            kutu = Gtk.Box(spacing=self.p(16))
            kutu.get_style_context().add_class("tablet")
            nokta = Gtk.DrawingArea()
            nokta.set_size_request(self.p(16), self.p(16))
            nokta.set_valign(Gtk.Align.CENTER)
            renk = YESIL if t["cevrimici"] else "#475569"

            def ciz(alan, cr, renk=renk):
                a = Gdk.RGBA()
                a.parse(renk)
                cr.set_source_rgba(a.red, a.green, a.blue, 1)
                cr.arc(alan.get_allocated_width() / 2.0, alan.get_allocated_height() / 2.0,
                       min(alan.get_allocated_width(), alan.get_allocated_height()) / 2.0, 0, 6.2832)
                cr.fill()
                return False

            nokta.connect("draw", ciz)
            kutu.pack_start(nokta, False, False, 0)
            bilgi = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=self.p(3))
            bilgi.pack_start(etiket(t["ad"], "tablet-ad"), False, False, 0)
            bilgi.pack_start(etiket(t["alt"], "soluk"), False, False, 0)
            kutu.pack_start(bilgi, True, True, 0)
            if t["cevrimici"]:
                bekliyor = self.bekleyen == t["k"]
                c = dugme("Chrome'da", True, lambda k=t["k"]: self.baglan(k, True))
                c.set_sensitive(not bekliyor)
                c.set_valign(Gtk.Align.CENTER)
                kutu.pack_start(c, False, False, 0)
                b = dugme("Bağlanıyor…" if bekliyor else "BAĞLAN", False, lambda k=t["k"]: self.baglan(k))
                b.set_sensitive(not bekliyor)
                b.set_valign(Gtk.Align.CENTER)
                kutu.pack_start(b, False, False, 0)
            return kutu

        # ------------------------------------------------ veri
        def yokla_dongu(self):
            while not self.durdur:
                d = api_get("/api/durum", 2.0)
                if d is None:
                    yardimciyi_baslat()
                else:
                    izleyiciyi_baslat(d)
                GLib.idle_add(self.ciz, d)
                time.sleep(1.0 if self.gorunur else 2.0)

        def ciz(self, d):
            g = gorunum(d)
            self.son = g
            if g["ulasilamadi"]:
                self.usb_etiket.set_text("Yardımcı başlatılıyor…")
                self.adres_mesaji.set_text("EkranCast yardımcısına ulaşılamadı; yeniden başlatılıyor. "
                                           "Düzelmezse Sorun giderme'ye dokunun.")
                return False
            self.usb_etiket.set_text(g["usb"]["metin"])
            self.usb_nokta_renk = {"yesil": YESIL, "sari": SARI}.get(g["usb"]["renk"], GRI)
            self.usb_nokta.queue_draw()
            if g["usb"]["serit"]:
                self.usb_serit.set_no_show_all(False)
                self.usb_serit.show_all()
            else:
                self.usb_serit.hide()
            # Kablo yeni takildi: goruntuyu arka plan izleyicisi acar; pencere one cikmasin.
            if self.usb_once is False and g["usb"]["serit"] and self.gorunur:
                GLib.timeout_add(1500, lambda: (self.iconify(), False)[1])
            self.usb_once = g["usb"]["serit"]

            imza = json.dumps(g["tabletler"], sort_keys=True) + "|" + str(self.bekleyen)
            if imza != self.son_imza:
                self.son_imza = imza
                for c in self.liste.get_children():
                    self.liste.remove(c)
                if not g["tabletler"]:
                    self.liste.pack_start(etiket("Henüz bağlanan tablet yok. Sağdaki karekodla ilk bağlantıyı yapın.",
                                                 "metin soluk"), False, False, 0)
                for t in g["tabletler"]:
                    self.liste.pack_start(self.tablet_karti(t), False, False, 0)
                self.liste.show_all()

            e = g["eslesme"]
            if e:
                if e["qr"] != self.qr_metin:
                    self.qr_metin = e["qr"]
                    try:
                        self.qr = ekrancast_qr.encode(e["qr"])
                    except Exception as hata:
                        self.qr = None
                        kayit("Karekod cizilemedi: %s" % hata)
                    self.qr_alani.queue_draw()
                self.kod.set_text(e["kod"])
                self.kalan.set_text(e["kalan"])
                self.es_durum.set_text(e["mesaj"])
                ctx = self.es_durum.get_style_context()
                (ctx.add_class if e["hata"] else ctx.remove_class)("hata")
                if e["durum"] == "tamam" and e["adres"] and e["adres"] != self.acilan_adres:
                    self.acilan_adres = e["adres"]
                    self.tamam_zamani = time.time()
                    self.goruntu(e["adres"])
            else:
                if self.qr is not None:
                    self.qr = None
                    self.qr_metin = None
                    self.qr_alani.queue_draw()
                self.kod.set_text("-")
                self.kalan.set_text("")
                self.es_durum.set_text("")
            self.adres.set_text("Bu tahtanın adresi: " + g["adresler"])
            if g["adresMesaji"]:
                self.adres_mesaji.set_text(g["adresMesaji"])
            self.surum.set_text("Sürüm " + (g["surum"] or surum_oku()))

            if kod_yenilensin_mi(g, self.gorunur, self.son_kod_istegi, self.tamam_zamani, time.time()):
                self.yeni_kod()
            return False

        def arka(self, is_, bitti=None):
            def calis():
                sonuc = is_()
                if bitti:
                    GLib.idle_add(lambda: (bitti(sonuc), False)[1])

            threading.Thread(target=calis, daemon=True).start()

        # ------------------------------------------------ eylemler
        def goruntu(self, adres, chrome=False):
            if goruntuyu_ac(adres, chrome):
                GLib.timeout_add(1200, lambda: (self.iconify(), False)[1])

        def yeni_kod(self):
            self.son_kod_istegi = time.time()
            self.tamam_zamani = None
            self.arka(lambda: api_post("/api/eslesme/baslat"))

        def usb_ac(self, chrome=False):
            if self.son and self.son.get("usbAdres"):
                self.goruntu(self.son["usbAdres"], chrome)

        def baglan(self, k, chrome=False):
            self.bekleyen = k
            self.son_imza = None
            self.adres_mesaji.set_text("Tablete bağlanılıyor…")

            def bitti(j):
                self.bekleyen = None
                self.son_imza = None
                if j and j.get("tamam") and j.get("adres"):
                    self.adres_mesaji.set_text("")
                    self.goruntu(j["adres"], chrome)
                else:
                    self.adres_mesaji.set_text((j or {}).get("hata") or "Tablete ulaşılamadı.")

            self.arka(lambda: api_post("/api/baglan", {"k": k}, 30), bitti)

        def adresle(self):
            ip = re.sub(r"\s", "", self.ip.get_text())
            if not ip_gecerli(ip):
                self.adres_mesaji.set_text("Adres 192.168.1.20 biçiminde olmalı (tablette EkranCast ana sayfasında yazar).")
                return
            self.adres_mesaji.set_text(ip + " deneniyor…")
            self.arka(lambda: api_post("/api/eslesme/adres", {"ip": ip}))

        def durum_degisti(self, _w, olay):
            simge = bool(olay.new_window_state & Gdk.WindowState.ICONIFIED)
            onceki = self.gorunur
            self.gorunur = not simge
            if onceki and simge:
                # Simgeye kucultulunce karekod kapanir (ag taramasi azalir); geri gelince yenisi alinir.
                self.arka(lambda: api_post("/api/eslesme/iptal"))
            elif not onceki and self.gorunur:
                self.son_kod_istegi = 0.0
            return False

        def kapat(self):
            self.durdur = True
            api_post("/api/eslesme/iptal", zaman_asimi=1.0)
            self.get_application().quit()

        # ------------------------------------------------ ayarlar
        def iletisim(self, baslik):
            dlg = Gtk.Dialog(title=baslik, transient_for=self, modal=True)
            dlg.get_style_context().add_class("ekrancast")
            dlg.set_default_size(self.p(820), -1)
            alan = dlg.get_content_area()
            alan.set_spacing(self.p(16))
            alan.set_border_width(self.p(24))
            return dlg, alan

        def ayar_satiri(self, alan, metin, aciklama, deger, degisti):
            satir = Gtk.Box(spacing=self.p(16))
            yazi = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=self.p(4))
            yazi.pack_start(etiket(metin, "metin"), False, False, 0)
            yazi.pack_start(etiket(aciklama, "soluk"), False, False, 0)
            satir.pack_start(yazi, True, True, 0)
            sw = Gtk.Switch()
            sw.set_active(deger)
            sw.set_valign(Gtk.Align.CENTER)
            sw.connect("notify::active", lambda s, *_: degisti(s.get_active()))
            satir.pack_start(sw, False, False, 0)
            alan.pack_start(satir, False, False, 0)

        def ayarlar(self):
            dlg, alan = self.iletisim("Ayarlar")
            alan.pack_start(etiket("Ayarlar", "h2"), False, False, 0)

            def kiosk(acik):
                try:
                    if acik:
                        os.makedirs(STATE_DIR, exist_ok=True)
                        open(KIOSK, "w").close()
                    elif os.path.exists(KIOSK):
                        os.remove(KIOSK)
                except Exception as e:
                    kayit("Kiosk ayari yazilamadi: %s" % e)

            def chrome(acik):
                try:
                    if acik:
                        os.makedirs(STATE_DIR, exist_ok=True)
                        open(CHROME, "w").close()
                    elif os.path.exists(CHROME):
                        os.remove(CHROME)
                except Exception as e:
                    kayit("Chrome ayari yazilamadi: %s" % e)

            def oturum(acik):
                try:
                    if acik:
                        os.makedirs(os.path.dirname(AUTOSTART), exist_ok=True)
                        with open(AUTOSTART, "w", encoding="utf-8") as f:
                            f.write(autostart_icerigi())
                    elif os.path.exists(AUTOSTART):
                        os.remove(AUTOSTART)
                except Exception as e:
                    kayit("Oturum acilisi ayari yazilamadi: %s" % e)

            self.ayar_satiri(alan, "Görüntüyü tam ekran (kiosk) aç",
                             "Açıkken görüntü penceresinden yalnızca Alt+F4 ile çıkılır.", os.path.exists(KIOSK), kiosk)
            self.ayar_satiri(alan, "Görüntüyü Chrome'da aç (yedek yol)",
                             "Kapalıyken görüntü EkranCast'in hızlı görüntüleyicisinde açılır; açılamazsa "
                             "kendiliğinden Chrome'a geçilir.", os.path.exists(CHROME), chrome)
            self.ayar_satiri(alan, "Oturum açılınca arka planda başlat",
                             "Tablet kabloyla takılınca görüntü kendiliğinden açılır.", os.path.exists(AUTOSTART), oturum)
            alt = Gtk.Box(spacing=self.p(12))
            alt.pack_start(dugme("Programı kaldır…", True, lambda: self.kaldir(dlg)), False, False, 0)
            alt.pack_start(Gtk.Box(), True, True, 0)
            alt.pack_start(dugme("Tamam", False, dlg.destroy), False, False, 0)
            alan.pack_start(alt, False, False, self.p(8))
            dlg.show_all()

        def kaldir(self, ust):
            soru = Gtk.MessageDialog(transient_for=ust, modal=True, message_type=Gtk.MessageType.QUESTION,
                                     buttons=Gtk.ButtonsType.YES_NO,
                                     text="EkranCast Tahta bu kullanıcıdan kaldırılsın mı?")
            soru.format_secondary_text("Kısayollar ve program dosyaları silinir. Kayıtlar ~/.local/state/ekrancast-usb "
                                       "klasöründe kalır.")
            cevap = soru.run()
            soru.destroy()
            if cevap != Gtk.ResponseType.YES:
                return
            try:
                subprocess.Popen(["bash", os.path.join(DIR, "kaldir.sh")], stdin=subprocess.DEVNULL,
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)
            except Exception as e:
                kayit("Kaldirma baslatilamadi: %s" % e)
            self.kapat()

        def sorun_giderme(self):
            dlg, alan = self.iletisim("Sorun giderme")
            dlg.set_default_size(self.p(1100), self.p(760))
            alan.pack_start(etiket("Sorun giderme", "h2"), False, False, 0)
            alan.pack_start(etiket("Tablet USB ile takılıysa çıkarmayın. Deneme yaklaşık 10 saniye sürer; "
                                   "sonucun fotoğrafını çekip gönderebilirsiniz.", "soluk"), False, False, 0)
            kaydir = Gtk.ScrolledWindow()
            kaydir.set_vexpand(True)
            tv = Gtk.TextView()
            tv.set_editable(False)
            tv.set_monospace(True)
            tv.set_wrap_mode(Gtk.WrapMode.WORD_CHAR)
            kaydir.add(tv)
            alan.pack_start(kaydir, True, True, 0)
            tampon = tv.get_buffer()
            alt = Gtk.Box(spacing=self.p(12))
            alt.pack_start(dugme("Kayıt dosyasını aç", True,
                                 lambda: subprocess.Popen(["xdg-open", LOG], start_new_session=True,
                                                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)),
                           False, False, 0)
            alt.pack_start(Gtk.Box(), True, True, 0)
            alt.pack_start(dugme("Kapat", False, dlg.destroy), False, False, 0)
            alan.pack_start(alt, False, False, 0)
            dlg.show_all()

            def ekle(metin):
                tampon.insert(tampon.get_end_iter(), metin)
                tv.scroll_to_iter(tampon.get_end_iter(), 0.0, False, 0, 0)
                return False

            def calis():
                ortam = dict(os.environ, EKRANCAST_DENEME_SAYFA="0")
                try:
                    s = subprocess.Popen(["bash", BETIK, "--deneme"], stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                         stderr=subprocess.STDOUT, env=ortam)
                    for satir in iter(s.stdout.readline, b""):
                        GLib.idle_add(ekle, satir.decode("utf-8", "replace"))
                    s.wait()
                except Exception as e:
                    GLib.idle_add(ekle, "Deneme çalıştırılamadı: %s\n" % e)

            threading.Thread(target=calis, daemon=True).start()

    class Uygulama(Gtk.Application):
        def __init__(self):
            Gtk.Application.__init__(self, application_id=UYGULAMA_KIMLIGI, flags=Gio.ApplicationFlags.FLAGS_NONE)
            self.pencere = None

        def do_activate(self):
            if self.pencere is None:
                self.pencere = Pencere(self)
                self.pencere.show_all()
                kayit("Karsilama penceresi acildi")
            else:
                self.pencere.deiconify()
                self.pencere.fullscreen()
            self.pencere.present()
            try:
                os.makedirs(STATE_DIR, exist_ok=True)
                with open(HAZIR, "w") as f:
                    f.write(str(os.getpid()))
            except Exception:
                pass

    yardimciyi_baslat()
    return Uygulama().run([sys.argv[0]])


def main():
    if len(sys.argv) > 1 and sys.argv[1] == "--sinama":
        sys.exit(sinama(sys.argv[2] if len(sys.argv) > 2 else None))
    try:
        sys.exit(pencereyi_calistir())
    except Exception as e:
        kayit("Karsilama penceresi hatasi: %r" % e)
        raise


if __name__ == "__main__":
    main()
