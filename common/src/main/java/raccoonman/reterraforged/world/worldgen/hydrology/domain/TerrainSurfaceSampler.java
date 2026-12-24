package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;

@FunctionalInterface
public interface TerrainSurfaceSampler {
	void sample(int blockX, int blockZ, Sample output);

	/** LAND and dry heights equal Heightmap.applyTerrain's; a submerged column's height is the one before the shore profile. */
	static TerrainSurfaceSampler heightmap(Heightmap heightmap) {
		return new HeightmapSampler(heightmap);
	}

	record HeightmapSampler(Heightmap heightmap) implements TerrainSurfaceSampler {
		@Override public void sample(int blockX, int blockZ, Sample output) {
			try (var resource = Cell.getResource()) {
				Cell cell = resource.get();
				heightmap.applyTerrainAboveWater(cell, blockX, blockZ);
				output.set(
					cell.continentEdge,
					cell.height,
					heightmap.controlPoints().shallowOcean,
					heightmap.levels().water,
					cell.continentCellX,
					cell.continentCellZ
				);
			}
		}
	}

	final class Sample {
		private float continentEdge;
		private float height;
		private float shallowOcean;
		private float water;
		private int continentCellX;
		private int continentCellZ;

		public Sample set(float continentEdge, float height, float shallowOcean, float water, int continentCellX, int continentCellZ) {
			this.continentEdge = continentEdge;
			this.height = height;
			this.shallowOcean = shallowOcean;
			this.water = water;
			this.continentCellX = continentCellX;
			this.continentCellZ = continentCellZ;
			return this;
		}

		public boolean land() {
			return this.continentEdge > this.shallowOcean && this.height > this.water;
		}

		public float continentEdge() {
			return this.continentEdge;
		}

		public float height() {
			return this.height;
		}

		public float shallowOcean() {
			return this.shallowOcean;
		}

		public float water() {
			return this.water;
		}

		public int continentCellX() {
			return this.continentCellX;
		}

		public int continentCellZ() {
			return this.continentCellZ;
		}
	}
}
