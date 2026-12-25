package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.destroystokyo.paper.entity.ai.GoalKey;
import com.destroystokyo.paper.entity.ai.GoalType;
import com.destroystokyo.paper.entity.ai.PaperCustomGoal;
import com.google.common.collect.ImmutableList;
import com.mojang.datafixers.util.Pair;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.threadedregions.RegionizedServer;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import lightcone.config.LightConeConfig;
import lightcone.entity.GoalList;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.schedule.Activity;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sun.misc.Unsafe;

/** 標示支援的外掛的行為試過存取別的區域之後，只有同一種行為在生物的 tick 開始前先取得權杖。 */
class GoalHoldTest {

    private static final int LIMIT_SECONDS = 30;
    private static Unsafe unsafe;

    @TempDir
    Path dir;

    /** 外掛的程式碼在擁有權檢查沒有通過時走到的地方。 */
    static boolean begin() {
        return NativeAccess.begin();
    }

    // ───── 由外掛的類別載入器載入 ─────

    public abstract static class Plain extends Goal {
        @Override public boolean canUse() { return this.act(); }
        @Override public boolean canContinueToUse() { return this.act(); }
        @Override public boolean requiresUpdateEveryTick() { return this instanceof Often; }
        boolean act() { return true; }
    }

    /** 存取寫在共用的父類別裡，記下的仍然是實際的類別。 */
    public abstract static class Crossing extends Plain {
        @Override boolean act() { return call("begin"); }
    }

    public static final class Local extends Plain {}

    public static final class Remote extends Crossing {}

    public static final class Sibling extends Crossing {}

    public static final class Often extends Crossing {}

    public static final class Api implements com.destroystokyo.paper.entity.ai.Goal<org.bukkit.entity.Mob> {
        @Override public boolean shouldActivate() { return call("begin"); }
        @Override public GoalKey<org.bukkit.entity.Mob> getKey() { return null; }
        @Override public EnumSet<GoalType> getTypes() { return EnumSet.of(GoalType.LOOK); }
    }

    public static final class Behaviour implements BehaviorControl<LivingEntity> {
        @Override public Behavior.Status getStatus() { return Behavior.Status.STOPPED; }
        @Override public Set<MemoryModuleType<?>> getRequiredMemories() { return Set.of(); }
        @Override public boolean tryStart(final ServerLevel level, final LivingEntity body, final long time) { return call("begin"); }
        @Override public void tickOrStop(final ServerLevel level, final LivingEntity body, final long time) {}
        @Override public void doStop(final ServerLevel level, final LivingEntity body, final long time) {}
        @Override public String debugString() { return ""; }
    }

    /** 外掛載入的類別和測試不在同一個執行期套件，不能直接呼叫。 */
    private static boolean call(final String name) {
        try {
            final Method method = Class.forName("lightcone.plugin.GoalHoldTest", true, NativeAccess.class.getClassLoader()).getDeclaredMethod(name);
            method.setAccessible(true);
            return (boolean)method.invoke(null);
        } catch (final ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private abstract static class Loader extends ClassLoader implements ConfiguredPluginClassLoader {
        Loader(final ClassLoader parent) {
            super(parent);
        }
    }

    private static ClassLoader loader(final String plugin) throws Exception {
        final PluginDescriptionFile meta = new PluginDescriptionFile(plugin, "1", "x.Main");
        final String mine = GoalHoldTest.class.getName();
        return new Loader(GoalHoldTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(final String wanted, final boolean resolve) throws ClassNotFoundException {
                if (!wanted.startsWith(mine)) {
                    return super.loadClass(wanted, resolve);
                }
                final Class<?> loaded = this.findLoadedClass(wanted);
                if (loaded != null) {
                    return loaded;
                }
                try (InputStream in = this.getParent().getResourceAsStream(wanted.replace('.', '/') + ".class")) {
                    final byte[] code = in.readAllBytes();
                    return this.defineClass(wanted, code, 0, code.length);
                } catch (final java.io.IOException e) {
                    throw new ClassNotFoundException(wanted, e);
                }
            }

            @Override public io.papermc.paper.plugin.configuration.PluginMeta getConfiguration() { return meta; }
            @Override public Class<?> loadClass(final String wanted, final boolean resolve, final boolean global, final boolean libraries) throws ClassNotFoundException { return this.loadClass(wanted, resolve); }
            @Override public void init(final org.bukkit.plugin.java.JavaPlugin plugin) {}
            @Override public org.bukkit.plugin.java.JavaPlugin getPlugin() { return null; }
            @Override public io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup getGroup() { return null; }
            @Override public void close() {}
        };
    }

    @SuppressWarnings("unchecked")
    private static <T> T make(final ClassLoader loader, final Class<T> type) throws Exception {
        return (T)loader.loadClass(type.getName()).getConstructor().newInstance();
    }

    private static Goal goal(final ClassLoader loader, final Class<?> type) throws Exception {
        return (Goal)make(loader, type);
    }

    // ───── 生物 ─────

    private static void put(final Object on, final Class<?> type, final String name, final Object value) throws Exception {
        unsafe.putObject(on, unsafe.objectFieldOffset(type.getDeclaredField(name)), value);
    }

    private static Mob mob(final Goal... goals) throws Exception {
        final Mob mob = (Mob)unsafe.allocateInstance(Pig.class);
        put(mob, Mob.class, "goalSelector", new GoalSelector());
        put(mob, Mob.class, "targetSelector", new GoalSelector());
        put(mob, LivingEntity.class, "brain", Brain.provider(List.of()).makeBrain(mob, Brain.Packed.EMPTY));
        for (final Goal goal : goals) {
            mob.getGoalSelector().addGoal(1, goal);
        }
        return mob;
    }

    private static WrappedGoal first(final Mob mob) {
        return mob.getGoalSelector().getAvailableGoals().iterator().next();
    }

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = (Unsafe)field.get(null);
    }

    private void configure(final boolean borrow) throws Exception {
        final Path file = this.dir.resolve(borrow + ".yml");
        Files.writeString(file, "plugins:\n  borrow-regions: " + borrow + "\n");
        LightConeConfig.load(file);
    }

    private static Field field(final Class<?> type, final String name) throws Exception {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @BeforeEach
    void start() throws Exception {
        this.configure(true);
        field(PluginTiers.class, "active").setBoolean(null, true);
        field(NativeAccess.class, "mobsBorrow").setBoolean(null, false);
    }

    @AfterEach
    void stop() throws Exception {
        field(PluginTiers.class, "active").setBoolean(null, false);
        field(NativeAccess.class, "mobsBorrow").setBoolean(null, false);
        ((Set<?>)field(PluginTiers.class, "QUEUED").get(null)).clear();
        for (final String name : new String[] {"BORROWERS", "LISTENERS", "REPORTED", "BRAINS"}) {
            ((Set<?>)field(NativeAccess.class, name).get(null)).clear();
        }
        LightConeConfig.load(this.dir.resolve("defaults.yml"));
    }

    private interface Body {
        void run() throws Exception;
    }

    private static void inUnit(final Body body) throws Exception {
        final Throwable[] failure = {null};
        final TickThread thread = new TickThread(() -> {
            RegionAccess.beginRegion(null, "全域");
            try {
                body.run();
            } catch (final Throwable thrown) {
                failure[0] = thrown;
            } finally {
                RegionAccess.releaseBorrowed();
                RegionAccess.endRegion();
            }
        }, "測試");
        thread.start();
        join(thread);
        if (failure[0] != null) {
            throw new AssertionError(failure[0]);
        }
    }

    /** 等待都要有期限：協調器是共用的，一個測試卡住會讓後面的全部跟著卡住。 */
    private static void join(final Thread thread) throws InterruptedException {
        thread.join(LIMIT_SECONDS * 1000L);
        if (thread.isAlive()) {
            final AssertionError stuck = new AssertionError(thread.getName() + " 超過 " + LIMIT_SECONDS + " 秒沒有結束，停在下面的位置");
            stuck.setStackTrace(thread.getStackTrace());
            throw stuck;
        }
    }

    /** 另一個區域拿著權杖。測試中途失敗時也一定會歸還，並回報它自己的例外。 */
    private static final class Holder implements AutoCloseable {
        private final CountDownLatch held = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final TickThread thread;

        /** 拿著權杖直到 {@link #release}。 */
        Holder() {
            this(null);
        }

        /** @param work 拿著權杖時做的事，做完就歸還 */
        Holder(final Body work) {
            this.thread = new TickThread(() -> {
                try {
                    RegionAccess.beginRegion(null, "別區");
                    try {
                        PluginCalls.GATE.enter("別人");
                        try {
                            this.held.countDown();
                            if (work != null) {
                                work.run();
                            } else {
                                assertTrue(this.release.await(LIMIT_SECONDS, TimeUnit.SECONDS), "測試沒有放開權杖");
                            }
                        } finally {
                            PluginCalls.GATE.exit();
                        }
                    } finally {
                        RegionAccess.endRegion();
                    }
                } catch (final Throwable thrown) {
                    this.failure.set(thrown);
                }
            }, "別區");
            this.thread.setDaemon(true);
        }

        Holder start() throws InterruptedException {
            this.thread.start();
            if (!this.held.await(LIMIT_SECONDS, TimeUnit.SECONDS)) {
                final AssertionError stuck = new AssertionError("別區拿不到權杖，停在下面的位置", this.failure.get());
                stuck.setStackTrace(this.thread.getStackTrace());
                throw stuck;
            }
            return this;
        }

        void release() {
            this.release.countDown();
        }

        @Override
        public void close() throws InterruptedException {
            this.release();
            join(this.thread);
            if (this.failure.get() != null) {
                throw new AssertionError("別區失敗", this.failure.get());
            }
        }
    }

    /** 新的工作單位裡，這隻生物的 tick 開始前有沒有取得權杖。 */
    private static boolean holds(final Mob mob, final boolean runningOnly) {
        RegionAccess.safepoint();
        assertFalse(PluginCalls.GATE.hasToken());
        assertFalse(MobHold.lostBeforeGoals(mob, runningOnly));
        return PluginCalls.GATE.hasToken();
    }

    @Test
    void 同一種行為第二次開始前有權杖而其他種沒有() throws Exception {
        final ClassLoader plugin = loader("Native");
        final Mob crossing = mob(goal(plugin, Remote.class));
        final Mob same = mob(goal(plugin, Local.class), goal(plugin, Remote.class));
        final Mob local = mob(goal(plugin, Local.class));
        final Mob sibling = mob(goal(plugin, Sibling.class));
        final Mob another = mob(goal(loader("Other"), Remote.class));
        inUnit(() -> {
            assertFalse(holds(crossing, false)); // 還沒試過
            assertTrue(first(local).canUse());
            assertFalse(NativeAccess.mobsBorrow());
            assertTrue(first(crossing).canUse());
            assertNull(PluginContext.current().goal);
            assertTrue(holds(crossing, false));
            assertTrue(holds(same, false));
            assertFalse(holds(local, false)); // 同一個外掛，但這一種沒有試過
            assertFalse(holds(sibling, false)); // 只有父類別相同
            assertFalse(holds(another, false)); // 別的外掛裡同名的類別
            assertFalse(holds(mob(), false));
        });
        assertEquals("Native", first(crossing).lightcone$borrower());
    }

    @Test
    void 拿不到權杖的那一次也要記下() throws Exception {
        final Mob mob = mob(goal(loader("Native"), Remote.class));
        try (Holder other = new Holder().start()) {
            inUnit(() -> {
                assertFalse(first(mob).canUse());
                RegionAccess.safepoint();
                new Thread(() -> {
                    try {
                        Thread.sleep(200L);
                        put(mob, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED); // 等待期間被別人移除
                    } catch (final Exception e) {
                        throw new AssertionError(e);
                    } finally {
                        other.release();
                    }
                }).start();
                assertTrue(MobHold.lostBeforeGoals(mob, false), "等待過，要重新確認牠還在");
                assertTrue(PluginCalls.GATE.hasToken());
                assertTrue(first(mob).canUse());
            });
        }
    }

    /** 這時已經停住別的區域。沒有記成外掛取得的話，行為換到別的區域之後不會換回來，等不到時也會丟出外掛沒看過的例外。 */
    @Test
    void 等待期間自己的區域被存取過時之後的存取仍然算外掛的() throws Exception {
        final Mob mob = mob(goal(loader("Native"), Remote.class));
        inUnit(() -> assertTrue(first(mob).canUse()));
        put(mob, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
        final AtomicReference<Thread> waiting = new AtomicReference<>();
        try (Holder other = new Holder(() -> {
            final long start = System.nanoTime();
            while (waiting.get() == null || waiting.get().getState() != Thread.State.TIMED_WAITING && waiting.get().getState() != Thread.State.WAITING) {
                assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(LIMIT_SECONDS), "對方一直沒有等權杖");
                Thread.onSpinWait();
            }
            PluginCalls.GATE.touchForeign("全域");
        })) {
            inUnit(() -> {
                other.start();
                waiting.set(Thread.currentThread());
                assertTrue(MobHold.lostBeforeGoals(mob, false));
                assertTrue(PluginContext.current().retained);
                assertTrue(PluginContext.current().lent);
                RegionAccess.safepoint();
                assertFalse(PluginContext.current().lent);
            });
        }
    }

    /** 拿著權杖的人可能正在等這個區域做完某件事。每一隻都等到上限的話，整個區域會停住好幾分鐘。 */
    @Test
    void 等不到權杖時同一個tick只等一次() throws Exception {
        final Mob mob = mob(goal(loader("Native"), Remote.class));
        inUnit(() -> assertTrue(first(mob).canUse()));
        put(mob, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
        try (Holder other = new Holder().start()) {
            inUnit(() -> {
                final long start = System.nanoTime();
                for (int i = 0; i < 4; ++i) {
                    MobHold.lostBeforeGoals(mob, false);
                    assertFalse(PluginCalls.GATE.hasToken());
                    RegionAccess.safepoint(); // 每隻生物之間
                }
                final long waited = (System.nanoTime() - start) / 1_000_000L;
                assertTrue(waited >= 900L && waited < 1900L, () -> waited + " ms");
            });
        }
        inUnit(() -> {
            MobHold.lostBeforeGoals(mob, false);
            assertTrue(PluginCalls.GATE.hasToken(), "下一個 tick 要重新嘗試");
        });
    }

    @Test
    void API的自訂行為記的是外掛自己的類別() throws Exception {
        final ClassLoader plugin = loader("Native");
        final Mob mob = mob(new PaperCustomGoal<>((com.destroystokyo.paper.entity.ai.Goal<org.bukkit.entity.Mob>)(Object)make(plugin, Api.class)));
        final Mob other = mob(new PaperCustomGoal<>((com.destroystokyo.paper.entity.ai.Goal<org.bukkit.entity.Mob>)(Object)make(loader("Other"), Api.class)));
        inUnit(() -> {
            assertFalse(holds(mob, false));
            assertTrue(first(mob).canUse());
            assertTrue(holds(mob, false));
            assertFalse(holds(other, false));
        });
    }

    @Test
    void 只更新正在執行的行為時其他行為不算() throws Exception {
        final ClassLoader plugin = loader("Native");
        final Mob often = mob(goal(plugin, Often.class));
        final Mob seldom = mob(goal(plugin, Remote.class));
        inUnit(() -> {
            assertTrue(first(often).canUse());
            RegionAccess.safepoint();
            assertTrue(first(seldom).canUse());
            assertFalse(holds(often, true));
            first(often).start();
            first(seldom).start();
            assertTrue(holds(often, true));
            assertFalse(holds(seldom, true));
        });
    }

    @Test
    void 關閉借用時不記也不取得() throws Exception {
        final Mob mob = mob(goal(loader("Native"), Remote.class));
        this.configure(false);
        inUnit(() -> {
            assertFalse(first(mob).canUse());
            assertFalse(NativeAccess.mobsBorrow());
            assertFalse(holds(mob, false));
        });
        this.configure(true);
        inUnit(() -> assertTrue(first(mob).canUse()));
        this.configure(false); // 已經記下之後才關閉
        inUnit(() -> assertFalse(holds(mob, false)));
    }

    @Test
    void 外掛在行為以外的地方存取過時行為不受影響() throws Exception {
        final ClassLoader plugin = loader("Native");
        final Mob mob = mob(goal(plugin, Remote.class));
        final Goal direct = goal(plugin, Remote.class);
        inUnit(() -> {
            assertTrue(direct.canUse()); // 和工作裡的存取相同，不是核心執行的行為
            assertTrue(NativeAccess.borrows("Native"));
            assertFalse(holds(mob, false));
        });
    }

    @Test
    void 移除行為之後不再取得() throws Exception {
        final ClassLoader plugin = loader("Native");
        final Goal remote = goal(plugin, Remote.class);
        final Mob mob = mob(remote, goal(plugin, Local.class));
        inUnit(() -> {
            assertTrue(first(mob).canUse());
            assertTrue(holds(mob, false));
            mob.getGoalSelector().removeAllGoals(goal -> goal == remote);
            assertFalse(holds(mob, false));
        });
        assertNull(GoalList.borrower(mob.getGoalSelector().getAvailableGoals(), false));
    }

    @Test
    void Brain的行為存取過的外掛才先取得() throws Exception {
        final Mob mob = mob();
        final Mob other = mob();
        brain(mob).addActivity(Activity.CORE, ImmutableList.of(Pair.of(0, behaviour("Native"))), Set.of(), Set.of());
        brain(other).addActivity(Activity.CORE, ImmutableList.of(Pair.of(0, behaviour("Other"))), Set.of(), Set.of());
        final ServerLevel level = (ServerLevel)unsafe.allocateInstance(ServerLevel.class);
        final Goal task = goal(loader("Native"), Remote.class);
        inUnit(() -> {
            final RegionizedWorldData data = (RegionizedWorldData)unsafe.allocateInstance(RegionizedWorldData.class);
            put(data, RegionizedWorldData.class, "world", level);
            put(data, RegionizedWorldData.class, "tickData", new RegionizedServer.WorldLevelData(level, 0L));
            PluginContext.current().worldData = data;
            assertTrue(task.canUse()); // 外掛只在別的地方存取過
            assertFalse(holds(mob, false));
            final Method start = Brain.class.getDeclaredMethod("startEachNonRunningBehavior", ServerLevel.class, LivingEntity.class);
            start.setAccessible(true);
            brain(mob).setCoreActivities(Set.of(Activity.CORE));
            brain(mob).useDefaultActivity();
            start.invoke(brain(mob), level, mob);
            assertTrue(holds(mob, false));
            assertTrue(holds(mob, true));
            assertFalse(holds(other, false));
        });
    }

    @SuppressWarnings("unchecked")
    private static BehaviorControl<LivingEntity> behaviour(final String plugin) throws Exception {
        return (BehaviorControl<LivingEntity>)(Object)make(loader(plugin), Behaviour.class);
    }

    @SuppressWarnings("unchecked")
    private static Brain<LivingEntity> brain(final Mob mob) {
        return (Brain<LivingEntity>)(Object)mob.getBrain();
    }
}
