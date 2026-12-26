package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.ChunkEntitySlices;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.NewChunkHolder;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import lightcone.event.TravelEvents;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * 外掛直接改實體的座標，而且新的位置屬於別的區域。標示支援的外掛要先借得到兩邊的區域，見 {@link NativeAccess}。
 *
 * <p>核心在換區塊時只更新區塊的實體登記。每個區域另外有自己的名單（要執行 tick 的、有路徑的、要追蹤的……），只改登記的話，
 * 實體的區塊在一個區域，名單卻在另一個區域，之後任何一邊的區塊改變狀態都會丟例外，發生在區塊的 tick 時整個伺服器會停止。
 * 這裡讓同一個物件連同名單一起換過去，結果和單一主執行緒的伺服器相同。
 *
 * <p>玩家與乘坐中的實體還牽涉到連線、區塊載入與彼此的位置，改用同步傳送整組搬。
 */
public final class DirectMoves {

    /** {@link #before} 之後，呼叫者該怎麼做。 */
    public enum Next {
        /** 沒有跨區，或不必取得就可以存取兩邊：照原本的方式繼續，由呼叫者確認擁有權。 */
        CHECK,
        /** 兩邊的區域都已經取得，目前區域是目的地：直接寫入座標。再確認一次擁有權會換回出發的那一邊。 */
        WRITE,
        /** 已經用別的方式處理完，或這次不應該移動：不可以再寫入座標。 */
        STOP
    }

    private static final int MAX_ROUNDS = 16;

    private DirectMoves() {}

    /**
     * 每次改座標都會呼叫，換了區塊而且有外掛時才需要繼續檢查。
     */
    public static boolean mayCross(final Entity entity, final double x, final double z) {
        return PluginTiers.isActive() && (Mth.floor(x) >> 4 != entity.chunkPosition().x() || Mth.floor(z) >> 4 != entity.chunkPosition().z());
    }

    /**
     * 改座標之前先停住兩邊的區域。改了之後才等待的話，這段期間執行的其他外掛會看到座標與登記不一致的實體。
     *
     * @throws lightcone.region.NotOwnedException 現在不能取得兩邊的區域，沒有改變任何狀態
     */
    public static Next before(final Entity entity, final double x, final double y, final double z) {
        if (!isInWorld(entity) || !(entity.level() instanceof final ServerLevel world)) {
            return Next.CHECK;
        }
        final int chunkX = Mth.floor(x) >> 4;
        final int chunkZ = Mth.floor(z) >> 4;
        if (!crosses(world, entity, chunkX, chunkZ)) {
            return Next.CHECK;
        }
        final boolean borrows = NativeAccess.isCalling();
        if (!borrows && !RegionAccess.mayClaim() || !take(entity, world, chunkX, chunkZ, borrows) || !crosses(world, entity, chunkX, chunkZ)) {
            return Next.CHECK;
        }
        return (borrows ? NativeAccess.perform(() -> move(entity, world, x, y, z)) : move(entity, world, x, y, z)) ? Next.STOP : Next.WRITE;
    }

    /**
     * 停住實體所在的區域與目的地，目前區域換到目的地。
     *
     * @param borrows 是標示支援的外掛要求的
     * @return 等待期間實體已經被移走時是 {@code false}；不必取得就可以存取兩邊時也是，照原本的方式繼續
     * @throws lightcone.region.NotOwnedException 現在不能取得
     */
    private static boolean take(final Entity entity, final ServerLevel world, final int chunkX, final int chunkZ, final boolean borrows) {
        for (int round = 0; ; ++round) {
            final boolean allowed = RegionAccess.mayClaim();
            final int waits = RegionAccess.waits();
            // 最後取得目的地，之後的目前區域就是它
            if (!claim(world, entity.moonrise$getSectionX(), entity.moonrise$getSectionZ(), borrows) || !claim(world, chunkX, chunkZ, borrows)) {
                // 現在不能等待。在改變座標之前就丟出例外，實體才會完整留在原本的位置
                TickThread.ensureTickThread(entity, "Cannot move entity off-main");
                TickThread.ensureTickThread(world, chunkX, chunkZ, "Cannot move entity into another region");
                if (allowed || !RegionAccess.mayClaim()) {
                    return false;
                }
                // 標示支援的外掛剛好在檢查的時候取得，重新來過
            } else if (waits == RegionAccess.waits()) {
                return true;
            }
            if (round == MAX_ROUNDS) {
                throw new IllegalStateException("一直等不到兩邊的區域同時停下，沒有移動：" + entity);
            }
            // 等待期間別的外掛可能移除或移走了它
            if (!isInWorld(entity) || entity.level() != world) {
                return false;
            }
        }
    }

    private static boolean claim(final ServerLevel world, final int chunkX, final int chunkZ, final boolean borrows) {
        return borrows ? NativeAccess.claim(world, chunkX, chunkZ) : RegionAccess.claim(world, chunkX, chunkZ);
    }

    /**
     * 兩邊的區域都已經停住。
     *
     * @return 已經移動完，或這次不應該移動；{@code false} 時由呼叫者寫入座標
     */
    private static boolean move(final Entity entity, final ServerLevel world, final double x, final double y, final double z) {
        if (entity.isPassenger()) {
            return true; // 載具還在原本的區域。單一主執行緒的伺服器也會在載具下次更新時把它拉回去
        }
        final Vec3 pos = new Vec3(x, y, z);
        if (entity instanceof ServerPlayer || entity.isVehicle() || !entity.lightcone$canLeaveChunk(true) || !PluginTeleports.canEnter(world, pos)) {
            PluginTeleports.move(entity, world, pos, null, null, null, PlayerTeleportEvent.TeleportCause.UNKNOWN, Entity.TELEPORT_FLAG_NO_EVENT);
            return true;
        }
        // 建立實體清單可能失敗，必須在改變任何狀態之前做完
        world.moonrise$getEntityLookup().getOrCreateChunk(Mth.floor(x) >> 4, Mth.floor(z) >> 4);
        entity.pendingMotion = null; // 還沒走完的移動不可以從新的位置繼續
        entity.lightcone$deferred = null; // 後一次移動蓋掉前一次
        return false;
    }

    /**
     * 外掛直接呼叫連線的傳送方法，而且目的地在別的區域。需要的事件已經由呼叫的方法觸發。
     *
     * @return 已經處理完；{@code false} 時照原本的方式繼續
     * @throws lightcone.region.NotOwnedException 現在不能取得兩邊的區域，沒有改變任何狀態
     */
    public static boolean teleport(final ServerPlayer player, final PositionMoveRotation change, final Set<Relative> relatives) {
        if (!PluginTiers.isActive() || !isInWorld(player)) {
            return false;
        }
        final PositionMoveRotation to = PositionMoveRotation.calculateAbsolute(PositionMoveRotation.of(player), change, relatives);
        final Vec3 pos = to.position();
        final ServerLevel world = player.level();
        final int chunkX = Mth.floor(pos.x) >> 4;
        final int chunkZ = Mth.floor(pos.z) >> 4;
        if (!crosses(world, player, chunkX, chunkZ)) {
            return false;
        }
        if (NativeAccess.isCalling()) {
            return take(player, world, chunkX, chunkZ, true) && crosses(world, player, chunkX, chunkZ)
                && NativeAccess.perform(() -> move(player, world, to, change, relatives));
        }
        return RegionAccess.mayClaim() && move(player, world, to, change, relatives);
    }

    private static boolean move(
        final ServerPlayer player, final ServerLevel world, final PositionMoveRotation to, final PositionMoveRotation change, final Set<Relative> relatives
    ) {
        if (!player.isPassenger()) {
            player.lightcone$teleportRequest = new TravelEvents.Request(to, change, relatives); // 封包照外掛原本的寫法送
            try {
                PluginTeleports.move(player, world, to.position(), to.yRot(), to.xRot(), to.deltaMovement(),
                    PlayerTeleportEvent.TeleportCause.UNKNOWN, Entity.TELEPORT_FLAG_NO_EVENT);
            } finally {
                player.lightcone$teleportRequest = null; // 沒有傳送或延後時，不可以用在之後的傳送
            }
        }
        return true;
    }

    /**
     * 外掛呼叫 Bukkit 的同步傳送。標示支援的外掛借得到兩邊的區域時和排隊的外掛相同，借不到就照原本的方式丟出例外。
     *
     * @param teleport 不在排隊的外掛裡時會丟出例外
     */
    public static boolean teleport(final Entity entity, final ServerLevel destination, final Vec3 pos, final BooleanSupplier teleport) {
        if (PluginContext.inPluginCode() || !NativeAccess.isCalling() || !NativeAccess.claim(entity)
            || !NativeAccess.claim(destination, Mth.floor(pos.x) >> 4, Mth.floor(pos.z) >> 4)) {
            return teleport.getAsBoolean();
        }
        return NativeAccess.perform(teleport::getAsBoolean);
    }

    /**
     * 在同一個世界內同步傳送時留著同一批物件：整組先拆開，每一個各自換到新的區域，再接回來。單一主執行緒的伺服器也不會換物件，
     * 外掛自己的實體類別與它記住的物件都要繼續有效。
     *
     * <p>玩家還要換連線所屬的區域與載入的區塊，輪到他時會單獨再傳送一次，那一次不可以再走這裡。
     */
    public static boolean keepsEntities(final Entity entity, final ServerLevel destination, final long flags) {
        return (flags & Entity.TELEPORT_FLAG_SYNC) != 0L && entity.level() == destination
            && (!(entity instanceof ServerPlayer) || entity.isVehicle()) && RegionAccess.mayClaim();
    }

    /**
     * 逐一移動已經拆開的整組。其中一個丟出例外時，牠與牠的乘客留在原處，其他的照常移動，不會一半留在原處又沒有接回來。
     *
     * @return 第一個例外；接回來之後交給 {@link #rethrow}。沒有失敗時是 {@code null}
     */
    public static Throwable moveEach(final Entity.EntityTreeNode tree, final Vec3 to, final Consumer<Entity> move) {
        Throwable failed = null;
        final ArrayDeque<Entity.EntityTreeNode> queue = new ArrayDeque<>();
        queue.add(tree);
        for (Entity.EntityTreeNode node; (node = queue.poll()) != null; ) {
            try {
                move.accept(node.root);
            } catch (final Throwable thrown) {
                if (failed == null) {
                    failed = thrown;
                } else if (failed != thrown) {
                    failed.addSuppressed(thrown);
                }
                if (!node.root.position().equals(to)) {
                    continue;
                }
            }
            if (node.passengers != null) {
                queue.addAll(List.of(node.passengers));
            }
        }
        return failed;
    }

    /** 照原樣丟出，呼叫者看到的例外和沒有接回來時相同。 */
    @SuppressWarnings("unchecked")
    public static <T extends Throwable> void rethrow(final Throwable failed) throws T {
        if (failed != null) {
            throw (T)failed;
        }
    }

    /**
     * 把拆開的整組接回來之前呼叫。各自移動時會觸發事件，外掛可能移除其中一個、讓他改騎別的載具，或讓別人坐上空出來的位子；
     * 玩家也可能沒有傳送成功。這些成員不再接回原本的載具，但仍帶著自己的乘客。
     */
    public static void dropMissing(final Entity.EntityTreeNode tree) {
        if (!PluginTiers.isActive()) {
            return;
        }
        final List<Entity.EntityTreeNode> dropped = new ArrayList<>();
        for (final Entity.EntityTreeNode node : tree.getFullTree()) {
            if (node.passengers == null) {
                continue;
            }
            final List<Entity.EntityTreeNode> kept = new ArrayList<>();
            for (final Entity.EntityTreeNode passenger : node.passengers) {
                (isTogether(node.root, passenger.root) ? kept : dropped).add(passenger);
            }
            node.passengers = kept.isEmpty() ? null : kept.toArray(Entity.EntityTreeNode[]::new);
        }
        for (final Entity.EntityTreeNode node : dropped) {
            node.parent = null;
            if (isInWorld(node.root)) {
                RegionAccess.follow(node.root);
                node.restore();
                node.addTracker();
                node.adjustRiders(true);
            }
        }
        RegionAccess.follow(tree.root); // 最後處理的成員可能在別的區域
    }

    private static boolean isTogether(final Entity vehicle, final Entity passenger) {
        return !vehicle.isVehicle() && !passenger.isPassenger() && isInWorld(vehicle) && isInWorld(passenger) && vehicle.level() == passenger.level()
            && !crosses((ServerLevel)vehicle.level(), passenger, vehicle.moonrise$getSectionX(), vehicle.moonrise$getSectionZ());
    }

    // ───── 沒有載入的區塊 ─────

    /**
     * 外掛把實體放進沒有載入的區塊時，實體要一直留著，和單一主執行緒的伺服器相同。
     * 這裡的區塊平常會加上再移除一張票券，移除後過一個 tick 就會卸載，實體跟著存檔並移除。
     */
    public static boolean keepsUnloaded() {
        return PluginTiers.isActive() && PluginContext.inPluginCode();
    }

    /** 從來沒有載入過的區塊裡還有實體時，縮小區域不可以把它們存檔移除。載入過又降級的區塊照一般卸載處理，實體跟著存檔。 */
    public static boolean keepsRegistered(final ChunkEntitySlices slices) {
        return PluginTiers.isActive() && slices.isTransient() && !slices.isEmpty();
    }

    /** 區塊的實體清單變空時呼叫。沒有票券的區塊等級不會再變動，要觸發一次才會卸載，否則會一直留著一個空的區域。 */
    public static void onEmpty(final ServerLevel world, final int chunkX, final int chunkZ) {
        if (!PluginTiers.isActive() || PluginContext.current().areaLocks != 0) {
            return;
        }
        final ChunkHolderManager chunks = world.moonrise$getChunkTaskScheduler().chunkHolderManager;
        final NewChunkHolder holder = chunks.getChunkHolder(chunkX, chunkZ);
        final ChunkEntitySlices slices = holder == null ? null : holder.getEntityChunk();
        if (slices != null && slices.isTransient() && holder.getTicketLevel() > ChunkHolderManager.MAX_TICKET_LEVEL) {
            final Long id = ChunkTaskScheduler.getNextEntityLoadId();
            chunks.addTicketAtLevel(ChunkTaskScheduler.ENTITY_LOAD, chunkX, chunkZ, ChunkHolderManager.MAX_TICKET_LEVEL, id);
            chunks.removeTicketAtLevel(ChunkTaskScheduler.ENTITY_LOAD, chunkX, chunkZ, ChunkHolderManager.MAX_TICKET_LEVEL, id);
        }
    }

    // ───── 區域的名單 ─────

    /** 座標已經改變、區塊登記還沒有更新：新的位置是不是屬於別的區域。 */
    public static boolean isCrossing(final Level level, final Entity entity) {
        return PluginTiers.isActive() && crosses((ServerLevel)level, entity, entity.chunkPosition().x(), entity.chunkPosition().z());
    }

    /** 更新區塊登記的同時，把實體從原本區域的名單搬到新的區域。兩邊都必須已經停住。 */
    public static void changeRegion(final Level level, final Entity entity, final int fromX, final int fromZ, final int toX, final int toZ) {
        final ServerLevel world = (ServerLevel)level;
        final ThreadedRegion<TickRegionData, TickRegionSectionData> from = world.regioniser.getRegionAtUnsynchronised(fromX, fromZ);
        final ThreadedRegion<TickRegionData, TickRegionSectionData> into = world.regioniser.getRegionAtUnsynchronised(toX, toZ);
        if (from != into && from != null && into != null) {
            from.getData().lightcone$worldData().lightcone$moveEntityTo(into.getData().lightcone$worldData(), entity);
        }
    }

    /** 已經完整屬於新的區域。原本看得到它的玩家都在舊的區域，之後不會再由那邊更新。 */
    public static void arrived(final Entity entity) {
        final ChunkMap.TrackedEntity tracker = entity.moonrise$getTrackedEntity();
        if (tracker != null) {
            tracker.moonrise$clearPlayers();
        }
    }

    private static boolean isInWorld(final Entity entity) {
        return !entity.hasNullCallback() && !entity.isRemoved() && entity.handoff == null;
    }

    /** 沒有區域的位置不會有已載入的區塊，移過去之後會有自己的區域，所以也算跨區。 */
    private static boolean crosses(final ServerLevel world, final Entity entity, final int chunkX, final int chunkZ) {
        final int fromX = entity.moonrise$getSectionX();
        final int fromZ = entity.moonrise$getSectionZ();
        if (fromX == chunkX && fromZ == chunkZ) {
            return false;
        }
        final ThreadedRegion<TickRegionData, TickRegionSectionData> into = world.regioniser.getRegionAtUnsynchronised(chunkX, chunkZ);
        return into == null || into != world.regioniser.getRegionAtUnsynchronised(fromX, fromZ);
    }
}
