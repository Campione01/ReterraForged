package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/**
 * A fill asks the same block for its mark and for the seals of up to four dry neighbours.
 * A vote is the choice before any ground veto. The water seen by a seal can instead be
 * a recess, or be absent because of a bar. Keep those answers separate.
 */
final class SealVotes {
    private static final int SIZE = ChannelWindow.SQUARE * ChannelWindow.SQUARE;
    /** Doubles of a block: the parameter on the chord, its offset before the vote and its ratio after it, the parameter of the seal. */
    private static final int PARAMETER = 0, OUTCOME = 1, SEALED = 2, ROW = 3;
    static final long BYTES = 88 + 2 * AdaptiveLeaves.arrayBytes(4L * SIZE) + AdaptiveLeaves.arrayBytes(8L * ROW * SIZE);
    private final int[] chord = new int[SIZE], water = new int[SIZE];
    private final double[] sample = new double[ROW * SIZE];
    private long projected, picked, answered;

    void clear() { projected = picked = answered = 0; }

    private static int slot(int x, int z) {
        return (x & (ChannelWindow.SQUARE - 1)) + (z & (ChannelWindow.SQUARE - 1)) * ChannelWindow.SQUARE;
    }

    // A raw face may get here first. Reuse the window's exact winner,
    // never its raw wet/dry answer in place of the four-face vote.
    void projected(int x, int z, RiverChoice face, double offset) {
        int i = slot(x, z);
        if (((picked | answered) & 1L << i) != 0) return;
        chord[i] = face.segment + 1;
        sample[ROW * i + PARAMETER] = face.parameter;
        sample[ROW * i + OUTCOME] = offset;
        projected |= 1L << i;
    }

    private RiverChoice shore(FluvialReader r, int x, int z, BlockSample out, ChannelWindow window) {
        int i = slot(x, z);
        RiverEdges edges = ChannelWindow.edges(out);
        RiverChoice choice = edges.choice.begin();
        if ((projected & 1L << i) == 0) window.project(r, x, z, choice);
        else if (chord[i] > 0) choice.projected(r, chord[i] - 1, sample[ROW * i + PARAMETER], sample[ROW * i + OUTCOME]);
        return choice.segment < 0 ? choice : choice.shore(r, x, z, edges, window, out, true, this);
    }

    RiverChoice adjacent(FluvialReader r, int x, int z, BlockSample out, ChannelWindow window) {
        RiverChoice choice = shore(r, x, z, out, window);
        pick(x, z, choice);
        return choice;
    }

    double vote(FluvialReader r, int x, int z, BlockSample out, ChannelWindow window) {
        int i = slot(x, z);
        if ((picked & 1L << i) == 0) return shore(r, x, z, out, window).publish(out);
        RiverChoice choice = ChannelWindow.edges(out).choice;
        if (chord[i] == 0) return choice.begin().ratio;
        return choice.replay(r, out, chord[i], sample[ROW * i + PARAMETER], sample[ROW * i + OUTCOME], (byte) 0);
    }

    boolean remembered(int x, int z) {
        return (answered & 1L << slot(x, z)) != 0;
    }

    boolean wet(int x, int z) { return water[slot(x, z)] >= 0; }

    void remember(int x, int z, int q, double t) {
        int i = slot(x, z);
        water[i] = q;
        sample[ROW * i + SEALED] = t;
        answered |= 1L << i;
    }

    double neighbor(FluvialReader r, int x, int z, BlockSample out) {
        int i = slot(x, z);
        if ((answered & 1L << i) != 0) {
            if (water[i] < 0) return Double.NEGATIVE_INFINITY;
            out.waterSegment = water[i];
            out.waterParameter = sample[ROW * i + SEALED];
            return r.effectiveLevel(out.waterSegment, out.waterParameter);
        }
        RiverChoice choice = RiverChoice.scan(r, x, z, out, false, RingProjections.at(r, out));
        pick(x, z, choice);
        double level = choice.neighbor(r, x, z, out, false);
        remember(x, z, Double.isFinite(level) ? out.waterSegment : -1, out.waterParameter);
        return level;
    }

    // A walk across an attached bar may borrow the choice while answering the seal.
    private void pick(int x, int z, RiverChoice choice) {
        int i = slot(x, z);
        projected &= ~(1L << i);
        chord[i] = choice.expansion() ? ~choice.segment : choice.segment + 1;
        sample[ROW * i + PARAMETER] = choice.parameter;
        sample[ROW * i + OUTCOME] = choice.ratio;
        picked |= 1L << i;
    }
}
