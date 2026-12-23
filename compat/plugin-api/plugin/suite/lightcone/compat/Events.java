package lightcone.compat;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** 測試用的自訂事件。 */
final class Events {
    private Events() {
    }

    static class Probe extends Event implements Cancellable {
        private static final HandlerList HANDLERS = new HandlerList();
        final String tag;
        final List<String> trace = new ArrayList<>();
        int value;
        private boolean cancelled;

        Probe(String tag) {
            this.tag = tag;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void setCancelled(boolean cancel) {
            cancelled = cancel;
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }

    static final class Other extends Event {
        private static final HandlerList HANDLERS = new HandlerList();
        final List<String> trace;

        Other(List<String> trace) {
            this.trace = trace;
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }

    static final class Async extends Event {
        private static final HandlerList HANDLERS = new HandlerList();
        volatile Thread handledOn;
        volatile boolean primary;

        Async() {
            super(true);
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }
}
