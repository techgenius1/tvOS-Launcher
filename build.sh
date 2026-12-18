#!/bin/bash
# Builds and signs the tvOS-Launcher APK with plain SDK tools (no Gradle).
# Debug output: build/tvos-launcher-debug.apk. Release output (RELEASE_KEYSTORE set):
# release/tvos-launcher-<versionName>.apk plus release/SHA256SUMS.
set -euo pipefail
cd "$(dirname "$0")"

# JDK 17+ and the Android SDK (build-tools 34.0.0, platform android-34). Override with the usual
# variables: JAVA_HOME, ANDROID_HOME (or ANDROID_SDK_ROOT).
if [ -z "${JAVA_HOME:-}" ] && [ -d "$HOME/.local/jdk-17.0.20.1+1/Contents/Home" ]; then
    JAVA_HOME="$HOME/.local/jdk-17.0.20.1+1/Contents/Home"
fi
if [ -n "${JAVA_HOME:-}" ]; then export JAVA_HOME; export PATH="$JAVA_HOME/bin:$PATH"; fi
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
[ -d "$SDK" ] || SDK="$HOME/Android/Sdk"  # Linux default
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"

# Windows (Git Bash/MSYS): d8 and apksigner are .bat, aapt2 and zipalign are .exe.
EXT=""
EXE=""
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) EXT=".bat"; EXE=".exe" ;; esac

for f in "$BT/aapt2$EXE" "$BT/d8$EXT" "$JAR"; do
    [ -e "$f" ] || { echo "Missing $f — install build-tools 34.0.0 and platform android-34 (sdkmanager), or set ANDROID_HOME." >&2; exit 1; }
done
command -v javac >/dev/null || { echo "javac not found — install JDK 17+ or set JAVA_HOME." >&2; exit 1; }

VERSION_CODE="${VERSION_CODE:-19}"
VERSION_NAME="${VERSION_NAME:-2.5.0}"

# The applicationId the APK is distributed under. The Java packages stay com.techgenius.tvoslauncher
# (upstream layout); only the package id is renamed at link time.
APP_ID="pt.oficinaos.tvlauncher"
# SHA-256 of the owner's release signing certificate (public value, see docs/release.md).
# RELEASE_CERT_SHA256 may override this ONLY to test the signing pipeline with a throwaway key.
EXPECTED_CERT_SHA256="${RELEASE_CERT_SHA256:-40:2A:88:D5:9F:FB:D6:3E:3F:EF:4B:5B:ED:20:76:A5:72:AB:40:0B:4B:F6:52:66:79:5C:73:02:B4:F1:6C:FD}"

rm -rf build && mkdir -p build/gen build/classes build/dex

# Android expands relative component names against the RENAMED package at install time, so the
# class names in the manifest must be fully qualified here (aapt2 does not expand them).
sed 's/android:name="\./android:name="com.techgenius.tvoslauncher./g' AndroidManifest.xml > build/AndroidManifest.xml

"$BT/aapt2$EXE" compile --dir res -o build/res.zip
"$BT/aapt2$EXE" link -o build/linked.apk -I "$JAR" --manifest build/AndroidManifest.xml \
    --rename-manifest-package "$APP_ID" \
    -A assets --java build/gen --min-sdk-version 23 --target-sdk-version 34 \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" build/res.zip

find res -type f -name 'provider_*' | while read -r f; do
    base="$(basename "$f")"
    echo "drawable/${base%.*}#no_collapse"
done > build/aapt2_keep.cfg

"$BT/aapt2$EXE" optimize -o build/unsigned.apk \
    --collapse-resource-names --shorten-resource-paths \
    --resources-config-path build/aapt2_keep.cfg build/linked.apk

# Windows aapt2 writes nested asset entries with '\' separators (assets/present\app.js), which
# the Android runtime cannot open — the zip format expects '/'. When detected, rewrite the
# archive entry names in place with a small JDK tool (java is guaranteed: it built the classes).
if jar tf build/unsigned.apk 2>/dev/null | grep -q '\\'; then
    echo "aapt2 produced backslash asset entries (Windows) — rewriting archive entry names"
    cat > build/FixZipSeparators.java <<'FIXEOF'
import java.io.*;
import java.util.*;
import java.util.zip.*;

public class FixZipSeparators {
    public static void main(String[] args) throws Exception {
        ZipFile zf = new ZipFile(new File(args[0]));
        ZipOutputStream zo = new ZipOutputStream(new FileOutputStream(new File(args[1])));
        Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            byte[] data = readAll(zf.getInputStream(e));
            ZipEntry ne = new ZipEntry(e.getName().replace('\\', '/'));
            ne.setTime(e.getTime());
            if (e.getMethod() == ZipEntry.STORED) {
                ne.setMethod(ZipEntry.STORED);
                ne.setSize(data.length);
                ne.setCompressedSize(data.length);
                CRC32 crc = new CRC32();
                crc.update(data);
                ne.setCrc(crc.getValue());
            } else {
                ne.setMethod(ZipEntry.DEFLATED);
            }
            zo.putNextEntry(ne);
            zo.write(data);
            zo.closeEntry();
        }
        zo.close();
        zf.close();
    }
    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }
}
FIXEOF
    java build/FixZipSeparators.java build/unsigned.apk build/unsigned-fixed.apk
    mv build/unsigned-fixed.apk build/unsigned.apk
    if jar tf build/unsigned.apk 2>/dev/null | grep -q '\\'; then
        echo "BUILD REFUSED: could not repair the backslash asset entries — do not ship this build." >&2
        exit 1
    fi
fi

javac -encoding UTF-8 --release 11 -classpath "$JAR" \
    -d build/classes $(find src build/gen -name '*.java')
# d8 gets one jar instead of hundreds of .class paths — the Windows command-line length limit
# kills the expansion otherwise.
jar cf build/classes.jar -C build/classes .
"$BT/d8$EXT" --release --min-api 23 --lib "$JAR" --output build/dex build/classes.jar
# jar (always present with the JDK) updates the zip in place — plain zip is missing on Git Bash.
(cd build/dex && jar uf ../unsigned.apk classes.dex)

"$BT/zipalign$EXE" -f 4 build/unsigned.apk build/aligned.apk

# Final assertion: no archive entry may use a '\' separator — the runtime would never find it.
if jar tf build/aligned.apk 2>/dev/null | grep -q '\\'; then
    echo "BUILD REFUSED: the APK still has asset entries with '\\' separators — do not ship this build." >&2
    exit 1
fi

# Normalize a certificate fingerprint for comparison: lowercase, no colons or spaces.
norm_fp() { echo "$1" | tr -d ': ' | tr 'A-F' 'a-f'; }

# Signing. Release builds: RELEASE_KEYSTORE + RELEASE_KEYSTORE_PASS (the keystore lives outside
# this repo, with the owner — never commit either). Debug builds: a local debug key, created on
# first use and never committed (it's in .gitignore).
if [ -n "${RELEASE_KEYSTORE:-}" ]; then
    [ -f "$RELEASE_KEYSTORE" ] || { echo "RELEASE_KEYSTORE not found: $RELEASE_KEYSTORE" >&2; exit 1; }
    [ -n "${RELEASE_KEYSTORE_PASS:-}" ] || { echo "Set RELEASE_KEYSTORE_PASS for $RELEASE_KEYSTORE (environment variable, never a command argument)" >&2; exit 1; }
    ALIAS="${RELEASE_KEY_ALIAS:-tvlauncher-release}"
    mkdir -p release
    OUT="release/tvos-launcher-${VERSION_NAME}.apk"
    "$BT/apksigner$EXT" sign --ks "$RELEASE_KEYSTORE" --ks-pass env:RELEASE_KEYSTORE_PASS \
        --ks-key-alias "$ALIAS" --out "$OUT" build/aligned.apk

    # Refuse the release if the signing certificate is not the owner's release certificate.
    CERT_LINE="$("$BT/apksigner$EXT" verify --print-certs "$OUT" | grep "certificate SHA-256 digest" | head -1)"
    CERT_SHA256="$(echo "$CERT_LINE" | awk -F': ' '{print $NF}' | tr -d '[:space:]')"
    if [ "$(norm_fp "$CERT_SHA256")" != "$(norm_fp "$EXPECTED_CERT_SHA256")" ]; then
        echo "RELEASE REFUSED: the signing certificate SHA-256 ($CERT_SHA256) is not the expected" >&2
        echo "release certificate. Wrong keystore or wrong alias — the APK was deleted." >&2
        rm -f "$OUT" "$OUT.idsig"
        exit 1
    fi
    "$BT/apksigner$EXT" verify "$OUT"
    if command -v sha256sum >/dev/null 2>&1; then
        (cd release && sha256sum "$(basename "$OUT")" > SHA256SUMS)
    elif command -v shasum >/dev/null 2>&1; then
        (cd release && shasum -a 256 "$(basename "$OUT")" > SHA256SUMS)
    else
        echo "Install sha256sum (GNU coreutils) or shasum to build the release." >&2
        exit 1
    fi
    echo "Signed with the release key (certificate verified against the expected SHA-256)"
    echo "Built $OUT + release/SHA256SUMS"
else
    KS=debug.keystore
    if [ ! -f "$KS" ]; then
        keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias debug \
            -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=tvOS Launcher debug" >/dev/null
    fi
    "$BT/apksigner$EXT" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
        --out build/tvos-launcher-debug.apk build/aligned.apk
    echo "Signed with the local debug key (development build — not for customer devices)"
    echo "Built build/tvos-launcher-debug.apk"
fi
