using System;
using System.Collections.Generic;
using System.IO;
using System.Text;
using System.Threading;

namespace EkranCastUsb
{
    /// <summary>Görüntüleyiciye verilen adres: http://HOST:PORT/#a=ANAHTAR&amp;tam=1&amp;t=TAHTA…</summary>
    sealed class TabletAdresi
    {
        public string Host;
        public int Port;
        public string Anahtar;
        public string Tahta;

        public bool Usb
        {
            get { return (Host == "localhost" || Host.StartsWith("127.")) && Port == Sabitler.YerelPort; }
        }

        public string Anahtari { get { return Host + ":" + Port; } }

        public static TabletAdresi Coz(string adres)
        {
            Uri u;
            if (string.IsNullOrEmpty(adres) || !Uri.TryCreate(adres, UriKind.Absolute, out u)) return null;
            if (u.Scheme != "http") return null;
            var t = new TabletAdresi();
            t.Host = u.Host;
            t.Port = u.Port;
            string parca = u.Fragment.TrimStart('#');
            foreach (string p in parca.Split('&'))
            {
                int e = p.IndexOf('=');
                if (e <= 0) continue;
                string ad = p.Substring(0, e);
                string deger = Uri.UnescapeDataString(p.Substring(e + 1));
                if (ad == "a") t.Anahtar = deger;
                else if (ad == "t") t.Tahta = deger;
            }
            return t;
        }
    }

    /// <summary>Tablet başına saklanan onay jetonu ve erişim anahtarı (goruntuleyici.json). Jetonlar tablet
    /// belleğinde yaşar: tablet yeniden başlayınca geçersizleşir, o zaman anahtarla ya da onayla yeniden alınır.</summary>
    static class JetonDeposu
    {
        static readonly object kilit = new object();

        public static string Dosya { get { return Path.Combine(Kurulum.VeriKlasoru, "goruntuleyici.json"); } }

        public static void Oku(string anahtar, out string jeton, out string erisim)
        {
            jeton = null;
            erisim = null;
            lock (kilit)
            {
                Dictionary<string, object> kok = Yukle(Dosya);
                object o;
                if (kok.TryGetValue(anahtar, out o) && o is Dictionary<string, object>)
                {
                    var n = (Dictionary<string, object>)o;
                    jeton = Json.Metin(n, "j");
                    erisim = Json.Metin(n, "a");
                }
            }
        }

        public static void Yaz(string anahtar, string jeton, string erisim)
        {
            lock (kilit)
            {
                try
                {
                    string dosya = Dosya;
                    Dictionary<string, object> kok = Yukle(dosya);
                    object o;
                    Dictionary<string, object> n = kok.TryGetValue(anahtar, out o) && o is Dictionary<string, object>
                        ? (Dictionary<string, object>)o : new Dictionary<string, object>();
                    if (jeton != null) n["j"] = jeton;
                    if (erisim != null) n["a"] = erisim;
                    kok[anahtar] = n;
                    string gecici = dosya + ".yeni";
                    File.WriteAllText(gecici, Json.Yaz(kok), new UTF8Encoding(false));
                    if (File.Exists(dosya)) File.Replace(gecici, dosya, null);
                    else File.Move(gecici, dosya);
                }
                catch (Exception e)
                {
                    Kayit.Yaz("Görüntüleyici jetonu yazılamadı: " + e.Message);
                }
            }
        }

        public static Dictionary<string, object> Yukle(string dosya)
        {
            try
            {
                if (File.Exists(dosya))
                {
                    Dictionary<string, object> n = Json.Nesne(File.ReadAllText(dosya, Encoding.UTF8));
                    if (n != null) return n;
                }
            }
            catch
            {
            }
            return new Dictionary<string, object>();
        }
    }

    /// <summary>/usbvideo ikili çerçevesi: [bayrak 1][pts 8 BE][Annex-B H.264]</summary>
    static class VideoCercevesi
    {
        public const int Baslik = 9;

        public static bool Coz(byte[] c, out bool anahtar, out long pts)
        {
            anahtar = false;
            pts = 0;
            if (c == null || c.Length <= Baslik) return false;
            anahtar = (c[0] & 1) != 0;
            for (int i = 1; i < 9; i++) pts = (pts << 8) | c[i];
            return true;
        }
    }

    /// <summary>
    /// Tabletle konuşur: /ws denetim kanalı (onay, ping, durum) ve /usbvideo görüntü kanalı (H.264).
    /// Olaylar arka plan iş parçacığından çağrılır. Kopunca kendiliğinden yeniden bağlanır.
    /// </summary>
    sealed class TabletBaglantisi : IDisposable
    {
        public delegate void DurumOlayi(string metin, bool hata);
        public delegate void AyarOlayi(int genislik, int yukseklik, string codec);
        public delegate void CerceveOlayi(byte[] cerceve, bool anahtar, long pts);

        public event DurumOlayi Durum;
        public event AyarOlayi VideoAyari;
        public event CerceveOlayi Cerceve;
        /// <summary>Görüntü kanalı yeniden açıldı ya da kopukluk oldu: çözücü temizlenmeli, anahtar kare beklenmeli.</summary>
        public event Action Kopukluk;
        /// <summary>Tablet bu istemciyi hiç tanımıyor (eski sürüm, /usbvideo yok): Chrome'a dönülmeli.</summary>
        public event Action Desteklenmiyor;
        public event Action<string> Ileti;

        readonly TabletAdresi adres;
        readonly string kullaniciAraci;
        volatile bool bitti;
        volatile WsIstemci denetim;
        volatile WsIstemci goruntu;
        volatile string jeton;
        Thread denetimIs;
        Thread goruntuIs;
        readonly ManualResetEvent durEvent = new ManualResetEvent(false);
        readonly AutoResetEvent yetkiGeldi = new AutoResetEvent(false);
        volatile bool yetkili;
        volatile string reddedildi;
        long sonAnahtarIstegi;

        /// <summary>Tablet izin vermedi ya da tahtayı yayından çıkardı: yeniden bağlanılmaz.</summary>
        public bool Reddedildi { get { return reddedildi != null; } }

        public volatile string YayinDurumu = "";
        public volatile int GidisDonusMs = -1;
        public long AlinanKare;
        public long AlinanBayt;
        public volatile bool HicBaglanmadi = true;

        public TabletBaglantisi(TabletAdresi adres)
        {
            this.adres = adres;
            kullaniciAraci = "EkranCastTahta/" + Surum.Metin + " (Windows NT " + Environment.OSVersion.Version.Major + "." +
                             Environment.OSVersion.Version.Minor + ")";
        }

        public void Baslat()
        {
            denetimIs = new Thread(DenetimDongusu);
            denetimIs.IsBackground = true;
            denetimIs.Name = "tablet-denetim";
            denetimIs.Start();
            goruntuIs = new Thread(GoruntuDongusu);
            goruntuIs.IsBackground = true;
            goruntuIs.Name = "tablet-goruntu";
            goruntuIs.Priority = ThreadPriority.AboveNormal;
            goruntuIs.Start();
        }

        void DurumBildir(string metin, bool hata)
        {
            DurumOlayi d = Durum;
            if (d != null) d(metin, hata);
        }

        string Sorgu(bool anahtarla)
        {
            string j, a;
            JetonDeposu.Oku(adres.Anahtari, out j, out a);
            if (jeton != null) j = jeton;
            string erisim = adres.Anahtar ?? a;
            var sb = new StringBuilder("?");
            if (anahtarla && !string.IsNullOrEmpty(erisim)) sb.Append("a=").Append(Uri.EscapeDataString(erisim)).Append('&');
            if (!string.IsNullOrEmpty(j)) sb.Append("j=").Append(Uri.EscapeDataString(j)).Append('&');
            if (!string.IsNullOrEmpty(adres.Tahta)) sb.Append("t=").Append(Uri.EscapeDataString(adres.Tahta)).Append('&');
            return sb.ToString().TrimEnd('&', '?');
        }

        bool Bekle(int ms)
        {
            return durEvent.WaitOne(ms);
        }

        // ------------------------------------------------------------------ denetim (/ws)

        void DenetimDongusu()
        {
            int deneme = 0;
            while (!bitti)
            {
                WsIstemci ws = null;
                Thread pingIs = null;
                try
                {
                    DurumBildir(adres.Usb ? "Tablete kabloyla bağlanılıyor…" : "Tablete bağlanılıyor (" + adres.Host + ")…", false);
                    ws = WsIstemci.Baglan(adres.Host, adres.Port, "/ws" + Sorgu(true), kullaniciAraci, 5000);
                    denetim = ws;
                    deneme = 0;
                    WsIstemci bu = ws;
                    pingIs = new Thread(delegate() { PingDongusu(bu); });
                    pingIs.IsBackground = true;
                    pingIs.Start();
                    while (!bitti)
                    {
                        int tur;
                        byte[] veri = ws.Oku(out tur);
                        if (tur != WsIstemci.Metin) continue;
                        DenetimIletisi(Encoding.UTF8.GetString(veri));
                    }
                }
                catch (Exception e)
                {
                    if (bitti) break;
                    if (!(e is IOException) && !(e is System.Net.Sockets.SocketException)) Kayit.Yaz("Görüntüleyici denetim hatası: " + e);
                    else Kayit.Yaz("Görüntüleyici denetim kanalı: " + e.Message);
                }
                finally
                {
                    denetim = null;
                    yetkili = false;
                    if (ws != null) ws.Dispose();
                    WsIstemci g = goruntu;
                    if (g != null) g.Dispose();
                }
                if (bitti) break;
                if (reddedildi != null)
                {
                    DurumBildir(reddedildi, true);
                    break;
                }
                deneme++;
                int bekle = adres.Usb ? 1500 : (deneme <= 1 ? 1000 : deneme == 2 ? 2000 : 5000);
                DurumBildir(adres.Usb ? "Kablo bağlantısı bekleniyor… (tablette EkranCast açık olmalı)"
                                      : "Tablete ulaşılamıyor, yeniden deneniyor… (tablet aynı ağda ve EkranCast açık olmalı)", true);
                if (Bekle(bekle)) break;
            }
        }

        void PingDongusu(WsIstemci ws)
        {
            while (!bitti && denetim == ws)
            {
                try
                {
                    long ts = (long)(DateTime.UtcNow - new DateTime(1970, 1, 1)).TotalMilliseconds;
                    ws.GonderMetin("{\"type\":\"ping\",\"ts\":" + ts + ",\"rtt\":" + Math.Max(0, GidisDonusMs) + "}");
                }
                catch
                {
                    return;
                }
                if (Bekle(1500)) return;
            }
        }

        void DenetimIletisi(string metin)
        {
            Dictionary<string, object> n;
            try { n = Json.Nesne(metin); }
            catch { return; }
            if (n == null) return;
            string tur = Json.Metin(n, "type");
            switch (tur)
            {
                case "auth_ok":
                {
                    string j = Json.Metin(n, "j");
                    if (!string.IsNullOrEmpty(j))
                    {
                        jeton = j;
                        JetonDeposu.Yaz(adres.Anahtari, j, adres.Anahtar);
                    }
                    yetkili = true;
                    HicBaglanmadi = false;
                    yetkiGeldi.Set();
                    DurumBildir("Bağlandı. Görüntü bekleniyor…", false);
                    Kayit.Yaz("Görüntüleyici: tablet onayı tamam (" + (adres.Usb ? "USB" : "Wi-Fi") + ")");
                    break;
                }
                case "auth_pending":
                    DurumBildir("Tabletten izin bekleniyor: tablette çıkan soruya \"İzin ver\" deyin.", false);
                    break;
                case "auth_denied":
                {
                    // Reddedilen/atılan görüntüleyici yeniden bağlanmaz (tablete soru yağmasın).
                    string neden = Json.Metin(n, "reason") ?? "";
                    reddedildi = neden == "atildi" ? "Tablet bu tahtayı yayından çıkardı."
                               : neden == "zaman_asimi" ? "Tabletten yanıt gelmedi."
                               : neden == "cok_fazla_istek" ? "Çok sık denendi; bir dakika bekleyin."
                               : "Tablet bağlantıya izin vermedi.";
                    reddedildi += " Yeniden izlemek için bu pencereyi kapatıp yeniden bağlanın (tablette izin istenir).";
                    DurumBildir(reddedildi, true);
                    Kayit.Yaz("Görüntüleyici: tablet izin vermedi (" + neden + ")");
                    break;
                }
                case "lan_address":
                {
                    string k = Json.Metin(n, "key");
                    if (!string.IsNullOrEmpty(k)) JetonDeposu.Yaz(adres.Anahtari, null, k);
                    break;
                }
                case "broadcast_status":
                    YayinDurumu = Json.Metin(n, "status") ?? "";
                    break;
                case "pong":
                {
                    long ts = Json.Uzun(n, "ts");
                    long simdi = (long)(DateTime.UtcNow - new DateTime(1970, 1, 1)).TotalMilliseconds;
                    if (ts > 0 && simdi >= ts && simdi - ts < 60000) GidisDonusMs = (int)(simdi - ts);
                    break;
                }
            }
            Action<string> ileti = Ileti;
            if (ileti != null && tur != "pong") ileti(tur);
        }

        /// <summary>Denetim kanalına ileti (dokunma, kalite, ses…).</summary>
        public bool Gonder(string json)
        {
            WsIstemci ws = denetim;
            if (ws == null || !yetkili) return false;
            try
            {
                ws.GonderMetin(json);
                return true;
            }
            catch
            {
                return false;
            }
        }

        // ------------------------------------------------------------------ görüntü (/usbvideo)

        void GoruntuDongusu()
        {
            bool hicAcilmadi = true;
            int reddedilme = 0;
            while (!bitti)
            {
                while (!yetkili && !bitti)
                {
                    if (WaitHandle.WaitAny(new WaitHandle[] { yetkiGeldi, durEvent }, 1000) == 1) return;
                }
                if (bitti) return;
                WsIstemci ws = null;
                try
                {
                    ws = WsIstemci.Baglan(adres.Host, adres.Port, "/usbvideo" + Sorgu(true), kullaniciAraci, 5000);
                    goruntu = ws;
                    hicAcilmadi = false;
                    reddedilme = 0;
                    Action k = Kopukluk;
                    if (k != null) k();
                    AnahtarKareIste();
                    while (!bitti)
                    {
                        int tur;
                        byte[] veri = ws.Oku(out tur);
                        if (tur == WsIstemci.Ikili)
                        {
                            bool anahtar;
                            long pts;
                            if (!VideoCercevesi.Coz(veri, out anahtar, out pts)) continue;
                            Interlocked.Increment(ref AlinanKare);
                            Interlocked.Add(ref AlinanBayt, veri.Length);
                            CerceveOlayi c = Cerceve;
                            if (c != null) c(veri, anahtar, pts);
                        }
                        else if (tur == WsIstemci.Metin)
                        {
                            Dictionary<string, object> n = null;
                            try { n = Json.Nesne(Encoding.UTF8.GetString(veri)); }
                            catch { }
                            if (n != null && Json.Metin(n, "type") == "usb_video_config")
                            {
                                AyarOlayi a = VideoAyari;
                                if (a != null) a(Json.Sayi(n, "width", 0), Json.Sayi(n, "height", 0), Json.Metin(n, "codec"));
                            }
                        }
                    }
                }
                catch (Exception e)
                {
                    if (bitti) return;
                    string m = e.Message ?? "";
                    Kayit.Yaz("Görüntüleyici görüntü kanalı: " + m);
                    // Eski tablet sürümünde /usbvideo yok (el sıkışma 404): hızlı görüntüleyici çalışamaz.
                    if (hicAcilmadi && m.Contains("kabul edilmedi") && yetkili)
                    {
                        reddedilme++;
                        if (reddedilme >= 3)
                        {
                            Action d = Desteklenmiyor;
                            if (d != null) d();
                            return;
                        }
                    }
                }
                finally
                {
                    goruntu = null;
                    if (ws != null) ws.Dispose();
                }
                if (Bekle(500)) return;
            }
        }

        /// <summary>Çözücü yeniden kurulunca ya da hata olunca: tablet yeni anahtar kare göndersin (en çok 300 ms'de bir).</summary>
        public void AnahtarKareIste()
        {
            long simdi = Environment.TickCount;
            if (Math.Abs(simdi - Interlocked.Read(ref sonAnahtarIstegi)) < 300) return;
            Interlocked.Exchange(ref sonAnahtarIstegi, simdi);
            WsIstemci ws = goruntu;
            if (ws == null) return;
            try { ws.GonderMetin("{\"type\":\"usb_keyframe\"}"); }
            catch { }
        }

        public void Dispose()
        {
            if (bitti) return;
            bitti = true;
            durEvent.Set();
            WsIstemci d = denetim;
            if (d != null) d.Dispose();
            WsIstemci g = goruntu;
            if (g != null) g.Dispose();
        }
    }
}
