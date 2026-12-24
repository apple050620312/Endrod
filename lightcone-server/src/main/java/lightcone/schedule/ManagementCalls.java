package lightcone.schedule;

import io.papermc.paper.threadedregions.RegionizedServer;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import lightcone.config.LightConeConfig;
import net.minecraft.server.jsonrpc.methods.InvalidRequestJsonRpcException;

/** 伺服器管理協定的操作。原版在主執行緒執行，這裡改在全域執行緒；要改玩家的部分再由各操作送到玩家的區域。 */
public final class ManagementCalls {

    public static final boolean ENABLED = LightConeConfig.get().managementServer.runRequests();

    private ManagementCalls() {}

    /** 等到執行完才回傳。結果與例外都放在回傳值裡，和原版相同。 */
    public static <V> CompletableFuture<V> submit(final Supplier<V> work) {
        final CompletableFuture<V> result = new CompletableFuture<>();
        final Runnable run = () -> {
            try {
                result.complete(work.get());
            } catch (final Throwable failure) {
                result.completeExceptionally(failure);
            }
        };
        if (RegionizedServer.isGlobalTickThread()) {
            run.run(); // 操作裡面再送出的操作
        } else if (!SyncCalls.call(run)) {
            result.completeExceptionally(new InvalidRequestJsonRpcException("Server is stopping"));
        }
        return result;
    }
}
