package lightcone.compat.victim;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 會在測試中被載入、停用、重新啟用的外掛。
 * 只透過 JDK 的 {@link Function} 溝通，測試外掛不需要引用這裡的類別。
 */
public final class VictimPlugin extends JavaPlugin implements Listener, Function<String, Object> {
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger syncRuns = new AtomicInteger();
    private final AtomicInteger asyncRuns = new AtomicInteger();
    private final AtomicInteger laterRuns = new AtomicInteger();
    private final AtomicInteger events = new AtomicInteger();

    @Override
    public void onLoad() {
        log.add("load primary=" + getServer().isPrimaryThread() + " enabled=" + isEnabled());
    }

    @Override
    public void onEnable() {
        log.add("enable primary=" + getServer().isPrimaryThread() + " enabled=" + isEnabled());
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getServicesManager().register(Function.class, this, this, ServicePriority.Normal);
    }

    @Override
    public void onDisable() {
        String schedule;
        try {
            getServer().getScheduler().runTask(this, () -> laterRuns.incrementAndGet());
            schedule = "accepted";
        } catch (RuntimeException e) {
            schedule = e.getClass().getSimpleName();
        }
        log.add("disable primary=" + getServer().isPrimaryThread() + " enabled=" + isEnabled() + " schedule=" + schedule);
    }

    @EventHandler
    public void onRedstone(BlockRedstoneEvent event) {
        events.incrementAndGet();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        log.add("command " + label + " " + String.join(",", args));
        return true;
    }

    @Override
    public Object apply(String request) {
        return switch (request) {
            case "tasks" -> {
                getServer().getScheduler().runTaskTimer(this, () -> syncRuns.incrementAndGet(), 1, 1);
                getServer().getScheduler().runTaskTimerAsynchronously(this, () -> asyncRuns.incrementAndGet(), 1, 1);
                getServer().getScheduler().runTaskLater(this, () -> laterRuns.incrementAndGet(), 15);
                yield null;
            }
            case "sync" -> syncRuns.get();
            case "async" -> asyncRuns.get();
            case "later" -> laterRuns.get();
            case "events" -> events.get();
            case "log" -> List.copyOf(log);
            default -> throw new IllegalArgumentException(request);
        };
    }
}
