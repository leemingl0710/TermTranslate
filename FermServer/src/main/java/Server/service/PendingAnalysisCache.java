package Server.service;

import Server.extract.Item;
import Server.translate.Translation;
import Server.usage.UsageSession;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

/**
 * 번역(LLM)까지 끝났는데 DB 저장(4단계)에서 실패한 분석을 잠깐 보관한다.
 * 같은 사용자가 같은 파일(내용의 SHA-256 이 같음)을 다시 올리면 추출·번역을 다시 하지 않고
 * 보관한 결과로 저장만 다시 시도한다 (LLM 비용·시간 절약).
 *
 * <p>서버 메모리에만 있으므로 서버를 다시 켜면 사라지고, 여러 서버끼리 나눠 쓰지 않는다.
 * {@link #TTL} 이 지나거나 {@link #MAX_ENTRIES} 를 넘어 가장 오래된 것부터 밀려나면 다시 LLM 을 부른다.
 * 여러 요청 스레드가 함께 쓰므로 모든 메서드는 synchronized.
 */
public final class PendingAnalysisCache {

    /** 보관 시간 */
    public static final Duration TTL = Duration.ofMinutes(10);
    /** 최대 보관 개수. 넘으면 가장 먼저 넣은 것을 지운다. */
    public static final int MAX_ENTRIES = 64;

    /**
     * 보관한 추출 결과와 번역 결과.
     * session: 그 번역 때의 LLM 사용량 기록. 다시 저장에 성공하면 그 기록을 새 문서에 잇는다 (없으면 null).
     */
    public record Entry(List<Item> items, Translation translation, UsageSession session) {
        public Entry {
            items = List.copyOf(items);
        }

        public Entry(List<Item> items, Translation translation) {
            this(items, translation, null);
        }
    }

    private record Key(int userId, String sha256) {
    }

    private record Stored(Entry entry, Instant expiresAt) {
    }

    private final Clock clock;
    private final Duration ttl;
    private final int maxEntries;
    /** 넣은 순서대로 (가장 오래된 것이 맨 앞) */
    private final LinkedHashMap<Key, Stored> entries = new LinkedHashMap<>();

    public PendingAnalysisCache() {
        this(Clock.systemUTC(), TTL, MAX_ENTRIES);
    }

    /** 테스트용: 시계와 한도를 바꿔 끼운다. */
    PendingAnalysisCache(Clock clock, Duration ttl, int maxEntries) {
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries 는 1 이상");
        }
        this.clock = clock;
        this.ttl = ttl;
        this.maxEntries = maxEntries;
    }

    /** 이 사용자가 같은 파일로 보관해 둔 결과. 없거나 만료됐으면 비어 있음. */
    public synchronized Optional<Entry> find(int userId, String sha256) {
        purgeExpired();
        Stored s = entries.get(new Key(userId, sha256));
        return s == null ? Optional.empty() : Optional.of(s.entry());
    }

    /** 저장에 실패한 결과를 보관한다. 같은 키가 있으면 새로 넣은 것으로 바꾼다. */
    public synchronized void put(int userId, String sha256, Entry entry) {
        purgeExpired();
        Key key = new Key(userId, sha256);
        entries.remove(key);   // 다시 넣으면 순서도 맨 뒤로
        entries.put(key, new Stored(entry, clock.instant().plus(ttl)));
        Iterator<Key> oldest = entries.keySet().iterator();
        while (entries.size() > maxEntries) {
            oldest.next();
            oldest.remove();
        }
    }

    /** 저장에 성공하면 지운다. */
    public synchronized void remove(int userId, String sha256) {
        entries.remove(new Key(userId, sha256));
    }

    /** 지금 보관 중인 개수 (만료된 것 제외) */
    public synchronized int size() {
        purgeExpired();
        return entries.size();
    }

    private void purgeExpired() {
        Instant now = clock.instant();
        entries.values().removeIf(s -> !now.isBefore(s.expiresAt()));
    }
}
