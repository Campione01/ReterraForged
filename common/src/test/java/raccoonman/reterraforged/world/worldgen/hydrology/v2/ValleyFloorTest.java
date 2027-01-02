package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm.*;

class ValleyFloorTest {
    private static final int W = 16, MID = W * 8 + 8;
    private final ReadParameters read = new ReadParameters();
    private final float[] dz = new float[W * W], floor = new float[W * W];
    private final byte[] flags = new byte[W * W], extra = new byte[W * W];

    ValleyFloorTest() {
        read.confinedTerrainWrites = true;
        read.c4Hydraulics = true;
        Arrays.fill(dz, -8);
        Arrays.fill(floor, 350);
        Arrays.fill(flags, (byte) OWNED);
        Arrays.fill(extra, (byte) WRITE_SUPPORT);
        for (int i = 0; i < W; i++) {
            flags[i * W + 8] |= FLOODPLAIN;
            floor[i * W + 9] = 380;
        }
    }

    private ErosionState state(int h) {
        var grid = new Lattice(W, W, h);
        var nativeBase = new float[grid.size];
        var owned = new byte[grid.size];
        Arrays.fill(nativeBase, 358);
        Arrays.fill(owned, (byte) 1);
        return new ErosionState(grid, nativeBase, owned, nativeBase, nativeBase, 63);
    }

    private FluvialReader reader(int h) {
        var header = new Header(VERSION, -64, -64, h, W, W, 63, read);
        int side = Math.ceilDiv(W * h, ChannelVectors.INDEX_CELL) + 1;
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0],
            new float[0], new float[0], new int[0], new int[0], new byte[0], new float[0],
            new int[0], -64, -64, side, side, new int[side * side + 1], new int[0]);
        var tiles = StoredForm.buildTiles(header, dz, floor, flags, new short[dz.length], new byte[dz.length], null, extra);
        return new FluvialReader(new StoredForm(header, tiles, vectors));
    }

    private void compare(int h) {
        var sampler = new ValleySection(state(h), -64, -64, dz, floor, flags, extra, read);
        var result = new BlockSample();
        try (var actual = reader(h)) {
            for (int z = 6 * h; z < 10 * h; z++) {
                for (int x = 6 * h; x < 10 * h; x++) {
                    for (float base : new float[]{343.125f, 358, 371.75f, 409.25f}) {
                        actual.sample(x - 64, z - 64, base, result);
                        double predicted = sampler.sample(x, z, (a, b) -> base);
                        assertEquals(Double.doubleToRawLongBits(result.height), Double.doubleToRawLongBits(predicted),
                            () -> "reader " + result.height + " projection " + predicted + " base " + base);
                    }
                }
            }
        }
    }

    @Test void mixedFloorReadsTheSameBitsForLiftsAndCuts() {
        for (int h : new int[]{8, 12, 16}) compare(h);
    }

    @Test void aDryFillMeetsTheFilteredFlankInsideItsLastHalfCell() {
        Arrays.fill(dz, 0);
        Arrays.fill(floor, 350);
        Arrays.fill(flags, (byte) OWNED);
        Arrays.fill(extra, (byte) 0);
        for (int i = 0; i < dz.length; i++) {
            if (i % W > 8) continue;
            flags[i] |= FILLED;
            if (i % W == 8) flags[i] |= CHANNEL; // The dry shoulder beside a surveyed stream.
            extra[i] = WRITE_SUPPORT;
            dz[i] = 18;
        }
        var out = new BlockSample();
        try (var old = reader(12)) {
            old.sample(32, 32, 332, out);
            assertEquals(349.5, out.height, 1.0e-9);
        }
        read.forProducer(35);
        try (var now = reader(12)) {
            FilterMark.read(now, 32, 32, 332, out);
            assertEquals(349.5, out.height, 1.0e-9);
            now.sample(20, 32, 332, out);
            assertEquals(332 + 3.0 * 18 * 18 / (21 * 19), out.height, 1.0e-9);
            for (int z = 26; z <= 38; z++) {
                double previous = 335;
                for (int x = 31; x <= 39; x++) {
                    now.sample(x, z, 332, out);
                    assertTrue(Double.isNaN(out.water));
                    assertTrue(out.height <= previous + 1e-9 && previous - out.height <= 1);
                    if (x >= 38) assertEquals(332, out.height);
                    previous = out.height;
                }
            }
            now.sample(20, 32, 351, out);
            assertEquals(351, out.height, 1.0e-9);
        }
    }

    @Test void cappedDistanceCompletesTheGradeBeforeTheNextEmptyChannelBin() {
        read.forProducer(35);
        int h = 32;
        Arrays.fill(dz, 18);
        Arrays.fill(floor, 350);
        Arrays.fill(flags, (byte) (OWNED | FILLED));
        var header = new Header(VERSION, -64, -64, h, W, W, 63, read);
        var vectors = ChannelVectors.index(read, new int[]{0, 2}, new float[]{76, 76}, new float[]{96, 160},
            new float[]{332, 332}, new float[]{2, 2}, new float[]{4, 4}, new int[]{1}, new int[]{-1},
            new byte[]{ChannelVectors.END_OCEAN}, null, null, null, new float[0], new int[0], -64, -64, W, W,
            null, false, null, null);
        assertTrue(ColumnComposer.channelCell(vectors, 127, 128) >= 0);
        assertEquals(-1, ColumnComposer.channelCell(vectors, 128, 128));
        var tiles = StoredForm.buildTiles(header, dz, floor, flags, new short[dz.length], new byte[dz.length], null, extra);
        try (var reader = new FluvialReader(new StoredForm(header, tiles, vectors))) {
            var out = new BlockSample();
            for (int x = 123; x <= 132; x++) {
                reader.sample(x, 128, 332, out);
                assertTrue(Double.isNaN(out.water));
                assertEquals(16, out.distanceToWater);
                assertEquals(332 + 8.0 * 18 * 18 / (26 * 19), out.height, 1.0e-9, "column " + x);
            }
        }
    }

    @Test void aDryMeadowFinishesBeforeAnyShoreSearchCanEnd() {
        read.forProducer(WATERFALLS_PRODUCER);
        read.softWaters = read.riverTable = read.valleySides = read.glaciers = true;
        // Leave a full spline apron east of the empty index bin.
        int width = W + 1, size = width * W;
        var lifts = new float[size];
        var levels = new float[size];
        var land = new byte[size];
        var support = new byte[size];
        var lakes = new short[size];
        Arrays.fill(lifts, 4 * width, size, 18);
        Arrays.fill(levels, 350);
        Arrays.fill(land, 0, 4 * width, (byte) (OWNED | OCEAN));
        Arrays.fill(land, 4 * width, size, (byte) (OWNED | FILLED));
        Arrays.fill(support, (byte) WRITE_SUPPORT);
        int centre = 8 * width + 7;
        land[centre] = OWNED | LAKE;
        levels[centre] = 344;
        lakes[centre] = 1;
        var header = new Header(VERSION, -64, -64, 16, width, W, 63, read);
        var tiles = StoredForm.buildTiles(header, lifts, levels, land, lakes, new byte[size], null, support);
        // Across a moved bank, a dry relict, the lake, a rill and an oxbow. Its last measured column
        // and the first miss are in the same bin. An ice roof starts at that miss.
        var lines = ChannelVectors.index(read, new int[]{0, 2, 4, 6},
            new float[]{-24, -24, 12, 12, 112, 112}, new float[]{0, 128, 0, 128, 0, 128},
            new float[]{347, 347, 332, 332, 332, 332}, new float[]{3, 3, 2, 2, 2, 2}, new float[]{16, 16, 8, 8, 8, 8},
            new int[]{1, 1, 1}, new int[]{-1, -1, -1},
            new byte[]{ChannelVectors.END_OCEAN, ChannelVectors.END_CLOSED, ChannelVectors.END_CLOSED},
            new byte[]{ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_PALEOCHANNEL, ChannelVectors.KIND_OXBOW},
            new int[]{-1, 0, 0}, new float[]{0, 1, 0.5f}, new float[]{350}, new int[]{1},
            -64, -64, 8, 8, null, true, null, null);
        var table = RiverTable.neutral(lines, 1);
        table.types.type()[0] = RiverTypes.MEANDERING;
        Arrays.fill(table.causes, 0, table.start[1], (byte) RiverTable.CAUSE_WATERING_PLACE);
        var ice = new GlacierIce.Builder();
        long roof = GlacierIce.pack(335, 336, 346, GlacierIce.SNOW, GlacierIce.BRIDGE);
        ice.row(129, 64, new long[]{roof}, 0, 1);
        var rills = RillPlan.of(List.of(new RillPlan.Column(82, 64, 330, 331, RillPlan.Role.CREEK)));
        var out = new BlockSample();
        var ground = new BlockSample();
        try (var reader = new FluvialReader(new StoredForm(header, tiles, lines.withTable(table).withGlaciers(ice.build(42))))) {
            assertEquals(ColumnComposer.channelCell(lines, 128, 64), ColumnComposer.channelCell(lines, 129, 64));
            assertEquals(-1, ColumnComposer.channelCell(lines, 160, 64));
            double meadow = 332 + 4.0 * 18 * 18 / (22 * 19);
            for (int x = -40; x <= 164; x++) {
                reader.sampleGround(x, 64, 332, ground);
                for (int snow = 0; snow <= 1; snow++) {
                    reader.sampleForPlacement(x, 64, 332, out, snow != 0, rills);
                    if (snow != 0) assertEquals(ground.height, out.height, 1e-9, "ground at " + x);
                    if (x == -24 || x == 48 || x == 112) assertTrue(Double.isFinite(out.water), "water at " + x);
                    if (x == 12) assertEquals(1, out.relict);
                    if (x == 81 && snow == 0) assertTrue(out.creekSide());
                    if (x == 128) assertEquals(12, out.distanceToWater);
                    if (x == 129) assertEquals(roof, reader.previewIce(x, 64, out));
                    if (x >= 128) {
                        assertTrue(Double.isNaN(out.water));
                        assertEquals(meadow, out.height, 1e-9, "old shore at " + x);
                        if (x > 128) assertEquals(16, out.distanceToWater);
                    }
                }
            }
            reader.sampleForPlacement(160, -48, 40, out, false);
            assertEquals(BlockSample.SEA, out.landform);
            assertEquals(0, out.distanceToWater);
        }
    }

    @Test void filledCellsAndFadedDepositsRetainTheirSeparateRoles() {
        for (int j = 0; j < dz.length; j++) {
            dz[j] -= (j % 17) * 0.03125f;
            floor[j] += (j % 5) * 0.0625f;
            if (j % 5 == 1) flags[j] |= FILLED;
            if (j % 7 == 2) extra[j] |= DEPOSIT;
            if (j % 9 == 0) extra[j] &= ~WRITE_SUPPORT;
        }
        compare(12);
        read.c4Hydraulics = false;
        compare(12);
    }

    @Test void eachTapMatchesThePairedQuantizedDisplacement() {
        int h = 12;
        var sampler = new ValleySection(state(h), -64, -64, dz, floor, flags, extra, read);
        for (float base : new float[]{340, 405}) {
            for (int node : new int[]{MID, MID + 1}) {
                double before = sampler.sample(8 * h, 8 * h, (x, z) -> base);
                double response = sampler.tap(8 * h, 8 * h, node);
                dz[node] += (float) Z_QUANTUM;
                floor[node] += (float) Z_QUANTUM;
                double after = sampler.sample(8 * h, 8 * h, (x, z) -> base);
                assertEquals(response, (after - before) / Z_QUANTUM, 1e-10);
                dz[node] -= (float) Z_QUANTUM;
                floor[node] -= (float) Z_QUANTUM;
            }
        }
    }

    @Test void switchingTheFloorReferenceInvalidatesTheHandoff() {
        var s = state(12);
        var flow = new FlowRouting(s.lattice);
        var memo = new ValleyGradeProjection.Memo(null, s, flow, read);
        assertTrue(memo.matches(null, s, flow, read));
        read.c4Hydraulics = false;
        assertFalse(memo.matches(null, s, flow, read));
    }
}
