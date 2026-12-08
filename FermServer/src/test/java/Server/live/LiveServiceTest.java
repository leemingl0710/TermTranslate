package Server.live;

import Server.extract.Item;
import Server.service.UploadResult;
import Server.translate.Translation;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LiveServiceTest {

    private SpeechRecognizer.Listener speech;
    private final List<String> saved = new ArrayList<>();
    private int failTranslations;
    private int failSaves;
    private int summaries;

    private final LiveTranslator translator = new LiveTranslator() {
        @Override
        public List<Sentence> translate(List<String> sentences, List<String> context) throws IOException {
            if (failTranslations-- > 0) {
                throw new IOException("LLM 꺼짐");
            }
            return sentences.stream().map(s -> new Sentence(s, "EN " + s)).toList();
        }

        @Override
        public Translation summarize(List<Item> items, Map<Integer, String> translations) {
            summaries++;
            return new Translation(translations.toString(), null, "summary", null, List.of());
        }
    };

    private final LiveService service = new LiveService(listener -> {
        speech = listener;
        return new SpeechRecognizer.Stream() {
            @Override
            public void write(byte[] pcm) {
            }

            @Override
            public void finish() {
            }
        };
    }, userId -> translator, (userId, title, items, translation) -> {
        if (failSaves-- > 0) {
            throw new SQLException("DB 꺼짐");
        }
        saved.add(userId + " " + title + " " + translation.translatedText());
        return new UploadResult(1, 2, title, items.size());
    }, 0);

    @Test
    void 들은_문장을_번역하고_끝나면_한_번_요약해_저장한다() throws Exception {
        String id = service.start(7, " 자료구조 ");
        speech.partial("스택");
        LiveSession.Update first = service.audio(7, id, new byte[32_000], 0);
        assertTrue(first.lines().get(0).listening());

        speech.sentence("스택입니다.");
        service.audio(7, id, new byte[32_000 * 300], first.version());
        speech.sentence("큐입니다.");
        UploadResult result = service.stop(7, id, "자료구조 5주차");

        assertEquals(2, result.itemCount());
        assertEquals(List.of("7 자료구조 5주차 {1=EN 스택입니다., 2=EN 큐입니다.}"), saved);
        assertEquals(1, summaries);
        assertEquals(404, assertThrows(LiveException.class, () -> service.stop(7, id, "x")).getStatus());
    }

    @Test
    void 번역이_실패하면_다시_하고_계속_실패해도_저장한다() throws Exception {
        failTranslations = 1;
        String id = service.start(1, "a");
        speech.sentence("하나");
        service.stop(1, id, "a");
        failTranslations = 100;
        id = service.start(1, "b");
        speech.sentence("둘");
        service.stop(1, id, "b");
        assertEquals(List.of("1 a {1=EN 하나}", "1 b {1=(Not translated)}"), saved);
    }

    @Test
    void 저장에_실패하면_다시_끝낼_수_있고_요약은_다시_하지_않는다() throws Exception {
        failSaves = 1;
        String id = service.start(1, "a");
        speech.sentence("하나");
        assertThrows(SQLException.class, () -> service.stop(1, id, "a"));
        service.stop(1, id, "a");
        assertEquals(1, saved.size());
        assertEquals(1, summaries);
    }

    @Test
    void 연결이_끊긴_강의는_말하던_문장까지_저장한다() throws Exception {
        service.start(1, "a");
        speech.partial("말하던 중");
        service.finishIdle(System.currentTimeMillis() + 1000);
        assertEquals(List.of("1 a {1=EN 말하던 중}"), saved);
    }

    @Test
    void 빈_녹음_빈_제목_다른_사용자는_거절한다() throws Exception {
        assertEquals(400, assertThrows(LiveException.class, () -> service.start(1, " ")).getStatus());
        String id = service.start(1, "a");
        assertEquals(404, assertThrows(LiveException.class, () -> service.audio(2, id, new byte[0], 0)).getStatus());
        assertEquals("NO_SPEECH", assertThrows(LiveException.class, () -> service.stop(1, id, "a")).getErrorType());
        assertTrue(saved.isEmpty());
    }
}
