package lightcone.entity;

import com.google.common.collect.ImmutableMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.behavior.OneShot;
import net.minecraft.world.entity.ai.behavior.declarative.MemoryCondition;
import net.minecraft.world.entity.ai.behavior.declarative.Trigger;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.schedule.Activity;

/**
 * 一個 Brain 的全部行為，依原本的執行順序攤平成陣列。
 *
 * <p>原本每個 tick 都要走過好幾層集合，逐一確認每個行為需要的記憶。大多數行為是因為記憶的有無不符而不能開始，
 * 這裡先用位元遮罩排除它們；排除的條件都沒有副作用，也不取用亂數，所以結果和逐一嘗試相同。
 *
 * <p>行為或記憶種類增加時整份重建。正在執行的迴圈繼續用舊的那一份，和原本走訪舊集合相同。
 */
public final class BrainSteps<E extends LivingEntity> {

    private static final ClassValue<Boolean> VANILLA = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return type.getName().startsWith("net.minecraft.") && type.getClassLoader() == Brain.class.getClassLoader();
        }
    };

    /** 同一個優先順序、同一個活動的行為是一組；第 i 組到 {@code groupEnds[i]} 為止。 */
    private final Activity[] groups;
    private final int[] groupEnds;
    private final BehaviorControl<? super E>[] behaviors;
    /** 第 i 個行為要能開始，這些記憶必須有值。 */
    private final long[] present;
    /** 第 i 個行為要能開始，這些記憶必須沒有值。 */
    private final long[] absent;
    /** 正在執行的行為，由行為自己在狀態改變時更新。 */
    private final long[] running;
    /** 不能靠通知得知狀態的行為（外掛的類別，或同時屬於別處），每次都要詢問。 */
    private final long[] unknown;

    @SuppressWarnings("unchecked")
    public BrainSteps(final Brain<E> brain, final Map<Integer, Map<Activity, Set<BehaviorControl<? super E>>>> behaviorsByPriority) {
        final List<Activity> groups = new ArrayList<>();
        final List<Integer> groupEnds = new ArrayList<>();
        final List<BehaviorControl<? super E>> behaviors = new ArrayList<>();
        for (final Map<Activity, Set<BehaviorControl<? super E>>> byActivity : behaviorsByPriority.values()) {
            for (final Map.Entry<Activity, Set<BehaviorControl<? super E>>> entry : byActivity.entrySet()) {
                behaviors.addAll(entry.getValue());
                groups.add(entry.getKey());
                groupEnds.add(behaviors.size());
            }
        }
        final int size = behaviors.size();
        this.groups = groups.toArray(new Activity[0]);
        this.groupEnds = groupEnds.stream().mapToInt(Integer::intValue).toArray();
        this.behaviors = behaviors.toArray(new BehaviorControl[0]);
        this.present = new long[size];
        this.absent = new long[size];
        this.running = new long[(size + 63) >> 6];
        this.unknown = new long[(size + 63) >> 6];
        for (int i = 0; i < size; ++i) {
            // 外掛的子類別可以覆寫狀態、開始條件或任何一步，所以每次都照原本的方式詢問與嘗試。
            if (!VANILLA.get(this.behaviors[i].getClass())) {
                this.unknown[i >> 6] |= 1L << i;
                continue;
            }
            final Requirements requirements = new Requirements(brain);
            this.behaviors[i].lightcone$requirements(requirements);
            this.present[i] = requirements.present;
            this.absent[i] = requirements.absent;
            final Slot slot = new Slot(this, brain, i);
            if (!this.behaviors[i].lightcone$setSlot(slot)) {
                this.unknown[i >> 6] |= 1L << i;
            } else {
                slot.set(this.behaviors[i].getStatus() == Behavior.Status.RUNNING);
            }
        }
    }

    /** 和原本的雙層走訪相同；活動和記憶都可能在途中改變，所以每次都看目前的狀態。 */
    public void start(final Brain<E> brain, final Set<Activity> activeActivities, final ServerLevel level, final E body, final long time) {
        final BehaviorControl<? super E>[] behaviors = this.behaviors;
        int index = 0;
        for (int group = 0; group < this.groups.length; ++group) {
            final int end = this.groupEnds[group];
            if (!activeActivities.contains(this.groups[group])) {
                index = end;
                continue;
            }
            for (; index < end; ++index) {
                // 原本檢查的是生物目前的 Brain。換過之後，舊的遮罩不能用來判斷新的記憶。
                if (body.getBrain() == brain) {
                    final long memories = brain.lightcone$presentMemories;
                    if ((memories & this.present[index]) != this.present[index] || (memories & this.absent[index]) != 0L) {
                        continue;
                    }
                }
                final BehaviorControl<? super E> behavior = behaviors[index];
                if (behavior.getStatus() == Behavior.Status.STOPPED) {
                    behavior.tryStart(level, body, time);
                }
            }
        }
    }

    /** 依原本的順序加入正在執行的行為。 */
    public void collectRunning(final List<BehaviorControl<? super E>> into) {
        for (int word = 0; word < this.running.length; ++word) {
            for (long bits = this.running[word] | this.unknown[word]; bits != 0L; bits &= bits - 1L) {
                final int index = (word << 6) + Long.numberOfTrailingZeros(bits);
                final BehaviorControl<? super E> behavior = this.behaviors[index];
                if ((this.unknown[word] >>> index & 1L) == 0L || behavior.getStatus() == Behavior.Status.RUNNING) {
                    into.add(behavior);
                }
            }
        }
    }

    /** 行為所在的位置，狀態改變時由行為通知。 */
    public static final class Slot {
        private final BrainSteps<?> steps;
        private final Brain<?> brain;
        private final int index;

        private Slot(final BrainSteps<?> steps, final Brain<?> brain, final int index) {
            this.steps = steps;
            this.brain = brain;
            this.index = index;
        }

        public void set(final boolean running) {
            final long bit = 1L << this.index;
            if (running) {
                this.steps.running[this.index >> 6] |= bit;
            } else {
                this.steps.running[this.index >> 6] &= ~bit;
            }
        }

        /** 同一個行為只能回報給一個位置；同一個 Brain 重建時改成新的位置。 */
        public boolean canReplace(final Slot old) {
            return old == null || old.brain == this.brain && old.steps != this.steps;
        }
    }

    /**
     * 行為開始之前必須成立的記憶條件。只能加入「在任何副作用之前就會檢查」的條件；不確定時少加，只會少省一點。
     */
    public static final class Requirements {
        private final Brain<?> brain;
        private long present;
        private long absent;

        private Requirements(final Brain<?> brain) {
            this.brain = brain;
        }

        public void add(final MemoryModuleType<?> type, final MemoryStatus status) {
            final long bit = this.brain.lightcone$memoryBit(type);
            if (bit == 0L) {
                return; // 沒有登記，或種類多到沒有位元可用：交給原本的檢查
            }
            if (status == MemoryStatus.VALUE_PRESENT) {
                this.present |= bit;
            } else if (status == MemoryStatus.VALUE_ABSENT) {
                this.absent |= bit;
            }
        }

        /** 讀取記憶本身沒有副作用，所以後面的步驟可以繼續加入。 */
        public boolean add(final MemoryCondition<?, ?> condition) {
            this.add(condition.memory(), condition.condition());
            return true;
        }

        /** 前置動作不成立就不會往下走，所以它的條件也算數；但它可能已有副作用，後面的步驟不能再加。 */
        public boolean addDependent(final Trigger<?> dependent) {
            if (dependent instanceof OneShot<?> oneShot) {
                oneShot.lightcone$requirements(this);
            }
            return false;
        }

        /** 內容不會再改變的條件才能事先算好。 */
        public void addAll(final Map<MemoryModuleType<?>, MemoryStatus> conditions) {
            if (conditions instanceof ImmutableMap) {
                conditions.forEach(this::add);
            }
        }
    }
}
