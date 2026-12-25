package lightcone.world;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.IntSupplier;

/**
 * 村莊距離的傳播與查詢。
 *
 * <p>每個區域每個 tick 都會叫 {@code PoiManager.tick} 傳播村莊距離。沒有來源變更時，傳播本來就是空的，
 * 但所有區域仍會排在同一把全世界的鎖上。來源變更時立旗標，沒有旗標的 tick 直接返回。
 *
 * <p>查詢一定先看到已經完成的來源變更，再讀距離。沒有待傳播的變更時，多條區域執行緒可以同時讀。
 * 讀到的距離和先傳播再讀相同。
 */
public final class VillageDistances {

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final AtomicBoolean pending = new AtomicBoolean();

    /** 在獨占下改村莊來源，並記下之後要傳播。 */
    public void update(final Runnable mutation) {
        this.lock.writeLock().lock();
        try {
            mutation.run();
            this.pending.set(true);
        } finally {
            this.lock.writeLock().unlock();
        }
    }

    /** 沒有待傳播的變更時直接返回。有變更時，只有拿到寫鎖的那一次會傳播。 */
    public void tick(final Runnable propagate) {
        if (!this.pending.get()) {
            return;
        }
        this.propagate(propagate);
    }

    /**
     * 先讓已完成的來源變更傳播完，再讀距離。
     * 讀的期間若又有新的變更，會重來，所以讀到的值和傳播完成後再讀相同。
     */
    public int read(final Runnable propagate, final IntSupplier level) {
        for (;;) {
            if (this.pending.get()) {
                this.propagate(propagate);
            }
            this.lock.readLock().lock();
            try {
                if (!this.pending.get()) {
                    return level.getAsInt();
                }
            } finally {
                this.lock.readLock().unlock();
            }
        }
    }

    private void propagate(final Runnable propagate) {
        this.lock.writeLock().lock();
        try {
            if (this.pending.get()) {
                propagate.run();
                this.pending.set(false);
            }
        } finally {
            this.lock.writeLock().unlock();
        }
    }
}
