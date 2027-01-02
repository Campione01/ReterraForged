package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

/** Each fill writes whole chunks. Only placement reads them, after all fills join. */
public final class TileChannels {
    private static final int SHIFT = 8;
    static final int SIZE = 1 << SHIFT;
    private static final int MASK = SIZE - 1;
    // The low byte says which fields are live. The high byte is the bank slot plus one (slots 0..63).
    private static final int KNOWN = 1, EMPTY = 2, CHORD = 4;
    // VOTED: a wet column knows whether its gravel hangs on a bank. LOCATED: a dry one knows the bounds of its section.
    private static final int VOTED = 8, DRY_RING = 32, SEAL = 64, LOCATED = 128;
    private static final int FRACTION = 3 * SIZE, SLOPES = FRACTION + SIZE;
    private static final int WATER = SIZE, HIGH = 2 * SIZE;
    private final short[] flags;
    private final int[][] segments;
    private final double[][] samples;
    private final RiverCoast.Square[] coast;
    private final AtomicReference<BlockSample> bare = new AtomicReference<>();
    private long bareBytes;

    public TileChannels(int chunks) {
        flags = new short[chunks * SIZE];
        segments = new int[chunks][];
        samples = new double[chunks][];
        coast = new RiverCoast.Square[chunks];
    }

    // A mouth can give the bare sample its own set of river windows. Share
    // one spare between completed batches, then placement. Never wait for it.
    public void takeBare(BlockSample out) {
        out.bare = bare.getAndSet(null);
    }

    public void returnBare(BlockSample out) {
        if (out.bare == null) return;
        bare.compareAndSet(null, out.bare);
        out.bare = null;
    }

    /** A fill and the later placement visit the same cell of the delta. */
    public int coast(int index, FluvialReader r, int x, int z, boolean sediment) {
        int chunk = index >>> SHIFT;
        RiverCoast.Square square = coast[chunk];
        if (square == null) coast[chunk] = square = new RiverCoast.Square();
        return RiverCoast.zone(r, x, z, sediment, square);
    }

    public void mark(int index, FluvialReader r, int x, int z, double base, BlockSample out) {
        // All columns round the end of a chord have one section, and the last one may have left its vote there.
        if (r.rp.softWaters && out.windows != null) ChannelWindow.edges(out).barVote = 0;
        FilterMark.read(r, x, z, base, out, this, index);
        // A wet chord owns no dry bank slot.
        int bits = flags[index];
        if (r.rp.softWaters && (bits & CHORD) != 0 && (bits >>> 8) == 0) {
            int chunk = index >>> SHIFT, i = index & MASK;
            int chord = segments[chunk][i];
            double[] row = samples[chunk];
            if (chord > 0 && row[3 * i + 1] < 1) {
                byte vote = ChannelWindow.edges(out).barVote(r, chord - 1, row[3 * i]);
                if (vote != 0) {
                    flags[index] |= VOTED;
                    segments[chunk][HIGH + i] = vote;
                }
            }
        }
    }

    public double place(int index, FluvialReader r, int x, int z, double base, BlockSample out, boolean snowy, RillPlan rills) {
        return place(index, r, x, z, base, out, snowy, rills, FilterMark.Divide.NONE);
    }

    public double place(int index, FluvialReader r, int x, int z, double base, BlockSample out, boolean snowy, RillPlan rills,
                        FilterMark.Divide divide) {
        return r.sampleForPlacement(x, z, base, out, snowy, rills, this, index, divide);
    }

    // Leave empty chunks at two bytes a column. The hot triple is parameter, distance or ratio, edge.
    private double[] row(int chunk) {
        double[] row = samples[chunk];
        if (row == null) {
            segments[chunk] = new int[3 * SIZE];
            samples[chunk] = row = new double[9 * SIZE];
        }
        return row;
    }

    private void seen(int index, ChannelWindow window) {
        flags[index] |= window.empty() ? KNOWN | EMPTY : KNOWN;
    }

    void fixed(int index, ChannelWindow window, double ratio, BlockSample out) {
        seen(index, window);
        if (ratio >= 1) return;
        int chunk = index >>> SHIFT, i = index & MASK;
        double[] row = row(chunk);
        flags[index] |= CHORD;
        segments[chunk][i] = out.waterSegment + 1;
        row[3 * i] = out.waterParameter;
        row[3 * i + 1] = ratio;
    }

    void keep(int index, ChannelWindow window, RiverChoice choice) {
        seen(index, window);
        if (choice.segment < 0) return;
        int chunk = index >>> SHIFT, i = index & MASK;
        double[] row = row(chunk);
        int chord = choice.segment + 1;
        flags[index] |= CHORD;
        segments[chunk][i] = choice.expansion() ? -chord : chord;
        row[3 * i] = choice.parameter;
        row[3 * i + 1] = choice.ratio;
    }

    // Preserve a different source chord for recesses and any wet expansion still subject to a height veto.
    void bank(int index, int slot, int q, double t, double distance, double edge, double room, double surface, BlockSample out) {
        int chunk = index >>> SHIFT, i = index & MASK, bits = flags[index];
        double[] row = row(chunk);
        if ((bits & CHORD) != 0 && (Math.abs(segments[chunk][i]) != q + 1 || row[3 * i + 1] < 1)) return;
        flags[index] = (short) ((bits & MASK) | ((slot + 1) << 8));
        row[3 * i] = t;
        row[3 * i + 1] = distance;
        row[3 * i + 2] = edge;
        if (room > 0) {
            flags[index] |= LOCATED;
            int at = SLOPES + 5 * i;
            row[at] = room;
            row[at + 1] = surface;
            row[at + 2] = out.highBound;
            row[at + 3] = out.lowBound;
            row[at + 4] = out.sideMost;
            segments[chunk][HIGH + i] = out.highSegment;
        }
    }

    boolean seedBank(int index, FluvialReader r, ChannelWindow window, BlockSample out) {
        int bits = flags[index], slot = (bits >>> 8) - 1;
        if (slot < 0) return false;
        int i = index & MASK;
        double[] row = samples[index >>> SHIFT];
        window.seedBank(r, slot, row[3 * i], row[3 * i + 1], row[3 * i + 2]);
        if ((bits & LOCATED) == 0) return false;
        window.located(slot, row[SLOPES + 5 * i], out);
        return true;
    }

    // A changed ground or a wall needing its own material measures afresh.
    boolean bounds(int index, double surface, BlockSample out) {
        int chunk = index >>> SHIFT, i = index & MASK, at = SLOPES + 5 * i;
        double[] row = samples[chunk];
        if (Double.doubleToRawLongBits(row[at + 1]) != Double.doubleToRawLongBits(surface)) return false;
        out.highSegment = segments[chunk][HIGH + i];
        out.highBound = row[at + 2];
        out.lowBound = row[at + 3];
        out.sideMost = row[at + 4];
        return true;
    }

    boolean known(int index) { return (flags[index] & KNOWN) != 0; }
    boolean empty(int index) { return (flags[index] & EMPTY) != 0; }

    double replay(int index, FluvialReader r, int x, int z, BlockSample out) {
        int bits = flags[index], chunk = index >>> SHIFT, i = index & MASK;
        if ((bits & CHORD) == 0) return r.rp.softWaters ? ChannelWindow.edges(out).choice.begin().ratio : 1;
        int chord = segments[chunk][i];
        double[] row = samples[chunk];
        if (!r.rp.softWaters) {
            out.waterSegment = chord - 1;
            out.waterParameter = row[3 * i];
            out.channelWidth = RiverSection.width(r.v, out.waterSegment, out.waterParameter);
            return row[3 * i + 1];
        }
        // A bank slot has put its distance in the place of the ratio.
        return ChannelWindow.edges(out).choice.replay(r, out, chord, row[3 * i], (bits >>> 8) != 0 ? 1 : row[3 * i + 1],
            (bits & VOTED) == 0 ? 0 : (byte) segments[chunk][HIGH + i]);
    }

    // The four neighbours, lake stencil and winning levels precede the ground test.
    double ring(int index, FluvialReader r, int x, int z, StoredForm.Tile tile, ChannelWindow window, BlockSample out,
                boolean marking) {
        int chunk = index >>> SHIFT, i = index & MASK;
        if (!marking) {
            int bits = flags[index];
            if ((bits & DRY_RING) != 0) return Double.NEGATIVE_INFINITY;
            if ((bits & SEAL) != 0) {
                out.ringSegment = segments[chunk][WATER + i];
                out.ringParameter = samples[chunk][FRACTION + i];
                return r.effectiveLevel(out.ringSegment, out.ringParameter);
            }
        }
        if (out.candidateCount == 0) return Double.NEGATIVE_INFINITY;
        double level = ColumnComposer.ringWater(r, x, z, tile, window.crowded, out, marking ? window : null);
        if (!marking) return level;
        if (level == Double.NEGATIVE_INFINITY) flags[index] |= DRY_RING;
        else if (out.ringSegment >= 0) {
            row(chunk)[FRACTION + i] = out.ringParameter;
            segments[chunk][WATER + i] = out.ringSegment;
            flags[index] |= SEAL;
        }
        return level;
    }

    void reset() {
        Arrays.fill(flags, (short) 0);
        BlockSample spare = bare.getPlain();
        bareBytes = spare == null ? 0 : spare.recycle();
    }

    long bytes() {
        long bytes = 112 + bareBytes + AdaptiveLeaves.arrayBytes(2L * flags.length)
            + 3 * AdaptiveLeaves.arrayBytes(8L * samples.length);
        for (RiverCoast.Square square : coast) if (square != null) bytes += RiverCoast.Square.BYTES;
        for (double[] row : samples) {
            if (row != null) bytes += AdaptiveLeaves.arrayBytes(12L * SIZE) + AdaptiveLeaves.arrayBytes(72L * SIZE);
        }
        return bytes;
    }
}
