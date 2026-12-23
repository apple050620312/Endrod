package io.github.apple050620312.lightcone.benchmark.scenario.server;

import io.github.apple050620312.lightcone.benchmark.scenario.BenchException;
import io.github.apple050620312.lightcone.benchmark.scenario.Coordinator;
import io.github.apple050620312.lightcone.benchmark.scenario.ErrorCode;
import io.github.apple050620312.lightcone.benchmark.scenario.Flows;
import io.github.apple050620312.lightcone.benchmark.scenario.RunClock;
import io.github.apple050620312.lightcone.benchmark.scenario.RunSetup;
import java.util.logging.Level;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.plugin.java.JavaPlugin;

public final class BenchScenarioPlugin extends JavaPlugin {

    private Coordinator coordinator;

    @Override
    public void onEnable() {
        final Long t0 = Long.getLong("bench.t0UnixMs");
        final RunClock clock = RunClock.system(t0 == null ? System.currentTimeMillis() : t0);
        this.coordinator = new Coordinator(clock, json -> this.getLogger().info("BENCH " + json), (message, cause) -> {
            if (cause != null) {
                this.getLogger().log(Level.WARNING, message, cause);
            }
        });
        final TrackedHoppers hoppers = new TrackedHoppers();
        this.getServer().getPluginManager().registerEvents(new WorldGuard(this), this);
        this.getServer().getPluginManager().registerEvents(hoppers, this);
        // 第一個全域 tick 才算啟動完成，這時 console 已經可以收指令
        this.getServer().getGlobalRegionScheduler().run(this, task -> this.start(clock, t0, hoppers));
    }

    private void start(final RunClock clock, final Long t0, final TrackedHoppers hoppers) {
        try {
            if (t0 == null) {
                throw new BenchException(ErrorCode.INTERNAL, "沒有設定 -Dbench.t0UnixMs");
            }
            final RunSetup setup = RunSetup.load(System.getProperty("bench.runDir"), System.getProperty("bench.runId"));
            final PaperOps ops = new PaperOps(this, clock, hoppers,
                e -> this.coordinator.fatal(ErrorCode.INTERNAL, "tick 執行緒上的計數失敗：" + e, e));
            final Flows flows = setup.flows(ops, clock);
            this.coordinator.ready(flows, this.getPluginMeta().getVersion());
        } catch (final BenchException e) {
            this.coordinator.fatal(e.code(), e.getMessage(), e.getCause());
        } catch (final RuntimeException | LinkageError e) {
            this.coordinator.fatal(ErrorCode.INTERNAL, "啟動失敗：" + e, e);
        }
    }

    @Override
    public boolean onCommand(final CommandSender sender, final Command command, final String label, final String[] args) {
        if (sender instanceof ConsoleCommandSender) {
            this.coordinator.submit(args);
        } else {
            sender.sendPlainMessage("這個指令只能從 console 使用");
        }
        return true;
    }

    @Override
    public void onDisable() {
        if (this.coordinator != null) {
            this.coordinator.close();
        }
    }
}
