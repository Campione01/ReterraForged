package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class RiverPackingTest {
    @Test
    void sharedCoursesKeepAbandonedFloorsOutOfTheJoinRaster() {
        var v = new TerraceFixtures.Valley(101, 10);
        v.river(7, 101, 0, 1_000_000);
        v.strip(9, 10, 3, 7, 1, 3, 3);
        var p = new ChannelNetwork.Parameters();
        p.naturalCourses = true;
        p.areaChannel = 100;
        p.widthCoefficient = 0.016;
        p.wiggle = p.meanderAmplitudeWavelengths = 0;
        var land = new byte[v.grid.size];
        java.util.Arrays.fill(land, HydrologyInput.LAND);
        var in = new HydrologyInput(0, 0, v.grid.spacing, v.grid.width, v.grid.height, 40,
            v.state.z0, land, land.clone(), v.state.kRock, v.state.rain,
            ErosionParameters.builder().set("terraces", "true").build(), p,
            new ReadParameters().set("cliffBands", "1").set("riserWidth", "9"), SolveControl.NONE)
            .withBlockBase(new TerraceDrainage.BlockBase(0, 0, (x, z) -> 101f));
        var solved = new ErosionSolver.Result();
        solved.state = v.state;
        solved.routing = v.routing;
        assertTrue(DrainageJoins.wanted(in));
        var net = HydrologySolver.referenceNetwork(in, v.state, solved, null, null, true, false);
        assertNotNull(net.terraces);
        assertEquals(3, net.terraces.counts[2][6]);
        for (int x = 10; x <= 12; x++) assertEquals(1, net.terraces.levels[v.at(x, 9)]);
        var before = HydrologySolver.joinReference(in, v.state, solved, land, new java.util.BitSet(),
            new byte[v.grid.size], net);
        assertEquals(ReadParameters.DEFAULT_RISER_WIDTH, before.header.read.riserWidth);
        for (var tile : before.tiles) {
            if (tile == null || tile.flags2 == null) continue;
            for (byte flags : tile.flags2) assertEquals(0, flags & StoredForm.TERRACE_MASK);
        }
        assertNull(HydrologySolver.referenceNetwork(in, v.state, solved, null, null, true, true).terraces);
    }

    @Test
    void referenceSharesOnlyTheUnchangedInputsToTheTwoReads() {
        var raw = ReleasedReadingTest.landmass();
        var formed = raw.withRiverTable(RiverTable.neutral(raw.vectors, raw.header.read.freeboard));
        var plain = new RiverPacking(null).reference(raw, formed, null, null);
        assertSame(formed.tiles, plain.tiles);
        assertSame(formed.vectors, plain.vectors);
        assertEquals(0, plain.header.read.cliffBands);
        assertEquals(1, formed.header.read.cliffBands);

        var earlier = ReleasedReadingTest.landmass().vectors;
        earlier.shoulder[0] = 142;
        var before = new RiverPacking(earlier).reference(raw, formed, null, null);
        assertSame(formed.tiles, before.tiles);
        assertSame(formed.vectors.table, before.vectors.table);
        assertSame(earlier.shoulder, before.vectors.shoulder);
        var base = new TerraceDrainage.BlockBase(0, 0, (x, z) -> (float) ReleasedReadingTest.ground(x, z));
        assertTrue(DrainageFootprint.select(before, formed, base).vectorFrames() > 0);
    }
}
