package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

/**
 * 排隊的外掛讀取自己區域以外的狀態之前呼叫。先停住其他區域再讀，讀到的內容到工作單位結束前都不會變；先讀再停的話，外掛
 * 會拿著過期的答案去修改，物品就會多出或消失。
 *
 * <p>只讀不寫，所以不像 {@link RegionAccess#beforeEntity} 那樣換掉目前區域，也不會為了沒有區域的位置建立區域。
 */
public final class PluginReads {

    /** 範圍超過這麼多個 section 就不逐一確認，只停住其他區域。 */
    private static final long MAX_SECTIONS = 4096L;

    private PluginReads() {}

    /** 直接讀取實體的欄位之前呼叫。 */
    public static void beforeEntity(final Entity entity) {
        if (PluginTiers.isActive() && PluginContext.inPluginCode() && !isGone(entity) && !TickThread.isTickThreadFor(entity)) {
            stopOwner(entity);
        }
    }

    /**
     * 不檢查位置就查到一個實體之後呼叫。
     *
     * @return 剛才停住了其他區域。等待期間它可能已經移除或換了世界，要重新查一次
     */
    public static boolean mustRepeat(final Entity found) {
        if (!PluginTiers.isActive() || found == null || !PluginContext.inPluginCode() || TickThread.isTickThreadFor(found)) {
            return false;
        }
        stopOwner(found);
        return true;
    }

    /** 讀取一段範圍內的方塊之前呼叫，座標是方塊座標。 */
    public static void beforeBlocks(final ServerLevel world, final double x1, final double z1, final double x2, final double z2) {
        if (!PluginTiers.isActive() || !PluginContext.inPluginCode()) {
            return;
        }
        final int shift = world.regioniser.sectionChunkShift;
        final int minX = Mth.floor(Math.min(x1, x2)) >> 4 >> shift;
        final int minZ = Mth.floor(Math.min(z1, z2)) >> 4 >> shift;
        final int maxX = Mth.floor(Math.max(x1, x2)) >> 4 >> shift;
        final int maxZ = Mth.floor(Math.max(z1, z2)) >> 4 >> shift;
        if ((maxX - minX + 1L) * (maxZ - minZ + 1L) > MAX_SECTIONS) {
            RegionAccess.claimShared();
            return;
        }
        for (int z = minZ; z <= maxZ; ++z) {
            for (int x = minX; x <= maxX; ++x) {
                RegionAccess.beforeRead(world, x << shift, z << shift);
            }
        }
    }

    /** 走訪整個世界的清單時，不用略過別的區域的內容：外掛已經停住其他區域，或在自己的執行緒上讀取。 */
    public static boolean seesEveryRegion() {
        return PluginTiers.isActive() && PluginContext.inPluginCode() || AsyncReads.isQueuedCaller();
    }

    /** 讀寫襲擊之前呼叫。襲擊由中心所在的區域執行，中心移動時可能暫時沒有區域。 */
    public static void beforeRaid(final Level level, final Raid raid) {
        if (PluginTiers.isActive() && PluginContext.inPluginCode() && level instanceof final ServerLevel world && !raid.ownsRaid(world)) {
            RegionAccess.claimShared();
            final BlockPos center = raid.getCenter();
            if (center != null) {
                RegionAccess.beforeRead(world, center.getX() >> 4, center.getZ() >> 4);
            }
        }
    }

    /** 永久離開世界的實體不會再變，也不會回來，不必為它停住其他區域。玩家死亡後會用同一個物件重生，所以只算離線。 */
    static boolean isGone(final Entity entity) {
        final Entity.RemovalReason reason = entity.getRemovalReason();
        return reason != null
            && (entity instanceof ServerPlayer ? reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER : reason != Entity.RemovalReason.CHANGED_DIMENSION);
    }

    private static void stopOwner(final Entity entity) {
        // 停住之後位置才不會變。正在傳送的實體不屬於任何區域，只能靠這一步
        RegionAccess.claimShared();
        ChunkPos last = null;
        while (entity.level() instanceof final ServerLevel world && !entity.chunkPosition().equals(last)) {
            last = entity.chunkPosition();
            RegionAccess.beforeRead(world, last.x(), last.z());
        }
    }
}
