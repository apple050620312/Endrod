package lightcone.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;

/**
 * 對每個實體做同一件事，全部做完才一起回報。在別的區域的實體交給它所在的區域，指令不等它做完，由最後做完的那條執行緒回報。
 */
public final class EntityBatch {

    private EntityBatch() {}

    /** 可以丟出和當場執行時相同的錯誤，會顯示給執行指令的人。 */
    @FunctionalInterface
    public interface Report<R> {

        void send(List<Done<Entity, R>> done) throws CommandSyntaxException;
    }

    /** @param target 等待期間換過世界時是新的實體 */
    public record Done<T, R>(T target, R result) {}

    /** 把工作排給對象。 */
    @FunctionalInterface
    interface Scheduler<T> {

        /** @return 對象已經離開世界時是 false，兩個都不會執行 */
        boolean schedule(T target, Consumer<T> run, Consumer<T> retired);
    }

    /** @return 指令的回傳值。這時多半還沒做完，所以不是符合的數量 */
    public static <R> int run(
        final CommandSourceStack source, final Collection<? extends Entity> targets, final Function<Entity, R> work, final Report<R> report
    ) {
        run(List.copyOf(targets), (target, run, retired) -> {
            if (!CommandTasks.sync(target)) {
                return target.getBukkitEntity().taskScheduler.schedule(run, retired, 1L);
            }
            run.accept(target);
            return true;
        }, work, done -> {
            try {
                report.send(done);
            } catch (final CommandSyntaxException ex) {
                source.sendFailure((Component)ex.getRawMessage());
            }
        });
        return Command.SINGLE_SUCCESS;
    }

    /** @param report 收到的順序和 {@code targets} 相同，不包含等待期間離開世界的 */
    static <T, R> void run(final List<T> targets, final Scheduler<T> scheduler, final Function<T, R> work, final Consumer<List<Done<T, R>>> report) {
        final AtomicReferenceArray<Done<T, R>> results = new AtomicReferenceArray<>(targets.size());
        final AtomicInteger left = new AtomicInteger(targets.size() + 1); // 多的一個代表還沒排完
        final Runnable finish = () -> {
            if (left.decrementAndGet() != 0) {
                return;
            }
            final List<Done<T, R>> done = new ArrayList<>(results.length());
            for (int i = 0; i < results.length(); ++i) {
                if (results.get(i) != null) {
                    done.add(results.get(i));
                }
            }
            report.accept(done);
        };
        RuntimeException failed = null;
        for (int i = 0; i < targets.size(); ++i) {
            final int index = i;
            final boolean scheduled;
            try {
                scheduled = scheduler.schedule(targets.get(i), target -> {
                    try {
                        results.set(index, new Done<>(target, work.apply(target)));
                    } finally {
                        finish.run();
                    }
                }, _ -> finish.run());
            } catch (final RuntimeException ex) { // 當場執行的對象出錯。其他對象可能已經排出去了，所以剩下的照做，最後才回報
                if (failed == null) {
                    failed = ex;
                } else {
                    failed.addSuppressed(ex);
                }
                continue;
            }
            if (!scheduled) {
                finish.run();
            }
        }
        finish.run();
        if (failed != null) {
            throw failed;
        }
    }
}
