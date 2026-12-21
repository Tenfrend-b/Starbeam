package dev.starbeam.platform.bridge;

import dev.starbeam.platform.PlatformHarness;
import dev.starbeam.platform.PlatformHarness.FakeWorld;
import dev.starbeam.platform.PlatformHost;
import dev.starbeam.platform.api.PlatformVerdict;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loopback bridge protocol: in-process {@link PlatformBridge} text/JSON mapping and the real
 * {@link BridgeServer} TCP listener (ephemeral port, loopback only, newline-delimited JSON).
 */
class PlatformBridgeTest {

    private static void write(BufferedWriter out, String line) throws IOException {
        out.write(line);
        out.write('\n');
        out.flush();
    }

    private static String read(BufferedReader in) throws IOException {
        String line = in.readLine();
        assertNotNull(line, "expected a JSON response line before EOF");
        assertTrue(line.startsWith("{") && line.endsWith("}"), "response must be one JSON object: " + line);
        return line;
    }

    @Test
    void inProcessProtocolMapsCommandsToApiAndNeverExposesOracleControl() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            PlatformBridge b = new PlatformBridge(h.api());

            assertTrue(b.execute("ping").contains("\"ok\":true"));
            assertTrue(b.execute("  PING  ").contains("\"type\":\"ping\""));
            assertTrue(b.execute("help").contains("query x y z"));
            assertTrue(b.execute("help").contains("notify x y z"));

            String sealed = b.execute("query 5 5 5");
            assertTrue(sealed.contains("\"verdict\":\"SEALED\""), sealed);
            assertTrue(sealed.contains("\"fresh\":true"), sealed);
            assertTrue(sealed.contains("\"groupSize\":125"), sealed);
            assertTrue(sealed.contains("\"a\":true"), sealed);
            assertTrue(sealed.contains("\"barrier\":false"), sealed);
            assertTrue(sealed.contains("\"allSixHit\":true"), sealed);
            assertTrue(sealed.contains("\"columnHitMask\":63"), sealed);
            assertTrue(sealed.contains("\"reason\":null"), sealed);
            assertTrue(sealed.contains("\"groupsTouching\":[]"), sealed);
            assertTrue(sealed.contains("\"revision\":0"), sealed);
            assertTrue(sealed.contains("\"epoch\":1"), sealed);

            String wall = b.execute("query 2 5 5");
            assertTrue(wall.contains("\"verdict\":\"OPEN\""), wall);
            assertTrue(wall.contains("\"reason\":\"TARGET_NOT_PASSABLE\""), wall);
            assertTrue(wall.contains("\"barrier\":true"), wall);
            assertTrue(wall.contains("\"groupId\":-1"), wall);

            String air = b.execute("query 10 10 10");
            assertTrue(air.contains("\"verdict\":\"OPEN\""), air);
            assertTrue(air.contains("\"reason\":\"NOT_STAR_CLOSED\""), air);
            assertTrue(air.contains("\"a\":false"), air);
            assertTrue(air.contains("\"barrier\":false"), air);

            String outOfDomain = b.execute("query -1 0 0");
            assertTrue(outOfDomain.contains("\"verdict\":\"UNAVAILABLE\""), outOfDomain);
            assertTrue(outOfDomain.contains("\"reason\":\"OUT_OF_DOMAIN\""), outOfDomain);

            String status = b.execute("status");
            assertTrue(status.contains("\"type\":\"status\""), status);
            assertTrue(status.contains("\"status\":\"RUNNING\""), status);
            assertTrue(status.contains("\"quiescent\":true"), status);
            assertTrue(status.contains("\"pending\":0"), status);
            assertTrue(status.contains("\"region\":\"test-region\""), status);
            assertTrue(status.contains("\"world\":\"test-world\""), status);
            assertTrue(status.contains("\"domain\":[32,32,32]"), status);

            String stats = b.execute("stats");
            assertTrue(stats.contains("\"type\":\"stats\""), stats);
            assertTrue(stats.contains("oracle=off"), stats);
            assertTrue(stats.contains("status=RUNNING"), stats);

            String groups = b.execute("groups");
            assertTrue(groups.contains("\"ok\":true"), groups);
            assertTrue(groups.contains("\"count\":1"), groups);
            assertTrue(groups.contains("\"size\":125"), groups);
            assertTrue(groups.contains("\"verdict\":\"SEALED\""), groups);
            assertTrue(groups.contains("\"region\":\"test-region\""), groups);
            assertTrue(groups.contains("\"quiescent\":true"), groups);

            // Errors are JSON and never throw.
            assertTrue(b.execute("frobnicate").contains("\"error\":\"UNKNOWN_COMMAND\""));
            assertTrue(b.execute("query 1 2").contains("\"error\":\"BAD_ARGS\""));
            assertTrue(b.execute("notify 1 2").contains("\"error\":\"BAD_ARGS\""));
            assertTrue(b.execute("query 1 x 2").contains("\"error\":\"BAD_NUMBER\""));
            assertTrue(b.execute("notify 1 2 99999999999999999999").contains("\"error\":\"BAD_NUMBER\""));
            assertTrue(b.execute("   ").contains("\"error\":\"EMPTY_COMMAND\""));
            assertTrue(b.execute(null).contains("\"error\":\"EMPTY_COMMAND\""));

            // notify only records a position: query is PENDING until the adapter ticks/flushes.
            w.setPassable(8, 5, 5, true);
            String notify = b.execute("notify 8 5 5");
            assertTrue(notify.contains("\"ok\":true"), notify);
            assertTrue(notify.contains("\"inDomain\":true"), notify);
            assertTrue(notify.contains("\"pending\":1"), notify);
            assertTrue(notify.contains("\"status\":\"PENDING\""), notify);
            String pending = b.execute("query 5 5 5");
            assertTrue(pending.contains("\"verdict\":\"PENDING\""), pending);
            assertTrue(pending.contains("\"reason\":\"PENDING_BLOCK_CHANGES\""), pending);
            assertTrue(pending.contains("\"fresh\":false"), pending);
            String pendingGroups = b.execute("groups");
            assertTrue(pendingGroups.contains("\"count\":0"), pendingGroups);
            assertTrue(pendingGroups.contains("\"quiescent\":false"), pendingGroups);
            String pendingStatus = b.execute("status");
            assertTrue(pendingStatus.contains("\"status\":\"PENDING\""), pendingStatus);
            assertTrue(pendingStatus.contains("\"pending\":1"), pendingStatus);

            assertTrue(h.flushNow(5000), h.stats());
            String opened = b.execute("query 5 5 5");
            assertTrue(opened.contains("\"verdict\":\"OPEN\""), opened);
            assertTrue(opened.contains("\"reason\":\"NOT_STAR_CLOSED\""), opened);
            assertTrue(opened.contains("\"a\":false"), opened);
            assertTrue(opened.contains("\"groupSize\":0"), opened);
            assertTrue(opened.contains("\"groupsTouching\":["), opened);
            assertFalse(opened.contains("\"groupsTouching\":[]"), opened);
            String openGroups = b.execute("groups");
            assertTrue(openGroups.contains("\"count\":1"), openGroups);
            assertTrue(openGroups.contains("\"size\":120"), openGroups);
            assertTrue(openGroups.contains("\"verdict\":\"OPEN\""), openGroups);

            // Out-of-domain notifications are acknowledged with inDomain=false and ignored by the host.
            String ignored = b.execute("notify 99 0 0");
            assertTrue(ignored.contains("\"ok\":true"), ignored);
            assertTrue(ignored.contains("\"inDomain\":false"), ignored);
            assertTrue(ignored.contains("\"pending\":0"), ignored);
            assertEquals(0, h.pendingCount());

            // Oracle control, resync and lifecycle are in-process only: no such command exists.
            assertTrue(b.execute("oracle 5 5 5").contains("\"error\":\"UNKNOWN_COMMAND\""));
            assertTrue(b.execute("resync").contains("\"error\":\"UNKNOWN_COMMAND\""));
            assertTrue(b.execute("close").contains("\"error\":\"UNKNOWN_COMMAND\""));
            assertTrue(b.execute("register 5 5 5").contains("\"error\":\"UNKNOWN_COMMAND\""));

            // String escaping used by every response.
            assertEquals("\"a\\\"b\\\\c\\n\\t\"", PlatformBridge.str("a\"b\\c\n\t"));
            assertEquals("null", PlatformBridge.str(null));
        } finally {
            h.close();
        }
    }

    @Test
    void tcpBridgeServesNewlineJsonOnLoopbackAndNotificationsDrainOnTick() throws Exception {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        BridgeServer server = new BridgeServer(h.api(), 0);
        try {
            server.start();
            server.start(); // idempotent while running
            assertTrue(server.isRunning());
            int port = server.port();
            assertTrue(port > 0, "ephemeral port must be assigned");
            assertNotNull(server.hostAddress());
            assertTrue(server.hostAddress().startsWith("127."), "must bind loopback, was " + server.hostAddress());
            assertTrue(server.statsLine().contains("bridge=LISTEN"), server.statsLine());

            try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
                socket.setSoTimeout(5000);
                BufferedReader in = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                BufferedWriter out = new BufferedWriter(
                        new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));

                write(out, "ping");
                assertTrue(read(in).contains("\"type\":\"ping\""));

                write(out, "status");
                String status = read(in);
                assertTrue(status.contains("\"status\":\"RUNNING\""), status);

                write(out, "query 5 5 5");
                String sealed = read(in);
                assertTrue(sealed.contains("\"verdict\":\"SEALED\""), sealed);
                assertTrue(sealed.contains("\"groupSize\":125"), sealed);

                write(out, "groups");
                String groups = read(in);
                assertTrue(groups.contains("\"count\":1"), groups);
                assertTrue(groups.contains("\"size\":125"), groups);

                write(out, "bogus");
                assertTrue(read(in).contains("\"error\":\"UNKNOWN_COMMAND\""));

                // Blank lines are ignored; pipelined commands each get one response line.
                write(out, "");
                write(out, "   ");
                write(out, "ping");
                write(out, "query 2 5 5");
                assertTrue(read(in).contains("\"type\":\"ping\""));
                String wall = read(in);
                assertTrue(wall.contains("\"reason\":\"TARGET_NOT_PASSABLE\""), wall);

                // Over-long lines are rejected without losing framing of the following command.
                StringBuilder longLine = new StringBuilder(PlatformBridgeTest.LONG_LINE_CHARS);
                for (int i = 0; i < PlatformBridgeTest.LONG_LINE_CHARS; i++) {
                    longLine.append('a');
                }
                write(out, longLine.toString());
                write(out, "ping");
                String tooLong = read(in);
                assertTrue(tooLong.contains("\"error\":\"LINE_TOO_LONG\""), tooLong);
                assertTrue(read(in).contains("\"type\":\"ping\""));

                // A bridge-mod notification is recorded on the client thread, is PENDING to queries,
                // and is only applied after the adapter's server-thread tick/flush.
                w.setPassable(8, 5, 5, true);
                write(out, "notify 8 5 5");
                String notify = read(in);
                assertTrue(notify.contains("\"ok\":true"), notify);
                assertTrue(notify.contains("\"pending\":1"), notify);
                write(out, "query 5 5 5");
                String pending = read(in);
                assertTrue(pending.contains("\"verdict\":\"PENDING\""), pending);
                assertEquals(PlatformVerdict.PENDING, h.query(5, 5, 5).verdict());

                assertTrue(h.flushNow(5000), h.stats());
                write(out, "query 5 5 5");
                String opened = read(in);
                assertTrue(opened.contains("\"verdict\":\"OPEN\""), opened);
                assertTrue(opened.contains("\"reason\":\"NOT_STAR_CLOSED\""), opened);
                assertTrue(opened.contains("\"a\":false"), opened);
                assertTrue(opened.contains("\"groupsTouching\":["), opened);
                assertFalse(opened.contains("\"groupsTouching\":[]"), opened);
                write(out, "groups");
                String openGroups = read(in);
                assertTrue(openGroups.contains("\"verdict\":\"OPEN\""), openGroups);
                assertTrue(openGroups.contains("\"size\":120"), openGroups);
            }

            // Two concurrent connections are served independently.
            try (Socket a = new Socket(InetAddress.getLoopbackAddress(), port);
                 Socket c = new Socket(InetAddress.getLoopbackAddress(), port)) {
                a.setSoTimeout(5000);
                c.setSoTimeout(5000);
                BufferedWriter ao = new BufferedWriter(
                        new OutputStreamWriter(a.getOutputStream(), StandardCharsets.UTF_8));
                BufferedWriter co = new BufferedWriter(
                        new OutputStreamWriter(c.getOutputStream(), StandardCharsets.UTF_8));
                BufferedReader ar = new BufferedReader(
                        new InputStreamReader(a.getInputStream(), StandardCharsets.UTF_8));
                BufferedReader cr = new BufferedReader(
                        new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
                write(ao, "ping");
                write(co, "status");
                assertTrue(read(ar).contains("\"type\":\"ping\""));
                assertTrue(read(cr).contains("\"type\":\"status\""));
            }

            assertTrue(server.connections() >= 3, "connections=" + server.connections());
            assertTrue(server.commands() >= 14, "commands=" + server.commands());
            assertTrue(server.errors() >= 2, "errors=" + server.errors());
            assertTrue(h.isQuiescent());
            assertEquals(PlatformVerdict.OPEN, h.query(5, 5, 5).verdict());
            assertFalse(h.query(5, 5, 5).isSealed());
        } finally {
            server.close();
            server.close(); // idempotent
            h.close();
        }
        assertFalse(server.isRunning());
    }

    private static final int LONG_LINE_CHARS = BridgeServer.MAX_LINE_CHARS + 300;
}
