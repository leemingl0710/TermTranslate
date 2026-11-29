package Server.auth;

/** 로그인 결과: 이후 요청에 붙일 토큰과 사용자. */
public record Session(String token, User user) {
}
