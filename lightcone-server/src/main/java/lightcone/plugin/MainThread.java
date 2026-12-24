package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.concurrent.locks.LockSupport;

/**
 * 排隊的外掛看到的主執行緒。
 *
 * <p>外掛常把啟用時的 {@code Thread.currentThread()} 記下來，之後用來判斷是不是主執行緒。同步的外掛程式碼其實由各區域的
 * 執行緒輪流執行，所以載入外掛的類別時（{@link PaperView#rewrite}）把相關的呼叫換成這裡的方法：持有權杖時得到的一律是
 * 伺服器啟動時的那條執行緒，也就是外掛啟用時看到的同一個物件。外掛自己的執行緒與非同步工作得到真正的執行緒。
 *
 * <p>那條執行緒啟動完就一直睡著，所以會影響執行緒本身的操作（中斷、喚醒、堆疊、類別載入器）都要轉給真正在執行的那一條。
 * 沒有改寫的程式碼（伺服器與 JDK）看到的一直是真正的執行緒。
 */
public final class MainThread {

    /** 建立伺服器時設定，之後不變；其他執行緒都在那之後才開始。 */
    private static Thread main;
    /** {@link #main} 原本的類別載入器。 */
    private static ClassLoader original;
    /** 外掛換掉、還沒換回來的類別載入器，只有持有權杖的執行緒會改。沒有換掉時 {@link #replaced} 是 false。 */
    private static ClassLoader loader;
    private static boolean replaced;
    /** 有人喚醒過主執行緒，下一次 park 要立刻回來。喚醒時可能還沒有執行緒在執行外掛，不能只轉給當時的那一條。 */
    private static volatile boolean permit;

    private MainThread() {}

    /** 建立伺服器時呼叫。 */
    public static void bind(final Thread thread) {
        main = thread;
        original = thread.getContextClassLoader();
    }

    /**
     * 目前的執行緒是否正在當主執行緒。外掛卡在鎖上時權杖可能暫時借給別人，剛從鎖上醒來的執行緒要先等對方歸還，
     * 所以同一時間只會有一條執行緒得到 true。
     */
    static boolean isCurrent() {
        return isCurrent(Thread.currentThread());
    }

    private static boolean isCurrent(final Thread thread) {
        if (!(thread instanceof TickThread tick)) {
            return false;
        }
        final PluginContext context = tick.lightcone$plugins;
        if (context.depth == 0) {
            return thread == main; // 啟動時載入外掛，還沒有權杖
        }
        if (context.areaLocks == 0) {
            PluginCalls.GATE.checkOwned();
        }
        return main != null;
    }

    /** 真正在執行 {@code thread} 的執行緒。主執行緒沒有在執行外掛時就是它自己。 */
    private static Thread carrier(final Thread thread) {
        if (thread != main || thread == null) {
            return thread;
        }
        final Thread current = Thread.currentThread();
        if (isCurrent(current)) {
            return current;
        }
        final Thread holder = PluginCalls.GATE.tokenThread();
        return holder == null ? thread : holder;
    }

    // ───── 類別載入器 ─────

    /** 最外層的外掛呼叫開始。外掛在別的執行緒上換掉類別載入器而沒有換回來時，這裡也要看得到。 */
    static void entered(final PluginContext context) {
        if (replaced) {
            apply(Thread.currentThread(), context, loader);
        }
    }

    /** 最外層的外掛呼叫結束。核心使用自己的類別載入器。 */
    static void exited(final PluginContext context) {
        if (context.loaderReplaced) {
            Thread.currentThread().setContextClassLoader(context.ownLoader);
            context.ownLoader = null;
            context.loaderReplaced = false;
        }
    }

    private static void apply(final Thread thread, final PluginContext context, final ClassLoader value) {
        if (!context.loaderReplaced && thread != main) {
            context.ownLoader = thread.getContextClassLoader();
            context.loaderReplaced = true;
        }
        thread.setContextClassLoader(value);
    }

    // ───── 由改寫後的外掛呼叫，名稱與參數和被取代的方法對應 ─────

    public static Thread currentThread() {
        final Thread thread = Thread.currentThread();
        return isCurrent(thread) ? main : thread;
    }

    public static ClassLoader getContextClassLoader(final Thread thread) {
        return carrier(thread).getContextClassLoader();
    }

    public static void setContextClassLoader(final Thread thread, final ClassLoader value) {
        final Thread current = Thread.currentThread();
        if (thread != main || thread == null || !isCurrent(current)) {
            thread.setContextClassLoader(value);
            return;
        }
        apply(current, ((TickThread)current).lightcone$plugins, value);
        loader = value;
        replaced = value != original;
    }

    public static void interrupt(final Thread thread) {
        carrier(thread).interrupt();
    }

    public static boolean isInterrupted(final Thread thread) {
        return carrier(thread).isInterrupted();
    }

    public static Thread.State getState(final Thread thread) {
        return carrier(thread).getState();
    }

    public static StackTraceElement[] getStackTrace(final Thread thread) {
        final Thread carrier = carrier(thread);
        final StackTraceElement[] trace = carrier.getStackTrace();
        if (carrier != Thread.currentThread() || trace.length < 2) {
            return trace;
        }
        // 外掛用固定的位置找呼叫者，多出來的這一層要拿掉
        final StackTraceElement[] seen = new StackTraceElement[trace.length - 1];
        seen[0] = trace[0];
        System.arraycopy(trace, 2, seen, 1, seen.length - 1);
        return seen;
    }

    public static void unpark(final Thread thread) {
        if (thread != null && thread == main) {
            permit = true;
            LockSupport.unpark(PluginCalls.GATE.tokenThread());
        }
        LockSupport.unpark(thread);
    }

    public static Object getBlocker(final Thread thread) {
        return LockSupport.getBlocker(carrier(thread));
    }

    public static void park() {
        if (!takePermit()) {
            LockSupport.park();
            takePermit();
        }
    }

    public static void park(final Object blocker) {
        if (!takePermit()) {
            LockSupport.park(blocker);
            takePermit();
        }
    }

    public static void parkNanos(final long nanos) {
        if (!takePermit()) {
            LockSupport.parkNanos(nanos);
            takePermit();
        }
    }

    public static void parkNanos(final Object blocker, final long nanos) {
        if (!takePermit()) {
            LockSupport.parkNanos(blocker, nanos);
            takePermit();
        }
    }

    public static void parkUntil(final long deadline) {
        if (!takePermit()) {
            LockSupport.parkUntil(deadline);
            takePermit();
        }
    }

    public static void parkUntil(final Object blocker, final long deadline) {
        if (!takePermit()) {
            LockSupport.parkUntil(blocker, deadline);
            takePermit();
        }
    }

    private static boolean takePermit() {
        if (!isCurrent() || !permit) { // 先確認自己是主執行緒，之後的喚醒才一定會轉給這條執行緒
            return false;
        }
        permit = false;
        return true;
    }
}
