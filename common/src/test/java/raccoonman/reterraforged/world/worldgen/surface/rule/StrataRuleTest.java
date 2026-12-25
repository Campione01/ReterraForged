package raccoonman.reterraforged.world.worldgen.surface.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import net.minecraft.world.level.block.Blocks;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.RiverBankProtection;

class StrataRuleTest {
	@Test
	void dryLegacyRiverBanksGetSoilOnlyNearTheSurface() {
		assertEquals(Blocks.GRASS_BLOCK.defaultBlockState(), RiverBankProtection.bankSurfaceMaterial(true, 120, 120));
		assertEquals(Blocks.DIRT.defaultBlockState(), RiverBankProtection.bankSurfaceMaterial(true, 117, 120));
		assertNull(RiverBankProtection.bankSurfaceMaterial(true, 121, 120), "air above the bank remains untouched");
		assertNull(RiverBankProtection.bankSurfaceMaterial(true, 115, 120), "deeper geology remains unchanged");
		assertNull(RiverBankProtection.bankSurfaceMaterial(false, 117, 120), "non-bank strata remains unchanged");
	}
}
