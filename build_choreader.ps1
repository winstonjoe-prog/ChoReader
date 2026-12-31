param(
    [string]$OutApk = "",
    [string]$JdkBin = "",
    [string]$BuildTools = "",
    [string]$AndroidJar = "",
    [string]$Keystore = "",
    [string]$KeyAlias = "",
    [string]$StorePass = "",
    [string]$KeyPass = ""
)

$ErrorActionPreference = 'Stop'
$proj = Split-Path -Parent $MyInvocation.MyCommand.Path

# Load optional local keystore.properties (ignored by Git)
$propsFile = Join-Path $proj "keystore.properties"
if (Test-Path $propsFile) {
    Get-Content $propsFile -Encoding UTF8 | ForEach-Object {
        $line = $_.Trim()
        if ($line -and -not $line.StartsWith("#") -and $line.Contains("=")) {
            $kv = $line.Split("=", 2)
            $k = $kv[0].Trim()
            $v = $kv[1].Trim()
            if ($k -eq "keystorePath" -and -not $Keystore) { $Keystore = $v }
            elseif ($k -eq "keyAlias" -and -not $KeyAlias) { $KeyAlias = $v }
            elseif ($k -eq "storePassword" -and -not $StorePass) { $StorePass = $v }
            elseif ($k -eq "keyPassword" -and -not $KeyPass) { $KeyPass = $v }
        }
    }
}

# Environment variable fallbacks
if (-not $Keystore)  { $Keystore  = $env:CHOREADER_KEYSTORE }
if (-not $KeyAlias)  { $KeyAlias  = $env:CHOREADER_KEY_ALIAS }
if (-not $StorePass) { $StorePass = $env:CHOREADER_STORE_PASS }
if (-not $KeyPass)   { $KeyPass   = $env:CHOREADER_KEY_PASS }
if (-not $KeyPass)   { $KeyPass   = $StorePass }

# Auto-resolve JDK & Android SDK paths if omitted
if (-not $JdkBin) {
    if ($env:JAVA_HOME) { $JdkBin = Join-Path $env:JAVA_HOME "bin" }
    else { throw "Please specify -JdkBin or set JAVA_HOME." }
}
$sdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "" }
if (-not $BuildTools) {
    if ($sdkRoot) {
        $bt = Get-ChildItem (Join-Path $sdkRoot "build-tools") -Directory | Sort-Object Name -Descending | Select-Object -First 1
        if ($bt) { $BuildTools = $bt.FullName }
    }
    if (-not $BuildTools) { throw "Please specify -BuildTools or set ANDROID_HOME." }
}
if (-not $AndroidJar) {
    if ($sdkRoot) {
        $plat = Get-ChildItem (Join-Path $sdkRoot "platforms") -Directory | Sort-Object Name -Descending | Select-Object -First 1
        if ($plat) { $AndroidJar = Join-Path $plat.FullName "android.jar" }
    }
    if (-not $AndroidJar) { throw "Please specify -AndroidJar or set ANDROID_HOME." }
}

if (-not $Keystore) {
    throw "No signing keystore configured. Copy keystore.properties.example to keystore.properties or pass -Keystore / -KeyAlias / -StorePass."
}
if (-not [System.IO.Path]::IsPathRooted($Keystore)) {
    $Keystore = Join-Path $proj $Keystore
}
if (-not (Test-Path $Keystore)) {
    throw "Keystore file not found: $Keystore"
}
if (-not $KeyAlias -or -not $StorePass) {
    throw "Please set keyAlias and storePassword in keystore.properties or via parameters."
}

[xml]$manifest = Get-Content "$proj\AndroidManifest.xml" -Encoding UTF8
$verName = $manifest.manifest.versionName
if (-not $OutApk) {
    $OutApk = Join-Path $proj ("ChoReader-v" + $verName + ".apk")
}

$build = Join-Path $env:TEMP ("choreader_build_" + [DateTime]::Now.ToString("yyyyMMdd_HHmmss"))
New-Item -ItemType Directory -Path "$build\gen", "$build\cls", "$build\dex" | Out-Null

try {
    & "$BuildTools\aapt2.exe" compile --dir "$proj\res" -o "$build\res.zip"
    if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

    & "$BuildTools\aapt2.exe" link -o "$build\base.apk" -I $AndroidJar `
        --manifest "$proj\AndroidManifest.xml" --java "$build\gen" `
        --min-sdk-version 26 --target-sdk-version 29 "$build\res.zip"
    if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

    $javaFiles = @(Get-ChildItem "$proj\src" -Filter *.java -Recurse | ForEach-Object { $_.FullName })
    $javaFiles += @(Get-ChildItem "$build\gen" -Filter *.java -Recurse | ForEach-Object { $_.FullName })

    & "$JdkBin\javac.exe" -source 8 -target 8 -encoding UTF-8 -classpath $AndroidJar -d "$build\cls" @javaFiles
    if ($LASTEXITCODE -ne 0) { throw "javac failed" }

    $classFiles = @(Get-ChildItem "$build\cls" -Filter *.class -Recurse | ForEach-Object { $_.FullName })
    & "$JdkBin\java.exe" -cp "$BuildTools\lib\d8.jar" com.android.tools.r8.D8 `
        --min-api 26 --lib $AndroidJar --output "$build\dex" @classFiles
    if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

    Add-Type -AssemblyName System.IO.Compression
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::Open("$build\base.apk", [System.IO.Compression.ZipArchiveMode]::Update)
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $zip, "$build\dex\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal
    ) | Out-Null
    $zip.Dispose()

    & "$BuildTools\zipalign.exe" -f -p 4 "$build\base.apk" "$build\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

    & "$JdkBin\java.exe" -jar "$BuildTools\lib\apksigner.jar" sign `
        --ks $Keystore --ks-key-alias $KeyAlias `
        --ks-pass "pass:$StorePass" --key-pass "pass:$KeyPass" `
        --out $OutApk "$build\aligned.apk"
    if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

    & "$JdkBin\java.exe" -jar "$BuildTools\lib\apksigner.jar" verify --verbose $OutApk
    if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

    Write-Host "Build succeeded: $OutApk"
} finally {
    if (Test-Path $build) { Remove-Item $build -Recurse -Force -ErrorAction SilentlyContinue }
}
