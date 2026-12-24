package lightcone.plugin;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** 外掛常見的寫法。測試載入這個類別時會照外掛的方式改寫。 */
public class MainThreadSamples implements Function<String, Object> {

    /** 和 FastAsyncWorldEdit 相同：啟用時記住，之後比對。 */
    private Thread remembered;
    private final ThreadLocal<String> created = new ThreadLocal<>();
    private final ThreadLocal<List<String>> supplied = ThreadLocal.withInitial(ArrayList::new);
    private final ThreadLocal<int[]> subclass = new ThreadLocal<>() {
        @Override
        protected int[] initialValue() {
            return new int[1];
        }

        @Override
        public int[] get() {
            final int[] value = super.get();
            ++value[0];
            return value;
        }
    };
    private final ThreadLocal<String> inherited = new InheritableThreadLocal<>();
    private final Supplier<ThreadLocal<String>> constructor = ThreadLocal::new;
    private final ThreadLocal<String> referenced = this.constructor.get();
    private final Supplier<Thread> current = Thread::currentThread;
    private final Consumer<Thread> interrupt = Thread::interrupt;

    @Override
    public Object apply(final String step) {
        return switch (step) {
            case "remember" -> this.remembered = Thread.currentThread();
            case "same" -> this.remembered == Thread.currentThread();
            case "current" -> Thread.currentThread();
            case "reference" -> this.current.get();
            case "name" -> Thread.currentThread().getName();
            case "id" -> Thread.currentThread().getId();
            case "caller" -> caller();
            case "alive" -> this.remembered.isAlive();
            case "state" -> this.remembered.getState();
            case "trace" -> this.remembered.getStackTrace();
            case "interrupted" -> {
                Thread.currentThread().interrupt();
                final boolean before = Thread.currentThread().isInterrupted();
                yield before && Thread.interrupted() && !Thread.currentThread().isInterrupted();
            }
            case "interrupt-reference" -> {
                this.interrupt.accept(Thread.currentThread());
                try {
                    Thread.sleep(10_000L);
                    yield "睡完了";
                } catch (final InterruptedException e) {
                    yield "中斷";
                }
            }
            case "interrupt-main" -> {
                this.remembered.interrupt();
                yield null;
            }
            case "sleep" -> {
                try {
                    Thread.sleep(20_000L);
                    yield "睡完了";
                } catch (final InterruptedException e) {
                    yield "中斷";
                }
            }
            case "holds" -> {
                synchronized (this) {
                    yield Thread.holdsLock(this);
                }
            }
            case "park" -> {
                final long start = System.nanoTime();
                LockSupport.parkNanos(this, 20_000_000_000L);
                yield (System.nanoTime() - start) / 1_000_000L;
            }
            case "unpark" -> {
                LockSupport.unpark(this.remembered);
                yield null;
            }
            case "loader" -> Thread.currentThread().getContextClassLoader();
            case "locals" -> List.of(String.valueOf(this.created.get()), String.valueOf(this.referenced.get()), this.supplied.get().toString(),
                this.subclass.get()[0], String.valueOf(this.inherited.get()));
            case "store" -> {
                this.created.set("建立");
                this.referenced.set("參照");
                this.supplied.get().add("清單");
                this.inherited.set("繼承");
                yield null;
            }
            case "remove" -> {
                this.created.remove();
                this.referenced.remove();
                this.supplied.remove();
                this.subclass.remove();
                this.inherited.remove();
                yield null;
            }
            case "child" -> {
                final String[] seen = new String[2];
                final Thread child = new Thread(() -> {
                    seen[0] = String.valueOf(this.inherited.get());
                    seen[1] = String.valueOf(this.created.get());
                });
                child.start();
                try {
                    child.join();
                } catch (final InterruptedException e) {
                    throw new AssertionError(e);
                }
                yield List.of(seen[0], seen[1]);
            }
            default -> throw new AssertionError(step);
        };
    }

    private static String caller() {
        return called();
    }

    private static String called() {
        final StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        return trace[0].getMethodName() + " " + trace[1].getMethodName() + " " + trace[2].getMethodName();
    }

    /** 換掉類別載入器再找服務，用完換回來。 */
    public static <T> int services(final Class<T> type, final ClassLoader loader) {
        final Thread thread = Thread.currentThread();
        final ClassLoader before = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try {
            int found = 0;
            for (final T service : ServiceLoader.load(type)) {
                ++found;
            }
            return found;
        } finally {
            thread.setContextClassLoader(before);
        }
    }

    public static void keepLoader(final ClassLoader loader) {
        Thread.currentThread().setContextClassLoader(loader);
    }

    /** 外掛自己載入函式庫。 */
    public static class Libraries extends URLClassLoader {
        public Libraries(final URL[] urls) {
            super(urls, ClassLoader.getPlatformClassLoader());
        }

        public static URLClassLoader direct(final URL[] urls) {
            return new URLClassLoader(urls, ClassLoader.getPlatformClassLoader());
        }

        public static URLClassLoader factory(final URL[] urls) {
            return URLClassLoader.newInstance(urls, ClassLoader.getPlatformClassLoader());
        }
    }

    /** 放進函式庫的類別，只用到 JDK。 */
    public static class Library implements Supplier<Thread> {
        @Override
        public Thread get() {
            return Thread.currentThread();
        }
    }
}
