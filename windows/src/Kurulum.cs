using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;

namespace EkranCastUsb
{
    /// <summary>
    /// Yönetici yetkisi istemeyen, yerinde kurulum. Program kullanıcının koyduğu klasörde kalır;
    /// kurulum yalnızca kısayol ekler: Başlat menüsü, masaüstü ve Başlangıç klasörü (Windows açılınca).
    ///
    /// Antivirüs notu: Program kendini başka klasöre KOPYALAMAZ, Run kayıt anahtarı YAZMAZ, kendini silen
    /// komut ÇALIŞTIRMAZ. "Kendini kopyala + otomatik başlatmaya ekle" ve "kapanınca kendini sil" davranışları
    /// zararlı yazılım kalıbına benzediği için Kaspersky (PDM:Trojan.Win32.Generic) programı engelliyordu.
    /// adb, kayıt ve raporlar %LOCALAPPDATA%\EkranCastUSB klasöründe durur.
    /// </summary>
    static class Kurulum
    {
        const string KlasorAdi = "EkranCastUSB";
        const string EskiRunAnahtari = @"Software\Microsoft\Windows\CurrentVersion\Run"; // eski deneme kurulumu temizliği
        const string KaldirAnahtari = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\EkranCastUSB";
        const string KisayolAdi = "EkranCast Tahta.lnk";
        // 1.0.42 ve öncesinin kısayol adı: güncellemede ve kaldırmada silinir (iki kısayol görünmesin).
        const string EskiKisayolAdi = "EkranCast USB.lnk";

        public static string VeriKlasoru
        {
            get
            {
                string d = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), KlasorAdi);
                Directory.CreateDirectory(d);
                return d;
            }
        }

        public static string BuExe { get { return Path.GetFullPath(Application.ExecutablePath); } }

        /// <summary>Kurulumda kaydedilen program yolu (yoksa null).</summary>
        public static string KuruluExe
        {
            get
            {
                try
                {
                    using (RegistryKey k = Registry.CurrentUser.OpenSubKey(Sabitler.AyarAnahtari))
                    {
                        return k == null ? null : k.GetValue("Yol") as string;
                    }
                }
                catch
                {
                    return null;
                }
            }
        }

        public static bool Kurulu
        {
            get
            {
                string yol = KuruluExe;
                return !string.IsNullOrEmpty(yol) && File.Exists(yol);
            }
        }

        public static bool KurulumdanCalisiyor
        {
            get { return Kurulu && string.Equals(Path.GetFullPath(KuruluExe), BuExe, StringComparison.OrdinalIgnoreCase); }
        }

        static string BaslatMenusuKisayolu
        {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), KisayolAdi); }
        }

        static string MasaustuKisayolu
        {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), KisayolAdi); }
        }

        static string BaslangicKisayolu
        {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Startup), KisayolAdi); }
        }

        static string[] EskiKisayollar
        {
            get
            {
                return new[]
                {
                    Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Programs), EskiKisayolAdi),
                    Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), EskiKisayolAdi),
                    Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Startup), EskiKisayolAdi),
                };
            }
        }

        static void EskiKisayollariSil()
        {
            foreach (string lnk in EskiKisayollar)
            {
                try { if (File.Exists(lnk)) File.Delete(lnk); } catch { }
            }
        }

        /// <summary>Windows açılınca başlat: Başlangıç klasöründeki kısayol (Görev Yöneticisi > Başlangıç'ta da görünür).</summary>
        public static bool OtomatikBaslat
        {
            get { return File.Exists(BaslangicKisayolu) || File.Exists(EskiKisayollar[2]); }
            set
            {
                if (value) KisayolOlustur(BaslangicKisayolu, BuExe, "--arka", "EkranCast Tahta (arka planda)");
                else
                {
                    try { File.Delete(BaslangicKisayolu); } catch { }
                }
                try { if (File.Exists(EskiKisayollar[2])) File.Delete(EskiKisayollar[2]); } catch { }
            }
        }

        /// <summary>Program USB bellekten ya da zip içinden (geçici klasör) açılmışsa uyarı metni.</summary>
        static string YerUyarisi()
        {
            string yol = BuExe;
            try
            {
                if (new DriveInfo(Path.GetPathRoot(yol)).DriveType == DriveType.Removable)
                {
                    return "Program şu an flaş bellekten çalışıyor. Bellek çıkarılınca çalışmaz.\n\n" +
                           "Önce \"EkranCast USB\" klasörünü bilgisayara kopyalayın (ör. Belgeler), sonra oradaki EkranCastUSB.exe'yi açın.";
                }
            }
            catch
            {
            }
            string gecici = Path.GetFullPath(Path.GetTempPath());
            if (yol.StartsWith(gecici, StringComparison.OrdinalIgnoreCase))
            {
                return "Program zip dosyasının içinden (geçici klasörden) açılmış.\n\n" +
                       "Önce zip'i bir klasöre çıkarın (sağ tık > Tümünü ayıkla), sonra oradaki EkranCastUSB.exe'yi açın.";
            }
            return null;
        }

        /// <summary>Program kurulu yolundan başka bir yerden açıldı ya da hiç kurulmadı.</summary>
        public static void Baslat()
        {
            string baslik = "EkranCast Tahta " + Surum.Metin;
            if (Kurulu)
            {
                int s = Pencere.Sor(baslik,
                    "EkranCast Tahta bu bilgisayarda başka bir klasörde kurulu:\n" + KuruluExe + "\n\n" +
                    "Bu kopyayı (" + BuExe + ") kullanmak ister misiniz? Kısayollar bu kopyaya yönlendirilir.",
                    "Bu kopyayı kullan", "Kurulu olanı aç", "Vazgeç");
                if (s == 0)
                {
                    if (!YerUygunMu()) return;
                    KurVeCalistir();
                }
                else if (s == 1)
                {
                    Process.Start(KuruluExe);
                }
                return;
            }

            string metin =
                "Tablet, bu bilgisayara USB kabloyla takılınca EkranCast görüntüsü, kalem ve dokunma Wi‑Fi yerine kablodan gider.\n\n" +
                "Kurulum yönetici yetkisi istemez; program bu klasörde kalır, yalnızca kısayol eklenir:\n" +
                "• Masaüstü ve Başlat menüsü kısayolu\n" +
                "• Windows açılınca saat yanında simge olarak çalışır; tablet takılınca EkranCast sayfası kendiliğinden açılır.\n" +
                "• İlk açılışta Google'ın resmi adb aracı indirilir (internet gerekir).\n\n" +
                "Program yeri: " + BuExe + "\n\n" +
                "Kurmadan önce denemek isterseniz \"Kurmadan dene\" uygunluk raporu hazırlar.";
            int secim = Pencere.Sor(baslik, metin, "Kur (önerilen)", "Kurmadan dene", "Vazgeç");
            if (secim == 0)
            {
                if (!YerUygunMu()) return;
                KurVeCalistir();
            }
            else if (secim == 1)
            {
                Deneme.CalistirVeGoster();
            }
        }

        static bool YerUygunMu()
        {
            string uyari = YerUyarisi();
            if (uyari == null) return true;
            MessageBox.Show(uyari, "EkranCast Tahta", MessageBoxButtons.OK, MessageBoxIcon.Information);
            return false;
        }

        /// <summary>Kısayolları ekler ve simgeyi bu süreçte başlatır (yeni süreç açmaz).</summary>
        public static void KurVeCalistir()
        {
            try
            {
                Kur();
            }
            catch (Exception e)
            {
                Kayit.Yaz("Kurulum başarısız: " + e);
                MessageBox.Show("Kurulum yapılamadı:\n\n" + e.Message, "EkranCast Tahta", MessageBoxButtons.OK, MessageBoxIcon.Error);
                return;
            }
            Program.TepsiCalistir(true, true);
        }

        public static void Kur()
        {
            ProgramiKapat(); // başka kopyadan çalışan simge varsa kapanır
            string exe = BuExe;

            using (RegistryKey k = Registry.CurrentUser.CreateSubKey(Sabitler.AyarAnahtari))
            {
                k.SetValue("Yol", exe);
            }
            EskiDenemeKaydiniTemizle();

            EskiKisayollariSil();
            KisayolOlustur(BaslatMenusuKisayolu, exe, "", "Tableti kabloyla ya da kablosuz tahtaya bağlar");
            KisayolOlustur(MasaustuKisayolu, exe, "", "Tableti kabloyla ya da kablosuz tahtaya bağlar");
            OtomatikBaslat = true;

            using (RegistryKey k = Registry.CurrentUser.CreateSubKey(KaldirAnahtari))
            {
                k.SetValue("DisplayName", "EkranCast Tahta");
                k.SetValue("DisplayVersion", Surum.Metin);
                k.SetValue("Publisher", "EkranCast");
                k.SetValue("DisplayIcon", exe + ",0");
                k.SetValue("InstallLocation", Path.GetDirectoryName(exe));
                k.SetValue("UninstallString", "\"" + exe + "\" --kaldir");
                k.SetValue("QuietUninstallString", "\"" + exe + "\" --kaldir --sessiz");
                k.SetValue("NoModify", 1, RegistryValueKind.DWord);
                k.SetValue("NoRepair", 1, RegistryValueKind.DWord);
                k.SetValue("EstimatedSize", (int)(new FileInfo(exe).Length / 1024 + 6000), RegistryValueKind.DWord);
                k.SetValue("InstallDate", DateTime.Now.ToString("yyyyMMdd"));
            }

            // İnternetsiz kurulum: programın yanında platform-tools klasörü varsa adb oradan alınır.
            string hata;
            if (File.Exists(Path.Combine(Path.GetDirectoryName(exe), "platform-tools", "adb.exe"))) Adb.Hazirla(out hata);
            Kayit.Yaz("Kuruldu: sürüm " + Surum.Metin + " -> " + exe);
        }

        static void EskiDenemeKaydiniTemizle()
        {
            try
            {
                using (RegistryKey k = Registry.CurrentUser.OpenSubKey(EskiRunAnahtari, true))
                {
                    if (k != null) k.DeleteValue("EkranCastUSB", false);
                }
            }
            catch
            {
            }
        }

        /// <summary>Çalışan simgeye "kapan" der ve kapanmasını bekler (en çok ~10 sn).</summary>
        static void ProgramiKapat()
        {
            if (!Program.OlayGonder(Sabitler.CikisOlayiAdi)) return;
            for (int i = 0; i < 50; i++)
            {
                try
                {
                    using (Mutex.OpenExisting(Sabitler.TekKopyaAdi)) { }
                }
                catch
                {
                    return;
                }
                Thread.Sleep(200);
            }
        }

        static void KisayolOlustur(string lnk, string hedef, string arguman, string aciklama)
        {
            try
            {
                Type tur = Type.GetTypeFromProgID("WScript.Shell");
                object kabuk = Activator.CreateInstance(tur);
                try
                {
                    object k = tur.InvokeMember("CreateShortcut", BindingFlags.InvokeMethod, null, kabuk, new object[] { lnk });
                    Type kt = k.GetType();
                    kt.InvokeMember("TargetPath", BindingFlags.SetProperty, null, k, new object[] { hedef });
                    kt.InvokeMember("Arguments", BindingFlags.SetProperty, null, k, new object[] { arguman });
                    kt.InvokeMember("WorkingDirectory", BindingFlags.SetProperty, null, k, new object[] { Path.GetDirectoryName(hedef) });
                    kt.InvokeMember("IconLocation", BindingFlags.SetProperty, null, k, new object[] { hedef + ",0" });
                    kt.InvokeMember("Description", BindingFlags.SetProperty, null, k, new object[] { aciklama });
                    kt.InvokeMember("Save", BindingFlags.InvokeMethod, null, k, null);
                    Marshal.FinalReleaseComObject(k);
                }
                finally
                {
                    Marshal.FinalReleaseComObject(kabuk);
                }
            }
            catch (Exception e)
            {
                Kayit.Yaz("Kısayol oluşturulamadı (" + lnk + "): " + e.Message);
            }
        }

        public static void Kaldir(bool sessiz)
        {
            if (!sessiz && MessageBox.Show("EkranCast Tahta bu bilgisayardan kaldırılsın mı?\n\n" +
                    "Kısayollar, ayarlar, indirilen adb ve kayıtlar silinir. Tablet uygulamasına ve başka hiçbir şeye dokunulmaz.",
                    "EkranCast Tahta", MessageBoxButtons.YesNo, MessageBoxIcon.Question) != DialogResult.Yes)
            {
                return;
            }
            string exe = KuruluExe ?? BuExe;
            ProgramiKapat();
            try { Adb.TuneliKaldir(); } catch { }
            try { Adb.SunucuyuKapat(); } catch { }

            foreach (string lnk in new[] { BaslatMenusuKisayolu, MasaustuKisayolu, BaslangicKisayolu })
            {
                try { if (File.Exists(lnk)) File.Delete(lnk); } catch { }
            }
            EskiKisayollariSil();
            try
            {
                Registry.CurrentUser.DeleteSubKeyTree(KaldirAnahtari, false);
                Registry.CurrentUser.DeleteSubKeyTree(Sabitler.AyarAnahtari, false);
            }
            catch (Exception e)
            {
                Kayit.Yaz("Kayıt defteri temizlenemedi: " + e.Message);
            }
            EskiDenemeKaydiniTemizle();

            // Veri klasörü (adb, kayıt, raporlar). Program dosyasının kendisi kullanıcının klasöründe kalır.
            string klasor = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), KlasorAdi);
            if (Directory.Exists(klasor) && klasor.Length > KlasorAdi.Length + 10)
            {
                foreach (string dosya in Directory.GetFiles(klasor, "*", SearchOption.AllDirectories))
                {
                    if (string.Equals(Path.GetFullPath(dosya), BuExe, StringComparison.OrdinalIgnoreCase)) continue;
                    try { File.Delete(dosya); } catch { }
                }
                try { Directory.Delete(klasor, true); } catch { }
            }

            if (!sessiz)
            {
                MessageBox.Show("EkranCast Tahta kaldırıldı.\n\nProgram dosyası isterseniz elle silinebilir:\n" + exe,
                    "EkranCast Tahta", MessageBoxButtons.OK, MessageBoxIcon.Information);
            }
        }
    }
}
