package io.github.apple050620312.lightcone.benchmark.scenario.server;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.ItemDespawnEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/** 讓生物與掉落物的數量只由布置決定。 */
final class WorldGuard implements Listener {

    private final NamespacedKey key;

    WorldGuard(final Plugin plugin) {
        this.key = markerKey(plugin);
    }

    private static NamespacedKey markerKey(final Plugin plugin) {
        return new NamespacedKey(plugin, "mob");
    }

    /** 必須在加入世界之前標記。 */
    static void mark(final Plugin plugin, final Entity entity) {
        entity.getPersistentDataContainer().set(markerKey(plugin), PersistentDataType.BOOLEAN, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawn(final CreatureSpawnEvent event) {
        if (!event.getEntity().getPersistentDataContainer().has(this.key)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBreed(final EntityBreedEvent event) {
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onTransform(final EntityTransformEvent event) {
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDespawn(final ItemDespawnEvent event) {
        event.setCancelled(true);
    }
}
