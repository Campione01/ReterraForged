package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/** The ledger of a solve is what it holds: every array once, none that is gone and none that belongs to the input. */
@ResourceLock(value = Resources.SYSTEM_PROPERTIES, mode = ResourceAccessMode.READ)
class EpochLedgerTest {
    /** In these regions the arrays of 1,024 numbers, with which many lists begin, end exactly at the end of one. The columns of the
     * 1,600 nodes with four and with two bytes a node do not, and in the smaller ones those with one byte do not either. */
    private static final HeapRegions[] REGIONS = {new HeapRegions(16 + 4 * 1024), new HeapRegions((16 + 4 * 1024) / 2)};

    @Test void everyStageCountsTheArraysThatExist() {
        for (boolean lent : new boolean[] {false, true}) check(lent, HeapRegions.NONE);
    }

    @Test void inRegionsEveryStageCountsWhatItsColumnsLeaveEmpty() {
        for (var regions : REGIONS) check(true, regions);
        check(false, REGIONS[1]);
    }

    private static void check(boolean lent, HeapRegions regions) {
        var run = new Run(lent, regions);
        var solved = HydrologySolver.solveForPublication(run.input);
        assertEquals(run.input.erosion.steps, run.epochs);
        assertTrue(run.conditioned > 0);
        assertEquals(List.of("network", "belt planing", "stored form", "packed"), run.stages);
        run.count("result", solved.state);
        int n = run.input.rain.length;
        var routing = solved.solve.routing;
        assertNull(routing.stack);
        assertNull(routing.direction);
        assertEquals(SolverColumns.published(n, regions),
            run.taken(new HeldArrays().from(solved.state.z, solved.state.flags, routing.receiver, routing.area), n));
        // The layers of single nodes aside, no epoch has a column that the bound per node does not know. Three belong to
        // the frame of the solver: the packed rock and the marks of the touched nodes and of the transaction.
        assertEquals(SolverColumns.EPOCHS - 3L + (lent ? 0 : 3L * Float.BYTES), run.columnsPerNode);
    }

    private static final class Run extends DriverLoanTest.Preparation implements ErosionSolver.MaterialLease {
        final List<String> stages = new ArrayList<>();
        int epochs, conditioned;
        long columnsPerNode;
        EpochEnvelope envelope;
        private final HeapRegions regions;

        Run(boolean lent, HeapRegions regions) {
            super(lent, 16, false);
            this.regions = regions;
        }

        @Override public HeapRegions regions() { return regions; }

        /** Of the arrays with the ends of the node columns. All others are short or in pages. */
        long taken(HeldArrays arrays, int nodes) { return arrays.bytes() + arrays.ends(regions, nodes); }

        /** The input, the settled columns and the runoff, which is charged with its climate. */
        private Object[] known(ErosionState state) {
            var known = new ArrayList<Object>(Arrays.asList(input.baseElevation, input.nodeKind, input.owned, input.erodibility, input.rain,
                state.z, state.flags, state.runoff));
            var routing = (FlowRouting) HeldArrays.field(topology, "flow");
            known.addAll(Arrays.asList(routing.receiver, routing.area, routing.stack, routing.direction));
            return known.toArray();
        }

        /** Behind the epochs only the basin labels are left of the topology. The write mask reads them too. */
        void count(String stage, ErosionState state) {
            var known = new ArrayList<Object>(Arrays.asList(known(state)));
            known.add(HeldArrays.field(topology, "basin"));
            var held = new HeldArrays(known.toArray()).from(state);
            var pack = state.packColumns;
            assertEquals(taken(held, state.lattice.size), ErosionSolver.publicationMaterial(state) + (pack == null ? 0L : pack.heldBytes(regions)),
                () -> stage + " " + held);
        }

        @Override public void epochCounts(EpochEnvelope.Counts counts) {
            assertNull(envelope);
            envelope = EpochEnvelope.of(counts, donorBound(counts.nodes()), saddleLease().inMemoryPages());
        }

        @Override public void reserveRollback(ErosionSolver.ProposalBudget budget) {
            epochs++;
            int n = state.lattice.size;
            var columns = state.epochColumns;
            assertTrue(columns.lendsToFlow());
            var held = new HeldArrays(known(state)).from(state, topology);
            var lent = new HeldArrays().from(columns);
            long steps = taken(lent, n) - columns.heldBytes(regions), marks = 3 * (n + regions.end(n));
            assertTrue(steps == 0 || steps == EpochColumns.lentBytes(n, regions), "the flow borrows three columns");
            // The heap of the flood is a list of the topology that the ledger counts like a column.
            long solver = taken(held, n) - steps + new HeldArrays().from(HeldArrays.field(topology, "heap")).ends(regions);
            assertEquals(solver, state.heldBytes() + topology.heldBytes() + columns.heldBytes(regions), held::toString);
            assertTrue(budget.live() >= solver + marks, "the marks and the packed rock come on top");
            // On so small a lattice the lists of the steps, which begin with a fixed length, weigh more than a column. The envelope has an
            // allowance for them. Both stay out here, so that they cannot hide a column that is missing there.
            long lists = budget.live() - solver - marks - BankCapacity.scratchBytes(n);
            assertTrue(lists >= 0 && lists <= EpochEnvelope.SHORT_LISTS, () -> lists + " " + budget);
            var most = envelope.epochs();
            assertTrue(budget.live() + budget.growth() - lists <= most.live() - EpochEnvelope.SHORT_LISTS, () -> lists + " " + budget + " " + most);
            assertTrue(budget.rollback() <= most.rollback(), () -> budget + " " + most);
            assertTrue(budget.total() - lists <= most.total() - EpochEnvelope.SHORT_LISTS, () -> lists + " " + budget + " " + most);
            assertEquals(0, held.columns(n) % n);
            columnsPerNode = Math.max(columnsPerNode, held.columns(n) / n);
            if (epochs == 1) {
                var routing = (FlowRouting) HeldArrays.field(topology, "flow");
                assertEquals(SolverColumns.input(n, regions), taken(new HeldArrays().from(input.baseElevation, input.erodibility, input.rain,
                    input.nodeKind, input.owned), n));
                assertEquals(SolverColumns.settled(n, regions), taken(new HeldArrays().from(state.z, state.flags, routing.receiver, routing.area,
                    routing.stack, routing.direction), n));
            }
        }

        @Override public void progress(String stage, double fraction) {
            super.progress(stage, fraction);
            if (stage.equals("conditioning") && state != null) {
                conditioned++;
                var held = new HeldArrays(known(state)).from(state, topology);
                assertTrue(taken(held, state.lattice.size) <= envelope.bootstrap().live() - EpochEnvelope.SHORT_LISTS, held::toString);
            }
            if (fraction == 0 && (stage.equals("network") || stage.equals("belt planing") || stage.equals("stored form"))) look(stage);
        }

        @Override void atPack() { look("packed"); }

        private void look(String stage) {
            stages.add(stage);
            count(stage, state);
        }

        @Override public void allocated(long bytes) {}
        @Override public void retire(long bytes) {}
    }
}
