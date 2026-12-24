package lightcone.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 區域每個 tick 都會走訪改變過的屬性，外掛同時在背景修改時不可以丟例外，也不可以漏掉修改。 */
class BackgroundAttributesTest {

    private static Field active;
    private static AttributeSupplier supplier;
    private static List<Holder<Attribute>> all;
    private boolean before;

    @BeforeAll
    static void bootstrap() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        active = PluginTiers.class.getDeclaredField("active");
        active.setAccessible(true);
        all = BuiltInRegistries.ATTRIBUTE.listElements().<Holder<Attribute>>map(holder -> holder).toList();
        final AttributeSupplier.Builder builder = AttributeSupplier.builder();
        all.forEach(builder::add);
        supplier = builder.build();
    }

    @BeforeEach
    void start() throws Exception {
        this.before = active.getBoolean(null);
        active.setBoolean(null, true);
    }

    @AfterEach
    void stop() throws Exception {
        active.setBoolean(null, this.before);
    }

    private static <T> T onRegionThread(final Callable<T> call) throws Exception {
        final FutureTask<T> task = new FutureTask<>(call);
        new TickThread(task, "region").start();
        return task.get();
    }

    private static AttributeModifier modifier(final int i, final double amount) {
        return new AttributeModifier(Identifier.fromNamespaceAndPath("test", "m" + i), amount, AttributeModifier.Operation.ADD_VALUE);
    }

    @Test
    void regionTicksWhileOtherThreadsWrite() throws Exception {
        for (int round = 0; round < 40; ++round) {
            final AttributeMap map = new AttributeMap(supplier);
            final AtomicBoolean done = new AtomicBoolean();
            final AtomicReference<Throwable> failure = new AtomicReference<>();
            final Thread region = new TickThread(() -> {
                try {
                    for (int i = 0; !done.get(); ++i) {
                        for (final Set<AttributeInstance> changed : List.of(map.getAttributesToUpdate(), map.getAttributesToSync())) {
                            for (final AttributeInstance instance : changed) {
                                instance.getValue();
                                instance.getModifiers();
                            }
                            changed.clear();
                        }
                        map.getSyncableAttributes();
                        map.pack();
                        final AttributeInstance own = map.getInstance(all.get(i % all.size()));
                        own.addOrUpdateTransientModifier(modifier(99, i));
                        own.removeModifier(modifier(99, 0).id());
                    }
                } catch (final Throwable thr) {
                    failure.set(thr);
                }
            }, "region");
            final Thread[] plugins = new Thread[4];
            for (int t = 0; t < plugins.length; ++t) {
                final int id = t;
                plugins[t] = new Thread(() -> {
                    try {
                        for (int i = 0; i < 4000; ++i) {
                            final AttributeInstance instance = map.getInstance(all.get((i + id * 7) % all.size()));
                            instance.setBaseValue(i % 5);
                            instance.addOrReplacePermanentModifier(modifier(id, i));
                            if ((i & 1) == 0) {
                                instance.removeModifier(modifier(id, 0).id());
                            }
                        }
                    } catch (final Throwable thr) {
                        failure.set(thr);
                    }
                }, "plugin-" + t);
            }
            region.start();
            for (final Thread plugin : plugins) {
                plugin.start();
            }
            for (final Thread plugin : plugins) {
                plugin.join();
            }
            done.set(true);
            region.join();
            assertNull(failure.get(), () -> "例外 " + failure.get());
            onRegionThread(() -> {
                for (final Holder<Attribute> attribute : all) {
                    final AttributeInstance instance = map.getInstance(attribute);
                    double expected = instance.getBaseValue();
                    for (final AttributeModifier each : instance.getModifiers()) {
                        expected += each.amount();
                    }
                    assertEquals(attribute.value().sanitizeValue(expected), instance.getValue(), 1.0E-6, attribute::getRegisteredName);
                }
                return null;
            });
        }
    }

    /** 背景新增的屬性，區域一定要拿到同一個物件，否則之後的修改不會生效。 */
    @Test
    void bothSidesShareTheSameInstance() throws Exception {
        for (int round = 0; round < 300; ++round) {
            final AttributeMap map = new AttributeMap(supplier);
            final FutureTask<List<AttributeInstance>> mine = new FutureTask<>(() -> all.stream().map(map::getInstance).toList());
            new Thread(mine, "plugin").start();
            final List<AttributeInstance> regions = onRegionThread(() -> all.stream().map(map::getInstance).toList());
            for (int i = 0; i < all.size(); ++i) {
                assertSame(regions.get(i), mine.get().get(i));
            }
        }
    }

    @Test
    void changeMadeInBackgroundIsSentByTheRegion() throws Exception {
        final AttributeMap map = new AttributeMap(supplier);
        onRegionThread(() -> {
            map.getInstance(Attributes.MAX_HEALTH);
            map.getAttributesToSync().clear();
            map.getAttributesToUpdate().clear();
            return null;
        });
        map.getInstance(Attributes.MAX_HEALTH).setBaseValue(33.0);
        assertTrue(onRegionThread(() -> map.getAttributesToSync().contains(map.getInstance(Attributes.MAX_HEALTH))));
        assertTrue(onRegionThread(() -> map.getAttributesToUpdate().size() == 1 && map.getValue(Attributes.MAX_HEALTH) == 33.0));
    }

    /** 區域用舊的最大血量判斷過一次之後就不會再處理，所以還沒算好新的值時不可以讓它讀到舊的。 */
    @Test
    void readingWhileAnotherThreadCalculatesNeverReturnsTheOldValue() throws Exception {
        final CountDownLatch calculating = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicBoolean pause = new AtomicBoolean();
        final AttributeInstance instance = new AttributeInstance(Holder.direct(new Attribute("test", 40.0) {
            @Override
            public double sanitizeValue(final double value) {
                if (pause.get() && Thread.currentThread().getName().equals("plugin")) {
                    calculating.countDown();
                    try {
                        resume.await();
                    } catch (final InterruptedException ex) {
                        throw new IllegalStateException(ex);
                    }
                }
                return value;
            }
        }), changed -> {});
        assertEquals(40.0, instance.getValue());
        instance.setBaseValue(20.0);
        pause.set(true);
        final Thread plugin = new Thread(instance::getValue, "plugin");
        plugin.start();
        calculating.await();
        final FutureTask<Double> read = new FutureTask<>(instance::getValue);
        final Thread region = new TickThread(read, "region");
        region.start();
        while (region.isAlive() && region.getState() != Thread.State.BLOCKED) {
            Thread.onSpinWait();
        }
        resume.countDown();
        assertEquals(20.0, read.get());
        plugin.join();
    }

    /** 同種實體共用預設值，各個區域可能同時第一次讀取。讀到還沒算好的 0 時，生物會因為最大血量是 0 而直接死亡。 */
    @Test
    void firstReadOfSharedDefaultsIsNeverZero() throws Exception {
        final int threads = Math.clamp(Runtime.getRuntime().availableProcessors(), 2, 8);
        final int rounds = 100_000;
        final AttributeSupplier[] shared = new AttributeSupplier[rounds];
        for (int i = 0; i < rounds; ++i) {
            shared[i] = AttributeSupplier.builder().add(Attributes.MAX_HEALTH).build();
        }
        final AtomicInteger[] arrived = new AtomicInteger[rounds];
        Arrays.setAll(arrived, i -> new AtomicInteger());
        final AtomicInteger wrong = new AtomicInteger();
        final Thread[] regions = new Thread[threads];
        for (int t = 0; t < threads; ++t) {
            regions[t] = new TickThread(() -> {
                for (int i = 0; i < rounds; ++i) {
                    arrived[i].incrementAndGet();
                    for (int spin = 0; arrived[i].get() < threads; ++spin) {
                        if (spin > 1000) {
                            Thread.yield(); // 執行緒比空閒的核心多時，讓還沒到的先執行
                        }
                    }
                    if (shared[i].getValue(Attributes.MAX_HEALTH) != 20.0) {
                        wrong.incrementAndGet();
                    }
                }
            }, "region-" + t);
        }
        for (final Thread region : regions) {
            region.start();
        }
        for (final Thread region : regions) {
            region.join();
        }
        assertEquals(0, wrong.get());
    }

    /** 重生與跨世界會複製屬性。背景正在加修飾時，複製到的要嘛完整包含它，要嘛完全沒有。 */
    @Test
    void copyNeverContainsHalfOfAChange() throws Exception {
        final AttributeInstance source = new AttributeInstance(Attributes.MAX_HEALTH, changed -> {});
        final AttributeInstance copy = new AttributeInstance(Attributes.MAX_HEALTH, changed -> {});
        source.addPermanentModifier(modifier(0, 1.0));
        final Thread region = new TickThread(() -> copy.replaceFrom(source), "region");
        synchronized (source) {
            region.start();
            while (region.getState() != Thread.State.BLOCKED) {
                Thread.onSpinWait();
            }
            source.addPermanentModifier(modifier(1, 4.0));
        }
        region.join();
        double listed = copy.getBaseValue();
        for (final AttributeModifier each : copy.getModifiers()) {
            listed += each.amount();
        }
        assertEquals(listed, copy.getValue());
        assertEquals(copy.getModifiers(), copy.getPermanentModifiers());
    }

    @Test
    void copyingInBothDirectionsDoesNotDeadlock() {
        final AttributeInstance one = new AttributeInstance(Attributes.MAX_HEALTH, changed -> {});
        final AttributeInstance two = new AttributeInstance(Attributes.MAX_HEALTH, changed -> {});
        one.addPermanentModifier(modifier(0, 1.0));
        two.addPermanentModifier(modifier(1, 2.0));
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            final Thread other = new TickThread(() -> {
                for (int i = 0; i < 50_000; ++i) {
                    two.replaceFrom(one);
                }
            }, "region");
            other.setDaemon(true);
            other.start();
            for (int i = 0; i < 50_000; ++i) {
                one.replaceFrom(two);
            }
            other.join();
        });
    }

    /** 複製之後兩邊各自獨立。 */
    @Test
    void copyDoesNotShareModifiersWithTheSource() {
        final AttributeInstance source = new AttributeInstance(Attributes.MAX_HEALTH, changed -> {});
        source.setBaseValue(10.0);
        source.addPermanentModifier(modifier(0, 1.0));
        source.addTransientModifier(modifier(1, 2.0));
        final AttributeInstance copy = new AttributeInstance(Attributes.MAX_HEALTH, changed -> {});
        copy.addPermanentModifier(modifier(2, 100.0));
        copy.replaceFrom(source);
        assertEquals(13.0, copy.getValue());
        assertEquals(Set.of(modifier(0, 1.0)), copy.getPermanentModifiers());
        source.removeModifier(modifier(0, 0.0).id());
        copy.removeModifier(modifier(1, 0.0).id());
        assertEquals(12.0, source.getValue());
        assertEquals(11.0, copy.getValue());
    }
}
