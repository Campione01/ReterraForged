package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;

/** Exact tuple comparison for the D204 spill window. */
public final class SpillReaderFixture {
    private static final double ORIGIN_X = -18.0;
    private static final double ORIGIN_Z = -13.0;
    private static final double SPACING = 4.25;
    private static final double SEA = 64.0;
    private static final float[] BASES = {-0.0f, 0.0f, 62.0f, 63.5f, 64.0f, 65.0f, 80.0f, 105.125f};

    public static void main(String[] args) {
        var guarded = new SpillReader(form(true, false));
        var unguarded = new SpillReader(form(false, false));
        var confined = new SpillReader(form(true, true));
        var window = new SpillReader.Window();

        // Empty bins, complex supports, outside lattice, and an actual indexed channel.
        compareWindow(guarded, window, -23, -20, 224, false);
        // Tile borders, apron reads, and an absent tile. Interleave the rows to exercise the caches.
        compareWindow(guarded, window, 510, 520, 48, true);
        // Reopen the same scratch with a different form, changing its land-above-sea rule.
        compareWindow(unguarded, window, -23, -20, 224, true);
        // The stored change reaches only nodes admitted to terrain writes, and fades to the next node beside them.
        compareWindow(confined, window, -23, -20, 224, true);
        compareWindow(confined, window, 510, 520, 48, false);

        witness(guarded, window, worldX(4), worldZ(4), 90.0f, true, BlockSample.NONE, Double.NaN);
        witness(guarded, window, worldX(4), worldZ(4), 64.0f, true, BlockSample.NONE, Double.NaN);
        witness(unguarded, window, worldX(4), worldZ(4), 64.0f, true, BlockSample.SEA, SEA);
        witness(guarded, window, worldX(8), worldZ(8), 90.0f, true, BlockSample.FLOODPLAIN, Double.NaN);
        witness(guarded, window, worldX(12), worldZ(8), 90.0f, true, BlockSample.FILLED, Double.NaN);
        witness(guarded, window, worldX(16), worldZ(8), 90.0f, true, BlockSample.LAKE, 75.0);
        witness(guarded, window, worldX(20), worldZ(8), 105.0f, true, BlockSample.DEPOSIT, Double.NaN);
        witness(guarded, window, worldX(24), worldZ(8), 80.0f, true, BlockSample.TERRACE, Double.NaN);
        witness(guarded, window, worldX(28), worldZ(8), 90.0f, true, BlockSample.NONE, Double.NaN);
        witness(guarded, window, worldX(32), worldZ(8), 63.5f, true, BlockSample.SEA, SEA);
        witness(guarded, window, worldX(32), worldZ(8), 64.0f, true, BlockSample.NONE, Double.NaN);
        witness(guarded, window, worldX(40), worldZ(8), 90.0f, true, BlockSample.NONE, Double.NaN);
        witness(guarded, window, 181, 46, 90.0f, true, BlockSample.CHANNEL, 80.0);
        witness(guarded, window, worldX(44), worldZ(8), 90.0f, false, BlockSample.NONE, Double.NaN);
        witness(guarded, window, 530, 535, 90.0f, false, BlockSample.NONE, Double.NaN);
        System.out.println("PASS SpillReaderFixture");
    }

    private static void compareWindow(SpillReader reader, SpillReader.Window window, int x, int z, int edge, boolean interleave) {
        window.open(reader, x, z, edge);
        var expected = new BlockSample();
        var actual = new BlockSample();
        for (int row = 0; row < edge; row++) {
            int j = interleave ? ((row & 1) == 0 ? row / 2 : edge - 1 - row / 2) : row;
            for (int i = 0; i < edge; i++) {
                float base = BASES[(3 * i + 5 * j) % BASES.length];
                reader.reader().sampleForSpill(x + i, z + j, base, expected);
                window.sample(i, j, base, actual);
                compare(x + i, z + j, base, expected, actual);
            }
        }
    }

    private static void witness(SpillReader reader, SpillReader.Window window, int x, int z, float base,
                                boolean owned, byte landform, double water) {
        window.open(reader, x, z, 1);
        var expected = new BlockSample();
        var actual = new BlockSample();
        reader.reader().sampleForSpill(x, z, base, expected);
        if (expected.owned != owned || expected.landform != landform || bits(expected.water) != bits(water)) {
            throw new AssertionError("fixture witness at (" + x + ", " + z + ") reads " + tuple(expected)
                + " with landform " + expected.landform + ", expected " + landform);
        }
        window.sample(0, 0, base, actual);
        compare(x, z, base, expected, actual);
    }

    private static void compare(int x, int z, float base, BlockSample expected, BlockSample actual) {
        if (actual.owned != expected.owned || bits(actual.height) != bits(expected.height) || bits(actual.water) != bits(expected.water)) {
            throw new AssertionError("at (" + x + ", " + z + "), base " + base + ": expected " + tuple(expected) + ", got " + tuple(actual));
        }
    }

    private static long bits(double value) {
        return Double.doubleToRawLongBits(value);
    }

    private static String tuple(BlockSample sample) {
        return "(" + sample.owned + ", " + sample.height + ", " + sample.water + ")";
    }

    private static int worldX(int node) {
        return (int) (ORIGIN_X + node * SPACING);
    }

    private static int worldZ(int node) {
        return (int) (ORIGIN_Z + node * SPACING);
    }

    private static StoredForm form(boolean guard, boolean confined) {
        var read = new ReadParameters();
        if (!guard) {
            read.landAboveSea = 0.0;
            read.sideReach = 0.0;
        }
        read.confinedTerrainWrites = confined;
        var header = new StoredForm.Header(ORIGIN_X, ORIGIN_Z, SPACING, 132, 132, SEA, read);
        var tiles = new StoredForm.Tile[] {tile(header, 0, 0), tile(header, 1, 0), tile(header, 0, 1), null};

        int cellsX = 12, cellsZ = 12;
        int[] starts = new int[cellsX * cellsZ + 1];
        // Segment at x = 178..185, z = 46 lies in bin (6, 2) for this fractional index origin.
        Arrays.fill(starts, 2 * cellsX + 6 + 1, starts.length, 1);
        var vectors = ChannelVectors.of(new int[] {0, 2}, new float[] {178.0f, 185.0f}, new float[] {46.0f, 46.0f},
            new float[] {80.0f, 80.0f}, new float[] {2.0f, 2.0f}, new float[] {4.0f, 4.0f},
            new int[] {1}, new int[] {-1}, new byte[] {ChannelVectors.END_OCEAN}, new float[] {75.0f}, new int[] {1},
            -31.25, -29.5, cellsX, cellsZ, starts, new int[] {0});
        return new StoredForm(header, tiles, vectors);
    }

    private static StoredForm.Tile tile(StoredForm.Header header, int tx, int tz) {
        int edge = StoredForm.EDGE;
        short[] dz = new short[edge * edge];
        byte[] flags = new byte[edge * edge];
        for (int j = 0; j < edge; j++) {
            for (int i = 0; i < edge; i++) {
                int gx = tx * StoredForm.TILE - StoredForm.APRON_LO + i;
                int gz = tz * StoredForm.TILE - StoredForm.APRON_LO + j;
                if (gx < 0 || gz < 0 || gx >= header.width || gz >= header.height) continue;
                int e = j * edge + i;
                flags[e] = StoredForm.OWNED;
                dz[e] = (short) (gx <= 6 && gz <= 6 ? -64 : Math.floorMod(803 * gx - 357 * gz, 257) - 128);
            }
        }
        boolean confined = header.read.confinedTerrainWrites;
        byte[] flags2 = new byte[edge * edge];
        if (confined) {
            for (int e = 0; e < flags2.length; e++) {
                int gx = tx * StoredForm.TILE + e % edge, gz = tz * StoredForm.TILE + e / edge;
                // Whole patches with and without support, and single nodes of either kind.
                if ((gx / 9 + gz / 7) % 2 == 0 ^ (5 * gx + 3 * gz) % 11 == 0) flags2[e] = StoredForm.WRITE_SUPPORT;
            }
        }
        if (tx != 0 || tz != 0) return new StoredForm.Tile(tx, tz, dz, null, flags, null, null, null, confined ? flags2 : null);

        short[] elevation = new short[edge * edge];
        Arrays.fill(elevation, (short) (96 * 16));
        short[] lake = new short[edge * edge];
        short[] belt = new short[edge * edge];
        flags[node(8, 8)] |= StoredForm.FLOODPLAIN;
        flags[node(12, 8)] |= StoredForm.FILLED;
        int lakeNode = node(16, 8);
        flags[lakeNode] |= StoredForm.LAKE;
        elevation[lakeNode] = 72 * 16;
        lake[lakeNode] = 1;
        flags2[node(20, 8)] |= StoredForm.DEPOSIT | StoredForm.RAISED;
        flags2[node(24, 8)] |= 2;
        belt[node(28, 8)] = 1024;
        for (int j = 6; j <= 10; j++) {
            for (int i = 30; i <= 34; i++) {
                int e = node(i, j);
                flags[e] |= StoredForm.OCEAN;
                dz[e] = 64;
            }
        }
        flags2[node(33, 8)] |= StoredForm.RAISED;
        flags2[node(40, 8)] |= StoredForm.RAISED;
        flags[node(44, 8)] = (byte) StoredForm.OUTSIDE;
        return new StoredForm.Tile(tx, tz, dz, elevation, flags, lake, null, null, flags2, null, belt);
    }

    private static int node(int x, int z) {
        return (z + StoredForm.APRON_LO) * StoredForm.EDGE + x + StoredForm.APRON_LO;
    }
}
