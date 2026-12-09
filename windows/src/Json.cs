using System;
using System.Collections;
using System.Collections.Generic;
using System.Globalization;
using System.Text;

namespace EkranCastUsb
{
    /// <summary>
    /// Küçük JSON okuyucu/yazıcı. Nesne = Dictionary&lt;string, object&gt;, dizi = List&lt;object&gt;,
    /// sayı = double, ayrıca string, bool ve null.
    /// </summary>
    static class Json
    {
        public static object Oku(string metin)
        {
            if (metin == null) return null;
            int i = 0;
            object v = Deger(metin, ref i);
            Bosluk(metin, ref i);
            if (i != metin.Length) throw new FormatException("JSON sonunda fazlalık");
            return v;
        }

        /// <summary>Hata yerine null döner.</summary>
        public static Dictionary<string, object> Nesne(string metin)
        {
            try
            {
                return Oku(metin) as Dictionary<string, object>;
            }
            catch
            {
                return null;
            }
        }

        public static string Metin(Dictionary<string, object> n, string ad)
        {
            object v;
            return n != null && n.TryGetValue(ad, out v) ? v as string : null;
        }

        public static int Sayi(Dictionary<string, object> n, string ad, int varsayilan)
        {
            object v;
            if (n != null && n.TryGetValue(ad, out v) && v is double) return (int)(double)v;
            return varsayilan;
        }

        public static long Uzun(Dictionary<string, object> n, string ad)
        {
            object v;
            if (n != null && n.TryGetValue(ad, out v) && v is double) return (long)(double)v;
            return 0;
        }

        public static bool Mantik(Dictionary<string, object> n, string ad)
        {
            object v;
            return n != null && n.TryGetValue(ad, out v) && v is bool && (bool)v;
        }

        public static List<object> Dizi(Dictionary<string, object> n, string ad)
        {
            object v;
            return n != null && n.TryGetValue(ad, out v) ? v as List<object> : null;
        }

        static void Bosluk(string s, ref int i)
        {
            while (i < s.Length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\r' || s[i] == '\n')) i++;
        }

        static object Deger(string s, ref int i)
        {
            Bosluk(s, ref i);
            if (i >= s.Length) throw new FormatException("JSON eksik");
            char c = s[i];
            if (c == '{')
            {
                var n = new Dictionary<string, object>();
                i++;
                Bosluk(s, ref i);
                if (i < s.Length && s[i] == '}') { i++; return n; }
                while (true)
                {
                    Bosluk(s, ref i);
                    if (i >= s.Length || s[i] != '"') throw new FormatException("JSON anahtar");
                    string ad = Dize(s, ref i);
                    Bosluk(s, ref i);
                    if (i >= s.Length || s[i] != ':') throw new FormatException("JSON :");
                    i++;
                    n[ad] = Deger(s, ref i);
                    Bosluk(s, ref i);
                    if (i < s.Length && s[i] == ',') { i++; continue; }
                    if (i < s.Length && s[i] == '}') { i++; return n; }
                    throw new FormatException("JSON nesne");
                }
            }
            if (c == '[')
            {
                var d = new List<object>();
                i++;
                Bosluk(s, ref i);
                if (i < s.Length && s[i] == ']') { i++; return d; }
                while (true)
                {
                    d.Add(Deger(s, ref i));
                    Bosluk(s, ref i);
                    if (i < s.Length && s[i] == ',') { i++; continue; }
                    if (i < s.Length && s[i] == ']') { i++; return d; }
                    throw new FormatException("JSON dizi");
                }
            }
            if (c == '"') return Dize(s, ref i);
            if (string.CompareOrdinal(s, i, "true", 0, 4) == 0) { i += 4; return true; }
            if (string.CompareOrdinal(s, i, "false", 0, 5) == 0) { i += 5; return false; }
            if (string.CompareOrdinal(s, i, "null", 0, 4) == 0) { i += 4; return null; }
            int bas = i;
            while (i < s.Length && "+-0123456789.eE".IndexOf(s[i]) >= 0) i++;
            if (bas == i) throw new FormatException("JSON değer");
            return double.Parse(s.Substring(bas, i - bas), NumberStyles.Float, CultureInfo.InvariantCulture);
        }

        static string Dize(string s, ref int i)
        {
            i++; // "
            var sb = new StringBuilder();
            while (i < s.Length)
            {
                char c = s[i++];
                if (c == '"') return sb.ToString();
                if (c != '\\')
                {
                    sb.Append(c);
                    continue;
                }
                if (i >= s.Length) break;
                char e = s[i++];
                switch (e)
                {
                    case 'n': sb.Append('\n'); break;
                    case 'r': sb.Append('\r'); break;
                    case 't': sb.Append('\t'); break;
                    case 'b': sb.Append('\b'); break;
                    case 'f': sb.Append('\f'); break;
                    case 'u':
                        if (i + 4 > s.Length) throw new FormatException("JSON \\u");
                        sb.Append((char)int.Parse(s.Substring(i, 4), NumberStyles.HexNumber, CultureInfo.InvariantCulture));
                        i += 4;
                        break;
                    default: sb.Append(e); break;
                }
            }
            throw new FormatException("JSON dize bitmedi");
        }

        public static string Yaz(object v)
        {
            var sb = new StringBuilder();
            Yaz(sb, v);
            return sb.ToString();
        }

        static void Yaz(StringBuilder sb, object v)
        {
            if (v == null) { sb.Append("null"); return; }
            if (v is string) { DizeYaz(sb, (string)v); return; }
            if (v is bool) { sb.Append((bool)v ? "true" : "false"); return; }
            if (v is int || v is long || v is double)
            {
                sb.Append(Convert.ToString(v, CultureInfo.InvariantCulture));
                return;
            }
            var n = v as IDictionary<string, object>;
            if (n != null)
            {
                sb.Append('{');
                bool ilk = true;
                foreach (KeyValuePair<string, object> kv in n)
                {
                    if (!ilk) sb.Append(',');
                    ilk = false;
                    DizeYaz(sb, kv.Key);
                    sb.Append(':');
                    Yaz(sb, kv.Value);
                }
                sb.Append('}');
                return;
            }
            var d = v as IEnumerable;
            if (d != null)
            {
                sb.Append('[');
                bool ilk = true;
                foreach (object o in d)
                {
                    if (!ilk) sb.Append(',');
                    ilk = false;
                    Yaz(sb, o);
                }
                sb.Append(']');
                return;
            }
            DizeYaz(sb, v.ToString());
        }

        static void DizeYaz(StringBuilder sb, string s)
        {
            sb.Append('"');
            foreach (char c in s)
            {
                switch (c)
                {
                    case '"': sb.Append("\\\""); break;
                    case '\\': sb.Append("\\\\"); break;
                    case '\n': sb.Append("\\n"); break;
                    case '\r': sb.Append("\\r"); break;
                    case '\t': sb.Append("\\t"); break;
                    default:
                        if (c < 0x20 || c == '<' || c == '>' || c == '&' || c == (char)0x2028 || c == (char)0x2029)
                            sb.Append("\\u").Append(((int)c).ToString("x4"));
                        else
                            sb.Append(c);
                        break;
                }
            }
            sb.Append('"');
        }
    }
}
