#!/bin/bash
set -eu
mkdir -p out/unit
javac -d out/unit phone/Signature.java tests/MatchCheck.java
sample(){
 say -v Tingting -r "$2" -o "out/unit/$1.aiff" "$3"
 ffmpeg -loglevel error -y -i "out/unit/$1.aiff" -ar 16000 -ac 1 -f s16le "out/unit/$1.pcm"
}
sample positive1 180 '我要拍照'
sample positive2 205 '我要拍照'
sample positive3 155 '我要拍照'
sample negative1 180 '打开电视'
sample negative2 180 '我想吃饭'
sample negative3 180 '你好小米'
sample negative4 180 '我要睡觉'
java -cp out/unit dev.cat.loupe.MatchCheck out/unit/{positive,negative}*.pcm
