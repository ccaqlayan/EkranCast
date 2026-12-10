using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Security.Principal;
using System.Text;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

namespace EkranCastUsb
{
    /// <summary>Uygunluk denemesi: her adımı yazar, raporu kaydeder (Pardus'taki deneme.sh'nin karşılığı).</summary>
    static class Deneme
    {
        /// <summary>Simge çalışmıyorken (ör. "Kurmadan dene"): bekleme penceresi gösterir, sonra raporu açar.</summary>
        public static void CalistirVeGoster()
        {
            string yol = null;
            using (var f = new Form())
            {
                f.Text = "EkranCast Tahta – Uygunluk denemesi";
                f.FormBorderStyle = FormBorderStyle.FixedDialog;
                f.MaximizeBox = false;
                f.MinimizeBox = false;
                f.StartPosition = FormStartPosition.CenterScreen;
                f.ClientSize = new Size(520, 130);
                f.TopMost = true;
                try { f.Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }
                var etiket = new Label();
                etiket.Text = "Uygunluk denemesi yapılıyor, lütfen bekleyin…\n(adb ilk seferde indirilir; tablet takılıysa 10-30 saniye sürebilir)";
                etiket.Dock = DockStyle.Fill;
                etiket.TextAlign = ContentAlignment.MiddleCenter;
                etiket.Font = new Font("Segoe UI", 11f);
                f.Controls.Add(etiket);
                f.Shown += delegate
                {
                    var t = new Thread(delegate()
                    {
                        try
                        {
                            yol = Calistir(false);
                        }
                        catch (Exception e)
                        {
                            Kayit.Yaz("Deneme başarısız: " + e);
                        }
                        try { f.BeginInvoke((MethodInvoker)delegate { f.Close(); }); } catch { }
                    });
                    t.IsBackground = true;
                    t.Start();
                };
                f.ShowDialog();
            }
            if (yol != null) Process.Start("notepad.exe", "\"" + yol + "\"");
            else MessageBox.Show("Deneme tamamlanamadı. Ayrıntılar: " + Kayit.Dosya, "EkranCast Tahta");
        }

        /// <summary>Raporu yazar ve dosya yolunu döndürür. Tünel açıksa ve açık sayfa yoksa sayfayı da açar.</summary>
        public static string Calistir(bool simgeCalisiyor)
        {
            var r = new StringBuilder();
            r.AppendLine("=== EkranCast Tahta uygunluk denemesi (Windows) ===");
            r.AppendLine(DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "   Program sürümü: " + Surum.Metin);
            r.AppendLine();

            r.AppendLine("-- Sistem");
            r.AppendLine("Windows: " + WindowsSurumu() + (Environment.Is64BitOperatingSystem ? " (64 bit)" : " (32 bit)"));
            r.AppendLine("Kullanıcı: " + Environment.UserName + "   Yönetici olarak çalışıyor: " + (YoneticiMi() ? "evet" : "hayır"));
            r.AppendLine("Program yeri: " + Application.ExecutablePath + (Kurulum.KurulumdanCalisiyor ? " (kurulu)" : (Kurulum.Kurulu ? " (kurulu değil; kurulu kopya da var)" : " (kurulu değil)")));
            string chrome = Tarayici.ChromeYolu();
            string edge = Tarayici.EdgeYolu();
            r.AppendLine("Chrome: " + (chrome != null ? Tarayici.Surumu(chrome) + "  " + chrome : "yok"));
            r.AppendLine("Edge: " + (edge != null ? Tarayici.Surumu(edge) + "  " + edge : "yok"));
            if (chrome == null && edge == null) r.AppendLine("UYARI: Chrome ya da Edge yok. USB görüntüsü Chromium tabanlı tarayıcı ister.");
            r.AppendLine("Kiosk (tam ekran) ayarı: " + (Ayarlar.Kiosk ? "açık" : "kapalı"));
            if (Surucu.CastSlateCalisiyor()) r.AppendLine("UYARI: CastSlate çalışıyor; iki program aynı tableti aynı anda kullanamaz.");
            List<string> baskaAdb = Surucu.BaskaAdbSurecleri();
            foreach (string b in baskaAdb) r.AppendLine("Başka adb süreci: " + b);
            r.AppendLine();

            r.AppendLine("-- USB aygıtları (Windows aygıt listesi, Android)");
            List<UsbAygit> aygitlar = Surucu.AndroidAygitlari();
            if (aygitlar.Count == 0) r.AppendLine("  (bulunamadı – kablo takılı mı? veri kablosu mu?)");
            bool surucuSorunu = false;
            string sorunluSatici = null;
            foreach (UsbAygit a in aygitlar)
            {
                r.AppendLine("  " + a.Ad + "  [" + (a.Sinif ?? "-") + "]  " + Surucu.HataAciklamasi(a.HataKodu) + "  " + a.Kimlik);
                if (a.Sorunlu)
                {
                    surucuSorunu = true;
                    sorunluSatici = a.Satici;
                }
            }
            r.AppendLine();

            r.AppendLine("-- adb");
            string hata;
            if (!Adb.Hazirla(out hata))
            {
                r.AppendLine("HATA: adb hazırlanamadı (internet?): " + hata);
                r.AppendLine();
                r.AppendLine("SONUÇ: adb indirilemedi. İnternet bağlantısını kontrol edip denemeyi yineleyin.");
                return Kaydet(r);
            }
            r.AppendLine(Adb.Surumu() + "  (" + Adb.Yol + ", sunucu portu " + Sabitler.AdbSunucuPortu + ")");
            Adb.SunucuyuBaslat();
            Thread.Sleep(1000);
            r.AppendLine("adb devices -l:");
            AdbSonuc liste = Adb.Calistir("devices -l", 6000);
            r.AppendLine(liste.Cikti.TrimEnd());
            r.AppendLine();

            AdbCihaz c = Adb.IlkCihaz(Adb.CihazlariAyristir(liste.Cikti));
            string durum = c == null ? "" : c.Durum;
            bool tunelAcik = false;
            switch (durum)
            {
                case "device":
                    r.AppendLine("SONUÇ: Tablet görüldü ve izin var (device).");
                    r.AppendLine("Tablet: " + Adb.Getprop(c.Seri, "ro.product.model") + " / Android " + Adb.Getprop(c.Seri, "ro.build.version.release"));
                    string saglik = Saglik.Getir(2000);
                    if (Saglik.EkranCastMi(saglik))
                    {
                        // Simge zaten bağlamış: canlı sayfayı bozmamak için yönlendirmeye dokunulmaz.
                        r.AppendLine("Tünel: localhost:" + Sabitler.YerelPort + " zaten AÇIK");
                        tunelAcik = true;
                    }
                    else
                    {
                        int port = Adb.TuneliKur(c.Seri);
                        if (port == 0)
                        {
                            r.AppendLine("EkranCast yanıt vermedi; tablette açılıyor…");
                            Adb.UygulamayiAc(c.Seri);
                            Thread.Sleep(4000);
                            port = Adb.TuneliKur(c.Seri);
                        }
                        if (port > 0)
                        {
                            r.AppendLine("Tünel: localhost:" + Sabitler.YerelPort + " -> tablet:" + port + "  AÇIK");
                            tunelAcik = true;
                        }
                        else
                        {
                            r.AppendLine("HATA: Tablette EkranCast'e ulaşılamadı. Uygulamayı açıp denemeyi yineleyin.");
                        }
                    }
                    if (tunelAcik) r.AppendLine("Sağlık: " + Saglik.Getir(2000));
                    break;
                case "unauthorized":
                case "authorizing":
                    r.AppendLine("SONUÇ: Tablet görüldü ama izin bekleniyor. Tablette 'USB hata ayıklamaya izin ver' sorusunu onaylayıp denemeyi yineleyin.");
                    break;
                case "":
                    if (surucuSorunu)
                    {
                        r.AppendLine("SONUÇ: Windows tableti görüyor ama USB sürücüsü eksik/sorunlu. Sürücü (yönetici yetkisiyle bir kez kurulur):");
                        r.AppendLine("  " + Surucu.SurucuSayfasi(sorunluSatici));
                    }
                    else if (aygitlar.Count > 0 && baskaAdb.Count > 0)
                    {
                        r.AppendLine("SONUÇ: Tablet takılı ama başka bir adb programı onu kullanıyor olabilir. O programı kapatıp denemeyi yineleyin.");
                    }
                    else if (aygitlar.Count > 0)
                    {
                        r.AppendLine("SONUÇ: Tablet takılı ama adb görmüyor. Tablette USB hata ayıklama açık, Otomatik Engelleyici kapalı olmalı.");
                    }
                    else
                    {
                        r.AppendLine("SONUÇ: Tablet görülmedi. Kontrol: veri kablosu, başka USB girişi, tablette USB hata ayıklama açık, Otomatik Engelleyici kapalı.");
                    }
                    break;
                default:
                    r.AppendLine("SONUÇ: Beklenmeyen durum: " + durum);
                    break;
            }

            if (tunelAcik)
            {
                r.AppendLine();
                r.AppendLine("Tarayıcıda açılan sayfada yayını başlatıp Diğer > Performans Ölçümü ile 10 sn ölçüm yapın.");
                if (Saglik.UsbIzleyiciSayisi(Saglik.Getir(2000)) == 0) Tarayici.SayfayiAc();
                if (!simgeCalisiyor && !Kurulum.Kurulu)
                {
                    r.AppendLine("Not: Program kurulmadığı için tablet çıkarılıp takılınca bağlantı kendiliğinden kurulmaz.");
                }
            }
            return Kaydet(r);
        }

        static string Kaydet(StringBuilder r)
        {
            string yol = Path.Combine(Kurulum.VeriKlasoru, "deneme-" + DateTime.Now.ToString("yyyyMMdd-HHmmss") + ".txt");
            r.AppendLine();
            r.AppendLine("Bu rapor kaydedildi: " + yol);
            File.WriteAllText(yol, r.ToString(), new UTF8Encoding(true));
            Kayit.Yaz("Uygunluk denemesi: " + yol);
            return yol;
        }

        public static string WindowsSurumu()
        {
            try
            {
                using (RegistryKey k = Registry.LocalMachine.OpenSubKey(@"SOFTWARE\Microsoft\Windows NT\CurrentVersion"))
                {
                    string ad = (k.GetValue("ProductName") as string) ?? "Windows";
                    string surum = (k.GetValue("DisplayVersion") as string) ?? (k.GetValue("ReleaseId") as string) ?? "";
                    string derleme = (k.GetValue("CurrentBuildNumber") as string) ?? "";
                    int d;
                    if (int.TryParse(derleme, out d) && d >= 22000) ad = ad.Replace("Windows 10", "Windows 11");
                    object ubr = k.GetValue("UBR");
                    return ad + " " + surum + " (derleme " + derleme + (ubr != null ? "." + ubr : "") + ")";
                }
            }
            catch
            {
                return Environment.OSVersion.ToString();
            }
        }

        static bool YoneticiMi()
        {
            try
            {
                using (WindowsIdentity kimlik = WindowsIdentity.GetCurrent())
                {
                    return new WindowsPrincipal(kimlik).IsInRole(WindowsBuiltInRole.Administrator);
                }
            }
            catch
            {
                return false;
            }
        }
    }
}
