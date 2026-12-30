#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"

# Signing credentials stay outside Git. Keep keystore.jks and
# signing.properties local; see signing.properties.example.
if [ -f "$ROOT/signing.properties" ]; then
  # shellcheck disable=SC1091
  . "$ROOT/signing.properties"
fi
if [ "${SKIP_SIGN:-0}" != "1" ] && [ -z "${KEYSTORE_PASSWORD:-}" ]; then
  echo "Missing KEYSTORE_PASSWORD. Create signing.properties (see signing.properties.example) or export it." >&2
  exit 1
fi
KEY_PASSWORD="${KEY_PASSWORD:-${KEYSTORE_PASSWORD:-}}"

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}"
BT="$SDK/build-tools/37.0.0"
PLATFORM_JAR="$SDK/platforms/android-37.0/android.jar"
APK_NAME="TimeGuard-1.6.apk"

# The SDK binaries are x86_64. Run them directly on x86_64 (GitHub Actions);
# on the aarch64 phone run aapt2/zipalign through the bundled qemu. d8 and
# apksigner are Java programs and do not need the wrapper.
case "$(uname -m)" in
  x86_64)
    x86() { "$@"; }
    ;;
  aarch64|arm64)
    export QEMU_LD_PREFIX="/opt/android-x86_64"
    x86() { qemu-x86_64-static "$@"; }
    ;;
  *)
    echo "Unsupported host architecture for the Android SDK binaries: $(uname -m)" >&2
    exit 1
    ;;
esac

cd "$ROOT"
rm -rf build
mkdir -p build/gen build/classes build/dex

echo "== compile resources =="
x86 "$BT/aapt2" compile --dir res -o build/res.zip

echo "== link resources =="
x86 "$BT/aapt2" link \
  -o build/unsigned.apk \
  -I "$PLATFORM_JAR" \
  --manifest AndroidManifest.xml \
  build/res.zip \
  --java build/gen \
  --min-sdk-version 26 \
  --target-sdk-version 34

echo "== compile java =="
javac --release 8 -encoding UTF-8 -cp "$PLATFORM_JAR" \
  -d build/classes $(find java build/gen -name '*.java' | sort)
jar cf build/classes.jar -C build/classes .

echo "== dex =="
"$BT/d8" --release --min-api 26 --lib "$PLATFORM_JAR" \
  --output build/dex build/classes.jar

cp build/unsigned.apk build/unsigned-with-dex.apk
(cd build/dex && zip -q -j ../unsigned-with-dex.apk classes.dex)

echo "== align =="
x86 "$BT/zipalign" -f 4 build/unsigned-with-dex.apk build/aligned.apk

if [ "${SKIP_SIGN:-0}" = "1" ]; then
  echo "== unsigned build (SKIP_SIGN=1) =="
  cp -f build/aligned.apk "build/$APK_NAME"
  x86 "$BT/aapt2" dump badging "build/$APK_NAME" | head -20
  echo "APK (unsigned): build/$APK_NAME"
  exit 0
fi

if [ -z "${KEYSTORE_PASSWORD:-}" ]; then
  echo "Missing KEYSTORE_PASSWORD. Create signing.properties (see signing.properties.example) or export it." >&2
  exit 1
fi

if [ ! -f keystore.jks ]; then
  echo "== create signing key =="
  keytool -genkeypair -keystore keystore.jks -alias timeguard \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KEYSTORE_PASSWORD" -keypass "$KEY_PASSWORD" \
    -dname "CN=TimeGuard, O=Family, C=CN"
fi

echo "== sign =="
"$BT/apksigner" sign \
  --ks keystore.jks --ks-key-alias timeguard \
  --ks-pass "pass:$KEYSTORE_PASSWORD" --key-pass "pass:$KEY_PASSWORD" \
  --out "build/$APK_NAME" build/aligned.apk

echo "== verify =="
"$BT/apksigner" verify --verbose "build/$APK_NAME"

echo "== badging =="
x86 "$BT/aapt2" dump badging "build/$APK_NAME" | head -20

OUT_DIR="${TIME_GUARD_OUT_DIR:-/sdcard/Download/DSH-Go}"
mkdir -p "$OUT_DIR"
cp -f "build/$APK_NAME" "$OUT_DIR/$APK_NAME"
echo "APK: $OUT_DIR/$APK_NAME"
ls -l "build/$APK_NAME"
