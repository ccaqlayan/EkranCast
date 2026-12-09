using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;

namespace EkranCastUsb
{
    /// <summary>Bu tahtanın hatırladığı tablet (tablet EkranCast'in verdiği kimlik ve erişim anahtarı).</summary>
    class TabletKaydi
    {
        public string Kimlik;
        public string Anahtar;
        public string Ad;
        public string Ip;
        public int Port;
        public long Son;
        // Çalışırken: son doğrulama zamanı (imzalı /masaustu/kim yanıtı)
        public DateTime Dogrulandi = DateTime.MinValue;

        public string Kisa { get { return Kimlik.Substring(0, 12); } }
        public bool Cevrimici { get { return (DateTime.UtcNow - Dogrulandi).TotalSeconds < 20; } }
    }

    /// <summary>
    /// Siteye gerek olmadan kablosuz bağlantı: tahtada karekod gösterir, tableti ağda bulur (UDP 38091 +
    /// 8080 taraması), eşleşir ve hatırlar. Tablete yalnızca bu bilgisayar istek atar; dışarıya port açılmaz.
    /// Güvenlik: anahtar yalnızca karekoddaki kodla ve (karekodda) bu tahtanın adresinden istenince verilir;
    /// sonraki bağlantılarda tabletin yanıtı tabletin anahtarıyla imzalıdır ve imzadaki adres bağlanılan
    /// adresle aynı olmalıdır.
    /// </summary>
    class Kablosuz
    {
        public const int UdpPort = 38091;
        public const int EnCokTablet = 20;
        static readonly Regex Ipv4 = new Regex(@"^(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])){3}$");
        static readonly Regex Hex32 = new Regex("^[0-9a-f]{32}$");

        public static Kablosuz Ornek;

        readonly object kilit = new object();
        readonly string dosya;
        readonly List<TabletKaydi> tabletler = new List<TabletKaydi>();
        string tahta;
        Thread is_;
        volatile bool durdur;
        DateTime sonYoklama = DateTime.MinValue;
        DateTime sonTarama = DateTime.MinValue;
        string adresMesaji;
        public volatile bool UsbBagli;

        // Eşleşme (karekod gösterilirken)
        class Eslesme
        {
            public string Kod;
            public string Qr;
            public List<string> Adresler;
            public DateTime Bitis;
            public string Durum = "bekliyor";
            public string Mesaj;
            public string Adres;
        }
        Eslesme eslesme;

        public Kablosuz(string dosya)
        {
            this.dosya = dosya;
            Yukle();
        }

        public string Tahta { get { lock (kilit) return tahta; } }

        // ------------------------------------------------------------------ kayıt dosyası

        void Yukle()
        {
            lock (kilit)
            {
                tabletler.Clear();
                tahta = null;
                try
                {
                    if (File.Exists(dosya))
                    {
                        var n = Json.Nesne(File.ReadAllText(dosya, Encoding.UTF8));
                        string t = Json.Metin(n, "tahta");
                        if (t != null && Hex32.IsMatch(t)) tahta = t;
                        var d = Json.Dizi(n, "tabletler");
                        if (d != null)
                        {
                            foreach (object o in d)
                            {
                                var k = o as Dictionary<string, object>;
                                string kim = Json.Metin(k, "kimlik");
                                string an = Json.Metin(k, "anahtar");
                                if (kim == null || an == null || !Hex32.IsMatch(kim) || !Hex32.IsMatch(an)) continue;
                                tabletler.Add(new TabletKaydi
                                {
                                    Kimlik = kim,
                                    Anahtar = an,
                                    Ad = Json.Metin(k, "ad") ?? "",
                                    Ip = Json.Metin(k, "ip"),
                                    Port = Json.Sayi(k, "port", 8080),
                                    Son = Json.Uzun(k, "son"),
                                });
                            }
                        }
                    }
                }
                catch (Exception e)
                {
                    Kayit.Yaz("Tablet listesi okunamadı: " + e.Message);
                }
                if (tahta == null)
                {
                    tahta = RastgeleHex(16);
                    Kaydet();
                }
            }
        }

        void Kaydet()
        {
            lock (kilit)
            {
                try
                {
                    var liste = new List<object>();
                    foreach (TabletKaydi t in tabletler)
                    {
                        var k = new Dictionary<string, object>();
                        k["kimlik"] = t.Kimlik;
                        k["anahtar"] = t.Anahtar;
                        k["ad"] = t.Ad ?? "";
                        k["ip"] = t.Ip;
                        k["port"] = t.Port;
                        k["son"] = t.Son;
                        liste.Add(k);
                    }
                    var n = new Dictionary<string, object>();
                    n["surum"] = 1;
                    n["tahta"] = tahta;
                    n["tabletler"] = liste;
                    string gecici = dosya + ".yeni";
                    File.WriteAllText(gecici, Json.Yaz(n), new UTF8Encoding(false));
                    if (File.Exists(dosya)) File.Replace(gecici, dosya, null);
                    else File.Move(gecici, dosya);
                }
                catch (Exception e)
                {
                    Kayit.Yaz("Tablet listesi yazılamadı: " + e.Message);
                }
            }
        }

        // ------------------------------------------------------------------ adresler

        /// <summary>Tahtaya giden adreslere eklenen kimlik ve hatırlanan tablet özeti (&amp;t=…&amp;h=…).</summary>
        public string TahtaEki()
        {
            lock (kilit)
            {
                string ozet = Ozet();
                return "&t=" + tahta + (ozet.Length > 0 ? "&h=" + ozet : "");
            }
        }

        /// <summary>base64url(JSON [{k: kimliğin ilk 12 hanesi, a: ad}]) — sitedeki /baglan ile aynı biçim.</summary>
        string Ozet()
        {
            var liste = new List<object>();
            foreach (TabletKaydi t in tabletler.Take(EnCokTablet))
            {
                var k = new Dictionary<string, object>();
                k["k"] = t.Kisa;
                k["a"] = (t.Ad ?? "").Length > 40 ? t.Ad.Substring(0, 40) : (t.Ad ?? "");
                liste.Add(k);
            }
            if (liste.Count == 0) return "";
            return Convert.ToBase64String(Encoding.UTF8.GetBytes(Json.Yaz(liste))).TrimEnd('=').Replace('+', '-').Replace('/', '_');
        }

        string BaglantiAdresi(TabletKaydi t)
        {
            return "http://" + t.Ip + ":" + t.Port + "/#a=" + t.Anahtar + "&tam=1" + TahtaEki();
        }

        public string UsbAdresi()
        {
            return "http://localhost:" + Sabitler.YerelPort + "/#tam=1" + TahtaEki();
        }

        public static List<string> YerelAdresler()
        {
            var agGecitli = new List<string>();
            var digerleri = new List<string>();
            try
            {
                foreach (NetworkInterface ni in NetworkInterface.GetAllNetworkInterfaces())
                {
                    if (ni.OperationalStatus != OperationalStatus.Up) continue;
                    if (ni.NetworkInterfaceType == NetworkInterfaceType.Loopback || ni.NetworkInterfaceType == NetworkInterfaceType.Tunnel) continue;
                    IPInterfaceProperties p = ni.GetIPProperties();
                    bool gecit = p.GatewayAddresses.Any(g => g.Address.AddressFamily == AddressFamily.InterNetwork && !g.Address.Equals(IPAddress.Any));
                    foreach (UnicastIPAddressInformation a in p.UnicastAddresses)
                    {
                        if (a.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                        string s = a.Address.ToString();
                        if (s.StartsWith("127.") || s.StartsWith("169.254.")) continue;
                        (gecit ? agGecitli : digerleri).Add(s);
                    }
                }
            }
            catch (Exception e)
            {
                Kayit.Yaz("Ağ adresleri okunamadı: " + e.Message);
            }
            return agGecitli.Concat(digerleri).Distinct().Take(3).ToList();
        }

        // ------------------------------------------------------------------ sayfanın API'si

        /// <summary>/api/durum: sayfa saniyede bir sorar; sayfa açıkken arama yapılır.</summary>
        public Dictionary<string, object> Durum()
        {
            sonYoklama = DateTime.UtcNow;
            Baslat();
            var n = new Dictionary<string, object>();
            lock (kilit)
            {
                n["surum"] = Surum.Metin;
                n["tahta"] = tahta;
                n["usb"] = UsbBagli;
                n["usbAdres"] = UsbAdresi();
                n["adresler"] = YerelAdresler();
                n["adresMesaji"] = adresMesaji;
                var liste = new List<object>();
                foreach (TabletKaydi t in tabletler)
                {
                    var k = new Dictionary<string, object>();
                    k["k"] = t.Kisa;
                    k["ad"] = string.IsNullOrEmpty(t.Ad) ? "EkranCast Tableti" : t.Ad;
                    k["cevrimici"] = t.Cevrimici;
                    k["ip"] = t.Ip;
                    liste.Add(k);
                }
                n["tabletler"] = liste;
                if (eslesme != null)
                {
                    var e = new Dictionary<string, object>();
                    int kalan = (int)Math.Max(0, (eslesme.Bitis - DateTime.UtcNow).TotalSeconds);
                    if (kalan == 0 && eslesme.Durum == "bekliyor")
                    {
                        eslesme.Durum = "hata";
                        eslesme.Mesaj = "Kodun süresi doldu. Yeni kod alın.";
                    }
                    e["kod"] = eslesme.Kod;
                    e["qr"] = eslesme.Qr;
                    e["kalanSn"] = kalan;
                    e["durum"] = eslesme.Durum;
                    e["mesaj"] = eslesme.Mesaj;
                    e["adres"] = eslesme.Adres;
                    n["eslesme"] = e;
                }
                else
                {
                    n["eslesme"] = null;
                }
            }
            return n;
        }

        public void EslesmeBaslat()
        {
            List<string> adresler = YerelAdresler();
            lock (kilit)
            {
                var e = new Eslesme();
                e.Kod = RastgeleRakam(8);
                e.Adresler = adresler;
                e.Qr = "ekrancast:tahta?k=" + e.Kod + (adresler.Count > 0 ? "&m=" + string.Join(",", adresler.ToArray()) : "");
                e.Bitis = DateTime.UtcNow.AddMinutes(3);
                e.Mesaj = "Tablette Tahtaya bağlan'a dokunup karekodu okutun.";
                eslesme = e;
                sonTarama = DateTime.MinValue;
            }
            Kayit.Yaz("Kablosuz eşleşme başladı (adresler: " + string.Join(", ", adresler.ToArray()) + ")");
        }

        public void EslesmeIptal()
        {
            lock (kilit) eslesme = null;
        }

        /// <summary>BAĞLAN: tableti hemen yeniden doğrular ve tahta sayfasının adresini verir.</summary>
        public Dictionary<string, object> Baglan(string kisa)
        {
            TabletKaydi t;
            lock (kilit) t = tabletler.FirstOrDefault(x => x.Kisa == kisa);
            var n = new Dictionary<string, object>();
            if (t == null)
            {
                n["tamam"] = false;
                n["hata"] = "Bu tablet artık hatırlanmıyor.";
                return n;
            }
            if (t.Ip != null && Kim(t.Ip, t.Port, t))
            {
                lock (kilit)
                {
                    n["tamam"] = true;
                    n["adres"] = BaglantiAdresi(t);
                }
                Kayit.Yaz("Kablosuz bağlanılıyor: " + t.Ad + " " + t.Ip + ":" + t.Port);
                return n;
            }
            n["tamam"] = false;
            n["hata"] = "Tablete ulaşılamadı. Tablette EkranCast açık mı, aynı Wi-Fi ağında mı?";
            return n;
        }

        /// <summary>Elle yazılan tablet adresi: eşleşme varsa eşleşir, hatırlanan tablet ise doğrular.</summary>
        public void AdresleBaglan(string ip)
        {
            if (ip == null || !Ipv4.IsMatch(ip))
            {
                lock (kilit) adresMesaji = "Adres geçersiz.";
                return;
            }
            lock (kilit) adresMesaji = ip + " deneniyor…";
            var th = new Thread(delegate()
            {
                string sonuc;
                string health = HttpGet("http://" + ip + ":8080/health", 2500);
                if (health == null || !health.Contains("\"ekrancast\""))
                {
                    sonuc = ip + " adresinde EkranCast bulunamadı. Tablette EkranCast açık mı?";
                }
                else
                {
                    bool bulundu = AdayiIsle(ip, 8080, health.Contains("\"eslesme\":true"));
                    sonuc = bulundu ? ip + " bulundu." : ip + " adresindeki tablet bu tahtayı tanımıyor. Karekodu okutun.";
                }
                lock (kilit) adresMesaji = sonuc;
            });
            th.IsBackground = true;
            th.Start();
        }

        // ------------------------------------------------------------------ arka plan araması

        public void Baslat()
        {
            lock (kilit)
            {
                if (is_ != null && is_.IsAlive) return;
                durdur = false;
                is_ = new Thread(Dongu);
                is_.IsBackground = true;
                is_.Name = "KablosuzArama";
                is_.Start();
            }
        }

        public void Durdur()
        {
            durdur = true;
        }

        void Dongu()
        {
            while (!durdur)
            {
                bool sayfaAcik = (DateTime.UtcNow - sonYoklama).TotalSeconds < 15;
                bool eslesiyor;
                lock (kilit) eslesiyor = eslesme != null && eslesme.Durum == "bekliyor" && eslesme.Bitis > DateTime.UtcNow;
                if (sayfaAcik)
                {
                    try
                    {
                        Tur(eslesiyor);
                    }
                    catch (Exception e)
                    {
                        Kayit.Yaz("Kablosuz arama hatası: " + e.Message);
                    }
                }
                Thread.Sleep(eslesiyor ? 700 : 3000);
            }
        }

        void Tur(bool eslesiyor)
        {
            var adaylar = new Dictionary<string, KeyValuePair<int, bool>>(); // ip -> (port, eşleşme bekliyor)
            UdpAra(adaylar, eslesiyor);

            List<TabletKaydi> cevrimdisi;
            lock (kilit) cevrimdisi = tabletler.Where(t => !t.Cevrimici || (DateTime.UtcNow - t.Dogrulandi).TotalSeconds > 8).ToList();
            foreach (TabletKaydi t in cevrimdisi)
            {
                if (t.Ip != null && !adaylar.ContainsKey(t.Ip)) adaylar[t.Ip] = new KeyValuePair<int, bool>(t.Port, false);
            }

            bool eksik;
            lock (kilit) eksik = tabletler.Any(t => !t.Cevrimici);
            double aralik = eslesiyor ? 8 : 30;
            if ((eslesiyor || eksik) && (DateTime.UtcNow - sonTarama).TotalSeconds > aralik)
            {
                sonTarama = DateTime.UtcNow;
                Tara(adaylar);
            }

            foreach (KeyValuePair<string, KeyValuePair<int, bool>> a in adaylar)
            {
                if (durdur) return;
                AdayiIsle(a.Key, a.Value.Key, a.Value.Value);
            }
        }

        /// <summary>Bir adresteki EkranCast tableti: eşleşme bekliyorsa eşleşir, hatırlanan tabletse doğrular.</summary>
        bool AdayiIsle(string ip, int port, bool eslesmeBekliyor)
        {
            bool sonuc = false;
            string kod = null;
            lock (kilit)
            {
                if (eslesme != null && eslesme.Durum == "bekliyor" && eslesme.Bitis > DateTime.UtcNow) kod = eslesme.Kod;
            }
            if (kod != null && eslesmeBekliyor)
            {
                if (Eslestir(ip, port, kod)) return true;
            }
            List<TabletKaydi> liste;
            lock (kilit) liste = tabletler.ToList();
            foreach (TabletKaydi t in liste)
            {
                if (t.Cevrimici && t.Ip == ip && (DateTime.UtcNow - t.Dogrulandi).TotalSeconds < 8) { sonuc = true; continue; }
                if (Kim(ip, port, t)) sonuc = true;
            }
            return sonuc;
        }

        bool Eslestir(string ip, int port, string kod)
        {
            lock (kilit)
            {
                if (eslesme != null) eslesme.Mesaj = "Tablet bulundu (" + ip + "), eşleşiliyor… Kod elle yazıldıysa tablette İzin ver'e dokunun.";
            }
            int durum;
            string govde = HttpGet("http://" + ip + ":" + port + "/masaustu/eslestir?kod=" + kod + "&t=" + Tahta, 75000, out durum);
            if (durum != 200)
            {
                string hata = Json.Metin(Json.Nesne(govde), "hata");
                if (durum == 403 || durum == 429)
                {
                    lock (kilit)
                    {
                        if (eslesme != null)
                        {
                            eslesme.Mesaj = hata == "kaynak"
                                ? "Tablet bu tahtanın adresini doğrulayamadı (" + ip + "). Karekodu yeniden okutun."
                                : hata == "onaylanmadi" ? "Tablette bağlantıya izin verilmedi." : "Kod tutmadı. Yeni kod alıp yeniden deneyin.";
                        }
                    }
                }
                return false;
            }
            var n = Json.Nesne(govde);
            string kimlik = Json.Metin(n, "kimlik");
            string anahtar = Json.Metin(n, "anahtar");
            if (kimlik == null || anahtar == null || !Hex32.IsMatch(kimlik) || !Hex32.IsMatch(anahtar)) return false;
            var t = new TabletKaydi
            {
                Kimlik = kimlik,
                Anahtar = anahtar,
                Ad = Json.Metin(n, "ad") ?? "",
                Ip = ip,
                Port = Json.Sayi(n, "port", port),
                Son = SimdiMs(),
            };
            lock (kilit)
            {
                tabletler.RemoveAll(x => x.Kimlik == kimlik);
                tabletler.Insert(0, t);
                while (tabletler.Count > EnCokTablet) tabletler.RemoveAt(tabletler.Count - 1);
            }
            Kaydet();
            Kayit.Yaz("Kablosuz eşleşildi: " + t.Ad + " " + ip + ":" + t.Port);
            bool dogru = Kim(ip, t.Port, t);
            lock (kilit)
            {
                if (eslesme != null)
                {
                    if (dogru)
                    {
                        eslesme.Durum = "tamam";
                        eslesme.Mesaj = "Bağlandı: " + t.Ad + ". Açılıyor…";
                        eslesme.Adres = BaglantiAdresi(t);
                    }
                    else
                    {
                        eslesme.Durum = "hata";
                        eslesme.Mesaj = "Tablet eşleşti ama doğrulanamadı. Listeden BAĞLAN'a dokunun.";
                    }
                }
            }
            return true;
        }

        /// <summary>
        /// Tableti imzalı yanıtla doğrular. Yanıttaki adres bağlanılan adres değilse (araya giren aktarıyorsa) reddeder.
        /// Yanıttaki "unut" listesi tabletten istenen silmelerdir; "eski" ise tablet kimliğini sıfırlamıştır.
        /// </summary>
        bool Kim(string ip, int port, TabletKaydi t)
        {
            string nonce = RastgeleHex(16);
            string tahtaK = Tahta;
            string govde = HttpGet("http://" + ip + ":" + port + "/masaustu/kim?n=" + nonce + "&t=" + tahtaK + "&k=" + t.Kisa, 2500);
            var n = Json.Nesne(govde);
            if (n == null || !Json.Mantik(n, "tamam")) return false;
            string kimlik = Json.Metin(n, "kimlik");
            string yIp = Json.Metin(n, "ip");
            int yPort = Json.Sayi(n, "port", -1);
            bool eski = Json.Mantik(n, "eski");
            string ad = Json.Metin(n, "ad") ?? "";
            var unut = new List<string>();
            List<object> ud = Json.Dizi(n, "unut");
            if (ud != null) foreach (object o in ud) { string s = o as string; if (s != null) unut.Add(s); }
            string imza = Json.Metin(n, "imza");
            if (kimlik != t.Kimlik || yIp != ip || yPort != port || imza == null) return false;
            string bekl = Imza(t.Anahtar, KimMetni(nonce, tahtaK, kimlik, yIp, yPort, eski, unut, ad));
            if (!SabitSureliEsit(bekl, imza)) return false;

            bool degisti = false;
            lock (kilit)
            {
                if (eski)
                {
                    tabletler.RemoveAll(x => x.Kimlik == t.Kimlik);
                    Kayit.Yaz("Tablet kimliğini sıfırlamış, eski kayıt silindi: " + t.Ad);
                    degisti = true;
                }
                else
                {
                    TabletKaydi k = tabletler.FirstOrDefault(x => x.Kimlik == t.Kimlik);
                    if (k != null)
                    {
                        if (k.Ip != ip || k.Port != port || (ad.Length > 0 && k.Ad != ad)) degisti = true;
                        k.Ip = ip;
                        k.Port = port;
                        if (ad.Length > 0) k.Ad = ad;
                        k.Dogrulandi = DateTime.UtcNow;
                        if (SimdiMs() - k.Son > 3600000) { k.Son = SimdiMs(); degisti = true; }
                    }
                    if (unut.Count > 0)
                    {
                        int once = tabletler.Count;
                        tabletler.RemoveAll(x => unut.Contains(x.Kisa));
                        if (tabletler.Count != once)
                        {
                            Kayit.Yaz("Tabletten istenen kayıt silme uygulandı (" + (once - tabletler.Count) + ")");
                            degisti = true;
                        }
                    }
                }
            }
            if (degisti) Kaydet();
            return !eski;
        }

        // ------------------------------------------------------------------ ağ

        void UdpAra(Dictionary<string, KeyValuePair<int, bool>> adaylar, bool eslesiyor)
        {
            List<string> kisalar;
            lock (kilit) kisalar = tabletler.Select(t => t.Kisa).ToList();
            if (kisalar.Count == 0 && !eslesiyor) return;
            var soru = new Dictionary<string, object>();
            soru["t"] = "ekrancast_ara";
            soru["k"] = kisalar;
            soru["e"] = eslesiyor;
            byte[] veri = Encoding.UTF8.GetBytes(Json.Yaz(soru));
            try
            {
                using (var u = new UdpClient(new IPEndPoint(IPAddress.Any, 0)))
                {
                    u.EnableBroadcast = true;
                    u.Client.ReceiveTimeout = 250;
                    var hedefler = new List<IPAddress> { IPAddress.Broadcast };
                    foreach (string a in YerelAdresler())
                    {
                        string[] p = a.Split('.');
                        hedefler.Add(IPAddress.Parse(p[0] + "." + p[1] + "." + p[2] + ".255"));
                    }
                    foreach (IPAddress h in hedefler)
                    {
                        try { u.Send(veri, veri.Length, new IPEndPoint(h, UdpPort)); } catch { }
                    }
                    DateTime bitis = DateTime.UtcNow.AddMilliseconds(600);
                    while (DateTime.UtcNow < bitis)
                    {
                        IPEndPoint kaynak = new IPEndPoint(IPAddress.Any, 0);
                        byte[] yanit;
                        try { yanit = u.Receive(ref kaynak); } catch (SocketException) { continue; }
                        var n = Json.Nesne(Encoding.UTF8.GetString(yanit));
                        if (n == null || Json.Metin(n, "t") != "ekrancast_burada") continue;
                        int port = Json.Sayi(n, "port", 8080);
                        if (port < 1024 || port > 65535) continue;
                        adaylar[kaynak.Address.ToString()] = new KeyValuePair<int, bool>(port, Json.Mantik(n, "e"));
                    }
                }
            }
            catch (Exception e)
            {
                Kayit.Yaz("UDP arama yapılamadı: " + e.Message);
            }
        }

        /// <summary>Kendi /24 ağında 8080'i açık olan EkranCast tabletlerini bulur (32'şer paralel).</summary>
        void Tara(Dictionary<string, KeyValuePair<int, bool>> adaylar)
        {
            foreach (string yerel in YerelAdresler().Take(2))
            {
                string[] p = yerel.Split('.');
                string onek = p[0] + "." + p[1] + "." + p[2] + ".";
                var hedefler = new List<string>();
                for (int i = 1; i < 255; i++)
                {
                    string ip = onek + i;
                    if (ip != yerel && !adaylar.ContainsKey(ip)) hedefler.Add(ip);
                }
                for (int b = 0; b < hedefler.Count && !durdur; b += 32)
                {
                    var grup = hedefler.Skip(b).Take(32).ToList();
                    var soketler = new List<KeyValuePair<string, Socket>>();
                    foreach (string ip in grup)
                    {
                        try
                        {
                            var s = new Socket(AddressFamily.InterNetwork, SocketType.Stream, ProtocolType.Tcp);
                            s.Blocking = false;
                            try { s.Connect(IPAddress.Parse(ip), 8080); } catch (SocketException) { }
                            soketler.Add(new KeyValuePair<string, Socket>(ip, s));
                        }
                        catch
                        {
                        }
                    }
                    var yazilabilir = soketler.Select(k => k.Value).ToList();
                    try { Socket.Select(null, yazilabilir, null, 450000); } catch { yazilabilir.Clear(); }
                    foreach (KeyValuePair<string, Socket> k in soketler)
                    {
                        if (yazilabilir.Contains(k.Value))
                        {
                            string health = HttpGet("http://" + k.Key + ":8080/health", 1500);
                            if (health != null && health.Contains("\"ekrancast\""))
                            {
                                adaylar[k.Key] = new KeyValuePair<int, bool>(8080, health.Contains("\"eslesme\":true"));
                            }
                        }
                        try { k.Value.Close(); } catch { }
                    }
                }
            }
        }

        static string HttpGet(string adres, int zamanAsimiMs)
        {
            int d;
            string g = HttpGet(adres, zamanAsimiMs, out d);
            return d == 200 ? g : null;
        }

        static string HttpGet(string adres, int zamanAsimiMs, out int durum)
        {
            durum = 0;
            try
            {
                var istek = (HttpWebRequest)WebRequest.Create(adres);
                istek.Proxy = null;
                istek.Timeout = zamanAsimiMs;
                istek.ReadWriteTimeout = zamanAsimiMs;
                istek.KeepAlive = false;
                using (var yanit = (HttpWebResponse)istek.GetResponse())
                using (var okuyucu = new StreamReader(yanit.GetResponseStream(), Encoding.UTF8))
                {
                    durum = (int)yanit.StatusCode;
                    return okuyucu.ReadToEnd();
                }
            }
            catch (WebException e)
            {
                var y = e.Response as HttpWebResponse;
                if (y == null) return null;
                using (y)
                using (var okuyucu = new StreamReader(y.GetResponseStream(), Encoding.UTF8))
                {
                    durum = (int)y.StatusCode;
                    return okuyucu.ReadToEnd();
                }
            }
            catch
            {
                return null;
            }
        }

        // ------------------------------------------------------------------ yardımcılar (sınamalar da kullanır)

        public static string KimMetni(string nonce, string tahta, string kimlik, string ip, int port, bool eski, List<string> unut, string ad)
        {
            return string.Join("|", new[]
            {
                "ekrancast-kim", nonce, tahta, kimlik, ip, port.ToString(), eski ? "1" : "0", string.Join(",", unut.ToArray()), ad,
            });
        }

        public static string Imza(string anahtar, string metin)
        {
            using (var h = new HMACSHA256(Encoding.UTF8.GetBytes(anahtar)))
            {
                return Hex(h.ComputeHash(Encoding.UTF8.GetBytes(metin)));
            }
        }

        static bool SabitSureliEsit(string a, string b)
        {
            if (a == null || b == null || a.Length != b.Length) return false;
            int f = 0;
            for (int i = 0; i < a.Length; i++) f |= a[i] ^ b[i];
            return f == 0;
        }

        static string Hex(byte[] b)
        {
            var sb = new StringBuilder(b.Length * 2);
            foreach (byte x in b) sb.Append(x.ToString("x2"));
            return sb.ToString();
        }

        static string RastgeleHex(int bayt)
        {
            var b = new byte[bayt];
            using (var r = new RNGCryptoServiceProvider()) r.GetBytes(b);
            return Hex(b);
        }

        public static string RastgeleRakam(int n)
        {
            var sb = new StringBuilder();
            var b = new byte[1];
            using (var r = new RNGCryptoServiceProvider())
            {
                while (sb.Length < n)
                {
                    r.GetBytes(b);
                    if (b[0] < 250) sb.Append((char)('0' + b[0] % 10));
                }
            }
            return sb.ToString();
        }

        static long SimdiMs()
        {
            return (long)(DateTime.UtcNow - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalMilliseconds;
        }
    }
}
