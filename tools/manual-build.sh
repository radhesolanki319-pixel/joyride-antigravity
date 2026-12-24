set -eu
SRC="$HOME/workspace/joyride-antigravity/variant-a/app/src/main"
BT="$HOME/android-sdk/build-tools/34.0.0"
ANDROID_JAR="$HOME/android-sdk/platforms/android-34/android.jar"
JAVA="$HOME/android-tools/jdk-17.0.21+9/bin/java"
JAVAC="$HOME/android-tools/jdk-17.0.21+9/bin/javac"
WORK=/tmp/ja-build/work
rm -rf "$WORK"
mkdir -p "$WORK/gen" "$WORK/classes" "$WORK/dex"

sed 's|<manifest |<manifest package="inc.fun.joyride.antigravity" |' "$SRC/AndroidManifest.xml" > "$WORK/AndroidManifest.xml"

"$BT/aapt2" compile --dir "$SRC/res" -o "$WORK/compiled.zip"
"$BT/aapt2" link -o "$WORK/base.apk" -I "$ANDROID_JAR" \
  --manifest "$WORK/AndroidManifest.xml" \
  --java "$WORK/gen" \
  --custom-package inc.fun.joyride.antigravity \
  --min-sdk-version 29 --target-sdk-version 34 \
  --version-code 1 --version-name 1.0 \
  "$WORK/compiled.zip"
echo "aapt2 ok"
find "$WORK/gen" -name '*.java'

"$JAVAC" -cp "$ANDROID_JAR" -d "$WORK/classes" $(find "$WORK/gen" -name '*.java')
echo "R javac ok"

"$JAVA" -cp "$HOME/android-tools/kotlin-compiler.jar:$HOME/android-tools/kotlin-stdlib.jar:$HOME/android-tools/coroutines.jar:$HOME/android-tools/trove4j.jar:$HOME/android-tools/annotations.jar" \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib \
  -classpath "$ANDROID_JAR:/tmp/ja-build/libs/coroutines-core.jar:/tmp/ja-build/libs/coroutines-android.jar:$HOME/android-tools/kotlin-stdlib.jar:$WORK/classes" \
  -d "$WORK/classes" "$SRC"/java/inc/fun/joyride/antigravity/*.kt
echo "kotlinc ok"

"$HOME/android-tools/jdk-17.0.21+9/bin/jar" cf "$WORK/app-classes.jar" -C "$WORK/classes" .
"$BT/d8" --min-api 29 --lib "$ANDROID_JAR" --output "$WORK/dex" \
  "$WORK/app-classes.jar" \
  "$HOME/android-tools/kotlin-stdlib.jar" \
  /tmp/ja-build/libs/coroutines-core.jar \
  /tmp/ja-build/libs/coroutines-android.jar
echo "d8 ok"
ls -la "$WORK/dex"

cp "$WORK/base.apk" "$WORK/unsigned.apk"
cd "$WORK/dex" && zip -q "$WORK/unsigned.apk" classes.dex
"$BT/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
PW=$(cat "$HOME/workspace/joyride-antigravity/variant-a-signing/password.txt")
"$BT/apksigner" sign \
  --ks "$HOME/workspace/joyride-antigravity/variant-a-signing/joyride-anti.keystore" \
  --ks-key-alias joyrideanti \
  --ks-pass "pass:$PW" --key-pass "pass:$PW" \
  --out "$HOME/workspace/joyride-antigravity/apk/Joyride-Anti-v1.apk" \
  "$WORK/aligned.apk"
echo "signed ok"
