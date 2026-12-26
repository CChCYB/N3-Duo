# Rebuild the original 4K resolution chart on Windows. No media input or network.
param([Parameter(Mandatory)][string]$Destination)
$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Drawing
New-Item -ItemType Directory -Path $Destination -Force|Out-Null
$dir=(Resolve-Path -LiteralPath $Destination).Path
function New-DuoInk([string]$Rgb){return [Drawing.SolidBrush]::new([Drawing.ColorTranslator]::FromHtml($Rgb))}
$navy=New-DuoInk '#0A1929'
$panel=New-DuoInk '#142C40'
$gray=New-DuoInk '#AEC7D4'
$accent=New-DuoInk '#73E6C5'
$white=New-DuoInk '#F6FBFF'
$black=New-DuoInk '#0B1621'
$paper=New-DuoInk '#F6F7F8'
function Write-ChartLabel($G,$Value,[int]$X,[int]$Y,[int]$Size,$Ink,[bool]$Bold=$false,[string]$Family='Microsoft YaHei'){
    $style=if($Bold){[Drawing.FontStyle]::Bold}else{[Drawing.FontStyle]::Regular}
    $font=[Drawing.Font]::new($Family,$Size,$style,[Drawing.GraphicsUnit]::Pixel)
    $G.DrawString([string]$Value,$font,$Ink,[single]$X,[single]$Y,[Drawing.StringFormat]::GenericTypographic)
    $font.Dispose()
}
function New-DuoChartGraphics($Bitmap){
    $g=[Drawing.Graphics]::FromImage($Bitmap)
    $g.TextRenderingHint='AntiAliasGridFit'
    $g.SmoothingMode='None'
    return $g
}
# Generate two sampling paths from the same pattern in the 3840×2160 raster.
$pattern=[Drawing.Bitmap]::new(1560,1256)
$g=New-DuoChartGraphics $pattern
$g.Clear($paper.Color)
for($k=1;$k -le 4;$k++){
    $x=48+($k-1)*374
    Write-ChartLabel $g "$k px" $x 38 38 $black $true 'Segoe UI'
    for($i=0;$i -lt 340;$i+=2*$k){$g.FillRectangle([Drawing.Brushes]::Black,($x+$i),110,$k,216)}
    for($i=0;$i -lt 200;$i+=2*$k){$g.FillRectangle([Drawing.Brushes]::Black,$x,(342+$i),340,$k)}
}
$g.FillRectangle($black,48,584,1464,2)
Write-ChartLabel $g '细节   /   Detail' 48 641 48 $black $true
$words='投影清晰度  0123456789   N3  AaBbCc'
$y=747
foreach($size in 43,34,26,20,16,12){
    Write-ChartLabel $g "$size px" 48 ($y+3) 26 $black $false 'Segoe UI'
    Write-ChartLabel $g $words 195 $y $size $black
    $y+=75
}
$g.SmoothingMode='AntiAlias'
for($i=0;$i -lt 160;$i++){
    $g.FillPie([Drawing.Brushes]::Black,974,654,528,528,([single]($i*2.25)),[single]1.125)
}
$g.Dispose()
function Get-ChartScale($InputPattern,$W,$H){
    $scaled=[Drawing.Bitmap]::new($W,$H)
    $g=New-DuoChartGraphics $scaled
    $g.Clear($paper.Color);$g.InterpolationMode='HighQualityBicubic';$g.PixelOffsetMode='Half'
    $g.DrawImage($InputPattern,0,0,$W,$H);$g.Dispose()
    return $scaled
}
$half=Get-ChartScale $pattern 780 628
$restored=Get-ChartScale $half 1560 1256
for($section=1;$section -le 2;$section++){
    $chart=[Drawing.Bitmap]::new(3840,2160)
    $g=New-DuoChartGraphics $chart
    $g.Clear($navy.Color)
    $g.FillRectangle($accent,156,134,12,91)
    Write-ChartLabel $g '映页   /   4K 清晰度对照' 212 120 83 $white $true
    Write-ChartLabel $g '3840 × 2160     ·     24 fps' 2648 147 51 $gray $false 'Segoe UI'
    Write-ChartLabel $g "0$section   /   02" 3442 146 51 $accent $true 'Segoe UI'
    for($side=0;$side -lt 2;$side++){
        $x=156+1848*$side
        $native=($side+$section)%2 -eq 1
        $g.FillRectangle($panel,$x,332,1680,1536)
        $title=if($native){'原生 4K'}else{'1080p 放大'}
        $format=if($native){'保留原始像素'}else{'先将宽和高各缩小一半，再放大'}
        Write-ChartLabel $g $title ($x+60) 388 73 $white $true
        Write-ChartLabel $g $format ($x+610) 421 40 $gray
        if($native){$g.DrawImageUnscaled($pattern,($x+60),552)}
        else{$g.DrawImageUnscaled($restored,($x+60),552)}
    }
    Write-ChartLabel $g '观察 1 px 细线、小字和圆心。' 156 1955 52 $accent $true
    Write-ChartLabel $g '两侧每 8 秒互换位置，可对比左右对焦差异。' 1230 1961 46 $white
    $chart.Save("$dir\side$section.png",[Drawing.Imaging.ImageFormat]::Png)
    $g.Dispose();$chart.Dispose()
}
$half.Dispose();$pattern.Dispose();$restored.Dispose()
foreach($brush in $navy,$panel,$gray,$accent,$white,$black,$paper){$brush.Dispose()}
# Static intervals. Each image is encoded for 8 seconds. No audio.
& ffmpeg.exe -nostdin -y -hide_banner -loglevel error -framerate 1/8 -start_number 1 -i "$dir\side%d.png" -vf 'fps=24,scale=out_color_matrix=bt709,format=yuv420p' -frames:v 384 -c:v libx264 -threads 4 -preset veryfast -tune stillimage -profile:v high -level:v 5.1 -crf 9 -g 192 -keyint_min 192 -sc_threshold 0 -bf 0 -color_primaries bt709 -colorspace bt709 -color_trc bt709 -movflags +faststart -an "$dir\detail-4k24.mp4"
if($LASTEXITCODE){throw 'Unable to encode chart'}
Get-Item -LiteralPath "$dir\detail-4k24.mp4" | Select-Object Name,Length
