package io.github.apple050620312.lightcone.benchmark.loadgen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

@Timeout(60)
class LoadgenTest {
    private static final String STAND = "\"cmd\":\"path\",\"movement\":{\"mode\":\"stand\"}";
    private static final String SQUARE =
        "\"cmd\":\"path\",\"movement\":{\"mode\":\"square\",\"sideBlocks\":2,\"blocksPerTick\":0.25}";

    @TempDir
    Path dir;

    private final FakeServer.Config config = new FakeServer.Config();

    /** 登入到進入遊戲的所有回覆都由假伺服器逐一檢查。 */
    @ParameterizedTest
    @CsvSource({"-1,NORMAL", "-1,SPLIT", "-1,MERGED", "256,NORMAL", "256,SPLIT", "0,MERGED", "20,SPLIT"})
    void joinsAnswersAndLeaves(int threshold, FakeServer.Delivery delivery) throws Exception {
        config.threshold = threshold;
        config.delivery = delivery;
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.join(3, 20);
            FakeServer.Session session = server.sessions.get("b0001");
            assertArrayEquals(new double[] {1, 101, 64, -8, 90, 10}, session.take(session.accepted));
            assertEquals(0x2c, session.take(session.other));
            assertEquals(0x0b, session.take(session.other));

            FakeServer.Out batch = new FakeServer.Out();
            session.frame(batch, 0x2d, o -> o.writeLong(Long.MIN_VALUE + 7));
            session.frame(batch, 0x3e, o -> o.writeInt(-77));
            session.frame(batch, 0x15, o -> o.string("a:b"));
            session.frame(batch, 0x52, o -> o.write(new byte[40]));
            session.frame(batch, 0x6a, o -> o.write(new byte[9]));
            session.deliver(batch);
            assertEquals(Long.MIN_VALUE + 7, session.take(session.keepAlives));
            assertEquals(-77, session.take(session.pongs));
            for (int id : new int[] {0x15, 0x32, 0x32, 0x0c}) {
                assertEquals(id, session.take(session.other));
            }

            assertEquals("3", "" + harness.expectReply("left", harness.send("\"cmd\":\"leave\"")).get("count"));
            harness.quit();
            assertEquals(List.of(), server.errors);
            assertEquals(3, harness.log("join").size());
            assertEquals(3, harness.log("leave").size());
            for (Map<String, Object> row : harness.log("leave")) {
                assertEquals("command", row.get("cause"));
            }
        }
    }

    @Test
    void movesFromTheLatestAnchor() throws Exception {
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.join(1, 0);
            harness.expectReply("path_set", harness.send(SQUARE));
            FakeServer.Session session = server.sessions.get("b0000");
            session.take(session.accepted);
            session.teleport(2, 1000, 70, 2000, 0);
            assertArrayEquals(new double[] {2, 1000, 70, 2000, 45, 5}, session.take(session.accepted));
            session.moves.clear();
            Thread.sleep(2200);
            List<FakeServer.Move> moves = List.copyOf(session.moves);
            assertTrue(moves.size() >= 34, "只有 " + moves.size() + " 個位置");
            int first = 0;
            while (moves.get(first).x() != 1000 || moves.get(first).z() != 2000) {
                first++;
            }
            Movement expected = new Movement(2, 0.25);
            for (int i = first; i < moves.size(); i++) {
                assertEquals(1000 + expected.dx(i - first), moves.get(i).x());
                assertEquals(70, moves.get(i).y());
                assertEquals(2000 + expected.dz(i - first), moves.get(i).z());
            }

            // 相對傳送：X、Z 與角度以目前位置為準，Y 是絕對值
            harness.expectReply("path_set", harness.send(STAND));
            Thread.sleep(200);
            session.teleport(3, -1.5, 80, 2, 0b11101);
            assertArrayEquals(new double[] {3, 998.5, 80, 2002, 90, 10}, session.take(session.accepted));
            Thread.sleep(300);
            FakeServer.Move last = session.moves.getLast();
            assertArrayEquals(new double[] {998.5, 80, 2002}, new double[] {last.x(), last.y(), last.z()});
            harness.quit();
            assertEquals(List.of(), server.errors);
        }
    }

    @Test
    void returnsToConfigurationAndRespawns() throws Exception {
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.join(1, 0);
            FakeServer.Session session = server.sessions.get("b0000");
            for (int round = 0; round < 2; round++) {
                session.take(session.accepted);
                assertEquals(0x2c, session.take(session.other));
                assertEquals(0x0b, session.take(session.other));
                if (round == 0) {
                    session.reconfigure();
                }
            }
            // 換維度之後要重新回報載入完成，單純傳送則不用
            session.teleport(5, 0, 64, 0, 0);
            session.take(session.accepted);
            session.send(0x54, o -> o.write(new byte[30]));
            session.teleport(6, 0, 64, 0, 0);
            assertEquals(6, session.take(session.accepted)[0]);
            assertEquals(0x2c, session.take(session.other));
            assertTrue(session.other.isEmpty());
            harness.quit();
            assertEquals(List.of(), server.errors);
        }
    }

    @Test
    void measuresEveryBucket() throws Exception {
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.join(2, 10);
            Thread alive = keepAlive(server);
            harness.expectReply("path_set", harness.send(STAND));
            int late = harness.measure(0, 300, 1);
            harness.expectError(late, "start_in_past", true);
            int seq = harness.measure(4, 1000, 2);
            harness.expectReply("measuring", seq);
            harness.expectError(harness.send(STAND), "busy", true);
            Map<String, Object> measured = harness.expectReply("measured", seq);
            alive.interrupt();
            assertEquals("4", "" + measured.get("step"));
            assertEquals("4", "" + ((Map<?, ?>) measured.get("lines")).get("rate"));
            double rate = Double.parseDouble("" + measured.get("minMovesPerSec"));
            assertTrue(rate >= 19.5 && rate <= 20.5, "rate " + rate);
            List<Map<String, Object>> rows = harness.log("rate");
            assertEquals(4, rows.size());
            for (int i = 0; i < rows.size(); i++) {
                Map<String, Object> row = rows.get(i);
                assertEquals("" + i / 2, "" + row.get("bucket"));
                assertEquals("b000" + i % 2, row.get("player"));
                assertEquals(5, Double.parseDouble("" + row.get("seconds")), 0.1);
                assertTrue(Integer.parseInt("" + row.get("packetsIn")) >= 3);
                assertTrue(Integer.parseInt("" + row.get("bytesOut")) > 3000);
            }
            harness.quit();
        }
    }

    /** 量測中有人離線時照常量完，離線後不再計入時間。 */
    @Test
    void keepsMeasuringAfterDisconnects() throws Exception {
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.join(4, 0);
            Thread alive = keepAlive(server);
            int seq = harness.measure(0, 700, 1);
            harness.expectReply("measuring", seq);
            Thread.sleep(2700);
            server.sessions.get("b0001").kick("太快");
            Map<String, Object> kicked = harness.expect("player_left");
            assertEquals(List.of("b0001", "kicked", "太快！"),
                List.of(kicked.get("player"), kicked.get("cause"), kicked.get("detail")));
            server.sessions.get("b0002").drop(false);
            assertEquals("connection_lost", harness.expect("player_left").get("cause"));
            server.sessions.get("b0003").drop(true);
            assertEquals("connection_lost", harness.expect("player_left").get("cause"));
            Map<String, Object> measured = harness.expectReply("measured", seq);
            alive.interrupt();
            assertTrue(Double.parseDouble("" + measured.get("minMovesPerSec")) >= 19, "" + measured);
            List<Map<String, Object>> rows = harness.log("rate");
            assertEquals(4, rows.size());
            assertEquals(2, Double.parseDouble("" + rows.get(1).get("seconds")), 0.5);
            assertEquals("1", "" + harness.expectReply("left", harness.send("\"cmd\":\"leave\"")).get("count"));
            harness.quit();
            assertEquals(4, harness.log("leave").size());
        }
    }

    private static Thread keepAlive(FakeServer server) {
        return Thread.ofVirtual().start(() -> {
            try {
                while (true) {
                    Thread.sleep(1000);
                    for (FakeServer.Session session : server.sessions.values()) {
                        try {
                            session.send(0x2d, o -> o.writeLong(1));
                        } catch (java.io.IOException e) {
                            // 測試中刻意斷線的連線
                        }
                    }
                }
            } catch (InterruptedException e) {
                // 測試結束
            }
        });
    }

    @Test
    void quitInterruptsMeasure() throws Exception {
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.join(2, 0);
            int seq = harness.measure(0, 1000, 10);
            harness.expectReply("measuring", seq);
            int quit = harness.send("\"cmd\":\"quit\"");
            harness.expectError(seq, "aborted", true);
            harness.expectReply("bye", quit);
            assertEquals(0, harness.exitCode());
            assertEquals(2, harness.log("leave").size());
            assertTrue(server.sessions.values().stream().allMatch(s -> s.ended));
        }
    }

    @Test
    void quitInterruptsJoin() throws Exception {
        config.fault = FakeServer.Fault.NEVER_ANSWER;
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.expect("ready");
            int join = harness.send("\"cmd\":\"join\",\"count\":500,\"intervalMs\":1000,\"viewDistance\":7");
            Thread.sleep(300);
            int quit = harness.send("\"cmd\":\"quit\"");
            harness.expectError(join, "aborted", true);
            harness.expectReply("bye", quit);
            assertEquals(0, harness.exitCode());
        }
    }

    @Test
    void closingInputActsLikeQuit() throws Exception {
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.join(1, 0);
            harness.closeInput();
            harness.expectReply("bye", 2);
            assertEquals(0, harness.exitCode());
        }
    }

    @Test
    void rejectsCommandsInTheWrongState() throws Exception {
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.expect("ready");
            for (String command : new String[] {STAND, "\"cmd\":\"leave\""}) {
                harness.expectError(harness.send(command), "bad_state", true);
            }
            harness.expectError(harness.measure(0, 1000, 1), "bad_state", true);
            harness.expectError(harness.send("\"cmd\":\"dance\""), "bad_request", true);
            harness.expectReply("bots_ready", joinOne(harness));
            harness.expectReply("left", harness.send("\"cmd\":\"leave\""));
            harness.expectError(harness.send("\"cmd\":\"join\",\"count\":1,\"intervalMs\":0,\"viewDistance\":7"),
                "bad_state", true);
            harness.raw("{\"seq\":3,\"cmd\":\"quit\"}");
            harness.expectError(3, "bad_request", true);
            harness.quit();
        }
    }

    private static int joinOne(Harness harness) throws Exception {
        int seq = harness.send("\"cmd\":\"join\",\"count\":1,\"intervalMs\":0,\"viewDistance\":7");
        harness.expect("joined");
        return seq;
    }

    @Test
    void unreadableCommandIsFatalButStillAcceptsQuit() throws Exception {
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.join(1, 0);
            harness.raw("");
            harness.raw("not json");
            assertEquals("bad_request", harness.expect("fatal").get("code"));
            harness.expectError(harness.send(STAND), "bad_state", true);
            harness.expectReply("bye", harness.send("\"cmd\":\"quit\""));
            assertEquals(2, harness.exitCode());
        }
    }

    @ParameterizedTest
    @EnumSource(value = FakeServer.Fault.class, mode = EnumSource.Mode.EXCLUDE, names = "NONE")
    void reportsFailedJoin(FakeServer.Fault fault) throws Exception {
        config.fault = fault;
        config.faultPlayer = "b0001";
        // 總數要夠多，出錯時才不會已經全部連完
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.expect("ready");
            int seq = harness.send("\"cmd\":\"join\",\"count\":40,\"intervalMs\":100,\"viewDistance\":7");
            Map<String, Object> message = harness.next(20);
            while (List.of("joined", "player_left").contains(message.get("event"))) {
                message = harness.next(20);
            }
            assertEquals("error", message.get("event"));
            assertEquals("" + seq, "" + message.get("seq"));
            assertEquals("join_failed", message.get("code"));
            assertEquals(false, message.get("recoverable"));
            String expected = switch (fault) {
                case NEVER_ANSWER -> "connection_lost：登入逾時";
                case LOGIN_KICK -> "kicked：伺服器已滿";
                case ENCRYPTION -> "client_error：伺服器要求加密";
                case CONFIG_KICK -> "kicked：設定階段踢出";
                case CONFIG_TRANSFER -> "client_error：不接受轉移";
                default -> "b0001";
            };
            assertTrue(message.get("message").toString().contains(expected), "" + message);
            harness.expectError(harness.send(STAND), "bad_state", true);
            int quit = harness.send("\"cmd\":\"quit\"");
            Map<String, Object> reply = harness.next(20);
            while (!"bye".equals(reply.get("event"))) {
                reply = harness.next(20);
            }
            assertEquals("" + quit, "" + reply.get("seq"));
        }
    }

    @Test
    void reportsRefusedConnection() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        try (Harness harness = new Harness(dir, port, Harness.FAST)) {
            harness.expect("ready");
            harness.expectError(harness.send("\"cmd\":\"join\",\"count\":1,\"intervalMs\":0,\"viewDistance\":7"),
                "join_failed", false);
            harness.quit();
        }
    }

    @Test
    void silentServerCountsAsLostConnection() throws Exception {
        try (FakeServer server = new FakeServer(config); Harness harness = new Harness(dir, server.port(), Harness.FAST)) {
            harness.join(1, 0);
            Map<String, Object> left = harness.expect("player_left");
            assertEquals("connection_lost", left.get("cause"));
            assertTrue(left.get("detail").toString().contains("沒有收到"));
            harness.quit();
        }
    }

    @Test
    void refusesToStartWithoutConnecting() throws Exception {
        String[] args = {"--host", "192.0.2.1", "--port", "25565", "--run-dir", dir.toString(), "--run-id", "001_A_x",
            "--t0-unix-ms", "0"};
        assertFatal(args, "bad_request");
        args[1] = "127.0.0.1";
        Files.writeString(dir.resolve("loadgen.ndjson"), "existing");
        assertFatal(args, "io_error");
        assertEquals("existing", Files.readString(dir.resolve("loadgen.ndjson")));
    }

    private static void assertFatal(String[] args, String code) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertEquals(2, Main.run(args, new ByteArrayInputStream(new byte[0]), out, Harness.FAST));
        String[] lines = out.toString(StandardCharsets.UTF_8).split("\n");
        assertEquals(1, lines.length);
        Map<?, ?> event = (Map<?, ?>) Json.parse(lines[0]);
        assertEquals("fatal", event.get("event"));
        assertEquals(code, event.get("code"));
    }
}
