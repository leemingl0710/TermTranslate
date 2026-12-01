package Server.http;

import Server.auth.AuthException;
import Server.auth.AuthService;
import Server.auth.Role;
import Server.auth.Session;
import Server.auth.TokenStore;
import Server.auth.User;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DB 없는 로그인: 메모리에 사용자를 두고 진짜 TokenStore 로 토큰을 준다.
 * 처음부터 alice(1번, 관리자), bob(2번, 일반 사용자) 이 있고 비밀번호는 둘 다 {@link #PASSWORD}.
 * 권한은 DB 처럼 따로 두고 {@link #setRole} 로 바꾼다 (로그인을 다시 하지 않아도 다음 요청부터 적용되는지 확인용).
 */
final class FakeAuth implements AuthService {

    static final String PASSWORD = "password1";

    private final Map<String, User> users = new ConcurrentHashMap<>();
    private final Map<String, String> passwords = new ConcurrentHashMap<>();
    /** user_id → 권한 (DB 의 users.role 대신). 없으면 USER */
    private final Map<Integer, Role> roles = new ConcurrentHashMap<>();
    private final TokenStore tokens = new TokenStore(Duration.ofHours(1));

    FakeAuth() {
        add(new User(1, "alice"));
        add(new User(2, "bob"));
        roles.put(1, Role.ADMIN);
    }

    /** 운영자가 DB 에서 권한을 바꾸는 것과 같다. */
    void setRole(String username, Role role) {
        roles.put(users.get(username).userId(), role);
    }

    private void add(User u) {
        users.put(u.username(), u);
        passwords.put(u.username(), PASSWORD);
    }

    /** 테스트에서 바로 쓸 토큰 */
    String tokenFor(String username) {
        return tokens.issue(users.get(username));
    }

    @Override
    public Session signup(String username, String password) throws AuthException {
        if (username == null || username.isBlank() || password == null || password.length() < 8) {
            throw new AuthException(AuthException.BAD_REQUEST, "규칙에 맞지 않습니다.");
        }
        if (users.containsKey(username)) {
            throw new AuthException(AuthException.DUPLICATE_USER, "이미 있는 아이디입니다: " + username);
        }
        add(new User(users.size() + 1, username));
        passwords.put(username, password);
        return login(username, password);
    }

    @Override
    public Session login(String username, String password) throws AuthException {
        User u = users.get(username);
        if (u == null || !passwords.get(username).equals(password)) {
            throw new AuthException(AuthException.INVALID_LOGIN, "아이디 또는 비밀번호가 틀렸습니다.");
        }
        return new Session(tokens.issue(u), u, roleOf(u));
    }

    @Override
    public Optional<User> userFor(String token) {
        return tokens.find(token);
    }

    @Override
    public Role roleOf(User user) {
        return roles.getOrDefault(user.userId(), Role.USER);
    }

    @Override
    public void logout(String token) {
        tokens.revoke(token);
    }
}
