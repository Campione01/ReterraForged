package raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.concurrent.SimpleResource;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

class TileClassWitnessTest {
	@Test
	void theFirstClassIncludesWetlandsThatPrecedeIt() {
		var blocks = Size.blocks(0, 0);
		var cells = new Cell[blocks.arraySize()];
		Arrays.setAll(cells, i -> new Cell());
		try (var tile = new Tile(0, 0, 0, 0, blocks, Size.chunks(0, 0),
			new SimpleResource<>(cells, all -> {}), new SimpleResource<>(new Tile.Chunk[1], all -> {}))) {
			String legacy = marks(tile);
			cells[0].fluvialWetland = true;
			assertEquals(legacy, marks(tile));
			cells[7].fluvialClass = 8;
			String classified = marks(tile);
			assertNotEquals(legacy, classified);
			cells[0].fluvialWetland = false;
			assertNotEquals(classified, marks(tile));
			cells[7].fluvialClass = 0;
			assertEquals(legacy, marks(tile));
		}
	}

	private static String marks(Tile tile) {
		var cost = new TileCost();
		cost.inputReady(tile);
		return cost.markHash();
	}
}
