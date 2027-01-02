package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Coarse lattices. At spacing 32 each node spans a whole lookup square. */
class LakeLatticeTest {
    static final int ORIGIN = 640;

    interface Lakes {
        int id(int i, int j);
    }

    interface Floor {
        float height(int i, int j);
    }

    private static StoredForm land(Lakes lakes, Floor bed, float[] levels, GateFixtures.Drawn... rivers) {
        return land(32, 116, lakes, bed, levels, rivers);
    }

    private static StoredForm land(int step, float dry, Lakes lakes, Floor bed, float[] levels, GateFixtures.Drawn... rivers) {
        var bare = GateFixtures.flatForm(0, null, 0, 0).header.read;
        var read = bare.copy();
        read.lakeEnds = read.sameLakeInletBed = read.softWaters = read.riverTable = true;
        read.forProducer(StoredForm.CURRENT_PRODUCER);
        var h = new StoredForm.Header(StoredForm.VERSION, 0, 0, step, 40, 40, 64, read);
        int n = h.width * h.height;
        var flags = new byte[n];
        var ids = new short[n];
        var heights = new float[n];
        var counts = new int[levels.length];
        for (int k = 0; k < n; k++) {
            int i = k % h.width - ORIGIN / 32, j = k / h.width - ORIGIN / 32;
            int id = lakes.id(i, j);
            ids[k] = (short) id;
            flags[k] = (byte) (StoredForm.OWNED | (id == 0 ? 0 : StoredForm.LAKE));
            heights[k] = id == 0 ? dry : bed.height(i, j);
            if (id != 0) counts[id - 1]++;
        }
        var tiles = StoredForm.buildTiles(h, new float[n], heights, flags, ids, new byte[n]);
        int cells = (int) Math.ceil((h.width - 1) * h.spacing / ChannelVectors.INDEX_CELL) + 1;
        var none = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], levels, counts, 0, 0, cells, cells, new int[cells * cells + 1], new int[0]);
        var flat = new StoredForm.Header(StoredForm.VERSION, 0, 0, step, 40, 40, 64, bare);
        var v = rivers.length == 0 ? none : GateFixtures.drawnVectors(new StoredForm(flat, tiles, none), rivers);
        return new StoredForm(h, tiles, v.withTable(RiverTable.neutral(v, 1)));
    }

    @Test void onlyLakesOnTheSameBlockMayMeetInTheHollow() {
        Lakes pair = (i, j) -> j < 0 || j > 1 ? 0 : i >= -1 && i <= 0 ? 1 : i >= 3 && i <= 4 ? 2 : 0;
        // Two dry rows at 116. A hollow below both lakes runs across the boundary of their catchments.
        for (float other : new float[]{110.25f, 105, 109.875f}) {
            try (var reader = new FluvialReader(land(pair, (i, j) -> 90, new float[]{110, other}))) {
                var point = new BlockSample();
                for (int z = 14; z <= 18; z++) {
                    int lastUpper = -1;
                    for (int x = 46; x <= 52; x++) {
                        reader.sampleForPlacement(ORIGIN + x, ORIGIN + z, 101, point);
                        if (other >= 110) {
                            assertEquals(x <= 48 ? 110 : other, point.water);
                        } else if (point.water == 110) {
                            lastUpper = x;
                        } else if (point.water == other) {
                            assertTrue(x - lastUpper > 3, "water at " + lastUpper + " and " + x + " on row " + z + ", level " + other);
                        }
                    }
                }
            }
        }
    }

    @Test void broadFlatShoresKeepTheirDivideAcrossFourDryNodes() {
        Lakes pair = (i, j) -> i <= 0 ? 1 : i >= 5 ? 2 : 0;
        for (int step : new int[]{16, 32}) {
            for (float other : new float[]{110.25f, 109.875f}) {
                try (var reader = new FluvialReader(land(step, 110.5f, pair, (i, j) -> 90, new float[]{110, other}))) {
                    int origin = 20 * step, last = -1, first = -1;
                    var point = new BlockSample();
                    for (int x = 0; x <= 5 * step; x++) {
                        reader.sampleForPlacement(origin + x, origin, 101, point);
                        if (point.water == 110) last = x;
                        if (point.water == other && first < 0) first = x;
                    }
                    assertTrue(last >= 0 && first > last);
                    if (other >= 110) assertEquals(last + 1, first);
                    else assertTrue(first - last > 3, "spacing " + step + ", water at " + last + " and " + first);
                }
            }
        }
    }

    @Test void theHollowBeyondASixStepMouthContinuesAcrossTheLookupEdge() {
        Lakes arm = (i, j) -> i >= 0 && i <= 6 && j == 0 ? 1 : 0;
        var river = new GateFixtures.Drawn().at(416, ORIGIN, 100.5, 64).to(ORIGIN, ORIGIN, 100, 64, 12);
        var form = land(32, 101, arm, (i, j) -> 96, new float[]{100}, river);
        form.vectors.end[0] = ChannelVectors.END_LAKE;
        try (var reader = new FluvialReader(form)) {
            var point = new BlockSample();
            for (int x = 255; x <= 256; x++) {
                reader.sampleForPlacement(ORIGIN + x, ORIGIN, 98, point);
                assertEquals(100, point.water, "beyond the mouth at " + x);
            }
        }
    }

    @Test void aWideMouthFollowsDiagonalNecksAcrossLookupSquares() {
        Lakes arm = (i, j) -> i >= 0 && j >= 0 && (i < 4 && j < 4 && i / 2 == j / 2
            || i >= 4 && i <= 11 && j >= 4 && j <= 11) ? 1 : 0;
        var river = new GateFixtures.Drawn().at(416, 416, 100.5, 64).to(ORIGIN, ORIGIN, 100, 64, 12);
        var form = land(arm, (i, j) -> i == 8 && j == 8 ? 86 : 99, new float[]{100}, river);
        form.vectors.end[0] = ChannelVectors.END_LAKE;
        try (var reader = new FluvialReader(form)) {
            var point = new BlockSample();
            for (int x = 95; x <= 96; x++) {
                reader.sampleForPlacement(ORIGIN + x, ORIGIN + 55, 116 - 17 * 23 / 32.0, point);
                assertEquals(100, point.water, "mouth at " + x + ",55");
            }
            reader.sampleForPlacement(ORIGIN + 112, ORIGIN + 112, 107.5, point);
            assertEquals(100, point.water, "last diagonal neck");
        }
    }
}
