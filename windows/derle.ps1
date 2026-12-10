# EkranCast USB Windows programini derler (Windows'un kendi C# derleyicisiyle; ek kurulum gerekmez).
# Cikti: build\EkranCastUSB.exe ve build\EkranCast_USB_Windows.zip (exe + BENIOKU.txt)
# Calistirma: powershell -ExecutionPolicy Bypass -File windows\derle.ps1
$ErrorActionPreference = 'Stop'
$win = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Split-Path -Parent $win
$outDir = Join-Path $root 'build'
$objDir = Join-Path $outDir 'windows-obj'
New-Item -ItemType Directory -Force $outDir, $objDir | Out-Null

# Surum: uygulamanin surumuyle ayni (app/build.gradle.kts)
$gradle = [IO.File]::ReadAllText((Join-Path $root 'app\build.gradle.kts'))
$m = [regex]::Match($gradle, 'versionName\s*=\s*"([0-9]+\.[0-9]+\.[0-9]+)"')
if (-not $m.Success) { throw 'versionName bulunamadi' }
$ver = $m.Groups[1].Value
$fileVer = "$ver.0"
$surumCs = @"
using System.Reflection;
[assembly: AssemblyTitle("EkranCast Tahta")]
[assembly: AssemblyDescription("Tableti kabloyla ya da kablosuz tahtaya baglar")]
[assembly: AssemblyProduct("EkranCast Tahta")]
[assembly: AssemblyCompany("EkranCast")]
[assembly: AssemblyCopyright("EkranCast")]
[assembly: AssemblyVersion("$fileVer")]
[assembly: AssemblyFileVersion("$fileVer")]
namespace EkranCastUsb
{
    static class Surum
    {
        public const string Metin = "$ver";
        public const string Dosya = "$fileVer";
    }
}
"@
$surumYol = Join-Path $objDir 'Surum.cs'
[IO.File]::WriteAllText($surumYol, $surumCs, (New-Object Text.UTF8Encoding $true))

# Simge: pardus\ekrancast.png -> cok boyutlu .ico (PNG kayitli)
Add-Type -AssemblyName System.Drawing
$pngYol = Join-Path $root 'pardus\ekrancast.png'
$icoYol = Join-Path $objDir 'ekrancast.ico'
$kaynak = [Drawing.Image]::FromFile($pngYol)
try {
  $boyutlar = @(16, 20, 24, 32, 40, 48, 64, 256)
  $resimler = @()
  foreach ($b in $boyutlar) {
    $bmp = New-Object Drawing.Bitmap $b, $b
    $g = [Drawing.Graphics]::FromImage($bmp)
    $g.InterpolationMode = [Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $g.SmoothingMode = [Drawing.Drawing2D.SmoothingMode]::AntiAlias
    $g.PixelOffsetMode = [Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $g.DrawImage($kaynak, 0, 0, $b, $b)
    $g.Dispose()
    $ms = New-Object IO.MemoryStream
    $bmp.Save($ms, [Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
    $resimler += , @($b, $ms.ToArray())
  }
} finally {
  $kaynak.Dispose()
}
$fs = [IO.File]::Create($icoYol)
$w = New-Object IO.BinaryWriter $fs
$w.Write([UInt16]0); $w.Write([UInt16]1); $w.Write([UInt16]$resimler.Count)
$ofset = 6 + 16 * $resimler.Count
foreach ($r in $resimler) {
  $b = $r[0]; $veri = $r[1]
  $kenar = if ($b -ge 256) { 0 } else { $b }
  $w.Write([byte]$kenar); $w.Write([byte]$kenar); $w.Write([byte]0); $w.Write([byte]0)
  $w.Write([UInt16]1); $w.Write([UInt16]32)
  $w.Write([UInt32]$veri.Length); $w.Write([UInt32]$ofset)
  $ofset += $veri.Length
}
foreach ($r in $resimler) { $w.Write([byte[]]$r[1]) }
$w.Close()

$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
if (-not (Test-Path $csc)) { $csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework\v4.0.30319\csc.exe' }
if (-not (Test-Path $csc)) { throw '.NET Framework 4 derleyicisi (csc.exe) bulunamadi' }
$wpf = Join-Path (Split-Path -Parent $csc) 'WPF'
if (-not (Test-Path (Join-Path $wpf 'PresentationCore.dll'))) { throw 'WPF kutuphaneleri bulunamadi: ' + $wpf }
$exe = Join-Path $outDir 'EkranCastUSB.exe'
$kaynaklar = @(Get-ChildItem (Join-Path $win 'src') -Filter *.cs | ForEach-Object { $_.FullName }) + $surumYol
$csArgs = @(
  '/nologo', '/target:winexe', '/optimize+', '/codepage:65001', '/warn:4', '/warnaserror+',
  "/out:$exe",
  "/win32icon:$icoYol",
  "/win32manifest:$(Join-Path $win 'app.manifest')",
  "/resource:$(Join-Path $root 'pardus\bekle.html'),bekle.html",
  "/resource:$(Join-Path $root 'pardus\baglan.html'),baglan.html",
  "/resource:$(Join-Path $root 'pardus\qr.js'),qr.js",
  "/resource:$pngYol,ekrancast.png",
  '/r:System.dll', '/r:System.Core.dll', '/r:System.Drawing.dll', '/r:System.Windows.Forms.dll',
  '/r:System.Management.dll', '/r:System.IO.Compression.dll', '/r:System.IO.Compression.FileSystem.dll',
  '/unsafe', '/r:System.Xaml.dll', "/r:$wpf\PresentationCore.dll", "/r:$wpf\PresentationFramework.dll", "/r:$wpf\WindowsBase.dll"
) + $kaynaklar
& $csc @csArgs
if ($LASTEXITCODE -ne 0) { throw "Derleme basarisiz (kod $LASTEXITCODE)" }
Write-Output "Derlendi: $exe ($((Get-Item $exe).Length) bayt, surum $ver)"

# Paket: build\EkranCast_USB_Windows.zip
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zipPath = Join-Path $outDir 'EkranCast_USB_Windows.zip'
if (Test-Path $zipPath) { Remove-Item $zipPath -Force }
$zip = [System.IO.Compression.ZipFile]::Open($zipPath, 'Create')
try {
  [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $exe, 'EkranCast USB/EkranCastUSB.exe', 'Optimal') | Out-Null
  [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, (Join-Path $win 'BENIOKU.txt'), 'EkranCast USB/BENIOKU.txt', 'Optimal') | Out-Null
} finally {
  $zip.Dispose()
}
Write-Output "Paket: $zipPath ($((Get-Item $zipPath).Length) bayt)"
