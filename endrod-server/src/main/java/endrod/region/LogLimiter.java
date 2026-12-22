package endrod.region;

import java.util.concurrent.atomic.AtomicLong;

/** 限制一段時間內的紀錄數量。可以由多條執行緒同時呼叫，不會等待。 */
final class LogLimiter {

    private final int limit;
    private final long windowNanos;
    private final AtomicLong start;
    private final AtomicLong count = new AtomicLong();

    LogLimiter(final int limit, final long windowNanos) {
        this.limit = limit;
        this.windowNanos = windowNanos;
        this.start = new AtomicLong(System.nanoTime() - windowNanos);
    }

    boolean tryAcquire() {
        return this.tryAcquire(System.nanoTime());
    }

    boolean tryAcquire(final long now) {
        final long begin = this.start.get();
        if (now - begin >= this.windowNanos && this.start.compareAndSet(begin, now)) {
            this.count.set(0L);
        }
        return this.count.getAndIncrement() < this.limit;
    }
}
