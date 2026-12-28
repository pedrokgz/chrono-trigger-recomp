<#
.SYNOPSIS
  Compila e assina o ChronoTrigger.apk a partir de app/ e native/.

.DESCRIPTION
  Requer:
    - JDK 17+ (javac, keytool) - testado com Temurin 25
    - Android SDK com platforms;android-34 e build-tools;34.0.0
    - Bibliotecas nativas em native\libs\<abi>\libretro.so e
      native\jni_libs\<abi>\libctnative.so (geradas por scripts\build_core.ps1)
    - ROMs em app\assets\ptbr e app\assets\en (veja app\assets\README.md)

  Saida: build\ChronoTrigger.apk
#>
param(
    [string]$Jdk = $env:JAVA_HOME,
    [string]$Sdk = $(if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }),
    [string]$BuildTools = '34.0.0',
    [string]$Platform = 'android-34',
    [int]$VersionCode = 1,
    [string]$VersionName = '1.0',
    [string]$Keystore = '',
    [string]$KeystorePass = 'android',
    [string]$KeyAlias = 'ct'
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.Encoding]::UTF8

$root = Split-Path -Parent $PSScriptRoot
$app = Join-Path $root 'app'
$bld = Join-Path $root 'build'
$nativeLibs = Join-Path $root 'native\libs'
$jniLibs = Join-Path $root 'native\jni_libs'
$bt = Join-Path $Sdk "build-tools\$BuildTools"
$androidJar = Join-Path $Sdk "platforms\$Platform\android.jar"
$abis = @('arm64-v8a', 'armeabi-v7a', 'x86_64')

function Step([string]$m) { "[$(Get-Date -Format 'HH:mm:ss')] $m" }

# ---- localizar JDK ----
if (-not $Jdk -or -not (Test-Path (Join-Path $Jdk 'bin\javac.exe'))) {
    $cand = Get-ChildItem 'C:\Program Files\Eclipse Adoptium', 'C:\Program Files\Java', 'C:\Program Files\Microsoft' -Directory -Filter 'jdk*' -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | Select-Object -First 1
    if ($cand) { $Jdk = $cand.FullName }
}
if (-not $Jdk -or -not (Test-Path (Join-Path $Jdk 'bin\javac.exe'))) {
    throw "JDK nao encontrado. Passe -Jdk 'C:\caminho\do\jdk' ou defina a variavel JAVA_HOME."
}
$env:JAVA_HOME = $Jdk
$env:PATH = (Join-Path $Jdk 'bin') + ';' + $env:PATH

# ---- verificar SDK / ferramentas ----
$apiLevel = $Platform -replace '^android-', ''
if (-not (Test-Path $androidJar)) { throw "android.jar nao encontrado: $androidJar (instale platforms;android-$apiLevel)" }
foreach ($tool in 'aapt2.exe', 'zipalign.exe', 'apksigner.bat', 'd8.bat') {
    if (-not (Test-Path (Join-Path $bt $tool))) { throw "Ferramenta nao encontrada: $(Join-Path $bt $tool) (instale build-tools;$BuildTools)" }
}

# ---- assets obrigatorios ----
$assetRoot = Join-Path $app 'assets'
foreach ($lang in @('ptbr', 'en')) {
    $rom = Join-Path $assetRoot "$lang\Chrono Trigger (USA).sfc"
    if (-not (Test-Path $rom)) {
        throw "ROM ausente: $rom. Copie sua ROM (obtida legalmente) para esse caminho. Veja app\assets\README.md."
    }
}
$saveAsset = Join-Path $assetRoot 'saves\Chrono Trigger (USA).srm'
if (-not (Test-Path $saveAsset)) {
    New-Item -ItemType Directory -Force (Split-Path $saveAsset -Parent) | Out-Null
    [IO.File]::WriteAllBytes($saveAsset, (New-Object byte[] 8192))
    Step "save ausente: criado save vazio de 8192 bytes em $saveAsset"
}

# ---- bibliotecas nativas obrigatorias ----
foreach ($abi in $abis) {
    foreach ($lib in @(@('libretro.so', (Join-Path $nativeLibs "$abi\libretro.so")), @('libctnative.so', (Join-Path $jniLibs "$abi\libctnative.so")))) {
        if (-not (Test-Path $lib[1])) { throw "Biblioteca nativa ausente: $($lib[1]). Rode scripts\build_core.ps1 primeiro." }
    }
}

if (Test-Path $bld) { Remove-Item $bld -Recurse -Force }
New-Item -ItemType Directory -Force "$bld\gen", "$bld\classes", "$bld\dex" | Out-Null
Push-Location $root
try {
    Step 'aapt2 compile'
    & "$bt\aapt2.exe" compile --dir "$app\res" -o "$bld\res.zip"
    if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

    Step 'aapt2 link'
    # Obs.: os assets NAO sao adicionados com -A porque o aapt2 do Windows grava
    # os caminhos com contrabarra (assets\ptbr\...), o que quebra o AssetManager.
    # Eles sao inseridos manualmente no ZIP mais abaixo, com barras normais.
    & "$bt\aapt2.exe" link -o "$bld\base.apk" -I $androidJar --manifest "$app\AndroidManifest.xml" -R "$bld\res.zip" --java "$bld\gen" --min-sdk-version 24 --target-sdk-version 34 --version-code $VersionCode --version-name $VersionName --auto-add-overlay
    if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

    Step 'javac'
    $srcs = @()
    $srcs += (Get-ChildItem "$app\java" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
    $srcs += (Get-ChildItem "$bld\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
    & "$Jdk\bin\javac.exe" -encoding UTF-8 --release 8 -Xlint:-options -classpath $androidJar -d "$bld\classes" $srcs
    if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
    $classes = @(Get-ChildItem "$bld\classes" -Recurse -Filter *.class | ForEach-Object { $_.FullName })

    Step 'd8'
    & "$bt\d8.bat" --release --lib $androidJar --min-api 24 --output "$bld\dex" $classes
    if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

    Step 'empacotando (dex + assets + bibliotecas nativas)'
    Copy-Item "$bld\base.apk" "$bld\unsigned.apk" -Force
    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::Open("$bld\unsigned.apk", [System.IO.Compression.ZipArchiveMode]::Update)
    try {
        $dex = $zip.CreateEntry('classes.dex', [System.IO.Compression.CompressionLevel]::Optimal)
        $s = $dex.Open()
        $bytes = [IO.File]::ReadAllBytes("$bld\dex\classes.dex")
        $s.Write($bytes, 0, $bytes.Length)
        $s.Close()

        foreach ($f in (Get-ChildItem $assetRoot -Recurse -File)) {
            $rel = 'assets/' + $f.FullName.Substring($assetRoot.Length + 1).Replace('\', '/')
            if ($rel -match '^assets/(README|LEIA-ME)') { continue }
            $entry = $zip.CreateEntry($rel, [System.IO.Compression.CompressionLevel]::Optimal)
            $s = $entry.Open()
            $bytes = [IO.File]::ReadAllBytes($f.FullName)
            $s.Write($bytes, 0, $bytes.Length)
            $s.Close()
            "  $rel $($bytes.Length)"
        }

        foreach ($abi in $abis) {
            foreach ($so in @('libretro.so', 'libctnative.so')) {
                $libRoot = if ($so -eq 'libctnative.so') { $jniLibs } else { $nativeLibs }
                $src = Join-Path $libRoot "$abi\$so"
                $entry = $zip.CreateEntry("lib/$abi/$so", [System.IO.Compression.CompressionLevel]::NoCompression)
                $s = $entry.Open()
                $bytes = [IO.File]::ReadAllBytes($src)
                $s.Write($bytes, 0, $bytes.Length)
                $s.Close()
                "  lib/$abi/$so $($bytes.Length)"
            }
        }
    } finally {
        $zip.Dispose()
    }

    Step 'zipalign'
    & "$bt\zipalign.exe" -p -f 4 "$bld\unsigned.apk" "$bld\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

    Step 'assinatura'
    if (-not $Keystore) { $Keystore = Join-Path $root 'keystore\ct-release.keystore' }
    if (-not (Test-Path $Keystore)) {
        New-Item -ItemType Directory -Force (Split-Path $Keystore -Parent) | Out-Null
        Step 'gerando nova keystore (guarde este arquivo: ele e necessario para atualizar o app depois)'
        $oldEap = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        & "$Jdk\bin\keytool.exe" -genkeypair -keystore $Keystore -storetype PKCS12 -storepass $KeystorePass -keypass $KeystorePass -alias $KeyAlias -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Chrono Trigger Mobile, O=Chrono Trigger, C=BR' 2>&1 | ForEach-Object { "  $_" }
        $code = $LASTEXITCODE
        $ErrorActionPreference = $oldEap
        if ($code -ne 0) { throw 'keytool failed' }
    }

    $oldEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & "$bt\apksigner.bat" sign --ks $Keystore --ks-pass "pass:$KeystorePass" --key-pass "pass:$KeystorePass" --v1-signing-enabled true --v2-signing-enabled true --out "$bld\ChronoTrigger.apk" "$bld\aligned.apk" 2>&1 | ForEach-Object { "  $_" }
    $code = $LASTEXITCODE
    $ErrorActionPreference = $oldEap
    if ($code -ne 0) { throw 'apksigner sign failed' }

    Step 'verificando assinatura'
    $oldEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & "$bt\apksigner.bat" verify --verbose --print-certs "$bld\ChronoTrigger.apk" 2>&1 | ForEach-Object { "  $_" }
    $code = $LASTEXITCODE
    $ErrorActionPreference = $oldEap
    if ($code -ne 0) { throw 'apksigner verify failed' }

    & "$bt\aapt2.exe" dump badging "$bld\ChronoTrigger.apk" | Select-Object -First 8
    Step "APK: $((Get-Item "$bld\ChronoTrigger.apk").Length) bytes -> $bld\ChronoTrigger.apk"
    Step 'OK'
} finally {
    Pop-Location
}
