package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import lightcone.command.Functions;
import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import ca.spottedleaf.moonrise.common.util.TickThread;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandResultCallback;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.execution.CommandQueueEntry;
import net.minecraft.commands.execution.ExecutionContext;
import net.minecraft.commands.execution.Frame;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import sun.misc.Unsafe;

/**
 * 指令執行途中觸發的函式與巢狀的指令只排進外層的佇列，輪到時才執行。用真正的協調器與指令佇列執行，
 * 只有區域是空殼。
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class NestedCommandTest {

    private static ThreadLocal<ExecutionContext<CommandSourceStack>> current;
    private static Unsafe unsafe;
    private static boolean before;

    private final List<String> done = new ArrayList<>();
    private final CommandSourceStack source = new CommandSourceStack(
        CommandSource.NULL, Vec3.ZERO, Vec2.ZERO, null, PermissionSet.ALL_PERMISSIONS, Component.literal("來源"), null);

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void bootstrap() throws ReflectiveOperationException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        current = (ThreadLocal<ExecutionContext<CommandSourceStack>>)field(Commands.class, "CURRENT_EXECUTION_CONTEXT").get(null);
        unsafe = (Unsafe)field(Unsafe.class, "theUnsafe").get(null);
        before = field(PluginTiers.class, "active").getBoolean(null);
        field(PluginTiers.class, "active").setBoolean(null, true);
    }

    @AfterAll
    static void restore() throws ReflectiveOperationException {
        field(PluginTiers.class, "active").setBoolean(null, before);
    }

    private static Field field(final Class<?> type, final String name) throws ReflectiveOperationException {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** 在一個區域的工作單位內執行。 */
    @SuppressWarnings("unchecked")
    private void inRegion(final Callable<?> run) throws Exception {
        final var region = (ThreadedRegion<TickRegionData, TickRegionSectionData>)unsafe.allocateInstance(ThreadedRegion.class);
        final FutureTask<Void> task = new FutureTask<>(() -> {
            final PluginContext context = PluginContext.current();
            context.region = region;
            RegionAccess.beginRegion(region, region);
            try {
                run.call();
                assertEquals(0, context.depth, "範圍沒有結束");
                Functions.runDeferred();
                assertFalse(ExclusiveCommands.isHeld());
                RegionAccess.safepoint();
            } finally {
                RegionAccess.endRegion();
            }
            return null;
        });
        new TickThread(task, "區域").start();
        task.get();
    }

    /** 和操作之前先取得權杖相同，保留到工作單位結束。 */
    private static void holdToken() {
        PluginCalls.waited(PluginContext.current(), PluginCalls.GATE.keepToken("操作"));
    }

    private void record(final String name) {
        this.done.add(name + (ExclusiveCommands.isHeld() ? "：獨占" : ""));
    }

    /** 和 {@code executeCommandInContext} 相同：外層有指令時只排進佇列。 */
    private void execute(final Runnable... entries) {
        final ExecutionContext<CommandSourceStack> outer = current.get();
        if (outer != null) {
            queue(outer, entries);
            return;
        }
        try (ExecutionContext<CommandSourceStack> context = new ExecutionContext<>(1000, 1000, InactiveProfiler.INSTANCE)) {
            current.set(context);
            queue(context, entries);
            context.runCommandQueue();
        } finally {
            current.remove();
        }
    }

    private static void queue(final ExecutionContext<CommandSourceStack> context, final Runnable... entries) {
        for (final Runnable entry : entries) {
            context.queueNext(new CommandQueueEntry<>(new Frame(0, CommandResultCallback.EMPTY, () -> {}), (ignored, frame) -> entry.run()));
        }
    }

    private void trigger(final String name) {
        Functions.run(null, () -> this.execute(() -> this.record(name)));
    }

    private void command(final String name) {
        final CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal("scoreboard").executes(context -> 1));
        final CommandContext<CommandSourceStack> command = dispatcher.parse("scoreboard", this.source).getContext().build("scoreboard");
        final boolean typed = PluginCalls.takeTyped();
        final ExclusiveCommands.Turn turn = ExclusiveCommands.turn(command, this.source, typed, () -> this.command(name));
        if (turn.later()) {
            return;
        }
        try {
            this.execute(() -> this.record(name));
        } finally {
            PluginCalls.exit(turn.scope());
        }
    }

    @Test
    void 指令途中觸發的函式輪到執行時仍在獨占下而且順序不變() throws Exception {
        this.inRegion(() -> {
            holdToken();
            // execute as 兩個對象：第一個對象的函式要在第二個對象之前執行
            this.execute(() -> {
                this.record("甲");
                this.trigger("甲的函式");
            }, () -> {
                this.record("乙");
                this.trigger("乙的函式");
            });
            return null;
        });
        assertEquals(List.of("甲", "甲的函式：獨占", "乙：獨占", "乙的函式：獨占"), this.done);
    }

    @Test
    void 指令途中的巢狀指令輪到執行時仍在獨占下() throws Exception {
        this.inRegion(() -> {
            holdToken();
            this.execute(() -> this.command("巢狀"));
            return null;
        });
        assertEquals(List.of("巢狀：獨占"), this.done);
    }

    @Test
    void 指令觸發的事件裡外掛執行的指令輪到時仍在獨占下() throws Exception {
        this.inRegion(() -> {
            this.execute(() -> {
                final PluginCalls.Scope event = PluginCalls.begin("外掛", false);
                try {
                    this.command("外掛的指令");
                    this.trigger("函式");
                } finally {
                    PluginCalls.exit(event);
                }
            });
            return null;
        });
        assertEquals(List.of("外掛的指令：獨占", "函式：獨占"), this.done);
    }

    @Test
    void 沒有權杖時留到整個指令結束後() throws Exception {
        this.inRegion(() -> {
            this.execute(() -> this.trigger("函式"), () -> this.record("下一項"));
            return null;
        });
        assertEquals(List.of("下一項", "函式：獨占"), this.done);
    }

    @Test
    void 同一個操作觸發的函式依觸發順序執行() throws Exception {
        this.inRegion(() -> {
            this.trigger("第一個");
            holdToken(); // 操作後面的步驟才取得權杖
            this.trigger("第二個");
            return null;
        });
        assertEquals(List.of("第一個：獨占", "第二個：獨占"), this.done);
    }

    @Test
    void 沒有權杖的指令在同一個操作結束時依序做完() throws Exception {
        this.inRegion(() -> {
            this.command("第一行");
            this.command("第二行");
            assertTrue(this.done.isEmpty());
            return null;
        });
        assertEquals(List.of("第一行：獨占", "第二行：獨占"), this.done);
    }

    @Test
    void 延後的指令出錯之後同一個來源仍然可以執行指令() throws Exception {
        this.inRegion(() -> {
            final CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
            dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal("team").executes(context -> 1));
            assertTrue(ExclusiveCommands.turn(dispatcher.parse("team", this.source).getContext().build("team"), this.source, false, () -> {
                throw new IllegalStateException("測試用的錯誤");
            }).later());
            Functions.runDeferred();
            holdToken();
            this.command("之後");
            assertEquals(List.of("之後：獨占"), this.done);
            return null;
        });
    }
}
