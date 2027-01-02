package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Tiles built one after the other against the same tiles built by workers. */
class StoredFormTilesTest {
    private static final int WIDTH = 3 * StoredForm.TILE + 9, HEIGHT = 2 * StoredForm.TILE + 40;
    private static final StoredForm.Header HEADER =
        new StoredForm.Header(StoredForm.VERSION, 0, 0, 8, WIDTH, HEIGHT, 63, new ReadParameters());

    private final int n = WIDTH * HEIGHT;
    private final float[] dz = new float[n], ground = new float[n], deposited = new float[n], datum = new float[n];
    private final byte[] flags = new byte[n], rock = new byte[n], cover = new byte[n], second = new byte[n];
    private final short[] lake = new short[n];

    /** Each optional layer appears in some tiles only. One tile has no owned node. */
    StoredFormTilesTest() {
        var random = new Random(42);
        for (int i = 0; i < n; i++) {
            int column = i % WIDTH / StoredForm.TILE, row = i / WIDTH / StoredForm.TILE;
            dz[i] = -random.nextFloat() * 40;
            datum[i] = 70 + random.nextFloat() * 60;
            ground[i] = datum[i] + dz[i];
            if (column == 1 && row == 1) continue;
            flags[i] = StoredForm.OWNED;
            if (column == 0 && random.nextInt(4) == 0) {
                flags[i] |= StoredForm.LAKE;
                lake[i] = (short) (1 + random.nextInt(9));
            }
            if (column == 2) rock[i] = (byte) random.nextInt(256);
            if (row == 0) cover[i] = (byte) random.nextInt(256);
            if (column == 2 && row == 1) {
                second[i] = (byte) (random.nextBoolean() ? StoredForm.ENTRENCHED : StoredForm.DEPOSIT);
                deposited[i] = random.nextInt(3);
                datum[i] += random.nextFloat();
            }
        }
    }

    private StoredForm.Tile[] build(RowParallel rows, boolean layers) {
        byte[] alluvium = layers ? cover : null, extra = layers ? second : null;
        var laid = layers ? SparseColumns.of(0f, deposited) : null;
        float[] belt = layers ? datum : null;
        return rows == null ? StoredForm.buildTiles(HEADER, dz, ground, flags, lake, rock, alluvium, extra, laid, belt)
            : StoredForm.buildTiles(HEADER, dz, ground, flags, i -> lake[i], i -> rock[i], layers ? i -> cover[i] : null, extra, laid, belt, rows);
    }

    private static Object[] parts(StoredForm.Tile tile) {
        return tile == null ? null : new Object[]{tile.tx, tile.tz, tile.dz, tile.zFinal, tile.flags, tile.lake, tile.rock, tile.alluvium,
            tile.flags2, tile.landLaid, tile.beltCorrection, tile.support2};
    }

    @Test
    void workersBuildTheSameTiles() {
        for (boolean layers : new boolean[]{false, true}) {
            var expected = Arrays.stream(build(null, layers)).map(StoredFormTilesTest::parts).toArray();
            assertEquals(12, expected.length);
            assertEquals(1, Arrays.stream(expected).filter(tile -> tile == null).count());
            for (int threads : new int[]{1, 16}) {
                try (var rows = new RowParallel(threads)) {
                    assertTrue(Arrays.deepEquals(expected, Arrays.stream(build(rows, layers)).map(StoredFormTilesTest::parts).toArray()));
                }
            }
        }
    }

    @Test
    void theSupportOfABlockIsTheUnionOfItsSixteenNodes() {
        int edge = StoredForm.EDGE;
        var random = new Random(17);
        for (int every : new int[]{1, 9, 400}) {
            var marks = new byte[edge * edge];
            for (int i = 0; i < marks.length; i++) if (random.nextInt(every) == 0) marks[i] = (byte) random.nextInt();
            var expected = new byte[edge * edge];
            for (int b = 0; b + 3 < edge; b++) {
                for (int a = 0; a + 3 < edge; a++) {
                    for (int k = 0; k < 16; k++) expected[b * edge + a] |= marks[(b + k / 4) * edge + a + k % 4];
                }
            }
            assertArrayEquals(expected, StoredForm.supportOr(marks), "one of " + every);
        }
        // The belt adds its own bit, also to nodes without a mark.
        for (var tile : build(null, true)) {
            if (tile == null || tile.support2 == null) continue;
            for (int b = 0; b + 3 < edge; b++) {
                for (int a = 0; a + 3 < edge; a++) {
                    int union = 0;
                    for (int k = 0; k < 16; k++) {
                        int e = (b + k / 4) * edge + a + k % 4;
                        union |= (tile.flags2 == null ? 0 : tile.flags2[e]) | (tile.beltCorrection != null && tile.beltCorrection[e] != 0 ? StoredForm.SUPPORT_BELT : 0);
                    }
                    assertEquals((byte) union, tile.support2[b * edge + a]);
                }
            }
        }
    }

    @Test
    void theFirstTileWithAValueOutOfRangeIsRefused() {
        dz[2 * StoredForm.TILE + 5] = 7.0e6f;
        dz[(StoredForm.TILE + 9) * WIDTH + 3] = 9.0e6f;
        var expected = assertThrows(IllegalStateException.class, () -> build(null, false));
        for (int threads : new int[]{1, 16}) {
            try (var rows = new RowParallel(threads)) {
                assertEquals(expected.getMessage(), assertThrows(IllegalStateException.class, () -> build(rows, false)).getMessage());
            }
        }
    }
}
