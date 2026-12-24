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
import lightcone.plugin.PluginContext;
import lightcone.plugin.PluginTiers;
import net.minecraft.server.level.ServerLevel;

/**
 * 在別的執行緒非同步要區塊時得到的結果，接在後面的動作在擁有那個區塊的執行緒執行。
 *
 * <p>{@link CompletableFuture} 已經完成時才接上的動作，會直接在接上的那條執行緒執行。區塊本來就載入時，結果可能在外掛接上動作之前就完成，
 * 動作裡讀取方塊便會失敗。
 *
 * <p>只管沒有指定執行緒、只接在一個結果後面的動作。用 {@code …Async} 接的動作、同時等兩個結果的動作（例如 {@code thenCombine}），以及接在那之後的，都照原本的規則。
 */
public final class ChunkFuture<T> extends CompletableFuture<T> {

    /** 目前的執行緒可以存取區塊時當場執行，否則排進擁有它的區域。 */
    private final Executor owner;

    ChunkFuture(final Executor owner) {
        this.owner = owner;
    }

    public static <T> CompletableFuture<T> create(final ServerLevel world, final int chunkX, final int chunkZ) {
        if (!LightConeConfig.get().plugins.ownedChunkCallbacks() || mayRun(world, chunkX, chunkZ) || PluginTiers.isQueuedCaller()) {
            return new CompletableFuture<>();
        }
        return new ChunkFuture<>(action -> {
            if (mayRun(world, chunkX, chunkZ)) {
                action.run();
            } else {
                RegionizedServer.getInstance().taskQueue.queueChunkTask(world, chunkX, chunkZ, action);
            }
        });
    }

    /**
     * 目前的執行緒能不能當場執行動作。
     *
     * <p>標示支援的外掛在 {@code BukkitScheduler} 的同步工作或停用時，也照排隊的外掛執行：可以存取所有區域，而其他區域都停著。
     * 這時把動作排進去，外掛接著等結果的話兩邊就永遠互等。
     */
    private static boolean mayRun(final ServerLevel world, final int chunkX, final int chunkZ) {
        return PluginContext.inPluginCode() || TickThread.isTickThreadFor(world, chunkX, chunkZ);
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

    @Override
    public CompletableFuture<T> exceptionally(final Function<Throwable, ? extends T> action) {
        return this.followedBy(super.exceptionallyAsync(action, this.owner));
    }

    /** 之後的動作跟著 {@code action} 回傳的結果走，那可能在別的區域完成（例如傳送）。 */
    @Override
    public <U> CompletableFuture<U> thenCompose(final Function<? super T, ? extends CompletionStage<U>> action) {
        return super.thenComposeAsync(action, this.owner);
    }
}
