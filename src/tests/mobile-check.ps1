param([string]$Tools=(Join-Path $PSScriptRoot '..\..\.n3duo-build'))
$ErrorActionPreference='Stop'
$src=Split-Path $PSScriptRoot -Parent
$tools=(Resolve-Path -LiteralPath $Tools).Path
$jdk=(Get-ChildItem -Path "$tools\jdk" -Directory|Select-Object -First 1).FullName+'\bin'
$bin="$tools\mobile-tests"
New-Item -ItemType Directory -Path $bin -Force|Out-Null
$dir="$src\phone\java\local\n3duo\phone"
& "$jdk\javac.exe" --release 8 -encoding UTF-8 -d $bin "$dir\Quality.java" "$dir\SmoothRun.java" "$dir\RateHint.java" "$dir\FrameGate.java" "$dir\MobilePace.java" "$dir\PcmFrames.java" "$dir\MixHealth.java" "$dir\MixProbe.java" "$dir\SoundWindow.java" "$dir\PlaybackTone.java" "$src\shared\java\local\n3duo\shared\Wire.java" "$src\android\java\local\n3duo\receiver\RtcSound.java" "$src\android\java\local\n3duo\receiver\OutputClock.java" "$src\android\java\local\n3duo\receiver\DisplayFit.java" "$src\android\java\local\n3duo\receiver\MotionCadence.java" "$src\android\java\local\n3duo\receiver\MotionHealth.java" "$src\android\java\local\n3duo\receiver\MotionStats.java" "$PSScriptRoot\MobileChecks.java"
if($LASTEXITCODE){throw 'Compilation failed'}
& "$jdk\java.exe" -cp $bin local.n3duo.phone.MobileChecks
if($LASTEXITCODE){throw 'Mobile checks failed'}
