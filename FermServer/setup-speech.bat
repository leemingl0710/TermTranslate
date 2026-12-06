@echo off
rem 실시간 강의용 음성 인식 모델 받기 (한 번만, 약 160MB): 더블클릭
chcp 65001 >nul
cd /d "%~dp0"
set "URL=https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models"
set "NAME=sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17"
if not exist models\speech mkdir models\speech
curl -fL -o models\speech\silero_vad.onnx "%URL%/silero_vad.onnx" || goto :fail
curl -fL -o models\speech.tar.bz2 "%URL%/%NAME%.tar.bz2" || goto :fail
"%SystemRoot%\System32\tar.exe" -xjf models\speech.tar.bz2 -C models\speech --strip-components 1 "%NAME%/model.int8.onnx" "%NAME%/tokens.txt" "%NAME%/LICENSE" || goto :fail
del models\speech.tar.bz2
echo 준비 완료
pause
exit /b 0
:fail
echo 받지 못했습니다. 위 메시지를 확인하세요.
pause
exit /b 1
