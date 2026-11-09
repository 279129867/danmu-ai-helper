# AI弹幕助手 · 手工打包脚本（不需要 Gradle / Android Studio）
# 用法： powershell -ExecutionPolicy Bypass -File .\tools\build.ps1
#
# 依赖： JDK 17 + Android SDK（platforms;android-34 与 build-tools;34.0.0）
# 默认路径： C:\AndroidBuild\jdk-17.0.2 与 C:\AndroidSdk

param(
    [string]$JdkRoot = "C:\AndroidBuild\jdk-17.0.2",
    [string]$SdkRoot = "C:\AndroidSdk",
    [string]$AppName  = "AI弹幕助手"
)

$ErrorActionPreference = "Stop"

$root      = Split-Path -Parent $PSScriptRoot
$app       = Join-Path $root "app"
$src       = Join-Path $app  "src\main"
$build     = Join-Path $root "build"
$btVer     = "34.0.0"
$bt        = Join-Path $SdkRoot "build-tools\$btVer"
$androidJar= Join-Path $SdkRoot "platforms\android-34\android.jar"

foreach ($p in @($JdkRoot, $SdkRoot, $androidJar, $bt)) {
    if (-not (Test-Path -LiteralPath $p)) { throw "缺少依赖：$p" }
}

$env:JAVA_HOME = $JdkRoot
$env:Path = "$JdkRoot\bin;$bt;$env:Path"

if (Test-Path -LiteralPath $build) { Remove-Item -LiteralPath $build -Recurse -Force }
New-Item -ItemType Directory -Force -Path $build | Out-Null
New-Item -ItemType Directory -Force -Path "$build\gen" | Out-Null
New-Item -ItemType Directory -Force -Path "$build\classes" | Out-Null
New-Item -ItemType Directory -Force -Path "$build\dex" | Out-Null

$MANIFEST  = Join-Path $src "AndroidManifest.xml"
$RES       = Join-Path $src "res"
$JAVA_SRC  = Join-Path $src "java"

# 1) 生成带 package 属性的临时清单（aapt2 必须要有 package）
$manifest = Get-Content -LiteralPath $MANIFEST -Raw -Encoding UTF8
if (-not $manifest.Contains('package="com.danmu.aihelper"')) {
    $manifest = $manifest -replace '<manifest ', '<manifest package="com.danmu.aihelper" '
}
$tmpManifest = Join-Path $build "AndroidManifest.xml"
[IO.File]::WriteAllText($tmpManifest, $manifest, (New-Object Text.UTF8Encoding $false))

# 2) 编译资源
Write-Host "[1/6] aapt2 compile ..."
& "$bt\aapt2.exe" compile --dir $RES -o "$build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }

# 3) 链接资源 + 生成 R.java
Write-Host "[2/6] aapt2 link ..."
& "$bt\aapt2.exe" link -o "$build\app-unsigned.apk" -I $androidJar --manifest $tmpManifest "$build\res.zip" --java "$build\gen" --min-sdk-version 21 --target-sdk-version 33 --version-code 14 --version-name "2.3" --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

# 4) 编译 Java
Write-Host "[3/6] javac ..."
$javaFiles = @()
$javaFiles += (Get-ChildItem -LiteralPath $JAVA_SRC -Recurse -Filter *.java | Select-Object -ExpandProperty FullName)
$javaFiles += (Get-ChildItem -LiteralPath "$build\gen" -Recurse -Filter *.java | Select-Object -ExpandProperty FullName)
& "$JdkRoot\bin\javac.exe" --release 8 -encoding UTF-8 -cp $androidJar -d "$build\classes" $javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

# 5) 转 dex 并塞进 apk
Write-Host "[4/6] d8 ..."
& "$JdkRoot\bin\jar.exe" cf "$build\classes.jar" -C "$build\classes" .
& "$bt\d8.bat" --min-api 21 --lib $androidJar --output "$build\dex" "$build\classes.jar"
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

Write-Host "[5/6] 打包 classes.dex ..."
python -c "import zipfile,sys; z=zipfile.ZipFile(sys.argv[1],'a',zipfile.ZIP_DEFLATED); z.write(sys.argv[2],'classes.dex'); z.close()" "$build\app-unsigned.apk" "$build\dex\classes.dex"
if ($LASTEXITCODE -ne 0) { throw "写入 dex 失败" }

# 6) 对齐 + 签名
Write-Host "[6/6] zipalign + apksigner ..."
& "$bt\zipalign.exe" -f 4 "$build\app-unsigned.apk" "$build\app-aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

$ks = Join-Path $root "tools\debug.keystore"
if (-not (Test-Path -LiteralPath $ks)) {
    & "$JdkRoot\bin\keytool.exe" -genkeypair -keystore $ks -alias androiddebugkey `
        -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=Android Debug,O=Android,C=US"
}

$apkName = "$AppName.apk"
& "$bt\apksigner.bat" sign --ks $ks --ks-pass pass:android --key-pass pass:android `
    --v1-signing-enabled true --v2-signing-enabled true `
    --out "$root\$apkName" "$build\app-aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "签名失败" }

& "$bt\apksigner.bat" verify "$root\$apkName"

Write-Host ""
Write-Host "打包完成： $root\$apkName"
