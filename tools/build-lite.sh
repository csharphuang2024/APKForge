#!/system/bin/sh
# Build the APKForge app itself with a local APKForge toolchain.
# Usage: TOOLCHAIN=/data/data/com.dsh.apkforge/files/toolchain sh tools/build-lite.sh
set -eu
TC="${TOOLCHAIN:?set TOOLCHAIN to the extracted toolchain root}"
J="$TC/usr/lib/jvm/java-21-openjdk"
A="$TC/android.jar"
K="$TC/debug.keystore"
PROJ="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$PROJ/build"
export JAVA_HOME="$J" PATH="$TC/usr/bin:$J/bin:/system/bin" LD_LIBRARY_PATH="$J/lib:$J/lib/server:$TC/usr/lib"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"
"$TC/usr/bin/aapt2" compile --dir "$PROJ/app/res" -o "$OUT/res.zip"
"$TC/usr/bin/aapt2" link -o "$OUT/base.apk" -I "$A" --manifest "$PROJ/app/AndroidManifest.xml" --java "$OUT/gen" --min-sdk-version 26 --target-sdk-version 28 --version-code 2 --version-name 1.1.0 --auto-add-overlay "$OUT/res.zip" -A "$PROJ/app/assets"
find "$PROJ/app/java" "$OUT/gen" -name '*.java' > "$OUT/src.txt"
"$J/bin/javac" -encoding UTF-8 -source 17 -target 17 -classpath "$A" -d "$OUT/classes" @"$OUT/src.txt"
"$J/bin/jar" cf "$OUT/classes.jar" -C "$OUT/classes" .
"$J/bin/java" -Xmx2048m -cp "$TC/usr/share/java/d8.jar" com.android.tools.r8.D8 --min-api 26 --lib "$A" --output "$OUT/dex" "$OUT/classes.jar"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
"$J/bin/jar" uf "$OUT/unsigned.apk" -C "$OUT/dex" classes.dex
"$J/bin/java" -jar "$TC/usr/share/java/apksigner.jar" sign --ks "$K" --ks-pass pass:android --key-pass pass:android --out "$OUT/APKForge.apk" "$OUT/unsigned.apk"
echo "built: $OUT/APKForge.apk"
