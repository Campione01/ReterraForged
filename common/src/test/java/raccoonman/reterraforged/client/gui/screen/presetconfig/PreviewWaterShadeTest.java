package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FilterMark;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TileSource;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.WaterFootprint;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.LakeDivideTest;

/**
 * Love's item 4: the preview drew every channel a pixel touched in full water colour, so at the usual zoom the small streams
 * covered the map and the big rivers did not stand out, and lakes grew by the footprint's reach. The shade follows the width of
 * the channel against the pixel and the lake's share of the pixel instead; close in it stays exact.
 */
class PreviewWaterShadeTest {
	private static final int ORIGIN = -160, SPACING = 8, NODES = 40;
	private static final double BASE = 100.0;
	private static final float LAKE_LEVEL = 78.0F;
	// Three east-west channels, 1, 6 and 30 blocks wide, at z = -40, 20 and 100; a lake of 6 x 6 nodes at x 80..120, z -104..-64.
	private static final float[] WIDTHS = { 1.0F, 6.0F, 30.0F };
	private static final float[] ROWS = { -40.0F, 20.0F, 100.0F };
	private static final int LAKE_I0 = 30, LAKE_J0 = 7, LAKE_SIDE = 6;

	@Test
	void theSingleBlockWaterTintAlsoUsesIncomingTerrainAtJoinedTips() {
		try (var reader = new FluvialReader(LakeDivideTest.shore(63))) {
			var island = new RealisticFluvialOverlay.Island(reader, -32, -32, 31, 31);
			var shade = new PreviewWaterShade(List.of(island), () -> {}, cost -> {},
				(x, z, level) -> FilterMark.Divide.on(z == 5 ? 99.75 : 100.25, level));
			assertEquals(1.0F, shade.shade(1, 0, 5, 0, 5));
			assertEquals(0.0F, shade.shade(1, 0, 14, 0, 14));
		}
	}

	@Test
	void theStrengthRuleFadesNarrowChannelsAndWidensBigOnes() {
		assertEquals(0.0F, PreviewWaterShade.channelShade(PreviewWaterShade.strength(2, 50)), "a 2-block stream is left out at 50 blocks a pixel");
		assertEquals(0.35F, PreviewWaterShade.channelShade(PreviewWaterShade.strength(8, 50)), 1e-6F, "an 8-block river fades");
		assertEquals(1.0F, PreviewWaterShade.channelShade(PreviewWaterShade.strength(40, 50)), "a 40-block river shows fully");
		assertEquals(50.0, PreviewWaterShade.drawnWidth(10, 50), 1e-9, "a thin channel draws one pixel wide");
		assertEquals(50.0 * Math.sqrt(2.4), PreviewWaterShade.drawnWidth(40, 50), 1e-9, "a big river draws wider than a pixel");
		assertEquals(400.0, PreviewWaterShade.drawnWidth(400, 100), 1e-9, "a river wider than three pixels keeps its own width");
		assertEquals(1.0F, PreviewWaterShade.channelShade(PreviewWaterShade.strength(2, 4)), "close in, a 2-block stream shows fully");
		assertEquals(0.5F, PreviewWaterShade.lakeShade(0.25), 1e-6F);
		assertEquals(1.0F, PreviewWaterShade.lakeShade(0.8));
	}

	@Test
	void atTheUsualZoomTheSmallStreamDisappearsWhereTheFootprintFilledItsPixels() {
		var fixture = new Fixture(true);
		float step = 32;
		int stream = pixelAcross(ROWS[0], step);
		WaterFootprint footprint = new WaterFootprint();
		fixture.reader.footprint(0, stream, 31, stream + 31, footprint);
		assertTrue(footprint.channel, "the footprint marks the 1-block stream's pixel, as the preview did");
		assertEquals(0.0F, fixture.shade(step, 0, stream, 31, stream + 31), "the shade leaves it out");
		int middle = pixelAcross(ROWS[1], step);
		float six = fixture.shade(step, 0, middle, 31, middle + 31);
		assertEquals(PreviewWaterShade.channelShade(PreviewWaterShade.strength(6, step)), six, 1e-6F, "the 6-block river is faded");
		assertTrue(six > 0.0F && six < 1.0F);
		int big = pixelAcross(ROWS[2], step);
		assertEquals(1.0F, fixture.shade(step, 0, big, 31, big + 31), "the 30-block river shows fully");
	}

	@Test
	void aBigRiverDrawsWiderThanItsPixelAndTheSmallOnesDoNot() {
		var fixture = new Fixture(true);
		float step = 16;
		// The 30-block river at z = 100 is drawn 16 * sqrt(3 * 30 / 16) = 37.9 blocks wide, wider than its own 30.
		assertEquals(1.0F, fixture.shade(step, 0, 109, 15, 124), "a pixel centred 17 blocks off the river is inside its drawn band");
		assertEquals(0.0F, fixture.shade(step, 0, 113, 15, 128), "one centred 21 blocks off is not");
		assertEquals(1.0F, fixture.shade(step, 0, 96, 15, 111), "the pixel it crosses");
		int middle = pixelAcross(ROWS[1], step);
		assertTrue(fixture.shade(step, 0, middle, 15, middle + 15) > 0.0F, "the 6-block river shows where it crosses");
		assertEquals(0.0F, fixture.shade(step, 0, middle + 16, 15, middle + 31), "and stays one pixel wide");
	}

	@Test
	void lakesShowByTheShareOfTheirNodesWithoutTheFootprintsReach() {
		var fixture = new Fixture(true);
		int lakeMinX = ORIGIN + LAKE_I0 * SPACING, lakeMinZ = ORIGIN + LAKE_J0 * SPACING, side = LAKE_SIDE * SPACING;
		assertEquals(1.0F, fixture.shade(16, lakeMinX + 8, lakeMinZ + 8, lakeMinX + 23, lakeMinZ + 23), "inside the lake");
		// A 16-block pixel just off the lake's east side: its nodes are dry, though lake nodes lie within 1.5 spacings.
		int eastX = lakeMinX + side + 4;
		WaterFootprint footprint = new WaterFootprint();
		fixture.reader.footprint(eastX, lakeMinZ + 8, eastX + 15, lakeMinZ + 23, footprint);
		assertTrue(footprint.lake, "the footprint reaches 1.5 spacings past the lake");
		assertEquals(0.0F, fixture.shade(16, eastX, lakeMinZ + 8, eastX + 15, lakeMinZ + 23), "the shade does not");
		// A 32-block pixel over the lake's east edge: one column of its four node columns is lake.
		float edge = fixture.shade(32, lakeMinX + side - 8, lakeMinZ + 8, lakeMinX + side + 23, lakeMinZ + 39);
		assertEquals(0.5F, edge, 1e-6F, "a quarter of the nodes is half the colour");
		var withoutTiles = new Fixture(false);
		assertEquals(1.0F, withoutTiles.shade(16, eastX, lakeMinZ + 8, eastX + 15, lakeMinZ + 23),
			"an island without raster tiles keeps the footprint's answer");
	}

	@Test
	void closeInEveryWaterBlockStillShows() {
		var fixture = new Fixture(true);
		int z = (int) ROWS[0];
		assertEquals(1.0F, fixture.shade(8, 0, z - 4, 7, z + 3), "the 1-block stream at lattice-spacing pixels");
		assertEquals(1.0F, fixture.shade(1, 0, z - 1, 0, z + 1), "and at one block a pixel");
		assertEquals(0.0F, fixture.shade(8, 0, z + 20, 7, z + 27), "dry ground stays dry");
	}

	// Step 14: a river must not fade out and back in where a gorge or a confined reach narrows its channel.
	@Test
	void aRiverKeepsItsStrengthThroughAGorge() {
		// A 30-block river at z = 20 from x -150 to 150 that narrows to 2 blocks between x -100 and 100.
		var wide = gorge(30.0F);
		assertArrayEquals(new float[] { 30.0F, 30.0F, 30.0F, 30.0F }, PreviewWaterShade.shownWidths(wide, null));
		float step = 32;
		int row = pixelAcross(20.0F, step);
		assertEquals(0.0F, PreviewWaterShade.channelShade(PreviewWaterShade.strength(2, step)), "the gorge alone would be left out at this zoom");
		var fixture = new Fixture(true, wide);
		assertEquals(1.0F, fixture.shade(step, 0, row, 31, row + 31), "the river shows through the gorge as it does above it");
		assertEquals(1.0F, fixture.shade(step, 0, 24, 31, 55), "and keeps the band it is drawn with, 20 blocks off its line");
		// A 15-block river shows faded at 64 blocks a pixel, one pixel wide: only the pixels its line crosses.
		float far = 64;
		int farRow = pixelAcross(20.0F, far);
		assertEquals(PreviewWaterShade.channelShade(PreviewWaterShade.strength(15, far)), new Fixture(true, gorge(15.0F)).shade(far, 0, farRow, 63, farRow + 63), 1e-6F,
			"the faded river keeps its shade through the gorge");
	}

	// One river at z = 20, as wide as given except a 2-block gorge between x -100 and 100.
	private static ChannelVectors gorge(float width) {
		return ChannelVectors.of(new int[] { 0, 4 }, new float[] { -150.0F, -100.0F, 100.0F, 150.0F }, new float[] { 20.0F, 20.0F, 20.0F, 20.0F },
			new float[] { 84.0F, 83.0F, 82.0F, 81.0F }, new float[] { 2.0F, 1.0F, 1.0F, 2.0F }, new float[] { width, 2.0F, 2.0F, width }, new int[] { 3 },
			new int[] { -1 }, new byte[] { ChannelVectors.END_OCEAN }, new float[] { LAKE_LEVEL }, new int[] { LAKE_J0 * NODES + LAKE_I0 }, ORIGIN, ORIGIN,
			INDEX_SIZE, INDEX_SIZE, everyCell(0, 1, 2), everySegment(0, 1, 2));
	}

	@Test
	void shownWidthsNeverFallDownstreamAlongAStreamOrAcrossAJoin() {
		// Stream 0 runs east along z = 0 and narrows to 3 blocks after x = 100; stream 1 joins it at x = 200 and stream 2 joins
		// stream 1 at its source, 30 blocks wide; stream 3 is an open side branch of stream 0, 60 wide, rejoining it at x = 100.
		float[] x = { 0, 100, 200, 300, 400, 200, 200, 150, 200, 50, 100 };
		float[] z = { 0, 0, 0, 0, 0, -100, 0, -200, -100, 50, 0 };
		float[] water = { 90, 89, 88, 87, 86, 95, 88, 96, 95, 89, 89 };
		float[] width = { 4, 10, 3, 3, 12, 2, 20, 1, 30, 60, 60 };
		float[] depth = new float[x.length];
		Arrays.fill(depth, 1.0F);
		var vectors = ChannelVectors.of(new int[] { 0, 5, 7, 9, 11 }, x, z, water, depth, width, new int[] { 3, 2, 1, 1 }, new int[] { -1, 0, 1, 0 },
			new byte[] { ChannelVectors.END_OCEAN, ChannelVectors.END_JOIN, ChannelVectors.END_JOIN, ChannelVectors.END_JOIN },
			new byte[] { ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_ACTIVE, ChannelVectors.KIND_OPEN_BRANCH },
			new int[] { -1, -1, -1, 0 }, new float[] { 0, 0, 0, 0.5F }, new float[0], new int[0], 0, 0, 1, 1, new int[] { 0, 0 }, new int[0]);
		float[] shown = PreviewWaterShade.shownWidths(vectors, PreviewWaterShade.dry(vectors));
		assertArrayEquals(new float[] { 4, 10, 30, 30, 30 }, Arrays.copyOfRange(shown, 0, 5),
			"below the join stream 0 shows the 30 blocks its tributaries brought; the side branch adds nothing at x = 100");
		assertArrayEquals(new float[] { 30, 30 }, Arrays.copyOfRange(shown, 5, 7), "stream 1 starts where 30-block stream 2 ends");
		assertArrayEquals(new float[] { 1, 30 }, Arrays.copyOfRange(shown, 7, 9));
		assertArrayEquals(new float[] { 60, 60 }, Arrays.copyOfRange(shown, 9, 11));
		assertArrayEquals(new float[] { 4, 10, 3, 3, 12, 2, 20, 1, 30, 60, 60 }, width, "the stored widths are not changed");
	}

	@Test
	void theWaterColourIsMixedInByTheShade() {
		int ground = 0xFF102030;
		int water = RenderMode.waterColor();
		assertEquals(ground, RealisticMarks.blendWater(ground, 0.0F));
		assertEquals(water, RealisticMarks.blendWater(ground, 1.0F));
		int half = RealisticMarks.blendWater(ground, 0.5F);
		for (int shift = 0; shift < 24; shift += 8) {
			int a = (ground >>> shift) & 0xFF, b = (water >>> shift) & 0xFF;
			assertEquals(Math.round(a + (b - a) * 0.5F), (half >>> shift) & 0xFF, "channel " + shift);
		}
		assertEquals(0xFF, half >>> 24, "opaque");
	}

	// The top of the pixel row of this step whose rows start at the lattice origin and that contains the line z.
	private static int pixelAcross(float z, float step) {
		return (int) (ORIGIN + Math.floor((z - ORIGIN) / step) * step);
	}

	private static final int INDEX_SIZE = NODES * SPACING / ChannelVectors.INDEX_CELL;

	// An index whose every cell lists every one of these segments.
	private static int[] everyCell(int... segments) {
		int cells = INDEX_SIZE * INDEX_SIZE;
		int[] starts = new int[cells + 1];
		for (int c = 0; c < cells; c++) starts[c + 1] = (c + 1) * segments.length;
		return starts;
	}

	private static int[] everySegment(int... segments) {
		int[] entries = new int[INDEX_SIZE * INDEX_SIZE * segments.length];
		for (int c = 0; c < INDEX_SIZE * INDEX_SIZE; c++) System.arraycopy(segments, 0, entries, c * segments.length, segments.length);
		return entries;
	}

	private static ChannelVectors rows() {
		float[] x = new float[6], z = new float[6], water = new float[6], depth = new float[6], width = new float[6];
		for (int s = 0; s < WIDTHS.length; s++) {
			x[2 * s] = -150.0F;
			x[2 * s + 1] = 150.0F;
			z[2 * s] = z[2 * s + 1] = ROWS[s];
			water[2 * s] = 81.0F;
			water[2 * s + 1] = 80.0F;
			depth[2 * s] = depth[2 * s + 1] = 2.0F;
			width[2 * s] = width[2 * s + 1] = WIDTHS[s];
		}
		return ChannelVectors.of(new int[] { 0, 2, 4, 6 }, x, z, water, depth, width, new int[] { 1, 2, 3 },
			new int[] { -1, -1, -1 }, new byte[] { ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN, ChannelVectors.END_OCEAN },
			new float[] { LAKE_LEVEL }, new int[] { LAKE_J0 * NODES + LAKE_I0 }, ORIGIN, ORIGIN, INDEX_SIZE, INDEX_SIZE, everyCell(0, 2, 4),
			everySegment(0, 2, 4));
	}

	private static final class Fixture {
		final FluvialReader reader;
		final PreviewWaterShade shade;

		Fixture(boolean withTiles) {
			this(withTiles, rows());
		}

		Fixture(boolean withTiles, ChannelVectors vectors) {
			var header = new StoredForm.Header(ORIGIN, ORIGIN, SPACING, NODES, NODES, 63.0, new ReadParameters());
			int entries = StoredForm.EDGE * StoredForm.EDGE;
			byte[] flags = new byte[entries];
			for (int z = StoredForm.APRON_LO; z < StoredForm.APRON_LO + NODES; z++) {
				int row = z * StoredForm.EDGE + StoredForm.APRON_LO;
				Arrays.fill(flags, row, row + NODES, (byte) StoredForm.OWNED);
			}
			short[] zFinal = new short[entries];
			Arrays.fill(zFinal, (short) (BASE / StoredForm.Z_QUANTUM));
			short[] lake = new short[entries];
			for (int j = LAKE_J0; j < LAKE_J0 + LAKE_SIDE; j++) {
				for (int i = LAKE_I0; i < LAKE_I0 + LAKE_SIDE; i++) {
					int e = (j + StoredForm.APRON_LO) * StoredForm.EDGE + i + StoredForm.APRON_LO;
					flags[e] |= StoredForm.LAKE;
					zFinal[e] = (short) ((LAKE_LEVEL - 1.0) / StoredForm.Z_QUANTUM);
					lake[e] = 1;
				}
			}
			var tile = new StoredForm.Tile(0, 0, new short[entries], zFinal, flags, lake);
			TileSource tiles = (tx, tz) -> tx == 0 && tz == 0 ? tile : null;
			this.reader = new FluvialReader(header, tiles, vectors);
			int max = ORIGIN + (NODES - 1) * SPACING;
			var island = new RealisticFluvialOverlay.Island(this.reader, ORIGIN, ORIGIN, max, max);
			this.shade = new PreviewWaterShade(List.of(island), Arrays.asList(withTiles ? tiles : null), () -> {}, cost -> {});
		}

		float shade(float step, int minX, int minZ, int maxX, int maxZ) {
			return this.shade.shade(step, minX, minZ, maxX, maxZ);
		}
	}
}
