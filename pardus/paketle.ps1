# EkranCast USB Pardus paketini olusturur: build\EkranCast_USB_Pardus.zip
# .sh dosyalari Linux'ta calistirilabilir (755) izinle eklenir; satir sonlari LF olmalidir.
$ErrorActionPreference = 'Stop'
$src = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Split-Path -Parent $src
$outDir = Join-Path $root 'build'
New-Item -ItemType Directory -Force $outDir | Out-Null
$zipPath = Join-Path $outDir 'EkranCast_USB_Pardus.zip'
if (Test-Path $zipPath) { Remove-Item $zipPath -Force }

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$files = @('BENIOKU.txt', 'deneme.sh', 'kur.sh', 'kaldir.sh', 'ekrancast-usb.sh', 'ekrancast-kablosuz.py', 'ekrancast-tahta.py', 'ekrancast-goruntu.py', 'ekrancast_qr.py', 'baglan.html', 'qr.js', 'bt-usb-izni.sh', 'bekle.html', 'ekrancast.png')
$zip = [System.IO.Compression.ZipFile]::Open($zipPath, 'Create')
try {
  foreach ($f in $files) {
    $path = Join-Path $src $f
    $bytes = [IO.File]::ReadAllBytes($path)
    if (($f -like '*.sh' -or $f -like '*.py') -and ([Array]::IndexOf($bytes, [byte]13) -ge 0)) { throw "$f CRLF iceriyor; LF olmali" }
    $entry = $zip.CreateEntry("ekrancast-usb/$f", 'Optimal')
    $mode = if ($f -like '*.sh' -or $f -like '*.py') { 0x81ED } else { 0x81A4 } # 100755 / 100644
    $entry.ExternalAttributes = $mode -shl 16
    $s = $entry.Open()
    $s.Write($bytes, 0, $bytes.Length)
    $s.Dispose()
  }
} finally {
  $zip.Dispose()
}
Write-Output "Olusturuldu: $zipPath ($((Get-Item $zipPath).Length) bayt)"
