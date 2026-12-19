package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

class LocalSeamTest {
    private static final RegionalSpill.Grid GRID = new RegionalSpill.Grid(0, 0, 32, 6, 1);

    @Test
    void unchangedDrySeamDrainsOverTheSaddleInTheNextPanel() {
        assertTrue(DrainageJoins.localEnabled());
        var before = new SpillCases.Terrain(GRID, 10f);
        for (int x = 29; x <= 32; x++) before.dry(before.at(x, 16), 5f);
        before.dry(before.at(33, 16), 7f);
        before.wet(before.at(34, 16), 4f, 5f);
        var after = before.copy();
        after.dry(after.at(28, 16), 4f);

        var result = compare(before, after);
        long pit = DrainageJoins.key(28, 16);
        assertEquals(Map.of(pit, 7d), result.local.heights());
        assertTrue(result.stats.searched > 0);
        assertTrue(result.stats.locked > 0);
        assertEquals(0, result.stats.exhausted);
        assertTrue(result.local.panels().read() < result.fullReads);

        // Seal only the external escape on both surfaces. The same edit now fills to the wall.
        before.dry(before.at(33, 16), 10f);
        after.dry(after.at(33, 16), 10f);
        var sealed = SpillCases.plan(before, after, SpillCases.changed(before, after), 1);
        assertEquals(Map.of(pit, 10d), sealed.heights());
    }

    @Test
    void raisingTheSillChangesLevelsAcrossAnUneditedPanelBoundary() {
        var before = new SpillCases.Terrain(GRID, 10f);
        before.wet(before.at(26, 16), 4f, 5f);
        for (int x = 27; x <= 35; x++) before.dry(before.at(x, 16), 5f);
        before.dry(before.at(36, 16), 9f);
        before.wet(before.at(37, 16), 4f, 5f);
        var after = before.copy();
        after.dry(after.at(28, 16), 8f);

        var result = compare(before, after);
        assertEquals(1, result.local.panels().selected());
        assertTrue(result.stats.expanded > 0);
        assertEquals(7, result.local.fresh());
        assertEquals(8d, result.local.heights().get(DrainageJoins.key(35, 16)));
    }

    @Test
    void anOversizedCutExpandsInsteadOfGuessingItsLevel() {
        var before = new SpillCases.Terrain(GRID, 10f);
        for (int z = 8; z <= 24; z++) {
            for (int x = 10; x < 179; x++) before.dry(before.at(x, z), 5f);
        }
        before.dry(before.at(179, 16), 7f);
        before.wet(before.at(180, 16), 4f, 5f);
        var after = before.copy();
        after.dry(after.at(9, 16), 4f);

        var result = compare(before, after);
        assertTrue(result.stats.exhausted > 0);
        assertTrue(result.stats.expanded > 0);
        assertEquals(7d, result.local.heights().get(DrainageJoins.key(9, 16)));
    }

    private record Result(StitchedFillPlan.Plan local, int fullReads, SeamProof.Stats stats) {}

    private static Result compare(SpillCases.Terrain before, SpillCases.Terrain after) {
        var changed = SpillCases.changed(before, after);
        var full = SpillCases.plan(before, after, changed, 1);
        try (var pool = new RowParallel(2, null, SolveControl.NONE);
             var proof = new SeamProof(GRID, pool.threads(), BlockCompositionAssembly.Lease.none())) {
            var workers = new RegionalSpill.Workers(pool, null, SolveControl.NONE, null, "drainageJoins", null, proof);
            var local = StitchedFillPlan.measure(GRID, RegionalSpill.Surface.of(before), RegionalSpill.Surface.of(after),
                changed, workers);
            assertEquals(new StitchedFillPlan.Plan(full.heights(), full.fresh(), full.margin(), full.deepened(),
                full.grown(), full.enclosed(), full.volume(), full.deepest(), local.panels()), local);
            return new Result(local, full.panels().read(), proof.stats);
        }
    }
}
