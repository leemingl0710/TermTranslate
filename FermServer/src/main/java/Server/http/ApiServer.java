package Server.http;

import Server.DBConnection;
import Server.auth.AuthException;
import Server.auth.AuthService;
import Server.auth.DefaultAuthService;
import Server.auth.Role;
import Server.auth.Session;
import Server.auth.TokenStore;
import Server.auth.User;
import Server.db.TermDao;
import Server.extract.ExtractionException;
import Server.extract.ExtractorClient;
import Server.extract.JavaExtractor;
import Server.extract.TextExtractor;
import Server.live.LiveException;
import Server.live.LiveService;
import Server.live.SherpaRecognizer;
import Server.service.AnalysisService;
import Server.service.DefaultAnalysisService;
import Server.service.DefaultTermService;
import Server.service.ResultDetail;
import Server.service.TermEntry;
import Server.service.TermException;
import Server.service.TermService;
import Server.service.UploadResult;
import Server.translate.LlmLiveTranslator;
import Server.translate.LlmTranslator;
import Server.translate.TermLanguageFile;
import Server.translate.TermLanguageStore;
import Server.usage.ApiPrices;
import Server.usage.ApiUsageLogger;
import Server.usage.DbApiUsageLogger;
import Server.usage.UsageSession;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import Server.service.MemoService;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.cdimascio.dotenv.Dotenv;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * HTTP 서버 (자바 기본 HttpServer). 같은 PC 의 Swing 앱만 접속하도록 localhost 에서만 연다.
 *
 * <pre>
 * GET  /health                       서버 확인          → 200 {"status":"ok"}
 * POST /auth/signup                  회원가입 (본문 {"username":..,"password":..}) → 201 {"token":..,"username":..,"role":"USER"}
 * POST /auth/login                   로그인 (본문 같음) → 200 {"token":..,"username":..,"role":"USER" 또는 "ADMIN"}
 * POST /auth/logout                  로그아웃 (토큰을 지움) → 200 {"logged_out":true}
 * POST /documents?filename=a.pdf     업로드·분석 (pdf, pptx, ppt, png, jpg) (본문=파일) → 201 {"result_id":..,"document_id":..,"file_name":..,"item_count":..}
 * GET  /results/{id}                 결과 조회          → 200 {...}
 * GET  /results?q=강의               이력 목록 (최근 것부터, q: 파일 이름 검색) → 200 [{"result_id":..,"file_name":..,..}]
 * DELETE /results/{id}               이력 삭제 (문서·업로드 파일 포함) → 200 {"deleted":true}
 * GET  /terms?q=응력&unverified=true 용어 사전 검색 (q: 한국어·영어, 생략하면 전체 / unverified=true: 확인 전만)
 *                                    → 200 [{"term_id":..,"korean":..,"english":..,"explanation":..,"verified":..}]
 * POST /terms                        [관리자] 용어 추가 (본문 {"korean":..,"english":..,"explanation":..}) → 201 {...}
 * PUT  /terms/{id}                   [관리자] 용어 수정 (본문 같음) → 200 {...}
 * POST /terms/{id}/approve           [관리자] 자동으로 들어간 용어 승인 → 200 {...,"verified":true}
 * DELETE /terms/{id}                 [관리자] 용어 삭제 → 200 {"deleted":true}
 * 실패: {"error": "종류", "message": "사용자에게 보여 줄 문장"}
 * </pre>
 *
 * <p>/health 와 /auth/* 말고는 모두 로그인이 필요하다. 요청 머리에 {@code Authorization: Bearer 토큰} 을 붙이고,
 * 없거나 만료되면 401 LOGIN_REQUIRED. 업로드·이력·결과는 로그인한 사용자의 것만 다룬다 (용어 사전은 모두 함께 씀).
 * [관리자] 요청은 users.role 이 ADMIN 인 사용자만 할 수 있고, 아니면 403 FORBIDDEN.
 * 권한은 요청마다 DB 에서 다시 읽는다 (운영자가 바꾸면 다시 로그인하지 않아도 바로 적용).
 *
 * 실행: 이클립스에서 이 클래스를 Java Application 으로 실행, 또는 터미널에서 ./mvnw -q compile exec:java
 *
 * <p>설정 (.env, 모두 생략 가능): SERVER_PORT(8080), UPLOAD_DIR(uploads), MAX_UPLOAD_MB(50),
 * AUTH_TOKEN_HOURS(12, 로그인 유지 시간), EXTRACTOR_ENGINE(python | java, JavaExtractor 참고)
 * + extractor 설정 (ExtractorClient 참고) + 번역 설정 (LlmTranslator 참고,
 * LLM_BASE_URL 이 비어 있으면 번역하지 않는다)
 */
public final class ApiServer {

    static final ObjectMapper JSON = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);

    /** 사용자가 올린 파일이 문제인 경우 (400). 나머지 추출 오류는 서버 문제 (500). */
    private static final Set<String> CLIENT_ERRORS = Set.of(
            "InputNotFoundError", "UnsupportedFormatError", "CorruptedFileError",
            "EncryptedFileError", "ConversionError");

    /** POST/PUT /terms 본문의 최대 크기. 용어 하나라 작다. */
    private static final int MAX_JSON_BYTES = 64 * 1024;

    private final AnalysisService service;
    private final TermService terms;
    private final MemoService memos;
    private final AuthService auth;
    private final LiveService live;
    private final long maxUploadBytes;
    private final Path tempDir;

private ApiServer(AnalysisService service, TermService terms, MemoService memos, AuthService auth, LiveService live,
                      long maxUploadBytes, Path tempDir) {
        this.live = live;
        this.service = service;
        this.terms = terms;
        this.memos = memos;
        this.auth = auth;
        this.maxUploadBytes = maxUploadBytes;
        this.tempDir = tempDir;
    }

    public static void main(String[] args) throws IOException {
        Dotenv env = Dotenv.configure().ignoreIfMissing().load();
        int port = Integer.parseInt(env.get("SERVER_PORT", "8080"));
        Path uploadDir = Path.of(env.get("UPLOAD_DIR", "uploads"));
        long maxMb = Long.parseLong(env.get("MAX_UPLOAD_MB", "50"));
        long tokenHours = Long.parseLong(env.get("AUTH_TOKEN_HOURS", "12"));

        // 글자 추출: 기본은 파이썬 extractor. EXTRACTOR_ENGINE=java 면 자바 추출기 (pdftotext + Windows OCR)
        boolean javaEngine = "java".equalsIgnoreCase(env.get("EXTRACTOR_ENGINE", "python").strip());
        TextExtractor extractor = javaEngine ? new JavaExtractor() : ExtractorClient.fromEnv();
        String extractorInfo = javaEngine
                ? "자바 추출기 (pdftotext + Windows OCR, EXTRACTOR_ENGINE=java)"
                : "파이썬 extractor (uv: " + ((ExtractorClient) extractor).uvPath() + ")";
        // 번역·요약 (Server.translate.LlmTranslator). LLM_BASE_URL 이 없으면 null → 번역 없이 추출 결과만 저장.
        // 용어 사전은 DB 의 terms 테이블을 분석할 때마다 새로 읽는다.
        LlmTranslator translator = LlmTranslator.fromEnv(() -> {
            try (Connection conn = DBConnection.getConnection()) {
                return TermDao.loadAll(conn);
            }
        });
        // LLM 사용량 기록 (api_logs, db/migrations/004_api_logs.sql). 단가는 .env 의 LLM_PRICE_*_PER_M
        ApiPrices prices = ApiPrices.from(com.termtranslator.Config::get);
        ApiUsageLogger usageLog = new DbApiUsageLogger(DBConnection::getConnection);
        // 일본어·중국어·러시아어 용어 이름·설명은 DB 구조를 바꾸지 않도록 이 PC 파일에 저장한다
        TermLanguageStore termLanguages = new TermLanguageFile(
                Path.of(env.get("TERM_LANGUAGES_FILE", "local-data/term-languages.json")));
        DefaultAnalysisService service = new DefaultAnalysisService(
                extractor, DBConnection::getConnection, uploadDir, translator,
                userId -> new UsageSession(usageLog, prices, userId), termLanguages);
        TermService terms = new DefaultTermService(DBConnection::getConnection, termLanguages);
        AuthService auth = new DefaultAuthService(DBConnection::getConnection,
                new TokenStore(Duration.ofHours(tokenHours)));
MemoService memos = new MemoService(DBConnection::getConnection);

// 실시간 강의 기능
LiveService live = translator == null ? null : new LiveService(
        new SherpaRecognizer(Path.of(env.get("SPEECH_MODEL_DIR", "models/speech"))),
        userId -> new LlmLiveTranslator(translator, new UsageSession(usageLog, prices, userId)),
        service::saveLecture);

HttpServer server = start(port, service, terms, memos, auth, live,
        maxMb * 1024 * 1024, uploadDir.resolve("tmp"));

        System.out.println("서버 시작: http://localhost:" + server.getAddress().getPort());
        System.out.println("  업로드 폴더: " + uploadDir.toAbsolutePath().normalize());
        System.out.println("  로그인: 필요 (토큰 " + tokenHours + "시간 유지, 서버를 다시 켜면 다시 로그인), 업로드 최대 "
                + maxMb + "MB");
        System.out.println("  글자 추출: " + extractorInfo);
        System.out.println("  언어별 용어 (일본어·중국어·러시아어): " + termLanguages.describe());
        System.out.println("  번역: " + (translator == null
                ? "꺼짐 (.env 의 LLM_BASE_URL 이 비어 있음 → 추출 결과만 저장)" : translator.describe()));
        if (translator != null) {
            System.out.println("  LLM 사용량 기록: api_logs (예상 비용 " + prices + ")");
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(1)));
    }

    /** 용어 사전 없이 시작한다 (/terms 는 503). port 가 0 이면 빈 포트를 고른다 (테스트용). */
    public static HttpServer start(int port, AnalysisService service, AuthService auth,
                                   long maxUploadBytes, Path tempDir) throws IOException {
        return start(port, service, null, auth, maxUploadBytes, tempDir);
    }

    /** 서버를 시작한다. port 가 0 이면 빈 포트를 고른다 (테스트용). terms 가 null 이면 /terms 는 503. */
    public static HttpServer start(int port, AnalysisService service, TermService terms, AuthService auth,
                                   long maxUploadBytes, Path tempDir) throws IOException {        return start(port, service, terms, null, auth, null,
                maxUploadBytes, tempDir);
    }

    public static HttpServer start(int port, AnalysisService service,
            TermService terms, MemoService memos, AuthService auth,
            long maxUploadBytes, Path tempDir) throws IOException {
        return start(port, service, terms, memos, auth, null,
                maxUploadBytes, tempDir);
    }

    public static HttpServer start(int port, AnalysisService service,
            TermService terms, AuthService auth, LiveService live,
            long maxUploadBytes, Path tempDir) throws IOException {
        return start(port, service, terms, null, auth, live,
                maxUploadBytes, tempDir);
    }

    public static HttpServer start(int port, AnalysisService service,
            TermService terms, MemoService memos, AuthService auth,
            LiveService live, long maxUploadBytes, Path tempDir)
            throws IOException {
        Files.createDirectories(tempDir);
        ApiServer api = new ApiServer(service, terms, memos, auth,
                live, maxUploadBytes, tempDir);
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", port), 0);
        server.createContext("/health", ex -> api.handle(ex, "GET", api::health));
        server.createContext("/auth/signup", ex -> api.handle(ex, "POST", api::signup));
        server.createContext("/auth/login", ex -> api.handle(ex, "POST", api::login));
        server.createContext("/auth/logout", ex -> api.handle(ex, "POST", api::logout));
        // 아래는 모두 로그인 필요 (api.authed: 토큰을 확인해 사용자를 넘긴다)
        server.createContext("/documents", ex -> api.handle(ex, "POST", api.authed(api::upload)));
        // "/results" 는 목록, "/results/{id}" 는 한 건 (자바 HttpServer 는 가장 긴 경로가 맞는 쪽으로 보낸다)
        server.createContext("/results", ex -> api.handle(ex, Map.of("GET", api.authed(api::listResults))));
        Map<String, Handler> resultHandlers = Map.of(
                "GET", api.authed(api::result), "DELETE", api.authed(api::deleteResult));
        Map<String, Handler> memoHandlers = Map.of(
                "GET", api.authed(api::getMemo), "PUT", api.authed(api::saveMemo),
                "DELETE", api.authed(api::deleteMemo));
        server.createContext("/results/", ex -> api.handle(ex,
                ex.getRequestURI().getPath().endsWith("/memo") ? memoHandlers : resultHandlers));
        server.createContext("/terms", ex -> api.handle(ex, Map.of(
                "GET", api.authed(api::searchTerms), "POST", api.adminOnly(api::addTerm))));
        // 용어 추가·수정·삭제·승인은 관리자만 (api.adminOnly). 검색은 로그인한 누구나
        server.createContext("/terms/", ex -> api.handle(ex, Map.of(
                "PUT", api.adminOnly(api::updateTerm), "DELETE", api.adminOnly(api::deleteTerm),
                "POST", api.adminOnly(api::approveTerm))));
        server.createContext("/live", ex -> api.handle(ex, "POST", api.authed(api::startLive)));
        server.createContext("/live/", ex -> api.handle(ex, "POST", api.authed(api::continueLive)));
        // 추출이 오래 걸릴 수 있어 요청을 여러 스레드에서 나눠 처리한다.
        ExecutorService pool = Executors.newFixedThreadPool(4);
        server.setExecutor(pool);
        server.start();
        return server;
    }

    // ---------------- 요청 처리 ----------------

    @FunctionalInterface
    private interface Handler {
        Response handle(HttpExchange ex) throws Exception;
    }

    /** 로그인한 사용자가 필요한 요청 */
    @FunctionalInterface
    private interface UserHandler {
        Response handle(HttpExchange ex, User user) throws Exception;
    }

    private record Response(int status, Object body) {
    }

    /** HTTP 오류 응답으로 바로 끝낼 때 던진다. */
    private static final class HttpError extends Exception {
        final int status;
        final String error;

        HttpError(int status, String error, String message) {
            super(message);
            this.status = status;
            this.error = error;
        }
    }

    private void handle(HttpExchange ex, String method, Handler handler) throws IOException {
        handle(ex, Map.of(method, handler));
    }

    /** 요청 방식(GET, POST …)에 맞는 handler 를 부른다. 없는 방식이면 405. */
    private void handle(HttpExchange ex, Map<String, Handler> handlers) throws IOException {
        long started = System.currentTimeMillis();
        Response res;
        try {
            Handler handler = handlers.get(ex.getRequestMethod().toUpperCase(Locale.ROOT));
            if (handler == null) {
                throw new HttpError(405, "METHOD_NOT_ALLOWED",
                        String.join(", ", new java.util.TreeSet<>(handlers.keySet())) + " 요청만 받습니다.");
            }
            res = handler.handle(ex);
        } catch (HttpError e) {
            res = error(e.status, e.error, e.getMessage());
        } catch (AuthException e) {
            int status = switch (e.getType()) {
                case AuthException.INVALID_LOGIN -> 401;
                case AuthException.DUPLICATE_USER -> 409;
                default -> 400;
            };
            res = error(status, e.getType(), e.getMessage());
        } catch (TermException e) {
            int status = TermException.DUPLICATE_TERM.equals(e.getErrorType()) ? 409 : 400;
            res = error(status, e.getErrorType(), e.getMessage());
        } catch (LiveException e) {
            res = error(e.getStatus(), e.getErrorType(), e.getMessage());
        } catch (ExtractionException e) {
            int status = CLIENT_ERRORS.contains(e.getErrorType()) ? 400 : 500;
            res = error(status, e.getErrorType(), e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            res = error(500, "SERVER_ERROR", "서버 오류가 발생했습니다: " + e.getMessage());
        }
        send(ex, res);
        if (res.status() == 200 && ex.getRequestURI().getPath().endsWith(AUDIO_SUFFIX)) {
            return;   // 녹음 중에는 1초에 몇 번씩 온다
        }
        System.out.printf("%s %s → %d (%dms)%n", ex.getRequestMethod(), ex.getRequestURI(),
                res.status(), System.currentTimeMillis() - started);
    }

    private Response health(HttpExchange ex) {
        return new Response(200, Map.of("status", "ok"));
    }

    // ---------------- 로그인 ----------------

    /** POST /auth/signup, /auth/login 본문 */
    record Credentials(String username, String password) {
    }

    /** 로그인 응답: 이후 요청에 붙일 토큰과 권한 (USER / ADMIN, 클라이언트가 화면을 맞추는 데 씀) */
    record LoginResponse(String token, String username, String role) {
        static LoginResponse of(Session s) {
            Role role = s.role() == null ? Role.USER : s.role();
            return new LoginResponse(s.token(), s.user().username(), role.name());
        }
    }

    static final String LOGIN_REQUIRED = "LOGIN_REQUIRED";
    static final String FORBIDDEN = "FORBIDDEN";
    static final String ADMIN_ONLY_MESSAGE = "용어 사전 추가·수정·삭제·승인은 관리자만 할 수 있습니다.";

    private AuthService auth() throws HttpError {
        if (auth == null) {
            throw new HttpError(503, "NOT_AVAILABLE", "로그인 기능이 꺼져 있습니다.");
        }
        return auth;
    }

    private Response signup(HttpExchange ex) throws Exception {
        requireExactPath(ex, "/auth/signup");
        Credentials c = readJson(ex, Credentials.class, "가입 정보가 비어 있습니다.");
        return new Response(201, LoginResponse.of(auth().signup(c.username(), c.password())));
    }

    private Response login(HttpExchange ex) throws Exception {
        requireExactPath(ex, "/auth/login");
        Credentials c = readJson(ex, Credentials.class, "로그인 정보가 비어 있습니다.");
        return new Response(200, LoginResponse.of(auth().login(c.username(), c.password())));
    }

    private Response logout(HttpExchange ex) throws Exception {
        requireExactPath(ex, "/auth/logout");
        bearerToken(ex).ifPresent(auth::logout);
        return new Response(200, Map.of("logged_out", true));
    }

    /** 토큰을 확인해 사용자를 넘겨주는 handler 로 감싼다. 토큰이 없거나 만료되면 401. */
    private Handler authed(UserHandler handler) {
        return ex -> {
            User user = bearerToken(ex).flatMap(auth()::userFor).orElseThrow(() ->
                    new HttpError(401, LOGIN_REQUIRED, "로그인이 필요합니다. 다시 로그인하세요."));
            return handler.handle(ex, user);
        };
    }

    /**
     * 관리자만 하는 요청. 로그인을 확인한 뒤 DB 에서 지금 권한을 읽어 ADMIN 이 아니면 403.
     * 토큰에 권한을 기억하지 않으므로 운영자가 권한을 바꾸면 다음 요청부터 바로 적용된다.
     */
    private Handler adminOnly(UserHandler handler) {
        return authed((ex, user) -> {
            if (auth().roleOf(user) != Role.ADMIN) {
                throw new HttpError(403, FORBIDDEN, ADMIN_ONLY_MESSAGE);
            }
            return handler.handle(ex, user);
        });
    }

    /** "Authorization: Bearer 토큰" 의 토큰 */
    private static Optional<String> bearerToken(HttpExchange ex) {
        String header = ex.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return Optional.empty();
        }
        String token = header.substring(7).strip();
        return token.isEmpty() ? Optional.empty() : Optional.of(token);
    }

    // ---------------- 업로드·결과 ----------------

    private Response upload(HttpExchange ex, User user) throws Exception {
        String fileName = queryParam(ex, "filename")
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .orElseThrow(() -> new HttpError(400, "BAD_REQUEST", "filename 값이 필요합니다."));
        // 카테고리 (선택): 없으면 'Uncategorized'. documents.category 가 VARCHAR(100)
        String category = queryParam(ex, "category")
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .orElse("Uncategorized");

        if (category.codePointCount(0, category.length()) > 100) {
            throw new HttpError(400, "BAD_REQUEST",
                    "카테고리 이름은 100자 이하여야 합니다.");
        }
        if (!isSupported(fileName)) {
            throw new HttpError(400, "UnsupportedFormatError", "PDF·PPT·이미지(PNG, JPG) 파일만 지원합니다: " + fileName);
        }
        // 번역 언어 (선택): en, ja, zh, ru. 없으면 서버 기본 언어 (.env 의 TRANSLATE_LANGUAGE, 기본 English)
        String language = queryParam(ex, "lang").map(String::strip).filter(s -> !s.isEmpty()).orElse(null);
        if (!LlmTranslator.isSupportedLanguage(language)) {
            throw new HttpError(400, "BAD_REQUEST", "지원하지 않는 번역 언어입니다: " + language + " (en, ja, zh, ru 중 하나)");
        }
        String declared = ex.getRequestHeaders().getFirst("Content-Length");
        if (declared != null && Long.parseLong(declared) > maxUploadBytes) {
            throw tooLarge();
        }

        Path temp = Files.createTempFile(tempDir, "upload-", ".part");
        try {
            long size = copyLimited(ex.getRequestBody(), temp);
            if (size == 0) {
                throw new HttpError(400, "BAD_REQUEST", "파일 내용이 비어 있습니다.");
            }
            UploadResult result = service.analyze(user.userId(), fileName, temp, language, category);
            return new Response(201, result);
        } finally {
            Files.deleteIfExists(temp);   // 서비스가 옮겼으면 이미 없음
        }
    }

    private Response result(HttpExchange ex, User user) throws Exception {
        int id = idFromPath(ex, "/results/", "결과");
        // 다른 사용자의 결과도 "없음" 으로 답한다 (있는지조차 알 수 없게)
        Optional<ResultDetail> detail = service.getResult(user.userId(), id);
        if (detail.isEmpty()) {
            throw new HttpError(404, "NOT_FOUND", "결과가 없습니다: " + id);
        }
        return new Response(200, detail.get());
    }

    // ---------------- 실시간 강의 ----------------

    private static final String AUDIO_SUFFIX = "/audio";
    private static final String STOP_SUFFIX = "/stop";
    /** 한 번에 받는 소리의 최대 크기 (약 2분) */
    private static final int MAX_AUDIO_BYTES = 4 * 1024 * 1024;

    private LiveService live() throws HttpError {
        if (live == null) {
            throw new HttpError(503, "NOT_AVAILABLE", "실시간 강의를 쓰려면 서버의 .env 에 LLM_BASE_URL 이 필요합니다.");
        }
        return live;
    }

    /** POST /live?title=제목 */
    private Response startLive(HttpExchange ex, User user) throws Exception {
        requireExactPath(ex, "/live");
        return new Response(201, Map.of("id", live().start(user.userId(), queryParam(ex, "title").orElse(""))));
    }

    /** POST /live/{id}/audio?since=번호 (본문: PCM), POST /live/{id}/stop?title=제목 */
    private Response continueLive(HttpExchange ex, User user) throws Exception {
        String rest = ex.getRequestURI().getPath().substring("/live/".length());
        if (rest.endsWith(AUDIO_SUFFIX)) {
            byte[] pcm;
            try (InputStream in = ex.getRequestBody()) {
                pcm = in.readNBytes(MAX_AUDIO_BYTES + 1);
            }
            if (pcm.length > MAX_AUDIO_BYTES) {
                throw new HttpError(413, "TOO_LARGE", "한 번에 보낸 소리가 너무 큽니다.");
            }
            long since;
            try {
                since = Long.parseLong(queryParam(ex, "since").orElse("0"));
            } catch (NumberFormatException e) {
                throw new HttpError(400, "BAD_REQUEST", "since 값이 올바르지 않습니다.");
            }
            String id = rest.substring(0, rest.length() - AUDIO_SUFFIX.length());
            return new Response(200, live().audio(user.userId(), id, pcm, since));
        }
        if (rest.endsWith(STOP_SUFFIX)) {
            String id = rest.substring(0, rest.length() - STOP_SUFFIX.length());
            return new Response(201, live().stop(user.userId(), id, queryParam(ex, "title").orElse("")));
        }
        throw new HttpError(404, "NOT_FOUND", "없는 주소입니다: " + ex.getRequestURI().getPath());
    }

    // ---------------- 이력 (History 화면) ----------------

    private Response listResults(HttpExchange ex, User user) throws Exception {
        requireExactPath(ex, "/results");
        return new Response(200, service.listResults(user.userId(), queryParam(ex, "q").orElse("")));
    }

    private Response deleteResult(HttpExchange ex, User user) throws Exception {
        int id = idFromPath(ex, "/results/", "결과");
        if (!service.deleteResult(user.userId(), id)) {
            throw new HttpError(404, "NOT_FOUND", "결과가 없습니다: " + id);
        }
        return new Response(200, Map.of("deleted", true));
    }

    // ---------------- 문서 메모 ----------------

    private int memoResultId(HttpExchange ex) throws HttpError {
        String path = ex.getRequestURI().getPath();
        String id = path.substring("/results/".length());
        try {
            if (id.endsWith("/memo")) {
                int resultId = Integer.parseInt(id.substring(0, id.length() - "/memo".length()));
                if (resultId > 0) {
                    return resultId;
                }
            }
        } catch (NumberFormatException ignored) {
            // 아래에서 잘못된 경로의 오류를 반환한다.
        }
        throw new HttpError(400, "BAD_REQUEST", "결과 번호가 올바르지 않습니다.");
    }

    private MemoService memoService() throws HttpError {
        if (memos == null) {
            throw new HttpError(503, "UNAVAILABLE", "메모 서비스를 사용할 수 없습니다.");
        }
        return memos;
    }

    private static HttpError memoResultNotFound() {
        return new HttpError(404, "NOT_FOUND", "결과가 없습니다.");
    }

    private Response getMemo(HttpExchange ex, User user) throws Exception {
        int id = memoResultId(ex);
        return new Response(200, memoService().find(user.userId(), id)
                .orElseThrow(ApiServer::memoResultNotFound));
    }

    private Response saveMemo(HttpExchange ex, User user) throws Exception {
        int id = memoResultId(ex);
        JsonNode input = readJson(ex, JsonNode.class, "메모가 필요합니다.");
        JsonNode content = input.path("content");
        if (!content.isTextual()) {
            throw new HttpError(400, "BAD_REQUEST", "메모 본문은 문자열이어야 합니다.");
        }
        try {
            return new Response(200, Map.of("memo", memoService().save(user.userId(), id, content.textValue())
                    .orElseThrow(ApiServer::memoResultNotFound)));
        } catch (IllegalArgumentException e) {
            throw new HttpError(400, "BAD_REQUEST", e.getMessage());
        }
    }

    private Response deleteMemo(HttpExchange ex, User user) throws Exception {
        int id = memoResultId(ex);
        if (!memoService().delete(user.userId(), id)) {
            throw memoResultNotFound();
        }
        return new Response(200, Map.of("deleted", true));
    }

    // ---------------- 용어 사전 ----------------

    /** POST/PUT /terms 본문. english·explanation 은 생략 가능. */
    record TermInput(String korean, String english, String explanation) {
    }

    private TermService terms() throws HttpError {
        if (terms == null) {
            throw new HttpError(503, "NOT_AVAILABLE", "용어 사전 기능이 꺼져 있습니다.");
        }
        return terms;
    }

    private Response searchTerms(HttpExchange ex, User user) throws Exception {
        requireExactPath(ex, "/terms");
        String query = queryParam(ex, "q").orElse("");
        // lang=ja|zh|ru: 이 PC 에 저장된 그 언어의 용어 (읽기만). 없거나 en 이면 팀 공용 (영어) 사전
        String language = queryParam(ex, "lang").map(String::strip).filter(s -> !s.isEmpty())
                .map(s -> s.toLowerCase(java.util.Locale.ROOT)).orElse("en");
        if (!LlmTranslator.isSupportedLanguage(language)) {
            throw new HttpError(400, "BAD_REQUEST", "지원하지 않는 언어입니다: " + language + " (en, ja, zh, ru 중 하나)");
        }
        if (!language.equals("en")) {
            return new Response(200, terms().searchLocalized(language, query));
        }
        boolean unverifiedOnly = queryParam(ex, "unverified").map("true"::equalsIgnoreCase).orElse(false);
        return new Response(200, terms().search(query, unverifiedOnly));
    }

    private Response addTerm(HttpExchange ex, User user) throws Exception {
        requireExactPath(ex, "/terms");
        TermInput in = readTermInput(ex);
        TermEntry saved = terms().add(in.korean(), in.english(), in.explanation());
        return new Response(201, saved);
    }

    private Response updateTerm(HttpExchange ex, User user) throws Exception {
        int id = idFromPath(ex, "/terms/", "용어");
        TermInput in = readTermInput(ex);
        Optional<TermEntry> saved = terms().update(id, in.korean(), in.english(), in.explanation());
        if (saved.isEmpty()) {
            throw new HttpError(404, "NOT_FOUND", "용어가 없습니다: " + id);
        }
        return new Response(200, saved.get());
    }

    private Response approveTerm(HttpExchange ex, User user) throws Exception {
        String path = ex.getRequestURI().getPath();
        if (!path.endsWith(APPROVE_SUFFIX)) {
            throw new HttpError(404, "NOT_FOUND", "없는 주소입니다: " + path);
        }
        String idText = path.substring("/terms/".length(), path.length() - APPROVE_SUFFIX.length());
        int id;
        try {
            id = Integer.parseInt(idText);
        } catch (NumberFormatException e) {
            throw new HttpError(400, "BAD_REQUEST", "용어 번호가 올바르지 않습니다: " + idText);
        }
        Optional<TermEntry> approved = terms().approve(id);
        if (approved.isEmpty()) {
            throw new HttpError(404, "NOT_FOUND", "용어가 없습니다: " + id);
        }
        return new Response(200, approved.get());
    }

    private static final String APPROVE_SUFFIX = "/approve";

    private Response deleteTerm(HttpExchange ex, User user) throws Exception {
        int id = idFromPath(ex, "/terms/", "용어");
        if (!terms().delete(id)) {
            throw new HttpError(404, "NOT_FOUND", "용어가 없습니다: " + id);
        }
        return new Response(200, Map.of("deleted", true));
    }

    private TermInput readTermInput(HttpExchange ex) throws IOException, HttpError {
        return readJson(ex, TermInput.class, "용어 내용이 비어 있습니다.");
    }

    /** 작은 JSON 본문을 읽는다. 비었거나 형식이 틀리면 400, 너무 크면 413. */
    private static <T> T readJson(HttpExchange ex, Class<T> type, String emptyMessage) throws IOException, HttpError {
        byte[] body;
        try (InputStream in = ex.getRequestBody()) {
            body = in.readNBytes(MAX_JSON_BYTES + 1);
        }
        if (body.length > MAX_JSON_BYTES) {
            throw new HttpError(413, "TOO_LARGE", "요청 내용이 너무 큽니다.");
        }
        try {
            T in = JSON.readValue(body, type);
            if (in == null) {
                throw new HttpError(400, "BAD_REQUEST", emptyMessage);
            }
            return in;
        } catch (IOException e) {
            throw new HttpError(400, "BAD_REQUEST", "요청 형식이 올바르지 않습니다 (JSON).");
        }
    }

    // ---------------- 도우미 ----------------

    /** "/results/12" 같은 경로에서 번호를 꺼낸다. */
    private static int idFromPath(HttpExchange ex, String prefix, String what) throws HttpError {
        String idText = ex.getRequestURI().getPath().substring(prefix.length());
        try {
            return Integer.parseInt(idText);
        } catch (NumberFormatException e) {
            throw new HttpError(400, "BAD_REQUEST", what + " 번호가 올바르지 않습니다: " + idText);
        }
    }

    /** "/results" 처럼 정확히 그 경로일 때만 받는다 ("/resultsX" 같은 경로는 404). */
    private static void requireExactPath(HttpExchange ex, String path) throws HttpError {
        if (!ex.getRequestURI().getPath().equals(path)) {
            throw new HttpError(404, "NOT_FOUND", "없는 주소입니다: " + ex.getRequestURI().getPath());
        }
    }

    /** 받을 수 있는 확장자. 진짜 형식(파일 내용)은 extractor 가 다시 확인한다. */
    private static final List<String> SUPPORTED_EXTENSIONS = List.of(".pdf", ".pptx", ".ppt", ".png", ".jpg", ".jpeg");

    static boolean isSupported(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        return SUPPORTED_EXTENSIONS.stream().anyMatch(lower::endsWith);
    }

    private HttpError tooLarge() {
        return new HttpError(413, "FILE_TOO_LARGE",
                "파일이 너무 큽니다. 최대 " + (maxUploadBytes / 1024 / 1024) + "MB 까지 올릴 수 있습니다.");
    }

    /** 요청 본문을 파일로 저장한다. 최대 크기를 넘으면 중단. */
    private long copyLimited(InputStream in, Path target) throws IOException, HttpError {
        long total = 0;
        byte[] buf = new byte[64 * 1024];
        try (InputStream body = in; OutputStream out = Files.newOutputStream(target)) {
            int n;
            while ((n = body.read(buf)) != -1) {
                total += n;
                if (total > maxUploadBytes) {
                    throw tooLarge();
                }
                out.write(buf, 0, n);
            }
        }
        return total;
    }

    private static Optional<String> queryParam(HttpExchange ex, String name) {
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null) {
            return Optional.empty();
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String key = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
            if (key.equals(name)) {
                return Optional.of(eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return Optional.empty();
    }

    private static Response error(int status, String error, String message) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("error", error);
        body.put("message", message);
        return new Response(status, body);
    }

    private static void send(HttpExchange ex, Response res) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(res.body());
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(res.status(), bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
