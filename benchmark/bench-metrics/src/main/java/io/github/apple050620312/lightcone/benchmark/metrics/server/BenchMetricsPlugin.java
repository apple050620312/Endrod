package io.github.apple050620312.lightcone.benchmark.metrics.server;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import io.github.apple050620312.lightcone.benchmark.metrics.EventSink;
import io.github.apple050620312.lightcone.benchmark.metrics.MetricsEngine;
import io.github.apple050620312.lightcone.benchmark.metrics.PlayerRegistry;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionKeys;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionSource;
import io.github.apple050620312.lightcone.benchmark.metrics.RegionSourceException;
import io.github.apple050620312.lightcone.benchmark.metrics.RunClock;
import io.github.apple050620312.lightcone.benchmark.metrics.TickLog;
import io.papermc.paper.ServerBuildInfo;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 外掛進入點：把伺服器事件接到不依賴伺服器的量測核心。 */
public final class BenchMetricsPlugin extends JavaPlugin implements EventSink {

    private final PlayerRegistry registry = new PlayerRegistry();
    private final TickLog tickLog = new TickLog();
    private MetricsEngine engine;

    @Override
    public void onEnable() {
        final String runDirectory = System.getProperty("bench.runDir");
        final Long t0UnixMs = Long.getLong("bench.t0UnixMs");
        if (runDirectory == null || System.getProperty("bench.runId") == null || t0UnixMs == null) {
            this.getLogger().severe("缺少 -Dbench.runDir、-Dbench.runId 或 -Dbench.t0UnixMs，不啟用");
            this.getServer().getPluginManager().disablePlugin(this);
            return;
        }
        this.engine = new MetricsEngine(RunClock.system(t0UnixMs), Path.of(runDirectory),
            this.getPluginMeta().getVersion(), this.registry, this.tickLog, this);
        // 第一個全域 tick 時所有世界都已載入，伺服器也開始運作
        this.getServer().getGlobalRegionScheduler().run(this, task -> this.connect());
    }

    private void connect() {
        final List<World> worlds = List.copyOf(this.getServer().getWorlds());
        final RegionSource source;
        try {
            source = RegionSources.create(this.getServer(), ServerBuildInfo.buildInfo().brandId().asString(), worlds);
        } catch (final RegionSourceException e) {
            this.engine.start(() -> { });
            this.engine.regionSourceFailed(e.getMessage());
            return;
        }
        final PlayerTracker players = new PlayerTracker(this, source, this.registry, this.tickLog, this::warn);
        final TickListener listener = new TickListener(source, this.tickLog, players);
        this.getServer().getPluginManager().registerEvents(listener, this);
        this.getServer().getOnlinePlayers().forEach(players::join);
        this.engine.start(() -> {
            HandlerList.unregisterAll(listener);
            players.close();
        });
        this.engine.ready(source, worlds.stream().map(world -> world.getKey().asString()).toList());
    }

    @Override
    public void onDisable() {
        if (this.engine != null) {
            this.engine.shutdown();
        }
    }

    @Override
    public boolean onCommand(final CommandSender sender, final Command command, final String label,
                             final String[] arguments) {
        if (sender instanceof ConsoleCommandSender) {
            this.engine.submit(arguments);
        } else {
            sender.sendMessage("只接受來自 console 的指令");
        }
        return true;
    }

    @Override
    public void event(final String json) {
        this.getLogger().info("BENCH " + json);
    }

    @Override
    public void warn(final String message) {
        this.getLogger().warning(message);
    }

    private record TickListener(RegionSource source, TickLog tickLog, PlayerTracker players) implements Listener {

        /** 熱路徑：分區伺服器在每個 region 的 tick 結束時，於該 region 的執行緒上觸發。 */
        @EventHandler(priority = EventPriority.MONITOR)
        public void onTickEnd(final ServerTickEndEvent event) {
            final long endNanos = System.nanoTime();
            final long key = this.source.currentRegionKey();
            if (key == RegionKeys.NONE) {
                this.tickLog.recordUnattributed();
            } else {
                this.tickLog.record(key, endNanos, Math.max(0L, Math.round(event.getTickDuration() * 1.0E6)));
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onJoin(final PlayerJoinEvent event) {
            this.players.join(event.getPlayer());
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onQuit(final PlayerQuitEvent event) {
            this.players.quit(event.getPlayer());
        }
    }
}
