package lightcone.audit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** 插入到伺服器程式碼的呼叫都會進到這裡。 */
public final class Auditor {

    private static final int MAX_PARENTS = 8;
    private static final ThreadLocal<ThreadState> OTHER_THREADS = ThreadLocal.withInitial(() -> new ThreadState(Thread.currentThread()));
    /** 區域到正在執行它的執行緒。由排程器的進出點維護，不使用伺服器的擁有權判斷。 */
    private static final Map<Object, ThreadState> RUNNERS = new ConcurrentHashMap<>();
    private static final Object[] LOCKS = new Object[1024];
    static final LongAdder CHECKS = new LongAdder();
    static final LongAdder UNITS = new LongAdder();
    static final LongAdder ERRORS = new LongAdder();

    static {
        for (int i = 0; i < LOCKS.length; ++i) {
            LOCKS[i] = new Object();
        }
    }

    private static WorldModel model;
    private static Report report;

    private Auditor() {}

    static void install(final WorldModel model, final Report report) {
        Auditor.report = report;
        Auditor.model = model;
    }

    static ThreadState state() {
        final Thread thread = Thread.currentThread();
        if (!(thread instanceof StateHolder holder)) {
            return OTHER_THREADS.get();
        }
        ThreadState state = (ThreadState)holder.audit$state();
        if (state == null) {
            state = new ThreadState(thread);
            holder.audit$state(state);
        }
        return state;
    }

    // ───── 寫入與讀取 ─────

    /** 寫入 {@code target} 的欄位、陣列或集合之前。 */
    public static void write(final Object target, final int site) {
        final Tracked root = root(target);
        if (root == null) {
            return;
        }
        final ThreadState state = state();
        final Object stamp = root.audit$stamp();
        // 同一個工作單位內已經檢查過
        if (stamp != null && (stamp == state.stamp || stamp == state.loose) && state.phase == 0) {
            return;
        }
        if (!state.checking) {
            check(state, root, site, true);
        }
    }

    public static void read(final Object target, final int site) {
        final Tracked root = root(target);
        if (root != null) {
            final ThreadState state = state();
            if ((state.stamp == null || root.audit$stamp() != state.stamp) && !state.checking) {
                check(state, root, site, false);
            }
        }
    }

    /** 把從屬物件記到擁有者名下。 */
    public static void link(final Object owner, final Object value) {
        if (value instanceof Tracked child && owner != value) {
            child.audit$parent(owner);
        }
    }

    private static Tracked root(final Object target) {
        if (!(target instanceof Tracked tracked)) {
            return null;
        }
        for (int i = 0; i < MAX_PARENTS; ++i) {
            if (!(tracked.audit$parent() instanceof Tracked parent)) {
                return tracked;
            }
            tracked = parent;
        }
        return null;
    }

    private static void check(final ThreadState state, final Tracked root, final int site, final boolean write) {
        final WorldModel model = Auditor.model;
        if (model == null || state.checking) {
            return;
        }
        state.checking = true;
        try {
            CHECKS.increment();
            if (model.isLoose(root)) {
                if (write) {
                    final Stamp other = swap(root, state.loose);
                    if (isConflict(state, other)) {
                        report.add(Violation.SIMULTANEOUS, site, state, other.state, root, model);
                    }
                }
                return;
            }
            if (!model.isLive(root) || model.ownsEverything(state.thread)) {
                return;
            }
            if (!write) {
                if (state.phase == 0 && state.lockDepth == 0 && !owns(model, state, root)) {
                    report.add(Violation.READ, site, state, null, root, model);
                }
                return;
            }
            int kinds = 0;
            ThreadState other = null;
            if (state.phase != 0) {
                kinds |= Violation.PHASE;
            }
            if (state.lockDepth == 0 && !owns(model, state, root)) {
                kinds |= Violation.OWNER;
            }
            final Object region = model.regionOf(root);
            final ThreadState runner = region == null ? null : RUNNERS.get(region);
            if (runner != null && runner != state && !(state.home != null && model.belongsTo(root, state.home))) {
                if (runner.phase != 0) {
                    kinds |= Violation.PHASE;
                }
                final String parked = runner.parked;
                if (parked == null) {
                    kinds |= Violation.REGION_BUSY;
                    other = runner;
                } else if (parked.equals("QUEUED")) {
                    kinds |= Violation.NOTIFYING;
                    other = runner;
                } else if (!runner.isParkedClean()) {
                    kinds |= Violation.HALFWAY;
                    other = runner;
                }
            }
            // 違規的寫入不留下紀錄，同一個工作單位內其他位置的違規才不會被略過
            final Stamp last = swap(root, kinds == 0 ? state.stamp : null);
            if (isConflict(state, last)) {
                kinds |= Violation.SIMULTANEOUS;
                other = last.state;
            }
            if (kinds != 0) {
                report.add(kinds, site, state, other, root, model);
            }
        } catch (final Throwable thr) {
            ERRORS.increment();
            report.internalError(thr);
        } finally {
            state.checking = false;
        }
    }

    private static boolean owns(final WorldModel model, final ThreadState state, final Object root) {
        if (state.home != null && model.belongsTo(root, state.home)) {
            return true;
        }
        for (int i = 0; i < state.granted.size(); ++i) {
            if (model.belongsTo(root, state.granted.get(i))) {
                return true;
            }
        }
        final ThreadState.Access current = model.currentRegion();
        return current != null && model.belongsTo(root, current);
    }

    private static boolean isConflict(final ThreadState state, final Stamp last) {
        return last != null && last.state != state && last.active && last.state.parked == null;
    }

    /** 回傳前一個寫入者。不在工作單位內的執行緒不留下紀錄，否則之後會被當成檢查過。 */
    private static Stamp swap(final Tracked root, final Stamp stamp) {
        synchronized (LOCKS[System.identityHashCode(root) & (LOCKS.length - 1)]) {
            final Stamp last = (Stamp)root.audit$stamp();
            if (stamp != null) {
                root.audit$stamp(stamp);
            }
            return last;
        }
    }

    // ───── 排程器 ─────

    /** 開始或結束一次 tick，包含不屬於任何區域的全域工作。 */
    public static void tickTask(final Object task) {
        final ThreadState state = state();
        if (task != null) {
            UNITS.increment();
            state.beginUnit();
        } else {
            state.endUnit();
        }
    }

    public static void tickingRegion(final Object region) {
        final ThreadState state = state();
        if (region != null) {
            state.home = model == null ? null : model.currentRegion();
            RUNNERS.put(region, state);
        } else {
            state.endUnit();
            if (state.home != null) {
                RUNNERS.remove(state.home.region(), state);
                state.home = null;
            }
        }
    }

    /** 區域執行緒進入平行計算；之後連它自己也不可以寫入。 */
    public static void phaseEnter() {
        final ThreadState state = state();
        state.phase = state.phase + 1;
    }

    public static void phaseExit() {
        final ThreadState state = state();
        state.phase = state.phase - 1;
    }

    /** 合併與分割會搬動多個沒有在執行的區域。 */
    public static void lockEnter() {
        state().enterLock();
    }

    public static void lockExit() {
        final ThreadState state = state();
        if (state.lockDepth > 0) {
            state.exitLock();
        }
    }

    /** 物件離開區域，接下來可以由別的區域接手。 */
    public static void released(final Object target) {
        if (target instanceof Tracked tracked) {
            swapOut(tracked);
        }
        state().renewLoose();
    }

    private static void swapOut(final Tracked root) {
        synchronized (LOCKS[System.identityHashCode(root) & (LOCKS.length - 1)]) {
            root.audit$stamp(null);
        }
    }

    /** 把工作交給別的執行緒。 */
    public static void published() {
        state().renewLoose();
    }

    // ───── 外掛協調器 ─────

    /** 開始等待權杖或獨占，期間別人可能存取這條執行緒的區域。 */
    public static void parkEnter(final Object why) {
        state().parked = String.valueOf(why);
    }

    public static void parkExit() {
        final ThreadState state = state();
        state.parked = null;
        state.renewStamp();
    }

    /** 持有獨占時換到別的區域。 */
    public static void switched() {
        final ThreadState state = state();
        final ThreadState.Access access = model == null ? null : model.currentRegion();
        if (access != null && !access.equals(state.home) && !state.granted.contains(access)) {
            state.granted.add(access);
        }
    }

    /** 歸還獨占。 */
    public static void unitEnd() {
        final ThreadState state = state();
        if (!state.granted.isEmpty()) {
            state.granted.clear();
            state.renewStamp();
        }
    }
}
