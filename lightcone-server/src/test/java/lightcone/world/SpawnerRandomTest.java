package lightcone.world;

import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.ai.village.VillageSiege;
import net.minecraft.world.entity.npc.CatSpawner;
import net.minecraft.world.entity.npc.wanderingtrader.WanderingTraderSpawner;
import net.minecraft.world.level.levelgen.PatrolSpawner;
import net.minecraft.world.level.levelgen.PhantomSpawner;
import org.junit.jupiter.api.Test;

/** 倒數在全域執行緒、生成在區域執行緒，生怪器自己保管的亂數來源會同時被使用。 */
class SpawnerRandomTest {

    @Test
    void traderRandomCanBeSharedBetweenThreads() throws Exception {
        final WanderingTraderSpawner spawner = new WanderingTraderSpawner(null);
        final Field field = WanderingTraderSpawner.class.getDeclaredField("random");
        field.setAccessible(true);
        final RandomSource random = (RandomSource) field.get(spawner);
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final CountDownLatch start = new CountDownLatch(1);
        final Thread[] threads = new Thread[2];
        for (int i = 0; i < threads.length; ++i) {
            threads[i] = new Thread(() -> {
                try {
                    start.await();
                    for (int n = 0; n < 2_000_000 && failure.get() == null; ++n) {
                        random.nextInt(100);
                    }
                } catch (final Throwable thr) {
                    failure.set(thr);
                }
            });
            threads[i].start();
        }
        start.countDown();
        for (final Thread thread : threads) {
            thread.join();
        }
        assertNull(failure.get());
    }

    @Test
    void otherSpawnersKeepNoRandom() {
        for (final Class<?> type : new Class<?>[]{CatSpawner.class, PatrolSpawner.class, PhantomSpawner.class, VillageSiege.class}) {
            for (final Field field : type.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && RandomSource.class.isAssignableFrom(field.getType())) {
                    throw new AssertionError(type.getSimpleName() + "." + field.getName());
                }
            }
        }
    }
}
