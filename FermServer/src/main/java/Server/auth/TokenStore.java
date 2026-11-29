package Server.auth;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 로그인 토큰을 서버 메모리에 보관한다 (토큰 → 사용자, 만료 시각).
 * 서버를 다시 켜면 모두 사라져 다시 로그인해야 한다. 여러 요청 스레드가 함께 쓴다.
 */
public final class TokenStore {

    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private record Entry(User user, Instant expiresAt) {
    }

    private final Map<String, Entry> tokens = new ConcurrentHashMap<>();
    private final Duration ttl;
    private final Clock clock;

    public TokenStore(Duration ttl) {
        this(ttl, Clock.systemUTC());
    }

    /** clock 은 테스트에서 시간을 움직이려고 받는다. */
    TokenStore(Duration ttl, Clock clock) {
        this.ttl = ttl;
        this.clock = clock;
    }

    /** 추측할 수 없는 새 토큰을 만들어 사용자에게 준다. */
    public String issue(User user) {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        tokens.put(token, new Entry(user, clock.instant().plus(ttl)));
        removeExpired();
        return token;
    }

    public Optional<User> find(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        Entry e = tokens.get(token);
        if (e == null) {
            return Optional.empty();
        }
        if (!clock.instant().isBefore(e.expiresAt())) {
            tokens.remove(token);
            return Optional.empty();
        }
        return Optional.of(e.user());
    }

    public void revoke(String token) {
        if (token != null) {
            tokens.remove(token);
        }
    }

    /** 만료된 토큰을 정리한다 (새 토큰을 줄 때마다). */
    private void removeExpired() {
        Instant now = clock.instant();
        tokens.values().removeIf(e -> !now.isBefore(e.expiresAt()));
    }
}
