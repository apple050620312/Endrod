package lightcone.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.mojang.brigadier.builder.LiteralArgumentBuilder.literal;
import static com.mojang.brigadier.builder.RequiredArgumentBuilder.argument;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 指令表的形狀和原版相同：execute 的每一段都轉回 execute，run 轉回最外層。 */
class CommandTargetsTest {

    private final CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();

    private static ArgumentBuilder<Object, ?> word(final String name) {
        return argument(name, StringArgumentType.word());
    }

    @BeforeEach
    void register() {
        for (final String name : new String[] {"give", "item", "tag", "time", "scoreboard", "team", "function", "say", "plugin"}) {
            this.dispatcher.register(literal(name).then(word("rest").executes(command -> 1)));
        }
        final CommandNode<Object> execute = this.dispatcher.register(literal("execute"));
        this.dispatcher.register(literal("execute")
            .then(literal("run").redirect(this.dispatcher.getRoot()))
            .then(literal("as").then(word("targets").redirect(execute)))
            .then(literal("at").then(word("targets").redirect(execute)))
            .then(literal("positioned").then(literal("as").then(word("targets").redirect(execute))))
            .then(this.condition("if", execute))
            .then(this.condition("unless", execute))
            .then(literal("store").then(literal("result").then(word("target").redirect(execute)))));
    }

    private ArgumentBuilder<Object, ?> condition(final String name, final CommandNode<Object> execute) {
        final var ret = literal(name);
        for (final String kind : new String[] {"entity", "score", "dimension", "loaded", "block", "data"}) {
            ret.then(literal(kind).then(word("what").redirect(execute).executes(command -> 1)));
        }
        return ret;
    }

    private boolean scheduled(final String text) throws CommandSyntaxException {
        final CommandContext<Object> command = this.dispatcher.parse(text, this).getContext().build(text);
        return CommandTargets.isScheduled(CommandTargets.root(command), command);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "give x", "time x", "execute as x run give x", "execute as x at x run give x", "execute run time x", "execute positioned as x run give x",
        "execute as x run say x", "execute as x run execute at x run give x", "tag x", "execute as x run tag x", "scoreboard x", "team x",
        "execute as x run scoreboard x", "execute if entity x run give x", "execute as x if entity x run give x", "execute unless score x run tag x",
        "execute if dimension x if loaded x run give x", "execute as x run execute if entity x run give x", "execute if entity x", "execute as x unless loaded x"})
    void 不必停住其他區域(final String text) throws CommandSyntaxException {
        assertTrue(this.scheduled(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "item x", "function x", "execute as x run function x", "execute if entity x run item x", "execute if block x run give x", "execute if block x",
        "execute if entity x if data x run give x", "execute if data x if entity x run give x", "execute store result x run give x",
        "execute as x run execute if block x run give x"})
    void 要停住所有區域(final String text) throws CommandSyntaxException {
        assertFalse(this.scheduled(text));
    }

    @Test
    void 不是原版的指令沒有名稱() {
        final CommandContext<Object> command = this.dispatcher.parse("plugin x", this).getContext().build("plugin x");
        assertEquals(null, CommandTargets.root(command));
    }
}
