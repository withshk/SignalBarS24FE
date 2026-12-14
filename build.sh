#!/bin/zsh
set -euo pipefail

export JAVA_HOME="/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"

ANDROID_SDK="$HOME/Library/Android/sdk"
BUILD_TOOLS="$ANDROID_SDK/build-tools/35.0.0"
PLATFORM_JAR="$ANDROID_SDK/platforms/android-35/android.jar"

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
SRC_DIR="$ROOT_DIR/app/src/main"
BUILD_DIR="$ROOT_DIR/build"
GEN_DIR="$BUILD_DIR/gen"
OBJ_DIR="$BUILD_DIR/obj"
DEX_DIR="$BUILD_DIR/dex"
RES_ZIP="$BUILD_DIR/res.zip"
KEYSTORE="$ROOT_DIR/debug.keystore"

rm -rf "$BUILD_DIR"
mkdir -p "$GEN_DIR" "$OBJ_DIR" "$DEX_DIR"

echo "1) Compiling resources with aapt2..."
"$BUILD_TOOLS/aapt2" compile --dir "$SRC_DIR/res" -o "$RES_ZIP"

echo "2) Linking resources and generating R.java..."
"$BUILD_TOOLS/aapt2" link \
  -o "$BUILD_DIR/unsigned.apk" \
  -I "$PLATFORM_JAR" \
  --manifest "$SRC_DIR/AndroidManifest.xml" \
  --java "$GEN_DIR" \
  --min-sdk-version 26 \
  --target-sdk-version 35 \
  "$RES_ZIP"

echo "3) Compiling Java sources..."
JAVA_FILES=($(find "$SRC_DIR/java" "$GEN_DIR" -name "*.java"))
javac --release 11 \
  -classpath "$PLATFORM_JAR" \
  -d "$OBJ_DIR" \
  "${JAVA_FILES[@]}"

echo "4) Converting bytecode to DEX with d8..."
CLASS_FILES=($(find "$OBJ_DIR" -name "*.class"))
"$BUILD_TOOLS/d8" \
  --min-api 26 \
  --lib "$PLATFORM_JAR" \
  --output "$DEX_DIR" \
  "${CLASS_FILES[@]}"

echo "5) Packaging classes.dex into APK..."
cp "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/unaligned.apk"
(cd "$DEX_DIR" && zip -q -u "$BUILD_DIR/unaligned.apk" classes.dex)

echo "6) Aligning APK..."
"$BUILD_TOOLS/zipalign" -f -p 4 "$BUILD_DIR/unaligned.apk" "$BUILD_DIR/aligned.apk"

echo "7) Signing APK..."
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android \
    -keypass android \
    -alias androiddebugkey \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=SignalBarS24FE,O=Local,C=KR" >/dev/null 2>&1
fi

"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --out "$BUILD_DIR/SignalBarS24FE.apk" \
  "$BUILD_DIR/aligned.apk"

"$BUILD_TOOLS/apksigner" verify "$BUILD_DIR/SignalBarS24FE.apk"
ls -lh "$BUILD_DIR/SignalBarS24FE.apk"
echo "BUILD SUCCESS: $BUILD_DIR/SignalBarS24FE.apk"
