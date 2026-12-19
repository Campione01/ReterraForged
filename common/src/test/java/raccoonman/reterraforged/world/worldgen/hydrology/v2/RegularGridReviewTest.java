package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;

class RegularGridReviewTest {
    private static final class Coast implements AdaptiveDrainage.Source, AdaptiveDrainage.AllocationAdmission {
        final ArrayList<Long> grants = new ArrayList<>();
        final int[][] points;
        final ErosionState state;
        final AdaptiveEpochInput input;

        Coast(int width, int spacing, int[][] points) {
            this.points = points;
            var lattice = new Lattice(width, width, spacing);
            var land = new byte[lattice.size];
            var elevation = new float[lattice.size];
            var rain = new float[lattice.size];
            land[width + 2] = 1;
            elevation[width + 2] = 12;
            rain[width + 2] = 2;
            state = new ErosionState(lattice, elevation, land, rain, rain, 0);
            state.makeWall(width + 1);
            var extent = new Bounds(0, 0, width * spacing, width * spacing);
            var domain = new AdaptiveDrainage.Domain(extent, new AdaptiveDrainage.Profile(128, 32, 4),
                this, lattice.size, this);
            input = new AdaptiveEpochInput("coast", domain, (s, f) -> leaf -> leaf.site().base(), null, 16);
        }

        @Override public Coverage coverage(Bounds b) {
            int n = 0;
            for (var p : points) if (b.contains(p[0], p[1])) n++;
            return new Coverage(n, 0, 0, b.area() - n);
        }

        @Override public Site exactSample(int x, int z) {
            if (x == 8 && z == 9) return new Site(x, z, new Sample(0, 0), Kind.GUARD, Terminal.AUTHORIZED_PARTITION, 0);
            if (coverage(new Bounds(x, z, x + 1, z + 1)).owned() > 0) {
                return new Site(x, z, new Sample(12, 7), Kind.OWNED, Terminal.NONE, Round6Contracts.NO_KEY);
            }
            return null;
        }

        @Override public AdaptiveDrainage.Crossing crossing(AdaptiveDrainage.Leaf a, AdaptiveDrainage.Leaf b) {
            throw new AssertionError();
        }

        @Override public void request(long total, long resident, long material, AdaptiveDrainage.Allocation phase) {
            assertTrue(total >= resident);
            assertEquals(73, material);
            grants.add(total);
        }

        RegularDrainage engine(RowParallel rows) {
            var material = new EpochDrainage(state, new FlowRouting(state.lattice));
            return new RegularDrainage(input, 73, state, material, state.z0, rows, SolveControl.NONE);
        }
    }

    @Test void disconnectedPiecesUseTheirOwnOutletAndRunoff() {
        // The same inactive support contains an isolated pixel and a diagonal
        // neighbour of the active eastern corner. Only the latter may join it.
        var coast = new Coast(5, 8, new int[][]{{9, 9}, {15, 9}, {16, 8}});
        try (var rows = new RowParallel(1)) {
            var flow = (RegularFlow) coast.engine(rows).solveBase(new Round6Contracts.EpochKey("coast", 30, 30), rows, 73);
            int island = flow.mesh.owners[0], east = flow.mesh.owners[7];
            assertEquals(2, flow.exactGeometricArea(east));
            assertEquals(4.0, flow.weightedArea(east));
            assertTrue(island >= 0, "the isolated component must pin its own outlet");
            assertEquals(1, flow.exactGeometricArea(island));
            assertEquals(7.0, flow.weightedArea(island));
            assertEquals(Terminal.AUTHORIZED_PARTITION, flow.terminal(island));
            assertEquals(20L * 2, coast.grants.get(3) - coast.grants.get(2));
        }
    }

    @Test void sparseCensusChargesOnlyItsResidentColumnsBeforeRouting() {
        var sparse = new Coast(256, 1, new int[][]{{2, 1}});
        try (var rows = new RowParallel(1)) {
            sparse.engine(rows);
        }
        int n = sparse.state.lattice.size;
        assertEquals(4096L + 5L * n, sparse.grants.getFirst().longValue());
        assertTrue(sparse.grants.stream().allMatch(bytes -> bytes < 30L * n));
    }

    @Test void sparseRowLookupDoesNotReadOtherSupports() {
        var mask = new BitSet() {
            @Override public int nextSetBit(int index) { throw new AssertionError("unbounded suffix search"); }
            @Override public boolean get(int index) {
                assertTrue(index >= 62 && index < 66);
                return super.get(index);
            }
        };
        mask.set(1 << 20);
        assertFalse(RegularGrid.Layout.marked(mask, 62, 66));
        mask.set(65);
        assertTrue(RegularGrid.Layout.marked(mask, 62, 66));
    }

    @Test void denseSplitScanChecksWhileVisitingMarks() {
        var s = new Coast(96, 1, new int[][]{{2, 1}});
        var control = new SolveControl() {
            int probes;
            boolean armed;
            @Override public boolean cancelled() { return armed && ++probes == 2; }
            @Override public void progress(String stage, double fraction) {}
        };
        var grid = new RegularGrid(s.state, new EpochDrainage(s.state, new FlowRouting(s.state.lattice)), s.input, control);
        var mesh = new RegularGrid.Layout(grid);
        mesh.step = 4;
        var required = new BitSet(grid.cells);
        required.set(0, grid.cells);
        control.armed = true;
        assertThrows(CancellationException.class, () -> grid.needsSplit(mesh, required, true));
    }
}
