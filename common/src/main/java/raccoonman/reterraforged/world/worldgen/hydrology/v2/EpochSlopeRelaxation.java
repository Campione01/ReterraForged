package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

/** Binds the paired slope kernel to the checked epoch's limited valley footprint. */
final class EpochSlopeRelaxation {
    private static final int PROTECTED = NodeFlags.FIXED | NodeFlags.LAKE_OUTLET | NodeFlags.FILLED;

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
        int count = 0;
        channels.clear();
        for (int node = scope.nextSetBit(0); node >= 0; node = scope.nextSetBit(node + 1)) {
            if ((node & 0xFFFF) == 0) proposal.checkCancelled();
            if (!eligible(state, flow, node)) continue;
            slots[count++] = node;
            if (flow.area[node] >= p.areaChannel) channels.set(node);
        }
        if (count == 0) return new CorrectionDiffusion.Paired.Report(0, 0, 0, 0);

        float[] before = proposal.captureGround();
        int[] eligible = Arrays.copyOf(slots, count);
        float[] coverBefore = state.retainFinalSlopeMaterial ? new float[count] : null;
        var credits = state.retainFinalSlopeMaterial ? new java.util.HashMap<Integer, double[]>() : null;
        if (coverBefore != null) {
            for (int i = 0; i < count; i++) coverBefore[i] = state.alluvium[eligible[i]];
        }
        var result = diffusion.apply(proposal, eligible, new BitSet(), channels, p, workers,
            credits == null ? null : (donor, recipient, volume, coarse) -> {
                var types = credits.computeIfAbsent(recipient, ignored -> new double[2]);
                types[coarse ? 1 : 0] += volume / lattice.cellArea();
            });
        for (int i = 0; i < count; i++) {
            if ((i & 0xFFFF) == 0) proposal.checkCancelled();
            int node = slots[i];
            if (before[node] == state.z[node]) continue;
            verifyGrade(state, before, node);
            for (int offset : lattice.offset) verifyGrade(state, before, node + offset);
        }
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
            if (lower == node && !stableDrop(s, other, node)) return false;
            if (!descends(s, s.z, other, lower) && descends(s, s.z, other, node)) return false;
        }
        return true;
    }

    private static boolean stableDrop(ErosionState s, int from, int to) {
        if (!descends(s, s.z, from, to)) return false;
        // The two 0.45 caps leave at least a tenth of the frozen grade before float writes.
        // Leave room for reconstructing both ground heights from independently rounded cover and rock.
        float a = s.z[from], b = s.z[to];
        float h1 = s.alluvium[from], h2 = s.alluvium[to];
        double ulp = Math.max(Math.max(Math.ulp(a), Math.ulp(b)),
            Math.max(Math.ulp(a - h1), Math.ulp(b - h2)));
        ulp = Math.max(ulp, Math.max(Math.ulp(h1), Math.ulp(h2)));
        return (double) a - b > 64.0 * ulp;
    }

    private static boolean descends(ErosionState s, float[] ground, int node, int other) {
        if (other < 0 || s.wall(other)) return false;
        int lake = s.lakeId[other];
        float lower = lake < 0 ? ground[other] : Math.max(ground[other], s.lakeLevel[lake]);
        return lower < ground[node];
    }

    private static void verifyGrade(ErosionState s, float[] before, int node) {
        if (!s.active(node) || s.lakeId[node] >= 0) return;
        for (int offset : s.lattice.offset) if (descends(s, s.z, node, node + offset)) return;
        for (int offset : s.lattice.offset) {
            if (descends(s, before, node, node + offset)) {
                throw new IllegalStateException("paired slope closed a dry grade at node " + node);
            }
        }
    }
}
