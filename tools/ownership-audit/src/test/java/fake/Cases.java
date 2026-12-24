package fake;

import java.util.List;
import java.util.concurrent.CountDownLatch;

/** 每個情況一個方法，名稱由測試以反射呼叫。 */
public final class Cases {

    private static void other(final Runnable work) {
        final Thread thread = new FakeThread(work);
        thread.start();
        join(thread);
    }

    private static void join(final Thread thread) {
        try {
            thread.join();
        } catch (final InterruptedException ex) {
            throw new AssertionError(ex);
        }
    }

    /** 甲執行 {@code first} 後停在 tick 中途，乙執行 {@code second}。 */
    private static void overlap(final String regionA, final Runnable first, final String regionB, final Runnable second) {
        Scheduler.tick(regionA, () -> {
            first.run();
            other(() -> Scheduler.tick(regionB, second));
        });
    }

    public static void ownWrites() {
        final Thing thing = new SubThing(null);
        Scheduler.tick("a", () -> {
            thing.number = 7;
            thing.wide = 1L << 40;
            thing.real = 2.5;
            thing.list.add("x");
            thing.array[2] = 9;
            thing.longs[1] = 1L << 50;
            thing.part.value = 3;
            thing.part.put("k");
        });
        if (thing.number != 7 || thing.wide != 1L << 40 || thing.real != 2.5 || thing.list.size() != 2 || thing.array[2] != 9 || thing.longs[1] != 1L << 50 || thing.part.value != 3) {
            throw new AssertionError("插入檢查後結果不同");
        }
    }

    public static void foreignField() {
        final Thing thing = new Thing("b");
        Scheduler.tick("a", () -> thing.setNumber(2));
    }

    public static void foreignWideField() {
        final Thing thing = new Thing("b");
        Scheduler.tick("a", () -> thing.wide += 5L);
        if (thing.wide != 5L) {
            throw new AssertionError();
        }
    }

    public static void foreignSubclassField() {
        final SubThing thing = new SubThing("b");
        Scheduler.tick("a", () -> thing.extra = "y");
    }

    public static void foreignList() {
        final Thing thing = new Thing("b");
        Scheduler.tick("a", () -> thing.list.add("y"));
    }

    public static void foreignListThroughLocal() {
        final Thing thing = new Thing("b");
        Scheduler.tick("a", () -> addAll(thing, 3));
    }

    private static void addAll(final Thing thing, final int count) {
        final List<String> list = thing.list;
        for (int i = 0; i < count; ++i) {
            list.add(i % 2 == 0 ? "even" : "odd");
        }
    }

    /** 讀出集合但沒有寫入，不可以回報。 */
    public static void foreignListOnlyRead() {
        final Thing thing = new Thing("b");
        Scheduler.tick("a", () -> addAll(thing, 0));
    }

    public static void foreignArray() {
        final Thing thing = new Thing("b");
        Scheduler.tick("a", () -> thing.array[1] = 4);
    }

    public static void foreignLongArray() {
        final Thing thing = new Thing("b");
        Scheduler.tick("a", () -> thing.longs[1] |= 4L);
    }

    public static void foreignPart() {
        final Thing thing = new Thing("b");
        Scheduler.tick("a", () -> thing.part.put("k"));
    }

    public static void foreignHiddenWrite() {
        final Thing thing = new Thing("b");
        Scheduler.tick("a", () -> thing.part.hidden());
    }

    /** 暫時指向別人的從屬物件，主人不變。 */
    public static void borrowedPart() {
        final Thing owner = new Thing("a");
        final Thing holder = new Thing("b");
        Scheduler.tick("b", () -> holder.borrowed = owner.part);
        Scheduler.tick("a", () -> owner.part.put("k"));
    }

    public static void asyncWrite() {
        final Thing thing = new Thing("a");
        final Thread thread = new Thread(() -> thing.number = 3);
        thread.start();
        join(thread);
    }

    public static void notInWorld() {
        final Thing thing = new Thing("b");
        Scheduler.tick("b", () -> thing.live = false);
        Scheduler.tick("a", () -> thing.number = 3);
    }

    /** 兩邊都以為自己擁有，也就是擁有權判斷寫錯。 */
    public static void simultaneous() {
        final Thing thing = new Thing("*");
        overlap("a", () -> thing.number = 1, "b", () -> thing.number = 2);
    }

    public static void sequential() {
        final Thing thing = new Thing("*");
        Scheduler.tick("a", () -> thing.number = 1);
        other(() -> Scheduler.tick("b", () -> thing.number = 2));
    }

    public static void handedOver() {
        final Thing thing = new Thing("*");
        overlap("a", () -> {
            thing.number = 1;
            Scheduler.removed(thing);
        }, "b", () -> thing.number = 2);
    }

    public static void regionBusy() {
        final Thing thing = new Thing("a");
        overlap("a", () -> {}, "b", () -> thing.number = 2);
    }

    public static void phaseWrite() {
        final Thing thing = new Thing("a");
        Scheduler.tick("a", () -> {
            thing.number = 1;
            Scheduler.phaseStart();
            thing.number = 2;
            Scheduler.phaseEnd();
            thing.number = 3;
        });
    }

    public static void phaseWorkerWrite() {
        final Thing thing = new Thing("a");
        Scheduler.tick("a", () -> {
            Scheduler.phaseStart();
            other(() -> {
                Scheduler.phaseStart();
                thing.number = 2;
                Scheduler.phaseEnd();
            });
            Scheduler.phaseEnd();
        });
    }

    public static void mergeUnderLock() {
        final Thing thing = new Thing("b");
        Scheduler.tick("a", () -> {
            Scheduler.lock();
            thing.number = 2;
            Scheduler.unlock();
        });
        other(() -> Scheduler.tick("b", () -> thing.number = 3));
    }

    public static void looseSimultaneous() {
        final Stack stack = new Stack();
        overlap("a", () -> stack.count = 1, "b", () -> stack.count = 2);
    }

    public static void looseHandedOver() {
        final Stack stack = new Stack();
        overlap("a", () -> {
            stack.count = 1;
            Scheduler.published();
        }, "b", () -> stack.count = 2);
    }

    public static void exclusiveClean() {
        exclusive("CLEAN");
    }

    public static void exclusiveBeforeUnit() {
        exclusive("CLAIMING");
    }

    public static void exclusiveHalfway() {
        exclusive("HELD");
    }

    public static void exclusiveNotifying() {
        exclusive("QUEUED");
    }

    /** 甲寫過後停住，乙換到甲的區域寫入並歸還，甲醒來再寫。 */
    private static void exclusive(final String state) {
        final Thing thing = new Thing("a");
        final CountDownLatch returned = new CountDownLatch(1);
        final CountDownLatch finish = new CountDownLatch(1);
        final Thread[] borrower = new Thread[1];
        Scheduler.tick("a", () -> {
            thing.number = 1;
            Scheduler.await(state, () -> {
                borrower[0] = new FakeThread(() -> Scheduler.tick("b", () -> {
                    Scheduler.switched("a");
                    thing.number = 2;
                    Scheduler.switched("b");
                    Scheduler.unitEnd();
                    returned.countDown();
                    await(finish);
                }));
                borrower[0].start();
                await(returned);
            });
            thing.number = 3;
        });
        finish.countDown();
        join(borrower[0]);
    }

    /** 等待時丟出例外，之後不可以仍被當成停住。 */
    public static void exceptionWhileParked() {
        final Thing thing = new Thing("a");
        overlap("a", () -> {
            try {
                Scheduler.await("QUEUED", () -> {
                    throw new IllegalStateException();
                });
            } catch (final IllegalStateException expected) {
                // 測試要的
            }
        }, "b", () -> thing.number = 2);
    }

    private static void await(final CountDownLatch latch) {
        try {
            latch.await();
        } catch (final InterruptedException ex) {
            throw new AssertionError(ex);
        }
    }
}
