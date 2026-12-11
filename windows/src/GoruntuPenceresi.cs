using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace EkranCastUsb
{
    /// <summary>
    /// Hızlı görüntüleyici (EkranCastUSB.exe --goruntule ADRES): tabletin H.264 görüntüsünü kendi penceresinde çözüp çizer.
    /// Çıkış kodları: 0 normal kapanış (ya da "Chrome'da aç"), 1 çökme, 2 çözücü yok, 4 tablet desteklemiyor.
    /// 0 dışındaki kodlarda simge (tepsi) aynı adresi Chrome'da açar.
    /// </summary>
    static class Goruntuleyici
    {
        public const int CikisNormal = 0;
        public const int CikisCokme = 1;
        public const int CikisCozucuYok = 2;
        public const int CikisDesteklenmiyor = 4;

        public static int Calistir(string adresMetni)
        {
            TabletAdresi adres = TabletAdresi.Coz(adresMetni);
            if (adres == null)
            {
                Kayit.Yaz("Görüntüleyici: adres geçersiz");
                return CikisCokme;
            }
            // Çözücü bu Windows'ta var mı? Yoksa bağlanmadan çık: tablet koltuğu Chrome'a kalsın.
            try
            {
                using (new H264Cozucu(1280, 720)) { }
            }
            catch (Exception e)
            {
                Kayit.Yaz("Görüntüleyici: H.264 çözücü kullanılamıyor: " + e.Message);
                return CikisCozucuYok;
            }

            AppDomain.CurrentDomain.UnhandledException += delegate(object s, UnhandledExceptionEventArgs e)
            {
                Kayit.Yaz("HATA (görüntüleyici, iş parçacığı): " + e.ExceptionObject);
            };
            var app = new Application();
            app.ShutdownMode = ShutdownMode.OnMainWindowClose;
            var pencere = new GoruntuPenceresi(adres, adresMetni);
            app.DispatcherUnhandledException += delegate(object s, DispatcherUnhandledExceptionEventArgs e)
            {
                Kayit.Yaz("HATA (görüntüleyici): " + e.Exception);
                e.Handled = true;
                pencere.Bitir(CikisCokme);
            };
            Kayit.Yaz("Görüntüleyici açıldı (" + (adres.Usb ? "USB" : "Wi-Fi " + adres.Host) + ")");
            app.Run(pencere);
            Kayit.Yaz("Görüntüleyici kapandı (kod " + pencere.CikisKodu + ")");
            return pencere.CikisKodu;
        }
    }

    /// <summary>Ölçüm kartındaki kutucuklar (değer, açıklama, seviye: 0 normal, 1 uyarı, 2 sorun). Saf; sınamalarda denenir.</summary>
    static class OlcumKutulari
    {
        public sealed class Kutu
        {
            public string Deger, Aciklama;
            public int Seviye;
        }

        static readonly System.Globalization.CultureInfo Tr = new System.Globalization.CultureInfo("tr-TR");

        static Kutu K(string d, string a, int s)
        {
            return new Kutu { Deger = d, Aciklama = a, Seviye = s };
        }

        /// <param name="rtt">-1: bilinmiyor</param>
        /// <param name="islemci">-1: bilinmiyor</param>
        public static Kutu[] Hesapla(string baglanti, long gelen, long gosterilen, double mbit, int rtt, long dalga,
            double cozmeMs, long atlanan, long hata, int islemci)
        {
            return new[]
            {
                K(baglanti, "bağlantı", 0),
                K(gelen + " / " + gosterilen, "gelen / gösterilen kare/sn", gelen >= 5 && gosterilen < gelen * 0.8 ? 1 : 0),
                K(mbit.ToString("0.0", Tr), "veri (Mbit/sn)", 0),
                K(rtt >= 0 ? rtt + " ms" : "–", "gidiş-dönüş", rtt > 250 ? 2 : rtt > 100 ? 1 : 0),
                K(dalga + " ms", "gecikme dalgası", dalga > 150 && gelen >= 8 ? 1 : 0),
                K(cozmeMs.ToString("0.0", Tr) + " ms", "çözme süresi (kare başına)", cozmeMs > 25 ? 1 : 0),
                K(atlanan + " / " + hata, "atlanan / hata", hata > 0 ? 2 : 0),
                K(islemci >= 0 ? "%" + islemci : "–", "işlemci (tüm çekirdekler)", islemci > 85 ? 2 : islemci > 60 ? 1 : 0),
            };
        }

        /// <summary>Tablet ekranı durgunken az kare gönderir; gecikme dalgası o an yanıltıcı olabilir.</summary>
        /// <summary>Gecikme dalgası için orta değer (ortalama tek gecikmiş kareyle şişiyordu). Boş dizide 0. Diziyi sıralar.</summary>
        public static long OrtaDeger(long[] d)
        {
            if (d == null || d.Length == 0) return 0;
            Array.Sort(d);
            int n = d.Length;
            return n % 2 == 1 ? d[n / 2] : (d[n / 2 - 1] + d[n / 2]) / 2;
        }

        public static bool DurgunEkran(long gelen, double mbit)
        {
            return gelen > 0 && gelen < 8 && mbit < 0.5;
        }
    }

    sealed class NvKare
    {
        public byte[] Veri;
        public int Adim, W, H, Matris;
        public bool Tam;
    }

    sealed class GoruntuPenceresi : Window
    {
        static readonly Color Zemin = Color.FromRgb(15, 23, 42);
        static readonly Color Kart = Color.FromRgb(30, 41, 59);
        static readonly Color Vurgu = Color.FromRgb(0, 229, 255);

        readonly TabletAdresi adres;
        readonly string adresMetni;
        readonly TabletBaglantisi baglanti;
        public int CikisKodu;
        bool bitiyor;

        // görüntü kanalı iş parçacığı
        H264Cozucu cozucu;
        int ayarW, ayarH;
        volatile bool anahtarBekle = true;
        readonly List<long> hataZamanlari = new List<long>();
        int cozucuKurulumHatasi;
        bool kaliteGonderildi;
        volatile bool cozucuSifirla;
        // Bekçi: kareler geliyor ama hiç çözülmüyorsa (sessiz çözücü hatası) Chrome'a dönülür.
        long bekciAlinan = -1, bekciCozulen = -1;
        int bekciSaniye;
        // Geliştirme: EKRANCAST_KAYDET=dosya ise ayar + ilk anahtar kareden 90 kare kaydedilir (sınama örneği).
        readonly string kayitYolu = Environment.GetEnvironmentVariable("EKRANCAST_KAYDET");
        System.IO.FileStream kayitAkisi;
        int kayitKare = -1;

        // kare aktarımı (çözücü → arayüz)
        readonly object kareKilidi = new object();
        NvKare hazir;
        readonly Stack<NvKare> bos = new Stack<NvKare>();
        int cizimBekliyor;

        // ölçüm
        long cozulen, gosterilen, atilan, atlanan, cozmeTik, cozmeSayi, hata;
        long sonCozulen, sonGosterilen, sonAlinan, sonBayt, sonCozmeTik, sonCozmeSayi;
        long enAzFark = long.MaxValue, enAzSifirlama;
        // Gecikme dalgası örnekleri (µs): görüntü kanalı ekler, saniyelik iş orta değerini alır.
        readonly List<long> dalgaOrnek = new List<long>();
        long sonKareTik;
        readonly Stopwatch saat = Stopwatch.StartNew();
        int olcumKayitSayaci;

        // arayüz
        readonly Image resim = new Image();
        WriteableBitmap bit;
        readonly TextBlock durumYazi = new TextBlock();
        readonly Border durumKutu = new Border();
        readonly Border olcumKutu = new Border();
        readonly TextBlock[] kartDeger = new TextBlock[8];
        readonly TextBlock kartNot = new TextBlock();
        readonly TextBlock kartBilgi = new TextBlock();
        readonly Process buSurec = Process.GetCurrentProcess();
        TimeSpan sonIslemciZamani;
        long sonIslemciTik;
        readonly Border serit = new Border();
        DateTime seritSon = DateTime.Now;
        string sonDurum = "Bağlanılıyor…";
        bool sonDurumHata;

        public GoruntuPenceresi(TabletAdresi adres, string adresMetni)
        {
            this.adres = adres;
            this.adresMetni = adresMetni;
            Title = "EkranCast Tahta – Görüntü";
            Background = Brushes.Black;
            WindowStyle = WindowStyle.None;
            ResizeMode = ResizeMode.NoResize;
            WindowState = WindowState.Maximized;
            try
            {
                using (System.Drawing.Icon ic = System.Drawing.Icon.ExtractAssociatedIcon(Process.GetCurrentProcess().MainModule.FileName))
                {
                    Icon = Imaging.CreateBitmapSourceFromHIcon(ic.Handle, Int32Rect.Empty, BitmapSizeOptions.FromEmptyOptions());
                }
            }
            catch
            {
            }

            var kok = new Grid();
            RenderOptions.SetBitmapScalingMode(resim, BitmapScalingMode.Linear);
            resim.Stretch = Stretch.Uniform;
            resim.HorizontalAlignment = HorizontalAlignment.Center;
            resim.VerticalAlignment = VerticalAlignment.Center;
            kok.Children.Add(resim);

            durumYazi.Foreground = Brushes.White;
            durumYazi.FontSize = 26;
            durumYazi.TextWrapping = TextWrapping.Wrap;
            durumYazi.TextAlignment = TextAlignment.Center;
            durumYazi.MaxWidth = 900;
            durumKutu.Child = durumYazi;
            durumKutu.Background = new SolidColorBrush(Color.FromArgb(230, Zemin.R, Zemin.G, Zemin.B));
            durumKutu.CornerRadius = new CornerRadius(16);
            durumKutu.Padding = new Thickness(40, 28, 40, 28);
            durumKutu.HorizontalAlignment = HorizontalAlignment.Center;
            durumKutu.VerticalAlignment = VerticalAlignment.Center;
            kok.Children.Add(durumKutu);

            // Ölçüm kartı: dokunmatik, büyük yazılı; üst şerit gizlense de açık kalır (tahtada klavye/F2 yok).
            var kart = new StackPanel();
            var ust = new DockPanel();
            ust.LastChildFill = true;
            ust.Margin = new Thickness(0, 0, 0, 12);
            var kapat = Dugme("✕", delegate { olcumKutu.Visibility = Visibility.Collapsed; }, false);
            kapat.FontSize = 22;
            DockPanel.SetDock(kapat, Dock.Right);
            ust.Children.Add(kapat);
            var baslik = new TextBlock();
            baslik.Text = "Ölçüm (her saniye)";
            baslik.Foreground = Brushes.White;
            baslik.FontSize = 24;
            baslik.FontWeight = FontWeights.Bold;
            baslik.VerticalAlignment = VerticalAlignment.Center;
            baslik.Margin = new Thickness(0, 0, 18, 0);
            DockPanel.SetDock(baslik, Dock.Left);
            ust.Children.Add(baslik);
            var bilgiler = new StackPanel();
            bilgiler.VerticalAlignment = VerticalAlignment.Center;
            kartBilgi.Foreground = new SolidColorBrush(Color.FromRgb(148, 163, 184));
            kartBilgi.FontSize = 16;
            kartNot.Foreground = new SolidColorBrush(Color.FromRgb(253, 230, 138));
            kartNot.FontSize = 17;
            bilgiler.Children.Add(kartBilgi);
            bilgiler.Children.Add(kartNot);
            ust.Children.Add(bilgiler);
            kart.Children.Add(ust);
            var izgara = new System.Windows.Controls.Primitives.UniformGrid();
            izgara.Columns = 4;
            OlcumKutulari.Kutu[] ilk = OlcumKutulari.Hesapla("", 0, 0, 0, -1, 0, 0, 0, 0, -1);
            for (int i = 0; i < ilk.Length; i++)
            {
                var kutu = new Border();
                kutu.Background = new SolidColorBrush(Kart);
                kutu.CornerRadius = new CornerRadius(14);
                kutu.Padding = new Thickness(18, 10, 18, 10);
                kutu.Margin = new Thickness(6);
                var ic = new StackPanel();
                kartDeger[i] = new TextBlock();
                kartDeger[i].Text = "–";
                kartDeger[i].Foreground = Brushes.White;
                kartDeger[i].FontSize = 34;
                kartDeger[i].FontWeight = FontWeights.Bold;
                var acik = new TextBlock();
                acik.Text = ilk[i].Aciklama;
                acik.Foreground = new SolidColorBrush(Color.FromRgb(148, 163, 184));
                acik.FontSize = 16;
                ic.Children.Add(kartDeger[i]);
                ic.Children.Add(acik);
                kutu.Child = ic;
                izgara.Children.Add(kutu);
            }
            kart.Children.Add(izgara);
            olcumKutu.Child = kart;
            olcumKutu.Background = new SolidColorBrush(Color.FromArgb(235, Zemin.R, Zemin.G, Zemin.B));
            olcumKutu.BorderBrush = new SolidColorBrush(Color.FromArgb(90, 148, 163, 184));
            olcumKutu.BorderThickness = new Thickness(1);
            olcumKutu.Padding = new Thickness(22, 16, 22, 16);
            olcumKutu.CornerRadius = new CornerRadius(20);
            olcumKutu.Margin = new Thickness(24);
            olcumKutu.MaxWidth = 1400;
            olcumKutu.HorizontalAlignment = HorizontalAlignment.Center;
            olcumKutu.VerticalAlignment = VerticalAlignment.Bottom;
            // Geliştirme: EKRANCAST_OLCUM=1 ise kart açık başlar (ekran görüntüsüyle denetim için).
            olcumKutu.Visibility = Environment.GetEnvironmentVariable("EKRANCAST_OLCUM") == "1" ? Visibility.Visible : Visibility.Collapsed;
            kok.Children.Add(olcumKutu);

            var dugmeler = new StackPanel();
            dugmeler.Orientation = Orientation.Horizontal;
            dugmeler.Children.Add(Dugme("Chrome'da aç", delegate { ChromedaAc(); }, false));
            dugmeler.Children.Add(Dugme("Ölçüm", delegate { OlcumDegistir(); }, false));
            dugmeler.Children.Add(Dugme("Küçült", delegate { WindowState = WindowState.Minimized; }, false));
            dugmeler.Children.Add(Dugme("Kapat", delegate { Bitir(Goruntuleyici.CikisNormal); }, true));
            serit.Child = dugmeler;
            serit.Background = new SolidColorBrush(Color.FromArgb(235, Zemin.R, Zemin.G, Zemin.B));
            serit.CornerRadius = new CornerRadius(0, 0, 14, 14);
            serit.Padding = new Thickness(10, 6, 10, 8);
            serit.HorizontalAlignment = HorizontalAlignment.Center;
            serit.VerticalAlignment = VerticalAlignment.Top;
            kok.Children.Add(serit);

            Content = kok;
            DurumGoster();

            baglanti = new TabletBaglantisi(adres);
            baglanti.Durum += delegate(string metin, bool h)
            {
                Dispatcher.BeginInvoke(new Action(delegate
                {
                    sonDurum = metin;
                    sonDurumHata = h;
                    DurumGoster();
                }));
            };
            baglanti.VideoAyari += VideoAyariGeldi;
            baglanti.Kopukluk += delegate
            {
                anahtarBekle = true;
                if (cozucu != null) cozucu.Temizle();
            };
            baglanti.Cerceve += CerceveGeldi;
            baglanti.Desteklenmiyor += delegate
            {
                Kayit.Yaz("Görüntüleyici: tablet /usbvideo kabul etmiyor (eski sürüm?)");
                Dispatcher.BeginInvoke(new Action(delegate { Bitir(Goruntuleyici.CikisDesteklenmiyor); }));
            };

            MouseMove += delegate { SeritGoster(); };
            PreviewMouseDown += delegate { SeritGoster(); };
            PreviewTouchDown += delegate { SeritGoster(); };
            KeyDown += delegate(object s, KeyEventArgs e)
            {
                if (e.Key == Key.Escape) Bitir(Goruntuleyici.CikisNormal);
                else if (e.Key == Key.F2) OlcumDegistir();
            };

            var zamanlayici = new DispatcherTimer(DispatcherPriority.Normal, Dispatcher);
            zamanlayici.Interval = TimeSpan.FromSeconds(1);
            zamanlayici.Tick += delegate { SaniyelikIs(); };
            zamanlayici.Start();

            Loaded += delegate
            {
                // Kablo takılınca arka plandaki simge açar: Windows odak vermeyebilir, öne getir.
                Activate();
                Topmost = true;
                Topmost = false;
                baglanti.Baslat();
            };
            Closed += delegate
            {
                baglanti.Dispose();
            };
        }

        Button Dugme(string yazi, RoutedEventHandler tik, bool vurgu)
        {
            var b = new Button();
            b.Content = yazi;
            b.FontSize = 18;
            b.Foreground = vurgu ? new SolidColorBrush(Color.FromRgb(0, 20, 26)) : Brushes.White;
            b.Background = new SolidColorBrush(vurgu ? Vurgu : Kart);
            b.Margin = new Thickness(5, 0, 5, 0);
            b.Padding = new Thickness(18, 9, 18, 9);
            b.Cursor = Cursors.Hand;
            b.Focusable = false;
            var sablon = new ControlTemplate(typeof(Button));
            var cerceve = new FrameworkElementFactory(typeof(Border));
            cerceve.SetValue(Border.CornerRadiusProperty, new CornerRadius(9));
            cerceve.SetBinding(Border.BackgroundProperty, new System.Windows.Data.Binding("Background")
            {
                RelativeSource = System.Windows.Data.RelativeSource.TemplatedParent
            });
            cerceve.SetBinding(Border.PaddingProperty, new System.Windows.Data.Binding("Padding")
            {
                RelativeSource = System.Windows.Data.RelativeSource.TemplatedParent
            });
            var icerik = new FrameworkElementFactory(typeof(ContentPresenter));
            icerik.SetValue(ContentPresenter.HorizontalAlignmentProperty, HorizontalAlignment.Center);
            icerik.SetValue(ContentPresenter.VerticalAlignmentProperty, VerticalAlignment.Center);
            cerceve.AppendChild(icerik);
            sablon.VisualTree = cerceve;
            b.Template = sablon;
            b.Click += tik;
            return b;
        }

        void SeritGoster()
        {
            seritSon = DateTime.Now;
            if (serit.Visibility != Visibility.Visible) serit.Visibility = Visibility.Visible;
            if (Cursor == Cursors.None) Cursor = null;
        }

        void DurumGoster()
        {
            durumYazi.Text = sonDurum;
            durumYazi.Foreground = sonDurumHata ? new SolidColorBrush(Color.FromRgb(252, 165, 165)) : Brushes.White;
        }

        void OlcumDegistir()
        {
            olcumKutu.Visibility = olcumKutu.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible;
        }

        public void Bitir(int kod)
        {
            if (bitiyor) return;
            bitiyor = true;
            CikisKodu = kod;
            try { baglanti.Dispose(); }
            catch { }
            Close();
        }

        /// <summary>Koltuğu boşaltıp aynı adresi Chrome'da açar (yedek yol).</summary>
        void ChromedaAc()
        {
            Kayit.Yaz("Görüntüleyici: kullanıcı Chrome'a geçti");
            try { baglanti.Dispose(); }
            catch { }
            Thread.Sleep(300);
            Tarayici.Ac(adresMetni);
            Bitir(Goruntuleyici.CikisNormal);
        }

        // ------------------------------------------------------------------ görüntü kanalı iş parçacığı

        void Kaydet(byte[] veri)
        {
            try
            {
                kayitAkisi.Write(new[] { (byte)(veri.Length >> 24), (byte)(veri.Length >> 16), (byte)(veri.Length >> 8), (byte)veri.Length }, 0, 4);
                kayitAkisi.Write(veri, 0, veri.Length);
            }
            catch
            {
            }
        }

        void VideoAyariGeldi(int w, int h, string codec)
        {
            if (!string.IsNullOrEmpty(kayitYolu) && kayitKare < 0 && kayitAkisi == null)
            {
                try
                {
                    kayitAkisi = System.IO.File.Create(kayitYolu);
                    Kaydet(System.Text.Encoding.UTF8.GetBytes("{\"type\":\"usb_video_config\",\"width\":" + w + ",\"height\":" + h + "}"));
                }
                catch
                {
                    kayitAkisi = null;
                }
            }
            Kayit.Yaz("Görüntüleyici: görüntü ayarı " + w + "x" + h + " " + codec);
            if (cozucu != null && w == ayarW && h == ayarH)
            {
                anahtarBekle = true;
                return;
            }
            ayarW = w;
            ayarH = h;
            CozucuBirak();
            anahtarBekle = true;
            if (adres.Usb && !kaliteGonderildi)
            {
                kaliteGonderildi = true; // bir kez (Chrome sayfasındaki usbQualitySent gibi); yoksa ayar-istek döngüsü olabilir
                // USB kablo geniş: en yüksek netlik (ölçek ve kalite %100) ve 30 kare/sn (Chrome sayfasıyla aynı istek).
                baglanti.Gonder("{\"type\":\"stream_config\",\"resolutionScale\":100,\"fps\":30,\"quality\":100}");
            }
        }

        void CozucuBirak()
        {
            if (cozucu == null) return;
            try { cozucu.Dispose(); }
            catch { }
            cozucu = null;
        }

        void CerceveGeldi(byte[] c, bool anahtar, long pts)
        {
            long simdiMikro = saat.ElapsedTicks * 1000000L / Stopwatch.Frequency;
            long fark = simdiMikro - pts;
            if (simdiMikro - Interlocked.Read(ref enAzSifirlama) > 10000000L)
            {
                Interlocked.Exchange(ref enAzSifirlama, simdiMikro);
                Interlocked.Exchange(ref enAzFark, fark);
            }
            if (fark < Interlocked.Read(ref enAzFark)) Interlocked.Exchange(ref enAzFark, fark);
            lock (dalgaOrnek)
            {
                if (dalgaOrnek.Count < 2000) dalgaOrnek.Add(fark - Interlocked.Read(ref enAzFark));
            }

            if (kayitAkisi != null)
            {
                if (kayitKare < 0 && anahtar) kayitKare = 0;
                if (kayitKare >= 0)
                {
                    Kaydet(c);
                    if (++kayitKare >= 90)
                    {
                        kayitAkisi.Dispose();
                        kayitAkisi = null;
                    }
                }
            }
            if (cozucuSifirla)
            {
                cozucuSifirla = false;
                CozucuBirak();
                anahtarBekle = true;
            }
            if (anahtarBekle && !anahtar)
            {
                Interlocked.Increment(ref atlanan);
                baglanti.AnahtarKareIste();
                return;
            }
            if (cozucu == null)
            {
                try
                {
                    cozucu = new H264Cozucu(ayarW, ayarH);
                    cozucu.Kare += KareGeldi;
                    Kayit.Yaz("Görüntüleyici: çözücü kuruldu: " + cozucu.Bilgi);
                    cozucuKurulumHatasi = 0;
                }
                catch (Exception e)
                {
                    Kayit.Yaz("Görüntüleyici: çözücü kurulamadı: " + e.Message);
                    if (++cozucuKurulumHatasi >= 3)
                        Dispatcher.BeginInvoke(new Action(delegate { Bitir(Goruntuleyici.CikisCozucuYok); }));
                    return;
                }
            }
            anahtarBekle = false;
            long bas = Stopwatch.GetTimestamp();
            try
            {
                cozucu.Coz(c, VideoCercevesi.Baslik, c.Length - VideoCercevesi.Baslik, pts);
            }
            catch (Exception e)
            {
                Interlocked.Increment(ref hata);
                Kayit.Yaz("Görüntüleyici: çözme hatası: " + e.Message);
                long simdi = Environment.TickCount;
                hataZamanlari.Add(simdi);
                hataZamanlari.RemoveAll(t => simdi - t > 10000);
                if (hataZamanlari.Count >= 3)
                {
                    hataZamanlari.Clear();
                    CozucuBirak(); // art arda hata: çözücüyü baştan kur
                }
                else
                {
                    cozucu.Temizle();
                }
                anahtarBekle = true;
                baglanti.AnahtarKareIste();
                return;
            }
            Interlocked.Add(ref cozmeTik, Stopwatch.GetTimestamp() - bas);
            Interlocked.Increment(ref cozmeSayi);
        }

        void KareGeldi(IntPtr p, int adim, int satir, int w, int h, int matris, bool tam)
        {
            int cw = (w + 1) & ~1;
            int uvSatir = (h + 1) / 2;
            int boy = cw * h + cw * uvSatir;
            NvKare k = null;
            lock (kareKilidi)
            {
                if (bos.Count > 0) k = bos.Pop();
            }
            if (k == null || k.Veri.Length < boy) k = new NvKare { Veri = new byte[boy] };
            k.Adim = cw;
            k.W = w;
            k.H = h;
            k.Matris = matris;
            k.Tam = tam;
            int kopya = Math.Min(cw, adim);
            if (adim == cw)
            {
                Marshal.Copy(p, k.Veri, 0, cw * h);
            }
            else
            {
                for (int r = 0; r < h; r++) Marshal.Copy(IntPtr.Add(p, r * adim), k.Veri, r * cw, kopya);
            }
            IntPtr uv = IntPtr.Add(p, adim * satir);
            if (adim == cw)
            {
                Marshal.Copy(uv, k.Veri, cw * h, cw * uvSatir);
            }
            else
            {
                for (int r = 0; r < uvSatir; r++) Marshal.Copy(IntPtr.Add(uv, r * adim), k.Veri, cw * h + r * cw, kopya);
            }
            lock (kareKilidi)
            {
                if (hazir != null)
                {
                    bos.Push(hazir);
                    atilan++; // ekran yetişmedi: eski kare gösterilmeden yenisi geldi (gecikme birikmez)
                }
                hazir = k;
                cozulen++;
            }
            // Her yeni kare için bir çizim (çizim kuyruktayken yenisi eklenmez; en son kare çizilir)
            if (Interlocked.Exchange(ref cizimBekliyor, 1) == 0)
                Dispatcher.BeginInvoke(DispatcherPriority.Render, new Action(delegate { Ciz(null, EventArgs.Empty); }));
        }

        // ------------------------------------------------------------------ arayüz

        unsafe void Ciz(object s, EventArgs e)
        {
            Interlocked.Exchange(ref cizimBekliyor, 0);
            NvKare k;
            lock (kareKilidi)
            {
                k = hazir;
                hazir = null;
            }
            if (k == null) return;
            try
            {
                if (bit == null || bit.PixelWidth != k.W || bit.PixelHeight != k.H)
                {
                    bit = new WriteableBitmap(k.W, k.H, 96, 96, PixelFormats.Bgr32, null);
                    resim.Source = bit;
                }
                bit.Lock();
                try
                {
                    fixed (byte* v = k.Veri)
                    {
                        Nv12.Bgraya(v, v + k.Adim * k.H, k.Adim, k.W, k.H, (byte*)bit.BackBuffer, bit.BackBufferStride, k.Matris, k.Tam, true);
                    }
                    bit.AddDirtyRect(new Int32Rect(0, 0, k.W, k.H));
                }
                finally
                {
                    bit.Unlock();
                }
                Interlocked.Increment(ref gosterilen);
                Interlocked.Exchange(ref sonKareTik, Environment.TickCount);
            }
            finally
            {
                lock (kareKilidi) bos.Push(k);
            }
        }

        /// <summary>Kareler geliyor ama çözülmüyorsa: hiç çözülmediyse 8 sn sonra Chrome'a dön; önceden çözüldüyse çözücüyü yeniden kur.</summary>
        void Bekci(long alinan, long cozulenToplam)
        {
            bool geliyor = bekciAlinan >= 0 && alinan > bekciAlinan;
            bool cozuluyor = bekciCozulen >= 0 && cozulenToplam > bekciCozulen;
            bekciAlinan = alinan;
            bekciCozulen = cozulenToplam;
            if (!geliyor || cozuluyor)
            {
                bekciSaniye = 0;
                return;
            }
            bekciSaniye++;
            if (cozulenToplam == 0 && bekciSaniye >= 8)
            {
                Kayit.Yaz("Görüntüleyici: kareler geliyor ama çözülemiyor (" + alinan + " kare); Chrome'a dönülüyor");
                Bitir(Goruntuleyici.CikisCozucuYok);
            }
            else if (cozulenToplam > 0 && bekciSaniye == 4)
            {
                Kayit.Yaz("Görüntüleyici: çözücü takıldı; yeniden kuruluyor");
                cozucuSifirla = true;
                baglanti.AnahtarKareIste();
            }
            else if (bekciSaniye >= 12)
            {
                bekciSaniye = 0;
            }
        }

        void SaniyelikIs()
        {
            // Görüntü yokken durum kutusu
            bool goruntuVar = Environment.TickCount - Interlocked.Read(ref sonKareTik) < 2500 && Interlocked.Read(ref gosterilen) > 0;
            if (baglanti.Reddedildi)
            {
                // Tablet yayından çıkardı / izin vermedi: son kare ekranda donup kalmasın, şerit görünsün.
                goruntuVar = false;
                if (resim.Visibility == Visibility.Visible) resim.Visibility = Visibility.Hidden;
                serit.Visibility = Visibility.Visible;
                Cursor = null;
            }
            if (!goruntuVar)
            {
                string yayin = baglanti.YayinDurumu;
                if (!baglanti.HicBaglanmadi && sonDurum.StartsWith("Bağlandı") && yayin.Length > 0 && yayin != "LIVE")
                {
                    durumYazi.Text = yayin == "PAUSED" ? "Yayın tablette duraklatıldı." : "Tablette yayın kapalı. Tablette yayını başlatın.";
                    durumYazi.Foreground = Brushes.White;
                }
                else
                {
                    DurumGoster();
                }
            }
            durumKutu.Visibility = goruntuVar ? Visibility.Collapsed : Visibility.Visible;

            // Üst şerit 3 sn hareketsizlikte gizlenir (görüntü varken)
            if (goruntuVar && serit.Visibility == Visibility.Visible && !serit.IsMouseOver && (DateTime.Now - seritSon).TotalSeconds > 3)
            {
                serit.Visibility = Visibility.Collapsed;
                Cursor = Cursors.None;
            }

            // Ölçüm
            long cz, gs, at, al, by, ct, cs, atl, ht;
            long[] dalgaDizi;
            lock (kareKilidi)
            {
                cz = cozulen;
                at = atilan;
            }
            gs = Interlocked.Read(ref gosterilen);
            al = Interlocked.Read(ref baglanti.AlinanKare);
            by = Interlocked.Read(ref baglanti.AlinanBayt);
            ct = Interlocked.Read(ref cozmeTik);
            cs = Interlocked.Read(ref cozmeSayi);
            lock (dalgaOrnek)
            {
                dalgaDizi = dalgaOrnek.ToArray();
                dalgaOrnek.Clear();
            }
            atl = Interlocked.Read(ref atlanan);
            ht = Interlocked.Read(ref hata);
            long dCs = cs - sonCozmeSayi;
            double cozmeMs = dCs > 0 ? (ct - sonCozmeTik) * 1000.0 / Stopwatch.Frequency / dCs : 0;
            // İşlemci: bu süreç (tüm iş parçacıkları), tüm çekirdeklerin yüzdesi
            int islemci = -1;
            try
            {
                buSurec.Refresh();
                TimeSpan z = buSurec.TotalProcessorTime;
                long t = saat.ElapsedTicks;
                if (sonIslemciTik > 0 && t > sonIslemciTik)
                {
                    double gecen = (t - sonIslemciTik) / (double)Stopwatch.Frequency;
                    islemci = (int)Math.Round((z - sonIslemciZamani).TotalSeconds / gecen / Environment.ProcessorCount * 100);
                    islemci = Math.Max(0, Math.Min(100, islemci));
                }
                sonIslemciZamani = z;
                sonIslemciTik = t;
            }
            catch
            {
            }
            long gelen = al - sonAlinan, gosterilenSn = gs - sonGosterilen;
            double mbit = (by - sonBayt) * 8 / 1e6;
            long dalga = OlcumKutulari.OrtaDeger(dalgaDizi) / 1000;
            string baglantiAdi = adres.Usb ? "USB kablo" : "Wi-Fi " + adres.Host;
            string satir = string.Format(
                "alınan {0}/sn  çözülen {1}/sn  gösterilen {2}/sn\n" +
                "veri {3:0.0} Mbit/sn  çözme {4:0.0} ms  birikme {5} ms  gidiş-dönüş {6} ms\n" +
                "ekran yetişmedi (atılan) {7}  anahtar bekleme {8}  hata {9}\n" +
                "{10}  {11}  işlemci {12}",
                gelen, cz - sonCozulen, gosterilenSn,
                mbit, cozmeMs, dalga, baglanti.GidisDonusMs,
                at, atl, ht,
                baglantiAdi,
                bit != null ? bit.PixelWidth + "x" + bit.PixelHeight : "-",
                islemci >= 0 ? "%" + islemci : "-");
            if (olcumKutu.Visibility == Visibility.Visible)
            {
                OlcumKutulari.Kutu[] kutular = OlcumKutulari.Hesapla(baglantiAdi, gelen, gosterilenSn, mbit,
                    baglanti.GidisDonusMs, dalga, cozmeMs, at + atl, ht, islemci);
                for (int i = 0; i < kutular.Length && i < kartDeger.Length; i++)
                {
                    kartDeger[i].Text = kutular[i].Deger;
                    kartDeger[i].Foreground = kutular[i].Seviye == 2 ? new SolidColorBrush(Color.FromRgb(252, 165, 165))
                        : kutular[i].Seviye == 1 ? new SolidColorBrush(Color.FromRgb(253, 230, 138)) : Brushes.White;
                }
                kartBilgi.Text = "Windows H.264 çözücü · ekran kartıyla çizim · " +
                                 (bit != null ? bit.PixelWidth + "×" + bit.PixelHeight : "görüntü yok");
                kartNot.Text = OlcumKutulari.DurgunEkran(gelen, mbit) ? "Ekran durgun: tablet az kare gönderir, bu normaldir." : "";
            }
            if (++olcumKayitSayaci >= 15 && goruntuVar)
            {
                olcumKayitSayaci = 0;
                Kayit.Yaz("Görüntüleyici ölçüm: " + satir.Replace("\n", " | "));
            }
            Bekci(al, cz);
            sonCozulen = cz;
            sonGosterilen = gs;
            sonAlinan = al;
            sonBayt = by;
            sonCozmeTik = ct;
            sonCozmeSayi = cs;
        }
    }
}
