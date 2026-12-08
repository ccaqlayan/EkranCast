using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Management;
using System.Text.RegularExpressions;

namespace EkranCastUsb
{
    class UsbAygit
    {
        public string Kimlik = "";
        public string Ad = "";
        public string Sinif;
        public int HataKodu;
        public string Satici;

        public bool Sorunlu { get { return HataKodu != 0; } }
    }

    /// <summary>
    /// adb tableti görmüyorsa nedenini Windows aygıt listesinden (WMI) bulur:
    /// sürücü eksik mi, tablet hiç takılı değil mi, yoksa USB hata ayıklama mı kapalı.
    /// </summary>
    static class Surucu
    {
        // Android telefon / tablet üreticilerinin USB satıcı kimlikleri
        static readonly string[] AndroidSaticilari =
        {
            "04E8", // Samsung
            "18D1", // Google
            "17EF", // Lenovo
            "12D1", // Huawei
            "2717", // Xiaomi
            "22D9", // Oppo / Realme
            "2A70", // OnePlus
            "0BB4", // HTC
            "1004", // LG
            "0FCE", // Sony
            "22B8", // Motorola
            "19D2", // ZTE
            "1BBB", // TCL / Alcatel
            "2207", // Rockchip (birçok tablet)
            "1F3A", // Allwinner
            "0E8D", // MediaTek
            "05C6", // Qualcomm
            "0502", // Acer
            "0B05", // Asus
        };

        public const string SamsungSurucuSayfasi = "https://developer.samsung.com/android-usb-driver";
        public const string GenelSurucuSayfasi = "https://developer.android.com/studio/run/oem-usb";

        public static string SurucuSayfasi(string satici)
        {
            return satici == "04E8" ? SamsungSurucuSayfasi : GenelSurucuSayfasi;
        }

        public static string Satici(string kimlik)
        {
            Match m = Regex.Match(kimlik ?? "", "VID_([0-9A-Fa-f]{4})");
            return m.Success ? m.Groups[1].Value.ToUpperInvariant() : null;
        }

        public static bool AndroidMi(string kimlik, string ad, string sinif)
        {
            string satici = Satici(kimlik);
            if (satici == null) return false;
            string a = (ad ?? "").ToLowerInvariant();
            if (sinif == "AndroidUsbDeviceClass") return true;
            if (a.Contains("android") || a.Contains("adb interface") || a.Contains("galaxy")) return true;
            if (Array.IndexOf(AndroidSaticilari, satici) < 0) return false;
            if (sinif == "WPD") return true; // MTP taşınabilir aygıt (telefon / tablet)
            if (satici == "04E8" && (kimlik ?? "").ToUpperInvariant().Contains("PID_68")) return true; // Samsung mobil
            if (a.StartsWith("sm-") || a.Contains("mtp")) return true;
            return false;
        }

        /// <summary>Takılı (bağlı) Android aygıtları ve arayüzleri.</summary>
        public static List<UsbAygit> AndroidAygitlari()
        {
            var liste = new List<UsbAygit>();
            try
            {
                using (var arama = new ManagementObjectSearcher(
                    "SELECT Name, PNPDeviceID, PNPClass, ConfigManagerErrorCode FROM Win32_PnPEntity WHERE PNPDeviceID LIKE 'USB\\\\VID_%'"))
                using (ManagementObjectCollection sonuc = arama.Get())
                {
                    foreach (ManagementBaseObject o in sonuc)
                    {
                        using (o)
                        {
                            var a = new UsbAygit();
                            a.Kimlik = (o["PNPDeviceID"] as string) ?? "";
                            a.Ad = (o["Name"] as string) ?? "";
                            a.Sinif = o["PNPClass"] as string;
                            object kod = o["ConfigManagerErrorCode"];
                            a.HataKodu = kod == null ? 0 : Convert.ToInt32(kod);
                            if (a.HataKodu == 45) continue; // şu an takılı değil (eski kayıt)
                            if (!AndroidMi(a.Kimlik, a.Ad, a.Sinif)) continue;
                            a.Satici = Satici(a.Kimlik);
                            liste.Add(a);
                        }
                    }
                }
            }
            catch (Exception e)
            {
                Kayit.Yaz("WMI sorgusu başarısız: " + e.Message);
            }
            return liste;
        }

        public static string HataAciklamasi(int kod)
        {
            switch (kod)
            {
                case 0: return "çalışıyor";
                case 1: return "yanlış yapılandırılmış";
                case 10: return "başlatılamıyor (sürücü sorunu)";
                case 18: return "sürücü yeniden yüklenmeli";
                case 22: return "devre dışı bırakılmış";
                case 24: return "eksik sürücü ya da düzgün çalışmıyor";
                case 28: return "sürücü yüklü değil";
                case 31: return "sürücü yüklenemedi";
                case 39: return "sürücü bozuk ya da eksik";
                case 43: return "Windows aygıtı durdurdu";
                case 52: return "sürücü imzası doğrulanamadı";
                default: return "hata kodu " + kod;
            }
        }

        /// <summary>CastSlate çalışıyor mu (aynı tableti aynı anda iki program kullanamaz).</summary>
        public static bool CastSlateCalisiyor()
        {
            foreach (Process p in Process.GetProcesses())
            {
                using (p)
                {
                    try
                    {
                        if (p.ProcessName.IndexOf("castslate", StringComparison.OrdinalIgnoreCase) >= 0) return true;
                    }
                    catch
                    {
                    }
                }
            }
            return false;
        }

        /// <summary>Bizim olmayan adb süreçlerinin yolları (Android Studio, CastSlate vb.).</summary>
        public static List<string> BaskaAdbSurecleri()
        {
            var liste = new List<string>();
            string bizim = Path.GetFullPath(Adb.Klasor);
            foreach (Process p in Process.GetProcessesByName("adb"))
            {
                using (p)
                {
                    string yol;
                    try
                    {
                        yol = p.MainModule.FileName;
                    }
                    catch
                    {
                        yol = "(yolu okunamadı, süreç " + p.Id + ")";
                    }
                    if (!yol.StartsWith(bizim, StringComparison.OrdinalIgnoreCase)) liste.Add(yol);
                }
            }
            return liste;
        }
    }
}
