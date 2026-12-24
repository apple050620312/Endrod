package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.ApiMirrorRootNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.PaperCommands;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import net.minecraft.commands.synchronization.ArgumentTypeInfos;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 從實際要執行的指令節點找出是哪個外掛的。伺服器用的節點是由外掛註冊的節點複製出來的。 */
@SuppressWarnings({"unchecked", "rawtypes"})
class CommandOwnerTest {

    private static final com.mojang.brigadier.Command<CommandSourceStack> NOTHING = context -> 1;

    private static final class BukkitCommand extends Command implements PluginIdentifiableCommand {

        BukkitCommand(final String name) {
            super(name);
        }

        @Override
        public Plugin getPlugin() {
            return (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[] {Plugin.class},
                (self, method, args) -> method.getName().equals("getName") ? "queued" : null);
        }

        @Override
        public boolean execute(final CommandSender sender, final String label, final String[] args) {
            return true;
        }
    }

    private final CommandDispatcher server = new CommandDispatcher();
    private final CommandSourceStack source = (CommandSourceStack) Proxy.newProxyInstance(
        CommandSourceStack.class.getClassLoader(), new Class<?>[] {CommandSourceStack.class}, (self, method, args) -> null);
    private Object previous;

    @BeforeEach
    void start() throws Exception {
        final Map<Class<?>, Object> recognized = (Map<Class<?>, Object>) field(ArgumentTypeInfos.class, "BY_CLASS").get(null);
        recognized.putIfAbsent(StringArgumentType.class, new net.minecraft.commands.synchronization.brigadier.StringArgumentSerializer());
        final PluginDescriptionFile queued = meta("queued", false);
        assertTrue(PluginTiers.admit(queued));

        PaperCommands.INSTANCE.setValid(); // 同一個 JVM 裡的其他測試建立註冊表之後，會把它標成不可用
        final Field dispatcher = field(PaperCommands.class, "dispatcher");
        this.previous = dispatcher.get(PaperCommands.INSTANCE);
        dispatcher.set(PaperCommands.INSTANCE, new CommandDispatcher<>(new ApiMirrorRootNode() {
            @Override
            public CommandDispatcher getDispatcher() {
                return CommandOwnerTest.this.server;
            }
        }));
        this.server.register((LiteralArgumentBuilder) LiteralArgumentBuilder.literal("vanilla").executes(context -> 1));
        this.server.register((LiteralArgumentBuilder) LiteralArgumentBuilder.literal("execute").then(LiteralArgumentBuilder.literal("run").redirect(this.server.getRoot())));
        this.register(queued, literal("paint").then(LiteralArgumentBuilder.<CommandSourceStack>literal("far").executes(NOTHING)).executes(NOTHING).build(), "brush");
        this.register(meta("aware", true), literal("native").executes(NOTHING).build());
        // 外掛自己轉向另一個指令
        this.register(queued, literal("draw").redirect(PaperCommands.INSTANCE.getDispatcherInternal().getRoot().getChild("paint")).build());
        PaperCommands.INSTANCE.getDispatcherInternal().getRoot().addChild(BukkitCommandNode.of("legacy", new BukkitCommand("legacy")));
    }

    @AfterEach
    void stop() throws Exception {
        field(PaperCommands.class, "dispatcher").set(PaperCommands.INSTANCE, this.previous);
        ((Set<?>) field(PluginTiers.class, "QUEUED").get(null)).clear();
        field(PluginTiers.class, "active").setBoolean(null, false);
    }

    @Test
    void findsPluginOfPaperCommands() throws Exception {
        for (final String input : List.of("paint", "paint far", "queued:paint", "queued:paint far", "brush", "brush far", "queued:brush far")) {
            assertEquals("queued", this.owner(input), input);
        }
    }

    @Test
    void findsPluginOfBukkitCommands() throws Exception {
        assertEquals("queued", this.owner("legacy"));
        assertEquals("queued", this.owner("legacy one two"));
    }

    @Test
    void findsPluginThroughRedirects() throws Exception {
        assertEquals("queued", this.owner("execute run paint far"));
        assertEquals("queued", this.owner("execute run execute run legacy one"));
        assertEquals("queued", this.owner("draw far"));
    }

    /** 整條指令執行之前就要知道，包在 execute 裡的也算。 */
    @Test
    void findsPluginBeforeTheChainRuns() throws Exception {
        assertEquals("queued", this.owner(this.parse("execute run paint far")));
        assertEquals("queued", this.owner(this.parse("draw far")));
        assertNull(this.owner(this.parse("execute run vanilla")));
    }

    @Test
    void ignoresOtherCommands() throws Exception {
        for (final String input : List.of("vanilla", "execute run vanilla", "native", "aware:native", "execute run native")) {
            assertNull(this.owner(input), input);
        }
    }

    private static LiteralArgumentBuilder<CommandSourceStack> literal(final String name) {
        return LiteralArgumentBuilder.literal(name);
    }

    private void register(final PluginDescriptionFile meta, final LiteralCommandNode<CommandSourceStack> node, final String... aliases) {
        PaperCommands.INSTANCE.registerWithFlagsInternal(meta, meta.getName(), null, node, null, List.of(aliases), Set.of());
    }

    private CommandContext<?> parse(final String input) {
        return this.server.parse(input, this.source).getContext().build(input);
    }

    /** 核心執行指令時，只會看到最後一段。 */
    private String owner(final String input) throws Exception {
        return this.owner(this.parse(input).getLastChild());
    }

    private String owner(final CommandContext<?> context) throws Exception {
        final FutureTask<String> task = new FutureTask<>(() -> {
            RegionAccess.beginRegion(null, new Object());
            final PluginCalls.Scope scope = PluginCalls.enterCommand(context);
            final String plugin = scope == null ? null : PluginContext.current().plugin;
            PluginCalls.exit(scope);
            RegionAccess.endRegion();
            return plugin;
        });
        new TickThread(task, "command-test").start();
        return task.get(10L, TimeUnit.SECONDS);
    }

    private static PluginDescriptionFile meta(final String name, final boolean supported) throws Exception {
        return new PluginDescriptionFile(new StringReader("name: " + name + "\nversion: '1'\nmain: detect.Main\nfolia-supported: " + supported + "\n"));
    }

    private static Field field(final Class<?> type, final String name) throws ReflectiveOperationException {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
