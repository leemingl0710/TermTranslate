package Server.live;

import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * 이 PC 에서 하는 한국어 음성 인식 (sherpa-onnx). 소리를 밖으로 보내지 않는다.
 * Silero VAD 가 말이 끝나는 곳에서 문장을 나누고, SenseVoice 가 글자로 바꾼다.
 * 모델 파일은 setup-speech 스크립트가 models/speech 에 받아 둔다.
 */
public final class SherpaRecognizer implements SpeechRecognizer {

    private static final int RATE = 16_000;
    /** VAD 가 한 번에 보는 샘플 수 */
    private static final int WINDOW = 512;
    /** 말하는 중인 문장을 다시 인식하는 간격 */
    private static final int PARTIAL_SAMPLES = RATE * 7 / 10;
    /** 말이 시작되기 직전 소리도 조금 남긴다 */
    private static final int PREROLL = RATE * 4 / 5;
    private static final int MAX_SPEECH_SEC = 15;

    private final Path models;
    /** 모델이 커서 처음 쓸 때 한 번만 읽고 모든 강의가 같이 쓴다 */
    private OfflineRecognizer recognizer;

    public SherpaRecognizer(Path models) {
        this.models = models.toAbsolutePath().normalize();
    }

    @Override
    public Stream open(Listener listener) throws LiveException {
        for (String name : new String[]{"model.int8.onnx", "tokens.txt", "silero_vad.onnx"}) {
            if (!Files.isRegularFile(models.resolve(name))) {
                throw unavailable("모델 파일이 없습니다. FermServer 의 setup-speech 를 한 번 실행하세요.");
            }
        }
        try {
            load();
            return new SherpaStream(listener, newVad());
        } catch (RuntimeException | LinkageError e) {
            throw unavailable(e.toString());
        }
    }

    private static LiveException unavailable(String reason) {
        return new LiveException(503, "SPEECH_UNAVAILABLE", "음성 인식을 시작할 수 없습니다: " + reason);
    }

    private synchronized void load() {
        if (recognizer == null) {
            recognizer = new OfflineRecognizer(new OfflineRecognizerConfig.Builder()
                    .setOfflineModelConfig(new OfflineModelConfig.Builder()
                            .setSenseVoice(new OfflineSenseVoiceModelConfig.Builder()
                                    .setModel(models.resolve("model.int8.onnx").toString())
                                    .setLanguage("ko")
                                    .setInverseTextNormalization(true)
                                    .build())
                            .setTokens(models.resolve("tokens.txt").toString())
                            .setNumThreads(2)
                            .setDebug(false)
                            .build())
                    .build());
        }
    }

    private Vad newVad() {
        return new Vad(new VadModelConfig.Builder()
                .setSileroVadModelConfig(new SileroVadModelConfig.Builder()
                        .setModel(models.resolve("silero_vad.onnx").toString())
                        .setMinSilenceDuration(0.5f)
                        .setMinSpeechDuration(0.25f)
                        .setMaxSpeechDuration(MAX_SPEECH_SEC)
                        .setWindowSize(WINDOW)
                        .build())
                .setSampleRate(RATE)
                .setNumThreads(1)
                .setDebug(false)
                .build());
    }

    private synchronized String recognize(float[] samples) {
        OfflineStream stream = recognizer.createStream();
        try {
            stream.acceptWaveform(samples, RATE);
            recognizer.decode(stream);
            return recognizer.getResult(stream).getText().strip();
        } finally {
            stream.release();
        }
    }

    /** 강의 하나. HTTP 스레드는 소리를 큐에 넣기만 하고, 인식은 이 강의의 스레드가 한다. */
    private final class SherpaStream implements Stream {

        private static final byte[] END = new byte[0];

        private final Listener listener;
        private final Vad vad;
        private final BlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        private final Thread thread = new Thread(this::run, "live-speech");
        private final float[] window = new float[WINDOW];
        private int filled;
        /** 지금 말하는 문장의 소리 */
        private float[] speech = new float[RATE * (MAX_SPEECH_SEC + 5)];
        private int speechLength;
        private int sincePartial;

        SherpaStream(Listener listener, Vad vad) {
            this.listener = listener;
            this.vad = vad;
            thread.setDaemon(true);
            thread.start();
        }

        @Override
        public void write(byte[] pcm) throws IOException {
            if (!thread.isAlive()) {
                throw new IOException("음성 인식 스레드가 멈춤");
            }
            queue.add(pcm);
        }

        @Override
        public void finish() {
            queue.add(END);
            try {
                thread.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void run() {
            try {
                byte[] pcm;
                while ((pcm = queue.take()) != END) {
                    for (int i = 0; i + 1 < pcm.length; i += 2) {
                        window[filled++] = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8)) / 32768f;
                        if (filled == WINDOW) {
                            filled = 0;
                            accept();
                        }
                    }
                }
                vad.flush();
                emitFinished();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                System.out.println("[음성 인식] 멈춤: " + e);
            } finally {
                vad.release();
            }
        }

        private void accept() {
            vad.acceptWaveform(window.clone());
            if (speechLength + WINDOW > speech.length) {
                keepLast(PREROLL);
            }
            System.arraycopy(window, 0, speech, speechLength, WINDOW);
            speechLength += WINDOW;

            if (emitFinished()) {
                speechLength = 0;
                sincePartial = 0;
            } else if (!vad.isSpeechDetected()) {
                keepLast(PREROLL);
            } else if ((sincePartial += WINDOW) >= PARTIAL_SAMPLES && queue.size() < 3) {
                // 인식이 밀려 있으면 중간 결과는 건너뛰고 끝난 문장부터 따라잡는다
                sincePartial = 0;
                listener.partial(recognize(Arrays.copyOf(speech, speechLength)));
            }
        }

        private boolean emitFinished() {
            if (vad.empty()) {
                return false;
            }
            vad.clear();
            // VAD 가 자른 소리는 첫 글자가 잘려서, 직전 소리까지 모아 둔 speech 를 인식한다
            listener.sentence(recognize(Arrays.copyOf(speech, speechLength)));
            return true;
        }

        private void keepLast(int samples) {
            if (speechLength > samples) {
                System.arraycopy(speech, speechLength - samples, speech, 0, samples);
                speechLength = samples;
            }
        }
    }
}
