package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;

import static org.junit.jupiter.api.Assertions.*;

class ZeroChordTest {
    @Test void currentSlowsOnTheRealChordAtBothRepeatedEnds() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        int sea = (int) flat.header.seaLevel;
        var line = new GateFixtures.Drawn().at(512, 512, sea, 16).at(512, 512, sea, 16)
            .at(576, 512, sea, 16).at(576, 512, sea, 16);
        var v = GateFixtures.drawnVectors(flat, line);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        form.header.read.softWaters = true;
        try (var r = new FluvialReader(form)) {
            var out = new BlockSample();
            assertEquals(2.0 / 7, ChunkCurrent.strength(RiverCurrent.planned(r, 512, 512, sea, ColumnClass.PLACE_BED, out)));
            assertEquals(1.0 / 7, ChunkCurrent.strength(RiverCurrent.planned(r, 576, 512, sea, ColumnClass.PLACE_BED, out)));
        }
    }

    @Test void aLonePoolKeepsTheSameSideForPlacementAndContact() {
        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var pool = new GateFixtures.Drawn().at(512, 512, 100, 16).at(512, 512, 100, 16);
        var v = GateFixtures.drawnVectors(flat, pool);
        v.depth[0] = v.depth[1] = 4;
        var table = RiverTable.neutral(v, 1);
        table.barRight[0] = table.barRight[1] = 24;
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        form.header.read.softWaters = true;
        try (var r = new FluvialReader(form)) {
            var out = new BlockSample();
            r.sampleForPlacement(512, 507, 120, out);
            assertEquals(-5, RiverSection.offset(r, 0, 0, 512, 507));
            assertEquals(out.bed, RiverSection.bed(r, 0, 0, 100, 25.0 / 64, 512, 507, new BlockSample()));
        }
    }

    @Test void onlyTheTwoRealBanksCompeteInTheOuterBend() {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1", "heldBetweenRivers", "1");
        var line = new GateFixtures.Drawn().at(256, 512, 165, 56).at(512, 512, 163.67, 56)
            .at(512, 512, 163, 56).at(512, 768, 162, 56);
        var v = GateFixtures.drawnVectors(flat, line);
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(RiverTable.neutral(v, 1));
        form.header.read.softWaters = true;
        try (var r = new FluvialReader(form)) {
            assertEquals(2, RiverEdges.segment(r, 0, 256));
            var out = new BlockSample();
            var point = new RiverChoice();
            for (int x = 512; x <= 546; x++) {
                for (int z = 478; z <= 512; z++) {
                    point.begin().offer(r, 1, x, z);
                    assertEquals(-1, point.segment);
                    var window = ChannelWindow.at(r, x, z, ColumnComposer.channelCell(r.v, x, z), out);
                    window.locateBank(r, x, z, out);
                    assertTrue(window.nearest == 0 || window.nearest == 2);
                }
            }
        }
    }

    @Test void aVerticalDropKeepsItsPointAndTakesItsSideFromTheBrook() {
        hill(false, true);
        hill(true, true);
        hill(true, false);
    }

    private static void hill(boolean upstream, boolean downstream) {
        var flat = GateFixtures.flatForm(0, null, 0, 0, "riverSurface", "1", "heldBetweenRivers", "1",
            "sideReach", "32", "waterSearch", "32");
        var line = new GateFixtures.Drawn();
        if (upstream) line.at(256, 512, 165, 2);
        int q = upstream ? 1 : 0;
        line.at(512, 512, 163.67, 2).at(512, 512, 163, 2);
        if (downstream) line.to(512, 256, 162, 2, 8);
        var v = GateFixtures.drawnVectors(flat, line);
        var table = RiverTable.neutral(v, 1);
        table.types.type()[0] = RiverTypes.STEP_POOL;
        var form = new StoredForm(flat.header, flat.tiles, v).withRiverTable(table);
        form.header.read.valleySides = true;
        form.header.read.softWaters = true;
        try (var r = new FluvialReader(form)) {
            var out = new BlockSample();
            var edges = new RiverEdges();
            // A typed brook keeps the two adjacent block centres inside its strict wet radius.
            double width = Math.nextUp(2.0);
            for (int z = 452; z <= 572; z++) {
                for (int x = 452; x <= 572; x++) {
                    int dx = x - 512, dz = z - 512;
                    double radius = Math.sqrt(dx * dx + dz * dz);
                    double offset = RiverSection.offset(r, q, 0, x, z);
                    assertEquals((downstream ? dx : dz) < 0 ? -radius : radius, offset);
                    assertEquals(radius - width / 2, edges.pointDistance(r, q, 0, offset, x, z), 1e-12);
                    double hill = 198 + (dx + dz) * .125;
                    r.sampleForPlacement(x, z, hill, out);
                    assertTrue(Double.isFinite(out.height) && Double.isFinite(out.correction));
                    // The lowest plane is 162 and the bed cuts two blocks. Dry slopes stop at the water.
                    assertTrue(out.height >= (Double.isNaN(out.water) ? 162 : 160));
                }
            }
        }
    }
}
