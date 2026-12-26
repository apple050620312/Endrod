package lightcone.plugin;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.logging.LogUtils;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.RegionizedWorldData;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import lightcone.config.LightConeConfig;
import lightcone.world.WorldUnloadedException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.command.defaults.HelpCommand;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.plugin.messaging.PluginMessageListenerRegistration;
import org.slf4j.Logger;

/**
 * 核心呼叫外掛的入口。排隊等級的外掛在 {@code enter} 與 {@code exit} 之間執行，其他情況 {@code enter} 回傳
 * {@code null}，{@code exit(null)} 不做任何事。
 *
 * <p>非同步事件與非同步工作不經過這裡：它們在 Paper 上本來就和主執行緒同時執行，排隊反而會讓等待它們的外掛卡住。
 */
public final class PluginCalls {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long WARNING_INTERVAL_NANOS = 10_000_000_000L;
    private static final String HELP = "（說明）";

    private static final DiagnosticLog DIAGNOSTICS = new DiagnosticLog(LOGGER);
    static final PluginGate<Object> GATE = new PluginGate<>(
        LightConeConfig.get().plugins.adaptiveQueue() ? GateConfig.DEFAULT : GateConfig.DEFAULT.withFixedPatience(), text -> DIAGNOSTICS.add("外掛排隊等待過久：" + text));

    private static final Map<String, Long> LAST_WARNING = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_OVERTAKEN = new ConcurrentHashMap<>();
    private static final Set<String> REPORTED_AREA_LOCKS = ConcurrentHashMap.newKeySet();

    /** 一次外掛呼叫，必須由同一條執行緒依相反順序結束。 */
    public static final class Scope {
        /** null 表示不需要排隊，只負責把目前區域換回來。 */
        private final String plugin;
        private final boolean exclusive;
        private final long start = System.nanoTime();
        private final ThreadedRegion<TickRegionData, TickRegionSectionData> region = TickRegionScheduler.getCurrentRegion();
        private final RegionizedWorldData worldData = TickRegionScheduler.getCurrentRegionizedWorldData();

        private final boolean suspended;
        private final String outer;

        /** @param suspended 這段期間是否當成不在排隊的外掛裡 */
        private Scope(final String plugin, final boolean exclusive, final boolean suspended) {
            this.plugin = plugin;
            this.exclusive = exclusive;
            final PluginContext context = PluginContext.current();
            this.suspended = context.suspended;
            this.outer = context.plugin;
            context.suspended = suspended;
        }
    }

    private PluginCalls() {}

    // ───── 進出 ─────

    public static Scope enter(final Plugin plugin) {
        return PluginTiers.isQueued(plugin) && TickThread.isTickThread() ? begin(plugin.getName(), false) : held();
    }

    public static Scope enter(final PluginMeta plugin) {
        return PluginTiers.isQueued(plugin) && TickThread.isTickThread() ? begin(plugin.getName(), false) : held();
    }

    /**
     * 執行不必排隊的外掛程式碼之前呼叫。這條執行緒已經可以存取別的區域時，外掛換過去之後不會自己換回來，所以要記下目前的區域；
     * 包括外層是排隊的外掛，以及它結束後仍持有獨占的期間。還沒有任何權利時不必記，由 {@link NativeAccess#comeBack} 換回來。
     */
    public static Scope held() {
        return Thread.currentThread() instanceof final TickThread thread && thread.lightcone$plugins.mayRoam()
            ? new Scope(null, false, thread.lightcone$plugins.suspended) : null;
    }

    /** 執行外掛之前先停住其他區域。只能用在工作單位剛開始、還沒動到任何狀態，也沒有持有鎖的時候。 */
    public static Scope enterExclusive(final Plugin plugin) {
        return PluginTiers.isQueued(plugin) && TickThread.isTickThread() ? begin(plugin.getName(), true) : held();
    }

    /** {@code BukkitScheduler} 的同步工作。排得進來的一律照排隊的外掛執行，不看外掛的等級。 */
    public static Scope enterTask(final Plugin plugin, final boolean exclusive) {
        return PluginTiers.isActive() && TickThread.isTickThread() ? begin(plugin.getName(), exclusive) : null;
    }

    /** 外掛交給核心、稍後才在區域執行緒上執行的程式碼。必須在外掛呼叫 API 的當下包裝，之後就查不出是誰的。 */
    public static <T> Consumer<T> callback(final Consumer<T> callback) {
        final PluginMeta caller = PluginTiers.hasQueued() ? PluginTiers.caller() : null;
        final PluginMeta owner = PluginTiers.isQueued(caller) ? caller : null;
        if (owner == null && !LightConeConfig.get().plugins.borrowRegions()) {
            return callback;
        }
        return value -> {
            final Scope queued = enter(owner);
            try {
                callback.accept(value);
            } finally {
                leave(queued);
            }
        };
    }

    /**
     * 核心直接呼叫的物件可能是外掛產生的子類別。已經在外掛程式碼內時不必再排隊。
     *
     * @return 不是 {@code null} 時可能等待過，要重新確認對象還在
     */
    public static Scope enterObject(final Object target) {
        if (!PluginTiers.hasQueued() && !NativeAccess.isRemembered() || !PluginTiers.isForeign(target)) {
            return null;
        }
        if (PluginContext.inPluginCode()) {
            return held();
        }
        final PluginMeta owner = PluginTiers.ownerOf(target.getClass());
        return NativeAccess.beforeObject(owner) ? new Scope(null, false, PluginContext.current().suspended) : enter(owner);
    }

    /** 核心直接呼叫選單，以及選單裡每一格的容器；外掛可以換成自己的子類別。 */
    public static Scope enterMenu(final AbstractContainerMenu menu) {
        return PluginContext.inPluginCode() ? held() : enter(menu.lightcone$pluginOwner());
    }

    /** 和 {@link #leave} 相同，用在 {@link #enterObject} 之後：核心自己的物件不會存取別的區域，不必換回來。 */
    public static void leaveObject(final Scope scope, final Object target) {
        if (scope != null) {
            exit(scope);
        } else if (PluginTiers.isForeign(target)) {
            NativeAccess.comeBack();
        }
    }

    /** 清單裡有任何物件的類別來自排隊的外掛就排隊，例如地圖繪製器與區塊裝飾器。 */
    public static Scope enterOwners(final Collection<?> callbacks) {
        if (!PluginTiers.isActive() || callbacks.isEmpty() || !TickThread.isTickThread()) {
            return null;
        }
        for (final Object callback : callbacks) {
            final PluginMeta owner = PluginTiers.ownerOf(callback.getClass());
            if (PluginTiers.isQueued(owner)) {
                return begin(owner.getName(), false);
            }
        }
        return held();
    }

    /** 清單裡是否有排隊的外掛的物件。 */
    public static boolean hasQueuedOwner(final Collection<?> callbacks) {
        for (final Object callback : callbacks) {
            if (PluginTiers.isQueued(PluginTiers.ownerOf(callback.getClass()))) {
                return true;
            }
        }
        return false;
    }

    public static Scope enterMessage(final Messenger messenger, final String channel) {
        if (!PluginTiers.isActive() || !TickThread.isTickThread()) {
            return null;
        }
        for (final PluginMessageListenerRegistration registration : messenger.getIncomingChannelRegistrations(channel)) {
            if (PluginTiers.isQueued(registration.getPlugin())) {
                return begin(registration.getPlugin().getName(), false);
            }
        }
        return held();
    }

    static Scope begin(final String plugin, final boolean exclusive) {
        return begin(plugin, exclusive, null, null);
    }

    /**
     * 停住其他區域，但有區域還要忙很久時先放掉大家，過一會再試。
     *
     * @throws StuckRegionsException 放棄了，只有 {@link StopPatience} 會決定放棄
     * @throws CrossRegionConflictException 正在關閉伺服器
     */
    static Scope beginExclusive(final String plugin, final StopAttempts attempts) {
        return begin(plugin, true, null, attempts);
    }

    /**
     * @param cause 只在診斷時顯示類別名稱
     * @param attempts 不是 {@code null} 時不會讓大家一直陪著等
     */
    private static Scope begin(final String plugin, final boolean exclusive, final Object cause, final StopAttempts attempts) {
        final PluginContext context = PluginContext.current();
        if (context.areaLocks != 0) {
            reportAreaLock(plugin);
        }
        final boolean held = context.depth != 0 || GATE.hasToken();
        if (attempts != null && !attempts.reserve(GATE, plugin, held || context.areaLocks != 0)) {
            waited(context, true);
            throw attempts.failure(plugin);
        }
        if (exclusive) {
            GATE.enterExclusive(plugin);
            waited(context, true);
        } else {
            waited(context, GATE.enter(plugin, cause));
        }
        if (!held) {
            PluginTick.acquired(context);
            if (WorldUnloadedException.isHomeClosed()) {
                // 等待期間世界被卸載了，剩下的操作不可以做完
                if (exclusive) {
                    GATE.exitExclusive();
                } else {
                    GATE.exit();
                }
                WorldUnloadedException.check();
            }
        }
        if (++context.depth == 1) {
            ++context.task;
            MainThread.entered(context);
        }
        final Scope scope = new Scope(plugin, exclusive, false);
        context.plugin = plugin;
        return scope;
    }

    /**
     * 取得權杖之後呼叫。等待期間目前的對象可能被移到別的區域，這時協調器已經取得獨占；記下來，核心剩下的步驟才能用
     * {@link RegionAccess#claim} 存取它，並在工作單位結束時歸還。
     */
    static boolean waited(final PluginContext context, final boolean waited) {
        if (waited) {
            ++context.waits;
        }
        if (context.inUnit && !context.retained && GATE.isExclusive()) {
            context.retained = true;
        }
        return waited;
    }

    /** 外掛自己先前讀到的數值沒有辦法替它更新，只能指出是哪個外掛拿著鎖觸發事件或呼叫 API。 */
    static void reportOvertaken(final String plugin) {
        if (plugin == null) {
            return; // 核心先取得權杖，這條執行緒還沒有執行過外掛
        }
        final long now = System.nanoTime();
        final Long last = LAST_OVERTAKEN.get(plugin);
        if (last == null || now - last > WARNING_INTERVAL_NANOS) {
            LAST_OVERTAKEN.put(plugin, now);
            DIAGNOSTICS.add("外掛 " + plugin + " 等待自己的鎖時，別的區域先前進過；它先前讀到的其他區域狀態可能已經過期");
        }
    }

    /** 這時等待可能無法自動解開，只能事後靠記錄找出是哪個事件。 */
    static void reportAreaLock(final String plugin) {
        final StringBuilder text = new StringBuilder("持有區塊系統的鎖時呼叫了外掛 ").append(plugin).append('：');
        StackWalker.getInstance().forEach(frame -> {
            if (text.length() < 1500 && !frame.getClassName().startsWith("lightcone.plugin.")) {
                text.append("\n  ").append(frame.getClassName()).append('.').append(frame.getMethodName()).append(':').append(frame.getLineNumber());
            }
        });
        final String message = text.toString();
        if (REPORTED_AREA_LOCKS.size() < 50 && REPORTED_AREA_LOCKS.add(message)) {
            DIAGNOSTICS.add(message);
        }
    }

    /**
     * 結束一次可能是外掛的呼叫。和 {@link #exit} 的差別是 {@code scope} 為 {@code null} 時：標示支援的外掛可能在途中換到
     * 別的區域，要換回來，核心剩下的步驟才不會拿到別的區域的資料。開始時已經取得過別的區域的話，{@code enter} 一定要
     * 回傳 {@link #held}。
     */
    public static void leave(final Scope scope) {
        if (scope == null) {
            NativeAccess.comeBack();
        } else {
            exit(scope);
        }
    }

    public static void exit(final Scope scope) {
        if (scope == null) {
            return;
        }
        if (scope.region != TickRegionScheduler.getCurrentRegion()) {
            TickRegionScheduler.lightcone$switchRegion(scope.region, scope.worldData);
        }
        final PluginContext context = PluginContext.current();
        context.suspended = scope.suspended;
        if (scope.plugin == null) {
            // 標示支援的外掛等鎖時，外層或核心保留的權利可能暫時讓給別人。沒有等它歸還就繼續，做到一半的搬移會改到別人正在用的區域
            if ((context.depth != 0 || context.retained) && context.areaLocks == 0) {
                GATE.checkOwned();
            }
            return;
        }
        final long elapsed = System.nanoTime() - scope.start;
        if (--context.depth != 0) {
            context.plugin = scope.outer;
        } else {
            MainThread.exited(context);
            if (!context.inUnit) {
                RegionAccess.release(context);
            }
        }
        if (scope.exclusive) {
            GATE.exitExclusive();
        } else {
            GATE.exit();
        }
        final int limit = LightConeConfig.get().plugins.slowWarningMillis();
        if (limit > 0 && elapsed > limit * 1_000_000L) {
            warnSlow(scope.plugin, elapsed);
        }
    }

    private static void warnSlow(final String plugin, final long elapsed) {
        final long now = System.nanoTime();
        final Long last = LAST_WARNING.get(plugin);
        if (last == null || now - last > WARNING_INTERVAL_NANOS) {
            LAST_WARNING.put(plugin, now);
            DIAGNOSTICS.add("外掛 " + plugin + " 單次執行 " + elapsed / 1_000_000L + " ms，期間其他排隊的外掛都在等它");
        }
    }

    /** 目前是否在排隊的外掛裡，或在它的非同步執行緒上。 */
    public static boolean usesGlobalTick() {
        return PluginTiers.isActive() && (PluginContext.inPluginCode() || TickRegionScheduler.getCurrentRegion() == null);
    }

    // ───── 事件 ─────

    /** 只要有一個監聽者需要排隊，就在第一個監聽者之前取得，整個事件不會被其他外掛插隊。 */
    public static Scope enterEvent(final Event event, final RegisteredListener[] listeners) {
        if (!PluginTiers.isActive() || event.isAsynchronous() || !TickThread.isTickThread()) {
            return null;
        }
        for (final RegisteredListener listener : listeners) {
            if (PluginTiers.isQueued(listener)) {
                return begin(listener.getPlugin().getName(), false, event, null);
            }
        }
        // 監聽者都不排隊，但外層是排隊的外掛，或這個工作單位還持有獨占
        final PluginContext context = PluginContext.current();
        // 沒有監聽者時也要回傳，呼叫的一方才不會以為還沒取得過別的區域
        return (listeners.length != 0 || context.lent) && (PluginContext.inPluginCode() || context.retained) ? new Scope(null, false, context.suspended) : null;
    }

    /**
     * 每個監聽者結束後都要換回事件觸發時的區域，下一個監聽者才存取得到事件的對象。排隊的外掛各自計入統計，權杖已經在
     * 手上，不會等待；標示支援區域執行緒的監聽者看到的行為要和沒有排隊的外掛時相同。
     */
    public static Scope enterListener(final Scope event, final RegisteredListener listener) {
        if (event == null) {
            return null;
        }
        if (!PluginTiers.isQueued(listener)) {
            return new Scope(null, false, true);
        }
        final String plugin = listener.getPlugin().getName();
        return plugin.equals(event.plugin) ? new Scope(null, false, false) : begin(plugin, false);
    }

    // ───── 指令 ─────

    public static Scope enterCommand(final Command command) {
        final String plugin = queuedOwner(command);
        return plugin != null && TickThread.isTickThread() ? begin(plugin, false) : held();
    }

    public static Scope enterCommand(final CommandContext<?> context) {
        final String plugin = PluginTiers.hasQueued() ? queuedOwner(context) : null;
        return plugin != null && TickThread.isTickThread() ? begin(plugin, false) : held();
    }

    /** 指令樹上的一個節點。使用條件與參數解析在執行指令之前就會呼叫，補全與傳送指令清單時也會。 */
    public static Scope enterNode(final CommandNode<?> node) {
        final String plugin = PluginTiers.hasQueued() && TickThread.isTickThread() ? queuedCode(node) : null;
        return plugin != null ? begin(plugin, false) : held();
    }

    /** 只有最上層的節點登記了外掛，下層以及加在別人指令底下的節點要看程式碼是誰載入的。 */
    static String queuedCode(final CommandNode<?> registered) {
        final String owner = queuedOwner(registered);
        if (owner != null) {
            return owner;
        }
        final CommandNode<?> node = registered.wrappedCached == null ? registered : registered.wrappedCached;
        if (node.getRequirement().getClass().getClassLoader() == null) {
            return combinedOwner(registered);
        }
        PluginMeta meta = PluginTiers.ownerOf(node.getRequirement().getClass());
        if (meta == null && node instanceof ArgumentCommandNode<?, ?> argument) {
            meta = PluginTiers.ownerOf(argument.getType().getClass());
        }
        return PluginTiers.isQueued(meta) ? meta.getName() : null;
    }

    /** 條件是用 {@code Predicate.or} 等方法組合出來的，屬於 JDK 的類別：改看負責執行的類別，再往上層找。 */
    private static String combinedOwner(final CommandNode<?> combined) {
        for (CommandNode<?> node = combined.lightcone$source == null ? combined : combined.lightcone$source; node != null; node = node.lightcone$parent) {
            final String owner = queuedOwner(node);
            if (owner != null) {
                return owner;
            }
            final CommandNode<?> declared = node.wrappedCached == null ? node : node.wrappedCached;
            final PluginMeta meta = declared.getCommand() == null ? null : PluginTiers.ownerOf(declared.getCommand().getClass());
            if (meta != null) {
                return PluginTiers.isQueued(meta) ? meta.getName() : null;
            }
        }
        return null;
    }

    /**
     * 緊接著要執行的指令前面沒有做到一半的操作，可以等待：玩家、主控台與遠端主控台直接輸入的，以及 {@link ExclusiveCommands}
     * 延到操作結束後才執行的。從 API 執行的指令不可以標記，呼叫的外掛可能拿著鎖。
     */
    public static void markTyped() {
        if (PluginTiers.isActive() && TickThread.isTickThread()) {
            PluginContext.current().typed = true;
        }
    }

    public static boolean takeTyped() {
        if (!PluginTiers.isActive() || !TickThread.isTickThread()) {
            return false;
        }
        final PluginContext context = PluginContext.current();
        final boolean typed = context.typed;
        context.typed = false;
        return typed;
    }

    /** 主控台的指令：解析完、執行之前呼叫。主控台不屬於任何區域，直接輸入的先停住其他區域；玩家的指令碰到別的區域時才停。 */
    public static Scope enterTypedCommand(final CommandSourceStack sender, final CommandContext<?> context, final boolean typed) {
        if (!TickThread.isTickThread()) {
            return null;
        }
        final String plugin = PluginTiers.hasQueued() && sender.source instanceof MinecraftServer ? queuedOwner(context) : null;
        if (plugin != null) {
            return begin(plugin, typed);
        }
        if (typed && NativeAccess.isRemembered()) { // 從 API 執行的指令可能做到一半，不可以等待
            final String borrower = owner(context, name -> NativeAccess.borrows(name) && !PluginTiers.isQueuedName(name));
            if (borrower != null) {
                NativeAccess.hold(borrower);
            }
        }
        return null;
    }

    /**
     * 指令和它後面每一段（例如 {@code execute … run} 之後）裡第一個排隊的外掛。
     *
     * <p>轉向其他指令時，那一段的節點從目標的下一層開始，要看目標本身；外掛轉向自己的子節點時，那裡沒有登記外掛，
     * 改看負責執行的類別是誰載入的。
     */
    private static String queuedOwner(final CommandContext<?> first) {
        return owner(first, PluginCalls::isQueuedOwner);
    }

    static String owner(final CommandContext<?> first, final Predicate<String> wanted) {
        for (CommandContext<?> context = first; context != null; context = context.getChild()) {
            String owner = context.getNodes().isEmpty() ? null : owner(context.getNodes().getFirst().getNode(), wanted);
            if (owner == null) {
                owner = owner(context.getRootNode(), wanted);
            }
            if (owner == null && context.getCommand() != null) {
                final PluginMeta meta = PluginTiers.ownerOf(context.getCommand().getClass());
                owner = meta != null && wanted.test(meta.getName()) ? meta.getName() : null;
            }
            if (owner != null) {
                return owner;
            }
        }
        return null;
    }

    private static String queuedOwner(final CommandNode<?> registered) {
        return owner(registered, PluginCalls::isQueuedOwner);
    }

    private static String owner(final CommandNode<?> registered, final Predicate<String> wanted) {
        // 伺服器執行的是複本，外掛的資料只留在註冊時的節點
        final CommandNode<?> node = registered.wrappedCached == null ? registered : registered.wrappedCached;
        if (node instanceof BukkitCommandNode bukkit) {
            return owner(bukkit.getBukkitCommand(), wanted);
        }
        final PluginMeta meta = node.apiCommandMeta == null ? null : node.apiCommandMeta.pluginMeta();
        return meta != null && wanted.test(meta.getName()) ? meta.getName() : null;
    }

    private static String queuedOwner(final Command command) {
        return PluginTiers.hasQueued() ? owner(command, PluginCalls::isQueuedOwner) : null;
    }

    /** 說明的每個主題都可以是外掛的類別，也會詢問外掛的指令能不能使用，所以有排隊的外掛時一律排隊。 */
    private static boolean isQueuedOwner(final String owner) {
        return owner.equals(HELP) || PluginTiers.isQueuedName(owner);
    }

    private static String owner(final Command command, final Predicate<String> wanted) {
        if (command instanceof HelpCommand) {
            return wanted.test(HELP) ? HELP : null;
        }
        if (command instanceof PluginIdentifiableCommand identifiable) {
            final Plugin plugin = identifiable.getPlugin();
            return plugin != null && wanted.test(plugin.getName()) ? plugin.getName() : null;
        }
        // 直接註冊到指令表的類別沒有標明外掛，從載入它的外掛判斷
        final PluginMeta meta = PluginTiers.ownerOf(command.getClass());
        return meta != null && wanted.test(meta.getName()) ? meta.getName() : null;
    }

    // ───── 觀測 ─────

    public static Map<String, GateStats.Snapshot> stats() {
        return GATE.stats();
    }

    public static String dump() {
        return GATE.dump();
    }
}
