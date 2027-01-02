package raccoonman.reterraforged.world.worldgen.cell.climate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.PresetClimateNoise;
import raccoonman.reterraforged.data.worldgen.preset.PresetNoiseData;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseGraph;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

public record Climate(int randomSeed, Noise offsetX, Noise offsetZ, int offsetDistance, Levels levels, ClimateModule biomeNoise,
		@Nullable ClimateModule.Batch batch) {
	private static final float EDGE_BLEND = 0.4F;

	public Climate(int randomSeed, Noise offsetX, Noise offsetZ, int offsetDistance, Levels levels, ClimateModule biomeNoise) {
		this(randomSeed, offsetX, offsetZ, offsetDistance, levels, biomeNoise, null);
	}

	public Climate withBatch(ClimateModule.Batch batch) {
		return new Climate(randomSeed, offsetX, offsetZ, offsetDistance, levels, biomeNoise, batch);
	}

	public void apply(Cell cell, float x, float z, boolean applyClimate) {
		int index = batch == null ? 0 : batch.next();
		if (batch == null || cell.terrain == TerrainType.MUSHROOM_FIELDS) this.biomeNoise.apply(cell, x, z, x, z, true);
		else batch.apply(cell, index, x, z);
		if (this.submergeCoast(cell)) return;
		if (cell.biomeRegionEdge < EDGE_BLEND || cell.terrain == TerrainType.MOUNTAIN_CHAIN) {
			float distance = this.offsetAt(cell.biomeRegionEdge);
			float dx = this.offsetX.compute(x, z, 0) * distance;
			float dz = this.offsetZ.compute(x, z, 0) * distance;
			float ox = x;
			float oz = z;
			x += dx;
			z += dz;
			// The second pass only writes the same place's climate when neither coordinate moved.
			if (batch != null && x == ox && z == oz && batch.usesPlaces()) return;
			this.biomeNoise.apply(cell, x, z, ox, oz, false);
		}
	}

	private float offsetAt(float edge) {
		return this.offsetDistance * (1.0F - NoiseUtil.map(edge, 0.0F, EDGE_BLEND, EDGE_BLEND));
	}

	/** Block coordinates and unfiltered height, climate level midpoints, raw mainland rain and warmth, and the two biome draw values. */
	public record Centre(int x, int z, float heightBlocks, float temperature, float moisture, float rain, float warmth, float territory, float area) {}

	/** The edge after displacement, positive on the side of the first grid cell in X then Z order, negative on the other. */
	public record Centres(Centre nearest, Centre second, float signedEdge) {}

	/**
	 * For a finished mainland column on either side, in world blocks. Pass its original {@link Cell#biomeRegionEdge} to repeat the
	 * displacement in {@link #apply}. The caller checks the column's water and landform. The centres see only the raw terrain.
	 * @return null outside the managed edge zone or when either centre cannot take part
	 */
	@Nullable
	public Centres centres(Heightmap map, int x, int z, float edge) {
		if (!(edge >= 0.0F && edge < EDGE_BLEND) || this.fixesIslandBeaches() || map.climate() != this) return null;
		float distance = this.offsetAt(edge);
		float dx = this.offsetX.compute(x, z, 0) * distance;
		float dz = this.offsetZ.compute(x, z, 0) * distance;
		return this.biomeNoise.centres(map, x + dx, z + dz);
	}

	/** Writes the climate at the middle of the terrain region that a column lies in, the same for all columns of the region. */
	public void applyMiddleOfRegion(Cell to, Cell column) {
		float x = column.terrainRegionCenterX, z = column.terrainRegionCenterZ;
		this.biomeNoise.apply(to, x, z, x, z, false);
	}

	/**
	 * How far a column lies from the cold end of its belt to the warm one, from 0 to 1. Only for a world whose biomes RTF manages: no other one has
	 * these belts.
	 */
	public static float placeInBelt(Cell column) {
		return placeInBelt(column.regionTemperature);
	}

	/** As {@link #placeInBelt(Cell)} for a centre's raw warmth. */
	public static float placeInBelt(float warmth) {
		return ContinentalClimate.placeInBelt(warmth);
	}

	/** Whether the beach of an island has one fixed climate, whatever its place; the samplers put it back then. */
	public boolean fixesIslandBeaches() {
		return this.biomeNoise.fixesIslandBeaches();
	}

	/**
	 * The terrain that {@link #apply} leaves in the cell, without any climate, for a caller that reads nothing else of it.
	 * @param last kept by the caller between the columns of one thread
	 */
	public void applyCoast(Cell cell, float x, float z, ClimateModule.LastRegion last) {
		this.biomeNoise.applyCoast(cell, x, z, last);
		this.submergeCoast(cell);
	}

	/** @return whether the cell is not above the water */
	private boolean submergeCoast(Cell cell) {
		if (!(cell.height <= this.levels.water)) return false;
		if (cell.terrain == TerrainType.COAST) {
			cell.terrain = TerrainType.SHALLOW_OCEAN;
		}
		return true;
	}

	public static Climate make(Continent continent, GeneratorContext context) {
		HolderGetter<Noise> noiseLookup = context.noiseLookup;
		
		Preset preset = context.preset;
		
		WorldSettings worldSettings = preset.world();
		ClimateSettings climateSettings = preset.climate();
		
		ContinentalClimate continental = preset.managesBiomes() ? new ContinentalClimate(context.seed.root(), continent, preset) : null;
		ClimateModule biomeNoise = IslandGenerationPolicy.isEnhanced(preset.island())
			? new EnhancedIslandClimateModule(context.seed, continent, worldSettings.controlPoints, climateSettings, context.levels, continental)
			: new ClimateModule(context.seed, continent, worldSettings.controlPoints, climateSettings, context.levels, continental);
		biomeNoise.bindTemperature(preset.rulesVersion());
		Levels levels = context.levels;
		int randSeed = context.seed.next();
		
		Noise biomeEdgeShape = PresetNoiseData.getNoise(noiseLookup, PresetClimateNoise.BIOME_EDGE_SHAPE);
		biomeEdgeShape = NoiseGraph.bind(biomeEdgeShape, preset.rulesVersion(), 1.0F);
		Noise offsetX = Noises.shiftSeed(biomeEdgeShape, context.seed.next());
		Noise offsetZ = Noises.shiftSeed(biomeEdgeShape, context.seed.next());
		int offsetDistance = climateSettings.biomeEdgeShape.strength;
		return new Climate(randSeed, offsetX, offsetZ, offsetDistance, levels, biomeNoise);
	}
}
