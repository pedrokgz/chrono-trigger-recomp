<#
.SYNOPSIS
  Compila o core Snes9x 1.63 (libretro.so) e o wrapper JNI (libctnative.so) para Android.

.DESCRIPTION
  -CoreSrc: pasta "libretro" do codigo-fonte do Snes9x 1.63 (deve conter jni\Android.mk).
  -Ndk:     pasta do Android NDK r27 (ex.: 27.0.12077973).

  Saida:
    native\libs\<abi>\libretro.so      (core Snes9x, modulo "retro")
    native\jni_libs\<abi>\libctnative.so (wrapper JNI, modulo "ctnative")

  OBSERVACAO: o ndk-build falha se o caminho do NDK, do core ou do projeto tiver
  espacos. Use caminhos sem espacos ou junctions NTFS, por exemplo:
    cmd /c mklink /J C:\ndk27 "C:\caminho com espacos\ndk\27.0.12077973"
    cmd /c mklink /J C:\ctsrc "C:\caminho com espacos\snes9x\libretro"
#>
param(
    [Parameter(Mandatory = $true)][string]$CoreSrc,
    [Parameter(Mandatory = $true)][string]$Ndk,
    [string]$Abis = 'arm64-v8a armeabi-v7a x86_64',
    [string]$Platform = 'android-24',
    [int]$Jobs = 8
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.Encoding]::UTF8

$root = Split-Path -Parent $PSScriptRoot
$coreSrc = (Resolve-Path $CoreSrc).Path
$ndk = (Resolve-Path $Ndk).Path
$ndkBuild = Join-Path $ndk 'ndk-build.cmd'
if (-not (Test-Path $ndkBuild)) { throw "ndk-build.cmd nao encontrado em $ndk" }
if (-not (Test-Path (Join-Path $coreSrc 'jni\Android.mk'))) { throw "jni\Android.mk nao encontrado em $coreSrc (passe a pasta libretro do Snes9x)" }
if ($ndk -match '\s' -or $root -match '\s' -or $coreSrc -match '\s') {
    Write-Host 'ERRO: o ndk-build nao aceita espacos no caminho do NDK/core/projeto.'
    Write-Host 'Crie junctions NTFS (cmd /c mklink /J) para caminhos curtos e rode de novo.'
    exit 1
}

$bld = Join-Path $root 'build'
$nativeLibs = Join-Path $root 'native\libs'
$jniLibs = Join-Path $root 'native\jni_libs'
New-Item -ItemType Directory -Force "$bld\native-obj", "$bld\native-libs", "$bld\jni-obj", "$bld\jni-libs" | Out-Null

function Run-Ndk([string]$label, [string[]]$ndkArgs, [string]$log) {
    "[$(Get-Date -Format 'HH:mm:ss')] $label" | Set-Content -Path $log -Encoding UTF8
    $oldEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & $ndkBuild @ndkArgs *>> $log
    $code = $LASTEXITCODE
    $ErrorActionPreference = $oldEap
    "[$(Get-Date -Format 'HH:mm:ss')] $label exit=$code" | Add-Content -Path $log -Encoding UTF8
    if ($code -ne 0) {
        Get-Content $log -Tail 25 | ForEach-Object { "  $_" }
        throw "$label falhou (exit $code). Log completo: $log"
    }
}

# 1) core Snes9x (upstream: modulo "retro" -> libretro.so)
$coreArgs = @(
    '-C', $coreSrc,
    "NDK_PROJECT_PATH=$coreSrc",
    "NDK_OUT=$bld\native-obj",
    "NDK_LIBS_OUT=$bld\native-libs",
    "APP_ABI=$Abis",
    "APP_PLATFORM=$Platform",
    'APP_SHORT_COMMANDS=false',
    "-j$Jobs"
)
Run-Ndk 'core Snes9x (libretro.so)' $coreArgs "$bld\core_build.log"

# 2) wrapper JNI (app/jni -> libctnative.so)
$jniPath = Join-Path $root 'app\jni'
$jniArgs = @(
    '-C', $jniPath,
    "NDK_PROJECT_PATH=$jniPath",
    "NDK_APPLICATION_MK=$jniPath\Application.mk",
    "APP_BUILD_SCRIPT=$jniPath\Android.mk",
    "NDK_OUT=$bld\jni-obj",
    "NDK_LIBS_OUT=$bld\jni-libs",
    "APP_ABI=$Abis",
    "APP_PLATFORM=$Platform",
    'APP_SHORT_COMMANDS=false',
    "-j$Jobs"
)
Run-Ndk 'wrapper JNI (libctnative.so)' $jniArgs "$bld\jni_build.log"

# 3) copiar para native/
$oldEap = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
$failed = $false
foreach ($abi in ($Abis -split '\s+')) {
    if (-not $abi) { continue }
    $coreOut = Join-Path $bld "native-libs\$abi\libretro.so"
    $jniOut = Join-Path $bld "jni-libs\$abi\libctnative.so"
    if (-not (Test-Path $coreOut)) { Write-Host "ERRO: nao gerado: $coreOut"; $failed = $true; continue }
    if (-not (Test-Path $jniOut)) { Write-Host "ERRO: nao gerado: $jniOut"; $failed = $true; continue }
    New-Item -ItemType Directory -Force "$nativeLibs\$abi", "$jniLibs\$abi" | Out-Null
    Copy-Item $coreOut "$nativeLibs\$abi\libretro.so" -Force
    Copy-Item $jniOut "$jniLibs\$abi\libctnative.so" -Force
    Write-Host "  native\libs\$abi\libretro.so  $((Get-Item "$nativeLibs\$abi\libretro.so").Length) bytes"
    Write-Host "  native\jni_libs\$abi\libctnative.so  $((Get-Item "$jniLibs\$abi\libctnative.so").Length) bytes"
}
$ErrorActionPreference = $oldEap
if ($failed) { throw 'Uma ou mais ABIs nao foram geradas.' }
Write-Host 'OK'
