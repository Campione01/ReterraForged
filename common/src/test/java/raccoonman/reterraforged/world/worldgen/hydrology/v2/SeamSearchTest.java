package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegionalSpill.Grid;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegionalSpill.Surface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegionalSpill.Workers;

class SeamSearchTest {
    @Test
    void identicalNarrowChannelHasDifferentExteriorConstraints() {
        var grid = new Grid(-7, -5, 8, 2, 1);
        var terrain = new SpillCases.Terrain(grid, 12);
        for (int x = 0; x < 13; x++) terrain.dry(terrain.at(x, 4), 2);
        var surface = Surface.of(terrain);
        try (var rows = new RowParallel(1); var proof = new SeamProof(grid, 1, Lease.none())) {
            var exterior = new RegionalSpill.Boundary() {
                @Override public boolean exteriorOutlet(int side, int x, int z) { return false; }
                @Override public void seed(int side, float[] levels) {
                    levels[grid.id(0, 4)] = side == 0 ? 3 : 7;
                }
                @Override public void visit(int side, int id, float level, IndexedSpillQueue heap) {}
            };
            var partial = new Workers(rows, null, SolveControl.NONE, null, null, null, proof);
            assertThrows(IllegalArgumentException.class, () -> partial.withBoundary(exterior));
            var workers = new Workers(rows, null, SolveControl.NONE).withBoundary(exterior);
            var spill = RegionalSpill.measure(grid, surface, surface, null, workers);
            int cut = grid.id(8, 4);
            assertEquals(3, spill.portLevel(0, cut));
            assertEquals(7, spill.portLevel(1, cut));
            assertTrue(spill.recovers(1, 0));
            // Mutation: treating the crop as a free outlet collapses the two answers.
            var open = SpillCases.spill(terrain, terrain, null, rows);
            assertEquals(2, open.portLevel(1, cut));
            assertThrows(AssertionError.class, () -> assertEquals(
                Float.floatToRawIntBits(spill.portLevel(1, cut)), Float.floatToRawIntBits(open.portLevel(1, cut))));
        }
    }

    @Test
    void rejectsAnUnmarkedNonfiniteActivationOutsideTheCut() {
        var grid = new Grid(0, 0, 16, 2, 1);
        var before = new SpillCases.Terrain(grid, 10);
        before.dry(before.at(16, 8), 1);
        before.dry(before.at(17, 8), Float.NaN);
        var after = before.copy();
        after.dry(after.at(3, 3), 9);
        try (var rows = new RowParallel(1); var proof = new SeamProof(grid, 1, Lease.none())) {
            var workers = new Workers(rows, null, SolveControl.NONE, null, null, null, proof);
            assertThrows(IllegalArgumentException.class, () ->
                RegionalSpill.measure(grid, Surface.of(before), Surface.of(after), new boolean[]{true, false}, workers));
        }
    }
}
