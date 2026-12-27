package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialCarverShield;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

class RealisticFluvialRelictOverlayTest {
	private static final int UNITS = 256;
	private static final RealisticFluvialOverlay RELICTS = relicts();
	private static final RealisticFluvialOverlay TREAD = tread();

	@Test
	void oxbowInteriorAndShoreKeepTheirOwnWaterLevel() {
		assertColumn(RELICTS, 500, 480, 101, 97, 99, FluvialLandform.LAKE, TerrainType.LAKE, true, true);
		// Four blocks off centre of a five-block half-width. The outward climate probe leaves the oxbow.
		assertColumn(RELICTS, 500, 484, 101, 97.4096, 99, FluvialLandform.LAKE, TerrainType.LAKE, true, false);
	}

	@Test
	void wetlandWaterControlsItsMarkAndKeepsLandClimate() {
		assertColumn(RELICTS, 290, 520, 101, (double) 99.3F - 1.0, 99.3F, FluvialLandform.LAKE, TerrainType.LAKE, true, false);
		assertColumn(RELICTS, 290, 480, 101, 101, 0, FluvialLandform.FLOODPLAIN, TerrainType.FLATS, false, false);
	}

	@Test
	void openBranchUsesItsWidthAndWater() {
		assertColumn(RELICTS, 800, 550, 101, (double) 99.4F - 2.0, 99.4F, FluvialLandform.CHANNEL, TerrainType.RIVER, true, false);
	}

	@Test
	void paleochannelComposesItsDryGroove() {
		assertColumn(RELICTS, 700, 520, 101, 99.5, 0, FluvialLandform.FLOODPLAIN, TerrainType.FLATS, false, false);
	}

	@Test
	void treadMarksAndProtectsItsRaisedGround() {
		assertColumn(TREAD, 48, 96, 90, 119, 0, FluvialLandform.FLOODPLAIN, TerrainType.FLATS, true, false);
	}

	@Test
	void dryRelictsAndTreadKeepSurfaceBeyondWaterReach() {
		BlockSample relict = (BlockSample) RELICTS.newScratch();
		assertTrue(RELICTS.keepsSurface(290, 480, relict), "dry wetland carver shield");
		assertEquals(16.0, relict.distanceToWater, "dry wetland reaches the water search cap");
		assertTrue(RELICTS.keepsSurface(700, 520, relict), "paleochannel carver shield");
		assertEquals(16.0, relict.distanceToWater, "paleochannel reaches the water search cap");
		assertTrue(RELICTS.owns(200, 520), "plain control is owned");
		assertFalse(RELICTS.keepsSurface(200, 520, relict), "plain ground outside water reach");
		assertEquals(16.0, relict.distanceToWater, "plain control reaches the same water search cap");

		BlockSample tread = (BlockSample) TREAD.newScratch();
		assertTrue(TREAD.keepsSurface(48, 96, tread), "tread carver shield");
		assertEquals(16.0, tread.distanceToWater, "tread reaches the water search cap");
	}

	@Test
	void interleavedOperationsUseOnlyTheirOwnScratch() {
		BlockSample wet = (BlockSample) RELICTS.newScratch();
		BlockSample dry = (BlockSample) RELICTS.newScratch();
		assertNotSame(wet, dry, "each operation gets its own scratch");

		RELICTS.mark(cell(101), 290, 520, wet);
		assertEquals(BlockSample.WETLAND, wet.landform, "mark writes its caller's scratch");
		assertEquals((double) 99.3F, wet.water, "mark samples wetland water");

		assertTrue(RELICTS.compose(cell(101), 700, 520, dry));
		assertEquals(BlockSample.PALEOCHANNEL, dry.landform, "compose writes its caller's scratch");
		assertEquals(99.5, dry.height, "compose samples the dry groove");
		assertEquals((double) 99.3F, wet.water, "compose leaves the mark scratch alone");

		assertTrue(RELICTS.keepsSurface(290, 480, wet));
		assertTrue(Double.isNaN(wet.water), "carver shield overwrites its caller's water sample");
		assertEquals(99.5, dry.height, "carver shield leaves the compose scratch alone");
	}

	@Test
	void sparseRillUsesTheOwningIslandAndResolvesExactBedsAndWaterAcrossAChunkBorder() {
		// 97 / 112 rounds down as a float. A one-block rill disappears if it loses a block when resolved.
		Levels levels = new Levels(112, 41);
		RealisticFluvialOverlay.Island base = RELICTS.islands().getFirst();
		RillPlan rills = RillPlan.of(List.of(
			new RillPlan.Column(206, 520, 99, 100), new RillPlan.Column(207, 520, 99, 100), new RillPlan.Column(208, 520, 96, 97),
			new RillPlan.Column(500, 480, 81, 82), new RillPlan.Column(800, 550, 81, 82), new RillPlan.Column(-1, 520, 81, 82)));
		RealisticFluvialOverlay.Island withRills = new RealisticFluvialOverlay.Island(base.reader(), -1, base.minZ(), base.maxX(), base.maxZ(),
			base.riverContinents(), null, rills);
		RealisticFluvialOverlay baseline = new RealisticFluvialOverlay(List.of(base), levels.worldHeight);
		RealisticFluvialOverlay overlay = new RealisticFluvialOverlay(List.of(withRills), levels.worldHeight);
		RealisticFluvialOverlay shadowed = new RealisticFluvialOverlay(List.of(base, withRills), levels.worldHeight);
		RealisticFluvialOverlay legacy = new RealisticFluvialOverlay(List.of(base.withRills(RillPlan.legacyDecoration(rills.columns()))), levels.worldHeight);

		Cell heightless = new Cell();
		overlay.mark(heightless, 208, 520);
		assertEquals(FluvialLandform.CREEK, heightless.fluvialLandform, "the structure footprint reads the stepped mark without terrain");
		assertTrue(FluvialLandform.holdsWater(heightless.fluvialLandform));
		assertEquals(0.0F, heightless.height);
		legacy.mark(heightless.reset(), 208, 520);
		assertFalse(FluvialLandform.holdsWater(heightless.fluvialLandform), "experimental decoration bytes do not mark current wet geometry");
		RealisticFluvialOverlayTest.assertSameCell(read(baseline, levels, 208, 520), read(legacy, levels, 208, 520),
			"experimental decoration bytes do not alter current columns");

		Cell rill = new Cell();
		rill.height = levels.scale(101);
		rill.terrain = TerrainType.FLATS;
		overlay.mark(rill, 208.75F, 520.25F);
		assertEquals(levels.scale(101), rill.height, "mark leaves the filter input height alone");
		assertSame(TerrainType.FLATS, rill.terrain, "the rill keeps its land terrain");
		Cell markedWithoutRill = new Cell();
		markedWithoutRill.height = levels.scale(101);
		markedWithoutRill.terrain = TerrainType.FLATS;
		baseline.mark(markedWithoutRill, 208.75F, 520.25F);
		assertBaselineInputs(markedWithoutRill, rill, "mark preserves the climate and filter inputs");
		assertEquals(baseline.compose(markedWithoutRill, 208, 520), overlay.compose(rill, 208, 520));
		assertEquals(new RillPlan.Column(208, 520, 96, 97), rill.fluvialRill);
		assertEquals(96, WaterSurfaceResolver.floorY(rill, levels));
		assertEquals(97, WaterSurfaceResolver.surfaceY(rill, levels));
		assertEquals(levels.scale(96), WaterSurfaceResolver.floorHeight(rill, levels));
		Cell copy = new Cell();
		copy.copyFrom(rill);
		assertSame(rill.fluvialRill, copy.fluvialRill);
		assertNull(copy.reset().fluvialRill);
		assertBaselineInputs(markedWithoutRill, rill, "compose preserves the coarse density input");

		for (int[] pos : new int[][] { { 209, 520 }, { 500, 480 }, { 800, 550 }, { -1, 520 } }) {
			Cell expected = read(baseline, levels, pos[0], pos[1]);
			Cell actual = read(overlay, levels, pos[0], pos[1]);
			RealisticFluvialOverlayTest.assertSameCell(expected, actual, "non-rill column " + pos[0] + "," + pos[1]);
		}
		RealisticFluvialOverlayTest.assertSameCell(read(baseline, levels, 208, 520), read(shadowed, levels, 208, 520), "first island owns the column");

		assertEquals(new RillPlan.Column(207, 520, 99, 100), read(overlay, levels, 207, 520).fluvialRill);
		assertEquals(new RillPlan.Column(208, 520, 96, 97), read(overlay, levels, 208, 520).fluvialRill);
		FluvialWaterPlanner.ColumnSampler sampler = (x, z) -> read(overlay, levels, x, z);
		WaterPlan west = FluvialWaterPlanner.plan(levels, sampler, 192, 512);
		WaterPlan east = FluvialWaterPlanner.plan(levels, sampler, 208, 512);
		assertEquals(100, west.waterTop(WaterPlan.column(15, 8)));
		int fall = WaterPlan.column(0, 8);
		assertEquals(96, east.bed(fall));
		assertEquals(97, east.surface(fall));
		assertEquals(100, east.waterTop(fall), "the existing river settle carries the fall across the chunk border");
		FluvialCarverShield shield = FluvialCarverShield.plan(levels, sampler, 208, 512, (x, z) -> 101, overlay::owns,
			FluvialCarverShield.surfaces(overlay));
		assertEquals(96 - FluvialCarverShield.MARGIN, shield.bottom(fall), "the existing shield protects the authored bed");
		assertEquals(96 - FluvialCarverShield.MARGIN, shield.bottom(WaterPlan.column(0, 7)), "the touching dry face shares the shield");
		assertTrue(shield.test(0, 101, 7), "the carver cannot reopen the crest rim");
	}

	@Test
	void steppedCreeksSealToTheWaterAndKeepThePlungeRimAcrossAChunkEdge() throws Exception {
		var columns = List.of(new RillPlan.Column(207, 517, 99, 100), new RillPlan.Column(207, 520, 99, 100),
			new RillPlan.Column(208, 520, 99, 100, RillPlan.Role.TARN_CREEK), new RillPlan.Column(212, 520, 98, 100, RillPlan.Role.PLUNGE));
		Levels levels = new Levels(UNITS, 41);
		var parent = ArtifactFingerprint.hashUtf8("creek bank");
		String domain = "1".repeat(32);
		for (boolean steps : new boolean[]{false, true}) {
			var plan = RillPlan.readOrdered(columns.size(), true, steps, columns::get);
			var codec = new RillPlanArtifact(RillPlanArtifact.key(domain, parent, plan), domain, parent);
			var saved = codec.deserialize(codec.serialize(plan));
			var island = RELICTS.islands().getFirst().withRills(saved);
			var overlay = new RealisticFluvialOverlay(List.of(island), UNITS);
			var footprint = new Cell();
			overlay.mark(footprint, 207, 517);
			assertEquals(steps ? FluvialLandform.CREEK : FluvialLandform.RILL, footprint.fluvialLandform);
			assertTrue(FluvialLandform.holdsWater(footprint.fluvialLandform));
			var east = FluvialWaterPlanner.plan(levels, (x, z) -> read(overlay, levels, x, z), 208, 512);
			for (int side : new int[]{WaterPlan.column(0, 5), WaterPlan.column(1, 8)}) {
				assertFalse(east.hasWater(side));
				assertEquals(100, east.sealBottom(side));
				assertEquals(steps ? 100 : 101, east.sealTop(side));
			}
			int wet = WaterPlan.column(0, 8);
			assertEquals(FluvialLandform.RILL, east.landform(wet));
			assertEquals(99, east.bed(wet));
			assertEquals(100, east.waterTop(wet));
			assertEquals(WaterPlan.SOURCE, east.profile(wet)[0]);
			assertEquals(101, east.sealTop(WaterPlan.column(5, 8)), "the plunge keeps its pool crest");
		}
	}

	private static void assertBaselineInputs(Cell expected, Cell rill, String message) {
		Cell cell = new Cell();
		cell.copyFrom(rill);
		cell.fluvialRill = null;
		cell.fluvialLandform = expected.fluvialLandform;
		cell.fluvialWaterLevel = expected.fluvialWaterLevel;
		RealisticFluvialOverlayTest.assertSameCell(expected, cell, message);
	}

	private static Cell read(RealisticFluvialOverlay overlay, Levels levels, int x, int z) {
		Cell cell = new Cell();
		cell.height = levels.scale(101);
		cell.terrain = TerrainType.FLATS;
		Object scratch = overlay.newScratch();
		overlay.mark(cell, x, z, scratch);
		overlay.compose(cell, x, z, scratch);
		return cell;
	}

	private static void assertColumn(RealisticFluvialOverlay overlay, int x, int z, double raw, double ground, double water,
			byte mark, Terrain terrain, boolean absolute, boolean riverClimate) {
		String at = " at " + x + "," + z;
		Cell cell = cell(raw);
		Object scratch = overlay.newScratch();
		overlay.mark(cell, x, z, scratch);
		assertEquals(normalize(raw), cell.height, "mark preserves raw height" + at);
		assertEquals(mark, cell.fluvialLandform, "marked landform" + at);
		assertSame(terrain, cell.terrain, "marked terrain" + at);
		assertEquals(absolute, cell.erosionMask, "erosion mask" + at);
		assertEquals(riverClimate, cell.fluvialRiverClimate, "river climate" + at);
		assertEquals(mark == FluvialLandform.LAKE ? normalize(water) : 0.0F, cell.fluvialWaterLevel, "marked water" + at);

		Cell locked = cell(raw);
		overlay.lock(locked, x, z, overlay.newScratch());
		assertEquals(absolute, locked.erosionMask, "the lock alone" + at);
		assertEquals(normalize(raw), locked.height, "lock preserves raw height" + at);
		if (!absolute) assertSame(terrain, locked.terrain, "terrain of an open cell" + at);

		cell.fluvialWaterLevel = 1.0F;
		assertEquals(normalize(raw) != normalize(ground), overlay.compose(cell, x, z, scratch), "compose change" + at);
		assertEquals(mark, cell.fluvialLandform, "composed landform" + at);
		assertEquals(normalize(ground), cell.height, "composed ground" + at);
		assertEquals(normalize(water), cell.fluvialWaterLevel, "composed water" + at);
	}

	private static float normalize(double height) {
		return (float) (height / UNITS);
	}

	private static Cell cell(double raw) {
		Cell cell = new Cell();
		cell.height = normalize(raw);
		cell.terrain = TerrainType.FLATS;
		return cell;
	}

	private static RealisticFluvialOverlay relicts() {
		// RelictFixtures' river, oxbow, wet wetland, dry wetland and paleochannel, followed by a branch joining the river's end.
		int[] segments = { 0, 2, 3, 4, 6, 8, 10, 12 };
		int cells = StoredForm.TILE * 8 / ChannelVectors.INDEX_CELL;
		int[] cellStart = new int[cells * cells + 1];
		int[] cellSegment = new int[cells * cells * segments.length];
		// A dense candidate index suffices for eight straight segments. The reader still decides which reach covers a block.
		for (int c = 0; c < cells * cells; c++) {
			System.arraycopy(segments, 0, cellSegment, cellStart[c], segments.length);
			cellStart[c + 1] = cellStart[c] + segments.length;
		}
		ChannelVectors vectors = ChannelVectors.of(
			new int[] { 0, 2, 6, 8, 10, 12, 14 },
			new float[] { 200, 800, 440, 440, 560, 560, 250, 330, 250, 330, 650, 760, 800, 800 },
			new float[] { 600, 600, 560, 480, 480, 560, 520, 520, 480, 480, 520, 520, 520, 600 },
			new float[] { 100, 99.4F, 99, 99, 99, 99, 99.3F, 99.3F, 99.3F, 99.3F, 105, 105, 99.4F, 99.4F },
			new float[] { 2, 2, 2, 2, 2, 2, 1, 1, 0, 0, 1.5F, 1.5F, 2, 2 },
			new float[] { 10, 10, 10, 10, 10, 10, 8, 8, 8, 8, 10, 10, 8, 8 },
			new int[] { 1, 1, 1, 1, 1, 1 }, new int[] { -1, -1, -1, -1, -1, 0 },
			new byte[] { ChannelVectors.END_OCEAN, ChannelVectors.END_CLOSED, ChannelVectors.END_CLOSED,
				ChannelVectors.END_CLOSED, ChannelVectors.END_CLOSED, ChannelVectors.END_JOIN },
			new byte[] { ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_OXBOW, ChannelVectors.KIND_WETLAND,
				ChannelVectors.KIND_WETLAND, ChannelVectors.KIND_PALEOCHANNEL, ChannelVectors.KIND_OPEN_BRANCH },
			new int[] { -1, 0, 0, 0, 0, 0 }, new float[] { 0, 0.1F, 0.1F, 0.1F, 0.1F, 0.1F },
			new float[0], new int[0], 0, 0, cells, cells, cellStart, cellSegment);
		return overlay(StoredForm.TILE, 8, vectors, null, null);
	}

	private static RealisticFluvialOverlay tread() {
		int nodes = 32;
		int size = StoredForm.EDGE * StoredForm.EDGE;
		short[] ground = new short[size];
		byte[] classes = new byte[size];
		// TerraceFixtures' lower tread at lattice rows 5 through 11, with a quarter-block rise per column.
		for (int z = 5; z <= 11; z++) {
			for (int x = 0; x < nodes; x++) {
				int q = (z + StoredForm.APRON_LO) * StoredForm.EDGE + x + StoredForm.APRON_LO;
				ground[q] = (short) ((118.0 + 0.25 * x) / StoredForm.Z_QUANTUM);
				classes[q] = 1;
			}
		}
		ChannelVectors empty = ChannelVectors.of(new int[] { 0 }, new float[0], new float[0], new float[0], new float[0], new float[0],
			new int[0], new int[0], new byte[0], new float[0], new int[0], 0, 0, 1, 1, new int[2], new int[0]);
		return overlay(nodes, 12, empty, ground, classes);
	}

	private static RealisticFluvialOverlay overlay(int nodes, int spacing, ChannelVectors vectors, short[] ground, byte[] classes) {
		StoredForm.Header header = new StoredForm.Header(0, 0, spacing, nodes, nodes, 40, new ReadParameters());
		int size = StoredForm.EDGE * StoredForm.EDGE;
		byte[] flags = new byte[size];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		StoredForm.Tile tile = new StoredForm.Tile(0, 0, new short[size], ground, flags, null, null, null, classes);
		StoredForm form = new StoredForm(header, new StoredForm.Tile[] { tile }, vectors);
		FluvialReader reader = new FluvialReader(header, form.source(), vectors);
		int max = (nodes - 1) * spacing;
		return new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, max, max)), UNITS);
	}
}
