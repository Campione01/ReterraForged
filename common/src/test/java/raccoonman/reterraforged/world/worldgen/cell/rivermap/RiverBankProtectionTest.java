package raccoonman.reterraforged.world.worldgen.cell.rivermap;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

class RiverBankProtectionTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void detectsLegacyRiverLakeWetlandAndValleyMarks() {
		Cell cell = new Cell();
		assertFalse(RiverBankProtection.isLegacyWaterOrValley(cell));

		cell.riverMask = 0.99F;
		assertTrue(RiverBankProtection.isLegacyWaterOrValley(cell), "a carved bank valley has a river mask below one");
		assertTrue(RiverBankProtection.isBank(cell));

		cell.reset();
		cell.terrain = TerrainType.RIVER;
		assertTrue(RiverBankProtection.isLegacyWaterOrValley(cell));
		assertFalse(RiverBankProtection.isBank(cell), "the river channel is not a dry bank");

		cell.reset();
		cell.terrain = TerrainType.LAKE;
		assertTrue(RiverBankProtection.isLegacyWaterOrValley(cell));
		assertFalse(RiverBankProtection.isBank(cell), "the lake interior is not a dry bank");

		cell.reset();
		cell.terrain = TerrainType.WETLAND;
		assertTrue(RiverBankProtection.isLegacyWaterOrValley(cell));
		assertFalse(RiverBankProtection.isBank(cell), "wetland terrain is not a dry bank");
	}
}
