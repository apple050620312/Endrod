package io.github.apple050620312.lightcone.benchmark.scenario.server;

import io.github.apple050620312.lightcone.benchmark.scenario.BlockPos;
import io.github.apple050620312.lightcone.benchmark.scenario.RigPlan;
import io.github.apple050620312.lightcone.benchmark.scenario.SiteCounter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryMoveItemEvent;

/** 計算指定漏斗搬出的物品數。事件在漏斗所在的 region 執行緒上觸發。 */
final class TrackedHoppers implements Listener {

    private record Target(SiteCounter counter, int index) {}

    private final Map<BlockPos, Target> targets = new ConcurrentHashMap<>();

    void add(final SiteCounter counter) {
        final List<RigPlan.Hopper> hoppers = counter.plan().hoppers();
        for (int i = 0; i < hoppers.size(); ++i) {
            this.targets.put(hoppers.get(i).counted(), new Target(counter, i));
        }
    }

    void remove(final SiteCounter counter) {
        this.targets.values().removeIf(target -> target.counter() == counter);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(final InventoryMoveItemEvent event) {
        final Location at = event.getSource().getLocation();
        if (at == null) {
            return;
        }
        final Target target = this.targets.get(new BlockPos(at.getBlockX(), at.getBlockY(), at.getBlockZ()));
        if (target != null) {
            target.counter().hopperMoved(target.index(), event.getItem().getAmount());
        }
    }
}
