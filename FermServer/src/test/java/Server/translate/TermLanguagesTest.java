package Server.translate;

import Server.db.AnalysisResultDao.Term;
import Server.service.DefaultAnalysisService;
import com.termtranslator.core.Models.BundleOutput;
import com.termtranslator.core.Models.BundleResult;
import com.termtranslator.core.Models.PageResult;
import com.termtranslator.core.Models.PipelineResult;
import com.termtranslator.core.Models.TermEntry;
import com.termtranslator.core.Models.UnitResult;
import com.termtranslator.core.PromptBuilder;
import com.termtranslator.core.RunStats;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 언어별 용어: 이 PC 파일 저장, 팀 DB 로는 설명 없이, 결과 화면·이력의 언어 표시. */
class TermLanguagesTest {

    @TempDir
    Path tmp;

    @Test
    void storeSavesMergesAndSearches() {
        TermLanguageFile store = new TermLanguageFile(tmp.resolve("data/term-languages.json"));
        store.save("ja", List.of(new TermLanguageStore.Entry("응력", "応力", "stress", "単位面積あたりの力")));
        store.save("JA", List.of(new TermLanguageStore.Entry(" 응력 ", null, "stress", "新しい説明"),
                new TermLanguageStore.Entry("변형률", "ひずみ", "strain", null)));
        store.save("en", List.of(new TermLanguageStore.Entry("내력", "internal force", "internal force", "x")));

        assertTrue(Files.isRegularFile(store.file()), "폴더도 만들어 저장");
        TermLanguageFile reopened = new TermLanguageFile(store.file());
        List<TermLanguageStore.Entry> ja = reopened.search("ja", "");
        assertEquals(List.of("변형률", "응력"), ja.stream().map(TermLanguageStore.Entry::korean).toList(), "가나다순");
        TermLanguageStore.Entry stress = ja.get(1);
        assertEquals("応力", stress.term(), "새 값이 비면 예전 이름을 둔다");
        assertEquals("新しい説明", stress.explanation(), "새 설명으로 바뀜");
        assertEquals(1, reopened.search("ja", "ひずみ").size(), "그 언어 이름으로 검색");
        assertEquals(1, reopened.search("ja", "STRESS").size(), "영어로 검색 (대소문자 무시)");
        assertTrue(reopened.search("en", "").isEmpty(), "영어는 팀 DB 가 맡음");
        assertTrue(reopened.search("zh", "").isEmpty());
    }

    private static PipelineResult result(TermEntry newTerm, TermEntry unitTerm) {
        BundleResult bundle = new BundleResult(List.of(new PageResult(1, "応力は…", List.of("a"), "")),
                "c", "b", List.of(newTerm));
        UnitResult unit = new UnitResult("u", List.of(), List.of(unitTerm), List.of(), List.of());
        return new PipelineResult("m", "Japanese", List.of(new BundleOutput(List.of(1), List.of(), bundle, false)),
                unit, new RunStats());
    }

    @Test
    void localizeKeepsLanguageOutOfSharedDictionary() {
        Translation english = new Translation("[Page 1]\n応力は…", null, null, null, List.of(
                new Term("응력", "stress", "単位面積あたりの力です。"),
                new Term("직렬화", "serialization", "オブジェクトをバイトに変えること。")));
        Translation t = LlmTranslator.localize(english, result(
                new TermEntry("직렬화", "serialization", "オブジェクトをバイトに変えること。", "シリアライズ"),
                new TermEntry("응력", "stress", "単位面積あたりの力です。", "応力")), "ja");

        assertEquals("ja", t.language());
        assertTrue(t.nonEnglish());
        assertTrue(t.terms().stream().allMatch(x -> x.explanation() == null), "팀 DB 로 가는 용어는 설명 없음");
        assertEquals(List.of("stress", "serialization"), t.terms().stream().map(Term::english).toList());
        assertEquals(List.of(
                new TermLanguageStore.Entry("응력", "応力", "stress", "単位面積あたりの力です。"),
                new TermLanguageStore.Entry("직렬화", "シリアライズ", "serialization", "オブジェクトをバイトに変えること。")),
                t.localTerms());
    }

    @Test
    void englishTranslationHasNoLocalTerms() {
        Translation t = new Translation("x", null, null, null, List.of(new Term("응력", "stress", "force per area")));
        assertFalse(t.nonEnglish());
        assertTrue(t.localTerms().isEmpty());
        assertEquals("en", LlmTranslator.codeOf("English"));
        assertEquals("ja", LlmTranslator.codeOf("japanese"));
        assertEquals("en", LlmTranslator.codeOf("Klingon"));
    }

    @Test
    void resultTermsShownInTheirLanguage() {
        TermLanguageFile store = new TermLanguageFile(tmp.resolve("t.json"));
        store.save("ja", List.of(new TermLanguageStore.Entry("응력", "応力", "stress", "単位面積あたりの力")));
        DefaultAnalysisService service = new DefaultAnalysisService(null, null, tmp, null, null, store);
        List<Term> terms = List.of(new Term("응력", "stress", null), new Term("변형률", "strain", "strain desc"));

        List<Term> ja = service.localizeTerms(terms, "ja");
        assertEquals(new Term("응력", "応力 (stress)", "単位面積あたりの力"), ja.get(0));
        assertEquals(terms.get(1), ja.get(1), "이 PC 에 없는 용어는 그대로");
        assertEquals(terms, service.localizeTerms(terms, "en"));
    }

    @Test
    void detectsLanguageOfTranslation() {
        assertNull(LanguageDetector.detect(null));
        assertEquals("en", LanguageDetector.detect("[Page 1]\nStress is force per unit area."));
        assertEquals("ja", LanguageDetector.detect("[Page 1]\n応力 (stress) は単位面積あたりの力です。"));
        assertEquals("zh", LanguageDetector.detect("[Page 1]\n应力 (stress) 是单位面积上的力。"));
        assertEquals("ru", LanguageDetector.detect("[Page 1]\nНапряжение (stress) — это сила на единицу площади."));
    }

    @Test
    void promptAsksForTermNameOnlyForOtherLanguages() {
        List<com.termtranslator.core.Models.Page> pages = List.of(new com.termtranslator.core.Models.Page(1, "응력"));
        String ja = PromptBuilder.bundlePrompt(pages, List.of(), null, "Japanese");
        assertTrue(ja.contains("\"term\": the standard Japanese term"), ja);
        assertTrue(ja.contains(",\"term\":\"...\""));
        assertTrue(PromptBuilder.unitPrompt(List.of("s"), List.of(), "Japanese", 0).contains(",\"term\":\"...\""));
        String en = PromptBuilder.bundlePrompt(pages, List.of(), null, "English");
        assertFalse(en.contains("\"term\""));
        assertFalse(PromptBuilder.unitPrompt(List.of("s"), List.of(), "English", 0).contains("\"term\""));
    }
}
