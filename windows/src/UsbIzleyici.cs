using System;
using System.Collections.Generic;
using System.Threading;

namespace EkranCastUsb
{
    enum Durum
    {
        Basliyor,
        AdbHazirlaniyor,
        AdbYok,
        TabletBekleniyor,
        TabletBaglaniyor,
        IzinBekleniyor,
        SurucuGerekli,
        HataAyiklamaKapali,
        BaskaProgram,
        UygulamaAciliyor,
        UygulamaBekleniyor,
        Bagli,
    }

    /// <summary>
    /// Arka planda saniyede bir tableti yoklar (Pardus betiğindeki döngünün aynısı):
    /// tablet takılınca yönlendirmeyi kurar ve sayfayı açar, çıkınca kaldırır,
    /// tablet uygulaması yeniden başlarsa yönlendirmeyi yeniler.
    /// </summary>
    class UsbIzleyici
    {
        readonly ManualResetEvent durdurOlayi = new ManualResetEvent(false);
        Thread is_;
        volatile bool durdur;
        volatile Durum durum = Durum.Basliyor;
        volatile string aciklama = "Başlatılıyor…";
        volatile string bagliSeri;
        volatile string surucuSaticisi;
        string sonBildirim;

        public event Action<string> Bildirim;

        public Durum Durum { get { return durum; } }
        public string Aciklama { get { return aciklama; } }
        public bool Bagli { get { return bagliSeri != null; } }
        public string SurucuSaticisi { get { return surucuSaticisi; } }

        public void Baslat()
        {
            is_ = new Thread(Dongu);
            is_.IsBackground = true;
            is_.Name = "UsbIzleyici";
            is_.Start();
        }

        public void Durdur()
        {
            durdur = true;
            durdurOlayi.Set();
            if (is_ != null) is_.Join(8000);
            try
            {
                Adb.TuneliKaldir();
                Adb.SunucuyuKapat();
            }
            catch (Exception e)
            {
                Kayit.Yaz("Kapatırken: " + e.Message);
            }
            Kayit.Yaz("Program kapandı");
        }

        /// <summary>true: durdurma istendi.</summary>
        bool Bekle(int ms)
        {
            return durdurOlayi.WaitOne(ms);
        }

        void DurumAyarla(Durum d, string metin)
        {
            if (d != durum || metin != aciklama) Kayit.Yaz("Durum: " + metin);
            durum = d;
            aciklama = metin;
        }

        /// <summary>Aynı bildirimi tablet takılı kaldığı sürece bir kez gösterir.</summary>
        void Bildir(string anahtar, string metin)
        {
            if (sonBildirim == anahtar) return;
            sonBildirim = anahtar;
            Kayit.Yaz("Bildirim: " + metin);
            Action<string> b = Bildirim;
            if (b != null) b(metin);
        }

        void Dongu()
        {
            try
            {
                DongudeCalis();
            }
            catch (Exception e)
            {
                Kayit.Yaz("HATA (izleyici): " + e);
                DurumAyarla(Durum.AdbYok, "Beklenmeyen hata; programı yeniden açın");
            }
        }

        void DongudeCalis()
        {
            DurumAyarla(Durum.AdbHazirlaniyor, "adb hazırlanıyor (ilk açılışta indirilir)…");
            while (!durdur)
            {
                string hata;
                if (Adb.Hazirla(out hata)) break;
                DurumAyarla(Durum.AdbYok, "adb indirilemedi – internet bağlantısını kontrol edin");
                Bildir("adb", "adb indirilemedi. İnternet bağlantısını kontrol edin; program bir dakika sonra yeniden dener.");
                if (Bekle(60000)) return;
            }
            if (durdur) return;
            Adb.SunucuyuBaslat();
            Kayit.Yaz("İzleyici başladı (yerel port " + Sabitler.YerelPort + ", adb " + Adb.Surumu() + ")");
            sonBildirim = null;

            string acilanSeri = null;
            int saglikHatasi = 0;
            DateTime sonTeshis = DateTime.MinValue;

            while (!durdur)
            {
                List<AdbCihaz> liste = Adb.Cihazlar();
                if (liste == null)
                {
                    Adb.SunucuyuBaslat();
                    if (Bekle(1000)) return;
                    continue;
                }
                AdbCihaz c = Adb.IlkCihaz(liste);

                if (c == null || c.Durum != "device")
                {
                    if (bagliSeri != null)
                    {
                        Kayit.Yaz("Bağlantı koptu (" + bagliSeri + ")");
                        Adb.TuneliKaldir();
                        bagliSeri = null;
                    }
                }

                if (c == null)
                {
                    sonBildirim = null;
                    acilanSeri = null;
                    if ((DateTime.Now - sonTeshis).TotalSeconds >= 4)
                    {
                        sonTeshis = DateTime.Now;
                        Teshis();
                    }
                    if (Bekle(1000)) return;
                    continue;
                }

                switch (c.Durum)
                {
                    case "device":
                        if (bagliSeri != null && bagliSeri != c.Seri)
                        {
                            Adb.TuneliKaldir();
                            bagliSeri = null;
                        }
                        if (bagliSeri == null)
                        {
                            int port = Adb.TuneliKur(c.Seri);
                            if (port > 0)
                            {
                                bagliSeri = c.Seri;
                                saglikHatasi = 0;
                                Kayit.Yaz("Bağlandı: " + c.Seri + " -> tablet portu " + port);
                                DurumAyarla(Durum.Bagli, "Bağlı – tablet USB kabloyla bağlı");
                                Bildir("bagli", "Tablet USB kabloyla bağlandı.");
                                // Açık bir EkranCast sayfası/görüntüleyici yoksa aç (açık olan kendiliğinden yeniden bağlanır).
                                // Açık bekleme sayfası 1,5 sn'de bir yokluyor; geçip bağlanması birkaç saniye sürebilir.
                                bool sayfaVar = false;
                                for (int i = 0; i < 10 && !sayfaVar; i++)
                                {
                                    if (Bekle(1000)) return;
                                    sayfaVar = Saglik.UsbIzleyiciSayisi(Saglik.Getir(2000)) > 0;
                                }
                                if (!sayfaVar && !Acici.GoruntuleyiciAcik) Acici.Goruntule(Sabitler.SayfaAdresi);
                            }
                            else if (acilanSeri != c.Seri)
                            {
                                acilanSeri = c.Seri;
                                DurumAyarla(Durum.UygulamaAciliyor, "Tablette EkranCast açılıyor…");
                                Bildir("aciliyor", "Tablette EkranCast açılıyor…");
                                Adb.UygulamayiAc(c.Seri);
                                if (Bekle(3000)) return;
                            }
                            else
                            {
                                DurumAyarla(Durum.UygulamaBekleniyor, "Tablette EkranCast uygulamasını açın");
                                Bildir("uygulama", "Tablette EkranCast uygulamasını açın.");
                            }
                        }
                        else
                        {
                            // Bağlı: tablet uygulaması yeniden başlarsa (başka port) yönlendirme yenilenir.
                            if (Saglik.EkranCastMi(Saglik.Getir(2000)))
                            {
                                saglikHatasi = 0;
                            }
                            else if (++saglikHatasi >= 3)
                            {
                                Kayit.Yaz("Tünel yanıt vermiyor; yeniden kuruluyor");
                                bagliSeri = null;
                                saglikHatasi = 0;
                            }
                        }
                        break;

                    case "unauthorized":
                    case "authorizing":
                        DurumAyarla(Durum.IzinBekleniyor, "Tablette USB hata ayıklama iznini onaylayın");
                        Bildir("izin", "Tablette çıkan 'USB hata ayıklamaya izin verilsin mi?' sorusunu 'Her zaman izin ver' işaretleyerek onaylayın.");
                        break;

                    case "no permissions":
                        DurumAyarla(Durum.SurucuGerekli, "Tablete erişim izni yok");
                        Bildir("izinyok", "Windows bu tablete erişim izni vermedi. Uygunluk denemesi raporunu inceleyin.");
                        break;

                    default:
                        DurumAyarla(Durum.TabletBaglaniyor, "Tablet bağlanıyor… (" + c.Durum + ")");
                        break;
                }

                if (Bekle(1000)) return;
            }
        }

        /// <summary>adb tablet görmüyor: neden?</summary>
        void Teshis()
        {
            List<UsbAygit> aygitlar = Surucu.AndroidAygitlari();
            if (Surucu.CastSlateCalisiyor())
            {
                DurumAyarla(Durum.BaskaProgram, "CastSlate açık – aynı anda kullanılamaz");
                Bildir("castslate", "CastSlate programı açık. İki program aynı tableti aynı anda kullanamaz; birini kapatın.");
                return;
            }
            if (aygitlar.Count == 0)
            {
                DurumAyarla(Durum.TabletBekleniyor, "Tablet bekleniyor – USB kabloyla takın");
                return;
            }
            foreach (UsbAygit a in aygitlar)
            {
                if (a.Sorunlu)
                {
                    surucuSaticisi = a.Satici;
                    DurumAyarla(Durum.SurucuGerekli, "USB sürücüsü gerekli (" + Surucu.HataAciklamasi(a.HataKodu) + ")");
                    Bildir("surucu", "Windows tableti görüyor ama USB sürücüsü eksik. Simgenin menüsünden 'USB sürücüsü sayfasını aç'ı seçin (kurulum yönetici yetkisi ister).");
                    return;
                }
            }
            List<string> baskaAdb = Surucu.BaskaAdbSurecleri();
            if (baskaAdb.Count > 0)
            {
                DurumAyarla(Durum.BaskaProgram, "Başka bir adb programı tableti kullanıyor olabilir");
                Bildir("baskaadb", "Tablet takılı ama başka bir adb programı (ör. Android Studio) onu kullanıyor olabilir: " + baskaAdb[0]);
                return;
            }
            DurumAyarla(Durum.HataAyiklamaKapali, "Tablet takılı ama görünmüyor – USB hata ayıklama açık mı?");
            Bildir("hataayiklama", "Tablet takılı ama bağlanılamıyor. Tablette USB hata ayıklama açık, Otomatik Engelleyici kapalı olmalı.");
        }
    }
}
