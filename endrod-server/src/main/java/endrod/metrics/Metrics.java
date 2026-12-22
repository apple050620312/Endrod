package endrod.metrics;

import com.google.common.collect.Lists;
import net.minecraft.server.MinecraftServer;

/** 核心呼叫計量功能的入口。 */
public final class Metrics {

    private static final ServerTps SERVER = new ServerTps(System.nanoTime());

    private Metrics() {}

    /** 全域區域的 tick 結尾呼叫。 */
    public static void globalTick(final MinecraftServer server) {
        SERVER.tick(System.nanoTime(), Lists.transform(server.getPlayerList().getPlayers(), player -> player.connection.endrod$tickMeter));
    }

    /** 1、5、15 分鐘的全伺服器 TPS，任何執行緒都可以呼叫。 */
    public static double[] serverTps() {
        return new double[] {SERVER.average(60), SERVER.average(5 * 60), SERVER.average(15 * 60)};
    }
}
