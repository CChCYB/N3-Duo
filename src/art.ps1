param([Parameter(Mandatory)][string]$Destination)
$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Drawing
function New-DuoArt([int]$Width,[int]$Height,[bool]$Banner) {
    $bmp=[System.Drawing.Bitmap]::new($Width,$Height)
    $g=[System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode='AntiAlias'
    $g.TextRenderingHint='AntiAliasGridFit'
    $fg=[System.Drawing.SolidBrush]::new([Drawing.ColorTranslator]::FromHtml('#77EFCD'))
    $bg=[System.Drawing.SolidBrush]::new([Drawing.ColorTranslator]::FromHtml('#0F2131'))
    if ($Banner) { $g.Clear($bg.Color);$g.TranslateTransform(28,46);$k=88/128 }
    else { $k=$Width/128 }
    $g.ScaleTransform($k,$k)
    function Add-RoundedShape($Brush,[int]$X,[int]$Y,[int]$W,[int]$H,[int]$R) {
        $shape=[Drawing.Drawing2D.GraphicsPath]::new()
        $d=2*$R
        $shape.AddArc($X,$Y,$d,$d,180,90)
        $shape.AddArc(($X+$W-$d),$Y,$d,$d,270,90)
        $shape.AddArc(($X+$W-$d),($Y+$H-$d),$d,$d,0,90)
        $shape.AddArc($X,($Y+$H-$d),$d,$d,90,90)
        $shape.CloseFigure();$g.FillPath($Brush,$shape);$shape.Dispose()
    }
    Add-RoundedShape $fg 3 3 122 122 31
    Add-RoundedShape $bg 23 30 82 56 10
    Add-RoundedShape $fg 31 38 66 40 4
    Add-RoundedShape $bg 44 92 40 8 4
    if ($Banner) {
        $g.ResetTransform()
        $f=[Drawing.Font]::new('Microsoft YaHei',46,[Drawing.FontStyle]::Bold,[Drawing.GraphicsUnit]::Pixel)
        $g.DrawString('映页',$f,[Drawing.Brushes]::White,138,35);$f.Dispose()
        $f=[Drawing.Font]::new('Segoe UI',21,[Drawing.FontStyle]::Bold,[Drawing.GraphicsUnit]::Pixel)
        $g.DrawString('N 3   D U O',$f,$fg,144,105);$f.Dispose()
    }
    $fg.Dispose();$bg.Dispose();$g.Dispose()
    $bytes=[IO.MemoryStream]::new()
    $bmp.Save($bytes,[Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose();$out=$bytes.ToArray();$bytes.Dispose()
    return ,$out
}
$draw=Join-Path $Destination 'res\drawable-nodpi'
New-Item -Path $draw -ItemType Directory -Force | Out-Null
[IO.File]::WriteAllBytes("$draw\icon.png",(New-DuoArt 256 256 $false))
[IO.File]::WriteAllBytes("$draw\banner.png",(New-DuoArt 320 180 $true))
$sizes=@(16,24,32,48,64,128,256)
$writer=[IO.BinaryWriter]::new([IO.File]::Create("$Destination\app.ico"))
try {
    $writer.Write([uint16]0);$writer.Write([uint16]1);$writer.Write([uint16]$sizes.Count)
    $offset=6+16*$sizes.Count
    $img=@{}
    foreach($s in $sizes) {
        $img[$s]=New-DuoArt $s $s $false
        $writer.Write([byte]($s%256));$writer.Write([byte]($s%256))
        $writer.Write([uint16]0);$writer.Write([uint16]1);$writer.Write([uint16]32)
        $writer.Write([int]$img[$s].Length);$writer.Write([int]$offset)
        $offset+=$img[$s].Length
    }
    foreach($s in $sizes) {$writer.Write([byte[]]$img[$s])}
} finally { $writer.Dispose() }
