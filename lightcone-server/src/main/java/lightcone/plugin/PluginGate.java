package lightcone.plugin;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.AbstractQueuedSynchronizer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongPredicate;
import java.util.function.Supplier;

/**
 * 協調沒有標示支援區域執行緒的外掛。
 *
 * <p>有兩種權利。<b>權杖</b>：同一時間只有一條執行緒在跑這類外掛的程式碼。<b>獨占</b>：其他區域全部停住，
 * 持有者可以存取任何區域。持有獨占的人一定同時持有權杖。
 *
 * <p>取得獨占時，其他執行緒會停在工作單位之間，或停在等權杖通知外掛的地方；之後就不再前進，所以處理函式看到的世界
 * 前後一致。等權杖的執行緒可能操作做到一半，但伺服器在通知外掛時本來就允許外掛改世界，獨占者可以直接存取它的區域。
 * 唯一的例外是互相卡在鎖上，這時只能讓另一邊先走。
 *
 * <p>權利、各執行緒的狀態與讓行紀錄都由 {@code mutex} 保護；歸還權利與改變自己的狀態一定在同一次持有內完成，
 * 否則別人會在空窗內誤判。需要等待的方法不可以在持有票券鎖、排程鎖或切區鎖時呼叫。
 *
 * @param <R> 區域的識別物件，用 {@code ==} 比較
 */
public final class PluginGate<R> {

    private enum State {
        /** 執行中。醒來後還沒做檢查的執行緒也算。 */
        RUNNING,
        /** 停在工作單位之間，沒有做到一半的操作。 */
        CLEAN,
        /** 工作單位開始之前等待獨占，沒有做到一半的操作。 */
        RESERVING,
        /** 工作單位開始之前等權杖，沒有做到一半的操作。 */
        CLAIMING,
        /** 停在通知外掛之前等權杖。操作做到一半，但別人可以存取它的區域。 */
        QUEUED,
        /** 持有權杖，等其他執行緒停住。 */
        BORROWING,
        /** 操作做到一半，等獨占歸還。獨占者卡在自己的鎖上時會帶著這個狀態繼續走，但只碰自己的區域。 */
        HELD,
        /** 權利在別人手上，還需要拿回來。剛從鎖上醒來時會帶著這個狀態執行到下一次檢查。 */
        YIELDED;

        boolean midOperation() {
            return this != CLEAN && this != RESERVING && this != CLAIMING;
        }
    }

    /** 一層外掛呼叫，最外面還有一層代表工作單位本身。只有自己的執行緒存取。 */
    private static final class Call {
        final GateStats stats;
        final boolean exclusive;
        final Call outer;
        /** touchForeign 與 enter 各自回報過幾次「別人前進過」。兩者的呼叫者不同，內層知道了外層也未必知道，不能共用。 */
        int seenByTouch;
        int seenByEnter;

        Call(GateStats stats, boolean exclusive, Call outer, int overtakes) {
            this.stats = stats;
            this.exclusive = exclusive;
            this.outer = outer;
            seenByTouch = overtakes;
            seenByEnter = overtakes;
        }
    }

    /** 還在執行的執行緒，以及它負責的區域。 */
    record Running<R>(Thread thread, R region) {}

    /** 等其他執行緒停住時要不要放棄。由等待的人呼叫，這時持有 mutex，不可以再呼叫這個類別，也不可以等待。 */
    interface Patience<R> {

        /** @param running 還沒停住的執行緒；停在這個類別裡等待的不算，輪到時會自己往前走 */
        boolean isOver(long waitedNanos, List<Running<R>> running);
    }

    private static final int NOT_DECLARED = -1;

    /** 一條執行緒。除了標明的欄位，其他執行緒只能在持有 mutex 時存取。 */
    private static final class Slot<R> {
        final Thread thread = Thread.currentThread();
        State state = State.RUNNING;
        boolean listed;
        R region;
        /** 權利要留到工作單位結束：用過獨占（核心剩下的步驟可能還會碰到別的區域），或開始之前就先取得權杖。 */
        boolean used;
        /** 這個工作單位用獨占碰過別的區域；權利被轉走時，那裡可能停在操作中途。 */
        boolean abroad;
        /** 這個工作單位等權杖時，自己的區域被別人存取過：手上的對象可能已經屬於別的區域。 */
        boolean touched;
        long waitStart;
        /** 等權杖的上限，超過就放棄；0 代表一直等。 */
        long tokenLimit;
        /** 上次超過上限時的 {@link PluginGate#releases}。之後還是同一個值，代表權杖仍在同一次持有裡。 */
        long missedAt = -1L;
        /** 不在排隊的外掛裡時，這個工作單位還可以等別人停住多久，用完就放棄；0 代表一直等。 */
        long limit;
        /** 見 {@link PluginGate#reserve}；沒有在用時是 null。 */
        Patience<R> patience;
        /** 關閉伺服器後才使用：上次取得權利、歸還或離開等待的時間，以及之後是否讓人等到逾時。 */
        long progressAt;
        boolean hung;
        /** 要不要計算用獨占停住其他人多久，以及累計時間和最後一次結束的時刻。 */
        boolean countsStops;
        long stoppedNanos;
        long releasedAt;
        /** 最近執行的外掛，用來歸屬別人的等待時間。 */
        GateStats blame;
        /** 最外層外掛呼叫的原因，通常是事件，只供診斷。 */
        Object cause;
        volatile boolean signal;
        volatile boolean parked;
        /** 睡著時被叫醒的時間，0 代表沒有。 */
        long wokenAt;
        /** 持有權杖期間，因為自己卡在鎖上而讓別人前進過幾次；之前讀到的其他區域可能已經改變。 */
        volatile int overtakes;
        /** 這個工作單位裡，每次讓別人前進時自己正在執行什麼。有標示支援的外掛試過存取別的區域才記錄。 */
        final List<StackTraceElement[]> overtaken = new ArrayList<>();
        /** 等待有上限的外掛從什麼時候開始停住別人，以及是否已經提醒過。沒有上限時不提醒。 */
        long abroadSince;
        boolean reportedLong;

        // 只有自己存取，診斷時的讀取允許是舊值
        Call call;
        final Call unit = new Call(null, false, null, 0);
        long callStart;
        /** 這次獨占期間已經確認可以存取的區域。{@link #declaredAt} 和 {@link #overtakes} 不同就作廢。 */
        final Set<R> declared = Collections.newSetFromMap(new IdentityHashMap<>());
        int declaredAt = NOT_DECLARED;

        @Override
        public String toString() {
            return thread.getName();
        }
    }

    /** 因為鎖循環而把權利轉走一次。權利只會由目前的持有者交出，所以紀錄是堆疊，最上層的 to 就是目前的持有者。 */
    private static final class Loan<R> {
        final Slot<R> from;
        final Slot<R> to;
        final boolean withExclusive;
        /** 出借者已經離開，歸還時跳過它。 */
        boolean fromDone;
        boolean toDone;

        Loan(Slot<R> from, Slot<R> to, boolean withExclusive) {
            this.from = from;
            this.to = to;
            this.withExclusive = withExclusive;
        }
    }

    /** 不登記擁有者。等這把鎖的執行緒馬上會醒，登記了就會被誤判成卡在鎖上。 */
    private static final class Mutex extends AbstractQueuedSynchronizer {
        private static final long serialVersionUID = 1L;

        void lock() {
            for (int i = 0; i < 200; i++) {
                if (getState() == 0 && tryAcquire(1)) {
                    return;
                }
                Thread.onSpinWait();
            }
            acquire(1);
        }

        void unlock() {
            release(1);
        }

        @Override
        protected boolean tryAcquire(int arg) {
            return compareAndSetState(0, 1);
        }

        @Override
        protected boolean tryRelease(int arg) {
            setState(0);
            return true;
        }
    }

    /** 因為鎖而可能一直重複的診斷，隔一段時間才輸出一次。 */
    private final class Notice {
        private boolean reported;
        private long last;

        void report(Supplier<String> text) {
            long now = threads.nanoTime();
            if (!reported || now - last >= config.reportNanos()) {
                reported = PluginGate.this.report(text.get());
                last = now;
            }
        }
    }

    /** 跟著被移走的對象取得獨占時，最多讓卡在鎖上的人往前走幾次。 */
    private static final int MAX_FOLLOW_ROUNDS = 8;
    /** 單次喚醒最多算這麼久，免得一次停頓就讓估計值跳得太高。 */
    private static final long MAX_WAKE_NANOS = 10_000_000L;
    /** 標示支援的外掛停住別人超過這個時間就提醒一次。 */
    private static final long LONG_BORROW_NANOS = 1_000_000_000L;

    private final GateConfig config;
    private final Consumer<String> reporter;
    private final ThreadControl threads;
    private final ThreadLocal<Slot<R>> slots = ThreadLocal.withInitial(Slot::new);
    private final Map<String, GateStats> stats = new ConcurrentHashMap<>();

    private final Mutex mutex = new Mutex();
    /** 正在執行區域、外掛程式碼，或在這裡等待的執行緒。 */
    private final List<Slot<R>> active = new ArrayList<>();
    private final ArrayDeque<Loan<R>> loans = new ArrayDeque<>();
    private final List<Thread> wakeups = new ArrayList<>();
    private volatile Slot<R> token;
    /** 權杖釋放過幾次。 */
    private long releases;
    /** 不是 null 時一定等於 token。 */
    private volatile Slot<R> exclusive;
    /** 要計時的人目前這次獨占，以及開始的時刻；不必計時的時候是 null。只在持有 mutex 時使用。 */
    private Slot<R> stopper;
    private long stopStart;
    /** 有人要求或持有獨占、權利還沒歸還，或關閉伺服器後有人卡死。為 false 時 checkOwned 不必做任何事。 */
    private volatile boolean busy;
    /** 沒有獨占、只把權杖留到工作單位結束的人。不併入 busy，否則別人每個安全點都要搶 mutex。 */
    private volatile Slot<R> keeper;
    /** 正在輸出的診斷。 */
    private Thread reporting;
    private final Notice halfDone = new Notice();
    private final Notice stuckFollow = new Notice();
    private final Notice carriedLock = new Notice();
    private final Notice longBorrow = new Notice();
    private volatile boolean closed;
    /** 最近從叫醒到真正醒來平均要多久。 */
    private long wakeNanos;
    private long closedAt;
    private volatile boolean recordsOvertakes;

    /** @param reporter 接收診斷文字，由專用的執行緒呼叫，同時最多一次 */
    public PluginGate(GateConfig config, Consumer<String> reporter) {
        this(config, reporter, ThreadControl.SYSTEM);
    }

    PluginGate(GateConfig config, Consumer<String> reporter, ThreadControl threads) {
        this.config = config;
        this.reporter = reporter;
        this.threads = threads;
    }

    // ───── 區域執行緒 ─────

    /** 開始執行區域；有人要求或持有獨占時在這裡等。 */
    public void beginRegion(R region) {
        Slot<R> me = slots.get();
        if (region == null || me.region != null || me.call != null) {
            throw new IllegalStateException("不能開始執行 " + name(region) + "：" + describe(me));
        }
        mutex.lock();
        try {
            me.region = region;
            list(me);
            await(me, State.CLEAN, false);
        } finally {
            unlock();
        }
    }

    /** 開始計算目前的執行緒停住其他人多久。 */
    public void startStopCount() {
        Slot<R> me = slots.get();
        me.stoppedNanos = 0L;
        me.countsStops = true;
    }

    /** 不再計時。@return 從 {@link #startStopCount} 到現在，已經結束的獨占一共停住其他人多久 */
    public long endStopCount() {
        Slot<R> me = slots.get();
        me.countsStops = false;
        return me.stoppedNanos;
    }

    /** 目前的執行緒最後一次結束獨占的時刻；沒有過時沒有意義。 */
    public long releasedAt() {
        return slots.get().releasedAt;
    }

    /** 結束執行區域並歸還保留的權利，不會等待。外掛呼叫沒有成對時仍會全部歸還，然後丟出例外。 */
    public void endRegion() {
        Slot<R> me = slots.get();
        if (me.region == null) {
            throw new IllegalStateException("沒有在執行區域");
        }
        Call leaked = me.call;
        me.call = null;
        mutex.lock();
        try {
            endUnit(me);
            me.region = null;
            unlist(me);
            settle();
        } finally {
            unlock();
        }
        if (leaked != null) {
            throw new IllegalStateException("區域結束時外掛 " + leaked.stats.plugin + " 的呼叫還沒結束");
        }
    }

    /**
     * 工作單位之間呼叫：歸還保留的權利，有人要求或持有獨占時在這裡等。回來之後，下一個要處理的東西可能已經
     * 被移走或搬到別的區域，必須重新確認。在外掛程式碼內呼叫不會有作用，因為外層的操作還沒做完。
     */
    public void safepoint() {
        Slot<R> holder = keeper;
        if (busy || holder != null && holder.thread == Thread.currentThread()) {
            safepointSlow();
        }
    }

    private void safepointSlow() {
        Slot<R> me = slots.get();
        if (me.region == null || me.call != null) {
            return;
        }
        mutex.lock();
        try {
            endUnit(me);
            await(me, State.CLEAN, false);
        } finally {
            unlock();
        }
    }

    /** 目前持有權杖的執行緒，沒有人持有時是 null。讀到之後隨時可能改變。 */
    Thread tokenThread() {
        Slot<R> holder = token;
        return holder == null ? null : holder.thread;
    }

    /** 這條執行緒是否已經持有權杖：持有時通知外掛不必等待。 */
    public boolean hasToken() {
        return token == slots.get();
    }

    boolean isClosed() {
        return closed;
    }

    /** 名單裡是否還有人在執行同一個區域。停在這個類別裡等待的不算。 */
    boolean anyRunning(List<Running<R>> running) {
        mutex.lock();
        try {
            for (Slot<R> slot : active) {
                for (Running<R> each : running) {
                    if (slot.state == State.RUNNING && slot.thread == each.thread() && slot.region == each.region()) {
                        return true;
                    }
                }
            }
            return false;
        } finally {
            unlock();
        }
    }

    /**
     * 工作單位開始之前先取得權杖，保留到單位結束，期間不會有別的外掛程式碼執行。給通知外掛之前就已經改了世界，或
     * 通知之後還有事件要觸發的流程使用，例如玩家加入與離線。
     *
     * <p>和 {@link #safepoint} 一樣是工作單位的邊界：會歸還前一個單位保留的權利，等待時不算做到一半，所以不能在操作
     * 中途呼叫，那時要用 {@link #keepToken}。在外掛程式碼內呼叫時已經持有權杖，不會另外保留。沒有在執行區域的執行緒
     * 沒有單位結束的時機可以歸還，所以什麼都不做。
     *
     * @return 是否等待過；等過就要重新確認對象還在、仍由目前的區域處理。關閉伺服器時可能放棄等待，沒有取得就回來
     */
    public boolean holdToken(String plugin) {
        return holdToken(plugin, 0L);
    }

    /** 和 {@link #holdToken(String)} 相同，但等超過 {@code limitNanos} 就放棄，見 {@link #keepToken(String, long)}。 */
    public boolean holdToken(String plugin, long limitNanos) {
        Slot<R> me = slots.get();
        if (me.region == null && me.call == null) {
            return false;
        }
        GateStats entry = entry(plugin);
        mutex.lock();
        try {
            if (me.call != null) {
                boolean waited = me.state == State.YIELDED && await(me, State.YIELDED, false);
                return waited | overtakenBeforeEnter(me);
            }
            endUnit(me);
            me.blame = entry;
            settle();
            if (stillMissed(me, limitNanos)) {
                return false;
            }
            boolean waited = !tokenFree();
            if (waited) {
                me.tokenLimit = limitNanos;
                await(me, State.CLAIMING, false);
                me.tokenLimit = 0L;
                rememberMiss(me);
            } else {
                token = me;
                progress(me);
            }
            if (token == me) {
                me.used = true;
                entry.holds.increment();
            }
            settle();
            return waited;
        } finally {
            unlock();
        }
    }

    /**
     * 工作單位中途先取得權杖，保留到單位結束。給還沒讀取狀態、但接下來會通知外掛的動作使用：之後的事件都不必再等，
     * 從讀取到寫回之間不會有別的外掛程式碼執行。
     *
     * <p>和 {@link #holdToken} 不同，不會結束前一段操作，也不歸還已經保留的權利；等待時和 {@link #enter} 一樣算停在
     * 通知外掛之前，別人可以存取目前的區域，對象被移到別的區域時也會接著取得獨占。已經持有權杖時立刻結束，在外掛
     * 程式碼內不會另外保留。沒有在執行區域的執行緒同樣什麼都不做，之後的事件會各自取得權杖。
     *
     * @return 是否等待過，或因為自己卡在鎖上而讓別人前進過；是的話要重新確認呼叫之前讀到的狀態。關閉伺服器時可能放棄
     *     等待，沒有取得就回來
     */
    public boolean keepToken(String plugin) {
        return keepToken(plugin, 0L);
    }

    /**
     * 和 {@link #keepToken(String)} 相同，但等權杖不超過 {@code limitNanos}，之後到工作單位結束為止，等別人停住的時間
     * 合計也不超過它。給不歸協調器管的外掛程式碼使用：別人可能正在等它做完某件事，協調器看不到這種關係，一直等下去就會卡死。
     *
     * <p>等不到權杖時沒有取得就回來，在持有的人放手之前也不再等：他可能在等這條執行緒做完很多件事，每一件都等到上限的話
     * 會停很久。等不到別人停住時 {@link #touchForeign} 丟出例外。別人已經取得獨占，或等待期間
     * 目前的區域被存取過時沒有上限：前者往下走會和它同時存取同一個區域，後者要有權利才能繼續處理被移走的對象。
     */
    public boolean keepToken(String plugin, long limitNanos) {
        Slot<R> me = slots.get();
        if (me.region == null && me.call == null) {
            return false;
        }
        if (token == me && (me.used || me.call != null)) {
            limit(me, limitNanos);
            return overtakenBeforeEnter(me);
        }
        GateStats entry = entry(plugin);
        mutex.lock();
        try {
            if (stillMissed(me, limitNanos)) {
                return overtakenBeforeEnter(me);
            }
            if (me.call == null) {
                startLimit(me, limitNanos);
            }
            me.tokenLimit = limitNanos;
            boolean waited = token != me && acquire(me, entry, false);
            me.tokenLimit = 0L;
            rememberMiss(me);
            if (mustFollow(me)) {
                followMoved(me, entry);
            }
            if (token == me && me.call == null) {
                me.blame = entry;
                me.used = true;
                entry.holds.increment();
                settle();
            }
            return waited | overtakenBeforeEnter(me);
        } finally {
            unlock();
        }
    }

    /**
     * 和 {@link #keepToken(String, long)} 相同，但只在權杖現在就拿得到時取得，不等待。給操作做到一半的呼叫者使用：等待
     * 期間別人可以存取目前的區域，而這個操作不會重新確認。
     *
     * @return 現在持有權杖
     */
    public boolean tryKeepToken(String plugin, long limitNanos) {
        Slot<R> me = slots.get();
        if (!me.listed) {
            return false;
        }
        GateStats entry = entry(plugin);
        mutex.lock();
        try {
            if (token != me) {
                if (me.state != State.RUNNING || !tokenFree()) {
                    return false;
                }
                token = me;
                progress(me);
            }
            limit(me, limitNanos);
            if (me.call == null && !me.used) {
                me.blame = entry;
                me.used = true;
                entry.holds.increment();
                settle();
            }
            return true;
        } finally {
            unlock();
        }
    }

    /** 這個工作單位已經保留了權利。因為自己卡在鎖上而暫時轉給別人時也算。 */
    public boolean isKept() {
        return slots.get().used;
    }

    /**
     * 提早歸還 {@link #keepToken} 保留的權杖，不等到工作單位結束。只能由取得它的人在那一段操作做完之後呼叫；取得之前
     * {@link #isKept} 就成立的話，更前面的操作還要靠它，不可以歸還。
     *
     * <p>用過獨占時維持原樣，核心剩下的步驟可能還會碰到別的區域。沒有持有，或還在外掛程式碼內時什麼都不做。
     */
    public void releaseToken() {
        Slot<R> me = slots.get();
        if (token != me || me.call != null || !me.used || me.abroad || exclusive == me) {
            return;
        }
        mutex.lock();
        try {
            me.used = false;
            leavePlugin(me);
            settle();
        } finally {
            unlock();
        }
        checkOwned();
    }

    /** 目前執行緒持有權杖期間，因為自己卡在鎖上而讓別人前進過幾次。只用來比較前後是否相同。 */
    public int overtakes() {
        return slots.get().overtakes;
    }

    /** 從現在起記錄每次轉走權杖時的呼叫堆疊，見 {@link #overtakenStacks}。只有鎖互相卡住時才會多花時間。 */
    public void recordOvertakes() {
        recordsOvertakes = true;
    }

    /** 這個工作單位裡，每次因為自己卡在鎖上而讓別人前進時的呼叫堆疊，由舊到新。 */
    public List<StackTraceElement[]> overtakenStacks() {
        return slots.get().overtaken;
    }

    /** {@code holder} 正卡在鎖上，或就是目前的執行緒。 */
    private void overtake(Slot<R> holder) {
        if (recordsOvertakes) {
            holder.overtaken.add(threads.stack(holder.thread)); // 它拿到鎖之後才會讀，讀得到
        }
        holder.overtakes++;
    }

    /**
     * 換掉這個工作單位還可以等別人停住多久，見 {@link #keepToken(String, long)}。
     *
     * @return 原本剩下多久；做完要換回來
     */
    long replaceLimit(long limitNanos) {
        Slot<R> me = slots.get();
        long previous = me.limit;
        startLimit(me, limitNanos);
        return previous;
    }

    private void limit(Slot<R> me, long limitNanos) {
        if (me.call == null && me.limit == 0L) {
            startLimit(me, limitNanos);
        }
    }

    /** 別人可能早就被排隊的外掛停住，那段時間不算在現在的外掛身上。 */
    private void startLimit(Slot<R> me, long limitNanos) {
        if (me.limit == 0L && limitNanos != 0L) {
            restartBorrow(me);
        }
        me.limit = limitNanos;
    }

    private void restartBorrow(Slot<?> me) {
        me.abroadSince = threads.nanoTime();
        me.reportedLong = false;
    }

    private void goAbroad(Slot<?> me) {
        if (!me.abroad) {
            restartBorrow(me);
            me.abroad = true;
        }
    }

    // ───── 外掛程式碼 ─────

    /** 和 {@link #enter(String, Object)} 相同，但沒有提供診斷用的原因。 */
    public boolean enter(String plugin) {
        return enter(plugin, null);
    }

    /**
     * 呼叫排隊等級的外掛之前取得權杖，可重入。沒有在執行區域的執行緒，最外層的進出就是一個工作單位。
     *
     * <p>等待期間別的外掛可能存取目前的區域。對象被移到別的區域時，這裡會接著取得獨占並保留到工作單位結束，所以仍然
     * 可以存取；呼叫者要重新確認它還在不在，以及先前讀到的數值有沒有變。只有和鎖互相卡住時可能無法跟過去，所以
     * 對象不屬於目前區域時，仍要先通過擁有權檢查。
     *
     * @param cause 呼叫的原因，通常是事件，只在診斷時顯示類別名稱
     * <p>持有權杖期間不會有別的外掛程式碼執行，只有一種例外：自己卡在鎖上，而鎖在別人手上。這時只能讓對方先走，
     * 從鎖上醒來到下一次呼叫這個類別之前，兩邊可能同時在執行外掛程式碼。協調器擋不住，外掛要避免拿著鎖觸發事件。
     *
     * @return 等待期間是否可能有別的外掛程式碼執行過，或從上次回報到現在，曾因為自己卡在鎖上而讓別人前進過；
     *     都沒有時是 false
     */
    public boolean enter(String plugin, Object cause) {
        return enter(plugin, cause, false);
    }

    public void exit() {
        exit(false);
    }

    /**
     * 執行外掛之前先取得獨占。只能在工作單位開始之前呼叫：等待期間別人可以存取目前的區域，回來後要重新確認
     * 對象還在。已經在外掛程式碼內時和 {@link #enter} 相同。
     *
     * <p>有人要求期間，其他區域都不會開始新的工作單位。在區域內呼叫的人自己也要先通過 {@link #safepoint} 才能再要求，
     * 所以其他區域輪得到；沒有在執行區域的執行緒不受這個限制，不可以有好幾條連續不斷地要求，否則其他區域會一直等。
     */
    public void enterExclusive(String plugin) {
        enter(plugin, null, true);
    }

    public void exitExclusive() {
        exit(true);
    }

    /**
     * 先取得獨占並保留到工作單位結束，但其他人一直不停住時可以放棄。和 {@link #enterExclusive} 一樣只能在工作單位開始之前呼叫；
     * 取得之後要接著呼叫它，沒有在執行區域的執行緒才會在離開時歸還。
     *
     * <p>別人已經取得獨占時不會放棄：他可能正在存取這條執行緒的區域。
     *
     * @return 是否取得；放棄或正在關閉伺服器時是 false，和沒有呼叫過相同
     */
    boolean reserve(String plugin, Patience<R> patience) {
        Slot<R> me = slots.get();
        GateStats entry = entry(plugin);
        mutex.lock();
        long limit = me.limit;
        me.limit = 0L;
        me.patience = patience;
        try {
            if (token != me) {
                acquire(me, entry, me.call == null);
            }
            if (token == me && exclusive != me) {
                if (me.call == null) {
                    me.blame = entry;
                }
                borrow(me, false);
            }
            if (exclusive == me) {
                me.used = true;
                return true;
            }
            if (me.region == null && me.call == null) {
                endUnit(me);
                unlist(me);
                settle();
            }
            return false;
        } finally {
            me.patience = null;
            me.limit = limit;
            unlock();
        }
    }

    private GateStats entry(String plugin) {
        GateStats entry = stats.get(plugin);
        return entry != null ? entry : stats.computeIfAbsent(plugin, GateStats::new);
    }

    private boolean enter(String plugin, Object cause, boolean reserve) {
        Slot<R> me = slots.get();
        GateStats entry = entry(plugin);
        if (me.call == null) {
            me.cause = cause;
        }
        boolean waited = false;
        if (token != me) {
            mutex.lock();
            long limit = me.limit;
            me.limit = 0L; // 沒有權杖就不可以執行排隊的外掛
            try {
                waited = acquire(me, entry, reserve);
                if (mustFollow(me)) {
                    followMoved(me, entry);
                }
            } finally {
                me.limit = limit;
                unlock();
            }
        }
        waited |= overtakenBeforeEnter(me);
        long now = threads.nanoTime();
        chargeRun(me, now);
        me.call = new Call(entry, reserve, me.call, me.overtakes);
        me.blame = entry;
        entry.calls.increment();
        return waited;
    }

    /** 進入外掛之前要告訴呼叫者的：從上次回報到現在有沒有人前進過。 */
    private static boolean overtakenBeforeEnter(Slot<?> me) {
        Call caller = me.call == null ? me.unit : me.call;
        int seen = caller.seenByEnter;
        caller.seenByEnter = me.overtakes;
        return caller.seenByEnter != seen;
    }

    private boolean acquire(Slot<R> me, GateStats entry, boolean reserve) {
        if (me.state == State.YIELDED) {
            return await(me, State.YIELDED, false);
        }
        boolean waited = false;
        if (!me.listed) {
            list(me);
            if (!reserve) {
                waited = await(me, State.CLEAN, false);
            }
        }
        if (!reserve && token == null) {
            token = me;
            progress(me);
            return waited;
        }
        me.blame = entry;
        long start = threads.nanoTime();
        await(me, reserve ? State.RESERVING : State.QUEUED, false);
        if (reserve) {
            entry.reserves.increment();
            entry.reserveWaitNanos.add(threads.nanoTime() - start);
        }
        return true;
    }

    /** 處理函式中途，或已經有權利要保留到單位結束時不可以跟過去：那會先放開獨占，之前看到的世界就會改變。 */
    private boolean mustFollow(Slot<R> me) {
        return me.touched && me.call == null && !me.used;
    }

    /**
     * 等權杖時自己的區域被存取過：對象可能被移到別的區域，核心剩下的步驟要有獨占才能繼續處理它。
     *
     * <p>卡在鎖上的執行緒也算停住，但它正在執行的區域還是不能碰，而對象可能就在那裡。這時還沒執行任何外掛程式碼，
     * 可以先把權杖交給拿著鎖的人，等他做完再重新排隊。
     */
    private void followMoved(Slot<R> me, GateStats entry) {
        me.blame = entry;
        entry.followBorrows.increment();
        // 每一輪都可能換成別人卡在別的鎖上，所以要有上限，不能等到完全沒有
        for (int round = 0; token == me; round++) {
            Slot<R> blocked = lenderAbroad(me);
            if (blocked == null) {
                if (exclusive != me) {
                    borrow(me, round > 0);
                    if (exclusive != me) {
                        return;
                    }
                }
                me.used = true;
                goAbroad(me);
                blocked = unfinished(me);
                if (blocked == null) {
                    return;
                }
            }
            Slot<R> other = blocked;
            Slot<R> owner = lockHolder(other);
            // 權利是因為鎖循環轉來的時候，要還給原本的人，不能再交給別人
            if (round == MAX_FOLLOW_ROUNDS || !loans.isEmpty() || owner != null && owner.state != State.QUEUED) {
                entry.stuckFollows.increment();
                stuckFollow.report(() -> me + " 等權杖時區域被別人存取過，但 " + other + " 停在操作中途，不能存取它的區域；它在等 "
                    + (owner == null ? "別人往前走" : owner + " 手上的鎖（" + threads.lockName(other.thread.threadId()) + "）"));
                return;
            }
            me.used = false;
            me.abroad = false;
            resumeOthers();
            forgetDeclared(me);
            entry.advances.increment();
            if (owner != null) {
                token = owner;
                owner.state = State.RUNNING;
                signal(owner);
                await(me, State.QUEUED, false);
            }
        }
    }

    /** 做到一半，卻不是停在通知外掛之前的其他執行緒。 */
    private Slot<R> unfinished(Slot<R> me) {
        for (Slot<R> slot : active) {
            if (slot != me && slot.state.midOperation() && slot.state != State.QUEUED) {
                return slot;
            }
        }
        return null;
    }

    /** 直接或間接擋住 {@code slot} 的鎖，最後是誰拿著；沒有在等鎖或擁有者不歸這裡管時是 null。 */
    private Slot<R> lockHolder(Slot<R> slot) {
        Slot<R> holder = null;
        long id = slot.thread.threadId();
        for (int i = 0; i < active.size() && (id = threads.lockOwner(id)) != ThreadControl.NO_OWNER; i++) {
            for (Slot<R> each : active) {
                if (each.thread.threadId() == id) {
                    holder = each;
                }
            }
        }
        return holder;
    }

    /** 等其他執行緒停住後取得獨占，期間保留權杖，所以沒有別的外掛程式碼會執行。 */
    private void borrow(Slot<R> me, boolean probe) {
        long start = threads.nanoTime();
        resumeOthers();
        forgetDeclared(me);
        await(me, State.BORROWING, probe);
        me.blame.borrows.increment();
        me.blame.borrowWaitNanos.add(threads.nanoTime() - start);
    }

    private void exit(boolean reserve) {
        Slot<R> me = slots.get();
        Call call = me.call;
        if (call == null) {
            throw new IllegalStateException("沒有對應的 enter");
        }
        chargeRun(me, threads.nanoTime());
        me.call = call.outer;
        if (me.call != null) {
            me.blame = me.call.stats;
        } else {
            me.cause = null;
            mutex.lock();
            try {
                if (me.region == null) {
                    endUnit(me);
                    unlist(me);
                } else {
                    leavePlugin(me);
                }
                settle();
            } finally {
                unlock();
            }
        }
        if (me.listed) {
            checkOwned();
        }
        if (call.exclusive != reserve) {
            throw new IllegalStateException("外掛 " + call.stats.plugin + " 的進入與離開方式不同");
        }
    }

    /**
     * 讀取會被各區域隨時改動的全伺服器資料之前呼叫，例如世界的實體清單。取得獨占，之後到工作單位結束為止，其他區域都
     * 不再前進。只在持有權杖時才會變動的資料，或結果只有目前區域的對象時不需要。
     *
     * @return 和 {@link #touchForeign} 相同
     * @throws CrossRegionConflictException 和 {@link #touchForeign} 相同
     */
    public boolean touchGlobal() {
        return touchForeign(null);
    }

    /**
     * 外掛程式碼存取 {@code target} 之前呼叫；null 表示那個位置還沒有區域。必要時取得獨占。等待期間位置可能換到別的
     * 區域，回來後要重新查詢，不同就再呼叫一次。
     *
     * @return 從這一層外掛呼叫上次得知到現在，是否又有其他執行緒前進過；只有自己或對方曾經卡在鎖上才會發生。是的話，
     *     先前讀到的<b>所有</b>其他區域的狀態都可能已經改變，不只是 {@code target}，要重新確認對象還在。每次只回報
     *     一次，不可以丟掉
     * @throws CrossRegionConflictException 對方卡在鎖上，或伺服器正在關閉
     */
    public boolean touchForeign(R target) {
        Slot<R> me = slots.get();
        if (me.call == null && !me.used) {
            throw new IllegalStateException("只有外掛程式碼可以要求存取其他區域");
        }
        if (isDeclared(me, target)) {
            return overtakenBeforeTouch(me);
        }
        mutex.lock();
        try {
            if (me.state == State.YIELDED) {
                await(me, State.YIELDED, false);
            }
            if (target != null && target == me.region) {
                return overtakenBeforeTouch(me);
            }
            if (token == me && exclusive != me) {
                borrow(me, false);
            }
            boolean advanced = false;
            while (exclusive == me) {
                Slot<R> other = lenderAbroad(me);
                if (other != null) {
                    throw conflict(me, target, other + " 用獨占在別的區域做到一半");
                }
                other = operating(target, me);
                if (other == null) {
                    break;
                }
                if (other.state == State.YIELDED || advanced) {
                    throw conflict(me, target, other + (other.state == State.YIELDED ? " 正在等別人歸還" : " 卡在鎖上"));
                }
                // 取得獨占時它卡在鎖上，現在可能已經醒來：放開獨占，讓它走到下一個可以停的地方
                me.blame.advances.increment();
                overtake(me);
                borrow(me, true);
                advanced = true;
            }
            if (exclusive != me) {
                throw conflict(me, target, closed ? "伺服器正在關閉" : "其他區域一直沒有停住");
            }
            markTouched(target);
            me.used = true;
            goAbroad(me);
            declare(me, target);
            // 沒有等待就成功時也算有進展，否則關閉伺服器時別人仍當它卡死而不等它
            progress(me);
            settle();
            return overtakenBeforeTouch(me);
        } finally {
            unlock();
        }
    }

    /**
     * 這次獨占期間已經確認過 {@code target}，答案不會變，不必再查一次。其他人都停住，所以能改變答案的只有兩種情況：自己失去
     * 獨占（由自己清掉，被轉走時 {@code overtakes} 會增加），或自己卡在鎖上讓別人前進（同樣會增加）。
     */
    private boolean isDeclared(Slot<R> me, R target) {
        return exclusive == me && me.declaredAt == me.overtakes && !closed && (target == null || me.declared.contains(target));
    }

    /** 持有 mutex、剛確認可以存取時呼叫。 */
    private void declare(Slot<R> me, R target) {
        if (me.declaredAt != me.overtakes) {
            me.declared.clear();
            me.declaredAt = me.overtakes;
        }
        if (target != null) {
            me.declared.add(target);
        }
    }

    private static void forgetDeclared(Slot<?> me) {
        if (me.declaredAt != NOT_DECLARED) {
            me.declared.clear();
            me.declaredAt = NOT_DECLARED;
        }
    }

    private static boolean overtakenBeforeTouch(Slot<?> me) {
        Call caller = me.call == null ? me.unit : me.call;
        int seen = caller.seenByTouch;
        caller.seenByTouch = me.overtakes;
        return caller.seenByTouch != seen;
    }

    /**
     * 核心檢查擁有權時呼叫：別人持有獨占時等歸還。可以在操作中途呼叫，不會丟出例外。沒有在執行區域或外掛程式碼的
     * 執行緒直接略過：它本來就不擁有任何區域，而獨占者可能正在等它做完工作。
     */
    public void checkOwned() {
        if (busy) {
            checkOwnedSlow();
        }
    }

    private void checkOwnedSlow() {
        Slot<R> holder = exclusive;
        Slot<R> me = slots.get();
        if (!me.listed) {
            return;
        }
        // 別人只會在自己卡在鎖上時改成 YIELDED，而且改完才會放掉那把鎖，所以這裡讀得到
        if (holder == me || holder == null && me.state != State.YIELDED) {
            return;
        }
        mutex.lock();
        try {
            if (me.state == State.YIELDED) {
                await(me, State.YIELDED, false);
            } else if (exclusive != null && exclusive != me) {
                await(me, State.HELD, me.state == State.HELD);
            }
        } finally {
            unlock();
        }
    }

    /**
     * 目前執行緒現在能不能讀寫 {@code target}；null 表示那個位置還沒有區域。給核心的擁有權判斷用，不等待、
     * 不丟例外，也不改變權利；回答可以時，會記下那個區域被存取過。會讀寫世界的檢查要先呼叫 {@link #checkOwned}，因為自己的區域一律回答可以。
     *
     * <p>還沒用 {@link #touchForeign} 宣告過，對其他區域一律回答不可以：沒有宣告就去碰，權利轉走時對方會進到同一區。
     * 回答之後若等過鎖，權利可能已經轉給別人，要重新查。這裡也不會告知別人前進過，那要看 {@link #touchForeign}。
     */
    public boolean mayAccess(R target) {
        Slot<R> me = slots.get();
        if (target != null && target == me.region) {
            return true;
        }
        if (exclusive != me) {
            return false;
        }
        if (isDeclared(me, target)) {
            return true;
        }
        mutex.lock();
        try {
            // 宣告時已經確認沒有借出者在別的區域，持有獨占的期間也不會再有
            if (exclusive != me || !me.abroad || operating(target, me) != null) {
                return false;
            }
            markTouched(target);
            if (me.declaredAt == me.overtakes) {
                declare(me, target); // 只在宣告過之後才記，沒有宣告的人不能靠這裡跳過檢查
            }
            return true;
        } finally {
            unlock();
        }
    }

    /**
     * 目前執行緒是否持有獨占，包含外掛程式碼結束後到工作單位結束前的保留期間。只供診斷：獨占可能是借來的，
     * 借出者還在別的區域做到一半，所以不可以拿來判斷擁有權，要用 {@link #mayAccess}。
     */
    public boolean isExclusive() {
        Slot<R> holder = exclusive;
        return holder != null && holder.thread == Thread.currentThread();
    }

    /**
     * 關閉伺服器。照常排隊，但之後每次等待最多持續一段寬限時間，超過就放棄，而且不再等那條卡住的執行緒：
     * {@code enter} 不保證拿到權杖，{@code touchForeign} 拿不到獨占就丟出例外。
     */
    public void close() {
        mutex.lock();
        try {
            if (!closed) {
                closed = true;
                closedAt = threads.nanoTime();
                for (Slot<R> slot : active) {
                    slot.progressAt = closedAt;
                    signal(slot);
                }
            }
        } finally {
            unlock();
        }
    }

    /** 喚醒要呼叫作業系統，等放掉 mutex 才做，免得醒來的人又卡在 mutex 上。 */
    private void unlock() {
        if (wakeups.isEmpty()) {
            mutex.unlock();
            return;
        }
        Thread[] woken = wakeups.toArray(Thread[]::new);
        wakeups.clear();
        mutex.unlock();
        for (Thread thread : woken) {
            threads.unpark(thread);
        }
    }

    // ───── 以下都要持有 mutex ─────

    private void list(Slot<R> me) {
        me.listed = true;
        me.state = State.RUNNING;
        active.add(me);
        progress(me);
    }

    private void unlist(Slot<R> me) {
        me.listed = false;
        me.state = State.RUNNING;
        active.remove(me);
    }

    /** 最外層外掛程式碼結束。需要保留的權利留到工作單位結束。 */
    private void leavePlugin(Slot<R> me) {
        progress(me);
        if (!me.used) {
            for (Loan<R> loan : loans) {
                loan.fromDone |= loan.from == me;
                loan.toDone |= loan.to == me;
            }
            if (token == me && (loans.isEmpty() || loans.peek().toDone)) {
                handDown();
            }
            if (token != me) {
                me.state = exclusive == null ? State.RUNNING : State.HELD;
            }
        }
    }

    private void endUnit(Slot<R> me) {
        progress(me);
        me.limit = 0L;
        forgetDeclared(me);
        me.used = false;
        me.abroad = false;
        me.touched = false;
        me.overtaken.clear();
        me.unit.seenByTouch = me.overtakes;
        me.unit.seenByEnter = me.overtakes;
        for (Loan<R> loan : loans) {
            loan.fromDone |= loan.from == me;
            loan.toDone |= loan.to == me;
        }
        if (token == me) {
            handDown();
        }
    }

    private void stopOthers(Slot<R> me) {
        exclusive = me;
        if (me.countsStops) {
            stopper = me;
            stopStart = threads.nanoTime();
        }
    }

    /** 放棄獨占。中途轉給卡在鎖上的人時，其他人仍然停著，時間算在當初要求的人身上。 */
    private void resumeOthers() {
        exclusive = null;
        if (stopper != null) {
            long now = threads.nanoTime();
            stopper.stoppedNanos += now - stopStart;
            stopper.releasedAt = now;
            stopper = null;
        }
    }

    /** 目前的持有者用完了：交給最近一個還需要的出借者，沒有就釋放。 */
    private void handDown() {
        for (Loan<R> loan; (loan = loans.poll()) != null; ) {
            token = loan.from;
            // 關閉伺服器時可能中途失去獨占，這時其他人已經在執行，不能再還給出借者
            if (loan.withExclusive && exclusive != null) {
                exclusive = loan.from;
            } else {
                resumeOthers();
            }
            // 出借者離開了，但它自己的權利也是轉來的，而且要保留到工作單位結束
            if (!loan.fromDone || !loans.isEmpty() && !loans.peek().toDone) {
                return;
            }
        }
        resumeOthers();
        token = null;
        releases++;
    }

    /** 有上限的等待已經失敗過一次，而且權杖還在同一次持有裡。 */
    private boolean stillMissed(Slot<R> me, long limitNanos) {
        return limitNanos != 0L && me.missedAt == releases && me.state == State.RUNNING && token != null && token != me;
    }

    /** 等待結束後呼叫；拿到了，或關閉伺服器時放棄的也一樣，不影響下一次持有。 */
    private void rememberMiss(Slot<R> me) {
        me.missedAt = token == me ? -1L : releases;
    }

    /** 權杖的持有者卡在我的鎖上：先轉過來，做完再還。 */
    private void takeOver(Slot<R> me) {
        Slot<R> holder = token;
        loans.push(new Loan<>(holder, me, exclusive == holder));
        if (holder.blame != null) {
            holder.blame.lockHandoffs.increment();
        }
        if (me.touched && holder.abroad) {
            reportHalfDone(me, holder);
        }
        holder.state = State.YIELDED;
        overtake(holder);
        if (exclusive == holder) {
            exclusive = me;
        }
        token = me;
    }

    /** 出借者存取過我的區域，而且可能改到一半才卡在我的鎖上；不讓我先走就會卡死，只能記錄下來。 */
    private void reportHalfDone(Slot<R> me, Slot<R> holder) {
        if (holder.blame != null) {
            holder.blame.halfDone.increment();
        }
        halfDone.report(() -> holder + " 可能正在 " + me + " 的區域改到一半，卻卡在 " + me + " 手上的鎖（"
            + threads.lockName(holder.thread.threadId()) + "），只好讓 " + me + " 先往下走；要在觸發事件之前先取得權杖再上鎖");
    }

    /** 給測試核對用。 */
    long wakeNanos() {
        mutex.lock();
        try {
            return wakeNanos;
        } finally {
            mutex.unlock();
        }
    }

    /** 給測試核對用。 */
    Thread exclusiveThread() {
        Slot<R> holder = exclusive;
        return holder == null ? null : holder.thread;
    }

    private CrossRegionConflictException conflict(Slot<R> me, R target, String reason) {
        me.blame.conflicts.increment();
        return new CrossRegionConflictException(me.blame.plugin,
            "外掛 " + me.blame.plugin + " 無法存取 " + name(target) + "：" + reason);
    }

    /**
     * 把權利借出來、自己卻在別的區域做到一半的執行緒。不能只比對它碰過哪些區域：這段期間區域可能合併，
     * 識別物件會換掉。所以這時借到權利的人只能碰自己的區域。
     */
    private Slot<R> lenderAbroad(Slot<R> me) {
        for (Slot<R> slot : active) {
            if (slot != me && slot.abroad) {
                return slot;
            }
        }
        return null;
    }

    /** 正在執行該區域，而且停在不能讓別人存取的地方。停在通知外掛之前的不算。 */
    private Slot<R> operating(R target, Slot<R> me) {
        for (Slot<R> slot : active) {
            if (slot != me && target != null && slot.region == target && slot.state.midOperation()
                && slot.state != State.QUEUED) {
                return slot;
            }
        }
        return null;
    }

    private void markTouched(R target) {
        for (Slot<R> slot : active) {
            slot.touched |= target != null && slot.region == target && slot.state == State.QUEUED;
        }
    }

    /** 工作單位開始之前能不能直接拿權杖；有人在等所有人停住時要讓他先。 */
    private boolean tokenFree() {
        if (token != null) {
            return false;
        }
        for (Slot<R> slot : active) {
            if (slot.state == State.RESERVING) {
                return false;
            }
        }
        return true;
    }

    /** 重算 busy，把等到條件的執行緒改回執行中，並喚醒可以自己往前走的人。每次改變權利或狀態後都要呼叫。 */
    private void settle() {
        boolean stop = exclusive != null;
        boolean hung = false;
        for (Slot<R> slot : active) {
            stop |= slot.state == State.RESERVING || slot.state == State.BORROWING;
            hung |= slot.hung;
        }
        // 被當成卡死的執行緒要走一次完整的安全點，才會知道它又有進展
        busy = stop || hung || !loans.isEmpty();
        keeper = token != null && token.used && exclusive == null ? token : null;
        Slot<R> first = null;
        boolean spinning = false;
        int waiting = 0;
        for (Slot<R> slot : active) {
            // 由歸還的人直接改回執行中，否則連續的獨占要求會讓它一直醒來又得再等
            boolean go = switch (slot.state) {
                case CLEAN -> !stop;
                case HELD -> exclusive == null || exclusive == slot;
                case QUEUED, CLAIMING, YIELDED -> token == slot;
                default -> false;
            };
            if (go) {
                slot.state = State.RUNNING;
                signal(slot);
            } else if (slot.state == State.QUEUED || slot.state == State.CLAIMING && !stop) {
                // 等在工作單位之前的人空轉時不看權杖，只能靠喚醒
                spinning |= slot.state == State.QUEUED && !slot.parked;
                waiting++;
                if (first == null || slot.waitStart - first.waitStart < 0) {
                    first = slot;
                }
            }
        }
        if (token != null) {
            if (token.state == State.BORROWING && othersStopped(token, false)) {
                signal(token);
            }
        } else if (first != null) {
            if (threads.nanoTime() - first.waitStart > config.patience(waiting, wakeNanos)) {
                token = first;
                first.state = State.RUNNING;
                signal(first);
            } else if (!spinning) {
                signal(first);
            }
        } else if (stop) {
            for (Slot<R> slot : active) {
                if (slot.state == State.RESERVING && othersStopped(slot, false)) {
                    signal(slot);
                    break;
                }
            }
        }
    }

    private void signal(Slot<R> slot) {
        slot.signal = true; // 一定要先改再看 parked，見 pause
        if (slot.parked && slot.wokenAt == 0) { // 已經叫過就不必再叫
            slot.wokenAt = threads.nanoTime();
            wakeups.add(slot.thread);
        }
    }

    /** 換成等待狀態直到可以繼續，回傳是否真的等過。{@code probe} 表示不必先等一段時間，立刻查鎖。 */
    private boolean await(Slot<R> me, State state, boolean probe) {
        long start = threads.nanoTime();
        chargeRun(me, start);
        me.state = state;
        me.waitStart = start;
        settle();
        boolean waited = me.state != State.RUNNING;
        long nextProbe = probe ? start : start + config.probeNanos();
        long nextReport = start + config.reportNanos();
        boolean interrupted = false;
        long now = start;
        boolean carryingLock = false;
        while (me.state != State.RUNNING) {
            if (advance(me, now - nextProbe >= 0)) {
                // 照順序輪到時沒有轉移紀錄；有的話，權利是從卡在我的鎖上的人手中轉來的
                carryingLock = me.region != null
                    && (state == State.CLEAN || (state == State.RESERVING || state == State.CLAIMING) && !loans.isEmpty());
                break;
            }
            if (closed && giveUp(me, start, now)) {
                me.state = State.RUNNING;
                break;
            }
            // 別人持有獨占時不可以放棄：它可能正在存取我的區域
            boolean forToken = (me.state == State.QUEUED || me.state == State.CLAIMING) && !me.touched;
            long patience = forToken ? me.tokenLimit : me.state == State.BORROWING && me.call == null ? me.limit : 0L;
            if (patience != 0L && now - start >= patience && exclusive == null) {
                me.state = State.RUNNING;
                break;
            }
            if (me.patience != null && (me.state == State.RESERVING || me.state == State.BORROWING) && exclusive == null
                && isOver(me, now - start)) {
                me.state = State.RUNNING;
                break;
            }
            if (now - nextProbe >= 0) {
                nextProbe = now + config.probeNanos();
            }
            reportLongBorrow(now);
            if (now - nextReport >= 0) {
                nextReport = now + config.reportNanos();
                report(me + " 已等待 " + (now - start) / 1_000_000 + " ms");
            }
            pause(me, now, nextProbe - now);
            interrupted |= Thread.interrupted();
            now = threads.nanoTime();
        }
        if (state == State.BORROWING && me.limit != 0L && me.call == null) {
            me.limit = Math.max(1L, me.limit - (now - start)); // 每次重算的話，外掛接住例外再試就會一直停下去
        }
        progress(me);
        settle();
        if (carryingLock) {
            Slot<R> waiting = token == me ? loans.peek().from : token;
            carriedLock.report(() -> me + " 帶著鎖停在工作單位之間，" + waiting
                + " 正在等那把鎖，只好讓它先往下走；" + waiting + " 可能正在它的區域做到一半");
        }
        me.callStart = now;
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return waited;
    }

    private boolean isOver(Slot<R> me, long waited) {
        List<Running<R>> running = new ArrayList<>();
        for (Slot<R> slot : active) {
            if (slot != me && slot.state == State.RUNNING) {
                running.add(new Running<>(slot.thread, slot.region));
            }
        }
        try {
            return me.patience.isOver(waited, running);
        } catch (Throwable e) {
            return true; // 丟出去的話會留在名單上，權利再也傳不下去
        }
    }

    /** 只能由等待的人發現：停住別人的執行緒可能一直不會回到這裡。 */
    private void reportLongBorrow(long now) {
        Slot<R> holder = exclusive;
        if (holder == null || !holder.abroad || holder.limit == 0L || holder.call != null || holder.reportedLong
            || now - holder.abroadSince < LONG_BORROW_NANOS) {
            return;
        }
        holder.reportedLong = true;
        longBorrow.report(() -> "外掛 " + holder.blame.plugin + " 存取別的區域之後，已經停住其他區域 "
            + (now - holder.abroadSince) / 1_000_000 + " ms（" + holder + "）。它可能正在等別的區域做完某件事，而那個區域正停著等它；"
            + "把 config/lightcone.yml 的 plugins.borrow-regions 設為 false 可以避免，但它存取別的區域時會丟出例外");
    }

    /**
     * 關閉伺服器後是否放棄等待。每次等待最多持續一段寬限時間；已經讓人等到逾時的執行緒，在它有進展之前不再等第二次，
     * 否則卡死的外掛會讓關閉伺服器的時間隨著呼叫次數一直累加。
     */
    private boolean giveUp(Slot<R> me, long start, long now) {
        boolean expired = now - (start - closedAt > 0 ? start : closedAt) >= config.closeGraceNanos();
        boolean needsEveryone = me.state == State.RESERVING || me.state == State.BORROWING;
        boolean hopeless = false;
        for (Slot<R> slot : active) {
            if (slot != me && slot.state == State.RUNNING && (slot == token || needsEveryone)) {
                slot.hung |= expired && now - slot.progressAt >= config.closeGraceNanos();
                hopeless |= slot.hung;
            }
        }
        return expired || hopeless;
    }

    private void progress(Slot<R> me) {
        if (closed) {
            me.progressAt = threads.nanoTime();
            me.hung = false;
        }
    }

    /** 試著自己往前走。查鎖很貴，只有 {@code probe} 為真時才查。 */
    private boolean advance(Slot<R> me, boolean probe) {
        switch (me.state) {
            case QUEUED, CLAIMING -> {
                if (me.state == State.QUEUED ? token == null : tokenFree()) {
                    token = me;
                } else if (probe && holderNeedsMyLock(me)) {
                    takeOver(me);
                } else {
                    return false;
                }
            }
            case RESERVING -> {
                if (token == null && othersStopped(me, probe)) {
                    token = me;
                    stopOthers(me);
                    me.used = true;
                } else if (probe && holderNeedsMyLock(me)) {
                    takeOver(me);
                } else {
                    return false;
                }
            }
            case BORROWING -> {
                if (!othersStopped(me, probe)) {
                    return false;
                }
                stopOthers(me);
            }
            case YIELDED -> {
                if (!probe || !holderNeedsMyLock(me)) {
                    return false;
                }
                takeOver(me);
            }
            default -> { // CLEAN、HELD：對方要等我放掉鎖，只能先往下走
                if (!probe || !holderNeedsMyLock(me)) {
                    return false;
                }
                overtake(token);
                if (token.blame != null) {
                    token.blame.lockPasses.increment();
                }
                me.state = exclusive == null ? State.RUNNING : State.HELD;
                return true;
            }
        }
        me.state = State.RUNNING;
        return true;
    }

    /** 預先要求獨占時，停在操作中途的不算停住：權杖空著，它們會自己做完。 */
    private boolean othersStopped(Slot<R> me, boolean probe) {
        boolean clean = me.state == State.RESERVING;
        for (Slot<R> slot : active) {
            if (slot == me || stopped(slot, clean)) {
                continue;
            }
            if (!probe || slot.state != State.RUNNING || !stuck(slot, id -> {
                if (id == me.thread.threadId()) {
                    return true;
                }
                for (Slot<R> owner : active) {
                    if (owner.thread.threadId() == id) {
                        return stopped(owner, clean);
                    }
                }
                return false;
            })) {
                return false;
            }
        }
        return true;
    }

    private static boolean stopped(Slot<?> slot, boolean clean) {
        return slot.state != State.RUNNING && !(clean && slot.state.midOperation());
    }

    private boolean holderNeedsMyLock(Slot<R> me) {
        return token != null && token != me && stuck(token, id -> id == me.thread.threadId());
    }

    /** 是否直接或間接在等某把鎖，而鎖的擁有者不會動。 */
    private boolean stuck(Slot<R> slot, LongPredicate motionless) {
        List<Long> chain = new ArrayList<>();
        long id = slot.thread.threadId();
        do {
            if (chain.contains(id)) {
                return false;
            }
            chain.add(id);
            id = threads.lockOwner(id);
            if (id == ThreadControl.NO_OWNER) {
                return false;
            }
        } while (!motionless.test(id));
        // 查前一段時後一段可能還在動，確定尾端不動之後要往回再查一次
        for (int i = chain.size() - 2; i >= 0; i--) {
            if (threads.lockOwner(chain.get(i)) != chain.get(i + 1)) {
                return false;
            }
        }
        return true;
    }

    /** 放掉 mutex 等到有進展或時間到，回來時重新持有。 */
    private void pause(Slot<R> me, long now, long nanos) {
        GateStats blame = me.state == State.YIELDED ? null : blamed(me);
        boolean queued = me.state == State.QUEUED;
        BooleanSupplier awake = () -> me.signal || queued && token == null;
        me.signal = false;
        unlock();
        if (!threads.spin(awake, Math.min(nanos, config.spinNanos()))) {
            me.parked = true;
            // 先公布 parked 再看一次條件：歸還的人是先改條件再看 parked，兩邊不會同時錯過
            if (!awake.getAsBoolean()) {
                threads.park(nanos);
            }
            me.parked = false;
        }
        long awakeAt = threads.nanoTime();
        if (blame != null) {
            blame.blockedNanos.add(awakeAt - now);
        }
        mutex.lock();
        if (me.wokenAt != 0) {
            long took = Math.clamp(awakeAt - me.wokenAt, 0L, MAX_WAKE_NANOS);
            me.wokenAt = 0;
            wakeNanos += (took - wakeNanos) / 8;
        }
    }

    /** 目前是誰讓 {@code me} 等。 */
    private GateStats blamed(Slot<R> me) {
        if (token != null) {
            return token == me ? null : token.blame;
        }
        for (Slot<R> slot : active) {
            if (slot != me && slot.state == State.RESERVING) {
                return slot.blame;
            }
        }
        return null;
    }

    /**
     * 收集狀態後交給另一條執行緒輸出：接收者可能又呼叫這個類別，用等待中的執行緒輸出會蓋掉它的等待狀態；
     * 也不能等離開等待才輸出，真的卡死的等待永遠不會離開。同時最多一份，上一份還沒輸出完就放棄並回傳 false。
     */
    private boolean report(String reason) {
        if (reporting != null && reporting.isAlive()) {
            return false;
        }
        String state;
        try {
            state = describeAll();
        } catch (Throwable e) {
            state = "無法輸出狀態：" + e.getClass().getName();
        }
        String text = reason + "\n" + state;
        try {
            // 繼承 ThreadLocal 會執行外掛的程式碼，而這裡還拿著 mutex
            reporting = Thread.ofPlatform().daemon().inheritInheritableThreadLocals(false).name("LightCone 外掛診斷").unstarted(() -> {
                try {
                    reporter.accept(text);
                } catch (Throwable ignored) {
                    // 沒有別的地方可以回報
                }
            });
            reporting.start();
            return true;
        } catch (Throwable e) {
            // 診斷失敗不可以影響等待中的操作，否則等待者會留在名單上，權利再也傳不下去
            return false;
        }
    }

    // ───── 統計與診斷 ─────

    private void chargeRun(Slot<R> me, long now) {
        if (me.call != null) {
            me.call.stats.runNanos.add(now - me.callStart);
        }
        me.callStart = now;
    }

    /** 依外掛名稱排序的統計快照。 */
    public Map<String, GateStats.Snapshot> stats() {
        Map<String, GateStats.Snapshot> result = new TreeMap<>();
        stats.forEach((plugin, entry) -> result.put(plugin, entry.snapshot()));
        return result;
    }

    /** 目前狀態與相關執行緒的堆疊，給逾時診斷用。 */
    public String dump() {
        mutex.lock();
        try {
            return describeAll();
        } finally {
            unlock();
        }
    }

    private String describeAll() {
        StringBuilder text = new StringBuilder("權杖：").append(token).append("，獨占：").append(exclusive)
            .append(closed ? "，已關閉\n" : "\n");
        for (Loan<R> loan : loans) {
            text.append("因為鎖而轉走：").append(loan.from).append(" → ").append(loan.to).append('\n');
        }
        for (Slot<R> slot : active) {
            text.append(describe(slot)).append('\n');
            StackTraceElement[] stack = slot.thread.getStackTrace();
            for (int i = 0; i < Math.min(stack.length, 20); i++) {
                text.append("    at ").append(stack[i]).append('\n');
            }
        }
        return text.toString();
    }

    /** 區域可能正在被別人修改，toString 失敗時改用類別名稱。 */
    private static String name(Object region) {
        try {
            return String.valueOf(region);
        } catch (Throwable e) {
            return region.getClass().getName() + "（" + e.getClass().getSimpleName() + "）";
        }
    }

    private String describe(Slot<R> slot) {
        long owner = threads.lockOwner(slot.thread.threadId());
        Call call = slot.call;
        return slot + "［" + slot.state + "，區域 " + name(slot.region)
            + (call == null ? "" : "，外掛 " + call.stats.plugin)
            + (slot.cause == null ? "" : "，原因 " + slot.cause.getClass().getName())
            + (slot.used ? "，權利保留到工作單位結束" : "")
            + (slot.touched ? "，區域被別人存取過" : "")
            + (owner == ThreadControl.NO_OWNER ? "" : "，等待執行緒 #" + owner + " 的鎖 " + threads.lockName(slot.thread.threadId()))
            + (slot.thread.isAlive() ? "］" : "，執行緒已結束］");
    }
}
