package lightcone.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.destroystokyo.paper.entity.ai.Goal;
import com.destroystokyo.paper.entity.ai.GoalKey;
import com.destroystokyo.paper.entity.ai.GoalType;
import com.destroystokyo.paper.entity.ai.PaperCustomGoal;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import lightcone.plugin.PluginContext;
import lightcone.tracker.TrackerPass;
import net.minecraft.SharedConstants;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.sensing.Sensing;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import sun.misc.Unsafe;

/** 生物選擇行為途中，外掛可能換到別的區域、丟出例外或移動其他生物；省略的視線檢查必須和當時就檢查相同。 */
class DeferredSightTest {

    private static Unsafe unsafe;

    private World level;
    private RegionizedWorldData mine;
    private RegionizedWorldData other;
    private Husk mob;

    /** 只記錄查了幾次，視線一律暢通。 */
    private static final class World extends ServerLevel {
        List<Object> steps;

        private World() {
            super(null, null, null, null, null, null, false, 0L, null, false, null, null, null, null, null, null);
        }

        @Override
        public BlockHitResult clip(final ClipContext context) {
            this.steps.add("視線");
            return BlockHitResult.miss(Vec3.ZERO, null, null);
        }

        @Override
        public <T extends Entity> List<T> getEntitiesOfClass(final Class<T> type, final AABB box, final java.util.function.Predicate<? super T> filter) {
            this.steps.add("村民");
            return List.of();
        }
    }

    private static final class Failing extends GoalSelector {
        private final Runnable plugin;

        private Failing(final Runnable plugin) {
            this.plugin = plugin;
        }

        @Override
        public void tick() {
            this.plugin.run();
            throw new IllegalStateException("外掛出錯");
        }

        @Override
        public void tickRunningGoals(final boolean forced) {
            this.tick();
        }
    }

    @BeforeAll
    static void bootstrap() throws ReflectiveOperationException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final var field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    private static void set(final Class<?> owner, final Object target, final String name, final Object value) throws NoSuchFieldException {
        unsafe.putObject(target, unsafe.objectFieldOffset(owner.getDeclaredField(name)), value);
    }

    private RegionizedWorldData data() throws ReflectiveOperationException {
        final RegionizedWorldData data = (RegionizedWorldData)unsafe.allocateInstance(RegionizedWorldData.class);
        set(RegionizedWorldData.class, data, "world", this.level);
        set(RegionizedWorldData.class, data, "lightcone$tracker", unsafe.allocateInstance(TrackerPass.class));
        return data;
    }

    /** 第一項是所有實體共用的旗標，全部沒有設定。 */
    private static SynchedEntityData noFlags() throws ReflectiveOperationException {
        final var items = new SynchedEntityData.DataItem<?>[] {new SynchedEntityData.DataItem<>(new EntityDataAccessor<>(0, EntityDataSerializers.BYTE), (byte)0)};
        final var constructor = SynchedEntityData.class.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        return (SynchedEntityData)constructor.newInstance(null, items);
    }

    private Husk husk(final int id, final double x) throws ReflectiveOperationException {
        final Husk husk = (Husk)unsafe.allocateInstance(Husk.class);
        set(Entity.class, husk, "level", this.level);
        set(Entity.class, husk, "position", new Vec3(x, 0.0, 0.0));
        set(Entity.class, husk, "entityData", noFlags());
        set(LivingEntity.class, husk, "equipment", new EntityEquipment());
        husk.setId(id);
        husk.aware = true;
        set(Mob.class, husk, "sensing", new Sensing(husk));
        return husk;
    }

    @BeforeEach
    void start() throws ReflectiveOperationException {
        this.level = (World)unsafe.allocateInstance(World.class);
        this.level.steps = new ArrayList<>();
        this.mine = this.data();
        this.other = this.data();
        this.mob = this.husk(1, 0.0);
    }

    /** 在擁有 {@link #mine} 的執行緒上執行。 */
    private void run(final Executable test) throws Exception {
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final TickThread thread = new TickThread(() -> {
            try {
                context().worldData = this.mine;
                test.execute();
            } catch (final Throwable ex) {
                failure.set(ex);
            }
        }, "test");
        thread.start();
        thread.join();
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    private static PluginContext context() {
        return ((TickThread)Thread.currentThread()).lightcone$plugins;
    }

    @Test
    void 換到別的區域後出錯不會留下標記() throws Exception {
        final List<Object> registered = new ArrayList<>();
        set(Mob.class, this.mob, "targetSelector", new Failing(() -> {
            registered.add(this.mine.lightcone$sensing);
            context().worldData = this.other;
        }));
        final Method step = Mob.class.getDeclaredMethod("serverAiStep");
        step.setAccessible(true);
        this.run(() -> assertThrows(ReflectiveOperationException.class, () -> step.invoke(this.mob)));
        assertSame(this.mob.getSensing(), registered.getFirst());
        assertNull(this.mine.lightcone$sensing);
        assertNull(this.other.lightcone$sensing);
        assertTrue(!this.mob.getSensing().lightcone$canDefer());
    }

    /** 換過去之後改方塊時，只找得到那個區域的生物，所以換之前就要查完。 */
    @Test
    void 換到別的區域之前先補查() throws Exception {
        final Husk target = this.husk(2, 5.0);
        final ThreadedRegion<?, ?> region = (ThreadedRegion<?, ?>)unsafe.allocateInstance(ThreadedRegion.class);
        this.run(() -> {
            final Sensing sensing = this.mob.getSensing();
            sensing.lightcone$begin(this.mine);
            sensing.lightcone$defer(target);
            assertEquals(List.of(), this.level.steps);
            switchTo(region, this.other);
            assertEquals(List.of("視線"), this.level.steps);
            assertTrue(!sensing.lightcone$canDefer());
            assertTrue(sensing.hasLineOfSight(target));
            assertEquals(List.of("視線"), this.level.steps); // 沿用換過去之前的結果
        });
    }

    @SuppressWarnings("unchecked")
    private static void switchTo(final ThreadedRegion<?, ?> region, final RegionizedWorldData data) {
        TickRegionScheduler.lightcone$switchRegion((ThreadedRegion<io.papermc.paper.threadedregions.TickRegions.TickRegionData, io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData>)region, data);
    }

    /** 外掛的目標可能移動村民，所以省略的村民要在執行之前查出來。 */
    @Test
    void 執行外掛的目標之前先查出村民() throws Exception {
        final List<Object> steps = this.level.steps;
        final Goal<org.bukkit.entity.Mob> plugin = new Goal<>() {
            @Override
            public boolean shouldActivate() {
                steps.add("shouldActivate");
                return true;
            }

            @Override
            public boolean shouldStayActive() {
                steps.add("shouldStayActive");
                return true;
            }

            @Override
            public void start() {
                steps.add("start");
            }

            @Override
            public void stop() {
                steps.add("stop");
            }

            @Override
            public void tick() {
                steps.add("tick");
            }

            @Override
            public GoalKey<org.bukkit.entity.Mob> getKey() {
                return null;
            }

            @Override
            public EnumSet<GoalType> getTypes() {
                return EnumSet.of(GoalType.MOVE);
            }
        };
        final PaperCustomGoal<org.bukkit.entity.Mob> goal = new PaperCustomGoal<>(plugin);
        final List<Runnable> calls = List.of(goal::canUse, goal::canContinueToUse, goal::start, goal::stop, goal::tick);
        final List<String> names = List.of("shouldActivate", "shouldStayActive", "start", "stop", "tick");
        this.run(() -> {
            for (int i = 0; i < calls.size(); ++i) {
                steps.clear();
                PendingSight.defer(this.level, null, this.mob, new AABB(0, 0, 0, 1, 1, 1));
                calls.get(i).run();
                assertEquals(List.of("村民", names.get(i)), steps);
            }
        });
    }
}
