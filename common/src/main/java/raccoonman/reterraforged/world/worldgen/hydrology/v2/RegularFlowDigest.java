package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * The field stream of {@link RegularFlow#fingerprint} with its records encoded by workers and hashed in order by the
 * coordinator, hence the same digest. The saddle rows end up in the flow's admitted columns under the same two requests.
 */
final class RegularFlowDigest {
    private static final int BLOCK_RECORDS = 1024, BLOCKS_PER_WORKER = 2;
    /** Most nodes whose contacts are one task. */
    private static final int BAND_NODES = 1 << 15;
    private static final int LEAF_BYTES = 101, PORT_BYTES = 28, SADDLE_BYTES = 36;

    @FunctionalInterface private interface Encoder { void put(int record, ByteBuffer out); }

    private final RegularFlow flow;
    private final RowParallel rows;
    private final SolveControl control, worker;
    private final byte[][] blocks;
    private final long mergeBytes;

    /**
     * Coordinator only. The flow must still own its columns. Buffers stay within {@code scratchBytes} of an existing grant,
     * a grant too small for them leaves the work to the flow itself.
     */
    static String of(RegularFlow flow, RowParallel rows, SolveControl control, long scratchBytes) {
        int lanes = Math.min(BLOCKS_PER_WORKER * Math.max(1, rows.threads()), Math.ceilDiv(flow.n, BLOCK_RECORDS));
        int blocks = (int) Math.min(lanes, scratchBytes / 2 / (BLOCK_RECORDS * LEAF_BYTES));
        return blocks == 0 ? flow.fingerprint(control)
            : new RegularFlowDigest(flow, rows, control, blocks, scratchBytes / 2).digest();
    }

    /** At least one block of buffers. {@code mergeBytes} limits the copy of the saddle rows, beyond it they are sorted in place. */
    RegularFlowDigest(RegularFlow flow, RowParallel rows, SolveControl control, int blocks, long mergeBytes) {
        this.flow = flow;
        this.rows = rows;
        this.control = control;
        this.blocks = new byte[blocks][BLOCK_RECORDS * LEAF_BYTES];
        this.mergeBytes = mergeBytes;
        var poll = new RegularPoll(control);
        worker = new SolveControl() {
            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public void check() { poll.check(); }
        };
    }

    String digest() {
        return PreparationFingerprints.digest("adaptive-flow/v1", output -> {
            output.writeInt(flow.profile().coarse());
            output.writeInt(flow.profile().middle());
            output.writeInt(flow.profile().thalweg());
            output.writeInt(flow.n);
            records(output, flow.n, LEAF_BYTES, this::leaf);
            output.writeInt(flow.portCount);
            records(output, flow.portCount, PORT_BYTES, this::port);
            int saddles = saddles();
            output.writeInt(saddles);
            records(output, saddles, SADDLE_BYTES, this::saddle);
        });
    }

    private void records(DataOutputStream output, int count, int bytes, Encoder encoder) throws IOException {
        int parts = Math.ceilDiv(count, BLOCK_RECORDS);
        for (int first = 0; first < parts; first += blocks.length) {
            int start = first, batch = Math.min(blocks.length, parts - first);
            rows.forTasks(batch, b -> {
                worker.check();
                int from = (start + b) * BLOCK_RECORDS, end = Math.min(count, from + BLOCK_RECORDS);
                var out = ByteBuffer.wrap(blocks[b]);
                for (int i = from; i < end; i++) encoder.put(i, out);
            });
            for (int b = 0; b < batch; b++) {
                output.write(blocks[b], 0, bytes * Math.min(BLOCK_RECORDS, count - (start + b) * BLOCK_RECORDS));
            }
        }
    }

    // DataOutputStream writes the canonical bits of a NaN, a buffer would keep its payload.
    private static ByteBuffer putFloat(ByteBuffer out, float value) { return out.putInt(Float.floatToIntBits(value)); }

    private void leaf(int i, ByteBuffer out) {
        var leaf = flow.leaf(i);
        var box = leaf.bounds();
        var coverage = leaf.coverage();
        out.putInt(box.x0()).putInt(box.z0()).putInt(box.x1()).putInt(box.z1());
        out.putInt(leaf.spacing()).putInt(leaf.site().x()).putInt(leaf.site().z());
        out.putLong(coverage.owned()).putLong(coverage.sea()).putLong(coverage.foreign()).putLong(coverage.guard());
        out.put((byte) flow.terminal(i).ordinal()).putLong(flow.outletId(i));
        putFloat(out, flow.elevation(i));
        putFloat(out, flow.spill(i));
        out.putInt(flow.receiver(i)).putInt(flow.flatRank(i)).putLong(flow.exactGeometricArea(i));
        out.putLong(Double.doubleToLongBits(flow.weightedArea(i)));
    }

    private void port(int i, ByteBuffer out) {
        var port = flow.ports().get(i);
        var crossing = port.crossing();
        out.putInt(port.from()).putInt(port.to());
        out.putInt(crossing.fromX()).putInt(crossing.fromZ()).putInt(crossing.toX()).putInt(crossing.toZ());
        putFloat(out, port.passHeight());
    }

    private void saddle(int k, ByteBuffer out) {
        long pair = flow.data.pairs[k];
        int low = (int) (pair >>> 32), high = (int) pair;
        out.putLong(flow.basin[low]).putLong(flow.basin[high]).putLong(flow.nodeKey(low)).putLong(flow.nodeKey(high));
        putFloat(out, flow.data.crests[k]);
    }

    // The lowest contact of every pair of basins. Its order (basins, pass, node keys) is total, so sorting
    // and thinning the bands apart leaves the same rows as one sort over all contacts.
    private int saddles() {
        var data = flow.data;
        int bands = Math.max(Math.ceilDiv(flow.n, BAND_NODES), Math.max(1, Math.min(flow.n, rows.threads())));
        int[] from = new int[bands + 1], end = new int[bands];
        rows.forTasks(bands, b -> from[b + 1] = contacts(b, bands, -1));
        for (int b = 0; b < bands; b++) from[b + 1] = Math.addExact(from[b + 1], from[b]);
        int count = from[bands];
        if (count > data.pairs.length) {
            RegularDrainage.reserveSaddles(flow, count);
            data.pairs = new long[count];
            data.crests = new float[count];
        }
        rows.forTasks(bands, b -> {
            contacts(b, bands, from[b]);
            end[b] = lowest(from[b], from[b + 1], worker);
        });
        int distinct = merge(from, end);
        if (count > 0) RegularDrainage.resumeSaddles(flow);
        return distinct;
    }

    /** Contacts of one band with a higher neighbour in another basin, written from {@code at} on unless that is negative. */
    private int contacts(int band, int bands, int at) {
        var faces = flow.grid.cursor();
        int[] basin = flow.basin;
        int count = 0, last = (int) ((long) flow.n * (band + 1) / bands);
        for (int i = (int) ((long) flow.n * band / bands); i < last; i++) {
            if ((i & 4095) == 0) worker.check();
            if (!flow.owned(i)) continue;
            faces.read(i);
            for (int k = 0; k < faces.size; k++) {
                int j = faces.target[k];
                if (j <= i || basin[i] == basin[j] || !flow.owned(j)) continue;
                float pass = faces.reverse[k] < faces.pass[k] ? faces.reverse[k] : faces.pass[k];
                if (!Float.isFinite(pass)) continue;
                if (at >= 0) {
                    flow.data.pairs[at + count] = basin[i] < basin[j] ? ((long) i << 32) | j : ((long) j << 32) | i;
                    flow.data.crests[at + count] = pass;
                }
                count = Math.incrementExact(count);
            }
        }
        return count;
    }

    private long basins(int k) {
        long pair = flow.data.pairs[k];
        return (long) flow.basin[(int) (pair >>> 32)] << 32 | flow.basin[(int) pair];
    }

    private boolean later(int a, int b) {
        long x = basins(a), y = basins(b);
        return x != y ? x > y : laterContact(a, b);
    }

    private boolean laterContact(int a, int b) {
        float x = flow.data.crests[a], y = flow.data.crests[b];
        if (x != y) return x > y;
        long p = flow.data.pairs[a], q = flow.data.pairs[b];
        int order = Long.compare(flow.nodeKey((int) (p >>> 32)), flow.nodeKey((int) (q >>> 32)));
        return order == 0 ? flow.nodeKey((int) p) > flow.nodeKey((int) q) : order > 0;
    }

    private int lowest(int from, int end, SolveControl control) {
        long[] pairs = flow.data.pairs;
        float[] crests = flow.data.crests;
        RegularSort.heap(end - from, control, (a, b) -> later(from + a, from + b), (a, b) -> {
            long pair = pairs[from + a];
            pairs[from + a] = pairs[from + b];
            pairs[from + b] = pair;
            float crest = crests[from + a];
            crests[from + a] = crests[from + b];
            crests[from + b] = crest;
        });
        int out = from;
        for (int k = from; k < end; k++) {
            if (out > from && basins(k) == basins(out - 1)) continue;
            pairs[out] = pairs[k];
            crests[out++] = crests[k];
        }
        return out;
    }

    /** Coordinator, between two batches. */
    private int merge(int[] from, int[] end) {
        int size = 0;
        int[] next = from.clone();
        long[] heads = new long[end.length];
        for (int b = 0; b < end.length; b++) {
            size += end[b] - from[b];
            if (next[b] < end[b]) heads[b] = basins(next[b]);
        }
        if ((long) size * (Long.BYTES + Float.BYTES) > mergeBytes) {
            for (int b = 1, at = end[0]; b < end.length; at += end[b] - from[b], b++) {
                System.arraycopy(flow.data.pairs, from[b], flow.data.pairs, at, end[b] - from[b]);
                System.arraycopy(flow.data.crests, from[b], flow.data.crests, at, end[b] - from[b]);
            }
            return lowest(0, size, control);
        }
        long[] pairs = new long[size];
        float[] crests = new float[size];
        long last = -1;
        int out = 0;
        for (int step = 0; step < size; step++) {
            if ((step & 16383) == 0) control.check();
            int first = -1;
            for (int b = 0; b < end.length; b++) {
                if (next[b] == end[b]) continue;
                if (first < 0 || heads[b] < heads[first] || heads[b] == heads[first] && laterContact(next[first], next[b])) first = b;
            }
            int k = next[first]++;
            long basins = heads[first];
            if (next[first] < end[first]) heads[first] = basins(next[first]);
            if (basins == last) continue;
            last = basins;
            pairs[out] = flow.data.pairs[k];
            crests[out++] = flow.data.crests[k];
        }
        System.arraycopy(pairs, 0, flow.data.pairs, 0, out);
        System.arraycopy(crests, 0, flow.data.crests, 0, out);
        return out;
    }
}
