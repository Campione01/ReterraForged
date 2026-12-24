package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedWriter;
import java.io.StringWriter;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegionalSpill.Grid;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SeamDemand.PortReason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillCases.Terrain;

class DrainageJoinsTest {
    @Test
    void onlyTheFormedSurfaceLosesOwnershipAtTheCoast() {
        var grid = new Grid(-17, -4, 8, 3, 1);
        var before = new Terrain(grid, 9);
        for (int x = 2; x <= 22; x++) before.dry(before.at(x, 4), 2);
        before.wet(before.at(1, 4), 0, 6);
        var after = before.copy();
        // The stored numeric value remains identical. Only classification changes.
        after.type[after.at(21, 4)] = RegionalSpill.MISSING;
        try (var rows = new RowParallel(2)) {
            var spill = SpillCases.spill(before, after, SpillCases.changed(before, after), rows);
            assertEquals(1, spill.counts().selected());
            compare(spill, before, after);
            assertEquals(6, spill.portLevel(0, grid.id(8, 4)));
            assertEquals(2, spill.portLevel(1, grid.id(8, 4)));
        }
    }

    @Test
    void againKeepsThePriorPortsAndReplacesOnlyTheCandidate() {
        var grid = new Grid(-8, -3, 8, 3, 1);
        var before = new Terrain(grid, 10f);
        for (int x = 2; x <= 22; x++) before.dry(before.at(x, 4), 1);
        before.wet(before.at(1, 4), 0, 2);
        var formed = before.copy();
        formed.dry(formed.at(3, 4), 5);
        var replacement = formed.copy();
        replacement.dry(replacement.at(3, 4), 8);
        try (var rows = new RowParallel(2)) {
            var cache = new RegionalSpill.Cache();
            var first = RegionalSpill.measure(grid, RegionalSpill.Surface.of(before), RegionalSpill.Surface.of(formed),
                null, new RegionalSpill.Workers(rows, null, SolveControl.NONE), cache, false);
            var next = first.again(RegionalSpill.Surface.of(replacement), SpillCases.changed(formed, replacement));
            assertNotNull(next);
            int port = grid.id(16, 4);
            assertEquals(5, first.portLevel(1, port));
            assertEquals(8, next.portLevel(1, port));
            assertEquals(2, next.portLevel(0, port));
            assertFalse(next.unchanged(2, 0));
            compare(first, before, formed);
            compare(next, before, replacement);
            cache.retire(null);
            assertThrows(IllegalStateException.class, () -> first.portLevel(1, port));
            assertThrows(IllegalStateException.class, () -> next.portLevel(1, port));

            var plan = SpillWorkspacePlan.forGrid(8, 3, 1, 2, true, false, false);
            assertEquals(2 * plan.newLevels(), plan.oldLevels());
            assertEquals(6L * 40960, plan.oldPanels());
            assertEquals(SpillQueuePages.bytes(grid.portCount()), plan.queue());
            assertEquals(plan.oldLevels() + plan.oldPanels(), plan.footprint().overlap());
        }
    }

    private static void compare(RegionalSpill spill, Terrain before, Terrain after) {
        float[] one = SpillCases.oracle(before), two = SpillCases.oracle(after);
        var grid = before.grid;
        spill.recover(new int[]{0, 1, 2}, panel -> {
            for (int i = 0; i < panel.level.length; i++) {
                int p = before.world(panel.x0 + i % grid.edge(), panel.z0 + i / grid.edge());
                assertEquals(Float.floatToRawIntBits(one[p]), Float.floatToRawIntBits(panel.oldLevel[i]));
                assertEquals(Float.floatToRawIntBits(two[p]), Float.floatToRawIntBits(panel.level[i]));
            }
            return panel.tx;
        }, ignored -> {});
    }

    @Test
    void planChargesOnlyOneFrontierAndCoversBothVersionsAndTheProof() {
        for (int[] dimensions : new int[][]{{79, 70}, {89, 91}}) {
            var grid = new Grid(0, 0, 512, dimensions[0], dimensions[1]);
            var normal = SpillWorkspacePlan.forGrid(512, grid.tilesX(), grid.tilesZ(), 16, false, true, false);
            var renewal = SpillWorkspacePlan.forGrid(512, grid.tilesX(), grid.tilesZ(), 16, true, false, false);
            assertEquals(40960L * grid.panels(), normal.oldPanels());
            assertEquals(Lease.array(4L * grid.portCount()), normal.oldLevels());
            assertEquals(normal.oldLevels(), normal.newLevels());
            assertTrue(normal.queue() >= 8L * grid.portCount());
            try (var proof = new SeamProof(grid, 16, Lease.none())) {
                assertEquals(proof.stats.bytes, normal.proof());
            }
            assertEquals(normal.queue(), renewal.queue());
            assertTrue(renewal.footprint().totalBytes() > normal.footprint().totalBytes());
            System.out.println("SPILL_PLAN " + grid.panels() + " ports=" + grid.portCount() + " normal=" + normal
                + " total=" + normal.footprint().totalBytes() + " again=" + renewal.footprint().totalBytes());
        }
    }

    @Test
    void theStepsOfACertificationEndAtTheWholePlan() {
        var empty = new RegionalSpill.Cache().retained();
        for (int[] dimensions : new int[][]{{79, 70}, {89, 91}}) {
            var grid = new Grid(0, 0, 512, dimensions[0], dimensions[1]);
            var whole = SpillWorkspacePlan.forGrid(512, grid.tilesX(), grid.tilesZ(), 16, false, true, false);
            var opening = SpillWorkspacePlan.soFar(grid, empty, 16, 0, 0, true, false);
            var last = SpillWorkspacePlan.soFar(grid, empty, 16, 16, grid.panels(), true, false);
            // Eight panels of a route walk, and the windows of the comparison.
            long routes = 8 * SpillWorkspacePlan.panelBytes(513 * 513, true);
            long windows = last.mutable() - whole.mutable();
            assertEquals(16 * (SpillWorkspacePlan.panelBytes(32 * 32, true) + 320 * 32 + 8192), windows);
            assertEquals(whole.footprint().totalBytes() - routes - whole.queue() + windows, last.footprint().totalBytes());
            assertEquals(2 * Lease.array(4L * grid.portCount()) + 16384 + 512L * grid.panels() + 3 * Lease.array(8192) + windows
                + whole.proof(), opening.footprint().totalBytes());
            long before = opening.footprint().totalBytes();
            for (int panels = 1; panels <= grid.panels(); panels++) {
                long next = SpillWorkspacePlan.soFar(grid, empty, 16, Math.min(16, panels), panels, true, false).footprint().totalBytes();
                assertTrue(next > before, panels + " panels");
                before = next;
            }
        }
    }

    @Test
    void theFirstPlanHoldsWhatTheCarryBrings() {
        var grid = new Grid(0, 0, 512, 3, 3);
        var empty = SpillWorkspacePlan.soFar(grid, new RegionalSpill.Cache().retained(), 4, 0, 0, true, false);
        var carried = new SpillWorkspacePlan.Retained(2, 1, 0, 5, 27_000_000, 200_000, 0);
        var opening = SpillWorkspacePlan.soFar(grid, carried, 4, 0, 0, true, false);
        assertEquals(empty.footprint().totalBytes() + carried.bytes(), opening.footprint().totalBytes());
        // Two of three workers find their arrays and one of them its frame.
        var three = SpillWorkspacePlan.soFar(grid, carried, 4, 3, 0, true, false);
        assertEquals(opening.workers() + SpillWorkspacePlan.slotBytes(513 * 513, 2048, true) + 2 * Lease.array(4 * 513 * 513)
            + 3 * (320 * 513 + 8192), three.workers());
    }

    @Test
    void auditAndOverlappingRequestsNeverIncreaseProductionDemand() {
        var grid = new Grid(-4, -1, 4, 3, 1);
        try (var trace = new SeamDemand(grid, 2, Lease.none(), 0, new BufferedWriter(new StringWriter()))) {
            trace.selection(new boolean[]{true, false, false});
            assertThrows(IllegalArgumentException.class, () -> trace.port(-3, 0, PortReason.HOLE));
            assertThrows(IllegalArgumentException.class, () -> trace.reference(new boolean[1]));
            trace.reference(new boolean[]{true, true, true});
            trace.port(0, 0, PortReason.RECOVERY); // shared with the selected panel
            trace.port(4, 1, PortReason.AUDIT_ONLY);
            trace.port(5, -1, PortReason.AUDIT_ONLY);
            trace.port(4, 1, PortReason.HOLE);
            trace.port(4, 1, PortReason.FINAL_TERRAIN);
            var ports = trace.ports();
            assertEquals(16, ports.initial());
            assertEquals(1, ports.extra());
            assertEquals(1, ports.auditOnly());
            assertEquals(2, ports.byReason()[PortReason.AUDIT_ONLY.ordinal()]);
        }
    }
}
