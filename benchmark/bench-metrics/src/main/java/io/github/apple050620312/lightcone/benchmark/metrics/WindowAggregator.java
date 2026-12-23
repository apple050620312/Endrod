package io.github.apple050620312.lightcone.benchmark.metrics;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/**
 * 把計數器與快照彙整成一格一格的結果。只由取樣執行緒使用。
 *
 * <p>呼叫順序：{@link #begin()}，每 500 毫秒 {@link #poll()}，每格結束時 {@link #boundary()}，
 * 稍後再 {@link #settle()} 取得結果。相鄰兩格共用邊界上的同一次快照，所以 tick 不會遺失或重複。</p>
 */
final class WindowAggregator {

    /** 待分配樣本的上限，正常情況一格只有數千筆。 */
    private static final int MAX_PENDING_SAMPLES = 4_000_000;
    /** 開始與結束的計數時機不同差 1，格邊界上晚一點才看得到的紀錄再差 1。 */
    private static final long TICK_TOLERANCE = 2L;

    private final RegionSource source;
    private final PlayerRegistry registry;
    private final TickLog tickLog;
    private final LongSupplier nanoTime;

    private final Map<PlayerCounter, PlayerCounter.Reading> baselines = new HashMap<>();
    private final Map<Long, Samples> pending = new HashMap<>();
    private int pendingCount;
    private Window open;
    private Window closing;

    WindowAggregator(final RegionSource source, final PlayerRegistry registry, final TickLog tickLog,
                     final LongSupplier nanoTime) {
        this.source = source;
        this.registry = registry;
        this.tickLog = tickLog;
        this.nanoTime = nanoTime;
    }

    /** 開始第一格。 */
    void begin() {
        this.end();
        this.tickLog.drain((key, endNanos, durationNanos) -> { });
        for (final PlayerCounter counter : this.registry.sessions()) {
            final PlayerCounter.Reading reading = counter.read();
            if (reading.left()) {
                this.registry.remove(counter);
            } else if (reading.ticks() > 0L) {
                this.baselines.put(counter, reading);
            }
        }
        this.open = new Window(true);
        this.snapshot(this.open);
    }

    void poll() {
        this.drain();
        this.snapshot(this.open);
    }

    /** 結束目前這一格並開始下一格。前一格必須已經 {@link #settle()}。 */
    void boundary() {
        if (this.closing != null) {
            throw new IllegalStateException("前一格還沒有彙整");
        }
        final Window ended = this.open;
        ended.endNanos = this.nanoTime.getAsLong();
        this.readPlayers(ended);
        final Window next = new Window(false);
        this.snapshot(ended, next);
        this.closing = ended;
        this.open = next;
    }

    /**
     * 產生剛結束那一格的結果。和 {@link #boundary()} 隔一小段時間再呼叫，
     * 讓邊界前一刻結束的 tick 有時間寫進緩衝。
     */
    WindowResult settle() {
        this.drain();
        final Window window = this.closing;
        this.closing = null;

        final List<RegionRow> regions = new ArrayList<>();
        final Set<Long> written = new HashSet<>();
        long clippedTicks = 0L;
        long clippedNanos = 0L;
        String problem = null;

        for (final Map.Entry<Long, Observation> entry : window.regions.entrySet()) {
            final Observation seen = entry.getValue();
            final boolean isNew = !seen.atStart;
            final Samples samples = this.pending.get(entry.getKey());
            // 不是新的 region 時，晚到的上一格紀錄也算進來；第一格與新 region 則要排除開始之前的 tick
            final long[] taken = samples == null ? new long[0]
                : samples.take(isNew || window.first ? seen.firstNanos : Long.MIN_VALUE, seen.lastNanos);
            this.pendingCount -= taken.length;
            final boolean isGone = seen.lastSnapshot != window.snapshots;
            if (!isNew && !isGone && seen.firstTick >= 0L && seen.lastTick >= 0L) {
                final long expected = seen.lastTick - seen.firstTick;
                if (Math.abs(expected - taken.length) > TICK_TOLERANCE && problem == null) {
                    problem = "region " + RegionKeys.format(entry.getKey()) + " 的伺服器計數增加 " + expected
                        + "，但只收到 " + taken.length + " 個 tick 結束事件";
                }
            }
            regions.add(new RegionRow(entry.getKey(), taken.length, seen.lastNanos - seen.firstNanos, seen.players,
                seen.entities, seen.chunks, taken, isNew, isGone));
            written.add(entry.getKey());
        }

        for (final Iterator<Samples> iterator = this.pending.values().iterator(); iterator.hasNext();) {
            final Samples samples = iterator.next();
            // 邊界前結束、卻沒有被任何一格收走的 tick，屬於快照沒看到的那段時間
            final long[] clipped = samples.take(Long.MIN_VALUE, window.endOf(samples.key));
            this.pendingCount -= clipped.length;
            clippedTicks += clipped.length;
            clippedNanos += Arrays.stream(clipped).sum();
            if (samples.size == 0) {
                iterator.remove();
            }
        }

        final Map<Long, Integer> missing = new TreeMap<>();
        for (final PlayerRow row : window.players.values()) {
            if (row.regionKey() == RegionKeys.NONE) {
                problem = "玩家 " + row.player() + " 的 tick 不屬於任何已知的 region";
            } else if (!written.contains(row.regionKey())) {
                missing.merge(row.regionKey(), 1, Integer::sum);
            }
        }
        missing.forEach((key, players) -> regions.add(new RegionRow(key, 0L, 0L, players, 0, 0, new long[0], false, false)));
        regions.sort(Comparator.comparingLong(RegionRow::regionKey));
        return new WindowResult(window.endNanos, List.copyOf(window.players.values()), regions, clippedTicks,
            clippedNanos, problem);
    }

    void end() {
        this.baselines.clear();
        this.pending.clear();
        this.pendingCount = 0;
        this.open = null;
        this.closing = null;
    }

    private void readPlayers(final Window window) {
        for (final PlayerCounter counter : this.registry.sessions()) {
            final PlayerCounter.Reading now = counter.read();
            PlayerCounter.Reading start = this.baselines.get(counter);
            if (now.left()) {
                this.registry.remove(counter);
                this.baselines.remove(counter);
            }
            if (now.ticks() == 0L) {
                continue;
            }
            if (!now.left()) {
                this.baselines.put(counter, now);
            }
            long startNanos = start == null ? now.firstTickNanos() : start.nanos();
            long startTicks = start == null ? 1L : start.ticks(); // 第一個 tick 是計時起點，不算經過的 tick
            int startChanges = start == null ? 0 : start.regionChanges();
            window.addPlayer(new PlayerRow(counter.name(), now.ticks() - startTicks,
                Math.max(0L, now.nanos() - startNanos), now.regionKey(), now.regionChanges() - startChanges,
                now.x(), now.z()), startNanos);
        }
    }

    private void snapshot(final Window... windows) {
        for (final Window window : windows) {
            ++window.snapshots;
        }
        this.source.snapshot((key, serverTick, players, entities, chunks) -> {
            final long nanos = this.nanoTime.getAsLong();
            for (final Window window : windows) {
                window.observe(key, nanos, serverTick, players, entities, chunks);
            }
        });
    }

    private void drain() {
        this.tickLog.drain((key, endNanos, durationNanos) -> {
            this.pending.computeIfAbsent(key, Samples::new).add(endNanos, durationNanos);
            ++this.pendingCount;
        });
        if (this.pendingCount > MAX_PENDING_SAMPLES) {
            throw new IllegalStateException("待彙整的 tick 超過上限 " + MAX_PENDING_SAMPLES);
        }
    }

    private static final class Window {

        private final boolean first;
        private final Map<Long, Observation> regions = new HashMap<>();
        private final Map<String, PlayerRow> players = new TreeMap<>();
        private final Map<String, Long> playerStarts = new HashMap<>();
        private int snapshots;
        private long endNanos;

        Window(final boolean first) {
            this.first = first;
        }

        void observe(final long key, final long nanos, final long serverTick, final int players, final int entities,
                     final int chunks) {
            Observation seen = this.regions.get(key);
            if (seen == null) {
                seen = new Observation(this.snapshots == 1, nanos, serverTick);
                this.regions.put(key, seen);
            }
            seen.lastSnapshot = this.snapshots;
            seen.lastNanos = nanos;
            seen.lastTick = serverTick;
            seen.players = Math.max(seen.players, players);
            seen.entities = entities;
            seen.chunks = chunks;
        }

        void addPlayer(final PlayerRow row, final long startNanos) {
            final PlayerRow other = this.players.get(row.player());
            if (other == null) {
                this.players.put(row.player(), row);
                this.playerStarts.put(row.player(), startNanos);
            } else if (this.playerStarts.get(row.player()) <= startNanos) {
                this.players.put(row.player(), other.plus(row));
                this.playerStarts.put(row.player(), startNanos);
            } else {
                this.players.put(row.player(), row.plus(other));
            }
        }

        /** 這個 region 在這一格的結束時間；邊界上還在的 region 用它自己的快照時間。 */
        long endOf(final long key) {
            final Observation seen = this.regions.get(key);
            return seen != null && seen.lastSnapshot == this.snapshots ? seen.lastNanos : this.endNanos;
        }
    }

    private static final class Observation {

        private final boolean atStart;
        private final long firstNanos;
        private final long firstTick;
        private int lastSnapshot;
        private long lastNanos;
        private long lastTick;
        private int players;
        private int entities;
        private int chunks;

        Observation(final boolean atStart, final long firstNanos, final long firstTick) {
            this.atStart = atStart;
            this.firstNanos = firstNanos;
            this.firstTick = firstTick;
        }
    }

    /** 一個 region 還沒分配到格子的 tick。 */
    private static final class Samples {

        private final long key;
        private long[] ends = new long[128];
        private long[] durations = new long[128];
        private int size;

        Samples(final long key) {
            this.key = key;
        }

        void add(final long endNanos, final long durationNanos) {
            if (this.size == this.ends.length) {
                this.ends = Arrays.copyOf(this.ends, this.size * 2);
                this.durations = Arrays.copyOf(this.durations, this.size * 2);
            }
            this.ends[this.size] = endNanos;
            this.durations[this.size++] = durationNanos;
        }

        /** 取出結束時間在 {@code (after, until]} 的樣本，其餘保留。 */
        long[] take(final long after, final long until) {
            final long[] taken = new long[this.size];
            int takenCount = 0;
            int kept = 0;
            for (int i = 0; i < this.size; ++i) {
                final long end = this.ends[i];
                if ((after == Long.MIN_VALUE || end - after > 0L) && end - until <= 0L) {
                    taken[takenCount++] = this.durations[i];
                } else {
                    this.ends[kept] = end;
                    this.durations[kept++] = this.durations[i];
                }
            }
            this.size = kept;
            return Arrays.copyOf(taken, takenCount);
        }
    }
}
