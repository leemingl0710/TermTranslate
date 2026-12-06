package Server.usage;

import Server.extract.Item;
import Server.translate.LlmTranslator;
import Server.translate.Translation;
import com.sun.net.httpserver.HttpServer;
import com.termtranslator.core.TranslationPipeline;
import com.termtranslator.llm.LlmClient;
import com.termtranslator.llm.LlmClient.Usage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** LLM 사용량 기록: 요청마다 STARTED → 결과, 기록이 실패해도 번역은 계속 (DB 없이 가짜 기록기). */
class UsageSessionTest {

    private static final ApiPrices PRICES = new ApiPrices(
            new BigDecimal("0.40"), new BigDecimal("0.10"), new BigDecimal("1.60"));

    /** 받은 기록을 모아 두는 가짜 기록기 */
    static final class FakeLogger implements ApiUsageLogger {
        final List<String> rows = new ArrayList<>();
        final List<String> finished = new ArrayList<>();
        final List<BigDecimal> costs = new ArrayList<>();
        List<Long> attachedIds;
        Integer attachedDocument;

        @Override
        public synchronized long start(Integer userId, String requestType, String requestedModel) {
            rows.add(userId + "|" + requestType + "|" + requestedModel);
            return rows.size();
        }

        @Override
        public synchronized void finish(long logId, String status, String model, Usage usage, BigDecimal costUsd) {
            finished.add(logId + "|" + status + "|" + model + "|" + usage.promptTokens() + "/"
                    + usage.cachedPromptTokens() + "/" + usage.completionTokens());
            costs.add(costUsd);
        }

        @Override
        public void attachDocument(List<Long> logIds, int documentId) {
            attachedIds = logIds;
            attachedDocument = documentId;
        }
    }

    /** 모든 기록이 실패하는 기록기 (DB 가 꺼진 경우) */
    static final class BrokenLogger implements ApiUsageLogger {
        int calls;

        @Override
        public long start(Integer userId, String requestType, String requestedModel) throws SQLException {
            calls++;
            throw new SQLException("DB 없음 (테스트)");
        }

        @Override
        public void finish(long logId, String status, String model, Usage usage, BigDecimal costUsd)
                throws SQLException {
            calls++;
            throw new SQLException("DB 없음 (테스트)");
        }

        @Override
        public void attachDocument(List<Long> logIds, int documentId) throws SQLException {
            calls++;
            throw new SQLException("DB 없음 (테스트)");
        }
    }

    @Test
    void startsThenFinishesTheSameRow() {
        FakeLogger log = new FakeLogger();
        UsageSession session = new UsageSession(log, PRICES, 7);

        LlmClient.CallListener.Call call = session.forRequest("TRANSLATE_BUNDLE").started("gemma-4-26b");
        assertEquals(List.of("7|TRANSLATE_BUNDLE|gemma-4-26b"), log.rows, "요청 직전에 STARTED 행");
        call.finished("SUCCESS", "gemma-4-26b-it", new Usage(1200L, 200L, 300L));
        session.forRequest("UNIT_SUMMARY").started("gemma-4-26b").finished("TIMEOUT", null, Usage.UNKNOWN);

        assertEquals(List.of("1|SUCCESS|gemma-4-26b-it|1200/200/300", "2|TIMEOUT|gemma-4-26b|null/null/null"),
                log.finished, "응답 모델이 없으면 요청한 모델");
        assertEquals(new BigDecimal("0.00090000"), log.costs.get(0));
        assertNull(log.costs.get(1), "토큰을 모르면 비용 NULL");

        session.attachDocument(42);
        assertEquals(List.of(1L, 2L), log.attachedIds);
        assertEquals(42, log.attachedDocument);
    }

    @Test
    void loggerFailuresAreSwallowed() {
        BrokenLogger log = new BrokenLogger();
        UsageSession session = new UsageSession(log, PRICES, 7);
        assertDoesNotThrow(() -> {
            session.forRequest("TRANSLATE_BUNDLE").started("m").finished("SUCCESS", "m", Usage.UNKNOWN);
            session.attachDocument(1);
        });
        assertEquals(1, log.calls, "시작 기록이 실패하면 갱신·문서 연결은 하지 않음");
        assertTrue(session.logIds().isEmpty());
    }

    // ---------------- 번역 전체 (가짜 LLM 서버) ----------------

    private static final String BUNDLE_JSON = "{\"pages\":[{\"page\":1,\"translation\":\"Stress is force per area.\","
            + "\"summary\":[\"s\"],\"linksToPrevious\":\"\"}],\"conceptExplanation\":\"c\","
            + "\"bundleSummary\":\"summary\",\"newTerms\":[]}";
    private static final String UNIT_JSON = "{\"unitSummary\":\"unit\",\"keyConcepts\":[\"stress\"],\"terms\":[],"
            + "\"checklist\":[],\"quizzes\":[]}";

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** 단원 요청이면 단원 JSON, 아니면 묶음 JSON 을 usage 와 함께 돌려주는 가짜 LLM 서버 */
    private LlmTranslator translatorWithFakeServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            String request = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String content = request.contains("consecutive sections") ? UNIT_JSON : BUNDLE_JSON;
            String body = "{\"model\":\"gemma-4-26b\",\"choices\":[{\"message\":{\"content\":"
                    + com.termtranslator.core.Json.write(content) + "}}],"
                    + "\"usage\":{\"prompt_tokens\":1000,\"completion_tokens\":100}}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();   // /v1/models 는 404 → 모델 목록 확인은 건너뜀
        LlmClient client = LlmClient.of("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        return new LlmTranslator(client, "gemma-4-26b",
                new TranslationPipeline.Options(4, 0.2, 1000, "English", 0), null, null);
    }

    private static final List<Item> ITEMS = List.of(
            new Item("a.pdf", "pdf", 1, Item.Origin.TEXT, "응력은 단위 면적당 내력이다.", List.of(), null));

    @Test
    void translationLogsOneRowPerLlmRequest() throws Exception {
        FakeLogger log = new FakeLogger();
        Translation t = translatorWithFakeServer().translate("a.pdf", ITEMS, new UsageSession(log, PRICES, 3));

        assertNotNull(t.translatedText());
        assertEquals(List.of("3|TRANSLATE_BUNDLE|gemma-4-26b", "3|UNIT_SUMMARY|gemma-4-26b"), log.rows);
        assertEquals(List.of("1|SUCCESS|gemma-4-26b|1000/null/100", "2|SUCCESS|gemma-4-26b|1000/null/100"),
                log.finished);
        assertEquals(new BigDecimal("0.00056000"), log.costs.get(0));
    }

    @Test
    void brokenLoggerDoesNotFailTranslation() throws Exception {
        BrokenLogger log = new BrokenLogger();
        Translation t = translatorWithFakeServer().translate("a.pdf", ITEMS, new UsageSession(log, PRICES, 3));

        assertNotNull(t.translatedText(), "기록이 모두 실패해도 번역 결과는 그대로");
        assertTrue(t.translatedText().contains("Stress is force per area."));
        assertNotNull(t.summary());
        assertEquals(2, log.calls, "요청 2번 모두 기록을 시도함");
    }

    @Test
    void demoModeLogsNothing() {
        FakeLogger log = new FakeLogger();
        LlmTranslator demo = new LlmTranslator(LlmClient.demo(), "demo-model",
                new TranslationPipeline.Options(4, 0.2, 1000, "English", 0), null, null);
        Translation t = demo.translate("a.pdf", ITEMS, new UsageSession(log, PRICES, 3));
        assertNotNull(t.translatedText());
        assertTrue(log.rows.isEmpty(), "TRANSLATE_DEMO 는 실제 요청이 없으니 기록도 없음");
        assertFalse(t.translatedText().isBlank());
    }
}
