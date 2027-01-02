package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Carries the same two banks along a solved outlet. The window belongs to one writer. */
final class MouthBanks {
    private static final int SIZE = 32;
    static final double PACE = 1.85;
    static final long BYTES = 96 + AdaptiveLeaves.arrayBytes(4 * SIZE) + 2 * AdaptiveLeaves.arrayBytes(8 * SIZE);
    private final int[] station = new int[SIZE];
    private final double[] left = new double[SIZE], right = new double[SIZE];
    private final double width, key, origin;

    MouthBanks(FluvialReader r, int stream, double width) {
        this(r.v, r.v.start[stream], width, r.arcAt[r.v.start[stream + 1] - 1]);
    }

    MouthBanks(ChannelVectors v, int head, double width, double origin) {
        this.key = RiverEdges.key(v, head);
        this.width = width;
        this.origin = origin;
        java.util.Arrays.fill(station, Integer.MIN_VALUE);
    }

    private int at(int arc) {
        int i = arc & (SIZE - 1);
        if (station[i] != arc) {
            left[i] = RiverEdges.swing(false, arc, key, width);
            right[i] = RiverEdges.swing(true, arc, key, width);
            station[i] = arc;
        }
        return i;
    }

    double swing(boolean positive, double along) {
        // A short distributary spans only a few widths. Carry the phases through the
        // fork, then spend the full excursion before the arm disappears into the sea.
        double arc = origin + PACE * along;
        int k = (int) Math.floor(arc);
        double[] side = positive ? right : left;
        double a = side[at(k)];
        return a + (arc - k) * (side[at(k + 1)] - a);
    }

    double wall(boolean positive, double along) {
        double limit = RiverEdges.amplitude(width);
        return limit == 0 ? 0 : swing(positive, along) / limit;
    }
}
