package ui;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * FermServer 와 HTTP 로 통신한다. 모든 메서드는 시간이 걸릴 수 있으니
 * 화면 스레드(EDT)가 아닌 SwingWorker 등에서 부를 것.
 *
 * <p>서버 주소는 기본 http://localhost:8080 이며, 실행 옵션 -Dserver.url=... 로 바꿀 수 있다.
 *
 * <p>{@link #login} 이나 {@link #signup} 이 성공하면 받은 토큰을 기억했다가 모든 요청에
 * {@code Authorization: Bearer 토큰} 으로 붙인다. 서버가 401 LOGIN_REQUIRED 를 돌려주면(토큰 만료·서버 재시작)
 * 토큰을 지우고 {@link #setOnLoginRequired} 로 등록한 일을 부른다.
 */
public final class ApiClient {

    /** 서버가 돌려준 실패. getMessage() 는 사용자에게 그대로 보여 줘도 된다. */
    public static final class ApiException extends Exception {
        private final int status;
        private final String error;

        public ApiException(int status, String error, String message) {
            super(message);
            this.status = status;
            this.error = error;
        }

        /** HTTP 상태 코드 (서버에 연결하지 못했으면 0). */
        public int getStatus() {
            return status;
        }

        /** 오류 종류 (예: EncryptedFileError, FILE_TOO_LARGE, SERVER_UNAVAILABLE). */
        public String getError() {
            return error;
        }
    }

    /** 로그인·회원가입 응답. role 은 "USER" 또는 "ADMIN" (예전 서버라 없으면 null → 일반 사용자). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LoginResult(
            @JsonProperty("token") String token,
            @JsonProperty("username") String username,
            @JsonProperty("role") String role) {

        public LoginResult(String token, String username) {
            this(token, username, null);
        }

        /** 용어 사전을 추가·수정·삭제·승인할 수 있는 관리자인지. */
        public boolean isAdmin() {
            return "ADMIN".equalsIgnoreCase(role);
        }
    }

    /** POST /documents 응답. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UploadResult(
            @JsonProperty("result_id") int resultId,
            @JsonProperty("document_id") int documentId,
            @JsonProperty("file_name") String fileName,
            @JsonProperty("item_count") int itemCount) {
    }

    /** 추출된 문단 하나. flags: "code"(코드 캡처, 줄바꿈 유지), "table"(표 한 행), "low_confidence". */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Item(
            @JsonProperty("page") int page,
            @JsonProperty("origin") String origin,
            @JsonProperty("content") String content,
            @JsonProperty("flags") List<String> flags) {

        public Item {
            flags = flags == null ? List.of() : List.copyOf(flags);
        }
    }

    /** 결과 화면의 용어 하나. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Term(
            @JsonProperty("korean") String korean,
            @JsonProperty("english") String english,
            @JsonProperty("explanation") String explanation) {
    }

    /** GET /results/{id} 응답. 아직 만들어지지 않은 값은 null. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AnalysisResult(
            @JsonProperty("result_id") int resultId,
            @JsonProperty("file_name") String fileName,
            @JsonProperty("analyzed_at") String analyzedAt,
            @JsonProperty("items") List<Item> items,
            @JsonProperty("translated_text") String translatedText,
            @JsonProperty("explanation") String explanation,
            @JsonProperty("summary") String summary,
            @JsonProperty("exam_questions") String examQuestions,
            @JsonProperty("terms") List<Term> terms) {
    }

    /** 실시간 강의의 문장 하나. english 는 번역 전이면 null, failed 면 번역하지 못함. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LiveLine(
            @JsonProperty("index") int index,
            @JsonProperty("time") String time,
            @JsonProperty("korean") String korean,
            @JsonProperty("english") String english,
            @JsonProperty("listening") boolean listening,
            @JsonProperty("failed") boolean failed) {
    }

    /** 바뀐 문장들. version 은 다음 요청의 since 로 쓴다. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LiveUpdate(
            @JsonProperty("version") long version,
            @JsonProperty("lines") List<LiveLine> lines) {
    }

    /** GET /results 한 줄 (이력 화면). analyzedAt 은 DB 시각 그대로 (Neon 은 UTC). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ResultSummary(
            @JsonProperty("result_id") int resultId,
            @JsonProperty("document_id") int documentId,
            @JsonProperty("file_name") String fileName,
            @JsonProperty("analyzed_at") String analyzedAt,
            @JsonProperty("item_count") int itemCount,
            @JsonProperty("translated") boolean translated,
            @JsonProperty("term_count") int termCount,
            @JsonProperty("language") String language,
            @JsonProperty("category") String category) {

        /** 카테고리를 정하지 않은 문서 (documents.category 기본값). */
        public static final String UNCATEGORIZED = "Uncategorized";

        /** category: 예전 서버거나 비어 있으면 "Uncategorized" */
        public ResultSummary {
            if (category == null || category.isBlank()) {
                category = UNCATEGORIZED;
            }
        }

        /** language: 번역 언어 코드 (en, ja, zh, ru). 예전 서버거나 번역이 없으면 null */
        public ResultSummary(int resultId, int documentId, String fileName, String analyzedAt,
                             int itemCount, boolean translated, int termCount, String language) {
            this(resultId, documentId, fileName, analyzedAt, itemCount, translated, termCount, language, null);
        }

        public ResultSummary(int resultId, int documentId, String fileName, String analyzedAt,
                             int itemCount, boolean translated, int termCount) {
            this(resultId, documentId, fileName, analyzedAt, itemCount, translated, termCount, null, null);
        }
    }

    /**
     * 용어 사전 한 줄 (GET/POST/PUT /terms). english·explanation 은 없으면 null.
     * verified: 사람이 넣거나 확인했으면 true, 분석 중 자동으로 들어가 확인 전이면 false
     * (예전 서버라 값이 없으면 null → 확인됨으로 본다).
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TermEntry(
            @JsonProperty("term_id") int termId,
            @JsonProperty("korean") String korean,
            @JsonProperty("english") String english,
            @JsonProperty("explanation") String explanation,
            @JsonProperty("verified") Boolean verified,
            @JsonProperty("term") String term) {

        public TermEntry(int termId, String korean, String english, String explanation) {
            this(termId, korean, english, explanation, true);
        }

        public TermEntry(int termId, String korean, String english, String explanation, Boolean verified) {
            this(termId, korean, english, explanation, verified, null);
        }

        /** 자동으로 들어와 아직 사람이 확인하지 않은 용어인가 */
        public boolean needsReview() {
            return Boolean.FALSE.equals(verified);
        }
    }

    /** 서버가 "다시 로그인하세요" 라고 할 때의 오류 종류 */
    public static final String LOGIN_REQUIRED = "LOGIN_REQUIRED";

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final String baseUrl;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    /** 로그인 토큰. 로그인 전·로그아웃 뒤에는 null. 여러 스레드에서 읽는다. */
    private volatile String token;
    private volatile String username;
    /** 로그인할 때 받은 권한이 관리자인지. 화면을 맞추는 데만 쓰고, 실제 허락은 서버가 매번 확인한다. */
    private volatile boolean admin;
    private volatile Runnable onLoginRequired = () -> { };

    public ApiClient(String baseUrl) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /** -Dserver.url 이 있으면 그 주소, 없으면 http://localhost:8080 */
    public static ApiClient fromSystem() {
        return new ApiClient(System.getProperty("server.url", "http://localhost:8080"));
    }

    /** 서버가 켜져 있는지 확인한다. */
    public boolean isServerUp() {
        try {
            HttpResponse<String> res = http.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/health")).timeout(Duration.ofSeconds(3)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            return res.statusCode() == 200;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // ---------------- 로그인 ----------------

    /** 로그인한다. 틀리면 ApiException(401, INVALID_LOGIN). */
    public LoginResult login(String user, String password) throws ApiException {
        return remember(send(authRequest("/auth/login", user, password), LoginResult.class));
    }

    /** 가입하고 바로 로그인한다. 같은 아이디가 있으면 ApiException(409, DUPLICATE_USER). */
    public LoginResult signup(String user, String password) throws ApiException {
        return remember(send(authRequest("/auth/signup", user, password), LoginResult.class));
    }

    /** 로그아웃한다. 서버에 알리지 못해도 이 앱의 토큰은 지운다. */
    public void logout() {
String old;
synchronized (this) {
    old = token;
    clearSession();
    admin = false;
}
        if (old == null) {
            return;
        }
        try {
            http.send(HttpRequest.newBuilder(URI.create(baseUrl + "/auth/logout"))
                            .timeout(Duration.ofSeconds(5))
                            .header("Authorization", "Bearer " + old)
                            .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            // 서버가 꺼져 있어도 로그아웃은 된 것으로 본다 (토큰은 서버를 다시 켜면 어차피 사라짐)
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public boolean isLoggedIn() {
        return token != null;
    }

    /** 로그인한 아이디 (서버에 저장된 표기). 로그인 전이면 null. */
    public String username() {
        return username;
    }

    /** 로그인할 때 서버가 관리자(ADMIN)라고 알려 줬는지. 로그인 전이면 false. */
    public boolean isAdmin() {
        return admin;
    }

    /** 서버가 "다시 로그인하세요"(401 LOGIN_REQUIRED) 라고 할 때 할 일. 요청한 작업 스레드에서 불린다. */
    public void setOnLoginRequired(Runnable action) {
        onLoginRequired = action == null ? () -> { } : action;
    }

    private synchronized LoginResult remember(LoginResult r) {
        token = r.token();
        username = r.username();
        admin = r.isAdmin();
        return r;
    }

    private void clearSession() {
        token = null;
        username = null;
        admin = false;
    }


    private synchronized void expireSession(String requestToken) {
        if (token == requestToken) {
            clearSession();
            onLoginRequired.run();
        }
    }

    private HttpRequest authRequest(String path, String user, String password) throws ApiException {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("username", user);
        body.put("password", password);
        try {
            return HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
        } catch (IOException e) {
            throw new ApiException(0, "BAD_REQUEST", "요청을 만들 수 없습니다: " + e.getMessage());
        }
    }

    // ---------------- 업로드·결과 ----------------

    /** 파일을 올리고 분석이 끝날 때까지 기다린다 (번역 언어는 서버 기본값). */
    public UploadResult upload(Path file) throws ApiException {
        return upload(file, null, null);
    }

    /**
     * 파일을 올리고 분석이 끝날 때까지 기다린다.
     * @param language 번역·요약 언어: en, ja, zh, ru (null 이면 서버 기본값, 보통 영어)
     */
    public UploadResult upload(Path file, String language) throws ApiException {
        return upload(file, language, null);
    }

    /**
     * 파일을 올리고 분석이 끝날 때까지 기다린다.
     * @param language 번역·요약 언어: en, ja, zh, ru (null 이면 서버 기본값, 보통 영어)
     * @param category 문서 카테고리 (null·빈 문자열이면 서버가 "Uncategorized" 로 저장)
     */
    public UploadResult upload(Path file, String language, String category) throws ApiException {
        String name = URLEncoder.encode(file.getFileName().toString(), StandardCharsets.UTF_8)
                .replace("+", "%20");
        String lang = language == null || language.isBlank() ? ""
                : "&lang=" + URLEncoder.encode(language.strip(), StandardCharsets.UTF_8);
        String cat = category == null || category.isBlank() ? ""
                : "&category=" + URLEncoder.encode(category.strip(), StandardCharsets.UTF_8).replace("+", "%20");
        HttpRequest req;
        try {
            req = HttpRequest.newBuilder(URI.create(baseUrl + "/documents?filename=" + name + lang + cat))
                    // 스캔 PDF 의 글자 인식 + AI 번역·요약(묶음마다 LLM 호출)까지 기다린다
                    .timeout(Duration.ofMinutes(30))
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofFile(file))
                    .build();
        } catch (IOException e) {
            throw new ApiException(0, "FILE_READ_ERROR", "파일을 읽을 수 없습니다: " + file.getFileName());
        }
        return send(req, UploadResult.class);
    }

    /** 분석 결과를 가져온다. */
    public AnalysisResult getResult(int resultId) throws ApiException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/results/" + resultId))
                .timeout(Duration.ofSeconds(30)).GET().build();
        return send(req, AnalysisResult.class);
    }

    // ---------------- 실시간 강의 ----------------

    /** 실시간 강의를 시작하고 강의 번호를 받는다. 음성 인식 준비까지 기다린다. */
    public String startLive(String title) throws ApiException {
        return send(livePost("?title=" + encode(title), new byte[0], Duration.ofSeconds(90)), JsonNode.class)
                .path("id").asText();
    }

    /** 소리(16kHz · 16bit · 모노 PCM)를 보내고 since 뒤에 바뀐 문장을 받는다. */
    public LiveUpdate sendLiveAudio(String id, byte[] pcm, long since) throws ApiException {
        return send(livePost("/" + id + "/audio?since=" + since, pcm, Duration.ofSeconds(15)), LiveUpdate.class);
    }

    /** 강의를 끝내고 요약·저장까지 기다린다. */
    public UploadResult stopLive(String id, String title) throws ApiException {
        return send(livePost("/" + id + "/stop?title=" + encode(title), new byte[0], Duration.ofMinutes(15)),
                UploadResult.class);
    }

    private HttpRequest livePost(String path, byte[] body, Duration timeout) {
        return HttpRequest.newBuilder(URI.create(baseUrl + "/live" + path)).timeout(timeout)
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    // ---------------- 이력 ----------------

    /** 분석 이력 (최근 것부터). fileQuery: 파일 이름 검색어, 비우면 전체. */
    public List<ResultSummary> listResults(String fileQuery) throws ApiException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/results" + query(fileQuery)))
                .timeout(Duration.ofSeconds(30)).GET().build();
        return send(req, new TypeReference<List<ResultSummary>>() { });
    }

    /** 분석 결과와 그 문서를 지운다. 없는 결과면 ApiException(404). */
    public void deleteResult(int resultId) throws ApiException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/results/" + resultId))
                .timeout(Duration.ofSeconds(30)).DELETE().build();
        send(req, JsonNode.class);
    }

    // ---------------- 용어 사전 ----------------

    /** 한국어·영어에 query 가 들어간 용어. 비우면 전체. */
    public List<TermEntry> searchTerms(String query) throws ApiException {
        return searchTerms(query, false);
    }

    /** unverifiedOnly 면 자동으로 들어와 확인 전인 용어만. */
    public List<TermEntry> searchTerms(String query, boolean unverifiedOnly) throws ApiException {
        String q = query(query);
        if (unverifiedOnly) {
            q += (q.isEmpty() ? "?" : "&") + "unverified=true";
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/terms" + q))
                .timeout(Duration.ofSeconds(30)).GET().build();
        return send(req, new TypeReference<List<TermEntry>>() { });
    }

    /**
     * 일본어·중국어·러시아어 용어 (서버 PC 에 저장된 것, 읽기만). language: ja, zh, ru.
     * term 에 그 언어의 용어 이름, explanation 에 그 언어의 설명이 들어 있다.
     */
    public List<TermEntry> searchTerms(String query, String language) throws ApiException {
        String q = query(query);
        q += (q.isEmpty() ? "?" : "&") + "lang=" + URLEncoder.encode(language, StandardCharsets.UTF_8);
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/terms" + q))
                .timeout(Duration.ofSeconds(30)).GET().build();
        return send(req, new TypeReference<List<TermEntry>>() { });
    }

    /** 자동으로 들어간 용어를 그대로 승인한다. 없는 용어면 ApiException(404). */
    public TermEntry approveTerm(int termId) throws ApiException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/terms/" + termId + "/approve"))
                .timeout(Duration.ofSeconds(30)).POST(HttpRequest.BodyPublishers.noBody()).build();
        return send(req, TermEntry.class);
    }

    /** 용어를 추가한다. 같은 한국어 용어가 있으면 ApiException(409, DUPLICATE_TERM). */
    public TermEntry addTerm(String korean, String english, String explanation) throws ApiException {
        return send(jsonRequest("POST", "/terms", korean, english, explanation), TermEntry.class);
    }

    /** 용어를 고친다. */
    public TermEntry updateTerm(int termId, String korean, String english, String explanation) throws ApiException {
        return send(jsonRequest("PUT", "/terms/" + termId, korean, english, explanation), TermEntry.class);
    }

    /** 용어를 지운다. 분석 결과와의 연결도 함께 지워진다. */
    public void deleteTerm(int termId) throws ApiException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + "/terms/" + termId))
                .timeout(Duration.ofSeconds(30)).DELETE().build();
        send(req, JsonNode.class);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Memo(@JsonProperty("content") String content) {
    }

    private record MemoResponse(@JsonProperty("memo") Memo memo) {
    }

    public Memo getMemo(int resultId) throws ApiException {
        return send(memoRequest(resultId).GET().build(), MemoResponse.class).memo();
    }

    public Memo saveMemo(int resultId, String content) throws ApiException {
        String json;
        try {
            json = JSON.writeValueAsString(Map.of("content", content));
        } catch (IOException e) {
            throw new ApiException(0, "BAD_REQUEST", "메모 요청을 만들 수 없습니다.");
        }
        HttpRequest req = memoRequest(resultId).header("Content-Type", "application/json; charset=utf-8")
                .PUT(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
        return send(req, MemoResponse.class).memo();
    }

    public void deleteMemo(int resultId) throws ApiException {
        send(memoRequest(resultId).DELETE().build(), JsonNode.class);
    }

    private HttpRequest.Builder memoRequest(int resultId) {
        return HttpRequest.newBuilder(URI.create(baseUrl + "/results/" + resultId + "/memo"))
                .timeout(Duration.ofSeconds(30));
    }

    private HttpRequest jsonRequest(String method, String path, String korean, String english, String explanation)
            throws ApiException {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("korean", korean);
        body.put("english", english);
        body.put("explanation", explanation);
        try {
            return HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body),
                            StandardCharsets.UTF_8))
                    .build();
        } catch (IOException e) {
            throw new ApiException(0, "BAD_REQUEST", "요청을 만들 수 없습니다: " + e.getMessage());
        }
    }

    /** "?q=..." (비어 있으면 ""). 한글·공백도 안전하게. */
    private static String query(String q) {
        if (q == null || q.isBlank()) {
            return "";
        }
        return "?q=" + URLEncoder.encode(q.strip(), StandardCharsets.UTF_8).replace("+", "%20");
    }

    private <T> T send(HttpRequest req, TypeReference<T> type) throws ApiException {
        return send(req, JSON.getTypeFactory().constructType(type));
    }

    private <T> T send(HttpRequest req, Class<T> type) throws ApiException {
        return send(req, JSON.getTypeFactory().constructType(type));
    }

    private <T> T send(HttpRequest req, JavaType type) throws ApiException {
        String current = token;
        if (current != null) {
            req = HttpRequest.newBuilder(req, (name, value) -> true)
                    .header("Authorization", "Bearer " + current).build();
        }
        HttpResponse<String> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (ConnectException e) {
            throw serverUnavailable();
        } catch (IOException e) {
            if (e.getCause() instanceof ConnectException) {
                throw serverUnavailable();
            }
            throw new ApiException(0, "NETWORK_ERROR", "서버와 통신 중 오류가 발생했습니다: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(0, "CANCELLED", "요청이 취소되었습니다.");
        }

        try {
            if (res.statusCode() / 100 == 2) {
                return JSON.readValue(res.body(), type);
            }
            JsonNode err = JSON.readTree(res.body());
            ApiException e = new ApiException(res.statusCode(),
                    err.path("error").asText("HTTP_" + res.statusCode()),
                    err.path("message").asText("서버 오류 (" + res.statusCode() + ")"));
            if (res.statusCode() == 401 && LOGIN_REQUIRED.equals(e.getError()) && current != null) {
                // 토큰이 만료됐거나 서버가 다시 켜짐 → 로그인 화면으로
expireSession(current);
            }
            throw e;
        } catch (IOException e) {
            throw new ApiException(res.statusCode(), "BAD_RESPONSE",
                    "서버 응답을 읽을 수 없습니다 (" + res.statusCode() + ")");
        }
    }

    private ApiException serverUnavailable() {
        return new ApiException(0, "SERVER_UNAVAILABLE",
                "서버에 연결할 수 없습니다 (" + baseUrl + "). FermServer 의 ApiServer 를 먼저 실행하세요.");
    }
}
