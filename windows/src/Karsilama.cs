using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;
using System.Threading;
using System.Windows.Forms;

namespace EkranCastUsb
{
    /// <summary>
    /// Tam ekran karşılama penceresi (EkranCast Tahta): hatırlanan tabletler (BAĞLAN), yeni tablet için karekod,
    /// USB durumu, ayarlar ve sorun giderme. Koyu tema; ölçüler ekran yüksekliğine oranlı (1080p'de 1:1).
    /// Eşleşme/arama mantığı Kablosuz sınıfında; bu pencere yalnızca onun Durum() çıktısını gösterir.
    /// </summary>
    class Karsilama : Form
    {
        [DllImport("user32.dll", CharSet = CharSet.Unicode)]
        static extern IntPtr SendMessage(IntPtr hWnd, int msg, IntPtr wParam, string lParam);

        public static readonly Color Zemin = Color.FromArgb(15, 23, 42);
        public static readonly Color Kart = Color.FromArgb(30, 41, 59);
        public static readonly Color KartIc = Color.FromArgb(15, 23, 42);
        public static readonly Color Cizgi = Color.FromArgb(51, 65, 85);
        public static readonly Color Yazi = Color.FromArgb(229, 237, 247);
        public static readonly Color Soluk = Color.FromArgb(148, 163, 184);
        public static readonly Color Vurgu = Color.FromArgb(0, 229, 255);
        public static readonly Color VurguYazi = Color.FromArgb(0, 20, 26);
        public static readonly Color Ikincil = Color.FromArgb(30, 42, 64);
        public static readonly Color Yesil = Color.FromArgb(34, 197, 94);
        public static readonly Color Kirmizi = Color.FromArgb(252, 165, 165);
        static readonly Regex Ipv4 = new Regex(@"^(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])(\.(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])){3}$");

        sealed class Alan
        {
            public Rectangle R;
            public string Kimlik;
        }

        readonly Kablosuz kablosuz;
        readonly Func<Durum> usbDurumu;
        readonly Func<string> usbAciklamasi;
        readonly System.Windows.Forms.Timer zamanlayici = new System.Windows.Forms.Timer();
        readonly List<Alan> alanlar = new List<Alan>();
        readonly TextBox ipKutusu = new TextBox();
        readonly Image logo;

        float o = 1f;
        Font fBaslik, fH2, fMetin, fKucuk, fTabletAd, fKod, fDugme;
        Dictionary<string, object> son;
        volatile bool yoklaniyor;
        string basili;
        bool[,] qr;
        string qrMetin;
        string bekleyen;
        string mesaj = "";
        object sonSunucuMesaji;
        DateTime sonKodIstegi = DateTime.MinValue;
        DateTime tamamZamani = DateTime.MinValue;
        string acilanAdres;
        bool usbOnce;
        bool ilkVeri = true;

        public Karsilama(Kablosuz kablosuz, Func<Durum> usbDurumu, Func<string> usbAciklamasi)
        {
            this.kablosuz = kablosuz;
            this.usbDurumu = usbDurumu;
            this.usbAciklamasi = usbAciklamasi;
            Text = "EkranCast Tahta";
            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }
            FormBorderStyle = FormBorderStyle.None;
            StartPosition = FormStartPosition.Manual;
            Bounds = Screen.PrimaryScreen.Bounds;
            WindowState = FormWindowState.Maximized;
            BackColor = Zemin;
            ForeColor = Yazi;
            KeyPreview = true;
            SetStyle(ControlStyles.OptimizedDoubleBuffer | ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint |
                     ControlStyles.ResizeRedraw, true);
            try
            {
                using (Stream s = Assembly.GetExecutingAssembly().GetManifestResourceStream("ekrancast.png"))
                {
                    if (s != null) logo = new Bitmap(Image.FromStream(s));
                }
            }
            catch
            {
            }

            ipKutusu.BorderStyle = BorderStyle.None;
            ipKutusu.BackColor = KartIc;
            ipKutusu.ForeColor = Yazi;
            ipKutusu.GotFocus += delegate { Invalidate(); };
            ipKutusu.LostFocus += delegate { Invalidate(); };
            ipKutusu.KeyDown += delegate(object s, KeyEventArgs e)
            {
                if (e.KeyCode == Keys.Enter)
                {
                    e.SuppressKeyPress = true;
                    Adresle();
                }
            };
            Controls.Add(ipKutusu);

            zamanlayici.Interval = 1000;
            zamanlayici.Tick += delegate { Yokla(); };
            zamanlayici.Start();
            Shown += delegate { Yokla(); };
        }

        int P(double x)
        {
            return Math.Max(1, (int)Math.Round(x * o));
        }

        bool Gorunur
        {
            get { return Visible && WindowState != FormWindowState.Minimized; }
        }

        /// <summary>Simgeden ya da kısayoldan: pencereyi öne getirir.</summary>
        public void OneGetir()
        {
            if (!Visible) Show();
            if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Maximized;
            Activate();
            BringToFront();
            sonKodIstegi = DateTime.MinValue;
            Yokla();
        }

        void Kucult()
        {
            WindowState = FormWindowState.Minimized;
        }

        void Sonra(int ms, Action is_)
        {
            var t = new System.Windows.Forms.Timer();
            t.Interval = ms;
            t.Tick += delegate
            {
                t.Stop();
                t.Dispose();
                if (!IsDisposed) is_();
            };
            t.Start();
        }

        // ------------------------------------------------------------------ veri

        void Yokla()
        {
            if (!Gorunur || yoklaniyor || IsDisposed) return;
            yoklaniyor = true;
            ThreadPool.QueueUserWorkItem(delegate
            {
                Dictionary<string, object> d = null;
                try
                {
                    d = kablosuz.Durum();
                }
                catch (Exception e)
                {
                    Kayit.Yaz("Karşılama durumu alınamadı: " + e.Message);
                }
                try
                {
                    BeginInvoke((MethodInvoker)delegate
                    {
                        yoklaniyor = false;
                        if (d != null) Isle(d);
                    });
                }
                catch
                {
                    yoklaniyor = false;
                }
            });
        }

        static string Metin(Dictionary<string, object> d, string ad)
        {
            object v;
            return d != null && d.TryGetValue(ad, out v) ? v as string : null;
        }

        static Dictionary<string, object> Eslesme(Dictionary<string, object> d)
        {
            object v;
            return d != null && d.TryGetValue("eslesme", out v) ? v as Dictionary<string, object> : null;
        }

        void Isle(Dictionary<string, object> d)
        {
            son = d;
            bool usb = d.ContainsKey("usb") && d["usb"] is bool && (bool)d["usb"];
            // Kablo yeni takıldı: görüntüyü USB izleyicisi açar; pencere önde kalmasın.
            if (!ilkVeri && usb && !usbOnce && Gorunur) Sonra(1500, Kucult);
            usbOnce = usb;
            ilkVeri = false;

            Dictionary<string, object> e = Eslesme(d);
            string qrYeni = Metin(e, "qr");
            if (qrYeni != qrMetin)
            {
                qrMetin = qrYeni;
                try
                {
                    qr = qrYeni != null ? Karekod.Uret(qrYeni) : null;
                }
                catch (Exception h)
                {
                    qr = null;
                    Kayit.Yaz("Karekod çizilemedi: " + h.Message);
                }
            }
            if (e != null && Metin(e, "durum") == "tamam")
            {
                string adres = Metin(e, "adres");
                if (adres != null && adres != acilanAdres)
                {
                    acilanAdres = adres;
                    tamamZamani = DateTime.UtcNow;
                    Goruntu(adres);
                }
            }
            object sm = d.ContainsKey("adresMesaji") ? d["adresMesaji"] : null;
            if (sm != null && !Equals(sm, sonSunucuMesaji)) mesaj = sm as string ?? "";
            sonSunucuMesaji = sm;

            if (KodYenilensinMi(e))
            {
                sonKodIstegi = DateTime.UtcNow;
                tamamZamani = DateTime.MinValue;
                ThreadPool.QueueUserWorkItem(delegate { kablosuz.EslesmeBaslat(); });
            }
            Invalidate();
        }

        /// <summary>Pencere öndeyken karekod hep geçerli kalsın: yoksa, süresi dolduysa ya da eşleşme bitip 10 sn geçtiyse.</summary>
        bool KodYenilensinMi(Dictionary<string, object> e)
        {
            if (!Gorunur || (DateTime.UtcNow - sonKodIstegi).TotalSeconds < 5) return false;
            if (e == null) return true;
            object k = e.ContainsKey("kalanSn") ? e["kalanSn"] : null;
            if (!(k is int) || (int)k <= 0) return true;
            return Metin(e, "durum") == "tamam" && tamamZamani != DateTime.MinValue &&
                   (DateTime.UtcNow - tamamZamani).TotalSeconds > 10;
        }

        // ------------------------------------------------------------------ eylemler

        void Goruntu(string adres)
        {
            Acici.Goruntule(adres);
            Sonra(1200, Kucult);
        }

        /// <summary>Yedek yol: görüntüyü Chrome'da aç.</summary>
        void GoruntuChrome(string adres)
        {
            Acici.ChromedaAc(adres);
            Sonra(1200, Kucult);
        }

        void Tikla(string kimlik)
        {
            if (kimlik == "kucult") Kucult();
            else if (kimlik == "kapat") Close();
            else if (kimlik == "usbac") Goruntu(Sabitler.SayfaAdresi);
            else if (kimlik == "usbchrome") GoruntuChrome(Sabitler.SayfaAdresi);
            else if (kimlik == "yenikod")
            {
                sonKodIstegi = DateTime.UtcNow;
                tamamZamani = DateTime.MinValue;
                ThreadPool.QueueUserWorkItem(delegate { kablosuz.EslesmeBaslat(); Thread.Sleep(150); });
                Sonra(300, Yokla);
            }
            else if (kimlik == "adresle") Adresle();
            else if (kimlik == "ayarlar") Ayarlar();
            else if (kimlik == "sorun") SorunGiderme();
            else if (kimlik.StartsWith("baglan:")) Baglan(kimlik.Substring(7), false);
            else if (kimlik.StartsWith("chrome:")) Baglan(kimlik.Substring(7), true);
            Invalidate();
        }

        void Baglan(string k, bool chrome)
        {
            if (bekleyen != null) return;
            bekleyen = k;
            mesaj = "Tablete bağlanılıyor…";
            ThreadPool.QueueUserWorkItem(delegate
            {
                Dictionary<string, object> n = null;
                try
                {
                    n = kablosuz.Baglan(k);
                }
                catch (Exception e)
                {
                    Kayit.Yaz("Bağlanılamadı: " + e.Message);
                }
                try
                {
                    BeginInvoke((MethodInvoker)delegate
                    {
                        bekleyen = null;
                        if (n != null && n.ContainsKey("tamam") && Equals(n["tamam"], true) && Metin(n, "adres") != null)
                        {
                            mesaj = "";
                            if (chrome) GoruntuChrome(Metin(n, "adres"));
                            else Goruntu(Metin(n, "adres"));
                        }
                        else
                        {
                            mesaj = Metin(n, "hata") ?? "Tablete ulaşılamadı.";
                        }
                        Invalidate();
                    });
                }
                catch
                {
                }
            });
        }

        void Adresle()
        {
            string ip = Regex.Replace(ipKutusu.Text ?? "", @"\s", "");
            if (!Ipv4.IsMatch(ip))
            {
                mesaj = "Adres 192.168.1.20 biçiminde olmalı (tablette EkranCast ana sayfasında yazar).";
                Invalidate();
                return;
            }
            mesaj = ip + " deneniyor…";
            kablosuz.AdresleBaglan(ip);
            Invalidate();
        }

        protected override void OnKeyDown(KeyEventArgs e)
        {
            if (e.KeyCode == Keys.Escape) Kucult();
            base.OnKeyDown(e);
        }

        protected override void OnResize(EventArgs e)
        {
            base.OnResize(e);
            if (WindowState == FormWindowState.Minimized)
            {
                // Simgeye küçültülünce karekod kapanır (ağ taraması azalır); geri gelince yenisi alınır.
                kablosuz.EslesmeIptal();
                qr = null;
                qrMetin = null;
                sonKodIstegi = DateTime.MinValue;
                return;
            }
            Yerlesim();
            Yokla();
        }

        protected override void OnFormClosed(FormClosedEventArgs e)
        {
            zamanlayici.Stop();
            kablosuz.EslesmeIptal();
            base.OnFormClosed(e);
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing)
            {
                zamanlayici.Dispose();
                if (logo != null) logo.Dispose();
                foreach (Font f in new[] { fBaslik, fH2, fMetin, fKucuk, fTabletAd, fKod, fDugme }) if (f != null) f.Dispose();
            }
            base.Dispose(disposing);
        }

        // ------------------------------------------------------------------ yerleşim ve çizim

        Font YeniFont(double px, FontStyle stil)
        {
            return new Font("Segoe UI", (float)Math.Max(8, px * o), stil, GraphicsUnit.Pixel);
        }

        Rectangle ipAlani, adresleDugmesi;

        void Yerlesim()
        {
            if (ClientSize.Height < 100) return;
            o = Math.Max(0.6f, Math.Min(2.6f, ClientSize.Height / 1080f));
            foreach (Font f in new[] { fBaslik, fH2, fMetin, fKucuk, fTabletAd, fKod, fDugme }) if (f != null) f.Dispose();
            fBaslik = YeniFont(34, FontStyle.Bold);
            fH2 = YeniFont(27, FontStyle.Bold);
            fMetin = YeniFont(21, FontStyle.Regular);
            fKucuk = YeniFont(18, FontStyle.Regular);
            fTabletAd = YeniFont(23, FontStyle.Bold);
            fKod = YeniFont(52, FontStyle.Bold);
            fDugme = YeniFont(21, FontStyle.Bold);
            ipKutusu.Font = fMetin;
            try { SendMessage(ipKutusu.Handle, 0x1501, (IntPtr)1, "Tablet adresi (ör. 192.168.1.20)"); } catch { }
            Invalidate();
        }

        static GraphicsPath Yuvarlak(Rectangle r, int y)
        {
            var p = new GraphicsPath();
            int d = Math.Max(2, Math.Min(y * 2, Math.Min(r.Width, r.Height)));
            p.AddArc(r.X, r.Y, d, d, 180, 90);
            p.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            p.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            p.CloseFigure();
            return p;
        }

        static void Kutu(Graphics g, Rectangle r, int yaricap, Color dolgu, Color kenar)
        {
            using (GraphicsPath p = Yuvarlak(r, yaricap))
            {
                using (var b = new SolidBrush(dolgu)) g.FillPath(b, p);
                if (kenar != Color.Empty)
                {
                    using (var k = new Pen(kenar, 1)) g.DrawPath(k, p);
                }
            }
        }

        static void Yaz(Graphics g, string metin, Font f, Color renk, Rectangle r, TextFormatFlags ek)
        {
            TextRenderer.DrawText(g, metin ?? "", f, r, renk,
                TextFormatFlags.NoPrefix | TextFormatFlags.WordBreak | TextFormatFlags.NoPadding | ek);
        }

        static int Yukseklik(Graphics g, string metin, Font f, int genislik)
        {
            return TextRenderer.MeasureText(g, metin ?? "", f, new Size(genislik, int.MaxValue),
                TextFormatFlags.NoPrefix | TextFormatFlags.WordBreak | TextFormatFlags.NoPadding).Height;
        }

        int DugmeGenisligi(Graphics g, string metin)
        {
            return TextRenderer.MeasureText(g, metin, fDugme, new Size(int.MaxValue, int.MaxValue),
                TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding).Width + P(52);
        }

        void Dugme(Graphics g, Rectangle r, string metin, bool ikincil, string kimlik, bool etkin)
        {
            bool bas = etkin && basili == kimlik;
            Color dolgu = ikincil ? (bas ? Color.FromArgb(39, 53, 79) : Ikincil) : (etkin ? (bas ? Color.FromArgb(95, 240, 255) : Vurgu) : Color.FromArgb(21, 94, 107));
            Kutu(g, r, P(14), dolgu, ikincil ? Cizgi : Color.Empty);
            TextRenderer.DrawText(g, metin, fDugme, r, ikincil ? Yazi : VurguYazi,
                TextFormatFlags.NoPrefix | TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine);
            if (etkin)
            {
                var a = new Alan();
                a.R = r;
                a.Kimlik = kimlik;
                alanlar.Add(a);
            }
        }

        void Nokta(Graphics g, int cx, int cy, int r, Color renk)
        {
            using (var b = new SolidBrush(renk)) g.FillEllipse(b, cx - r, cy - r, r * 2, r * 2);
        }

        protected override void OnPaint(PaintEventArgs pe)
        {
            if (fBaslik == null) Yerlesim();
            if (fBaslik == null) return;
            Graphics g = pe.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.Clear(Zemin);
            alanlar.Clear();
            int W = ClientSize.Width, H = ClientSize.Height, pad = P(28);
            int btnH = P(60);

            // Üst şerit
            int ustY = pad, ustH = P(64);
            int x = pad;
            if (logo != null)
            {
                g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                g.DrawImage(logo, x, ustY + (ustH - P(56)) / 2, P(56), P(56));
                x += P(72);
            }
            TextRenderer.DrawText(g, "EkranCast Tahta", fBaslik, new Rectangle(x, ustY, P(600), ustH), Yazi,
                TextFormatFlags.NoPrefix | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine);
            int sag = W - pad;
            int kw = DugmeGenisligi(g, "Kapat");
            Dugme(g, new Rectangle(sag - kw, ustY + (ustH - btnH) / 2, kw, btnH), "Kapat", true, "kapat", true);
            sag -= kw + P(14);
            int kuw = DugmeGenisligi(g, "Küçült");
            Dugme(g, new Rectangle(sag - kuw, ustY + (ustH - btnH) / 2, kuw, btnH), "Küçült", true, "kucult", true);
            sag -= kuw + P(14);
            Durum ud = usbDurumu();
            string ua = usbAciklamasi() ?? "";
            if (ua.Length > 70) ua = ua.Substring(0, 69) + "…";
            int uaw = TextRenderer.MeasureText(g, ua, fMetin, new Size(int.MaxValue, int.MaxValue), TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding).Width;
            int hapW = uaw + P(18 + 16 + 12 + 18), hapH = P(52);
            var hap = new Rectangle(sag - hapW, ustY + (ustH - hapH) / 2, hapW, hapH);
            Kutu(g, hap, hapH / 2, Kart, Cizgi);
            Nokta(g, hap.X + P(18) + P(8), hap.Y + hapH / 2, P(8), Tepsi.DurumRengi(ud));
            TextRenderer.DrawText(g, ua, fMetin, new Rectangle(hap.X + P(18 + 16 + 12), hap.Y, uaw + P(4), hapH), Yazi,
                TextFormatFlags.NoPrefix | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine | TextFormatFlags.NoPadding);

            int y = ustY + ustH + P(20);

            // USB şeridi
            bool usb = son != null && son.ContainsKey("usb") && Equals(son["usb"], true);
            if (usb)
            {
                var serit = new Rectangle(pad, y, W - 2 * pad, P(88));
                Kutu(g, serit, P(18), Color.FromArgb(15, 42, 29), Color.FromArgb(22, 101, 52));
                int gw = DugmeGenisligi(g, "GÖRÜNTÜYÜ AÇ");
                Dugme(g, new Rectangle(serit.Right - P(20) - gw, serit.Y + (serit.Height - btnH) / 2, gw, btnH), "GÖRÜNTÜYÜ AÇ", false, "usbac", true);
                int cw = DugmeGenisligi(g, "Chrome'da aç");
                Dugme(g, new Rectangle(serit.Right - P(32) - gw - cw, serit.Y + (serit.Height - btnH) / 2, cw, btnH), "Chrome'da aç", true, "usbchrome", true);
                gw += cw + P(12);
                TextRenderer.DrawText(g, "Tablet kabloyla bağlı. Görüntü kablodan gelir; Wi-Fi gerekmez.", fMetin,
                    new Rectangle(serit.X + P(24), serit.Y, serit.Width - gw - P(60), serit.Height), Yazi,
                    TextFormatFlags.NoPrefix | TextFormatFlags.VerticalCenter | TextFormatFlags.WordBreak);
                y = serit.Bottom + P(20);
            }

            // Alt şerit
            int altY = H - pad - btnH;
            int ax = pad;
            int aw = DugmeGenisligi(g, "Ayarlar");
            Dugme(g, new Rectangle(ax, altY, aw, btnH), "Ayarlar", true, "ayarlar", true);
            ax += aw + P(14);
            int sw = DugmeGenisligi(g, "Sorun giderme");
            Dugme(g, new Rectangle(ax, altY, sw, btnH), "Sorun giderme", true, "sorun", true);
            TextRenderer.DrawText(g, "Sürüm " + Surum.Metin, fKucuk, new Rectangle(W - pad - P(400), altY, P(400), btnH), Soluk,
                TextFormatFlags.NoPrefix | TextFormatFlags.Right | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine);

            // Kartlar
            int govdeAlt = altY - P(20);
            int kartW = (W - 2 * pad - P(24)) / 2;
            var sol = new Rectangle(pad, y, kartW, govdeAlt - y);
            var sagK = new Rectangle(pad + kartW + P(24), y, kartW, govdeAlt - y);
            SolKart(g, sol);
            SagKart(g, sagK);
        }

        void SolKart(Graphics g, Rectangle k)
        {
            Kutu(g, k, P(22), Kart, Cizgi);
            int ic = P(26);
            int x = k.X + ic, w = k.Width - 2 * ic, y = k.Y + ic;
            TextRenderer.DrawText(g, "Hatırlanan tabletler", fH2, new Point(x, y), Yazi, TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding);
            y += fH2.Height + P(16);
            string not = "Daha önce bağlanan tablet aynı ağda görününce BAĞLAN düğmesi çıkar. Hatırlanan tableti silmek için " +
                         "tablette: Bağlı tahtalar → Bu tahtada hatırlanan tabletler → Sil.";
            int notH = Yukseklik(g, not, fKucuk, w);
            int notY = k.Bottom - ic - notH;
            Yaz(g, not, fKucuk, Soluk, new Rectangle(x, notY, w, notH), TextFormatFlags.Default);

            var liste = new List<Dictionary<string, object>>();
            object lo;
            if (son != null && son.TryGetValue("tabletler", out lo) && lo is List<object>)
            {
                foreach (object t in (List<object>)lo)
                {
                    var d = t as Dictionary<string, object>;
                    if (d != null) liste.Add(d);
                }
            }
            // Çevrimiçi olanlar önce
            liste.Sort((a, b) => (Equals(b["cevrimici"], true) ? 1 : 0) - (Equals(a["cevrimici"], true) ? 1 : 0));
            if (liste.Count == 0)
            {
                Yaz(g, son == null ? "Yükleniyor…" : "Henüz bağlanan tablet yok. Sağdaki karekodla ilk bağlantıyı yapın.",
                    fMetin, Soluk, new Rectangle(x, y, w, notY - y), TextFormatFlags.Default);
                return;
            }
            int satirH = P(100), bosluk = P(12);
            int sigan = Math.Max(1, (notY - P(16) - y + bosluk) / (satirH + bosluk));
            for (int i = 0; i < liste.Count && i < sigan; i++)
            {
                Dictionary<string, object> t = liste[i];
                bool acik = Equals(t["cevrimici"], true);
                string kisa = Metin(t, "k") ?? "";
                string ad = Metin(t, "ad");
                if (string.IsNullOrEmpty(ad)) ad = "EkranCast Tableti";
                bool sonSatir = i == sigan - 1 && liste.Count > sigan;
                var r = new Rectangle(x, y, w, satirH);
                Kutu(g, r, P(16), KartIc, Cizgi);
                Nokta(g, r.X + P(26), r.Y + satirH / 2, P(8), acik ? Yesil : Color.FromArgb(71, 85, 105));
                int bw = 0;
                if (acik)
                {
                    bool bek = bekleyen == kisa;
                    string bm = bek ? "Bağlanıyor…" : "BAĞLAN";
                    bw = DugmeGenisligi(g, "Bağlanıyor…");
                    Dugme(g, new Rectangle(r.Right - P(18) - bw, r.Y + (satirH - P(60)) / 2, bw, P(60)), bm, false, "baglan:" + kisa, !bek && bekleyen == null);
                    // Yedek yol: aynı tableti Chrome'da aç
                    int cbw = DugmeGenisligi(g, "Chrome'da");
                    Dugme(g, new Rectangle(r.Right - P(30) - bw - cbw, r.Y + (satirH - P(60)) / 2, cbw, P(60)), "Chrome'da", true, "chrome:" + kisa, !bek && bekleyen == null);
                    bw += cbw + P(12);
                }
                int tx = r.X + P(50), tw = r.Width - P(50) - bw - P(36);
                string alt = acik ? "Hazır · " + (Metin(t, "ip") ?? "") : "Çevrimdışı (tablette EkranCast kapalı ya da başka ağda)";
                if (sonSatir) alt += "   (+" + (liste.Count - sigan) + " tablet daha)";
                TextRenderer.DrawText(g, ad, fTabletAd, new Rectangle(tx, r.Y + P(18), tw, fTabletAd.Height + P(4)), Yazi,
                    TextFormatFlags.NoPrefix | TextFormatFlags.SingleLine | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPadding);
                TextRenderer.DrawText(g, alt, fKucuk, new Rectangle(tx, r.Y + P(18) + fTabletAd.Height + P(6), tw, fKucuk.Height + P(4)), Soluk,
                    TextFormatFlags.NoPrefix | TextFormatFlags.SingleLine | TextFormatFlags.EndEllipsis | TextFormatFlags.NoPadding);
                y += satirH + bosluk;
            }
        }

        void SagKart(Graphics g, Rectangle k)
        {
            Kutu(g, k, P(22), Kart, Cizgi);
            int ic = P(26);
            int x = k.X + ic, w = k.Width - 2 * ic, y = k.Y + ic;
            TextRenderer.DrawText(g, "Yeni tablet bağla", fH2, new Point(x, y), Yazi, TextFormatFlags.NoPrefix | TextFormatFlags.NoPadding);
            y += fH2.Height + P(10);
            string alt = "Tablette EkranCast'te Tahtaya bağlan'a dokunup bu karekodu okutun.";
            int altH = Yukseklik(g, alt, fKucuk, w);
            Yaz(g, alt, fKucuk, Soluk, new Rectangle(x, y, w, altH), TextFormatFlags.Default);
            y += altH + P(16);

            // Alt kısım: adres kutusu ve mesaj
            int mesajH = Math.Max(fKucuk.Height, Yukseklik(g, mesaj, fKucuk, w));
            int mesajY = k.Bottom - ic - mesajH;
            int btnH = P(60);
            int satirY = mesajY - P(10) - btnH;
            int abw = DugmeGenisligi(g, "Adresle bağlan");
            adresleDugmesi = new Rectangle(x + w - abw, satirY, abw, btnH);
            Dugme(g, adresleDugmesi, "Adresle bağlan", true, "adresle", true);
            // Adres kutusu: düğmeyle aynı yükseklikte yuvarlak çerçeve, içinde çerçevesiz metin kutusu
            var cerceve = new Rectangle(x, satirY, w - abw - P(12), btnH);
            Kutu(g, cerceve, P(12), KartIc, ipKutusu.Focused ? Vurgu : Cizgi);
            ipAlani = new Rectangle(cerceve.X + P(16), cerceve.Y + (btnH - ipKutusu.Height) / 2, cerceve.Width - P(32), ipKutusu.Height);
            if (ipKutusu.Bounds != ipAlani) ipKutusu.Bounds = ipAlani;
            Yaz(g, mesaj, fKucuk, Soluk, new Rectangle(x, mesajY, w, mesajH), TextFormatFlags.Default);

            // Karekod
            int kullanilir = satirY - P(20) - y;
            Dictionary<string, object> e = Eslesme(son);
            string durumMetni = Metin(e, "mesaj") ?? "";
            int durumH = Math.Max(fMetin.Height * 2, Yukseklik(g, durumMetni, fMetin, w));
            int qrKenar = Math.Max(P(120), Math.Min(Math.Min(P(330), (int)(w * 0.45)), kullanilir - durumH - P(14)));
            var qrR = new Rectangle(x, y, qrKenar, qrKenar);
            Kutu(g, qrR, P(16), Color.White, Color.Empty);
            if (qr != null)
            {
                int n = qr.GetLength(0) + 8;
                int px = qrKenar / n;
                if (px >= 1)
                {
                    int ofs = (qrKenar - px * n) / 2 + 4 * px;
                    g.SmoothingMode = SmoothingMode.None;
                    using (var b = new SolidBrush(Color.Black))
                    {
                        for (int r = 0; r < qr.GetLength(0); r++)
                            for (int c = 0; c < qr.GetLength(1); c++)
                                if (qr[r, c]) g.FillRectangle(b, qrR.X + ofs + c * px, qrR.Y + ofs + r * px, px, px);
                    }
                    g.SmoothingMode = SmoothingMode.AntiAlias;
                }
            }
            else
            {
                TextRenderer.DrawText(g, "Karekod hazırlanıyor…", fKucuk, qrR, Soluk,
                    TextFormatFlags.NoPrefix | TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.WordBreak);
            }

            int bx = qrR.Right + P(26), bw = k.Right - ic - bx;
            int by = y + P(4);
            TextRenderer.DrawText(g, "Okunmazsa tablette bu kodu yazın:", fKucuk, new Rectangle(bx, by, bw, fKucuk.Height * 2), Soluk,
                TextFormatFlags.NoPrefix | TextFormatFlags.WordBreak | TextFormatFlags.NoPadding);
            by += Yukseklik(g, "Okunmazsa tablette bu kodu yazın:", fKucuk, bw) + P(4);
            string kod = Metin(e, "kod");
            string kodYazi = kod != null && kod.Length == 8 ? kod.Substring(0, 4) + " " + kod.Substring(4) : "-";
            TextRenderer.DrawText(g, kodYazi, fKod, new Rectangle(bx, by, bw, fKod.Height + P(6)), Yazi,
                TextFormatFlags.NoPrefix | TextFormatFlags.SingleLine | TextFormatFlags.NoPadding);
            by += fKod.Height + P(10);
            string adresler = "-";
            object ao;
            if (son != null && son.TryGetValue("adresler", out ao) && ao is List<string> && ((List<string>)ao).Count > 0)
                adresler = string.Join(", ", ((List<string>)ao).ToArray());
            string adresYazi = "Bu tahtanın adresi: " + adresler;
            int ah = Yukseklik(g, adresYazi, fKucuk, bw);
            Yaz(g, adresYazi, fKucuk, Soluk, new Rectangle(bx, by, bw, ah), TextFormatFlags.Default);
            by += ah + P(6);
            object kalanO = e != null && e.ContainsKey("kalanSn") ? e["kalanSn"] : null;
            int kalan = kalanO is int ? (int)kalanO : 0;
            if (e != null)
            {
                string kalanYazi = kalan > 0 ? "Kod " + Math.Max(1, (kalan + 59) / 60) + " dakika geçerli" : "Kodun süresi doldu";
                TextRenderer.DrawText(g, kalanYazi, fKucuk, new Rectangle(bx, by, bw, fKucuk.Height + P(4)), Soluk,
                    TextFormatFlags.NoPrefix | TextFormatFlags.SingleLine | TextFormatFlags.NoPadding);
            }
            by += fKucuk.Height + P(16);
            int yw = DugmeGenisligi(g, "Yeni kod");
            if (by + btnH <= qrR.Bottom + P(40)) Dugme(g, new Rectangle(bx, by, Math.Min(yw, bw), btnH), "Yeni kod", true, "yenikod", true);

            int dy = qrR.Bottom + P(14);
            bool hata = Metin(e, "durum") == "hata";
            Yaz(g, durumMetni, fMetin, hata ? Kirmizi : Vurgu, new Rectangle(x, dy, w, durumH), TextFormatFlags.Default);
        }

        protected override void OnMouseDown(MouseEventArgs e)
        {
            base.OnMouseDown(e);
            Alan a = AlanBul(e.Location);
            basili = a != null ? a.Kimlik : null;
            if (a != null) Invalidate(a.R);
        }

        protected override void OnMouseUp(MouseEventArgs e)
        {
            base.OnMouseUp(e);
            Alan a = AlanBul(e.Location);
            string b = basili;
            basili = null;
            if (a != null && a.Kimlik == b) Tikla(a.Kimlik);
            else Invalidate();
        }

        Alan AlanBul(Point p)
        {
            for (int i = alanlar.Count - 1; i >= 0; i--) if (alanlar[i].R.Contains(p)) return alanlar[i];
            return null;
        }

        // ------------------------------------------------------------------ ayarlar ve sorun giderme

        Form Iletisim(string baslik, int genislik, int yukseklik)
        {
            var f = new Form();
            f.Text = "EkranCast Tahta – " + baslik;
            f.FormBorderStyle = FormBorderStyle.FixedDialog;
            f.MaximizeBox = false;
            f.MinimizeBox = false;
            f.ShowInTaskbar = false;
            f.StartPosition = FormStartPosition.CenterParent;
            f.BackColor = Kart;
            f.ForeColor = Yazi;
            f.Font = fMetin;
            f.ClientSize = new Size(genislik, yukseklik);
            try { f.Icon = Icon; } catch { }
            return f;
        }

        Button IletisimDugmesi(string metin, bool ikincil)
        {
            var b = new Button();
            b.Text = metin;
            b.FlatStyle = FlatStyle.Flat;
            b.FlatAppearance.BorderColor = ikincil ? Cizgi : Vurgu;
            b.BackColor = ikincil ? Ikincil : Vurgu;
            b.ForeColor = ikincil ? Yazi : VurguYazi;
            b.Font = fDugme;
            b.AutoSize = true;
            b.Padding = new Padding(P(14), P(6), P(14), P(6));
            b.Margin = new Padding(0, 0, P(12), 0);
            b.UseVisualStyleBackColor = false;
            return b;
        }

        void Ayarlar()
        {
            using (Form f = Iletisim("Ayarlar", P(860), P(500)))
            {
                var duzen = new FlowLayoutPanel();
                duzen.FlowDirection = FlowDirection.TopDown;
                duzen.Dock = DockStyle.Fill;
                duzen.Padding = new Padding(P(28));
                duzen.WrapContents = false;
                duzen.AutoScroll = true;

                var kiosk = new CheckBox();
                kiosk.Text = "Görüntüyü tam ekran (kiosk) aç — çıkış yalnızca Alt+F4";
                kiosk.AutoSize = true;
                kiosk.Checked = EkranCastUsb.Ayarlar.Kiosk;
                kiosk.Margin = new Padding(0, 0, 0, P(18));
                kiosk.CheckedChanged += delegate { EkranCastUsb.Ayarlar.Kiosk = kiosk.Checked; };
                duzen.Controls.Add(kiosk);

                var chrome = new CheckBox();
                chrome.Text = "Görüntüyü Chrome'da aç (yedek yol; hızlı görüntüleyici sorun çıkarırsa)";
                chrome.AutoSize = true;
                chrome.Checked = EkranCastUsb.Ayarlar.ChromeGoruntuleyici;
                chrome.Margin = new Padding(0, 0, 0, P(18));
                chrome.CheckedChanged += delegate { EkranCastUsb.Ayarlar.ChromeGoruntuleyici = chrome.Checked; };
                duzen.Controls.Add(chrome);

                if (Kurulum.KurulumdanCalisiyor)
                {
                    var oto = new CheckBox();
                    oto.Text = "Windows açılınca saat yanında simge olarak başlat";
                    oto.AutoSize = true;
                    oto.Checked = Kurulum.OtomatikBaslat;
                    oto.Margin = new Padding(0, 0, 0, P(18));
                    oto.CheckedChanged += delegate { Kurulum.OtomatikBaslat = oto.Checked; };
                    duzen.Controls.Add(oto);
                }

                var not = new Label();
                not.Text = "Tablet kabloyla takılınca görüntü kendiliğinden açılır. Görüntü EkranCast'in kendi hızlı görüntüleyicisinde açılır; açılamazsa kendiliğinden Chrome'a geçilir. Tablet kartlarındaki \"Chrome'da\" düğmesi her zaman Chrome'u açar.";
                not.AutoSize = true;
                not.MaximumSize = new Size(P(790), 0);
                not.ForeColor = Soluk;
                not.Font = fKucuk;
                not.Margin = new Padding(0, 0, 0, P(24));
                duzen.Controls.Add(not);

                var satir = new FlowLayoutPanel();
                satir.AutoSize = true;
                satir.FlowDirection = FlowDirection.LeftToRight;
                if (Kurulum.KurulumdanCalisiyor)
                {
                    Button kaldir = IletisimDugmesi("Programı kaldır…", true);
                    kaldir.Click += delegate
                    {
                        try
                        {
                            Process.Start(Application.ExecutablePath, "--kaldir");
                        }
                        catch (Exception e)
                        {
                            MessageBox.Show(e.Message, "EkranCast Tahta");
                        }
                        f.Close();
                    };
                    satir.Controls.Add(kaldir);
                }
                Button tamam = IletisimDugmesi("Tamam", false);
                tamam.Click += delegate { f.Close(); };
                satir.Controls.Add(tamam);
                duzen.Controls.Add(satir);
                f.Controls.Add(duzen);
                f.AcceptButton = tamam;
                f.ShowDialog(this);
            }
        }

        void SorunGiderme()
        {
            Form f = Iletisim("Sorun giderme", P(1150), P(780));
            var kutu = new TextBox();
            kutu.Multiline = true;
            kutu.ReadOnly = true;
            kutu.ScrollBars = ScrollBars.Vertical;
            kutu.BackColor = KartIc;
            kutu.ForeColor = Yazi;
            kutu.BorderStyle = BorderStyle.None;
            kutu.Font = new Font("Consolas", Math.Max(9f, 16f * o), FontStyle.Regular, GraphicsUnit.Pixel);
            kutu.Dock = DockStyle.Fill;
            kutu.Text = "Uygunluk denemesi yapılıyor, lütfen bekleyin… (tablet takılıysa 10-30 saniye sürebilir)\r\n" +
                        "Tablet kabloyla takılıysa çıkarmayın. Sonucun fotoğrafını çekip gönderebilirsiniz.";
            var ust = new Panel();
            ust.Dock = DockStyle.Fill;
            ust.Padding = new Padding(P(20));
            ust.Controls.Add(kutu);
            var alt = new FlowLayoutPanel();
            alt.Dock = DockStyle.Bottom;
            alt.AutoSize = true;
            alt.Padding = new Padding(P(20), P(8), P(20), P(20));
            Button kayit = IletisimDugmesi("Kayıt dosyasını aç", true);
            kayit.Click += delegate
            {
                try { Process.Start("notepad.exe", "\"" + Kayit.Dosya + "\""); } catch { }
            };
            Button kapat = IletisimDugmesi("Kapat", false);
            kapat.Click += delegate { f.Close(); };
            alt.Controls.Add(kayit);
            alt.Controls.Add(kapat);
            f.Controls.Add(ust);
            f.Controls.Add(alt);
            f.FormClosed += delegate { kutu.Font.Dispose(); };
            f.Shown += delegate
            {
                var t = new Thread(delegate()
                {
                    string metin;
                    try
                    {
                        string yol = Deneme.Calistir(true);
                        metin = File.ReadAllText(yol).Replace("\r\n", "\n").Replace("\n", "\r\n") + "\r\nRapor: " + yol;
                    }
                    catch (Exception e)
                    {
                        Kayit.Yaz("Deneme başarısız: " + e);
                        metin = "Deneme tamamlanamadı: " + e.Message + "\r\nAyrıntılar: " + Kayit.Dosya;
                    }
                    try
                    {
                        f.BeginInvoke((MethodInvoker)delegate
                        {
                            kutu.Text = metin;
                            kutu.SelectionStart = 0;
                        });
                    }
                    catch
                    {
                    }
                });
                t.IsBackground = true;
                t.Start();
            };
            f.Show(this);
        }
    }
}
