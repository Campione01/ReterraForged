package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce.*;

class IceLakeTest {
    private static final int LEVEL = 400;

    private static class Basin implements GlacierBasins.Floor {
        int water(int x, int z) {
            return x * x + z * z < 24 * 24 && (x != 0 || z != 0) ? LEVEL : 0;
        }

        @Override public void read(int x, int z, int width, byte[] wanted, double[] ground) {
            for (int i = 0; i < ground.length; i++) {
                if (wanted[i] == 0) continue;
                int y = water(x + i % width, z + i / width);
                ground[i] = y == 0 ? LEVEL : Double.NaN;
                if (y != 0) GlacierBasins.Floor.lake(wanted, ground, i, 0, y);
            }
        }
    }

    private static GlacierIce slab(GlacierBasins.Floor floor) {
        return slab(floor, false);
    }

    private static GlacierIce slab(GlacierBasins.Floor floor, boolean shores) {
        int n = 33;
        float[] bed = new float[n * n], roof = new float[n * n];
        Arrays.fill(bed, LEVEL);
        Arrays.fill(roof, LEVEL + 55);
        int[] axis = new int[n - 4];
        for (int i = 0; i < axis.length; i++) axis[i] = n * (n / 2) + i + 2;
        var valley = new GlacierPlan.Valley(-256, -256, n, n, 16, bed, bed, roof, axis, 0, 100, 0);
        var settings = new GlacierPlan.Settings(1, 0.5, 0.7, 0.5, 0.5, 0, false, true);
        var rows = new GlacierIce.Builder();
        new IceTongue(valley, settings, 6).survey(rows, floor, -64, 1024, SolveControl.NONE, shores);
        return decode(rows.build(6).words());
    }

    @Test void theSurveyKeepsTheContactFloorWithoutTheOrdinaryBankProfile() {
        double level = LakeOutlineTest.LEVEL;
        var river = new GateFixtures.Drawn().at(800, 700, level + 1, 8).to(800, 540, level, 8, 10);
        var form = LakeOutlineTest.land((i, j) -> j < LakeOutlineTest.SHORE, 2, 6, 0, 0, river);
        form.header.read.forProducer(StoredForm.ICE_SHORE_PRODUCER);
        try (var ordinary = new FluvialReader(form); var bed = GlacierBasins.beforeBanks(form, SolveControl.NONE)) {
            var a = new BlockSample();
            var b = new BlockSample();
            boolean wet = false;
            for (int z = 535; z <= 615; z++) {
                ordinary.sampleForPlacement(775, z, level + 27, a, true);
                bed.sampleForPlacement(775, z, level + 27, b, true);
                assertEquals(a.water, b.water);
                if (Double.isFinite(a.water)) assertEquals(a.bed, b.bed);
                else if (wet) {
                    assertEquals(0, GlacierBasins.bankLake(a, 775, z));
                    assertTrue(a.height < level + 6);
                    assertTrue(b.height >= level + 18);
                    return;
                }
                wet = Double.isFinite(a.water);
            }
            fail("No held bank");
        }
    }

    @Test void onlyTheInteriorLakeReclaimsTheSurveyBeforeTheIceIsLaid() {
        GlacierBasins.Survey floor = (x, z, width, wanted, ground, inputs, banks) -> {
            if (banks != null) assertEquals(java.util.Set.of(0), banks);
            for (int i = 0; i < wanted.length; i++) {
                if (wanted[i] <= 0 && wanted[i] != GlacierBasins.Floor.FRINGE) continue;
                int px = x + i % width, pz = z + i / width;
                int lake = px > 100 ? 1 : 0;
                if (Math.hypot(px - 202 * lake, pz) < 12) GlacierBasins.Floor.lake(wanted, ground, i, lake, LEVEL);
                else ground[i] = banks != null && banks.contains(lake) ? LEVEL + 18 : LEVEL + 4;
            }
        };
        var ice = slab(floor, true);
        assertEquals(LEVEL + 18, rock(ice.at(60, 0)));
        assertEquals(LEVEL + 4, rock(ice.at(180, 0)));
        assertEquals(0, ice.at(0, 0));
        assertEquals(0, ice.at(202, 0));
        assertTrue(has(ice.at(12, 0), BARE));
    }

    @Test void iceSlopesToTheInteriorLakeAcrossPageAndChunkEdges() {
        var ice = slab(new Basin());
        int[] rim = {roof(ice.at(-24, 0)), roof(ice.at(24, 0)), roof(ice.at(0, -24)), roof(ice.at(0, 24))};
        assertTrue(Arrays.stream(rim).allMatch(y -> y > LEVEL && y <= LEVEL + 6), Arrays.toString(rim));
        assertEquals(0, ice.at(-23, 0));
        assertTrue(roof(ice.at(48, 0)) > LEVEL + 6);
    }

    @Test void aSingleDryPixelSurroundedByLakeKeepsRockAndOneMineralCap() {
        long column = slab(new Basin()).at(0, 0);
        assertEquals(LEVEL, rock(column));
        assertEquals(LEVEL + 1, roof(column));
        assertTrue(has(column, DEBRIS));
        assertTrue(cover(column) == ANDESITE || cover(column) == GRAVEL || cover(column) == GRIT);
    }

    @Test void aRefusedFloorWithoutWaterIsNotACalvingLake() {
        var ice = slab((x, z, width, wanted, ground) -> {
            Arrays.fill(ground, LEVEL);
            ground[-z * width - x] = Double.NaN;
        });
        assertEquals(0, ice.at(0, 0));
        assertTrue(roof(ice.at(1, 0)) > LEVEL + 6);
    }

    private static final int W = 192;
    private static final long SOLID = pack(400, 401, 423, PACKED, 0);

    @Test void theHeldEdgeAndItsLevelStreamLowerRockUntilTheFirstWaterStep() {
        long[] ice = new long[W * W];
        int[] lakes = new int[ice.length];
        int edge = 96 * W + 50;
        lakes[edge] = LEVEL << 16 | 1;
        long cliff = pack(426, 427, 435, BLUE, 0);
        ice[edge - 1] = cliff;
        ice[edge - W] = cliff;
        ice[edge + 14 + W] = cliff;
        double[] along = new double[ice.length];
        Arrays.fill(along, 50);
        var valley = new GlacierPlan.Valley(0, 0, 13, 13, 16, new float[169], null, null, new int[]{78, 88}, 0, 100, 0);
        var lake = new IceLake(valley, 6, new double[]{0, 160}, new double[]{96, 96}, new double[]{0, 160});
        GlacierBasins.Floor survey = (x, z, width, wanted, ground) -> {
            assertEquals(0, wanted[edge - 40 * W - 40], "outside even the longest apron");
            for (int i = 0; i < wanted.length; i++) {
                if (wanted[i] != GlacierBasins.Floor.FRINGE) continue;
                ground[i] = 427;
                if (i > edge && i <= edge + 60) {
                    wanted[i] = GlacierBasins.Floor.CHANNEL;
                    ground[i] = i <= edge + 20 ? LEVEL : LEVEL + 1;
                }
                if (i == edge - 2 * W) GlacierBasins.Floor.lake(wanted, ground, i, 1, LEVEL + 7);
                if (i == edge - 3) ground[i] = Double.NaN;
            }
        };
        assertTrue(lake.shape(ice, lakes, along, new double[ice.length], new byte[ice.length], SolveControl.NONE, survey));
        for (int i : new int[]{edge - 1, edge + 14 + W, edge + 14 - W}) {
            assertTrue(has(ice[i], BARE));
            assertTrue(roof(ice[i]) >= LEVEL + 1 && roof(ice[i]) <= LEVEL + 4);
        }
        assertEquals(0, ice[edge + 14]);
        assertEquals(0, ice[edge + 56 - W]);
        assertEquals(0, ice[edge - 3]);
        assertTrue(roof(ice[edge - W]) > LEVEL + 7);
        assertTrue(roof(ice[edge - 8]) < roof(ice[edge - 18]));
        assertEquals(0, ice[edge - 36]);
    }

    @Test void aLoweredBankCountsAsGlacierOnlyWhileIceRemainsUnderTheCover() {
        int x = -37024, z = -30073, bank = 96 * W + 96, edge = bank - W - 60;
        long[] ice = new long[W * W];
        int[] lakes = new int[ice.length];
        lakes[edge] = 254 << 16 | 1;
        ice[edge - 1] = pack(256, 257, 261, PACKED, 0);
        ice[bank] = pack(256, 257, 261, GRAVEL, DEBRIS);
        ice[bank + 1] = ice[bank + 16] = pack(255, 256, 261, GRAVEL, DEBRIS);
        ice[bank + 2] = pack(256, 257, 261, PACKED, 0);
        ice[bank + 3] = ice[bank + 20] = pack(254, 255, 261, SNOW, 0);
        float[] raw = new float[169];
        for (int i = 0; i < raw.length; i++) raw[i] = 256 + 80 * (6 - i / 13);
        var valley = new GlacierPlan.Valley(x - 96, z - 96, 13, 13, 16, raw, null, null, new int[]{78, 88}, 0, 100, 0);
        var lake = new IceLake(valley, 6, new double[]{x - 96, x + 64}, new double[]{z, z}, new double[]{0, 160});
        GlacierBasins.Floor survey = (x0, z0, width, wanted, ground) -> {
            for (int i = 0; i < wanted.length; i++) {
                if (wanted[i] != GlacierBasins.Floor.FRINGE) continue;
                ground[i] = 256;
                if (i > edge && i <= edge + 84) {
                    wanted[i] = GlacierBasins.Floor.CHANNEL;
                    ground[i] = 254;
                }
            }
        };
        assertTrue(lake.shape(ice, lakes, new double[ice.length], new double[ice.length], new byte[ice.length],
            SolveControl.NONE, survey));
        long bare = pack(257, 258, 258, ANDESITE, BARE);
        assertEquals(bare, ice[bank]);
        assertEquals(bare, ice[bank + 1]);
        assertEquals(pack(256, 257, 258, PACKED, 0), ice[bank + 2]);
        assertEquals(bare, ice[bank + 3]);
        assertEquals(pack(255, 256, 258, GRAVEL, DEBRIS), ice[bank + 16]);
        assertEquals(pack(254, 255, 258, SNOW, 0), ice[bank + 20]);
    }

    @Test void rockRibsReturnSoonerThanApronsAndLeaveLowShoresAlone() {
        long[] gentle = hillside(0, 0), steep = hillside(16, 0), bumps = hillside(0, 3);
        int levels = 0, higher = 0;
        for (int x = 16; x < W - 16; x++) {
            int shore = 96 * W + x;
            assertEquals(0, gentle[shore + W]);
            assertEquals(0, steep[shore + W]);
            int lip = roof(gentle[shore - W]) - LEVEL;
            assertTrue(lip >= 1 && lip <= 4);
            levels |= 1 << lip;
            int slope = shore - 10 * W;
            assertTrue(roof(steep[slope]) >= roof(gentle[slope]));
            if (roof(steep[slope]) > roof(gentle[slope])) higher++;
            int foot = shore - 4 * W;
            assertTrue(roof(bumps[foot]) > roof(gentle[foot]));
        }
        assertTrue(Integer.bitCount(levels) >= 3);
        assertTrue(higher > 100);
    }

    private static long[] hillside(int rise, int bump) {
        long[] ice = new long[W * W];
        int[] lakes = new int[ice.length];
        Arrays.fill(lakes, 96 * W + 16, 97 * W - 16, LEVEL << 16 | 1);
        ice[96 * W + 15] = SOLID;
        float[] raw = new float[169];
        for (int i = 0; i < raw.length; i++) raw[i] = 427 + rise * (6 - i / 13);
        var valley = new GlacierPlan.Valley(-96, -96, 13, 13, 16, raw, null, null, new int[]{78, 88}, 0, 100, 0);
        var lake = new IceLake(valley, 6, new double[]{-96, 64}, new double[]{0, 0}, new double[]{0, 160});
        GlacierBasins.Floor survey = (x, z, width, wanted, ground) -> {
            for (int i = 0; i < wanted.length; i++) {
                if (wanted[i] != GlacierBasins.Floor.FRINGE) continue;
                int row = i / width;
                ground[i] = row == 97 ? LEVEL + 4 + i % 2 : row == 92 ? 427 + bump : 427;
            }
        };
        assertTrue(lake.shape(ice, lakes, new double[ice.length], new double[ice.length], new byte[ice.length],
            SolveControl.NONE, survey));
        return ice;
    }

    @Test void aLiveCalvingCliffDoesNotRequestRockOutsideItsSurvey() {
        long[] ice = new long[W * W];
        int[] lakes = new int[ice.length];
        int edge = 96 * W + 160;
        lakes[edge] = LEVEL << 16 | 1;
        ice[edge - 1] = pack(426, 427, 439, BLUE, 0);
        var valley = new GlacierPlan.Valley(0, 0, 13, 13, 16, null, null, null, new int[]{78, 88}, 0, 100, 0);
        var lake = new IceLake(valley, 6, new double[]{0, 160}, new double[]{96, 96}, new double[]{0, 160});
        double[] along = new double[ice.length];
        along[edge - 1] = 159;
        assertFalse(lake.shape(ice, lakes, along, new double[ice.length], new byte[ice.length], SolveControl.NONE,
            (x, z, width, wanted, ground) -> fail("calving front")));
        assertEquals(426, rock(ice[edge - 1]));
    }

    @Test void mineralOnlyRunsBelongToTheNewProducer() {
        var prior = new ReadParameters().forProducer(StoredForm.WATERFALLS_PRODUCER);
        var current = new ReadParameters().forProducer(StoredForm.ICE_SHORE_PRODUCER);
        assertFalse(prior.iceShores);
        assertTrue(current.copy().iceShores);
        assertEquals(prior.asMap(), current.asMap());
        var rows = new GlacierIce.Builder();
        rows.row(0, 0, new long[]{pack(401, 402, 402, ANDESITE, BARE)}, 0, 1);
        long[] words = rows.build(6).words();
        assertThrows(IllegalArgumentException.class, () -> decode(words, prior.iceShores));
        assertTrue(has(decode(words, current.iceShores).at(0, 0), BARE));
    }

    private static void shape(long[] ice, int[] lakes, double[] station) {
        var valley = new GlacierPlan.Valley(0, 0, 13, 13, 16, null, null, null, new int[]{78, 88}, 0, 100, 0);
        var shape = new IceLake(valley, 6, new double[]{0, 160}, new double[]{96, 96}, new double[]{0, 160});
        double[] offset = new double[ice.length];
        for (int i = 0; i < ice.length; i++) {
            if (ice[i] == 0) continue;
            station[i] = i % W;
            offset[i] = i / W - 96;
        }
        byte[] shade = new byte[ice.length];
        shape.shape(ice, lakes, station, offset, shade, SolveControl.NONE);
        GlacierSupport.anchor(ice, W, shade, -64, 1024, SolveControl.NONE);
    }

    @Test void aWaterRingedPillarThreeBlocksFromTheTunnelLosesAllThirteenBlocksOfIce() {
        long[] ice = new long[W * W];
        int[] lakes = new int[ice.length];
        int arch = 96 * W + 80, pillar = arch + 3;
        long tunnel = pack(400, 407, 415, BLUE, TUNNEL);
        ice[arch] = tunnel;
        ice[arch - 1] = SOLID;
        ice[pillar] = pack(400, 401, 413, PACKED, 0);
        for (int face : new int[]{-1, 1, -W, W}) lakes[pillar + face] = LEVEL << 16 | 1;
        shape(ice, lakes, new double[ice.length]);
        assertEquals(401, roof(ice[pillar]));
        assertEquals(pack(400, 401, 401, ANDESITE, DEBRIS), ice[pillar]);
        assertEquals(tunnel, ice[arch]);
        assertEquals(SOLID, ice[arch - 1]);
    }

    @Test void aRetreatRunsBackAlongTheSpurButStopsAtTheCollarAndAtDryRock() {
        long[] ice = new long[W * W];
        int[] lakes = new int[ice.length];
        int arch = 96 * W + 80;
        long tunnel = pack(400, 407, 415, BLUE, TUNNEL);
        ice[arch] = tunnel;
        ice[arch - 1] = SOLID;
        // The strip has water only to the north. Its eastern tip is the last face visited.
        for (int i = 1; i <= 5; i++) {
            ice[arch + i] = SOLID;
            lakes[arch + i - W] = LEVEL << 16 | 1;
        }
        // One half of the pair is in the collar. Its neighbour is in the blend.
        ice[arch + 2 * W] = ice[arch + 3 * W] = SOLID;
        lakes[arch + 2 * W + 1] = lakes[arch + 3 * W + 1] = LEVEL << 16 | 1;
        // The last column stands on dry ground with rubble on its only occupied side.
        ice[arch - 3 * W] = ice[arch - 4 * W] = SOLID;
        lakes[arch - 3 * W - 1] = LEVEL << 16 | 1;
        shape(ice, lakes, new double[ice.length]);
        long cap = pack(400, 401, 401, ANDESITE, DEBRIS);
        assertEquals(tunnel, ice[arch]);
        assertEquals(SOLID, ice[arch + 2]);
        for (int i = 3; i <= 5; i++) assertEquals(cap, ice[arch + i]);
        assertEquals(SOLID, ice[arch + 2 * W]);
        assertEquals(cap, ice[arch + 3 * W]);
        assertEquals(cap, ice[arch - 3 * W]);
        assertTrue(roof(ice[arch - 4 * W]) > LEVEL + 1);
    }

    @Test void theSameIceWordsSurviveOneOrSixteenSurveyWorkers() {
        var serial = pairedIsland(1);
        assertEquals(401, roof(serial.at(0, 0)));
        assertEquals(401, roof(serial.at(0, 1)));
        assertArrayEquals(serial.words(), pairedIsland(16).words());
    }

    private static GlacierIce pairedIsland(int threads) {
        try (var workers = new RowParallel(threads, null, SolveControl.NONE)) {
            return slab((x, z, width, wanted, ground) -> workers.forRows(ground.length / width, (from, to) -> {
                for (int i = from * width; i < to * width; i++) {
                    if (wanted[i] == 0) continue;
                    int a = x + i % width, b = z + i / width;
                    if (a * a + b * b < 24 * 24 && !(a == 0 && (b == 0 || b == 1))) {
                        GlacierBasins.Floor.lake(wanted, ground, i, 0, LEVEL);
                    } else ground[i] = LEVEL;
                }
            }));
        }
    }

    @Test void theArchAndShaftKeepTheirRimsWhileTheSideOfTheFrontRecedes() {
        long[] ice = new long[W * W];
        int[] lakes = new int[ice.length];
        double[] station = new double[ice.length];
        for (int z = 8; z < W - 8; z++) {
            Arrays.fill(ice, z * W + 8, z * W + 160, SOLID);
            Arrays.fill(lakes, z * W + 160, z * W + 178, LEVEL << 16 | 1);
        }
        int portal = 96 * W + 159, shaft = 42 * W + 159;
        long arch = pack(400, 407, 415, BLUE, TUNNEL);
        ice[portal] = arch;
        ice[shaft] = 0;
        station[shaft] = IceLake.OPENING;
        long[] before = ice.clone();
        shape(ice, lakes, station);
        for (int p : new int[]{portal, shaft}) {
            for (int z = -2; z <= 2; z++) for (int x = -2; x <= 2; x++) {
                assertEquals(before[p + z * W + x], ice[p + z * W + x]);
            }
        }
        assertEquals(SOLID, ice[portal + 10 * W]);
        assertEquals(401, roof(ice[portal + 64 * W]));
        assertEquals(SOLID, ice[portal + 64 * W - 24]);
        for (int i = 0; i < ice.length; i++) {
            assertTrue(roof(ice[i]) <= roof(before[i]));
            assertEquals(before[i] == 0, ice[i] == 0);
        }
    }

    @Test void adjacentLevelsKeepTheirOwnWaterAndTheSaddleStaysSolid() {
        long[] ice = new long[W * W];
        int[] lakes = new int[ice.length];
        for (int z = 8; z < W - 8; z++) {
            Arrays.fill(ice, z * W + 8, z * W + 100, SOLID);
            int start = z * W + 43;
            Arrays.fill(ice, start, start + 10, 0);
            Arrays.fill(lakes, start, start + 5, LEVEL << 16 | 1);
            Arrays.fill(lakes, start + 5, start + 10, (LEVEL + 2) << 16 | 2);
        }
        int saddle = 96 * W + 48;
        ice[saddle] = pack(403, 404, 423, GRIT, DEBRIS);
        lakes[saddle] = 0;
        ice[saddle + 3 * W] = SOLID;
        lakes[saddle + 3 * W] = 0;
        ice[saddle + 5] = pack(400, 401, 423, SNOW, BRIDGE | CRACK);
        int[] water = lakes.clone();
        shape(ice, lakes, new double[ice.length]);
        assertEquals(403, rock(ice[saddle]));
        assertEquals(404, roof(ice[saddle]));
        assertEquals(GRIT, cover(ice[saddle]));
        assertTrue(roof(ice[saddle + 3 * W]) >= LEVEL + 2);
        assertFalse(has(ice[saddle + 5], BRIDGE));
        assertEquals(401, base(ice[saddle + 5]));
        for (int i = 0; i < ice.length; i++) if (water[i] != 0) {
            assertEquals(0, ice[i]);
            assertEquals(water[i], lakes[i]);
        }
    }

    private static StoredForm shore(int row) {
        var form = LakeOutlineTest.land((x, z) -> z < 48, 2, 3, 0, 0f);
        form.header.read.glaciers = true;
        var rows = new GlacierIce.Builder();
        rows.row(127, row, new long[]{pack(105, 106, 106, ANDESITE, DEBRIS)}, 0, 1);
        return new StoredForm(form.header, form.tiles, form.vectors.withGlaciers(rows.build(6)));
    }

    private static final FluvialReader.IceGround HILL = (x, z) -> LakeOutlineTest.LEVEL + 0.1 * (z - 570);

    private static void contact(FluvialReader reader) {
        assertTrue(reader.iceLake(650, 520, HILL, RillPlan.EMPTY), "far side of the same lake");
        assertTrue(reader.iceLake(128, 573, HILL, RillPlan.EMPTY), "third block behind the shore");
        assertFalse(reader.iceLake(128, 574, HILL, RillPlan.EMPTY));
    }

    @Test void theContactIsDerivedFromTheSamePerimeterAfterReload(@TempDir Path directory) throws Exception {
        var form = shore(571);
        try (var reader = new FluvialReader(form)) {
            contact(reader);
        }
        var codecs = HydrologyArtifactCodecs.production();
        var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, codecs, CompressionCodec.DEFLATE);
        var id = ArtifactFingerprint.hashUtf8("lake beside rubble");
        var files = StoredFormFiles.write(store, 6, id, id, "1".repeat(32), 1024, id, form);
        try (var file = RasterContainer.open(store.directory().resolve(files.raster().fileName()), files.raster(), codecs, ArtifactLimits.PREVIEW)) {
            var data = StoredFormFiles.readReaderData(store, files.raster(), files.vectors(), file.header(), StoredFormFiles.readHeader(file.header()));
            try (var reader = data.reader(new RasterTileCache(file, 2))) {
                contact(reader);
            }
        }
    }

    @Test void aRockGapOrAnOlderProducerKeepsThePlants() {
        try (var reader = new FluvialReader(shore(572))) {
            assertFalse(reader.iceLake(127, 570, HILL, RillPlan.EMPTY));
        }
        var legacy = shore(571);
        legacy.header.read.forProducer(34);
        try (var reader = new FluvialReader(legacy)) {
            assertFalse(reader.iceLake(127, 570, HILL, RillPlan.EMPTY));
        }
    }

    @Test void aTunnelKeepsTheFarAbutmentOfItsTwoBridges() {
        long[] ice = new long[W * W];
        int[] lakes = new int[ice.length];
        int p = 96 * W + 48;
        ice[p] = pack(404, 408, 411, BLUE, TUNNEL);
        ice[p + 1] = ice[p + 2] = pack(400, 401, 412, SNOW, BRIDGE | CRACK);
        ice[p + 3] = pack(400, 401, 411, PACKED, 0);
        for (int j = -1; j <= 1; j++) for (int i = -1; i <= 4; i++) {
            int q = p + j * W + i;
            if (ice[q] == 0) lakes[q] = LEVEL << 16 | 1;
        }
        long[] before = ice.clone();
        shape(ice, lakes, new double[ice.length]);
        assertEquals(before[p], ice[p], "tunnel");
        assertArrayEquals(before, ice);
    }

    @Test void theJoinedColumnBelongsToTheHigherLakeDespiteTheNearerOutline() {
        var read = new ReadParameters().forProducer(StoredForm.WATERFALLS_PRODUCER);
        read.glaciers = read.lakeEnds = read.softWaters = read.riverTable = true;
        var h = new StoredForm.Header(StoredForm.VERSION, -128, -128, 8, 32, 32, 64, read);
        int n = 32 * 32;
        short[] ids = new short[n];
        byte[] flags = new byte[n];
        float[] heights = new float[n];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        Arrays.fill(heights, 404);
        for (int z : new int[]{0, 8}) for (int x : new int[]{-16, -8, 8, 16}) {
            int i = (16 + z / 8) * 32 + 16 + x / 8;
            ids[i] = (short) (x < 0 ? 1 : 2);
            heights[i] = 398;
            flags[i] |= StoredForm.LAKE;
        }
        var tiles = StoredForm.buildTiles(h, new float[n], heights, flags, ids, new byte[n]);
        var rows = new GlacierIce.Builder();
        rows.row(-1, 0, new long[]{SOLID, SOLID}, 0, 2);
        int cells = (int) Math.ceil(248.0 / ChannelVectors.INDEX_CELL) + 1;
        var v = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], new float[]{400.25f, 400.5f}, new int[]{4, 4}, -128, -128,
            cells, cells, new int[cells * cells + 1], new int[0]);
        var form = new StoredForm(h, tiles, v.withTable(RiverTable.neutral(v, 1)).withGlaciers(rows.build(6)));
        FluvialReader.IceGround ground = (x, z) -> x < -1 || z > 0 ? 398 : 404;
        try (var reader = new FluvialReader(form)) {
            var point = new BlockSample();
            assertEquals(0, LakeOutline.line(reader, null, 0, 1, point).lake);
            reader.sampleForPlacement(0, 1, ground.height(0, 1), point, true, RillPlan.EMPTY, ground);
            assertEquals(1, point.lake, "the joined water");
            assertTrue(reader.iceLake(-12, 4, ground, RillPlan.EMPTY), "west lake");
            assertTrue(reader.iceLake(0, 1, ground, RillPlan.EMPTY), "east lake at the join");
        }
    }

    @Test void seaWaterOnTheSameLandmassKeepsItsPlants() {
        var form = shore(571);
        var tile = form.source().tile(0, 0);
        for (int j = 70; j < 90; j++) for (int i = 4; i < 20; i++) {
            int p = (j + StoredForm.APRON_LO) * StoredForm.EDGE + i + StoredForm.APRON_LO;
            tile.flags[p] |= StoredForm.OCEAN;
            tile.zFinal[p] = (short) (60 / StoredForm.Z_QUANTUM);
        }
        try (var reader = new FluvialReader(form)) {
            var point = new BlockSample();
            reader.sampleForPlacement(120, 960, 60, point);
            assertEquals(BlockSample.SEA, point.landform);
            assertTrue(reader.iceLake(127, 570, HILL, RillPlan.EMPTY));
            assertFalse(reader.iceLake(120, 960, (x, z) -> z > 900 ? 60 : HILL.height(x, z), RillPlan.EMPTY));
        }
    }
}
