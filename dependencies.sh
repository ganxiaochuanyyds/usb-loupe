#!/bin/bash
set -eu
mkdir -p deps
cd deps
fetch_loupe_dependency() {
  if [ ! -f "$1" ]; then curl -fLsS --retry 2 "$2" -o "$1.tmp"; mv "$1.tmp" "$1"; fi
  if command -v shasum >/dev/null 2>&1; then
    printf '%s  %s\n' "$3" "$1" | shasum -a 256 -c -
  else
    printf '%s  %s\n' "$3" "$1" | sha256sum -c -
  fi
}
fetch_loupe_dependency sherpa.aar https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.12.20/sherpa-onnx-1.12.20.aar e3905b1258b577d8d374db798618602ceaaff5805cbf9b356ab25267cd98144d
fetch_loupe_dependency kws.tar.bz2 https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01.tar.bz2 b2f7c89690dc8ce4c6ed6afeab7cd800c36ad1421fb6b6302b4a4b194cf7f35f
fetch_loupe_dependency zxing.jar https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar 8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82
fetch_loupe_dependency kotlin.jar https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.0.21/kotlin-stdlib-2.0.21.jar f31cc53f105a7e48c093683bbd5437561d1233920513774b470805641bedbc09
if [ ! -d sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01 ]; then tar xjf kws.tar.bz2; fi
