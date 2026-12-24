package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Crossing;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Port;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Profile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Saddle;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

/** One regular surface revision. Node ordinals index this layout only, spatial keys survive refinement. */
final class RegularFlow extends AdaptiveDrainage.Snapshot {
    RegularDrainage.Publication publication;
    /** Only a caller-retained snapshot pins a second set of columns. The
     * three integer work columns have disjoint uses at the phase barriers.
     * A flow that the solve hands on gives columns back, {@link #restore} makes them again. */
    static final class Storage {
        final RegularGrid.Layout mesh;
        private final int capacity, controls;
        private final HeapRegions regions;
        RegularFaces faces;
        float[] height, level;
        double[] weight;
        long[] area;
        int[] basin, rank, recv, order, selected, portNodes;
        /** Survives the epochs of one solve, like the columns. */
        final LinkColumns.Known links = new LinkColumns.Known();
        /** Of the domain's own source, null if it has none. */
        final CoverageProbes probes;
        long[] pairs = new long[0];
        float[] crests = new float[0];

        Storage(RegularGrid g) {
            mesh = new RegularGrid.Layout(g);
            probes = g.input.coverage();
            capacity = g.capacity;
            controls = g.st.lattice.size;
            regions = g.st.regions;
            restore(g.st.epochColumns);
        }

        /** Makes every column that is missing. The faces take theirs from the step columns when these lend them. */
        void restore(EpochColumns lender) {
            if (basin == null) basin = new int[capacity];
            if (recv == null) recv = new int[capacity];
            if (faces != null) return;
            height = new float[capacity];
            level = new float[capacity];
            weight = new double[capacity];
            area = new long[capacity];
            rank = new int[capacity];
            order = new int[capacity];
            selected = new int[capacity];
            portNodes = new int[capacity];
            faces = new RegularFaces(mesh, controls, rank, basin, selected, lender);
        }

        static long payload(RegularGrid g) {
            return payload(g.cells, g.capacity, g.width, g.height, g.st.lattice.size, g.st.regions);
        }

        static long payload(int cells, int capacity, int width, int height, int lattice, HeapRegions regions) {
            return RegularGrid.Layout.bytes(cells, capacity, width, height, regions) + 2 * regions.bytes(4L * capacity)
                + facesPayload(cells, capacity, lattice, regions) + LinkColumns.Known.PAYLOAD_BYTES;
        }

        /** Bytes of the faces and their columns, which a flow gives back once it keeps only its routes. */
        static long facesPayload(int cells, int capacity, int lattice, HeapRegions regions) {
            // Of the supports six columns with four bytes and two with eight, and the three of the faces.
            return 6 * regions.bytes(4L * capacity) + 2 * regions.bytes(8L * capacity) + regions.bytes(4L * lattice)
                + regions.bytes(lattice) + regions.bytes(4L * cells) + RegularFaces.TABLE_PAYLOAD;
        }

        /** Bytes of the columns that exist. The three that the step columns lend to the faces count here. */
        long payload() {
            return mesh.retainedPayloadBytes() + 2 * regions.bytes(4L * capacity) + facesPayload(mesh.owners.length, capacity, controls, regions)
                - missing() + LinkColumns.Known.PAYLOAD_BYTES + saddleBytes(pairs.length);
        }

        /** Bytes of the columns that a flow has given back and that {@link #restore} makes again. */
        long missing() {
            long column = regions.bytes(4L * capacity);
            return (basin == null ? column : 0L) + (recv == null ? column : 0L)
                + (faces == null ? facesPayload(mesh.owners.length, capacity, controls, regions) : 0L);
        }

        /** Bytes of the two columns of so many saddles. */
        long saddleBytes(int count) { return regions.bytes(8L * count) + regions.bytes(4L * count); }
    }

    final Storage data;
    final RegularGrid.Layout mesh;
    final int n;
    float[] height, level;
    double[] weight;
    long[] area;
    int[] basin, rank, recv, order, selected, portNodes;
    RegularFaces grid;
    int portCount, unresolved, reused, global;
    private final List<Port> ports = new Ports();
    private int saddles = -1;
    /** First node of each part of the layout, and the node count behind them. See {@link #cutStrips}. */
    int[] strips;
    /** As {@link EpochDrainage#spreading}, so that both flows of an epoch take the same links. */
    final ErosionParameters spreading;
    private RegularAccumulation donors;
    private boolean ordered;
    private int uncovered = Integer.MAX_VALUE;
    // The published flow lists its nodes of at least the channel area at the start of the idle selected column.
    private double channelArea = Double.NaN;
    private int channels;
    private static final int BANDS_PER_WORKER = 4, STRIP_NODES = 4096;
    static final int MAX_BANDS = 64;

    RegularFlow(EpochKey key, Storage storage) {
        super(key);
        data = storage;
        mesh = data.mesh;
        grid = data.faces;
        spreading = mesh.grid.material.spreading;
        n = mesh.n;
        height = data.height;
        level = data.level;
        weight = data.weight;
        area = data.area;
        basin = data.basin;
        rank = data.rank;
        recv = data.recv;
        order = data.order;
        selected = data.selected;
        portNodes = data.portNodes;
    }

    /** Bands of a pass whose items differ in cost. A worker that starts late or meets the dear items holds up a small one. */
    static int bands(int workers) { return workers <= 1 ? 1 : Math.min(MAX_BANDS, BANDS_PER_WORKER * workers); }

    /** Coordinator only. One task per item of 0 to count, between two checks of the control. */
    void forTasks(RowParallel rows, int count, java.util.function.IntConsumer task) {
        mesh.grid.control.check();
        rows.forTasks(count, task);
        mesh.grid.control.check();
    }

    /** As {@link #forTasks} for several steps over the strips. */
    void inSteps(RowParallel rows, int steps, StripSteps.Step task) {
        mesh.grid.control.check();
        StripSteps.run(rows, strips.length - 1, steps, task);
        mesh.grid.control.check();
    }

    // Each part is whole rows of the widest support, so faces and receivers lead into the same part or one beside it.
    private int[] cutStrips() {
        int wanted = Math.clamp(n / STRIP_NODES, 1, bands(mesh.grid.workers())), count = 0;
        long strip = (long) mesh.width * (mesh.step / mesh.s);
        int[] from = new int[wanted + 1];
        for (int t = 1; t < wanted; t++) {
            int at = LakeEvolution.edge(n, t, wanted);
            if (at <= from[count]) continue;
            long row = mesh.origin[at - 1] / strip;
            int hi = n;
            while (at < hi) {
                int middle = (at + hi) >>> 1;
                if (mesh.origin[middle] / strip == row) at = middle + 1;
                else hi = middle;
            }
            if (at < n) from[++count] = at;
        }
        from[++count] = n;
        return Arrays.copyOf(from, count + 1);
    }

    /**
     * Gives back every column except the receivers and the basins. From now on only these, the layout and the number of ports
     * can be read, here and in the storage, until the storage routes again.
     */
    void keepRoutes() {
        height = data.height = level = data.level = null;
        weight = data.weight = null;
        area = data.area = null;
        rank = data.rank = order = data.order = selected = data.selected = portNodes = data.portNodes = null;
        grid = data.faces = null;
    }

    /** As {@link #keepRoutes}, and the receivers and the basins go too: nodes, keys, ownership and coverage stay. */
    void keepLayout() {
        keepRoutes();
        basin = data.basin = recv = data.recv = null;
    }

    @Override long retainedFlowBytes() { return data.payload() + 8192; }
    long retainedPayloadBytes() { return data.payload(); }

    @Override public Profile profile() { return mesh.domain.profile(); }
    @Override public Bounds bounds() { return mesh.domain.bounds(); }
    @Override public Coverage coverage() { return mesh.coverage; }
    @Override public int sampledNodeCount() { return mesh.samples; }
    @Override int activeSlot(int node) { return node; }
    int slot(long key) { return mesh.slot(key); }

    @Override void corridorSources(double threshold, SolveControl control, CorridorSource sink) {
        corridorSources(threshold, java.util.Set.of(), control, sink);
    }

    /**
     * Visits, in node order, every node with a receiver that has at least the threshold of weighted area or owns one
     * of the given reaches. Coordinator only: the reaches below the threshold borrow the column behind the channels.
     */
    void corridorSources(double threshold, java.util.Set<Long> reaches, SolveControl control, CorridorSource sink) {
        if (threshold != channelArea) {
            for (int i = 0; i < n; i++) {
                if ((i & 1023) == 0) control.check();
                if (recv[i] >= 0 && (weight[i] >= threshold || !reaches.isEmpty() && reaches.contains(nodeKey(i)))) sink.add(i, recv[i]);
            }
            return;
        }
        control.check();
        // A key names one node, and none of these is a channel. Both lists together fit the column.
        int end = channels;
        for (long key : reaches) {
            int i = mesh.slot(key);
            if (i >= 0 && recv[i] >= 0 && weight[i] < threshold) selected[end++] = i;
        }
        Arrays.sort(selected, channels, end);
        for (int a = 0, b = channels; a < channels || b < end; ) {
            if ((a + b - channels & 1023) == 1023) control.check();
            int i = b == end || a < channels && selected[a] < selected[b] ? selected[a++] : selected[b++];
            sink.add(i, recv[i]);
        }
    }

    /** How many nodes have at least the threshold of weighted area, or zero where the flow keeps no list for it. */
    int channels(double threshold) { return threshold == channelArea ? channels : 0; }

    @Override AdaptiveLeaves.FrozenView frozenLeaves() {
        throw new IllegalStateException("regular coverage cannot be encoded as native adaptive leaf ordinals");
    }

    @Override public Leaf leaf(int i) { return mesh.leaf(i); }
    @Override public List<Port> ports() { return ports; }
    @Override public long outletId(int i) { return basin[i]; }
    @Override public float elevation(int i) { return height[i]; }
    /** {@link EpochDrainage#crossesLake} between single nodes of the lattice, false where one of them is a wider support. */
    boolean crossesLake(int i, int j) {
        if (mesh.span(i) != 1 || mesh.span(j) != 1) return false;
        int node = mesh.anchor(i), way = mesh.anchor(j) - node, direction = 1;
        while (direction < 8 && mesh.grid.st.lattice.offset[direction] != way) direction += 2;
        return direction < 8 && mesh.grid.material.crossesLake(node, direction);
    }

    @Override public long exactGeometricArea(int i) { return area[i]; }
    @Override public int nodeCount() { return n; }
    @Override public long nodeKey(int i) { return mesh.key(i); }
    @Override public double x(int i) { return mesh.x(i); }
    @Override public double z(int i) { return mesh.z(i); }
    @Override public double ownedArea(int i) { return mesh.land(i); }
    @Override public boolean owned(int i) { return mesh.owned(i); }
    @Override public int receiver(int i) { return recv[i]; }
    @Override public Terminal terminal(int i) { return mesh.terminal(i); }
    @Override public long basinKey(int i) { return basin[i]; }
    @Override public float spill(int i) { return level[i]; }
    @Override public int flatRank(int i) { return rank[i]; }
    @Override public double geometricArea(int i) { return area[i]; }
    @Override public double weightedArea(int i) { return weight[i]; }
    @Override public int orderedCount() { return n; }
    /** The first request completes the order on the calling thread, before it hands the flow to others. No solve asks for it. */
    @Override public int downstreamFirst(int i) {
        if (!ordered) {
            // The donor counts take the column of the channels. corridorSources then looks at every node.
            channelArea = Double.NaN;
            order(publication == null ? SolveControl.NONE : publication.control());
        }
        return order[n - 1 - i];
    }
    Crossing cross(int i) { return grid.crossing(i, recv[i]); }

    private final class Ports extends AbstractList<Port> implements RandomAccess {
        @Override public int size() { return portCount; }
        @Override public Port get(int index) {
            int from = portNodes[Objects.checkIndex(index, portCount)];
            Crossing contact = cross(from);
            return new Port(from, recv[from], contact, contact.elevation(), basin[from], area[from], weight[from]);
        }
    }

    void flood(RowParallel rows) {
        EvolutionMetrics.mark(rows, "engineFlood");
        int before = grid.settledStep == mesh.step && !grid.signedZero ? grid.settled : 0;
        grid.settled = 0;
        strips = cutStrips();
        donors = mesh.grid.workers() == 1 ? null : new RegularAccumulation(this, rows);
        if (before == 0 || !RegularFloodUpdate.resume(this, rows, before)) RegularFloodTiles.flood(this, rows);
        grid.settled = n;
        grid.settledStep = mesh.step;
        if (uncovered != Integer.MAX_VALUE) {
            throw new Refusal(Reason.INVALID_ACCOUNTING, "missing coastal receiver " + uncovered);
        }
        EvolutionMetrics.mark(rows, "engineArea");
        if (donors == null) accumulate();
        else donors.run();
        donors = null;
    }

    /** The flood calls this once per strip as soon as the receivers of the strip are final. Any worker. */
    void settled(int strip) {
        var poll = mesh.grid.poll;
        int lo = strips[strip], hi = strips[strip + 1];
        for (int i = lo; i < hi; i++) {
            if ((i & 16383) == 0) poll.check();
            area[i] = mesh.land(i);
            weight[i] = 0;
        }
        int cell = mesh.grid.addCoast(this, lo, hi);
        // The coordinator refuses, after what the flood itself has to refuse.
        if (cell >= 0) synchronized (this) { uncovered = Math.min(uncovered, cell); }
        for (int i = lo; i < hi; i++) {
            if ((i & 16383) == 0) poll.check();
            weight[i] += mesh.land(i) * mesh.rain(i);
        }
        if (donors != null) donors.settled(strip);
    }

    // The FIFO of the full graph, donors first.
    private void order(SolveControl control) {
        int[] left = selected;
        for (int start = 0; start < n; start += 16384) {
            control.check();
            Arrays.fill(left, start, Math.min(start + 16384, n), 0);
        }
        for (int i = 0; i < n; i++) {
            if ((i & 16383) == 0) control.check();
            if (recv[i] >= 0) left[recv[i]]++;
        }
        int tail = 0;
        for (int i = 0; i < n; i++) {
            if ((i & 16383) == 0) control.check();
            if (left[i] == 0) order[tail++] = i;
        }
        for (int p = 0; p < tail; p++) {
            if ((p & 16383) == 0) control.check();
            int j = recv[order[p]];
            if (j >= 0 && --left[j] == 0) order[tail++] = j;
        }
        if (tail != n) throw new Refusal(Reason.NO_LEGAL_ROUTE, "cyclic regular flow");
        ordered = true;
    }

    private void accumulate() {
        SolveControl control = mesh.grid.control;
        // The order fixes every binary64 addition.
        order(control);
        double runoff = 0;
        for (int i = 0; i < n; i++) {
            if ((i & 16383) == 0) control.check();
            runoff += weight[i];
        }
        for (int p = 0; p < n; p++) {
            if ((p & 16383) == 0) control.check();
            int i = order[p], j = recv[i];
            if (j < 0) continue;
            area[j] += area[i];
            weight[j] += weight[i];
        }
        long exported = 0;
        double discharge = 0;
        for (int p = n - 1; p >= 0; p--) {
            if ((p & 16383) == 0) control.check();
            int i = order[p], j = recv[i];
            if (j < 0) {
                basin[i] = mesh.anchor(i);
                exported += area[i];
                discharge += weight[i];
            } else basin[i] = basin[j];
        }
        checkDischarge(runoff, exported, discharge);
    }

    void checkDischarge(double runoff, long exported, double discharge) {
        if (exported != coverage().owned() || !Double.isFinite(runoff) || !Double.isFinite(discharge)
                || Math.abs(runoff - discharge) > (n + 1.0) * Math.ulp(runoff)) {
            throw new Refusal(Reason.INVALID_ACCOUNTING, "regular outlets failed to account for owned area or runoff");
        }
    }

    /** Completes the flow that is kept: its ports and its channels. The last call before publication. */
    void interfaces() {
        var owner = mesh.grid;
        int parts = Math.max(1, Math.min(n, bands(owner.workers())));
        int[] counts = new int[2 * parts];
        double area = owner.input.channelArea();
        owner.forRange(parts, (lo, hi) -> {
            for (int p = lo; p < hi; p++) {
                int from = (int) ((long) n * p / parts), end = (int) ((long) n * (p + 1) / parts);
                int out = from, put = from;
                for (int i = from; i < end; i++) {
                    if ((i & 4095) == 0) owner.poll.check();
                    int r = recv[i];
                    if (r < 0) continue;
                    if (mesh.crosses(i, r)) portNodes[out++] = i;
                    if (weight[i] >= area) selected[put++] = i;
                }
                counts[2 * p] = out - from;
                counts[2 * p + 1] = put - from;
            }
        });
        for (int p = 0; p < parts; p++) {
            int from = (int) ((long) n * p / parts);
            System.arraycopy(portNodes, from, portNodes, portCount, counts[2 * p]);
            portCount += counts[2 * p];
            System.arraycopy(selected, from, selected, channels, counts[2 * p + 1]);
            channels += counts[2 * p + 1];
        }
        channelArea = area;
    }

    // Capture consumes the material topology. The regular cross-basin table is
    // requested by snapshot readers (including the E0 fingerprint). Build it
    // from immutable contacts on first access, without a full-edge hash table.
    @Override public int saddleCount() {
        if (saddles >= 0) return saddles;
        int count = boundaries(false);
        if (count > data.pairs.length) {
            RegularDrainage.reserveSaddles(this, count);
            data.pairs = new long[count];
            data.crests = new float[count];
        }
        boundaries(true);
        var control = publication.control();
        RegularSort.heap(count, control, this::later, this::swap);
        int out = 0;
        for (int i = 0; i < count; i++) {
            if ((i & 16383) == 0) control.check();
            if (out > 0 && compare(i, out - 1) == 0) continue;
            data.pairs[out] = data.pairs[i];
            data.crests[out++] = data.crests[i];
        }
        if (count > 0) RegularDrainage.resumeSaddles(this);
        return saddles = out;
    }

    private int boundaries(boolean emit) {
        var row = grid.cursor();
        int count = 0;
        for (int i = 0; i < n; i++) {
            if ((i & 4095) == 0) publication.control().check();
            if (!owned(i)) continue;
            row.read(i);
            for (int k = 0; k < row.size; k++) {
                int j = row.target[k];
                if (j <= i || basin[i] == basin[j] || !owned(j)) continue;
                float pass = row.reverse[k] < row.pass[k] ? row.reverse[k] : row.pass[k];
                if (!Float.isFinite(pass)) continue;
                if (emit) {
                    data.pairs[count] = basin[i] < basin[j] ? ((long) i << 32) | j : ((long) j << 32) | i;
                    data.crests[count] = pass;
                }
                count = Math.incrementExact(count);
            }
        }
        return count;
    }

    private int low(int k) { return (int) (data.pairs[k] >>> 32); }
    private int high(int k) { return (int) data.pairs[k]; }
    private int compare(int a, int b) {
        int order = Integer.compare(basin[low(a)], basin[low(b)]);
        return order != 0 ? order : Integer.compare(basin[high(a)], basin[high(b)]);
    }

    private boolean later(int a, int b) {
        int cmp = compare(a, b);
        if (cmp != 0) return cmp > 0;
        float x = data.crests[a], y = data.crests[b];
        if (x != y) return x > y;
        cmp = Long.compare(nodeKey(low(a)), nodeKey(low(b)));
        return cmp == 0 ? nodeKey(high(a)) > nodeKey(high(b)) : cmp > 0;
    }

    private void swap(int a, int b) {
        long key = data.pairs[a];
        data.pairs[a] = data.pairs[b];
        data.pairs[b] = key;
        float value = data.crests[a];
        data.crests[a] = data.crests[b];
        data.crests[b] = value;
    }

    @Override public Saddle saddle(int i) {
        Objects.checkIndex(i, saddleCount());
        int a = low(i), b = high(i);
        return new Saddle(basin[a], basin[b], nodeKey(a), nodeKey(b), data.crests[i]);
    }

    /** Same canonical field stream as the native snapshot, read from the regular layout. */
    @Override String fingerprint(SolveControl control) {
        return PreparationFingerprints.digest("adaptive-flow/v1", output -> {
            output.writeInt(profile().coarse());
            output.writeInt(profile().middle());
            output.writeInt(profile().thalweg());
            output.writeInt(n);
            for (int i = 0; i < n; i++) {
                if ((i & 1023) == 0) control.check();
                Leaf leaf = leaf(i);
                Bounds box = leaf.bounds();
                Coverage coverage = leaf.coverage();
                output.writeInt(box.x0());
                output.writeInt(box.z0());
                output.writeInt(box.x1());
                output.writeInt(box.z1());
                output.writeInt(leaf.spacing());
                output.writeInt(leaf.site().x());
                output.writeInt(leaf.site().z());
                output.writeLong(coverage.owned());
                output.writeLong(coverage.sea());
                output.writeLong(coverage.foreign());
                output.writeLong(coverage.guard());
                output.writeByte(terminal(i).ordinal());
                output.writeLong(outletId(i));
                output.writeFloat(elevation(i));
                output.writeFloat(spill(i));
                output.writeInt(receiver(i));
                output.writeInt(flatRank(i));
                output.writeLong(exactGeometricArea(i));
                output.writeDouble(weightedArea(i));
            }
            output.writeInt(portCount);
            for (int i = 0; i < portCount; i++) {
                if ((i & 1023) == 0) control.check();
                Port port = ports.get(i);
                output.writeInt(port.from());
                output.writeInt(port.to());
                Crossing c = port.crossing();
                output.writeInt(c.fromX());
                output.writeInt(c.fromZ());
                output.writeInt(c.toX());
                output.writeInt(c.toZ());
                output.writeFloat(port.passHeight());
            }
            output.writeInt(saddleCount());
            for (int i = 0; i < saddleCount(); i++) {
                if ((i & 1023) == 0) control.check();
                Saddle saddle = saddle(i);
                output.writeLong(saddle.firstBasin());
                output.writeLong(saddle.secondBasin());
                output.writeLong(saddle.firstNode());
                output.writeLong(saddle.secondNode());
                output.writeFloat(saddle.passHeight());
            }
        });
    }
}
