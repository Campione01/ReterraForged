package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm.*;

class ShoreLookupTest {
    private static final class Shore {
        final ReadParameters rp = new ReadParameters();
        final byte[] flags = new byte[EDGE * EDGE];
        final short[] ids = new short[flags.length];
        final short[] height = new short[flags.length];

        Shore() {
            rp.c4Hydraulics = true;
            Arrays.fill(flags, (byte) OWNED);
            Arrays.fill(height, (short) (190 / Z_QUANTUM));
        }

        int index(int x, int z) {
            return (z + APRON_LO) * EDGE + x + APRON_LO;
        }

        void wet(int x, int z, int id) {
            int at = index(x, z);
            flags[at] |= LAKE;
            ids[at] = (short) (id + 1);
            height[at] = (short) (110 / Z_QUANTUM);
        }

        StoredForm form(double origin, double spacing) {
            var h = new Header(VERSION, origin, origin, spacing, 256, 128, 63, rp);
            var channels = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0],
                new float[0], new float[0], new int[0], new int[0], new byte[0], new float[]{120, 140},
                new int[]{1, 1}, origin, origin, 1, 1, new int[2], new int[0]);
            return new StoredForm(h, new Tile[]{new Tile(0, 0, new short[flags.length], height, flags, ids), null}, channels);
        }
    }

    private static FluvialReader stored(StoredForm form) {
        return FluvialReader.fromStored(form.header, form.source(), form.vectors, AdaptiveFacts.EMPTY);
    }

    @Test void nearestCutAndHighestCardinalFloorKeepDifferentTieRules() {
        Shore s = new Shore();
        s.wet(40, 39, 0);
        s.wet(39, 40, 1);
        var out = new BlockSample();
        try (var reader = stored(s.form(0, 1))) {
            reader.sample(40, 40, 146, out);
            assertEquals(DryBankCut.contact(146, 121, 0, 6, s.rp.sideWallSlope), out.sideCut);
            reader.sample(40, 40, 108, out);
            assertEquals(140, out.floor);
            assertEquals(1, out.lake);
            s.rp.lakeShoreReach = 0;
            reader.sample(40, 40, 146, out);
            assertEquals(0, out.sideCut);
            reader.sample(40, 40, 108, out);
            assertEquals(140, out.floor);
        }
    }

    @Test void onlyTheScalarSearchCanCrossATileSeam() {
        Shore s = new Shore();
        s.wet(127, 39, 1);
        s.wet(126, 50, 0);
        var form = s.form(0, 1);
        var source = form.source();
        int[] reads = new int[2];
        TileSource tiles = (x, z) -> {
            reads[x]++;
            if (x == 1) throw new IllegalStateException("unavailable eastern tile");
            return source.tile(x, z);
        };
        try (var reader = FluvialReader.fromStored(form.header, tiles, form.vectors, AdaptiveFacts.EMPTY)) {
            assertArrayEquals(new int[2], reads);
            var out = new BlockSample();
            reader.sample(127, 40, 170, out);
            assertTrue(out.sideCut > 0);
            assertEquals(0, reads[1]);
            // The west neighbour precedes the east neighbour.
            reader.sample(127, 50, 170, out);
            assertEquals(0, reads[1]);
            // With just a diagonal lake on the west, east is needed first.
            assertThrows(IllegalStateException.class, () -> reader.sample(127, 49, 170, out));
            assertEquals(1, reads[1]);
        }
    }

    @Test void budgetCoversAllSlotsAndTheShiftedRows() {
        Shore s = new Shore();
        var form = s.form(0, 8);
        try (var reference = new FluvialReader(form); var reader = stored(form)) {
            long referenceBytes = 8L;
            assertEquals(64, reader.shorePatches.length);
            long slots = AdaptiveLeaves.arrayBytes(referenceBytes * reader.shorePatches.length);
            for (var patch : reader.shorePatches) {
                slots += 64L + AdaptiveLeaves.arrayBytes((long) patch.wet.length * Long.BYTES)
                    + AdaptiveLeaves.arrayBytes((long) patch.nearest.length * Integer.BYTES);
            }
            var surface = new LakeBasin.Surface(0, 0, RillPlan.EMPTY);
            // Joined divides add one array reference to the surface and one 32-bit mask per core row.
            long basin = 160L + referenceBytes
                + AdaptiveLeaves.arrayBytes((long) surface.joined.length * Integer.BYTES)
                + AdaptiveLeaves.arrayBytes((long) surface.raster.length * Short.BYTES)
                + AdaptiveLeaves.arrayBytes((long) surface.lake.length * Short.BYTES)
                + AdaptiveLeaves.arrayBytes((long) surface.owner.length * Short.BYTES)
                + AdaptiveLeaves.arrayBytes((long) surface.depth.length * Double.BYTES)
                + AdaptiveLeaves.arrayBytes((long) surface.floor.length * Double.BYTES)
                + AdaptiveLeaves.arrayBytes((long) surface.outlet.length * Integer.BYTES);
            assertEquals(slots + 4 * basin, reader.bytes() - reference.bytes());
            assertEquals(reader.bytes(), FluvialReader.actualReaderBytes(form.vectors, s.rp, false));
        }
    }

    @Test void placementReusesJustTheCurrentChunkOfTheMaterializedReader() {
        Shore s = new Shore();
        s.wet(7, 7, 0);
        s.wet(9, 7, 1);
        var form = s.form(0, 8);
        try (var scalar = new FluvialReader(form); var lane = scalar.placementLane()) {
            assertEquals(1, lane.shorePatches.length);
            var a = new BlockSample();
            var b = new BlockSample();
            for (int x = 5 * 8; x < 11 * 8; x++) {
                assertEquals(LakeColumns.shoreCut(scalar, x, 56, 170, form.tiles[0]),
                    LakeColumns.shoreCut(lane, x, 56, 170, form.tiles[0]));
                scalar.sampleBeforeShore(x, 7 * 8, 170, a);
                lane.sampleBeforeShore(x, 7 * 8, 170, b);
                assertEquals(a.height, b.height);
                assertEquals(a.sideCut, b.sideCut);
                assertEquals(a.absolute, b.absolute);
            }
        }
    }

    @Test void patchReuseMatchesScalarAcrossLevelsReachOwnershipAndNegativeCoordinates() {
        Shore s = new Shore();
        for (int z = 2; z < 126; z++) {
            for (int x = 2; x < 126; x++) {
                if ((x + 3 * z) % 7 == 0) s.wet(x, z, (x ^ z) & 1);
                int at = s.index(x, z);
                if ((3 * x + z) % 17 == 0) s.flags[at] &= ~OWNED;
                if ((x + z) % 13 == 0) {
                    s.flags[at] |= FILLED;
                    s.height[at] = (short) (120.5 / Z_QUANTUM + (x % 3) - 1);
                }
            }
        }
        var form = s.form(-520.25, 8.25);
        var a = new BlockSample();
        var b = new BlockSample();
        try (var scalar = new FluvialReader(form); var cached = stored(form)) {
            for (double reach : new double[]{2.5, 6, 16, 1, Math.sqrt(5), 6}) {
                s.rp.lakeShoreReach = reach;
                for (int chunk = -48; chunk < 48; chunk++) {
                    for (int p = 0; p < 256; p++) {
                        int x = 16 * (chunk % 27) + (p & 15), z = 16 * (chunk * 13 % 29) + (p >> 4);
                        double base = (p & 1) == 0 ? 105.75 : 165.125;
                        scalar.sample(x, z, base, a);
                        cached.sample(x, z, base, b);
                        assertEquals(Double.doubleToRawLongBits(a.height), Double.doubleToRawLongBits(b.height));
                        assertEquals(Double.doubleToRawLongBits(a.floor), Double.doubleToRawLongBits(b.floor));
                        assertEquals(Double.doubleToRawLongBits(a.sideCut), Double.doubleToRawLongBits(b.sideCut));
                        assertEquals(a.lake, b.lake);
                        assertEquals(a.landform, b.landform);
                    }
                }
            }
        }
    }
}
