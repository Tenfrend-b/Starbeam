package dev.starbeam.standalone;

import dev.starbeam.engine.runtime.SealQueryResult;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * End-to-end self-check of the standalone core (no test framework needed; used by `java -jar ...
 * smoke`). Builds a room, splits/restores it through the tick bridge, round-trips both archive
 * formats, and proves that a deferred edit is never diffed against a stale map (no stale SEALED).
 */
public final class Smoke {
    private Smoke() {
    }

    private static final class Checker {
        final PrintStream out;
        int passed;
        int failed;

        Checker(PrintStream out) {
            this.out = out;
        }

        void check(boolean ok, String what) {
            if (ok) {
                passed++;
                out.println("PASS " + what);
            } else {
                failed++;
                out.println("FAIL " + what);
            }
        }
    }

    /** Runs the smoke scenario; returns true when every check passed. */
    public static boolean run(PrintStream out) {
        Checker c = new Checker(out);
        Path tmp = null;
        VirtualWorld world = VirtualWorld.cube("smoke", 64);
        StandaloneService svc = StandaloneService.singleRegion(world, 64, 5000L, 0L);
        try {
            HeadlessBridge bridge = svc.bridge();
            StandaloneRegion region = svc.region("r0");
            int cx = 32, cy = 32, cz = 32, side = 9;
            int wallX = cx, wallY = cy, wallZ = cz + 4; // centre of the +z wall

            out.println("== standalone smoke: world 64^3, 1 region, room side " + side + " at ("
                    + cx + "," + cy + "," + cz + ") ==");
            c.check(region.quiescent() && bridge.isEmpty(), "fresh region is quiescent with no pending positions");

            // 1. build room (direct batch)
            StandaloneService.DirectReport build = svc.buildRoom(cx, cy, cz, side);
            c.check(build.accepted() && build.toggles == 386 && build.batches == 1,
                    "room build: 386 shell toggles in 1 accepted batch (was toggles=" + build.toggles + ", batches="
                            + build.batches + ")");
            c.check(region.quiescent() && region.engine().aCount() == 343 && region.engine().activeGroups() == 1,
                    "room build: A=343, groups=1");
            SealQueryResult q = svc.queryAt(cx, cy, cz);
            c.check(q instanceof SealQueryResult.Current cur && "SEALED".equals(cur.verdict()) && cur.a()
                            && cur.groupSize() == 343,
                    "query centre -> Current SEALED, group size 343");
            c.check(region.verify().ok(), "engine verify + oracle partition after build: " + region.verify());

            // 2. split the room through the event bridge (place/break pending set + tick)
            c.check(world.isBarrier(wallX, wallY, wallZ), "wall block is barrier before break");
            c.check(svc.eventEdit(wallX, wallY, wallZ, false), "event break accepted by region routing");
            c.check(bridge.pendingSize() == 1 && bridge.nextFlushTick() == 1L,
                    "break enqueues pending position, flush due next tick (pending=" + bridge.pendingSize()
                            + ", due=" + bridge.nextFlushTick() + ")");
            c.check(bridge.tick(), "tick 1 runs the due flush");
            c.check(bridge.isEmpty(), "flush submitted the passable diff; pending set drained");
            int drained = bridge.drain(5000);
            c.check(drained >= 0 && region.quiescent(), "worker applied the batch; region quiescent");
            SealQueryResult open = svc.queryAt(cx, cy, cz);
            c.check(open instanceof SealQueryResult.Current oc && "OPEN".equals(oc.verdict()) && !oc.a(),
                    "query centre after wall break -> Current OPEN (not A): " + describe(open));
            c.check(region.engine().aCount() == 336, "A dropped from 343 to 336 (the 7-cell hole column)");

            // 3. restore the wall through the event bridge
            c.check(svc.eventEdit(wallX, wallY, wallZ, true), "event place accepted by region routing");
            bridge.drain(5000);
            q = svc.queryAt(cx, cy, cz);
            c.check(q instanceof SealQueryResult.Current sc && "SEALED".equals(sc.verdict()) && sc.a()
                            && sc.groupSize() == 343,
                    "query centre after wall restore -> Current SEALED, A=343");
            c.check(region.verify().ok(), "verify after split/restore round trip");

            // 4. archive round trip (group archive + .sbm), after destroying the room
            tmp = Files.createTempDirectory("starbeam-standalone-smoke");
            Path groupsFile = tmp.resolve("groups.tsv");
            Path sbmFile = tmp.resolve("world.sbm");
            String savedG = region.saveGroupArchive(groupsFile);
            String savedS = region.saveSbm(sbmFile);
            c.check(Files.size(groupsFile) > 0 && Files.size(sbmFile) > 0,
                    "archives written: groups.tsv=" + Files.size(groupsFile) + "B world.sbm=" + Files.size(sbmFile) + "B");
            out.println("     " + savedG);
            out.println("     " + savedS);

            StandaloneService.DirectReport destroy = svc.destroyRoom(cx, cy, cz, side);
            c.check(destroy.accepted() && region.engine().aCount() == 0 && region.engine().activeGroups() == 0,
                    "room destroyed directly: A=0 groups=0");
            c.check(svc.queryAt(cx, cy, cz) instanceof SealQueryResult.Current oc2 && "OPEN".equals(oc2.verdict()),
                    "query after destroy -> OPEN");

            String loadedS = region.loadSbm(sbmFile);
            String loadedG = region.loadGroupArchive(groupsFile);
            out.println("     " + loadedS);
            out.println("     " + loadedG);
            c.check(region.quiescent() && region.engine().aCount() == 343 && region.engine().activeGroups() == 1,
                    "sbm + group archive load restored map (A=343, groups=1) and quiescent runtime");
            q = svc.queryAt(cx, cy, cz);
            c.check(q instanceof SealQueryResult.Current rc && "SEALED".equals(rc.verdict()) && rc.groupSize() == 343,
                    "query after archive load -> Current SEALED, group size 343");
            c.check(world.isBarrier(wallX, wallY, wallZ), "virtual world classification re-derived from loaded map");
            c.check(region.verify().ok(), "verify after archive load");

            // 5. deferred edit while the worker is held busy: never diff a stale map, no stale SEALED
            region.pauseWorker();
            c.check(svc.eventEdit(wallX, wallY, wallZ, false), "pause worker; event break wall (world air)");
            c.check(bridge.tick(), "tick: region was quiescent, so the passable diff is accepted and queued");
            c.check(bridge.isEmpty() && !region.quiescent(),
                    "batch accepted but not applied (paused): region non-quiescent, pending drained");
            SealQueryResult during = svc.queryAt(cx, cy, cz);
            c.check(during instanceof SealQueryResult.Pending,
                    "API query while accepted!=applied -> PENDING, never a stale SEALED: " + describe(during));
            c.check(svc.eventEdit(wallX, wallY, wallZ, true),
                    "world wall rebuilt while the stale passable batch is still queued");
            long tickNow = bridge.tickCount();
            c.check(bridge.tick(), "next tick runs the flush, which must defer (region not quiescent)");
            c.check(!bridge.isEmpty() && bridge.pendingSize() == 1 && bridge.deferredTicks() >= 1,
                    "pending position kept (pending=" + bridge.pendingSize() + ", deferredTicks="
                            + bridge.deferredTicks() + "), no diff against stale map");
            c.check(bridge.nextFlushTick() > tickNow, "retry scheduled with a delayed tick (nextFlushTick="
                    + bridge.nextFlushTick() + ", backoff >= 1)");
            c.check(svc.queryAt(cx, cy, cz) instanceof SealQueryResult.Pending,
                    "query stays PENDING while the region is backlogged");
            c.check(region.engine().aCount() == 343, "map still shows the old sealed state until the worker catches up");
            region.resumeWorker();
            bridge.wake();
            int drain2 = bridge.drain(5000);
            c.check(drain2 >= 0 && bridge.isEmpty() && region.quiescent(),
                    "resume + wake + drain finishes the coalesced episode (drainTicks=" + drain2 + ")");
            q = svc.queryAt(cx, cy, cz);
            c.check(q instanceof SealQueryResult.Current fc && "SEALED".equals(fc.verdict()) && fc.groupSize() == 343,
                    "final world is sealed again and the map reflects it: Current SEALED");
            long wallLocal = dev.starbeam.engine.BinaryStarMap.pack(wallX - region.originX(),
                    wallY - region.originY(), wallZ - region.originZ());
            c.check(world.isBarrier(wallX, wallY, wallZ) && region.map().isBarrier(wallLocal),
                    "final world cell and map cell agree (barrier) after the deferred edit");
            c.check(region.verify().ok(), "verify after deferred/coalesced episode (no stale SEALED)");
            c.check(bridge.coalescedSubmits() >= 1,
                    "coalescer recorded at least one deferred/coalesced episode: " + bridge.statsLine());
        } catch (Throwable t) {
            c.failed++;
            out.println("FAIL unexpected exception: " + t);
            t.printStackTrace(out);
        } finally {
            try {
                svc.close();
            } catch (Throwable ignored) {
            }
            if (tmp != null) {
                try (Stream<Path> walk = Files.walk(tmp)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
                } catch (IOException ignored) {
                }
            }
        }
        out.println(String.format(Locale.ROOT, "SMOKE %s: %d passed, %d failed",
                c.failed == 0 ? "PASS" : "FAIL", c.passed, c.failed));
        return c.failed == 0;
    }

    private static String describe(SealQueryResult q) {
        if (q instanceof SealQueryResult.Current cur) {
            return "Current(" + cur.verdict() + ", reason=" + cur.reason() + ", a=" + cur.a() + ")";
        }
        if (q instanceof SealQueryResult.Pending p) {
            return "Pending(" + p.reason() + ", observed=" + p.observedRevision() + ", required="
                    + p.requiredRevision() + ")";
        }
        if (q instanceof SealQueryResult.Unavailable u) {
            return "Unavailable(" + u.reason() + ")";
        }
        return String.valueOf(q);
    }
}
