package raccoonman.reterraforged.world.worldgen.cell.terrain.populator;

import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** Only the chain needs an edge blend. The mosaic blends its neighbouring regions itself. */
public record RegionalMountainPopulator(Region profiles, float maxHeight) implements CellPopulator {
	public record Region(TerrainPopulator low, TerrainPopulator center, TerrainPopulator high) {
		public TerrainPopulator select(float regionId) {
			return switch (index(regionId, 3)) {
				case 0 -> this.low;
				case 1 -> this.center;
				default -> this.high;
			};
		}
	}

	@Override
	public void apply(Cell cell, float x, float z) {
		TerrainPopulator chosen = this.profiles.select(cell.terrainRegionId);
		float edge = cell.terrainRegionEdge;
		if (edge >= 1.0F || chosen == this.profiles.center) {
			chosen.apply(cell, x, z);
			cell.height = this.limit(cell.height);
			return;
		}
		this.profiles.center.apply(cell, x, z);
		cell.height = this.limit(cell.height);
		if (edge <= 0.0F) return;
		float height = cell.height, erosion = cell.erosion, weirdness = cell.weirdness;
		chosen.apply(cell, x, z);
		cell.height = this.limit(NoiseUtil.lerp(height, this.limit(cell.height), edge));
		cell.erosion = NoiseUtil.lerp(erosion, cell.erosion, edge);
		cell.weirdness = NoiseUtil.lerp(weirdness, cell.weirdness, edge);
	}

	public float limit(float height) {
		return NoiseUtil.clamp(height, 0.0F, this.maxHeight);
	}

	public static TerrainSettings.Terrain profile(
			TerrainSettings.Terrain center, float spread) {
		return new TerrainSettings.Terrain(center.weight,
			center.baseScale * (1.0F + 0.15F * spread), center.verticalScale * (1.0F + 0.20F * spread),
			center.horizontalScale * (1.0F - 0.35F * spread));
	}

	static int index(float regionId, int variantCount) {
		int bits = Float.floatToIntBits(regionId);
		bits = ((bits >>> 16) ^ bits) * 0x45d9f3b;
		bits = ((bits >>> 16) ^ bits) * 0x45d9f3b;
		bits = (bits >>> 16) ^ bits;
		return (bits & 0x7fffffff) % variantCount;
	}
}
