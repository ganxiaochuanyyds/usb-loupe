#!/bin/bash
set -eu
cd "$(dirname "$0")"
bash dependencies.sh
SDK=${ANDROID_HOME:-$HOME/Library/Android/sdk}
B=$SDK/build-tools/35.0.0
J=$SDK/platforms/android-35/android.jar
NDK_VERSION=${NDK_VERSION:-27.2.12479018}
case "$(uname -s)" in
  Darwin) NDK_HOST=darwin-x86_64 ;;
  Linux)  NDK_HOST=linux-x86_64 ;;
  *) echo "Unsupported host OS: $(uname -s)" >&2; exit 1 ;;
esac
NDK=${ANDROID_NDK_HOME:-$SDK/ndk/$NDK_VERSION}/toolchains/llvm/prebuilt/$NDK_HOST/bin
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$NDK/aarch64-linux-android28-clang
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER=$NDK/armv7a-linux-androideabi28-clang
export CC_aarch64_linux_android="$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
export CC_armv7_linux_androideabi="$CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER"
export AR_aarch64_linux_android="$NDK/llvm-ar"
export AR_armv7_linux_androideabi="$NDK/llvm-ar"
cargo build --locked --release --lib --target aarch64-linux-android --target armv7-linux-androideabi
rm -rf out/classes out/assets out/lib
mkdir -p out/{assets,classes,lib/{arm64-v8a,armeabi-v7a}}
cp target/aarch64-linux-android/release/libloupe.so out/lib/arm64-v8a/
cp target/armv7-linux-androideabi/release/libloupe.so out/lib/armeabi-v7a/
for abi in arm64-v8a armeabi-v7a; do
 unzip -joq deps/sherpa.aar "jni/$abi/libonnxruntime.so" "jni/$abi/libsherpa-onnx-jni.so" -d out/lib/$abi
done
unzip -oq deps/sherpa.aar classes.jar -d deps
K=deps/kotlin.jar
cp deps/sherpa-*/tokens.txt out/assets/
for part in encoder decoder joiner; do cp deps/sherpa-*/$part-epoch-12-*.int8.onnx out/assets/$part.onnx; done
cp phone/keywords.txt out/assets/
javac -Xlint:-options --release 8 -classpath "$J:deps/classes.jar:deps/zxing.jar:$K" -d out/classes phone/*.java
"$B/d8" --lib "$J" --min-api 28 --output out out/classes/dev/cat/loupe/*.class deps/classes.jar deps/zxing.jar "$K"
"$B/aapt" package -f -S phone/res -A out/assets -M phone/AndroidManifest.xml -I "$J" -F out/base.apk
cd out
zip -q base.apk classes.dex lib/*/*.so
"$B/zipalign" -f 4 base.apk aligned.apk
KEYSTORE=${KEYSTORE:-$HOME/.android/debug.keystore}
KEYSTORE_PASS=${KEYSTORE_PASS:-pass:android}
SIGN_ARGS=(--ks "$KEYSTORE" --ks-pass "$KEYSTORE_PASS")
if [ -n "${KEY_ALIAS:-}" ]; then
  SIGN_ARGS+=(--ks-key-alias "$KEY_ALIAS")
fi
if [ -n "${KEY_PASS:-}" ]; then
  SIGN_ARGS+=(--key-pass "$KEY_PASS")
fi
"$B/apksigner" sign "${SIGN_ARGS[@]}" --out Loupe.apk aligned.apk
