package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;

/**
 * Reader samples of one packet of channel candidates and their cardinal contacts, computed by workers. A sample depends
 * only on its column and the block height below it. The ordered walk still reads every height itself, and takes a sample
 * from here only when its own read returned the same bits; anything else it computes as before.
 */
final class SampleAhead implements AutoCloseable {
    static final int PACKET = 4096;
    /** The candidate, then its contacts in the order of the walk. */
    private static final int POINTS = 5;
    private static final int CLAIM = 64, SLOTS = POINTS * PACKET, WINDOW = 64;
    private static final byte NONE = 0, REJECTED = 1, VALID = 2;

    /** The walk's own sampling and its test for a wet column. Both pure, called from any worker with its own sample. */
    interface Walk {
        boolean sample(int x, int z, double raw, BlockSample out);
        boolean wet(int segment, BlockSample sample);
    }

    private final Walk walk;
    private final SolveControl control;
    private final Thread coordinator = Thread.currentThread();
    private final int[] segments = new int[PACKET], coordinates = new int[2 * PACKET];
    /** Null after withdraw(), like the lanes and all samples then. */
    private PublicationSurvey.HeldHeights heights;
    private Lane[] lanes;
    private byte[] state, landform;
    private double[] raw, height, water, parameter;
    private int[] segment, stream, lake;
    private short[] leaders, member;
    private int count;
    private long taken;

    static long fixedBytes() {
        return 512 + 2 * BlockCompositionAssembly.Lease.array(SLOTS) + 4 * BlockCompositionAssembly.Lease.array(8L * SLOTS)
            + 2 * BlockCompositionAssembly.Lease.array(2L * PACKET)
            + 3 * BlockCompositionAssembly.Lease.array(4L * SLOTS)
            + BlockCompositionAssembly.Lease.array(4L * PACKET) + BlockCompositionAssembly.Lease.array(8L * PACKET);
    }

    /** Two reader samples with their scratch, and the window that lets neighbouring candidates share contacts. */
    static long laneBytes() { return 8192 + BlockCompositionAssembly.Lease.array(2L * WINDOW * WINDOW); }

    /** Null when the survey holds no heights that may be read out of order. */
    static SampleAhead open(PublicationSurvey survey, Walk walk, SolveControl control) {
        var ahead = new SampleAhead(walk, control);
        var heights = survey.heldHeights(fixedBytes(), laneBytes(), ahead::withdraw);
        if (heights == null) return null;
        ahead.hold(heights);
        return ahead;
    }

    private SampleAhead(Walk walk, SolveControl control) {
        this.walk = walk;
        this.control = control;
    }

    private void hold(PublicationSurvey.HeldHeights held) {
        heights = held;
        lanes = new Lane[held.lanes()];
        for (int i = 0; i < lanes.length; i++) lanes[i] = new Lane();
        leaders = new short[PACKET];
        member = new short[PACKET];
        state = new byte[SLOTS];
        landform = new byte[SLOTS];
        raw = new double[SLOTS];
        height = new double[SLOTS];
        water = new double[SLOTS];
        parameter = new double[SLOTS];
        segment = new int[SLOTS];
        stream = new int[SLOTS];
        lake = new int[SLOTS];
    }

    /** Within a request of the ordered walk. The queue stays: the rest of its packet and all later ones are walked in order. */
    private void withdraw() {
        heights = null;
        lanes = null;
        leaders = member = null;
        state = landform = null;
        raw = height = water = parameter = null;
        segment = stream = lake = null;
    }

    boolean withdrawn() { return heights == null; }

    /** Coordinator. Queues the next candidate of the walk. True when the packet is full. */
    boolean add(int q, int x, int z) {
        segments[count] = q;
        coordinates[2 * count] = x;
        coordinates[2 * count + 1] = z;
        return ++count == PACKET;
    }

    int count() { return count; }
    int segment(int candidate) { return segments[candidate]; }
    int x(int candidate) { return coordinates[2 * candidate]; }
    int z(int candidate) { return coordinates[2 * candidate + 1]; }
    void clear() { count = 0; }

    // A column may be a candidate for dozens of segments but has only one sample.
    // Link matching centres before assigning work. A collision just starts another group.
    private int group() {
        var window = lanes[0].window;
        Arrays.fill(window, (short) 0);
        int groups = 0;
        for (int i = 0; i < count; i++) {
            int at = slot(x(i), z(i)), first = window[at] - 1;
            if (first >= 0 && x(first) == x(i) && z(first) == z(i)) {
                member[i] = member[first];
                member[first] = (short) i;
            } else {
                window[at] = (short) (i + 1);
                leaders[groups++] = (short) i;
                member[i] = -1;
            }
        }
        return groups;
    }

    private static int slot(int x, int z) { return (z & WINDOW - 1) * WINDOW + (x & WINDOW - 1); }

    /** Coordinator. Samples the queued candidates. */
    void fill() {
        if (withdrawn()) return;
        Arrays.fill(state, 0, POINTS * count, NONE);
        int size = group();
        heights.rows().forLanes(lanes.length, Math.ceilDiv(size, CLAIM), (lane, task) -> {
            checkTask();
            lanes[lane].sample(task * CLAIM, Math.min(size, (task + 1) * CLAIM));
        });
    }

    /** Coordinator. Whether this point of a candidate (0 itself, 1 to 4 its contacts) was sampled over exactly these blocks. */
    boolean holds(int candidate, int point, double blocks) {
        if (withdrawn()) return false;
        int at = POINTS * (point == 0 ? member[candidate] : candidate) + point;
        return state[at] != NONE && Double.doubleToRawLongBits(raw[at]) == Double.doubleToRawLongBits(blocks);
    }

    /** Coordinator, after holds(). Fills the fields that the walk reads and returns what its own sampling would. */
    boolean take(int candidate, int point, BlockSample out) {
        taken++;
        return load(POINTS * (point == 0 ? member[candidate] : candidate) + point, out);
    }

    private boolean load(int at, BlockSample out) {
        if (state[at] != VALID) return false;
        out.owned = true;
        out.height = height[at];
        out.water = water[at];
        out.geometryParameter = parameter[at];
        out.geometrySegment = segment[at];
        out.stream = stream[at];
        out.lake = lake[at];
        out.landform = landform[at];
        return true;
    }

    /** Within a task. A pause waits for its end, on whichever thread it runs. */
    private void checkTask() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("Profile samples interrupted");
        if (control instanceof LiveSolveControl live) live.checkpoint(false);
        else if (Thread.currentThread() == coordinator) control.check();
    }

    private final class Lane {
        /** Slot, plus one, of the latest sample of this claim at a column. */
        // All 20,480 point slots, plus the empty marker, fit in a signed short.
        private final short[] window = new short[WINDOW * WINDOW];
        private final BlockSample centre = new BlockSample(), contact = new BlockSample();

        Lane() { centre.pointDetail = contact.pointDetail = true; }

        void sample(int from, int to) {
            Arrays.fill(window, (short) 0);
            for (int group = from; group < to; group++) {
                int first = leaders[group], x = x(first), z = z(first);
                boolean valid = point(POINTS * first, x, z, centre);
                // Only this lane owns these links. Leave the centre index for the ordered walk.
                for (int i = first, next; i >= 0; i = next) {
                    next = member[i];
                    member[i] = (short) first;
                    if (!valid || !walk.wet(segments[i], centre)) continue;
                    for (int side = 0; side < 4; side++) {
                        point(POINTS * i + 1 + side, x + ExactProfileAssembly.DX[side], z + ExactProfileAssembly.DZ[side], contact);
                    }
                }
            }
        }

        private boolean point(int at, int x, int z, BlockSample out) {
            int place = slot(x, z), known = window[place] - 1;
            if (known >= 0 && covers(known, x, z)) {
                raw[at] = raw[known];
                state[at] = state[known];
                return load(known, out) && store(at, out);
            }
            double blocks = heights.peek(x, z);
            if (!Double.isFinite(blocks)) return false;
            boolean valid;
            try {
                valid = walk.sample(x, z, blocks, out);
            } catch (CancellationException cancelled) {
                throw cancelled;
            } catch (RuntimeException repeated) {
                // The ordered walk samples this column itself and meets the same failure in its turn.
                return false;
            }
            raw[at] = blocks;
            state[at] = valid ? VALID : REJECTED;
            window[place] = (short) (at + 1);
            return valid && store(at, out);
        }

        private boolean covers(int at, int x, int z) {
            int i = at / POINTS, side = at % POINTS - 1;
            return x(i) + (side < 0 ? 0 : ExactProfileAssembly.DX[side]) == x
                && z(i) + (side < 0 ? 0 : ExactProfileAssembly.DZ[side]) == z;
        }

        private boolean store(int at, BlockSample from) {
            height[at] = from.height;
            water[at] = from.water;
            parameter[at] = from.geometryParameter;
            segment[at] = from.geometrySegment;
            stream[at] = from.stream;
            lake[at] = from.lake;
            landform[at] = from.landform;
            return true;
        }
    }

    @Override public void close() {
        if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
            System.err.println("RTF_SAMPLE_AHEAD withdrawn=" + withdrawn() + " taken=" + taken);
        }
        if (heights != null) heights.close();
    }
}
