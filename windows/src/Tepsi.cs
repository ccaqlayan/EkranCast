using System;
using System.Collections.Concurrent;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;

namespace EkranCastUsb
{
    /// <summary>Saat yanındaki (bildirim alanı) simge ve menüsü.</summary>
    class Tepsi : ApplicationContext
    {
        [DllImport("user32.dll")]
        static extern bool DestroyIcon(IntPtr handle);

        readonly UsbIzleyici izleyici = new UsbIzleyici();
        readonly Kablosuz kablosuz;
        readonly YerelSunucu yerelSunucu;
        readonly ConcurrentQueue<string> bildirimler = new ConcurrentQueue<string>();
        readonly NotifyIcon simge;
        readonly ContextMenuStrip menu;
        readonly ToolStripMenuItem durumOgesi;
        readonly ToolStripMenuItem kioskOgesi;
        readonly ToolStripMenuItem chromeOgesi;
        readonly ToolStripMenuItem otomatikOgesi;
        readonly ToolStripMenuItem surucuOgesi;
        readonly System.Windows.Forms.Timer zamanlayici;
        readonly EventWaitHandle acOlayi;
        readonly EventWaitHandle cikisOlayi;
        volatile bool acIstendi;
        volatile bool cikisIstendi;
        bool kapandi;
        Durum gosterilenDurum = (Durum)(-1);
        string gosterilenAciklama;
        Icon gecerliSimge;
        Karsilama karsilama;
        IntPtr gecerliTutamac = IntPtr.Zero;
        DateTime sonBalon = DateTime.MinValue;

        public Tepsi(bool acilistaSayfaAc, bool kuruldu)
        {
            kablosuz = new Kablosuz(Path.Combine(Kurulum.VeriKlasoru, "tabletler.json"));
            Kablosuz.Ornek = kablosuz;
            yerelSunucu = new YerelSunucu(kablosuz);
            yerelSunucu.Baslat();

            menu = new ContextMenuStrip();
            durumOgesi = new ToolStripMenuItem("Başlatılıyor…");
            durumOgesi.Enabled = false;
            menu.Items.Add(durumOgesi);
            menu.Items.Add(new ToolStripSeparator());

            var acOgesi = new ToolStripMenuItem("EkranCast Tahta'yı aç", null, delegate { SayfaAc(); });
            acOgesi.Font = new Font(acOgesi.Font, FontStyle.Bold);
            menu.Items.Add(acOgesi);
            menu.Items.Add(new ToolStripMenuItem("Tablete kablosuz bağlan", null, delegate { KarsilamaAc(); }));
            surucuOgesi = new ToolStripMenuItem("USB sürücüsü sayfasını aç", null, delegate { SurucuSayfasiniAc(); });
            surucuOgesi.Visible = false;
            menu.Items.Add(surucuOgesi);
            menu.Items.Add(new ToolStripSeparator());

            menu.Items.Add(new ToolStripMenuItem("Uygunluk denemesi", null, delegate { DenemeYap(); }));
            menu.Items.Add(new ToolStripMenuItem("Kayıt dosyasını aç", null, delegate { KayitAc(); }));
            kioskOgesi = new ToolStripMenuItem("Tam ekran aç (kiosk; çıkış Alt+F4)", null, delegate
            {
                Ayarlar.Kiosk = !Ayarlar.Kiosk;
                kioskOgesi.Checked = Ayarlar.Kiosk;
            });
            kioskOgesi.Checked = Ayarlar.Kiosk;
            menu.Items.Add(kioskOgesi);
            chromeOgesi = new ToolStripMenuItem("Görüntüyü Chrome'da aç (yedek yol)", null, delegate
            {
                Ayarlar.ChromeGoruntuleyici = !Ayarlar.ChromeGoruntuleyici;
                chromeOgesi.Checked = Ayarlar.ChromeGoruntuleyici;
            });
            chromeOgesi.Checked = Ayarlar.ChromeGoruntuleyici;
            menu.Items.Add(chromeOgesi);
            otomatikOgesi = new ToolStripMenuItem("Windows açılınca başlat", null, delegate
            {
                Kurulum.OtomatikBaslat = !Kurulum.OtomatikBaslat;
                otomatikOgesi.Checked = Kurulum.OtomatikBaslat;
            });
            otomatikOgesi.Checked = Kurulum.OtomatikBaslat;
            otomatikOgesi.Visible = Kurulum.KurulumdanCalisiyor;
            menu.Items.Add(otomatikOgesi);
            menu.Items.Add(new ToolStripSeparator());

            if (Kurulum.KurulumdanCalisiyor)
            {
                menu.Items.Add(new ToolStripMenuItem("Kaldır…", null, delegate { KaldirmayiBaslat(); }));
            }
            menu.Items.Add(new ToolStripMenuItem("Çıkış", null, delegate { Cik(); }));

            simge = new NotifyIcon();
            simge.ContextMenuStrip = menu;
            simge.Text = "EkranCast Tahta";
            simge.MouseUp += delegate(object s, MouseEventArgs e)
            {
                if (e.Button == MouseButtons.Left) MenuyuGoster();
            };
            simge.DoubleClick += delegate { SayfaAc(); };
            SimgeyiGuncelle();
            simge.Visible = true;

            acOlayi = new EventWaitHandle(false, EventResetMode.AutoReset, Sabitler.AcOlayiAdi);
            cikisOlayi = new EventWaitHandle(false, EventResetMode.AutoReset, Sabitler.CikisOlayiAdi);
            var dinleyici = new Thread(OlaylariDinle);
            dinleyici.IsBackground = true;
            dinleyici.Name = "OlayDinleyici";
            dinleyici.Start();

            izleyici.Bildirim += delegate(string metin) { bildirimler.Enqueue(metin); };
            Acici.Bildirim = delegate(string metin) { bildirimler.Enqueue(metin); };
            izleyici.Baslat();

            zamanlayici = new System.Windows.Forms.Timer();
            zamanlayici.Interval = 400;
            zamanlayici.Tick += delegate { Guncelle(); };
            zamanlayici.Start();

            if (kuruldu)
            {
                bildirimler.Enqueue("Kurulum tamamlandı. Tablet USB kabloyla takılınca EkranCast sayfası kendiliğinden açılır.");
            }
            if (acilistaSayfaAc) SayfaAc();
        }

        void OlaylariDinle()
        {
            var tutamaclar = new WaitHandle[] { acOlayi, cikisOlayi };
            while (true)
            {
                int i = WaitHandle.WaitAny(tutamaclar);
                if (i == 0)
                {
                    acIstendi = true;
                }
                else
                {
                    cikisIstendi = true;
                    return;
                }
            }
        }

        void Guncelle()
        {
            if (cikisIstendi)
            {
                Cik();
                return;
            }
            if (acIstendi)
            {
                acIstendi = false;
                SayfaAc();
            }
            string metin;
            if ((DateTime.Now - sonBalon).TotalSeconds >= 3 && bildirimler.TryDequeue(out metin))
            {
                sonBalon = DateTime.Now;
                simge.ShowBalloonTip(6000, "EkranCast Tahta", metin, ToolTipIcon.Info);
            }
            kablosuz.UsbBagli = izleyici.Bagli;
            if (chromeOgesi.Checked != Ayarlar.ChromeGoruntuleyici) chromeOgesi.Checked = Ayarlar.ChromeGoruntuleyici;
            SimgeyiGuncelle();
        }

        void SimgeyiGuncelle()
        {
            Durum d = izleyici.Durum;
            string a = izleyici.Aciklama;
            if (d == gosterilenDurum && a == gosterilenAciklama) return;
            gosterilenDurum = d;
            gosterilenAciklama = a;

            durumOgesi.Text = a;
            surucuOgesi.Visible = d == Durum.SurucuGerekli;
            string ipucu = "EkranCast Tahta\n" + a;
            simge.Text = ipucu.Length > 63 ? ipucu.Substring(0, 62) + "…" : ipucu;

            Icon eski = gecerliSimge;
            IntPtr eskiTutamac = gecerliTutamac;
            gecerliSimge = NoktaliSimge(DurumRengi(d), out gecerliTutamac);
            simge.Icon = gecerliSimge;
            if (eski != null) eski.Dispose();
            if (eskiTutamac != IntPtr.Zero) DestroyIcon(eskiTutamac);
        }

        public static Color DurumRengi(Durum d)
        {
            switch (d)
            {
                case Durum.Bagli:
                    return Color.FromArgb(34, 197, 94); // yeşil
                case Durum.TabletBekleniyor:
                case Durum.Basliyor:
                case Durum.AdbHazirlaniyor:
                case Durum.TabletBaglaniyor:
                case Durum.UygulamaAciliyor:
                    return Color.FromArgb(148, 163, 184); // gri
                default:
                    return Color.FromArgb(250, 204, 21); // sarı: kullanıcının bir şey yapması gerekiyor
            }
        }

        /// <summary>Uygulama simgesi + sağ altta durum rengi nokta.</summary>
        public static Icon NoktaliSimge(Color renk, out IntPtr tutamac)
        {
            int b = Math.Max(16, SystemInformation.SmallIconSize.Width);
            using (var bmp = new Bitmap(b, b))
            {
                using (Graphics g = Graphics.FromImage(bmp))
                {
                    g.SmoothingMode = SmoothingMode.AntiAlias;
                    g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                    g.Clear(Color.Transparent);
                    using (Stream s = Assembly.GetExecutingAssembly().GetManifestResourceStream("ekrancast.png"))
                    {
                        if (s != null)
                        {
                            using (Image resim = Image.FromStream(s)) g.DrawImage(resim, 0, 0, b, b);
                        }
                        else
                        {
                            using (var f = new SolidBrush(Color.FromArgb(0, 229, 255))) g.FillRectangle(f, 0, 0, b, b);
                        }
                    }
                    float r = b * 0.5f;
                    float kenar = Math.Max(1f, b / 12f);
                    var daire = new RectangleF(b - r - 0.5f, b - r - 0.5f, r, r);
                    using (var f = new SolidBrush(renk)) g.FillEllipse(f, daire);
                    using (var k = new Pen(Color.FromArgb(15, 23, 42), kenar)) g.DrawEllipse(k, daire);
                }
                tutamac = bmp.GetHicon();
                return Icon.FromHandle(tutamac);
            }
        }

        void MenuyuGoster()
        {
            try
            {
                MethodInfo m = typeof(NotifyIcon).GetMethod("ShowContextMenu", BindingFlags.Instance | BindingFlags.NonPublic);
                if (m != null) m.Invoke(simge, null);
            }
            catch
            {
            }
        }

        void SayfaAc()
        {
            // Kablo bağlıysa görüntü; görüntüleyici zaten açıksa karşılama (ayarlar, Chrome'da aç…)
            if (izleyici.Bagli && !Acici.GoruntuleyiciAcik) Acici.Goruntule(Sabitler.SayfaAdresi);
            else KarsilamaAc();
        }

        /// <summary>Tam ekran karşılama penceresi (hatırlanan tabletler, karekod). Açılamazsa tarayıcıdaki bağlan sayfası.</summary>
        void KarsilamaAc()
        {
            try
            {
                if (karsilama == null || karsilama.IsDisposed)
                {
                    karsilama = new Karsilama(kablosuz, delegate { return izleyici.Durum; }, delegate { return izleyici.Aciklama; });
                    karsilama.Show();
                    Kayit.Yaz("Karşılama penceresi açıldı");
                }
                karsilama.OneGetir();
            }
            catch (Exception e)
            {
                Kayit.Yaz("Karşılama penceresi açılamadı: " + e);
                KablosuzSayfaAc();
            }
        }

        /// <summary>Yedek: tarayıcıdaki "Tablete bağlan" sayfası (hatırlanan tabletler, karekod).</summary>
        void KablosuzSayfaAc()
        {
            if (yerelSunucu.Calisiyor) Tarayici.Ac(YerelSunucu.Adres);
            else Tarayici.BeklemeSayfasiniAc();
        }

        void SurucuSayfasiniAc()
        {
            try
            {
                Process.Start(Surucu.SurucuSayfasi(izleyici.SurucuSaticisi));
            }
            catch (Exception e)
            {
                Kayit.Yaz("Sürücü sayfası açılamadı: " + e.Message);
            }
        }

        void KayitAc()
        {
            try
            {
                Kayit.Yaz("Kayıt dosyası açıldı");
                Process.Start("notepad.exe", "\"" + Kayit.Dosya + "\"");
            }
            catch (Exception e)
            {
                MessageBox.Show(e.Message, "EkranCast Tahta");
            }
        }

        void DenemeYap()
        {
            bildirimler.Enqueue("Uygunluk denemesi yapılıyor… Rapor Not Defteri'nde açılacak.");
            var t = new Thread(delegate()
            {
                try
                {
                    string yol = Deneme.Calistir(true);
                    Process.Start("notepad.exe", "\"" + yol + "\"");
                }
                catch (Exception e)
                {
                    Kayit.Yaz("Deneme başarısız: " + e);
                }
            });
            t.IsBackground = true;
            t.Start();
        }

        void KaldirmayiBaslat()
        {
            // Kaldırma ayrı süreçte: bu kopyaya "kapan" der, kapanınca dosyaları siler.
            try
            {
                Process.Start(Application.ExecutablePath, "--kaldir");
            }
            catch (Exception e)
            {
                MessageBox.Show(e.Message, "EkranCast Tahta");
            }
        }

        void Cik()
        {
            if (kapandi) return;
            kapandi = true;
            zamanlayici.Stop();
            simge.Visible = false;
            if (karsilama != null && !karsilama.IsDisposed) karsilama.Close();
            Acici.HepsiniKapat();
            izleyici.Durdur();
            yerelSunucu.Durdur();
            kablosuz.Durdur();
            ExitThread();
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing)
            {
                simge.Dispose();
                menu.Dispose();
                zamanlayici.Dispose();
                if (gecerliSimge != null) gecerliSimge.Dispose();
                if (gecerliTutamac != IntPtr.Zero) DestroyIcon(gecerliTutamac);
            }
            base.Dispose(disposing);
        }
    }
}
