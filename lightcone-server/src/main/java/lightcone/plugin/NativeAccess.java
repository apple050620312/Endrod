package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import lightcone.config.LightConeConfig;
import lightcone.region.NotOwnedException;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * 標示支援區域執行緒的外掛，在不屬於那個位置的執行緒上存取世界：暫時停住其他區域讓它做完，不丟出例外。
 *
 * <p>只有擁有權檢查已經沒通過、原本就要丟出例外時才會到這裡，所以寫法正確的外掛不受影響。取得後保留到工作單位結束
 * （這個工作、封包或實體處理完），因為外掛接著還會使用剛拿到的對象，而核心無從得知它用完了沒有。
 *
 * <p>這類外掛平常不拿權杖。第一次存取時工作已經做到一半，所以只在權杖當場就拿得到時才讓它做完，否則照原本的方式丟出
 * 例外：等待的話，別人可以拿走它或核心先前確認過的東西。記下之後，它的工作與指令在開始之前先取得權杖，監聽者由
 * {@link ActionHold} 在動作讀取狀態之前取得，生物的行為由 {@link MobHold} 在牠的 tick 開始之前取得。行為只記下試過的那一種，
 * 同一個外掛的其他行為不受影響；Brain 的行為與感測器記到外掛為止。
 *
 * <p>拿到權杖之後才等其他區域停下，這段期間沒有別人可以進來。外掛可能拿著鎖，或讓別的區域等它的結果；協調器查得到一般的鎖，
 * 查不到的只能靠等待上限，超過就丟出例外，而且這個工作單位不再嘗試。
 */
public final class NativeAccess {

    private static final Logger LOGGER = LogUtils.getLogger();
    static final long WAIT_LIMIT_NANOS = TimeUnit.SECONDS.toNanos(1L);
    /** 核心操作做到一半時，每次最多再等別的區域這麼久。這時放棄會弄丟東西，只用來避免和外掛自己的等待永遠卡住。 */
    static final long FINISH_LIMIT_NANOS = TimeUnit.SECONDS.toNanos(10L);
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();
    /** 存取過別的區域的外掛，工作與指令要在開始之前先取得權杖。 */
    private static final Set<String> BORROWERS = ConcurrentHashMap.newKeySet();
    /** 在事件途中存取過的監聽者屬於哪個外掛，動作要在讀取狀態之前先取得權杖。 */
    private static final Set<String> LISTENERS = ConcurrentHashMap.newKeySet();
    private static volatile boolean remembered;
    /** 處理函式可能寫在哪些外掛裡。監聽者繼承別的外掛的類別，或由函式庫外掛替別人登記時，和登記的外掛不同。 */
    private static final ClassValue<Set<String>> OWNERS = new ClassValue<>() {
        @Override
        protected Set<String> computeValue(final Class<?> listener) {
            final Set<String> owners = new HashSet<>();
            for (Class<?> type = listener; type != null; type = type.getSuperclass()) {
                final PluginMeta owner = PluginTiers.ownerOf(type);
                if (owner != null) {
                    owners.add(owner.getName());
                }
            }
            return Set.copyOf(owners);
        }
    };
    private static final ClassValue<GoalKind> GOAL_KINDS = new ClassValue<>() {
        @Override
        protected GoalKind computeValue(final Class<?> type) {
            return new GoalKind();
        }
    };
    /** 自己的 Brain 行為或感測器存取過別的區域的外掛。 */
    private static final Set<String> BRAINS = ConcurrentHashMap.newKeySet();
    /** 有任何生物的行為存取過別的區域。為 false 時每隻生物都不必多查。 */
    private static volatile boolean mobsBorrow;
    /** 有任何外掛用過。為 false 時其他入口都直接結束。 */
    private static volatile boolean used;

    private NativeAccess() {}

    // ───── 擁有權檢查沒有通過時呼叫，回傳 false 就照原本的方式丟出例外 ─────

    public static boolean claim(final ServerLevel world, final int chunkX, final int chunkZ) {
        return claim(() -> RegionAccess.claim(world, chunkX, chunkZ));
    }

    public static boolean claim(final ServerLevel world, final int fromChunkX, final int fromChunkZ, final int toChunkX, final int toChunkZ) {
        return claim(() -> RegionAccess.claim(world, fromChunkX, fromChunkZ, toChunkX, toChunkZ));
    }

    public static boolean claim(final Entity entity) {
        return claim(() -> RegionAccess.claim(entity));
    }

    static boolean claim(final BooleanSupplier access) {
        if (used && Thread.currentThread() instanceof final TickThread thread && thread.lightcone$plugins.lent) {
            return attempt(thread.lightcone$plugins, access); // 已經取得過，不必再查是誰
        }
        return access.getAsBoolean() || begin() && attempt(PluginContext.current(), access);
    }

    /** 等不到時回傳 false，由呼叫者照原本的方式丟出例外：外掛只會接住原本就會看到的那一種。 */
    static boolean attempt(final PluginContext context, final BooleanSupplier access) {
        if (!context.lent || context.depth != 0) {
            return access.getAsBoolean(); // 外層是排隊的外掛，和它自己存取相同
        }
        if (refuses(context)) {
            return false;
        }
        final boolean gaveUp = context.gaveUp;
        context.gaveUp = false; // 正在做完之前就開始的操作
        final boolean finishing = gaveUp || PluginCalls.GATE.overtakes() != context.overtakes;
        final long limit = finishing ? PluginCalls.GATE.replaceLimit(FINISH_LIMIT_NANOS) : 0L;
        try {
            return access.getAsBoolean() && !refuses(context);
        } catch (final CrossRegionConflictException _) {
            giveUp(context);
            return false;
        } finally {
            context.gaveUp |= gaveUp;
            if (finishing) {
                PluginCalls.GATE.replaceLimit(limit);
            }
        }
    }

    static void giveUp(final PluginContext context) {
        context.gaveUp = true;
        if (context.gaveUpAt == null) {
            context.gaveUpAt = Thread.currentThread().getStackTrace();
        }
    }

    /** 權杖轉走過之後，外掛不可以再碰借來的區域。核心在那之前就開始的操作要做完，所以先等對方歸還。 */
    static boolean lost(final PluginContext context) {
        if (PluginCalls.GATE.overtakes() == context.overtakes) {
            return false;
        }
        if (refuses(context)) {
            return true;
        }
        PluginCalls.GATE.checkOwned();
        return false;
    }

    /**
     * 等不到，或權杖因為鎖的循環轉走過，之後都不可以再有新的存取：別人可能動過這個工作先前確認過的東西。在那之前就已經
     * 開始的核心操作例外，例如箱子裡的物品掉到一半，停在中間會弄丟剩下的。這時對方只是先做完手上的工作，等得到。
     */
    private static boolean refuses(final PluginContext context) {
        final int overtakes = PluginCalls.GATE.overtakes() - context.overtakes;
        if (overtakes == 0 && !context.gaveUp) {
            return false;
        }
        final Operation current = Operation.find();
        if (current == null) {
            return context.gaveUp; // 外掛已經結束，核心正在做剩下的步驟
        }
        if (context.gaveUp && !current.isOngoing(context.gaveUpAt)) {
            return true;
        }
        final List<StackTraceElement[]> stacks = PluginCalls.GATE.overtakenStacks();
        if (stacks.size() < overtakes) {
            return true;
        }
        for (int i = stacks.size() - overtakes; i < stacks.size(); ++i) {
            if (!current.isOngoing(stacks.get(i))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 目前正在執行、由外掛發動的核心呼叫。
     *
     * @param frames 目前的呼叫堆疊，最近的呼叫在最前面
     * @param plugin 最靠近的外掛在第幾個，它前面那一個就是被呼叫的核心方法
     */
    private record Operation(List<StackWalker.StackFrame> frames, int plugin) {

        // 反射的呼叫也要算進去，才能和 Thread.getStackTrace 逐一對照
        private static final StackWalker WALKER = StackWalker.getInstance(
            Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE, StackWalker.Option.SHOW_REFLECT_FRAMES));

        /** @return 堆疊上沒有外掛時是 {@code null} */
        static @Nullable Operation find() {
            final List<StackWalker.StackFrame> frames = WALKER.walk(java.util.stream.Stream::toList);
            for (int i = 0; i < frames.size(); ++i) {
                if (PluginTiers.ownerOf(frames.get(i).getDeclaringClass()) != null) {
                    return new Operation(frames, i);
                }
            }
            return null;
        }

        /**
         * 記錄 {@code earlier} 的時候這個呼叫是不是已經開始了：從最外層到外掛都停在同一行，而且呼叫的是同一個方法。
         * 外掛在同一行重複呼叫同一個方法時分不出是第幾次，一律當成同一個。
         */
        boolean isOngoing(final StackTraceElement[] earlier) {
            final int shift = earlier.length - this.frames.size();
            if (this.plugin == 0 || this.plugin - 1 + shift < 0) {
                return false;
            }
            for (int i = this.frames.size() - 1; i >= this.plugin; --i) {
                if (!isSameMethod(this.frames.get(i), earlier[i + shift]) || this.frames.get(i).getLineNumber() != earlier[i + shift].getLineNumber()) {
                    return false;
                }
            }
            return isSameMethod(this.frames.get(this.plugin - 1), earlier[this.plugin - 1 + shift]);
        }

        private static boolean isSameMethod(final StackWalker.StackFrame frame, final StackTraceElement earlier) {
            return frame.getMethodName().equals(earlier.getMethodName()) && frame.getClassName().equals(earlier.getClassName());
        }
    }

    /**
     * 外掛不經過 Bukkit、直接呼叫核心的方法操作別的區域的玩家：先取得他的區域。沒有取得的話，核心會當成他被處理函式
     * 傳走而略過，外掛不會收到例外。
     *
     * @return 已經取得；這個工作單位裡真的被傳走，或不是外掛呼叫的，回傳 false
     */
    static boolean reached(final ServerPlayer player) {
        if (!PluginTiers.isActive() || !(Thread.currentThread() instanceof final TickThread thread) || !LightConeConfig.get().plugins.borrowRegions()) {
            return false;
        }
        final PluginContext context = thread.lightcone$plugins;
        if (!context.inUnit || departedNow(context, player.lightcone$departure)) {
            return false;
        }
        // 核心自己碰到時不可以取得：對方可能是在等待期間被別人移走的
        return Caller.find() != null && claim(player) && TickThread.isTickThreadFor(player);
    }

    /** 玩家是不是在這個工作單位裡離開的。 */
    static boolean departedNow(final PluginContext context, final PluginContext.@Nullable Departure departure) {
        return departure != null && departure.context() == context && departure.unit() == context.unit;
    }

    /**
     * 讓目前的工作單位可以存取別的區域。途中一律不等權杖：等待期間別人可以存取這個區域，核心或外掛先前確認過的東西就
     * 不算數了，而單獨執行時這個區域不會有別人來碰。拿不到時記下外掛，下一次在開始之前先取得。
     *
     * @return 不是外掛造成的、現在不能等待，或權杖在別人手上時是 false
     */
    static boolean begin() {
        if (!PluginTiers.isActive() || !(Thread.currentThread() instanceof final TickThread thread) || !LightConeConfig.get().plugins.borrowRegions()) {
            return false;
        }
        final PluginContext context = thread.lightcone$plugins;
        if (context.lent || context.gaveUp || !context.inUnit || context.areaLocks != 0) {
            return false;
        }
        final Caller caller = Caller.find();
        if (caller == null) {
            return false; // 核心自己的錯誤要照樣丟出
        }
        remember(context, caller);
        PluginCalls.GATE.recordOvertakes();
        if (context.depth == 0) { // 不是 0 時，外層排隊的外掛已經持有權杖
            final boolean held = PluginCalls.GATE.hasToken();
            if (!PluginCalls.GATE.tryKeepToken(caller.plugin, WAIT_LIMIT_NANOS)) {
                return false;
            }
            if (!held) {
                PluginTick.acquired(context);
            }
            context.plugin = caller.plugin;
        }
        context.lent = true;
        used = true;
        return true;
    }

    /**
     * 要同步載入的區塊屬於借來的區域。載入期間核心會檢查別的位置，照一般的規則會換回原本的區域，借來的區域就沒有人執行
     * 載入工作，永遠等不到，所以要在 {@link #perform} 裡等。取不到時回傳 false，由呼叫者照原本的方式丟出例外。
     */
    static boolean mustVisit(final ServerLevel world, final int chunkX, final int chunkZ) {
        if (!(Thread.currentThread() instanceof final TickThread thread)) {
            return false;
        }
        final PluginContext context = thread.lightcone$plugins;
        if (context.depth != 0 || !context.inUnit) {
            return false;
        }
        final var region = world.regioniser.getRegionAtUnsynchronised(chunkX, chunkZ);
        return (region == null || region != context.home) && claim(world, chunkX, chunkZ);
    }

    /**
     * 核心即將改變別的區域的狀態：是不是標示支援的外掛要求的。是的話要先取得，取不到就在改變之前丟出例外。
     *
     * <p>這時不看現在能不能取得：已經放棄或拿著區塊系統的鎖時也要丟出例外。
     */
    static boolean isCalling() {
        return PluginTiers.isActive() && Thread.currentThread() instanceof TickThread && !PluginContext.inPluginCode()
            && LightConeConfig.get().plugins.borrowRegions() && Caller.find() != null;
    }

    /**
     * 需要的區域都已經取得，由核心替外掛做完一段工作，期間的規則和排隊的外掛相同。工作裡又需要等別的區域而等不到時，
     * 外掛接到的例外和其他存取相同。
     */
    static <T> T perform(final Supplier<T> work) {
        final PluginContext context = PluginContext.current();
        final boolean suspended = context.suspended;
        final boolean outermost = context.depth == 0;
        context.suspended = false;
        if (++context.depth == 1) {
            ++context.task;
            MainThread.entered(context);
        }
        try {
            return work.get();
        } catch (final CrossRegionConflictException conflict) {
            if (!outermost) {
                throw conflict;
            }
            giveUp(context);
            throw NotOwnedException.report("Cannot finish touching another region", conflict.getMessage());
        } finally {
            context.suspended = suspended;
            if (--context.depth == 0) {
                MainThread.exited(context);
            }
        }
    }

    /**
     * @param plugin 最靠近的外掛
     * @param plugins 堆疊上的每一個外掛，最靠近的在最前面。工作可能是別的外掛排的，再呼叫函式庫外掛去存取
     * @param listeners 每一層事件的監聽者屬於哪個外掛。事件裡又觸發事件時，每一層的核心操作都還沒做完
     * @param goal 由生物的行為直接造成時，是哪個外掛的行為；否則是 {@code null}。行為觸發的事件裡的監聽者不算，由 {@link ActionHold} 處理
     * @param brain 和 {@code goal} 相同，由 Brain 的行為或感測器造成
     */
    private record Caller(String plugin, String where, Set<String> plugins, Set<String> listeners, @Nullable String goal, @Nullable String brain) {

        static Caller find() {
            return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> {
                final Set<String> plugins = new LinkedHashSet<>();
                final Set<String> listeners = new HashSet<>();
                String plugin = null;
                String where = null;
                String nearest = null;
                String goal = null;
                String brain = null;
                boolean direct = true; // 還沒走到任何事件、行為或 Brain
                for (final var each = frames.iterator(); each.hasNext(); ) {
                    final StackWalker.StackFrame frame = each.next();
                    if (frame.getDeclaringClass() == RegisteredListener.class) {
                        if (nearest != null) {
                            listeners.add(nearest);
                        }
                        nearest = null;
                        direct = false;
                        continue;
                    }
                    if (direct && plugin != null) {
                        if (frame.getDeclaringClass() == WrappedGoal.class) {
                            goal = nearest;
                            direct = false;
                        } else if (frame.getDeclaringClass() == Brain.class) {
                            brain = nearest;
                            direct = false;
                        }
                    }
                    final PluginMeta owner = PluginTiers.ownerOf(frame.getDeclaringClass());
                    if (owner != null) {
                        nearest = owner.getName();
                        plugins.add(nearest);
                        if (plugin == null) {
                            plugin = nearest;
                            where = frame.getClassName() + "." + frame.getMethodName() + ":" + frame.getLineNumber();
                        }
                    }
                }
                return plugin == null ? null : new Caller(plugin, where, plugins, listeners, goal, brain);
            });
        }
    }

    private static void remember(final PluginContext context, final Caller caller) {
        BORROWERS.addAll(caller.plugins);
        LISTENERS.addAll(caller.listeners);
        remembered = true;
        if (caller.goal != null && context.goal != null) {
            context.goal.borrower = caller.goal;
            mobsBorrow = true;
        }
        if (caller.brain != null) {
            BRAINS.add(caller.brain);
            mobsBorrow = true;
        }
        // 標示支援的外掛直接呼叫排隊的外掛，由後者存取時，要改成排隊的是前者
        final String plugin = caller.plugins.stream().filter(name -> !PluginTiers.isQueuedName(name)).findFirst().orElse(null);
        if (plugin != null && LightConeConfig.get().plugins.suggestQueued() && REPORTED.add(plugin)) {
            LOGGER.warn("外掛 {} 標示支援區域執行緒，卻在不屬於那個位置的執行緒上存取世界（{}）。Folia 會丟出例外，這裡改成暫時停住其他區域讓它做完。"
                + "第一次可能仍會看到一次例外，之後它的工作會和排隊執行的外掛輪流執行，次數多時會變慢。請回報給外掛作者。"
                + "想避免第一次的例外，或它還有功能不正常，可以在 config/lightcone.yml 的 plugins.queued 加入 \"{}\" 後重新啟動，改為排隊執行",
                plugin, caller.where, plugin);
        }
    }

    // ───── 開始之前先取得權杖 ─────

    /**
     * 執行外掛排的工作之前呼叫。這時還沒有做到一半的操作。
     *
     * @return 是否等過；是的話要重新確認對象還在
     */
    public static boolean beforeTask(final Plugin plugin) {
        return remembered && borrows(plugin.getName()) && hold(plugin.getName());
    }

    /** 呼叫外掛產生的子類別之前呼叫，排隊的外掛也在這時取得權杖。回傳值和 {@link #beforeTask} 相同。 */
    static boolean beforeObject(final @Nullable PluginMeta owner) {
        return remembered && owner != null && borrows(owner.getName()) && !PluginTiers.isQueued(owner) && hold(owner.getName());
    }

    // ───── 生物的行為 ─────

    /**
     * 一種外掛行為，每個類別一份。只記下真的試過的類別：整個外掛的行為都先取得權杖的話，有這個外掛的生物的區域會輪流執行。
     */
    public static final class GoalKind {
        /** 這一種行為直接存取過別的區域時，是哪個外掛；沒有時是 {@code null}。 */
        private volatile @Nullable String borrower;

        private GoalKind() {}

        public @Nullable String borrower() {
            return this.borrower;
        }
    }

    /** @return 核心自己的行為是 {@code null} */
    public static @Nullable GoalKind goalKind(final Object goal) {
        return PluginTiers.isForeign(goal) ? GOAL_KINDS.get(goal.getClass()) : null;
    }

    /**
     * 執行外掛的行為之前呼叫，途中存取別的區域時才知道是哪一種。
     *
     * @return 外層的行為，結束時交給 {@link #exitGoal}
     */
    public static @Nullable GoalKind enterGoal(final GoalKind kind) {
        if (!(Thread.currentThread() instanceof final TickThread thread)) {
            return null;
        }
        final GoalKind outer = thread.lightcone$plugins.goal;
        thread.lightcone$plugins.goal = kind;
        return outer;
    }

    public static void exitGoal(final @Nullable GoalKind outer) {
        if (Thread.currentThread() instanceof final TickThread thread) {
            thread.lightcone$plugins.goal = outer;
        }
    }

    /** 物件屬於標示支援的外掛時，把外掛名稱加進 {@code owners}。給 Brain 登記行為與感測器時使用。 */
    public static @Nullable Set<String> withNativeOwner(final @Nullable Set<String> owners, final Object behavior) {
        final PluginMeta owner = PluginTiers.isForeign(behavior) ? PluginTiers.ownerOf(behavior.getClass()) : null;
        if (owner == null || PluginTiers.isQueued(owner)) {
            return owners;
        }
        final Set<String> all = owners == null ? new HashSet<>() : owners;
        all.add(owner.getName());
        return all;
    }

    /** 有沒有任何生物的行為試過存取別的區域。 */
    static boolean mobsBorrow() {
        return mobsBorrow;
    }

    /**
     * 有生物的行為試過存取別的區域，在牠的 tick 開始之前呼叫。拿著權杖的人可能正在等這個區域做完某件事，而生物很多，所以等不到
     * 一次之後，這個區域的這個 tick 不再等，照原本的方式在途中嘗試。
     *
     * @return 是否等過；是的話要重新確認牠還在
     */
    static boolean beforeGoals(final String plugin) {
        if (!(Thread.currentThread() instanceof final TickThread thread) || thread.lightcone$plugins.missedGoals) {
            return false;
        }
        final boolean waited = hold(plugin);
        thread.lightcone$plugins.missedGoals = waited && !PluginCalls.GATE.hasToken();
        return waited;
    }

    /** @return {@code owners} 裡 Brain 行為試過存取別的區域的外掛 */
    static @Nullable String brainBorrower(final @Nullable Set<String> owners) {
        if (owners != null) {
            for (final String owner : owners) {
                if (BRAINS.contains(owner)) {
                    return owner;
                }
            }
        }
        return null;
    }

    /** 全域區域的工作之間沒有安全點，做完就歸還，不讓後面的工作一直停住其他區域。 */
    public static void afterGlobalTask(final Plugin plugin) {
        if (remembered && borrows(plugin.getName())) {
            RegionAccess.safepoint();
        }
    }

    /** 有沒有外掛試過存取別的區域。 */
    static boolean isRemembered() {
        return remembered;
    }

    /** 這個外掛試過存取別的區域。 */
    static boolean borrows(final String plugin) {
        return BORROWERS.contains(plugin);
    }

    /** 等不到時照常執行：可能正是持有的人在等這個工作做完。之後需要時再試，拿不到就照原本丟出例外。 */
    static boolean hold(final String plugin) {
        if (!(Thread.currentThread() instanceof final TickThread thread) || !LightConeConfig.get().plugins.borrowRegions()) {
            return false;
        }
        final PluginContext context = thread.lightcone$plugins;
        if (context.depth != 0 || !context.inUnit || context.areaLocks != 0 || PluginCalls.GATE.hasToken()) {
            return false;
        }
        final boolean waited = PluginCalls.waited(context, PluginCalls.GATE.keepToken(plugin, WAIT_LIMIT_NANOS));
        if (PluginCalls.GATE.hasToken()) {
            PluginTick.acquired(context);
            if (context.retained) {
                // 等待期間自己的區域被存取過，已經停住別的區域：之後的存取不會經過 begin，要在這裡記成外掛取得的，
                // 才會換回原本的區域，等不到時也才會丟出外掛看得懂的例外
                context.lent = true;
                used = true;
            }
        }
        return waited;
    }

    // ───── 核心 ─────

    /**
     * 外掛的程式碼結束後呼叫，把目前區域換回來。只能用在開始之前還沒取得過別的區域的呼叫，否則會換錯；已經取得過的由
     * {@link PluginCalls#enter} 與 {@link PluginCalls#enterEvent} 記下當時的區域。
     */
    public static void comeBack() {
        if (!used || !(Thread.currentThread() instanceof final TickThread thread)) {
            return;
        }
        final PluginContext context = thread.lightcone$plugins;
        if (context.lent && context.depth == 0 && context.retained && TickRegionScheduler.getCurrentRegion() != context.home) {
            TickRegionScheduler.lightcone$switchRegion(context.home, null);
        }
    }

    /** 這個工作單位是否已經取得過。 */
    static boolean isLent() {
        return used && Thread.currentThread() instanceof final TickThread thread && thread.lightcone$plugins.lent;
    }

    /** 有沒有外掛取得過別的區域。 */
    static boolean isUsed() {
        return used;
    }

    /** 是否有外掛會在事件途中等待。 */
    static boolean waitsInEvents() {
        return remembered && !LISTENERS.isEmpty();
    }

    /** 這個監聽者可能在事件途中等待：動作要和有排隊的監聽者時一樣，在讀取狀態之前先取得權杖。 */
    static boolean waitsIn(final RegisteredListener listener) {
        if (!waitsInEvents()) {
            return false;
        }
        if (LISTENERS.contains(listener.getPlugin().getName())) {
            return true;
        }
        for (final String owner : OWNERS.get(listener.getListener().getClass())) {
            if (LISTENERS.contains(owner)) {
                return true;
            }
        }
        return false;
    }
}
