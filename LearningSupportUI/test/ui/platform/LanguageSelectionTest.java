package ui.platform;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ui.ApiClient;

import javax.swing.JCheckBox;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 번역 언어 고르기: 하나만 고를 수 있고 기본은 영어, 고른 언어가 업로드에 실리고 결과 제목에 보인다. */
class LanguageSelectionTest {

    @BeforeAll
    static void headless() {
        System.setProperty("java.awt.headless", "true");
    }

    /** 받은 언어를 기록하는 가짜. */
    private static final class RecordingUploader implements Uploader {
        final List<String> languages = new ArrayList<>();
        final List<String> categories = new ArrayList<>();

        @Override
        public ApiClient.UploadResult upload(Path file, String language, String category) {
            categories.add(category);
            return upload(file, language);
        }

        @Override
        public boolean isServerUp() {
            return true;
        }

        @Override
        public ApiClient.UploadResult upload(Path file) {
            return upload(file, null);
        }

        @Override
        public ApiClient.UploadResult upload(Path file, String language) {
            languages.add(language);
            return new ApiClient.UploadResult(1, 1, file.getFileName().toString(), 1);
        }

        @Override
        public ApiClient.AnalysisResult getResult(int resultId) {
            return new ApiClient.AnalysisResult(resultId, "a.pdf", null, List.of(), null, null, null, null, List.of());
        }
    }

    private static void onEdt(Runnable r) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            try {
                r.run();
            } catch (Throwable t) {
                error.set(t);
            }
        });
        if (error.get() instanceof AssertionError a) {
            throw a;
        }
        if (error.get() != null) {
            throw new RuntimeException(error.get());
        }
    }

    private static List<JCheckBox> languageBoxes(Container root) {
        List<JCheckBox> found = new ArrayList<>();
        for (Component c : root.getComponents()) {
            if (c instanceof JCheckBox box && box.getName() != null && box.getName().startsWith("lang-")) {
                found.add(box);
            }
            if (c instanceof Container child) {
                found.addAll(languageBoxes(child));
            }
        }
        return found;
    }

    private static long selectedCount(List<JCheckBox> boxes) {
        return boxes.stream().filter(JCheckBox::isSelected).count();
    }

    @Test
    void englishIsDefaultAndOnlyOneCanBeChosen() throws Exception {
        onEdt(() -> {
            UploadPage page = new UploadPage(p -> { }, new RecordingUploader(), r -> { });
            List<JCheckBox> boxes = languageBoxes(page);
            assertEquals(List.of("English", "日本語", "中文", "Русский"),
                    boxes.stream().map(JCheckBox::getText).toList());
            assertEquals("en", page.selectedLanguage());
            assertEquals(1, selectedCount(boxes));

            boxes.get(3).doClick();          // Русский
            assertEquals("ru", page.selectedLanguage());
            assertEquals(1, selectedCount(boxes), "다른 언어를 고르면 앞의 것은 풀림");

            boxes.get(3).doClick();          // 고른 것을 다시 눌러도 빈 상태가 되지 않음
            assertEquals("ru", page.selectedLanguage());
            assertEquals(1, selectedCount(boxes));

            page.selectLanguage("zh");
            assertEquals("zh", page.selectedLanguage());
        });
    }

    @Test
    void withLanguageSendsChosenCodeForEveryFile() {
        RecordingUploader fake = new RecordingUploader();
        new BatchUploader(fake.withLanguage("ja")).run(List.of(new File("a.pdf"), new File("b.pdf")));
        assertEquals(List.of("ja", "ja"), fake.languages);
    }

    @Test
    void withSendsLanguageAndCategoryForEveryFile() {
        RecordingUploader fake = new RecordingUploader();
        new BatchUploader(fake.with("ja", "자바")).run(List.of(new File("a.pdf"), new File("b.pdf")));
        assertEquals(List.of("ja", "ja"), fake.languages, "카테고리가 언어 자리에 들어가지 않음");
        assertEquals(List.of("자바", "자바"), fake.categories);
    }

    @Test
    void detectsTranslationLanguage() {
        assertEquals("en", ResultPage.detectLanguage("Stress is force per unit area."));
        assertEquals("en", ResultPage.detectLanguage(null));
        assertEquals("ja", ResultPage.detectLanguage("応力（stress）は単位面積あたりの力です。"));
        assertEquals("zh", ResultPage.detectLanguage("应力（stress）是单位面积上的力。弹性模量（elastic modulus）"));
        assertEquals("ru", ResultPage.detectLanguage("Напряжение (stress) — это сила на единицу площади."));
        assertEquals("en", ResultPage.detectLanguage("Stress (응력) is force per unit area. 남은 한글"),
                "한글이 남아 있어도 영어");
    }

    @Test
    void resultTitleFollowsTranslation() throws Exception {
        onEdt(() -> {
            ResultPage page = new ResultPage();
            assertEquals("English Translation", page.translationTitleText());
            page.showResult(new ApiClient.AnalysisResult(1, "a.pdf", null,
                    List.of(PagedResultTest.item(1, "응력")),
                    "[Page 1]\n応力（stress）は単位面積あたりの力です。", null, null, null, List.of()));
            assertEquals(ResultPage.translationTitle("ja"), page.translationTitleText());
        });
    }
}
