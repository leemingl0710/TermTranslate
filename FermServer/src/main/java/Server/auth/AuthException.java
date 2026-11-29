package Server.auth;

/** 회원가입·로그인 실패. type 은 HTTP 응답의 error 값이 된다. */
public class AuthException extends Exception {

    /** 아이디·비밀번호 규칙에 맞지 않음 (400) */
    public static final String BAD_REQUEST = "BAD_REQUEST";
    /** 이미 있는 아이디 (409) */
    public static final String DUPLICATE_USER = "DUPLICATE_USER";
    /** 아이디나 비밀번호가 틀림 (401) */
    public static final String INVALID_LOGIN = "INVALID_LOGIN";

    private final String type;

    public AuthException(String type, String message) {
        super(message);
        this.type = type;
    }

    public String getType() {
        return type;
    }
}
