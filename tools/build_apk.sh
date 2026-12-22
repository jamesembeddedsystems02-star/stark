#!/bin/sh
# Builds dist/stark.apk without Gradle or Android Studio, from Ubuntu packages only:
#   sudo apt install aapt apksigner zipalign dalvik-exchange libandroid-23-java android-framework-res default-jdk
# Usage: KEYSTORE=/path/my.jks KEYPASS=secret tools/build_apk.sh
set -eu
cd "$(dirname "$0")/.."
FRAMEWORK=/usr/share/android-framework-res/framework-res.apk
ANDROID_JAR=/usr/share/java/com.android.android-23.jar
OUT=build/manual
rm -rf "$OUT"; mkdir -p "$OUT/gen" "$OUT/classes" dist
aapt2 compile --dir app/src/main/res -o "$OUT/res.zip"
sed 's/<manifest /<manifest package="com.jamesembedded.stark" /' app/src/main/AndroidManifest.xml > "$OUT/AndroidManifest.xml"
aapt2 link -o "$OUT/base.apk" -I "$FRAMEWORK" --manifest "$OUT/AndroidManifest.xml" --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 34 --version-code 2 --version-name 1.1 "$OUT/res.zip"
find app/src/main/java "$OUT/gen" -name '*.java' > "$OUT/sources"
javac -nowarn -source 8 -target 8 -bootclasspath "$ANDROID_JAR" -encoding UTF-8 -d "$OUT/classes" @"$OUT/sources"
dalvik-exchange --dex --min-sdk-version=26 --output="$OUT/classes.dex" "$OUT/classes"
(cd "$OUT" && zip -q base.apk classes.dex)
zipalign -f 4 "$OUT/base.apk" "$OUT/aligned.apk"
: "${KEYSTORE:?Set KEYSTORE to your signing key}" "${KEYPASS:?Set KEYPASS}"
apksigner sign --ks "$KEYSTORE" --ks-pass env:KEYPASS --out dist/stark.apk "$OUT/aligned.apk"
apksigner verify --min-sdk-version 26 dist/stark.apk && echo "Built dist/stark.apk"
