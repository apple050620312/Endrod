package lightcone.command;

import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import lightcone.event.TravelEvents;
import lightcone.plugin.ExclusiveCommands;
import lightcone.plugin.PluginTeleports;
import lightcone.plugin.RegionAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import org.bukkit.craftbukkit.util.CraftLocation;

/** 指令在獨占期間使用的世界操作。範圍可能跨越多個區域，每次存取前都會換到對應的區域。 */
public final class WorldEdits {

    private WorldEdits() {}

    /** 傳送到別的區域會換成新的物件，傳送後要改用這個方法取得的實體。 */
    public static Entity current(final Entity entity) {
        return entity.getBukkitEntity().getHandleRaw();
    }

    /**
     * 指令來源與選取結果目前的實體。原版在同一個世界內傳送不會換物件，所以要跟到新的物件；換世界時原版也會換，
     * 而指令仍拿著舊的，這裡照樣不跟過去。
     */
    public static Entity source(final Entity entity) {
        if (entity == null || !ExclusiveCommands.isEnabled()) {
            return entity;
        }
        arrive(entity);
        if (!entity.isRemoved()) {
            return entity;
        }
        final Entity now = current(entity);
        return now.level() == entity.level() ? now : entity;
    }

    /**
     * 對象還在傳送途中時，先放到目的地。單一主執行緒的伺服器沒有途中的狀態，指令看到的都是已經抵達的實體；
     * 途中的實體不在任何世界裡，選擇器找不到，也不能再傳送。不在獨占期間時不做任何事。
     *
     * @return 對象現在的實體
     */
    public static Entity arrive(final Entity entity) {
        final Entity now = entity.isRemoved() ? current(entity) : entity;
        if (now.lightcone$arrive == null || !ExclusiveCommands.isHeld() || !canArrive((ServerLevel)now.level())) {
            return now;
        }
        return PluginTeleports.arrive(now);
    }

    /** 正在更新區塊登記時不能載入目的地；這時才會維持在途中。 */
    private static boolean canArrive(final ServerLevel level) {
        return !level.moonrise$getChunkTaskScheduler().chunkHolderManager.lightcone$ticketUpdatesBlocked();
    }

    /**
     * 選取對象之前呼叫，讓途中的實體都先抵達。
     *
     * @param entities 是否也包含玩家以外的實體
     */
    public static void arriveAll(final MinecraftServer server, final boolean entities) {
        if (!ExclusiveCommands.isHeld()) {
            return;
        }
        for (final ServerPlayer player : server.getPlayerList().getPlayers()) {
            arrive(player);
        }
        if (entities) {
            for (final ServerLevel level : server.getAllLevels()) {
                for (final ServerLevel.PendingTeleport travel : level.lightcone$pendingTeleports()) {
                    arrive(travel.rootVehicle().root);
                }
            }
        }
    }

    /** 是否可以當場傳送；對象和目的地都在目前區域時不需要停住其他區域。 */
    public static boolean canTeleport(final Entity entity, final ServerLevel level, final Vec3 to) {
        // 傳送會先停止旁觀與下車，所以獨占期間也要先換到對象所在的區域
        return CommandTasks.sync(entity) && (ExclusiveCommands.isHeld() || CommandTargets.canTeleportTo(level, to));
    }

    public static boolean canTeleport(final Entity entity, final TeleportTransition transition) {
        return canTeleport(entity, transition.newLevel(),
            PositionMoveRotation.calculateAbsolute(PositionMoveRotation.of(entity), PositionMoveRotation.of(transition), transition.relatives()).position());
    }

    /** @return 對象已經在目的地；事件被取消時是 false */
    public static boolean teleport(final Entity target, final TeleportTransition transition) {
        final Entity entity = arrive(target); // 相對座標與朝向要用抵達後的位置計算
        final PositionMoveRotation to = PositionMoveRotation.calculateAbsolute(
            PositionMoveRotation.of(entity), PositionMoveRotation.of(transition), transition.relatives());
        final ServerPlayer player = entity instanceof final ServerPlayer found ? found : null;
        if (player != null) {
            player.lightcone$teleportRequest = new TravelEvents.Request(to, PositionMoveRotation.of(transition), transition.relatives());
        }
        final boolean moved;
        try {
            moved = PluginTeleports.teleport(entity,
                CraftLocation.toBukkit(to.position(), transition.newLevel(), to.yRot(), to.xRot()), transition.cause(), transition.relatives());
        } finally {
            if (player != null) {
                player.lightcone$teleportRequest = null; // 沒有傳送或延後時，不可以用在之後的傳送
            }
        }
        if (moved) {
            transition.postTeleportTransition().onTransition(current(entity));
        }
        return moved;
    }

    /**
     * 載入修改過的實體資料。資料裡的座標可能在別的區域，直接套用會讓實體脫離它所在的區域，所以先載入其他資料再傳送。
     *
     * @param load 把資料套用到實體
     */
    public static void load(final Entity entity, final CompoundTag tag, final Consumer<CompoundTag> load) {
        TickThread.ensureTickThread(entity, "Cannot modify entity data asynchronously");
        final Vec3 to = position(tag);
        final ServerLevel level = (ServerLevel)entity.level();
        if (to == null || TickThread.isTickThreadFor(level, to)) {
            load.accept(tag);
            return;
        }
        load.accept(staying(tag, entity.position(), entity.getUUID()));
        entity.teleportTo(level, to.x, to.y, to.z, Relative.DELTA, entity.getYRot(), entity.getXRot(), false,
            org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.COMMAND);
    }

    /** 傳送會換成新的物件，之後再改回 UUID 就改到舊的，所以載入時就要維持原本的 UUID。 */
    static CompoundTag staying(final CompoundTag tag, final Vec3 at, final UUID uuid) {
        final CompoundTag here = tag.copy();
        final ListTag pos = new ListTag();
        for (final double value : new double[] {at.x, at.y, at.z}) {
            pos.add(DoubleTag.valueOf(value));
        }
        here.put(Entity.TAG_POS, pos);
        here.store(Entity.TAG_UUID, UUIDUtil.CODEC, uuid);
        return here;
    }

    /**
     * 儲存一個世界的所有區塊。平常各區域只儲存自己的區塊，這裡逐一換到每個區域。
     *
     * @return 不在獨占期間時是 false，由呼叫者儲存目前區域
     */
    public static boolean saveChunks(final ChunkHolderManager chunks, final ServerLevel level, final boolean flush) {
        if (!ExclusiveCommands.isHeld()) {
            return false;
        }
        final int regions = countRegions(level);
        if (regions == 0) {
            // 每個載入中的區塊都屬於某個區域，沒有區域就沒有要儲存的區塊；但先前卸載的區塊可能還在寫入
            chunks.saveAllChunksRegionised(flush, false, false, false, true, true, true);
        }
        final int visited = eachRegion(level, index -> chunks.saveAllChunksRegionised(flush, false, false, false, index == 0, index == regions - 1, true));
        if (flush && visited != regions) {
            chunks.saveAllChunksRegionised(true, false, false, false, false, true, true);
        }
        return true;
    }

    private static int countRegions(final ServerLevel level) {
        final int[] count = new int[1];
        level.regioniser.computeForAllRegionsUnsynchronised(region -> {
            if (region.getOwnedSectionsUnsynchronised().hasNext()) {
                ++count[0];
            }
        });
        return count[0];
    }

    /**
     * 逐一換到一個世界的每個區域執行。
     *
     * @param run 參數是第幾個區域
     * @return 區域數量；不在獨占期間時不執行，回傳 -1
     */
    public static int eachRegion(final ServerLevel level, final IntConsumer run) {
        if (!ExclusiveCommands.isHeld()) {
            return -1;
        }
        final List<ChunkPos> regions = new ArrayList<>();
        final int shift = level.moonrise$getRegionChunkShift();
        level.regioniser.computeForAllRegionsUnsynchronised(region -> {
            final LongIterator sections = region.getOwnedSectionsUnsynchronised();
            if (sections.hasNext()) {
                final long section = sections.nextLong();
                regions.add(new ChunkPos(ChunkPos.getX(section) << shift, ChunkPos.getZ(section) << shift));
            }
        });
        for (int i = 0; i < regions.size(); ++i) {
            RegionAccess.claim(level, regions.get(i).x(), regions.get(i).z());
            run.accept(i);
        }
        return regions.size();
    }

    /** 先取得範圍內的每個區域。之後才發現取不到的話，已經改掉的方塊沒辦法復原。 */
    public static void claim(final ServerLevel level, final BoundingBox area) {
        for (int x = area.minX() >> 4; x <= area.maxX() >> 4; ++x) {
            for (int z = area.minZ() >> 4; z <= area.maxZ() >> 4; ++z) {
                CommandTasks.sync(level, x, z);
            }
        }
    }

    /** 讀取方塊實體時可能順便建立它，所以獨占期間也要先換到它所在的區域。 */
    public static BlockEntity blockEntity(final ServerLevel level, final BlockPos pos) {
        CommandTasks.sync(level, pos.getX() >> 4, pos.getZ() >> 4);
        return level.getBlockEntity(pos);
    }

    private static Vec3 position(final CompoundTag tag) {
        final ListTag pos = tag.getListOrEmpty(Entity.TAG_POS);
        return pos.size() != 3 ? null : new Vec3(pos.getDoubleOr(0, 0.0), pos.getDoubleOr(1, 0.0), pos.getDoubleOr(2, 0.0));
    }

    /**
     * 複製範圍內的排程。各區域有自己的時間，搬到另一個區域時換算成相同的剩餘時間。
     *
     * @param ticks 從目前區域取得排程清單
     */
    public static <T> void copyTicks(
        final ServerLevel from, final ServerLevel to, final BoundingBox area, final Vec3i offset, final Function<ServerLevel, LevelTicks<T>> ticks
    ) {
        record Copy<T>(ScheduledTick<T> tick, long delay) {}
        final List<Copy<T>> copies = new ArrayList<>();
        for (int x = area.minX() >> 4; x <= area.maxX() >> 4; ++x) {
            for (int z = area.minZ() >> 4; z <= area.maxZ() >> 4; ++z) {
                TickThread.ensureTickThread(from, x, z, "Cannot copy scheduled ticks asynchronously");
                final long now = from.getRedstoneGameTime();
                final BoundingBox part = new BoundingBox(Math.max(area.minX(), x << 4), area.minY(), Math.max(area.minZ(), z << 4),
                    Math.min(area.maxX(), (x << 4) + 15), area.maxY(), Math.min(area.maxZ(), (z << 4) + 15));
                ticks.apply(from).lightcone$collect(part, tick -> copies.add(new Copy<>(tick, tick.triggerTick() - now)));
            }
        }
        final long min = copies.stream().mapToLong(copy -> copy.tick.subTickOrder()).min().orElse(0L);
        final long max = copies.stream().mapToLong(copy -> copy.tick.subTickOrder()).max().orElse(0L);
        for (final Copy<T> copy : copies) {
            final BlockPos pos = copy.tick.pos().offset(offset);
            TickThread.ensureTickThread(to, pos, "Cannot copy scheduled ticks asynchronously");
            ticks.apply(to).schedule(new ScheduledTick<>(copy.tick.type(), pos, to.getRedstoneGameTime() + copy.delay, copy.tick.priority(),
                copy.tick.subTickOrder() - min + max + 1L));
        }
    }
}
