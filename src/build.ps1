# PowerShell 7 / Windows. Tool paths are relative to the isolated build directory.
param(
    [string]$Tools=(Join-Path $PSScriptRoot '..\.n3duo-build'),
    [ValidateSet('all','android','phone','pc')][string]$Target='all',
    [switch]$TestBuild,
    [string]$TestOutput='',
    [string]$Compiler='csc.exe'
)
$ErrorActionPreference='Stop'
$Tools=(Resolve-Path -LiteralPath $Tools).Path
$work=Join-Path $Tools ('build-'+[Guid]::NewGuid().ToString('N'))
if($TestOutput -and !$TestBuild) {throw 'TestOutput is only for isolated test builds'}
$dest=if($TestOutput){$TestOutput}elseif($TestBuild){ Join-Path $Tools 'testout' }else{ Split-Path $PSScriptRoot -Parent }
New-Item -Path $work,$dest -ItemType Directory -Force | Out-Null
function Invoke-BuildTool {
    $File=$args[0]
    $Options=$args[1..($args.Count-1)]
    & $File @Options
    if($LASTEXITCODE -ne 0) {throw "$File failed ($LASTEXITCODE)"}
}
& "$PSScriptRoot\art.ps1" -Destination $work
if($Target -ne 'pc') {
    $jdk=(Get-ChildItem -Path "$Tools\jdk" -Directory | Select-Object -First 1).FullName+'\bin'
    $android="$Tools\platform\android-35\android.jar"
    $bt="$Tools\tools\android-15"
    $rtc="$Tools\rtc"
    if((Get-FileHash -LiteralPath "$Tools\rtc.zip" -Algorithm SHA256).Hash -ne
        'A7FCE0BD117E52E7DCF5F89A8A706FF4B7C03FB54F496FB404A03F87B215E343') {throw 'Unexpected WebRTC archive'}
    New-Item -ItemType Directory -Path "$work\dex","$work\classes" | Out-Null
    Invoke-BuildTool "$bt\aapt2.exe" compile --dir "$work\res" -o "$work\res.zip"
    $module=if($Target -eq 'phone'){'phone'}else{'android'}
    $filename=if($Target -eq 'phone'){'N3Phone.apk'}else{'N3Receiver.apk'}
    Invoke-BuildTool "$bt\aapt2.exe" link -I $android --manifest "$PSScriptRoot\$module\AndroidManifest.xml" -o "$work\shell.apk" "$work\res.zip"
    $javaFiles=Get-ChildItem "$PSScriptRoot\$module\java","$PSScriptRoot\shared\java" -Recurse -Filter '*.java' | ForEach-Object {$_.FullName}
    Invoke-BuildTool "$jdk\javac.exe" '-J-Duser.language=en' --release 8 -encoding UTF-8 -classpath "$android;$rtc\classes.jar" -d "$work\classes" @javaFiles
    Invoke-BuildTool "$jdk\jar.exe" cf "$work\receiver.jar" -C "$work\classes" .
    Invoke-BuildTool "$jdk\java.exe" '-Xmx1024m' '-XX:ActiveProcessorCount=3' -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --lib $android --min-api 23 --release --output "$work\dex" "$work\receiver.jar" "$rtc\classes.jar"
    $apk=[IO.Compression.ZipFile]::Open("$work\shell.apk",[IO.Compression.ZipArchiveMode]::Update)
    try {
        function Add-ApkItem([string]$Path,[string]$Name) {
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apk,$Path,$Name,[IO.Compression.CompressionLevel]::Optimal) | Out-Null
        }
        Get-ChildItem "$work\dex" -Filter '*.dex' | ForEach-Object {Add-ApkItem $_.FullName $_.Name}
        $abis=if($TestBuild){@('x86_64')}else{@('arm64-v8a','armeabi-v7a')}
        $ndk=if($env:ANDROID_NDK_HOME){$env:ANDROID_NDK_HOME}else{"$Tools\android-ndk-r28c"}
        $clang=Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe'
        $clock=$Target -ne 'phone' -and (Test-Path -LiteralPath $clang)
        if($Target -ne 'phone' -and !$clock){Write-Warning 'No Android NDK. Display timestamps will be unavailable.'}
        $targets=@{'arm64-v8a'='aarch64-linux-android23';'armeabi-v7a'='armv7a-linux-androideabi23';'x86_64'='x86_64-linux-android23'}
        foreach ($abi in $abis) {
            if($clock){
                $lib="$work\$abi-n3time.so"
                $flags=@("--target=$($targets[$abi])",'-std=c11','-O2','-shared','-fPIC','-fvisibility=hidden',
                    '-fstack-protector-strong','-Wall','-Wextra','-Werror','-s',
                    '-Wl,-z,relro,-z,now,-z,max-page-size=16384,--no-undefined,--build-id=sha1,-soname,libn3time.so',
                    "$PSScriptRoot\android\native\present.c",'-lEGL','-o',$lib)
                Invoke-BuildTool $clang @flags
                Add-ApkItem $lib "lib/$abi/libn3time.so"
            }
            Get-ChildItem "$rtc\jni\$abi" -Filter '*.so' | ForEach-Object {Add-ApkItem $_.FullName "lib/$abi/$($_.Name)"}
        }
        Add-ApkItem "$PSScriptRoot\NOTICE.txt" 'assets/NOTICE.txt'
        if($Target -ne 'phone'){
            foreach($file in 'plane.vert','sample.frag','external.frag','axis.frag','winner.frag','reduce.frag','estimate.frag','between.frag'){
                Add-ApkItem "$PSScriptRoot\android\motion\$file" "assets/motion/$file"
            }
        }
        if($Target -eq 'phone'){
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apk,"$PSScriptRoot\motion-4k24.mp4",'assets/motion.mp4',[IO.Compression.CompressionLevel]::NoCompression) | Out-Null
        }
    } finally { $apk.Dispose() }
    Invoke-BuildTool "$bt\zipalign.exe" -f -P 16 4 "$work\shell.apk" "$work\aligned.apk"
    $private=Join-Path $env:LOCALAPPDATA 'N3Duo\Signing'
    New-Item -Path $private -ItemType Directory -Force | Out-Null
    $p12="$private\N3Receiver.p12"
    $pass="$private\key.dpapi"
    try {
        if(!(Test-Path -LiteralPath $pass)) {
            if(Test-Path -LiteralPath $p12) {throw 'Signing passphrase is missing'}
            $bytes=[byte[]]::new(36)
            $rng=[Security.Cryptography.RandomNumberGenerator]::Create()
            $rng.GetBytes($bytes);$rng.Dispose()
            [IO.File]::WriteAllBytes($pass,[Security.Cryptography.ProtectedData]::Protect($bytes,$null,'CurrentUser'))
        }
        $env:N3_TEMP_STORE_PASS=[Convert]::ToBase64String([Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes($pass),$null,'CurrentUser'))
        if(!(Test-Path -LiteralPath $p12)) {
            Invoke-BuildTool "$jdk\keytool.exe" '-J-Duser.language=en' -genkeypair -keystore $p12 -storetype PKCS12 '-storepass:env' N3_TEMP_STORE_PASS -alias n3duo -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=N3 Duo Local'
        }
        Invoke-BuildTool "$jdk\java.exe" -jar "$bt\lib\apksigner.jar" sign --ks $p12 --ks-key-alias n3duo --ks-pass env:N3_TEMP_STORE_PASS --v4-signing-enabled false --out "$work\signed.apk" "$work\aligned.apk"
    } finally { [Environment]::SetEnvironmentVariable('N3_TEMP_STORE_PASS',$null,'Process') }
    Invoke-BuildTool "$bt\zipalign.exe" -c -P 16 4 "$work\signed.apk"
    Invoke-BuildTool "$jdk\java.exe" -jar "$bt\lib\apksigner.jar" verify --verbose --print-certs "$work\signed.apk"
    Copy-Item -LiteralPath "$work\signed.apk" -Destination "$dest\$filename" -Force
    Get-FileHash "$dest\$filename" -Algorithm SHA256
}
if($Target -eq 'all') {
    & "$PSScriptRoot\build.ps1" -Target phone -Tools $Tools -TestBuild:$TestBuild -TestOutput $TestOutput
}
if($Target -in 'all','pc') {
    if($Compiler -eq 'csc.exe'){
        $vswhere=Join-Path ([Environment]::GetFolderPath('ProgramFilesX86')) 'Microsoft Visual Studio\Installer\vswhere.exe'
        if(Test-Path -LiteralPath $vswhere){
            $roslyn=& $vswhere -latest -products '*' -find 'MSBuild\**\Bin\Roslyn\csc.exe' | Select-Object -First 1
            if($roslyn){$Compiler=$roslyn}
        }
    }
    $flags=@('/nologo','/target:winexe','/platform:anycpu','/optimize+','/deterministic+','/utf8output',
      '/codepage:65001','/r:System.Web.Extensions.dll','/r:System.Windows.Forms.dll','/r:System.Xml.dll',"/win32icon:$work\app.ico","/out:$work\N3Cast.exe")
    if($TestBuild){$flags+='/define:LOCAL_TEST'}
    foreach($item in 'index.html','pace.js','interactive.js','capture.js','app.js','style.css','test.html','test.css','test.js','cinema.html','cinema.js','encode.js','ts.js','phone.js','qrcode.js') {$flags+="/resource:$PSScriptRoot\web\$item,$item"}
    if(!(Test-Path -LiteralPath "$dest\N3Phone.apk")) {
        & "$PSScriptRoot\build.ps1" -Target phone -Tools $Tools -TestBuild:$TestBuild -TestOutput $TestOutput
    }
    if(!(Test-Path -LiteralPath "$dest\N3Receiver.apk")){
        & "$PSScriptRoot\build.ps1" -Target android -Tools $Tools -TestBuild:$TestBuild -TestOutput $TestOutput
    }
    $flags+="/resource:$dest\N3Phone.apk,N3Phone.apk"
    $flags+="/resource:$dest\N3Receiver.apk,N3Receiver.apk"
    $flags+="/resource:$PSScriptRoot\NOTICE.txt,NOTICE.txt"
    $flags+="/resource:$PSScriptRoot\motion-4k24.mp4,motion.mp4"
    $flags+="/resource:$PSScriptRoot\detail-4k24.mp4,detail.mp4"
    $flags+="/resource:$work\res\drawable-nodpi\icon.png,icon.png"
    $flags+="$PSScriptRoot\pc\Program.cs"
    $flags+="$PSScriptRoot\pc\Interactive.cs"
    $flags+="$PSScriptRoot\pc\Cinema.cs"
    $flags+="$PSScriptRoot\pc\Mp4Info.cs"
    $flags+="$PSScriptRoot\pc\Installer.cs"
    Invoke-BuildTool $Compiler @flags
    Copy-Item "$work\N3Cast.exe" "$dest\N3Cast.exe" -Force
    Get-FileHash "$dest\N3Cast.exe" -Algorithm SHA256
}
