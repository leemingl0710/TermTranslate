package Server.service;

import Server.extract.Item;
import Server.translate.Translation;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PendingAnalysisCacheTest {

    /** 테스트에서 시간을 직접 흘리는 시계 */
    private static final class FakeClock extends Clock {
        Instant now = Instant.parse("2026-12-01T00:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static PendingAnalysisCache.Entry entry(String summary) {
        return new PendingAnalysisCache.Entry(
                List.of(new Item("a.pdf", "pdf", 1, Item.Origin.TEXT, "응력", List.of(), null)),
                new Translation(null, null, summary, null, List.of()));
    }

    @Test
    void expiresAfterTtl() {
        FakeClock clock = new FakeClock();
        PendingAnalysisCache cache = new PendingAnalysisCache(clock, Duration.ofMinutes(10), 64);
        cache.put(1, "h", entry("s"));

        clock.now = clock.now.plus(Duration.ofMinutes(9).plusSeconds(59));
        assertEquals("s", cache.find(1, "h").orElseThrow().translation().summary());

        clock.now = clock.now.plusSeconds(1);
        assertTrue(cache.find(1, "h").isEmpty(), "10분이 지나면 사라진다");
        assertEquals(0, cache.size());
    }

    @Test
    void evictsOldestWhenFull() {
        PendingAnalysisCache cache = new PendingAnalysisCache(new FakeClock(), Duration.ofMinutes(10), 2);
        cache.put(1, "a", entry("a"));
        cache.put(1, "b", entry("b"));
        cache.put(1, "c", entry("c"));

        assertEquals(2, cache.size());
        assertTrue(cache.find(1, "a").isEmpty(), "가장 먼저 넣은 것이 밀려난다");
        assertTrue(cache.find(1, "b").isPresent());
        assertTrue(cache.find(1, "c").isPresent());
    }

    @Test
    void reputMovesEntryToNewest() {
        PendingAnalysisCache cache = new PendingAnalysisCache(new FakeClock(), Duration.ofMinutes(10), 2);
        cache.put(1, "a", entry("a"));
        cache.put(1, "b", entry("b"));
        cache.put(1, "a", entry("a2"));
        cache.put(1, "c", entry("c"));

        assertTrue(cache.find(1, "b").isEmpty());
        assertEquals("a2", cache.find(1, "a").orElseThrow().translation().summary());
    }

    @Test
    void removeDeletesEntry() {
        PendingAnalysisCache cache = new PendingAnalysisCache();
        cache.put(1, "h", entry("s"));
        cache.remove(1, "h");
        assertTrue(cache.find(1, "h").isEmpty());
    }

    @Test
    void separatedPerUser() {
        PendingAnalysisCache cache = new PendingAnalysisCache();
        cache.put(1, "h", entry("s"));
        assertFalse(cache.find(2, "h").isPresent(), "다른 사용자는 같은 파일이어도 못 쓴다");
        assertTrue(cache.find(1, "h").isPresent());
        cache.remove(2, "h");
        assertTrue(cache.find(1, "h").isPresent(), "다른 사용자의 저장 성공은 지우지 않는다");
    }
}
