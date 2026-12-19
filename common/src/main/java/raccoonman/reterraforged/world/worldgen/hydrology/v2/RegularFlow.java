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
     * three integer work columns have disjoint uses at the phase barriers. */
    static final class Storage {
        final RegularGrid.Layout mesh;
        final RegularFaces faces;
        final float[] height, level;
        final double[] weight;
        final long[] area;
        final int[] basin, rank, recv, order, selected, portNodes;
        long[] pairs = new long[0];
        float[] crests = new float[0];

        Storage(RegularGrid g) {
            mesh = new RegularGrid.Layout(g);
            faces = new RegularFaces(mesh, g.st.lattice.size);
            int n = g.capacity;
            height = new float[n];
            level = new float[n];
            weight = new double[n];
            area = new long[n];
            basin = new int[n];
            rank = new int[n];
            recv = new int[n];
            order = new int[n];
            selected = new int[n];
            portNodes = new int[n];
        }

        static long payload(RegularGrid g) {
            return payload(g.cells, g.capacity, g.width, g.height, g.st.lattice.size);
        }

        static long payload(int cells, int capacity, int width, int height, int lattice) {
            return RegularGrid.Layout.bytes(cells, capacity, width, height)
                + 48L * capacity + 5L * lattice + 4L * cells + RegularFaces.TABLE_PAYLOAD;
        }
        long payload() {
            return mesh.retainedPayloadBytes() + 48L * height.length + 5L * faces.surface.length
                + 4L * faces.hint.length + RegularFaces.TABLE_PAYLOAD + 12L * pairs.length;
        }
    }

    final Storage data;
    final RegularGrid.Layout mesh;
    final int n;
    final float[] height, level;
    final double[] weight;
    final long[] area;
    final int[] basin, rank, recv, order, selected, portNodes;
    final RegularFaces grid;
    int portCount, unresolved, reused, global;
    private final List<Port> ports = new Ports();
    private int saddles = -1;

    RegularFlow(EpochKey key, Storage storage) {
        super(key);
        data = storage;
        mesh = data.mesh;
        grid = data.faces;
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

    @Override long retainedFlowBytes() { return data.payload() + 8192; }
    long retainedPayloadBytes() { return data.payload(); }

    @Override public Profile profile() { return mesh.domain.profile(); }
    @Override public Bounds bounds() { return mesh.domain.bounds(); }
    @Override public Coverage coverage() { return mesh.coverage; }
    @Override public int sampledNodeCount() { return mesh.samples; }
    @Override int activeSlot(int node) { return node; }
    int slot(long key) { return mesh.slot(key); }

    @Override void corridorSources(double threshold, SolveControl control, CorridorSource sink) {
        for (int i = 0; i < n; i++) {
            if ((i & 1023) == 0) control.check();
            if (recv[i] >= 0 && weight[i] >= threshold) sink.add(i, recv[i]);
        }
    }

    @Override AdaptiveLeaves.FrozenView frozenLeaves() {
        throw new IllegalStateException("regular coverage cannot be encoded as native adaptive leaf ordinals");
    }

    @Override public Leaf leaf(int i) { return mesh.leaf(i); }
    @Override public List<Port> ports() { return ports; }
    @Override public long outletId(int i) { return basin[i]; }
    @Override public float elevation(int i) { return height[i]; }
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
    @Override public int downstreamFirst(int i) { return order[n - 1 - i]; }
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
        EvolutionMetrics.mark(rows, "routing");
        var poll = mesh.grid.poll;
        mesh.grid.forRange(n, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                if ((i & 16383) == 0) poll.check();
                height[i] = grid.surface[mesh.anchor[i]];
            }
        });
        RegularFloodTiles.flood(this, rows);
        EvolutionMetrics.mark(rows, "engineArea");
        mesh.grid.forRange(n, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                if ((i & 16383) == 0) poll.check();
                area[i] = mesh.land(i);
                weight[i] = 0;
            }
        });
        mesh.grid.addCoast(this);
        mesh.grid.forRange(n, (lo, hi) -> {
            for (int i = lo; i < hi; i++) {
                if ((i & 16383) == 0) poll.check();
                weight[i] += mesh.land(i) * mesh.rain[i];
            }
        });
        if (mesh.grid.workers() == 1) accumulate();
        else RegularAccumulation.apply(this);
    }

    private void accumulate() {
        SolveControl control = mesh.grid.control;
        // Donor counts replace the flood heap positions. The same logical FIFO
        // as the full graph also fixes the order of every binary64 addition.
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
        double runoff = 0;
        for (int i = 0; i < n; i++) {
            if ((i & 16383) == 0) control.check();
            if (left[i] == 0) order[tail++] = i;
            runoff += weight[i];
        }
        for (int p = 0; p < tail; p++) {
            if ((p & 16383) == 0) control.check();
            int i = order[p], j = recv[i];
            if (j >= 0) {
                area[j] += area[i];
                weight[j] += weight[i];
                if (--left[j] == 0) order[tail++] = j;
            }
        }
        if (tail != n) throw new Refusal(Reason.NO_LEGAL_ROUTE, "cyclic regular flow");
        long exported = 0;
        double discharge = 0;
        for (int p = n - 1; p >= 0; p--) {
            if ((p & 16383) == 0) control.check();
            int i = order[p], j = recv[i];
            if (j < 0) {
                basin[i] = mesh.anchor[i];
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

    void interfaces() {
        var owner = mesh.grid;
        int parts = Math.max(1, Math.min(n, owner.workers()));
        int[] counts = new int[parts];
        owner.forRange(parts, (lo, hi) -> {
            for (int p = lo; p < hi; p++) {
                int from = (int) ((long) n * p / parts), end = (int) ((long) n * (p + 1) / parts);
                int out = from;
                for (int i = from; i < end; i++) {
                    if ((i & 4095) == 0) owner.poll.check();
                    int r = recv[i];
                    if (r >= 0 && mesh.crosses(i, r)) portNodes[out++] = i;
                }
                counts[p] = out - from;
            }
        });
        for (int p = 0; p < parts; p++) {
            int from = (int) ((long) n * p / parts);
            System.arraycopy(portNodes, from, portNodes, portCount, counts[p]);
            portCount += counts[p];
        }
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
