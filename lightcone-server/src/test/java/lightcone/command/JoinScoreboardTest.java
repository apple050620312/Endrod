package lightcone.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.server.dedicated.DedicatedPlayerList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.scoreboard.CraftScoreboardManager;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/** 登入時送出整份計分板之後、加入玩家清單之前，別的區域更新的分數不會送給這位玩家。 */
class JoinScoreboardTest {

    private static final List<String> STEPS = new ArrayList<>();

    private static final class Players extends DedicatedPlayerList {
        private Players() {
            super(null, null, null);
        }

        @Override
        public void updateEntireScoreboard(final ServerScoreboard scoreboard, final ServerPlayer player) {
            STEPS.add("送出整份" + (Thread.holdsLock(scoreboard) ? "：上鎖" : ""));
        }
    }

    private static void set(final Unsafe unsafe, final Class<?> owner, final Object target, final String name, final Object value) throws NoSuchFieldException {
        unsafe.putObject(target, unsafe.objectFieldOffset(owner.getDeclaredField(name)), value);
    }

    @Test
    void 送出整份計分板到加入清單之間一直持有鎖() throws ReflectiveOperationException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        final Unsafe unsafe = (Unsafe)field.get(null);
        final ServerScoreboard scoreboard = (ServerScoreboard)unsafe.allocateInstance(ServerScoreboard.class);
        final CraftServer server = (CraftServer)unsafe.allocateInstance(CraftServer.class);
        final Object manager = unsafe.allocateInstance(CraftScoreboardManager.class);
        set(unsafe, CraftServer.class, server, "scoreboardManager", manager);
        final Players players = (Players)unsafe.allocateInstance(Players.class);
        set(unsafe, PlayerList.class, players, "cserver", server);
        set(unsafe, PlayerList.class, players, "players", new CopyOnWriteArrayList<ServerPlayer>() {
            @Override
            public boolean add(final ServerPlayer player) {
                STEPS.add("加入清單" + (Thread.holdsLock(scoreboard) && Thread.holdsLock(manager) ? "：上鎖" : ""));
                return super.add(player);
            }
        });
        players.lightcone$join((ServerPlayer)unsafe.allocateInstance(ServerPlayer.class), scoreboard);
        assertEquals(List.of("送出整份：上鎖", "加入清單：上鎖"), STEPS);
    }
}
