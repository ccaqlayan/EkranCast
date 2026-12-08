using System.Drawing;
using System.Windows.Forms;

namespace EkranCastUsb
{
    /// <summary>Basit soru penceresi (düğme metinleri Türkçe).</summary>
    static class Pencere
    {
        /// <summary>Seçilen düğmenin sırası; pencere kapatılırsa -1.</summary>
        public static int Sor(string baslik, string metin, params string[] dugmeler)
        {
            int secim = -1;
            using (var f = new Form())
            {
                f.Text = baslik;
                f.FormBorderStyle = FormBorderStyle.FixedDialog;
                f.MaximizeBox = false;
                f.MinimizeBox = false;
                f.StartPosition = FormStartPosition.CenterScreen;
                f.Font = new Font("Segoe UI", 10.5f);
                f.AutoScaleMode = AutoScaleMode.Font;
                f.AutoSize = true;
                f.AutoSizeMode = AutoSizeMode.GrowAndShrink;
                f.Padding = new Padding(18);
                f.TopMost = true;
                try { f.Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

                var duzen = new FlowLayoutPanel();
                duzen.FlowDirection = FlowDirection.TopDown;
                duzen.AutoSize = true;
                duzen.AutoSizeMode = AutoSizeMode.GrowAndShrink;
                duzen.Dock = DockStyle.Fill;

                var etiket = new Label();
                etiket.Text = metin;
                etiket.AutoSize = true;
                etiket.MaximumSize = new Size(560, 0);
                etiket.Margin = new Padding(0, 0, 0, 16);
                duzen.Controls.Add(etiket);

                var satir = new FlowLayoutPanel();
                satir.FlowDirection = FlowDirection.LeftToRight;
                satir.AutoSize = true;
                satir.AutoSizeMode = AutoSizeMode.GrowAndShrink;
                for (int i = 0; i < dugmeler.Length; i++)
                {
                    int sira = i;
                    var d = new Button();
                    d.Text = dugmeler[i];
                    d.AutoSize = true;
                    d.Padding = new Padding(10, 4, 10, 4);
                    d.Margin = new Padding(0, 0, 10, 0);
                    d.Click += delegate { secim = sira; f.Close(); };
                    satir.Controls.Add(d);
                    if (i == 0) f.AcceptButton = d;
                    if (i == dugmeler.Length - 1) f.CancelButton = d;
                }
                duzen.Controls.Add(satir);
                f.Controls.Add(duzen);
                f.ShowDialog();
            }
            return secim;
        }
    }
}
