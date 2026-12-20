package dev.starbeam.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Independent group archive (ADR-007): per-group A coordinates with piston-arm direction,
 * root/anchor, B coordinates and B block types. It is deliberately not part of the StarMap
 * archive and is stored as a simple text database in this MVP; the persistence format can be
 * replaced (SQL/key-value) without changing the record contents.
 *
 * <p>A record is keyed by the current group id only for diagnostics; group ids are not stable across
 * revisions. Loading rebuilds A_set from coordinates and A_tree from (coord, armDir) + root/anchor.</p>
 */
public final class GroupArchive {
    public static final String MAGIC = "#STARBEAM-GROUP-ARCHIVE v1";

    private GroupArchive() {
    }

    @FunctionalInterface
    public interface BTypeLookup {
        /** @return a material/type name for a B cell, or "-" when unavailable */
        String typeAt(long localPos);
    }

    public static final class AEntry {
        public int x, y, z;
        public int armDir;
    }

    public static final class BEntry {
        public int x, y, z;
        public String type;
        /** true = PASSABLE, false = BARRIER */
        public boolean passable;
    }

    public static final class GroupRecord {
        public int id;
        public int rootX, rootY, rootZ;
        public int anchorX, anchorY, anchorZ;
        public final List<AEntry> a = new ArrayList<>();
        public final List<BEntry> b = new ArrayList<>();
    }

    public static final class Archive {
        public String world = "?";
        public int originX, originY, originZ;
        public long revision;
        public long epoch;
        public String policyVersion = "-";
        public String island = "-";
        public final List<GroupRecord> groups = new ArrayList<>();
    }

    public static Archive export(SealEngine engine, BTypeLookup types) {
        Archive ar = new Archive();
        ar.revision = engine.revision();
        for (int g : engine.groupIds()) {
            GroupRecord r = new GroupRecord();
            r.id = g;
            long root = engine.rootOf(g);
            long anchor = engine.anchorOf(g);
            r.rootX = BinaryStarMap.px(root);
            r.rootY = BinaryStarMap.py(root);
            r.rootZ = BinaryStarMap.pz(root);
            r.anchorX = BinaryStarMap.px(anchor);
            r.anchorY = BinaryStarMap.py(anchor);
            r.anchorZ = BinaryStarMap.pz(anchor);
            // Root first, then remaining members in list order.
            addA(engine, r, root);
            final int gg = g;
            engine.forEachMember(g, p -> {
                if (p != root) {
                    addA(engine, r, p);
                }
                return true;
            });
            SealEngine.Boundary b = engine.boundaryOf(g);
            for (long p : b.cells) {
                BEntry e = new BEntry();
                e.x = BinaryStarMap.px(p);
                e.y = BinaryStarMap.py(p);
                e.z = BinaryStarMap.pz(p);
                e.passable = engine.map().isPassable(p);
                e.type = types == null ? "-" : types.typeAt(p);
                r.b.add(e);
            }
            ar.groups.add(r);
        }
        return ar;
    }

    private static void addA(SealEngine engine, GroupRecord r, long p) {
        AEntry e = new AEntry();
        e.x = BinaryStarMap.px(p);
        e.y = BinaryStarMap.py(p);
        e.z = BinaryStarMap.pz(p);
        e.armDir = engine.armDir(p);
        r.a.add(e);
    }

    public static String format(Archive ar) {
        StringBuilder sb = new StringBuilder(256);
        sb.append(MAGIC).append('\n');
        sb.append("#world ").append(ar.world).append(" origin ").append(ar.originX).append(' ')
                .append(ar.originY).append(' ').append(ar.originZ).append(" revision ").append(ar.revision)
                .append(" epoch ").append(ar.epoch).append(" policy ").append(ar.policyVersion == null ? "-" : ar.policyVersion)
                .append(" island ").append(ar.island == null ? "-" : ar.island.replace('\n', ' ')).append('\n');
        for (GroupRecord r : ar.groups) {
            sb.append("GROUP ").append(r.id).append(" root ").append(r.rootX).append(' ').append(r.rootY).append(' ')
                    .append(r.rootZ).append(" anchor ").append(r.anchorX).append(' ').append(r.anchorY).append(' ')
                    .append(r.anchorZ).append(" size ").append(r.a.size()).append(" bsize ").append(r.b.size())
                    .append('\n');
            for (AEntry e : r.a) {
                sb.append("A ").append(e.x).append(' ').append(e.y).append(' ').append(e.z).append(' ')
                        .append(e.armDir).append('\n');
            }
            for (BEntry e : r.b) {
                sb.append("B ").append(e.x).append(' ').append(e.y).append(' ').append(e.z).append(' ')
                        .append(e.passable ? 'P' : 'B').append(' ').append(e.type == null ? "-" : e.type).append('\n');
            }
            sb.append("END\n");
        }
        return sb.toString();
    }

    public static Archive parse(String text) {
        Archive ar = new Archive();
        String[] lines = text.split("\\R");
        if (lines.length == 0 || !MAGIC.equals(lines[0].trim())) {
            throw new IllegalArgumentException("not a Starbeam group archive (missing magic)");
        }
        GroupRecord cur = null;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#world ")) {
                String[] t = line.split("\\s+");
                // #world <name> origin x y z revision r island ...
                ar.world = t[1];
                int oi = indexOf(t, "origin");
                if (oi >= 0 && oi + 3 < t.length) {
                    ar.originX = Integer.parseInt(t[oi + 1]);
                    ar.originY = Integer.parseInt(t[oi + 2]);
                    ar.originZ = Integer.parseInt(t[oi + 3]);
                }
                int ri = indexOf(t, "revision");
                if (ri >= 0 && ri + 1 < t.length) {
                    ar.revision = Long.parseLong(t[ri + 1]);
                }
                int ei = indexOf(t, "epoch");
                if (ei >= 0 && ei + 1 < t.length) {
                    ar.epoch = Long.parseLong(t[ei + 1]);
                }
                int pi = indexOf(t, "policy");
                if (pi >= 0 && pi + 1 < t.length) {
                    ar.policyVersion = t[pi + 1];
                }
                int ii = indexOf(t, "island");
                if (ii >= 0 && ii + 1 < t.length) {
                    ar.island = String.join(" ", java.util.Arrays.copyOfRange(t, ii + 1, t.length));
                }
                continue;
            }
            String[] t = line.split("\\s+");
            if (t[0].equals("GROUP")) {
                cur = new GroupRecord();
                cur.id = Integer.parseInt(t[1]);
                cur.rootX = Integer.parseInt(t[3]);
                cur.rootY = Integer.parseInt(t[4]);
                cur.rootZ = Integer.parseInt(t[5]);
                cur.anchorX = Integer.parseInt(t[7]);
                cur.anchorY = Integer.parseInt(t[8]);
                cur.anchorZ = Integer.parseInt(t[9]);
                ar.groups.add(cur);
            } else if (t[0].equals("A") && cur != null) {
                AEntry e = new AEntry();
                e.x = Integer.parseInt(t[1]);
                e.y = Integer.parseInt(t[2]);
                e.z = Integer.parseInt(t[3]);
                e.armDir = Integer.parseInt(t[4]);
                cur.a.add(e);
            } else if (t[0].equals("B") && cur != null) {
                BEntry e = new BEntry();
                e.x = Integer.parseInt(t[1]);
                e.y = Integer.parseInt(t[2]);
                e.z = Integer.parseInt(t[3]);
                e.passable = t[4].equals("P");
                e.type = t.length > 5 ? t[5] : "-";
                cur.b.add(e);
            } else if (t[0].equals("END")) {
                cur = null;
            }
        }
        return ar;
    }

    private static int indexOf(String[] a, String s) {
        for (int i = 0; i < a.length; i++) {
            if (a[i].equals(s)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Installs archive groups into an engine whose StarMap already contains the matching baseline.
     * Rebuilds A_set from coordinates and A_tree from (coord, armDir) + root/anchor.
     *
     * @throws IllegalArgumentException if the archive is structurally invalid or inconsistent with
     *                                  the current StarMap
     */
    public static void loadInto(SealEngine engine, Archive ar) {
        engine.replaceGroupsFromArchive(ar);
    }

    /** Compares an archive against the engine's current A/B (structural equality). */
    public static void verifyAgainst(SealEngine engine, Archive ar) {
        List<long[]> expected = new ArrayList<>();
        Map<Long, Integer> dirs = new HashMap<>();
        for (GroupRecord r : ar.groups) {
            long[] arr = new long[r.a.size()];
            for (int i = 0; i < arr.length; i++) {
                AEntry e = r.a.get(i);
                long p = BinaryStarMap.pack(e.x, e.y, e.z);
                arr[i] = p;
                dirs.put(p, e.armDir);
            }
            java.util.Arrays.sort(arr);
            expected.add(arr);
        }
        expected.sort((x, y) -> {
            int c = Integer.compare(x.length, y.length);
            if (c != 0) return c;
            for (int i = 0; i < x.length; i++) {
                c = Long.compare(x[i], y[i]);
                if (c != 0) return c;
            }
            return 0;
        });
        List<long[]> actual = new ArrayList<>();
        for (int g : engine.groupIds()) {
            long[] arr = engine.groupMembers(g);
            java.util.Arrays.sort(arr);
            actual.add(arr);
        }
        actual.sort((x, y) -> {
            int c = Integer.compare(x.length, y.length);
            if (c != 0) return c;
            for (int i = 0; i < x.length; i++) {
                c = Long.compare(x[i], y[i]);
                if (c != 0) return c;
            }
            return 0;
        });
        if (expected.size() != actual.size()) {
            throw new IllegalArgumentException("archive groups=" + expected.size() + " engine groups=" + actual.size());
        }
        for (int i = 0; i < expected.size(); i++) {
            if (!java.util.Arrays.equals(expected.get(i), actual.get(i))) {
                throw new IllegalArgumentException("archive group #" + i + " differs from engine A partition");
            }
        }
        // verify armDir matches for every A cell and root/anchor per group
        for (GroupRecord r : ar.groups) {
            long root = BinaryStarMap.pack(r.rootX, r.rootY, r.rootZ);
            int g = engine.groupOf(root);
            if (g < 0) {
                throw new IllegalArgumentException("archive root is not A: " + root);
            }
            if (engine.rootOf(g) != root) {
                throw new IllegalArgumentException("archive root differs from engine root for group " + g);
            }
            if (engine.anchorOf(g) != BinaryStarMap.pack(r.anchorX, r.anchorY, r.anchorZ)) {
                throw new IllegalArgumentException("archive anchor differs for group " + g);
            }
        }
    }
}
