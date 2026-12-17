package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

final class ReadyPreviewBaseTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void consecutiveScanlinesReuseFilteredTiles() {
		var preset = TestContexts.preset();
		preset.filters().erosion.dropletsPerChunk = 4;
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		var overlay = new CountingOverlay();
		try (var preview = new ReadyPreviewBase(terrain, overlay, () -> true)) {
			var layout = NativeAdaptivePlacementBase.serverLayout(terrain);
			var blocks = layout.blocks();
			int columns = layout.cacheTiles() + 1;
			int firstTile = -columns / 2;
			for (int column = 0; column < columns; column++) {
				int x = (firstTile + column) * blocks.size();
				assertTrue(Double.isFinite(preview.at(x, 0)));
			}
			int oneScan = columns * blocks.arraySize();
			assertEquals(oneScan, overlay.marks);

			for (int column = 0; column < columns; column++) {
				int x = (firstTile + column) * blocks.size();
				assertTrue(Double.isFinite(preview.at(x, 1)));
			}
			assertEquals(oneScan, overlay.marks, "A second scanline must reuse the filtered tiles");
		} finally {
			terrain.close();
		}
	}

	private static final class CountingOverlay implements FluvialOverlay {
		private int marks;

		@Override
		public boolean owns(float x, float z) {
			return true;
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			this.marks++;
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			return false;
		}
	}
}
