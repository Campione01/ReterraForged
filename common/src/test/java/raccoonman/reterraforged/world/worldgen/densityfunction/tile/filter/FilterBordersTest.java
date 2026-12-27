package raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;

class FilterBordersTest {
	@Test
	void borderIncludesEveryFrozenPassAndTheBeachReach() {
		var filters = new FilterSettings(new FilterSettings.Erosion(), new FilterSettings.Smoothing(1, 1.8F, 0.9F));
		filters.erosion.phacelle = new FilterSettings.Phacelle();
		assertEquals(7, PhacelleErosion.requiredRadius(filters));
		assertEquals(1, FilterBorders.chunks(filters));
		filters.smoothing = new FilterSettings.Smoothing(5, 5, 1);
		assertEquals(35, PhacelleErosion.requiredRadius(filters));
		assertEquals(3, FilterBorders.chunks(filters));
	}
}
