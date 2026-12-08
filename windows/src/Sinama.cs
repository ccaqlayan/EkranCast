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

        public static int Calistir(string cikti)
        {
            hata = 0;
            r = new StringBuilder();
            r.AppendLine("EkranCast USB sınamaları, sürüm " + Surum.Metin);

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
            Bekle(Sabitler.SayfaAdresi == "http://localhost:38080/#tam=1", "sayfa adresi");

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
