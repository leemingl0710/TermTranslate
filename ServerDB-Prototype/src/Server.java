import java.io.*;
import java.net.*;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class Server {

    private static final int REQUEST_WORKERS = 8;
    private static final int REQUEST_QUEUE_CAPACITY = 16;
    private static final int CLIENT_READ_TIMEOUT_MS = 60000;
    private static final int MAX_COMMAND_LENGTH = 32;
    private static final int MAX_USERNAME_LENGTH = 100; // At most 50 Unicode code points.
    private static final int MAX_PASSWORD_LENGTH = 128;
    private static final int MAX_FILE_PATH_LENGTH = 1000; // At most 500 Unicode code points.
    private static final int TOKEN_BYTES = 32;
    private static final int TOKEN_LENGTH = (TOKEN_BYTES * 8 + 5) / 6;
    private static final Semaphore ANALYSIS_SLOTS = new Semaphore(2);
    private static final Set<AnalysisRequest> activeAnalyses = ConcurrentHashMap.newKeySet();
    private static final int MAX_PENDING_RESPONSES = 64;
    private static final long PENDING_RESPONSE_TTL_NANOS = TimeUnit.MINUTES.toNanos(10);
    private static final Map<AnalysisRequest, PendingResponse> pendingResponses =
            new LinkedHashMap<>();

    private record AnalysisRequest(int documentId, int userId) {}

    private static final class PendingResponse {
        final long logId;
        final DocumentAnalysisService.Attempt attempt;
        final long expiresAt = System.nanoTime() + PENDING_RESPONSE_TTL_NANOS;
        // Only the worker holding the activeAnalyses entry can update this flag.
        boolean usageLogged;

        PendingResponse(long logId, DocumentAnalysisService.Attempt attempt) {
            this.logId = logId;
            this.attempt = attempt;
        }
    }

    private static synchronized void purgeExpiredResponses() {
        long now = System.nanoTime();
        pendingResponses.values().removeIf(response -> now - response.expiresAt >= 0);
    }

    private static synchronized PendingResponse findPendingResponse(AnalysisRequest request) {
        purgeExpiredResponses();
        return pendingResponses.get(request);
    }

    private static synchronized void rememberResponse(
            AnalysisRequest request, PendingResponse response) {
        purgeExpiredResponses();
        pendingResponses.put(request, response);
        if (pendingResponses.size() > MAX_PENDING_RESPONSES) {
            var oldest = pendingResponses.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
    }

    private static synchronized void forgetResponse(AnalysisRequest request) {
        pendingResponses.remove(request);
    }

    // 인증 토큰 유효기간 1시간
    private static final long TOKEN_EXPIRATION = 60 * 60 * 1000L;

    // 사용자 번호와 토큰 만료 시간 저장..
    private static class Session {

        private final int userId;
        private final long expiresAt;

        public Session(int userId, long expiresAt) {
            this.userId = userId;
            this.expiresAt = expiresAt;
        }
    }

    // 인증 토큰 저장
    private static final Map<String, Session> sessions =
            new ConcurrentHashMap<>();

    private static final SecureRandom random = new SecureRandom();

    // 인증 토큰 생성
    private static String createToken() {

        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);

        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(bytes);
    }

    // 인증 토큰 유효성 확인용
    private static Integer getAuthenticatedUserId(String token) {

        if (token == null) {
            return null;
        }

        Session session = sessions.get(token);

        if (session == null) {
            return null;
        }

        if (System.currentTimeMillis() >= session.expiresAt) {

            sessions.remove(token, session);

            System.out.println("만료된 인증 토큰 삭제");

            return null;
        }

        return session.userId;
    }

    // 만료된 인증 토큰 정리
    private static void removeExpiredSessions() {

        long currentTime = System.currentTimeMillis();

        sessions.entrySet().removeIf(
            entry -> currentTime >= entry.getValue().expiresAt
        );
    }

    public static void main(String[] args) {

        int port = 5000;

        // MySQL 비밀번호 환경변수 가져오기
        String dbPassword = System.getenv("DB_PASSWORD");

        if (dbPassword == null || dbPassword.isBlank()) {
            System.out.println("DB_PASSWORD 환경변수가 없습니다.");
            return;
        }

        // 서버 시작 전 MySQL 연결 확인
        try (Connection conn =
                DBConnection.getConnection(dbPassword)) {

            if (!conn.isValid(5)) {
                System.out.println("MySQL 연결 상태 확인 실패");
                return;
            }
            System.out.println("MySQL 연결 성공!");

        } catch (SQLException e) {

            System.out.printf("MySQL 연결 실패: SQLState=%s, 코드=%d%n",
                e.getSQLState(), e.getErrorCode());

            return;
        }

        ThreadPoolExecutor requestExecutor = new ThreadPoolExecutor(
            REQUEST_WORKERS, REQUEST_WORKERS, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(REQUEST_QUEUE_CAPACITY)
        );
        var cleanup = Executors.newSingleThreadScheduledExecutor();
        cleanup.scheduleWithFixedDelay(() -> {
            removeExpiredSessions();
            purgeExpiredResponses();
        }, 1, 1, TimeUnit.MINUTES);

        // Java 서버 시작
        try (ServerSocket serverSocket =
                new ServerSocket(
                    port,
                    50,
                    InetAddress.getLoopbackAddress()
                )) {

            System.out.println("===== Java 서버 시작 =====");
            System.out.println("서버 포트: " + port);
            System.out.println("인증 토큰 유효기간: " +
                    TOKEN_EXPIRATION / 1000 + "초");
            System.out.println("클라이언트 연결 대기 중...");

            while (true) {
                Socket clientSocket = serverSocket.accept();

                try {
                    requestExecutor.execute(
                        () -> handleRequest(clientSocket, dbPassword)
                    );
                } catch (RejectedExecutionException e) {
                    rejectRequest(clientSocket);
                }
            }

        } catch (IOException e) {

            System.out.println(
                "서버 실행 오류: " + e.getMessage()
            );
        } finally {
            cleanup.shutdownNow();
            requestExecutor.shutdown();
        }
    }

    private static void rejectRequest(Socket clientSocket) {
        try (Socket socket = clientSocket) {
            PrintWriter out = new PrintWriter(
                socket.getOutputStream(), true, StandardCharsets.UTF_8
            );
            out.println("SERVER_BUSY");
        } catch (IOException e) {
            System.out.println("대기열 초과 연결 처리 오류: " + e.getMessage());
        }
    }

    private static void handleRequest(Socket clientSocket, String dbPassword) {
        try (Socket socket = clientSocket) {
        socket.setSoTimeout(CLIENT_READ_TIMEOUT_MS);

        System.out.println("클라이언트 연결 성공!");

        BufferedReader in = new BufferedReader(
            new InputStreamReader(
                socket.getInputStream(),
                StandardCharsets.UTF_8
            )
        );

        PrintWriter out = new PrintWriter(
            new OutputStreamWriter(
                socket.getOutputStream(),
                StandardCharsets.UTF_8
            ), true
        );

        // 클라이언트 요청 확인
        String message = TextDocument.readBoundedLine(in, MAX_COMMAND_LENGTH);

        // 로그인 기능
        if ("LOGIN".equals(message)) {

            String username = TextDocument.readBoundedLine(in, MAX_USERNAME_LENGTH);
            if (username == null || username.isBlank()
                    || username.codePointCount(0, username.length()) > 50) {
                out.println("LOGIN_FAILED");
                return;
            }
            String password = TextDocument.readBoundedLine(in, MAX_PASSWORD_LENGTH);
            if (password == null) {

                out.println("LOGIN_FAILED");
                return;
            }

            try (Connection conn =
                    DBConnection.getConnection(dbPassword)) {

                UserDAO userDAO = new UserDAO(conn);

                OptionalInt userId =
                        userDAO.login(username, password);

                if (userId.isPresent()) {

                    String token = createToken();

                    // 인증 토큰 만료 시간 설정
                    long expiresAt =
                            System.currentTimeMillis()
                            + TOKEN_EXPIRATION;

                    // 사용자 번호와 만료 시간 저장
                    sessions.put(
                        token,
                        new Session(
                            userId.getAsInt(),
                            expiresAt
                        )
                    );

                    out.println(
                        "LOGIN_SUCCESS:" +
                        userId.getAsInt() +
                        ":" + token
                    );

                    System.out.println("로그인 성공");

                } else {

                    out.println("LOGIN_FAILED");
                    System.out.println("로그인 실패");
                }

            } catch (SQLException e) {

                out.println("SERVER_ERROR");
                System.out.println("로그인 DB 처리 오류");
            }

        // 전공용어 검색 기능
        } else if ("SEARCH".equals(message) || "GET_TERMS".equals(message)
                || "GET_TERM_ROLE".equals(message) || "ADD_TERM".equals(message)
                || "UPDATE_TERM".equals(message) || "DELETE_TERM".equals(message)) {
            handleTermRequest(message, in, out, dbPassword);

        // 문서 등록 기능
        } else if ("ADD_DOCUMENT".equals(message) || "ADD_TEXT_DOCUMENT".equals(message)) {

            boolean textUpload = "ADD_TEXT_DOCUMENT".equals(message);
            String token = TextDocument.readBoundedLine(in, TOKEN_LENGTH);

            Integer userId =
                    getAuthenticatedUserId(token);

            if (userId == null) {

                out.println("UNAUTHORIZED");
                return;
            }

            String fileName = textUpload
                ? TextDocument.readBoundedLine(in, TextDocument.MAX_NAME_LENGTH)
                : TextDocument.readBoundedLine(in, TextDocument.MAX_NAME_LENGTH * 2);
            if (fileName == null || fileName.isBlank()
                    || fileName.codePointCount(0, fileName.length()) > TextDocument.MAX_NAME_LENGTH) {
                out.println("DOCUMENT_FAILED");
                return;
            }
            String filePath = null;
            String content = null;
            if (textUpload) {
                if (!TextDocument.isValidFileName(fileName)) {
                    out.println("DOCUMENT_FAILED");
                    return;
                }
                try {
                    String encoded = TextDocument.readBoundedLine(
                        in, TextDocument.MAX_ENCODED_LENGTH
                    );
                    if (encoded == null) {
                        out.println("DOCUMENT_FAILED");
                        return;
                    }
                    byte[] bytes = Base64.getDecoder().decode(encoded);
                    if (bytes.length == 0 || bytes.length > TextDocument.MAX_BYTES) {
                        out.println("DOCUMENT_FAILED");
                        return;
                    }
                    content = TextDocument.decodeUtf8(bytes);
                } catch (IllegalArgumentException | CharacterCodingException e) {
                    out.println("DOCUMENT_FAILED");
                    return;
                }
            } else {
                filePath = TextDocument.readBoundedLine(in, MAX_FILE_PATH_LENGTH);
                if (filePath == null || filePath.isBlank()
                        || filePath.codePointCount(0, filePath.length()) > 500) {
                    out.println("DOCUMENT_FAILED");
                    return;
                }
            }

            try (Connection conn =
                    DBConnection.getConnection(dbPassword)) {

                DocumentDAO documentDAO = new DocumentDAO();

                int documentId = documentDAO.addDocument(
                    conn,
                    userId,
                    fileName,
                    filePath,
                    content
                );

                out.println("DOCUMENT_ADDED:" + documentId);

                System.out.println("문서 정보 등록 완료");

            } catch (SQLException e) {

                out.println("SERVER_ERROR");
                System.out.println("문서 등록 DB 오류");
            }

        // 사용자별 문서 조회 기능
        } else if ("GET_DOCUMENTS".equals(message)) {

            String token = TextDocument.readBoundedLine(in, TOKEN_LENGTH);

            Integer userId =
                    getAuthenticatedUserId(token);

            if (userId == null) {

                out.println("UNAUTHORIZED");
                return;
            }

            try (Connection conn =
                    DBConnection.getConnection(dbPassword)) {

                DocumentDAO documentDAO = new DocumentDAO();

                String result =
                        documentDAO.getDocumentsForClient(
                            conn, userId
                        );

                out.println(
                    "DOCUMENT_LIST:" +
                    result.replace("\r", "")
                          .replace("\n", " | ")
                );

                System.out.println("문서 조회 완료");

            } catch (SQLException e) {

                out.println("SERVER_ERROR");
                System.out.println("문서 조회 DB 오류");
            }

        } else if ("ANALYZE_DOCUMENT".equals(message)) {
            analyzeDocument(in, out, dbPassword);

        // 사용자별 AI 분석 결과 조회 기능
        } else if ("GET_ANALYSIS_RESULTS".equals(message)) {

            String token = TextDocument.readBoundedLine(in, TOKEN_LENGTH);

            Integer userId =
                    getAuthenticatedUserId(token);

            if (userId == null) {

                out.println("UNAUTHORIZED");
                return;
            }

            try (Connection conn =
                    DBConnection.getConnection(dbPassword)) {

                AnalysisResultDAO analysisResultDAO =
                        new AnalysisResultDAO();

                String result =
                        analysisResultDAO
                            .getAnalysisResultsForClient(
                                conn, userId
                            );

                // 여러 줄의 분석 결과를 한 줄로 전송
                String encodedResult =
                        Base64.getEncoder().encodeToString(
                            result.getBytes(
                                StandardCharsets.UTF_8
                            )
                        );

                out.println(
                    "ANALYSIS_RESULT:" + encodedResult
                );

                System.out.println("AI 분석 결과 조회 완료");

            } catch (SQLException e) {

                out.println("SERVER_ERROR");
                System.out.println("AI 분석 결과 조회 DB 오류");
            }
        
        // 본인 AI 분석 결과 삭제 기능
        } else if ("DELETE_ANALYSIS_RESULT".equals(message)) {

            String token = TextDocument.readBoundedLine(in, TOKEN_LENGTH);

            Integer userId =
                    getAuthenticatedUserId(token);

            if (userId == null) {

                out.println("UNAUTHORIZED");
                return;
            }

            String resultIdText = TextDocument.readBoundedLine(in, 10);

            int resultId;

            try {

                resultId = Integer.parseInt(resultIdText);

                if (resultId <= 0) {
                    out.println("INVALID_RESULT_ID");
                    return;
                }

            } catch (NumberFormatException e) {

                out.println("INVALID_RESULT_ID");
                return;
            }

            try (Connection conn =
                    DBConnection.getConnection(dbPassword)) {

                AnalysisResultDAO analysisResultDAO =
                        new AnalysisResultDAO();

                boolean deleted =
                        analysisResultDAO.deleteAnalysisResult(
                            conn, resultId, userId
                        );

                if (deleted) {

                    out.println("DELETE_SUCCESS");
                    System.out.println("AI 분석 결과 삭제 성공");

                } else {

                    out.println("DELETE_FAILED");
                    System.out.println("AI 분석 결과 삭제 실패");
                }

            } catch (SQLException e) {

                out.println("SERVER_ERROR");
                System.out.println("AI 분석 결과 삭제 DB 오류");
            }

        // 로그아웃 기능
        } else if ("LOGOUT".equals(message)) {

            String token = TextDocument.readBoundedLine(in, TOKEN_LENGTH);

            Integer userId =
                    getAuthenticatedUserId(token);

            if (userId == null) {

                out.println("UNAUTHORIZED");

            } else {

                sessions.remove(token);

                out.println("LOGOUT_SUCCESS");

                System.out.println("로그아웃 성공");
            }

        // 알 수 없는 요청 처리
        } else {

            out.println("UNKNOWN_REQUEST");
        }

        } catch (IOException e) {

            System.out.println(
                "클라이언트 처리 오류: " +
                e.getMessage()
            );
        }
    }

    private static void handleTermRequest(String command, BufferedReader in, PrintWriter out,
            String dbPassword) throws IOException {
        Integer userId = getAuthenticatedUserId(TextDocument.readBoundedLine(in, TOKEN_LENGTH));
        if (userId == null) {
            out.println("UNAUTHORIZED");
            return;
        }

        try (Connection conn = DBConnection.getConnection(dbPassword)) {
            TermDAO terms = new TermDAO();
            if ("SEARCH".equals(command)) {
                String keyword = TextDocument.readBoundedLine(in, 200);
                if (keyword == null || keyword.isBlank()) {
                    out.println("SEARCH_FAILED");
                    return;
                }
                String result = terms.searchTermsForClient(conn, keyword);
                out.println("SEARCH_RESULT:" + result.replace("\r", "").replace("\n", " | "));
                return;
            }
            if ("GET_TERMS".equals(command)) {
                String result = terms.getTermsForClient(conn);
                out.println("TERM_LIST:" + Base64.getEncoder().encodeToString(
                    result.getBytes(StandardCharsets.UTF_8)));
                return;
            }

            boolean admin = new UserDAO(conn).isAdmin(userId);
            if ("GET_TERM_ROLE".equals(command)) {
                out.println(admin ? "TERM_ROLE:ADMIN" : "TERM_ROLE:USER");
                return;
            }
            if (!admin) {
                out.println("FORBIDDEN");
                return;
            }
            manageTerm(command, in, out, conn, terms);
        } catch (SQLException e) {
            out.println("SERVER_ERROR");
            System.out.printf("전공용어 DB 오류: SQLState=%s, 코드=%d%n",
                e.getSQLState(), e.getErrorCode());
        }
    }

    private static void manageTerm(String command, BufferedReader in, PrintWriter out,
            Connection conn, TermDAO terms) throws IOException, SQLException {
        boolean adding = "ADD_TERM".equals(command);
        int termId = 0;
        if (!adding) {
            try {
                termId = Integer.parseInt(TextDocument.readBoundedLine(in, 10));
            } catch (NumberFormatException e) {
                out.println("INVALID_TERM_ID");
                return;
            }
            if (termId <= 0) {
                out.println("INVALID_TERM_ID");
                return;
            }
        }
        if ("DELETE_TERM".equals(command)) {
            out.println(terms.deleteTerm(conn, termId) ? "TERM_DELETED" : "TERM_NOT_FOUND");
            return;
        }

        String korean = TextDocument.readBoundedLine(in, 200);
        if (korean == null || korean.isBlank() || korean.codePointCount(0, korean.length()) > 100) {
            out.println("INVALID_TERM_DATA");
            return;
        }
        String english = TextDocument.readBoundedLine(in, 200);
        if (english == null || english.codePointCount(0, english.length()) > 100) {
            out.println("INVALID_TERM_DATA");
            return;
        }
        String explanation = TextDocument.readBoundedLine(in, 16_000);
        if (explanation == null) {
            out.println("INVALID_TERM_DATA");
            return;
        }
        if (adding) {
            out.println("TERM_ADDED:" + terms.addTerm(conn, korean.strip(), english.strip(), explanation));
        } else {
            out.println(terms.updateTerm(conn, termId, korean.strip(), english.strip(), explanation)
                ? "TERM_UPDATED" : "TERM_NOT_FOUND");
        }
    }

    private static void analyzeDocument(BufferedReader in, PrintWriter out, String dbPassword)
            throws IOException {
        String token = TextDocument.readBoundedLine(in, TOKEN_LENGTH);
        Integer userId = getAuthenticatedUserId(token);
        if (userId == null) {
            out.println("UNAUTHORIZED");
            return;
        }

        int documentId;
        try {
            documentId = Integer.parseInt(TextDocument.readBoundedLine(in, 10));
            if (documentId <= 0) {
                out.println("INVALID_DOCUMENT_ID");
                return;
            }
        } catch (NumberFormatException e) {
            out.println("INVALID_DOCUMENT_ID");
            return;
        }

        AnalysisRequest request = new AnalysisRequest(documentId, userId);
        if (!activeAnalyses.add(request)) {
            out.println("ANALYSIS_IN_PROGRESS");
            return;
        }
        try {
            DocumentDAO.OwnedDocument document;
            AnalysisResultDAO results = new AnalysisResultDAO();
            try (Connection conn = DBConnection.getConnection(dbPassword)) {
                document = new DocumentDAO().findOwnedDocument(conn, documentId, userId);
                if (document == null) {
                    out.println("DOCUMENT_NOT_AVAILABLE");
                    return;
                }
                OptionalInt existing = results.findLatestResultId(conn, documentId, userId);
                if (existing.isPresent()) {
                    forgetResponse(request);
                    out.println("ANALYSIS_EXISTS:" + existing.getAsInt());
                    return;
                }
            }
            PendingResponse pending = findPendingResponse(request);
            if (pending != null) {
                saveAnalysis(out, dbPassword, request, pending, results);
                return;
            }
            String content = document.content();
            if (content == null || content.isBlank()) {
                out.println("DOCUMENT_NO_CONTENT");
                return;
            }
            if (content.codePointCount(0, content.length())
                    > TextDocument.MAX_ANALYSIS_CHARACTERS) {
                out.println("DOCUMENT_TOO_LONG");
                return;
            }

            String apiKey;
            try {
                apiKey = ApiConfig.getApiKey();
            } catch (IllegalStateException e) {
                out.println("ANALYSIS_NOT_CONFIGURED");
                return;
            }
            if (!ANALYSIS_SLOTS.tryAcquire()) {
                out.println("ANALYSIS_BUSY");
                return;
            }
            try {
                callAnalysis(out, dbPassword, request, content, apiKey, results);
            } finally {
                ANALYSIS_SLOTS.release();
            }
        } catch (SQLException e) {
            out.println("SERVER_ERROR");
            System.out.printf("AI 분석 DB 오류: SQLState=%s, 코드=%d, 문서=%d%n",
                e.getSQLState(), e.getErrorCode(), documentId);
        } finally {
            activeAnalyses.remove(request);
        }
    }

    private static void callAnalysis(PrintWriter out, String dbPassword, AnalysisRequest request,
            String content, String apiKey, AnalysisResultDAO results) throws SQLException {
        ApiUsageLogDAO logs = new ApiUsageLogDAO();
        String model = ApiConfig.getModel();
        long logId;
        try (Connection conn = DBConnection.getConnection(dbPassword)) {
            logId = logs.start(conn, request.userId(), request.documentId(), model);
        }

        boolean interrupted = false;
        DocumentAnalysisService.Attempt attempt;
        try {
            attempt = AnalysisServiceHolder.INSTANCE.analyze(content, apiKey, model);
        } catch (HttpTimeoutException e) {
            attempt = new DocumentAnalysisService.Attempt(model, null, "API_TIMEOUT", null);
        } catch (IOException e) {
            attempt = new DocumentAnalysisService.Attempt(model, null, "TRANSPORT_ERROR", null);
        } catch (InterruptedException e) {
            interrupted = true;
            attempt = new DocumentAnalysisService.Attempt(model, null, "INTERRUPTED", null);
        }

        try {
            if (attempt.result() == null) {
                try (Connection conn = DBConnection.getConnection(dbPassword)) {
                    logs.finish(conn, logId, attempt);
                }
                System.out.printf("AI 분석 실패: 로그=%d, 문서=%d, 상태=%s%n",
                    logId, request.documentId(), attempt.status());
                out.println("ANALYSIS_FAILED:" + attempt.status());
                return;
            }
            PendingResponse pending = new PendingResponse(logId, attempt);
            rememberResponse(request, pending);
            saveAnalysis(out, dbPassword, request, pending, results);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void saveAnalysis(PrintWriter out, String dbPassword, AnalysisRequest request,
            PendingResponse pending, AnalysisResultDAO results) throws SQLException {
        int resultId;
        try (Connection conn = DBConnection.getConnection(dbPassword)) {
            if (!pending.usageLogged) {
                new ApiUsageLogDAO().finish(conn, pending.logId, pending.attempt);
                pending.usageLogged = true;
            }
            DocumentAnalysisService.Result result = pending.attempt.result();
            resultId = results.addAnalysisResult(conn, request.documentId(), request.userId(),
                result.translation(), result.explanation(), result.summary());
            forgetResponse(request);
        }
        out.println("ANALYSIS_SAVED:" + resultId);
    }

    private static class AnalysisServiceHolder {
        private static final DocumentAnalysisService INSTANCE = new DocumentAnalysisService(
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
            URI.create("https://api.openai.com/v1/responses")
        );
    }
}
