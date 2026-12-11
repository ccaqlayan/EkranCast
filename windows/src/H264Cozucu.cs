using System;
using System.Runtime.InteropServices;
using System.Threading.Tasks;

namespace EkranCastUsb
{
    /// <summary>
    /// Windows'un kendi H.264 çözücüsü (Media Foundation, CLSID_CMSH264DecoderMFT) ile Annex-B çerçeveleri NV12'ye çözer.
    /// Tek iş parçacığından kullanılır (görüntü kanalının iş parçacığı). Windows "N" sürümlerinde çözücü yoktur:
    /// kurucu COMException/TypeLoad hatası verir; görüntüleyici o zaman Chrome'a döner.
    /// </summary>
    sealed class H264Cozucu : IDisposable
    {
        /// <summary>Çözülen kare: veri NV12 (Y düzlemi, ardından adim*satir ofsetinde UV), görünen boyut genislik x yukseklik.</summary>
        public delegate void KareOlayi(IntPtr veri, int adim, int satir, int genislik, int yukseklik, int matris, bool tamAralik);

        static readonly Guid CLSID_CMSH264DecoderMFT = new Guid("62CE7E72-4C71-4d20-B15D-452831A87D9D");
        static Guid MF_MT_MAJOR_TYPE = new Guid("48eba18e-f8c9-4687-bf11-0a74c9f96a8f");
        static Guid MF_MT_SUBTYPE = new Guid("f7e34c9a-42e8-4714-b74b-cb29d72c35e5");
        static Guid MF_MT_FRAME_SIZE = new Guid("1652c33d-d6b2-4012-b834-72030849a37d");
        static Guid MF_MT_INTERLACE_MODE = new Guid("e2724bb8-e676-4806-b4b2-a8d6efb44ccd");
        static Guid MF_MT_DEFAULT_STRIDE = new Guid("644b4e48-1e02-4516-b0eb-c01ca9d49ac6");
        static Guid MF_MT_YUV_MATRIX = new Guid("3e23d450-2c75-4d25-a00e-b91670d12327");
        static Guid MF_MT_VIDEO_NOMINAL_RANGE = new Guid("c21b8ee5-b956-4071-8daf-325edf5cab11");
        static Guid MF_MT_MINIMUM_DISPLAY_APERTURE = new Guid("d7388766-18fe-48c6-a177-ee894867c8c4");
        static Guid MF_LOW_LATENCY = new Guid("9c27891a-ed7a-40e1-88e8-b22727a024ee");
        static Guid MFMediaType_Video = new Guid("73646976-0000-0010-8000-00AA00389B71");
        static Guid MFVideoFormat_H264 = new Guid("34363248-0000-0010-8000-00AA00389B71");
        static Guid MFVideoFormat_NV12 = new Guid("3231564E-0000-0010-8000-00AA00389B71");

        const int MF_E_TRANSFORM_NEED_MORE_INPUT = unchecked((int)0xC00D6D72);
        const int MF_E_TRANSFORM_STREAM_CHANGE = unchecked((int)0xC00D6D61);
        const int MF_E_NOTACCEPTING = unchecked((int)0xC00D36B5);
        const int MFT_MESSAGE_COMMAND_FLUSH = 0;
        const int MFT_MESSAGE_NOTIFY_BEGIN_STREAMING = 0x10000000;
        const int MFT_MESSAGE_NOTIFY_START_OF_STREAM = 0x10000003;
        const int MFT_OUTPUT_STREAM_PROVIDES_SAMPLES = 0x100;

        static readonly object baslatKilidi = new object();
        static bool basladi;

        IMFTransform mft;
        IMFSample cikisOrnegi;
        IMFMediaBuffer cikisTamponu;
        int cikisBoyu;
        bool ornekSaglar;
        int genislik, yukseklik, adim, gorW, gorH, matris = 2;
        bool tamAralik;
        readonly int istenenW, istenenH;

        public event KareOlayi Kare;
        public string Bilgi { get; private set; }

        public H264Cozucu(int w, int h)
        {
            istenenW = w;
            istenenH = h;
            lock (baslatKilidi)
            {
                if (!basladi)
                {
                    int hr = MFStartup(0x20070, 1);
                    if (hr < 0) Marshal.ThrowExceptionForHR(hr);
                    basladi = true;
                }
            }
            Type t = Type.GetTypeFromCLSID(CLSID_CMSH264DecoderMFT, true);
            mft = (IMFTransform)Activator.CreateInstance(t);

            IMFAttributes oz;
            if (mft.GetAttributes(out oz) >= 0 && oz != null)
            {
                oz.SetUINT32(ref MF_LOW_LATENCY, 1);
                Marshal.ReleaseComObject(oz);
            }

            IMFMediaType giris;
            Kontrol(MFCreateMediaType(out giris));
            giris.SetGUID(ref MF_MT_MAJOR_TYPE, ref MFMediaType_Video);
            giris.SetGUID(ref MF_MT_SUBTYPE, ref MFVideoFormat_H264);
            if (w > 0 && h > 0) giris.SetUINT64(ref MF_MT_FRAME_SIZE, ((long)w << 32) | (uint)h);
            giris.SetUINT32(ref MF_MT_INTERLACE_MODE, 2); // ilerlemeli (progressive)
            mft.SetInputType(0, giris, 0);
            Marshal.ReleaseComObject(giris);

            CikisTuruKur();
            mft.ProcessMessage(MFT_MESSAGE_NOTIFY_BEGIN_STREAMING, IntPtr.Zero);
            mft.ProcessMessage(MFT_MESSAGE_NOTIFY_START_OF_STREAM, IntPtr.Zero);
        }

        static void Kontrol(int hr)
        {
            if (hr < 0) Marshal.ThrowExceptionForHR(hr);
        }

        static void Kontrol(int hr, string islem)
        {
            if (hr < 0) throw new COMException(islem + " 0x" + hr.ToString("X8"), hr);
        }

        void CikisTuruKur()
        {
            for (int i = 0; ; i++)
            {
                IMFMediaType t;
                int hr = mft.GetOutputAvailableType(0, i, out t);
                if (hr < 0) throw new NotSupportedException("Çözücü NV12 çıkış vermiyor (0x" + hr.ToString("X8") + ")");
                Guid alt;
                bool nv12 = t.GetGUID(ref MF_MT_SUBTYPE, out alt) >= 0 && alt == MFVideoFormat_NV12;
                if (nv12)
                {
                    mft.SetOutputType(0, t, 0);
                    long boyut;
                    if (t.GetUINT64(ref MF_MT_FRAME_SIZE, out boyut) >= 0)
                    {
                        genislik = (int)(boyut >> 32);
                        yukseklik = (int)(boyut & 0xFFFFFFFF);
                    }
                    else
                    {
                        genislik = istenenW;
                        yukseklik = istenenH;
                    }
                    int s;
                    adim = t.GetUINT32(ref MF_MT_DEFAULT_STRIDE, out s) >= 0 && s > 0 ? s : genislik;
                    int m;
                    matris = t.GetUINT32(ref MF_MT_YUV_MATRIX, out m) >= 0 && (m == 1 || m == 2) ? m : (yukseklik >= 720 ? 1 : 2);
                    int r;
                    tamAralik = t.GetUINT32(ref MF_MT_VIDEO_NOMINAL_RANGE, out r) >= 0 && r == 1;
                    gorW = genislik;
                    gorH = yukseklik;
                    var ap = new byte[16];
                    int apBoy;
                    if (t.GetBlob(ref MF_MT_MINIMUM_DISPLAY_APERTURE, ap, 16, out apBoy) >= 0 && apBoy >= 16)
                    {
                        int cx = BitConverter.ToInt32(ap, 8), cy = BitConverter.ToInt32(ap, 12);
                        if (cx > 0 && cx <= genislik) gorW = cx;
                        if (cy > 0 && cy <= yukseklik) gorH = cy;
                    }
                    else
                    {
                        if (istenenW > 0 && istenenW <= genislik) gorW = istenenW;
                        if (istenenH > 0 && istenenH <= yukseklik) gorH = istenenH;
                    }
                    Marshal.ReleaseComObject(t);
                    break;
                }
                Marshal.ReleaseComObject(t);
            }

            MFT_OUTPUT_STREAM_INFO bilgi;
            mft.GetOutputStreamInfo(0, out bilgi);
            ornekSaglar = (bilgi.dwFlags & MFT_OUTPUT_STREAM_PROVIDES_SAMPLES) != 0;
            int gereken = Math.Max(bilgi.cbSize, adim * yukseklik * 3 / 2);
            if (!ornekSaglar && (cikisOrnegi == null || gereken > cikisBoyu))
            {
                CikisiBirak();
                Kontrol(MFCreateMemoryBuffer(gereken, out cikisTamponu));
                Kontrol(MFCreateSample(out cikisOrnegi));
                cikisOrnegi.AddBuffer(cikisTamponu);
                cikisBoyu = gereken;
            }
            Bilgi = "MF H.264 " + genislik + "x" + yukseklik + " (görünen " + gorW + "x" + gorH + ", adım " + adim +
                    ", " + (matris == 1 ? "BT.709" : "BT.601") + (tamAralik ? " tam" : " sınırlı") + ")";
        }

        void CikisiBirak()
        {
            if (cikisOrnegi != null) Marshal.ReleaseComObject(cikisOrnegi);
            if (cikisTamponu != null) Marshal.ReleaseComObject(cikisTamponu);
            cikisOrnegi = null;
            cikisTamponu = null;
            cikisBoyu = 0;
        }

        /// <summary>Kopukluktan sonra: içerideki kareleri at (ardından anahtar kare beklenmeli).</summary>
        public void Temizle()
        {
            try { mft.ProcessMessage(MFT_MESSAGE_COMMAND_FLUSH, IntPtr.Zero); }
            catch { }
        }

        /// <summary>Bir Annex-B erişim birimini çözer; hazır kareleri Kare olayıyla verir. Hata olursa COMException.</summary>
        public void Coz(byte[] kaynak, int ofs, int n, long ptsMikro)
        {
            IMFMediaBuffer tampon;
            Kontrol(MFCreateMemoryBuffer(n, out tampon));
            IMFSample ornek = null;
            try
            {
                IntPtr p;
                int en, simdi;
                tampon.Lock(out p, out en, out simdi);
                Marshal.Copy(kaynak, ofs, p, n);
                tampon.Unlock();
                tampon.SetCurrentLength(n);
                Kontrol(MFCreateSample(out ornek));
                ornek.AddBuffer(tampon);
                ornek.SetSampleTime(ptsMikro * 10);
                int hr = mft.ProcessInput(0, ornek, 0);
                if (hr == MF_E_NOTACCEPTING)
                {
                    CiktilariAl();
                    hr = mft.ProcessInput(0, ornek, 0);
                }
                Kontrol(hr, "ProcessInput");
            }
            finally
            {
                if (ornek != null) Marshal.ReleaseComObject(ornek);
                Marshal.ReleaseComObject(tampon);
            }
            CiktilariAl();
        }

        void CiktilariAl()
        {
            for (int tur = 0; tur < 16; tur++)
            {
                var b = new MFT_OUTPUT_DATA_BUFFER[1];
                b[0].dwStreamID = 0;
                if (!ornekSaglar) cikisTamponu.SetCurrentLength(0); // yeniden kullanılan tampon boş verilmeli
                IntPtr bizim = ornekSaglar ? IntPtr.Zero : Marshal.GetComInterfaceForObject(cikisOrnegi, typeof(IMFSample));
                b[0].pSample = bizim;
                int durum;
                int hr;
                try
                {
                    hr = mft.ProcessOutput(0, 1, b, out durum);
                }
                finally
                {
                    if (b[0].pEvents != IntPtr.Zero) Marshal.Release(b[0].pEvents);
                    if (bizim != IntPtr.Zero) Marshal.Release(bizim);
                }
                if (hr == MF_E_TRANSFORM_NEED_MORE_INPUT)
                {
                    if (ornekSaglar && b[0].pSample != IntPtr.Zero) Marshal.Release(b[0].pSample);
                    return;
                }
                if (hr == MF_E_TRANSFORM_STREAM_CHANGE)
                {
                    if (ornekSaglar && b[0].pSample != IntPtr.Zero) Marshal.Release(b[0].pSample);
                    CikisTuruKur();
                    continue;
                }
                Kontrol(hr, "ProcessOutput");
                if (ornekSaglar)
                {
                    IntPtr sp = b[0].pSample;
                    if (sp == IntPtr.Zero) continue;
                    var s = (IMFSample)Marshal.GetObjectForIUnknown(sp);
                    Marshal.Release(sp);
                    IMFMediaBuffer mb;
                    s.ConvertToContiguousBuffer(out mb);
                    try { Ver(mb); }
                    finally
                    {
                        Marshal.ReleaseComObject(mb);
                        Marshal.ReleaseComObject(s);
                    }
                }
                else
                {
                    Ver(cikisTamponu);
                }
            }
        }

        void Ver(IMFMediaBuffer mb)
        {
            IntPtr p;
            int en, uz;
            mb.Lock(out p, out en, out uz);
            try
            {
                KareOlayi k = Kare;
                if (k != null && uz >= adim * yukseklik * 3 / 2) k(p, adim, yukseklik, gorW, gorH, matris, tamAralik);
            }
            finally
            {
                mb.Unlock();
            }
        }

        /// <summary>Sınama: görünen alan (aperture) blob'u yazılıp geri okunur. 1.0.51 ve öncesinde GetBlob dizisi
        /// SAFEARRAY olarak sıralanıyordu; çözücü akış değişiminde görünen alan verince görüntüleyici 0xC0000005 ile çöküyordu.</summary>
        internal static bool AciklikSinama()
        {
            lock (baslatKilidi)
            {
                if (!basladi)
                {
                    Kontrol(MFStartup(0x20070, 1));
                    basladi = true;
                }
            }
            IMFMediaType t;
            Kontrol(MFCreateMediaType(out t));
            try
            {
                var yaz = new byte[16];
                BitConverter.GetBytes(1072).CopyTo(yaz, 8);
                BitConverter.GetBytes(672).CopyTo(yaz, 12);
                t.SetBlob(ref MF_MT_MINIMUM_DISPLAY_APERTURE, yaz, 16);
                var oku = new byte[16];
                int boy;
                return t.GetBlob(ref MF_MT_MINIMUM_DISPLAY_APERTURE, oku, 16, out boy) >= 0 && boy == 16
                       && BitConverter.ToInt32(oku, 8) == 1072 && BitConverter.ToInt32(oku, 12) == 672;
            }
            finally
            {
                Marshal.ReleaseComObject(t);
            }
        }

        public void Dispose()
        {
            CikisiBirak();
            if (mft != null)
            {
                try { Marshal.ReleaseComObject(mft); }
                catch { }
                mft = null;
            }
        }

        // ------------------------------------------------------------------ COM / P/Invoke

        [DllImport("mfplat.dll")] static extern int MFStartup(int version, int flags);
        [DllImport("mfplat.dll")] static extern int MFCreateMediaType(out IMFMediaType t);
        [DllImport("mfplat.dll")] static extern int MFCreateSample(out IMFSample s);
        [DllImport("mfplat.dll")] static extern int MFCreateMemoryBuffer(int maxLength, out IMFMediaBuffer b);

        [StructLayout(LayoutKind.Sequential)]
        struct MFT_OUTPUT_STREAM_INFO
        {
            public int dwFlags;
            public int cbSize;
            public int cbAlignment;
        }

        [StructLayout(LayoutKind.Sequential)]
        struct MFT_OUTPUT_DATA_BUFFER
        {
            public int dwStreamID;
            public IntPtr pSample; // IntPtr: arayüz alanı dizide sayaç hatasına yol açabilir; elle yönetilir

            public int dwStatus;
            public IntPtr pEvents;
        }

        // Kullanılmayan yöntemler yer tutucu (vtable sırası korunmalı).
        [ComImport, Guid("2cd2d921-c447-44a7-a13c-4adabfc247e3"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMFAttributes
        {
            void GetItem(); void GetItemType(); void CompareItem(); void Compare();
            [PreserveSig] int GetUINT32(ref Guid k, out int v);
            [PreserveSig] int GetUINT64(ref Guid k, out long v);
            void GetDouble();
            [PreserveSig] int GetGUID(ref Guid k, out Guid v);
            void GetStringLength(); void GetString(); void GetAllocatedString(); void GetBlobSize();
            [PreserveSig] int GetBlob(ref Guid k, [Out, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 2)] byte[] tampon, int boy, out int yazilan);
            void GetAllocatedBlob(); void GetUnknown(); void SetItem(); void DeleteItem(); void DeleteAllItems();
            void SetUINT32(ref Guid k, int v);
            void SetUINT64(ref Guid k, long v);
            void SetDouble();
            void SetGUID(ref Guid k, ref Guid v);
            void SetString(); void SetBlob(); void SetUnknown(); void LockStore(); void UnlockStore();
            void GetCount(); void GetItemByIndex(); void CopyAllItems();
        }

        [ComImport, Guid("44ae0fa8-ea31-4109-8d2e-4cae4997c555"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMFMediaType
        {
            void GetItem(); void GetItemType(); void CompareItem(); void Compare();
            [PreserveSig] int GetUINT32(ref Guid k, out int v);
            [PreserveSig] int GetUINT64(ref Guid k, out long v);
            void GetDouble();
            [PreserveSig] int GetGUID(ref Guid k, out Guid v);
            void GetStringLength(); void GetString(); void GetAllocatedString(); void GetBlobSize();
            [PreserveSig] int GetBlob(ref Guid k, [Out, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 2)] byte[] tampon, int boy, out int yazilan);
            void GetAllocatedBlob(); void GetUnknown(); void SetItem(); void DeleteItem(); void DeleteAllItems();
            void SetUINT32(ref Guid k, int v);
            void SetUINT64(ref Guid k, long v);
            void SetDouble();
            void SetGUID(ref Guid k, ref Guid v);
            void SetString();
            void SetBlob(ref Guid k, [In, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 2)] byte[] v, int boy);
            void SetUnknown(); void LockStore(); void UnlockStore();
            void GetCount(); void GetItemByIndex(); void CopyAllItems();
        }

        [ComImport, Guid("c40a00f2-b93a-4d80-ae8c-5a1c634f58e4"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMFSample
        {
            void GetItem(); void GetItemType(); void CompareItem(); void Compare();
            void GetUINT32(); void GetUINT64(); void GetDouble(); void GetGUID();
            void GetStringLength(); void GetString(); void GetAllocatedString(); void GetBlobSize();
            void GetBlob(); void GetAllocatedBlob(); void GetUnknown(); void SetItem(); void DeleteItem(); void DeleteAllItems();
            void SetUINT32(); void SetUINT64(); void SetDouble(); void SetGUID();
            void SetString(); void SetBlob(); void SetUnknown(); void LockStore(); void UnlockStore();
            void GetCount(); void GetItemByIndex(); void CopyAllItems();
            void GetSampleFlags(); void SetSampleFlags(); void GetSampleTime();
            void SetSampleTime(long zaman);
            void GetSampleDuration(); void SetSampleDuration(); void GetBufferCount(); void GetBufferByIndex();
            void ConvertToContiguousBuffer(out IMFMediaBuffer b);
            void AddBuffer(IMFMediaBuffer b);
        }

        [ComImport, Guid("045FA593-8799-42b8-BC8D-8968C6453507"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMFMediaBuffer
        {
            void Lock(out IntPtr p, out int enCok, out int simdiki);
            void Unlock();
            void GetCurrentLength(out int n);
            void SetCurrentLength(int n);
            void GetMaxLength(out int n);
        }

        [ComImport, Guid("bf94c121-5b05-4e6f-8000-ba598961414d"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
        interface IMFTransform
        {
            void GetStreamLimits(); void GetStreamCount(); void GetStreamIDs(); void GetInputStreamInfo();
            void GetOutputStreamInfo(int akis, out MFT_OUTPUT_STREAM_INFO bilgi);
            [PreserveSig] int GetAttributes(out IMFAttributes a);
            void GetInputStreamAttributes(); void GetOutputStreamAttributes(); void DeleteInputStream(); void AddInputStreams();
            void GetInputAvailableType();
            [PreserveSig] int GetOutputAvailableType(int akis, int sira, out IMFMediaType t);
            void SetInputType(int akis, IMFMediaType t, int bayrak);
            void SetOutputType(int akis, IMFMediaType t, int bayrak);
            void GetInputCurrentType(); void GetOutputCurrentType(); void GetInputStatus(); void GetOutputStatus();
            void SetOutputBounds(); void ProcessEvent();
            void ProcessMessage(int ileti, IntPtr param);
            [PreserveSig] int ProcessInput(int akis, IMFSample ornek, int bayrak);
            [PreserveSig] int ProcessOutput(int bayrak, int sayi,
                [In, Out, MarshalAs(UnmanagedType.LPArray, SizeParamIndex = 1)] MFT_OUTPUT_DATA_BUFFER[] tamponlar, out int durum);
        }
    }

    /// <summary>NV12 → BGRA (32 bit) dönüşümü; satır şeritleri paralel işlenir.</summary>
    static class Nv12
    {
        // 8 bit sabit noktalı katsayılar: ky, kayma, R←V, G←U, G←V, B←U
        static readonly int[] Sinirli601 = { 298, 16, 409, -100, -208, 516 };
        static readonly int[] Sinirli709 = { 298, 16, 459, -55, -136, 541 };
        static readonly int[] Tam601 = { 256, 0, 359, -88, -183, 454 };
        static readonly int[] Tam709 = { 256, 0, 403, -48, -120, 475 };

        public static unsafe void Bgraya(byte* y, byte* uv, int adim, int w, int h, byte* hedef, int hedefAdim,
            int matris, bool tamAralik, bool paralel)
        {
            int[] k = matris == 1 ? (tamAralik ? Tam709 : Sinirli709) : (tamAralik ? Tam601 : Sinirli601);
            if (!paralel || h < 64)
            {
                Serit(y, uv, adim, w, 0, h, hedef, hedefAdim, k);
                return;
            }
            int parca = Math.Min(16, Environment.ProcessorCount * 2);
            int boy = ((h + parca - 1) / parca + 1) & ~1;
            long ya = (long)y, uva = (long)uv, ha = (long)hedef;
            Parallel.For(0, parca, i =>
            {
                int bas = i * boy;
                int son = Math.Min(h, bas + boy);
                if (bas < son) Serit((byte*)ya, (byte*)uva, adim, w, bas, son, (byte*)ha, hedefAdim, k);
            });
        }

        static unsafe void Serit(byte* y, byte* uv, int adim, int w, int bas, int son, byte* hedef, int hedefAdim, int[] k)
        {
            int ky = k[0], kay = k[1], rv = k[2], gu = k[3], gv = k[4], bu = k[5];
            for (int satir = bas; satir < son; satir++)
            {
                byte* ys = y + (long)satir * adim;
                byte* uvs = uv + (long)(satir >> 1) * adim;
                uint* d = (uint*)(hedef + (long)satir * hedefAdim);
                for (int x = 0; x < w; x += 2)
                {
                    int u = uvs[x] - 128, v = uvs[x + 1] - 128;
                    int rd = rv * v + 128, gd = gu * u + gv * v + 128, bd = bu * u + 128;
                    int c = ky * (ys[x] - kay);
                    d[x] = Piksel(c + rd, c + gd, c + bd);
                    if (x + 1 < w)
                    {
                        c = ky * (ys[x + 1] - kay);
                        d[x + 1] = Piksel(c + rd, c + gd, c + bd);
                    }
                }
            }
        }

        static uint Piksel(int r, int g, int b)
        {
            r >>= 8;
            g >>= 8;
            b >>= 8;
            if ((uint)r > 255) r = r < 0 ? 0 : 255;
            if ((uint)g > 255) g = g < 0 ? 0 : 255;
            if ((uint)b > 255) b = b < 0 ? 0 : 255;
            return 0xFF000000u | ((uint)r << 16) | ((uint)g << 8) | (uint)b;
        }

        /// <summary>Sınama için: yönetilen dizilerle.</summary>
        public static unsafe uint[] Bgraya(byte[] nv12, int w, int h, int matris, bool tamAralik)
        {
            var cikti = new uint[w * h];
            fixed (byte* p = nv12)
            fixed (uint* d = cikti)
            {
                Bgraya(p, p + w * h, w, w, h, (byte*)d, w * 4, matris, tamAralik, false);
            }
            return cikti;
        }
    }
}
