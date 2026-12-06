package Server.auth;

/**
 * 로그인 결과: 이후 요청에 붙일 토큰과 사용자, 로그인할 때의 권한.
 * 권한은 화면을 맞추는 데만 쓰고, 서버는 관리자 요청마다 DB 에서 다시 확인한다 ({@link AuthService#roleOf}).
 */
public record Session(String token, User user, Role role) {

    /** 권한을 따로 주지 않으면 USER. */
    public Session(String token, User user) {
        this(token, user, Role.USER);
    }
}
