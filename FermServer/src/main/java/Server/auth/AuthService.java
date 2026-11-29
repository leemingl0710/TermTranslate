package Server.auth;

import java.sql.SQLException;
import java.util.Optional;

/** 회원가입·로그인·로그아웃과 토큰 확인. */
public interface AuthService {

    /** 가입하고 바로 로그인한다. */
    Session signup(String username, String password) throws AuthException, SQLException;

    Session login(String username, String password) throws AuthException, SQLException;

    /** 토큰의 주인. 없거나 만료된 토큰이면 비어 있음. */
    Optional<User> userFor(String token);

    void logout(String token);
}
