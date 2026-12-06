package Server.live;

import Server.service.UploadResult;

import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

/**
 * 실시간 강의: 시작 → 소리를 보내며 문장 받기 → 끝내기(요약·저장).
 * 앱이 갑자기 꺼져 요청이 끊긴 강의는 {@link #IDLE_MS} 뒤에 서버가 대신 끝내고 저장한다.
 */
public final class LiveService {

    static final int MAX_TITLE = 200;
    private static final long IDLE_MS = 2 * 60_000L;
    /** LLM 키의 분당 30번 한도 안에 들도록 */
    private static final long TRANSLATE_INTERVAL_MS = 2_100;

    private final SpeechRecognizer recognizer;
    private final IntFunction<LiveTranslator> translators;
    private final LiveSession.Saver saver;
    private final long translateIntervalMs;
    private final Map<String, LiveSession> sessions = new ConcurrentHashMap<>();

    /** @param translators 사용자 번호 → 강의 하나의 번역기 */
    public LiveService(SpeechRecognizer recognizer, IntFunction<LiveTranslator> translators, LiveSession.Saver saver) {
        this(recognizer, translators, saver, TRANSLATE_INTERVAL_MS);
        ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "live-cleaner");
            t.setDaemon(true);
            return t;
        });
        cleaner.scheduleWithFixedDelay(() -> finishIdle(System.currentTimeMillis() - IDLE_MS), 1, 1, TimeUnit.MINUTES);
    }

    LiveService(SpeechRecognizer recognizer, IntFunction<LiveTranslator> translators, LiveSession.Saver saver,
                long translateIntervalMs) {
        this.recognizer = recognizer;
        this.translators = translators;
        this.saver = saver;
        this.translateIntervalMs = translateIntervalMs;
    }

    /** @return 이후 요청에 쓸 강의 번호 */
    public String start(int userId, String title) throws LiveException {
        LiveSession session = new LiveSession(userId, checkTitle(title), translators.apply(userId), translateIntervalMs);
        session.start(recognizer);
        String id = UUID.randomUUID().toString();
        sessions.put(id, session);
        return id;
    }

    /** 소리를 보내고(비어 있어도 됨) since 뒤에 바뀐 문장을 받는다. */
    public LiveSession.Update audio(int userId, String id, byte[] pcm, long since) throws LiveException {
        return session(userId, id).audio(pcm, since);
    }

    public UploadResult stop(int userId, String id, String title)
            throws LiveException, SQLException, InterruptedException {
        return finish(id, session(userId, id), checkTitle(title));
    }

    private UploadResult finish(String id, LiveSession session, String title)
            throws LiveException, SQLException, InterruptedException {
        try {
            UploadResult result = session.finish(title, saver);
            sessions.remove(id);
            return result;
        } catch (LiveException e) {
            sessions.remove(id);   // 저장할 내용이 없음
            throw e;
        }
    }

    /** 마지막 요청이 before 보다 오래된 강의를 끝내고 저장한다. 저장에 실패하면 다음에 다시 한다. */
    void finishIdle(long before) {
        sessions.forEach((id, session) -> {
            if (session.lastUsed() < before) {
                try {
                    finish(id, session, null);
                    System.out.println("[실시간 강의] 연결이 끊긴 녹음을 저장했습니다");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    System.out.println("[실시간 강의] 연결이 끊긴 녹음을 저장하지 못했습니다: " + e.getMessage());
                }
            }
        });
    }

    private LiveSession session(int userId, String id) throws LiveException {
        LiveSession session = sessions.get(id);
        if (session == null || session.userId != userId) {
            throw new LiveException(404, "LIVE_NOT_FOUND",
                    "진행 중인 녹음이 없습니다. 이미 저장됐을 수 있으니 History 를 확인하세요.");
        }
        return session;
    }

    private static String checkTitle(String title) throws LiveException {
        String t = title == null ? "" : title.strip();
        if (t.isEmpty() || t.length() > MAX_TITLE) {
            throw new LiveException(400, "BAD_TITLE", "제목은 1~" + MAX_TITLE + "자로 입력하세요.");
        }
        return t;
    }
}
