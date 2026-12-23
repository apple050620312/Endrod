package lightcone.command;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lightcone.metrics.Metrics;
import lightcone.metrics.TickMeter;
import lightcone.plugin.GateStats;
import lightcone.plugin.PluginCalls;
import lightcone.world.LoadFailures;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;

/** {@code /lightcone}：LightCone 自己的狀態。區域的明細看 {@code /tps}。 */
public final class LightConeCommand extends Command {

    private static final int WINDOW_SECONDS = 5;
    private static final int LISTED_PLAYERS = 5;
    private static final double HEALTHY_TPS = 19.0;

    private record PlayerTps(String name, double tps, long stalledMillis) {}

    public LightConeCommand() {
        super("lightcone");
        this.setUsage("/<command> [plugins]");
        this.setDescription("顯示 LightCone 的狀態。");
        this.setPermission("lightcone.command.status");
    }

    @Override
    public boolean execute(final CommandSender sender, final String label, final String[] args) {
        if (!this.testPermission(sender)) {
            return true;
        }
        final TextComponent.Builder text = Component.text();
        if (args.length == 1 && args[0].equalsIgnoreCase("plugins")) {
            plugins(text);
            sender.sendMessage(text.build());
            return true;
        }
        final double[] server = Metrics.serverTps();
        line(text, "全伺服器 TPS（1、5、15 分鐘）", format(server[0]) + "、" + format(server[1]) + "、" + format(server[2]), color(server[0]));

        final List<PlayerTps> players = players();
        if (!players.isEmpty()) {
            final double average = players.stream().mapToDouble(PlayerTps::tps).average().orElse(0.0);
            final long slow = players.stream().filter(player -> player.tps < HEALTHY_TPS).count();
            line(text, "玩家 TPS（" + WINDOW_SECONDS + " 秒）", "平均 " + format(average) + "，最低 " + format(players.getFirst().tps)
                + "，低於 " + format(HEALTHY_TPS) + " 的有 " + slow + "／" + players.size() + " 人", color(players.getFirst().tps));
            for (final PlayerTps player : players.subList(0, (int)Math.min(slow, LISTED_PLAYERS))) {
                line(text, "  " + player.name, format(player.tps) + "，上一個 tick 在 " + player.stalledMillis + " ms 前", color(player.tps));
            }
        }
        final LoadFailures.Status failures = LoadFailures.status();
        line(text, "讀取失敗的區塊", failures.chunks() + " 個" + (failures.chunks() == 0 ? "" : "：" + failures.where())
            + "，已擋下 " + failures.blocked() + " 次寫入", failures.chunks() == 0 ? NamedTextColor.GREEN : NamedTextColor.RED);
        sender.sendMessage(text.build());
        return true;
    }

    @Override
    public List<String> tabComplete(final CommandSender sender, final String alias, final String[] args) {
        return args.length == 1 && "plugins".startsWith(args[0].toLowerCase(Locale.ROOT)) ? List.of("plugins") : List.of();
    }

    /** 每個排隊的外掛占用多久、讓別人等多久，用來判斷該更換或放行哪一個。 */
    private static void plugins(final TextComponent.Builder text) {
        final Map<String, GateStats.Snapshot> stats = PluginCalls.stats();
        if (stats.isEmpty()) {
            text.append(Component.text("沒有排隊執行的外掛"));
            return;
        }
        stats.forEach((plugin, stat) -> line(text, plugin,
            "呼叫 " + stat.calls() + " 次，執行 " + millis(stat.runNanos()) + "，讓別人等待 " + millis(stat.blockedNanos())
                + "；中途獨占 " + stat.borrows() + " 次共等 " + millis(stat.borrowWaitNanos())
                + "，預先獨占 " + stat.reserves() + " 次共等 " + millis(stat.reserveWaitNanos())
                + "；先取得權杖 " + stat.holds() + "，跟著對象獨占 " + stat.followBorrows() + "，讓別人前進 " + stat.advances() + "，因鎖讓行 " + (stat.lockHandoffs() + stat.lockPasses()) + "，衝突 " + stat.conflicts(),
            stat.conflicts() == 0 ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
    }

    private static String millis(final long nanos) {
        return String.format(Locale.ROOT, "%.1f ms", nanos / 1e6);
    }

    private static List<PlayerTps> players() {
        final long now = System.nanoTime();
        final List<PlayerTps> ret = new ArrayList<>();
        for (final ServerPlayer player : MinecraftServer.getServer().getPlayerList().getPlayers()) {
            final TickMeter meter = player.connection.lightcone$tickMeter;
            final double tps = meter.ticksPerSecond(now, WINDOW_SECONDS);
            if (tps >= 0.0) {
                ret.add(new PlayerTps(player.getScoreboardName(), tps, meter.nanosSinceLastTick(now) / 1_000_000L));
            }
        }
        ret.sort(Comparator.comparingDouble(PlayerTps::tps));
        return ret;
    }

    private static void line(final TextComponent.Builder text, final String name, final String value, final NamedTextColor color) {
        if (!text.children().isEmpty()) {
            text.append(Component.newline());
        }
        text.append(Component.text(name + "：", NamedTextColor.GRAY)).append(Component.text(value, color));
    }

    private static String format(final double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static NamedTextColor color(final double tps) {
        return tps >= HEALTHY_TPS ? NamedTextColor.GREEN : tps >= 15.0 ? NamedTextColor.YELLOW : NamedTextColor.RED;
    }
}
