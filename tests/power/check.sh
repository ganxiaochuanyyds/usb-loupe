#!/bin/bash
# Run from usb-loupe after bash android.sh. Uses only synthetic gray frames.
set -euo pipefail
SDK=${ANDROID_HOME:-$HOME/Library/Android/sdk}
B=$SDK/build-tools/35.0.0
J=$SDK/platforms/android-35/android.jar
adb_loupe_test(){ "$SDK/platform-tools/adb" "$@"; }
package=dev.cat.loupe.powercheck
abi=$(adb_loupe_test shell getprop ro.product.cpu.abi | tr -d '\r')
case "$abi" in arm64-v8a|armeabi-v7a) ;; *) echo "Requires ARM Android"; exit 1;; esac
mkdir -p out/powercheck
javac -Xlint:-options --release 8 -classpath "$J:out/classes" -d out/powercheck tests/PowerCheck.java
"$B/d8" --lib "$J" --min-api 28 --output out/powercheck out/powercheck/dev/cat/loupe/*.class out/classes/dev/cat/loupe/*.class deps/classes.jar deps/zxing.jar deps/kotlin.jar
"$B/aapt" package -f -M tests/power/AndroidManifest.xml -I "$J" -F out/powercheck/check.apk
(cd out/powercheck && zip -q check.apk classes.dex)
(cd out && zip -q powercheck/check.apk "lib/$abi/libloupe.so")
"$B/zipalign" -f 4 out/powercheck/check.apk out/powercheck/a.apk
"$B/apksigner" sign --ks ~/.android/debug.keystore --ks-pass pass:android --out out/powercheck/test.apk out/powercheck/a.apk
if adb_loupe_test shell pm path "$package" |grep -q '^package:'; then echo "Test package already installed"; exit 1; fi
adb_loupe_test install --no-incremental -t out/powercheck/test.apk
trap 'adb_loupe_test uninstall "$package"' EXIT
report=$(adb_loupe_test shell am instrument -w "$package/dev.cat.loupe.PowerCheck")
echo "$report"
grep -q 'decoded=8' <<<"$report"
adb_loupe_test exec-out run-as "$package" cat files/synthetic.h264 >out/synthetic.h264
cargo test --bin loupe android_avc_sample -- --ignored
