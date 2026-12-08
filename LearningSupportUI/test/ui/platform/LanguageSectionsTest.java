package ui.platform;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ui.ApiClient.ResultSummary;
import ui.ApiClient.TermEntry;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 이력에 번역 언어 표시, 용어 사전의 언어별 섹션 (기본 English). */
class LanguageSectionsTest {

    @BeforeAll
    static void headless() {
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void historyShowsLanguage() {
        String ja = HistoryPage.describe(new ResultSummary(1, 1, "a.pdf", null, 10, true, 2, "ja"));
        assertTrue(ja.contains("Translated to 日本語"), ja);
        assertTrue(HistoryPage.describe(new ResultSummary(1, 1, "a.pdf", null, 10, true, 0, "en"))
                .contains("Translated to English"));
        assertTrue(HistoryPage.describe(new ResultSummary(1, 1, "a.pdf", null, 10, true, 0, null))
                .endsWith("· Translated"), "예전 서버라 언어를 모르면 그냥 Translated");
        assertTrue(HistoryPage.describe(new ResultSummary(1, 1, "a.pdf", null, 10, false, 0, null))
                .endsWith("Not translated"));
    }

    /** 영어는 팀 사전, 다른 언어는 그 언어 용어를 돌려주는 가짜. */
    static class FakeTerms extends TermsPageTest.FakeTerms {
        final List<String> languageCalls = new ArrayList<>();

        @Override
        public List<TermEntry> searchLanguage(String language, String query) {
            languageCalls.add(language + ":" + query);
            if (!language.equals("ja")) {
                return List.of();
            }
            return List.of(new TermEntry(0, "응력", "stress", "単位面積あたりの力", null, "応力"));
        }
    }

    @Test
    void dictionaryStartsInEnglishAndSwitchesSections() {
        FakeTerms api = new FakeTerms();
        TermsPage page = new TermsPage(api, Background.DIRECT);
        assertEquals("en", page.selectedLanguage(), "처음은 English");
        page.refresh();
        assertEquals("Korean", page.columnName(0));
        assertEquals("Status", page.columnName(3));
        assertEquals(3, page.shownRows().size());
        assertTrue(page.editingEnabled());

        page.selectLanguage("ja");                     // 고르면 바로 다시 읽는다
        assertEquals(List.of("ja:"), api.languageCalls);
        assertEquals("日本語", page.columnName(1));
        assertEquals("English", page.columnName(2));
        assertEquals("Explanation", page.columnName(3));
        assertEquals(1, page.shownRows().size());
        assertEquals("応力", page.cell(0, 1));
        assertEquals("stress", page.cell(0, 2));
        assertEquals("単位面積あたりの力", page.cell(0, 3));
        assertFalse(page.editingEnabled(), "다른 언어는 보기만");
        assertTrue(page.statusText().contains("1 term(s)"), page.statusText());

        page.selectLanguage("ru");
        assertTrue(page.statusText().startsWith("No Русский terms yet"), page.statusText());

        page.selectLanguage("en");
        assertEquals("Status", page.columnName(3));
        assertEquals(TermsPage.VERIFIED, page.cell(0, 3));
        assertTrue(page.editingEnabled());
    }
}
