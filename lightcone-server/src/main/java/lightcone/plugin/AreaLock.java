package lightcone.plugin;

import ca.spottedleaf.concurrentutil.lock.ReentrantAreaLock;
import ca.spottedleaf.moonrise.common.util.TickThread;

/** 區塊系統的區域鎖，另外記住 tick 執行緒目前持有幾把：協調器查不到這種鎖的擁有者，持有時不可以等待別的區域。 */
public final class AreaLock {

    /**
     * 外掛會直接讀 {@code ChunkTaskScheduler.schedulingLockArea}，編譯時記下的型別是 {@link ReentrantAreaLock}。
     *
     * <p>JVM 找欄位時名稱與型別都要相同，子類別裡找不到就往父類別找，所以原本型別的欄位放在這裡，子類別裡同名的是 {@link AreaLock}。
     */
    public abstract static class SchedulingField {

        public ReentrantAreaLock schedulingLockArea;
    }

    /** 和 {@link SchedulingField} 相同，給 {@code ChunkHolderManager.ticketLockArea} 用。 */
    public abstract static class TicketField {

        public ReentrantAreaLock ticketLockArea;
    }

    public final int coordinateShift;
    private final ReentrantAreaLock lock;

    public AreaLock(final int coordinateShift) {
        this.coordinateShift = coordinateShift;
        this.lock = new ReentrantAreaLock(coordinateShift);
    }

    /** 外掛直接使用的鎖，和包裝過的是同一把，只是不計數。 */
    public ReentrantAreaLock original() {
        return this.lock;
    }

    private static ReentrantAreaLock.Node locked(final ReentrantAreaLock.Node node) {
        if (Thread.currentThread() instanceof TickThread thread) {
            ++thread.lightcone$plugins.areaLocks;
        }
        return node;
    }

    public ReentrantAreaLock.Node lock(final int x, final int z) {
        return locked(this.lock.lock(x, z));
    }

    public ReentrantAreaLock.Node lock(final int centerX, final int centerZ, final int radius) {
        return locked(this.lock.lock(centerX, centerZ, radius));
    }

    public ReentrantAreaLock.Node lock(final int fromX, final int fromZ, final int toX, final int toZ) {
        return locked(this.lock.lock(fromX, fromZ, toX, toZ));
    }

    public void unlock(final ReentrantAreaLock.Node node) {
        this.lock.unlock(node);
        if (Thread.currentThread() instanceof TickThread thread) {
            --thread.lightcone$plugins.areaLocks;
        }
    }

    public boolean isHeldByCurrentThread(final int x, final int z) {
        return this.lock.isHeldByCurrentThread(x, z);
    }

    public boolean isHeldByCurrentThread(final int centerX, final int centerZ, final int radius) {
        return this.lock.isHeldByCurrentThread(centerX, centerZ, radius);
    }

    public boolean isHeldByCurrentThread(final int fromX, final int fromZ, final int toX, final int toZ) {
        return this.lock.isHeldByCurrentThread(fromX, fromZ, toX, toZ);
    }
}
