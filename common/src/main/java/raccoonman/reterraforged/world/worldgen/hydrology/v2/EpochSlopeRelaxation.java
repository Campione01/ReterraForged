package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/** Binds the paired slope kernel to the checked epoch's limited valley footprint. */
final class EpochSlopeRelaxation {
    private static final int PROTECTED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED;
    private static final int BAND = 1024;
    private static final int CHECK_INTERVAL = 1 << 16;

    private final Lattice lattice;
    private final CorrectionDiffusion.Paired diffusion;
    private final EpochWriteMask writeMask;
    private final BitSet markedChannels = new BitSet();
    private final BitSet valley = new BitSet();
    private final BitSet channels = new BitSet();

    EpochSlopeRelaxation(Lattice lattice, boolean pairsEnabled, EpochWriteMask writeMask) {
        this.lattice = lattice;
        this.diffusion = pairsEnabled ? new CorrectionDiffusion.Paired(lattice) : null;
        this.writeMask = writeMask;
    }

    long retainedFaceBytes() {
        return diffusion == null ? 0L : diffusion.retainedFaceBytes();
    }

    CorrectionDiffusion.Paired.Report apply(ErosionState state, FlowRouting flow, ErosionParameters p,
                                           EpochTransaction proposal, RowParallel workers) {
        var scope = writeMask == null ? valley : writeMask.land();
        int[] slots = new int[scope.cardinality()];
        channels.clear();
        int count = select(state, flow, p, proposal, workers, scope, slots);
        if (count == 0) return new CorrectionDiffusion.Paired.Report(0, 0, 0, 0);

        // Keep the sorted owners immutable. The original selection buffer is scratch
        // for each subsequent stage, with a join before the next one borrows it.
        int[] eligible = Arrays.copyOf(slots, count);
        float[] before = proposal.captureSlopeGround(slots);
        float[] coverBefore = state.retainFinalSlopeMaterial ? new float[count] : null;
        var credits = state.retainFinalSlopeMaterial ? new java.util.HashMap<Integer, double[]>() : null;
        if (coverBefore != null) {
            for (int i = 0; i < count; i++) coverBefore[i] = state.alluvium[eligible[i]];
        }
        var result = diffusion.apply(proposal, eligible, new BitSet(), channels, p, workers,
            credits == null ? null : (donor, recipient, volume, coarse) -> {
                var types = credits.computeIfAbsent(recipient, ignored -> new double[2]);
                types[coarse ? 1 : 0] += volume / lattice.cellArea();
            }, slots);
        verifyGrades(state, proposal, workers, before, eligible, slots);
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
        return result;
    }

    private int select(ErosionState state, FlowRouting flow, ErosionParameters p, EpochTransaction proposal,
                       RowParallel workers, BitSet scope, int[] slots) {
        boolean split = workers.threads() > 1 && slots.length >= 4 * BAND;
        int count = 0;
        int visited = 0;
        for (int node = scope.nextSetBit(0); node >= 0; node = scope.nextSetBit(node + 1)) {
            if ((visited++ & (CHECK_INTERVAL - 1)) == 0) proposal.checkCancelled();
            if (split) {
                slots[count++] = node;
            } else if (eligible(state, flow, node)) {
                slots[count++] = node;
                if (flow.area[node] >= p.areaChannel) channels.set(node);
            }
        }
        if (!split) return count;

        // Filter in place within each disjoint slice. The sign bit carries channel
        // membership to the coordinator, the only writer of the shared BitSet.
        workers.forTasks(Math.ceilDiv(slots.length, BAND), band -> {
            int start = band * BAND, end = start + Math.min(BAND, slots.length - start);
            for (int i = start; i < end; i++) {
                int node = slots[i];
                if (!eligible(state, flow, node)) slots[i] = Integer.MAX_VALUE;
                else if (flow.area[node] >= p.areaChannel) slots[i] = node | Integer.MIN_VALUE;
            }
        });
        count = 0;
        for (int i = 0; i < slots.length; i++) {
            if ((i & (CHECK_INTERVAL - 1)) == 0) proposal.checkCancelled();
            int slot = slots[i];
            if (slot == Integer.MAX_VALUE) continue;
            int node = slot & Integer.MAX_VALUE;
            slots[count++] = node;
            if (slot < 0) channels.set(node);
        }
        return count;
    }

    private void verifyGrades(ErosionState state, EpochTransaction proposal, RowParallel workers, float[] before,
                              int[] owners, int[] scratch) {
        // Preserve cancellation boundaries and report the first bad node in the
        // original owner/offset order, independent of which band finishes first.
        for (int start = 0; start < owners.length; ) {
            proposal.checkCancelled();
            int base = start, size = Math.min(CHECK_INTERVAL, owners.length - base);
            int bands = Math.ceilDiv(size, BAND);
            if (workers.threads() > 1 && size >= 4 * BAND) {
                workers.forTasks(bands, band -> {
                    int from = base + band * BAND;
                    int to = from + Math.min(BAND, base + size - from);
                    scratch[band] = firstClosedGrade(state, before, owners, from, to);
                });
            } else {
                bands = 1;
                scratch[0] = firstClosedGrade(state, before, owners, base, base + size);
            }
            for (int band = 0; band < bands; band++) {
                if (scratch[band] >= 0) {
                    throw new IllegalStateException("paired slope closed a dry grade at node " + scratch[band]);
                }
            }
            start += size;
        }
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

    void protectOutside(BitSet protection) {
        protection.clear();
        protection.or(writeMask == null ? valley : writeMask.land());
        protection.flip(0, lattice.size);
    }

    void markValley(ErosionState state, FlowRouting flow, ErosionParameters p, EpochTransaction proposal) {
        if (writeMask != null) return;
        int margin = Math.min(p.hillslopeZoneMargin, Math.max(lattice.width, lattice.height));
        for (int i = 0; i < flow.stackSize; i++) {
            if ((i & 0xFFFF) == 0) proposal.checkCancelled();
            int node = flow.stack[i];
            if (markedChannels.get(node) || !state.active(node)
                || !(state.lastDrop[node] > 0f) || flow.area[node] < p.areaHillslopeMax) continue;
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
        if ((s.flags[node] & PROTECTED) != 0 || (s.minElevation != null && Float.isFinite(s.minElevation[node]))
            || (s.floorRecord != null && s.floorRecord.step(node) != 0)) return false;
        int receiver = flow.receiver[node];
        if (receiver < 0 || s.lakeId[receiver] >= 0 || !stableDrop(s, node, receiver)) return false;
        for (int offset : lattice.offset) {
            int other = node + offset;
            if (!s.active(other) || s.lakeId[other] >= 0) continue;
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
        int lake = s.lakeId[other];
        float lower = lake < 0 ? ground[other] : Math.max(ground[other], s.lakeLevel[lake]);
        return lower < ground[node];
    }

    private static boolean gradeClosed(ErosionState s, float[] before, int node) {
        if (!s.active(node) || s.lakeId[node] >= 0) return false;
        for (int offset : s.lattice.offset) if (descends(s, s.z, node, node + offset)) return false;
        for (int offset : s.lattice.offset) {
            if (descends(s, before, node, node + offset)) return true;
        }
        return false;
    }
}
