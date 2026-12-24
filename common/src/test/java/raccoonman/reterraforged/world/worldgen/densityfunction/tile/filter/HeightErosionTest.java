package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import static java.lang.Float.floatToIntBits;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

/** The planes must hold the heights that the object filters leave in the cells, bit for bit. */
class HeightErosionTest {
	/** The droplets of the owner's preset, and a set that also deposits on the way down. */
	private static final FilterSettings.Erosion STEADY = new FilterSettings.Erosion(60, 32, 0.2F, 0.1F, 1.0F, 0.0F);
	private static final FilterSettings.Erosion RESTLESS = new FilterSettings.Erosion(60, 23, 0.73F, 1.07F, 0.34F, 0.19F);

	@BeforeAll
	static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	/**
	 * Blocks above the ground level: the sea, the shore with the whole ramp of the height modifier, and the hills above it.
	 * In the last case the troughs lie below height 0. A drop leaves them with less than no sediment and then lowers cells
	 * where it deposits.
	 */
	@ParameterizedTest
	@CsvSource({"-40, 1, 63, 0", "-12, 1, 63, 0", "0, 1, 63, 0", "6, 0, 63, 0", "14, 1, 63, 0", "40, 1, 63, 0", "40, 0, 63, 0",
		"400, 1, 63, 0", "40, 1, 1, 90"})
	void leavesTheHeightsOfTheObjectFilters(int lift, int border, int seaLevel, int trough) {
		for (var settings : new FilterSettings.Erosion[]{STEADY, RESTLESS}) {
			var context = context(settings, seaLevel);
			try (var expected = tile(context.levels, -3, 4, border, lift, trough);
					var before = tile(context.levels, -3, 4, border, lift, trough)) {
				compare(context, expected, before, lift > 0);
			} finally {
				context.close();
			}
		}
	}

	@Test
	void anUnusableHeightSpreadsAsInTheObjectFilters() {
		var context = context(RESTLESS);
		try (var expected = tile(context.levels, 2, -5, 1, 25); var before = tile(context.levels, 2, -5, 1, 25)) {
			int side = expected.getBlockSize().total();
			for (var tile : new Tile[]{expected, before}) {
				tile.getBacking()[20 * side + 21].height = Float.NaN;
				tile.getBacking()[44 * side + 40].height = Float.POSITIVE_INFINITY;
				tile.getBacking()[9 * side + 50].height = -0.0F;
			}
			compare(context, expected, before, true);
		} finally {
			context.close();
		}
	}

	@Test
	void aCancelledPassLeavesTheKernelReusable() {
		var context = context(STEADY);
		try (var expected = tile(context.levels, -3, 4, 1, 20); var before = tile(context.levels, -3, 4, 1, 20)) {
			var kernel = new HeightErosion(context, expected.getBlockSize().total());
			var planes = new Planes(before);
			var rows = new AtomicInteger();
			var cancelled = new CancellationException("in the third pass");
			assertSame(cancelled, assertThrows(CancellationException.class, () -> planes.erode(kernel, before, STEADY.dropletsPerChunk, () -> {
				if (rows.incrementAndGet() == 10) throw cancelled;
			})));
			// Another tile in between, mostly below the ramp: none of its idle start cells may stay behind.
			try (var other = tile(context.levels, 5, -2, 1, -12)) {
				new Planes(other).erode(kernel, other, STEADY.dropletsPerChunk, () -> {});
			}
			compare(context, kernel, expected, before, true);
		} finally {
			context.close();
		}
	}

	private static GeneratorContext context(FilterSettings.Erosion settings) {
		return context(settings, 63);
	}

	private static GeneratorContext context(FilterSettings.Erosion settings, int seaLevel) {
		var preset = TestContexts.preset();
		preset.world().properties.seaLevel = seaLevel;
		preset.filters().erosion = settings.copy();
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), -73, 1, 1, 1, null);
	}

	private static void compare(GeneratorContext context, Tile expected, Tile before, boolean changes) {
		compare(context, new HeightErosion(context, expected.getBlockSize().total()), expected, before, changes);
	}

	private static void compare(GeneratorContext context, HeightErosion kernel, Tile expected, Tile before, boolean changes) {
		int side = expected.getBlockSize().total(), drops = context.preset.filters().erosion.dropletsPerChunk;
		var planes = new Planes(before);
		var rows = new AtomicInteger();
		Erosion.factory(context).apply(side).apply(expected, expected.getX(), expected.getZ(), drops);
		planes.erode(kernel, before, drops, rows::incrementAndGet);
		assertEquals(drops * (side >> 4), rows.get(), "a check before every row of chunks");
		planes.assertEqualTo(expected, "erosion");
		int moved = 0;
		for (int i = 0; i < side * side; i++) {
			if (floatToIntBits(before.getBacking()[i].height) != floatToIntBits(expected.getBacking()[i].height)) moved++;
		}
		if (changes) assertTrue(moved > side * side / 4, "the drops must have worked, moved " + moved);

		var smoothing = Smoothing.make(new FilterSettings.Smoothing(3, 1.8F, 0.9F), context.levels);
		smoothing.apply(expected, expected.getX(), expected.getZ(), 3);
		smoothing.apply(planes.height, planes.strength, planes.masked, side, 3);
		planes.assertEqualTo(expected, "smoothing");
	}

	private static final class Planes {
		private final float[] height, strength;
		private final boolean[] masked;

		Planes(Tile tile) {
			int count = tile.getBlockSize().arraySize();
			this.height = new float[count];
			this.strength = new float[count];
			this.masked = new boolean[count];
			for (int i = 0; i < count; i++) {
				Cell cell = tile.getBacking()[i];
				this.height[i] = cell.height;
				this.strength[i] = PackedErosion.UNIT_HEIGHT.modify(cell, 1.0F);
				this.masked[i] = cell.erosionMask;
			}
		}

		void erode(HeightErosion kernel, Tile tile, int iterations, Runnable check) {
			int border = tile.getBlockSize().border() >> 4;
			kernel.apply(this.height, this.strength, this.masked, (tile.getBlockX() >> 4) - border, (tile.getBlockZ() >> 4) - border,
				iterations, check);
		}

		void assertEqualTo(Tile expected, String stage) {
			for (int i = 0; i < this.height.length; i++) {
				// All NaNs are one value here: the payload of an invalid operation means nothing.
				assertEquals(floatToIntBits(expected.getBacking()[i].height), floatToIntBits(this.height[i]), stage + " at " + i);
			}
		}
	}

	/** Slopes long enough for a whole drop, with free, masked and weakened regions of their own. */
	private static Tile tile(Levels levels, int tileX, int tileZ, int border, int lift) {
		return tile(levels, tileX, tileZ, border, lift, 0);
	}

	private static Tile tile(Levels levels, int tileX, int tileZ, int border, int lift, int trough) {
		var blocks = Size.blocks(1, border);
		var chunks = Size.chunks(1, border);
		var cells = new Cell[blocks.arraySize()];
		for (int i = 0; i < cells.length; i++) {
			int x = i % blocks.total(), z = i / blocks.total();
			Cell cell = cells[i] = new Cell();
			double blocksUp = lift + 9 * Math.sin((x + 7 * tileX) / 9.0) + 7 * Math.cos((z - 3 * tileZ) / 7.0)
				+ Math.floorMod(17 * x + 23 * z + 31 * x * z, 79) / 40.0 - (Math.floorMod(x + 2 * z, 48) < 14 ? trough : 0);
			cell.height = (float) (levels.ground + blocksUp / levels.worldHeight);
			cell.erosionMask = x + z < blocks.total() / 2 || Math.floorMod(x - 2 * z, 29) == 0;
			boolean weak = x > z + blocks.total() / 4;
			cell.terrain = weak ? TerrainType.BADLANDS : TerrainType.FLATS;
			cell.terrainRegionEdge = Math.floorMod(x + z, 19) / 100.0F;
			cell.riverMask = weak && z % 5 == 0 ? Math.floorMod(x, 13) / 100.0F : 1.0F;
		}
		return new Tile(tileX, tileZ, 1, border, blocks, chunks, new SimpleResource<>(cells, ignored -> {}),
			new SimpleResource<>(new Tile.Chunk[chunks.arraySize()], ignored -> {}));
	}
}
