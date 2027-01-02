package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static org.junit.jupiter.api.Assertions.*;

class ThinCutsTest {
    private static final int N = GateFixtures.FLAT_N;
    private static final int SPACING = (int) GateFixtures.FLAT_SPACING;
    private static final double BASE = 120;

    /** Dry paths as the full mode leaves them behind 20280 / 16296 of seed 42, and a broad cut beside them. */
    private static final class Land {
        final byte[] flags = new byte[N * N], marks = new byte[N * N];
        final float[] change = new float[N * N], surface = new float[N * N];

        Land() {
            Arrays.fill(flags, (byte) StoredForm.OWNED);
            Arrays.fill(surface, (float) BASE);
        }

        Land cut(int x, int z, int more) {
            int at = z * N + x;
            flags[at] |= (byte) (StoredForm.WALL | more);
            marks[at] = StoredForm.WRITE_SUPPORT;
            change[at] = -8;
            return this;
        }

        FluvialReader reader(int producer) {
            var plain = GateFixtures.flatForm(0, null, 0, 0);
            var tiles = StoredForm.buildTiles(plain.header, change, surface, flags, new short[N * N], new byte[N * N], null, marks);
            var form = new StoredForm(plain.header, tiles, plain.vectors);
            form.header.read.confinedTerrainWrites = true;
            form.header.read.forProducer(producer);
            return new FluvialReader(form);
        }
    }

    private static BlockSample placed(FluvialReader reader, int node, int line, RillPlan rills) {
        var out = new BlockSample();
        reader.sampleForPlacement(node * SPACING, line * SPACING, BASE, out, false, rills);
        return out;
    }

    private static Land diagonal() {
        var land = new Land();
        for (int i = 0; i < 6; i++) land.cut(40 + i, 40 + i, 0);
        return land;
    }

    @Test void aDryPathOfOneNodeLeavesNoPitsInNewLand() {
        for (int producer : new int[]{34, StoredForm.WATERFALLS_PRODUCER}) try (var reader = diagonal().reader(producer)) {
            double lowest = BASE;
            var out = new BlockSample();
            for (int z = 38 * SPACING; z <= 47 * SPACING; z++) for (int x = 38 * SPACING; x <= 47 * SPACING; x++) {
                reader.sampleForPlacement(x, z, BASE, out, false, RillPlan.EMPTY);
                lowest = Math.min(lowest, out.height);
                double bare = out.height;
                reader.sampleForPlacement(x, z, BASE, out, true, RillPlan.EMPTY);
                assertEquals(bare, out.height, "a step at the snow line");
                if (producer == StoredForm.WATERFALLS_PRODUCER) assertEquals(BlockSample.NONE, out.landform);
            }
            if (producer == StoredForm.WATERFALLS_PRODUCER) assertEquals(BASE, lowest, "a pit " + (BASE - lowest) + " deep");
            else assertTrue(BASE - lowest > 3);
        }
    }

    @Test void theRillPlannerStillReadsTheGroundOfTheSolver() {
        try (var old = diagonal().reader(34); var now = diagonal().reader(StoredForm.WATERFALLS_PRODUCER)) {
            var a = new BlockSample();
            var b = new BlockSample();
            for (int node = 39; node <= 46; node++) {
                old.sample(node * SPACING, node * SPACING, BASE, a);
                now.sample(node * SPACING, node * SPACING, BASE, b);
                assertEquals(a.height, b.height);
            }
            assertTrue(b.height <= BASE);
        }
    }

    @Test void broadCutsAndPathsAtWaterStay() {
        var land = new Land();
        // A valley floor of two by three nodes with a spur of one node.
        for (int z = 20; z < 22; z++) for (int x = 20; x < 23; x++) land.cut(x, z, 0);
        land.cut(23, 22, 0);
        // The end of a river, a river that passes by, and the sea.
        land.cut(60, 20, StoredForm.CHANNEL).cut(61, 21, 0);
        land.cut(80, 20, StoredForm.CHANNEL).cut(81, 20, StoredForm.CHANNEL).cut(82, 21, 0).cut(81, 22, 0);
        land.cut(100, 20, 0);
        land.flags[21 * N + 101] = (byte) (StoredForm.OWNED | StoredForm.OCEAN);
        try (var reader = land.reader(StoredForm.WATERFALLS_PRODUCER)) {
            assertTrue(placed(reader, 21, 21, null).height < BASE - 3);
            assertEquals(BASE, placed(reader, 23, 22, null).height);
            assertTrue(placed(reader, 60, 20, null).height < BASE - 3);
            assertEquals(BASE, placed(reader, 61, 21, null).height);
            var tile = reader.tiles.tile(0, 0);
            assertFalse(ThinCuts.thin(tile, at(100, 20)));
            assertTrue(ThinCuts.thin(tile, at(82, 21)));
            land.flags[20 * N + 83] |= StoredForm.CHANNEL;
        }
        try (var reader = land.reader(StoredForm.WATERFALLS_PRODUCER)) {
            assertFalse(ThinCuts.thin(reader.tiles.tile(0, 0), at(82, 21)), "beside two nodes of a river");
        }
    }

    private static int at(int x, int z) {
        return (z + StoredForm.APRON_LO) * StoredForm.EDGE + x + StoredForm.APRON_LO;
    }

    @Test void nothingIsLoweredAndTheShoreOfTheSeaStays() {
        // A node that hardly cuts among four that raise the ground, and a path that runs down to the beach.
        var land = new Land().cut(60, 60, 0);
        land.change[60 * N + 60] = -.25f;
        for (int d : new int[]{-1, 1}) {
            land.change[60 * N + 60 + d] = land.change[(60 + d) * N + 60] = 3;
            land.marks[60 * N + 60 + d] = StoredForm.WRITE_SUPPORT;
        }
        for (int i = 0; i < 6; i++) land.cut(40 + i, 40 + i, 0);
        try (var old = land.reader(34); var now = land.reader(StoredForm.WATERFALLS_PRODUCER)) {
            assertTrue(placed(old, 60, 60, null).height > BASE);
            var a = new BlockSample();
            var b = new BlockSample();
            for (double base : new double[]{GateFixtures.FLAT_SEA - .5, GateFixtures.FLAT_SEA + .3, GateFixtures.FLAT_SEA + .9, GateFixtures.FLAT_SEA + 5, BASE}) {
                for (int z = 38 * SPACING; z <= 63 * SPACING; z++) for (int x = 38 * SPACING; x <= 63 * SPACING; x++) {
                    old.sampleForPlacement(x, z, base, a);
                    now.sampleForPlacement(x, z, base, b);
                    assertTrue(b.height >= a.height, x + "," + z + " over " + base + ": from " + a.height + " to " + b.height);
                    if (base < GateFixtures.FLAT_SEA + 1) assertEquals(a.height, b.height);
                    assertEquals(a.water, b.water);
                }
            }
        }
    }

    @Test void aPathKeepsItsCutWhereARillRuns() {
        int node = 42 * SPACING;
        var beside = RillPlan.of(List.of(new RillPlan.Column(node + 12, node - 3, 116, 117)));
        var far = RillPlan.of(List.of(new RillPlan.Column(node + 13, node - 3, 116, 117), new RillPlan.Column(node + 12, node + 60, 116, 117)));
        try (var reader = diagonal().reader(StoredForm.WATERFALLS_PRODUCER)) {
            assertTrue(placed(reader, 42, 42, beside).height < BASE - 3);
            assertEquals(BASE, placed(reader, 42, 42, far).height);
            // One scratch asked with a plan, without one and with it again.
            var out = new BlockSample();
            for (RillPlan plan : new RillPlan[]{beside, null, beside}) {
                reader.sampleForPlacement(node, node, BASE, out, false, plan);
                assertEquals(placed(reader, 42, 42, plan).height, out.height);
            }
        }
        assertTrue(beside.touches(node + 12, node - 3, node + 12, node - 3));
        assertFalse(beside.touches(node, node - 2, node + 40, node + 40));
        assertFalse(far.touches(node - 5, node - 5, node + 12, node + 59));
        assertFalse(RillPlan.EMPTY.touches(-5, -5, 5, 5));
    }
}
