package ui;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 로그인 토큰: 받아서 기억하고, 모든 요청에 붙이고, 만료되면 알린다 (가짜 서버). */
class ApiClientAuthTest {

    private HttpServer server;
    private ApiClient client;
    /** 받은 요청: "방식 경로 | Authorization 머리" */
    private final List<String> requests = new CopyOnWriteArrayList<>();
    /** 서버가 받아 주는 토큰 */
    private volatile String validToken = "tok-123";

    private static void reply(HttpExchange ex, int status, String json) throws IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(b);
        }
    }

    private void record(HttpExchange ex) throws IOException {
        ex.getRequestBody().readAllBytes();
        requests.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath() + " | "
                + ex.getRequestHeaders().getFirst("Authorization"));
    }

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/auth/login", ex -> {
            record(ex);
            reply(ex, 200, "{\"token\":\"tok-123\",\"username\":\"alice\"}");
        });
        server.createContext("/auth/signup", ex -> {
            record(ex);
            reply(ex, 409, "{\"error\":\"DUPLICATE_USER\",\"message\":\"이미 있는 아이디입니다: bob\"}");
        });
        server.createContext("/auth/logout", ex -> {
            record(ex);
            reply(ex, 200, "{\"logged_out\":true}");
        });
        server.createContext("/results", ex -> {
            record(ex);
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            if (auth == null || !auth.equals("Bearer " + validToken)) {
                reply(ex, 401, "{\"error\":\"LOGIN_REQUIRED\",\"message\":\"로그인이 필요합니다. 다시 로그인하세요.\"}");
            } else {
                reply(ex, 200, "[]");
            }
        });
        server.start();
        client = new ApiClient("http://localhost:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void loginRemembersTokenAndSendsIt() throws Exception {
        assertFalse(client.isLoggedIn());
        ApiClient.LoginResult r = client.login("ALICE", "password1");
        assertEquals("alice", r.username());
        assertTrue(client.isLoggedIn());
        assertEquals("alice", client.username());
        assertFalse(r.isAdmin(), "role 이 없는 응답(예전 서버)은 일반 사용자");
        assertFalse(client.isAdmin());
        assertEquals("POST /auth/login | null", requests.get(0), "로그인 요청에는 토큰이 없음");

        client.listResults("");
        assertEquals("GET /results | Bearer tok-123", requests.get(1), "이후 요청에 토큰을 붙임");
    }

    @Test
    void memoRequestsUseResultPathAndBearerToken() throws Exception {
        server.createContext("/results/42/memo", ex -> {
            record(ex);
            switch (ex.getRequestMethod()) {
                case "GET" -> reply(ex, 200, "{\"memo\":null}");
                case "PUT" -> reply(ex, 200, "{\"memo\":{\"content\":\"강의 메모\",\"updated_at\":\"test\"}}");
                case "DELETE" -> reply(ex, 200, "{\"deleted\":true}");
                default -> reply(ex, 405, "{}");
            }
        });
        client.login("alice", "password1");

        assertNull(client.getMemo(42));
        assertEquals("강의 메모", client.saveMemo(42, "강의 메모").content());
        client.deleteMemo(42);
        assertEquals(List.of("GET /results/42/memo | Bearer tok-123",
                "PUT /results/42/memo | Bearer tok-123",
                "DELETE /results/42/memo | Bearer tok-123"), requests.subList(1, requests.size()));
    }

    @Test
    void expiredTokenCallsBackOnce() throws Exception {
        AtomicInteger expired = new AtomicInteger();
        client.setOnLoginRequired(expired::incrementAndGet);
        client.login("alice", "password1");
        validToken = "server-restarted";

        ApiClient.ApiException e = assertThrows(ApiClient.ApiException.class, () -> client.listResults(""));
        assertEquals(401, e.getStatus());
        assertEquals(ApiClient.LOGIN_REQUIRED, e.getError());
        assertEquals(1, expired.get(), "로그인 화면으로 가라고 알림");
        assertFalse(client.isLoggedIn(), "토큰을 지움");
        assertNull(client.username());

        assertThrows(ApiClient.ApiException.class, () -> client.listResults(""));
        assertEquals(1, expired.get(), "로그인 전 요청의 401 로는 다시 알리지 않음");
    }

    @Test
    void logoutTellsServerAndForgets() throws Exception {
        client.login("alice", "password1");
        client.logout();
        assertEquals("POST /auth/logout | Bearer tok-123", requests.get(1));
        assertFalse(client.isLoggedIn());
        client.logout();
        assertEquals(2, requests.size(), "로그인 안 했으면 서버에 보내지 않음");
    }

    @Test
    void signupError() {
        ApiClient.ApiException e = assertThrows(ApiClient.ApiException.class,
                () -> client.signup("bob", "longenough"));
        assertEquals(409, e.getStatus());
        assertEquals("이미 있는 아이디입니다: bob", e.getMessage());
        assertFalse(client.isLoggedIn());
    }

    @Test
    void loginReadsAdminRoleAndLogoutForgetsIt() throws Exception {
        ApiClient.LoginResult r = new ApiClient.LoginResult("t", "boss", "ADMIN");
        assertTrue(r.isAdmin());
        assertFalse(new ApiClient.LoginResult("t", "bob", "USER").isAdmin());

        // 실제 응답 JSON 에서 role 을 읽는지: 로그인 주소만 관리자 응답으로 바꾼 서버
        server.removeContext("/auth/login");
        server.createContext("/auth/login", ex -> {
            record(ex);
            reply(ex, 200, "{\"token\":\"tok-admin\",\"username\":\"boss\",\"role\":\"ADMIN\"}");
        });
        assertTrue(client.login("boss", "password1").isAdmin());
        assertTrue(client.isAdmin());
        client.logout();
        assertFalse(client.isAdmin(), "로그아웃하면 관리자 표시도 지움");
    }
}
