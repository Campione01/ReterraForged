package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;
import java.util.concurrent.atomic.AtomicBoolean;

/** Binds the paired slope kernel to the checked epoch's limited valley footprint. */
final class EpochSlopeRelaxation {
    private static final int PROTECTED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED;
    private static final int BAND = 1024;
    private static final int WORDS_PER_TASK = 64;
    private static final int CHECK_INTERVAL = 1 << 16;

    private final Lattice lattice;
    private final CorrectionDiffusion.Paired diffusion;
    private final EpochWriteMask writeMask;
    // An owner in the last epoch: its cover before, a credit of two sums and what is retained of it, with both maps.
    private static final int FINAL_OWNER = 200;
    /** Hears of the lists of a pass, see {@link ErosionSolver.MaterialLease#kernelScratch}. */
    java.util.function.LongConsumer lists = bytes -> {};
    private final BitSet markedChannels = new BitSet();
    private final BitSet valley = new BitSet();
    private BitSet channels = new BitSet();

    EpochSlopeRelaxation(Lattice lattice, boolean pairsEnabled, EpochWriteMask writeMask) {
        this.lattice = lattice;
        this.diffusion = pairsEnabled ? new CorrectionDiffusion.Paired(lattice) : null;
        this.writeMask = writeMask;
    }

    long retainedFaceBytes() {
        return (diffusion == null ? 0L : diffusion.retainedFaceBytes()) + SolverColumns.bytes(channels)
            + SolverColumns.bytes(markedChannels) + SolverColumns.bytes(valley);
    }

    CorrectionDiffusion.Paired.Report apply(ErosionState state, FlowRouting flow, ErosionParameters p,
                                           EpochTransaction proposal, RowParallel workers) {
        var scope = scope();
        int nodes = scope.cardinality();
        // One worker lists the nodes of the scope and copies the owners among them.
        long selecting = 2L * Integer.BYTES * nodes;
        lists.accept(selecting);
        int[] eligible = workers.threads() > 1 && nodes >= 4 * BAND ? selectInBands(state, flow, p, proposal, workers, scope, nodes)
            : select(state, flow, p, proposal, scope, nodes);
        int count = eligible.length;
        if (count == 0) {
            lists.accept(-selecting);
            return new CorrectionDiffusion.Paired.Report(0, 0, 0, 0);
        }
        long owners = (long) (state.retainFinalSlopeMaterial ? FINAL_OWNER : Integer.BYTES) * count, old = diffusion.columnBytes();
        lists.accept(owners + diffusion.missingBytes(count) - selecting);

        // Planation has finished with its node list. Each of the next stages borrows it after a join.
        int[] scratch = state.epochColumns == null ? new int[count] : state.epochColumns.nodes();
        float[] before = proposal.captureSlopeGround(scratch);
        float[] coverBefore = state.retainFinalSlopeMaterial ? new float[count] : null;
        var credits = state.retainFinalSlopeMaterial ? new java.util.HashMap<Integer, double[]>() : null;
        if (coverBefore != null) {
            for (int i = 0; i < count; i++) coverBefore[i] = state.alluvium[eligible[i]];
        }
        var result = diffusion.apply(proposal, eligible, new BitSet(), channels, p, workers,
            credits == null ? null : (donor, recipient, volume, coarse) -> {
                var types = credits.computeIfAbsent(recipient, ignored -> new double[2]);
                types[coarse ? 1 : 0] += volume / lattice.cellArea();
            }, scratch);
        if (diffusion.columnBytes() != old) lists.accept(-old);
        verifyGrades(state, proposal, workers, before, eligible);
        if (credits != null) {
            var retained = new java.util.HashMap<Integer, ErosionState.SlopeCover>();
            for (var credit : credits.entrySet()) {
                int node = credit.getKey();
                int index = Arrays.binarySearch(eligible, node);
                if (index < 0) continue;
                double increase = (double) state.alluvium[node] - coverBefore[index];
                double[] types = credit.getValue();
                double knownTalus = Math.max(0.0, Math.min(types[1], increase - types[0]));
                double knownColluvium = Math.max(0.0, Math.min(types[0], increase - types[1]));
                if (Math.max(knownTalus, knownColluvium) < 1.0) continue;
                var kind = knownTalus >= knownColluvium ? Round6Contracts.Material.TALUS : Round6Contracts.Material.COLLUVIAL_SLOPE;
                retained.put(node, new ErosionState.SlopeCover(kind, (float) Math.max(knownTalus, knownColluvium),
                    state.z[node], state.alluvium[node]));
            }
            state.finalSlopeCover = java.util.Map.copyOf(retained);
        }
        lists.accept(-owners);
        return result;
    }

    private int[] select(ErosionState state, FlowRouting flow, ErosionParameters p, EpochTransaction proposal, BitSet scope, int nodes) {
        int[] slots = new int[nodes];
        channels.clear();
        int count = 0, visited = 0;
        for (int node = scope.nextSetBit(0); node >= 0; node = scope.nextSetBit(node + 1)) {
            if ((visited++ & (CHECK_INTERVAL - 1)) == 0) proposal.checkCancelled();
            if (!eligible(state, flow, node)) continue;
            slots[count++] = node;
            if (flow.area[node] >= p.areaChannel) channels.set(node);
        }
        return Arrays.copyOf(slots, count);
    }

    // One bit per node for the owners and for the channels among them, so no node list is longer than the result.
    private int[] selectInBands(ErosionState state, FlowRouting flow, ErosionParameters p, EpochTransaction proposal,
                                RowParallel workers, BitSet scope, int nodes) {
        poll(proposal, nodes);
        long[] owners = new long[Math.ceilDiv(lattice.size, Long.SIZE)], channel = new long[owners.length];
        int[] first = new int[Math.ceilDiv(owners.length, WORDS_PER_TASK) + 1];
        workers.forTasks(first.length - 1, task -> {
            int from = task * WORDS_PER_TASK * Long.SIZE, to = Math.min(lattice.size - from, WORDS_PER_TASK * Long.SIZE) + from;
            int count = 0;
            for (int node = scope.nextSetBit(from); node >= 0 && node < to; node = scope.nextSetBit(node + 1)) {
                if (!eligible(state, flow, node)) continue;
                count++;
                owners[node >>> 6] |= 1L << node;
                if (flow.area[node] >= p.areaChannel) channel[node >>> 6] |= 1L << node;
            }
            first[task + 1] = count;
        });
        poll(proposal, nodes);
        for (int task = 1; task < first.length; task++) first[task] += first[task - 1];
        int[] eligible = new int[first[first.length - 1]];
        workers.forTasks(first.length - 1, task -> {
            int next = first[task];
            for (int w = task * WORDS_PER_TASK; next < first[task + 1]; w++) {
                for (long bits = owners[w]; bits != 0; bits &= bits - 1) {
                    eligible[next++] = w * Long.SIZE + Long.numberOfTrailingZeros(bits);
                }
            }
        });
        channels = BitSet.valueOf(channel);
        return eligible;
    }

    // As often as a walk over so many nodes would ask.
    private static void poll(EpochTransaction proposal, int nodes) {
        for (int asked = 0; asked < nodes; asked += CHECK_INTERVAL) proposal.checkCancelled();
    }

    private void verifyGrades(ErosionState state, EpochTransaction proposal, RowParallel workers, float[] before, int[] owners) {
        // Only a closed grade needs the walk in owner and offset order, which names the first bad node.
        boolean walk = workers.threads() <= 1 || owners.length < 4 * BAND || anyClosedGrade(state, workers, before);
        for (int start = 0; start < owners.length; start += Math.min(CHECK_INTERVAL, owners.length - start)) {
            proposal.checkCancelled();
            if (!walk) continue;
            int node = firstClosedGrade(state, before, owners, start, Math.min(CHECK_INTERVAL, owners.length - start) + start);
            if (node >= 0) throw new IllegalStateException("paired slope closed a dry grade at node " + node);
        }
    }

    // Looks once at every node that moved or has a neighbour that did.
    private boolean anyClosedGrade(ErosionState state, RowParallel workers, float[] before) {
        long[] moved = new long[Math.ceilDiv(lattice.size, Long.SIZE)];
        int tasks = Math.ceilDiv(moved.length, WORDS_PER_TASK);
        workers.forTasks(tasks, task -> {
            int from = task * WORDS_PER_TASK * Long.SIZE, to = Math.min(lattice.size - from, WORDS_PER_TASK * Long.SIZE) + from;
            for (int node = from; node < to; node++) if (before[node] != state.z[node]) moved[node >>> 6] |= 1L << node;
        });
        var closed = new AtomicBoolean();
        workers.forTasks(tasks, task -> {
            for (int w = task * WORDS_PER_TASK, end = Math.min(moved.length - w, WORDS_PER_TASK) + w; w < end; w++) {
                long near = moved[w];
                for (int offset : lattice.offset) near |= bits(moved, (long) w * Long.SIZE + offset);
                for (; near != 0; near &= near - 1) {
                    if (gradeClosed(state, before, w * Long.SIZE + Long.numberOfTrailingZeros(near))) closed.set(true);
                }
            }
        });
        return closed.get();
    }

    /** The 64 bits from {@code at} on, zero outside the array. */
    private static long bits(long[] words, long at) {
        int word = (int) (at >> 6), shift = (int) at & 63;
        long low = word >= 0 && word < words.length ? words[word] >>> shift : 0;
        return shift == 0 || word + 1 < 0 || word + 1 >= words.length ? low : low | words[word + 1] << Long.SIZE - shift;
    }

    private int firstClosedGrade(ErosionState state, float[] before, int[] owners, int from, int to) {
        for (int i = from; i < to; i++) {
            int node = owners[i];
            if (before[node] == state.z[node]) continue;
            if (gradeClosed(state, before, node)) return node;
            for (int offset : lattice.offset) {
                if (gradeClosed(state, before, node + offset)) return node + offset;
            }
        }
        return -1;
    }

    boolean inValley(int node) { return writeMask == null ? valley.get(node) : writeMask.inValley(node); }

    /** Nodes that this and the settlement may change. For reading only. */
    BitSet scope() { return writeMask == null ? valley : writeMask.land(); }

    void markValley(ErosionState state, FlowRouting flow, ErosionParameters p, EpochTransaction proposal) {
        if (writeMask != null) return;
        int margin = Math.min(p.hillslopeZoneMargin, Math.max(lattice.width, lattice.height));
        for (int i = 0; i < flow.stackSize; i++) {
            if ((i & 0xFFFF) == 0) proposal.checkCancelled();
            int node = flow.stack[i];
            if (markedChannels.get(node) || !state.active(node)
                || !(state.lastDrop.get(node) > 0f) || flow.area[node] < p.areaHillslopeMax) continue;
            markedChannels.set(node);
            int x = node % lattice.width;
            int z = node / lattice.width;
            int fromX = Math.max(1, x - margin);
            int toX = Math.min(lattice.width - 2, x + margin);
            int toZ = Math.min(lattice.height - 2, z + margin);
            for (int row = Math.max(1, z - margin); row <= toZ; row++) {
                valley.set(row * lattice.width + fromX, row * lattice.width + toX + 1);
            }
        }
    }

    private boolean eligible(ErosionState s, FlowRouting flow, int node) {
        if ((s.flags[node] & PROTECTED) != 0 || (s.minElevation != null && Float.isFinite(s.minElevation.get(node)))
            || (s.floorRecord != null && s.floorRecord.step(node) != 0)) return false;
        int receiver = flow.receiver[node];
        if (receiver < 0 || s.lakeId.get(receiver) >= 0 || !stableDrop(s, node, receiver)) return false;
        for (int offset : lattice.offset) {
            int other = node + offset;
            if (!s.active(other) || s.lakeId.get(other) >= 0) continue;
            int lower = flow.receiver[other];
            if (lower == node) {
                if (!stableDrop(s, other, node)) return false;
            } else if (!descends(s, s.z, other, lower) && descends(s, s.z, other, node)) return false;
        }
        return true;
    }

    private static boolean stableDrop(ErosionState s, int from, int to) {
        if (!descends(s, s.z, from, to)) return false;
        // The two 0.45 caps leave at least a tenth of the frozen grade before float writes.
        // Leave room for reconstructing both ground heights from independently rounded cover and rock.
        float a = s.z[from], b = s.z[to];
        float h1 = s.alluvium[from], h2 = s.alluvium[to];
        // Float ULP is monotone in magnitude. Keep both subtractions in float.
        float largest = Math.max(Math.max(Math.abs(a), Math.abs(b)),
            Math.max(Math.abs(a - h1), Math.abs(b - h2)));
        largest = Math.max(largest, Math.max(Math.abs(h1), Math.abs(h2)));
        return (double) a - b > 64.0 * Math.ulp(largest);
    }

    private static boolean descends(ErosionState s, float[] ground, int node, int other) {
        if (other < 0 || s.wall(other)) return false;
        int lake = s.lakeId.get(other);
        float lower = lake < 0 ? ground[other] : Math.max(ground[other], s.lakeLevel[lake]);
        return lower < ground[node];
    }

    private static boolean gradeClosed(ErosionState s, float[] before, int node) {
        if (!s.active(node) || s.lakeId.get(node) >= 0) return false;
        for (int offset : s.lattice.offset) if (descends(s, s.z, node, node + offset)) return false;
        for (int offset : s.lattice.offset) {
            if (descends(s, before, node, node + offset)) return true;
        }
        return false;
    }
}
