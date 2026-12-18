# Builds and signs the tvOS-Launcher APK with plain SDK tools (no Gradle).
# Debug output: build\tvos-launcher-debug.apk. Release output (RELEASE_KEYSTORE set):
# release\tvos-launcher-<versionName>.apk plus release\SHA256SUMS.
#
# Release signing (owner only - the keystore lives outside this repo):
#   $env:RELEASE_KEYSTORE = "C:\Users\Braindead\chaves-release\tvlauncher-release.jks"
#   .\build.ps1            -> asks for the password with Read-Host -AsSecureString
# or set RELEASE_KEYSTORE_PASS beforehand in the shell (never as a file or argument).
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

if (-not $env:JAVA_HOME) {
    $jdkCandidates = @(
        "C:\Program Files\Java\jdk-17",
        "C:\Program Files\Java\jdk-21",
        "C:\Program Files\Eclipse Adoptium\jdk-17*",
        "C:\Program Files\Microsoft\jdk-17*",
        "C:\Users\asen4\AppData\Local\Programs\Microsoft\jdk-17.0.10.7-hotspot"
    )
    foreach ($cand in $jdkCandidates) {
        $found = Get-Item $cand -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($found -and (Test-Path "$($found.FullName)\bin\javac.exe")) {
            $env:JAVA_HOME = $found.FullName
            break
        }
    }
}
if ($env:JAVA_HOME) {
    $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
}

$SDK = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$env:LOCALAPPDATA\Android\Sdk" }
$BT = "$SDK\build-tools\34.0.0"
$JAR = "$SDK\platforms\android-34\android.jar"

$VERSION_CODE = if ($env:VERSION_CODE) { $env:VERSION_CODE } else { "19" }
$VERSION_NAME = if ($env:VERSION_NAME) { $env:VERSION_NAME } else { "2.5.0" }

# The applicationId the APK is distributed under. The Java packages stay com.techgenius.tvoslauncher
# (upstream layout); only the package id is renamed at link time.
$APP_ID = "pt.oficinaos.tvlauncher"
# SHA-256 of the owner's release signing certificate (public value, see docs/release.md).
# RELEASE_CERT_SHA256 may override this ONLY to test the signing pipeline with a throwaway key.
$EXPECTED_CERT_SHA256 = if ($env:RELEASE_CERT_SHA256) { $env:RELEASE_CERT_SHA256 } else { "40:2A:88:D5:9F:FB:D6:3E:3F:EF:4B:5B:ED:20:76:A5:72:AB:40:0B:4B:F6:52:66:79:5C:73:02:B4:F1:6C:FD" }

function ConvertTo-HexLower([string]$fp) {
    return ($fp -replace "[:\s]", "").ToLowerInvariant()
}

if (Test-Path "build") { Get-ChildItem -Path "build" | Remove-Item -Recurse -Force }
New-Item -ItemType Directory -Force -Path "build\gen", "build\classes", "build\dex" | Out-Null

# Android expands relative component names against the RENAMED package at install time, so the
# class names in the manifest must be fully qualified here (aapt2 does not expand them).
$manifestText = (Get-Content "AndroidManifest.xml" -Raw -Encoding UTF8) -replace 'android:name="\.', 'android:name="com.techgenius.tvoslauncher.'
[System.IO.File]::WriteAllText((Join-Path (Get-Location) "build\AndroidManifest.xml"), $manifestText, (New-Object System.Text.UTF8Encoding $false))

& "$BT\aapt2.exe" compile --dir res -o build\res.zip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

& "$BT\aapt2.exe" link -o build\linked.apk -I "$JAR" --manifest build\AndroidManifest.xml `
    --rename-manifest-package "$APP_ID" `
    --java build\gen --min-sdk-version 23 --target-sdk-version 34 `
    --version-code $VERSION_CODE --version-name "$VERSION_NAME" build\res.zip
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

# Preserve dynamic getIdentifier() drawable names (provider_*) while collapsing long string key names
$keepLines = @()
Get-ChildItem -Recurse -File -Path res -Filter "provider_*" -ErrorAction SilentlyContinue | ForEach-Object {
    $keepLines += "drawable/$($_.BaseName)#no_collapse"
}
$keepLines | Set-Content -Encoding ascii build\aapt2_keep.cfg

& "$BT\aapt2.exe" optimize -o build\unsigned.apk `
    --collapse-resource-names --shorten-resource-paths `
    --resources-config-path build\aapt2_keep.cfg build\linked.apk
if ($LASTEXITCODE -ne 0) { throw "aapt2 optimize failed" }

$javaFiles = Get-ChildItem -Recurse -Path src, build\gen -Filter "*.java" | Select-Object -ExpandProperty FullName
$javaFiles | Out-File -Encoding ascii build\sources.txt
& javac -encoding UTF-8 --release 11 -classpath "$JAR" -d build\classes "@build\sources.txt"
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

& jar cf build\classes.jar -C build\classes .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }

& "$BT\d8.bat" --release --min-api 23 --lib "$JAR" --output build\dex build\classes.jar
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [System.IO.Compression.ZipFile]::Open((Resolve-Path "build\unsigned.apk").Path, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, (Resolve-Path "build\dex\classes.dex").Path, "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null

    # Package assets with POSIX forward slashes (Windows aapt2 -A writes backslashes which Android AssetManager cannot open)
    $assetsRoot = (Resolve-Path "assets").Path
    $noCompressExts = @(".mp3", ".wav", ".ogg", ".mp4", ".webm")
    Get-ChildItem -Recurse -File -Path $assetsRoot | ForEach-Object {
        $rel = $_.FullName.Substring($assetsRoot.Length + 1).Replace('\', '/')
        $entryName = "assets/$rel"
        $existing = $archive.GetEntry($entryName)
        if ($existing) { $existing.Delete() }
        $ext = $_.Extension.ToLowerInvariant()
        $level = if ($noCompressExts -contains $ext) {
            [System.IO.Compression.CompressionLevel]::NoCompression
        } else {
            [System.IO.Compression.CompressionLevel]::Optimal
        }
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $_.FullName, $entryName, $level) | Out-Null
    }
} finally {
    $archive.Dispose()
}

& "$BT\zipalign.exe" -f 4 build\unsigned.apk build\aligned.apk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

# Runs apksigner.jar with the keystore password visible ONLY to the child process
# (never on the command line, never in this shell's environment, never on disk).
function Invoke-ApksignerJar {
    param([string]$ApkSignerArgs, [string]$SecretEnvName, [string]$SecretValue)
    $javaExe = if ($env:JAVA_HOME -and (Test-Path "$env:JAVA_HOME\bin\java.exe")) { "$env:JAVA_HOME\bin\java.exe" } else { "java.exe" }
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $javaExe
    $psi.Arguments = "-jar `"$BT\lib\apksigner.jar`" $ApkSignerArgs"
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    # Set-Location does not change the process working directory for .NET child processes.
    $psi.WorkingDirectory = (Get-Location).Path
    if ($SecretEnvName) {
        $psi.EnvironmentVariables[$SecretEnvName] = $SecretValue
    }
    $proc = [System.Diagnostics.Process]::Start($psi)
    $stdout = $proc.StandardOutput.ReadToEnd()
    $stderr = $proc.StandardError.ReadToEnd()
    $proc.WaitForExit()
    if ($stdout) { Write-Host $stdout }
    if ($stderr) { Write-Host $stderr }
    return @($proc.ExitCode, ($stdout + "`n" + $stderr))
}

if ($env:RELEASE_KEYSTORE) {
    if (-not (Test-Path $env:RELEASE_KEYSTORE)) { throw "RELEASE_KEYSTORE not found: $env:RELEASE_KEYSTORE" }
    $plainPass = $null
    if ($env:RELEASE_KEYSTORE_PASS) {
        $plainPass = $env:RELEASE_KEYSTORE_PASS
    } else {
        $sec = Read-Host -AsSecureString "Palavra-passe da keystore de release ($env:RELEASE_KEYSTORE)"
        $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
        try {
            $plainPass = [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr)
        } finally {
            [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
        }
    }
    if (-not $plainPass) { throw "Release signing needs the keystore password (RELEASE_KEYSTORE_PASS or the interactive prompt)" }

    $ALIAS = if ($env:RELEASE_KEY_ALIAS) { $env:RELEASE_KEY_ALIAS } else { "tvlauncher-release" }
    New-Item -ItemType Directory -Force -Path "release" | Out-Null
    $OUT = "release\tvos-launcher-$VERSION_NAME.apk"
    $signArgs = "sign --ks `"$env:RELEASE_KEYSTORE`" --ks-pass env:TVOS_RELEASE_PASS --ks-key-alias `"$ALIAS`" --out `"$OUT`" build\aligned.apk"
    $result = Invoke-ApksignerJar $signArgs "TVOS_RELEASE_PASS" $plainPass
    $plainPass = $null
    if ($result[0] -ne 0) { throw "apksigner sign failed - wrong password, wrong keystore or wrong alias? (output above)" }

    # Refuse the release if the signing certificate is not the owner's release certificate.
    $verifyOut = & "$BT\apksigner.bat" verify --print-certs "$OUT" 2>&1 | Out-String
    $certMatch = [regex]::Match($verifyOut, "certificate SHA-256 digest:\s*([0-9a-fA-F]+)")
    if (-not $certMatch.Success) { throw "Could not read the signing certificate from $OUT" }
    $certSha = $certMatch.Groups[1].Value
    if ((ConvertTo-HexLower $certSha) -ne (ConvertTo-HexLower $EXPECTED_CERT_SHA256)) {
        Remove-Item -Force "$OUT", "$OUT.idsig" -ErrorAction SilentlyContinue
        throw "RELEASE REFUSED: the signing certificate SHA-256 ($certSha) is not the expected release certificate. Wrong keystore or wrong alias - the APK was deleted."
    }
    & "$BT\apksigner.bat" verify "$OUT"
    if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

    $apkName = Split-Path $OUT -Leaf
    $hash = (Get-FileHash -Algorithm SHA256 (Resolve-Path $OUT).Path).Hash.ToLowerInvariant()
    [System.IO.File]::WriteAllText((Join-Path (Get-Location) "release\SHA256SUMS"), "$hash  $apkName`n", (New-Object System.Text.UTF8Encoding $false))
    Write-Host "Signed with the release key (certificate verified against the expected SHA-256)"
    Write-Host "Built $OUT + release\SHA256SUMS"
} else {
    $KS = "debug.keystore"
    if (-not (Test-Path $KS)) {
        & keytool -genkeypair -keystore $KS -storepass android -keypass android -alias debug `
            -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=tvOS Launcher debug" | Out-Null
    }

    & "$BT\apksigner.bat" sign --ks $KS --ks-pass pass:android --key-pass pass:android `
        --out build\tvos-launcher-debug.apk build\aligned.apk
    if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

    Write-Host "Signed with the local debug key (development build - not for customer devices)"
    Write-Host "Built build\tvos-launcher-debug.apk"
}
