package ui.platform;

import ui.ApiClient.AnalysisResult;
import ui.ApiClient.ApiException;
import ui.ApiClient.LiveLine;
import ui.ApiClient.LiveUpdate;

import javax.sound.sampled.TargetDataLine;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * 강의 하나의 녹음. 스레드 두 개가 큐로 이어져, 네트워크가 느려도 소리를 놓치지 않는다.
 * <pre>
 * 마이크 스레드: 소리를 읽어 큐에 넣음
 * 전송 스레드:   큐에 쌓인 소리를 모아 서버로 보내고, 바뀐 문장을 받아 화면에 알림
 * </pre>
 */
final class LiveRecorder {

    /** 녹음 중 생기는 일. 작업 스레드에서 불린다. */
    interface Listener {
        void level(double level);

        void elapsed(long seconds);

        void lines(List<LiveLine> lines);

        /** 화면에 보여 줄 안내 (문제가 풀리면 null) */
        void notice(String message);

        /** 더 녹음할 수 없음 (마이크·서버 오류) */
        void failed(String message);
    }

    private static final int BYTES_PER_SECOND = 32_000;
    private static final int CHUNK = BYTES_PER_SECOND / 10;
    /** 한 번에 보내는 최대 크기 (서버 한도보다 작게) */
    private static final int MAX_SEND = 1024 * 1024;
    private static final int SILENT_CHUNKS = 30;

    private final LiveApi api;
    private final String id;
    private final Listener listener;
    private final BlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
    private final Thread sender;
    private volatile boolean stopping;
    private volatile TargetDataLine line;
    private Thread capture;
    private long capturedBytes;
    /** 아래 둘은 전송 스레드가 쓰고, 그 스레드가 끝난 뒤 stop 이 이어서 쓴다 */
    private long since;
    private byte[] unsent = new byte[0];

    private LiveRecorder(LiveApi api, String id, Listener listener) {
        this.api = api;
        this.id = id;
        this.listener = listener;
        this.sender = new Thread(this::sendLoop, "live-send");
        sender.setDaemon(true);
    }

    /** 마이크를 먼저 열어 본 뒤 서버에 강의를 만든다. 오래 걸릴 수 있으니 화면 스레드에서 부르지 말 것. */
    static LiveRecorder start(LiveApi api, String title, Microphone mic, Listener listener) throws Exception {
        mic.open().close();
        LiveRecorder recorder = new LiveRecorder(api, api.start(title), listener);
        recorder.sender.start();
        recorder.resume(mic);
        return recorder;
    }

    void resume(Microphone mic) throws Exception {
        TargetDataLine opened = mic.open();
        line = opened;
        capture = new Thread(() -> captureLoop(opened), "live-mic");
        capture.setDaemon(true);
        capture.start();
    }

    /** 마이크를 끈다. 이미 말한 문장의 번역은 계속 받는다. */
    void pause() throws InterruptedException {
        TargetDataLine open = line;
        line = null;
        if (open != null) {
            open.stop();
            open.close();
            capture.join();
        }
        listener.level(0);
    }

    /** 남은 소리를 모두 보내고 요약·저장까지 기다린다. 실패하면 다시 불러도 된다. */
    AnalysisResult stop(String title) throws ApiException, InterruptedException {
        pause();
        stopping = true;
        sender.join();
        while (unsent.length > 0 || !queue.isEmpty()) {
            send();   // 연결이 안 되면 여기서 ApiException → 소리는 남아 있어 다시 시도할 수 있다
        }
        return api.stop(id, title);
    }

    /** 결과를 기다리지 않고 멈춘다 (로그인이 풀렸을 때). 서버가 잠시 뒤 알아서 저장한다. */
    void abandon() {
        stopping = true;
        sender.interrupt();
        TargetDataLine open = line;
        line = null;
        if (open != null) {
            open.close();
        }
    }

    private void captureLoop(TargetDataLine mic) {
        byte[] buffer = new byte[CHUNK];
        int silent = 0;
        while (true) {
            int n = mic.read(buffer, 0, buffer.length);
            if (n > 0) {
                queue.add(java.util.Arrays.copyOf(buffer, n));
                capturedBytes += n;
                listener.elapsed(capturedBytes / BYTES_PER_SECOND);
                double level = level(buffer, n);
                listener.level(level);
                // 마이크 권한이 없으면 오류 없이 0 만 들어온다 (macOS)
                if (level > 0 && silent >= SILENT_CHUNKS) {
                    listener.notice(null);
                }
                silent = level == 0 ? silent + 1 : 0;
                if (silent == SILENT_CHUNKS) {
                    listener.notice("No sound from the microphone. Check the selected microphone and its permission.");
                }
            }
            if (n < buffer.length) {
                if (line == mic) {
                    listener.failed("The microphone was disconnected.");
                }
                return;
            }
        }
    }

    private void sendLoop() {
        boolean offline = false;
        try {
            while (!stopping) {
                Thread.sleep(offline ? 1000 : 300);
                try {
                    send();
                    if (offline) {
                        listener.notice(null);
                    }
                    offline = false;
                } catch (ApiException e) {
                    offline = true;
                    listener.notice("Connection lost. Still recording, trying again...");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 쌓인 소리를 보내고 바뀐 문장을 받는다. 소리가 없어도 번역을 받으러 간다.
     * 연결이 안 되면 소리를 남겨 두고 ApiException, 서버가 거절하면 그 소리는 버리고 알린다.
     */
    private void send() throws ApiException {
        if (unsent.length == 0) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] chunk;
            while (out.size() < MAX_SEND && (chunk = queue.poll()) != null) {
                out.writeBytes(chunk);
            }
            unsent = out.toByteArray();
        }
        try {
            LiveUpdate update = api.audio(id, unsent, since);
            since = update.version();
            if (!update.lines().isEmpty()) {
                listener.lines(update.lines());
            }
        } catch (ApiException e) {
            if (e.getStatus() == 0) {
                throw e;
            }
            listener.failed(e.getMessage());
        }
        unsent = new byte[0];
    }

    /** 말소리 크기(-60dB ~ -10dB)를 0~1 로. 완전히 0 인 소리만 0. */
    static double level(byte[] pcm, int length) {
        double sum = 0;
        for (int i = 0; i + 1 < length; i += 2) {
            int sample = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
            sum += (double) sample * sample;
        }
        if (sum == 0) {
            return 0;
        }
        double db = 20 * Math.log10(Math.sqrt(sum / (length / 2)) / 32768);
        return Math.max(0.01, Math.min(1, (db + 60) / 50));
    }
}
