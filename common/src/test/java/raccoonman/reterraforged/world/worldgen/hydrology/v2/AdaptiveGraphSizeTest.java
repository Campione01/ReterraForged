package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

import static org.junit.jupiter.api.Assertions.*;

class AdaptiveGraphSizeTest {
    @Test
    void countsCertifiedDirectionsAndUniqueSourcesBeforeTheFirstHandback() {
        check(6, null, null, 4);
        check(6, null, new MaterialGrid(23, -1, 26, 10, 1), 4);
        // Inactive padding admits the shared incidence directory. No coarse sample
        // lies in the left-hand port supports [28,32) at spacing eight.
        assertTrue(AdaptiveIncidenceIndex.fitsLegacyIndex(1024));
        check(512, new AdaptiveIncidenceIndexTest.PackedStore(0), new MaterialGrid(24, -8, 257, 4, 8), 0);
    }

    private static void check(int columns, AdaptiveArcStorage storage, MaterialGrid grid, int donorPairs) {
        var frame = new Bounds(24, 0, 24 + 4 * columns, 8);
        var source = new Contacts(storage, grid);
        var handbacks = new ArrayList<long[]>();
        MaterialAdmission budget = (total, resident, material, resume) -> {
            if (resume) {
                assertNotNull(source.size);
                handbacks.add(new long[] {total, resident, material});
            }
        };
        var domain = new Domain(frame, new Profile(128, 32, 4), source, 8 * columns, budget);
        var drainage = new AdaptiveDrainage(domain, SolveControl.NONE, 733);
        var size = source.size;
        assertEquals(2 * columns, size.leaves());
        assertEquals(10, size.active());
        assertEquals(80, size.owned());
        assertEquals(5, size.ownedLeaves());
        assertEquals(4, size.terminalIds());
        assertEquals(2, size.seaTerminals());
        assertEquals(1, size.foreignTerminals());
        assertEquals(1, size.unownedTerminals());
        assertEquals(1, size.partitionTerminals());
        assertEquals(15, size.edges());
        assertEquals(3, size.terminalSources()); // 1, 3, 7
        assertEquals(6, size.ownedPairs()); // 12, 16, 17, 26, 67, 23
        assertEquals(3, size.portSources()); // 1, 2, 7
        assertEquals(10, size.mutableEdges());
        assertEquals(3, size.mutablePortEdges()); // 12, 17, 26
        assertEquals(donorPairs, size.donorPairs());
        var costs = AdaptiveMemoryProjection.afterGraph(size, 100, 100, 4, false, false);
        assertEquals(3, costs.saddles()); // three reachable outlet IDs have three pairs, U-N+K=4
        assertEquals(3, costs.ports());
        assertEquals(Math.min(3, donorPairs), costs.donors());
        assertEquals(new AdaptiveFlowStorage.Changes(15, true).bytesFor(10)
            + new AdaptiveFlowStorage.Changes(15).bytesFor(3), costs.changes());
        assertEquals(0, costs.corridor());
        assertEquals(drainage.retainedGeometryBytes(), size.retainedBytes());
        assertEquals(733, size.initialMaterial());
        assertTrue(size.retainedPayload() > 0);
        assertEquals(1, handbacks.size());
        assertArrayEquals(new long[] {size.retainedBytes(), size.retainedPayload(), size.initialMaterial()}, handbacks.getFirst());
    }

    @Test
    void terminalPortCanRequestAReplacementWithoutAnyGeometricDonor() {
        var graph = new GraphSize(new Bounds(0, 0, 8, 4), 16, 2, 2, 2, 1, 64, 0, 1024,
            1, 1, 1, 0, 1, 0, 0, 1, 0, 0, 0, 0, 512, 0);
        var bound = AdaptiveMemoryProjection.afterGraph(graph, 81, 81, 49, false, false);
        assertEquals(0, bound.donors());
        assertEquals(1, bound.ports());
        assertEquals(611_760, bound.materialProjectionBound());
        // Without donorBound, one selected port requests the complete 81-slot
        // first page, its directory and the donor index. The entry stays empty.
        assertEquals(619_440, bound.callbackIncrementBound());
        assertEquals(bound.callbackIncrementBound(), bound.validation());
        var grid = new Lattice(9, 9, 8);
        var state = new ErosionState(grid, new float[81], new byte[81], new float[81], new float[81], 0);
        var proposal = new EpochTransaction(state, new EpochDrainage(state, new FlowRouting(grid)),
            ErosionParameters.builder().build(), SolveControl.NONE, null);
        assertEquals(bound.materialProjectionBound(), ErosionSolver.validationIncrement(81, 81, 1, 0, true, true, proposal));
        assertEquals(bound.callbackIncrementBound(), ErosionSolver.validationIncrement(81, 81, 1, 81, true, true, proposal));
    }

    @Test
    void theReceiverForestExcludesAtLeastNMinusKDistinctPairsFromTheSaddles() {
        var frame = new Bounds(0, 0, 257, 257);
        var graph = new GraphSize(frame, 4097, 125, 100, 99, 199, 64, 0, 50000,
            19, 80, 10, 72, 51, 134, 40, 19, 0, 0, 0, 9, 40000, 7000);
        var bound = AdaptiveMemoryProjection.afterGraph(graph, 81, 81, 8, false, false);
        assertEquals(2, bound.saddles());
        assertEquals(8, bound.donors());
        assertEquals(51, bound.ports());
        assertEquals(5 * 20992, bound.replay());
        // The complete projection bound includes the donor indices of both, two 81-slot
        // row pages, one saved volume column and the eight published rows.
        assertEquals(16_176, ErosionSolver.materialBound(81, 8, true));
        assertEquals(FlowRouting.stackGrowthBytes(81) + 524_848 + 16_176, bound.validation());
    }

    // Two rows of 4x4 leaves. Only contacts across x=32 (the bar) are ports.
    // Sea leaves 0 and 5 share an outlet. All padding to the right is inactive.
    // 0 1 | 2 3 4
    // 5 6 | 7 8 9
    private static final class Contacts implements Source {
        private final AdaptiveArcStorage storage;
        private final MaterialGrid grid;
        private GraphSize size;

        Contacts(AdaptiveArcStorage storage, MaterialGrid grid) {
            this.storage = storage;
            this.grid = grid;
        }

        @Override public AdaptiveArcStorage arcStorage(int leaves, int pageSize) { return storage; }
        @Override public MaterialGrid materialGrid() { return grid; }
        @Override public void graphReady(GraphSize ready) {
            assertNull(size);
            size = ready;
        }
        @Override public boolean needsRefinement(Bounds support, int spacing, Coverage coverage) { return spacing > 4; }

        private static int cell(int x, int z) { return x >= 44 ? -1 : (x - 24) / 4 + 5 * (z / 4); }

        private static Kind kind(int id) {
            return switch (id) {
                case 0, 5 -> Kind.SEA;
                case -1, 4, 9 -> Kind.FOREIGN;
                case 8 -> Kind.GUARD;
                default -> Kind.OWNED;
            };
        }

        @Override public Coverage coverage(Bounds box) {
            int[] areas = new int[4];
            for (int z = box.z0(); z < box.z1(); z++) {
                for (int x = box.x0(); x < box.x1(); x++) areas[kind(cell(x, z)).ordinal()]++;
            }
            return new Coverage(areas[0], areas[1], areas[2], areas[3]);
        }

        @Override public Site exactSample(int x, int z) {
            int id = cell(x, z);
            Terminal terminal = switch (id) {
                case 0, 5 -> Terminal.SEA;
                case 4 -> Terminal.FOREIGN_FIXED;
                case 8 -> Terminal.AUTHORIZED_PARTITION;
                case 9 -> Terminal.UNOWNED_FIXED;
                default -> Terminal.NONE;
            };
            long outlet = terminal == Terminal.NONE ? Round6Contracts.NO_KEY : ((long) terminal.ordinal() << 40) + 1;
            return new Site(x, z, new Sample(1f, kind(id) == Kind.OWNED ? 1 : 0), kind(id), terminal, outlet);
        }

        @Override public Crossing crossing(Leaf from, Leaf to) {
            Bounds a = from.bounds(), b = to.bounds();
            int code = 10 * cell(a.x0(), a.z0()) + cell(b.x0(), b.z0());
            boolean fixed;
            switch (code) {
                case 15, 21, 61, 76, 34 -> fixed = true;
                case 10, 12, 16, 17, 26, 23, 32, 38, 39, 78 -> fixed = false;
                default -> { return null; }
            }
            int x = Math.clamp(b.x0(), a.x0(), a.x1() - 1), z = Math.clamp(b.z0(), a.z0(), a.z1() - 1);
            return new Crossing(x, z, Math.clamp(x, b.x0(), b.x1() - 1), Math.clamp(z, b.z0(), b.z1() - 1), 1f, fixed);
        }
    }
}
