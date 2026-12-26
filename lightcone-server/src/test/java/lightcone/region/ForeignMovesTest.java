package lightcone.region;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.common.collect.ImmutableList;
import java.lang.reflect.Field;
import lightcone.handoff.Transit;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/** 外掛在別的執行緒改實體的位置：座標必須維持不變，否則抵達時不在目的地的區域，整台伺服器會停止。 */
class ForeignMovesTest {

    private static final Vec3 HERE = new Vec3(8.0, 64.0, 8.0);
    private static final Vec3 ELSEWHERE = new Vec3(4000.0, 70.0, 4000.0);
    private static Unsafe unsafe;

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    private static void put(final Object on, final Class<?> type, final String name, final Object value) throws Exception {
        unsafe.putObject(on, unsafe.objectFieldOffset(type.getDeclaredField(name)), value);
    }

    private static Entity create(final Class<? extends Entity> type, final EntityType<?> kind) throws Exception {
        final Entity entity = (Entity)unsafe.allocateInstance(type);
        put(entity, Entity.class, "type", kind);
        put(entity, Entity.class, "posLock", new Object());
        put(entity, Entity.class, "passengers", ImmutableList.of());
        put(entity, Entity.class, "deltaMovement", Vec3.ZERO);
        put(entity, Entity.class, "levelCallback", EntityInLevelCallback.NULL);
        put(entity, Entity.class, "dimensions", EntityDimensions.fixed(1.0F, 1.0F));
        unsafe.putBoolean(entity, unsafe.objectFieldOffset(Entity.class.getDeclaredField("firstTick")), true);
        place(entity, HERE);
        return entity;
    }

    /** 不經過檢查，直接改欄位。 */
    private static void place(final Entity entity, final Vec3 to) throws Exception {
        put(entity, Entity.class, "position", to);
        put(entity, Entity.class, "blockPosition", BlockPos.containing(to));
        put(entity, Entity.class, "chunkPosition", ChunkPos.containing(BlockPos.containing(to)));
    }

    private static Entity stand() throws Exception {
        return create(ArmorStand.class, EntityTypes.ARMOR_STAND);
    }

    private static void move(final Entity entity, final Vec3 to) {
        entity.setPosRaw(to.x, to.y, to.z);
    }

    private static void inThread(final Runnable work) throws Exception {
        final Throwable[] failure = {null};
        final Thread thread = new Thread(work);
        thread.setUncaughtExceptionHandler((ignored, thrown) -> failure[0] = thrown);
        thread.start();
        thread.join(10_000L);
        assertFalse(thread.isAlive(), "沒有做完");
        assertNull(failure[0]);
    }

    @Test
    void 傳送途中的實體不可以改位置而且不丟出例外() throws Exception {
        for (final Entity entity : new Entity[] {stand(), create(ItemEntity.class, EntityTypes.ITEM)}) {
            ForeignMoves.depart(entity);
            move(entity, ELSEWHERE);
            assertEquals(HERE, entity.position());
            assertEquals(new ChunkPos(0, 0), entity.chunkPosition());
            entity.lightcone$mover = null;
            move(entity, ELSEWHERE);
            assertEquals(ELSEWHERE, entity.position());
        }
    }

    @Test
    void 還沒加入世界的實體照常改位置() throws Exception {
        final Entity entity = stand();
        move(entity, ELSEWHERE);
        assertEquals(ELSEWHERE, entity.position());
    }

    @Test
    void 途中只有正在處理它的執行緒可以改() throws Exception {
        final Entity entity = stand();
        ForeignMoves.depart(entity);
        ForeignMoves.takeOver(entity);
        inThread(() -> move(entity, ELSEWHERE));
        assertEquals(HERE, entity.position());
        move(entity, ELSEWHERE);
        assertEquals(ELSEWHERE, entity.position());
        ForeignMoves.depart(entity);
        move(entity, HERE);
        assertEquals(ELSEWHERE, entity.position());
    }

    @Test
    void 不在途中時更新位置不會留下途中的標記() throws Exception {
        final Entity entity = stand();
        ForeignMoves.takeOver(entity);
        assertNull(entity.lightcone$mover);
    }

    /** 放好之前就取消標記的話，別人會在加入世界的前一刻改到位置。 */
    @Test
    void 開始抵達之後別的執行緒仍不可以改() throws Exception {
        final Entity entity = stand();
        final Entity.EntityTreeNode tree = new Entity.EntityTreeNode(null, entity);
        tree.lightcone$depart(entity.position());
        tree.lightcone$arrive();
        inThread(() -> move(entity, ELSEWHERE));
        assertEquals(HERE, entity.position());
    }

    /** 中途失敗而留下標記，實體之後又回到世界裡：由所在的區域管理，標記沒有作用。 */
    @Test
    void 已經在世界裡的實體不受途中的標記影響() throws Exception {
        final Entity entity = stand();
        ForeignMoves.depart(entity);
        entity.setLevelCallback(new EntityInLevelCallback() {
            @Override public int lightcone$beforeMove() { return ForeignMoves.ALLOW; }
            @Override public void onMove() {}
            @Override public void onRemove(final Entity.RemovalReason reason) {}
        });
        move(entity, ELSEWHERE);
        assertEquals(ELSEWHERE, entity.position());
    }

    @Test
    void 不屬於目前的執行緒時在改變座標之前丟出例外() throws Exception {
        final Entity entity = stand();
        final int[] moved = {0};
        final IllegalStateException refusal = new IllegalStateException("Cannot move entity off-main");
        final boolean[] owned = {false};
        entity.setLevelCallback(new EntityInLevelCallback() {
            @Override
            public int lightcone$beforeMove() {
                if (!owned[0]) {
                    throw refusal;
                }
                return ForeignMoves.ALLOW;
            }

            @Override
            public void onMove() {
                ++moved[0];
            }

            @Override
            public void onRemove(final Entity.RemovalReason reason) {}
        });
        assertSame(refusal, assertThrows(IllegalStateException.class, () -> move(entity, ELSEWHERE)));
        assertEquals(HERE, entity.position());
        assertEquals(0, moved[0]);
        move(entity, HERE); // 位置沒有變，不必檢查
        owned[0] = true;
        move(entity, ELSEWHERE);
        assertEquals(ELSEWHERE, entity.position());
        assertEquals(1, moved[0]);
    }

    @Test
    void 跨過邊界的途中只有處理它的區域可以改位置() throws Exception {
        final Entity entity = stand();
        entity.handoff = (Transit)unsafe.allocateInstance(Transit.class);
        move(entity, ELSEWHERE);
        assertEquals(HERE, entity.position());
        entity.handoff = null;
        move(entity, ELSEWHERE);
        assertEquals(ELSEWHERE, entity.position());
    }

    /** 第二道防線：別的執行緒剛好在檢查之後才寫入。 */
    @Test
    void 抵達時整組實體的座標都改回來() throws Exception {
        final Entity vehicle = stand();
        final Entity rider = create(ItemEntity.class, EntityTypes.ITEM);
        final Entity.EntityTreeNode tree = new Entity.EntityTreeNode(null, vehicle);
        tree.passengers = new Entity.EntityTreeNode[] {new Entity.EntityTreeNode(tree, rider)};
        tree.lightcone$depart(vehicle.position());
        place(vehicle, ELSEWHERE);
        place(rider, ELSEWHERE);
        tree.lightcone$arrive();
        assertEquals(HERE, vehicle.position());
        assertEquals(HERE, rider.position());
    }

    /** 決定交給哪個區域之後，途中登記的座標要和它相同。沒有開啟檢查時座標可能已經被改掉。 */
    @Test
    void 離開時記下的是已經決定的目的地() throws Exception {
        final Entity entity = stand();
        final Entity.EntityTreeNode tree = new Entity.EntityTreeNode(null, entity);
        place(entity, ELSEWHERE);
        tree.lightcone$depart(HERE);
        tree.lightcone$arrive();
        assertEquals(HERE, entity.position());
    }

    @Test
    void 放進世界時又被傳走的實體維持途中的狀態() throws Exception {
        final Entity entity = stand();
        ForeignMoves.hold(entity);
        ForeignMoves.entered(entity);
        assertNull(entity.lightcone$mover);
        ForeignMoves.hold(entity);
        ForeignMoves.depart(entity);
        ForeignMoves.settle(entity);
        move(entity, ELSEWHERE);
        assertEquals(HERE, entity.position());
    }

    /** 等待外掛時位置改屬於別的區域，會改由那個區域加入世界。加入之前仍不可以改，加入之後才由所在的區域管理。 */
    @Test
    void 抵達流程做完但還沒加入世界時仍不可以改() throws Exception {
        final Entity entity = stand();
        ForeignMoves.hold(entity);
        ForeignMoves.settle(entity);
        inThread(() -> move(entity, ELSEWHERE));
        assertEquals(HERE, entity.position());
        ForeignMoves.entered(entity);
        inThread(() -> move(entity, ELSEWHERE));
        assertEquals(ELSEWHERE, entity.position());
    }

    @Test
    void 途中被移除的實體不留下標記() throws Exception {
        final Entity entity = stand();
        ForeignMoves.hold(entity);
        put(entity, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
        ForeignMoves.settle(entity);
        assertNull(entity.lightcone$mover);
    }

    /** 上游每次都印出整份呼叫堆疊。 */
    @Test
    void 更新所在區塊途中被移動的訊息有次數上限() throws Exception {
        final Entity entity = create(ArmorStand.class, EntityTypes.TNT);
        assertFalse(ForeignMoves.omitsReport(entity), "第一次照常印出");
        assertTrue(ForeignMoves.omitsReport(entity));
        assertTrue(ForeignMoves.omitsReport(entity));
    }

    /** 檢查途中借到別的區域時，跨區的移動要改成整組搬過去，不可以接著寫入座標。 */
    @Test
    void 檢查途中取得別的區域時從頭判斷() throws Exception {
        final Entity entity = stand();
        final java.util.List<Vec3> seen = new java.util.ArrayList<>();
        entity.setLevelCallback(new EntityInLevelCallback() {
            @Override public int lightcone$beforeMove() {
                seen.add(entity.position());
                return seen.size() == 1 ? ForeignMoves.AGAIN : ForeignMoves.ALLOW;
            }
            @Override public void onMove() {}
            @Override public void onRemove(final Entity.RemovalReason reason) {}
        });
        move(entity, ELSEWHERE);
        assertEquals(java.util.List.of(HERE, HERE), seen);
        assertEquals(ELSEWHERE, entity.position());
    }

    /** 讀到登記之後才抵達：現在屬於目的地的區域，要用新的登記重新檢查。 */
    @Test
    void 判斷途中實體抵達時從頭判斷() throws Exception {
        final Entity entity = stand();
        final EntityInLevelCallback before = entity.getLevelCallback();
        entity.setLevelCallback(new EntityInLevelCallback() {
            @Override public int lightcone$beforeMove() { throw new IllegalStateException("屬於別的區域"); }
            @Override public void onMove() {}
            @Override public void onRemove(final Entity.RemovalReason reason) {}
        });
        assertEquals(ForeignMoves.AGAIN, ForeignMoves.check(entity, before));
        assertThrows(IllegalStateException.class, () -> move(entity, ELSEWHERE));
        assertEquals(HERE, entity.position());
    }
}
