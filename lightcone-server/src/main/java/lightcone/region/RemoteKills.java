package lightcone.region;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import org.slf4j.Logger;

/**
 * 擊殺者在別的區域時的歸屬。
 *
 * <p>只處理玩家：擊殺數、分數與進度都只對玩家有意義。結果透過 {@link PlayerInbox} 交給玩家自己的 tick，
 * 判定進度需要讀取死者與投射物，所以一併交出沒有加入世界的副本。
 */
public final class RemoteKills {

    private static final Logger LOGGER = LogUtils.getLogger();

    private RemoteKills() {}

    /** 造成傷害的物體屬於別的區域的玩家時回傳那位玩家。傷害來源已經知道是誰時回傳 null。 */
    public static ServerPlayer responsible(final DamageSource source, final Entity victim) {
        final Entity direct = source.getDirectEntity();
        if (direct == null || source.getEntity() != null && source.getEntity() != direct) {
            return null;
        }
        final EntityReference<?> owner = switch (direct) {
            case Projectile projectile -> projectile.owner;
            case PrimedTnt tnt -> tnt.owner;
            case AreaEffectCloud cloud -> cloud.owner;
            default -> null;
        };
        return PlayerView.remotePlayer(owner, victim.level());
    }

    /** 最近打傷 {@code victim} 的玩家在別的區域時回傳那位玩家。 */
    public static ServerPlayer credit(final LivingEntity victim) {
        return PlayerView.remotePlayer(victim.lastHurtByPlayer, victim.level());
    }

    /** {@code victim} 死亡、而且目前區域找不到擊殺者時呼叫。@return 有交給別的區域的玩家 */
    public static boolean award(final LivingEntity victim, final DamageSource source) {
        final ServerPlayer killer = credit(victim);
        if (killer == null) {
            return false;
        }
        final String name = victim.getScoreboardName();
        final EntityType<?> type = victim.getType();
        // 玩家無法複製，所以跨區擊殺玩家不觸發進度
        final Entity copy = victim instanceof Player ? null : copy(victim);
        final Entity direct = copy(source.getDirectEntity());
        final boolean byKiller = source.getEntity() == killer || responsible(source, victim) == killer;
        final Entity cause = byKiller ? null : copy(source.getEntity());
        return killer.lightcone$inbox.offer(player -> player.lightcone$awardRemoteKill(
            name, type, byKiller, copy, new DamageSource(source.typeHolder(), direct, byKiller ? player : cause, source.sourcePositionRaw())
        ));
    }

    /** 不加入世界的副本，交出去之後只有收到的執行緒會用。無法複製時回傳 null。 */
    private static Entity copy(final Entity entity) {
        if (entity == null || entity instanceof Player || !TickThread.isTickThreadFor(entity)) {
            return null;
        }
        try {
            final TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, entity.registryAccess());
            entity.saveWithoutId(output);
            final Entity copy = entity.getType().create(entity.level(), EntitySpawnReason.LOAD);
            if (copy != null) {
                final CompoundTag data = output.buildResult();
                data.remove("RaidId"); // 載入時會取代襲擊名單裡的本尊，那一波就永遠打不完
                copy.load(TagValueInput.create(ProblemReporter.DISCARDING, entity.registryAccess(), data));
            }
            return copy;
        } catch (final Exception ex) {
            LOGGER.warn("無法複製 {}，跨區擊殺不會觸發相關的進度", entity.getType(), ex);
            return null;
        }
    }
}
