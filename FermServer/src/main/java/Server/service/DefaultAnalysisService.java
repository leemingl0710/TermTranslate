package Server.service;

import Server.db.AnalysisResultDao;
import Server.db.DocumentDao;
import Server.db.TermDao;
import Server.extract.ExtractionException;
import Server.extract.Item;
import Server.extract.TextExtractor;
import Server.db.AnalysisResultDao.Term;
import Server.translate.LanguageDetector;
import Server.translate.TermLanguageStore;
import Server.translate.Translation;
import Server.translate.Translator;
import Server.usage.UsageSession;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.IntFunction;

/**
 * 업로드 처리 순서.
 * <ol>
 *   <li>파일을 업로드 폴더에 저장</li>
 *   <li>extractor 실행 → List&lt;Item&gt;</li>
 *   <li>번역·요약·개념·시험 문제·용어 ({@link Translator}, 실제 구현은 {@link Server.translate.LlmTranslator}).
 *       번역기가 없거나(LLM 설정 없음) 실패하면 그 칸들은 null 로 두고 계속한다</li>
 *   <li>트랜잭션 한 번에 documents + analysis_results + terms(새 용어) + analysis_terms 저장</li>
 *   <li>result_id 반환</li>
 * </ol>
 * 2, 4 에서 실패하면 DB 에는 아무것도 남지 않고(documents 도 4 의 트랜잭션 안에서 넣으므로 함께 되돌려짐),
 * 저장한 파일도 지운다. 3(번역)이 실패해도 추출 결과는 저장한다.
 *
 * <p>번역까지 끝났는데 4 에서 실패하면 추출·번역 결과를 {@link PendingAnalysisCache} 에 잠깐 보관한다.
 * 같은 사용자가 같은 파일(SHA-256)을 다시 올리면 2, 3 을 건너뛰고 보관한 결과로 4 만 다시 한다.
 */
public final class DefaultAnalysisService implements AnalysisService {

    /** DB 연결을 여는 방법 (보통 DBConnection::getConnection). */
    @FunctionalInterface
    public interface ConnectionFactory {
        Connection open() throws SQLException;
    }

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final TextExtractor extractor;
    private final ConnectionFactory db;
    private final Path uploadDir;
    private final Translator translator;
    /** 사용자 번호 → 이번 업로드의 LLM 사용량 기록 (api_logs). null 이면 기록하지 않음 */
    private final IntFunction<UsageSession> usage;
    private final PendingAnalysisCache pending;
    /** 영어가 아닌 언어의 용어 이름·설명 (이 PC 파일). null 이면 저장·표시하지 않는다. */
    private final TermLanguageStore termLanguages;

    /** 번역 없이 (3단계를 건너뛰고) 추출 결과만 저장한다. */
    public DefaultAnalysisService(TextExtractor extractor, ConnectionFactory db, Path uploadDir) {
        this(extractor, db, uploadDir, null);
    }

    /** @param translator 3단계 번역·요약. null 이면 건너뛴다. */
    public DefaultAnalysisService(TextExtractor extractor, ConnectionFactory db,
                                  Path uploadDir, Translator translator) {
        this(extractor, db, uploadDir, translator, null, new PendingAnalysisCache());
    }

    /** @param usage 사용자 번호 → LLM 사용량 기록 (null 이면 기록하지 않음) */
    public DefaultAnalysisService(TextExtractor extractor, ConnectionFactory db,
                                  Path uploadDir, Translator translator, IntFunction<UsageSession> usage) {
        this(extractor, db, uploadDir, translator, usage, new PendingAnalysisCache());
    }

    /** @param termLanguages 일본어·중국어·러시아어 용어를 저장할 곳 (null 이면 쓰지 않음) */
    public DefaultAnalysisService(TextExtractor extractor, ConnectionFactory db, Path uploadDir,
                                  Translator translator, IntFunction<UsageSession> usage,
                                  TermLanguageStore termLanguages) {
        this(extractor, db, uploadDir, translator, usage, new PendingAnalysisCache(), termLanguages);
    }

    /** @param pending 저장에 실패한 번역 결과를 보관할 곳 (테스트에서 시계를 바꿔 끼울 때) */
    public DefaultAnalysisService(TextExtractor extractor, ConnectionFactory db,
                                  Path uploadDir, Translator translator, PendingAnalysisCache pending) {
        this(extractor, db, uploadDir, translator, null, pending);
    }

    public DefaultAnalysisService(TextExtractor extractor, ConnectionFactory db, Path uploadDir,
                                  Translator translator, IntFunction<UsageSession> usage,
                                  PendingAnalysisCache pending) {
        this(extractor, db, uploadDir, translator, usage, pending, null);
    }

    public DefaultAnalysisService(TextExtractor extractor, ConnectionFactory db, Path uploadDir,
                                  Translator translator, IntFunction<UsageSession> usage,
                                  PendingAnalysisCache pending, TermLanguageStore termLanguages) {
        this.usage = usage;
        this.extractor = extractor;
        this.db = db;
        this.uploadDir = uploadDir.toAbsolutePath().normalize();
        this.translator = translator;
        this.pending = pending;
        this.termLanguages = termLanguages;
    }

    @Override
    public UploadResult analyze(int userId, String originalName, Path uploaded) throws ExtractionException, SQLException {
        return analyze(userId, originalName, uploaded, null, null);
    }

    @Override
    public UploadResult analyze(int userId, String originalName, Path uploaded, String language)
            throws ExtractionException, SQLException {
        return analyze(userId, originalName, uploaded, language, null);
    }

    /**
     * @param language 번역·요약 언어 (en, ja, zh, ru). null 이면 서버 기본 언어
     * @param category documents.category. null·빈 문자열이면 'Uncategorized'
     */
    @Override
    public UploadResult analyze(int userId, String originalName, Path uploaded, String language, String category)
            throws ExtractionException, SQLException {
        // 1. 저장: uploads/<무작위 폴더>/<원래 이름> (같은 이름끼리 겹치지 않고, 추출 결과에도 원래 이름이 남음)
        //    파일 이름에 경로 문자(/ \ : 등)가 섞여 있어도 업로드 폴더 밖으로 나가지 않게 정리
        String safeName = originalName.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (safeName.isBlank() || safeName.startsWith(".")) {
            safeName = "upload" + safeName;   // "..", ".hidden" 같은 이름 방지
        }
        Path folder = uploadDir.resolve(UUID.randomUUID().toString());
        Path saved = folder.resolve(safeName);
        try {
            Files.createDirectories(folder);
            Files.move(uploaded, saved, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("업로드 파일을 저장하지 못했습니다", e);
        }

        boolean stored = false;
        // 저장 실패 후 다시 올린 같은 파일을 알아보는 열쇠 (못 읽으면 null).
        // 같은 파일이라도 다른 언어로 다시 올리면 보관한 번역을 쓰지 않도록 언어도 붙인다.
        String fileHash = sha256(saved);
        if (fileHash != null && language != null && !language.isBlank()) {
            fileHash = fileHash + ":" + language.strip().toLowerCase(java.util.Locale.ROOT);
        }
        try {
            List<Item> items;
            Translation translation;
            UsageSession session;
            Optional<PendingAnalysisCache.Entry> kept = fileHash == null
                    ? Optional.empty() : pending.find(userId, fileHash);
            if (kept.isPresent()) {
                // 지난번에 번역까지 끝나고 저장만 실패한 파일: 추출·번역(LLM)을 다시 하지 않는다
                System.out.println("[분석 " + originalName + "] 저장에 실패했던 번역 결과로 저장을 다시 시도합니다");
                items = kept.get().items();
                translation = kept.get().translation();
                // 지난번 LLM 호출 기록(api_logs)도 이번에 저장되는 문서에 잇는다
                session = kept.get().session();
            } else {
                // 2. 추출
                items = extractor.extract(saved);

                // 3. 번역·요약·개념·시험 문제·용어. DB 를 열기 전에 끝낸다 (LLM 을 기다리는 동안 연결을 잡고 있지 않도록).
                session = usage == null ? null : usage.apply(userId);
                translation = translate(originalName, items, language, session);
            }

            // 4. 한 트랜잭션으로 저장
            try (Connection conn = db.open()) {
                conn.setAutoCommit(false);
                try {
                    UploadResult result = insert(conn, userId, originalName, saved.toString(), category, items, translation);
                    conn.commit();
                    stored = true;
                    if (session != null) {
                        session.attachDocument(result.documentId());   // 실패해도 콘솔에만 찍힌다
                    }
                    if (fileHash != null) {
                        pending.remove(userId, fileHash);
                    }
                    saveLocalTerms(originalName, translation);
                    // 5. 결과
                    return result;
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
            } catch (SQLException | RuntimeException e) {
                // 4 에서 실패: 번역 결과가 있으면 보관해 두고, 다시 올리면 LLM 없이 저장만 다시 한다.
                // 오류는 그대로 던진다 (500 SERVER_ERROR → 클라이언트의 Retry Failed 대상)
                if (fileHash != null && hasContent(translation)) {
                    pending.put(userId, fileHash, new PendingAnalysisCache.Entry(items, translation, session));
                }
                throw e;
            }
        } finally {
            if (!stored) {
                deleteQuietly(saved);
                deleteQuietly(folder);
            }
        }
    }

    /** 파일 없이 이미 번역·요약까지 끝난 자료(실시간 강의)를 저장한다. 이력에는 올린 문서와 똑같이 나온다. */
    public UploadResult saveLecture(int userId, String title, List<Item> items, Translation translation)
            throws SQLException {
        try (Connection conn = db.open()) {
            conn.setAutoCommit(false);
            try {
                UploadResult result = insert(conn, userId, title, null, null, items, translation);
                conn.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }
    }

    /** documents + analysis_results + 용어를 넣는다. commit 은 부른 쪽에서 한다. */
    private static UploadResult insert(Connection conn, int userId, String name, String filePath, String category,
                                       List<Item> items, Translation translation) throws SQLException {
        int documentId = DocumentDao.insert(conn, userId, name, filePath, category);
        int resultId = AnalysisResultDao.insert(conn, documentId, toJson(items),
                translation.translatedText(), translation.explanation(),
                translation.summary(), translation.examQuestions());
        AnalysisResultDao.linkTerms(conn, resultId, saveTerms(conn, translation.terms()));
        return new UploadResult(resultId, documentId, name, items.size());
    }

    @Override
    public Optional<ResultDetail> getResult(int userId, int resultId) throws SQLException {
        try (Connection conn = db.open()) {
            return AnalysisResultDao.findById(conn, resultId, userId).map(row -> {
                String language = LanguageDetector.detect(row.translatedText());
                return new ResultDetail(
                        row.resultId(), row.documentId(), row.fileName(),
                        row.analyzedAt() == null ? null : row.analyzedAt().toString(),
                        fromJson(row.sourceTextJson()),
                        row.translatedText(), row.explanation(), row.summary(), row.examQuestions(),
                        localizeTerms(row.terms(), language), language);
            });
        }
    }

    /** 영어가 아닌 번역이면 저장 실패가 업로드를 실패시키지 않도록 따로 처리한다. */
    private void saveLocalTerms(String fileName, Translation translation) {
        if (termLanguages == null || !translation.nonEnglish() || translation.localTerms().isEmpty()) {
            return;
        }
        try {
            termLanguages.save(translation.language(), translation.localTerms());
            System.out.println("[번역 " + fileName + "] " + translation.language() + " 용어 "
                    + translation.localTerms().size() + "개 저장: " + termLanguages.describe());
        } catch (RuntimeException e) {
            System.out.println("[번역 " + fileName + "] 언어별 용어를 저장하지 못했습니다: " + e.getMessage());
        }
    }

    /**
     * 결과 화면 Key Terms: 영어가 아닌 번역이면 이 PC 파일의 그 언어 이름·설명으로 바꾼다.
     * 영어 칸에는 "応力 (stress)" 처럼 그 언어 이름과 영어를 함께 넣는다 (화면은 "응력 — 応力 (stress): 설명").
     */
    public List<Term> localizeTerms(List<Term> terms, String language) {
        if (termLanguages == null || terms == null || language == null || language.equals("en")) {
            return terms;
        }
        Map<String, TermLanguageStore.Entry> section;
        try {
            section = termLanguages.section(language);
        } catch (RuntimeException e) {
            return terms;
        }
        List<Term> out = new ArrayList<>();
        for (Term t : terms) {
            TermLanguageStore.Entry local = t.korean() == null ? null : section.get(t.korean().strip());
            if (local == null) {
                out.add(t);
                continue;
            }
            String name = local.term() == null ? t.english()
                    : t.english() == null || t.english().isBlank() ? local.term() : local.term() + " (" + t.english() + ")";
            out.add(new Term(t.korean(), name, local.explanation() != null ? local.explanation() : t.explanation()));
        }
        return out;
    }

    /** 이력 화면에 한 번에 보여 줄 최대 개수. */
    static final int MAX_HISTORY = 200;

    @Override
    public List<ResultSummary> listResults(int userId, String fileQuery) throws SQLException {
        try (Connection conn = db.open()) {
            return AnalysisResultDao.listByUser(conn, userId, fileQuery, MAX_HISTORY).stream()
                    .map(s -> new ResultSummary(s.resultId(), s.documentId(), s.fileName(),
                            s.analyzedAt() == null ? null : s.analyzedAt().toString(),
                            s.itemCount(), s.translated(), s.termCount(),
                            LanguageDetector.detect(s.translatedHead()), s.category()))
                    .toList();
        }
    }

    @Override
    public boolean deleteResult(int userId, int resultId) throws SQLException {
        AnalysisResultDao.DocumentRef doc;
        try (Connection conn = db.open()) {
            conn.setAutoCommit(false);
            try {
                Optional<AnalysisResultDao.DocumentRef> found = AnalysisResultDao.findDocument(conn, resultId, userId);
                if (found.isEmpty()) {
                    conn.rollback();
                    return false;
                }
                doc = found.get();
                // 문서를 지우면 분석 결과·용어 연결도 함께 지워진다 (ON DELETE CASCADE)
                DocumentDao.delete(conn, doc.documentId());
                conn.commit();
            } catch (SQLException | RuntimeException e) {
                conn.rollback();
                throw e;
            }
        }
        deleteUploadedFile(doc.filePath());
        return true;
    }

    /**
     * DB 에서 지운 뒤 업로드 폴더의 파일과 그 무작위 폴더를 지운다.
     * 업로드 폴더 밖을 가리키는 경로는 건드리지 않는다. 지우지 못해도 DB 삭제는 그대로 둔다.
     */
    private void deleteUploadedFile(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            return;
        }
        Path file = Path.of(filePath).toAbsolutePath().normalize();
        Path folder = file.getParent();
        if (folder == null || !folder.startsWith(uploadDir) || folder.equals(uploadDir)) {
            return;
        }
        deleteQuietly(file);
        deleteQuietly(folder);   // 비어 있을 때만 지워진다
    }

    /** 번역으로 만든 것이 하나라도 있는가 (없으면 보관할 필요 없음: 다시 해도 LLM 비용이 들지 않음) */
    private static boolean hasContent(Translation t) {
        return t.translatedText() != null || t.explanation() != null || t.summary() != null
                || t.examQuestions() != null || !t.terms().isEmpty();
    }

    /** 파일 내용의 SHA-256 (16진수). 읽지 못하면 null (보관 기능만 건너뛴다). */
    private static String sha256(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                digest.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException e) {
            return null;
        }
    }

    /** 3단계. 번역기가 없거나 실패하면 빈 결과 (번역 오류로 업로드 전체가 실패하지 않게 한다). */
    private Translation translate(String fileName, List<Item> items, String language, UsageSession session) {
        if (translator == null || items.isEmpty()) {
            return Translation.empty();
        }
        try {
            Translation t = translator.translate(fileName, items, language, session);
            return t == null ? Translation.empty() : t;
        } catch (RuntimeException e) {
            System.out.println("[번역 " + fileName + "] 실패, 추출 결과만 저장합니다: " + e);
            return Translation.empty();
        }
    }

    /**
     * 용어를 사전(terms)에 넣고 term_id 를 받는다. 실패해도 업로드는 계속한다:
     * 저장점(savepoint)까지 되돌리고 용어 없이 저장한다.
     */
    private static List<Integer> saveTerms(Connection conn, List<AnalysisResultDao.Term> terms) {
        if (terms.isEmpty()) {
            return List.of();
        }
        Savepoint savepoint = null;
        try {
            savepoint = conn.setSavepoint();
            List<Integer> ids = TermDao.ensureIds(conn, terms);
            conn.releaseSavepoint(savepoint);
            return ids;
        } catch (SQLException e) {
            try {
                if (savepoint != null) {
                    conn.rollback(savepoint);
                }
            } catch (SQLException ignored) {
                // 되돌리지 못하면 이어지는 저장에서 오류가 나고 전체가 되돌려진다
            }
            System.out.println("[번역] 용어를 사전에 저장하지 못해 용어 없이 저장합니다: " + e.getMessage());
            return List.of();
        }
    }

    private static String toJson(List<Item> items) {
        try {
            return JSON.writeValueAsString(items);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Item> fromJson(String json) {
        if (json == null) {
            return List.of();
        }
        try {
            return JSON.readValue(json, new TypeReference<List<Item>>() { });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("저장된 source_text 를 읽을 수 없습니다", e);
        }
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // 지우지 못해도 다음 동작에는 영향 없음
        }
    }
}
