package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.BitSet;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** Fit the smooth axis inside an incised bed by translating the whole bend at a constrained station. */
final class CourseFairing {
    private final double[][] stored;
    private final double[] arc, width;
    private final BitSet held;
    private final BitSet incised = new BitSet();
    final double[] x, z;

    CourseFairing(double[][] stored, double[] arc, BitSet held) {
        this.stored = stored;
        this.arc = arc;
        this.held = held;
        width = stored[BASE_WIDTH];
        x = new double[arc.length];
        z = new double[arc.length];
    }

    void start(int i, double px, double pz, boolean high) {
        x[i] = px;
        z[i] = pz;
        if (high) incised.set(i);
    }

    void fit() {
        // A sweep from each end lets nearby corners share the available half width.
        for (int i = incised.nextSetBit(0); i >= 0; i = incised.nextSetBit(i + 1)) translate(i);
        for (int i = incised.length() - 1; i >= 0; i = incised.previousSetBit(i - 1)) translate(i);
    }

    private void translate(int i) {
        if (held.get(i)) return;
        double dx = stored[X][i] - x[i], dz = stored[Z][i] - z[i];
        double shift = Math.sqrt(dx * dx + dz * dz), free = 0.45 * width[i];
        if (shift <= free) return;
        double scale = (shift - free) / shift;
        // A nearby mouth shortens only its own shoulder. Keep the upstream tangent gradual.
        double up = Math.min(6 * width[i], arc[i] - arc[held.previousSetBit(i)]);
        double down = Math.min(6 * width[i], arc[held.nextSetBit(i)] - arc[i]);
        int first = ChannelNetwork.atOrAfter(arc, arc[i] - up);
        int last = ChannelNetwork.atOrBefore(arc, arc[i] + down);
        for (int q = first; q <= last; q++) {
            if (held.get(q)) continue;
            double reach = q < i ? up : down;
            double t = reach > 0 ? (arc[q] - arc[i]) / reach : 0;
            double bell = 1 - t * t, pull = scale * bell * bell * bell;
            x[q] += pull * dx;
            z[q] += pull * dz;
        }
    }
}
