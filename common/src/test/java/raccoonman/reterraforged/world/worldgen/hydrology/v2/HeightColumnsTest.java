package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class HeightColumnsTest {
    /** Counts list reads and refuses a repeated column. */
    private static final class Columns implements HeightColumns {
        final TerraceDrainage.HeightSource single;
        int lists;

        Columns(TerraceDrainage.HeightSource single) { this.single = single; }

        @Override public float height(int x, int z) { return single.height(x, z); }

        @Override public void heights(int[] x, int[] z, int count, float[] heights) {
            lists++;
            var seen = new java.util.HashSet<Long>();
            for (int i = 0; i < count; i++) {
                assertTrue(seen.add((long) x[i] << 32 | Integer.toUnsignedLong(z[i])));
                heights[i] = single.height(x[i], z[i]);
            }
        }
    }

    @Test void theLastCoefficientOfASealedCellCountsOnlyOffTheGridLine() {
        var grid = new Lattice(10, 10, 8);
        float[] raw = new float[grid.size];
        byte[] flags = new byte[grid.size], extra = new byte[grid.size];
        Arrays.fill(raw, 150);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        flags[4 * 10 + 6] |= StoredForm.LAKE;
        var state = new ErosionState(grid, raw, flags.clone(), raw, raw, 62);
        var section = new ValleySection(state, 0, 0, new float[grid.size], raw, flags, extra, new ReadParameters());
        var list = new Columns((x, z) -> {
            assertEquals(32, x);
            return 150;
        });
        float[] base = new float[2], surface = new float[2];
        section.load(32, 32, 2, 1, list, base, surface, 0, 2);
        assertEquals(1, list.lists);
        assertArrayEquals(new float[]{150, Float.NEGATIVE_INFINITY}, base);
        assertArrayEquals(base, surface);
    }

    // Twelve and ten have no exact binary phase, so both weight paths are used.
    @ParameterizedTest
    @ValueSource(ints = {4, 8, 10, 12, 16})
    void aBlockGivesTheBitsOfItsColumns(int h) {
        var random = new Random(h);
        int w = 26, rows = 22, ox = -173, oz = 58;
        for (int round = 0; round < 6; round++) {
            var grid = new Lattice(w, rows, h);
            float[] raw = new float[grid.size], dz = new float[grid.size], floor = new float[grid.size];
            byte[] flags = new byte[grid.size], extra = new byte[grid.size];
            for (int i = 0; i < grid.size; i++) {
                raw[i] = 150 + 9 * random.nextFloat();
                dz[i] = random.nextInt(3) == 0 ? 0 : -40 * random.nextFloat();
                floor[i] = raw[i] + dz[i];
                flags[i] = (byte) (StoredForm.OWNED | (random.nextInt(4) == 0 ? StoredForm.FLOODPLAIN : 0)
                    | (random.nextInt(9) == 0 ? StoredForm.FILLED : 0) | (random.nextInt(60) == 0 ? StoredForm.LAKE : 0)
                    | (random.nextInt(60) == 0 ? StoredForm.CHANNEL : 0) | (random.nextInt(90) == 0 ? StoredForm.OCEAN : 0));
                if (random.nextInt(120) == 0) flags[i] = (byte) StoredForm.OUTSIDE;
                extra[i] = (byte) ((random.nextInt(5) == 0 ? 0 : StoredForm.WRITE_SUPPORT)
                    | (random.nextInt(12) == 0 ? StoredForm.DEPOSIT : 0) | (random.nextInt(150) == 0 ? StoredForm.ENTRENCHED : 0));
            }
            var read = new ReadParameters();
            read.c4Hydraulics = round % 2 == 0;
            var state = new ErosionState(grid, raw, flags.clone(), raw, raw, 62);
            // A knot outside the stored range must refuse, or not, exactly like the single column.
            boolean broken = round == 5;
            if (broken) {
                dz[11 * w + 13] = -1e6f;
                flags[11 * w + 13] = (byte) StoredForm.OWNED;
                extra[11 * w + 13] = (byte) StoredForm.WRITE_SUPPORT;
            }
            TerraceDrainage.HeightSource single = (x, z) -> Math.floorMod(x * 31 + z * 17, 211) == 0 ? Float.NaN
                : 150 + Math.floorMod(x * 7919 + z * 104729, 4001) / 317f;
            var section = new ValleySection(state, ox, oz, dz, floor, flags, extra, read);
            var windowed = section.reader();
            int column = 3, row = 2, width = w - 4;
            float[] cut = new float[width * (rows - 2)], bed = new float[cut.length];
            for (int r = 0; r < rows - 2; r++) {
                System.arraycopy(dz, (r + row) * w + column, cut, r * width, width);
                System.arraycopy(floor, (r + row) * w + column, bed, r * width, width);
            }
            windowed.window(cut, bed, column, row, width);
            var list = new Columns(single);
            int refused = 0;
            for (int trial = 0; trial < 40; trial++) {
                boolean window = trial % 4 == 3;
                int n = 1 + random.nextInt(32), m = 1 + random.nextInt(32);
                int x0 = window ? (column + 1) * h + random.nextInt((width - 4) * h - n) : random.nextInt(w * h) - 20;
                int z0 = window ? (row + 1) * h + random.nextInt((rows - 7) * h - m) : random.nextInt(rows * h) - 20;
                if (broken && trial < 6) {
                    x0 = 13 * h - n / 2;
                    z0 = 11 * h - m / 2;
                }
                int blockX = x0, blockZ = z0;
                var source = trial % 3 == 0 ? null : trial % 3 == 1 ? single : list;
                var block = window ? windowed : section;
                int stride = n + 3, offset = 5;
                float[] expectedRaw = new float[offset + stride * m], expected = new float[expectedRaw.length];
                float[] gotRaw = new float[expected.length], got = new float[expected.length];
                boolean fails = false;
                try {
                    for (int j = 0; j < m; j++) for (int i = 0; i < n; i++) {
                        double value = section.sample(x0 + i, z0 + j, source);
                        boolean dry = value != Double.NEGATIVE_INFINITY;
                        expectedRaw[offset + j * stride + i] = dry ? (float) section.raw() : Float.NEGATIVE_INFINITY;
                        expected[offset + j * stride + i] = dry && source != null ? (float) value
                            : dry ? (float) section.compose(x0 + i, z0 + j, (float) section.raw()) : Float.NEGATIVE_INFINITY;
                    }
                } catch (IllegalStateException outOfRange) {
                    fails = true;
                }
                String label = "h=" + h + " round " + round + " trial " + trial;
                if (fails) {
                    assertThrows(IllegalStateException.class,
                        () -> block.load(blockX, blockZ, n, m, source, gotRaw, got, offset, stride), label);
                    refused++;
                    continue;
                }
                block.load(blockX, blockZ, n, m, source, gotRaw, got, offset, stride);
                assertArrayEquals(bits(expectedRaw), bits(gotRaw), label);
                assertArrayEquals(bits(expected), bits(got), label);
            }
            for (int trial = 0; trial < 6 && !broken; trial++) {
                int n = 1 + random.nextInt(70), m = 1 + random.nextInt(50), stride = n + 3, offset = 5;
                int x0 = (column + 1) * h + random.nextInt((width - 4) * h - Math.min(n, (width - 4) * h - 1));
                int z0 = (row + 1) * h + random.nextInt((rows - 7) * h - Math.min(m, (rows - 7) * h - 1));
                n = Math.min(n, (column + width - 3) * h - x0);
                m = Math.min(m, (row + rows - 5) * h - z0);
                float[] heights = new float[offset + stride * m], expected = new float[heights.length], got = new float[heights.length];
                Arrays.fill(heights, Float.NEGATIVE_INFINITY);
                Arrays.fill(expected, Float.NaN);
                Arrays.fill(got, Float.NaN);
                for (int k = random.nextInt(9); k < cut.length; k += 9) {
                    cut[k] -= 3 * random.nextFloat();
                    bed[k] += random.nextFloat();
                }
                for (int j = 0; j < m; j++) for (int i = 0; i < n; i++) {
                    int k = offset + j * stride + i;
                    expected[k] = Float.NEGATIVE_INFINITY;
                    if (windowed.sample(x0 + i, z0 + j, single) == Double.NEGATIVE_INFINITY) continue;
                    heights[k] = (float) windowed.raw();
                    expected[k] = (float) windowed.compose(x0 + i, z0 + j, heights[k]);
                }
                float[] kept = heights.clone();
                windowed.recompose(x0, z0, n, m, heights, got, offset, stride);
                assertArrayEquals(bits(expected), bits(got), "h=" + h + " round " + round + " again " + trial);
                assertArrayEquals(bits(kept), bits(heights));
            }
            assertTrue(list.lists > 0);
            assertEquals(broken, refused > 0);
        }
    }

    @Test void aPanelIsTheSumOfItsPageRows() {
        int w = 24, h = 8, ox = 13, oz = -45, left = 21, top = 17, side = 101;
        var grid = new Lattice(w, w, h);
        float[] raw = new float[grid.size], dz = new float[grid.size];
        byte[] flags = new byte[grid.size], extra = new byte[grid.size];
        Arrays.fill(raw, 150);
        for (int i = 0; i < dz.length; i++) dz[i] = -(i * 37 % 29);
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(extra, (byte) StoredForm.WRITE_SUPPORT);
        var state = new ErosionState(grid, raw, flags.clone(), raw, raw, 62);
        var section = new ValleySection(state, ox, oz, dz, raw, flags, extra, new ReadParameters());
        // No list may leave a page of the world.
        var columns = new HeightColumns() {
            @Override public float height(int x, int z) { return x * 0.25f + z * 0.125f; }
            @Override public void heights(int[] x, int[] z, int count, float[] heights) {
                for (int i = 0; i < count; i++) {
                    assertEquals(Math.floorDiv(x[0], PAGE), Math.floorDiv(x[i], PAGE));
                    assertEquals(Math.floorDiv(z[0], PAGE), Math.floorDiv(z[i], PAGE));
                    heights[i] = height(x[i], z[i]);
                }
            }
        };
        float[] base = new float[side * side], surface = new float[side * side];
        Arrays.fill(surface, Float.NaN);
        for (int row = section.pageRows(top, side) - 1; row >= 0; row--) section.loadPageRow(left, top, side, row, columns, base, surface);
        for (int p = 0; p < surface.length; p++) {
            float value = (float) section.sample(left + p % side, top + p / side, columns);
            assertEquals(Float.floatToRawIntBits(value), Float.floatToRawIntBits(surface[p]));
            assertEquals((float) section.raw(), base[p]);
        }
    }

    @Test void aWetColumnOfAListNeverReachesTheBase() {
        float x = 64;
        var vectors = new ChannelVectors(new int[]{0, 2}, new float[]{x, x}, new float[]{0, 31},
            new float[]{90, 90}, new float[]{1, 1}, new float[]{4, 16}, new int[]{1}, new int[]{-1},
            new byte[]{ChannelVectors.END_OCEAN}, new float[0], new int[0], x - 16, 0, 1, 1,
            new int[]{0, 1}, new int[]{0});
        var wet = new ValleyWater[1];
        var base = new TerraceDrainage.ParallelHeightSource() {
            @Override public float height(int a, int b) { return fail("the lane used the shared source"); }
            @Override public TerraceDrainage.HeightSource pointSampler() {
                return new Columns((a, b) -> {
                    assertFalse(wet[0].wet(a, b));
                    return a * 3 + b;
                });
            }
        };
        wet[0] = new ValleyWater(base, vectors, 0.75);
        var lane = assertInstanceOf(HeightColumns.class, wet[0].pointSampler());
        int[] xs = new int[33], zs = new int[33];
        float[] list = new float[33];
        // Lists longer than a page, and lists that end before and in the water next to the wide end.
        for (int count : new int[]{5, 33, 9, 10, 11, 12, 20}) {
            for (int i = 0; i < count; i++) {
                xs[i] = 48 + i;
                zs[i] = 24 + i % 7;
            }
            lane.heights(xs, zs, count, list);
            int dry = 0;
            for (int i = 0; i < count; i++) {
                float single = lane.height(xs[i], zs[i]);
                assertEquals(Float.floatToRawIntBits(single), Float.floatToRawIntBits(list[i]));
                assertEquals(wet[0].wet(xs[i], zs[i]), Float.isNaN(single));
                if (!Float.isNaN(single)) dry++;
            }
            assertTrue(dry > 0);
            assertEquals(count > 9, dry < count, "count " + count);
        }
        for (int west : new int[]{-100, 900}) {
            for (int i = 0; i < 9; i++) {
                xs[i] = west + i;
                zs[i] = 5;
            }
            lane.heights(xs, zs, 9, list);
            for (int i = 0; i < 9; i++) assertEquals(xs[i] * 3 + 5, list[i], "beside the index");
        }
    }

    private static int[] bits(float[] values) {
        int[] bits = new int[values.length];
        for (int i = 0; i < bits.length; i++) bits[i] = Float.floatToRawIntBits(values[i]);
        return bits;
    }
}
