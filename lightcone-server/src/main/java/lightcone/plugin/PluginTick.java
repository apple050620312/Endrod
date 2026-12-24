package lightcone.plugin;

/**
 * 排隊執行的外掛看到的 tick。
 *
 * <p>全域區域和其他區域同時進行。直接讀全域的 tick 數，處理函式執行到一半就可能改變，也會比這個 tick 的同步工作先前進。
 * 這裡改成全域執行緒執行到外掛時，或是做完這個 tick 的同步工作之後才前進；每次取得權杖時記下，歸還之前不再改變。
 */
public final class PluginTick {

    /** 全域區域進行到的 tick。 */
    private static volatile int next;
    private static volatile int current;

    private PluginTick() {}

    /** 全域區域開始新的 tick。 */
    public static void start(final int tick) {
        next = tick;
    }

    /** 全域執行緒做完這個 tick 的同步工作。 */
    public static void advance() {
        current = next;
    }

    /** 剛取得權杖時呼叫。 */
    static void acquired(final PluginContext context) {
        if (context.home == null) {
            current = next; // 全域執行緒開始執行外掛，所有外掛一起進到這個 tick
        }
        context.tick = current;
        context.overtakes = PluginCalls.GATE.overtakes();
    }

    public static int get() {
        return PluginContext.inPluginCode() ? PluginContext.current().tick : current;
    }
}
