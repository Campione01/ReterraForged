package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.WeightedPopulator;

class RegionSelectorTest {
	private record Recipe(float weight) implements CellPopulator, WeightedPopulator {
		@Override public void apply(Cell cell, float x, float z) {}
	}

	@Test
	void tinyPositiveWeightGetsOneSlotBesideOneHundredThousandAndZeroStaysOut() {
		var tiny = new Recipe(1.0E-9F);
		var large = new Recipe(5.0F);
		var selector = new RegionSelector(List.of(new Recipe(0), tiny, large));
		assertSame(tiny, selector.get(0.0000049F));
		assertSame(large, selector.get(0.0000051F));
	}

	@Test
	void smallWeightOfAnExistingWorldKeepsItsPlace() {
		var steppe = new Recipe(0.0005F);
		var volcano = new Recipe(1);
		// 1 slot beside 2,000: identity 0.0004 is slot 1, the volcano.
		assertSame(volcano, new RegionSelector(List.of(steppe, volcano)).get(0.0004F));
		assertSame(steppe, new RegionSelector(List.of(steppe, volcano)).get(0.0002F));
	}

	@Test
	void ordinaryWeightsKeepTheirOriginalRatioAndOrder() {
		var small = new Recipe(2);
		var large = new Recipe(5);
		var selector = new RegionSelector(List.of(small, large));
		// 5/2 rounds to three copies following the first slot.
		assertSame(small, selector.get(0.16F));
		assertSame(large, selector.get(0.17F));
	}
}
