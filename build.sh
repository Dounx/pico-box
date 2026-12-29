#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-only
#
# PicoBox build script (no Gradle needed).
#
#   ./build.sh            build dist/PicoBox.apk
#   ./build.sh clean      remove build outputs
#
# Requirements (macOS / Linux, or Windows via Git Bash):
#   - Android SDK build-tools 36.1.0 (aapt2, aidl, d8, zipalign, apksigner)
#   - Android platform android-36 (android.jar)
#   - Android NDK (28.2.13676358 by default, override with NDK=...)
#   - JDK 11+ (JDK 17 recommended; build-tools 36's d8/apksigner target 17)
set -euo pipefail

cd "$(dirname "$0")"
ROOT=$(pwd)

case "$(uname -s)" in
    Darwin)
        DEFAULT_SDK="$HOME/Library/Android/sdk"
        NDK_HOST_TAG="darwin-x86_64"
        ;;
    Linux)
        DEFAULT_SDK="$HOME/Android/Sdk"
        NDK_HOST_TAG="linux-x86_64"
        ;;
    *)
        DEFAULT_SDK="$HOME/Android/Sdk"
        NDK_HOST_TAG=""
        ;;
esac

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$DEFAULT_SDK}}"
BT="${BUILD_TOOLS:-$SDK/build-tools/36.1.0}"
AJ="${ANDROID_JAR:-$SDK/platforms/android-36/android.jar}"
NDK="${NDK:-$SDK/ndk/28.2.13676358}"
PRE="${NDK_PREBUILT_BIN:-$NDK/toolchains/llvm/prebuilt/$NDK_HOST_TAG/bin}"
if [ ! -d "$PRE" ]; then
    PRE=$(find "$NDK/toolchains/llvm/prebuilt" -maxdepth 2 -type d -name bin 2>/dev/null | head -n 1 || true)
fi
CC="$PRE/aarch64-linux-android24-clang"
STRIP="$PRE/llvm-strip"

OUT="$ROOT/build/app"
DIST="$ROOT/dist"
GIT_SHA="${GIT_SHA:-$(git rev-parse --short=7 HEAD 2>/dev/null || true)}"
GIT_COMMIT_COUNT="${GIT_COMMIT_COUNT:-$(git rev-list --count HEAD 2>/dev/null || echo 0)}"
BUILD_CHANNEL="${BUILD_CHANNEL:-local}"
BUILD_TIME="${BUILD_TIME:-$(date -u +"%Y-%m-%dT%H:%M:%SZ")}"
UPDATE_REPO="${UPDATE_REPO:-Dounx/pico-box}"
VERSION_NAME="${VERSION_NAME:-0.2.0}"
if [ -z "${VERSION_CODE:-}" ]; then
    if [[ "$GIT_COMMIT_COUNT" =~ ^[0-9]+$ ]] && [ "$GIT_COMMIT_COUNT" -gt 0 ]; then
        VERSION_CODE=$((GIT_COMMIT_COUNT * 10))
    else
        VERSION_CODE=2
    fi
fi

red()  { printf '\033[31m%s\033[0m\n' "$*"; }
green(){ printf '\033[32m%s\033[0m\n' "$*"; }
step() { printf '\n\033[36m== %s ==\033[0m\n' "$*"; }

if [ "${1:-}" = "clean" ]; then
    rm -rf "$OUT" "$DIST"
    green "cleaned"
    exit 0
fi

D8="$BT/d8"; [ -e "$D8" ] || D8="$BT/d8.bat"
APKSIGNER="$BT/apksigner"; [ -e "$APKSIGNER" ] || APKSIGNER="$BT/apksigner.bat"
for f in "$BT/aapt2" "$BT/aidl" "$D8" "$BT/zipalign" "$APKSIGNER" "$AJ" "$CC"; do
    [ -e "$f" ] || { red "missing tool: $f"; exit 1; }
done
for f in payload/exp payload/profile.json payload/ko-syms.txt payload/kernelsu.apk payload/shizuku.apk \
         payload/shizuku/shizuku-provider.jar payload/shizuku/shizuku-aidl.jar \
         payload/shizuku/androidx-annotation.jar; do
    [ -e "$f" ] || { red "missing payload file: $f"; exit 1; }
done

rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/assets"

# ---------------------------------------------------------------- native --
step "Building pbd (aarch64 static)"
"$CC" -O2 -Wall -Wextra -static -o "$OUT/assets/pbd" native/pbd/pbd.c
"$STRIP" --strip-all "$OUT/assets/pbd"
ls -l "$OUT/assets/pbd"

step "Staging payload assets"
cp payload/exp payload/profile.json payload/ko-syms.txt \
   payload/kernelsu.apk payload/shizuku.apk "$OUT/assets/"
chmod 755 "$OUT/assets/exp" "$OUT/assets/pbd"
ls -l "$OUT/assets/"

# ------------------------------------------------------------------ aidl --
step "Compiling AIDL"
AIDL_SRC="$ROOT/app/src"
AIDL_INPUT="$ROOT/app/src/com/dounx/picobox/IPicoShell.aidl"
AIDL_OUT="$OUT/gen"
if command -v cygpath >/dev/null 2>&1; then
    AIDL_SRC=$(cygpath -w "$AIDL_SRC")
    AIDL_INPUT=$(cygpath -w "$AIDL_INPUT")
    AIDL_OUT=$(cygpath -w "$AIDL_OUT")
fi
"$BT/aidl" -I "$AIDL_SRC" -o "$AIDL_OUT" "$AIDL_INPUT"

# ------------------------------------------------------------- BuildInfo --
step "Generating BuildInfo ($VERSION_NAME / $VERSION_CODE / $BUILD_CHANNEL)"
java_escape() {
    local s="$1"
    s="${s//\\/\\\\}"
    s="${s//\"/\\\"}"
    printf '%s' "$s"
}
mkdir -p "$OUT/gen/com/dounx/picobox"
cat > "$OUT/gen/com/dounx/picobox/BuildInfo.java" <<EOF
// SPDX-License-Identifier: GPL-2.0-only
package com.dounx.picobox;

/** Generated at build time by build.sh. */
public final class BuildInfo {
    public static final String VERSION_NAME = "$(java_escape "$VERSION_NAME")";
    public static final int VERSION_CODE = $VERSION_CODE;
    public static final String CHANNEL = "$(java_escape "$BUILD_CHANNEL")";
    public static final String GIT_SHA = "$(java_escape "$GIT_SHA")";
    public static final String BUILD_TIME = "$(java_escape "$BUILD_TIME")";
    public static final String REPO = "$(java_escape "$UPDATE_REPO")";

    private BuildInfo() {
    }
}
EOF

# ------------------------------------------------------------- javac/d8 --
step "Compiling Java"
SZ_CP="$AJ:$ROOT/payload/shizuku/shizuku-provider.jar:$ROOT/payload/shizuku/shizuku-aidl.jar:$ROOT/payload/shizuku/androidx-annotation.jar"
( cd "$ROOT" && find app/src third_party/shizuku-api build/app/gen -name '*.java' ) > "$OUT/sources.txt"
# The Shizuku sources in third_party are only used for the client API classes
# (rikka.shizuku.* / rikka.sui.*); ShizukuProvider and BinderContainer come from
# the prebuilt jars above.
javac -source 11 -target 11 -encoding UTF-8 -nowarn \
      -classpath "$SZ_CP" -d "$OUT/classes" @"$OUT/sources.txt"

step "Dexing (d8)"
( cd "$ROOT" && find build/app/classes -name '*.class' ) > "$OUT/classes.txt"
"$D8" --lib "$AJ" --min-api 34 --output "$OUT/dex" \
    @"$OUT/classes.txt" \
    payload/shizuku/shizuku-provider.jar \
    payload/shizuku/shizuku-aidl.jar \
    payload/shizuku/androidx-annotation.jar

# ------------------------------------------------------------------- apk --
step "Compiling and linking APK resources/assets"
RES_ZIP="$OUT/res.zip"
if [ -d app/res ]; then
    "$BT/aapt2" compile --dir app/res -o "$RES_ZIP"
    "$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$AJ" \
        --manifest app/AndroidManifest.xml \
        --min-sdk-version 34 --target-sdk-version 36 \
        --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" --replace-version \
        -A "$OUT/assets" \
        "$RES_ZIP"
else
    "$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$AJ" \
        --manifest app/AndroidManifest.xml \
        --min-sdk-version 34 --target-sdk-version 36 \
        --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" --replace-version \
        -A "$OUT/assets"
fi

if command -v zip >/dev/null 2>&1; then
    ( cd "$OUT/dex" && zip -q -j ../unsigned.apk classes.dex )
else
    ( cd "$OUT/dex" && jar ufM ../unsigned.apk classes.dex )
fi

step "Aligning and signing"
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

KS="${KEYSTORE:-$HOME/.android/debug.keystore}"
KS_PASS="${KEYSTORE_PASS:-android}"
KEY_PASS="${KEY_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
if [ ! -f "$KS" ]; then
    mkdir -p "$(dirname "$KS")"
    keytool -genkeypair -v -keystore "$KS" -storepass "$KS_PASS" -keypass "$KEY_PASS" \
        -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US" >/dev/null
fi
mkdir -p "$DIST"
"$APKSIGNER" sign --ks "$KS" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS" \
    --out "$DIST/PicoBox.apk" "$OUT/aligned.apk"
"$APKSIGNER" verify --print-certs "$DIST/PicoBox.apk"

step "Result"
ls -lh "$DIST/PicoBox.apk"
if command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$DIST/PicoBox.apk" | sed 's/^/sha256 /'
else
    sha256sum "$DIST/PicoBox.apk" | sed 's/^/sha256 /'
fi
green "done: $DIST/PicoBox.apk"
