package ui.platform;

import org.junit.jupiter.api.Test;
import ui.ApiClient.ApiException;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 로그인 화면: 가짜 서버로 로그인·가입·오류 표시를 확인한다 (창 없이 JPanel 만). */
class LoginPageTest {

    /** alice / password1 만 맞는 가짜 서버. 가입은 bob 만 이미 있음. */
    static class FakeAuth implements AuthApi {
        final List<String> calls = new ArrayList<>();

        @Override
        public String login(String username, String password) throws ApiException {
            calls.add("login:" + username);
            if (username.equalsIgnoreCase("alice") && password.equals("password1")) {
                return "alice";     // 서버에 저장된 표기
            }
            throw new ApiException(401, "INVALID_LOGIN", "아이디 또는 비밀번호가 틀렸습니다.");
        }

        @Override
        public String signup(String username, String password) throws ApiException {
            calls.add("signup:" + username);
            if (username.equals("bob")) {
                throw new ApiException(409, "DUPLICATE_USER", "이미 있는 아이디입니다: bob");
            }
            return username;
        }
    }

    private final FakeAuth auth = new FakeAuth();
    private final List<String> loggedIn = new ArrayList<>();
    private final LoginPage page = new LoginPage(auth, Background.DIRECT, loggedIn::add);

    @Test
    void loginSuccess() {
        page.fill("ALICE", "password1", "");
        page.clickSubmit();
        assertEquals(List.of("login:ALICE"), auth.calls);
        assertEquals(List.of("alice"), loggedIn, "서버가 돌려준 아이디로 들어감");
        assertEquals("", page.idText(), "다음 사람을 위해 칸을 비움");
        assertEquals("", page.passwordText());
    }

    @Test
    void wrongPasswordShowsMessageInCard() {
        page.fill("alice", "wrong-pass", "");
        page.clickSubmit();
        assertTrue(loggedIn.isEmpty());
        assertEquals("아이디 또는 비밀번호가 틀렸습니다.", page.statusText());
        assertEquals("alice", page.idText(), "아이디는 남김");
        assertEquals("", page.passwordText(), "비밀번호는 지움");
    }

    @Test
    void emptyFieldsAreNotSent() {
        page.fill(" ", "password1", "");
        page.clickSubmit();
        assertTrue(auth.calls.isEmpty());
        assertEquals("Please enter your User ID and Password.", page.statusText());
    }

    @Test
    void switchToSignupAndBack() {
        assertFalse(page.signupMode());
        assertFalse(page.confirmVisible());
        page.clickSwitch();
        assertTrue(page.signupMode());
        assertEquals(LoginPage.SIGNUP_TITLE, page.headingText());
        assertTrue(page.confirmVisible());
        page.clickSwitch();
        assertEquals(LoginPage.LOGIN_TITLE, page.headingText());
    }

    @Test
    void signupChecksBeforeSending() {
        page.clickSwitch();
        page.fill("carol", "short", "short");
        page.clickSubmit();
        assertEquals("Password must be at least 8 characters.", page.statusText());

        page.fill("carol", "longenough", "different1");
        page.clickSubmit();
        assertEquals("Passwords do not match.", page.statusText());
        assertTrue(auth.calls.isEmpty(), "규칙에 안 맞으면 서버에 보내지 않음");

        page.fill("carol", "longenough", "longenough");
        page.clickSubmit();
        assertEquals(List.of("signup:carol"), auth.calls);
        assertEquals(List.of("carol"), loggedIn, "가입하면 바로 로그인");
        assertFalse(page.signupMode(), "다음에 돌아오면 로그인 모드");
    }

    @Test
    void duplicateSignup() {
        page.clickSwitch();
        page.fill("bob", "longenough", "longenough");
        page.clickSubmit();
        assertEquals("이미 있는 아이디입니다: bob", page.statusText());
        assertTrue(page.signupMode(), "가입 화면에 그대로");
    }

    @Test
    void resetWithMessage() {
        page.fill("alice", "x", "");
        page.reset("Your session has expired. Please sign in again.");
        assertEquals("", page.idText());
        assertEquals("Your session has expired. Please sign in again.", page.statusText());
    }
}
