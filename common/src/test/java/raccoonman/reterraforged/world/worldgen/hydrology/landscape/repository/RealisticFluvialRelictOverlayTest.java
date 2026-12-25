package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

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
