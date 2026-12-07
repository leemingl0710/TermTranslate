package com.termtranslator.core;

import com.termtranslator.core.Models.Page;
import com.termtranslator.core.Models.Term;
import com.termtranslator.core.Models.TermMatch;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 번역 언어(영어·일본어·중국어·러시아어)에 따라 프롬프트가 바뀌는지 확인한다. */
class LanguagePromptTest {

    private static final List<Page> PAGES = List.of(new Page(1, "응력은 단위 면적당 힘이다."));
    private static final List<TermMatch> TERMS = List.of(new TermMatch(new Term("응력", "stress", ""), 1));

    @Test
    void englishIsDefault() {
        assertEquals(PromptBuilder.SYSTEM, PromptBuilder.system(null));
        assertEquals(PromptBuilder.SYSTEM, PromptBuilder.system("English"));
        assertTrue(PromptBuilder.SYSTEM.contains("into clear, easy English"));
        assertTrue(PromptBuilder.SYSTEM.contains("Never leave Korean text in the English translation"));
    }

    @Test
    void systemPromptUsesChosenLanguage() {
        String ja = PromptBuilder.system("Japanese");
        assertTrue(ja.contains("into clear, easy Japanese"), ja);
        assertTrue(ja.contains("Never leave Korean text in the Japanese translation"));
        assertFalse(ja.contains("English (CEFR"), "영어용 문구가 남으면 안 됨");
    }

    @Test
    void englishBundlePromptHasNoParenthesesRule() {
        String p = PromptBuilder.bundlePrompt(PAGES, TERMS, null, "English");
        assertTrue(p.contains("Translate the whole page into easy ENGLISH"));
        assertTrue(p.contains("MUST be translated with exactly the given English term"));
        assertFalse(p.contains("in parentheses"));
    }

    @Test
    void otherLanguageTranslatesWholePageAndKeepsEnglishTerms() {
        String p = PromptBuilder.bundlePrompt(PAGES, TERMS, null, "Russian");
        assertTrue(p.contains("Translate the whole page into easy RUSSIAN"), "번역문 자체가 고른 언어");
        assertTrue(p.contains("(stress)"), "용어 옆에 영어 용어를 괄호로");
        assertTrue(p.contains("Write each Korean term below as the standard Russian term"));
        assertTrue(p.contains("- 응력 -> <Russian term> (stress)"));
        assertTrue(p.contains("\"summary\": Exactly 3 short sentences in easy Russian"), "요약도 같은 언어");
    }

    @Test
    void chineseLabelKeepsQualifier() {
        String p = PromptBuilder.bundlePrompt(PAGES, TERMS, null, "Chinese (Simplified)");
        assertTrue(p.contains("easy CHINESE (SIMPLIFIED)"));
    }
}
