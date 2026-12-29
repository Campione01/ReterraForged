package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;

/** The 3D spawn cross stands where its column is painted: on a READY column's solid top, else on the tile's surface. */
class SpawnMarkerHeightTest {
	private static final int SIZE = 4;
	private static final Levels LEVELS = new Levels(256, 63);

	@Test
	void theCrossStandsOnTheColumnAsPainted() {
		int[] solid = new int[SIZE * SIZE];
		int[] fluid = new int[SIZE * SIZE];
		Arrays.fill(solid, Round6Contracts.NO_Y);
		Arrays.fill(fluid, Round6Contracts.NO_Y);
		solid[SIZE + 2] = 90;
		fluid[SIZE + 2] = 95;
		var grid = new ReadyPreviewFacts.Grid(RenderMode.FLUVIAL_LANDFORM, SIZE, new PreviewProjection.Identity("hash", 1L, "hash"),
			new int[SIZE * SIZE], solid, fluid, new float[SIZE * SIZE], new int[SIZE * SIZE]);
		var cell = new Cell();
		cell.height = 0.2F;
		assertEquals(LEVELS.scale(90), PreviewFrame.columnHeight(grid, cell, LEVELS, false, 2, 1),
			"a READY column: its solid top, neither the tile's surface nor the water above it");
		assertEquals(LEVELS.scale(90), PreviewFrame.columnHeight(grid, null, LEVELS, false, 2, 1), "also on a draft without a tile");
		assertEquals(0.2F, PreviewFrame.columnHeight(grid, cell, LEVELS, false, 0, 0), "a column the result did not place: the tile's surface");
		assertEquals(0.2F, PreviewFrame.columnHeight(null, cell, LEVELS, false, 2, 1), "without READY facts: the tile's surface");
		assertTrue(Float.isNaN(PreviewFrame.columnHeight(grid, null, LEVELS, false, 0, 0)), "nothing to stand on");
	}
}
