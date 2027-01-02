package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.concurrent.CancellationException;

/**
 * Reader samples of one packet of channel candidates and their cardinal contacts, computed by workers. A sample depends
 * only on its column and the block height below it. The ordered walk still reads every height itself, and takes a sample
 * from here only when its own read returned the same bits; anything else it computes as before.
 *
 * On a wide river a column is a candidate of a dozen chords in a row, a packet or more apart. The samples therefore stay in a
 * window of the land until another column needs their place.
 */
final class SampleAhead implements AutoCloseable {
    static final int PACKET = 4096;
    /** The window's side in blocks, and its squares: the columns that one task samples and one {@link ChannelWindow} serves. */
    private static final int SIDE_BITS = 7, SIDE = 1 << SIDE_BITS, SLOTS = SIDE * SIDE, SQUARES = SLOTS / Long.SIZE;
    /** What a slot holds, below the number of the packet that asked for it last. */
    private static final int NONE = 0, REJECTED = 1, VALID = 2, HELD = 3, PACKET_STEP = 4, PACKET_MASK = 0xfc;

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
    /** The columns of a square that the next batch samples, and the squares that have any. */
    private long[] wanted;
    private byte[] busy;
    private int squares;
    private byte[] state, landform;
    /** Which of the columns that share a slot is in it: how many windows it lies from the first candidate, eastwards and above southwards. */
    private int[] tags;
    private double[] raw, height, water, parameter;
    private int[] segment, stream, lake;
    /** The slot of each candidate, or -1 when another one of this packet is there. */
    private short[] places;
    private int originX, originZ;
    private boolean located;
    private int packet, count, found;
    private final BlockSample centre = new BlockSample();
    private long taken;

    /** A reader sample with its scratch. */
    static long laneBytes() { return 16_416; }

    /** The arrays of the window and of the queue. A survey that can spare them samples ahead, any other one walks in order. */
    static long fixedBytes() {
        return 1024 + BlockCompositionAssembly.Lease.array(8L * SQUARES) + BlockCompositionAssembly.Lease.array(SQUARES)
            + 2 * BlockCompositionAssembly.Lease.array(SLOTS) + 4 * BlockCompositionAssembly.Lease.array(4L * SLOTS)
            + 4 * BlockCompositionAssembly.Lease.array(8L * SLOTS) + BlockCompositionAssembly.Lease.array(2L * PACKET)
            + BlockCompositionAssembly.Lease.array(4L * PACKET) + BlockCompositionAssembly.Lease.array(8L * PACKET);
    }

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
        wanted = new long[SQUARES];
        busy = new byte[SQUARES];
        places = new short[PACKET];
        state = new byte[SLOTS];
        landform = new byte[SLOTS];
        tags = new int[SLOTS];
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
        wanted = null;
        busy = null;
        places = null;
        state = landform = null;
        tags = null;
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

    private static int slot(int x, int z) { return (z & SIDE - 1) << SIDE_BITS | x & SIDE - 1; }

    /** The tag of a column, or -1 when it lies too far from the first candidate. No landmass is that wide. */
    private long tag(int x, int z) {
        int east = (x >> SIDE_BITS) - originX, south = (z >> SIDE_BITS) - originZ;
        return east == (short) east && south == (short) south ? Integer.toUnsignedLong(south << 16 | east & 0xffff) : -1;
    }

    /**
     * Coordinator, with no worker running. The slot in which this packet finds the column. One that is not sampled yet joins the next
     * batch. -1 when the slot belongs to another column of the packet: the ordered walk computes this one.
     */
    private int place(int x, int z) {
        long tag = tag(x, z);
        if (tag < 0) return -1;
        int at = slot(x, z), now = state[at];
        boolean same = tags[at] == (int) tag, asked = (now & PACKET_MASK) == packet;
        if (asked && !same) return -1;
        if (same && (asked || (now & HELD) != NONE)) {
            state[at] = (byte) (packet | now & HELD);
            return at;
        }
        tags[at] = (int) tag;
        state[at] = (byte) (packet | NONE);
        int square = (z & SIDE - 1) >> 3 << SIDE_BITS - 3 | (x & SIDE - 1) >> 3;
        if (wanted[square] == 0) busy[squares++] = (byte) square;
        wanted[square] |= 1L << ((z & 7) << 3 | x & 7);
        return at;
    }

    /** Coordinator. Samples the queued candidates, then the contacts of those that are wet. */
    void fill() {
        if (withdrawn() || count == 0) return;
        if (!located) {
            located = true;
            originX = x(0) >> SIDE_BITS;
            originZ = z(0) >> SIDE_BITS;
        }
        packet += PACKET_STEP;
        if (packet > PACKET_MASK) {
            // Number zero stands for every earlier packet.
            for (int i = 0; i < SLOTS; i++) state[i] &= HELD;
            packet = PACKET_STEP;
        }
        for (int i = 0; i < count; i++) places[i] = (short) place(x(i), z(i));
        sample();
        for (int i = 0; i < count; i++) {
            if (places[i] < 0 || !load(places[i], centre) || !walk.wet(segments[i], centre)) continue;
            for (int side = 0; side < 4; side++) place(x(i) + ExactProfileAssembly.DX[side], z(i) + ExactProfileAssembly.DZ[side]);
        }
        sample();
    }

    private void sample() {
        if (squares == 0) return;
        heights.rows().forLanes(lanes.length, squares, (lane, task) -> {
            checkTask();
            lanes[lane].sample(busy[task] & 0xff);
        });
        for (int i = 0; i < squares; i++) wanted[busy[i] & 0xff] = 0;
        squares = 0;
    }

    /** Coordinator. Whether this column was sampled over exactly these blocks. */
    boolean holds(int x, int z, double blocks) {
        if (withdrawn()) return false;
        found = slot(x, z);
        return (state[found] & HELD) != NONE && Integer.toUnsignedLong(tags[found]) == tag(x, z)
            && Double.doubleToRawLongBits(raw[found]) == Double.doubleToRawLongBits(blocks);
    }

    /** Coordinator, right after holds(). Fills the fields that the walk reads and returns what its own sampling would. */
    boolean take(BlockSample out) {
        taken++;
        return load(found, out);
    }

    private boolean load(int at, BlockSample out) {
        if ((state[at] & HELD) != VALID) return false;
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
        private final BlockSample out = new BlockSample();

        Lane() {
            out.pointDetail = true;
        }

        void sample(int square) {
            int corner = square >> SIDE_BITS - 3 << SIDE_BITS + 3 | (square & (SIDE >> 3) - 1) << 3;
            for (long columns = wanted[square]; columns != 0; columns &= columns - 1) {
                int k = Long.numberOfTrailingZeros(columns);
                point(corner + (k >> 3 << SIDE_BITS) + (k & 7));
            }
        }

        private void point(int at) {
            int x = (originX + (short) tags[at] << SIDE_BITS) + (at & SIDE - 1);
            int z = (originZ + (tags[at] >> 16) << SIDE_BITS) + (at >> SIDE_BITS);
            double blocks = heights.peek(x, z);
            if (!Double.isFinite(blocks)) return;
            boolean valid;
            try {
                valid = walk.sample(x, z, blocks, out);
            } catch (CancellationException cancelled) {
                throw cancelled;
            } catch (RuntimeException repeated) {
                // The ordered walk samples this column itself and meets the same failure in its turn.
                return;
            }
            raw[at] = blocks;
            if (valid) {
                height[at] = out.height;
                water[at] = out.water;
                parameter[at] = out.geometryParameter;
                segment[at] = out.geometrySegment;
                stream[at] = out.stream;
                lake[at] = out.lake;
                landform[at] = out.landform;
            }
            state[at] |= (byte) (valid ? VALID : REJECTED);
        }
    }

    @Override public void close() {
        if (Boolean.getBoolean("rtf.fluvial.publicationMetrics")) {
            System.err.println("RTF_SAMPLE_AHEAD withdrawn=" + withdrawn() + " taken=" + taken);
        }
        if (heights != null) heights.close();
    }
}
