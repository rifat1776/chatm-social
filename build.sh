#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

export JAVA_HOME="$PWD/../note-app/tools/jdk"
export ANDROID_HOME="$PWD/../note-app/tools/sdk"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
OUT_DIR="$HOME/workspace/your_files/chatm-social"
FINAL_APK="$OUT_DIR/ChatM-Social.apk"

rm -rf build
mkdir -p build/compiled build/gen build/classes build/dex "$OUT_DIR"

echo "== aapt2 compile =="
"$BT/aapt2" compile --dir res -o build/compiled/res.zip

echo "== aapt2 link =="
"$BT/aapt2" link -o build/unsigned.apk \
  -I "$ANDROID_JAR" \
  --manifest AndroidManifest.xml \
  --java build/gen \
  --min-sdk-version 24 \
  --target-sdk-version 34 \
  --version-code 22 \
  --version-name 3.7 \
  build/compiled/res.zip

echo "== javac =="
find src build/gen -name '*.java' > build/sources.txt
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$ANDROID_JAR" \
  -d build/classes @build/sources.txt

echo "== d8 =="
find build/classes -name '*.class' > build/classes.txt
"$BT/d8" --lib "$ANDROID_JAR" --min-api 24 --output build/dex @build/classes.txt

echo "== package dex =="
cp build/unsigned.apk build/with-dex.apk
(cd build/dex && zip -q ../with-dex.apk classes.dex)

echo "== zipalign =="
"$BT/zipalign" -f -p 4 build/with-dex.apk build/aligned.apk

echo "== debug keystore =="
if [ ! -f debug.keystore ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -v \
    -keystore debug.keystore -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android \
    -dname "CN=Android Debug,O=ChatM Social,C=BD"
fi

echo "== apksigner sign =="
"$BT/apksigner" sign \
  --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
  --out "$FINAL_APK" build/aligned.apk

echo "== verify =="
"$BT/apksigner" verify --verbose "$FINAL_APK"
"$BT/aapt2" dump badging "$FINAL_APK"
"$BT/aapt2" dump permissions "$FINAL_APK" || true
ls -lh "$FINAL_APK"
sha256sum "$FINAL_APK"
echo "DONE: $FINAL_APK"
