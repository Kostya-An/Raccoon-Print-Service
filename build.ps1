# Builds RaccoonPrintService.apk with the raw Android SDK tools (no Gradle needed).
# Usage:  powershell -ExecutionPolicy Bypass -File .\build.ps1
$ErrorActionPreference = "Stop"

$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $proj

$sdkCandidates = @()
foreach ($candidate in @($env:ANDROID_SDK_ROOT, $env:ANDROID_HOME, (Join-Path $env:LOCALAPPDATA "Android\Sdk"), "C:\Android\android-sdk")) {
    if ($candidate -and ($sdkCandidates -notcontains $candidate)) { $sdkCandidates += $candidate }
}
$sdk = $null
foreach ($candidate in $sdkCandidates) {
    if (Test-Path (Join-Path $candidate "platforms\android-30\android.jar")) {
        $sdk = $candidate
        break
    }
}
if (-not $sdk) {
    throw ("Android SDK with platforms\android-30\android.jar not found. Checked: {0}" -f ($sdkCandidates -join "; "))
}
$bt = Join-Path $sdk "build-tools\30.0.3"
$androidJar = Join-Path $sdk "platforms\android-30\android.jar"
$aapt = Join-Path $bt "aapt.exe"
$zipalign = Join-Path $bt "zipalign.exe"
$d8Jar = Join-Path $bt "lib\d8.jar"
$apksignerJar = Join-Path $bt "lib\apksigner.jar"
# The .bat wrappers of build-tools 30 use -Djava.ext.dirs, removed in JDK 17+, so call the jars directly.
foreach ($tool in @($androidJar, $aapt, $zipalign, $d8Jar, $apksignerJar)) {
    if (-not (Test-Path $tool)) { throw "Missing build tool: $tool" }
}

# d8 from build-tools 30 crashes on anonymous classes produced by javac 17/21,
# while javac 8 output dexes fine.  Prefer a JDK 8: JAVA_HOME if it points to
# JDK 8 (e.g. CI setup-java), otherwise an installed JDK 8 in Program Files.
$javac = "javac"
$java = "java"
$jar = "jar"
$keytool = "keytool"
$jdk8 = $null
if ($env:JAVA_HOME) {
    $jh = $env:JAVA_HOME
    if ((Test-Path (Join-Path $jh "bin\javac.exe")) -and
        ($jh -match '1\.8|jdk8|jdk-8|8\.0')) {
        $jdk8 = $jh
    }
}
if (-not $jdk8) {
    $found = Get-ChildItem "C:\Program Files\Java" -Directory -Filter "jdk1.8*" -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($found) { $jdk8 = $found.FullName }
}
if ($jdk8) {
    $javac = Join-Path $jdk8 "bin\javac.exe"
    $java = Join-Path $jdk8 "bin\java.exe"
    $jar = Join-Path $jdk8 "bin\jar.exe"
    $keytool = Join-Path $jdk8 "bin\keytool.exe"
}
Write-Host ("Using SDK: {0}" -f $sdk)
Write-Host ("Using javac: {0}" -f $javac)

$build = Join-Path $proj "build"
if (Test-Path $build) { Remove-Item -Recurse -Force $build }
$gen = Join-Path $build "gen"
$classes = Join-Path $build "classes"
$dex = Join-Path $build "dex"
$resApk = Join-Path $build "resources.apk"
$classesJar = Join-Path $build "classes.jar"
$alignedApk = Join-Path $build "app-aligned.apk"
$outApk = Join-Path $proj "RaccoonPrintService.apk"
# Optional release signing via environment:
#   RACCOON_KEYSTORE, RACCOON_KEY_ALIAS, RACCOON_KEYSTORE_PASS, RACCOON_KEY_PASS
$customKeystore = $env:RACCOON_KEYSTORE
$keystore = if ($customKeystore) { $customKeystore } else { Join-Path $proj "raccoon-debug.keystore" }
$keyAlias = if ($env:RACCOON_KEY_ALIAS) { $env:RACCOON_KEY_ALIAS } else { "raccoon" }
$storePass = if ($env:RACCOON_KEYSTORE_PASS) { $env:RACCOON_KEYSTORE_PASS } else { "android" }
$keyPass = if ($env:RACCOON_KEY_PASS) { $env:RACCOON_KEY_PASS } else { $storePass }
New-Item -ItemType Directory -Force -Path $gen, $classes, $dex | Out-Null

Write-Host "[1/6] aapt: compiling resources and AndroidManifest.xml"
& $aapt package -f -m -J $gen -M (Join-Path $proj "AndroidManifest.xml") -S (Join-Path $proj "res") -I $androidJar -F $resApk
if ($LASTEXITCODE -ne 0) { throw "aapt failed" }

Write-Host "[2/6] javac: compiling Java sources"
$sources = @(Get-ChildItem -Recurse -File (Join-Path $proj "src"), $gen -Filter *.java | ForEach-Object { $_.FullName })
$argfile = Join-Path $build "sources.txt"
Set-Content -Path $argfile -Encoding ASCII -Value ($sources | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' })
& $javac -source 8 -target 8 -encoding UTF-8 -Xlint:-options -bootclasspath $androidJar -d $classes "@$argfile"
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "[3/6] d8: converting bytecode to dex"
& $jar cf $classesJar -C $classes .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }
& $java -Xmx1024M -cp $d8Jar com.android.tools.r8.D8 --min-api 21 --lib $androidJar --output $dex $classesJar
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[4/6] packaging classes.dex"
Push-Location $dex
try {
    & $aapt add $resApk "classes.dex"
    if ($LASTEXITCODE -ne 0) { throw "aapt add failed" }
} finally {
    Pop-Location
}

Write-Host "[5/6] zipalign + signing"
& $zipalign -f 4 $resApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

if (-not (Test-Path $keystore)) {
    if ($customKeystore) { throw "Keystore not found: $keystore" }
    & $keytool -genkeypair -keystore $keystore -storepass $storePass -alias $keyAlias -keypass $keyPass `
        -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Raccoon Print Service, O=Raccoon, C=RU"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

if (Test-Path $outApk) { Remove-Item -Force $outApk }
& $java -jar $apksignerJar sign --ks $keystore --ks-key-alias $keyAlias `
    "--ks-pass=pass:$storePass" "--key-pass=pass:$keyPass" --out $outApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

Write-Host "[6/6] verifying APK"
& $java -jar $apksignerJar verify --verbose $outApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }
& $java -jar $apksignerJar verify --print-certs $outApk | Select-Object -First 3

$info = & $aapt dump badging $outApk | Select-Object -First 3
Write-Host $info
Write-Host ("APK ready: {0} ({1:N0} bytes)" -f $outApk, (Get-Item $outApk).Length)
