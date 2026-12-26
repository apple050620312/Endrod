package lightcone.world;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldStateTest {

    private final WorldState state = new WorldState();
    private final List<String> abandoned = new ArrayList<>();

    @Test
    void resultArrivesFirst() {
        final BooleanSupplier open = this.state.unlessUnloaded(() -> this.abandoned.add("a"));
        assertTrue(open.getAsBoolean());
        this.state.close();
        this.state.gone();
        assertEquals(List.of(), this.abandoned);
    }

    @Test
    void unloadedFirst() {
        final BooleanSupplier open = this.state.unlessUnloaded(() -> this.abandoned.add("a"));
        this.state.close();
        assertEquals(List.of(), this.abandoned, "還在世界清單時不可以放棄，重新尋找會再找到同一個世界");
        this.state.gone();
        assertFalse(open.getAsBoolean());
        assertEquals(List.of("a"), this.abandoned);
    }

    @Test
    void registeredAfterUnload() {
        this.state.close();
        this.state.gone();
        final BooleanSupplier open = this.state.unlessUnloaded(() -> this.abandoned.add("a"));
        assertFalse(open.getAsBoolean());
        assertEquals(List.of("a"), this.abandoned);
    }

    /** 同一個工作可以登記兩次，各自放棄；其中一個失敗不影響其他的。 */
    @Test
    void eachRegistrationIsSeparate() {
        final Runnable work = () -> {
            this.abandoned.add("a");
            throw new IllegalStateException("測試");
        };
        this.state.unlessUnloaded(work);
        this.state.unlessUnloaded(work);
        this.state.close();
        this.state.gone();
        assertEquals(List.of("a", "a"), this.abandoned);
    }

    /** 存檔要等到每一份都排入寫入，先登記的也算。 */
    @Test
    void encodingWaitsForEveryRegion() {
        assertTrue(this.state.encoding().isDone());
        final CompletableFuture<Void> raids = new CompletableFuture<>();
        final CompletableFuture<Void> fight = new CompletableFuture<>();
        this.state.encode(raids);
        this.state.encode(fight);
        final CompletableFuture<?> encoding = this.state.encoding();
        fight.complete(null);
        assertFalse(encoding.isDone());
        raids.complete(null);
        assertTrue(encoding.isDone());
        assertTrue(this.state.encoding().isDone());
    }

    @Test
    void onlyOneUnloadAtATime() {
        assertTrue(this.state.startUnloading());
        assertFalse(this.state.startUnloading());
        this.state.endUnloading();
        assertTrue(this.state.startUnloading());
    }

    @Test
    void arrivingPlayersAreCountedOnce() {
        final Runnable arrived = this.state.arriving();
        assertTrue(this.state.hasArriving());
        arrived.run();
        arrived.run();
        assertFalse(this.state.hasArriving());
        this.state.arriving(value -> assertTrue(this.state.hasArriving())).accept("x");
        assertFalse(this.state.hasArriving());
    }
}
