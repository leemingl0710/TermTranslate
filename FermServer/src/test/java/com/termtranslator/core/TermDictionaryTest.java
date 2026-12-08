package com.termtranslator.core;

import com.termtranslator.core.Models.Term;
import com.termtranslator.core.Models.TermMatch;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 사전 용어 찾기: PDF 줄바꿈·띄어쓰기 차이가 있어도 같은 용어로 찾는다. */
class TermDictionaryTest {

    private static TermDictionary dict(String... kos) {
        return new TermDictionary(Arrays.stream(kos).map(k -> new Term(k, "en-" + k, "")).toList());
    }

    /** 용어 → 횟수 */
    private static Map<String, Integer> counts(List<TermMatch> matches) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (TermMatch m : matches) {
            out.put(m.term().ko(), m.count());
        }
        return out;
    }

    @Test
    void exactMatchStillWorks() {
        assertEquals(Map.of("응력", 2), counts(dict("응력").match("응력과 응력의 관계")));
    }

    @Test
    void spaceOrLineBreakInsideTerm() {
        assertEquals(Map.of("응력", 3), counts(dict("응력").match("응 력, 응\n력 그리고 응\t력")));
        assertEquals(Map.of("응력", 1), counts(dict("응력").match("응 력")), "줄바꿈 없는 공백도");
    }

    @Test
    void spacingDifferenceInMultiWordTerm() {
        assertEquals(Map.of("문자 스트림", 3),
                counts(dict("문자 스트림").match("문자스트림 / 문자 스트림 / 문자  \n 스트림")));
        assertEquals(Map.of("문자스트림", 1), counts(dict("문자스트림").match("문자 스트림")),
                "사전이 붙여 써도 띄어 쓴 본문을 찾음");
    }

    @Test
    void longestTermFirstAndMasked() {
        assertEquals(Map.of("전단응력", 2, "응력", 1),
                counts(dict("응력", "전단응력").match("전단응력, 전단 응\n력, 그리고 그냥 응력")),
                "전단 응력 안의 응력은 따로 세지 않음");
        assertEquals(Map.of("스트림", 2, "문자 스트림", 1),
                counts(dict("스트림", "문자 스트림").match("문자스트림과 스트림, 스\n트림")));
    }

    @Test
    void orderedByCountAndMissingTermsAbsent() {
        List<TermMatch> m = dict("버퍼", "스트림", "직렬화").match("버퍼 스트림 스트림 스 트림");
        assertEquals(List.of("스트림", "버퍼"), m.stream().map(t -> t.term().ko()).toList(), "많이 나온 순");
        assertEquals(3, m.get(0).count());
        assertTrue(dict("직렬화").match("직 렬 은 화").isEmpty(), "다른 글자가 끼면 같은 용어가 아님");
        assertTrue(dict("응력").match("").isEmpty());
        assertTrue(dict("응력").match(null).isEmpty());
    }

    @Test
    void regexCharactersInTermsAreLiteral() {
        assertEquals(Map.of("C++", 1), counts(dict("C++").match("C+ + 언어")));
        assertTrue(dict("a.b").match("axb").isEmpty());
    }
}
