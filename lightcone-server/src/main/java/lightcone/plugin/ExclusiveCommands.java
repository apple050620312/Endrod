package lightcone.plugin;

import com.mojang.brigadier.context.CommandContext;
import ca.spottedleaf.moonrise.common.util.TickThread;
import lightcone.command.CommandTargets;
import lightcone.command.Functions;
import lightcone.command.PendingCommands;
import lightcone.config.LightConeConfig;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import org.bukkit.plugin.PluginDescriptionFile;
import org.jspecify.annotations.Nullable;

/**
 * 會碰到整個世界的原版指令：執行期間停住其他區域，結果和單一主執行緒的伺服器相同。
 *
 * <p>與排隊的外掛共用同一個協調器，所以指令和外掛的處理函式不會同時執行，占用時間也列在同一份統計。
 */
public final class ExclusiveCommands {

    /** 統計與診斷顯示的名稱。 */
    static final String OWNER = "Minecraft_Commands";

    private static final PendingCommands PENDING = new PendingCommands();

    private ExclusiveCommands() {}

    /**
     * 啟用協調器。必須在建立指令表與執行任何區域之前呼叫；協調器不能在區域執行後才啟用，所以沒有外掛時也要先啟用。
     * 設定不允許排隊的外掛時不會啟用，這些指令也維持停用。
     */
    public static void activate() {
        PluginTiers.admit(new PluginDescriptionFile(OWNER, "1", ExclusiveCommands.class.getName()));
    }

    public static boolean isEnabled() {
        return PluginTiers.isActive();
    }

    /** 指令方塊與指令方塊礦車會執行指令。 */
    public static boolean runsBlocks() {
        return isEnabled() && LightConeConfig.get().commands.commandBlocks();
    }

    /**
     * 一個指令可以怎麼執行。
     *
     * @param scope 執行後要結束的範圍；目標全在目前區域時是 null
     * @param later 現在不執行：已經安排稍後執行，或來源玩家已經離線
     */
    public record Turn(PluginCalls.Scope scope, boolean later) {}

    private static final Turn DIRECT = new Turn(null, false);
    private static final Turn LATER = new Turn(null, true);

    /**
     * 執行指令之前呼叫。目標全在目前區域時直接執行，否則停住其他區域；現在不能停住時整個延後，這時還沒動到任何狀態。
     *
     * @param typed 前面沒有做到一半的操作，可以等待，見 {@link PluginCalls#markTyped}
     * @param again 重新執行整個指令
     */
    public static Turn turn(final CommandContext<?> command, final CommandSourceStack source, final boolean typed, final Runnable again) {
        final String root = isEnabled() && TickThread.isTickThread() ? CommandTargets.root(command) : null;
        if (root == null) {
            return DIRECT;
        }
        if (isHeld() || !PENDING.mustWait(source.source)) {
            if (typed) {
                // 只在目前區域執行的指令也會通知外掛；等待期間對象可能搬走，所以要在判斷目標之前
                ActionHold.beforeAction(ActionHold.ANY);
            }
            if (!CommandTargets.needsExclusive(root, command, source)) {
                return DIRECT;
            }
            try {
                final PluginCalls.Scope scope = typed ? enter(PluginCalls.beginExclusive(OWNER, attempts())) : enterHeld();
                if (scope != null) {
                    if (Functions.hasLeft(source.getEntity())) { // 等待期間被移到別的區域，並在那裡離線
                        PluginCalls.exit(scope);
                        return LATER;
                    }
                    Commands.lightcone$holdChain();
                    return new Turn(scope, false);
                }
            } catch (final CrossRegionConflictException ex) {
                if (PENDING.isRunning() || RegionAccess.isClosing()) {
                    throw ex;
                }
            }
        }
        // 留在這個操作結束時做完：玩家還不會離線，同一次點擊的前後兩行也不會只做一半。
        // 來源由指令自己檢查，不交給 defer，否則略過時不會算成做完，這個來源之後的指令會一直等下去
        PENDING.add(source.source, run -> Functions.defer(null, run), () -> {
            if (!Functions.hasLeft(source.getEntity())) {
                PluginCalls.markTyped();
                again.run();
            }
        });
        return LATER;
    }

    /**
     * 停住其他區域。只能在沒有做到一半的操作時呼叫：等待期間別的外掛與指令可以改變任何區域，包含目前區域。
     *
     * @return 沒有啟用時是 null；有回傳值就一定已經取得獨占
     * @throws CrossRegionConflictException 現在無法停住其他區域，還沒動到任何狀態
     */
    public static PluginCalls.Scope enter() {
        return isEnabled() && TickThread.isTickThread() ? enter(PluginCalls.begin(OWNER, true)) : null;
    }

    /** 有區域還要忙很久時，別人不必陪著停。指令可以晚一點生效時，呼叫的執行緒自己也不等，和 CanvasMC 相同。 */
    private static StopAttempts attempts() {
        return LightConeConfig.get().commands.waitForTargets() ? new StopAttempts(null) : StopAttempts.brief();
    }

    /** 補做延後的指令。沒有做成時要用同一個再試，讓大家停下來的時間才會越來越長。 */
    public static final class Deferred {

        private @Nullable StopAttempts attempts;

        /**
         * 和 {@link ExclusiveCommands#enter()} 相同，但有區域還要忙很久時，其他區域照常執行。
         *
         * @throws CrossRegionConflictException 現在停不住其他區域，還沒動到任何狀態，要隔一個 tick 再試
         */
        public PluginCalls.Scope enter() {
            if (!isEnabled() || !TickThread.isTickThread()) {
                return null;
            }
            if (this.attempts == null) {
                this.attempts = attempts();
            }
            final PluginCalls.Scope scope = ExclusiveCommands.enter(PluginCalls.beginExclusive(OWNER, this.attempts));
            this.attempts = null;
            return scope;
        }
    }

    /**
     * 和 {@link #enter()} 相同，但有區域一直不停時放棄。替標示支援的外掛停住其他區域時使用：它可能在區域執行緒上等這件事做完。
     *
     * @throws StuckRegionsException 放棄了，還沒動到任何狀態
     */
    public static PluginCalls.Scope enterUnlessStuck() {
        return isEnabled() && TickThread.isTickThread() ? enter(PluginCalls.beginExclusive(OWNER, new StopAttempts(new StopPatience()))) : null;
    }

    /**
     * 操作做到一半時停住其他區域。只有已經持有外掛權杖時才會成功：這時停住別人的過程不會執行任何外掛或指令，
     * 呼叫者先前讀到的狀態不會過期。沒有持有時不等待，呼叫者要改到操作結束後再執行。
     *
     * @return 沒有持有時是 null，還沒動到任何狀態；有回傳值就一定已經取得獨占
     * @throws CrossRegionConflictException 和 {@link #enter()} 相同
     */
    public static PluginCalls.Scope enterHeld() {
        if (!isEnabled() || !TickThread.isTickThread()) {
            return null;
        }
        final PluginContext context = PluginContext.current();
        if (context.areaLocks != 0) {
            return null;
        }
        if (context.depth == 0) {
            try {
                PluginCalls.GATE.touchGlobal();
            } catch (final IllegalStateException ex) {
                return null; // 協調器沒有查詢是否持有的方法，沒有持有時會丟出這個例外
            }
            context.retained = true;
        }
        return enter(PluginCalls.begin(OWNER, false));
    }

    private static PluginCalls.Scope enter(final PluginCalls.Scope scope) {
        try {
            // 不能只看是否持有獨占：因為鎖的循環而提早回來時，獨占是借來的，借出的人還在別的區域做到一半
            RegionAccess.claimShared();
            if (!PluginCalls.GATE.isExclusive()) {
                throw new CrossRegionConflictException(OWNER, "持有區塊系統的鎖時不能停住其他區域");
            }
        } catch (final Throwable ex) {
            PluginCalls.exit(scope);
            throw ex;
        }
        return scope;
    }

    /** 目前是否在獨占的程式碼內，可以同步存取任何區域。 */
    public static boolean isHeld() {
        if (!isEnabled() || !PluginContext.inPluginCode() || !PluginCalls.GATE.isExclusive()) {
            return false;
        }
        if (PluginCalls.GATE.mayAccess(null)) {
            return true;
        }
        // 外掛一開始就取得獨占、還沒存取過別的區域；獨占是借來的時候會丟出例外
        try {
            RegionAccess.claimShared();
            return PluginCalls.GATE.mayAccess(null);
        } catch (final CrossRegionConflictException ex) {
            return false;
        }
    }

    /** 每個指令執行之前，把目前區域換到來源的位置；那裡沒有區域時不換，免得為了計分板這類指令建立區域。 */
    public static void moveTo(final Object source) {
        if (!isHeld() || !(source instanceof final CommandSourceStack stack) || stack.getLevel() == null) {
            return;
        }
        final BlockPos pos = BlockPos.containing(stack.getPosition());
        final var region = stack.getLevel().regioniser.getRegionAtUnsynchronised(pos.getX() >> 4, pos.getZ() >> 4);
        if (region != null && region != TickRegionScheduler.getCurrentRegion()) {
            RegionAccess.claim(stack.getLevel(), pos.getX() >> 4, pos.getZ() >> 4);
        }
    }
}
