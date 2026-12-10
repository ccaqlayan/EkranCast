using System;
using System.IO;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;

namespace EkranCastUsb
{
    /// <summary>
    /// Küçük WebSocket istemcisi (RFC 6455): tabletin yerel sunucusuna bağlanmak için. Vekil sunucu kullanmaz,
    /// User-Agent'ı kendimiz yazarız (tablet onay sorusunda "EkranCast Tahta · Windows" görünsün). Okuma tek iş
    /// parçacığından, yazma kilitle herhangi bir iş parçacığından yapılır.
    /// </summary>
    sealed class WsIstemci : IDisposable
    {
        public const int Metin = 1;
        public const int Ikili = 2;
        const int EnBuyukIleti = 32 * 1024 * 1024; // tahta çizimi (canvas_snapshot) büyük olabilir

        readonly TcpClient tcp;
        readonly Stream akis;   // okuma (tamponlu)
        readonly Stream yazma;  // yazma (doğrudan ağ akışı; tamponlu akış okuma ile paylaşılamaz)
        readonly object yazmaKilidi = new object();
        volatile bool kapandi;

        WsIstemci(TcpClient tcp, NetworkStream ns)
        {
            this.tcp = tcp;
            akis = new BufferedStream(ns, 65536);
            yazma = ns;
        }

        /// <summary>Bağlanır ve el sıkışmayı yapar; başarısızsa IOException.</summary>
        public static WsIstemci Baglan(string host, int port, string yolVeSorgu, string kullaniciAraci, int zamanAsimiMs)
        {
            var tcp = new TcpClient();
            tcp.NoDelay = true;
            tcp.ReceiveBufferSize = 1 << 20;
            try
            {
                IAsyncResult ar = tcp.BeginConnect(host, port, null, null);
                if (!ar.AsyncWaitHandle.WaitOne(zamanAsimiMs)) throw new IOException("Bağlantı zaman aşımı: " + host + ":" + port);
                tcp.EndConnect(ar);
                NetworkStream ns = tcp.GetStream();
                ns.ReadTimeout = zamanAsimiMs;
                var anahtarBayt = new byte[16];
                using (var rng = new RNGCryptoServiceProvider()) rng.GetBytes(anahtarBayt);
                string anahtar = Convert.ToBase64String(anahtarBayt);
                string istek = "GET " + yolVeSorgu + " HTTP/1.1\r\n" +
                               "Host: " + host + ":" + port + "\r\n" +
                               "Upgrade: websocket\r\nConnection: Upgrade\r\n" +
                               "Sec-WebSocket-Key: " + anahtar + "\r\nSec-WebSocket-Version: 13\r\n" +
                               "User-Agent: " + kullaniciAraci + "\r\n\r\n";
                byte[] ib = Encoding.ASCII.GetBytes(istek);
                ns.Write(ib, 0, ib.Length);
                string baslik = BaslikOku(ns);
                string ilk = baslik.Split('\n')[0];
                if (!ilk.Contains(" 101")) throw new IOException("WebSocket kabul edilmedi: " + ilk.Trim());
                string bekl;
                using (var sha = SHA1.Create())
                {
                    bekl = Convert.ToBase64String(sha.ComputeHash(Encoding.ASCII.GetBytes(anahtar + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")));
                }
                if (baslik.IndexOf(bekl, StringComparison.Ordinal) < 0) throw new IOException("WebSocket kabul anahtarı tutmadı");
                ns.ReadTimeout = System.Threading.Timeout.Infinite;
                return new WsIstemci(tcp, ns);
            }
            catch
            {
                tcp.Close();
                throw;
            }
        }

        static string BaslikOku(Stream s)
        {
            var sb = new StringBuilder();
            int son4 = 0;
            while (sb.Length < 16384)
            {
                int b = s.ReadByte();
                if (b < 0) throw new IOException("Bağlantı kapandı (el sıkışma)");
                sb.Append((char)b);
                son4 = (son4 << 8) | b;
                if (son4 == 0x0D0A0D0A) return sb.ToString();
            }
            throw new IOException("El sıkışma yanıtı çok uzun");
        }

        void TamOku(byte[] tampon, int ofs, int n)
        {
            while (n > 0)
            {
                int r = akis.Read(tampon, ofs, n);
                if (r <= 0) throw new IOException("Bağlantı kapandı");
                ofs += r;
                n -= r;
            }
        }

        /// <summary>Bir sonraki veri iletisini okur (parçaları birleştirir, ping'e yanıt verir). Kapanınca IOException.</summary>
        public byte[] Oku(out int tur)
        {
            MemoryStream parca = null;
            int ilkTur = 0;
            var h = new byte[8];
            while (true)
            {
                TamOku(h, 0, 2);
                bool fin = (h[0] & 0x80) != 0;
                int op = h[0] & 0x0F;
                bool maskeli = (h[1] & 0x80) != 0;
                long uz = h[1] & 0x7F;
                if (uz == 126)
                {
                    TamOku(h, 0, 2);
                    uz = (h[0] << 8) | h[1];
                }
                else if (uz == 127)
                {
                    TamOku(h, 0, 8);
                    uz = 0;
                    for (int i = 0; i < 8; i++) uz = (uz << 8) | h[i];
                }
                if (uz < 0 || uz > EnBuyukIleti) throw new IOException("İleti çok büyük: " + uz);
                byte[] maske = null;
                if (maskeli)
                {
                    maske = new byte[4];
                    TamOku(maske, 0, 4);
                }
                var veri = new byte[uz];
                TamOku(veri, 0, (int)uz);
                if (maske != null) for (int i = 0; i < veri.Length; i++) veri[i] ^= maske[i & 3];

                if (op == 8)
                {
                    try { Gonder(8, new byte[0]); } catch { }
                    throw new IOException("Tablet bağlantıyı kapattı");
                }
                if (op == 9)
                {
                    Gonder(10, veri);
                    continue;
                }
                if (op == 10) continue;
                if (op == 0)
                {
                    if (parca == null) throw new IOException("Beklenmeyen devam parçası");
                    parca.Write(veri, 0, veri.Length);
                    if (parca.Length > EnBuyukIleti) throw new IOException("İleti çok büyük");
                    if (fin)
                    {
                        tur = ilkTur;
                        return parca.ToArray();
                    }
                    continue;
                }
                if (fin)
                {
                    tur = op;
                    return veri;
                }
                ilkTur = op;
                parca = new MemoryStream();
                parca.Write(veri, 0, veri.Length);
            }
        }

        public void GonderMetin(string metin)
        {
            Gonder(1, Encoding.UTF8.GetBytes(metin));
        }

        /// <summary>İstemciden giden çerçeveler maskelenir (RFC 6455).</summary>
        public static byte[] Cerceve(int op, byte[] veri, byte[] maske)
        {
            int bas = 2 + (veri.Length >= 126 ? (veri.Length > 65535 ? 8 : 2) : 0) + 4;
            var c = new byte[bas + veri.Length];
            c[0] = (byte)(0x80 | op);
            int i = 2;
            if (veri.Length < 126)
            {
                c[1] = (byte)(0x80 | veri.Length);
            }
            else if (veri.Length <= 65535)
            {
                c[1] = 0x80 | 126;
                c[2] = (byte)(veri.Length >> 8);
                c[3] = (byte)veri.Length;
                i = 4;
            }
            else
            {
                c[1] = 0x80 | 127;
                long l = veri.Length;
                for (int k = 0; k < 8; k++) c[2 + k] = (byte)(l >> (56 - 8 * k));
                i = 10;
            }
            Array.Copy(maske, 0, c, i, 4);
            i += 4;
            for (int k = 0; k < veri.Length; k++) c[i + k] = (byte)(veri[k] ^ maske[k & 3]);
            return c;
        }

        static readonly Random rastgele = new Random();

        void Gonder(int op, byte[] veri)
        {
            if (kapandi) throw new IOException("Bağlantı kapalı");
            var maske = new byte[4];
            lock (rastgele) rastgele.NextBytes(maske);
            byte[] c = Cerceve(op, veri, maske);
            lock (yazmaKilidi)
            {
                yazma.Write(c, 0, c.Length);
            }
        }

        public void Dispose()
        {
            if (kapandi) return;
            kapandi = true;
            try { tcp.Close(); } catch { }
        }
    }
}
