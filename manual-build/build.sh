#!/bin/bash
# Daemon-free manual build (aapt2 + javac + d8 + zipalign + apksigner).
# Framework-only Java: no Gradle, no AndroidX, no third-party dependencies.
#
# Required environment:
#   ANDROID_SDK   path to an Android SDK with build-tools 35.0.0 and
#                 platforms/android-35
#   KS_FILE       path to YOUR signing keystore
#   KS_PASS       keystore/key password
#   KS_ALIAS      key alias in that keystore
# Optional: JAVA_HOME (defaults to java/javac/jar on PATH)
set -euo pipefail
P="$(cd "$(dirname "$0")/.." && pwd)"
BT="${ANDROID_SDK:?set ANDROID_SDK}/build-tools/35.0.0"
AJ="$ANDROID_SDK/platforms/android-35/android.jar"
JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
JAR="${JAVA_HOME:+$JAVA_HOME/bin/}jar"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
SRC="$P/app/src/main"
W="$P/manual-build/work"
rm -rf "$W"; mkdir -p "$W/gen" "$W/classes" "$W/dex"
OUT="$P/CassidySpeedCheck-v1.8.apk"

echo "== resources: compile + link"
"$BT/aapt2" compile --dir "$SRC/res" -o "$W/res.zip"
"$BT/aapt2" link -o "$W/base.apk" -I "$AJ" \
  --manifest "$SRC/AndroidManifest.xml" \
  --java "$W/gen" \
  "$W/res.zip"

echo "== BuildConfig"
mkdir -p "$W/bc"
cat > "$W/bc/BuildConfig.java" <<EOF
package com.dewitt.cassidyspeed;
public final class BuildConfig {
  public static final boolean DEBUG = false;
  public static final String APPLICATION_ID = "com.dewitt.cassidyspeed";
  public static final String BUILD_TYPE = "release";
  public static final int VERSION_CODE = 9;
  public static final String VERSION_NAME = "1.8";
}
EOF

echo "== javac (framework only)"
find "$SRC/java" -name '*.java' > "$W/sources.txt"
find "$W/gen" -name 'R.java' >> "$W/sources.txt"
echo "$W/bc/BuildConfig.java" >> "$W/sources.txt"
"$JAVAC" -source 17 -target 17 -nowarn -encoding UTF-8 \
  -cp "$AJ" -d "$W/classes" @"$W/sources.txt"
"$JAR" cf "$W/appclasses.jar" -C "$W/classes" .

echo "== d8"
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 31 \
  --lib "$AJ" --output "$W/dex" "$W/appclasses.jar"

echo "== package"
cp "$W/base.apk" "$W/out.apk"
( cd "$W/dex" && zip -q "$W/out.apk" classes*.dex )
"$BT/zipalign" -f -p 4 "$W/out.apk" "$W/aligned.apk"

echo "== sign (your own keystore, via environment only)"
"$BT/apksigner" sign --ks "${KS_FILE:?set KS_FILE to your keystore path}" \
  --ks-pass env:KS_PASS --key-pass env:KS_PASS \
  --ks-key-alias "${KS_ALIAS:?set KS_ALIAS to your key alias}" \
  --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT" "$W/aligned.apk"
"$BT/apksigner" verify --print-certs "$OUT"
echo "== DONE -> $OUT"
