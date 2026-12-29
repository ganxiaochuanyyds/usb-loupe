#!/bin/bash
set -eu
SDK=$HOME/Library/Android/sdk
B=$SDK/build-tools/35.0.0
J=$SDK/platforms/android-35/android.jar
K=deps/kotlin.jar
mkdir -p out/qa/{assets,classes}
bash tests/match.sh
cp out/unit/positive1.pcm out/qa/assets/phrase.pcm
cp out/unit/negative1.pcm out/qa/assets/no.pcm
ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=1280x720 -frames:v 1 out/pattern.jpg
javac -Xlint:-options --release 8 -classpath "$J:deps/classes.jar:deps/zxing.jar:$K:out/classes" -d out/qa/classes tests/*.java
"$B/d8" --lib "$J" --min-api 28 --output out/qa out/qa/classes/dev/cat/loupe/*.class
"$B/aapt" package -f -A out/qa/assets -M tests/AndroidManifest.xml -I "$J" -F out/qa/base.apk
cd out/qa
zip -q base.apk classes.dex
"$B/zipalign" -f 4 base.apk aligned.apk
"$B/apksigner" sign --ks ~/.android/debug.keystore --ks-pass pass:android --out check.apk aligned.apk
