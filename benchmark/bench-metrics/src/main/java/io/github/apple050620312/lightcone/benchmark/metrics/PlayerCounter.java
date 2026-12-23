package io.github.apple050620312.lightcone.benchmark.metrics;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.function.LongSupplier;

/**
 * 一位玩家從加入到離線的累計計數。
 *
 * <p>同一時間只有擁有玩家的 tick 執行緒會寫入，換 region 時由伺服器的 region 鎖保證先後順序。
 * 取樣執行緒用版本號確認讀到的欄位屬於同一個 tick，寫入端不需要等待。</p>
 */
public final class PlayerCounter {

    private static final VarHandle VERSION;

    static {
        try {
            VERSION = MethodHandles.lookup().findVarHandle(PlayerCounter.class, "version", int.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final String name;
    private final LongSupplier nanoTime;

    @SuppressWarnings("unused") // 只透過 VERSION 存取
    private int version;
    private long ticks;
    private long regionKey = RegionKeys.NONE;
    private int regionChanges;
    private double x;
    private double z;
    private long firstTickNanos;
    private boolean left;
    private long leftNanos;

    public PlayerCounter(final String name, final LongSupplier nanoTime) {
        this.name = name;
        this.nanoTime = nanoTime;
    }

    public String name() {
        return this.name;
    }

    /** 熱路徑：每位玩家每個 tick 一次。 */
    public void onTick(final long key, final double newX, final double newZ) {
        if (this.left) {
            return;
        }
        final int next = this.beginWrite();
        if (this.ticks == 0L) {
            this.firstTickNanos = this.nanoTime.getAsLong();
            this.regionKey = key;
        } else if (key != this.regionKey && key != RegionKeys.NONE) {
            this.regionKey = key;
            ++this.regionChanges;
        }
        ++this.ticks;
        this.x = newX;
        this.z = newZ;
        VERSION.setRelease(this, next);
    }

    public void onLeave() {
        if (this.left) {
            return;
        }
        final int next = this.beginWrite();
        this.left = true;
        this.leftNanos = this.nanoTime.getAsLong();
        VERSION.setRelease(this, next);
    }

    private int beginWrite() {
        final int current = (int) VERSION.getOpaque(this);
        VERSION.setOpaque(this, current + 1);
        VarHandle.storeStoreFence();
        return current + 2;
    }

    /** 取樣執行緒使用。{@code nanos} 與計數一定對應同一個時間點。 */
    Reading read() {
        for (int spins = 0; ; ++spins) {
            final int before = (int) VERSION.getAcquire(this);
            if ((before & 1) == 0) {
                final long nanos = this.nanoTime.getAsLong();
                final Reading reading = new Reading(this.ticks, this.regionKey, this.regionChanges, this.x, this.z,
                    this.firstTickNanos, this.left, this.left ? this.leftNanos : nanos);
                VarHandle.loadLoadFence();
                if ((int) VERSION.getOpaque(this) == before) {
                    return reading;
                }
            }
            if (spins < 64) {
                Thread.onSpinWait();
            } else {
                Thread.yield();
            }
        }
    }

    /** @param nanos 讀取時間；已離線時是離線時間 */
    record Reading(long ticks, long regionKey, int regionChanges, double x, double z, long firstTickNanos,
                   boolean left, long nanos) {
    }
}
