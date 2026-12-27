package raccoonman.reterraforged.world.worldgen.cell.terrain.region;

import java.util.ArrayList;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.RegionalMountainPopulator.Region;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.WeightedPopulator;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

public class RegionSelector implements CellPopulator {
	private int maxIndex;
	private CellPopulator[] nodes;
	private final Region[] profiles;
	private final List<Region> mountains;

	public RegionSelector(List<CellPopulator> populators) {
		this(populators, List.of());
	}

	public RegionSelector(List<CellPopulator> populators, List<Region> mountains) {
		this.nodes = getWeightedArray(populators);
		this.mountains = List.copyOf(mountains);
		this.profiles = mountains.isEmpty() ? null : new Region[this.nodes.length];
		for (var region : mountains) {
			for (int i = 0; i < this.nodes.length; i++) {
				if (this.nodes[i] == region.center()) this.profiles[i] = region;
			}
		}
		this.maxIndex = this.nodes.length - 1;
	}

	@Override
	public void apply(Cell cell, float x, float y) {
		this.get(cell.terrainRegionId).apply(cell, x, y);
	}

	public List<Region> mountainRegions() {
		return this.mountains;
	}

	public CellPopulator get(float identity) {
		int index = NoiseUtil.round(identity * this.maxIndex);
		Region region = this.profiles == null ? null : this.profiles[index];
		return region == null ? this.nodes[index] : region.select(identity);
	}

	/** The most slots one recipe takes. */
	private static final double LARGEST_RATIO = 100_000;

	private static CellPopulator[] getWeightedArray(List<CellPopulator> modules) {
		float smallest = Float.MAX_VALUE;
		float largest = 0.0F;
		for (CellPopulator p : modules) {
			float weight = weightOf(p);
			if (weight <= 0.0F) continue;
			smallest = Math.min(smallest, weight);
			largest = Math.max(largest, weight);
		}
		if (largest == 0.0F) {
			return modules.toArray(CellPopulator[]::new);
		}
		// Below this share the array would take gigabytes. Above it every world, also an older one, keeps its regions to the slot.
		double floor = largest / LARGEST_RATIO;
		List<CellPopulator> result = new ArrayList<>();
		for (CellPopulator p : modules) {
			float weight = weightOf(p);
			if (weight <= 0.0F) continue;
			int count = smallest < floor ? Math.max(1, (int) Math.round(weight / floor)) : Math.round(weight / smallest);
			while (count-- > 0) {
				result.add(p);
			}
		}
		if (result.isEmpty()) {
			return modules.toArray(CellPopulator[]::new);
		}
		return result.toArray(CellPopulator[]::new);
	}

	private static float weightOf(CellPopulator populator) {
		return populator instanceof WeightedPopulator weighted ? weighted.weight() : 1.0F;
	}
}
