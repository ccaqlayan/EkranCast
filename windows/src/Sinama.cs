using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Reflection;
using System.Text;

namespace EkranCastUsb
{
    /// <summary>Geliştirme sınamaları: EkranCastUSB.exe --sinama sonuc.txt (çıkış kodu 0 = hepsi geçti).</summary>
    static class Sinama
    {
        static int hata;
        static StringBuilder r;

        static void Bekle(bool kosul, string ad)
        {
            r.AppendLine((kosul ? "GEÇTİ  " : "KALDI  ") + ad);
            if (!kosul) hata++;
        }

        /// <summary>Karekod: qr.js vektörleriyle birebir (depoda app\src\test\resources\qr_vektorleri.txt).</summary>
        static void KarekodSinamalari()
        {
            int surum;
            bool[,] m = Karekod.Uret("ekrancast:tahta?k=12345678&m=192.168.1.50", -1, out surum);
            Bekle(m.GetLength(0) == 17 + 4 * surum, "karekod boyutu");
            string yol = null;
            for (string d = AppDomain.CurrentDomain.BaseDirectory; d != null; d = Path.GetDirectoryName(d.TrimEnd('\\')))
            {
                string aday = Path.Combine(d, @"app\src\test\resources\qr_vektorleri.txt");
                if (File.Exists(aday)) { yol = aday; break; }
                if (Path.GetPathRoot(d) == d) break;
            }
            if (yol == null)
            {
                r.AppendLine("Bilgi: karekod vektör dosyası bulunamadı (yalnızca depoda); karşılaştırma atlandı.");
                return;
            }
            int gecen = 0, toplam = 0;
            string ilk = null;
            foreach (string satir in File.ReadAllLines(yol, Encoding.UTF8))
            {
                if (satir.Trim().Length == 0) continue;
                string[] p = satir.Split('\t');
                string metin = Encoding.UTF8.GetString(Convert.FromBase64String(p[0]));
                int maske = int.Parse(p[2]);
                int v;
                string bizim = Karekod.Metin(Karekod.Uret(metin, maske, out v));
                toplam++;
                if (bizim == p[3].Trim() && v.ToString() == p[1]) gecen++;
                else if (ilk == null) ilk = metin + " maske " + maske;
            }
            Bekle(toplam > 0 && gecen == toplam, "karekod vektörleri qr.js ile birebir (" + gecen + "/" + toplam + ")" + (ilk != null ? " ilk hata: " + ilk : ""));
        }

        /// <summary>Hızlı görüntüleyici: çerçeve başlığı, WebSocket çerçevesi, NV12 renkleri, adres, çözücü.</summary>
        static unsafe void GoruntuleyiciSinamalari()
        {
            bool anahtar;
            long pts;
            OlcumKutulari.Kutu[] ok = OlcumKutulari.Hesapla("Wi-Fi 10.0.0.5", 30, 30, 4.26, 10, 20, 3.5, 0, 0, 23);
            Bekle(ok.Length == 8 && ok[1].Deger == "30 / 30" && ok[2].Deger == "4,3" && ok[3].Deger == "10 ms" &&
                  ok[7].Deger == "%23" && Array.TrueForAll(ok, x => x.Seviye == 0), "ölçüm kartı: normal değerler");
            ok = OlcumKutulari.Hesapla("USB kablo", 30, 10, 4, 300, 400, 30, 2, 3, 90);
            Bekle(ok[1].Seviye == 1 && ok[3].Seviye == 2 && ok[4].Seviye == 1 && ok[6].Seviye == 2 && ok[7].Seviye == 2,
                  "ölçüm kartı: sorunlu değerler renkli");
            ok = OlcumKutulari.Hesapla("Wi-Fi", 4, 4, 0.1, -1, 488, 0, 0, 0, -1);
            Bekle(ok[4].Seviye == 0 && ok[3].Deger == "–" && ok[7].Deger == "–" && OlcumKutulari.DurgunEkran(4, 0.1) &&
                  !OlcumKutulari.DurgunEkran(30, 4) && !OlcumKutulari.DurgunEkran(0, 0), "ölçüm kartı: durgun ekran");
            Bekle(OlcumKutulari.OrtaDeger(new long[0]) == 0 && OlcumKutulari.OrtaDeger(new long[] { 5, 900, 7 }) == 7 &&
                  OlcumKutulari.OrtaDeger(new long[] { 4, 8, 2, 6 }) == 5, "gecikme dalgası: orta değer");

            var vc = new byte[] { 1, 0, 0, 0, 0, 0, 0, 1, 2, 0, 0, 0, 1, 0x65 };
            Bekle(VideoCercevesi.Coz(vc, out anahtar, out pts) && anahtar && pts == 0x0102, "görüntü çerçevesi başlığı (anahtar, pts)");
            vc[0] = 0;
            Bekle(VideoCercevesi.Coz(vc, out anahtar, out pts) && !anahtar, "görüntü çerçevesi ara kare");
            Bekle(!VideoCercevesi.Coz(new byte[9], out anahtar, out pts), "boş görüntü çerçevesi reddedilir");

            byte[] c = WsIstemci.Cerceve(1, Encoding.ASCII.GetBytes("abc"), new byte[] { 1, 2, 3, 4 });
            Bekle(c.Length == 9 && c[0] == 0x81 && c[1] == 0x83 && c[6] == ('a' ^ 1) && c[8] == ('c' ^ 3), "WebSocket kısa çerçeve (maskeli)");
            c = WsIstemci.Cerceve(2, new byte[200], new byte[] { 9, 9, 9, 9 });
            Bekle(c[1] == 0xFE && c[2] == 0 && c[3] == 200 && c.Length == 208, "WebSocket orta çerçeve (16 bit boy)");
            c = WsIstemci.Cerceve(2, new byte[70000], new byte[] { 0, 0, 0, 0 });
            Bekle(c[1] == 0xFF && c[7] == 0x01 && c[8] == 0x11 && c[9] == 0x70 && c.Length == 70014, "WebSocket uzun çerçeve (64 bit boy)");

            // NV12 → BGRA: 2x2, tek renk
            Func<byte, byte, byte, int, bool, uint> renk = (yy, u, v, m, tam) =>
                Nv12.Bgraya(new byte[] { yy, yy, yy, yy, u, v }, 2, 2, m, tam)[0];
            Bekle(renk(235, 128, 128, 2, false) == 0xFFFFFFFF, "NV12 beyaz (BT.601 sınırlı)");
            Bekle(renk(16, 128, 128, 2, false) == 0xFF000000, "NV12 siyah (BT.601 sınırlı)");
            Bekle(renk(81, 90, 240, 2, false) == 0xFFFF0000, "NV12 kırmızı (BT.601 sınırlı) = " + renk(81, 90, 240, 2, false).ToString("X8"));
            Bekle(renk(235, 128, 128, 1, false) == 0xFFFFFFFF && renk(255, 128, 128, 1, true) == 0xFFFFFFFF, "NV12 beyaz (BT.709 sınırlı/tam)");
            uint yesil = renk(145, 54, 34, 2, false);
            Bekle(((yesil >> 8) & 0xFF) >= 250 && ((yesil >> 16) & 0xFF) <= 5 && (yesil & 0xFF) <= 5, "NV12 yeşil (BT.601 sınırlı) = " + yesil.ToString("X8"));

            // Paralel dönüşüm tek iş parçacıklıyla aynı (tek genişlik ve yükseklik dahil)
            int w = 67, h = 131, cw = 68;
            var nv = new byte[cw * h + cw * ((h + 1) / 2)];
            new Random(7).NextBytes(nv);
            var tek = new uint[w * h];
            var par = new uint[w * h];
            fixed (byte* p = nv)
            fixed (uint* t1 = tek)
            fixed (uint* t2 = par)
            {
                Nv12.Bgraya(p, p + cw * h, cw, w, h, (byte*)t1, w * 4, 2, false, false);
                Nv12.Bgraya(p, p + cw * h, cw, w, h, (byte*)t2, w * 4, 2, false, true);
            }
            bool ayni = true;
            for (int i = 0; i < tek.Length; i++) if (tek[i] != par[i]) { ayni = false; break; }
            Bekle(ayni, "NV12 paralel dönüşüm = tek iş parçacıklı");

            TabletAdresi a = TabletAdresi.Coz("http://192.168.1.5:8080/#a=abc123&tam=1&t=T%201&h=eHg");
            Bekle(a != null && a.Host == "192.168.1.5" && a.Port == 8080 && a.Anahtar == "abc123" && a.Tahta == "T 1" && !a.Usb,
                "görüntüleyici adresi (Wi-Fi)");
            a = TabletAdresi.Coz(Sabitler.SayfaAdresi);
            Bekle(a != null && a.Usb && a.Anahtar == null, "görüntüleyici adresi (USB)");
            Bekle(TabletAdresi.Coz("javascript:alert(1)") == null && TabletAdresi.Coz(null) == null, "geçersiz görüntüleyici adresi");
            Bekle(JetonDeposu.Yukle(Path.Combine(Path.GetTempPath(), "ekrancast-olmayan-" + Guid.NewGuid() + ".json")).Count == 0,
                "jeton deposu: dosya yoksa boş");

            // Windows'un H.264 çözücüsü (Media Foundation)
            try
            {
                using (var coz = new H264Cozucu(1280, 720))
                {
                    r.AppendLine("Bilgi: çözücü = " + coz.Bilgi);
                }
                Bekle(true, "Media Foundation H.264 çözücü kuruldu");
            }
            catch (Exception e)
            {
                Bekle(false, "Media Foundation H.264 çözücü kuruldu: " + e.Message);
            }
            try
            {
                Bekle(H264Cozucu.AciklikSinama(), "görünen alan (aperture) okunuyor (akış değişimi çökmesi)");
            }
            catch (Exception e)
            {
                Bekle(false, "görünen alan (aperture) okunuyor: " + e.Message);
            }
            OrnekAkisiCoz();
        }

        /// <summary>Tabletin ürettiği gerçek akıştan kayıt (tools\ornek-goruntu.bin; yalnızca depoda) çözülür.
        /// Biçim: [4 bayt BE uzunluk][/usbvideo çerçevesi]… ; ilk kayıt usb_video_config metnidir.</summary>
        static void OrnekAkisiCoz()
        {
            string yol = null;
            for (string d = AppDomain.CurrentDomain.BaseDirectory; d != null; d = Path.GetDirectoryName(d.TrimEnd('\\')))
            {
                string aday = Path.Combine(d, @"tools\ornek-goruntu.bin");
                if (File.Exists(aday)) { yol = aday; break; }
                if (Path.GetPathRoot(d) == d) break;
            }
            if (yol == null)
            {
                r.AppendLine("Bilgi: örnek görüntü kaydı yok (tools\\ornek-goruntu.bin); çözme sınaması atlandı.");
                return;
            }
            byte[] tum = File.ReadAllBytes(yol);
            int ofs = 0, w = 0, h = 0, kare = 0, gw = 0, gh = 0, sira = 0;
            H264Cozucu coz = null;
            try
            {
                while (ofs + 4 <= tum.Length)
                {
                    int n = (tum[ofs] << 24) | (tum[ofs + 1] << 16) | (tum[ofs + 2] << 8) | tum[ofs + 3];
                    ofs += 4;
                    var parca = new byte[n];
                    Array.Copy(tum, ofs, parca, 0, n);
                    ofs += n;
                    if (coz == null)
                    {
                        Dictionary<string, object> ayar = Json.Nesne(Encoding.UTF8.GetString(parca));
                        w = Json.Sayi(ayar, "width", 0);
                        h = Json.Sayi(ayar, "height", 0);
                        coz = new H264Cozucu(w, h);
                        coz.Kare += delegate(IntPtr p, int adim, int satir, int gen, int yuk, int m, bool tam)
                        {
                            kare++;
                            gw = gen;
                            gh = yuk;
                        };
                        continue;
                    }
                    try
                    {
                        coz.Coz(parca, VideoCercevesi.Baslik, parca.Length - VideoCercevesi.Baslik, 0);
                    }
                    catch (Exception e)
                    {
                        throw new Exception("çerçeve " + sira + " (" + parca.Length + " bayt, anahtar " + (parca[0] & 1) + ", çözülen " + kare + "): " + e.Message);
                    }
                    sira++;
                }
                Bekle(kare > 0 && gw == w && gh == h, "örnek akış çözüldü: " + kare + " kare, " + gw + "x" + gh + " (beklenen " + w + "x" + h + ")");
            }
            catch (Exception e)
            {
                Bekle(false, "örnek akış çözülemedi: " + e.Message);
            }
            finally
            {
                if (coz != null) coz.Dispose();
            }
        }

        static void KablosuzSinamalari()
        {
            // JSON
            var n = Json.Nesne("{\"a\":\"Öğ\\u00e7\\\"x\",\"b\":[1,2.5,true,null],\"c\":{}}");
            Bekle(n != null && Json.Metin(n, "a") == "Öğç\"x" && Json.Dizi(n, "b").Count == 4 && Json.Mantik(n, "x") == false, "JSON okuma");
            Bekle(Json.Nesne("{bozuk") == null && Json.Nesne("[1]") == null, "JSON bozuk girdi");
            var y = new Dictionary<string, object>();
            y["k"] = "a\"<b>";
            y["s"] = 8080;
            y["d"] = new List<object> { true, null };
            string yj = Json.Yaz(y);
            Bekle(yj == "{\"k\":\"a\\\"\\u003cb\\u003e\",\"s\":8080,\"d\":[true,null]}" && Json.Metin(Json.Nesne(yj), "k") == "a\"<b>", "JSON yazma: " + yj);

            // HMAC (RFC 4231, 2. sınama) ve tabletle ortak imza metni
            Bekle(Kablosuz.Imza("Jefe", "what do ya want for nothing?") == "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", "HMAC-SHA256");
            string km = Kablosuz.KimMetni("abababababababababababababababab", "0123456789abcdef0123456789abcdef", "72f5f1616572461b06ed97184b8db5c4",
                "192.168.1.182", 8080, false, new List<string> { "aaaaaaaaaaaa" }, "Öğretmen Tableti");
            Bekle(km == "ekrancast-kim|abababababababababababababababab|0123456789abcdef0123456789abcdef|72f5f1616572461b06ed97184b8db5c4|192.168.1.182|8080|0|aaaaaaaaaaaa|Öğretmen Tableti", "imza metni (tabletle aynı)");
            // Tabletin bu metin + anahtar 17c2ddae9a40a0367de545e359313861 icin urettigi imza (DesktopPairingTest ile ayni)
            Bekle(Kablosuz.Imza("17c2ddae9a40a0367de545e359313861", km) == "0afddb02543c0f00ac87123a2090314d6b085d5850a1d35372acaecf68459bb7", "imza (tabletle aynı)");

            string kod = Kablosuz.RastgeleRakam(8);
            Bekle(kod.Length == 8 && System.Text.RegularExpressions.Regex.IsMatch(kod, "^[0-9]{8}$"), "8 haneli kod");

            // Yerel sunucu: ayrıştırma ve izin
            byte[] b = Encoding.ASCII.GetBytes("POST /api/baglan HTTP/1.1\r\nHost: 127.0.0.1:38081\r\nX-EkranCast: 1\r\nContent-Length: 9\r\n\r\n{\"k\":\"x\"}");
            int g;
            YerelSunucu.Istek ist = YerelSunucu.Ayristir(b, b.Length, out g);
            Bekle(ist != null && ist.Yontem == "POST" && ist.Yol == "/api/baglan" && ist.Govde == "{\"k\":\"x\"}" && YerelSunucu.Izinli(ist), "yerel sunucu: POST ayrıştırma");
            Bekle(YerelSunucu.Ayristir(b, b.Length - 3, out g) == null && g == b.Length, "yerel sunucu: gövde eksik");
            byte[] kotu = Encoding.ASCII.GetBytes("POST /api/baglan HTTP/1.1\r\nHost: 127.0.0.1:38081\r\nContent-Length: 2\r\n\r\n{}");
            Bekle(!YerelSunucu.Izinli(YerelSunucu.Ayristir(kotu, kotu.Length, out g)), "yerel sunucu: özel başlıksız POST reddedilir");
            byte[] baskaHost = Encoding.ASCII.GetBytes("GET /api/durum HTTP/1.1\r\nHost: kotu.example:38081\r\n\r\n");
            Bekle(!YerelSunucu.Izinli(YerelSunucu.Ayristir(baskaHost, baskaHost.Length, out g)), "yerel sunucu: başka Host reddedilir");

            // Tablet listesi ve adres eki
            string gecici = Path.Combine(Path.GetTempPath(), "ekrancast-sinama-" + Guid.NewGuid().ToString("N") + ".json");
            try
            {
                var k = new Kablosuz(gecici);
                string ek = k.TahtaEki();
                Bekle(System.Text.RegularExpressions.Regex.IsMatch(ek, "^&t=[0-9a-f]{32}$"), "tahta kimliği üretildi: " + ek);
                var k2 = new Kablosuz(gecici);
                Bekle(k2.Tahta == k.Tahta, "tahta kimliği kalıcı");
                Bekle(Kablosuz.YerelAdresler().Count <= 3, "yerel adresler");
                var d = k.Durum();
                k.Durdur();
                Bekle(d.ContainsKey("tabletler") && d.ContainsKey("eslesme"), "durum yanıtı");
                k.EslesmeBaslat();
                var e = k.Durum()["eslesme"] as Dictionary<string, object>;
                k.Durdur();
                Bekle(e != null && ((string)e["qr"]).StartsWith("ekrancast:tahta?k=" + (string)e["kod"]), "eşleşme karekodu: " + (e == null ? "" : (string)e["qr"]));
            }
            finally
            {
                try { File.Delete(gecici); } catch { }
            }

            foreach (string ad in new[] { "baglan.html", "qr.js" })
            {
                using (Stream s = Assembly.GetExecutingAssembly().GetManifestResourceStream(ad))
                {
                    string icerik = s == null ? "" : new StreamReader(s, Encoding.UTF8).ReadToEnd();
                    Bekle(icerik.Length > 1000, "gömülü " + ad);
                }
            }
        }

        public static int Calistir(string cikti)
        {
            hata = 0;
            r = new StringBuilder();
            r.AppendLine("EkranCast Tahta sınamaları, sürüm " + Surum.Metin);

            List<AdbCihaz> l = Adb.CihazlariAyristir("List of devices attached\r\nR52X2092QSN\tdevice\r\n\r\n");
            Bekle(l.Count == 1 && l[0].Seri == "R52X2092QSN" && l[0].Durum == "device", "adb devices: izinli tablet");

            l = Adb.CihazlariAyristir("* daemon not running; starting now at tcp:5038\n* daemon started successfully\nList of devices attached\nABC123\tunauthorized\n");
            Bekle(l.Count == 1 && l[0].Durum == "unauthorized", "adb devices: sunucu başlatma satırları + izin bekleniyor");

            l = Adb.CihazlariAyristir("List of devices attached\nXYZ\tno permissions (user in plugdev group; are your udev rules wrong?); see [http://developer.android.com/tools/device.html]\n");
            Bekle(l.Count == 1 && l[0].Durum == "no permissions", "adb devices: no permissions");

            l = Adb.CihazlariAyristir("adb.exe: error: cannot connect to daemon\n");
            Bekle(l.Count == 0, "adb devices: hata satırı cihaz sayılmaz");

            Bekle(Adb.CihazlariAyristir("").Count == 0 && Adb.CihazlariAyristir(null).Count == 0, "adb devices: boş çıktı");

            l = Adb.CihazlariAyristir("List of devices attached\nAAA            offline\nR52X           device product:gts9wifieea model:SM_X710 device:gts9wifi transport_id:3\n");
            Bekle(l.Count == 2 && Adb.IlkCihaz(l).Seri == "R52X", "adb devices -l: izinli cihaz öne alınır");
            Bekle(Adb.IlkCihaz(new List<AdbCihaz>()) == null, "adb devices: cihaz yok");

            string g = "{\"app\":\"ekrancast\",\"broadcastStatus\":\"IDLE\",\"usbVideo\":true,\"usbViewers\":2,\"usbClients\":1}";
            Bekle(Saglik.EkranCastMi(g) && Saglik.UsbIzleyiciSayisi(g) == 2, "health: EkranCast + 2 USB izleyici");
            Bekle(Saglik.EkranCastMi("{\"broadcastStatus\":\"LIVE\"}") && Saglik.UsbIzleyiciSayisi("{\"broadcastStatus\":\"LIVE\"}") == 0, "health: eski sürüm (usbViewers yok)");
            Bekle(!Saglik.EkranCastMi(null) && !Saglik.EkranCastMi("<html>") && Saglik.UsbIzleyiciSayisi(null) == 0, "health: yanıt yok / başka sunucu");

            Bekle(Surucu.AndroidMi(@"USB\VID_04E8&PID_6860&MI_01\6&1234", "SAMSUNG Android ADB Interface", "AndroidUsbDeviceClass"), "WMI: Samsung ADB arayüzü");
            Bekle(Surucu.AndroidMi(@"USB\VID_04E8&PID_6860\R52X2092QSN", "SM-X710", null), "WMI: sürücüsüz Samsung tablet");
            Bekle(Surucu.AndroidMi(@"USB\VID_04E8&PID_6860&MI_00\6&abc", "Galaxy Tab S9", "WPD"), "WMI: Samsung MTP");
            Bekle(Surucu.AndroidMi(@"USB\VID_18D1&PID_4EE7\X", "Pixel Tablet", "WPD"), "WMI: Google MTP");
            Bekle(!Surucu.AndroidMi(@"USB\VID_04E8&PID_61F5\S", "USB Yığın Depolama Aygıtı", "USB"), "WMI: Samsung SSD Android sayılmaz");
            Bekle(!Surucu.AndroidMi(@"USB\VID_046D&PID_C52B\5", "USB Alıcısı", "HIDClass"), "WMI: fare alıcısı Android sayılmaz");
            Bekle(Surucu.AndroidMi(@"USB\VID_1234&PID_0001\1", "Generic Android Device", null), "WMI: adında Android geçen aygıt Android sayılır");
            Bekle(!Surucu.AndroidMi(@"USB\VID_0BDA&PID_8153\1", "Realtek USB Ethernet", "Net"), "WMI: ağ bağdaştırıcısı Android sayılmaz");
            Bekle(Surucu.Satici(@"USB\VID_04e8&PID_6860") == "04E8" && Surucu.Satici("yok") == null, "WMI: satıcı kimliği");
            Bekle(Surucu.HataAciklamasi(28).Contains("sürücü") && Surucu.SurucuSayfasi("04E8").Contains("samsung"), "WMI: hata 28 açıklaması + Samsung sürücü sayfası");

            foreach (Durum d in Enum.GetValues(typeof(Durum)))
            {
                IntPtr h;
                using (Icon ic = Tepsi.NoktaliSimge(Tepsi.DurumRengi(d), out h))
                {
                    Bekle(ic.Width >= 16, "simge: " + d);
                }
            }

            using (Stream s = Assembly.GetExecutingAssembly().GetManifestResourceStream("bekle.html"))
            {
                string html = s == null ? "" : new StreamReader(s, Encoding.UTF8).ReadToEnd();
                Bekle(html.Contains("localhost:38080"), "gömülü bekleme sayfası");
            }
            Bekle(Assembly.GetExecutingAssembly().GetManifestResourceStream("ekrancast.png") != null, "gömülü simge resmi");
            Bekle(Sabitler.SayfaAdresi.StartsWith("http://localhost:38080/#tam=1"), "sayfa adresi");
            KablosuzSinamalari();
            KarekodSinamalari();
            GoruntuleyiciSinamalari();

            r.AppendLine();
            r.AppendLine("Bilgi: " + Deneme.WindowsSurumu());
            r.AppendLine("Bilgi: Chrome = " + (Tarayici.ChromeYolu() ?? "yok") + ", Edge = " + (Tarayici.EdgeYolu() ?? "yok"));
            r.AppendLine("Bilgi: Android aygıtları (WMI) = " + Surucu.AndroidAygitlari().Count + ", CastSlate = " + Surucu.CastSlateCalisiyor());
            r.AppendLine("Bilgi: başka adb = " + string.Join("; ", Surucu.BaskaAdbSurecleri().ToArray()));
            r.AppendLine();
            r.AppendLine(hata == 0 ? "SONUÇ: hepsi geçti" : "SONUÇ: " + hata + " sınama kaldı");
            File.WriteAllText(cikti, r.ToString(), new UTF8Encoding(true));
            return hata == 0 ? 0 : 1;
        }
    }
}
