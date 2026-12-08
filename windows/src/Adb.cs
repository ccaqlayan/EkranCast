using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Net;
using System.Text;
using System.Threading;
using System.Windows.Forms;

namespace EkranCastUsb
{
    class AdbSonuc
    {
        public int Kod = -1;
        public string Cikti = "";
        public bool ZamanAsimi;

        public bool Basarili { get { return !ZamanAsimi && Kod == 0; } }
    }

    class AdbCihaz
    {
        public string Seri;
        public string Durum; // device, unauthorized, offline, authorizing, "no permissions", ...
    }

    /// <summary>Google'ın resmi adb aracını gizli pencereyle, kendi sunucu portumuzla (5038) çalıştırır.</summary>
    static class Adb
    {
        // Önce DLL'ler, en son adb.exe: adb.exe varsa paket eksiksiz demektir.
        static readonly string[] Dosyalar = { "AdbWinApi.dll", "AdbWinUsbApi.dll", "adb.exe" };

        public static string Klasor { get { return Path.Combine(Kurulum.VeriKlasoru, "platform-tools"); } }

        public static string Yol
        {
            get
            {
                string ozel = Environment.GetEnvironmentVariable("EKRANCAST_ADB");
                if (!string.IsNullOrEmpty(ozel) && File.Exists(ozel)) return ozel;
                return Path.Combine(Klasor, "adb.exe");
            }
        }

        public static bool Var { get { return File.Exists(Yol); } }

        /// <summary>adb yoksa programın yanındaki platform-tools klasöründen kopyalar, o da yoksa Google'dan indirir.</summary>
        public static bool Hazirla(out string hata)
        {
            hata = null;
            if (Var) return true;
            try
            {
                Directory.CreateDirectory(Klasor);
                string yan = Path.Combine(Path.GetDirectoryName(Application.ExecutablePath), "platform-tools");
                if (File.Exists(Path.Combine(yan, "adb.exe")) && !string.Equals(Path.GetFullPath(yan), Path.GetFullPath(Klasor), StringComparison.OrdinalIgnoreCase))
                {
                    foreach (string ad in Dosyalar)
                    {
                        File.Copy(Path.Combine(yan, ad), Path.Combine(Klasor, ad), true);
                    }
                    Kayit.Yaz("adb programın yanındaki klasörden kopyalandı");
                    return true;
                }
                Indir();
                Kayit.Yaz("adb indirildi: " + Surumu());
                return true;
            }
            catch (Exception e)
            {
                hata = e.Message;
                Kayit.Yaz("adb hazırlanamadı: " + e.Message);
                return false;
            }
        }

        static void Indir()
        {
            ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072; // TLS 1.2
            string gecici = Path.Combine(Path.GetTempPath(), "ekrancast-pt-" + Guid.NewGuid().ToString("N") + ".zip");
            try
            {
                Kayit.Yaz("adb indiriliyor: " + Sabitler.AdbZipAdresi);
                var istek = (HttpWebRequest)WebRequest.Create(Sabitler.AdbZipAdresi);
                istek.Timeout = 30000;
                istek.ReadWriteTimeout = 60000;
                using (var yanit = istek.GetResponse())
                using (var kaynak = yanit.GetResponseStream())
                using (var hedef = File.Create(gecici))
                {
                    kaynak.CopyTo(hedef);
                }
                using (ZipArchive zip = ZipFile.OpenRead(gecici))
                {
                    foreach (string ad in Dosyalar)
                    {
                        ZipArchiveEntry giris = zip.GetEntry("platform-tools/" + ad);
                        if (giris == null) throw new IOException(ad + " indirilen pakette bulunamadı");
                        string hedefYol = Path.Combine(Klasor, ad);
                        string yeni = hedefYol + ".yeni";
                        giris.ExtractToFile(yeni, true);
                        if (File.Exists(hedefYol)) File.Delete(hedefYol);
                        File.Move(yeni, hedefYol);
                    }
                }
            }
            finally
            {
                try { File.Delete(gecici); } catch { }
            }
        }

        public static AdbSonuc Calistir(string arguman, int zamanAsimiMs)
        {
            var sonuc = new AdbSonuc();
            var psi = new ProcessStartInfo(Yol, arguman);
            psi.UseShellExecute = false;
            psi.CreateNoWindow = true;
            psi.WindowStyle = ProcessWindowStyle.Hidden;
            psi.RedirectStandardOutput = true;
            psi.RedirectStandardError = true;
            psi.StandardOutputEncoding = Encoding.UTF8;
            psi.StandardErrorEncoding = Encoding.UTF8;
            psi.WorkingDirectory = Path.GetDirectoryName(Yol);
            psi.EnvironmentVariables["ANDROID_ADB_SERVER_PORT"] = Sabitler.AdbSunucuPortu;

            var cikti = new StringBuilder();
            using (var bitti1 = new ManualResetEvent(false))
            using (var bitti2 = new ManualResetEvent(false))
            using (var p = new Process())
            {
                p.StartInfo = psi;
                p.OutputDataReceived += delegate(object s, DataReceivedEventArgs e)
                {
                    if (e.Data == null) { try { bitti1.Set(); } catch { } }
                    else lock (cikti) cikti.AppendLine(e.Data);
                };
                p.ErrorDataReceived += delegate(object s, DataReceivedEventArgs e)
                {
                    if (e.Data == null) { try { bitti2.Set(); } catch { } }
                    else lock (cikti) cikti.AppendLine(e.Data);
                };
                try
                {
                    p.Start();
                }
                catch (Exception e)
                {
                    sonuc.Cikti = e.Message;
                    return sonuc;
                }
                p.BeginOutputReadLine();
                p.BeginErrorReadLine();
                if (!p.WaitForExit(zamanAsimiMs))
                {
                    sonuc.ZamanAsimi = true;
                    try { p.Kill(); } catch { }
                    Kayit.Yaz("adb zaman aşımı: " + arguman);
                }
                else
                {
                    // Çıktının sonu (STA iş parçacığında WaitAll kullanılamaz)
                    bitti1.WaitOne(1000);
                    bitti2.WaitOne(1000);
                    sonuc.Kod = p.ExitCode;
                }
                try { p.CancelOutputRead(); p.CancelErrorRead(); } catch { }
            }
            lock (cikti) sonuc.Cikti = cikti.ToString();
            return sonuc;
        }

        public static string Surumu()
        {
            AdbSonuc s = Calistir("version", 5000);
            string ilk = s.Cikti.Split('\n')[0].Trim();
            return ilk.Length > 0 ? ilk : "(bilinmiyor)";
        }

        public static void SunucuyuBaslat()
        {
            Calistir("start-server", 15000);
        }

        /// <summary>null: adb çalıştırılamadı.</summary>
        public static List<AdbCihaz> Cihazlar()
        {
            AdbSonuc s = Calistir("devices", 6000);
            if (!s.Basarili) return null;
            return CihazlariAyristir(s.Cikti);
        }

        public static List<AdbCihaz> CihazlariAyristir(string cikti)
        {
            var liste = new List<AdbCihaz>();
            if (string.IsNullOrEmpty(cikti)) return liste;
            foreach (string ham in cikti.Split('\n'))
            {
                string satir = ham.Trim();
                if (satir.Length == 0 || satir.StartsWith("*") || satir.StartsWith("List of devices")) continue;
                string[] p = satir.Split(new[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries);
                if (p.Length < 2 || p[0].EndsWith(":")) continue; // "adb.exe: error: ..." gibi satırlar
                var c = new AdbCihaz { Seri = p[0], Durum = p[1] };
                if (c.Durum == "no" && satir.Contains("no permissions")) c.Durum = "no permissions";
                liste.Add(c);
            }
            return liste;
        }

        /// <summary>Önce izin verilmiş ("device") tablet, yoksa listedeki ilk aygıt.</summary>
        public static AdbCihaz IlkCihaz(List<AdbCihaz> liste)
        {
            if (liste == null || liste.Count == 0) return null;
            foreach (AdbCihaz c in liste)
            {
                if (c.Durum == "device") return c;
            }
            return liste[0];
        }

        public static string Getprop(string seri, string ad)
        {
            return Calistir("-s " + seri + " shell getprop " + ad, 5000).Cikti.Trim();
        }

        /// <summary>Tabletteki EkranCast'in hangi portta çalıştığını bulur ve yönlendirmeyi kurar. 0: bulunamadı.</summary>
        public static int TuneliKur(string seri)
        {
            foreach (int port in Sabitler.TabletPortlari)
            {
                AdbSonuc s = Calistir("-s " + seri + " forward tcp:" + Sabitler.YerelPort + " tcp:" + port, 5000);
                if (!s.Basarili) continue;
                if (Saglik.EkranCastMi(Saglik.Getir(2000))) return port;
            }
            TuneliKaldir();
            return 0;
        }

        public static void TuneliKaldir()
        {
            if (Var) Calistir("forward --remove tcp:" + Sabitler.YerelPort, 5000);
        }

        public static void UygulamayiAc(string seri)
        {
            Calistir("-s " + seri + " shell monkey -p " + Sabitler.UygulamaKimligi + " -c android.intent.category.LAUNCHER 1", 10000);
        }

        /// <summary>Bizim klasörümüzdeki adb sunucusunu kapatır (kaldırma / çıkış).</summary>
        public static void SunucuyuKapat()
        {
            if (Var) Calistir("kill-server", 5000);
            string bizim = Path.GetFullPath(Klasor);
            foreach (Process p in Process.GetProcessesByName("adb"))
            {
                using (p)
                {
                    try
                    {
                        string yol = p.MainModule.FileName;
                        if (yol.StartsWith(bizim, StringComparison.OrdinalIgnoreCase))
                        {
                            p.Kill();
                            p.WaitForExit(3000);
                        }
                    }
                    catch
                    {
                    }
                }
            }
        }
    }
}
