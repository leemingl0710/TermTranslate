package Server.live;

import Server.extract.Item;
import Server.service.UploadResult;
import Server.translate.Translation;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 진행 중인 강의 하나. 일을 나눠 맡은 스레드들이 문장 목록을 사이에 두고 이어진다 (생산자-소비자).
 * <pre>
 * HTTP 스레드: 소리 → 음성 인식기
 * 인식기 스레드: 인식된 문장 → 문장 목록
 * 번역 스레드(1개): 아직 번역하지 않은 문장을 모아 한 번에 번역
 * </pre>
 * 번역이 느려도 녹음·인식은 멈추지 않고, 밀린 문장은 한 요청으로 묶여 LLM 요청 한도 안에서 따라잡는다.
 */
public final class LiveSession implements SpeechRecognizer.Listener {

    /** 화면에 보낼 문장. english 는 번역 전이면 null. */
    public record Line(int index, String time, String korean, String english, boolean listening, boolean failed) {
    }

    /** since 뒤에 바뀐 문장들과 다음 요청에 넣을 version. */
    public record Update(long version, List<Line> lines) {
    }

    /** 요약까지 끝난 강의를 저장한다. */
    @FunctionalInterface
    public interface Saver {
        UploadResult save(int userId, String title, List<Item> items, Translation translation) throws SQLException;
    }

    private static final int BYTES_PER_SECOND = 16_000 * 2;
    /** 결과 화면의 한 페이지로 묶는 시간 */
    static final int PAGE_SECONDS = 300;
    private static final int MAX_BATCH = 8;
    private static final int CONTEXT = 3;
    private static final int MAX_ATTEMPTS = 3;

    private static final class Entry {
        final int second;
        String korean;
        String english;
        boolean listening = true;
        int attempts;
        long version;

        Entry(int second) {
            this.second = second;
        }

        boolean failed() {
            return english == null && attempts >= MAX_ATTEMPTS;
        }

        boolean waiting() {
            return !listening && english == null && !failed();
        }
    }

    final int userId;
    private final LiveTranslator translator;
    private final long translateIntervalMs;
    private final List<Entry> entries = new ArrayList<>();
    private final Thread worker;
    private SpeechRecognizer.Stream speech;
    private String title;
    private long audioBytes;
    private long version;
    private boolean speechFinished;
    private volatile long lastUsed = System.currentTimeMillis();

    private final Object finishLock = new Object();
    private Translation summary;

    /** @param translateIntervalMs 번역 요청 시작 사이의 최소 간격 (LLM 분당 요청 한도를 넘지 않게) */
    LiveSession(int userId, String title, LiveTranslator translator, long translateIntervalMs) {
        this.userId = userId;
        this.title = title;
        this.translator = translator;
        this.translateIntervalMs = translateIntervalMs;
        this.worker = new Thread(this::translateLoop, "live-translate");
        worker.setDaemon(true);
    }

    void start(SpeechRecognizer recognizer) throws LiveException {
        speech = recognizer.open(this);
        worker.start();
    }

    long lastUsed() {
        return lastUsed;
    }

    // ---------------- 소리 · 인식 ----------------

    Update audio(byte[] pcm, long since) throws LiveException {
        lastUsed = System.currentTimeMillis();
        if (pcm.length > 0) {
            synchronized (this) {
                if (speechFinished) {
                    throw new LiveException(409, "LIVE_FINISHED", "이미 끝난 녹음입니다.");
                }
                audioBytes += pcm.length;
            }
            try {
                speech.write(pcm);
            } catch (IOException e) {
                throw new LiveException(500, "SPEECH_FAILED", "음성 인식이 멈췄습니다. 녹음을 끝내면 지금까지의 내용은 저장됩니다.");
            }
        }
        return changesSince(since);
    }

    @Override
    public synchronized void partial(String text) {
        if (!text.isBlank()) {
            put(text, true);
        }
    }

    @Override
    public synchronized void sentence(String text) {
        Entry open = openEntry();
        if (!text.isBlank()) {
            put(text, false);
        } else if (open != null) {
            put(open.korean, false);
        }
        notifyAll();
    }

    private void put(String text, boolean listening) {
        Entry entry = openEntry();
        if (entry == null) {
            entry = new Entry((int) (audioBytes / BYTES_PER_SECOND));
            entries.add(entry);
        }
        entry.korean = text.strip();
        entry.listening = listening;
        entry.version = ++version;
    }

    private Entry openEntry() {
        Entry last = entries.isEmpty() ? null : entries.get(entries.size() - 1);
        return last != null && last.listening ? last : null;
    }

    private synchronized Update changesSince(long since) {
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            if (e.version > since) {
                String time = String.format("%02d:%02d:%02d", e.second / 3600, e.second / 60 % 60, e.second % 60);
                lines.add(new Line(i, time, e.korean, e.english, e.listening, e.failed()));
            }
        }
        return new Update(version, lines);
    }

    // ---------------- 번역 ----------------

    private void translateLoop() {
        try {
            while (true) {
                List<Entry> batch = new ArrayList<>();
                List<String> context = new ArrayList<>();
                synchronized (this) {
                    while (entries.stream().noneMatch(Entry::waiting)) {
                        if (speechFinished) {
                            return;
                        }
                        wait();
                    }
                    for (Entry e : entries) {
                        if (e.waiting() && batch.size() < MAX_BATCH) {
                            batch.add(e);
                        } else if (batch.isEmpty()) {
                            context.add(e.korean);
                        }
                    }
                }
                long started = System.currentTimeMillis();
                List<LiveTranslator.Sentence> translated = null;
                try {
                    translated = translator.translate(batch.stream().map(e -> e.korean).toList(),
                            context.subList(Math.max(0, context.size() - CONTEXT), context.size()));
                } catch (IOException | RuntimeException e) {
                    System.out.println("[실시간 번역] 실패: " + e.getMessage());
                }
                synchronized (this) {
                    for (int i = 0; i < batch.size(); i++) {
                        Entry e = batch.get(i);
                        e.attempts++;
                        if (translated != null) {
                            e.korean = translated.get(i).korean();
                            e.english = translated.get(i).english();
                        }
                        e.version = ++version;
                    }
                }
                Thread.sleep(Math.max(0, translateIntervalMs - (System.currentTimeMillis() - started)));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------- 끝내기 ----------------

    /** 남은 인식·번역을 마치고 요약해 저장한다. 저장에 실패하면 다시 불러도 되고, 요약은 다시 만들지 않는다. */
    UploadResult finish(String newTitle, Saver saver) throws LiveException, SQLException, InterruptedException {
        synchronized (finishLock) {
            if (newTitle != null) {
                title = newTitle;
            }
            if (!speechFinished) {
                speech.finish();
                synchronized (this) {
                    Entry open = openEntry();
                    if (open != null) {
                        put(open.korean, false);   // 인식기가 도중에 멈춘 문장도 남긴다
                    }
                    speechFinished = true;
                    notifyAll();
                }
            }
            worker.join();

            List<Item> items = new ArrayList<>();
            Map<Integer, String> translations = new TreeMap<>();
            synchronized (this) {
                for (Entry e : entries) {
                    int page = e.second / PAGE_SECONDS + 1;
                    items.add(new Item(title, "speech", page, Item.Origin.TEXT, e.korean, null, null));
                    translations.merge(page, e.english == null ? "(Not translated)" : e.english,
                            (a, b) -> a + "\n\n" + b);
                }
            }
            if (items.isEmpty()) {
                throw new LiveException(400, "NO_SPEECH", "인식된 말이 없어 저장하지 않았습니다.");
            }
            if (summary == null) {
                summary = translator.summarize(items, translations);
            }
            UploadResult result = saver.save(userId, title, items, summary);
            translator.saved(result.documentId());
            return result;
        }
    }
}
