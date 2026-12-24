package lightcone.region;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 同一類訊息在一段時間內只輸出一次，並記住略過了幾次。
 *
 * <p>邊界上的問題通常每個 tick 都會重複，不限制的話記錄檔會被塞滿。種類必須是固定的文字，不可以含座標之類的變數。
 */
public final class RateLimitedLog {

    private static final class Entry {
        private long next;
        private long skipped;
    }

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final long intervalNanos;

    public RateLimitedLog(final long interval, final TimeUnit unit) {
        this.intervalNanos = unit.toNanos(interval);
    }

    /** @return 可以輸出時回傳上次輸出之後略過的次數，否則回傳 -1 */
    public long acquire(final String kind) {
        return this.acquire(kind, System.nanoTime());
    }

    public long acquire(final String kind, final long now) {
        final Entry entry = this.entries.computeIfAbsent(kind, ignored -> {
            final Entry created = new Entry();
            created.next = now;
            return created;
        });
        synchronized (entry) {
            if (now - entry.next < 0L) {
                ++entry.skipped;
                return -1L;
            }
            final long skipped = entry.skipped;
            entry.next = now + this.intervalNanos;
            entry.skipped = 0L;
            return skipped;
        }
    }
}
