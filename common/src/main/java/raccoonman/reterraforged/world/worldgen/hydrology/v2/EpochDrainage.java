package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Exact outlet-constrained D8 drainage on an epoch's proposed surface. */
public final class EpochDrainage implements Round6Contracts.Topology {
    /** A proposed surface can fail the routing checks without the solver or its workspace failing. */
    static final class InvalidDrainage extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        InvalidDrainage(String message) { super(message); }
    }

    private static final float UNREACHED = Float.POSITIVE_INFINITY;
    private static final int[] FORWARD = {0, 1, 2, 3};
    private static final int DIVIDE_BANDS = 64;
    private final ErosionState state;
    private final Lattice lattice;
    private final FlowRouting flow;
    // Transport still needs this generation if a proposal is rolled back.
    private AdaptiveMaterialRouting entryPorts;
    private final float[] level;
    private final int[] rank;
    private final int[] basin;
    private final int[] geometric;
    // Low nibbles hold current and epoch-entry forward divide masks. Upper bits hold
    // the previous D8 direction during routing, then a stack index during refunds.
    private final int[] linkHistory;
    private final NodeHeap heap = new NodeHeap(1024);
    private final SaddleLease saddleLease;
    private final int[] outletAreas = new int[FlowRouting.CHUNKS];
    private final int[] receiverChanges = new int[FlowRouting.CHUNKS];
    private final int[] basinChanges = new int[FlowRouting.CHUNKS];
    private final double[] outletRunoff = new double[FlowRouting.CHUNKS];
    private final double[] donorRunoff = new double[FlowRouting.CHUNKS];
    private SaddleRows saddles;
    private Round6Contracts.EpochKey key;
    private int changedReceivers;
    private int changedBasins;
    private int changedDivides;
    private int divideEdges;
    private int flats;
    private boolean flooded;

    EpochDrainage(ErosionState state, FlowRouting flow) {
        this(state, flow, SaddleLease.NONE);
    }

    EpochDrainage(ErosionState state, FlowRouting flow, SaddleLease saddleLease) {
        this.saddleLease = Objects.requireNonNull(saddleLease);
        this.state = state;
        this.lattice = state.lattice;
        this.flow = flow;
        int size = lattice.size;
        level = new float[size];
        rank = new int[size];
        basin = new int[size];
        Arrays.fill(basin, -1);
        geometric = new int[size];
        linkHistory = new int[size];
    }

    void rebuild(Round6Contracts.EpochKey next, RowParallel workers, SolveControl control,
                 StageTimer timer, double rainMultiplier) {
        String prior = EvolutionMetrics.mark(workers, "materialDrain");
        timer.start("epochSpill");
        dropProjection();
        AtomicBoolean hasFlat = new AtomicBoolean();
        int width = lattice.width;
        // A new topology can reuse a routed flow after the belt pass. Fresh direction bytes default to east.
        boolean hasHistory = flow.stackSize > 0;
        workers.forRows(lattice.height, (from, to) -> {
            for (int i = from * width; i < to * width; i++) {
                int previous = hasHistory ? flow.direction[i] : -1;
                linkHistory[i] = (previous << 8) | (linkHistory[i] & 0xff);
                level[i] = legalNode(i) ? surface(i) : UNREACHED;
            }
        });
        EvolutionMetrics.mark(workers, "materialReceivers");
        workers.forRows(lattice.height, (from, to) -> {
            boolean flatInBand = false;
            for (int i = from * width; i < to * width; i++) {
                int direction = state.active(i) ? downhill(i) : -1;
                rank[i] = state.active(i) && direction < 0 ? -1 : 0;
                setReceiver(i, direction);
                flatInBand |= rank[i] < 0;
            }
            if (flatInBand) hasFlat.set(true);
        });

        flooded = false;
        flats = 0;
        if (hasFlat.get() && !rankPlateaus(control)) {
            EvolutionMetrics.mark(workers, "materialFlood");
            int missing = refillUncertified(workers, control);
            while (missing > 0 && replaceEnclosedOutlets(control)) missing = priorityFlood(control);
            if (missing > 0) throw noOutlet(missing);
            EvolutionMetrics.mark(workers, "materialReceivers");
            flooded = true;
            workers.forRows(lattice.height, (from, to) -> {
                for (int i = from * width; i < to * width; i++) {
                    int direction = state.active(i) ? downhill(i) : -1;
                    rank[i] = state.active(i) && direction < 0 ? -1 : 0;
                    setReceiver(i, direction);
                }
            });
            if (!rankPlateaus(control)) throw new InvalidDrainage("unranked outlet-connected epoch plateau");
        }
        if (flats != 0) connectRanked(workers);
        control.check();
        EvolutionMetrics.mark(workers, "materialStack");
        timer.start("epochStack");
        flow.buildStack(state, workers);
        if (flow.stackSize != state.activeCount + flow.outletCount) {
            throw new InvalidDrainage("epoch stack does not cover the owned drainage graph");
        }
        EvolutionMetrics.mark(workers, "materialArea");
        timer.start("epochArea");
        accumulate(workers, rainMultiplier);
        EvolutionMetrics.mark(workers, "materialDivide");
        timer.start("epochDivides");
        label(workers, rainMultiplier, next.equals(key), control);
        key = next;
        timer.stop();
        EvolutionMetrics.mark(workers, prior);
    }

    void applyAdaptive(AdaptiveDrainage.Snapshot adaptive, AdaptiveDrainage.Source source,
                       RowParallel workers, SolveControl control, StageTimer timer) {
        EvolutionMetrics.mark(workers, "materialPorts");
        timer.start("adaptiveMaterial");
        var next = AdaptiveMaterialRouting.project(adaptive, source, state, flow, level, control,
            control instanceof AdaptiveMaterialRouting.Lease owner ? owner : AdaptiveMaterialRouting.Lease.NONE,
            RegularPorts.borrow(adaptive, state, flow, workers, outletAreas, linkHistory));
        dropProjection();
        flow.materialPorts = next;
        if (flow.materialPorts.changed() != 0) {
            EvolutionMetrics.mark(workers, "portStack");
            rebuildPortStack(workers);
            // Every projected edge preserves the first protected receiver, hence also its basin.
            for (int c = 0; c < flow.chunkCount; c++) {
                labelChunk(c);
                if (basinChanges[c] != 0) throw new IllegalStateException("adaptive port changed a certified basin");
            }
            changedReceivers = Arrays.stream(receiverChanges, 0, flow.chunkCount).sum();
        }
        timer.stop();
    }

    private void rebuildPortStack(RowParallel workers) {
        flow.buildStack(state, workers);
        if (flow.stackSize != state.activeCount + flow.outletCount) {
            throw new IllegalStateException("adaptive ports do not cover the owned material graph");
        }
        accumulate(workers, 1.0);
    }

    /**
     * If every node reaches a lower height or a legal terminal along equal-height ranks, the input height
     * is itself the minimax label. This proof also covers connected flats without materializing an epsilon.
     */
    private boolean rankPlateaus(SolveControl control) {
        int[] queue = flow.stack;
        int remaining = 0;
        int tail = 0;
        for (int i = 0; i < lattice.size; i++) {
            if (rank[i] >= 0) continue;
            remaining++;
            for (int offset : lattice.offset) {
                int j = i + offset;
                if (rank[j] != 0 || level[i] != level[j] || !edge(i, j)) continue;
                rank[i] = 1;
                queue[tail++] = i;
                break;
            }
        }
        for (int head = 0; head < tail; head++) {
            if ((head & 0xFFFF) == 0) control.check();
            int i = queue[head];
            for (int offset : lattice.offset) {
                int j = i + offset;
                if (rank[j] >= 0 || level[j] != level[i] || !edge(j, i)) continue;
                rank[j] = rank[i] + 1;
                queue[tail++] = j;
            }
        }
        flats = tail;
        return tail == remaining;
    }

    private void connectRanked(RowParallel workers) {
        int width = lattice.width;
        workers.forRows(lattice.height, (from, to) -> {
            for (int i = from * width; i < to * width; i++) {
                if (rank[i] > 0) setReceiver(i, rankDirection(i));
            }
        });
    }

    /**
     * Every raw downhill/ranked chain that avoids a closed leaf certifies its own raw minimax label.
     * Reverse-walk only the donors of closed leaves, then solve their union from its certified neighbors.
     */
    private int refillUncertified(RowParallel workers, SolveControl control) {
        if (flats != 0) connectRanked(workers);
        int[] unresolved = flow.stack;
        int count = 0;
        for (int i = 0; i < lattice.size; i++) {
            if (rank[i] < 0) unresolved[count++] = i;
        }
        int denseLimit = state.activeCount / 2;
        for (int from = 0; from < count; from++) {
            if (count > denseLimit) return priorityFlood(control);
            if ((from & 0xFFFF) == 0) control.check();
            int i = unresolved[from];
            for (int offset : lattice.offset) {
                int j = i + offset;
                if (rank[j] < 0 || flow.receiver[j] != i) continue;
                rank[j] = -1;
                unresolved[count++] = j;
            }
        }

        heap.clear();
        for (int at = 0; at < count; at++) {
            int i = unresolved[at];
            float raw = level[i];
            float boundary = UNREACHED;
            for (int offset : lattice.offset) {
                int j = i + offset;
                if (rank[j] >= 0 && edge(i, j)) boundary = Math.min(boundary, Math.max(raw, level[j]));
            }
            level[i] = boundary;
            if (boundary != UNREACHED) heap.push(boundary, i);
        }
        int recovered = 0;
        while (!heap.isEmpty()) {
            if ((recovered & 0xFFFF) == 0) control.check();
            float height = heap.firstKey();
            int i = heap.pop();
            if (rank[i] >= 0 || height != level[i]) continue;
            rank[i] = 0;
            recovered++;
            for (int offset : lattice.offset) {
                int j = i + offset;
                if (rank[j] >= 0 || !edge(j, i)) continue;
                float next = Math.max(height, surface(j));
                if (next < level[j]) {
                    level[j] = next;
                    heap.push(next, j);
                }
            }
        }
        return count - recovered;
    }

    /** Reverse minimax flood. An equal-score successor is finished before advancing the heap's score. */
    private int priorityFlood(SolveControl control) {
        Arrays.fill(level, UNREACHED);
        heap.clear();
        for (int i = 0; i < lattice.size; i++) {
            if (state.active(i) || !legalNode(i)) continue;
            level[i] = surface(i);
            for (int k = 0; k < 8; k++) {
                if (lattice.onBorder(i) && !onGrid(i, k)) continue;
                int j = i + lattice.offset[k];
                if (state.active(j) && edge(j, i)) {
                    heap.push(level[i], i);
                    break;
                }
            }
        }
        int[] fifo = flow.stack;
        int head = 0;
        int tail = 0;
        int reached = 0;
        while (head < tail || !heap.isEmpty()) {
            int i = head < tail ? fifo[head++] : heap.pop();
            float height = level[i];
            if ((reached & 0xFFFF) == 0) control.check();
            boolean border = lattice.onBorder(i);
            for (int k = 0; k < 8; k++) {
                if (border && !onGrid(i, k)) continue;
                int j = i + lattice.offset[k];
                if (level[j] != UNREACHED || !state.active(j) || !edge(j, i)) continue;
                float next = Math.max(height, surface(j));
                level[j] = next;
                reached++;
                if (next == height) fifo[tail++] = j;
                else heap.push(next, j);
            }
        }
        return state.activeCount - reached;
    }

    /**
     * A dry outlet surrounded by its own lake has no D8 step out. Only a failed flood can
     * change the registration. A finite minimax label on the far side of the shore proves
     * that a replacement can already drain without passing through the trapped lake.
     */
    private boolean replaceEnclosedOutlets(SolveControl control) {
        boolean[] enclosed = new boolean[state.lakeCount];
        int[] best = new int[state.lakeCount];
        Arrays.fill(best, -1);
        boolean[] priorExit = new boolean[state.lakeCount];
        boolean any = false;
        for (int lake = 0; lake < state.lakeCount; lake++) {
            int outlet = state.lakeOutlet[lake];
            if (outlet < 0 || level[outlet] != UNREACHED || !state.active(outlet)
                    || state.lakeId[outlet] >= 0 || lattice.onBorder(outlet)) continue;
            boolean surrounded = true;
            for (int offset : lattice.offset) {
                if (state.lakeId[outlet + offset] != lake) {
                    surrounded = false;
                    break;
                }
            }
            enclosed[lake] = surrounded;
            any |= surrounded;
        }
        if (!any) return false;

        for (int node = 0; node < lattice.size; node++) {
            if ((node & 0xFFFF) == 0) control.check();
            int lake = state.lakeId[node];
            if (lake < 0 || !enclosed[lake] || level[node] != UNREACHED) continue;
            for (int k = 0; k < lattice.offset.length; k++) {
                int candidate = node + lattice.offset[k];
                if (state.lakeId[candidate] == lake || level[candidate] == UNREACHED) continue;
                int current = best[lake];
                boolean prior = (linkHistory[node] >> 8) == k;
                // Lowest certified spill, then an existing exit edge, then lattice order.
                if (current < 0 || level[candidate] < level[current] || (level[candidate] == level[current]
                        && (prior && !priorExit[lake] || prior == priorExit[lake] && candidate < current))) {
                    best[lake] = candidate;
                    priorExit[lake] = prior;
                }
            }
        }

        boolean changed = false;
        for (int lake = 0; lake < best.length; lake++) {
            if (best[lake] < 0) continue;
            int old = state.lakeOutlet[lake];
            state.lakeOutlet[lake] = best[lake];
            if (Arrays.stream(state.lakeOutlet, 0, state.lakeCount).noneMatch(outlet -> outlet == old)) {
                state.flags[old] &= ~NodeFlags.LAKE_OUTLET;
            }
            if (state.active(best[lake])) state.flags[best[lake]] |= NodeFlags.LAKE_OUTLET;
            changed = true;
        }
        if (changed) state.lakesChanged = true;
        return changed;
    }

    private IllegalStateException noOutlet(int missing) {
        int first = -1;
        int lakeNode = -1;
        int lake = -1;
        int outlet = -1;
        for (int i = 0; i < lattice.size; i++) {
            if (!state.active(i) || level[i] != UNREACHED) continue;
            if (first < 0) first = i;
            lake = state.lakeId[i];
            if (lake < 0) continue;
            lakeNode = i;
            outlet = state.lakeOutlet[lake];
            break;
        }
        return new InvalidDrainage("epoch terrain has no legal outlet for " + missing
            + " active nodes; first " + first + ", lake node " + lakeNode + ", lake " + lake + ", registered outlet " + outlet);
    }

    private boolean onGrid(int node, int direction) {
        int x = node % lattice.width + Lattice.DX[direction];
        int z = node / lattice.width + Lattice.DZ[direction];
        return x >= 0 && x < lattice.width && z >= 0 && z < lattice.height;
    }

    private boolean legalNode(int i) {
        return state.active(i) || state.terminal(i) != Round6Contracts.Terminal.NONE;
    }

    private boolean edge(int from, int to) {
        if (!legalNode(to)) return false;
        int lake = state.lakeId[from];
        return lake < 0 || lake == state.lakeId[to] || state.lakeOutlet[lake] == to;
    }

    private float surface(int i) {
        int lake = state.lakeId[i];
        float height = lake < 0 ? state.z[i] : state.lakeLevel[lake];
        if (!Float.isFinite(height)) throw new InvalidDrainage("non-finite hydraulic height at node " + i);
        return height;
    }

    private int downhill(int i) {
        int best = -1;
        double steepest = 0.0;
        for (int k = 0; k < 8; k++) {
            int j = i + lattice.offset[k];
            if (!(level[j] < level[i]) || !edge(i, j)) continue;
            double slope = ((double) level[i] - level[j]) * lattice.inverseDistance[k];
            if (slope > steepest || (slope == steepest && j < i + lattice.offset[best])) {
                best = k;
                steepest = slope;
            }
        }
        return best;
    }

    private int rankDirection(int i) {
        int best = -1;
        int bestRank = rank[i];
        double bestSlope = Double.NEGATIVE_INFINITY;
        double height = state.groundAt(i);
        for (int k = 0; k < 8; k++) {
            int j = i + lattice.offset[k];
            if (level[i] != level[j] || rank[j] < 0 || rank[j] > bestRank || rank[j] >= rank[i] || !edge(i, j)) continue;
            double slope = (height - state.groundAt(j)) * lattice.inverseDistance[k];
            if (rank[j] < bestRank || slope > bestSlope || (slope == bestSlope && j < i + lattice.offset[best])) {
                best = k;
                bestRank = rank[j];
                bestSlope = slope;
            }
        }
        if (best < 0) throw new InvalidDrainage("no descending rank for epoch node " + i);
        return best;
    }

    private void setReceiver(int i, int direction) {
        flow.direction[i] = (byte) direction;
        flow.receiver[i] = direction < 0 ? -1 : i + lattice.offset[direction];
    }

    private void accumulate(RowParallel workers, double rainMultiplier) {
        double cell = lattice.cellArea() * rainMultiplier;
        int width = lattice.width;
        workers.forRows(lattice.height, (from, to) -> {
            for (int i = from * width; i < to * width; i++) {
                boolean active = state.active(i);
                flow.area[i] = active ? (float) (cell * state.runoff[i]) : 0f;
                geometric[i] = active ? 1 : 0;
            }
        });
        workers.forTasks(flow.chunkCount, c -> {
            for (int at = flow.chunkStart[c + 1] - 1; at >= flow.chunkStart[c]; at--) {
                int i = flow.stack[at];
                int j = flow.receiver[i];
                if (j < 0) continue;
                flow.area[j] += flow.area[i];
                geometric[j] += geometric[i];
            }
        });
    }

    private void label(RowParallel workers, double rainMultiplier, boolean sameEpoch, SolveControl control) {
        workers.forTasks(flow.chunkCount, this::labelChunk);
        int received = 0;
        int differentReceivers = 0;
        int differentBasins = 0;
        double drained = 0.0;
        double expected = 0.0;
        for (int c = 0; c < flow.chunkCount; c++) {
            received += outletAreas[c];
            drained += outletRunoff[c];
            expected += donorRunoff[c];
            differentReceivers += receiverChanges[c];
            differentBasins += basinChanges[c];
        }
        expected *= lattice.cellArea() * rainMultiplier;
        if (received != state.activeCount || !Double.isFinite(drained) || !Double.isFinite(expected)
            || Math.abs(expected - drained) > Math.max(0.001, expected * 0.0005)) {
            throw new InvalidDrainage("epoch outlet area does not close");
        }
        changedReceivers = key == null ? 0 : differentReceivers;
        changedBasins = key == null ? 0 : differentBasins;
        var work = SaddleBuilder.open(lattice.size, saddleLease);
        SaddleRows next = null;
        int edges = 0, changes = 0;
        try {
            workers.forTasks(DIVIDE_BANDS, b -> {
                var band = work.enter(b);
                if (band == null) return;
                try {
                    divideBand(b, sameEpoch, band);
                } catch (RuntimeException | Error failure) {
                    work.failed(failure);
                    throw failure;
                } finally {
                    work.leave();
                }
            });
            work.checkFailure();
            for (var band : work.bands) {
                edges = Math.addExact(edges, band.edges);
                changes = Math.addExact(changes, band.changes);
            }
            next = work.finish(control);
            work.close();
        } catch (RuntimeException | Error failure) {
            // The executor can report cancellation while draining an already refused band.
            Throwable first = work.failed(failure);
            if (first != failure) first.addSuppressed(failure);
            work.close();
            if (next != null) SaddleBuilder.closeRows(next, first);
            if (first instanceof Error error) throw error;
            throw (RuntimeException) first;
        }
        var previous = saddles;
        saddles = next;
        if (previous != null) previous.close();
        divideEdges = edges;
        changedDivides = changes;
    }

    private void labelChunk(int chunk) {
        int received = 0;
        int moved = 0;
        int changed = 0;
        double drained = 0.0;
        double expected = 0.0;
        for (int at = flow.chunkStart[chunk]; at < flow.chunkStart[chunk + 1]; at++) {
            int i = flow.stack[at];
            int j = flow.receiver[i];
            int outlet = j < 0 ? i : basin[j];
            if (j < 0) {
                if (state.terminal(i) == Round6Contracts.Terminal.NONE) {
                    throw new InvalidDrainage("unauthorized epoch terminal at node " + i);
                }
                received += geometric[i];
                drained += flow.area[i];
            } else {
                expected += state.runoff[i];
                moved += flow.direction[i] == (linkHistory[i] >> 8) ? 0 : 1;
                changed += outlet == basin[i] ? 0 : 1;
            }
            basin[i] = outlet;
        }
        outletAreas[chunk] = received;
        outletRunoff[chunk] = drained;
        donorRunoff[chunk] = expected;
        receiverChanges[chunk] = moved;
        basinChanges[chunk] = changed;
    }

    private void divideBand(int band, boolean sameEpoch, PassTable local) {
        int from = (int) ((long) band * lattice.size / DIVIDE_BANDS);
        int to = (int) ((long) (band + 1) * lattice.size / DIVIDE_BANDS);
        int count = 0;
        int changes = 0;
        int shift = sameEpoch ? 4 : 0;
        for (int i = from; i < to; i++) {
            int mask = 0;
            if (state.active(i)) {
                int first = basin[i];
                for (int dir : FORWARD) {
                    int j = i + lattice.offset[dir];
                    if (!state.active(j) || first == basin[j]) continue;
                    mask |= 1 << dir;
                    count++;
                    local.offer(first, basin[j], i, j, Math.max(state.groundAt(i), state.groundAt(j)));
                }
            }
            int history = linkHistory[i];
            if ((mask | (history & 0xff)) == 0) continue;
            int entry = key == null ? mask : (history >>> shift) & 15;
            changes += Integer.bitCount(entry ^ mask);
            linkHistory[i] = (history & ~0xff) | (entry << 4) | mask;
        }
        local.edges = count;
        local.changes = changes;
        local.sort();
    }

    boolean flooded() { return flooded; }
    int flats() { return flats; }
    int changedReceivers() { return changedReceivers; }
    int changedBasins() { return changedBasins; }
    /** Undirected active D8 edges added to or removed from the divide since epoch entry. */
    int changedDivides() { return changedDivides; }
    int divideEdges() { return divideEdges; }

    record Changes(int receivers, int basins, int divides) {}

    Changes changes() {
        return new Changes(changedReceivers, changedBasins, changedDivides);
    }

    void restore(Round6Contracts.EpochKey committed, Changes changes) {
        try (var serial = new RowParallel(1)) {
            rebuild(committed, serial, SolveControl.NONE, new StageTimer(), 1.0);
        }
        changedReceivers = changes.receivers();
        changedBasins = changes.basins();
        changedDivides = changes.divides();
    }

    AdaptiveMaterialRouting materialPorts() { return flow.materialPorts; }

    void pinMaterial(AdaptiveMaterialRouting current) { entryPorts = current; }

    void unpinMaterial() {
        var prior = entryPorts;
        entryPorts = null;
        if (prior != null && prior != flow.materialPorts) prior.retire();
    }

    private void dropProjection() {
        var current = flow.materialPorts;
        flow.materialPorts = null;
        if (current != null && current != entryPorts) current.retire();
    }

    void restorePorts(AdaptiveMaterialRouting ports, boolean rebuildEdges) {
        if (rebuildEdges && ports != null && ports.changed() != 0) {
            for (int row = 0; row < ports.size(); row++) {
                setReceiver(ports.donor(row), ports.direction(row));
            }
            try (var serial = new RowParallel(1)) {
                rebuildPortStack(serial);
            }
        }
        if (flow.materialPorts != ports) dropProjection();
        flow.materialPorts = ports;
    }

    @Override public Round6Contracts.EpochKey key() { return key; }
    @Override public int nodeCount() { return lattice.size; }
    @Override public long nodeKey(int node) { return node; }
    @Override public double x(int node) { return state.epochOriginX + node % lattice.width * lattice.spacing; }
    @Override public double z(int node) { return state.epochOriginZ + node / lattice.width * lattice.spacing; }
    @Override public double ownedArea(int node) { return owned(node) ? lattice.cellArea() : 0.0; }
    @Override public boolean owned(int node) { return state.active(node); }
    @Override public int receiver(int node) { return flow.receiver[node]; }
    @Override public Round6Contracts.Terminal terminal(int node) { return state.terminal(node); }
    @Override public long basinKey(int node) {
        return state.active(node) ? basin[node] : terminal(node) == Round6Contracts.Terminal.NONE ? -1L : node;
    }
    int[] basinLabels() { return basin; }
    @Override public float spill(int node) { return level[node]; }
    @Override public int flatRank(int node) { return rank[node]; }
    @Override public double geometricArea(int node) { return geometric[node] * lattice.cellArea(); }
    @Override public double weightedArea(int node) { return flow.area[node]; }
    // Refunds can reuse the direction bits. Check the stack to resolve indices above 24 bits.
    java.util.function.IntUnaryOperator refundRanks() {
        for (int i = 0; i < flow.stackSize; i++) {
            int node = flow.stack[i];
            linkHistory[node] = (i << 8) | (linkHistory[node] & 0xff);
        }
        return node -> {
            for (long at = linkHistory[node] >>> 8; at < flow.stackSize; at += 1L << 24) {
                if (flow.stack[(int) at] == node) return (int) at;
            }
            return -1;
        };
    }

    @Override public int orderedCount() { return flow.stackSize; }
    @Override public int downstreamFirst(int at) { return flow.stack[at]; }
    @Override public int saddleCount() { return saddles == null ? 0 : saddles.count; }
    public long saddleBytes() { return saddles == null ? 0 : saddles.bytes(); }
    @Override public Round6Contracts.Saddle saddle(int at) {
        Objects.checkIndex(at, saddleCount());
        return saddles.get(at);
    }

    void forEachSaddle(SolveControl control, Consumer<Round6Contracts.Saddle> visitor) {
        if (saddles != null) saddles.scan(control, visitor);
    }

    /** Called by the topology owner after the last capture or restoration. */
    public void releaseSaddles() {
        var previous = saddles;
        saddles = null;
        if (previous != null) previous.close();
    }

    // A run page contains only full-width rows. A heap directory never indexes external pages.
    static final int SADDLE_PAGE = 4096;
    private static final int WORDS = 5, DIRECTORY = 256, MERGE = 16, HEADS = 2 * DIVIDE_BANDS;
    private static final int INITIAL = 256;
    private static final long PAGE_BYTES = AdaptiveLeaves.arrayBytes(20L * SADDLE_PAGE);
    // Uncompressed, aligned object allowances. The builder owns 64 tables, 128 reusable
    // cursors and three fixed directories. Each row store owns its own directories.
    private static final long STORE_BYTES = 160;
    private static final long BUILD_BYTES = 256 + 128L * (DIVIDE_BANDS + HEADS)
        + refs(DIVIDE_BANDS) + refs(HEADS) + refs(MERGE);

    /** One account for every rebuild, including rollback. A refused reservation throws before allocation.
     * The cap is per generation. Its backing storage is supplied and budgeted separately by the owner. */
    public interface SaddleLease {
        SaddleLease NONE = new SaddleLease() {
            @Override public void reserve(long bytes) {}
            @Override public void release(long bytes) {}
        };
        void reserve(long bytes);
        void release(long bytes);
        default int inMemoryPages() { return Integer.MAX_VALUE; }
        default SaddleRun openRun() { throw new IllegalStateException("No external saddle storage"); }
    }

    /** Independent, already admitted storage. Write sequential pages from zero, read by position.
     * Copy the supplied 5 * SADDLE_PAGE words synchronously. Closing retires the complete segment. */
    public interface SaddleRun extends AutoCloseable {
        void write(int page, int[] words);
        void read(int page, int[] words);
        @Override void close();
    }

    private static long refs(int slots) { return AdaptiveLeaves.arrayBytes(8L * slots); }
    private static long tableBytes(int capacity) {
        return AdaptiveLeaves.arrayBytes(8L * capacity) + 3 * AdaptiveLeaves.arrayBytes(4L * capacity);
    }

    private static int initialCapacity(int rows) {
        int capacity = 4;
        while (capacity < INITIAL && capacity / 2 < rows) capacity *= 2;
        return capacity;
    }

    private static int maxPages(int nodes, int memoryPages) {
        if (nodes < 0 || memoryPages < 0) throw new IllegalArgumentException("Invalid saddle storage limits");
        return Math.toIntExact(Math.ceilDiv(4L * nodes, SADDLE_PAGE));
    }

    private static long directoryBound(int pages) {
        int blocks = Math.ceilDiv(pages, DIRECTORY);
        return blocks == 0 ? 0 : refs(blocks) + blocks * refs(DIRECTORY);
    }

    /** Upper bound, never an up-front allocation. Four forward edges per node. During a reduction
     * the output replaces one band's pages one for one. During publication it replaces all bands. */
    public static long saddlePeakBytes(int nodes, int memoryPages) {
        int pages = maxPages(nodes, memoryPages);
        int kept = Math.min(memoryPages, pages);
        int rows = 4 * Math.ceilDiv(nodes, DIVIDE_BANDS);
        int initial = initialCapacity(rows);
        int capacity = initial;
        while (capacity < 2 * SADDLE_PAGE && capacity / 2 < rows) capacity *= 2;
        long growth = tableBytes(capacity) + (capacity == initial ? 0 : tableBytes(capacity / 2));
        long order = AdaptiveLeaves.arrayBytes(4L * Math.min(rows, SADDLE_PAGE));
        long bandDirectory = directoryBound(Math.min(rows / SADDLE_PAGE, kept));
        long stores = (DIVIDE_BANDS + 2L) * STORE_BYTES + (DIVIDE_BANDS + 1L) * bandDirectory
            + 2 * directoryBound(kept);
        // One I/O page per open run. Only intermediate merges read one run through several cursors.
        long buffers = pages > kept ? DIVIDE_BANDS + 2L + MERGE : 0;
        return BUILD_BYTES + DIVIDE_BANDS * (growth + order) + stores + (3L * kept + buffers) * PAGE_BYTES;
    }

    public static long saddleExternalBytes(int nodes, int memoryPages) {
        long spill = Math.max(0L, (long) maxPages(nodes, memoryPages) - memoryPages);
        return Math.multiplyExact(3L * 20 * SADDLE_PAGE, spill);
    }

    // Serialise only page and table grants. No lock in the candidate or comparison path.
    private static void charge(SaddleLease lease, long bytes) {
        if (lease == SaddleLease.NONE) return;
        synchronized (lease) { lease.reserve(bytes); }
    }

    private static void retire(SaddleLease lease, long bytes) {
        if (lease == SaddleLease.NONE) return;
        synchronized (lease) { lease.release(bytes); }
    }

    private static boolean reject(float h, int i, int j, float height, int first, int second) {
        return h > height || (h == height && (i > first || (i == first && j >= second)));
    }

    /** Raw, paged (basin, basin, node, node, height bits). Only the final generation escapes a build. */
    static final class SaddleRows implements AutoCloseable {
        private final SaddleLease lease;
        private final int limit, memoryPages;
        private int[][][] directory;
        private int[] page, buffer;
        private SaddleRun run;
        private int kept, cached = -1;
        private long bytes = STORE_BYTES;
        private int count;

        static SaddleRows open(SaddleLease lease, int limit, int memoryPages) {
            charge(lease, STORE_BYTES);
            try {
                return new SaddleRows(lease, limit, memoryPages);
            } catch (RuntimeException | Error failure) {
                retire(lease, STORE_BYTES);
                throw failure;
            }
        }

        private SaddleRows(SaddleLease lease, int limit, int memoryPages) {
            this.lease = lease;
            this.limit = limit;
            this.memoryPages = Math.min(memoryPages, Math.ceilDiv(limit, SADDLE_PAGE));
        }

        private void reserve(long amount) {
            charge(lease, amount);
            bytes += amount;
        }

        private void startPage(boolean resident) {
            if (count >= limit) throw new IllegalStateException("Saddle row bound exceeded");
            if (!resident) {
                if (run == null) {
                    reserve(PAGE_BYTES);
                    buffer = new int[WORDS * SADDLE_PAGE];
                    synchronized (lease) { run = Objects.requireNonNull(lease.openRun()); }
                }
                page = buffer;
                return;
            }
            if (kept >= memoryPages || run != null) throw new IllegalStateException("Invalid saddle page order");
            if (directory == null) {
                int slots = Math.ceilDiv(memoryPages, DIRECTORY);
                reserve(refs(slots));
                directory = new int[slots][][];
            }
            int block = kept / DIRECTORY;
            if (directory[block] == null) {
                reserve(refs(DIRECTORY));
                directory[block] = new int[DIRECTORY][];
            }
            int slots = Math.min(limit - count, SADDLE_PAGE);
            reserve(AdaptiveLeaves.arrayBytes(20L * slots));
            page = new int[WORDS * slots];
            directory[block][kept++ % DIRECTORY] = page;
        }

        private void append(long key, int first, int second, float height) {
            int offset = count % SADDLE_PAGE;
            if (page == null) startPage(kept < memoryPages);
            int at = offset * WORDS;
            page[at] = (int) (key >>> 32);
            page[at + 1] = (int) key;
            page[at + 2] = first;
            page[at + 3] = second;
            page[at + 4] = Float.floatToRawIntBits(height);
            count++;
            if (offset == SADDLE_PAGE - 1) seal();
        }

        private void seal() {
            if (page != null && run != null) run.write((count - 1) / SADDLE_PAGE - kept, page);
            page = null;
        }

        private int[] readPage(int index, int[] scratch) {
            if (index < kept) return directory[index / DIRECTORY][index % DIRECTORY];
            run.read(index - kept, scratch);
            return scratch;
        }

        int size() { return count; }
        long bytes() { return bytes; }

        Round6Contracts.Saddle get(int at) {
            Objects.checkIndex(at, count);
            int index = at / SADDLE_PAGE;
            if (index < kept) return row(readPage(index, null), at);
            synchronized (this) {
                return row(cachedPage(index), at);
            }
        }

        private int[] cachedPage(int index) {
            if (cached != index) {
                cached = -1;
                readPage(index, buffer);
                cached = index;
            }
            return buffer;
        }

        // Borrow the existing external buffer for one page. Check before I/O, including the short last page.
        void scan(SolveControl control, Consumer<Round6Contracts.Saddle> visitor) {
            for (int from = 0; from < count; ) {
                int index = from / SADDLE_PAGE;
                int to = from + Math.min(SADDLE_PAGE, count - from);
                control.check();
                if (index < kept) {
                    visitPage(readPage(index, null), from, to, control, visitor);
                } else {
                    synchronized (this) {
                        visitPage(null, from, to, control, visitor);
                    }
                }
                from = to;
            }
        }

        private void visitPage(int[] resident, int from, int to, SolveControl control, Consumer<Round6Contracts.Saddle> visitor) {
            int index = from / SADDLE_PAGE;
            for (int at = from; at < to; at++) {
                if (at != from && (at & 255) == 0) control.check();
                // A reentrant indexed read from a callback may have displaced this page.
                visitor.accept(row(resident != null ? resident : cachedPage(index), at));
            }
        }

        private static Round6Contracts.Saddle row(int[] words, int at) {
            int offset = at % SADDLE_PAGE * WORDS;
            return new Round6Contracts.Saddle(words[offset], words[offset + 1], words[offset + 2],
                words[offset + 3], Float.intBitsToFloat(words[offset + 4]));
        }

        @Override public void close() {
            if (bytes == 0) return;
            count = 0;
            directory = null;
            page = buffer = null;
            try {
                if (run != null) run.close();
            } finally {
                run = null;
                long amount = bytes;
                bytes = 0;
                retire(lease, amount);
            }
        }
    }

    /** Each band keeps at most one half-full hash table. Its full pages have exact, implicit
     * run boundaries. Only the last page stays in the table and needs no separate row copy. */
    static final class PassTable {
        private final SaddleBuilder work;
        private long[] keys;
        private int[] first, second, order;
        private float[] height;
        private int used, edges, changes;
        private boolean sorted;
        private SaddleRows full;

        private PassTable(SaddleBuilder work) { this.work = work; }

        void offer(int a, int b, int i, int j, float h) {
            long key = ((long) Math.min(a, b) << 32) | Math.max(a, b);
            if (keys == null) allocate(work.initial);
            if (used == keys.length / 2) {
                if (used < SADDLE_PAGE) grow();
                else flush();
            }
            put(key, a < b ? i : j, a < b ? j : i, h);
            sorted = false;
        }

        private void put(long key, int i, int j, float h) {
            long mixed = (key ^ (key >>> 33)) * 0xff51afd7ed558ccdL;
            int at = (int) (mixed ^ (mixed >>> 33)) & (keys.length - 1);
            while (keys[at] != 0 && keys[at] != key) at = (at + 1) & (keys.length - 1);
            if (keys[at] == 0) {
                keys[at] = key;
                used++;
            } else if (reject(h, i, j, height[at], first[at], second[at])) {
                return;
            }
            first[at] = i;
            second[at] = j;
            height[at] = h;
        }

        private void allocate(int capacity) {
            work.reserve(tableBytes(capacity));
            keys = new long[capacity];
            first = new int[capacity];
            second = new int[capacity];
            height = new float[capacity];
        }

        private void grow() {
            int oldCapacity = keys.length;
            rehash();
            work.release(tableBytes(oldCapacity));
        }

        private void rehash() {
            long[] old = keys;
            int[] oldFirst = first, oldSecond = second;
            float[] oldHeight = height;
            allocate(Math.multiplyExact(old.length, 2));
            used = 0;
            for (int at = 0; at < old.length; at++) {
                if (old[at] != 0) put(old[at], oldFirst[at], oldSecond[at], oldHeight[at]);
            }
        }

        private void flush() {
            sort();
            if (full == null) full = SaddleRows.open(work.lease, work.fullLimit, work.memoryPages);
            full.startPage(work.claimPage());
            for (int slot : order) full.append(keys[slot], first[slot], second[slot], height[slot]);
            Arrays.fill(keys, 0);
            used = 0;
        }

        // The only sort scratch is a page of slot numbers. No library run detection or auxiliary array.
        private void sort() {
            if (used == 0 || sorted) return;
            if (order == null) {
                work.reserve(AdaptiveLeaves.arrayBytes(4L * used));
                order = new int[used];
            }
            int next = 0;
            for (int i = 0; i < keys.length; i++) if (keys[i] != 0) order[next++] = i;
            for (int at = used / 2 - 1; at >= 0; at--) sift(at, used);
            for (int end = used - 1; end > 0; end--) {
                int slot = order[end];
                order[end] = order[0];
                order[0] = slot;
                sift(0, end);
            }
            sorted = true;
        }

        private void sift(int at, int end) {
            int slot = order[at];
            while (at < end / 2) {
                int child = at * 2 + 1;
                if (child + 1 < end && keys[order[child]] < keys[order[child + 1]]) child++;
                if (keys[order[child]] <= keys[slot]) break;
                order[at] = order[child];
                at = child;
            }
            order[at] = slot;
        }
    }

    /** A cursor reads a sorted table suffix or a contiguous range of whole pages. Equal keys
     * keep their original band and run order, including the first raw zero on an exact tie. */
    private static final class Cursor {
        private PassTable table;
        private SaddleRows rows;
        private int[] page;
        private int at, end, ordinal;
        private long key;
        private int first, second;
        private float height;

        private void load(SaddleBuilder work, boolean intermediate) {
            if (table != null) {
                int slot = table.order[at];
                key = table.keys[slot];
                first = table.first[slot];
                second = table.second[slot];
                height = table.height[slot];
            } else {
                int offset = at % SADDLE_PAGE * WORDS;
                if (offset == 0) {
                    int index = at / SADDLE_PAGE;
                    int[] scratch = intermediate && index >= rows.kept ? work.buffer(ordinal) : rows.buffer;
                    page = rows.readPage(index, scratch);
                }
                key = ((long) page[offset] << 32) | page[offset + 1];
                first = page[offset + 2];
                second = page[offset + 3];
                height = Float.intBitsToFloat(page[offset + 4]);
            }
        }

        private boolean before(Cursor right) {
            return key < right.key || key == right.key && ordinal < right.ordinal;
        }

        private void clear() {
            table = null;
            rows = null;
            page = null;
        }
    }

    static final class SaddleBuilder implements AutoCloseable {
        private final SaddleLease lease;
        private final int memoryPages, fullLimit, initial;
        private final PassTable[] bands = new PassTable[DIVIDE_BANDS];
        private final Cursor[] heap = new Cursor[HEADS];
        private final int[][] buffers = new int[MERGE][];
        private long bytes = BUILD_BYTES;
        private int claimed, heads, active;
        private boolean closing;
        private volatile Throwable failure;

        static SaddleBuilder open(int nodes, SaddleLease lease) {
            int memoryPages = lease.inMemoryPages();
            maxPages(nodes, memoryPages);
            charge(lease, BUILD_BYTES);
            try {
                return new SaddleBuilder(nodes, lease, memoryPages);
            } catch (RuntimeException | Error failure) {
                retire(lease, BUILD_BYTES);
                throw failure;
            }
        }

        private SaddleBuilder(int nodes, SaddleLease lease, int memoryPages) {
            this.lease = lease;
            this.memoryPages = memoryPages;
            int rows = 4 * Math.ceilDiv(nodes, DIVIDE_BANDS);
            this.initial = initialCapacity(rows);
            this.fullLimit = rows / SADDLE_PAGE * SADDLE_PAGE;
            for (int b = 0; b < DIVIDE_BANDS; b++) bands[b] = new PassTable(this);
            for (int i = 0; i < HEADS; i++) heap[i] = new Cursor();
        }

        PassTable band(int band) { return bands[band]; }

        // Interruption of an uncontrolled pool can leave borrowed pages in flight.
        // Stop new borrows and transfer cleanup to the last borrower without waiting.
        private synchronized PassTable enter(int b) {
            if (closing || failure != null) return null;
            active++;
            return bands[b];
        }

        private void leave() {
            synchronized (this) {
                if (--active != 0 || !closing) return;
            }
            releaseAll(failure);
        }

        private synchronized Throwable failed(Throwable thrown) {
            if (failure == null) failure = thrown;
            return failure;
        }

        private void checkFailure() {
            if (failure instanceof RuntimeException rejected) throw rejected;
            if (failure instanceof Error error) throw error;
        }

        private synchronized boolean claimPage() {
            if (claimed == memoryPages) return false;
            claimed++;
            return true;
        }

        private synchronized void reserve(long amount) {
            charge(lease, amount);
            bytes += amount;
        }

        private synchronized void release(long amount) {
            bytes -= amount;
            retire(lease, amount);
        }

        private int[] buffer(int index) {
            if (buffers[index] == null) {
                reserve(PAGE_BYTES);
                buffers[index] = new int[WORDS * SADDLE_PAGE];
            }
            return buffers[index];
        }

        SaddleRows finish(SolveControl control) {
            int limit = 0;
            for (PassTable band : bands) {
                band.sort();
                limit = Math.addExact(limit, band.used);
                if (band.full != null) {
                    limit = Math.addExact(limit, band.full.count);
                    reduce(band, control);
                }
            }
            var result = SaddleRows.open(lease, limit, memoryPages);
            try {
                for (PassTable band : bands) {
                    if (band.full != null) add(null, band.full, 0, band.full.count, false);
                    if (band.used != 0) add(band, null, 0, band.used, false);
                }
                merge(result, false, control);
                result.seal();
                return result;
            } catch (RuntimeException | Error thrown) {
                closeRows(result, thrown);
                throw thrown;
            }
        }

        // Keep duplicates until the final reduction. Every intermediate run then has a known
        // length and position, without a per-run descriptor or a growing external index.
        private void reduce(PassTable band, SolveControl control) {
            int count = band.full.count;
            for (long width = SADDLE_PAGE; width < count; width = Math.multiplyExact(width, MERGE)) {
                var source = band.full;
                var next = SaddleRows.open(lease, count, source.kept);
                try {
                    for (long from = 0; from < count; from += width * MERGE) {
                        long end = Math.min(count, from + width * MERGE);
                        for (long at = from; at < end; at += width) {
                            add(null, source, (int) at, (int) Math.min(end, at + width), true);
                        }
                        merge(next, true, control);
                    }
                } catch (RuntimeException | Error thrown) {
                    closeRows(next, thrown);
                    throw thrown;
                }
                band.full = next;
                source.close();
            }
        }

        private void add(PassTable table, SaddleRows rows, int from, int end, boolean intermediate) {
            Cursor head = heap[heads];
            head.table = table;
            head.rows = rows;
            head.at = from;
            head.end = end;
            head.ordinal = heads++;
            head.load(this, intermediate);
        }

        private void merge(SaddleRows output, boolean intermediate, SolveControl control) {
            for (int at = heads / 2 - 1; at >= 0; at--) sift(at);
            int visited = 0;
            while (heads != 0) {
                long key = heap[0].key;
                int first = heap[0].first, second = heap[0].second;
                float height = heap[0].height;
                do {
                    if ((visited++ & 0xffff) == 0) control.check();
                    Cursor head = heap[0];
                    if (!reject(head.height, head.first, head.second, height, first, second)) {
                        first = head.first;
                        second = head.second;
                        height = head.height;
                    }
                    if (++head.at == head.end) {
                        head.clear();
                        heap[0] = heap[--heads];
                        heap[heads] = head;
                    } else {
                        head.load(this, intermediate);
                    }
                    sift(0);
                } while (!intermediate && heads != 0 && heap[0].key == key);
                if (!intermediate && !Float.isFinite(height)) throw new IllegalArgumentException("Invalid saddle");
                output.append(key, first, second, height);
            }
        }

        private void sift(int at) {
            Cursor root = heap[at];
            while (at < heads / 2) {
                int child = at * 2 + 1;
                if (child + 1 < heads && heap[child + 1].before(heap[child])) child++;
                if (!heap[child].before(root)) break;
                heap[at] = heap[child];
                at = child;
            }
            heap[at] = root;
        }

        private static Throwable closeRows(SaddleRows rows, Throwable primary) {
            try {
                rows.close();
            } catch (RuntimeException | Error secondary) {
                if (primary == null) return secondary;
                if (primary != secondary) primary.addSuppressed(secondary);
            }
            return primary;
        }

        @Override public void close() {
            synchronized (this) {
                if (closing) return;
                closing = true;
                if (active != 0) return;
            }
            releaseAll(failure);
        }

        private void releaseAll(Throwable primary) {
            Arrays.fill(heap, null);
            Arrays.fill(buffers, null);
            Throwable first = primary;
            for (PassTable band : bands) if (band.full != null) first = closeRows(band.full, first);
            Arrays.fill(bands, null);
            try {
                release(bytes);
            } catch (RuntimeException | Error secondary) {
                if (first == null) throw secondary;
                if (first != secondary) first.addSuppressed(secondary);
            }
            if (primary == null && first instanceof RuntimeException rejected) throw rejected;
            if (primary == null && first instanceof Error error) throw error;
        }
    }
}
