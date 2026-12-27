package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls.Biome;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverKindRules.Stations;

/** Which kind of river every stretch is, on rivers with a station every 16 blocks. */
class RiverKindsTest {
    private static final int COUNT = 251;
    private static final double STEP_BLOCKS = 16.0, NODES_PER_BLOCK = 1.0 / 8.0;
    private static final HydrologyInput.PaleRock NO_PALE_ROCK = (x, z, surfaceY, topY) -> 0;

    @Test
    void everyKindHasItsRiver() {
        assertEquals(RiverTypes.MEANDERING, only(river(0.003, s -> {})));
        assertEquals(RiverTypes.STEP_POOL, only(river(0.06, s -> {})));
        assertEquals(RiverTypes.BEDROCK, only(river(0.006, s -> {
            Arrays.fill(s.valley, 1.5);
            Arrays.fill(s.erodibility, 0.5);
        })));
        assertEquals(RiverTypes.POOL_RIFFLE, only(river(0.012, s -> {})));
        assertEquals(RiverTypes.BRAIDED, only(river(0.012, s -> Arrays.fill(s.sediment, 0.8))));
        assertEquals(RiverTypes.ANASTOMOSING, only(river(0.001, s -> Arrays.fill(s.runoff, 1.4))));
        assertEquals(RiverTypes.WADI, only(river(0.003, s -> desert(s, 0.1))));
        assertEquals(RiverTypes.DESERT_GUEST, only(river(0.003, s -> desert(s, 0.6))));
        assertEquals(RiverTypes.SNOW, only(river(0.003, s -> Arrays.fill(s.biome, Biome.TUNDRA))));
        assertEquals(RiverTypes.KARST, only(RiverKindRules.decide(stations(0.003, s -> {}), (x, z, surfaceY, topY) -> 0b1111)));
        var mouth = river(0.0, s -> {
            Arrays.fill(s.water, s.seaLevel + 1.0);
            seaAtTheEnd(s, 40.0);
        });
        assertEquals(RiverTypes.MEANDERING, mouth.typeAt(0.0));
        assertEquals(RiverTypes.MOUTH, mouth.typeAt(param(4000.0 - 460.0)));
    }

    @Test
    void theFirstRuleThatFitsDecides() {
        assertEquals(RiverTypes.WADI, only(river(0.06, s -> desert(s, 0.1))), "a steep stream of the desert is dry too");
        assertEquals(RiverTypes.STEP_POOL, only(river(0.06, s -> Arrays.fill(s.biome, Biome.TUNDRA))));
        assertEquals(RiverTypes.SNOW, only(river(0.012, s -> {
            Arrays.fill(s.biome, Biome.TUNDRA);
            Arrays.fill(s.sediment, 0.8);
        })));
        assertEquals(RiverTypes.POOL_RIFFLE, only(river(0.012, s -> Arrays.fill(s.biome, Biome.TAIGA))), "the needle woods are no snow belt");
        var narrow = river(0.06, s -> {
            Arrays.fill(s.valley, 1.5);
            Arrays.fill(s.cliff, 0.4);
        });
        assertEquals(RiverTypes.STEP_POOL, only(narrow));
        assertTrue(narrow.gorgeAt(0.0), "a gorge is a mark beside the kind");
        assertFalse(river(0.06, s -> Arrays.fill(s.valley, 1.5)).gorgeAt(0.0), "soft rock makes none");
    }

    @Test
    void aRiverWithoutAClimateHasTheKindsThatNeedNone() {
        assertEquals(RiverTypes.MEANDERING, only(RiverKindRules.decide(stations(0.001, s -> {
            Arrays.fill(s.runoff, Double.NaN);
            Arrays.fill(s.biome, null);
        }), (x, z, surfaceY, topY) -> 0xffff)));
    }

    @Test
    void paleRockHasToLieInTheWayOfTheWater() {
        assertEquals(RiverTypes.MEANDERING, only(RiverKindRules.decide(stations(0.003, s -> {}), (x, z, surfaceY, topY) -> 0b11110)));
        assertEquals(RiverTypes.KARST, only(RiverKindRules.decide(stations(0.003, s -> {}), (x, z, surfaceY, topY) -> x == 1600 ? 0b1111 : 0b11110)));
        // The bed lies as deep below the water as the catchment says.
        var s = stations(0.0, t -> {});
        RiverKindRules.decide(s, (x, z, surfaceY, topY) -> {
            assertEquals(200, surfaceY);
            assertEquals((int) Math.floor(200 - WidthLaw.hydraulicDepth(2e6)), topY);
            return 0;
        });
    }

    @Test
    void paleBedsMustTouchTheQuickProfileAndTheFinalGradedPiece() {
        var p = new ChannelNetwork.Parameters();
        double width = p.baseWidth(400_000);
        var stream = new ChannelNetwork.Stream();
        stream.x = new double[] {100, 120};
        stream.z = new double[] {200, 200};
        stream.param = new double[] {0, 1};
        stream.water = new double[] {100, 100};
        double bed = 100 - p.baseDepth(400_000, width);
        stream.bed = new double[] {bed, bed};
        var s = new Stations(2, 63);
        for (int i = 0; i < 2; i++) {
            s.profile(stream, i);
            s.along[i] = i * 20;
            s.param[i] = i;
            s.erodibility[i] = s.runoff[i] = 1;
            s.valley[i] = 6;
            s.width[i] = width;
            s.catchment[i] = 0.4;
        }
        var hidden = RiverKindRules.decide(s, (x, z, surfaceY, topY) -> {
            assertEquals(98, topY);
            return 0b110; // Pale only at 97 and 96.
        });
        assertEquals(RiverTypes.MEANDERING, only(hidden));
        stream.kinds = RiverKindRules.decide(s, (x, z, surfaceY, topY) -> 0b11);
        assertEquals(RiverTypes.KARST, only(stream.kinds));

        var flat = GateFixtures.flatForm(0, null, 0, 0);
        var v = GateFixtures.drawnVectors(flat, new GateFixtures.Drawn().at(100, 204, 99, width).to(120, 204, 99, width, 20));
        var form = new StoredForm(flat.header, flat.tiles, v);
        int[] rows = RiverTable.rowStarts(v.start, v.x, v.z);
        var rivers = List.of(stream);
        var lease = BlockCompositionAssembly.Lease.none();
        var moved = RiverTypes.finish(rows, form, rivers, 1, (x, z, surfaceY, topY) -> {
            assertEquals(204, z);
            assertEquals(97, topY);
            return 0b110;
        }, lease);
        assertEquals(RiverTypes.MEANDERING, moved.type()[0]);
        var exposed = RiverTypes.finish(rows, form, rivers, 1, (x, z, surfaceY, topY) -> x == 120 ? 1 : 0, lease);
        assertEquals(RiverTypes.KARST, exposed.type()[0]);
    }

    @Test
    void shortPiecesGoToTheirLongerNeighbourAndTheMouthStays() {
        var one = river(0.003, s -> snow(s, 1500, 1700));
        assertEquals(RiverTypes.MEANDERING, only(one));
        assertEquals((float) Math.round(255 * (4000.0 - 208.0) / 4000.0) / 255f, one.strengthAt(param(3000)), 1e-6, "less marked by what it has taken in");
        // Twenty widths of this river are more than 240 blocks.
        assertEquals(RiverTypes.MEANDERING, only(river(0.003, s -> snow(s, 1500, 1760))));
        assertEquals(RiverTypes.SNOW, only(river(0.003, s -> snow(s, 0, 3800))), "the end of a river has one neighbour");
        var mouth = river(0.003, s -> seaAtTheEnd(s, 3.0));
        assertEquals(1, mouth.changes());
        assertEquals(RiverTypes.MOUTH, mouth.typeAt(param(3950)));
    }

    @Test
    void kindsPassIntoEachOther() {
        var kinds = river(0.003, s -> snow(s, 1500, 2300));
        double width = WidthLaw.hydraulicWidth(2e6), half = 0.5 * Math.clamp(6 * width, 48, 160), border = 1496;
        assertEquals(2, kinds.changes());
        assertEquals(RiverTypes.MEANDERING, kinds.typeAt(param(border - 1)));
        assertEquals(RiverTypes.SNOW, kinds.typeAt(param(border + 1)));
        assertEquals(0.0, kinds.strengthAt(param(border)), 1e-9);
        assertEquals(0.5, kinds.strengthAt(param(border - 0.5 * half)), 1e-9);
        assertEquals(0.5, kinds.strengthAt(param(border + 0.5 * half)), 1e-9);
        assertEquals(1.0, kinds.strengthAt(param(border + 1.5 * half)), 1e-9);
        assertEquals(1.0, kinds.strengthAt(0.0), 1e-9, "the head of a river is no border");
        assertEquals(1.0, kinds.strengthAt(param(4000)), 1e-9);
    }

    @Test
    void bandsAndSideChannelsNeedTheirWidth() {
        Consumer<Stations> much = s -> Arrays.fill(s.sediment, 0.8);
        assertEquals(1.0, river(0.012, much).bandAt(param(2000)), 1e-9);
        assertEquals(0.0, river(0.012, much).sideChannelAt(param(2000)));
        assertEquals(0.0, river(0.012, much.andThen(s -> catchment(s, 0, 1.5e6))).bandAt(param(2000)), "under 12 wide");
        Consumer<Stations> wet = s -> Arrays.fill(s.runoff, 1.4);
        assertEquals(0.0, river(0.001, wet).sideChannelAt(param(2000)), "under 14 wide");
        var growing = river(0.001, wet.andThen(s -> catchment(s, 2000, 3e6)));
        assertEquals(0, growing.changes());
        assertEquals(0.0, growing.sideChannelAt(param(1990)));
        assertTrue(growing.sideChannelAt(param(2030)) > 0.0 && growing.sideChannelAt(param(2030)) < 1.0);
        assertEquals(1.0, growing.sideChannelAt(param(4000)), 1e-9);
    }

    @Test
    void theKindsLieOnTheRowsOfTheStoredLines() {
        var stations = stations(0.003, s -> snow(s, 1500, 2300));
        var drawn = new ChannelNetwork.Stream();
        drawn.x = stations.along.clone();
        drawn.z = new double[COUNT];
        drawn.param = stations.param;
        drawn.kinds = RiverKindRules.decide(stations, NO_PALE_ROCK);
        // The rows of a river of 4,000 blocks, of one without kinds, and of an old channel behind them.
        var v = lines(new int[] {0, 2, 4, 4, 6}, new float[] {0, 4000, 0, 32, 0, 8});
        var types = project(v, List.of(drawn, new ChannelNetwork.Stream()));
        assertArrayEquals(new int[] {0, 374, 574, 1001, 1010}, types.firstRow());
        assertArrayEquals(new byte[] {RiverTypes.MEANDERING, RiverTypes.SNOW, RiverTypes.MEANDERING, RiverTypes.NONE, RiverTypes.NONE}, types.type());
        assertArrayEquals(new byte[] {-1, -1, -1, 0, 0}, types.strength());
        assertEquals(types, RiverTypes.of(new int[] {0, 1001, 1010, 1010, 1013}, types.firstRow(), types.type(), types.strength()));
    }

    @Test
    void theLastPartialIntervalDoesNotShiftEarlierBoundaries() {
        var river = new ChannelNetwork.Stream();
        river.x = new double[] {0, 400, 800, 1001};
        river.z = new double[4];
        river.param = new double[] {0, 400, 800, 1001};
        double[] stations = {0, 600, 800, 1001};
        byte[] kind = {RiverTypes.POOL_RIFFLE, RiverTypes.POOL_RIFFLE, RiverTypes.MEANDERING, RiverTypes.MEANDERING};
        river.kinds = new RiverKinds(stations, stations.clone(), new double[] {8, 8, 8, 8}, kind, new byte[4], kind);
        var v = lines(new int[] {0, 3}, new float[] {0, 800, 1001});
        assertArrayEquals(new int[] {0, 175}, project(v, List.of(river)).firstRow());
        assertTrue(river.kinds.bytes() >= new HeldArrays().from(river.kinds).bytes());
        assertTrue(river.kinds.bytes() <= RiverKinds.mostBytes(stations.length));
    }

    private static ChannelVectors lines(int[] start, float[] x) {
        int streams = start.length - 1;
        byte[] ends = new byte[streams];
        Arrays.fill(ends, ChannelVectors.END_OCEAN);
        return ChannelVectors.of(start, x, new float[x.length], new float[x.length], new float[x.length], new float[x.length],
            new int[streams], new int[streams], ends, new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
    }

    private static RiverTypes project(ChannelVectors v, List<ChannelNetwork.Stream> rivers) {
        int[] rows = RiverTable.rowStarts(v.start, v.x, v.z);
        return RiverTypes.of(rows, v, rivers, RiverTypes.count(rows, v, rivers));
    }

    @Test
    void theControlsKeepTheirBiomesForTheKindsAlone() {
        var bounds = new ClimateRunoffControls.ControlBounds(-128, 64, 5, 4);
        ClimateRunoffControls.Source source = (x, z, sample) -> sample.set(0.1f, 0.2f, 10f, biome(x, z));
        Supplier<ClimateRunoffControls> build = () -> ClimateRunoffControls.build(7, "1".repeat(64), "test", bounds, source, SolveControl.NONE);
        String property = "rtf.fluvial." + RiverPieces.TYPES.key(), given = System.getProperty(property);
        try (var batches = new RowParallel.BatchExecutor() {
            final RowParallel rows = new RowParallel(4, null, SolveControl.NONE);

            @Override public void forRows(int count, RowParallel.RowTask task) { rows.forRows(count, task); }
            @Override public void forTasks(int count, java.util.function.IntConsumer task) { rows.forTasks(count, task); }
            @Override public void forLanes(int lanes, int count, RowParallel.LaneTask task) { rows.forLanes(lanes, count, task); }
            @Override public void close() { rows.close(); }
        }) {
            System.setProperty(property, "false");
            var withoutKinds = build.get();
            assertNull(withoutKinds.biomeAt(0, 128));
            System.setProperty(property, "true");
            var parallel = ClimateRunoffControls.buildParallel(7, "1".repeat(64), "test", bounds, source, SolveControl.NONE, batches);
            for (var kept : List.of(build.get(), parallel)) {
                for (int z = bounds.originZ(); z < bounds.originZ() + 4 * 64; z += 64) {
                    for (int x = bounds.originX(); x < bounds.originX() + 5 * 64; x += 64) {
                        assertEquals(biome(x, z), kept.biomeAt(x, z));
                        assertEquals(biome(x, z), kept.biomeAt(x + 31, z - 31));
                    }
                }
                assertEquals(withoutKinds.retainedPayloadBytes() + bounds.width() * bounds.height(), kept.retainedPayloadBytes());
                assertEquals(withoutKinds.sample(-128, 64, 8, 9, 9, SolveControl.NONE).receipt(), kept.sample(-128, 64, 8, 9, 9, SolveControl.NONE).receipt());
            }
        } finally {
            if (given == null) System.clearProperty(property);
            else System.setProperty(property, given);
        }
    }

    private static Biome biome(int x, int z) { return Biome.values()[Math.floorMod(x / 64 * 3 + z / 64, Biome.values().length)]; }

    /** A river of the plain in temperate wood, 4,000 blocks long and some 13 wide, that falls evenly. */
    private static Stations stations(double slope, Consumer<Stations> land) {
        var s = new Stations(COUNT, 63.0);
        for (int i = 0; i < COUNT; i++) {
            s.along[i] = i * STEP_BLOCKS;
            s.param[i] = param(s.along[i]);
            s.blockX[i] = (int) s.along[i];
            s.water[i] = 200.0 - slope * s.along[i];
        }
        catchment(s, 0, 2e6);
        Arrays.fill(s.valley, 6.0);
        Arrays.fill(s.erodibility, 1.0);
        Arrays.fill(s.sediment, 0.3);
        Arrays.fill(s.runoff, 1.0);
        Arrays.fill(s.biome, Biome.TEMPERATE_FOREST);
        land.accept(s);
        return s;
    }

    private static RiverKinds river(double slope, Consumer<Stations> land) { return RiverKindRules.decide(stations(slope, land), NO_PALE_ROCK); }

    private static double param(double along) { return along * NODES_PER_BLOCK; }

    private static void catchment(Stations s, double from, double area) {
        for (int i = 0; i < COUNT; i++) {
            if (s.along[i] < from) continue;
            s.catchment[i] = area / 1e6;
            s.width[i] = WidthLaw.hydraulicWidth(area);
            s.depth[i] = WidthLaw.hydraulicDepth(area);
        }
    }

    private static void desert(Stations s, double wetShare) {
        Arrays.fill(s.runoff, 0.05);
        Arrays.fill(s.biome, Biome.DESERT);
        Arrays.fill(s.wetShare, wetShare);
    }

    private static void snow(Stations s, double from, double to) {
        for (int i = 0; i < COUNT; i++) if (s.along[i] >= from && s.along[i] < to) s.biome[i] = Biome.TUNDRA;
    }

    private static void seaAtTheEnd(Stations s, double width) {
        for (int i = 0; i < COUNT; i++) {
            s.water[i] += s.seaLevel + 0.5 - s.water[COUNT - 1];
            s.toSea[i] = s.along[COUNT - 1] - s.along[i];
        }
        Arrays.fill(s.seaWidth, width);
    }

    private static int only(RiverKinds kinds) {
        assertEquals(0, kinds.changes());
        return kinds.typeAt(0.0);
    }
}
