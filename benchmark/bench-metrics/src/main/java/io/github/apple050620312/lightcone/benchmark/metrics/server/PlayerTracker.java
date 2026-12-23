package io.github.apple050620312.lightcone.benchmark.metrics.server;

import io.github.apple050620312.lightcone.benchmark.metrics.PlayerCounter;
import io.github.apple050620312.lightcone.benchmark.metrics.PlayerRegistry;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionKeys;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionSource;
import io.github.apple050620312.lightcone.benchmark.metrics.TickLog;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * 用公開的 entity scheduler 讓每位玩家每個 tick 計數一次。
 * 工作在擁有玩家的執行緒上執行，並且會跟著玩家換 region，所以計數器不必搬移。
 */
final class PlayerTracker {

    private static final Pattern BOT_NAME = Pattern.compile("b[0-9]{4}");

    private final Plugin plugin;
    private final RegionSource source;
    private final PlayerRegistry registry;
    private final TickLog tickLog;
    private final Consumer<String> warn;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    PlayerTracker(final Plugin plugin, final RegionSource source, final PlayerRegistry registry, final TickLog tickLog,
                  final Consumer<String> warn) {
        this.plugin = plugin;
        this.source = source;
        this.registry = registry;
        this.tickLog = tickLog;
        this.warn = warn;
    }

    void join(final Player player) {
        if (!BOT_NAME.matcher(player.getName()).matches()) {
            this.warn.accept("不記錄 " + player.getName() + "：契約只接受 b0000 格式的名稱");
            return;
        }
        final Session session = new Session(player, new PlayerCounter(player.getName(), System::nanoTime));
        final Session previous = this.sessions.put(player.getUniqueId(), session);
        if (previous != null) {
            previous.leave();
        }
        this.registry.add(session.counter);
        session.schedule();
    }

    void quit(final Player player) {
        final Session session = this.sessions.get(player.getUniqueId());
        if (session != null && session.player == player) {
            session.leave();
        }
    }

    void close() {
        this.sessions.values().forEach(Session::leave);
    }

    private final class Session implements Consumer<ScheduledTask>, Runnable {

        private final Player player;
        private final PlayerCounter counter;
        private volatile boolean left;
        private volatile ScheduledTask task;

        Session(final Player player, final PlayerCounter counter) {
            this.player = player;
            this.counter = counter;
        }

        void schedule() {
            this.task = this.player.getScheduler().runAtFixedRate(PlayerTracker.this.plugin, this, this, 1L, 1L);
            if (this.task == null) {
                this.leave(); // 玩家已經從伺服器移除
            }
        }

        /** 熱路徑。 */
        @Override
        public void accept(final ScheduledTask ignored) {
            final long key = PlayerTracker.this.source.currentRegionKey();
            if (key == RegionKeys.NONE) {
                PlayerTracker.this.tickLog.recordUnattributed();
            }
            this.counter.onTick(key, this.player.getX(), this.player.getZ());
        }

        /** 工作被取消。玩家只是暫時離開世界（例如死亡後重生）時要繼續計數。 */
        @Override
        public void run() {
            if (!this.left) {
                this.schedule();
            }
        }

        void leave() {
            this.left = true;
            this.counter.onLeave();
            PlayerTracker.this.sessions.remove(this.player.getUniqueId(), this);
            final ScheduledTask current = this.task;
            if (current != null) {
                current.cancel();
            }
        }
    }
}
