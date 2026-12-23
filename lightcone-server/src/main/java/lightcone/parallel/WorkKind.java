package lightcone.parallel;

/**
 * 一種工作的成本估計，依實測持續修正。
 *
 * <p>可由多個區域共用。若同一種工作在不同區域的單項成本差很多，應讓各區域各自持有一份。
 */
public final class WorkKind {

    private static final double WEIGHT = 1.0 / 8;
    private static final double MAX_GROWTH = 8;

    private final String name;
    private volatile double nanosPerItem;

    public WorkKind(String name, double initialNanosPerItem) {
        if (!(initialNanosPerItem > 0) || Double.isInfinite(initialNanosPerItem)) {
            throw new IllegalArgumentException("單項成本必須是正數：" + initialNanosPerItem);
        }
        this.name = name;
        this.nanosPerItem = initialNanosPerItem;
    }

    public double estimatedNanosPerItem() {
        return nanosPerItem;
    }

    /** 同時更新時可能遺失其中一筆，只影響估計速度，不影響計算結果。 */
    void record(long nanos, int count) {
        double current = nanosPerItem;
        // 執行緒被作業系統換出時會量到離譜的耗時，因此限制單次能拉高的幅度。
        double sample = Math.min((double) nanos / count, current * MAX_GROWTH);
        nanosPerItem = Math.max(1.0, current + (sample - current) * WEIGHT);
    }

    @Override
    public String toString() {
        return name + " (" + nanosPerItem + " ns)";
    }
}
