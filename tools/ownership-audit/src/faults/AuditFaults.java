package auditfaults;

import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import lightcone.parallel.ParallelRegion;
import lightcone.parallel.WorkKind;
import lightcone.schedule.RegionHelpers;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 故意寫錯的程式，用來確認工具抓得到。每種錯誤一個方法，報告的堆疊裡要找得到方法名稱。
 *
 * <p>只能在用完就丟的測試世界執行：會破壞世界資料。
 */
public final class AuditFaults extends JavaPlugin {

    private static final BlockPos PLACE_A = new BlockPos(8, -58, 8);
    private static final BlockPos PLACE_B = new BlockPos(3208, -58, 8);

    private ServerLevel level;
    private Pig pig;
    private ChestBlockEntity chest;
    private LevelChunk chunk;
    private RegionizedWorldData data;
    private final ItemStack shared = new ItemStack(Items.STONE, 1);
    private int unused;

    private interface Work {
        void run() throws Exception;
    }

    @Override
    public void onEnable() {
        final World world = this.getServer().getWorlds().getFirst();
        this.level = ((CraftWorld)world).getHandle();
        final Thread driver = new Thread(this::drive, "Audit Faults Driver");
        driver.setDaemon(true);
        driver.start();
    }

    private void in(final BlockPos place, final Work work) throws InterruptedException {
        final CountDownLatch done = new CountDownLatch(1);
        this.getServer().getRegionScheduler().execute(this, new Location(this.level.getWorld(), place.getX(), place.getY(), place.getZ()), () -> {
            this.attempt(work);
            done.countDown();
        });
        if (!done.await(20L, TimeUnit.SECONDS)) {
            this.getLogger().warning("等不到區域執行 " + place);
        }
    }

    private void attempt(final Work work) {
        try {
            work.run();
        } catch (final Throwable thr) {
            this.getLogger().info("伺服器自己擋下：" + thr);
        }
    }

    private void drive() {
        try {
            for (final BlockPos place : new BlockPos[]{PLACE_A, PLACE_B}) {
                this.in(place, () -> this.level.getWorld().addPluginChunkTicket(place.getX() >> 4, place.getZ() >> 4, this));
            }
            Thread.sleep(3000L);
            this.in(PLACE_A, this::prepare);
            final Map<String, Work> foreign = new LinkedHashMap<>();
            foreign.put("foreignChest", this::foreignChest);
            foreign.put("foreignEntityHealth", this::foreignEntityHealth);
            foreign.put("foreignRegionCounter", this::foreignRegionCounter);
            foreign.put("foreignRegionCollection", this::foreignRegionCollection);
            foreign.put("foreignSetBlock", this::foreignSetBlock);
            foreign.put("foreignHeightmap", this::foreignHeightmap);
            for (final Work work : foreign.values()) {
                this.in(PLACE_B, work);
            }
            this.attempt(this::asyncEntity);
            this.attempt(this::asyncSection);
            this.attempt(this::asyncSynchedData);
            this.overlap(this::sameChunk, this::sameChunk);
            this.overlap(this::sameItem, this::sameItem);
            this.in(PLACE_A, () -> new PhaseFault().phaseWrite(this.pig));
            this.in(PLACE_A, this::ownWrites);
        } catch (final Throwable thr) {
            this.getLogger().severe("測試沒有做完：" + thr);
        }
        this.getLogger().info("AUDIT FAULTS DONE");
    }

    /** 兩個區域同時停在同一個 tick 裡，各自執行一次。 */
    private void overlap(final Work first, final Work second) throws InterruptedException {
        final CountDownLatch written = new CountDownLatch(1);
        final CountDownLatch finished = new CountDownLatch(1);
        this.getServer().getRegionScheduler().execute(this, new Location(this.level.getWorld(), PLACE_A.getX(), PLACE_A.getY(), PLACE_A.getZ()), () -> {
            this.attempt(first);
            written.countDown();
            this.attempt(() -> finished.await(5L, TimeUnit.SECONDS));
        });
        written.await(10L, TimeUnit.SECONDS);
        this.in(PLACE_B, second);
        finished.countDown();
    }

    private void prepare() {
        this.level.setBlock(PLACE_A, Blocks.CHEST.defaultBlockState(), 3);
        this.chest = (ChestBlockEntity)this.level.getBlockEntity(PLACE_A);
        this.chunk = this.level.getChunkAt(PLACE_A);
        this.data = TickRegionScheduler.getCurrentRegionizedWorldData();
        this.pig = EntityTypes.PIG.create(this.level, EntitySpawnReason.COMMAND);
        this.pig.setPos(PLACE_A.getX() + 2.5, PLACE_A.getY() + 1, PLACE_A.getZ() + 0.5);
        this.level.addFreshEntity(this.pig);
    }

    private void ownWrites() {
        this.pig.setDeltaMovement(0.0, 0.1, 0.0);
        this.chest.setItem(1, new ItemStack(Items.DIRT));
    }

    private void foreignChest() {
        this.chest.setItem(0, new ItemStack(Items.DIAMOND));
    }

    private void foreignEntityHealth() {
        this.pig.setHealth(5.0F);
    }

    private void foreignRegionCounter() {
        this.data.currentPrimedTnt += 0;
    }

    private void foreignRegionCollection() {
        this.data.explosionDensityCache.clear();
    }

    private void foreignSetBlock() {
        this.level.setBlock(PLACE_A.above(3), Blocks.STONE.defaultBlockState(), 2);
    }

    private void foreignHeightmap() {
        this.chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.MOTION_BLOCKING).update(1, 100, 1, Blocks.STONE.defaultBlockState());
    }

    private void asyncEntity() {
        this.pig.setDeltaMovement(0.0, 0.2, 0.0);
    }

    private void asyncSection() {
        this.chunk.getSection(this.chunk.getSectionIndex(PLACE_A.getY())).setBlockState(1, 9, 1, Blocks.STONE.defaultBlockState());
    }

    private void asyncSynchedData() {
        this.pig.setCustomNameVisible(true);
    }

    private void sameChunk() {
        this.chunk.getSection(this.chunk.getSectionIndex(PLACE_A.getY())).setBlockState(2, 9, 2, (this.unused++ & 1) == 0 ? Blocks.STONE.defaultBlockState() : Blocks.DIRT.defaultBlockState());
    }

    private void sameItem() {
        this.shared.setCount(this.shared.getCount() + 1);
    }

    /** 獨立成一個類別：沒有平行工作池的伺服器上載入時才失敗。 */
    private static final class PhaseFault {
        void phaseWrite(final Pig pig) {
            RegionHelpers.compute(new ParallelRegion(this), new WorkKind("放錯", 1_000_000.0), 64, i -> {
                pig.fallDistance = i;
                Thread.onSpinWait();
            });
        }
    }
}
