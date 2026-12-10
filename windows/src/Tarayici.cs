using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using Microsoft.Win32;

namespace EkranCastUsb
{
    /// <summary>EkranCast sayfasını açar: önce Chrome, sonra Edge, en son varsayılan tarayıcı.</summary>
    static class Tarayici
    {
        public static string ChromeYolu()
        {
            return UygulamaYolu("chrome.exe",
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), @"Google\Chrome\Application\chrome.exe"),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86), @"Google\Chrome\Application\chrome.exe"),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), @"Google\Chrome\Application\chrome.exe"));
        }

        public static string EdgeYolu()
        {
            return UygulamaYolu("msedge.exe",
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86), @"Microsoft\Edge\Application\msedge.exe"),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), @"Microsoft\Edge\Application\msedge.exe"));
        }

        static string UygulamaYolu(string exe, params string[] adaylar)
        {
            foreach (RegistryKey kok in new[] { Registry.CurrentUser, Registry.LocalMachine })
            {
                try
                {
                    using (RegistryKey k = kok.OpenSubKey(@"SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths\" + exe))
                    {
                        if (k == null) continue;
                        string v = k.GetValue(null) as string;
                        if (!string.IsNullOrEmpty(v))
                        {
                            v = v.Trim().Trim('"');
                            if (File.Exists(v)) return v;
                        }
                    }
                }
                catch
                {
                }
            }
            foreach (string a in adaylar)
            {
                if (File.Exists(a)) return a;
            }
            return null;
        }

        public static string Surumu(string yol)
        {
            if (yol == null) return null;
            try
            {
                return FileVersionInfo.GetVersionInfo(yol).ProductVersion;
            }
            catch
            {
                return "?";
            }
        }

        public static void Ac(string adres)
        {
            bool kiosk = Ayarlar.Kiosk;
            string yol = ChromeYolu();
            bool edge = false;
            if (yol == null)
            {
                yol = EdgeYolu();
                edge = yol != null;
            }
            try
            {
                if (yol != null)
                {
                    string arg = kiosk
                        ? "--kiosk \"" + adres + "\"" + (edge ? " --edge-kiosk-type=fullscreen" : "")
                        : "--app=\"" + adres + "\""; // adres çubuğu olmayan uygulama penceresi
                    var psi = new ProcessStartInfo(yol, arg);
                    psi.UseShellExecute = false;
                    Process.Start(psi);
                }
                else
                {
                    Process.Start(adres);
                }
                // Erişim anahtarı (#a=) kayıt dosyasına yazılmaz
                string gorunen = System.Text.RegularExpressions.Regex.Replace(adres, "([#&]a=)[0-9a-fA-F]+", "$1…");
                Kayit.Yaz("Tarayıcı açıldı: " + gorunen + (yol != null ? " (" + Path.GetFileName(yol) + ")" : " (varsayılan)"));
            }
            catch (Exception e)
            {
                Kayit.Yaz("Tarayıcı açılamadı: " + e.Message);
            }
        }

        public static void SayfayiAc()
        {
            Ac(Sabitler.SayfaAdresi);
        }

        /// <summary>Tablet bağlı değilken: "tableti takın" sayfası (bağlanınca kendiliğinden EkranCast'e geçer).</summary>
        public static void BeklemeSayfasiniAc()
        {
            string yol = BeklemeSayfasiniYaz();
            if (yol != null) Ac(new Uri(yol).AbsoluteUri);
            else SayfayiAc();
        }

        static string BeklemeSayfasiniYaz()
        {
            try
            {
                string yol = Path.Combine(Kurulum.VeriKlasoru, "bekle.html");
                using (Stream kaynak = Assembly.GetExecutingAssembly().GetManifestResourceStream("bekle.html"))
                {
                    if (kaynak == null) return null;
                    using (FileStream hedef = File.Create(yol))
                    {
                        kaynak.CopyTo(hedef);
                    }
                }
                return yol;
            }
            catch (Exception e)
            {
                Kayit.Yaz("Bekleme sayfası yazılamadı: " + e.Message);
                return null;
            }
        }
    }
}
