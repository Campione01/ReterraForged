package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeGround;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** Stage G: coordinates and the spawn pick stay on the pixel shown after a pan or a resize, and the 3D pick sees heights. */
class PreviewPickingTest {
	private static final int TILE = 256;
	private static final int ZOOM = 50;
	private static final int SPAN = TILE * ZOOM;
	private static final int FRAME_X = 1_000;
	private static final int FRAME_Z = 2_000;
	/** One pixel to a unit. */
	private static final WindowPixels PIXELS = new WindowPixels(1, 1.0D, 1.0D);

	@Test
	void aMapPickAfterAPanReadsTheFrameOnDisplay() {
		int size = 300;
		int dragX = 60, dragZ = -35;
		// Preview.pan moved the view; the frame for it has not arrived yet.
		int viewX = FRAME_X - NoiseUtil.round((float) (dragX * (double) SPAN / size));
		int viewZ = FRAME_Z - NoiseUtil.round((float) (dragZ * (double) SPAN / size));
		PreviewPan.Offset shift = PreviewPan.mapOffset(FRAME_X, FRAME_Z, viewX, viewZ, SPAN, size, size);
		// The preview sits at (40, 30); the mouse is over its middle.
		PreviewPicking.Pick pick = PreviewPicking.mapUnderMouse(PIXELS, 40+ 150, 30 + 150, 40, 30, size, shift, TILE, ZOOM, FRAME_X, FRAME_Z);
		assertNotNull(pick);
		// The view's own mapping puts its centre under the middle of the widget.
		float tolerance = ZOOM + (float) SPAN / size;
		assertEquals(viewX, pick.worldX(), tolerance, "x under the mouse is the block shown there");
		assertEquals(viewZ, pick.worldZ(), tolerance, "z under the mouse is the block shown there");
	}

	@Test
	void aMapPickAfterAResizeKeepsItsCell() {
		PreviewPicking.Pick before = PreviewPicking.map(120, 40, 300, TILE, ZOOM, FRAME_X, FRAME_Z);
		PreviewPicking.Pick after = PreviewPicking.map(180, 60, 450, TILE, ZOOM, FRAME_X, FRAME_Z);
		assertEquals(before, after, "the same point of the picture is the same cell at any widget size");
		assertEquals(FRAME_X + (102 - TILE / 2) * ZOOM, before.worldX(), "the cell's corner, counted from the frame's centre");
	}

	/** A map of 197 units with a forest one sample wide in column 62, at every scale of the GUI, in a window that the scale divides and in one it does not. */
	@Test
	void everyPixelThatTheGoldLinePaintsPicksItsBiomeAndNoOtherDoes() {
		int size = 197, left = 40, top = 30, strip = 62;
		var mask = forest(strip);
		for (int scale = 1; scale <= 4; scale++) {
			int side = size * scale;
			int[] painted = mask.paint(new int[side * side], side, side, scale, Biomes.FOREST, 0L, () -> true);
			for (int width : new int[] { 320 * scale, 320 * scale - scale / 2 }) {
				double units = Math.ceilDiv(width, scale);
				var window = new WindowPixels(scale, width / units, width / units);
				for (var shift : new PreviewPan.Offset[] { PreviewPan.Offset.NONE, new PreviewPan.Offset(-7.0F, 12.0F) }) {
					int hits = 0;
					for (int pixel = 0; pixel < side; pixel++) {
						double x = (left * scale + pixel) * units / width, y = (top * scale + pixel) * units / width;
						var pick = PreviewPicking.mapUnderMouse(window, x, y, left, top, size, shift, TILE, ZOOM, FRAME_X, FRAME_Z);
						int column = pixel - shift.pixelX() * scale, row = pixel - shift.pixelY() * scale;
						if (column < 0 || row < 0 || column >= side || row >= side) {
							assertNull(pick);
							continue;
						}
						boolean forest = mask.biome(pick.cellX(), pick.cellZ()) == Biomes.FOREST;
						assertEquals(forest, pick.cellX() == strip);
						if (forest) hits++;
						// From three pixels on the strip casts a shadow beside it.
						if (forest || scale < 4) assertEquals(forest, painted[row * side + column] != 0, "scale " + scale + ", pixel " + column);
					}
					assertEquals(new int[] { 0, 2, 2, 3 }[scale - 1], hits,"pixels of the strip at scale " + scale);
				}
			}
		}
		var single = PreviewPicking.mapUnderMouse(PIXELS, left + 50, top + 31, left, top, size, PreviewPan.Offset.NONE, TILE, ZOOM, FRAME_X, FRAME_Z);
		assertEquals(65, single.cellX());
		assertEquals(40, single.cellZ());
	}

	/** Half a map of 270 units at a scale of 3 in a window of 1870 pixels, which has 624 units to it and not 623 and a third. */
	@Test
	void whatIsTakenAtOnePixelIsUnderTheMouseWhereItIsLetGo() {
		int size = 270, left = 300, top = 40, scale = 3, width = 1870, height = 1200, units = 624, down = 400;
		var window = new WindowPixels(scale, (double) width / units, (double) height / down);
		int fromPixel = left * scale + 202, toPixel = left * scale + 607, row = top * scale + 400;
		double from = (double) fromPixel * units / width, to = (double) toPixel * units / width, y = (double) row * down / height;
		var taken = PreviewPicking.mapUnderMouse(window, from, y, left, top, size, PreviewPan.Offset.NONE, TILE, ZOOM, FRAME_X, FRAME_Z);

		var view = new PreviewView();
		view.look(FRAME_X, FRAME_Z);
		var grip = new PreviewPan.Grip();
		grip.take(window.unitX(from), window.unitY(y), view);
		grip.drag(window.unitX(to), window.unitY(y), view, (dx, dy, fromX, fromZ) -> new PreviewPan.Centre(fromX - NoiseUtil.round((float) (dx * SPAN / size)),
			fromZ - NoiseUtil.round((float) (dy * SPAN / size))), () -> null);
		assertEquals(FRAME_X - 6_400, view.centerX());
		assertEquals(FRAME_Z, view.centerZ());
		var held = PreviewPicking.mapUnderMouse(window, to, y, left, top, size, PreviewPan.Offset.NONE, TILE, ZOOM, view.centerX(), view.centerZ());
		assertEquals(taken.worldX(), held.worldX());
		assertEquals(taken.worldZ(), held.worldZ());

		// The wheel zooms about the point that the pixel shows, to the pixel's own corner.
		double x = window.unitX(to) - left - size / 2.0D;
		assertEquals((607 - size * scale / 2.0D) / scale, x, 1.0E-9D);
		var under = PreviewPan.under(PreviewPan.Lens.map(SPAN, size, size), view.centerX(), view.centerZ(), PreviewPan.Offset.NONE, x, 0.0D, 0.0D);
		assertEquals(held.worldX(), under.x(), ZOOM);
	}

	@Test
	void aFrameTakesTheMouseBetweenTheUnitsUnlessItIsShownElsewhere() {
		assertEquals(47.5D, WindowPixels.exact(47, 47.5D));
		assertEquals(-1.0D, WindowPixels.exact(-1, 47.5D));
	}

	private static AtlasHighlight forest(int column) {
		var levels = new Levels(256, 63);
		var ground = new Cell();
		ground.terrain = TerrainType.HILLS;
		ground.height = 0.5F;
		var look = new BiomeMap.Look() {
			@Override
			public BiomeMap.Shade shade(ResourceKey<Biome> biome) {
				return null;
			}

			@Override
			public int atlasColor(ResourceKey<Biome> biome) {
				return 0xFF406040;
			}

			@Override
			public int ground(Cell cell, Levels levels) {
				return 0;
			}

			@Override
			public float brightness(BiomeMap.Shade shade, float height) {
				return 1.0F;
			}
		};
		var map = BiomeMap.atlas((x, z) -> ground, TILE, levels, (cell, x, z) -> x == column ? Biomes.FOREST : Biomes.PLAINS, look, () -> true, ZOOM);
		var mask = new AtlasHighlight(map, TILE);
		for (int z = 0; z < TILE; z++) {
			for (int x = 0; x < TILE; x++) mask.save(x, z, map.color(x, z));
		}
		return mask;
	}

	@Test
	void theFactsOfTheRiversAreReadAtTheSameBlocksAsTheLand() {
		var map = samples(0, 0, 8.0F);
		assertEquals(0, map.blockX(PreviewTerrain.SIZE / 2));
		var solid = samples(0, 0, 3.84F);
		assertEquals(15, solid.blockZ(PreviewTerrain.SIZE / 2 + 4), "four samples of 3.84 blocks from the centre");
		assertEquals(-16, solid.blockZ(PreviewTerrain.SIZE / 2 - 4), "fractional negative coordinates round down");
		var west = samples(-17, 0, 3.84F);
		assertEquals(-17, west.blockX(PreviewTerrain.SIZE / 2));
		assertEquals(-2, west.blockX(PreviewTerrain.SIZE / 2 + 4));
		assertEquals(100_137, samples(100_000, 0, PreviewScale.isometricSampleScale(95, 185)).blockX(139), "a column whose place in the tile lies on the border of a block");
	}

	/** The tile says itself which column of the world a cell is: all its cells, in a wide 3D view far from the origin and in a flat one. */
	@Test
	void everySampleOfAPictureIsTheColumnItsTileHasRead() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset().forNewWorld();
		var context = PreviewTerrain.makeContext(preset, TestContexts.noise(preset), 42, 2, Runnable::run, null);
		try {
			for (var frame : new PreviewFrame[] { frame(100_000, -21, PreviewScale.isometricSampleScale(95, 185)), frame(-7_301, 45_678, 10.0F) }) {
				var tile = context.generator.generateZoomed(frame.centerX(), frame.centerZ(), frame.sampleScale(), false).join();
				var read = assertInstanceOf(BiomeGround.Frame.class, tile);
				var samples = frame.samples();
				for (int i = 0; i < PreviewTerrain.SIZE; i++) {
					assertEquals(read.worldX(i), samples.blockX(i), "column " + i + " of " + frame);
					assertEquals(read.worldZ(i), samples.blockZ(i), "row " + i + " of " + frame);
				}
			}
		} finally {
			context.close();
		}
	}

	@Test
	void aBlockTakenFromAColumnOfThe3DViewStandsInThatColumn() {
		for (int width : new int[] { 185, 186, 197, 203, 300 }) {
			for (int zoom = 1; zoom <= 100; zoom++) {
				float step = PreviewScale.isometricSampleScale(zoom, width);
				for (int center : new int[] { -100_000, -5_000, -17, 0, 5, 6_400, 100_000 }) {
					var samples = samples(center, -center, step);
					for (int i = 0; i < PreviewTerrain.SIZE; i++) {
						int column = i;
						assertEquals(i, samples.columnOf(samples.blockX(i)), () -> "column " + column + " of " + samples);
						assertEquals(i, samples.rowOf(samples.blockZ(i)), () -> "row " + column + " of " + samples);
					}
				}
			}
		}
	}

	@Test
	void theCoarseLatticeReadsTheBlocksOfItsPicture() {
		var samples = samples(100_000, -21, PreviewScale.isometricSampleScale(95, 185));
		for (int offset : new int[] { 1, 2, 4 }) {
			var from = samples.from(offset);
			assertEquals(PreviewTerrain.SIZE - offset, from.columns());
			for (int i = 0; i < from.columns(); i++) {
				assertEquals(samples.blockX(i + offset), from.blockX(i));
				assertEquals(samples.blockZ(i + offset), from.blockZ(i));
			}
		}
	}

	/** Every pixel of a map is clicked, the cross drawn for the block, and the middle of the cross clicked again. */
	@Test
	void theCrossOnTheMapStandsOnTheSampleThatWasPicked() {
		int left = 40, top = 30;
		for (int size : new int[] { 185, 197, 256, 300 }) {
			for (int scale = 1; scale <= 4; scale++) {
				var window = new WindowPixels(scale, scale, scale);
				for (var shift : new PreviewPan.Offset[] { PreviewPan.Offset.NONE, new PreviewPan.Offset(-7.0F, 12.0F) }) {
					for (int step : new int[] { 1, 10, 150 }) {
						var samples = samples(-17, 5_000, step);
						int picked = 0;
						for (int pixel = 0; pixel < size * scale; pixel++) {
							var pick = PreviewPicking.mapUnderMouse(window, left + (pixel + 0.5D) / scale, top + (pixel + 0.5D) / scale, left, top, size, shift, TILE, step, -17, 5_000);
							if (pick == null) continue;
							picked++;
							int[] at = PreviewPicking.mapPixelOf(samples, pick.worldX(), pick.worldZ(), size, scale, shift);
							assertNotNull(at);
							double x = left + (SpawnCross.start(at[0], scale) + scale / 2.0D) / scale, y = top + (SpawnCross.start(at[1], scale) + scale / 2.0D) / scale;
							assertEquals(pick, PreviewPicking.mapUnderMouse(window, x, y, left, top, size, shift, TILE, step, -17, 5_000), "pixel " + pixel + " of " + size + " at scale " + scale);
						}
						assertTrue(picked > size * scale - 20 * scale);
					}
				}
			}
		}
		// Split at 596 x 400, zoom 1: sample 141 is the one of pixel 102.
		var samples = samples(0, 0, 150);
		assertEquals(1_950, PreviewPicking.map(102, 102, 185, TILE, 150, 0, 0).worldX());
		assertEquals(102, PreviewPicking.mapPixelOf(samples, 1_950, 1_950, 185, 1, PreviewPan.Offset.NONE)[0]);
		assertNull(PreviewPicking.mapPixelOf(samples, 150 * 128, 0, 185, 1, PreviewPan.Offset.NONE), "beside the map");
	}

	/** The same on land with hills and lakes, painted as the game does, from all four sides, in a picture of its own size and in a fitted one. */
	@Test
	void theCrossOnThe3DViewStandsOnTheColumnThatWasPicked() {
		int size = PreviewTerrain.SIZE, count = size * size;
		int[] solid = new int[count], fluid = new int[count];
		Arrays.fill(fluid, Integer.MIN_VALUE);
		for (int at = 0; at < count; at++) {
			int x = at % size, z = at / size;
			solid[at] = x < size / 2 ? 80 : (int) (90 + 60 * Math.sin(x * 0.11D) * Math.cos(z * 0.07D));
			if (solid[at] < 63) fluid[at] = 63;
		}
		var grid = new ReadyPreviewFacts.Grid(RenderMode.HYPSOMETRIC, size, new PreviewProjection.Identity("island", 1, "snapshot"), new int[count], solid, fluid, new float[count], new int[count]);
		var heights = new PreviewHeights(new Levels(256, 63), -64, 256, 320);
		// Picking does not read the colours, which the game's own image filters for a frame that is fitted.
		var frame = new PreviewFrame(null, 0, 0, 4.0F, 1024, 16.0F, heights, false, true);
		for (boolean fitted : new boolean[] { false, true }) {
			for (var turn : PreviewTurn.values()) {
				for (int side : new int[] { 185, 300, 620 }) {
					var source = new Preview3DRaster.Source(1, frame, grid, null, RenderMode.HYPSOMETRIC, false, turn, side, side);
					var projection = fitted ? FitIslandView.Projection.fitted(size, 24) : Preview3DRaster.unfitted(side, side, size);
					var picking = Preview3DRaster.paint(source, projection, () -> true).picking();
					int picked = 0;
					for (int y = 0; y < side; y++) {
						for (int x = 0; x < side; x++) {
							int cell = cellAt(picking, x, y, side, projection);
							if (cell < 0) continue;
							picked++;
							int cellX = cell % size, cellZ = cell / size;
							int lift = NoiseUtil.round(source.surface(cellX, cellZ) * (projection.halfWidth() * 2 * frame.heightScaleFactor()));
							int[] at = picking.pixelOf(turn.column(projection, cellX, cellZ, size, lift), cell, side, side);
							assertEquals(cell, cellAt(picking, at[0], at[1], side, projection), turn + ", " + x + ", " + y + " of " + side + (fitted ? ", fitted" : ""));
						}
					}
					assertTrue(picked > side * side / 4);
				}
			}
		}
	}

	private static int cellAt(PreviewPicking picking, int x, int y, int side, FitIslandView.Projection projection) {
		int[] raster = PreviewPicking.rasterUnderMouse(PIXELS, 40 + x + 0.5D, 30 + y + 0.5D, 40, 30, PreviewPan.Offset.NONE, side, side, projection);
		return picking.cellAt(raster[0], raster[1]);
	}

	private static PreviewFrame frame(int centerX, int centerZ, float step) {
		return new PreviewFrame(null, centerX, centerZ, step, Math.round(PreviewTerrain.SIZE * step), 0.0F, null, false, true);
	}

	private static ReadyPreviewBase.Viewport samples(int centerX, int centerZ, float step) {
		return frame(centerX, centerZ, step).samples();
	}

	@Test
	void groundADragUncoveredHasNoPick() {
		PreviewPan.Offset shift = new PreviewPan.Offset(60.0F, 0.0F);
		assertNull(PreviewPicking.mapUnderMouse(PIXELS, 40+ 30, 30 + 100, 40, 30, 300, shift, TILE, ZOOM, FRAME_X, FRAME_Z), "left of the shifted frame");
		assertNull(PreviewPicking.mapUnderMouse(PIXELS, 40+ 100, 30 + 300, 40, 30, 300, shift, TILE, ZOOM, FRAME_X, FRAME_Z), "below the preview");
	}

	@Test
	void theIsometricPickLandsOnTheRaisedCellShown() {
		var projection = new FitIslandView.Projection(64, 64, 2, 1);
		int tile = 8;
		PreviewPicking picking = paint(projection, tile, 4, 4, 12);
		int raised = 4 * tile + 4;
		// Its top face is drawn twelve pixels above the ground, where the ground plane holds no cell of the tile.
		assertEquals(raised, picking.cellAt(33, 20), "the top face of the raised cell");
		assertEquals(raised, picking.cellAt(32, 28), "its slope, drawn down to the ground");
		assertEquals(5 * tile + 4, picking.cellAt(33, 33), "a cell in front covers its foot");
		// The ground-plane inverse the picking replaces finds nothing at the top face.
		float isoX = projection.isometricX(33 - 32, 64);
		float isoZ = projection.isometricZ(20 - 32, 64);
		int groundX = NoiseUtil.round((isoX + isoZ) / 2.0F) + tile / 2;
		assertTrue(groundX < 0 || groundX >= tile, "the old inverse missed the tile: " + groundX);
	}

	@Test
	void theIsometricPickFollowsTheShiftedFrame() {
		var projection = new FitIslandView.Projection(64, 64, 2, 1);
		PreviewPicking picking = paint(projection, 8, 4, 4, 12);
		int before = picking.cellAt(33, 20);
		// A drag of (10, 6) widget pixels shifts the frame by as much until the new one arrives.
		PreviewPan.Offset shift = new PreviewPan.Offset(10.0F, 6.0F);
		int[] raster = PreviewPicking.rasterUnderMouse(PIXELS,5 + 33 + 10, 7 + 20 + 6, 5, 7, shift, 64, 64, projection);
		assertEquals(before, picking.cellAt(raster[0], raster[1]), "the mouse that followed the picture still points at the same cell");
	}

	@Test
	void theWheelKeepsThePointOfAColumnUnderTheMouseInThreeDimensions() {
		int size = 300, tile = 8, cellX = 5, cellZ = 3;
		var projection = new FitIslandView.Projection(size, size, 4, 2);
		var view = new PreviewView();
		view.followSpawn(FRAME_X, FRAME_Z);
		var slider = new PreviewZoomSlider(view, new ViewportRequests(), () -> 0L);
		double zoom = slider.getLerpedValue();
		float scale = PreviewScale.isometricSampleScale(zoom, size);
		float heightFactor = PreviewScale.heightScaleFactor(zoom);
		double height = 0.4D;
		int lift = NoiseUtil.round((float) (height * 8 * heightFactor));
		PreviewPicking picking = paint(projection, tile, cellX, cellZ, lift);
		var column = PreviewPicking.column(projection, cellX - tile / 2, cellZ - tile / 2, lift);
		assertEquals(height, PreviewPicking.heightOnColumn(column, height, column.top() + 1), "its top face");
		assertEquals(0.0D, PreviewPicking.heightOnColumn(column, height, column.ground() + column.blockHeight()), "the foot of its side");
		// Half way down the side of the raised column.
		int rasterX = column.left() + 2, rasterY = column.ground() - lift / 2;
		assertEquals(cellZ * tile + cellX, picking.cellAt(rasterX, rasterY));
		double onColumn = PreviewPicking.heightOnColumn(column, height, rasterY);
		assertTrue(onColumn > 0 && onColumn < height);
		var picture = PreviewPan.Lens.isometric(projection, scale, heightFactor, size, size);
		double x = rasterX - size / 2.0D, y = rasterY - size / 2.0D;
		var under = PreviewPan.under(picture, FRAME_X, FRAME_Z, PreviewPan.Offset.NONE, x, y, onColumn);
		assertEquals(FRAME_X + (cellX - tile / 2 + 0.5D) * scale, under.x(), scale, "the point is on the column picked");
		assertEquals(FRAME_Z + (cellZ - tile / 2 + 0.5D) * scale, under.z(), scale);

		Supplier<PreviewPan.Lens> ahead = () -> PreviewPan.Lens.isometric(projection,
			PreviewScale.isometricSampleScale(slider.getLerpedValue(), size), PreviewScale.heightScaleFactor(slider.getLerpedValue()), size, size);
		assertTrue(slider.scroll(1.0D, under, x, y, ahead));
		PreviewPan.Lens lens = ahead.get();
		assertEquals(x, lens.screenX(under.x() - view.exactX(), under.z() - view.exactZ()), 0.01D, "still under the mouse");
		assertEquals(y, lens.screenY(under.x() - view.exactX(), under.z() - view.exactZ(), under.height()), 0.01D);
		PreviewPan.Offset shift = PreviewPan.anchoredOffset(lens, view.exactX(), view.exactZ(), picture, FRAME_X, FRAME_Z, view.anchor());
		assertEquals(0.0F, shift.x(), 0.01F, "the picture on display has not jumped");
		assertEquals(0.0F, shift.y(), 0.01F);

		var grip = new PreviewPan.Grip();
		grip.take(0, 0, view);
		grip.drag(25, -15, view, (dx, dy, fromX, fromZ) -> new PreviewPan.Centre(fromX, fromZ), ahead);
		assertEquals(x + 25, lens.screenX(under.x() - view.exactX(), under.z() - view.exactZ()), 0.01D, "a drag then takes the point along");
		assertEquals(y - 15, lens.screenY(under.x() - view.exactX(), under.z() - view.exactZ(), under.height()), 0.01D);
	}

	@Test
	void columnsPastTheRastersEdgesAreClipped() {
		// The unfitted view draws the tile's diamond larger than the widget, so columns reach past every edge.
		var projection = new FitIslandView.Projection(20, 20, 4, 2);
		PreviewPicking picking = new PreviewPicking(projection.width(), projection.height());
		assertDoesNotThrow(() -> {
			for (int z = -12; z <= 12; z++) {
				for (int x = -12; x <= 12; x++) {
					picking.paint(PreviewPicking.column(projection, x, z, 3), (z + 12) * 25 + x + 12);
				}
			}
		}, "a column past the raster's edge is clipped");
		assertDoesNotThrow(() -> picking.paint(new PreviewPicking.Column(25, 18, 19, 4, 2), 7), "a column wholly right of the last row is clipped");
		assertEquals(-1, picking.cellAt(20, 19), "nothing outside the raster");
		assertTrue(picking.cellAt(19, 19) >= 0, "the raster's corner still records the column drawn there");
	}

	@Test
	void aFittedRasterMapsIntoTheWidget() {
		var fitted = new FitIslandView.Projection(514, 600, 1, 1);
		int[] raster = PreviewPicking.rasterPoint(150, 75, 300, 300, fitted);
		assertEquals(257, raster[0]);
		assertEquals(150, raster[1]);
	}

	@Test
	void everyTurnPicksTheVisibleWaterSideAndForegroundInTheOriginalGrid() {
		var projection = new FitIslandView.Projection(64, 64, 2, 1);
		int size = 8, high = 2 * size + 5;
		int[] across = { 5, 5, 2, 2 }, depth = { 2, 5, 5, 2 };
		for (int step = 0; step < 4; step++) {
			var turn = PreviewTurn.SOUTH.turn(step);
			assertEquals(PreviewTurn.SOUTH, turn.turn(-step));
			assertEquals(turn, turn.turn(4));
			assertEquals(high, turn.cell(across[step], depth[step], size));
			var picking = new PreviewPicking(64, 64);
			int[] pixels = new int[64 * 64];
			for (int row = 0; row < size; row++) {
				for (int col = 0; col < size; col++) {
					int cell = turn.cell(col, row, size);
					int lift = cell == high ? 12 : 0;
					var column = PreviewPicking.column(projection, col - size / 2, row - size / 2, lift);
					assertEquals(column, turn.column(projection, cell % size, cell / size, size, lift));
					picking.paint(column, cell, pixels, cell + 1, cell + 1, cell + 1);
					if (cell == high) picking.water(column, column.top() - 3, cell, pixels, cell + 1);
				}
			}
			var column = turn.column(projection, high % size, high / size, size, 12);
			int x = column.left() + 1;
			assertEquals(high, picking.cellAt(x, column.top() - 3), "water over the ground");
			assertEquals(high, picking.cellAt(x, column.top() + 6), "near face");
			assertEquals(turn.cell(across[step], depth[step] + 1, size), picking.cellAt(x, column.ground() + 1), "the foreground hides its foot");
			for (int i = 0; i < pixels.length; i++) assertEquals(pixels[i] - 1, picking.cellAt(i % 64, i / 64));
		}
	}

	@Test
	void everyTurnSharesTheLensOfTheSpawnDragAndWheelEvenAfterAResize() {
		var projection = FitIslandView.Projection.fitted(TILE, 36);
		int x = TILE / 2 + 9, z = TILE / 2 - 6;
		for (var turn : PreviewTurn.values()) {
			var column = turn.column(projection, x, z, TILE, 10);
			for (int side : new int[] { 177, 366 }) {
				var lens = PreviewPan.Lens.isometric(projection, 32, 10, side, side, turn);
				double east = (x - TILE / 2) * 32, south = (z - TILE / 2) * 32;
				double markerX = (column.left() + column.halfWidth()) * (double) side / projection.width() - side / 2.0D;
				double markerY = (column.top() + column.halfHeight()) * (double) side / projection.height() - side / 2.0D;
				assertEquals(markerX, lens.screenX(east, south), 1.0E-8D);
				assertEquals(markerY, lens.screenY(east, south, 0.5D), 1.0E-8D);
				var under = PreviewPan.under(lens, FRAME_X, FRAME_Z, PreviewPan.Offset.NONE, markerX, markerY, 0.5D);
				assertEquals(FRAME_X + east, under.x(), 1.0E-8D);
				assertEquals(FRAME_Z + south, under.z(), 1.0E-8D);
				var view = new PreviewView();
				var next = PreviewPan.Lens.isometric(Preview3DRaster.unfitted(side, side, TILE), 16, 12, side, side, turn);
				view.zoomedAbout(under, markerX, markerY, next);
				var shift = PreviewPan.anchoredOffset(next, view.exactX(), view.exactZ(), lens, FRAME_X, FRAME_Z, under);
				assertEquals(0.0F, shift.x(), 1.0E-5F);
				assertEquals(0.0F, shift.y(), 1.0E-5F);
				var dragged = lens.drag(13, -22, FRAME_X, FRAME_Z);
				var offset = lens.offset(FRAME_X, FRAME_Z, dragged.x(), dragged.z());
				assertEquals(13, offset.pixelX());
				assertEquals(-22, offset.pixelY());
			}
		}
	}

	@Test
	void aFittedPickUsesThePixelCentreAndTheSameWholePixelDragAsTheTexture() {
		var projection = new FitIslandView.Projection(514, 600, 1, 1);
		var shift = new PreviewPan.Offset(1.7F, -2.7F);
		int[] raster = PreviewPicking.rasterUnderMouse(PIXELS,12.1D, 7.1D, 10, 10, shift, 176, 176, projection);
		assertEquals(1, raster[0]);
		assertEquals(1, raster[1]);
		assertTrue(PreviewPicking.rasterUnderMouse(PIXELS,11.9D, 7.1D, 10, 10, shift, 176, 176, projection)[0] < 0);
	}

	@Test
	void theRasterUsesTheReadyWaterSurfaceAndStopsBetweenRows() {
		int size = PreviewTerrain.SIZE, count = size * size;
		int[] solid = new int[count], fluid = new int[count];
		Arrays.fill(solid, Integer.MIN_VALUE);
		Arrays.fill(fluid, Integer.MIN_VALUE);
		int x = size / 2 + 4, z = size / 2 - 2, cell = z * size + x;
		solid[cell] = 64;
		fluid[cell] = 96;
		var grid = new ReadyPreviewFacts.Grid(RenderMode.HYPSOMETRIC, size, new PreviewProjection.Identity("island", 1, "snapshot"),
			new int[count], solid, fluid, new float[count], new int[count]);
		var heights = new PreviewHeights(new Levels(256, 63), -64, 256, 320);
		var frame = new PreviewFrame(null, 0, 0, 4.0F, 1024, 16.0F, heights, false, true);
		var sample = new Cell();
		sample.height = 138.5F * heights.levels().unit;
		assertEquals(138, frame.heightAt(null, sample, x, z));
		assertEquals(96, frame.heightAt(grid, sample, x, z));
		assertEquals(0xFF0A0C10, PreviewCanvas.GROUND);
		for (var turn : PreviewTurn.values()) {
			var source = new Preview3DRaster.Source(1, frame, grid, null, RenderMode.HYPSOMETRIC, false, turn, 64, 64);
			var result = Preview3DRaster.paint(source, null, () -> true);
			var column = turn.column(result.projection(), x, z, size, 12);
			assertEquals(0.375F, source.surface(x, z));
			assertEquals(-1, result.picking().cellAt(column.left(), column.top() - 1));
			assertEquals(cell, result.picking().cellAt(column.left(), column.top()));
			assertEquals(0xFF100C0A, result.pixels()[0], "empty ground in ABGR");
			assertNotEquals(result.pixels()[0], result.pixels()[column.top() * 64 + column.left()]);
			assertEquals(cell, result.picking().cellAt(column.left(), column.ground()));
			int[] rows = { 0 };
			assertThrows(CancellationException.class, () -> Preview3DRaster.paint(source, null, () -> ++rows[0] < 3));
			assertEquals(3, rows[0]);
		}
	}

	@Test
	void linkedGoldFollowsOnlyVisibleIdsAcrossDisconnectedPatchesWithoutRepaintingTheLand() {
		int width = 7, height = 5, base = 0xFF123456;
		@SuppressWarnings("unchecked")
		ResourceKey<Biome>[] ids = new ResourceKey[width * height];
		for (int y = 1; y <= 3; y++) Arrays.fill(ids, y * width + 1, y * width + 4, Biomes.PLAINS);
		ids[2 * width + 4] = Biomes.FOREST;
		ids[2 * width + 5] = Biomes.PLAINS;
		int[] pixels = new int[ids.length];
		Arrays.fill(pixels, base);
		var frame = new PreviewFrame(null, 0, 0, 8.0F, 2048, 1.0F, null, false, true);
		var source = new Preview3DRaster.Source(1, frame, null, null, RenderMode.ATLAS, true, PreviewTurn.NORTH, width, height);
		var raster = new Preview3DRaster(source, new FitIslandView.Projection(width, height, 1, 1), new PreviewPicking(width, height), pixels, ids);
		var highlight = new AtlasHighlight(raster);
		int row = 4 * width * 2;
		int[] result = highlight.paint(new int[width * height * 4], width * 2, height * 2, 2, Biomes.PLAINS, 0L, () -> true);
		assertEquals(0, result[0], "empty background");
		assertNotEquals(0, result[row + 8], "one outside shadow on the other biome");
		assertEquals(0, result[row + 9], "the thin patch casts no shadow");
		assertTrue((result[row + 2] & 255) > 220, "gold on the broad patch");
		assertTrue((result[row + 10] & 255) > (base & 255) && (result[row + 10] & 255) < 160, "sheen only on the thin patch");
		int interior = result[row + 4];
		highlight.paint(result, width * 2, height * 2, 2, Biomes.PLAINS, 600L, () -> true);
		assertNotEquals(interior, result[row + 4]);
		for (int pixel : raster.pixels()) assertEquals(base, pixel, "a highlight never becomes the base of the next one");
	}

	// The isometric painter's order: rows from the back, each from the left; one cell raised, the rest on the ground.
	private static PreviewPicking paint(FitIslandView.Projection projection, int tile, int raisedX, int raisedZ, int lift) {
		PreviewPicking picking = new PreviewPicking(projection.width(), projection.height());
		for (int z = 0; z < tile; z++) {
			for (int x = 0; x < tile; x++) {
				int cellLift = x == raisedX && z == raisedZ ? lift : 0;
				picking.paint(PreviewPicking.column(projection, x - tile / 2, z - tile / 2, cellLift), z * tile + x);
			}
		}
		return picking;
	}
}
