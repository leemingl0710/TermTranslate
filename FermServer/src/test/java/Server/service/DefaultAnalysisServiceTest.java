package Server.service;

import Server.extract.ExtractionException;
import Server.extract.Item;
import Server.translate.Translation;
import Server.translate.Translator;
import Server.usage.ApiPrices;
import Server.usage.ApiUsageLogger;
import Server.usage.UsageSession;
import com.termtranslator.core.TranslationPipeline;
import com.termtranslator.llm.LlmClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 실패했을 때 DB·파일에 아무것도 남지 않는지 확인 (DB 없이 돈다). */
class DefaultAnalysisServiceTest {

    @Test
    void extractionFailureLeavesNothing(@TempDir Path tmp) throws Exception {
        Path uploads = tmp.resolve("uploads");
        AtomicBoolean dbTouched = new AtomicBoolean(false);
        Path[] seen = new Path[1];
        DefaultAnalysisService service = new DefaultAnalysisService(
                file -> {
                    seen[0] = file;
                    throw new ExtractionException("EncryptedFileError", "암호가 걸린 PDF입니다: " + file.getFileName());
                },
                () -> {
                    dbTouched.set(true);
                    throw new AssertionError("추출이 실패하면 DB 를 열면 안 됨");
                },
                uploads);

        Path upload = Files.writeString(tmp.resolve("part"), "%PDF");
        ExtractionException e = assertThrows(ExtractionException.class,
                () -> service.analyze(1, "강의 1장.pdf", upload));

        assertEquals("강의 1장.pdf", seen[0].getFileName().toString(), "원래 이름으로 저장해 추출");
        assertTrue(e.getMessage().endsWith("강의 1장.pdf"));
        assertFalse(dbTouched.get());
        try (Stream<Path> left = Files.list(uploads)) {
            assertEquals(0, left.count(), "저장했던 파일·폴더가 지워져야 함");
        }
    }

    @Test
    void translationFailureStillSavesExtraction(@TempDir Path tmp) throws Exception {
        AtomicBoolean translated = new AtomicBoolean(false);
        DefaultAnalysisService service = new DefaultAnalysisService(
                file -> List.of(new Item("a.pdf", "pdf", 1, Item.Origin.TEXT, "응력", List.of(), null)),
                () -> {
                    throw new SQLException("DB 없음 (테스트)");
                },
                tmp.resolve("uploads"),
                (name, items) -> {
                    translated.set(true);
                    assertEquals(1, items.size(), "추출 결과를 그대로 넘긴다");
                    throw new IllegalStateException("LLM 오류 (테스트)");
                });

        Path upload = Files.writeString(tmp.resolve("part"), "%PDF");
        SQLException e = assertThrows(SQLException.class, () -> service.analyze(1, "a.pdf", upload));
        assertTrue(translated.get(), "추출 뒤에 번역을 부른다");
        assertEquals("DB 없음 (테스트)", e.getMessage(), "번역 오류는 삼키고 저장 단계까지 간다");
    }

    @Test
    void pathCharactersStayInsideUploadDir(@TempDir Path tmp) throws Exception {
        Path uploads = tmp.resolve("uploads");
        Path[] seen = new Path[1];
        DefaultAnalysisService service = new DefaultAnalysisService(
                file -> {
                    seen[0] = file;
                    throw new ExtractionException("CorruptedFileError", "x");
                },
                () -> null, uploads);

        Path upload = Files.writeString(tmp.resolve("part"), "%PDF");
        assertThrows(ExtractionException.class, () -> service.analyze(1, "../../etc/evil.pdf", upload));
        assertTrue(seen[0].toAbsolutePath().normalize().startsWith(uploads.toAbsolutePath().normalize()));
        assertEquals("upload.._.._etc_evil.pdf", seen[0].getFileName().toString());
    }

    @Test
    void usageSessionGoesToTranslatorAndStaysUnlinkedWhenSaveFails(@TempDir Path tmp) throws Exception {
        List<String> events = new ArrayList<>();
        ApiUsageLogger log = new ApiUsageLogger() {
            @Override
            public long start(Integer userId, String requestType, String requestedModel) {
                events.add("start " + userId + " " + requestType);
                return 1;
            }

            @Override
            public void finish(long logId, String status, String model, LlmClient.Usage usage, BigDecimal cost) {
                events.add("finish " + status);
            }

            @Override
            public void attachDocument(List<Long> logIds, int documentId) {
                events.add("attach " + documentId);
            }
        };
        Translator translator = new Translator() {
            @Override
            public Translation translate(String fileName, List<Item> items) {
                throw new AssertionError("사용량 기록을 받는 메서드를 불러야 함");
            }

            @Override
            public Translation translate(String fileName, List<Item> items, TranslationPipeline.CallListeners usage) {
                usage.forRequest("TRANSLATE_BUNDLE").started("m").finished("SUCCESS", "m", LlmClient.Usage.UNKNOWN);
                return Translation.empty();
            }
        };
        DefaultAnalysisService service = new DefaultAnalysisService(
                file -> List.of(new Item("a.pdf", "pdf", 1, Item.Origin.TEXT, "응력", List.of(), null)),
                () -> {
                    throw new SQLException("DB 없음 (테스트)");
                },
                tmp.resolve("uploads"), translator, userId -> new UsageSession(log, ApiPrices.NONE, userId));

        Path upload = Files.writeString(tmp.resolve("part"), "%PDF");
        assertThrows(SQLException.class, () -> service.analyze(5, "a.pdf", upload));
        assertEquals(List.of("start 5 TRANSLATE_BUNDLE", "finish SUCCESS"), events,
                "저장하지 못하면 문서 번호를 채우지 않음 (document_id NULL 로 남음)");
    }
}
