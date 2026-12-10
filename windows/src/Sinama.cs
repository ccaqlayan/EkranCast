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
