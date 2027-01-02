package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.function.DoubleBinaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WetBed;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;
import static org.junit.jupiter.api.Assertions.*;

class GlacierStoreTest {
    @Test void aCapNeedsASolidFacePathThroughTheFinishedCrevasse() {
        int w = 9;
        long[] ice = new long[w * 6];
        long cap = GlacierIce.pack(465, 466, 485, GlacierIce.SNOW, GlacierIce.CRACK | GlacierIce.BRIDGE);
        long lip = GlacierIce.pack(465, 466, 483, GlacierIce.PACKED, 0);
        long wall = GlacierIce.pack(465, 466, 484, GlacierIce.PACKED, 0);
        long arch = GlacierIce.pack(465, 472, 482, GlacierIce.PACKED, GlacierIce.TUNNEL);
        // The first two caps meet only each other. The wall touches the first diagonally.
        ice[w + 1] = lip;
        ice[w + 2] = ice[w + 3] = cap;
        ice[w + 4] = lip;
        ice[2 * w + 1] = wall;
        // Three caps reach the far wall through a single block of vertical overlap.
        ice[3 * w + 4] = ice[3 * w + 5] = ice[3 * w + 6] = cap;
        ice[3 * w + 7] = wall;
        ice[4 * w + 6] = arch;
        ice[4 * w + 1] = arch;
        byte[] shade = new byte[ice.length];
        java.util.Arrays.fill(shade, (byte) 19);
        GlacierSupport.anchor(ice, w, shade, -64, 512, SolveControl.NONE);
        long filled = GlacierIce.pack(465, 466, 485, GlacierIce.SNOW, GlacierIce.CRACK);
        assertEquals(filled, ice[w + 2]);
        assertEquals(filled, ice[w + 3]);
        assertEquals(lip, ice[w + 4]);
        for (int i = 4; i <= 6; i++) assertEquals(cap, ice[3 * w + i]);
        assertEquals(arch, ice[4 * w + 6]);
        assertEquals(GlacierIce.pack(465, 466, 482, GlacierIce.PACKED, 0), ice[4 * w + 1]);
    }

    @Test void aBridgeCannotRestOnTheFirstBlockAboveTheBuildCeiling() {
        int w = 6, p = w * 2 + 2;
        long[] ice = new long[w * 5];
        int flags = GlacierIce.CRACK | GlacierIce.BRIDGE;
        long lip = GlacierIce.pack(450, 451, 478, GlacierIce.PACKED, 0);
        ice[p - 1] = ice[p - w] = ice[p + w] = lip;
        ice[p] = GlacierIce.pack(450, 451, 480, GlacierIce.SNOW, flags);
        ice[p + 1] = GlacierIce.pack(450, 451, 481, GlacierIce.SNOW, flags);
        ice[p + 2] = GlacierIce.pack(450, 451, 481, GlacierIce.PACKED, 0);
        long[] original = ice.clone();
        byte[] shade = new byte[ice.length];
        // Both caps reach the wall through Y 480 if that block exists.
        GlacierSupport.anchor(ice, w, shade, -64, 496, SolveControl.NONE);
        assertArrayEquals(original, ice);
        GlacierSupport.anchor(ice, w, shade, -64, 480, SolveControl.NONE);
        // Only the snow at 479 would hang in air. The wholly invisible cap stays untouched.
        original[p] = GlacierIce.pack(450, 451, 480, GlacierIce.SNOW, GlacierIce.CRACK);
        assertArrayEquals(original, ice);
    }

    @Test void aGapWiderThanHalfTheKeySpaceIsStillAMiss() {
        long[] column = {GlacierIce.pack(100, 101, 119, GlacierIce.PACKED, 0)};
        var rows = new GlacierIce.Builder();
        rows.row(0, Integer.MIN_VALUE, column, 0, 1);
        rows.row(0, 10, column, 0, 1);
        var ice = GlacierIce.decode(rows.build(42).words());
        assertEquals(column[0], ice.at(0, Integer.MIN_VALUE));
        assertEquals(0, ice.at(0, 1));
        assertEquals(0, ice.at(2, 1));
        assertEquals(column[0], ice.at(0, 10));
    }

    @Test void fourValleysShareOneWorkspaceAndRetainOnlyThePackedIce() {
        int side = 1536, cells = 128 * 1400;
        class Budget implements BlockCompositionAssembly.Lease, SolveControl, PublicationProgress {
            long held, live, packing;
            int scratchClaims;
            final java.util.List<Integer> surveyed = new java.util.ArrayList<>();

            @Override public void publication(Step step, int completed, int total) {
                assertEquals(Step.GLACIERS, step);
                assertEquals(4, total);
                surveyed.add(completed);
            }

            @Override public boolean cancelled() { return false; }
            @Override public void progress(String stage, double fraction) {}
            @Override public BlockCompositionAssembly.Lease riverLease() { return this; }
            @Override public void reserveRequired(String part, long bytes) {
                if (part.equals("ice-scratch") && bytes > 0) {
                    scratchClaims++;
                    assertTrue(bytes >= 25L * side * side);
                }
                if (part.equals("ice-columns")) packing = held;
                held += bytes;
                assertTrue(held >= live && held <= (160L << 20));
            }
            @Override public void allocated(String part, long bytes) {
                live += bytes;
                assertTrue(live <= held);
            }
            @Override public void retire(String part, long bytes) {
                live -= bytes;
                held -= bytes;
            }
        }
        var budget = new Budget();
        var valleys = new java.util.ArrayList<GlacierPlan.Valley>();
        float[] bed = new float[97 * 97], roof = new float[bed.length];
        java.util.Arrays.fill(bed, 700);
        java.util.Arrays.fill(roof, 742);
        for (int i = 0; i < 4; i++) {
            int[] axis = {4 * 97 + 8, 92 * 97 + 8};
            valleys.add(new GlacierPlan.Valley(i * side, 0, 97, 97, 16, bed, bed, roof, axis, 0, 100, 0));
        }
        var grid = new GlacierPlan.Domain(0, 0, 385, 97, 16, 62, 42);
        var settings = new GlacierPlan.Settings(1, 0.5, 0.7, 0.5, 0.5, 0, false, false);
        var basins = new GlacierBasins(grid, settings, valleys, 0);
        var form = RiverBandTest.table(RiverBandTest.straight(16));
        var solve = new HydrologyResult(false, null, form, java.util.Map.of(), 0);
        var rock = floor((x, z) -> x % side >= 64 && x % side < 192 && z >= 68 && z < 1468 ? 700 : Double.NaN);
        var ice = basins.publish(solve, rock, -64, 1024, budget).stored.vectors.glaciers;
        assertEquals(4 * cells, ice.size());
        assertEquals(java.util.List.of(1, 2, 3, 4), budget.surveyed);
        assertEquals(1, budget.scratchClaims);
        assertTrue(budget.packing >= 4L * cells * 8 && budget.packing < (20L << 20));
        assertEquals(ice.bytes(), budget.held);
        assertEquals(budget.held, budget.live);
    }

    @Test void branchesMeetAcrossTheTileBorderAfterReload(@TempDir Path directory) throws Exception {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset().forNewWorld();
        var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
        var rows = new GlacierIce.Builder();
        long[] cells = {
            GlacierIce.pack(120, 121, 152, GlacierIce.SNOW, GlacierIce.BRIDGE),
            GlacierIce.pack(120, 128, 150, GlacierIce.PACKED, GlacierIce.TUNNEL),
            0, GlacierIce.pack(120, 121, 144, GlacierIce.ANDESITE, GlacierIce.DEBRIS)
        };
        rows.row(127, 112, cells, 0, cells.length);
        var ice = rows.build(42);
        var original = RiverBandTest.straight(16);
        var h = original.header;
        var header = new StoredForm.Header(StoredForm.VERSION, h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, h.read);
        var form = RiverBandTest.table(new StoredForm(header, original.tiles, original.vectors.withGlaciers(ice)));
        form.header.read.glaciers = true;
        var codecs = HydrologyArtifactCodecs.production();
        var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, codecs, CompressionCodec.DEFLATE);
        var id = ArtifactFingerprint.hashUtf8("ice columns");
        int units = terrain.levels.worldHeight;
        var files = StoredFormFiles.write(store, 42, id, id, "1".repeat(32), units, id, form);
        try (var raster = RasterContainer.open(store.directory().resolve(files.raster().fileName()), files.raster(), codecs, ArtifactLimits.PREVIEW)) {
            var data = StoredFormFiles.readReaderData(store, files.raster(), files.vectors(), raster.header(), StoredFormFiles.readHeader(raster.header()));
            var copy = data.channels().glaciers;
            assertTrue(data.header().read.glaciers);
            assertArrayEquals(ice.words(), copy.words());
            assertEquals(3, copy.size());
            var tiles = new RasterTileCache(raster, 2);
            var owner = new RealisticFluvialOverlay.Island(data.reader(tiles), 0, 0, 256, 256, new long[0], tiles);
            var overlay = new RealisticFluvialOverlay(List.of(owner), units);
            try (var preview = new ReadyPreviewBase(terrain, overlay, () -> true);
                    var workers = Executors.newFixedThreadPool(2)) {
                var left = workers.submit(() -> walk(overlay, preview, terrain, cells, false));
                var right = workers.submit(() -> walk(overlay, preview, terrain, cells, true));
                left.get();
                right.get();
            }
        } finally {
            terrain.close();
        }
    }

    private static boolean walk(RealisticFluvialOverlay overlay, ReadyPreviewBase preview, GeneratorContext terrain,
                                long[] cells, boolean reverse) {
        var scratch = overlay.newScratch();
        var p = new ReadyPreviewBase.CoarsePoint();
        var cell = new Cell();
        for (int j = 0; j < cells.length; ++j) {
            int i = reverse ? cells.length - j - 1 : j;
            int x = 127 + i;
            assertEquals(cells[i], overlay.glacier(x, 112));
            cell.reset().height = terrain.levels.scale(120);
            overlay.compose(cell, x, 112, scratch);
            assertEquals(cells[i] != 0, cell.fluvialLandform == FluvialLandform.GLACIER);
            assertTrue(preview.sampleCoarse(x, 112, p));
            assertEquals(cells[i], p.glacier());
            if (cells[i] == 0) {
                WetBed.apply(cell, (long) SandBand.BEACH << 32, false);
                assertEquals(SandBand.BEACH, WetBed.bank(cell));
                assertNotEquals(FluvialLandform.GLACIER, cell.fluvialLandform);
                continue;
            }
            assertEquals(GlacierIce.roof(cells[i]), p.solidTopY());
            assertEquals(p.solidTopY(), WaterSurfaceResolver.floorY(cell, terrain.levels));
            assertEquals(WaterSurfaceResolver.NO_WATER, WaterSurfaceResolver.surfaceY(cell, terrain.levels));
            assertTrue(preview.sampleFlow(x, 112, island -> null, p));
            assertEquals(cells[i], p.glacier());
            assertEquals(GlacierIce.roof(cells[i]), p.solidTopY());
        }
        var plan = FluvialWaterPlanner.plan(terrain.levels, (x, z) -> {
            cell.reset().height = terrain.levels.scale(120);
            overlay.compose(cell, x, z, scratch);
            return cell;
        }, reverse ? 112 : 128, 112, (x, y, z) -> true);
        assertFalse(plan.hasWater(reverse ? 15 : 0));
        return true;
    }

    @Test void firnFollowsAreaAndOnlyTheSurfaceCanChange() {
        int stride = 12, w = 21, h = 18, side = (w - 1) * stride;
        int[] axis = {w * 9 + 2, w * 9 + 18};
        float[] blank = new float[w * h];
        var valley = new GlacierPlan.Valley(200, -40, w, h, stride, blank, blank, blank, axis, 0, 100, 0);
        long[] ice = new long[side * (h - 1) * stride];
        for (int z = 12; z < 192; z++) for (int x = 12; x < 228; x++) {
            if (x > 148 && z > 48) continue;
            int y = 845 - 2 * x;
            ice[z * side + x] = GlacierIce.pack(y - 26, y - 25, y, GlacierIce.PACKED, 0);
        }
        long[] before = ice.clone();
        byte[] exposure = new byte[ice.length];
        int line = GlacierCover.dress(valley, 42, ice, exposure, SolveControl.NONE);
        int above = 0, snow = 0, blue = 0, area = 0;
        for (int i = 0; i < ice.length; i++) {
            assertEquals(before[i] & ~(255L << 48), ice[i] & ~(255L << 48));
            if (ice[i] == 0) continue;
            area++;
            if (GlacierIce.roof(ice[i]) - exposure[i] >= line) above++;
            if (GlacierIce.cover(ice[i]) == GlacierIce.SNOW) snow++;
            if (GlacierIce.cover(ice[i]) == GlacierIce.BLUE) blue++;
        }
        assertEquals(0.60, above / (double) area, 0.01);
        assertEquals(0.60, snow / (double) area, 0.05);
        assertTrue(blue < area * 0.05);
    }

    private static GlacierBasins.Floor floor(DoubleBinaryOperator sample) {
        return (x, z, width, wanted, ground) -> {
            for (int p = 0; p < wanted.length; p++) {
                if (wanted[p] != 0) ground[p] = sample.applyAsDouble(x + p % width, z + p / width);
            }
        };
    }

    @Test void aThinFringeCannotExposeOneBlockEvenOnTheLowestGround() {
        float[] bed = new float[36], roof = new float[36];
        java.util.Arrays.fill(bed, 400);
        java.util.Arrays.fill(roof, 402);
        var v = new GlacierPlan.Valley(-20, -20, 6, 6, 12, bed, bed, roof, new int[] {14, 15}, 0, 0, 0);
        var s = new GlacierPlan.Settings(1, 0.5, 0.7, 0.5, 0.5, 1, true, true);
        var rows = new GlacierIce.Builder();
        new IceTongue(v, s, 6).survey(rows, floor((x, z) -> fail("unneeded placement")), -64, 1024, SolveControl.NONE);
        assertNull(rows.build(6));
        var surface = new GlacierSurface(v, 6, 1);
        var column = new GlacierSurface.Column();
        for (int z = -8; z < 28; z++) for (int x = -8; x < 28; x++) {
            surface.sample(x, z, 0, column);
            assertTrue(column.roof < 1);
        }
    }

    /** A slab of ice over level rock at Y 400, with a round lake in its middle or without one. */
    private static GlacierIce slab(int thickness, boolean lake) {
        return slab(thickness, lake ? 384 : Double.NaN);
    }

    private static GlacierIce slab(int thickness, double lakeX) {
        int w = 49, step = 16, middle = (w - 1) * step / 2;
        float[] ground = new float[w * w], roof = new float[ground.length];
        java.util.Arrays.fill(ground, 400);
        java.util.Arrays.fill(roof, 400 + thickness);
        int[] axis = new int[w - 8];
        for (int j = 0; j < axis.length; j++) axis[j] = w * (w / 2) + 4 + j;
        var valley = new GlacierPlan.Valley(0, 0, w, w, step, ground, ground, roof, axis, 0, 100, 0);
        // No crevasses: a front stretches the ice behind it, and the form alone is measured.
        var settings = new GlacierPlan.Settings(1, 0.5, 0.7, 0.5, 0.5, 0, false, true);
        var rows = new GlacierIce.Builder();
        new IceTongue(valley, settings, 6).survey(rows, floor((x, z) -> Math.hypot(x - lakeX, z - middle) < 30 ? Double.NaN : 400),
            -64, 1024, SolveControl.NONE);
        return GlacierIce.decode(rows.build(6).words());
    }

    private static int thickness(long column) { return GlacierIce.roof(column) - GlacierIce.rock(column); }

    @Test void aLakeAtTheEastEdgeCannotCalveTheWestEdge() {
        var ice = slab(90, 720);
        assertEquals(0, ice.at(720, 384));
        int west = thickness(ice.at(32, 384));
        assertTrue(west >= 87, west + " blocks of ice over 650 blocks from water");
    }

    @Test void thickIceComesDownToALakeInOneFrontAndASlope() {
        var ice = slab(90, true);
        int middle = 384, shore = 0, lowest = 999, highest = 0, steepest = 0;
        for (int z = middle - 260; z < middle + 260; z++) for (int x = middle - 260; x < middle + 260; x++) {
            long column = ice.at(x, z);
            double away = Math.hypot(x - middle, z - middle) - 30;
            if (column == 0) {
                assertTrue(away < 1, "hole at " + x + "/" + z);
                continue;
            }
            int thick = thickness(column);
            if (ice.at(x - 1, z) == 0 || ice.at(x + 1, z) == 0 || ice.at(x, z - 1) == 0 || ice.at(x, z + 1) == 0) {
                shore++;
                lowest = Math.min(lowest, thick);
                highest = Math.max(highest, thick);
            } else if (!GlacierIce.has(column, GlacierIce.DEBRIS) && !GlacierIce.has(ice.at(x + 1, z), GlacierIce.DEBRIS) && ice.at(x + 1, z) != 0) {
                steepest = Math.max(steepest, Math.abs(GlacierIce.roof(ice.at(x + 1, z)) - GlacierIce.roof(column)));
            }
            if (away > 220) assertTrue(thick > 80, thick + " thick " + away + " from the lake");
        }
        assertTrue(shore > 150);
        assertTrue(lowest >= 14 && highest <= 40, "front of " + lowest + " to " + highest);
        assertTrue(steepest <= 6, "a step of " + steepest + " behind the front");
    }

    @Test void iceLowerThanAFrontStandsAtTheLakeAsItDid() {
        var ice = slab(14, true);
        var whole = slab(14, false);
        int same = 0;
        for (int z = 60; z < 700; z++) for (int x = 60; x < 700; x++) {
            long column = ice.at(x, z), other = whole.at(x, z);
            if (column == 0 || GlacierIce.has(column, GlacierIce.DEBRIS) || GlacierIce.has(other, GlacierIce.DEBRIS)) continue;
            assertEquals(GlacierIce.roof(other), GlacierIce.roof(column));
            same++;
        }
        assertTrue(same > 200000, same + " columns");
    }

    /** The lake of the slab with a rock 12 blocks from its eastern shore. */
    @Test void rubbleComesFromRockAndNeverFromTheShoreOfALake() {
        int w = 49, step = 16, middle = (w - 1) * step / 2, rock = middle + 60;
        float[] ground = new float[w * w], roof = new float[ground.length];
        java.util.Arrays.fill(ground, 400);
        java.util.Arrays.fill(roof, 420);
        int[] axis = new int[w - 8];
        for (int j = 0; j < axis.length; j++) axis[j] = w * (w / 2) + 4 + j;
        var valley = new GlacierPlan.Valley(0, 0, w, w, step, ground, ground, roof, axis, 0, 100, 0);
        var rows = new GlacierIce.Builder();
        new IceTongue(valley, new GlacierPlan.Settings(1, 0.5, 0.7, 0.5, 0.5, 0, false, true), 6).survey(rows, floor((x, z) ->
            Math.hypot(x - middle, z - middle) < 30 ? Double.NaN : Math.hypot(x - rock, z - middle) < 18 ? 440 : 400), -64, 1024, SolveControl.NONE);
        var ice = rows.build(6);
        int fromRock = 0, shore = 0, blue = 0, snow = 0;
        for (int z = middle - 90; z < middle + 90; z++) for (int x = middle - 90; x < middle + 90; x++) {
            long column = ice.at(x, z);
            if (column == 0) continue;
            boolean rubble = GlacierIce.has(column, GlacierIce.DEBRIS);
            if (Math.hypot(x - rock, z - middle) < 18 + 26) {
                if (rubble) fromRock++;
            } else {
                assertFalse(rubble, "rubble without a rock at " + x + "/" + z);
                if (Math.hypot(x - middle, z - middle) >= 32) continue;
                shore++;
                // The slab is level and most of it firn. Snow lies up to the edge of the front there.
                if (GlacierIce.cover(column) == GlacierIce.BLUE) blue++;
                else if (GlacierIce.cover(column) == GlacierIce.SNOW) snow++;
            }
        }
        assertTrue(fromRock > 200, fromRock + " columns of rubble at the rock");
        assertTrue(blue > 100 && blue + snow == shore, blue + " blue and " + snow + " snowy of " + shore + " columns at the shore");
    }

    @Test void aSteepUpperSlopeWithoutExtensionKeepsItsFirn() {
        int w = 45, h = 21;
        float[] ground = new float[w * h], roof = ground.clone();
        int[] axis = new int[37];
        for (int i = 0; i < ground.length; i++) {
            ground[i] = 840 - 11 * (i % w);
            roof[i] = ground[i] + 25;
        }
        for (int j = 0; j < axis.length; j++) axis[j] = 10 * w + 4 + j;
        var valley = new GlacierPlan.Valley(0, 0, w, h, 12, ground, ground.clone(), roof, axis, 0, 100, 0);
        var rows = new GlacierIce.Builder();
        var s = new GlacierPlan.Settings(1, 0.5, 0.7, 0.5, 0.5, 1, false, true);
        new IceTongue(valley, s, 6).survey(rows, floor((x, z) -> 840 - 11 * x / 12.0), -64, 1024, SolveControl.NONE);
        var ice = rows.build(6);
        for (int z = 60; z < 180; ++z) for (int x = 60; x < 172; ++x) {
            assertEquals(GlacierIce.SNOW, GlacierIce.cover(ice.at(x, z)));
        }
    }

    /** Blocks from the snout to the open columns over the tunnel of a straight tongue 30 thick. The ground falls by the given
     * blocks a node, twelve times as fast between the two distances. */
    private static List<Integer> shafts(double from, double to) {
        int w = 48, h = 27, middle = 13, toe = 42 * 12;
        double[] fall = new double[w * 12 + 1];
        for (int x = 1; x < fall.length; x++) fall[x] = fall[x - 1] + (toe - x <= to && toe - x >= from ? 1.0 : 1.0 / 12);
        float[] ground = new float[w * h], roof = ground.clone();
        for (int i = 0; i < ground.length; i++) {
            ground[i] = (float) (500 - fall[i % w * 12]);
            roof[i] = ground[i] + 30;
        }
        int[] axis = new int[39];
        for (int j = 0; j < axis.length; ++j) axis[j] = w * middle + 4 + j;
        var valley = new GlacierPlan.Valley(0, 0, w, h, 12, ground, ground.clone(), roof, axis, 0, 100, 0);
        var rows = new GlacierIce.Builder();
        new IceTongue(valley, new GlacierPlan.Settings(1, 0.5, 0.7, 0.5, 0.5, 0, true, true), 42)
            .survey(rows, floor((x, z) -> 500 - fall[(int) x]), -64, 1024, SolveControl.NONE);
        var ice = rows.build(42);
        var open = new java.util.ArrayList<Integer>();
        for (int away = 20; away < 145; away++) for (int z = middle * 12 - 9; z <= middle * 12 + 9; z++) {
            if (ice.at(toe - away, z) == 0) open.add(away);
        }
        return open;
    }

    @Test void theTunnelOpensOnlyWhereItsRoofIsStretched() {
        assertEquals(List.of(), shafts(0, -1));
        for (int step : new int[] {36, 84}) {
            var open = shafts(step - 24, step);
            assertFalse(open.isEmpty());
            for (int away : open) assertEquals(step, away, 20, open.toString());
        }
    }

    @Test void icefallOpensButTheFlatUpperBowlStaysUnbroken() {
        int w = 48, h = 27;
        float[] ground = new float[w * h], roof = ground.clone();
        int[] axis = new int[39];
        for (int i = 0; i < ground.length; i++) {
            int x = i % w;
            ground[i] = 360 - Math.max(0, x - 18) * 6;
            roof[i] = ground[i] + 30;
        }
        for (int j = 0; j < axis.length; ++j) axis[j] = w * 13 + 4 + j;
        var valley = new GlacierPlan.Valley(-400, -160, w, h, 12, ground, ground.clone(), roof, axis, 2, 100, -12);
        var s = new GlacierPlan.Settings(1, 0.5, 0.7, 0.5, 0.5, 1, true, true);
        var rows = new GlacierIce.Builder();
        var rock = floor((x, z) -> z == -20 ? Double.NaN : 360 - Math.max(0, x + 184) * 0.5);
        new IceTongue(valley, s, 42).survey(rows, rock, -64, 1024, SolveControl.NONE);
        var ice = rows.build(42);
        int fractures = 0, debris = 0, bowl = 0, snow = 0, snout = 0, dust = 0;
        for (int z = -125; z < 120; ++z) for (int x = -365; x < 110; ++x) {
            long column = ice.at(x, z);
            if (z == -20) assertEquals(0, column);
            if (GlacierIce.has(column, GlacierIce.CRACK)) {
                assertTrue(x > -225);
                ++fractures;
            }
            if (GlacierIce.has(column, GlacierIce.DEBRIS)) ++debris;
            if (column != 0 && x < -255 && z > 22) {
                bowl++;
                if (GlacierIce.cover(column) == GlacierIce.SNOW) snow++;
            }
            if (column != 0 && x > 40 && z > 22 && !GlacierIce.has(column, GlacierIce.BRIDGE)) {
                assertNotEquals(GlacierIce.SNOW, GlacierIce.cover(column));
                snout++;
                if (GlacierIce.cover(column) == GlacierIce.GRIT) dust++;
            }
        }
        assertTrue(snow > 0.9 * bowl);
        assertTrue(dust > 0 && dust < snout);
        assertTrue(fractures > 0);
        assertTrue(debris > 0);
        assertTrue(GlacierIce.has(ice.at(108, -4), GlacierIce.TUNNEL));
    }
}
