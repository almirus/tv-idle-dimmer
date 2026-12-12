$ErrorActionPreference = 'Stop'

$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA/Android/Sdk" }
$android = "$sdk/platforms/android-34/android.jar"
$tools = "$sdk/build-tools/35.0.0"
$out = Join-Path $PSScriptRoot 'build'
$classes = "$out/classes"
New-Item -ItemType Directory -Force $classes | Out-Null

function Invoke-BuildTool($Tool, $Arguments) {
    & $Tool @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Tool failed with exit code $LASTEXITCODE" }
}

$key = "$out/debug.keystore"
if (!(Test-Path -LiteralPath $key)) {
    Invoke-BuildTool keytool @('-genkeypair', '-keystore', $key, '-storepass', 'android',
        '-keypass', 'android', '-alias', 'androiddebugkey', '-dname', 'CN=Android Debug',
        '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000')
}

Invoke-BuildTool javac @('--release', '8', '-encoding', 'UTF-8', '-classpath', $android,
    '-d', $classes, "$PSScriptRoot/src/OverlayService.java")
Invoke-BuildTool jar @('--create', '--file', "$out/classes.jar", '-C', $classes, '.')
Invoke-BuildTool "$tools/d8.bat" @('--lib', $android, '--min-api', '30', '--output', $out,
    "$out/classes.jar")
Invoke-BuildTool "$tools/aapt2.exe" @('compile', '--dir', "$PSScriptRoot/res",
    '-o', "$out/resources.zip")
Invoke-BuildTool "$tools/aapt2.exe" @('link', '-I', $android, '--manifest',
    "$PSScriptRoot/AndroidManifest.xml",
    '-o', "$out/unsigned.apk", "$out/resources.zip")
Add-Type -AssemblyName System.IO.Compression.FileSystem
$apk = [IO.Compression.ZipFile]::Open("$out/unsigned.apk", 'Update')
try {
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $apk, "$out/classes.dex", 'classes.dex') | Out-Null
} finally {
    $apk.Dispose()
}
Invoke-BuildTool "$tools/zipalign.exe" @('-f', '4', "$out/unsigned.apk", "$out/aligned.apk")
Invoke-BuildTool "$tools/apksigner.bat" @('sign', '--ks', $key, '--ks-pass', 'pass:android',
    '--out', "$out/youtube-overlay.apk", "$out/aligned.apk")
Invoke-BuildTool "$tools/apksigner.bat" @('verify', "$out/youtube-overlay.apk")
