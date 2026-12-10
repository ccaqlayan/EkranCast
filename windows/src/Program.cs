// EkranCast Tahta (Windows tahta / bilgisayar; eski adı EkranCast USB — klasör, exe ve kayıt adları değişmedi)
// Tableti USB kabloyla bağlar: tabletteki EkranCast sunucusunu "adb forward" ile bu bilgisayarın
// localhost:38080 adresine yönlendirir ve tarayıcıda açar. Görüntü, kalem ve dokunma kablodan gider.
//
// Komut seçenekleri:
//   (yok)          Kurulu değilse kurulum sorar; kuruluysa simgeyi başlatır ve sayfayı açar.
//   --arka         Windows açılınca (Başlangıç kısayolu): yalnızca bildirim alanı simgesi (sayfa açmaz).
//   --kurulumsuz   Kurmadan simgeyi çalıştırır (deneme amaçlı).
//   --deneme       Uygunluk denemesi: rapor yazar ve Not Defteri'nde açar.
//   --kur          Sessiz kurulum (soru sormaz).
//   --kaldir [--sessiz]  Programı kaldırır (--sessiz: soru ve mesaj göstermez).
//   --goruntule ADRES  Hızlı görüntüleyici (simge açar; hata koduyla kapanırsa simge Chrome'u açar).
//   --sinama DOSYA İç sınamalar (geliştirme için).
//
// Windows'un kendi C# 5 derleyicisiyle derlenir (windows\derle.ps1): $"..", ?. ve => gövdeli üye kullanılmaz.
using System;
using System.IO;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

namespace EkranCastUsb
{
    static class Sabitler
    {
        public const string UygulamaKimligi = "com.aistudio.ekrancast.v8k2mp";
        public const int YerelPort = 38080;
        public static readonly int[] TabletPortlari = { 8080, 8081, 8082, 8888, 9090 };
        // Kendi adb sunucumuz: başka bir programın (CastSlate, Android Studio) adb'siyle sürüm kavgası olmasın.
        public const string AdbSunucuPortu = "5038";
        public const string AdbZipAdresi = "https://dl.google.com/android/repository/platform-tools-latest-windows.zip";
        public const string TekKopyaAdi = "Local\\EkranCastUSB.Tek";
        public const string AcOlayiAdi = "Local\\EkranCastUSB.Ac";
        public const string CikisOlayiAdi = "Local\\EkranCastUSB.Cikis";
        public const string AyarAnahtari = @"Software\EkranCastUSB";

        // Tahta kimliği ve hatırlanan tabletler (&t=…&h=…) eklenir: USB ve kablosuz aynı tahtayı aynı kimlikle tanıtır.
        public static string SayfaAdresi
        {
            get { return "http://localhost:" + YerelPort + "/#tam=1" + (Kablosuz.Ornek != null ? Kablosuz.Ornek.TahtaEki() : ""); }
        }
        public static string SaglikAdresi { get { return "http://127.0.0.1:" + YerelPort + "/health"; } }
    }

    static class Kayit
    {
        static readonly object kilit = new object();

        public static string Dosya { get { return Path.Combine(Kurulum.VeriKlasoru, "kayit.txt"); } }

        public static void Yaz(string metin)
        {
            lock (kilit)
            {
                try
                {
                    string dosya = Dosya;
                    File.AppendAllText(dosya, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + " " + metin + "\r\n", Encoding.UTF8);
                    var bilgi = new FileInfo(dosya);
                    if (bilgi.Length > 400000)
                    {
                        string[] satirlar = File.ReadAllLines(dosya, Encoding.UTF8);
                        int bas = Math.Max(0, satirlar.Length - 2000);
                        var kalan = new string[satirlar.Length - bas];
                        Array.Copy(satirlar, bas, kalan, 0, kalan.Length);
                        File.WriteAllLines(dosya, kalan, Encoding.UTF8);
                    }
                }
                catch
                {
                    // Kayıt yazılamazsa program çalışmaya devam eder.
                }
            }
        }
    }

    static class Ayarlar
    {
        public static bool Kiosk
        {
            get { return Oku("Kiosk") == 1; }
            set { Yaz("Kiosk", value ? 1 : 0); }
        }

        /// <summary>Görüntü Chrome'da mı açılsın? (varsayılan: hayır, hızlı görüntüleyici; yedek yol Chrome)</summary>
        public static bool ChromeGoruntuleyici
        {
            get { return Oku("Goruntuleyici") == 1; }
            set { Yaz("Goruntuleyici", value ? 1 : 0); }
        }

        static int Oku(string ad)
        {
            try
            {
                using (var k = Registry.CurrentUser.OpenSubKey(Sabitler.AyarAnahtari))
                {
                    if (k == null) return 0;
                    object v = k.GetValue(ad);
                    return v is int ? (int)v : 0;
                }
            }
            catch
            {
                return 0;
            }
        }

        static void Yaz(string ad, int deger)
        {
            using (var k = Registry.CurrentUser.CreateSubKey(Sabitler.AyarAnahtari))
            {
                k.SetValue(ad, deger, RegistryValueKind.DWord);
            }
        }
    }

    /// <summary>Tablet sunucusunun /health yanıtı (yerel yönlendirme üzerinden).</summary>
    static class Saglik
    {
        public static string Getir(int zamanAsimiMs)
        {
            try
            {
                var istek = (HttpWebRequest)WebRequest.Create(Sabitler.SaglikAdresi);
                istek.Proxy = null; // okul vekil sunucusu localhost isteğini bozmasın
                istek.Timeout = zamanAsimiMs;
                istek.ReadWriteTimeout = zamanAsimiMs;
                istek.KeepAlive = false;
                using (var yanit = (HttpWebResponse)istek.GetResponse())
                using (var okuyucu = new StreamReader(yanit.GetResponseStream(), Encoding.UTF8))
                {
                    return okuyucu.ReadToEnd();
                }
            }
            catch
            {
                return null;
            }
        }

        public static bool EkranCastMi(string govde)
        {
            return govde != null && govde.Contains("\"broadcastStatus\"");
        }

        public static int UsbIzleyiciSayisi(string govde)
        {
            if (govde == null) return 0;
            Match m = Regex.Match(govde, "\"usbViewers\"\\s*:\\s*(\\d+)");
            return m.Success ? int.Parse(m.Groups[1].Value) : 0;
        }
    }

    static class Program
    {
        [STAThread]
        static int Main(string[] args)
        {
            string kip = args.Length > 0 ? args[0].ToLowerInvariant() : "";
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.ThreadException += delegate(object s, ThreadExceptionEventArgs e) { Kayit.Yaz("HATA (arayüz): " + e.Exception); };

            try
            {
                switch (kip)
                {
                    case "--sinama":
                        return Sinama.Calistir(args.Length > 1 ? args[1] : Path.Combine(Kurulum.VeriKlasoru, "sinama.txt"));
                    case "--kur":
                        // Sessiz kurulum (BT sorumlusu / betik): soru sormadan kısayolları ekler ve simgeyi başlatır.
                        Kurulum.Kur();
                        TepsiCalistir(true, true);
                        return 0;
                    case "--kaldir":
                        Kurulum.Kaldir(args.Length > 1 && args[1].ToLowerInvariant() == "--sessiz");
                        return 0;
                    case "--goruntule":
                        return Goruntuleyici.Calistir(args.Length > 1 ? args[1] : null);
                    case "--deneme":
                        Deneme.CalistirVeGoster();
                        return 0;
                }

                if (kip != "--kurulumsuz" && !Kurulum.KurulumdanCalisiyor)
                {
                    Kurulum.Baslat();
                    return 0;
                }

                TepsiCalistir(kip != "--arka", kip == "--kuruldu");
                return 0;
            }
            catch (Exception e)
            {
                Kayit.Yaz("HATA: " + e);
                if (kip != "--arka")
                {
                    MessageBox.Show("Beklenmeyen hata:\n\n" + e.Message + "\n\nAyrıntılar: " + Kayit.Dosya,
                        "EkranCast Tahta", MessageBoxButtons.OK, MessageBoxIcon.Error);
                }
                return 1;
            }
        }

        /// <summary>Bildirim alanı simgesini çalıştırır; zaten çalışıyorsa ona "sayfayı aç" der.</summary>
        public static void TepsiCalistir(bool sayfaAc, bool kuruldu)
        {
            bool yeni;
            using (var tek = new Mutex(true, Sabitler.TekKopyaAdi, out yeni))
            {
                if (!yeni)
                {
                    if (sayfaAc) OlayGonder(Sabitler.AcOlayiAdi);
                    return;
                }
                try
                {
                    Kayit.Yaz("Program başladı (sürüm " + Surum.Metin + ")");
                    Application.Run(new Tepsi(sayfaAc, kuruldu));
                }
                finally
                {
                    tek.ReleaseMutex();
                }
            }
        }

        public static bool OlayGonder(string ad)
        {
            try
            {
                using (var olay = EventWaitHandle.OpenExisting(ad))
                {
                    olay.Set();
                    return true;
                }
            }
            catch
            {
                return false;
            }
        }
    }
}
