package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.AbstractList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveLeaves.arrayBytes;

/** Projects certified interface crossings onto the existing material cells without spending area twice. */
final class AdaptiveMaterialRouting {
    private static final int PROTECTED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED;

    record Transfer(AdaptiveDrainage.Port port, int donor, int receiver, double cubicBlocks) {}

    record Link(int donor, int receiver, int direction, double distance) {}

    /** Coordinator-only deltas. A refused reservation never becomes live. */
    interface Lease {
        Lease NONE = new Lease() {};
        default void reserveRequired(long bytes) {}
        default void allocated(long bytes) {}
        default void retire(long bytes) {}
    }

    // One 88-byte row. The first ten words also form a detached sediment row.
    private static final int LEAVES = 0, START = 1, END = 2, HEIGHTS = 3, OUTLET = 4, AREA = 5, WEIGHT = 6;
    private static final int EDGE = 7, FLAGS = 8, VOLUME = 9, DISTANCE = 10;
    private static final int WORDS = 11, SEDIMENT_WORDS = 10;
    private static final int SHIFT = 8, PAGE = 1 << SHIFT, MASK = PAGE - 1;
    private static final int INDEXED = 1 << 12;
    private final int nodes;
    private Lease lease;
    private SolveControl reservationControl;
    private NodeRanks donors;
    // The row of every donor in the order of their nodes, from index() on.
    private int[] rowOf;
    private long[][] pages;
    private long bytes;
    private int size;
    private int changed;
    private int fallback;

    private AdaptiveMaterialRouting(int nodes, Lease lease) {
        this.nodes = nodes;
        this.lease = lease;
    }

    private static long directoryBytes(int limit) {
        return arrayBytes(Math.multiplyExact(8L, Math.ceilDiv(limit, PAGE)));
    }

    private static long pageBytes(int words, int rows) {
        return arrayBytes(Math.multiplyExact((long) Long.BYTES * words, rows));
    }

    // The directory never grows. Include unused slots up to the end of the last allocated page.
    private static long rowsBytes(int limit, int used, int words) {
        if (used < 0 || used > limit) throw new IllegalArgumentException("invalid material row count");
        if (used == 0) return 0L;
        long slots = pagedRows(limit, used);
        long full = Math.multiplyExact(slots / PAGE, pageBytes(words, PAGE));
        long tail = slots % PAGE == 0 ? 0L : pageBytes(words, (int) (slots % PAGE));
        return Math.addExact(directoryBytes(limit), Math.addExact(full, tail));
    }

    static long projectionBytes(int nodes, int donors) {
        long rows = rowsBytes(nodes, donors, WORDS);
        // The index has two arrays for the nodes. The third one is granted with the pages whose rows it lists.
        return donors == 0 ? 0L : Math.addExact(rows, arrayBytes(0) + arrayBytes(NodeRanks.bytes(nodes))
            + arrayBytes((long) Integer.BYTES * pagedRows(nodes, donors)));
    }

    private static int pagedRows(int limit, int used) { return (int) Math.min(limit, (long) Math.ceilDiv(used, PAGE) * PAGE); }

    static long snapshotBytes(int donors) {
        if (donors < 0) throw new IllegalArgumentException("negative material row count");
        return donors == 0 ? 0L : arrayBytes(Math.multiplyExact(8L, donors));
    }

    static long sedimentBytes(int donors) {
        return rowsBytes(donors, donors, SEDIMENT_WORDS);
    }

    static long sedimentBytes(List<ErosionSolver.PortSediment> sediment) {
        return sedimentBytes(sediment.size());
    }

    long bytes() { return bytes; }
    int size() { return size; }

    void retire() {
        donors = null;
        rowOf = null;
        pages = null;
        size = 0;
        long retired = bytes;
        bytes = 0L;
        var owner = lease;
        lease = Lease.NONE;
        if (retired != 0) owner.retire(retired);
    }

    static AdaptiveMaterialRouting project(AdaptiveDrainage.Snapshot snapshot, AdaptiveDrainage.Source source,
                                           ErosionState state, FlowRouting flow, EpochDrainage.Spill spill, SolveControl control) {
        return project(snapshot, source, state, flow, spill, control, control instanceof Lease owner ? owner : Lease.NONE);
    }

    static AdaptiveMaterialRouting project(AdaptiveDrainage.Snapshot snapshot, AdaptiveDrainage.Source source,
                                           ErosionState state, FlowRouting flow, EpochDrainage.Spill spill, SolveControl control,
                                           Lease lease) {
        return project(snapshot, source, state, flow, spill, control, lease, null);
    }

    static AdaptiveMaterialRouting project(AdaptiveDrainage.Snapshot snapshot, AdaptiveDrainage.Source source,
                                           ErosionState state, FlowRouting flow, EpochDrainage.Spill spill, SolveControl control,
                                           Lease lease, RegularPorts regular) {
        var projection = new AdaptiveMaterialRouting(state.lattice.size, lease);
        if (snapshot.ports().isEmpty()) return projection;
        try {
            if (flow.exitScratch != null) {
                // Charged in the lake bank at admission. A second idle credit would count it twice.
                projection.select(snapshot, source, state, flow, spill, flow.exitScratch, control, regular);
            } else {
                int[] protectedExit = new int[state.lattice.size];
                control.liveWorkspace(protectedExit);
                try {
                    projection.select(snapshot, source, state, flow, spill, protectedExit, control, regular);
                } finally {
                    control.liveWorkspace(null);
                }
            }
            if (regular != null) control.check();
        } catch (RuntimeException | Error failure) {
            projection.retire();
            throw failure;
        }
        // Select against a single, unchanged exact working forest. Every new edge descends and
        // preserves the first protected receiver, so applying the selected edges together is safe.
        for (int row = 0; row < projection.size; row++) {
            int donor = projection.donor(row), receiver = projection.receiver(row);
            if (flow.receiver[donor] != receiver) {
                flow.receiver[donor] = receiver;
                flow.direction[donor] = (byte) projection.direction(row);
                projection.changed++;
            }
        }
        return projection;
    }

    private void select(AdaptiveDrainage.Snapshot snapshot, AdaptiveDrainage.Source source, ErosionState state,
                        FlowRouting flow, EpochDrainage.Spill spill, int[] protectedExit, SolveControl control,
                        RegularPorts regular) {
        if (regular != null) {
            // Borrow the coordinator control only while the regular selector can reserve pages.
            reservationControl = control;
            try {
                fallback = regular.select(this, source, state, flow, spill, protectedExit, control);
            } finally {
                reservationControl = null;
            }
            return;
        }
        // Every unlocked receiver precedes its donor. Every searched endpoint is active,
        // so neither this walk nor find() consumes an unwritten previous lake parent.
        for (int at = 0; at < flow.stackSize; at++) {
            if ((at & 4095) == 0) control.check();
            int node = flow.stack[at];
            protectedExit[node] = locked(state, node) ? node : protectedExit[flow.receiver[node]];
        }
        var columns = LinkColumns.exact(source, null);
        for (var port : snapshot.ports()) {
            control.check();
            Link link = find(snapshot.leaf(port.from()).bounds(), snapshot.leaf(port.to()).bounds(), port.crossing(),
                columns, state, flow, spill, protectedExit);
            if (link == null) {
                fallback++;
                continue;
            }
            append(port, link);
        }
        if (size != 0) index(null);
    }

    /** The nearest admissible link across this crossing, or null. Reads the donors of the rows appended so far. */
    Link find(AdaptiveDrainage.Bounds from, AdaptiveDrainage.Bounds to, AdaptiveDrainage.Crossing crossing, LinkColumns columns,
              ErosionState state, FlowRouting flow, EpochDrainage.Spill spill, int[] protectedExit) {
        var lattice = state.lattice;
        double x = (crossing.fromX() - state.epochOriginX) / lattice.spacing;
        double z = (crossing.fromZ() - state.epochOriginZ) / lattice.spacing;
        int x0 = (int) Math.floor(x), x1 = (int) Math.ceil(x);
        int z0 = (int) Math.floor(z), z1 = (int) Math.ceil(z);
        Link best = null;
        for (int row = Math.max(1, z0); row <= Math.min(lattice.height - 2, z1); row++) {
            double wz = state.epochOriginZ + row * lattice.spacing;
            for (int col = Math.max(1, x0); col <= Math.min(lattice.width - 2, x1); col++) {
                double wx = state.epochOriginX + col * lattice.spacing;
                int donor = row * lattice.width + col, former = flow.receiver[donor];
                if (!contains(from, wx, wz) || locked(state, donor) || former < 0 || locked(state, former)
                    || donors != null && donors.at(donor) != 0) continue;
                for (int dir = 0; dir < lattice.offset.length; dir++) {
                    int receiver = donor + lattice.offset[dir];
                    if (locked(state, receiver) || protectedExit[receiver] != protectedExit[former]
                        || !(spill.at(receiver) < spill.at(donor)) || !(state.z[receiver] < state.z[donor])) continue;
                    double rx = wx + Lattice.DX[dir] * lattice.spacing;
                    double rz = wz + Lattice.DZ[dir] * lattice.spacing;
                    if (!contains(to, rx, rz)) continue;
                    if (!columns.owned(donor, dir, from, to, wx, wz, rx, rz)) continue;
                    double distance = squared(wx - crossing.fromX(), wz - crossing.fromZ())
                        + squared(rx - crossing.toX(), rz - crossing.toZ());
                    if (best == null || distance < best.distance()
                        || distance == best.distance() && (donor < best.donor()
                        || (donor == best.donor() && receiver < best.receiver()))) {
                        best = new Link(donor, receiver, dir, distance);
                    }
                }
            }
        }
        return best;
    }

    /**
     * Geometric upper bound for an interface already identified by the contact compiler.
     * A selected port can spend one interior donor and must reach another interior node
     * without visiting a third leaf. A later epoch can change the crossing, lake and
     * floor locks, heights and protected exits. Keep all possibilities for those tests.
     */
    static boolean potentialDonorPair(AdaptiveDrainage.Leaf a, AdaptiveDrainage.Leaf b,
                                      int originX, int originZ, int width, int height, int spacing) {
        if (a.coverage().owned() == 0 || b.coverage().owned() == 0) return false;
        var left = a.bounds();
        var right = b.bounds();
        // Adjacent disjoint rectangles have a separating side, including a corner contact.
        if (left.x1() == right.x0()) return across(left, right, true, originX, originZ, width, height, spacing);
        if (right.x1() == left.x0()) return across(right, left, true, originX, originZ, width, height, spacing);
        if (left.z1() == right.z0()) return across(left, right, false, originZ, originX, height, width, spacing);
        if (right.z1() == left.z0()) return across(right, left, false, originZ, originX, height, width, spacing);
        return false;
    }

    private static boolean across(AdaptiveDrainage.Bounds a, AdaptiveDrainage.Bounds b, boolean alongX,
                                  int origin, int transverse, int width, int height, int spacing) {
        // Rotate the grid so the step runs left to right. Only one adjacent pair
        // of grid columns can straddle the cut. BASE locks both outer columns.
        long cut = alongX ? a.x1() : a.z1();
        long index = Math.floorDiv(cut - 1 - origin, spacing);
        if (index < 1 || index + 1 > width - 2L) return false;
        long x = origin + index * spacing;
        if (x < (alongX ? a.x0() : a.z0()) || x + spacing >= (alongX ? b.x1() : b.z1())) return false;

        // Inclusive transverse coordinates relative to the lattice origin. Both
        // endpoints are interior, so the intervening points are interior too.
        long last = (height - 2L) * spacing;
        long loA = Math.max(spacing, (long) (alongX ? a.z0() : a.x0()) - transverse);
        long hiA = Math.min(last, (long) (alongX ? a.z1() : a.x1()) - transverse - 1);
        long loB = Math.max(spacing, (long) (alongX ? b.z0() : b.x0()) - transverse);
        long hiB = Math.min(last, (long) (alongX ? b.z1() : b.x1()) - transverse - 1);
        if (onGrid(Math.max(loA, loB), Math.min(hiA, hiB), spacing)) return true;

        // The first k+1 integer samples (0..k) must lie in a, the rest in b.
        // For each diagonal it suffices to constrain the two ends of each interval.
        long k = cut - 1 - x;
        return onGrid(Math.max(loA, loB - k - 1), Math.min(hiA - k, hiB - spacing), spacing)
            || onGrid(Math.max(loA + k, loB + spacing), Math.min(hiA, hiB + k + 1), spacing);
    }

    private static boolean onGrid(long low, long high, int spacing) {
        return low <= high && high / spacing * spacing >= low;
    }

    static boolean locked(ErosionState state, int node) {
        return !state.active(node) || (state.flags[node] & PROTECTED) != 0
            || state.floorRecord != null && state.floorRecord.step(node) != 0;
    }

    private static boolean contains(AdaptiveDrainage.Bounds bounds, double x, double z) {
        return x >= bounds.x0() && x < bounds.x1() && z >= bounds.z0() && z < bounds.z1();
    }

    private static double squared(double x, double z) {
        return x * x + z * z;
    }

    private static long pair(int high, int low) {
        return ((long) high << 32) | Integer.toUnsignedLong(low);
    }

    private static int high(long word) { return (int) (word >>> 32); }

    private void append(AdaptiveDrainage.Port port, Link link) {
        if ((size & MASK) == 0) allocatePage(size);
        donors.add(link.donor());
        writeRow(size, port, link.donor(), link.receiver(), link.direction(), link.distance());
        size++;
    }

    // Finds the row of a donor from here on. Workers have packed rows without entering their donors, null stands for append().
    private void index(RowParallel workers) {
        for (int row = 0; workers != null && row < size; row++) {
            int donor = donor(row);
            if (donors.at(donor) != 0) throw new IllegalStateException("overlapping source leaves in material projection");
            donors.add(donor);
        }
        donors.number();
        int[] rows = new int[pagedRows(nodes, size)];
        if (workers == null) indexPages(rows, 0, size);
        else workers.forTasks(Math.ceilDiv(size, INDEXED), t -> indexPages(rows, t * INDEXED, Math.min(size, (t + 1) * INDEXED)));
        rowOf = rows;
    }

    private void indexPages(int[] rows, int from, int to) {
        for (int row = from; row < to; row++) rows[donors.at(donor(row)) - 1] = row;
    }

    private void allocatePage(int first) {
        int page = first >>> SHIFT;
        // No qualifying donor means no directory, index or pages, even for many terminal ports.
        long required = projectionBytes(nodes, Math.incrementExact(first));
        long delta = required - bytes;
        lease.reserveRequired(delta);
        if (first == 0) {
            donors = new NodeRanks(nodes);
            pages = new long[Math.ceilDiv(nodes, PAGE)][];
        }
        pages[page] = new long[WORDS * Math.min(PAGE, nodes - first)];
        bytes = required;
        lease.allocated(delta);
    }

    void reserveRegularRows(int count) {
        if (size != 0 || pages != null || count <= 0 || count > nodes)
            throw new IllegalStateException("invalid projection reservation");
        int needed = Math.ceilDiv(count, PAGE);
        for (int page = 0; page < needed; page++) {
            reservationControl.check();
            allocatePage(page << SHIFT);
        }
    }

    void packRegularRow(int row, AdaptiveDrainage.Port port, int donor, int receiver, int direction, double distance) {
        writeRow(row, port, donor, receiver, direction, distance);
    }

    /** All rows are packed. The coordinator publishes them, {@code workers} only build the index. */
    void publishRegularRows(int count, RowParallel workers) {
        size = count;
        index(workers);
    }

    private void writeRow(int row, AdaptiveDrainage.Port port, int donor, int receiver, int direction, double distance) {
        int page = row >>> SHIFT;
        var crossing = port.crossing();
        long[] data = pages[page];
        int at = (row & MASK) * WORDS;
        data[at + LEAVES] = pair(port.from(), port.to());
        data[at + START] = pair(crossing.fromX(), crossing.fromZ());
        data[at + END] = pair(crossing.toX(), crossing.toZ());
        data[at + HEIGHTS] = pair(Float.floatToRawIntBits(crossing.elevation()), Float.floatToRawIntBits(port.passHeight()));
        data[at + OUTLET] = port.outletId();
        data[at + AREA] = port.geometricArea();
        data[at + WEIGHT] = Double.doubleToRawLongBits(port.weightedArea());
        data[at + EDGE] = pair(donor, receiver);
        data[at + FLAGS] = pair(crossing.fixed() ? 1 : 0, direction);
        data[at + DISTANCE] = Double.doubleToRawLongBits(distance);
    }

    private static AdaptiveDrainage.Port port(long[] data, int at) {
        long start = data[at + START], end = data[at + END], heights = data[at + HEIGHTS];
        var crossing = new AdaptiveDrainage.Crossing(high(start), (int) start, high(end), (int) end,
            Float.intBitsToFloat(high(heights)), high(data[at + FLAGS]) != 0);
        long leaves = data[at + LEAVES];
        return new AdaptiveDrainage.Port(high(leaves), (int) leaves, crossing, Float.intBitsToFloat((int) heights),
            data[at + OUTLET], data[at + AREA], Double.longBitsToDouble(data[at + WEIGHT]));
    }

    private long word(int row, int field) {
        return pages[Objects.checkIndex(row, size) >>> SHIFT][(row & MASK) * WORDS + field];
    }

    int donor(int row) { return high(word(row, EDGE)); }
    int receiver(int row) { return (int) word(row, EDGE); }
    int direction(int row) { return (int) word(row, FLAGS); }
    double distance(int row) { return Double.longBitsToDouble(word(row, DISTANCE)); }
    private double volume(int row) { return Double.longBitsToDouble(word(row, VOLUME)); }

    private void addVolume(int row, double cubicBlocks) {
        long[] data = pages[row >>> SHIFT];
        int at = (row & MASK) * WORDS + VOLUME;
        data[at] = Double.doubleToRawLongBits(Double.longBitsToDouble(data[at]) + cubicBlocks);
    }

    void transfer(int donor, int receiver, double cubicBlocks) {
        if (rowOf == null || donor < 0 || donor >= nodes) return;
        int at = donors.at(donor);
        if (at == 0) return;
        int row = rowOf[at - 1];
        if (receiver(row) == receiver) addVolume(row, cubicBlocks);
    }

    // The ordered sum preserves exact cancellation and both signs of zero.
    boolean needsSnapshot() { return transported() != 0.0; }

    double[] snapshot(Lease owner) { return snapshot(owner, needsSnapshot()); }

    double[] snapshot(Lease owner, boolean required) {
        return required ? copyVolumes(owner) : null;
    }

    private double[] copyVolumes(Lease owner) {
        long charge = snapshotBytes(size);
        owner.reserveRequired(charge);
        double[] result = new double[size];
        owner.allocated(charge);
        for (int row = 0; row < size; row++) result[row] = volume(row);
        return result;
    }

    static void retireSnapshot(double[] snapshot, Lease owner) {
        if (snapshot != null) owner.retire(snapshotBytes(snapshot.length));
    }

    void zero() {
        for (int row = 0; row < size; row++) addVolume(row, -volume(row));
    }

    void restore(double[] previous) {
        if (previous != null && previous.length != size) throw new IllegalArgumentException("different material row count");
        // Preserve the original two passes and floating-point additions, including signed zero.
        zero();
        if (previous != null) {
            for (int row = 0; row < size; row++) addVolume(row, previous[row]);
        }
    }

    Transfer transfer(int row) {
        return readTransfer(pages, row, volume(row));
    }

    private static Transfer readTransfer(long[][] pages, int row, double volume) {
        long[] data = pages[row >>> SHIFT];
        int at = (row & MASK) * WORDS;
        long edge = data[at + EDGE];
        return new Transfer(port(data, at), high(edge), (int) edge, volume);
    }

    List<Transfer> transfers() {
        if (size == 0) return List.of();
        // The network reads a just-projected, usually empty load. Only nonzero volumes need a copy.
        double[] copy = null;
        for (int row = 0; row < size; row++) {
            if (word(row, VOLUME) != 0L) {
                copy = copyVolumes(Lease.NONE);
                break;
            }
        }
        return Collections.unmodifiableList(new Transfers(pages, size, copy));
    }

    /** Only the immutable fields are read from the shared pages. No flow, donor map or lease escapes. */
    private static final class Transfers extends AbstractList<Transfer> implements RandomAccess {
        private final long[][] pages;
        private final int size;
        private final double[] volumes;

        Transfers(long[][] pages, int size, double[] volumes) {
            this.pages = pages;
            this.size = size;
            this.volumes = volumes;
        }

        @Override public int size() { return size; }

        @Override public Transfer get(int row) {
            Objects.checkIndex(row, size);
            return readTransfer(pages, row, volumes == null ? 0.0 : volumes[row]);
        }
    }

    List<ErosionSolver.PortSediment> sediment(Lease owner) {
        if (size == 0) return List.of();
        long charge = sedimentBytes(size);
        owner.reserveRequired(charge);
        long[][] copy = new long[Math.ceilDiv(size, PAGE)][];
        for (int page = 0; page < copy.length; page++) {
            int rows = Math.min(PAGE, size - (page << SHIFT));
            long[] target = copy[page] = new long[rows * SEDIMENT_WORDS];
            for (int row = 0; row < rows; row++) {
                System.arraycopy(pages[page], row * WORDS, target, row * SEDIMENT_WORDS, SEDIMENT_WORDS);
            }
        }
        owner.allocated(charge);
        return Collections.unmodifiableList(new Sediment(copy, size));
    }

    static void retireSediment(List<ErosionSolver.PortSediment> sediment, Lease owner) {
        if (!sediment.isEmpty()) owner.retire(sedimentBytes(sediment));
    }

    /** The committed result owns compact rows independently of subsequent transport and rollback. */
    private static final class Sediment extends AbstractList<ErosionSolver.PortSediment> implements RandomAccess {
        private final long[][] pages;
        private final int size;

        Sediment(long[][] pages, int size) {
            this.pages = pages;
            this.size = size;
        }

        @Override public int size() { return size; }

        @Override public ErosionSolver.PortSediment get(int row) {
            long[] data = pages[Objects.checkIndex(row, size) >>> SHIFT];
            int at = (row & MASK) * SEDIMENT_WORDS;
            long edge = data[at + EDGE];
            return new ErosionSolver.PortSediment(port(data, at), high(edge), (int) edge,
                Double.longBitsToDouble(data[at + VOLUME]));
        }
    }

    double transported() {
        double sum = 0.0;
        for (int row = 0; row < size; row++) sum += volume(row);
        return sum;
    }

    int changed() { return changed; }
    int fallback() { return fallback; }
}
