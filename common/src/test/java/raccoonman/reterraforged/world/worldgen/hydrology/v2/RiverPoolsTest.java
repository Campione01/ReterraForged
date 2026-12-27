package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class RiverPoolsTest {
    private static final String KEY = "rtf.fluvial." + RiverPieces.LAKES.key();
    private String before;

    @BeforeEach void enable() {
        before = System.setProperty(KEY, "true");
    }

    @AfterEach void restore() {
        if (before == null) System.clearProperty(KEY);
        else System.setProperty(KEY, before);
    }

    @Test void closedPondsHaveOneStoredLevelAndNoLowDryNeighbour() {
        var f = new Plain(RiverTypes.ANASTOMOSING);
        var original = f.state.z.clone();
        f.apply();
        assertArrayEquals(original, f.state.z);
        assertTrue(f.net.relicts.size() >= 2 && f.net.relicts.size() <= 4);
        var first = f.net.relicts.getFirst();
        var second = f.net.relicts.get(1);
        assertTrue(Math.hypot(first.x[2] - second.x[2], first.z[2] - second.z[2]) <= 64);
        var form = f.pack();
        var v = form.vectors;
        assertEquals(1 + f.net.relicts.size(), v.streamCount);
        try (var reader = new FluvialReader(form)) {
            var column = new BlockSample();
            var neighbour = new BlockSample();
            for (int s = 1; s < v.streamCount; s++) {
                assertEquals(ChannelVectors.KIND_WETLAND, v.kind[s]);
                assertEquals(0, v.parent[s]);
                assertEquals(ChannelVectors.END_CLOSED, v.end[s]);
                assertEquals(-1, v.receiving[s]);
                int q = v.start[s], last = v.start[s + 1] - 1;
                assertTrue(last >= q + 2);
                assertTrue(Math.hypot(v.x[last] - v.x[q], v.z[last] - v.z[q]) >= 22);
                double bow = 0;
                for (int k = q; k <= last; k++) {
                    assertEquals(v.water[q], v.water[k]);
                    assertTrue(v.width[k] > 0 && v.width[k] <= 14);
                    bow = Math.max(bow, ShoreCurve.distance(v.x[k], v.z[k], v.x[q], v.z[q], v.x[last], v.z[last]));
                }
                assertTrue(bow > 1);
                var line = f.net.relicts.get(s - 1);
                int x0 = (int) Math.round(line.x[2]), z0 = (int) Math.round(line.z[2]);
                int wet = 0, rim = 0;
                for (int z = z0 - 27; z <= z0 + 27; z++) for (int x = x0 - 27; x <= x0 + 27; x++) {
                    reader.sample(x, z, Plain.HEIGHT, column);
                    if (!Double.isFinite(column.water) || column.stream != s) continue;
                    wet++;
                    assertEquals(v.water[q], column.water);
                    assertTrue(column.bed <= column.water - 1);
                    for (int k = 0; k < 8; k++) {
                        reader.sample(x + Lattice.DX[k], z + Lattice.DZ[k], Plain.HEIGHT, neighbour);
                        if (Double.isFinite(neighbour.water)) assertEquals(s, neighbour.stream);
                        else {
                            rim++;
                            assertTrue(neighbour.height >= column.water);
                        }
                    }
                }
                assertTrue(wet > 0 && rim > 0);
            }
        }
    }

    @Test void springUsesTheStoredHeadLevelAndWideningStartsAtItsShore() {
        var f = new Plain(RiverTypes.KARST);
        var widths = f.stream.width.clone();
        f.apply();
        assertEquals(1, f.net.relicts.size());
        var spring = f.net.relicts.getFirst();
        assertEquals(Planform.OXBOW, spring.kind);
        assertEquals(3, spring.x.length);
        for (double width : spring.width) assertTrue(width >= 6 && width + spring.length <= 14);
        assertEquals(f.stream.x[0], spring.x[2]);
        assertEquals(f.stream.z[0], spring.z[2]);
        assertEquals(1.5, f.stream.width[1]);
        assertTrue(f.stream.width[2] > f.stream.width[1]);
        for (int i = 1; i <= 5; i++) {
            assertTrue(f.stream.width[i] >= f.stream.width[i - 1]);
            assertTrue(f.stream.width[i] <= widths[i]);
        }
        for (int i = 5; i < widths.length; i++) assertEquals(widths[i], f.stream.width[i]);
        var form = f.pack();
        var v = form.vectors;
        assertEquals(v.water[0], v.water[v.start[1]]);
        try (var reader = new FluvialReader(form)) {
            var sample = new BlockSample();
            for (int x = 126; x <= 168; x++) {
                reader.sample(x, 256, Plain.HEIGHT, sample);
                assertEquals(v.water[0], sample.water, "dry break at " + x);
                assertTrue(sample.bed < sample.water);
            }
        }
    }

    @Test void oneLowBlockOnTheDryRingRefusesTheSpringWithoutChangingTheHead() {
        var outlet = new Plain(RiverTypes.KARST);
        var channel = new TerraceDrainage.BlockBase(0, 0, (x, z) -> x > 128 && z == 256 ? 126 : Plain.HEIGHT);
        RiverPools.apply(outlet.in.withBlockBase(channel), outlet.state, outlet.net);
        assertEquals(1, outlet.net.relicts.size());
        var f = new Plain(RiverTypes.KARST);
        double[] widths = f.stream.width.clone();
        var spring = outlet.net.relicts.getFirst();
        int bank = (int) Math.floor(spring.x[0] - 0.5 * spring.width[0]);
        var base = new TerraceDrainage.BlockBase(0, 0, (x, z) -> x == bank && z == 256 ? 126 : Plain.HEIGHT);
        RiverPools.apply(f.in.withBlockBase(base), f.state, f.net);
        assertTrue(f.net.relicts.isEmpty());
        assertArrayEquals(widths, f.stream.width);
    }

    @Test void springBendsIntoTheLowerSideOfTheRealHeadwater() {
        for (int side : new int[] {-1, 1}) {
            var f = new Plain(RiverTypes.KARST);
            var base = new TerraceDrainage.BlockBase(0, 0, (x, z) -> x < 128 && side * (z - 256) > 0 ? 127.25f : Plain.HEIGHT);
            RiverPools.apply(f.in.withBlockBase(base), f.state, f.net);
            assertEquals(1, f.net.relicts.size());
            var spring = f.net.relicts.getFirst();
            assertTrue(side * (spring.z[1] - 256) > 1);
            assertEquals(256, spring.z[2]);
        }
    }

    @Test void foreignLandAndLakeSourcesAreExcluded() {
        var foreign = new Plain(RiverTypes.KARST);
        foreign.in.owned[foreign.stream.nodes[0]] = 0;
        foreign.apply();
        assertTrue(foreign.net.relicts.isEmpty());
        var outlet = new Plain(RiverTypes.KARST);
        outlet.net.reaches.getFirst().fromLake = 0;
        outlet.apply();
        assertTrue(outlet.net.relicts.isEmpty());
        var natural = new Plain(RiverTypes.ANASTOMOSING);
        for (int i = 0; i < natural.state.lattice.size; i++) {
            natural.state.flags[i] &= ~NodeFlags.FLOODPLAIN;
            natural.state.flags[i] |= NodeFlags.FILLED;
        }
        natural.apply();
        assertTrue(natural.net.relicts.size() >= 2);
        var high = new Plain(RiverTypes.ANASTOMOSING);
        Arrays.fill(high.state.z, Plain.HEIGHT + 6);
        high.apply();
        assertTrue(high.net.relicts.isEmpty());
    }

    @Test void theSwampTypeCannotOverrideDryGroundSmallRiversOrAnIsolatedHollow() {
        var dry = new Plain(RiverTypes.ANASTOMOSING);
        Arrays.fill(dry.state.runoff, 0.1f);
        dry.apply();
        assertTrue(dry.net.relicts.isEmpty());
        var small = new Plain(RiverTypes.ANASTOMOSING);
        Arrays.fill(small.stream.width, 12);
        small.apply();
        assertTrue(small.net.relicts.isEmpty());
        var flat = new Plain(RiverTypes.ANASTOMOSING);
        Arrays.fill(flat.state.z, Plain.HEIGHT);
        flat.apply();
        assertTrue(flat.net.relicts.isEmpty());
        var lone = new Plain(RiverTypes.ANASTOMOSING);
        for (int i = 0; i < lone.state.lattice.size; i++) {
            if (Math.abs(i % lone.in.width - 24) > 2) lone.state.flags[i] &= ~NodeFlags.FLOODPLAIN;
        }
        lone.apply();
        assertTrue(lone.net.relicts.isEmpty());
    }

    @Test void aGrassyMeadowCannotBorrowRainFromNearbyForest() {
        String key = "rtf.fluvial." + RiverPieces.TYPES.key();
        String prior = System.setProperty(key, "true");
        try {
            var f = new Plain(RiverTypes.ANASTOMOSING);
            var climate = ClimateRunoffControls.build(1, "ab".repeat(32), "wet meadow",
                new ClimateRunoffControls.ControlBounds(0, 0, 9, 9),
                (x, z, sample) -> sample.set(0.5f, 0.9f, 65, ClimateRunoffControls.Biome.GRASSLAND), SolveControl.NONE);
            assertTrue(climate.weightAt(192, 320) > RiverKindRules.WET_RUNOFF);
            RiverPools.apply(f.in.withClimateRunoff(climate), f.state, f.net);
            assertTrue(f.net.relicts.isEmpty());
        } finally {
            if (prior == null) System.clearProperty(key);
            else System.setProperty(key, prior);
        }
    }

    @Test void oldWaterKeepsItsPlaceAndTheSwitchIsInertWhenOff() {
        var f = new Plain(RiverTypes.KARST);
        var widths = f.stream.width.clone();
        System.setProperty(KEY, "false");
        f.apply();
        assertTrue(f.net.relicts.isEmpty());
        assertArrayEquals(widths, f.stream.width);
        System.setProperty(KEY, "true");
        var old = new Planform.Relict();
        old.x = new double[] {120, 132};
        old.z = new double[] {258, 258};
        old.width = new double[] {6, 6};
        old.depth = new double[] {1, 1};
        old.kind = Planform.WETLAND;
        old.level = 124;
        f.net.relicts.add(old);
        f.apply();
        assertEquals(1, f.net.relicts.size());
        assertEquals(old, f.net.relicts.getFirst());
        assertArrayEquals(widths, f.stream.width);
    }

    private static final class Plain {
        static final float HEIGHT = 128;
        final HydrologyInput in;
        final ErosionState state;
        final ChannelNetwork net;
        final ChannelNetwork.Stream stream = new ChannelNetwork.Stream();

        Plain(int type) {
            var grid = new Lattice(65, 65, 8);
            var land = new byte[grid.size];
            var elevation = new float[grid.size];
            var driver = new float[grid.size];
            Arrays.fill(land, HydrologyInput.LAND);
            Arrays.fill(elevation, HEIGHT);
            Arrays.fill(driver, 1);
            state = new ErosionState(grid, elevation, land, driver, driver, 63);
            for (int i = 0; i < grid.size; i++) if (state.active(i)) state.flags[i] |= NodeFlags.FLOODPLAIN;
            var parameters = new ChannelNetwork.Parameters();
            parameters.naturalCourses = true;
            in = new HydrologyInput(0, 0, grid.spacing, grid.width, grid.height, 63, elevation, land, land.clone(), driver, driver,
                ErosionParameters.builder().build(), parameters, new ReadParameters(), SolveControl.NONE);
            net = ChannelNetwork.loopGeometry(parameters);
            var reach = new ChannelNetwork.Reach();
            reach.oceanMouth = true;
            net.reaches.add(reach);
            stream.reaches = new int[] {0};
            stream.order = 1;
            stream.nodes = new int[] {32 * grid.width + 16, 32 * grid.width + 17};
            stream.x = new double[] {128, 130, 138, 148, 158, 168, 192, 224, 256, 288, 320, 352, 384};
            int n = stream.x.length;
            stream.width = new double[] {1.5, 1.8, 2.5, 4, 5, 6, 7, 7, 7, 7, 7, 7, 7};
            if (type == RiverTypes.ANASTOMOSING) {
                Arrays.fill(stream.width, 20);
                for (int i = 0; i < grid.size; i++) {
                    if (Math.abs(i / grid.width - 32) >= 7) state.z[i] = HEIGHT - 0.25f;
                }
            } else stream.headTaperEnd = 5;
            stream.z = new double[n];
            stream.water = new double[n];
            stream.bed = new double[n];
            stream.param = new double[n];
            Arrays.fill(stream.z, 256);
            Arrays.fill(stream.water, 127);
            Arrays.fill(stream.bed, 125);
            for (int q = 0; q < n; q++) stream.param[q] = q;
            stream.mouthVertex = n - 1;
            stream.kinds = new RiverKinds(new double[] {0, n - 1}, new double[] {0, 256}, new double[] {6, 12},
                new byte[] {(byte) type, (byte) type}, new byte[2], new byte[] {(byte) type, (byte) type});
            net.streams.add(stream);
        }

        void apply() { RiverPools.apply(in, state, net); }

        StoredForm pack() {
            var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, in.spacing, in.width, in.height, in.seaLevel, in.read);
            int n = state.lattice.size;
            var flags = new byte[n];
            Arrays.fill(flags, (byte) (StoredForm.OWNED | StoredForm.FLOODPLAIN));
            var tiles = StoredForm.buildTiles(header, new float[n], state.z, flags, new short[n], new byte[n]);
            var vectors = ChannelVectors.build(net, state, in.read, 0, 0);
            return RiverTable.lay(new StoredForm(header, tiles, vectors));
        }
    }
}
