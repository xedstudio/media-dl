#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_JAR:=$ANDROID_HOME/platforms/android-35/android.jar}"
: "${BUILD_TOOLS:=$ANDROID_HOME/build-tools/35.0.0}"
: "${KEYSTORE:=$HOME/.android/media-dl.p12}"
export KEY_PASSWORD="${KEY_PASSWORD:-android}"
export PATH="$BUILD_TOOLS:$PATH"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
mkdir -p ../../dist "$out/classes" "$(dirname "$KEYSTORE")"
aapt2 compile --dir res -o "$out/res.zip"
aapt2 link -I "$ANDROID_JAR" --manifest AndroidManifest.xml --java "$out" -o "$out/base.apk" "$out/res.zip"
javac -encoding UTF-8 --release 8 -classpath "$ANDROID_JAR" -d "$out/classes" "$out/com/xedstudio/mediadl/R.java" *.java
jar cf "$out/classes.jar" -C "$out/classes" .
d8 --min-api 29 --lib "$ANDROID_JAR" --output "$out" "$out/classes.jar"
jar uf "$out/base.apk" -C "$out" classes.dex
zipalign -f 4 "$out/base.apk" "$out/aligned.apk"
if [[ ! -e "$KEYSTORE" ]]; then
  (umask 077; keytool -genkeypair -keystore "$KEYSTORE" -alias media-dl -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Media DL" -storepass:env KEY_PASSWORD)
fi
apksigner sign --ks "$KEYSTORE" --ks-pass env:KEY_PASSWORD --out ../../dist/media-dl.apk "$out/aligned.apk"
apksigner verify --verbose ../../dist/media-dl.apk
