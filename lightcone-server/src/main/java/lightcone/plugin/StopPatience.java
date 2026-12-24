package lightcone.plugin;

import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import net.minecraft.world.level.ChunkPos;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jspecify.annotations.Nullable;

/**
 * 替標示支援的外掛停住所有區域時，什麼時候放棄。
 *
 * <p>外掛可能在區域執行緒上等這件事做完，而這件事又在等那個區域停住，兩邊永遠等不到。等超過 {@link #GRACE_NANOS} 之後，沒停住的
 * 區域都停在外掛自己的等待裡就放棄；還在執行的話，可能只是伺服器很忙，繼續等到 {@link #LIMIT_NANOS} 為止。
 */
final class StopPatience implements PluginGate.Patience<Object> {

    static final long GRACE_NANOS = TimeUnit.SECONDS.toNanos(1L);
    static final long LIMIT_NANOS = TimeUnit.SECONDS.toNanos(30L);
    private static final long INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(50L);
    /** 伺服器自己的類別。外掛呼叫這些方法時，方法裡的等待會自己結束，例如載入區塊。 */
    private static final String[] SERVER = {
        "net.minecraft.", "com.mojang.", "org.bukkit.", "org.spigotmc.", "io.papermc.", "com.destroystokyo.paper.", "ca.spottedleaf.", "lightcone."};
    /** 例外：等排程的工作做完，和等 {@code CompletableFuture} 一樣。 */
    private static final String SCHEDULED = "org.bukkit.craftbukkit.scheduler.CraftFuture";

    /** @param plugin 正在等待的外掛；還在執行時是 {@code null} */
    record Blocker(PluginGate.Running<Object> running, @Nullable String plugin) {}

    private final Function<Thread, @Nullable String> waiting;
    private long next = GRACE_NANOS;
    private boolean suspected;
    private List<Blocker> blockers = List.of();

    StopPatience() {
        // 之後在協調器裡查詢，那時不可以再碰外掛清單的鎖
        final Map<String, String> loaders = new HashMap<>();
        for (final Plugin plugin : Bukkit.getPluginManager().getPlugins()) {
            final ClassLoader loader = plugin.getClass().getClassLoader();
            if (loader != null && loader.getName() != null) {
                loaders.put(loader.getName(), plugin.getName());
            }
        }
        this(thread -> {
            final Thread.State state = thread.getState();
            return state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING ? waitingPlugin(thread.getStackTrace(), loaders) : null;
        });
    }

    /** @param waiting 執行緒正停在哪個外掛自己的等待裡，沒有時是 {@code null} */
    StopPatience(final Function<Thread, @Nullable String> waiting) {
        this.waiting = waiting;
    }

    @Override
    public boolean isOver(final long waitedNanos, final List<PluginGate.Running<Object>> running) {
        if (waitedNanos < this.next) {
            return false;
        }
        this.next = waitedNanos + INTERVAL_NANOS;
        final List<Blocker> found = new ArrayList<>();
        boolean stuck = !running.isEmpty();
        for (final PluginGate.Running<Object> each : running) {
            final String plugin = this.waiting.apply(each.thread());
            stuck &= plugin != null;
            found.add(new Blocker(each, plugin));
        }
        // 只看一次的話，可能剛好碰到馬上就會結束的等待
        if (stuck && this.suspected || waitedNanos >= LIMIT_NANOS) {
            this.blockers = found;
            return true;
        }
        this.suspected = stuck;
        return false;
    }

    /** 沒有取得時要丟出的例外。會讀取區域的資料，不可以在協調器裡呼叫。 */
    RuntimeException failure(final String caller) {
        return this.blockers.isEmpty() ? new CrossRegionConflictException(caller, "伺服器正在關閉，不能停住其他區域")
            : new StuckRegionsException(this.describe());
    }

    private String describe() {
        final StringBuilder text = new StringBuilder("其他區域一直沒有停住");
        boolean waits = false;
        for (final Blocker blocker : this.blockers) {
            text.append("；").append(name(blocker.running().region()));
            if (blocker.plugin() == null) {
                text.append("還沒做完手上的工作");
            } else {
                waits = true;
                text.append("裡，外掛 ").append(blocker.plugin()).append(" 正停著等待結果");
            }
        }
        if (waits) {
            text.append("。建立與卸載世界要先停住所有區域，所以外掛不可以在區域執行緒上等它完成，請改用回呼");
        }
        return text.toString();
    }

    private static String name(final @Nullable Object region) {
        if (region instanceof final ThreadedRegion<?, ?> threaded) {
            try {
                final ChunkPos center = threaded.getCenterChunk();
                final String world = threaded.regioniser.world.getWorld().getName();
                return "世界 " + world + (center == null ? " 的區域" : " 區塊 " + center.x() + ", " + center.z() + " 一帶的區域");
            } catch (final RuntimeException ex) {
                return "某個區域";
            }
        }
        return "全域 tick";
    }

    /**
     * 從最近的呼叫往外找，先碰到外掛還是伺服器。JDK 與函式庫只是替別人等，略過。
     *
     * @param loaders 載入器的名稱屬於哪個外掛
     */
    static @Nullable String waitingPlugin(final StackTraceElement[] stack, final Map<String, String> loaders) {
        for (final StackTraceElement frame : stack) {
            final String loader = frame.getClassLoaderName();
            final String plugin = loader == null ? null : loaders.get(loader);
            if (plugin != null) {
                return plugin;
            }
            if (!frame.getClassName().equals(SCHEDULED)) {
                for (final String server : SERVER) {
                    if (frame.getClassName().startsWith(server)) {
                        return null;
                    }
                }
            }
        }
        return null;
    }
}
