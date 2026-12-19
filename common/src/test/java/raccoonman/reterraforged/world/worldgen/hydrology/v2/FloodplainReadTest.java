package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm.*;

class FloodplainReadTest {
    private static void same(double expected, double actual) {
        assertEquals(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual));
    }

    // Scalar pre-optimization order, for an owned, dry tile without vectors or exact overrides.
    private static void reference(Tile t, ReadParameters rp, int x, int z, double base, BlockSample actual) {
        double u = x * (1.0 / 3), v = z * (1.0 / 3);
        int iu = (int) Math.floor(u), iv = (int) Math.floor(v);
        double[] wu = CubicBSpline.weights(u - iu), wv = CubicBSpline.weights(v - iv);
        int first = (iv - 1 + APRON_LO) * EDGE + iu - 1 + APRON_LO;
        int near = ((int) Math.floor(v + 0.5) + APRON_LO) * EDGE + (int) Math.floor(u + 0.5) + APRON_LO;
        boolean dry = (t.support2[first] & RAISED) != 0;
        double dz = 0.0;
        double floor = 0.0;
        for (int b = 0; b < 4; b++) {
            int row = first + b * EDGE;
            double r = 0.0;
            for (int a = 0; a < 4; a++) {
                int i = row + a;
                if (!dry || (t.flags[i] & OCEAN) == 0) r += wu[a] * (t.dz[i] + t.beltCorrection[i]);
                if ((t.flags[i] & (FLOODPLAIN | FILLED)) != 0 || (t.flags2[i] & DEPOSIT) != 0) {
                    floor += wv[b] * wu[a];
                }
            }
            dz += wv[b] * r;
        }
        double h = base + dz * DZ_QUANTUM;
        if (floor > 0.0) {
            double terrain = 0.0;
            for (int b = 0; b < 4; b++) {
                int row = first + b * EDGE;
                double r = 0.0;
                for (int a = 0; a < 4; a++) r += wu[a] * t.zFinal[row + a];
                terrain += wv[b] * r;
            }
            terrain *= Z_QUANTUM;
            if (dry) {
                double shoal = 0.0;
                for (int b = 0; b < 4; b++) {
                    int row = first + b * EDGE;
                    for (int a = 0; a < 4; a++) {
                        if ((t.flags[row + a] & OCEAN) != 0) shoal += wv[b] * wu[a] * t.dz[row + a];
                    }
                }
                terrain -= shoal * DZ_QUANTUM;
            }
            double blend = Math.min(1.0, floor * 1.5);
            double damped = h + blend * (1.0 - rp.floorDetailKeep) * (terrain - h);
            if (h < terrain) damped = Math.max(damped, h + blend * (terrain - rp.floorHollowDepth - h));
            h = damped;
        }
        byte kind = (t.flags2[near] & DEPOSIT) != 0 ? BlockSample.DEPOSIT
            : (t.flags[near] & FLOODPLAIN) != 0 ? BlockSample.FLOODPLAIN
            : (t.flags[near] & FILLED) != 0 ? BlockSample.FILLED : BlockSample.NONE;
        same(h, actual.height);
        same(h - base, actual.correction);
        same(h, actual.relative);
        same(Double.NaN, actual.floor);
        same(Double.NaN, actual.water);
        same(Double.NaN, actual.bed);
        same(Double.NaN, actual.channelWidth);
        same(0.0, actual.sideCut);
        same(0.0, actual.alluvium);
        same(rp.waterSearch, actual.distanceToWater);
        assertTrue(actual.owned);
        assertFalse(actual.absolute || actual.cliffBand);
        assertEquals(kind, actual.landform);
        assertEquals(-1, actual.stream);
        assertEquals(-1, actual.lake);
        assertEquals(-1, actual.entrenched);
        assertEquals(-1, actual.relict);
        assertEquals(0, actual.terraceLevel);
        assertNull(actual.exactColumn);
    }

    @Test
    void everyFloodplainColumnKeepsTheScalarOrder() {
        var rp = new ReadParameters();
        var header = new Header(VERSION, 0, 0, 3, TILE, TILE, 50, rp);
        int n = EDGE * EDGE;
        short[] dz = new short[n], floor = new short[n], belt = new short[n];
        byte[] flags = new byte[n], extras = new byte[n];
        for (int i = 0; i < n; i++) {
            dz[i] = (short) (i * 137 % 641 - 320);
            floor[i] = (short) (1403 + i * 73 % 583);
            flags[i] = (byte) (OWNED | (i % 5 == 0 ? FLOODPLAIN : i % 7 == 0 ? FILLED : 0));
            if (i % EDGE < 8) flags[i] |= OCEAN;
            if (i % 11 == 0) extras[i] |= RAISED;
            if (i % 59 == 0) extras[i] |= DEPOSIT | RAISED;
            if (i % 97 == 0) belt[i] = 17;
        }
        var tile = new Tile(0, 0, dz, floor, flags, null, null, null, extras, null, belt);
        float[] f = {};
        int[] empty = {};
        var vectors = ChannelVectors.of(new int[]{0}, f, f, f, f, f, empty, empty, new byte[0], f, empty,
            0, 0, 1, 1, new int[2], empty);
        try (var reader = new FluvialReader(new StoredForm(header, new Tile[]{tile}, vectors))) {
            var out = new BlockSample();
            for (int z = 0; z < 3 * TILE; z++) for (int x = 0; x < 3 * TILE; x++) {
                double base = 93.25 + (x ^ z) % 21;
                reader.sample(x, z, base, out);
                reference(tile, rp, x, z, base, out);
            }
        }
    }

    @Test
    void arbitraryHintsAreCheckedAgainstTheCurrentRowsAcrossPages() {
        var rows = new ArrayList<BlockFacts.Column>();
        for (int x = -4100; x <= 4100; x += 2) {
            rows.add(new BlockFacts.Column(x, -1, 92, NO_Y, Round6Contracts.WetKind.DRY,
                Round6Contracts.Material.BASE, 0, NO_KEY, false, NO_KEY, null, List.of()));
        }
        var full = BlockFacts.of(rows);
        var sparse = BlockFacts.of(List.of(rows.getFirst(), rows.getLast()));
        var sample = new BlockSample();
        for (int x = -4101; x <= 4101; x++) {
            assertEquals(full.column(x, -1), full.column(x, -1, sample));
        }
        for (int x = 4101; x >= -4101; x--) {
            assertEquals(sparse.column(x, -1), sparse.column(x, -1, sample));
            assertEquals(full.column(x, -1), full.column(x, -1, sample));
            assertNull(full.column(x, 0, sample));
            assertNull(BlockFacts.EMPTY.column(x, -1, sample));
        }
    }
}
