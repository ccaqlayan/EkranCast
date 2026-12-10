using System;
using System.Collections.Generic;
using System.Text;

namespace EkranCastUsb
{
    /// <summary>
    /// Karekod üreticisi: pardus/qr.js ile birebir aynı algoritma (bayt kipi, hata düzeltme M, sürüm 1-6, aynı maske
    /// seçimi). Çıktısı tools/qr-vektor-uret.js vektörleriyle sınanır (--sinama).
    /// </summary>
    static class Karekod
    {
        sealed class SurumBilgisi
        {
            public int Ec, Bloklar, Veri;
            public int[] Hiza;
            public SurumBilgisi(int ec, int bloklar, int veri, int[] hiza) { Ec = ec; Bloklar = bloklar; Veri = veri; Hiza = hiza; }
        }

        static readonly SurumBilgisi[] Surumler =
        {
            null,
            new SurumBilgisi(10, 1, 16, new int[0]),
            new SurumBilgisi(16, 1, 28, new[] { 6, 18 }),
            new SurumBilgisi(26, 1, 44, new[] { 6, 22 }),
            new SurumBilgisi(18, 2, 32, new[] { 6, 26 }),
            new SurumBilgisi(24, 2, 43, new[] { 6, 30 }),
            new SurumBilgisi(16, 4, 27, new[] { 6, 34 }),
        };

        static readonly int[] Exp = new int[512];
        static readonly int[] Log = new int[256];

        static Karekod()
        {
            int x = 1;
            for (int i = 0; i < 255; i++)
            {
                Exp[i] = x;
                Log[x] = i;
                x <<= 1;
                if ((x & 0x100) != 0) x ^= 0x11d;
            }
            for (int j = 255; j < 512; j++) Exp[j] = Exp[j - 255];
        }

        static int Carp(int a, int b)
        {
            if (a == 0 || b == 0) return 0;
            return Exp[Log[a] + Log[b]];
        }

        static int[] Uretec(int n)
        {
            var g = new List<int> { 1 };
            for (int i = 0; i < n; i++)
            {
                var sonraki = new int[g.Count + 1];
                for (int j = 0; j < g.Count; j++)
                {
                    sonraki[j] ^= g[j];
                    sonraki[j + 1] ^= Carp(g[j], Exp[i]);
                }
                g = new List<int>(sonraki);
            }
            g.RemoveAt(0);
            return g.ToArray();
        }

        static int[] RsKalan(List<int> veri, int n)
        {
            int[] gen = Uretec(n);
            var kalan = new List<int>(new int[n]);
            foreach (int d in veri)
            {
                int carpan = d ^ kalan[0];
                kalan.RemoveAt(0);
                kalan.Add(0);
                for (int k = 0; k < n; k++) kalan[k] ^= Carp(gen[k], carpan);
            }
            return kalan.ToArray();
        }

        static List<int> KodSozcukleri(byte[] baytlar, int v)
        {
            SurumBilgisi s = Surumler[v];
            int kapasite = s.Veri * s.Bloklar;
            var bitler = new List<int>();
            Action<int, int> koy = delegate(int deger, int uzunluk)
            {
                for (int i = uzunluk - 1; i >= 0; i--) bitler.Add((deger >> i) & 1);
            };
            koy(4, 4); // bayt kipi
            koy(baytlar.Length, 8);
            foreach (byte b in baytlar) koy(b, 8);
            int yer = kapasite * 8;
            for (int t = 0; t < 4 && bitler.Count < yer; t++) bitler.Add(0);
            while (bitler.Count % 8 != 0) bitler.Add(0);
            var veri = new List<int>();
            for (int b = 0; b < bitler.Count; b += 8)
            {
                int x = 0;
                for (int k = 0; k < 8; k++) x = (x << 1) | bitler[b + k];
                veri.Add(x);
            }
            for (int p = 0; veri.Count < kapasite; p++) veri.Add(p % 2 == 1 ? 0x11 : 0xec);

            var bloklar = new List<List<int>>();
            var ecler = new List<int[]>();
            for (int bi = 0; bi < s.Bloklar; bi++)
            {
                List<int> blk = veri.GetRange(bi * s.Veri, s.Veri);
                bloklar.Add(blk);
                ecler.Add(RsKalan(blk, s.Ec));
            }
            var cikti = new List<int>();
            for (int c = 0; c < s.Veri; c++) for (int q = 0; q < s.Bloklar; q++) cikti.Add(bloklar[q][c]);
            for (int e = 0; e < s.Ec; e++) for (int r = 0; r < s.Bloklar; r++) cikti.Add(ecler[r][e]);
            return cikti;
        }

        static bool MaskeBiti(int maske, int r, int c)
        {
            switch (maske)
            {
                case 0: return (r + c) % 2 == 0;
                case 1: return r % 2 == 0;
                case 2: return c % 3 == 0;
                case 3: return (r + c) % 3 == 0;
                case 4: return (r / 2 + c / 3) % 2 == 0;
                case 5: return (r * c) % 2 + (r * c) % 3 == 0;
                case 6: return ((r * c) % 2 + (r * c) % 3) % 2 == 0;
                default: return ((r + c) % 2 + (r * c) % 3) % 2 == 0;
            }
        }

        static int BicimBitleri(int maske)
        {
            int veri = (0 << 3) | maske; // M seviyesi = 00
            int kalan = veri;
            for (int i = 0; i < 10; i++) kalan = (kalan << 1) ^ ((kalan >> 9) * 0x537);
            return ((veri << 10) | kalan) ^ 0x5412;
        }

        static bool[,] Olustur(int v, List<int> kod, int maske)
        {
            int boy = 17 + 4 * v;
            var m = new bool[boy, boy]; // [satır, sütun]
            var fn = new bool[boy, boy];
            Action<int, int, bool> koy = delegate(int x, int y, bool koyu)
            {
                m[y, x] = koyu;
                fn[y, x] = true;
            };
            for (int i = 0; i < boy; i++)
            {
                koy(6, i, i % 2 == 0);
                koy(i, 6, i % 2 == 0);
            }
            Action<int, int> bulucu = delegate(int cx, int cy)
            {
                for (int dy = -4; dy <= 4; dy++)
                {
                    for (int dx = -4; dx <= 4; dx++)
                    {
                        int xx = cx + dx, yy = cy + dy;
                        if (xx < 0 || yy < 0 || xx >= boy || yy >= boy) continue;
                        int d = Math.Max(Math.Abs(dx), Math.Abs(dy));
                        koy(xx, yy, d != 2 && d != 4);
                    }
                }
            };
            bulucu(3, 3);
            bulucu(boy - 4, 3);
            bulucu(3, boy - 4);
            int[] al = Surumler[v].Hiza;
            for (int a = 0; a < al.Length; a++)
            {
                for (int b = 0; b < al.Length; b++)
                {
                    if ((a == 0 && b == 0) || (a == 0 && b == al.Length - 1) || (a == al.Length - 1 && b == 0)) continue;
                    for (int ay = -2; ay <= 2; ay++)
                        for (int ax = -2; ax <= 2; ax++)
                            koy(al[a] + ax, al[b] + ay, Math.Max(Math.Abs(ax), Math.Abs(ay)) != 1);
                }
            }
            Action<int> bicimCiz = delegate(int bitler)
            {
                Func<int, bool> bit = k => ((bitler >> k) & 1) == 1;
                for (int k = 0; k <= 5; k++) koy(8, k, bit(k));
                koy(8, 7, bit(6));
                koy(8, 8, bit(7));
                koy(7, 8, bit(8));
                for (int k = 9; k < 15; k++) koy(14 - k, 8, bit(k));
                for (int k = 0; k < 8; k++) koy(boy - 1 - k, 8, bit(k));
                for (int k = 8; k < 15; k++) koy(8, boy - 15 + k, bit(k));
                koy(8, boy - 8, true); // karanlık modül
            };
            bicimCiz(0);

            int toplam = kod.Count * 8;
            int idx = 0;
            for (int sag = boy - 1; sag >= 1; sag -= 2)
            {
                if (sag == 6) sag = 5;
                for (int dikey = 0; dikey < boy; dikey++)
                {
                    for (int j = 0; j < 2; j++)
                    {
                        int xx = sag - j;
                        bool yukari = ((sag + 1) & 2) == 0;
                        int yy = yukari ? boy - 1 - dikey : dikey;
                        if (fn[yy, xx]) continue;
                        bool koyu = false;
                        if (idx < toplam) koyu = ((kod[idx >> 3] >> (7 - (idx & 7))) & 1) == 1;
                        idx++;
                        m[yy, xx] = koyu != MaskeBiti(maske, yy, xx);
                    }
                }
            }
            bicimCiz(BicimBitleri(maske));
            return m;
        }

        static int Ceza(bool[,] m)
        {
            int boy = m.GetLength(0);
            int puan = 0;
            for (int gecis = 0; gecis < 2; gecis++)
            {
                for (int r = 0; r < boy; r++)
                {
                    int seri = 1;
                    for (int c = 1; c <= boy; c++)
                    {
                        bool onceki = gecis == 1 ? m[c - 1, r] : m[r, c - 1];
                        if (c < boy && (gecis == 1 ? m[c, r] : m[r, c]) == onceki)
                        {
                            seri++;
                        }
                        else
                        {
                            if (seri >= 5) puan += seri - 2;
                            seri = 1;
                        }
                    }
                }
            }
            for (int r = 0; r < boy - 1; r++)
                for (int c = 0; c < boy - 1; c++)
                {
                    bool v = m[r, c];
                    if (v == m[r, c + 1] && v == m[r + 1, c] && v == m[r + 1, c + 1]) puan += 3;
                }
            bool[] d1 = { true, false, true, true, true, false, true, false, false, false, false };
            bool[] d2 = { false, false, false, false, true, false, true, true, true, false, true };
            for (int r = 0; r < boy; r++)
            {
                for (int c = 0; c + 11 <= boy; c++)
                {
                    bool y1 = true, y2 = true, s1 = true, s2 = true;
                    for (int k = 0; k < 11; k++)
                    {
                        if (m[r, c + k] != d1[k]) y1 = false;
                        if (m[r, c + k] != d2[k]) y2 = false;
                        if (m[c + k, r] != d1[k]) s1 = false;
                        if (m[c + k, r] != d2[k]) s2 = false;
                    }
                    puan += 40 * ((y1 ? 1 : 0) + (y2 ? 1 : 0) + (s1 ? 1 : 0) + (s2 ? 1 : 0));
                }
            }
            int koyuSayi = 0;
            for (int r = 0; r < boy; r++) for (int c = 0; c < boy; c++) if (m[r, c]) koyuSayi++;
            double yuzde = koyuSayi * 100.0 / (boy * boy);
            puan += (int)Math.Floor(Math.Abs(yuzde - 50) / 5) * 10;
            return puan;
        }

        /// <summary>Modül matrisi [satır, sütun]; maske -1 ise ceza puanı en düşük maske seçilir.</summary>
        public static bool[,] Uret(string metin, int maske, out int surum)
        {
            byte[] baytlar = Encoding.UTF8.GetBytes(metin ?? "");
            int v = 1;
            while (v <= 6 && Surumler[v].Veri * Surumler[v].Bloklar - 2 < baytlar.Length) v++;
            if (v > 6) throw new ArgumentException("Karekod metni çok uzun: " + baytlar.Length + " bayt");
            List<int> kod = KodSozcukleri(baytlar, v);
            bool[,] enIyi = null;
            int enIyiPuan = int.MaxValue;
            for (int mk = 0; mk < 8; mk++)
            {
                if (maske >= 0 && mk != maske) continue;
                bool[,] m = Olustur(v, kod, mk);
                int p = maske >= 0 ? 0 : Ceza(m);
                if (p < enIyiPuan)
                {
                    enIyiPuan = p;
                    enIyi = m;
                }
            }
            surum = v;
            return enIyi;
        }

        public static bool[,] Uret(string metin)
        {
            int surum;
            return Uret(metin, -1, out surum);
        }

        /// <summary>Sınama: "satır/satır/..." biçiminde 0/1 metni.</summary>
        public static string Metin(bool[,] m)
        {
            var sb = new StringBuilder();
            int boy = m.GetLength(0);
            for (int r = 0; r < boy; r++)
            {
                if (r > 0) sb.Append('/');
                for (int c = 0; c < boy; c++) sb.Append(m[r, c] ? '1' : '0');
            }
            return sb.ToString();
        }
    }
}
