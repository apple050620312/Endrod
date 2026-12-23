package lightcone.waypoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.TrackedWaypoint;
import net.minecraft.world.waypoints.Waypoint;
import org.junit.jupiter.api.Test;

/** 接收者依收到的封包重建畫面，結果必須和原版的規則相同。 */
class WaypointReceiverTest {

    private static final double FAR = 6.0E7;

    private static final class Person implements WaypointReceiver.Viewer {
        final UUID uuid;
        final WaypointSource source;
        final WaypointReceiver receiver = new WaypointReceiver(this);
        Vec3 pos = Vec3.ZERO;
        double transmit = FAR;
        double receive = FAR;
        boolean spectator;
        boolean visibleByDefault = true;
        Waypoint.Icon icon = new Waypoint.Icon();
        final Set<UUID> inverted = new HashSet<>();
        final Set<UUID> riding = new HashSet<>();
        int viewDistance = 8;

        final List<ClientboundTrackedWaypointPacket> packets = new ArrayList<>();
        final Map<UUID, TrackedWaypoint> screen = new HashMap<>();
        boolean unsent;
        long sentCount;

        Person(final UUID uuid) {
            this.uuid = uuid;
            this.source = new WaypointSource(uuid, null);
        }

        Person at(final double x, final double y, final double z) {
            this.pos = new Vec3(x, y, z);
            return this;
        }

        void enter(final WaypointBoard board) {
            this.receiver.join(board);
            this.source.join(board);
        }

        void publish() {
            if (this.transmit <= 0.0) {
                this.source.publish(null);
                return;
            }
            final WaypointState state = this.source.state();
            if (state == null || !state.matches(this.pos.x, this.pos.y, this.pos.z, this.transmit, this.spectator, this.visibleByDefault, this.icon)) {
                final BlockPos block = BlockPos.containing(this.pos);
                this.source.publish(new WaypointState(this.uuid, this.pos.x, this.pos.y, this.pos.z, block, ChunkPos.containing(block), this.transmit,
                    this.spectator, this.visibleByDefault, this.icon));
            }
        }

        void tick() {
            this.packets.clear();
            this.receiver.tick();
            assertFalse(this.unsent, "封包沒有送出");
        }

        @Override
        public UUID uuid() {
            return this.uuid;
        }

        @Override
        public double x() {
            return this.pos.x;
        }

        @Override
        public double y() {
            return this.pos.y;
        }

        @Override
        public double z() {
            return this.pos.z;
        }

        @Override
        public boolean spectator() {
            return this.spectator;
        }

        @Override
        public double range() {
            return this.receive;
        }

        @Override
        public boolean canSee(final UUID source, final boolean visibleByDefault) {
            return visibleByDefault ^ this.inverted.contains(source);
        }

        @Override
        public boolean isRiding(final UUID source) {
            return this.riding.contains(source);
        }

        @Override
        public boolean hasChunk(final ChunkPos chunk) {
            return chunk.getChessboardDistance(ChunkPos.containing(BlockPos.containing(this.pos))) <= this.viewDistance;
        }

        @Override
        public void send(final Packet<?> packet) {
            this.unsent = true;
            ++this.sentCount;
            final ClientboundTrackedWaypointPacket waypoint = (ClientboundTrackedWaypointPacket)packet;
            this.packets.add(waypoint);
            final UUID id = waypoint.waypoint().id().left().orElseThrow();
            switch (String.valueOf((Object)waypoint.operation())) {
                case "TRACK" -> this.screen.put(id, waypoint.waypoint());
                case "UNTRACK" -> assertNotNull(this.screen.remove(id), "移除了沒有顯示的對象");
                case "UPDATE" -> {
                    final TrackedWaypoint shown = this.screen.get(id);
                    assertNotNull(shown, "更新了沒有顯示的對象");
                    assertSame(shown.getClass(), waypoint.waypoint().getClass(), "更新不可以改變顯示方式");
                    this.screen.put(id, waypoint.waypoint());
                }
                default -> throw new AssertionError(waypoint);
            }
        }

        @Override
        public void sent() {
            this.unsent = false;
        }

        String kind(final Person other) {
            final TrackedWaypoint shown = this.screen.get(other.uuid);
            return shown == null ? null : shown.getClass().getSimpleName();
        }
    }

    private static final String BLOCK = "Vec3iWaypoint";
    private static final String CHUNK = "ChunkWaypoint";
    private static final String AZIMUTH = "AzimuthWaypoint";

    private static Object content(final TrackedWaypoint waypoint, final Class<?> type) {
        for (final Field field : waypoint.getClass().getDeclaredFields()) {
            if (type.isAssignableFrom(field.getType())) {
                try {
                    field.setAccessible(true);
                    return field.get(waypoint);
                } catch (final ReflectiveOperationException ex) {
                    throw new AssertionError(ex);
                }
            }
        }
        throw new AssertionError("找不到欄位 " + type);
    }

    private static List<Person> people(final int count) {
        final List<Person> result = new ArrayList<>();
        for (int i = 0; i < count; ++i) {
            result.add(new Person(new UUID(7L, i)));
        }
        return result;
    }

    private static void tick(final List<Person> people) {
        people.forEach(Person::publish);
        people.forEach(Person::tick);
    }

    @Test
    void 依距離使用三種顯示方式() {
        final WaypointBoard board = new WaypointBoard(true);
        final List<Person> people = people(2);
        final Person a = people.get(0);
        final Person b = people.get(1).at(10.0, 64.0, 0.0);
        people.forEach(person -> person.enter(board));
        tick(people);
        assertEquals(BLOCK, a.kind(b));
        assertEquals(new BlockPos(10, 64, 0), content(a.screen.get(b.uuid), Vec3i.class));

        // 仍在近距離、但區塊還沒送出
        b.at(200.0, 64.0, 0.0);
        tick(people);
        assertEquals(CHUNK, a.kind(b));
        assertEquals(new ChunkPos(12, 0), content(a.screen.get(b.uuid), ChunkPos.class));

        b.at(1000.0, 64.0, 1000.0);
        tick(people);
        assertEquals(AZIMUTH, a.kind(b));
        final Vec3 direction = a.pos.subtract(b.pos).rotateClockwise90();
        assertEquals((float)Mth.atan2(direction.z(), direction.x()), (float)content(a.screen.get(b.uuid), float.class));
    }

    @Test
    void 沒有變化時不送封包() {
        final WaypointBoard board = new WaypointBoard(true);
        final List<Person> people = people(3);
        people.get(1).at(5.0, 64.0, 5.0);
        people.get(2).at(2000.0, 64.0, 5.0);
        people.forEach(person -> person.enter(board));
        tick(people);
        final long changes = board.changes();
        for (int i = 0; i < 5; ++i) {
            people.get(0).receiver.changed();
            tick(people);
            people.forEach(person -> assertTrue(person.packets.isEmpty()));
        }
        assertEquals(changes, board.changes());
        // 同一格裡的移動也不送
        people.get(1).at(5.5, 64.0, 5.5);
        tick(people);
        assertTrue(people.get(0).packets.isEmpty());
        // 移動一格只送一個更新
        people.get(1).at(6.5, 64.0, 5.5);
        tick(people);
        assertEquals(1, people.get(0).packets.size());
        assertEquals("UPDATE", String.valueOf((Object)people.get(0).packets.getFirst().operation()));
    }

    @Test
    void 潛行與旁觀與隱藏與騎乘() {
        final WaypointBoard board = new WaypointBoard(true);
        final List<Person> people = people(2);
        final Person a = people.get(0);
        final Person b = people.get(1).at(10.0, 64.0, 0.0);
        people.forEach(person -> person.enter(board));
        tick(people);

        b.transmit = 0.0;
        tick(people);
        assertNull(a.kind(b));
        assertEquals(BLOCK, b.kind(a));
        b.transmit = FAR;
        tick(people);
        assertEquals(BLOCK, a.kind(b));

        // 旁觀者不會被看到，但旁觀者看得到其他旁觀者
        b.spectator = true;
        tick(people);
        assertNull(a.kind(b));
        a.spectator = true;
        a.receiver.changed();
        tick(people);
        assertEquals(BLOCK, a.kind(b));
        a.spectator = false;
        b.spectator = false;
        a.receiver.changed();
        tick(people);
        assertEquals(BLOCK, a.kind(b));

        a.inverted.add(b.uuid);
        a.receiver.changed();
        tick(people);
        assertNull(a.kind(b));
        b.visibleByDefault = false;
        tick(people);
        assertEquals(BLOCK, a.kind(b));

        a.riding.add(b.uuid);
        a.receiver.changed();
        tick(people);
        assertNull(a.kind(b));
    }

    @Test
    void 範圍取兩邊較小的值而且邊界不算() {
        final WaypointBoard board = new WaypointBoard(true);
        final List<Person> people = people(2);
        final Person a = people.get(0);
        final Person b = people.get(1).at(50.0, 0.0, 0.0);
        b.transmit = 50.0;
        people.forEach(person -> person.enter(board));
        tick(people);
        assertNull(a.kind(b));
        b.transmit = 50.01;
        tick(people);
        assertEquals(BLOCK, a.kind(b));
        a.receive = 40.0;
        a.receiver.changed();
        tick(people);
        assertNull(a.kind(b));
    }

    @Test
    void 改變圖示時重新建立連線() {
        final WaypointBoard board = new WaypointBoard(true);
        final List<Person> people = people(2);
        final Person a = people.get(0);
        final Person b = people.get(1).at(10.0, 64.0, 0.0);
        people.forEach(person -> person.enter(board));
        tick(people);
        b.icon = new Waypoint.Icon();
        b.icon.color = java.util.Optional.of(0xFF0000);
        tick(people);
        assertEquals(1, a.packets.size());
        assertEquals("TRACK", String.valueOf((Object)a.packets.getFirst().operation()));
        assertEquals(java.util.Optional.of(0xFF0000), a.screen.get(b.uuid).icon().color);
    }

    @Test
    void 規則關閉時移除全部並在重新啟用後恢復() {
        final WaypointBoard board = new WaypointBoard(true);
        final List<Person> people = people(3);
        people.get(1).at(10.0, 64.0, 0.0);
        people.get(2).at(900.0, 64.0, 0.0);
        people.forEach(person -> person.enter(board));
        tick(people);
        board.setEnabled(false);
        people.forEach(Person::tick);
        people.forEach(person -> assertTrue(person.screen.isEmpty()));
        people.forEach(Person::tick);
        people.forEach(person -> assertTrue(person.packets.isEmpty()));
        board.setEnabled(true);
        people.forEach(Person::tick);
        people.forEach(person -> assertEquals(2, person.screen.size()));
    }

    @Test
    void 離線與換世界後不留下任何人() {
        final WaypointBoard board = new WaypointBoard(true);
        final WaypointBoard other = new WaypointBoard(true);
        final List<Person> people = people(3);
        final Person a = people.get(0);
        final Person b = people.get(1).at(10.0, 64.0, 0.0);
        final Person c = people.get(2).at(20.0, 64.0, 0.0);
        people.forEach(person -> person.enter(board));
        tick(people);

        b.source.leave();
        b.receiver.leave(false);
        assertEquals(2, board.sources().length);
        a.tick();
        assertNull(a.kind(b));
        assertEquals(BLOCK, a.kind(c));

        c.enter(other);
        assertTrue(c.screen.isEmpty(), "換世界時立刻移除舊世界的人");
        a.tick();
        assertTrue(a.screen.isEmpty());
        assertEquals(1, board.sources().length);
        assertEquals(1, other.sources().length);
        // 離開之後發布的狀態不可以讓他重新出現
        b.source.publish(new WaypointState(b.uuid, 0, 0, 0, BlockPos.ZERO, new ChunkPos(0, 0), FAR, false, true, new Waypoint.Icon()));
        assertNull(b.source.state());
    }

    @Test
    void 接收者處理之前就重新登入() {
        final WaypointBoard board = new WaypointBoard(true);
        final List<Person> people = people(2);
        final Person a = people.get(0);
        final Person b = people.get(1).at(10.0, 64.0, 0.0);
        people.forEach(person -> person.enter(board));
        tick(people);
        b.source.leave();
        final Person again = new Person(b.uuid).at(300.0, 64.0, 0.0);
        again.enter(board);
        again.publish();
        a.tick();
        assertEquals(CHUNK, a.kind(again));
        assertEquals(1, a.screen.size());
        // 還沒發布狀態就檢查也不可以留下舊的
        again.source.leave();
        new Person(b.uuid).enter(board);
        a.tick();
        assertTrue(a.screen.isEmpty());
    }

    /** 一次檢查所有配對的原版規則，不管連線的歷史。 */
    private static String expected(final Person receiver, final Person source) {
        if (receiver.inverted.contains(source.uuid) == source.visibleByDefault || source.transmit <= 0.0) {
            return null;
        }
        if (!receiver.spectator && (source.spectator || source.pos.distanceToSqr(receiver.pos) >= Mth.square(Math.min(source.transmit, receiver.receive)))) {
            return null;
        }
        final float dx = (float)(source.pos.x - receiver.pos.x);
        final float dy = (float)(source.pos.y - receiver.pos.y);
        final float dz = (float)(source.pos.z - receiver.pos.z);
        if (Mth.sqrt(dx * dx + dy * dy + dz * dz) > 332.0F) {
            return AZIMUTH;
        }
        return receiver.hasChunk(ChunkPos.containing(BlockPos.containing(source.pos))) ? BLOCK : CHUNK;
    }

    @Test
    void 隨機移動與進出後畫面都符合規則() {
        for (int seed = 0; seed < 20; ++seed) {
            final Random random = new Random(seed);
            final WaypointBoard board = new WaypointBoard(true);
            final List<Person> all = people(16);
            final Set<Person> online = new HashSet<>();
            for (int tick = 0; tick < 600; ++tick) {
                for (int i = 0; i < all.size(); ++i) {
                    Person person = all.get(i);
                    if (!online.contains(person)) {
                        if (random.nextInt(10) == 0) {
                            person = new Person(person.uuid).at(random.nextInt(900) - 450, 64.0, random.nextInt(900) - 450);
                            all.set(i, person);
                            person.enter(board);
                            online.add(person);
                        }
                        continue;
                    }
                    switch (random.nextInt(60)) {
                        case 0 -> {
                            person.source.leave();
                            person.receiver.leave(false);
                            online.remove(person);
                        }
                        case 1 -> person.at(random.nextInt(900) - 450, 64.0, random.nextInt(900) - 450);
                        case 2 -> person.transmit = random.nextBoolean() ? 0.0 : random.nextInt(600);
                        case 3 -> person.receive = random.nextInt(600);
                        case 4 -> person.spectator ^= true;
                        case 5 -> person.visibleByDefault ^= true;
                        case 6 -> person.inverted.add(all.get(random.nextInt(all.size())).uuid);
                        case 7 -> board.setEnabled(random.nextInt(4) != 0);
                        default -> {
                            if (random.nextBoolean()) {
                                person.pos = person.pos.add(random.nextDouble() * 2 - 1, 0.0, random.nextDouble() * 2 - 1);
                            }
                        }
                    }
                    person.receiver.changed();
                }
                online.forEach(Person::publish);
                online.forEach(Person::tick);
                for (final Person receiver : online) {
                    int shown = 0;
                    for (final Person source : online) {
                        if (receiver == source) {
                            continue;
                        }
                        final String kind = receiver.kind(source);
                        final String rule = board.enabled() ? expected(receiver, source) : null;
                        final String where = "seed " + seed + " tick " + tick;
                        assertEquals(rule == null, kind == null, where);
                        if (kind == null) {
                            continue;
                        }
                        ++shown;
                        final BlockPos block = BlockPos.containing(source.pos);
                        switch (kind) {
                            case BLOCK -> assertEquals(block, content(receiver.screen.get(source.uuid), Vec3i.class), where);
                            case CHUNK -> {
                                assertEquals(ChunkPos.containing(block), content(receiver.screen.get(source.uuid), ChunkPos.class), where);
                            }
                            default -> {
                                assertEquals(rule, kind, where);
                                final Vec3 direction = receiver.pos.subtract(source.pos).rotateClockwise90();
                                final float angle = (float)Mth.atan2(direction.z(), direction.x());
                                assertEquals(angle, (float)content(receiver.screen.get(source.uuid), float.class), 0.00873F, where);
                            }
                        }
                    }
                    assertEquals(shown, receiver.screen.size(), "多出已經離線的人");
                }
            }
        }
    }

    /** 只印出數字供比較，不限制時間：測試機的速度不固定。 */
    @Test
    void 兩百人的成本() {
        final int count = 200;
        measure("靜止", count, 200.0, 0.0);
        measure("集中，每 tick 走 0.22 格", count, 100.0, 0.22);
        measure("分散，每 tick 走 0.22 格", count, 20000.0, 0.22);
        measure("規則關閉", count, -1.0, 0.22);
    }

    private static void measure(final String name, final int count, final double spread, final double step) {
        final WaypointBoard board = new WaypointBoard(spread > 0.0);
        final List<Person> people = people(count);
        final Random random = new Random(3);
        final double[] headings = new double[count];
        for (int i = 0; i < count; ++i) {
            people.get(i).at((random.nextDouble() - 0.5) * spread, 64.0, (random.nextDouble() - 0.5) * spread);
            headings[i] = random.nextDouble() * Math.PI * 2;
            people.get(i).enter(board);
        }
        long time = 0L;
        long packets = 0L;
        final int warmup = 400;
        final int ticks = 400;
        for (int tick = 0; tick < warmup + ticks; ++tick) {
            if (tick == warmup) {
                time = 0L;
                packets = -people.stream().mapToLong(person -> person.sentCount).sum();
            }
            for (int i = 0; i < count && step != 0.0; ++i) {
                final Person person = people.get(i);
                person.pos = person.pos.add(Math.cos(headings[i]) * step, 0.0, Math.sin(headings[i]) * step);
                person.receiver.changed();
            }
            final long start = System.nanoTime();
            if (board.enabled()) {
                people.forEach(Person::publish);
            }
            for (final Person person : people) {
                person.packets.clear();
                person.receiver.tick();
            }
            time += System.nanoTime() - start;
        }
        packets += people.stream().mapToLong(person -> person.sentCount).sum();
        System.out.printf("[定位列] %s：全部玩家每 tick 共 %.3f ms，%.1f 個封包%n", name, time / 1.0E6 / ticks, packets / (double)ticks);
    }
}
