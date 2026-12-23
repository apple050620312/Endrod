package io.github.apple050620312.lightcone.benchmark.metrics;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 目前需要取樣的玩家。離線的玩家等取樣執行緒寫完最後一格才移除。 */
public final class PlayerRegistry {

    private final Set<PlayerCounter> sessions = ConcurrentHashMap.newKeySet();

    public void add(final PlayerCounter counter) {
        this.sessions.add(counter);
    }

    Iterable<PlayerCounter> sessions() {
        return this.sessions;
    }

    void remove(final PlayerCounter counter) {
        this.sessions.remove(counter);
    }
}
