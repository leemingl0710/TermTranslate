package com.termtranslator.core;

import com.termtranslator.core.Models.BundleOutput;
import com.termtranslator.core.Models.Page;
import com.termtranslator.core.Models.PipelineResult;
import com.termtranslator.llm.LlmClient.ChatResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** LLM 이 응답하지 않을 때: 연속 실패·전체 시간 상한으로 멈추는지 (가짜 LLM, 가짜 시계 → 기다리지 않음). */
class TranslationPipelineLimitTest {

    private static final String BUNDLE_JSON = "{\"pages\":[{\"page\":1,\"translation\":\"t\",\"summary\":[\"s\"],"
            + "\"linksToPrevious\":\"\"}],\"conceptExplanation\":\"c\","
            + "\"bundleSummary\":\"summary\",\"newTerms\":[]}";
    private static final String UNIT_JSON = "{\"unitSummary\":\"unit\",\"keyConcepts\":[],\"terms\":[],"
            + "\"checklist\":[],\"quizzes\":[]}";

    /** 페이지 n장 (묶음 크기 1 → 묶음 n개) */
    private static List<Page> pages(int n) {
        List<Page> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            out.add(new Page(i, "페이지 " + i));
        }
        return out;
    }

    private static TranslationPipeline.Options options(int maxFailures, int timeoutMin) {
        return new TranslationPipeline.Options(1, 0.2, 1000, "English", 0, maxFailures, timeoutMin);
    }

    private final List<String> logs = new ArrayList<>();
    private final AtomicLong now = new AtomicLong(1_000_000L);
    private int calls;

    private TranslationPipeline pipeline(TranslationPipeline.Chat chat, TranslationPipeline.Options opt) {
        return new TranslationPipeline(chat, now::get, new TermDictionary(List.of()), opt, logs::add);
    }

    /** 단원 요청이면 단원 JSON, 아니면 묶음 JSON */
    private static ChatResult ok(String userPrompt) {
        return new ChatResult(userPrompt.contains("consecutive sections") ? UNIT_JSON : BUNDLE_JSON, 1, 1, 1);
    }

    @Test
    void normalRunIsUnaffected() throws Exception {
        PipelineResult r = pipeline((m, msgs, t, max, deadline, type) -> {
            calls++;
            return ok(msgs.get(1).content());
        }, options(2, 20)).run("m", pages(5));
        assertEquals(6, calls, "묶음 5개 + 단원 1번");
        assertTrue(r.bundles().stream().noneMatch(BundleOutput::failed));
        assertNotNull(r.unit());
    }

    @Test
    void consecutiveFailuresStopFurtherCalls() throws Exception {
        PipelineResult r = pipeline((m, msgs, t, max, deadline, type) -> {
            calls++;
            throw new IOException("서버에 연결할 수 없음");
        }, options(2, 20)).run("m", pages(10));
        assertEquals(2, calls, "2번 연속 실패하면 남은 8개 묶음과 단원 요청은 보내지 않음");
        assertEquals(10, r.bundles().size(), "건너뛴 묶음도 실패로 기록");
        assertTrue(r.bundles().stream().allMatch(BundleOutput::failed));
        assertNull(r.unit());
        assertTrue(logs.stream().anyMatch(l -> l.contains("연속 2번 실패 → 남은 묶음 8개 건너뜀")), logs.toString());
    }

    @Test
    void oneFailureBetweenSuccessesDoesNotStop() throws Exception {
        PipelineResult r = pipeline((m, msgs, t, max, deadline, type) -> {
            calls++;
            if (calls == 2 || calls == 4) {
                throw new IOException("일시 오류");
            }
            return ok(msgs.get(1).content());
        }, options(2, 20)).run("m", pages(5));
        assertEquals(6, calls, "실패가 연속이 아니면 끝까지");
        assertEquals(2, r.bundles().stream().filter(BundleOutput::failed).count());
        assertNotNull(r.unit());
    }

    @Test
    void deadlineStopsFurtherBundles() throws Exception {
        List<Long> deadlines = new ArrayList<>();
        PipelineResult r = pipeline((m, msgs, t, max, deadline, type) -> {
            calls++;
            deadlines.add(deadline);
            now.addAndGet(8 * 60_000L);           // 묶음 하나에 8분 걸림
            return ok(msgs.get(1).content());
        }, options(2, 20)).run("m", pages(6));
        assertEquals(3, calls, "0·8·16분에 시작한 3개만 보냄 (24분째에는 상한 20분이 지남)");
        assertEquals(1_000_000L + 20 * 60_000L, deadlines.get(0), "요청에도 같은 마감 시각을 넘김");
        assertEquals(3, r.bundles().stream().filter(BundleOutput::failed).count());
        assertNull(r.unit(), "시간이 지나 단원 요청도 하지 않음");
        assertTrue(logs.stream().anyMatch(l -> l.contains("번역 시간 상한(20분) 초과 → 남은 묶음 3개 건너뜀")),
                logs.toString());
    }

    @Test
    void zeroMeansNoLimit() throws Exception {
        List<Long> deadlines = new ArrayList<>();
        PipelineResult r = pipeline((m, msgs, t, max, deadline, type) -> {
            calls++;
            deadlines.add(deadline);
            now.addAndGet(60 * 60_000L);
            if (calls <= 3) {
                throw new IOException("실패");
            }
            return ok(msgs.get(1).content());
        }, options(0, 0)).run("m", pages(4));
        assertEquals(5, calls, "0 이면 연속 실패·시간 상한 모두 없음");
        assertEquals(Long.MAX_VALUE, deadlines.get(0));
        assertNotNull(r.unit());
    }

    @Test
    void defaultsKeepOldConstructor() {
        TranslationPipeline.Options o = new TranslationPipeline.Options(4, 0.2, 8192, "English", 3);
        assertEquals(2, o.maxConsecutiveFailures());
        assertEquals(20, o.totalTimeoutMin());
    }
}
