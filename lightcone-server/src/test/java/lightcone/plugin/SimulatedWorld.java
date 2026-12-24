package lightcone.plugin;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import lightcone.plugin.SimulatedThreads.SimLock;
import lightcone.plugin.SimulatedThreads.SimThread;

/**
 * 一維的小世界：多條執行緒 tick 會合併與分割的區域，外掛在事件裡搬物品、傳送玩家、改自己的帳本。
 * 核心或外掛的任何一步被不該出現的執行緒插進來，物品總數、擁有權或帳本就會對不上。
 */
final class SimulatedWorld {

    enum RegionState { WAITING, READY, TICKING, DEAD }

    static final class Region {
        final int id;
        volatile RegionState state = RegionState.WAITING;
        volatile SimThread owner;
        final TreeSet<Integer> sections = new TreeSet<>();
        final TreeSet<Integer> unused = new TreeSet<>();
        final LinkedHashSet<Region> mergeInto = new LinkedHashSet<>();
        final LinkedHashSet<Region> mergeFrom = new LinkedHashSet<>();
        final LinkedHashSet<Player> players = new LinkedHashSet<>();

        Region(int id) {
            this.id = id;
        }

        @Override
        public String toString() {
            return "區域#" + id + "(" + state + ")";
        }
    }

    static final class Stack {
        int count;

        Stack(int count) {
            this.count = count;
        }
    }

    static final class Player {
        final int id;
        volatile Region region;
        volatile int section;
        int items;
        /** 離線時存檔的數量；離線後記憶體裡的 items 就不算數了。 */
        int saved;

        Player(int id) {
            this.id = id;
        }
    }

    /** 掉落物。所在的 section 沒有載入時留在原地。 */
    static final class Drop {
        volatile int section;
        volatile int count;
        volatile boolean removed;

        Drop(int section, int count) {
            this.section = section;
            this.count = count;
        }
    }

    private static final int SLOTS = 3;
    private static final String[] PLUGINS = {"商店", "紀錄", "保護"};

    final SimulatedThreads threads;
    final PluginGate<Region> gate;
    private final boolean locks;
    private final int size;

    // 分組結構，由 threads.lock() 保護
    private final int[] tickets;
    private final int[] neighbours;
    private final int[] generation;
    private final Region[] regions;
    private final boolean[] ready;
    private final boolean[] loaded;
    /** 載入的最後一步做到一半。 */
    private final boolean[] finishing;
    /** 因為在玩家附近而多加了一張票券。 */
    private final boolean[] viewed;
    private final ArrayDeque<int[]> loading = new ArrayDeque<>();
    private final LinkedHashSet<Region> live = new LinkedHashSet<>();
    private int nextRegion;
    private int ticks;
    private int maxTicks;
    private int workers;

    private final Stack[][] chest;
    private final Stack[][] bin;
    private final List<Player> players = new ArrayList<>();
    /** 線上名單，只在持有權杖時增減，外掛不取得獨占就讀。 */
    private final List<Player> online = new CopyOnWriteArrayList<>();
    /** 整個世界的掉落物，各區域隨時會改。 */
    private final List<Drop> drops = new CopyOnWriteArrayList<>();
    private final SimLock coreLock;
    private final SimLock pluginLock;

    // 外掛自己的狀態：讀出後隔一段才寫回，被插隊就會出錯
    private final Map<Integer, Long> balance = new HashMap<>();
    private final Map<Integer, Integer> hopperLog = new HashMap<>();
    private int delivered;
    private int arrivals;
    private int held;
    private int buried;

    // 核對用，外掛看不到
    private final AtomicLong fired = new AtomicLong();
    private final AtomicLong finished = new AtomicLong();
    private final AtomicLong destroyed = new AtomicLong();
    private final AtomicLong buriedTruth = new AtomicLong();
    private final AtomicLong overwritten = new AtomicLong();
    private final AtomicLong overwrites = new AtomicLong();
    /** 最外層外掛程式碼開始的次數。 */
    final AtomicLong entries = new AtomicLong();
    /** 標示支援的外掛中途取得權利的次數。 */
    final AtomicLong lent = new AtomicLong();
    /** 是否加入標示支援、卻會要求別的區域的外掛。 */
    boolean natives;
    /** 預先要求獨占的人會不會中途放棄。 */
    boolean quitters;
    final AtomicLong quits = new AtomicLong();
    final AtomicLong moves = new AtomicLong();
    /** 核心因為和鎖互相卡住而放棄的操作。 */
    final AtomicLong abandoned = new AtomicLong();
    final AtomicLong writesAfterLock = new AtomicLong();
    private final long initialItems;
    private final long initialMoney;

    SimulatedWorld(SimulatedThreads threads, GateConfig config, long seed, boolean locks, int workers, int size,
                   int playerCount, int maxTicks) {
        this.threads = threads;
        this.locks = locks;
        this.size = size;
        this.workers = workers + 1;
        this.maxTicks = maxTicks;
        this.gate = new PluginGate<>(config, text -> {
            // 其他診斷不代表卡住
            if (text.contains("已等待")) {
                threads.stalled(text);
            }
        }, threads);
        tickets = new int[size];
        neighbours = new int[size];
        generation = new int[size];
        regions = new Region[size];
        ready = new boolean[size];
        loaded = new boolean[size];
        finishing = new boolean[size];
        viewed = new boolean[size];
        chest = new Stack[size][SLOTS];
        bin = new Stack[size][SLOTS];
        for (int s = 0; s < size; s++) {
            for (int i = 0; i < SLOTS; i++) {
                chest[s][i] = new Stack(i == 0 ? 20 : 0);
                bin[s][i] = new Stack(0);
            }
        }
        Random random = new Random(SimulatedThreads.mix(seed * 31 + 7));
        coreLock = new SimLock("核心的鎖", random.nextBoolean());
        pluginLock = new SimLock("外掛的鎖", random.nextBoolean());
        balance.put(0, 100L);
        for (int i = 1; i <= playerCount; i++) {
            Player p = new Player(i);
            players.add(p);
            online.add(p);
            balance.put(i, 100L);
            p.items = random.nextInt(6);
            p.section = random.nextInt(size);
            addTicket(p.section);
            p.region = regions[p.section];
            p.region.players.add(p);
        }
        loading.clear();
        for (int s = 0; s < size; s++) {
            loaded[s] = ready[s] = tickets[s] > 0;
        }
        initialItems = items();
        initialMoney = money();
        for (int i = 0; i < workers; i++) {
            threads.add("tick" + i, seed * 1000 + i, this::worker);
        }
        threads.add("timer", seed * 1000 + 500, this::timer);
        threads.add("loader", seed * 1000 + 900, this::loader);
    }

    private static SimThread current() {
        return SimulatedThreads.CURRENT.get();
    }

    // ───── 分組，持有 threads.lock() ─────

    private void addTicket(int s) {
        if (++tickets[s] > 1) {
            return;
        }
        if (!loaded[s]) {
            loading.add(new int[] {s, ++generation[s]});
        }
        List<Integer> fresh = new ArrayList<>();
        LinkedHashSet<Region> near = new LinkedHashSet<>();
        if (regions[s] == null) {
            fresh.add(s);
        } else {
            regions[s].unused.remove(s);
        }
        for (int d = -2; d <= 2; d++) {
            int y = s + d;
            if (d == 0 || y < 0 || y >= size) {
                continue;
            }
            if (regions[y] != null) {
                near.add(regions[y]);
            }
            if (Math.abs(d) == 1) {
                neighbours[y]++;
                if (regions[y] == null) {
                    fresh.add(y);
                } else {
                    regions[y].unused.remove(y);
                }
            }
        }
        if (fresh.isEmpty()) {
            return;
        }
        Region target = null;
        for (Region r : near) {
            if (r.state != RegionState.TICKING) {
                target = r;
                break;
            }
        }
        if (target == null) {
            target = new Region(nextRegion++);
            live.add(target);
        }
        for (int y : fresh) {
            regions[y] = target;
            target.sections.add(y);
        }
        for (Region r : near) {
            if (r == target) {
                continue;
            }
            if (r.state != RegionState.TICKING) {
                merge(r, target);
            } else {
                target.mergeInto.add(r);
                r.mergeFrom.add(target);
            }
        }
        target.state = target.mergeInto.isEmpty() && target.mergeFrom.isEmpty() ? RegionState.READY : RegionState.WAITING;
    }

    private void dropTicket(int s) {
        if (--tickets[s] > 0) {
            return;
        }
        ready[s] = false;
        loaded[s] = false;
        generation[s]++;
        if (neighbours[s] == 0) {
            regions[s].unused.add(s);
        }
        for (int y : new int[] {s - 1, s + 1}) {
            if (y >= 0 && y < size && --neighbours[y] == 0 && tickets[y] == 0) {
                regions[y].unused.add(y);
            }
        }
    }

    private void merge(Region from, Region into) {
        from.state = RegionState.DEAD;
        live.remove(from);
        for (int y : from.sections) {
            regions[y] = into;
            into.sections.add(y);
        }
        into.unused.addAll(from.unused);
        for (Region f : from.mergeFrom) {
            f.mergeInto.remove(from);
            if (f != into) {
                f.mergeInto.add(into);
                into.mergeFrom.add(f);
            }
        }
        for (Region f : from.mergeInto) {
            f.mergeFrom.remove(from);
            if (f != into) {
                into.mergeInto.add(f);
                f.mergeFrom.add(into);
            }
        }
        for (Player p : from.players) {
            p.region = into;
            into.players.add(p);
        }
        from.sections.clear();
        from.players.clear();
        from.mergeFrom.clear();
        from.mergeInto.clear();
    }

    private void release(Region r) {
        r.owner = null;
        r.state = RegionState.READY;
        while (!r.mergeFrom.isEmpty()) {
            merge(r.mergeFrom.iterator().next(), r);
        }
        if (!r.mergeInto.isEmpty()) {
            r.state = RegionState.WAITING;
            return;
        }
        if (r.unused.isEmpty()) {
            return;
        }
        for (int y : r.unused) {
            regions[y] = null;
            r.sections.remove(y);
        }
        r.unused.clear();
        if (r.sections.isEmpty()) {
            r.state = RegionState.DEAD;
            live.remove(r);
            return;
        }
        List<List<Integer>> parts = new ArrayList<>();
        int previous = Integer.MIN_VALUE;
        for (int y : r.sections) {
            if (parts.isEmpty() || y - previous > 1) {
                parts.add(new ArrayList<>());
            }
            parts.getLast().add(y);
            previous = y;
        }
        if (parts.size() == 1) {
            return;
        }
        r.state = RegionState.DEAD;
        live.remove(r);
        for (List<Integer> part : parts) {
            Region split = new Region(nextRegion++);
            live.add(split);
            split.state = RegionState.READY;
            for (int y : part) {
                regions[y] = split;
                split.sections.add(y);
            }
        }
        for (Player p : r.players) {
            p.region = regions[p.section];
            p.region.players.add(p);
        }
        r.sections.clear();
        r.players.clear();
    }

    private Region readyRegion(Random random) {
        List<Region> choices = new ArrayList<>();
        for (Region r : live) {
            if (r.state == RegionState.READY) {
                choices.add(r);
            }
        }
        return choices.isEmpty() ? null : choices.get(random == null ? 0 : random.nextInt(choices.size()));
    }

    // ───── 呼叫正式類別 ─────

    /** 呼叫期間這條執行緒可能停住，不算正在自由執行。 */
    private void gated(Runnable call) {
        SimThread me = current();
        boolean before = me.free;
        me.free = false;
        call.run();
        // 獨占者卡在自己手上的鎖時會先往下走，直到放掉鎖後的下一次檢查
        Thread holder = gate.exclusiveThread();
        me.pastLock = holder != null && holder != me.thread && holderNeedsMyLock(me);
        me.free = before;
    }

    private boolean enter(boolean reserve) {
        SimThread me = current();
        String plugin = PLUGINS[me.random.nextInt(PLUGINS.length)];
        boolean[] waited = {false};
        if (me.depth == 0) {
            me.stuckMark = lockCycles();
        }
        me.atEvent = !reserve && me.depth == 0;
        gated(() -> {
            if (reserve) {
                gate.enterExclusive(plugin);
            } else {
                waited[0] = gate.enter(plugin);
            }
        });
        me.atEvent = false;
        if (me.depth++ == 0) {
            me.lockMark = lockTransfers();
            me.entryMark = entries.incrementAndGet();
        }
        me.free = true;
        inPlugin();
        return waited[0];
    }

    /** @return 等到一半放棄了，這時不可以留下任何權利 */
    private boolean quits() {
        if (!quitters) {
            return false;
        }
        SimThread me = current();
        boolean[] reserved = new boolean[1];
        gated(() -> reserved[0] = gate.reserve("放棄", (waited, running) -> me.random.nextInt(4) == 0));
        if (!reserved[0]) {
            quits.incrementAndGet();
            if (gate.exclusiveThread() == me.thread || gate.hasToken()) {
                throw threads.fail("放棄後還有權利：" + me);
            }
        }
        return !reserved[0];
    }

    private long lockTransfers() {
        return gate.stats().values().stream().mapToLong(GateStats.Snapshot::lockHandoffs).sum();
    }

    private long lockCycles() {
        return gate.stats().values().stream().mapToLong(s -> s.lockHandoffs() + s.lockPasses() + s.stuckFollows())
            .sum();
    }

    private void exit(boolean reserve) {
        SimThread me = current();
        me.depth--;
        // 先讀次數再查鎖循環：反過來的話，中間才發生的循環會被當成沒有原因的插隊
        if (me.depth == 0 && entries.get() != me.entryMark && lockTransfers() == me.lockMark) {
            throw threads.fail("插隊：" + me + " 的處理函式還沒結束，別的執行緒就越過了事件呼叫點");
        }
        if (me.depth == 0 && me.ticking == null) {
            finishUnit();
            me.free = false;
        }
        gated(() -> {
            if (reserve) {
                gate.exitExclusive();
            } else {
                gate.exit();
            }
        });
    }

    /** 歸還獨占之前先收掉為了載入而加的票券，並處理期間累積的合併與分割。 */
    private void finishUnit() {
        SimThread me = current();
        if (!me.tickets.isEmpty()) {
            gated(gate::checkOwned);
        }
        if (gate.isExclusive()) {
            threads.lock();
            me.tickets.forEach(this::dropTicket);
            me.tickets.clear();
            for (Region r : new ArrayList<>(live)) {
                if (r.owner == null && r.state == RegionState.READY && (!r.mergeFrom.isEmpty() || !r.unused.isEmpty())) {
                    release(r);
                }
            }
            threads.unlock();
        } else if (!me.tickets.isEmpty()) {
            throw threads.fail("擁有權：" + me + " 的工作單位還沒結束就失去獨占");
        }
        me.unit = null;
    }

    private void between() {
        SimThread me = current();
        finishUnit();
        threads.step();
        gated(gate::safepoint);
        me.unit = me.ticking;
        threads.step();
    }

    /** 外掛程式碼不可以重疊；剛從鎖上醒來、還沒走到下一次檢查的例外。 */
    private void inPlugin() {
        SimThread me = current();
        if (me.pastLock) {
            return;
        }
        for (SimThread t : threads.all) {
            if (t != me && t.depth > 0 && t.free && t.waitingFor == null && !t.pastLock) {
                throw threads.fail("權杖：" + me + " 與 " + t + " 同時在執行外掛程式碼");
            }
        }
    }

    private boolean owns(Region r) {
        return r != null && gate.mayAccess(r);
    }

    private void check(Supplier<Region> where, String what) {
        gated(gate::checkOwned);
        SimThread me = current();
        Region r = where.get();
        if (!owns(r)) {
            throw threads.fail("擁有權：" + me + " 在" + what + "存取 " + r + "，擁有者 " + (r == null ? null : r.owner));
        }
        if (gate.isExclusive()) {
            for (SimThread t : threads.all) {
                if (t != me && t.unit == r && !t.atEvent) {
                    throw threads.fail("範圍：" + me + " 在" + what + "存取 " + r + "，但 " + t + " 還沒做完");
                }
                if (t != me && t.free && t.waitingFor == null && !t.pastLock) {
                    throw threads.fail("停住：" + me + " 持有獨占時 " + t + " 還在執行");
                }
            }
        } else if (gate.exclusiveThread() != null && !holderNeedsMyLock(me)) {
            throw threads.fail("停住：" + me + " 在別人持有獨占時存取 " + r);
        }
    }

    private boolean holderNeedsMyLock(SimThread me) {
        Thread holder = gate.exclusiveThread();
        for (SimThread t : threads.all) {
            if (t.thread != holder) {
                continue;
            }
            for (int i = 0; t != null && i < 4; i++) {
                SimLock lock = t.waitingFor;
                t = lock == null ? null : lock.owner;
                if (t == me) {
                    return true;
                }
            }
            // 自己手上的鎖還沒放，真的卡在上面的人不會動，所以真實多執行緒下這個結果也不會變
            return false;
        }
        return true;
    }

    private void check(int s, String what) {
        check(() -> regions[s], what);
        for (SimThread t : threads.all) {
            if (t != current() && t.halfway.contains(s) && !t.atEvent) {
                throw threads.fail("範圍：" + current() + " 在" + what + "存取 section " + s + "，但 " + t + " 在那裡做到一半");
            }
        }
    }

    private void check(Player p, String what) {
        check(() -> p.region, what);
    }

    private void check(Drop d, String what) {
        check(() -> regions[d.section], what);
    }

    /** 外掛呼叫的 API 入口：不是自己的區域就要求獨占。回傳先前讀到的狀態是否可能已經改變。 */
    private boolean reach(Supplier<Region> where, int s) {
        SimThread me = current();
        boolean[] moved = {false};
        gated(gate::checkOwned);
        while (true) {
            threads.lock();
            Region r = where.get();
            boolean mine = r != null && r.owner == me && (s < 0 || ready[s]);
            threads.unlock();
            if (mine) {
                return moved[0];
            }
            Region target = r == me.ticking ? null : r;
            gated(() -> moved[0] |= gate.touchForeign(target));
            threads.lock();
            boolean same = where.get() == r;
            threads.unlock();
            if (same) {
                break;
            }
        }
        if (s >= 0 && !ready[s] && !me.halfway.contains(s)) {
            threads.lock();
            if (!me.tickets.contains(s)) {
                me.tickets.add(s);
                addTicket(s);
            }
            threads.await(() -> ready[s] || loaded[s] && !finishing[s]);
            threads.unlock();
            finishLoad(s, true);
        }
        return moved[0];
    }

    /**
     * 載入的最後一步：由執行那個區域的執行緒做，或由正在等的外掛自己做，途中會通知外掛。做到一半時別人要同一個地方只能等
     * 它做完，所以不可以途中才等權杖。一個工作單位可能連續做很多個，每做完一個就歸還。
     *
     * @param requested 外掛自己要求的。途中的處理函式不碰別的東西，否則分不出先前讀到的狀態是誰改的
     */
    private void finishLoad(int s, boolean requested) {
        SimThread me = current();
        boolean acquired = me.depth == 0 && !gate.hasToken() && !Boolean.getBoolean("lightcone.simulation.lateLoadToken");
        if (acquired) {
            me.atEvent = true;
            gated(() -> gate.keepToken("載入"));
            me.atEvent = false;
            entries.incrementAndGet();
        }
        threads.lock();
        int load = generation[s];
        boolean mine = owns(regions[s]) && loaded[s] && !ready[s] && !finishing[s];
        finishing[s] |= mine;
        threads.unlock();
        if (mine) {
            me.halfway.add(s);
            threads.step();
            finished.incrementAndGet();
            event(() -> {
                try {
                    if (!requested) {
                        remote(6);
                    }
                } finally {
                    int seen = arrivals;
                    threads.step();
                    arrivals = seen + 1;
                }
            });
            check(s, "載入的事件之後");
            threads.step();
            me.halfway.remove(s);
            threads.lock();
            finishing[s] = false;
            ready[s] |= loaded[s] && generation[s] == load;
            threads.unlock();
        }
        if (acquired) {
            gated(gate::releaseToken);
        }
    }

    private boolean reach(int s) {
        boolean moved = reach(() -> regions[s], s);
        return moved | reach(() -> regions[s], -1);
    }

    private void reach(Player p) {
        reach(() -> p.region, -1);
    }

    private void reach(Drop d) {
        reach(() -> regions[d.section], -1);
        reach(d.section);
    }

    // ───── 外掛 ─────

    private int[] contents(int s) {
        reach(s);
        check(s, "讀取箱子");
        int[] result = new int[SLOTS];
        for (int i = 0; i < SLOTS; i++) {
            result[i] = chest[s][i].count;
            threads.step();
        }
        check(s, "讀完箱子");
        return result;
    }

    /** {@code base} 是外掛當初讀到的總數；和現況不同代表外掛拿舊資料覆寫，算外掛被插隊，不算核心錯誤。 */
    private void setContents(int s, int[] items, int base) {
        reach(s);
        check(s, "寫入箱子");
        int now = 0;
        for (Stack stack : chest[s]) {
            now += stack.count;
        }
        noteOverwrite(now - base);
        for (int i = 0; i < SLOTS; i++) {
            chest[s][i] = new Stack(items[i]);
            threads.step();
        }
        check(s, "寫完箱子");
    }

    private void noteOverwrite(int difference) {
        if (difference != 0) {
            overwrites.incrementAndGet();
            overwritten.addAndGet(difference);
        }
    }

    private void rewrite(int s) {
        int[] items = contents(s);
        threads.step();
        setContents(s, items, Arrays.stream(items).sum());
    }

    /**
     * 讀完箱子後等過鎖，再照先前的數量寫回。等待期間箱子可能變了，沒有告知就照寫，物品總數會對不上。
     * 有時由巢狀的處理函式等鎖，或由它先得知，外層一樣要被告知。
     */
    private void writeAfterLock(int s) {
        Random r = current().random;
        int[] items = contents(s);
        int nested = r.nextInt(4);
        if (nested == 0) {
            enter(false);
        }
        try {
            threads.locked(r.nextBoolean() ? coreLock : pluginLock, threads::step);
            if (nested == 0) {
                reach(s);
            }
        } finally {
            if (nested == 0) {
                exit(false);
            }
        }
        if (nested == 1) {
            enter(false);
            try {
                reach(s);
            } finally {
                exit(false);
            }
        }
        if (reach(s)) {
            rewrite(s);
            return;
        }
        check(s, "照先前的數量寫回");
        writesAfterLock.incrementAndGet();
        for (int i = 0; i < SLOTS; i++) {
            chest[s][i] = new Stack(items[i]);
            threads.step();
        }
    }

    private void pay(int from, int to, long amount) {
        if (from == to || balance.get(from) < amount) {
            return;
        }
        threads.step();
        enter(false);
        hopperLog.merge(-1, 1, Integer::sum);
        threads.step();
        exit(false);
        balance.put(from, balance.get(from) - amount);
        threads.step();
        long current = balance.get(to);
        threads.step();
        balance.put(to, current + amount);
    }

    /** 先讀餘額，中間多次跨區，最後才寫回。 */
    private void buy(Player buyer, int s, int wanted) {
        long money = balance.get(buyer.id);
        long shop = balance.get(0);
        int[] items = contents(s);
        int base = Arrays.stream(items).sum();
        int taken = 0;
        for (int i = 0; i < SLOTS && taken < wanted; i++) {
            int n = Math.min(wanted - taken, items[i]);
            items[i] -= n;
            taken += n;
        }
        if (taken == 0 || money < taken) {
            return;
        }
        reach(buyer);
        setContents(s, items, base);
        reach(buyer);
        check(buyer, "給玩家物品");
        int had = buyer.items;
        threads.step();
        buyer.items = had + taken;
        balance.put(buyer.id, money - taken);
        balance.put(0, shop + taken);
    }

    private void sell(Player p, int s) {
        reach(p);
        int had = p.items;
        if (had == 0) {
            return;
        }
        int[] items = contents(s);
        int base = Arrays.stream(items).sum();
        int left = had;
        for (int i = 0; i < SLOTS && left > 0; i++) {
            int n = Math.min(64 - items[i], left);
            items[i] += n;
            left -= n;
        }
        reach(p);
        setContents(s, items, base);
        reach(p);
        check(p, "收走玩家物品");
        noteOverwrite(p.items - had);
        p.items = left;
    }

    private void move(int from, int to, int count) {
        if (from == to) {
            return;
        }
        int[] a = contents(from);
        int[] b = contents(to);
        int baseA = Arrays.stream(a).sum();
        int baseB = Arrays.stream(b).sum();
        for (int i = 0; i < SLOTS; i++) {
            int n = Math.min(count, Math.min(a[i], 64 - b[i]));
            a[i] -= n;
            b[i] += n;
            count -= n;
        }
        setContents(from, a, baseA);
        setContents(to, b, baseB);
    }

    private void teleport(Player p, int to) {
        reach(p);
        reach(to);
        reach(p);
        check(p, "傳送");
        threads.lock();
        if (to != p.section) {
            int from = p.section;
            addTicket(to);
            p.region.players.remove(p);
            p.section = to;
            p.region = regions[to];
            p.region.players.add(p);
            dropTicket(from);
        }
        threads.unlock();
    }

    /** 線上名單只在持有權杖時增減，選到的人在處理函式結束前都不會離線。 */
    private Player anyone(Random r) {
        Object[] now = online.toArray();
        threads.step();
        return now.length == 0 ? null : (Player) now[r.nextInt(now.length)];
    }

    /** 從世界的清單挑一個掉落物，拿走一部分給玩家，或傳送到別的地方。 */
    private void takeDrop(Player to, Random r) {
        boolean listed = r.nextBoolean();
        if (listed) {
            gated(gate::touchGlobal);
        }
        Object[] now = drops.toArray();
        if (now.length == 0) {
            return;
        }
        Drop d = (Drop) now[r.nextInt(now.length)];
        int seen = d.count;
        threads.step();
        long advances = advances();
        reach(d);
        if (listed && (d.removed || d.count != seen) && advances == advances()) {
            throw threads.fail("前後不一致：" + current() + " 取得獨占之後掉落物又變了");
        }
        if (d.removed) {
            // 沒有先取得獨占就查到的對象，取得之後要重新查一次
            return;
        }
        check(d, "外掛存取掉落物");
        if (r.nextBoolean()) {
            int section = r.nextInt(size);
            reach(section);
            reach(d);
            if (!d.removed) {
                check(d, "傳送掉落物");
                d.section = section;
                moves.incrementAndGet();
            }
            return;
        }
        reach(to);
        reach(d);
        if (d.removed) {
            return;
        }
        check(to, "把掉落物給玩家");
        int had = to.items;
        int n = 1 + r.nextInt(d.count);
        threads.step();
        to.items = had + n;
        threads.step();
        check(d, "拿走掉落物");
        if (n == d.count) {
            remove(d);
        } else {
            d.count -= n;
        }
    }

    private long advances() {
        return gate.stats().values().stream().mapToLong(s -> s.advances() + s.lockHandoffs() + s.lockPasses()).sum();
    }

    private void remove(Drop d) {
        d.removed = true;
        drops.remove(d);
    }

    private void command(Player self, Random r) {
        try {
            Player other = anyone(r);
            if (other == null || self != null && self.region == null) {
                // 等權杖時玩家已經離線
                return;
            }
            if (r.nextInt(3) == 0) {
                takeDrop(other, r);
                return;
            }
            switch (locks && r.nextInt(3) == 0 ? 5 : r.nextInt(self == null ? 6 : 8)) {
                case 0 -> pay(other.id, anyone(r).id, 1 + r.nextInt(5));
                case 1 -> buy(other, r.nextInt(size), 1 + r.nextInt(4));
                case 2 -> move(r.nextInt(size), r.nextInt(size), 1 + r.nextInt(6));
                case 3 -> teleport(other, self == null ? r.nextInt(size) : self.section);
                case 4 -> sell(other, r.nextInt(size));
                case 5 -> {
                    int near = self == null || r.nextBoolean() ? r.nextInt(size) : self.section;
                    if (locks && r.nextInt(3) == 0) {
                        writeAfterLock(near);
                        return;
                    }
                    if (locks) {
                        threads.locked(pluginLock, () -> {
                            threads.step();
                            if (r.nextBoolean()) {
                                rewrite(near);
                            }
                            // 有時同時持有兩把鎖，等待關係就會跨過第三條執行緒
                            if (r.nextInt(3) == 0) {
                                threads.locked(coreLock, threads::step);
                            }
                        });
                        threads.locked(coreLock, threads::step);
                    }
                    // 剛從鎖上醒來就離開外掛程式碼，權杖可能還在別人手上
                    if (r.nextBoolean()) {
                        rewrite(near);
                    }
                }
                case 6 -> {
                    teleport(self, r.nextInt(size));
                    buy(self, r.nextInt(size), 2);
                }
                default -> {
                    teleport(self, r.nextInt(size));
                    teleport(self, r.nextInt(size));
                }
            }
        } catch (CrossRegionConflictException ignored) {
            // 事件派送器會記錄後繼續
        }
    }

    private void remote(int chance) {
        Random r = current().random;
        if (r.nextInt(4) == 0) {
            // 外掛觸發的核心程式可能走到這裡
            gated(gate::safepoint);
        }
        if (r.nextInt(chance) == 0) {
            int s = distant(r);
            if (r.nextBoolean()) {
                foreignHopper(s);
            } else {
                rewrite(s);
            }
        }
    }

    /** 外掛要存取的位置；集中在少數幾處，不同外掛才會常常碰到同一個地方。 */
    private int distant(Random r) {
        return r.nextInt(3) == 0 ? r.nextInt(size) : size / 2 + r.nextInt(2);
    }

    /** 外掛觸發別處的核心操作；操作做到一半時會再觸發事件，那個事件可能需要讓行。 */
    private void foreignHopper(int s) {
        if (!current().halfway.contains(s)) {
            reach(s);
            hopper(s, chest[s], bin[s]);
        }
    }

    // ───── 核心 ─────

    /** 處理函式丟例外時記錄後繼續。 */
    private boolean event(Runnable handler) {
        boolean waited = enter(false);
        try {
            handler.run();
        } catch (CrossRegionConflictException ignored) {
            // 事件派送器會記錄後繼續
        }
        exit(false);
        return waited;
    }

    /**
     * 標示支援的外掛的處理函式：沒有權杖就開始執行，中途才要求別的區域，權利留到工作單位結束。權杖在別人手上就當成丟出
     * 例外，不等待；所以對象一定沒有變過。拿到之後等別人停住，有時等到上限就放棄。
     */
    private boolean nativeEvent(Runnable handler) {
        SimThread me = current();
        if (me.depth != 0) {
            return event(handler);
        }
        boolean[] kept = new boolean[1];
        // 放棄的人會帶著做到一半的操作繼續走，和卡在鎖上的情況相同，所以只在有鎖的情境測
        long limit = locks && !Boolean.getBoolean("lightcone.simulation.nolimit") && me.random.nextInt(3) == 0 ? 50_000L : 1_000_000_000_000L;
        me.atEvent = true;
        gated(() -> {
            kept[0] = gate.tryKeepToken("原生", limit);
        });
        me.atEvent = false;
        if (kept[0]) {
            entries.incrementAndGet();
            lent.incrementAndGet();
            try {
                handler.run();
            } catch (CrossRegionConflictException ignored) {
                // 外掛收到原本的例外
            }
        }
        return false;
    }

    /** 等權杖時對象被別的外掛改過就放棄這次操作；沒有等待卻變了，代表回傳值不對。 */
    private boolean unchanged(boolean waited, boolean same) {
        if (!waited && !same) {
            throw threads.fail("回傳值：" + current() + " 沒有等待，對象卻被改過");
        }
        return same;
    }

    private static boolean add(Stack[] stacks, int count) {
        for (Stack stack : stacks) {
            if (stack.count + count <= 64) {
                stack.count += count;
                return true;
            }
        }
        return false;
    }

    private int take(int s, int count) {
        for (Stack stack : chest[s]) {
            if (stack.count > 0) {
                int n = Math.min(count, stack.count);
                stack.count -= n;
                return n;
            }
        }
        return 0;
    }

    private void put(int s, int count) {
        for (int i = 0; i < count; i++) {
            if (!add(bin[s], 1) && !add(chest[s], 1)) {
                throw threads.fail("容量不足");
            }
        }
    }

    private boolean usable(int s) {
        threads.lock();
        boolean ok = owns(regions[s]) && tickets[s] > 0 && ready[s];
        threads.unlock();
        return ok;
    }

    /** 有時在讀取狀態之前就先取得權杖；回傳之後的事件是不是都不必再等。 */
    private boolean keep() {
        SimThread me = current();
        if (me.random.nextInt(3) != 0) {
            return false;
        }
        me.atEvent = me.depth == 0;
        gated(() -> gate.keepToken("動作"));
        me.keepMark = advances();
        me.atEvent = false;
        if (me.depth == 0) {
            entries.incrementAndGet();
        }
        return true;
    }

    private boolean unchanged(boolean kept, boolean waited, boolean same) {
        if (kept && (waited || !same) && advances() == current().keepMark) {
            throw threads.fail("保留：" + current() + " 先取得了權杖，事件前讀到的狀態卻變了，或又等了一次");
        }
        return unchanged(waited, same);
    }

    private void hopper(int s, Stack[] from, Stack[] to) {
        check(s, "漏斗");
        current().halfway.add(s);
        try {
            moveOne(s, from, to);
        } finally {
            current().halfway.remove(s);
        }
    }

    private void moveOne(int s, Stack[] from, Stack[] to) {
        boolean kept = keep();
        check(s, "先取得權杖之後");
        for (int i = 0; i < SLOTS; i++) {
            Stack stack = from[i];
            if (stack.count == 0) {
                continue;
            }
            int original = stack.count;
            threads.step();
            boolean[] cancelled = {false};
            Runnable handler = () -> {
                Random r = current().random;
                int seen = hopperLog.getOrDefault(s, 0);
                threads.step();
                hopperLog.put(s, seen + 1);
                cancelled[0] = r.nextInt(6) == 0;
                int other = distant(r);
                boolean abroad = gate.isExclusive();
                if (r.nextInt(abroad ? 2 : 12) == 0 && !current().halfway.contains(other)) {
                    if (r.nextInt(3) != 0) {
                        foreignHopper(other);
                    } else {
                        rewrite(other);
                    }
                }
            };
            boolean waited = natives && current().random.nextInt(4) == 0 ? nativeEvent(() -> {
                int other = distant(current().random);
                if (!current().halfway.contains(other)) {
                    rewrite(other);
                }
            }) : event(handler);
            threads.step();
            check(s, "漏斗事件之後");
            if (!unchanged(kept, waited, from[i] == stack && stack.count == original) || cancelled[0]) {
                return;
            }
            if (add(to, 1)) {
                from[i] = new Stack(original - 1);
                return;
            }
        }
    }

    private void sectionOperation(int s) {
        Random r = current().random;
        int kind = r.nextInt(locks ? 10 : 4);
        int count = take(s, kind == 2 ? 3 : 1);
        if (count == 0) {
            return;
        }
        threads.step();
        switch (kind) {
            case 0 -> {
                fired.incrementAndGet();
                event(() -> {
                    int seen = delivered;
                    try {
                        remote(6);
                    } finally {
                        delivered = seen + 1;
                    }
                });
                check(s, "通知之後");
                put(s, count);
            }
            case 1 -> {
                boolean[] cancelled = {false};
                event(() -> {
                    cancelled[0] = r.nextInt(6) == 0;
                    if (cancelled[0]) {
                        destroyed.addAndGet(count);
                    }
                    remote(6);
                });
                check(s, "生成事件之後");
                if (!cancelled[0]) {
                    put(s, count);
                }
            }
            case 2 -> {
                int[] drops = {count};
                event(() -> {
                    int seen = buried;
                    int n = drops[0];
                    buriedTruth.addAndGet(n);
                    drops[0] = 0;
                    try {
                        remote(6);
                    } finally {
                        buried = seen + n;
                    }
                });
                check(s, "死亡事件之後");
                put(s, drops[0]);
            }
            case 3 -> {
                event(() -> {
                    balance.merge(0, -1L, Long::sum);
                    held++;
                    remote(6);
                });
                threads.step();
                check(s, "兩個事件之間");
                event(() -> {
                    held--;
                    balance.merge(0, 1L, Long::sum);
                });
                check(s, "第二個事件之後");
                put(s, count);
            }
            default -> {
                // 持有核心或外掛的鎖觸發事件
                threads.locked(kind % 2 == 0 ? coreLock : pluginLock, () -> {
                    gated(gate::checkOwned);
                    threads.step();
                    keep();
                    event(() -> remote(4));
                    threads.step();
                    check(s, "持鎖事件之後");
                    if (r.nextBoolean() && add(chest[s], count)) {
                        return;
                    }
                    put(s, count);
                });
                // 放掉鎖之後不再檢查，會帶著「等獨占歸還」的狀態直接走到安全點
            }
        }
    }

    /** 打破箱子：內容變成一個掉落物。 */
    private void breakChest(int s) {
        check(s, "打破箱子");
        event(() -> remote(4));
        check(s, "打破箱子的事件之後");
        int count = 0;
        for (Stack stack : chest[s]) {
            count += stack.count;
        }
        threads.step();
        for (int i = 0; i < SLOTS; i++) {
            chest[s][i] = new Stack(0);
        }
        threads.step();
        if (count > 0) {
            drops.add(new Drop(s, count));
        }
    }

    private void tickDrop(Region r, Drop d) {
        SimThread me = current();
        boolean kept = keep();
        int s = d.section;
        if (d.removed || regions[s] != r || !usable(s)) {
            return;
        }
        check(d, "掉落物 tick");
        threads.lock();
        Player by = r.players.isEmpty() || me.random.nextInt(4) == 0 ? null : r.players.iterator().next();
        threads.unlock();
        int count = d.count;
        threads.step();
        boolean waited = event(() -> remote(6));
        // 被移到已經卸載的地方也算不在了
        if (!unchanged(kept, waited, !d.removed && d.count == count && regions[d.section] != null)
            || !reachable(() -> regions[d.section]) || by != null && !stillHere(waited, by)) {
            return;
        }
        check(d, "掉落物的事件之後");
        if (by != null) {
            check(by, "撿起掉落物");
            by.items += count;
        } else {
            destroyed.addAndGet(count);
        }
        threads.step();
        check(d, "移除掉落物");
        remove(d);
    }

    /** 先取得權杖才開始離線。存檔之後還有事件，這時玩家仍在名單上。 */
    private void leave(Region r, Player p) {
        // 至少留兩個人，否則沒有區域可以執行
        if (!holdToken(() -> p.region == r) || online.size() <= 2) {
            return;
        }
        check(p, "離線");
        event(() -> command(p, current().random));
        finish(p);
        check(p, "離線事件之後");
        p.saved = p.items;
        threads.step();
        event(() -> remote(6));
        finish(p);
        check(p, "存檔後的事件之後");
        threads.lock();
        p.region.players.remove(p);
        p.region = null;
        dropTicket(p.section);
        threads.unlock();
        threads.step();
        online.remove(p);
        // 之後還拿著舊物件去改的外掛，改的都不算數
        p.items = -1000;
    }

    /** 不能放棄的流程。 */
    private void finish(Player p) {
        if (!reachable(() -> p.region)) {
            throw threads.fail("放棄：" + current() + " 不能把玩家的離線做完");
        }
    }

    /** 先進名單與世界，才觸發加入事件。 */
    private void join(Region r, int s) {
        if (!holdToken(() -> regions[s] == r)) {
            return;
        }
        Player p = null;
        for (Player each : players) {
            if (!online.contains(each)) {
                p = each;
            }
        }
        if (p == null || !usable(s)) {
            return;
        }
        Player joined = p;
        joined.items = joined.saved;
        online.add(joined);
        threads.step();
        threads.lock();
        joined.section = s;
        addTicket(s);
        joined.region = regions[s];
        joined.region.players.add(joined);
        threads.unlock();
        event(() -> command(joined, current().random));
        afterEvent(joined);
    }

    private boolean holdToken(java.util.function.BooleanSupplier mine) {
        SimThread me = current();
        finishUnit();
        boolean before = mine.getAsBoolean();
        boolean[] waited = {false};
        gated(() -> waited[0] = gate.holdToken("加入與離線"));
        me.unit = me.ticking;
        return unchanged(waited[0], mine.getAsBoolean() || !before) && mine.getAsBoolean();
    }

    private void tickPlayer(Region r, Player p) {
        SimThread me = current();
        if (me.random.nextInt(8) == 0) {
            leave(r, p);
            return;
        }
        boolean command = me.random.nextInt(3) != 0;
        if (command && me.random.nextBoolean()) {
            // 封包處理之前就要求獨占
            me.unit = null;
            if (quits()) {
                me.unit = r;
                return;
            }
            enter(true);
            me.unit = r;
            boolean here = p.region == r;
            if (here) {
                check(p, "指令之前");
                command(p, me.random);
            }
            exit(true);
            if (here) {
                afterEvent(p);
            }
            return;
        }
        if (p.region != r) {
            return;
        }
        check(p, "玩家 tick");
        threads.step();
        if (command) {
            if (stillHere(event(() -> command(p, me.random)), p)) {
                afterEvent(p);
            }
        }
        int s = p.section;
        if (p.region == r && p.items > 0 && usable(s)) {
            int items = p.items;
            p.items = 0;
            threads.step();
            boolean[] cancelled = {false};
            boolean waited = event(() -> {
                cancelled[0] = me.random.nextInt(6) == 0;
                if (p.region != null && me.random.nextInt(4) == 0) {
                    teleport(p, me.random.nextInt(size));
                }
                remote(8);
            });
            if (!stillHere(waited, p)) {
                drops.add(new Drop(s, items));
                return;
            }
            check(p, "丟物品事件之後");
            if (!cancelled[0] && usable(s)) {
                if (me.random.nextBoolean()) {
                    drops.add(new Drop(s, items));
                } else {
                    put(s, items);
                }
            } else {
                p.items += items;
            }
        }
    }

    /** 等權杖時，玩家可能先被傳到別的區域，又在那裡離線。 */
    private boolean stillHere(boolean waited, Player p) {
        return unchanged(waited, p.region != null) && reachable(() -> p.region);
    }

    /**
     * 核心在事件之後能不能繼續處理被移到別處的對象。和鎖互相卡住過，那個區域可能正做到一半，要先讓它停好，不行就
     * 放棄；沒有發生過就不經過這一步，讓後面的檢查抓出協調器的錯。
     */
    private boolean reachable(Supplier<Region> where) {
        if (lockCycles() == current().stuckMark) {
            return true;
        }
        try {
            reach(where, -1);
            return true;
        } catch (CrossRegionConflictException e) {
            abandoned.incrementAndGet();
            return false;
        }
    }

    /** 事件之後核心還會用到同一個玩家，即使外掛已經把他傳送走。 */
    private void afterEvent(Player p) {
        threads.step();
        if (!reachable(() -> p.region)) {
            return;
        }
        check(p, "事件之後");
        int items = p.items;
        threads.step();
        p.items = items;
        check(p, "事件之後");
    }

    private void tick(Region r) {
        threads.lock();
        List<Integer> arrived = new ArrayList<>();
        for (int s : r.sections) {
            if (loaded[s] && tickets[s] > 0 && !ready[s]) {
                arrived.add(s);
            }
        }
        threads.unlock();
        for (int s : arrived) {
            finishLoad(s, false);
            if (current().random.nextBoolean()) {
                between();
            }
        }
        look(r);
        threads.lock();
        List<Player> here = new ArrayList<>(r.players);
        List<Integer> sections = new ArrayList<>(r.sections);
        threads.unlock();
        between();
        for (Player p : here) {
            tickPlayer(r, p);
            between();
        }
        for (Drop d : drops) {
            tickDrop(r, d);
            between();
        }
        if (online.size() < players.size()) {
            int s = sections.get(current().random.nextInt(sections.size()));
            if (regions[s] == r && usable(s)) {
                join(r, s);
                between();
            }
        }
        for (int s : sections) {
            for (int k = 0; k < 4; k++) {
                if (regions[s] != r || !usable(s)) {
                    break;
                }
                switch (k) {
                    case 0 -> hopper(s, chest[s], bin[s]);
                    case 1 -> hopper(s, bin[s], chest[s]);
                    case 2 -> sectionOperation(s);
                    default -> {
                        if (current().random.nextInt(8) == 0) {
                            breakChest(s);
                        }
                    }
                }
                between();
            }
        }
    }

    /** 玩家附近的地方先要求載入，不等它，好了再由那個區域做最後一步；過一陣子就不需要了。 */
    private void look(Region r) {
        Random random = current().random;
        int offset = random.nextInt(5) - 2;
        gated(gate::checkOwned);
        threads.lock();
        List<Integer> mine = new ArrayList<>(r.sections);
        int s = mine.get(random.nextInt(mine.size()));
        if (viewed[s] && ready[s] && random.nextBoolean()) {
            viewed[s] = false;
            dropTicket(s);
        }
        int next = s + offset;
        if (next >= 0 && next < size && !viewed[next] && tickets[next] == 0) {
            viewed[next] = true;
            addTicket(next);
        }
        threads.unlock();
    }

    private void worker() {
        SimThread me = current();
        while (true) {
            threads.lock();
            threads.await(() -> ticks >= maxTicks || readyRegion(null) != null);
            if (ticks >= maxTicks) {
                workers--;
                threads.unlock();
                return;
            }
            Region r = readyRegion(me.random);
            ticks++;
            r.state = RegionState.TICKING;
            r.owner = me;
            me.ticking = r;
            threads.unlock();
            gated(() -> gate.beginRegion(r));
            me.unit = r;
            me.free = true;
            tick(r);
            finishUnit();
            // 合併與分割發生在歸還之前，別人可能立刻開始執行新的區域
            threads.lock();
            me.ticking = null;
            release(r);
            threads.unlock();
            threads.step();
            me.free = false;
            gated(gate::endRegion);
        }
    }

    /** 不屬於任何區域的同步排程工作。 */
    private void timer() {
        SimThread me = current();
        while (true) {
            threads.lock();
            int seen = ticks;
            threads.await(() -> ticks >= maxTicks || ticks > seen);
            boolean end = ticks >= maxTicks;
            if (end) {
                workers--;
            }
            threads.unlock();
            if (end) {
                return;
            }
            boolean reserve = me.random.nextInt(4) != 0;
            if (reserve && quits()) {
                threads.step();
                continue;
            }
            enter(reserve);
            command(null, me.random);
            exit(reserve);
            threads.step();
        }
    }

    private void loader() {
        while (true) {
            threads.lock();
            threads.await(() -> workers <= 0 || !loading.isEmpty());
            int[] job = loading.poll();
            threads.unlock();
            if (job == null) {
                return;
            }
            threads.step();
            threads.lock();
            if (generation[job[0]] == job[1] && tickets[job[0]] > 0) {
                loaded[job[0]] = true;
            }
            threads.unlock();
        }
    }

    // ───── 核對 ─────

    private long items() {
        long total = buriedTruth.get() + destroyed.get() + overwritten.get();
        for (int s = 0; s < size; s++) {
            for (int i = 0; i < SLOTS; i++) {
                total += chest[s][i].count + bin[s][i].count;
            }
        }
        for (Player p : players) {
            total += online.contains(p) ? p.items : p.saved;
        }
        for (Drop d : drops) {
            total += d.count;
        }
        return total;
    }

    private long money() {
        return held + balance.values().stream().mapToLong(Long::longValue).sum();
    }

    /** 世界狀態的錯誤；沒有則為 null。 */
    String coreError() {
        List<String> errors = new ArrayList<>();
        if (items() != initialItems) {
            errors.add("物品總數 " + initialItems + " → " + items());
        }
        int[] seen = new int[players.size() + 1];
        int[] expected = new int[size];
        for (Region r : live) {
            if (r.owner != null) {
                errors.add(r + " 沒有歸還");
            }
            for (Player p : r.players) {
                seen[p.id]++;
                if (p.region != r || regions[p.section] != r) {
                    errors.add("玩家" + p.id + " 登記在錯的區域");
                }
            }
        }
        for (Player p : online) {
            expected[p.section]++;
            if (seen[p.id] != 1) {
                errors.add("玩家" + p.id + " 出現 " + seen[p.id] + " 次");
            }
        }
        for (int s = 0; s < size; s++) {
            expected[s] += viewed[s] ? 1 : 0;
        }
        if (!Arrays.equals(expected, tickets)) {
            errors.add("票券數不符");
        }
        String state = gate.dump();
        if (!state.equals("權杖：null，獨占：null\n")) {
            errors.add("權利沒有歸還：" + state);
        }
        return errors.isEmpty() ? null : "守恆：" + String.join("；", errors);
    }

    /** 外掛自己狀態的錯誤；沒有則為 null。只有發生過讓行時才允許。 */
    String pluginError() {
        List<String> errors = new ArrayList<>();
        if (money() != initialMoney) {
            errors.add("金額 " + initialMoney + " → " + money());
        }
        if (delivered != fired.get()) {
            errors.add("通知 " + fired + "／記錄 " + delivered);
        }
        if (arrivals != finished.get()) {
            errors.add("載入 " + finished + "／記錄 " + arrivals);
        }
        if (buried != buriedTruth.get()) {
            errors.add("掉落物 " + buriedTruth + "／記錄 " + buried);
        }
        if (overwrites.get() > 0) {
            errors.add("用舊資料覆寫 " + overwrites + " 次");
        }
        return errors.isEmpty() ? null : String.join("；", errors);
    }
}
