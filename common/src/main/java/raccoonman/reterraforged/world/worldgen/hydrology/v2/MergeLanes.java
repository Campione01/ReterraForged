package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Quantizer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

/**
 * Workers and scratch for one merge of {@link PublicationColumns}. They only compute: ranges of its sort and of its union,
 * and the block levels of the next additions. The coordinator places every addition itself, in order.
 */
final class MergeLanes {
    /** Ranges of one pass over all columns. Each is a few milliseconds on a large island. */
    static final int RANGES = 64;
    private static final int DIGITS = 256, PACKET = RANGES * DIGITS / 2, CLAIM = 128;
    /** Width of the strips that a packet is sampled in, as a shift. */
    private static final int STRIP = 5;
    private static final byte FAILED = -1;
    /** A sample with the two inner ones that the reader may add to it. */
    private static final long SAMPLE_BYTES = 2304;
    private static final WetKind[] KINDS = WetKind.values();

    @FunctionalInterface
    interface Range {
        void run(int range, int from, int to);
    }

    /** The columns of the merge in their sorted order. Called from any worker. */
    interface Columns {
        /** Whether the column has no accepted row. */
        boolean addition(int position);
        long key(int position);
        double blocks(int position);
    }

    private final RowParallel rows;
    private final int[] counts = new int[RANGES * DIGITS];
    private final int[] positions = new int[PACKET], solid = new int[PACKET], water = new int[PACKET];
    private final byte[] wet = new byte[PACKET];
    private final BlockSample[] samples;
    private int filled, next;
    private long ready;

    static long bytes(int lanes) {
        return 256 + Lease.array(4L * RANGES * DIGITS) + 3 * Lease.array(4L * PACKET) + Lease.array(PACKET)
            + Lease.array(8L * lanes) + SAMPLE_BYTES * lanes;
    }

    /** Coordinator. The caller has accounted for bytes(lanes). */
    MergeLanes(RowParallel rows, int lanes) {
        this.rows = rows;
        samples = new BlockSample[lanes];
        for (int i = 0; i < lanes; i++) samples[i] = new BlockSample();
    }

    /** Digit counts of all ranges, one block of 256 per range. */
    int[] counts() { return counts; }

    /** Coordinator. Splits 0..size and waits for every range. */
    void ranges(int size, Range body) {
        int length = Math.ceilDiv(size, RANGES);
        rows.forLanes(samples.length, Math.ceilDiv(size, length),
            (lane, range) -> body.run(range, range * length, (int) Math.min(size, (range + 1L) * length)));
    }

    /**
     * Coordinator. The levels of the addition at this position are ready, from here through its following calls. False when
     * the ordered placement has to compute them, which also reports what is wrong with the column.
     */
    boolean levels(Columns columns, int position, int size, FluvialReader reader, Quantizer quantizer) {
        if (next == filled) fill(columns, position, size, reader, quantizer);
        if (positions[next] != position) throw new IllegalStateException("Publication additions are out of order");
        boolean known = wet[next++] != FAILED;
        if (known) ready++;
        return known;
    }

    /** Additions whose levels the workers had ready. */
    long ready() { return ready; }

    int solidTopY() { return solid[next - 1]; }
    int waterTopY() { return water[next - 1]; }
    WetKind wet() { return KINDS[wet[next - 1]]; }

    private void fill(Columns columns, int position, int size, FluvialReader reader, Quantizer quantizer) {
        next = filled = 0;
        for (int i = position; i < size && filled < PACKET; i++) if (columns.addition(i)) positions[filled++] = i;
        int count = filled;
        arrange(columns, count);
        rows.forLanes(samples.length, Math.ceilDiv(count, CLAIM), (lane, task) -> {
            for (int k = task * CLAIM, end = Math.min(count, k + CLAIM); k < end; k++) {
                sample(columns, counts[PACKET + k], reader, quantizer, samples[lane]);
            }
        });
    }

    /**
     * The additions of a packet cross the whole land row by row, with a few columns at each river. Strips from north to south keep a
     * worker beside one water, whose sections it then measures once. The sort is over and has left its counters free: the first half
     * counts the strips, the second one takes the order.
     */
    private void arrange(Columns columns, int count) {
        int west = Integer.MAX_VALUE, east = Integer.MIN_VALUE;
        for (int i = 0; i < count; i++) {
            int x = solid[i] = BlockWindow.x(columns.key(positions[i]));
            west = Math.min(west, x);
            east = Math.max(east, x);
        }
        int shift = STRIP;
        while ((long) east - west >> shift >= PACKET - 1) shift++;
        Arrays.fill(counts, 0, PACKET, 0);
        for (int i = 0; i < count; i++) counts[(int) ((long) solid[i] - west >> shift) + 1]++;
        for (int strip = 1; strip < PACKET; strip++) counts[strip] += counts[strip - 1];
        for (int i = 0; i < count; i++) counts[PACKET + counts[(int) ((long) solid[i] - west >> shift)]++] = i;
    }

    private void sample(Columns columns, int i, FluvialReader reader, Quantizer quantizer, BlockSample sample) {
        long key = columns.key(positions[i]);
        wet[i] = FAILED;
        try {
            reader.sampleWithoutBlockOverrides(BlockWindow.x(key), BlockWindow.z(key), columns.blocks(positions[i]), sample);
            if (!sample.owned || !Double.isFinite(sample.height)) return;
            WetKind kind = BlockCompositionAssembly.wetKind(sample);
            solid[i] = quantizer.solidTopY(sample.height);
            water[i] = kind == WetKind.DRY ? NO_Y : quantizer.waterTopY(sample.water);
            wet[i] = (byte) kind.ordinal();
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException repeated) {
            // The ordered placement computes this column again and meets the same failure in its turn.
        }
    }
}
