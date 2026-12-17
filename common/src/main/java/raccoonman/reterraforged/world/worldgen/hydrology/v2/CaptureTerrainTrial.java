package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

/** A local material trial whose routing certificate is an exact whole-epoch rebuild. */
final class CaptureTerrainTrial {
    record Grade(int victim, int head, long oldOutlet, long newOutlet, int[] path, float[] targets, int continuation) {}

    record Debit(int node, double bedrockCubicBlocks, double coverCubicBlocks, double mobileCubicBlocks) {}

    record Receipt(int victim, CaptureEvidence.Result drainage, List<Debit> debits, double cutVolume, double largestCut,
                   int corridorStations) {}

    static Receipt evaluate(ErosionState state, EpochDrainage topology, CaptureEvidence.Baseline baseline,
                            RowParallel workers, SolveControl control, StageTimer timer, Grade grade,
                            boolean[] touched, RiverCapture.StepCount count, Predicate<Receipt> reserveEvent) {
        int[] path = grade.path();
        float[] targets = grade.targets();
        if (path.length == 0 || path.length != targets.length || state.supply == null) {
            throw new IllegalArgumentException("capture needs a material-backed corridor");
        }
        if (grade.oldOutlet() == grade.newOutlet() || !CaptureEvidence.dryOwned(state, grade.victim())
            || !CaptureEvidence.dryOwned(state, grade.head()) || !CaptureEvidence.dryOwned(state, grade.continuation())
            || topology.basinKey(grade.head()) != grade.newOutlet()) return null;

        int[] unique = path.clone();
        Arrays.sort(unique);
        for (int i = 1; i < unique.length; i++) if (unique[i] == unique[i - 1]) return null;

        float[] saved = new float[Math.multiplyExact(path.length, 4)];
        double largest = 0.0;
        int previous = grade.victim();
        for (int i = 0; i < path.length; i++) {
            int node = path[i];
            if (node < 0 || node >= state.lattice.size || node == grade.victim() || node == grade.continuation()
                || !adjacent(state.lattice, previous, node) || protectedCut(state, node)) return null;
            int at = i * 4;
            saved[at] = state.z[node];
            saved[at + 1] = state.alluvium == null ? 0f : state.alluvium[node];
            saved[at + 2] = state.supply[node];
            saved[at + 3] = state.deposited == null ? 0f : state.deposited[node];
            double cut = (double) saved[at] - targets[i];
            if (!Float.isFinite(targets[i]) || !(cut >= 0.0 && cut <= count.cutCap)) {
                count.rejectedCut++;
                return null;
            }
            if (!validThickness(saved[at + 1]) || !validThickness(saved[at + 2]) || !validThickness(saved[at + 3])) {
                throw new IllegalStateException("invalid layers before capture at node " + node);
            }
            largest = Math.max(largest, cut);
            previous = node;
        }
        if (!(largest > 0.0) || !adjacent(state.lattice, previous, grade.continuation())) return null;

        var former = baseline.snapshot(state, topology, grade.victim(), grade.oldOutlet(), control);
        if (former == null) return null;
        var key = topology.key();
        var changes = topology.changes();
        boolean accepted = false;
        boolean written = false;
        boolean rerouted = false;
        Throwable primary = null;
        try {
            double area = state.lattice.cellArea();
            double volume = 0.0;
            var debits = new ArrayList<Debit>();
            for (int i = 0; i < path.length; i++) {
                int at = i * 4;
                double cut = (double) saved[at] - targets[i];
                if (cut == 0.0) continue;
                int node = path[i];
                float mobile = (float) ((double) saved[at + 2] + cut);
                if (!validThickness(mobile) || !(mobile > saved[at + 2])) {
                    count.rejectedMaterial++;
                    return null;
                }
                float cover = remove(saved[at + 1], cut);
                double coverDebit = (double) saved[at + 1] - cover;
                double rockDebit = cut - coverDebit;
                state.z[node] = targets[i];
                state.supply[node] = mobile;
                if (state.alluvium != null) state.alluvium[node] = cover;
                if (state.deposited != null) state.deposited[node] = Math.min(cover, remove(saved[at + 3], cut));
                written = true;
                volume += cut * area;
                debits.add(new Debit(node, rockDebit * area, coverDebit * area, ((double) mobile - saved[at + 2]) * area));
            }
            control.check();
            if (!downhillGrade(state, grade)) {
                count.rejectedVerify++;
                return null;
            }
            rerouted = true;
            count.exactChecks++;
            // Only a routing rejection invalidates the candidate. Cancellation and storage failures abort the solve.
            try {
                topology.rebuild(key, workers, control, timer, 1.0);
            } catch (EpochDrainage.InvalidDrainage invalidTrial) {
                count.rejectedVerify++;
                return null;
            }
            if (!followsGrade(topology, grade, control) || !baseline.verifiedLakes(state, topology, control)) {
                count.rejectedVerify++;
                return null;
            }
            var current = CaptureEvidence.path(state, topology, grade.victim(), grade.newOutlet(), control);
            if (current == null || !(current.mouthBed < former.mouthBed())) {
                count.rejectedMouth++;
                return null;
            }
            var drainage = former.validate(state, topology, current, control);
            if (drainage == null) {
                count.rejectedOutletArea++;
                return null;
            }
            // The live path starts at the donor, then traverses every checked cut vertex before its uncut continuation.
            var receipt = new Receipt(grade.victim(), drainage, List.copyOf(debits), volume, largest, path.length);
            control.check();
            if (!reserveEvent.test(receipt)) {
                count.skippedShared++;
                return null;
            }
            if (state.corridor == null) state.corridor = new byte[state.lattice.size];
            for (int node : path) state.corridor[node] = 1;
            if (state.epochWriteMask != null) state.epochWriteMask.admitCapture(path);
            if (touched != null) for (Debit debit : debits) touched[debit.node()] = true;
            accepted = true;
            return receipt;
        } catch (RuntimeException | Error failure) {
            primary = failure;
            throw failure;
        } finally {
            if (!accepted && written) {
                try {
                    count.reverted++;
                    for (int i = 0; i < path.length; i++) {
                        int at = i * 4;
                        int node = path[i];
                        state.z[node] = saved[at];
                        if (state.alluvium != null) state.alluvium[node] = saved[at + 1];
                        state.supply[node] = saved[at + 2];
                        if (state.deposited != null) state.deposited[node] = saved[at + 3];
                    }
                    if (rerouted) {
                        timer.start("captureRollback");
                        topology.restore(key, changes);
                        count.rollbackChecks++;
                        timer.stop();
                    }
                } catch (RuntimeException | Error secondary) {
                    if (primary == null) throw secondary;
                    if (secondary != primary) primary.addSuppressed(secondary);
                }
            }
        }
    }

    /** Stored float cover may round up to the next representable amount removed. Keep the payable debit within the cut. */
    private static float remove(float before, double cut) {
        if (cut >= before) return 0f;
        float remaining = (float) (before - cut);
        return (double) before - remaining > cut ? Math.nextUp(remaining) : remaining;
    }

    private static boolean validThickness(float value) { return Float.isFinite(value) && value >= 0f; }

    static boolean protectedCut(ErosionState state, int node) {
        if (!CaptureEvidence.dryOwned(state, node) || state.lattice.onBorder(node)
            || (state.minElevation != null && state.minElevation[node] != Float.NEGATIVE_INFINITY)
            || (state.floorRecord != null && state.floorRecord.step(node) > 0)) return true;
        for (int offset : state.lattice.offset) {
            int neighbor = node + offset;
            if (state.lakeId[neighbor] >= 0 || (state.bandBase != null && state.bandBase[neighbor])) return true;
        }
        return false;
    }

    private static boolean adjacent(Lattice lattice, int a, int b) {
        return a != b && Math.abs(a % lattice.width - b % lattice.width) <= 1
            && Math.abs(a / lattice.width - b / lattice.width) <= 1;
    }

    private static boolean downhillGrade(ErosionState state, Grade grade) {
        float last = state.z[grade.victim()];
        for (int node : grade.path()) {
            if (!(state.z[node] < last)) return false;
            last = state.z[node];
        }
        return last > state.z[grade.continuation()];
    }

    private static boolean followsGrade(EpochDrainage topology, Grade grade, SolveControl control) {
        int node = grade.victim();
        boolean throughHead = false;
        for (int next : grade.path()) {
            if (topology.receiver(node) != next) return false;
            throughHead |= next == grade.head();
            node = next;
        }
        if (topology.receiver(node) != grade.continuation() || topology.basinKey(grade.head()) != grade.newOutlet()) return false;
        if (throughHead) return true;
        node = grade.continuation();
        for (int hops = 0; node >= 0; hops++) {
            if ((hops & 4095) == 0) control.check();
            if (node == grade.head()) return true;
            node = topology.receiver(node);
        }
        return false;
    }
}
