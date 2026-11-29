package Server.auth;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 로그인 토큰: 주인 찾기, 만료, 로그아웃. */
class TokenStoreTest {

    /** 테스트에서 시간을 앞으로 돌릴 수 있는 시계 */
    static final class MovableClock extends Clock {
        Instant now = Instant.parse("2026-11-29T00:00:00Z");

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private final User alice = new User(1, "alice");

    @Test
    void tokenFindsItsUser() {
        TokenStore store = new TokenStore(Duration.ofHours(12));
        String token = store.issue(alice);
        assertEquals(Optional.of(alice), store.find(token));
        assertEquals(Optional.empty(), store.find("made-up-token"));
        assertEquals(Optional.empty(), store.find(null));
        assertEquals(Optional.empty(), store.find(" "));
    }

    @Test
    void tokensAreLongAndDifferent() {
        TokenStore store = new TokenStore(Duration.ofHours(1));
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            String t = store.issue(alice);
            assertTrue(t.length() >= 40, "32바이트 무작위 → 43자");
            assertTrue(t.matches("[A-Za-z0-9_-]+"), "주소·머리에 그대로 넣을 수 있는 글자만");
            seen.add(t);
        }
        assertEquals(200, seen.size(), "같은 사용자도 로그인할 때마다 새 토큰");
    }

    @Test
    void tokenExpires() {
        MovableClock clock = new MovableClock();
        TokenStore store = new TokenStore(Duration.ofHours(12), clock);
        String token = store.issue(alice);
        clock.now = clock.now.plus(Duration.ofHours(11).plusMinutes(59));
        assertEquals(Optional.of(alice), store.find(token));
        clock.now = clock.now.plus(Duration.ofMinutes(1));
        assertEquals(Optional.empty(), store.find(token), "12시간이 지나면 다시 로그인");
    }

    @Test
    void logoutRevokesOnlyThatToken() {
        TokenStore store = new TokenStore(Duration.ofHours(1));
        String pc1 = store.issue(alice);
        String pc2 = store.issue(alice);
        store.revoke(pc1);
        store.revoke(null);
        assertEquals(Optional.empty(), store.find(pc1));
        assertEquals(Optional.of(alice), store.find(pc2), "다른 곳의 로그인은 그대로");
    }
}
