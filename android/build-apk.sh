#!/usr/bin/env bash
set -euo pipefail

# Cross-platform Linux/macOS Android APK builder (mirrors android/build-apk.ps1)
# Usage:
#   ./android/build-apk.sh [--version <ver>] [--keystore <path> --ks-pass <pass> --ks-alias <alias> --key-pass <pass>]

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
ANDROID_DIR="$SCRIPT_DIR"

VERSION_OVERRIDE=""
KEYSTORE="${ANDROID_KEYSTORE_PATH:-$HOME/.android/debug.keystore}"
KS_PASS="${ANDROID_KEYSTORE_PASSWORD:-android}"
KS_ALIAS="${ANDROID_KEY_ALIAS:-androiddebugkey}"
KEY_PASS="${ANDROID_KEY_PASSWORD:-$KS_PASS}"
USING_CUSTOM_KEYSTORE=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --version)
      VERSION_OVERRIDE="$2"
      shift 2
      ;;
    --keystore)
      KEYSTORE="$2"
      USING_CUSTOM_KEYSTORE=1
      shift 2
      ;;
    --ks-pass)
      KS_PASS="$2"
      shift 2
      ;;
    --ks-alias)
      KS_ALIAS="$2"
      shift 2
      ;;
    --key-pass)
      KEY_PASS="$2"
      shift 2
      ;;
    *)
      echo "Unknown argument: $1" >&2
      exit 1
      ;;
  esac
done

if [[ -n "${ANDROID_KEYSTORE_PATH:-}" ]]; then
  USING_CUSTOM_KEYSTORE=1
fi

SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK_DIR" ]]; then
  for candidate in /opt/android-sdk /usr/local/lib/android/sdk "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do
    if [[ -d "$candidate" ]]; then
      SDK_DIR="$candidate"
      break
    fi
  done
fi

if [[ -z "$SDK_DIR" || ! -d "$SDK_DIR" ]]; then
  echo "Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT." >&2
  exit 1
fi

BUILD_TOOLS_VER="35.0.0"
BUILD_TOOLS="$SDK_DIR/build-tools/$BUILD_TOOLS_VER"
if [[ ! -d "$BUILD_TOOLS" ]]; then
  BUILD_TOOLS="$(find "$SDK_DIR/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -n 1 || true)"
fi
ANDROID_JAR="$SDK_DIR/platforms/android-35/android.jar"

AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"
ZXING_JAR="$ANDROID_DIR/libs/zxing-core-3.5.3.jar"
JNI_LIBS_DIR="$ANDROID_DIR/jniLibs"

for req in "$ANDROID_JAR" "$AAPT2" "$D8" "$ZIPALIGN" "$APKSIGNER" "$ZXING_JAR"; do
  if [[ ! -f "$req" ]]; then
    echo "Required build input missing: $req" >&2
    exit 1
  fi
done

for tool in javac jar keytool zip; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "Required tool missing in PATH: $tool" >&2
    exit 1
  fi
done

MANIFEST_VERSION="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$ANDROID_DIR/AndroidManifest.xml" | head -n 1)"
APP_VERSION="${VERSION_OVERRIDE:-$MANIFEST_VERSION}"
if [[ -z "$APP_VERSION" ]]; then
  APP_VERSION="0.0.0"
fi

if [[ ! -f "$KEYSTORE" ]]; then
  if [[ "$USING_CUSTOM_KEYSTORE" -eq 1 ]]; then
    echo "Specified keystore not found: $KEYSTORE" >&2
    exit 1
  fi
  mkdir -p "$(dirname "$KEYSTORE")"
  keytool -genkey -v \
    -keystore "$KEYSTORE" \
    -storepass "$KS_PASS" \
    -alias "$KS_ALIAS" \
    -keypass "$KEY_PASS" \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
fi

BUILD_DIR="$ANDROID_DIR/build"
GEN_DIR="$BUILD_DIR/gen"
CLASSES_DIR="$BUILD_DIR/classes"
DEX_DIR="$BUILD_DIR/dex"
STAGE_DIR="$BUILD_DIR/stage"
PAYLOAD_DIR="$PROJECT_ROOT/payload"
DIST_DIR="$PROJECT_ROOT/dist"

rm -rf "$BUILD_DIR"
mkdir -p "$GEN_DIR" "$CLASSES_DIR" "$DEX_DIR" "$STAGE_DIR" "$PAYLOAD_DIR" "$DIST_DIR"

RES_ZIP="$BUILD_DIR/res.zip"
UNALIGNED_APK="$BUILD_DIR/unaligned.apk"
WITH_PAYLOAD_APK="$BUILD_DIR/with-payload.apk"
ALIGNED_APK="$BUILD_DIR/aligned.apk"
OUT_APK_PAYLOAD="$PAYLOAD_DIR/MoonShineLink-Android.apk"
OUT_APK_DIST="$DIST_DIR/MoonShineLink-Android.apk"
OUT_APK_VERSIONED="$DIST_DIR/NovaLink-${APP_VERSION}.apk"

echo "[1/6] Compiling Android resources with aapt2..."
"$AAPT2" compile --dir "$ANDROID_DIR/res" -o "$RES_ZIP"

echo "[2/6] Linking manifest (minSdk=26, targetSdk=35, versionName=$APP_VERSION) and generating R.java..."
AAPT2_LINK_ARGS=(
  -I "$ANDROID_JAR"
  --min-sdk-version 26
  --target-sdk-version 35
  --manifest "$ANDROID_DIR/AndroidManifest.xml"
  --java "$GEN_DIR"
  -o "$UNALIGNED_APK"
)
if [[ -n "$VERSION_OVERRIDE" ]]; then
  AAPT2_LINK_ARGS+=(--version-name "$VERSION_OVERRIDE")
fi
"$AAPT2" link "${AAPT2_LINK_ARGS[@]}" "$RES_ZIP"

echo "[3/6] Compiling Java sources with javac (--release 11)..."
SOURCES_FILE="$BUILD_DIR/sources.txt"
{
  find "$GEN_DIR" -name '*.java' -type f
  find "$ANDROID_DIR/src" -name '*.java' -type f
} | sort > "$SOURCES_FILE"
javac --release 11 -encoding UTF-8 -cp "$ANDROID_JAR:$ZXING_JAR" -d "$CLASSES_DIR" "@$SOURCES_FILE"

echo "[4/6] Translating classes + ZXing into DEX with d8..."
CLASSES_JAR="$BUILD_DIR/app-classes.jar"
jar cf "$CLASSES_JAR" -C "$CLASSES_DIR" .
"$D8" --min-api 26 --lib "$ANDROID_JAR" --output "$DEX_DIR" "$CLASSES_JAR" "$ZXING_JAR"

echo "[5/6] Packaging DEX files & native .so libraries, then zipalign..."
cp -f "$UNALIGNED_APK" "$WITH_PAYLOAD_APK"

# Add classes*.dex uncompressed (Store, -0)
(
  cd "$DEX_DIR"
  shopt -s nullglob
  dex_files=(classes*.dex)
  if [[ ${#dex_files[@]} -eq 0 ]]; then
    echo "No DEX files generated by d8!" >&2
    exit 1
  fi
  for dex in "${dex_files[@]}"; do
    echo "  Added $dex"
  done
  zip -q -0 "$WITH_PAYLOAD_APK" "${dex_files[@]}"
)

# Add native .so libraries if android/jniLibs exists
if [[ -d "$JNI_LIBS_DIR" ]]; then
  mapfile -t so_files < <(find "$JNI_LIBS_DIR" -name '*.so' -type f | sort)
  if [[ ${#so_files[@]} -gt 0 ]]; then
    for so in "${so_files[@]}"; do
      abi="$(basename "$(dirname "$so")")"
      so_name="$(basename "$so")"
      mkdir -p "$STAGE_DIR/lib/$abi"
      cp -f "$so" "$STAGE_DIR/lib/$abi/$so_name"
      echo "  Added lib/$abi/$so_name ($(wc -c < "$so") bytes)"
    done
    (
      cd "$STAGE_DIR"
      zip -q -r "$WITH_PAYLOAD_APK" lib
    )
  fi
fi

"$ZIPALIGN" -f -P 16 4 "$WITH_PAYLOAD_APK" "$ALIGNED_APK"

echo "[6/6] Signing and verifying APK..."
"$APKSIGNER" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KS_ALIAS" \
  --ks-pass "pass:$KS_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --out "$OUT_APK_PAYLOAD" \
  "$ALIGNED_APK"

cp -f "$OUT_APK_PAYLOAD" "$OUT_APK_DIST"
cp -f "$OUT_APK_PAYLOAD" "$OUT_APK_VERSIONED"

"$APKSIGNER" verify --verbose "$OUT_APK_VERSIONED"

SIZE_BYTES="$(wc -c < "$OUT_APK_VERSIONED")"
SIZE_MB="$(awk -v b="$SIZE_BYTES" 'BEGIN { printf "%.2f", b / 1048576 }')"
echo "APK_BUILD_SUCCESS: $OUT_APK_VERSIONED ($SIZE_MB MB)"
