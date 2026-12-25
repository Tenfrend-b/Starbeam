package dev.starbeam.engine.brick;

import java.util.Arrays;

/**
 * An exact connectivity signature of one brick: its local air components, whether each
 * component touches the world boundary, and which face ports each component reaches.
 */
final class BrickSummary {
    final int ncomp;
    final boolean[] exterior;
    final PortSet[] ports;

    BrickSummary(int ncomp, boolean[] exterior, PortSet[] ports) {
        this.ncomp = ncomp;
        this.exterior = exterior;
        this.ports = ports;
    }

    static BrickSummary empty() {
        return new BrickSummary(0, new boolean[0], new PortSet[0]);
    }

    boolean equalsSummary(BrickSummary o) {
        if (this == o) {
            return true;
        }
        if (ncomp != o.ncomp || !Arrays.equals(exterior, o.exterior)) {
            return false;
        }
        for (int c = 0; c < ncomp; c++) {
            if (!ports[c].equalsSet(o.ports[c])) {
                return false;
            }
        }
        return true;
    }
}
