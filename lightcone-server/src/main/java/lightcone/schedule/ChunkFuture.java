package lightcone.schedule;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import lightcone.config.LightConeConfig;
import lightcone.plugin.PluginTiers;
import net.minecraft.server.level.ServerLevel;

/**
 * 在別的執行緒非同步要區塊時得到的結果，接在後面的動作一律在擁有那個區塊的執行緒執行。
 *
 * <p>{@link CompletableFuture} 已經完成時才接上的動作，會直接在接上的那條執行緒執行。區塊本來就載入時，結果可能在外掛接上動作之前就完成，
 * 動作裡讀取方塊便會失敗。
 *
 * <p>只管沒有指定執行緒的動作。用 {@code …Async} 接的動作，以及接在那之後的，都照原本的規則。
 */
public final class ChunkFuture<T> extends CompletableFuture<T> {

    /** 已經在擁有區塊的執行緒時當場執行，否則排進那個區域。 */
    private final Executor owner;

    ChunkFuture(final Executor owner) {
        this.owner = owner;
    }

    public static <T> CompletableFuture<T> create(final ServerLevel world, final int chunkX, final int chunkZ) {
        if (!LightConeConfig.get().plugins.ownedChunkCallbacks() || TickThread.isTickThreadFor(world, chunkX, chunkZ) || PluginTiers.isQueuedCaller()) {
            return new CompletableFuture<>();
        }
        return new ChunkFuture<>(action -> {
            if (TickThread.isTickThreadFor(world, chunkX, chunkZ)) {
                action.run();
            } else {
                RegionizedServer.getInstance().taskQueue.queueChunkTask(world, chunkX, chunkZ, action);
            }
        });
    }

    private static <T> void copy(final CompletableFuture<T> to, final T value, final Throwable failure) {
        if (failure == null) {
            to.complete(value);
        } else {
            to.completeExceptionally(failure);
        }
    }

    private void copyTo(final CompletableFuture<T> to) {
        super.whenComplete((value, failure) -> copy(to, value, failure));
    }

    /** 動作的結果，再接下去的動作也在同一個地方執行。 */
    private <U> CompletableFuture<U> followedBy(final CompletableFuture<U> action) {
        final ChunkFuture<U> ret = new ChunkFuture<>(this.owner);
        action.whenComplete((value, failure) -> copy(ret, value, failure));
        ret.copyTo(action); // 外掛先取消時，還沒開始的動作就不執行
        return ret;
    }

    @Override
    public <U> CompletableFuture<U> thenApply(final Function<? super T, ? extends U> action) {
        return this.followedBy(super.thenApplyAsync(action, this.owner));
    }

    @Override
    public CompletableFuture<Void> thenAccept(final Consumer<? super T> action) {
        return this.followedBy(super.thenAcceptAsync(action, this.owner));
    }

    @Override
    public CompletableFuture<Void> thenRun(final Runnable action) {
        return this.followedBy(super.thenRunAsync(action, this.owner));
    }

    @Override
    public CompletableFuture<T> whenComplete(final BiConsumer<? super T, ? super Throwable> action) {
        return this.followedBy(super.whenCompleteAsync(action, this.owner));
    }

    @Override
    public <U> CompletableFuture<U> handle(final BiFunction<? super T, Throwable, ? extends U> action) {
        return this.followedBy(super.handleAsync(action, this.owner));
    }

    /** 之後的動作跟著 {@code action} 回傳的結果走，那可能在別的區域完成（例如傳送）。 */
    @Override
    public <U> CompletableFuture<U> thenCompose(final Function<? super T, ? extends CompletionStage<U>> action) {
        return super.thenComposeAsync(action, this.owner);
    }
}
