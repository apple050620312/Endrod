package lightcone.schedule;

import com.mojang.logging.LogUtils;
import io.canvasmc.canvas.region.RegionThreadingTickManager.RegionHandle;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import lightcone.plugin.PluginLeftovers;
import net.minecraft.network.protocol.game.ClientboundTickingStatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * 單獨一個區域（或全域 tick）的暫停與衝刺，由 Canvas 的外掛 API 控制。
 *
 * <p>任何執行緒都可以要求，到下一個 tick 開始時才生效，所以同一個 tick 途中不會改變。區域分割時兩邊都沿用，合併時以留下的區域為準；
 * 還沒生效的要求不會因此漏掉。提出要求的外掛停用時解除，見 {@link PluginLeftovers}。
 */
public final class RegionPace implements RegionHandle {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** 沒有外掛用過暫停時，不必每個 tick 檢查玩家。 */
    private static volatile boolean everPaused;

    private enum Action { PAUSE, PLAY, SPRINT, WALK, FORGET }

    /** @param plugin 提出要求的外掛；不是外掛時是 {@code null} */
    private record Request(Action action, int ticks, @Nullable String plugin) {}

    private final ConcurrentLinkedQueue<Request> requests = new ConcurrentLinkedQueue<>();
    /** 哪些外掛要求暫停，只有負責的執行緒存取。任何人要求恢復就全部作廢。 */
    private final Set<String> pausers = new HashSet<>();
    private volatile boolean paused;
    private volatile long sprintTicks;
    private long sprintStart;
    private @Nullable String sprinter;

    @Override
    public void pause() {
        this.pause(PluginLeftovers.remember());
    }

    void pause(final @Nullable String plugin) {
        everPaused = true;
        this.requests.add(new Request(Action.PAUSE, 0, plugin));
    }

    @Override
    public void play() {
        this.requests.add(new Request(Action.PLAY, 0, null));
    }

    @Override
    public void sprint(final int ticks) {
        if (ticks > 0) {
            this.sprint(ticks, PluginLeftovers.remember());
        }
    }

    void sprint(final int ticks, final @Nullable String plugin) {
        this.requests.add(new Request(Action.SPRINT, ticks, plugin));
    }

    @Override
    public void walk() {
        this.requests.add(new Request(Action.WALK, 0, null));
    }

    /** 外掛停用了：解除它要求的暫停與衝刺，其他外掛要求的不變。 */
    public void forget(final String plugin) {
        this.requests.add(new Request(Action.FORGET, 0, plugin));
    }

    private void apply(final Request request) {
        final String plugin = Objects.requireNonNullElse(request.plugin(), "");
        switch (request.action()) {
            case PAUSE -> this.pausers.add(plugin);
            case PLAY -> this.pausers.clear();
            case SPRINT -> {
                this.sprintTicks = request.ticks();
                this.sprintStart = System.nanoTime();
                this.sprinter = plugin;
            }
            case WALK -> this.finishSprint();
            case FORGET -> {
                this.pausers.remove(plugin);
                if (plugin.equals(this.sprinter)) {
                    this.finishSprint();
                }
            }
        }
        this.paused = !this.pausers.isEmpty();
    }

    @Override
    public boolean doesRunGameElements() {
        return !this.paused && !MinecraftServer.getServer().tickRateManager().isFrozen();
    }

    @Override
    public boolean isSprinting() {
        return this.sprintTicks > 0L;
    }

    public boolean isPaused() {
        return this.paused;
    }

    /** tick 開始時呼叫。@return 這個 tick 是不是衝刺的一部分 */
    public boolean beginTick() {
        for (Request request; (request = this.requests.poll()) != null; ) {
            this.apply(request);
        }
        if (this.sprintTicks <= 0L) {
            return false;
        }
        if (this.sprintTicks == 1L) {
            this.finishSprint();
        } else {
            this.sprintTicks--;
        }
        return true;
    }

    private void finishSprint() {
        if (this.sprintTicks > 0L) {
            this.sprintTicks = 0L;
            LOGGER.info("Finished a region tick sprint in {}ms", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - this.sprintStart));
        }
    }

    /** 分割出來的區域各自繼續，之後互不影響。還沒生效的要求兩邊都要做。 */
    public RegionPace copy() {
        final RegionPace copy = new RegionPace();
        copy.requests.addAll(this.requests);
        copy.pausers.addAll(this.pausers);
        copy.paused = this.paused;
        copy.sprintTicks = this.sprintTicks;
        copy.sprintStart = this.sprintStart;
        copy.sprinter = this.sprinter;
        return copy;
    }

    /** 合併時由留下的區域接手另一個區域還沒生效的要求。 */
    public void takeRequests(final RegionPace from) {
        for (Request request; (request = from.requests.poll()) != null; ) {
            this.requests.add(request);
        }
    }

    /** 客戶端也要停住，否則實體會自己往前移動。每個 tick 檢查，玩家走進或離開暫停的區域時才會跟著改變。 */
    public void show(final List<ServerPlayer> players, final ServerTickRateManager server) {
        if (!everPaused) {
            return;
        }
        for (final ServerPlayer player : players) {
            if (player.lightcone$seesPause != this.paused) {
                player.lightcone$seesPause = this.paused;
                player.connection.send(new ClientboundTickingStatePacket(server.tickrate(), this.paused || server.isFrozen()));
            }
        }
    }

    /** 客戶端剛收到整個伺服器的狀態，蓋掉了所在區域的狀態。 */
    public static void resend(final List<ServerPlayer> players) {
        if (everPaused) {
            players.forEach(player -> player.lightcone$seesPause = false);
        }
    }
}
