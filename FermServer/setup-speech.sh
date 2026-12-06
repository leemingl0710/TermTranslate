#!/usr/bin/env bash
# 실시간 강의용 음성 인식 모델 받기 (한 번만, 약 160MB): ./setup-speech.sh
set -e
cd "$(dirname "$0")"
URL=https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models
NAME=sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17
mkdir -p models/speech
curl -fL -o models/speech/silero_vad.onnx "$URL/silero_vad.onnx"
curl -fL -o models/speech.tar.bz2 "$URL/$NAME.tar.bz2"
tar -xjf models/speech.tar.bz2 -C models/speech --strip-components 1 "$NAME/model.int8.onnx" "$NAME/tokens.txt" "$NAME/LICENSE"
rm models/speech.tar.bz2
echo "준비 완료"
