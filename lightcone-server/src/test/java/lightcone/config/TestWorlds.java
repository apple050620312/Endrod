package lightcone.config;

import java.lang.reflect.Field;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

/** 不經過建構子的世界，只有每個世界的設定可以讀。 */
public final class TestWorlds {

    private TestWorlds() {}

    /** @param off 要關閉的項目，其他都是預設值 */
    public static ServerLevel world(final String... off) {
        final List<String> disabled = List.of(off);
        try {
            final Field access = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            access.setAccessible(true);
            final sun.misc.Unsafe unsafe = (sun.misc.Unsafe)access.get(null);
            final ServerLevel world = (ServerLevel)unsafe.allocateInstance(ServerLevel.class);
            unsafe.putObject(world, unsafe.objectFieldOffset(Level.class.getDeclaredField("lightcone$settings")),
                new WorldSettings((key, fallback, comment) -> fallback && !disabled.contains(key)));
            return world;
        } catch (final ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }
}
