package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import lightcone.command.Functions;
import lightcone.world.WorldUnloadedException;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.RegisteredListener;
import org.jspecify.annotations.Nullable;

/**
 * 會通知外掛的動作，在讀取「之後還要用的狀態」之前先取得外掛權杖，保留到工作單位結束。這樣從讀取到寫回之間不會有
 * 別的外掛執行，結果和所有程式碼都在同一條執行緒上依序執行相同。
 *
 * <p>沒有載入排隊的外掛，或它們都沒有監聽這些事件時，立刻返回 false，不取得也不等待。可以重複呼叫：這個工作單位
 * 已經持有時立刻返回 false。持有區塊系統的鎖時不可以呼叫；真的發生時不會等待，只留下診斷。
 */
public final class ActionHold {

    private static final String ANY_NAME = "（多種事件）";

    /** 一個動作從讀取到寫回之間可能觸發的事件。建立一次放在 static final 欄位，不要每次建立。 */
    public static final class Events {
        private final HandlerList[] handlers;

        private Events(final HandlerList[] handlers) {
            this.handlers = handlers;
        }

        /** 只有標示支援的監聽者需要：別的區域可能在等它做完某件事，不可以一直等下去。 */
        private boolean onlyNative() {
            if (!NativeAccess.waitsInEvents()) {
                return false;
            }
            if (!PluginTiers.hasQueued()) {
                return this.handlers != null || !Functions.hasTriggers();
            }
            if (this.handlers == null) {
                return false;
            }
            for (final HandlerList list : this.handlers) {
                for (final RegisteredListener listener : list.getRegisteredListeners()) {
                    if (PluginTiers.isQueued(listener)) {
                        return false;
                    }
                }
            }
            return true;
        }

        /** 統計時歸在哪個外掛；沒有排隊的監聽者時是 {@code null}。 */
        private String listener() {
            if (this.handlers == null) {
                return ANY_NAME; // 有排隊的外掛，或有會執行函式的資料包
            }
            for (final HandlerList list : this.handlers) {
                for (final RegisteredListener listener : list.getRegisteredListeners()) {
                    if (PluginTiers.isQueued(listener) || NativeAccess.waitsIn(listener)) {
                        return listener.getPlugin().getName();
                    }
                }
            }
            return null;
        }
    }

    /**
     * 可能觸發的事件太多、列不完時使用：有任何排隊的外掛就取得。每個 tick 都會執行的地方，要先用成本低的條件確認這次真的
     * 可能執行到外掛，例如熔爐與釀造台只在有外掛登記帶條件的配方時使用。
     */
    public static final Events ANY = new Events(null);

    private ActionHold() {}

    public static Events events(final HandlerList... handlers) {
        return new Events(handlers);
    }

    /** 觸發的函式只有在已經持有權杖時才能當場執行，所以載入會執行函式的資料包時，也算有人監聽 {@link #ANY}。 */
    private static boolean wanted() {
        return PluginTiers.hasQueued() || NativeAccess.waitsInEvents() || Functions.hasTriggers() && PluginTiers.isActive();
    }

    /**
     * 工作單位開始之前呼叫，還沒有做到一半的操作。前一個操作留下的函式會先執行。
     *
     * @return 等待過：對象可能已經被移走，或搬到別的區域，兩者都要重新確認
     */
    public static boolean beforeUnit(final Events events) {
        return wanted() && (Functions.runDeferred() | TrackingEvents.finish() | acquire(events, true));
    }

    /**
     * 動作讀取狀態之前呼叫。這時還不可以改過任何東西，除非重做時會跳過。
     *
     * @return 等待過：先前讀到的狀態都可能過期，要從頭重做這個動作，並確認對象還在。對象被搬到別的區域時仍然可以存取
     */
    public static boolean beforeAction(final Events events) {
        return wanted() && acquire(events, false);
    }

    /** 和 {@link #beforeAction(Events)} 相同，用在已經知道是哪個排隊的外掛時。 */
    public static boolean beforeAction(final String plugin) {
        return Thread.currentThread() instanceof final TickThread thread && canAcquire(thread.lightcone$plugins) && acquire(thread.lightcone$plugins, plugin, null, false);
    }

    /**
     * 和 {@link #beforeAction(Events)} 相同，但做完這一步就用 {@link #afterStep} 歸還，不留到工作單位結束。給同一個工作單位裡
     * 可能連續做很多次、每次各自完整的步驟使用：一直留著的話，別的區域要等全部做完才能執行外掛。
     *
     * @return 這次才取得，做完要呼叫 {@link #afterStep}。這個工作單位原本就持有時是 false：前面的操作還要靠它，不可以歸還
     */
    static boolean beforeStep(final Events events) {
        if (!wanted() || PluginCalls.GATE.hasToken()) {
            return false;
        }
        final boolean kept = PluginCalls.GATE.isKept();
        acquire(events, false);
        return !kept && PluginCalls.GATE.hasToken();
    }

    /** 這一步裡存取過別的區域時不會歸還，仍留到工作單位結束。 */
    static void afterStep() {
        PluginCalls.GATE.releaseToken();
    }

    /**
     * 操作途中有沒有可能等待。不成立時不會等到別人，不必先記下狀態留著比對，也不必找出要替哪些事件取得權杖。
     *
     * <p>只有原版指令使用協調器時是 false：操作做到一半時觸發的指令沒有持有權杖就會延後，不會等待；別的區域的指令也要等
     * 這個操作做完才能改動這裡。載入會執行函式的資料包之後，操作途中會先取得權杖，所以要算在內。
     */
    public static boolean isActive() {
        return wanted() && Thread.currentThread() instanceof TickThread;
    }

    /** 觸發事件之前呼叫，之後交給 {@link #waitedSince}。用在次數非常多、不適合先取得權杖的事件。 */
    public static int mark() {
        return PluginTiers.isActive() && Thread.currentThread() instanceof final TickThread thread ? thread.lightcone$plugins.waits : 0;
    }

    /** 從 {@link #mark} 之後，這條執行緒是否等待過權杖。等待過才需要比對狀態；沒有等待時，處理函式自己造成的改變照 Paper 的規則處理。 */
    public static boolean waitedSince(final int mark) {
        return mark() != mark;
    }

    private static boolean acquire(final Events events, final boolean unit) {
        if (!(Thread.currentThread() instanceof final TickThread thread)) {
            return false;
        }
        final PluginContext context = thread.lightcone$plugins;
        if (!canAcquire(context)) {
            return false;
        }
        final String plugin = events.listener();
        return plugin != null && acquire(context, plugin, events, unit);
    }

    /** 外掛程式碼內已經持有；沒有工作單位時沒有歸還的時機。 */
    private static boolean canAcquire(final PluginContext context) {
        return context.depth == 0 && context.inUnit;
    }

    /** @param events 要替哪些事件取得；已經知道是哪個排隊的外掛時是 null */
    private static boolean acquire(final PluginContext context, final String plugin, final @Nullable Events events, final boolean unit) {
        if (context.areaLocks != 0) {
            PluginCalls.reportAreaLock(plugin);
            return false;
        }
        if (unit) {
            RegionAccess.release(context);
        }
        final boolean held = PluginCalls.GATE.hasToken();
        final long limit = !held && events != null && events.onlyNative() ? NativeAccess.WAIT_LIMIT_NANOS : 0L;
        final boolean waited = PluginCalls.waited(context, unit ? PluginCalls.GATE.holdToken(plugin, limit) : PluginCalls.GATE.keepToken(plugin, limit));
        if (!held && (limit == 0L || PluginCalls.GATE.hasToken())) {
            PluginTick.acquired(context);
            WorldUnloadedException.check();
        }
        return waited;
    }
}
