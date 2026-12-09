using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Text;
using System.Threading;

namespace EkranCastUsb
{
    /// <summary>
    /// Tahtadaki "Tablete bağlan" sayfası için küçük HTTP sunucusu. Yalnızca 127.0.0.1'de dinler (ağdan erişilemez,
    /// güvenlik duvarı sorusu çıkmaz). Host başlığı denetlenir (DNS yeniden bağlama), POST istekleri özel başlık
    /// ister (başka sitelerden gelen istekler tarayıcıda engellenir), CORS izni verilmez.
    /// </summary>
    class YerelSunucu
    {
        public const int Port = 38081;
        public static string Adres { get { return "http://127.0.0.1:" + Port + "/"; } }

        readonly Kablosuz motor;
        TcpListener dinleyici;
        Thread is_;
        volatile bool durdur;

        public YerelSunucu(Kablosuz motor)
        {
            this.motor = motor;
        }

        public bool Calisiyor { get { return dinleyici != null && !durdur; } }

        public bool Baslat()
        {
            try
            {
                dinleyici = new TcpListener(IPAddress.Loopback, Port);
                dinleyici.Start();
            }
            catch (Exception e)
            {
                Kayit.Yaz("Yerel sayfa sunucusu açılamadı (" + Port + "): " + e.Message);
                dinleyici = null;
                return false;
            }
            is_ = new Thread(Dongu);
            is_.IsBackground = true;
            is_.Name = "YerelSunucu";
            is_.Start();
            Kayit.Yaz("Yerel sayfa sunucusu açıldı: " + Adres);
            return true;
        }

        public void Durdur()
        {
            durdur = true;
            try { if (dinleyici != null) dinleyici.Stop(); } catch { }
        }

        void Dongu()
        {
            while (!durdur)
            {
                TcpClient c;
                try
                {
                    c = dinleyici.AcceptTcpClient();
                }
                catch
                {
                    if (durdur) return;
                    Thread.Sleep(200);
                    continue;
                }
                var t = new Thread(delegate() { Isle(c); });
                t.IsBackground = true;
                t.Start();
            }
        }

        public class Istek
        {
            public string Yontem;
            public string Yol;
            public Dictionary<string, string> Basliklar = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            public string Govde = "";
        }

        /// <summary>HTTP isteğini ayrıştırır (sınamalar da kullanır). Geçersizse null.</summary>
        public static Istek Ayristir(byte[] veri, int uzunluk, out int gerekenGovde)
        {
            gerekenGovde = -1;
            string bas = Encoding.ASCII.GetString(veri, 0, uzunluk);
            int son = bas.IndexOf("\r\n\r\n", StringComparison.Ordinal);
            if (son < 0) return null;
            string[] satirlar = bas.Substring(0, son).Split(new[] { "\r\n" }, StringSplitOptions.None);
            string[] ilk = satirlar[0].Split(' ');
            if (ilk.Length != 3) return null;
            var i = new Istek { Yontem = ilk[0], Yol = ilk[1] };
            for (int k = 1; k < satirlar.Length; k++)
            {
                int ikiNokta = satirlar[k].IndexOf(':');
                if (ikiNokta <= 0) continue;
                i.Basliklar[satirlar[k].Substring(0, ikiNokta).Trim()] = satirlar[k].Substring(ikiNokta + 1).Trim();
            }
            int uz = 0;
            string cl;
            if (i.Basliklar.TryGetValue("Content-Length", out cl) && !int.TryParse(cl, out uz)) return null;
            if (uz < 0 || uz > 8192) return null;
            gerekenGovde = son + 4 + uz;
            if (uzunluk < gerekenGovde) return null;
            i.Govde = Encoding.UTF8.GetString(veri, son + 4, uz);
            return i;
        }

        /// <summary>İstek bu bilgisayardaki sayfadan mı (Host denetimi + POST için özel başlık)?</summary>
        public static bool Izinli(Istek i)
        {
            string host;
            if (!i.Basliklar.TryGetValue("Host", out host)) return false;
            if (host != "127.0.0.1:" + Port && host != "localhost:" + Port) return false;
            if (i.Yontem == "POST")
            {
                string x;
                if (!i.Basliklar.TryGetValue("X-EkranCast", out x) || x != "1") return false;
            }
            return true;
        }

        void Isle(TcpClient c)
        {
            using (c)
            {
                try
                {
                    c.ReceiveTimeout = 5000;
                    c.SendTimeout = 5000;
                    NetworkStream s = c.GetStream();
                    var tampon = new byte[16384];
                    int n = 0;
                    Istek istek = null;
                    while (n < tampon.Length)
                    {
                        int r = s.Read(tampon, n, tampon.Length - n);
                        if (r <= 0) break;
                        n += r;
                        int gereken;
                        istek = Ayristir(tampon, n, out gereken);
                        if (istek != null) break;
                        if (gereken > tampon.Length) break;
                    }
                    if (istek == null)
                    {
                        Yanitla(s, 400, "text/plain; charset=utf-8", Encoding.UTF8.GetBytes("Geçersiz istek"));
                        return;
                    }
                    if (!Izinli(istek))
                    {
                        Yanitla(s, 403, "text/plain; charset=utf-8", Encoding.UTF8.GetBytes("Yasak"));
                        return;
                    }
                    Yonlendir(istek, s);
                }
                catch (Exception e)
                {
                    Kayit.Yaz("Yerel sayfa isteği hatası: " + e.Message);
                }
            }
        }

        void Yonlendir(Istek i, NetworkStream s)
        {
            string yol = i.Yol;
            int soru = yol.IndexOf('?');
            if (soru >= 0) yol = yol.Substring(0, soru);

            if (i.Yontem == "GET" && (yol == "/" || yol == "/baglan.html"))
            {
                Kaynak(s, "baglan.html", "text/html; charset=utf-8");
                return;
            }
            if (i.Yontem == "GET" && yol == "/qr.js")
            {
                Kaynak(s, "qr.js", "application/javascript; charset=utf-8");
                return;
            }
            if (i.Yontem == "GET" && yol == "/ekrancast.png")
            {
                Kaynak(s, "ekrancast.png", "image/png");
                return;
            }
            if (i.Yontem == "GET" && yol == "/api/durum")
            {
                JsonYanit(s, motor.Durum());
                return;
            }
            if (i.Yontem == "POST" && yol == "/api/eslesme/baslat")
            {
                motor.EslesmeBaslat();
                JsonYanit(s, Tamam());
                return;
            }
            if (i.Yontem == "POST" && yol == "/api/eslesme/iptal")
            {
                motor.EslesmeIptal();
                JsonYanit(s, Tamam());
                return;
            }
            if (i.Yontem == "POST" && yol == "/api/eslesme/adres")
            {
                motor.AdresleBaglan(Json.Metin(Json.Nesne(i.Govde), "ip"));
                JsonYanit(s, Tamam());
                return;
            }
            if (i.Yontem == "POST" && yol == "/api/baglan")
            {
                JsonYanit(s, motor.Baglan(Json.Metin(Json.Nesne(i.Govde), "k") ?? ""));
                return;
            }
            Yanitla(s, 404, "text/plain; charset=utf-8", Encoding.UTF8.GetBytes("Bulunamadı"));
        }

        static Dictionary<string, object> Tamam()
        {
            var n = new Dictionary<string, object>();
            n["tamam"] = true;
            return n;
        }

        static void JsonYanit(NetworkStream s, Dictionary<string, object> n)
        {
            Yanitla(s, 200, "application/json; charset=utf-8", Encoding.UTF8.GetBytes(Json.Yaz(n)));
        }

        static void Kaynak(NetworkStream s, string ad, string tur)
        {
            using (Stream k = Assembly.GetExecutingAssembly().GetManifestResourceStream(ad))
            {
                if (k == null)
                {
                    Yanitla(s, 404, "text/plain; charset=utf-8", Encoding.UTF8.GetBytes("Yok"));
                    return;
                }
                var ms = new MemoryStream();
                k.CopyTo(ms);
                Yanitla(s, 200, tur, ms.ToArray());
            }
        }

        static void Yanitla(NetworkStream s, int durum, string tur, byte[] govde)
        {
            string neden = durum == 200 ? "OK" : durum == 403 ? "Forbidden" : durum == 404 ? "Not Found" : "Bad Request";
            string bas = "HTTP/1.1 " + durum + " " + neden + "\r\n" +
                "Content-Type: " + tur + "\r\n" +
                "Content-Length: " + govde.Length + "\r\n" +
                "Cache-Control: no-store\r\n" +
                "X-Content-Type-Options: nosniff\r\n" +
                "X-Frame-Options: DENY\r\n" +
                "Referrer-Policy: no-referrer\r\n" +
                "Connection: close\r\n\r\n";
            byte[] b = Encoding.ASCII.GetBytes(bas);
            s.Write(b, 0, b.Length);
            s.Write(govde, 0, govde.Length);
            s.Flush();
        }
    }
}
