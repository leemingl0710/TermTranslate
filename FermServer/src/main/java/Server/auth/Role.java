package Server.auth;

import java.util.Locale;

/**
 * 사용자 권한 (users.role). 가입하면 모두 USER 이고, ADMIN 은 DB 운영자가 직접 바꾼다
 * ({@code UPDATE users SET role = 'ADMIN' WHERE user_id = ...}). 앱에는 권한을 바꾸는 기능이 없다.
 * ADMIN 만 용어 사전을 추가·수정·삭제·승인할 수 있다.
 */
public enum Role {
    USER, ADMIN;

    /** DB 값을 읽는다. 비었거나 모르는 값이면 권한이 적은 USER 로 본다. */
    public static Role of(String value) {
        if (value == null) {
            return USER;
        }
        try {
            return valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return USER;
        }
    }
}
