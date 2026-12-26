# Inspect only the two built-in clips and generated fixtures. No player or network.
param([string]$Tools=(Join-Path $PSScriptRoot '..\..\.n3duo-build'),[switch]$WithFFmpeg)
$ErrorActionPreference='Stop'
$file=Join-Path $Tools 'testout\N3Cast.exe'
$asm=[Reflection.Assembly]::Load([IO.File]::ReadAllBytes((Resolve-Path -LiteralPath $file).Path))
$read=$asm.GetType('N3Duo.Mp4Info').GetMethod('Describe',[Reflection.BindingFlags]'Static,Public')
function Assert-DuoClip([string]$Path,[int]$Width,[int]$Height,[double]$Seconds,[double]$Fps,[string]$Codec,[string]$Transfer=''){
    $before=(Get-FileHash -LiteralPath $Path).Hash
    $t=$read.Invoke($null,[object[]]@($Path))
    if(!$t -or $t.width -ne $Width -or $t.height -ne $Height -or $t.codec -cne $Codec -or
        [Math]::Abs($t.seconds-$Seconds) -gt .01 -or [Math]::Abs($t.fps-$Fps) -gt .001 -or
        $t.videoMbps -le 0 -or ($Transfer -and $t.transfer -cne $Transfer)){
        throw "Unexpected track $(ConvertTo-Json $t -Compress)"
    }
    if($before -cne (Get-FileHash -LiteralPath $Path).Hash){throw 'Original changed'}
    "PASS $Width x $Height $Codec $Fps fps $($t.videoMbps) Mbps $($t.transfer)"
}
Assert-DuoClip (Join-Path $PSScriptRoot '..\motion-4k24.mp4') 3840 2160 24 24 'H.264'
Assert-DuoClip (Join-Path $PSScriptRoot '..\detail-4k24.mp4') 3840 2160 16 24 'H.264'
$temp=[IO.Path]::Combine([IO.Path]::GetTempPath(),'DuoMeta-'+[Guid]::NewGuid().ToString('N')+'.mp4')
try {
    # Empty, truncated, invalid extended size, small box, runaway header stream.
    foreach($bytes in @([byte[]]@(),[byte[]](0,0,0,32,102,116,121,112),
            [byte[]](0,0,0,1,102,116,121,112,255,255,255,255,255,255,255,255),
            [byte[]](0,0,0,2,102,116,121,112),
            [byte[]]((0,0,0,8,102,114,101,101)*4200))){
        [IO.File]::WriteAllBytes($temp,$bytes)
        if($null -ne $read.Invoke($null,[object[]]@($temp))){throw 'Accepted invalid track'}
    }
    'PASS malformed and bounded metadata'
    if($WithFFmpeg){
        $lavfi='testsrc2=s=1280x720:r=30000/1001'
        & ffmpeg.exe -nostdin -y -loglevel error -f lavfi -i $lavfi -f lavfi -i 'anullsrc=r=48000:cl=stereo' -t 1.001 -map 1:a -map 0:v -c:a aac -vf 'setparams=color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc' -c:v libx265 -x265-params 'log-level=error:pools=2:frame-threads=1:colorprim=9:transfer=16:colormatrix=9' -tag:v hvc1 -preset ultrafast -color_primaries bt2020 -color_trc smpte2084 -colorspace bt2020nc -movflags +write_colr $temp
        if($LASTEXITCODE){throw 'Generate HEVC fixture'}
        Assert-DuoClip $temp 1280 720 1.001 29.97 'HEVC' 'PQ'
        & ffmpeg.exe -nostdin -y -loglevel error -f lavfi -i 'testsrc2=s=640x360:r=30' -f lavfi -i 'testsrc2=s=960x540:r=60' -t 1 -map 0:v -map 1:v -c:v libx264 -threads 2 -preset ultrafast -movflags +faststart $temp
        if($LASTEXITCODE){throw 'Generate two-track fixture'}
        Assert-DuoClip $temp 960 540 1 60 'H.264'
    }
}finally{
    if([IO.File]::Exists($temp)){Remove-Item -LiteralPath $temp}
}
