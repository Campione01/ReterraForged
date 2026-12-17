package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

@FunctionalInterface
public interface FluvialDriverSampler {
	void sample(int blockX, int blockZ, Sample output);

	static FluvialDriverSampler heightmap(Heightmap heightmap) {
		if (heightmap == null) throw new IllegalArgumentException("Heightmap is required");
		return (blockX, blockZ, output) -> {
			try (var resource = Cell.getResource()) {
				sample(heightmap, resource.get(), blockX, blockZ, output);
			}
		};
	}

	/** Samples the unmasked, world-aligned environment around the final solve lattice. */
	static ClimateRunoffControls climateRunoff(Heightmap heightmap, PreparationLattice lattice, long worldSeed,
		ArtifactFingerprint presetFingerprint, SolveControl control) {
		return climateRunoff(heightmap, lattice, worldSeed, presetFingerprint, control, null);
	}

	static ClimateRunoffControls climateRunoff(Heightmap heightmap, PreparationLattice lattice, long worldSeed,
		ArtifactFingerprint presetFingerprint, SolveControl control, LatticeClimateSamples staged) {
		var bounds = ClimateRunoffControls.ControlBounds.enclosing(lattice.originX(), lattice.originZ(), lattice.spacing(),
			lattice.width(), lattice.height());
		var levels = heightmap.levels();
		int units = levels.worldHeight;
		int seaLevel = levels.waterY;
		try (var resource = Cell.getResource()) {
			Cell cell = resource.get();
			return ClimateRunoffControls.build(worldSeed, presetFingerprint.value(), "rtf-native-fluvial-heightmap-v1",
				bounds, (x, z, output) -> {
					if (staged != null && staged.read(x, z, output)) return;
					sampleTerrain(heightmap, cell, x, z);
					float heightAboveSea = cell.height * units - seaLevel;
					heightmap.applyClimate(cell, x, z, true);
					output.set(cell.temperature, cell.moisture, heightAboveSea, ClimateRunoffControls.Biome.valueOf(cell.biome.name()));
				}, control);
		}
	}

	/** Call after the heightmap has registered its terrain composites. */
	static void requireFrozenTerrainTable() throws FluvialPreparationRefusedException {
		List<String> byId = new ArrayList<>();
		TerrainType.forEach(terrain -> {
			if (terrain.getId() != byId.size()) throw new IllegalStateException("Unexpected RTF terrain id: " + terrain.getId());
			byId.add(terrain.getName());
		});
		if (!Drivers.terrainTableMatches(byId.toArray(String[]::new))) {
			throw new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.UNSUPPORTED_TERRAIN_TYPES,
				"REALISTIC cannot sample drivers: RTF terrain types do not match the frozen erosion table");
		}
	}

	// The terrain class, temperature and moisture compare a column's height only with the water (VolcanoPopulator, the climate),
	// and the region temperature that reads it is not taken, so the shore profile cannot change them.
	static void sample(Heightmap heightmap, Cell cell, int blockX, int blockZ, Sample output) {
		sampleTerrain(heightmap, cell, blockX, blockZ);
		output.terrainHeight = cell.height;
		int terrainClass = cell.terrain.getId();
		heightmap.applyClimate(cell, blockX, blockZ, true);
		output.set(cell.temperature, cell.moisture, terrainClass);
	}

	private static void sampleTerrain(Heightmap heightmap, Cell cell, int blockX, int blockZ) {
		cell.reset();
		heightmap.applyTerrainAboveWater(cell, blockX, blockZ);
		VolcanoPopulator.modifyVolcanoType(cell, heightmap.levels());
	}

	final class Sample {
		private float terrainHeight;
		private float temperature;
		private float moisture;
		private int terrainClass;

		public Sample set(float temperature, float moisture, int terrainClass) {
			if (!Float.isFinite(temperature) || !Float.isFinite(moisture)) {
				throw new IllegalArgumentException("Fluvial driver sample is non-finite");
			}
			this.temperature = temperature;
			this.moisture = moisture;
			this.terrainClass = terrainClass;
			return this;
		}

		public float temperature() { return this.temperature; }
		float terrainHeight() { return this.terrainHeight; }
		public float moisture() { return this.moisture; }
		public int terrainClass() { return this.terrainClass; }
	}
}
