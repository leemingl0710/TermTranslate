package Server.http;

import Server.auth.Role;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** 로그인 API 와 "내 자료만" 규칙 (가짜 서비스·가짜 로그인). */
class ApiServerAuthTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @TempDir
    Path tmp;
    private HttpServer server;
    private String base;
    private ApiServerTest.FakeService fake;
    private ApiServerTest.FakeTerms terms;
    private FakeAuth auth;

    @BeforeEach
    void start() throws Exception {
        fake = new ApiServerTest.FakeService();
        auth = new FakeAuth();
        terms = new ApiServerTest.FakeTerms();
        server = ApiServer.start(0, fake, terms, auth, 1024, tmp);
        base = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private HttpResponse<String> call(String method, String path, String token, String json) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String credentials(String user, String password) {
        return "{\"username\":\"" + user + "\",\"password\":\"" + password + "\"}";
    }

    private static JsonNode json(HttpResponse<String> res) throws Exception {
        return JSON.readTree(res.body());
    }

    @Test
    void everythingButHealthAndAuthNeedsLogin() throws Exception {
        assertEquals(200, call("GET", "/health", null, null).statusCode());
        for (String[] req : new String[][]{{"GET", "/results"}, {"GET", "/results/42"}, {"DELETE", "/results/42"},
                {"POST", "/documents?filename=a.pdf"}, {"GET", "/terms"}, {"PUT", "/terms/1"}}) {
            HttpResponse<String> res = call(req[0], req[1], null, null);
            assertEquals(401, res.statusCode(), req[0] + " " + req[1]);
            assertEquals(ApiServer.LOGIN_REQUIRED, json(res).get("error").asText());
        }
        assertEquals(401, call("GET", "/results", "not-a-real-token", null).statusCode(), "가짜 토큰");
        assertEquals(null, fake.userId, "로그인 없이는 서비스까지 가지 않음");
    }

    @Test
    void loginGivesTokenThatWorks() throws Exception {
        HttpResponse<String> res = call("POST", "/auth/login", null, credentials("alice", FakeAuth.PASSWORD));
        assertEquals(200, res.statusCode());
        String token = json(res).get("token").asText();
        assertEquals("alice", json(res).get("username").asText());
        assertEquals("ADMIN", json(res).get("role").asText(), "화면을 맞추도록 권한도 알려 줌");

        assertEquals(200, call("GET", "/results", token, null).statusCode());
        assertEquals(1, fake.userId, "토큰의 주인(alice=1번) 기준으로 조회");
    }

    @Test
    void wrongLoginIsOneMessage() throws Exception {
        HttpResponse<String> wrongPw = call("POST", "/auth/login", null, credentials("alice", "nope-nope"));
        HttpResponse<String> noUser = call("POST", "/auth/login", null, credentials("nobody", "nope-nope"));
        assertEquals(401, wrongPw.statusCode());
        assertEquals(401, noUser.statusCode());
        assertEquals("INVALID_LOGIN", json(wrongPw).get("error").asText());
        assertEquals(json(wrongPw).get("message"), json(noUser).get("message"), "아이디가 있는지 알 수 없게");

        assertEquals(400, call("POST", "/auth/login", null, "not json").statusCode());
        assertEquals(400, call("POST", "/auth/login", null, "").statusCode());
        assertEquals(405, call("GET", "/auth/login", null, null).statusCode());
    }

    @Test
    void signupThenUse() throws Exception {
        HttpResponse<String> res = call("POST", "/auth/signup", null, credentials("carol", "carolpass"));
        assertEquals(201, res.statusCode());
        String token = json(res).get("token").asText();
        assertEquals("USER", json(res).get("role").asText(), "새로 가입하면 일반 사용자");
        assertEquals(200, call("GET", "/results", token, null).statusCode());

        assertEquals(409, call("POST", "/auth/signup", null, credentials("carol", "another1")).statusCode());
        HttpResponse<String> bad = call("POST", "/auth/signup", null, credentials("dave", "short"));
        assertEquals(400, bad.statusCode());
        assertEquals("BAD_REQUEST", json(bad).get("error").asText());
    }

    @Test
    void cannotSeeOrDeleteSomeoneElsesResult() throws Exception {
        String alice = auth.tokenFor("alice");
        String bob = auth.tokenFor("bob");
        assertEquals(404, call("GET", "/results/42", bob, null).statusCode(), "bob 은 alice 의 42번을 못 봄");
        assertEquals(2, fake.userId);
        assertEquals(404, call("DELETE", "/results/42", bob, null).statusCode(), "지울 수도 없음");
        assertEquals(null, fake.deletedId);

        assertEquals(200, call("GET", "/results/42", alice, null).statusCode());
        assertEquals(200, call("DELETE", "/results/42", alice, null).statusCode());
        assertEquals(42, fake.deletedId);
    }

    @Test
    void uploadIsSavedForTokenOwner() throws Exception {
        String bob = auth.tokenFor("bob");
        assertEquals(201, call("POST", "/documents?filename=a.pdf", bob, "%PDF").statusCode());
        assertEquals(2, fake.userId, "bob 의 자료로 저장");
    }

    @Test
    void logoutKillsToken() throws Exception {
        String token = auth.tokenFor("alice");
        String other = auth.tokenFor("alice");
        assertEquals(200, call("POST", "/auth/logout", token, null).statusCode());
        assertEquals(401, call("GET", "/results", token, null).statusCode());
        assertEquals(200, call("GET", "/results", other, null).statusCode(), "다른 로그인은 그대로");
        assertEquals(200, call("POST", "/auth/logout", null, null).statusCode(), "토큰 없이 로그아웃해도 오류 아님");
        assertNotEquals(token, other);
    }

    @Test
    void onlyAdminCanChangeTerms() throws Exception {
        String bob = auth.tokenFor("bob");   // 일반 사용자
        assertEquals("USER", json(call("POST", "/auth/login", null, credentials("bob", FakeAuth.PASSWORD)))
                .get("role").asText());
        assertEquals(200, call("GET", "/terms", bob, null).statusCode(), "검색은 누구나");

        for (String[] req : new String[][]{{"POST", "/terms", "{\"korean\":\"변형률\"}"},
                {"PUT", "/terms/1", "{\"korean\":\"응력\",\"english\":\"x\"}"},
                {"POST", "/terms/2/approve", null}, {"DELETE", "/terms/1", null}}) {
            HttpResponse<String> res = call(req[0], req[1], bob, req[2]);
            assertEquals(403, res.statusCode(), req[0] + " " + req[1]);
            assertEquals(ApiServer.FORBIDDEN, json(res).get("error").asText());
            assertEquals(ApiServer.ADMIN_ONLY_MESSAGE, json(res).get("message").asText());
        }
        assertEquals(2, terms.rows.size(), "아무것도 바뀌지 않음");
        assertEquals("stress", terms.rows.get(0).english());
        assertEquals(false, terms.rows.get(1).verified());
        assertEquals(401, call("POST", "/terms", null, "{\"korean\":\"변형률\"}").statusCode(),
                "로그인 확인이 먼저");

        String alice = auth.tokenFor("alice");   // 관리자
        assertEquals(201, call("POST", "/terms", alice, "{\"korean\":\"변형률\"}").statusCode());
        assertEquals(200, call("POST", "/terms/2/approve", alice, null).statusCode());
        assertEquals(200, call("DELETE", "/terms/3", alice, null).statusCode());
    }

    @Test
    void roleChangeAppliesWithoutRelogin() throws Exception {
        String bob = auth.tokenFor("bob");
        assertEquals(403, call("DELETE", "/terms/1", bob, null).statusCode());
        auth.setRole("bob", Role.ADMIN);     // 운영자가 DB 에서 올림
        assertEquals(200, call("DELETE", "/terms/1", bob, null).statusCode(), "같은 토큰으로 바로");
        auth.setRole("bob", Role.USER);      // 다시 내림
        assertEquals(403, call("DELETE", "/terms/2", bob, null).statusCode());
    }
}
