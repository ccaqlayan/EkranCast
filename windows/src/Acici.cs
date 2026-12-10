using System;
using System.Diagnostics;

namespace EkranCastUsb
{
    /// <summary>
    /// Tablet görüntüsünü açan tek yer. Ayara göre hızlı görüntüleyiciyi (ayrı süreç: --goruntule) ya da Chrome'u açar.
    /// Hızlı görüntüleyici hata koduyla kapanırsa aynı adres kendiliğinden Chrome'da açılır (yedek yol).
    /// </summary>
    static class Acici
    {
        static readonly object kilit = new object();
        static Process surec;
        static string surecAdresi;

        /// <summary>Simge balonu için (Tepsi bağlar).</summary>
        public static Action<string> Bildirim;

        public static bool GoruntuleyiciAcik
        {
            get
            {
                lock (kilit)
                {
                    try { return surec != null && !surec.HasExited; }
                    catch { return false; }
                }
            }
        }

        public static void Goruntule(string adres)
        {
            if (Ayarlar.ChromeGoruntuleyici)
            {
                Tarayici.Ac(adres);
                return;
            }
            lock (kilit)
            {
                Kapat();
                try
                {
                    string exe = Process.GetCurrentProcess().MainModule.FileName;
                    var psi = new ProcessStartInfo(exe, "--goruntule \"" + adres + "\"");
                    psi.UseShellExecute = false;
                    var p = new Process();
                    p.StartInfo = psi;
                    p.EnableRaisingEvents = true;
                    string a = adres;
                    p.Exited += delegate { Kapandi(p, a); };
                    p.Start();
                    surec = p;
                    surecAdresi = adres;
                }
                catch (Exception e)
                {
                    Kayit.Yaz("Hızlı görüntüleyici başlatılamadı: " + e.Message);
                    surec = null;
                    Tarayici.Ac(adres);
                }
            }
        }

        /// <summary>Yedek yol: açık hızlı görüntüleyiciyi kapatıp Chrome'u açar.</summary>
        public static void ChromedaAc(string adres)
        {
            lock (kilit) Kapat();
            Tarayici.Ac(adres);
        }

        static void Kapandi(Process p, string adres)
        {
            int kod;
            try { kod = p.ExitCode; }
            catch { kod = -1; }
            lock (kilit)
            {
                if (surec != p) return; // bilerek kapatıldı (yenisi açıldı)
                surec = null;
                surecAdresi = null;
            }
            if (kod == Goruntuleyici.CikisNormal) return;
            Kayit.Yaz("Hızlı görüntüleyici kod " + kod + " ile kapandı; Chrome'da açılıyor");
            Tarayici.Ac(adres);
            Action<string> b = Bildirim;
            if (b != null)
            {
                b(kod == Goruntuleyici.CikisCozucuYok
                    ? "Bu Windows'ta H.264 çözücü yok; görüntü Chrome'da açıldı."
                    : kod == Goruntuleyici.CikisDesteklenmiyor
                        ? "Tablet uygulaması eski; görüntü Chrome'da açıldı. Tableti güncelleyin."
                        : "Hızlı görüntüleyici açılamadı; görüntü Chrome'da açıldı.");
            }
        }

        static void Kapat()
        {
            Process p = surec;
            surec = null;
            surecAdresi = null;
            if (p == null) return;
            try
            {
                if (!p.HasExited)
                {
                    p.Kill();
                    p.WaitForExit(2000);
                }
            }
            catch
            {
            }
        }

        public static void HepsiniKapat()
        {
            lock (kilit) Kapat();
        }
    }
}
