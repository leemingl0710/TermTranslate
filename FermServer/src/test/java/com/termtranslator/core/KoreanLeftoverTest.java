package com.termtranslator.core;

import com.termtranslator.core.Models.Page;
import com.termtranslator.core.Models.PipelineResult;
import com.termtranslator.core.Models.Term;
import com.termtranslator.core.Models.TermMatch;
import com.termtranslator.llm.LlmClient.ChatResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 번역문에 한국어 용어가 그대로 남으면 (예: "수직응력 (Normal stress)") 한 번 다시 요청하는지. */
class KoreanLeftoverTest {

    private static final String UNIT_JSON = "{\"unitSummary\":\"unit\",\"keyConcepts\":[],\"terms\":[],"
            + "\"checklist\":[],\"quizzes\":[]}";

    private static String bundle(String translation) {
        return "{\"pages\":[{\"page\":1,\"translation\":\"" + translation + "\",\"summary\":[\"s\"],"
                + "\"linksToPrevious\":\"\"}],\"conceptExplanation\":\"c\",\"bundleSummary\":\"b\",\"newTerms\":[]}";
    }

    private static final String MIXED = bundle("応力は 두 가지로 나눈다. 수직응력 (Normal stress) と 전단응력 (Shear stress)");
    private static final String CLEAN = bundle("応力は2つに分けられます。垂直応力 (normal stress) とせん断応力 (shear stress)");

    private final List<String> logs = new ArrayList<>();
    private final List<String> prompts = new ArrayList<>();
    /** api_logs 에 남는 요청 종류 */
    private final List<String> types = new ArrayList<>();

    private PipelineResult run(String... bundleReplies) throws Exception {
        int[] n = {0};
        TranslationPipeline.Options opt = new TranslationPipeline.Options(1, 0.2, 1000, "Japanese", 0, 2, 20);
        return new TranslationPipeline((m, msgs, t, max, deadline, type) -> {
            String prompt = msgs.get(1).content();
            if (prompt.contains("consecutive sections")) {
                return new ChatResult(UNIT_JSON, 1, 1, 1);
            }
            prompts.add(prompt);
            types.add(type);
            return new ChatResult(bundleReplies[Math.min(n[0]++, bundleReplies.length - 1)], 1, 1, 1);
        }, () -> 0L, new TermDictionary(List.of()), opt, logs::add).run("m", List.of(new Page(1, "응력")));
    }

    private static String translation(PipelineResult r) {
        return r.bundles().get(0).result().pages().get(0).translation();
    }

    @Test
    void retriesWhenKoreanIsLeft() throws Exception {
        PipelineResult r = run(MIXED, CLEAN);
        assertEquals(2, prompts.size(), "한 번 다시 요청");
        assertTrue(prompts.get(1).contains("## Correction"));
        assertTrue(prompts.get(1).contains("수직응력"), "남은 낱말을 예로 알려 줌");
        assertTrue(translation(r).startsWith("応力は2つ"), "다시 받은 번역을 씀");
        assertEquals(List.of("TRANSLATE_BUNDLE", "TRANSLATE_BUNDLE_KOREAN_RETRY"), types, "사용량 기록에 다시 요청한 것도 구분");
    }

    @Test
    void keepsFirstWhenRetryIsNotBetter() throws Exception {
        PipelineResult r = run(MIXED, MIXED);
        assertEquals(2, prompts.size());
        assertTrue(translation(r).contains("수직응력"));
        assertTrue(logs.stream().anyMatch(l -> l.contains("나아지지 않아")), logs.toString());
    }

    @Test
    void cleanTranslationIsNotRetried() throws Exception {
        run(CLEAN);
        assertEquals(1, prompts.size());
    }

    @Test
    void oneLeftoverWordAndCodeStringsAreIgnored() throws Exception {
        run(bundle("作用する方向に 따라 分けます。 System.out.println(\\\"안녕하세요 반갑습니다 여러분\\\");"));
        assertEquals(1, prompts.size(), "낱말 하나와 코드 속 문자열은 다시 요청하지 않음");
    }

    @Test
    void glossaryLinesDoNotInviteCopyingKorean() {
        String p = PromptBuilder.bundlePrompt(List.of(new Page(1, "수직응력")),
                List.of(new TermMatch(new Term("수직응력", "normal stress", ""), 1)), null, "Japanese");
        assertTrue(p.contains("- 수직응력 -> <Japanese term> (normal stress)"), p);
        assertTrue(p.contains("NEVER copy the Korean term itself"));
        String en = PromptBuilder.bundlePrompt(List.of(new Page(1, "수직응력")),
                List.of(new TermMatch(new Term("수직응력", "normal stress", ""), 1)), null, "English");
        assertTrue(en.contains("- 수직응력 -> normal stress"));
        assertFalse(en.contains("<English term>"));
    }
}
