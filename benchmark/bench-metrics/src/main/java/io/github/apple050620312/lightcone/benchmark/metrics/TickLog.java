package io.github.apple050620312.lightcone.benchmark.metrics;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 每個 region tick 結束時的紀錄。每條 tick 執行緒寫自己的環狀緩衝，互不競爭，由取樣執行緒讀出。
 *
 * <p>region 合併、分割或消失都不影響已經寫入的紀錄，因為緩衝屬於執行緒而不是 region。</p>
 */
public final class TickLog {

    static final int DEFAULT_CAPACITY = 1 << 15;

    private final int capacity;
    private final ThreadLocal<Ring> local = new ThreadLocal<>();
    private final List<Ring> rings = new CopyOnWriteArrayList<>();
    private final AtomicLong unattributed = new AtomicLong();
    private long overflowOfDeadThreads;

    public TickLog() {
        this(DEFAULT_CAPACITY);
    }

    TickLog(final int capacity) {
        if (Integer.bitCount(capacity) != 1) {
            throw new IllegalArgumentException("容量必須是 2 的次方");
        }
        this.capacity = capacity;
    }

    /** 熱路徑：每個 region 每個 tick 一次。 */
    public void record(final long key, final long endNanos, final long durationNanos) {
        Ring ring = this.local.get();
        if (ring == null) {
            ring = this.register();
        }
        ring.write(key, endNanos, durationNanos);
    }

    /** 有 tick 找不到所屬的 region。正常情況不會發生。 */
    public void recordUnattributed() {
        this.unattributed.incrementAndGet();
    }

    private Ring register() {
        final Ring ring = new Ring(this.capacity, Thread.currentThread());
        this.local.set(ring);
        this.rings.add(ring);
        return ring;
    }

    long unattributed() {
        return this.unattributed.get();
    }

    /** 因為緩衝滿了而沒有記到的 tick 數。只由取樣執行緒呼叫。 */
    long overflow() {
        long total = this.overflowOfDeadThreads;
        for (final Ring ring : this.rings) {
            total += ring.overflow();
        }
        return total;
    }

    /** 讀出目前所有紀錄。只由取樣執行緒呼叫。 */
    void drain(final Consumer consumer) {
        for (final Ring ring : this.rings) {
            final boolean dead = !ring.owner.isAlive();
            ring.drain(consumer);
            if (dead) {
                this.overflowOfDeadThreads += ring.overflow();
                this.rings.remove(ring);
            }
        }
    }

    @FunctionalInterface
    interface Consumer {

        void accept(long key, long endNanos, long durationNanos);
    }

    private static final class Ring {

        private static final int FIELDS = 3;
        private static final VarHandle HEAD;
        private static final VarHandle TAIL;
        private static final VarHandle OVERFLOW;

        static {
            try {
                final MethodHandles.Lookup lookup = MethodHandles.lookup();
                HEAD = lookup.findVarHandle(Ring.class, "head", long.class);
                TAIL = lookup.findVarHandle(Ring.class, "tail", long.class);
                OVERFLOW = lookup.findVarHandle(Ring.class, "overflow", long.class);
            } catch (final ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private final Thread owner;
        private final int capacity;
        private final long[] data;
        private long head;
        private long tail;
        private long overflow;
        private long cachedTail;

        Ring(final int capacity, final Thread owner) {
            this.capacity = capacity;
            this.data = new long[capacity * FIELDS];
            this.owner = owner;
        }

        void write(final long key, final long endNanos, final long durationNanos) {
            final long position = this.head;
            if (position - this.cachedTail >= this.capacity) {
                this.cachedTail = (long) TAIL.getAcquire(this);
                if (position - this.cachedTail >= this.capacity) {
                    OVERFLOW.setOpaque(this, this.overflow + 1L);
                    return;
                }
            }
            final int index = (int) (position & (this.capacity - 1)) * FIELDS;
            this.data[index] = key;
            this.data[index + 1] = endNanos;
            this.data[index + 2] = durationNanos;
            HEAD.setRelease(this, position + 1L);
        }

        void drain(final Consumer consumer) {
            final long end = (long) HEAD.getAcquire(this);
            for (long position = this.tail; position < end; ++position) {
                final int index = (int) (position & (this.capacity - 1)) * FIELDS;
                consumer.accept(this.data[index], this.data[index + 1], this.data[index + 2]);
            }
            TAIL.setRelease(this, end);
        }

        long overflow() {
            return (long) OVERFLOW.getOpaque(this);
        }
    }
}
