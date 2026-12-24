package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.bukkit.event.entity.EntityRemoveEvent;

/**
 * 核心呼叫實體上外掛可能覆寫的方法。外掛可以用自己產生的子類別頂替實體，這些呼叫不經過事件，也要排隊執行。
 * 原生的實體直接呼叫原本的方法。
 */
public final class PluginEntities {

    private PluginEntities() {}

    /** 等待期間實體可能已經移除、被換掉，或搬到別的區域。 */
    private static boolean lost(final PluginCalls.Scope queued, final Entity entity) {
        return queued != null && (entity.isRemoved() || !TickThread.isTickThreadFor(entity));
    }

    public static void tick(final Entity entity, final boolean riding) {
        final PluginCalls.Scope queued = PluginCalls.enterObject(entity);
        try {
            if (lost(queued, entity)) {
                return;
            }
            if (riding) {
                entity.rideTick();
            } else {
                entity.tick();
            }
        } finally {
            PluginCalls.leaveObject(queued, entity);
        }
    }

    public static void push(final Entity entity, final Entity by) {
        final PluginCalls.Scope queued = PluginCalls.enterObject(entity);
        try {
            if (!lost(queued, entity)) {
                entity.push(by);
            }
        } finally {
            PluginCalls.leaveObject(queued, entity);
        }
    }

    public static InteractionResult interact(final Entity entity, final Player player, final InteractionHand hand, final Vec3 location) {
        final PluginCalls.Scope queued = PluginCalls.enterObject(entity);
        try {
            return lost(queued, entity) ? InteractionResult.PASS : entity.interact(player, hand, location);
        } finally {
            PluginCalls.leaveObject(queued, entity);
        }
    }

    public static boolean hurt(final Entity entity, final ServerLevel level, final DamageSource source, final float damage) {
        final PluginCalls.Scope queued = PluginCalls.enterObject(entity);
        try {
            return !lost(queued, entity) && entity.hurtServer(level, source, damage);
        } finally {
            PluginCalls.leaveObject(queued, entity);
        }
    }

    public static void remove(final Entity entity, final Entity.RemovalReason reason, final EntityRemoveEvent.Cause cause) {
        final PluginCalls.Scope queued = PluginCalls.enterObject(entity);
        try {
            entity.remove(reason, cause);
        } finally {
            PluginCalls.leaveObject(queued, entity);
        }
    }

    public static void track(final ChunkMap.TrackedEntity tracker, final ServerPlayer player, final boolean update) {
        final PluginCalls.Scope queued = PluginCalls.enterObject(tracker.lightcone$pluginObject());
        try {
            if (update) {
                tracker.updatePlayer(player);
            } else {
                tracker.removePlayer(player);
            }
        } finally {
            PluginCalls.leaveObject(queued, tracker.lightcone$pluginObject());
        }
    }
}
