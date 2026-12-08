package Server.auth;

import Server.db.PasswordHasher;
import Server.db.UserDao;
import Server.service.DefaultAnalysisService.ConnectionFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * DB 의 users 테이블로 회원가입·로그인을 처리하고, 토큰은 {@link TokenStore} 에 둔다.
 *
 * <p>규칙: 아이디 3~30자 (영문·숫자·_ . -), 비밀번호 8~100자 (가입할 때만 검사).
 * 로그인 실패는 아이디가 없든 비밀번호가 틀리든 같은 문장으로 알린다 (어떤 아이디가 있는지 알 수 없게).
 */
public final class DefaultAuthService implements AuthService {

    static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_.\\-]{3,30}");
    static final int MIN_PASSWORD = 8;
    static final int MAX_PASSWORD = 100;
    static final String INVALID_LOGIN_MESSAGE = "아이디 또는 비밀번호가 틀렸습니다.";

    /** 없는 아이디로 로그인해도 해시 계산 시간을 똑같이 쓰려고 비교하는 값 */
    private static final String DUMMY_HASH = PasswordHasher.hash("dummy-password-for-timing");

    private final ConnectionFactory db;
    private final TokenStore tokens;

    public DefaultAuthService(ConnectionFactory db, TokenStore tokens) {
        this.db = db;
        this.tokens = tokens;
    }

    @Override
    public Session signup(String username, String password) throws AuthException, SQLException {
        String name = username == null ? "" : username.strip();
        if (!USERNAME.matcher(name).matches()) {
            throw new AuthException(AuthException.BAD_REQUEST,
                    "아이디는 3~30자의 영문·숫자·_ . - 만 쓸 수 있습니다.");
        }
        if (password == null || password.length() < MIN_PASSWORD || password.length() > MAX_PASSWORD) {
            throw new AuthException(AuthException.BAD_REQUEST,
                    "비밀번호는 " + MIN_PASSWORD + "자 이상이어야 합니다.");
        }
        try (Connection conn = db.open()) {
            if (!UserDao.create(conn, name, password)) {
                throw new AuthException(AuthException.DUPLICATE_USER, "이미 있는 아이디입니다: " + name);
            }
            UserDao.Account account = UserDao.findAccount(conn, name)
                    .orElseThrow(() -> new SQLException("방금 만든 사용자를 찾지 못했습니다: " + name));
            return open(account);
        }
    }

    @Override
    public Session login(String username, String password) throws AuthException, SQLException {
        String name = username == null ? "" : username.strip();
        String pw = password == null ? "" : password;
        Optional<UserDao.Account> account = Optional.empty();
        if (!name.isEmpty()) {
            try (Connection conn = db.open()) {
                account = UserDao.findAccount(conn, name);
            }
        }
        boolean ok = PasswordHasher.verify(pw, account.map(UserDao.Account::passwordHash).orElse(DUMMY_HASH));
        if (account.isEmpty() || !ok || pw.isEmpty()) {
            throw new AuthException(AuthException.INVALID_LOGIN, INVALID_LOGIN_MESSAGE);
        }
        return open(account.get());
    }

    private Session open(UserDao.Account account) {
        User user = new User(account.userId(), account.username());
        return new Session(tokens.issue(user), user, Role.of(account.role()));
    }

    @Override
    public Role roleOf(User user) throws SQLException {
        try (Connection conn = db.open()) {
            return UserDao.findRole(conn, user.userId()).map(Role::of).orElse(Role.USER);
        }
    }

    @Override
    public Optional<User> userFor(String token) {
        return tokens.find(token);
    }

    @Override
    public void logout(String token) {
        tokens.revoke(token);
    }
}
