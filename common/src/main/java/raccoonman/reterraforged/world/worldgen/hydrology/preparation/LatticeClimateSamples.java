package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;

/** Raw values at the driver's exact coordinates, held in the erodibility output until its interpolation pass. */
final class LatticeClimateSamples {
	private static final int WORDS = 4;
	private final int originX, originZ, width, height;
	private final ClimateRunoffControls.Biome[] biomes = ClimateRunoffControls.Biome.values();
	final float[] erodibility;

	private LatticeClimateSamples(PreparationLattice lattice, int width, int height) {
		this.originX = lattice.originX();
		this.originZ = lattice.originZ();
		this.width = width;
		this.height = height;
		this.erodibility = new float[lattice.nodes()];
	}

	static LatticeClimateSamples forLattice(PreparationLattice lattice, int width, int height) {
		int step = ClimateRunoffControls.STEP;
		long sites = (long) width * height;
		if (Math.floorMod(lattice.originX(), step) != 0 || Math.floorMod(lattice.originZ(), step) != 0
			|| WORDS * sites > lattice.nodes()) return null;
		// At this boundary the ground retains elevation, kind, owned and at most one long per node.
		// The dense output adds one float per node, the two coarse driver arrays add two floats per site.
		long live = 18L * lattice.nodes() + 2L * Float.BYTES * sites;
		long climate = NativeAdaptivePreparation.climateWorkspace(lattice);
		if (live + climate > (long) SolveBackends.BYTES_PER_NODE * lattice.nodes()) return null;
		return new LatticeClimateSamples(lattice, width, height);
	}

	void store(int site, FluvialDriverSampler.Sample sample, BiomeType biome, int units, int seaLevel) {
		int at = site * WORDS;
		this.erodibility[at] = sample.temperature();
		this.erodibility[at + 1] = sample.moisture();
		this.erodibility[at + 2] = sample.terrainHeight() * units - seaLevel;
		this.erodibility[at + 3] = ClimateRunoffControls.Biome.valueOf(biome.name()).ordinal();
	}

	boolean read(int x, int z, ClimateRunoffControls.Sample output) {
		int step = ClimateRunoffControls.STEP;
		long dx = (long) x - this.originX, dz = (long) z - this.originZ;
		if (dx < 0 || dz < 0 || dx % step != 0 || dz % step != 0
			|| dx / step >= this.width || dz / step >= this.height) return false;
		int at = ((int) (dz / step) * this.width + (int) (dx / step)) * WORDS;
		output.set(this.erodibility[at], this.erodibility[at + 1], this.erodibility[at + 2], this.biomes[(int) this.erodibility[at + 3]]);
		return true;
	}
}
