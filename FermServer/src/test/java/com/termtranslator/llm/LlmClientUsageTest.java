package com.termtranslator.llm;

import com.sun.net.httpserver.HttpServer;
import com.termtranslator.core.Json;
import com.termtranslator.llm.LlmClient.Message;
import com.termtranslator.llm.LlmClient.Usage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 응답의 usage 읽기, HTTP 요청마다 사용량을 알려 주는지 (내 컴퓨터의 가짜 LLM 서버, 네트워크 필요 없음). */
class LlmClientUsageTest {

    private static final String OK_BODY = "{\"model\":\"gemma-4-26b-it\",\"choices\":[{\"message\":{\"content\":\"hi\"}}],"
            + "\"usage\":{\"prompt_tokens\":1200,\"completion_tokens\":300,"
            + "\"prompt_tokens_details\":{\"cached_tokens\":200}}}";

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** 요청마다 bodies 를 차례로 돌려주는 가짜 LLM 서버 (상태 코드, 본문) */
    private LlmClient fakeServer(Object[]... responses) throws IOException {
        AtomicInteger n = new AtomicInteger();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", ex -> {
            ex.getRequestBody().readAllBytes();
            Object[] r = responses[Math.min(n.getAndIncrement(), responses.length - 1)];
            byte[] body = ((String) r[1]).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders((Integer) r[0], body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return LlmClient.of("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
    }

    private record Call(String requestedModel, String status, String responseModel, Usage usage) {
    }

    /** 받은 알림을 모아 두는 관찰자 */
    private static LlmClient.CallListener recorder(List<Call> calls) {
        return requested -> (status, responseModel, usage) -> calls.add(new Call(requested, status, responseModel, usage));
    }

    private static final List<Message> MESSAGES = List.of(Message.user("안녕"));

    @Test
    void readsAllTokenCounts() {
        Usage u = LlmClient.usageOf(Json.parseObject(OK_BODY));
        assertEquals(new Usage(1200L, 200L, 300L), u);
    }

    @Test
    void missingValuesAreNull() {
        assertEquals(new Usage(50L, null, 7L),
                LlmClient.usageOf(Json.parseObject("{\"usage\":{\"prompt_tokens\":50,\"completion_tokens\":7}}")),
                "vLLM 처럼 prompt_tokens_details 가 없으면 캐시는 null");
        assertEquals(new Usage(50L, null, null),
                LlmClient.usageOf(Json.parseObject("{\"usage\":{\"prompt_tokens\":50,\"completion_tokens\":\"x\","
                        + "\"prompt_tokens_details\":null}}")));
        assertEquals(Usage.UNKNOWN, LlmClient.usageOf(Json.parseObject("{\"choices\":[]}")));
        assertEquals(Usage.UNKNOWN, LlmClient.usageOf(null));
    }

    @Test
    void reportsEachHttpRequest() throws Exception {
        LlmClient client = fakeServer(new Object[]{503, "busy"}, new Object[]{200, OK_BODY});
        List<Call> calls = new ArrayList<>();

        LlmClient.ChatResult r = client.chat("gemma-4-26b", MESSAGES, 0.2, 100, Long.MAX_VALUE, recorder(calls));

        assertEquals("hi", r.content());
        assertEquals(2, calls.size(), "503 뒤에 다시 시도 → HTTP 요청 2번");
        assertEquals(new Call("gemma-4-26b", "HTTP_503", null, Usage.UNKNOWN), calls.get(0));
        assertEquals(new Call("gemma-4-26b", "SUCCESS", "gemma-4-26b-it", new Usage(1200L, 200L, 300L)), calls.get(1));
    }

    @Test
    void reportsClientErrorAndBrokenResponse() throws Exception {
        List<Call> calls = new ArrayList<>();
        LlmClient bad = fakeServer(new Object[]{400, "bad request"});
        assertThrows(IOException.class, () -> bad.chat("m", MESSAGES, 0.2, 100, Long.MAX_VALUE, recorder(calls)));
        stop();
        LlmClient broken = fakeServer(new Object[]{200, "{\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":0}}"});
        assertThrows(IOException.class, () -> broken.chat("m", MESSAGES, 0.2, 100, Long.MAX_VALUE, recorder(calls)));

        assertEquals("HTTP_400", calls.get(0).status());
        assertEquals("INVALID_RESPONSE", calls.get(1).status(), "choices 가 없음");
        assertEquals(new Usage(5L, null, 0L), calls.get(1).usage(), "그래도 토큰 수는 남김");
    }

    @Test
    void listenerFailureDoesNotBreakRequest() throws Exception {
        LlmClient client = fakeServer(new Object[]{200, OK_BODY});
        LlmClient.CallListener throwsOnStart = requested -> {
            throw new IllegalStateException("기록 실패 (테스트)");
        };
        LlmClient.CallListener throwsOnFinish = requested -> (status, model, usage) -> {
            throw new IllegalStateException("기록 실패 (테스트)");
        };
        assertEquals("hi", client.chat("m", MESSAGES, 0.2, 100, Long.MAX_VALUE, throwsOnStart).content());
        assertEquals("hi", client.chat("m", MESSAGES, 0.2, 100, Long.MAX_VALUE, throwsOnFinish).content());
    }

    @Test
    void demoModeSendsNothingAndReportsNothing() throws Exception {
        List<Call> calls = new ArrayList<>();
        LlmClient.demo().chat("m", MESSAGES, 0.2, 100, Long.MAX_VALUE, recorder(calls));
        assertTrue(calls.isEmpty());
    }

    @Test
    void noListenerIsFine() throws Exception {
        LlmClient client = fakeServer(new Object[]{200, OK_BODY});
        assertEquals("hi", client.chat("m", MESSAGES, 0.2, 100).content());
    }
}
