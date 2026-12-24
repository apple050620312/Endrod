package lightcone.entity;

import io.papermc.paper.entity.activation.ActivationRange;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.Arrays;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.sensing.Sensing;
import net.minecraft.world.entity.monster.Enderman;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * 一個生物在這個 tick 省下的視線檢查。
 *
 * <p>視線結果會快取到生物下一次選擇行為之前。省略之後才用到時，必須得到和當時檢查相同的結果，所以記住省略
 * 當時的位置，並在方塊改變之前（{@link #beforeBlockChange()}）與外掛換到別的區域之前補查。
 *
 * <p>選完行為之後就不再追蹤方塊。之後只有不活躍的生物會沿用快取，所以下一個 tick 可能不活躍的生物不省略。
 */
public final class DeferredSight {

    private static final int STRIDE = 6;

    /** 改寫視線檢查的類別，以及會突然傳送、離開活躍範圍的生物，都不省略。 */
    private static final ClassValue<Boolean> SUPPORTED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            try {
                return PathPass.isVanilla(type) && !Enderman.class.isAssignableFrom(type) && !Shulker.class.isAssignableFrom(type)
                    && type.getMethod("hasLineOfSight", Entity.class).getDeclaringClass() == LivingEntity.class
                    && type.getMethod("hasLineOfSight", Entity.class, ClipContext.Block.class, ClipContext.Fluid.class, double.class)
                        .getDeclaringClass() == LivingEntity.class;
            } catch (final NoSuchMethodException ex) {
                throw new IllegalStateException(ex);
            }
        }
    };

    private final Int2IntOpenHashMap slots = new Int2IntOpenHashMap();
    private double[] positions = new double[STRIDE * 8];
    private Level level;

    public DeferredSight(final Level level) {
        this.level = level;
        this.slots.defaultReturnValue(-1);
    }

    public static boolean isSupported(final Mob mob) {
        return SUPPORTED.get(mob.getClass()) && ActivationRange.lightcone$staysActive(mob);
    }

    /** 方塊改變之前呼叫。正在選擇行為的生物如果省略過視線檢查，現在就要查完。 */
    public static void beforeBlockChange() {
        final RegionizedWorldData worldData = TickRegionScheduler.getCurrentRegionizedWorldData();
        if (worldData != null && worldData.lightcone$sensing != null) {
            worldData.lightcone$sensing.lightcone$settle();
        }
    }

    /** 外掛要存取別的區域，之後從目前區域找不到這個生物，也就不會在方塊改變前補查。現在就查完，這一輪不再省略。 */
    public static void beforeRegionSwitch(final @Nullable RegionizedWorldData from) {
        if (from != null && from.lightcone$sensing != null) {
            final Sensing sensing = from.lightcone$sensing;
            sensing.lightcone$settle();
            sensing.lightcone$end();
        }
    }

    public void clear() {
        if (!this.slots.isEmpty()) {
            this.slots.clear();
        }
    }

    public void add(final Mob mob, final Entity target) {
        final int slot = this.slots.size();
        if (this.slots.putIfAbsent(target.getId(), slot) != -1) {
            return; // 原本也只在第一次檢查時計算
        }
        if (slot == 0) {
            this.level = mob.level();
        }
        if ((slot + 1) * STRIDE > this.positions.length) {
            this.positions = Arrays.copyOf(this.positions, this.positions.length * 2);
        }
        final double[] positions = this.positions;
        final int at = slot * STRIDE;
        positions[at] = mob.getX();
        positions[at + 1] = mob.getEyeY();
        positions[at + 2] = mob.getZ();
        positions[at + 3] = target.getX();
        positions[at + 4] = target.getEyeY();
        positions[at + 5] = target.getZ();
    }

    /** 沒有省略過，就是一般的視線檢查。 */
    public boolean hasLineOfSight(final Mob mob, final Entity target) {
        final int slot = this.slots.isEmpty() ? -1 : this.slots.get(target.getId());
        if (slot == -1) {
            return mob.hasLineOfSight(target);
        }
        return this.compute(mob, slot);
    }

    /** 查完所有省略的對象，把結果放進視線的快取。 */
    public void settle(final Mob mob, final IntSet seen, final IntSet unseen) {
        for (final Int2IntMap.Entry entry : this.slots.int2IntEntrySet()) {
            final int targetId = entry.getIntKey();
            if (!seen.contains(targetId) && !unseen.contains(targetId)) {
                (this.compute(mob, entry.getIntValue()) ? seen : unseen).add(targetId);
            }
        }
        this.slots.clear();
    }

    /** 以省略當時的位置計算，必須和 LivingEntity#hasLineOfSight 一致。 */
    private boolean compute(final Mob mob, final int slot) {
        final double[] positions = this.positions;
        final int at = slot * STRIDE;
        final Vec3 from = new Vec3(positions[at], positions[at + 1], positions[at + 2]);
        final Vec3 to = new Vec3(positions[at + 3], positions[at + 4], positions[at + 5]);
        return !(to.distanceToSqr(from) > Mth.square(128.0))
            && this.level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mob)).getType() == HitResult.Type.MISS;
    }
}
