package Server.auth;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 가입 규칙과 빈 로그인은 DB 를 열기 전에 걸러진다 (DB 없이 돈다). */
class DefaultAuthServiceTest {

    private final DefaultAuthService service = new DefaultAuthService(() -> {
        throw new AssertionError("규칙에 안 맞으면 DB 를 열면 안 됨");
    }, new TokenStore(Duration.ofHours(1)));

    @Test
    void signupRules() {
        for (String bad : new String[]{null, "", "ab", "a".repeat(31), "한글이름", "has space", "semi;colon"}) {
            AuthException e = assertThrows(AuthException.class, () -> service.signup(bad, "password1"), bad);
            assertEquals(AuthException.BAD_REQUEST, e.getType());
        }
        for (String bad : new String[]{null, "", "short7!", "x".repeat(101)}) {
            AuthException e = assertThrows(AuthException.class, () -> service.signup("mingi", bad));
            assertEquals(AuthException.BAD_REQUEST, e.getType());
            assertTrue(e.getMessage().contains("8자"));
        }
    }

    @Test
    void usernamePattern() {
        assertTrue(DefaultAuthService.USERNAME.matcher("mingi_lee.01-a").matches());
        assertFalse(DefaultAuthService.USERNAME.matcher("mi").matches());
    }

    @Test
    void roleFromDbValue() {
        assertEquals(Role.ADMIN, Role.of("ADMIN"));
        assertEquals(Role.ADMIN, Role.of(" admin "));
        assertEquals(Role.USER, Role.of("USER"));
        assertEquals(Role.USER, Role.of(null), "값이 없으면 권한이 적은 쪽");
        assertEquals(Role.USER, Role.of("superuser"), "모르는 값도 USER");
    }

    @Test
    void sessionWithoutRoleIsUser() {
        assertEquals(Role.USER, new Session("t", new User(1, "a")).role());
    }

    @Test
    void emptyLoginIsRejectedWithSameMessage() {
        AuthException e = assertThrows(AuthException.class, () -> service.login("  ", "password1"));
        assertEquals(AuthException.INVALID_LOGIN, e.getType());
        assertEquals(DefaultAuthService.INVALID_LOGIN_MESSAGE, e.getMessage());
    }
}
