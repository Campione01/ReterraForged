package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;

import static org.junit.jupiter.api.Assertions.*;

/** Brook mouths at stored tile boundaries, across a patch boundary and beside a lower river. */
class LakeBrookTest {
    private static final float LEVEL = 100.75f;
    private static final int FINE = StoredForm.TILE * 8, COARSE = StoredForm.TILE * 32;

    // A lake of four nodes. On the fine lattice a second lake lies one dry row away, on the coarse one
    // the shore runs 25 blocks past its last node while the line rounds off the corner.
    private static StoredForm land(int step, boolean channel) {
        return land(step, channel, step == 8 ? 101 : 102.25f);
    }

    private static StoredForm land(int step, boolean channel, float dry) {
        var bare = GateFixtures.flatForm(0, null, 0, 0).header.read;
        var read = bare.copy();
        read.lakeEnds = read.sameLakeInletBed = read.softWaters = read.riverTable = true;
        read.lakeStrip = 2;
        read.forProducer(StoredForm.CURRENT_PRODUCER);
        boolean fine = step == 8;
        int side = StoredForm.TILE + 12, n = side * side, originZ = fine ? 0 : -24;
        var h = new StoredForm.Header(StoredForm.VERSION, 0, originZ, step, side, side, 64, read);
        var flags = new byte[n];
        var ids = new short[n];
        var heights = new float[n];
        for (int k = 0; k < n; k++) {
            int i = k % side - StoredForm.TILE, j = k / side - StoredForm.TILE;
            int row = fine ? -1 : 0;
            int id = i < 0 || i > 1 ? 0 : j == row || j == row - 1 ? 1 : fine && (j == 1 || j == 2) ? 2 : 0;
            ids[k] = (short) id;
            flags[k] = (byte) (StoredForm.OWNED | (id == 0 ? 0 : StoredForm.LAKE));
            heights[k] = id == 1 ? LEVEL - 6 : id == 2 ? LEVEL - 3 : dry;
        }
        var tiles = StoredForm.buildTiles(h, new float[n], heights, flags, ids, new byte[n]);
        int cells = (int) Math.ceil((side - 1.0) * step / ChannelVectors.INDEX_CELL) + 1;
        var levels = fine ? new float[]{LEVEL, LEVEL - 1} : new float[]{LEVEL};
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
            new int[0], new int[0], new byte[0], levels, fine ? new int[]{4, 4} : new int[]{4}, 0, 0, cells, cells,
            new int[cells * cells + 1], new int[0]);
        if (channel) {
            vectors = ChannelVectors.index(read, new int[]{0, 2}, new float[]{COARSE + 3, COARSE + 3},
                new float[]{COARSE - 80, COARSE + 80}, new float[]{LEVEL - 2, LEVEL - 2}, new float[]{2, 2}, new float[]{3, 3},
                new int[]{1}, new int[]{-1}, new byte[]{ChannelVectors.END_OCEAN}, null, null, null, levels, vectors.lakeNodes,
                0, originZ, cells, cells, null, true, null, null);
        }
        return new StoredForm(h, tiles, vectors.withTable(RiverTable.neutral(vectors, 1)));
    }

    private static RillPlan.Column step(int x, int z, int top) {
        return new RillPlan.Column(x, z, top - 1, top);
    }

    private static RillPlan brook(int top) {
        return RillPlan.of(List.of(step(COARSE, COARSE + 2, top), step(COARSE, COARSE + 3, top), step(COARSE, COARSE + 4, top)));
    }

    @Test void aShortBrookKeepsItsHeadBehindItsFirstDrop() {
        int a = FINE;
        var plan = RillPlan.of(List.of(step(a, a, 100), step(a, a + 1, 99), step(a, a + 2, 99), step(a, a + 3, 99)));
        try (var r = new FluvialReader(land(8, false))) {
            var p = new BlockSample();
            r.sample(a, a - 2, 99, p);
            assertEquals(LEVEL, p.water);
            r.sampleForPlacement(a, a + 4, 99, p, false, plan);
            assertEquals(LEVEL - 1, p.water);
            for (int z = a - 1; z >= a - 5; z--) {
                r.sampleForPlacement(a, z, 99, p, false, plan);
                assertEquals(LEVEL, p.water, "upper lake at " + z);
                assertTrue(p.height < 100);
            }
            r.sampleForPlacement(a + 1, a - 2, 99, p, false, plan);
            assertTrue(Double.isNaN(p.water) && p.height >= 100, "bank toward the drop");
        }
    }

    @Test void theSurveyedWayCrossesHighGroundOnlyOneColumnWide() {
        int a = COARSE;
        var form = land(32, false);
        var plan = brook(100);
        try (var r = new FluvialReader(form);
             var stored = FluvialReader.fromStored(form.header, form.source(), form.vectors, form.adaptiveFacts())) {
            var p = new BlockSample();
            for (int z = a + 1; z >= a - 2; z--) {
                r.sample(a, z, 106, p);
                assertEquals(LEVEL, p.water, "survey at " + z);
                FilterMark.read(r, a, z, 106, p);
                var mark = FilterMark.divide(r, a, z, 106, plan, p);
                r.sampleForPlacement(a, z, 106, p, false, plan, mark);
                assertEquals(LEVEL, p.water, "placed at " + z);
                assertTrue(p.height < 100);
            }
            for (int z = a - 2; z <= a + 1; z++) {
                var fresh = new BlockSample();
                stored.sampleForPlacement(a, z, 106, fresh, true, plan);
                assertEquals(LEVEL, fresh.water, "snowy point at " + z);
            }
            r.sampleForPlacement(a + 1, a, 106, p, false, plan);
            assertTrue(Double.isNaN(p.water) && p.height >= 100, "only the path is lake");
        }
    }

    @Test void theEighthColumnCanFinishTheWayFromTheBrook() {
        int a = COARSE;
        var plan = RillPlan.of(List.of(step(a, a + 6, 100), step(a, a + 7, 100), step(a, a + 8, 100)));
        try (var reader = new FluvialReader(land(32, false, 101.25f))) {
            var point = new BlockSample();
            for (int z = a + 5; z >= a - 2; z--) {
                reader.sample(a, z, 106, point);
                assertEquals(LEVEL, point.water, "survey at " + z);
                reader.sampleForPlacement(a, z, 106, point, false, plan);
                assertEquals(LEVEL, point.water, "water at distance " + (a + 6 - z));
            }
        }
    }

    @Test void aRawLakeCornerExcludedByALowerChannelIsNotAMouth() {
        int a = COARSE;
        try (var r = new FluvialReader(land(32, true))) {
            var p = new BlockSample();
            assertEquals(0, r.latticeLakeAt(a, a + 1));
            r.sample(a, a + 1, 106, p);
            assertNotEquals(BlockSample.LAKE, p.landform);
            r.sampleForPlacement(a, a + 1, 106, p, false, brook(100));
            assertNotEquals(BlockSample.LAKE, p.landform);
        }
    }

    // Quick lake 368. Keep the four stored steps and put the lower river three columns from the face,
    // outside the survey's two-block strip but inside the separation required of a new path.
    @Test void theSurveyedFaceFeedsTheFirstDropWithoutBedSources() throws IOException {
        TestContexts.bootstrapMinecraft();
        var flat = GateFixtures.flatForm(0, new int[]{63, 63, 64, 64}, 164, 170.1806f);
        var h = flat.header;
        var read = h.read;
        read.lakeEnds = read.sameLakeInletBed = read.softWaters = read.riverTable = read.floorShore = true;
        read.lakeStrip = 2;
        read.forProducer(StoredForm.CURRENT_PRODUCER);
        double left = 7091 - 64 * h.spacing, north = 1933 - 64 * h.spacing;
        var header = new StoredForm.Header(StoredForm.VERSION, left, north, h.spacing, h.width, h.height, h.seaLevel, read);
        int cells = (int) Math.ceil((h.width - 1) * h.spacing / ChannelVectors.INDEX_CELL) + 1;
        var river = ChannelVectors.index(read, new int[]{0, 2}, new float[]{7011, 7171}, new float[]{1937, 1937},
            new float[]{167, 167}, new float[]{2, 2}, new float[]{3, 3}, new int[]{1}, new int[]{-1},
            new byte[]{ChannelVectors.END_OCEAN}, null, null, null, flat.vectors.lakeLevel, flat.vectors.lakeNodes,
            left, north, cells, cells, null, true, null, null);
        var form = new StoredForm(header, flat.tiles, river.withTable(RiverTable.neutral(river, 1)));
        var steps = List.of(step(7092, 1933, 170), step(7093, 1933, 169), step(7093, 1934, 167), step(7093, 1935, 167));
        var brook = RillPlan.readOrdered(steps.size(), true, steps::get);
        try (var reader = new FluvialReader(form)) {
            var survey = new BlockSample();
            reader.sample(7091, 1933, 170, survey);
            assertEquals(BlockSample.LAKE, survey.landform);
            assertEquals(170, Math.floor(survey.water));
            var island = new RealisticFluvialOverlay.Island(reader, 7000, 1840, 7180, 2020).withRills(brook);
            var levels = new Levels(256, 63);
            var overlay = new RealisticFluvialOverlay(List.of(island), levels.worldHeight);
            var scratch = overlay.newScratch();
            var cell = new Cell();
            FluvialWaterPlanner.ColumnSampler columns = (x, z) -> {
                cell.reset().height = levels.scale(172);
                overlay.mark(cell, x, z, scratch);
                overlay.compose(cell, x, z, scratch);
                return cell;
            };
            // A repaired brook is wet too. Check the settler's record of sources it had to supply.
            var repairs = new ArrayList<String>();
            var logger = (Logger) LogManager.getLogger("ReTerraForged");
            var capture = new AbstractAppender("BrookFeed", null, null, true, Property.EMPTY_ARRAY) {
                @Override public void append(LogEvent event) {
                    String text = event.getMessage().getFormattedMessage();
                    if (text.startsWith("REALISTIC water at chunk origin 7088, 1920") && text.contains("rill bed sources")) repairs.add(text);
                }
            };
            capture.start();
            logger.addAppender(capture);
            WaterPlan plan;
            try {
                plan = FluvialWaterPlanner.plan(levels, columns, 7088, 1920);
            } finally {
                logger.removeAppender(capture);
                capture.stop();
            }
            int face = WaterPlan.column(3, 13), tip = WaterPlan.column(4, 13);
            assertAll(() -> assertEquals(FluvialLandform.LAKE, plan.landform(face)),
                () -> assertEquals(169, plan.bed(face)), () -> assertEquals(170, plan.waterTop(face)),
                () -> assertEquals(FluvialLandform.RILL, plan.landform(tip)), () -> assertEquals(170, plan.waterTop(tip)),
                () -> assertTrue(repairs.isEmpty(), repairs::toString));
        }
    }

    @Test void aHigherTipDoesNotClaimTheLakeBelowIt() {
        int a = COARSE;
        try (var r = new FluvialReader(land(32, false))) {
            var p = new BlockSample();
            r.sampleForPlacement(a, a + 1, 106, p, false, brook(101));
            assertTrue(Double.isNaN(p.water));
        }
    }

    @Test void twoNearbyEndsKeepSeparateBanksAndADoubleLipKeepsBothColumns() {
        int a = COARSE;
        try (var r = new FluvialReader(land(32, false))) {
            var point = new BlockSample();
            for (int width : new int[]{4, 1}) {
                var plan = RillPlan.of(List.of(step(a, a + 2, 100), step(a, a + 3, 100),
                    step(a + width, a + 2, 100), step(a + width, a + 3, 100)));
                for (int dx = width; dx >= 0; dx--) {
                    r.sampleForPlacement(a + dx, a, 106, point, false, plan);
                    if (dx == 0 || dx == width) assertEquals(LEVEL, point.water);
                    else assertTrue(Double.isNaN(point.water) && point.height >= 100);
                }
            }
        }
    }

    @Test void aSidePoolAtTheLastStepLeavesTheLakeFaceOpen() {
        int a = COARSE;
        try (var reader = new FluvialReader(land(32, false))) {
            var point = new BlockSample();
            var pool = RillPlan.of(List.of(step(a, a + 2, 100), step(a, a + 3, 100), step(a + 1, a + 2, 100)));
            reader.sampleForPlacement(a, a + 1, 106, point, false, pool);
            assertEquals(LEVEL, point.water);
            var bend = RillPlan.of(List.of(step(a, a + 2, 100), step(a, a + 3, 100),
                step(a + 1, a + 2, 100), step(a + 2, a + 2, 100)));
            reader.sampleForPlacement(a, a + 1, 106, point, false, bend);
            assertTrue(Double.isNaN(point.water), "a bend has no mouth at its elbow");
        }
    }

    @Test void aBrookPassingTheLakeDoesNotOpenItsSide() {
        int a = COARSE;
        var plan = RillPlan.of(List.of(step(a - 1, a + 2, 100), step(a, a + 2, 100), step(a + 1, a + 2, 100),
            step(a + 2, a + 2, 100), step(a + 3, a + 2, 100)));
        try (var r = new FluvialReader(land(32, false))) {
            var p = new BlockSample();
            r.sampleForPlacement(a, a + 1, 106, p, false, plan);
            assertTrue(Double.isNaN(p.water));
        }
    }
}
