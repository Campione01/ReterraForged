package raccoonman.reterraforged.world.worldgen.cell.climate;

import static net.minecraft.world.level.biome.Climate.quantizeCoord;

import java.util.concurrent.atomic.AtomicReferenceArray;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.IslandGenerationPolicy;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.LegacyTemperature;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseGraph;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

/**
 * The climate of a world whose biomes RTF manages. Its belts, its rain, the territories of the biome mods and the areas of one leading
 * biome are sized by the continent, and each climate gets about the part of the land it has on Earth. A climate cell has one climate,
 * whatever terrain stands on it.
 */
final class ContinentalClimate {
	/** Below this scale the continents are too narrow to hold all climates in belts one can walk through. */
	private static final int MIN_CONTINENT_SCALE = 6000;
	// Sizes in blocks for each block of the continent's scale. A continent is about three times as wide as its scale.
	private static final float COLDEST_TO_HOTTEST = 3.0F;
	private static final float RAIN_WAVE = 2.1F;
	private static final float TERRITORY = 0.75F;
	private static final float LEADING_BIOME = 0.3F;
	// Added to the world's seed; any numbers that differ do.
	private static final int WARMTH_SEED = 41000;
	private static final int RAIN_SEED = 42000;
	private static final int LEADING_BIOME_SEED = 43011;
	private static final int TERRITORY_SEED = 43026;

	// The limits between the climates, fitted once to Earth's shares over many continents of several scales and seeds.
	/** Warmth from which the cold, the temperate and the warm belt begin. */
	private static final float[] BELTS = {0.1152F, 0.2767F, 0.4964F};
	/** Rain below which the warm belt is desert. It rises to this from the belt's edge on, so that savanna always lies before a desert. */
	private static final float DESERT_RAIN = 0.3021F;
	private static final float DESERT_OPENING = 0.1F;
	/** By temperature level: the rain from which each further humidity level begins. */
	private static final float[][] HUMIDITY = {
		{0.3165F, 0.6487F, 0.7456F, 0.9406F},
		{0.1696F, 0.3448F, 0.5407F, 0.7362F},
		{0.2205F, 0.4443F, 0.6078F, 0.7854F},
		{0.3816F, 0.4900F, 0.5984F, 0.7784F},
		{0.0520F, 0.1098F, 0.1707F, 0.2350F}
	};
	/** By temperature and humidity level. */
	private static final Zone[][] ZONES = zones(new BiomeType[][] {
		{BiomeType.TUNDRA, BiomeType.TUNDRA, BiomeType.TAIGA, BiomeType.TAIGA, BiomeType.TAIGA},
		{BiomeType.COLD_STEPPE, BiomeType.COLD_STEPPE, BiomeType.TAIGA, BiomeType.TAIGA, BiomeType.TAIGA},
		{BiomeType.STEPPE, BiomeType.GRASSLAND, BiomeType.TEMPERATE_FOREST, BiomeType.TEMPERATE_FOREST, BiomeType.TEMPERATE_RAINFOREST},
		{BiomeType.SAVANNA, BiomeType.SAVANNA, BiomeType.SAVANNA, BiomeType.TROPICAL_RAINFOREST, BiomeType.TROPICAL_RAINFOREST},
		{BiomeType.DESERT, BiomeType.DESERT, BiomeType.DESERT, BiomeType.DESERT, BiomeType.DESERT}
	});
	private static final int SLOT_BITS = 5;
	private static final int SLOT_MASK = (1 << SLOT_BITS) - 1;

	private final Continent continent;
	private final int cellBlocks;
	private final Noise warmth;
	private final Noise rain;
	private final Noise territories;
	private final Noise leadingBiomes;
	/** Cells asked for last, by the low bits of their numbers. Neighbouring columns share a cell, on any thread. */
	private final AtomicReferenceArray<Place> recent = new AtomicReferenceArray<>(1 << 2 * SLOT_BITS);

	/** @param seed the world's */
	ContinentalClimate(int seed, Continent continent, Preset preset) {
		this.continent = continent;
		this.cellBlocks = preset.climate().biomeShape.biomeSize;
		float scale = Math.max(MIN_CONTINENT_SCALE, preset.world().continent.continentScale) * (preset.biomes().sizePercent / 100.0F);
		Noise wave = warmth(seed + WARMTH_SEED + preset.climate().temperature.seedOffset, this.cells(scale * COLDEST_TO_HOTTEST / (float) Math.PI));
		this.warmth = NoiseGraph.bind(wave, preset.rulesVersion(), 1.0F / this.cellBlocks);
		this.rain = rain(seed + RAIN_SEED + preset.climate().moisture.seedOffset, this.cells(scale * RAIN_WAVE));
		this.territories = areas(seed + TERRITORY_SEED, this.cells(scale * TERRITORY));
		this.leadingBiomes = areas(seed + LEADING_BIOME_SEED, this.cells(scale * LEADING_BIOME));
	}

	private int cells(float blocks) {
		return Math.max(1, Math.round(blocks / this.cellBlocks));
	}

	/** Half a wave, from the coldest place to the hottest, is pi scales long. */
	private static Noise warmth(int seed, int scale) {
		Noise noise = new LegacyTemperature(1.0F / scale, 1);
		noise = Noises.warpPerlin(noise, seed, scale * 4, 2, scale * 4);
		return Noises.warpPerlin(noise, seed + 10, scale, 1, scale);
	}

	private static Noise rain(int seed, int scale) {
		Noise noise = Noises.simplex(seed, scale, 1);
		noise = Noises.clamp(noise, 0.125F, 0.875F);
		noise = Noises.map(noise, 0.0F, 1.0F);
		noise = Noises.frequency(noise, 0.5F, 1.0F);
		noise = Noises.warpPerlin(noise, seed + 10, Math.max(1, scale / 2), 1, scale / 4.0F);
		return Noises.warpPerlin(noise, seed + 20, Math.max(1, scale / 6), 2, scale / 12.0F);
	}

	/** Areas with one random number each. */
	private static Noise areas(int seed, int scale) {
		Noise noise = Noises.worley(seed, scale);
		return scale == 1 ? noise : Noises.warpPerlin(noise, seed + 1000, scale / 2, 2, scale / 2.0F);
	}

	/** The climate of one climate cell, by its numbers in the grid and by its centre, both counted in cells. */
	Place at(int cellX, int cellZ, float centerX, float centerZ) {
		int slot = slot(cellX, cellZ);
		Place place = this.recent.getAcquire(slot);
		if (place == null || place.cellX != cellX || place.cellZ != cellZ) {
			place = this.evaluate(cellX, cellZ, centerX, centerZ);
			this.recent.setRelease(slot, place);
		}
		return place;
	}

	private static int slot(int cellX, int cellZ) {
		return (cellZ & SLOT_MASK) << SLOT_BITS | cellX & SLOT_MASK;
	}

	/** Only an explicit border query attaches the ground to the climate cell. A concurrent eviction just discards the sample. */
	@Nullable
	Climate.Centre centre(Heightmap map, int cellX, int cellZ, float centerX, float centerZ) {
		Place place = this.at(cellX, cellZ, centerX, centerZ);
		if (place.land.temperature < Temperature.LEVEL_0.max() || place.continentEdge <= map.controlPoints().coastMarker()) return null;
		if (place.ground != null && place.ground.map == map) return place.ground.centre;
		int x = this.block(centerX), z = this.block(centerZ);
		Cell raw = new Cell();
		map.applyTerrainAboveWater(raw, x, z);
		Climate.Centre centre = mainland(raw, map)
			? new Climate.Centre(x, z, raw.height * map.levels().worldHeight, place.land.temperature, place.land.moisture, place.landRain,
				place.warmth, place.territory, place.leadingBiome)
			: null;
		this.recent.compareAndSet(slot(cellX, cellZ), place, place.withGround(new Ground(map, centre)));
		return centre;
	}

	private static boolean mainland(Cell cell, Heightmap map) {
		var terrain = cell.terrain;
		return terrain.isOverground() && !terrain.isCoast() && !terrain.isSubmerged() && !terrain.isMountain()
			&& terrain.getCategory() != TerrainCategory.HIGHLAND && terrain.getCategory() != TerrainCategory.ISLAND
			&& cell.height > map.levels().water && !cell.fluvialWetland && cell.fluvialWaterLevel <= 0.0F
			&& cell.fluvialLandform != FluvialLandform.SEA && cell.fluvialLandform != FluvialLandform.DELTA
			&& !FluvialLandform.holdsWater(cell.fluvialLandform) && quantizeCoord(cell.erosion) >= quantizeCoord(Erosion.LEVEL_2.max())
			&& !map.isVolcano(cell);
	}

	private int block(float centre) {
		return NoiseUtil.floor(centre * this.cellBlocks);
	}

	private Place evaluate(int cellX, int cellZ, float centerX, float centerZ) {
		// The waves are sines. Their angle spreads the land evenly from 0, the coldest, to 1.
		float wave = NoiseUtil.clamp(this.warmth.compute(centerX, centerZ, 0) * 2.0F - 1.0F, -1.0F, 1.0F);
		float warmth = (float) (StrictMath.asin(wave) / Math.PI + 0.5D);
		float islandRain = this.rain.compute(centerX, centerZ, 0);
		float continentEdge = this.continent.getLandValue(this.block(centerX), this.block(centerZ));
		float landRain = ClimateModule.modifyMoisture(islandRain, continentEdge);
		return new Place(cellX, cellZ, continentEdge, this.territories.compute(centerX, centerZ, 0), this.leadingBiomes.compute(centerX, centerZ, 0),
			warmth, landRain, islandRain, zone(warmth, landRain), zone(warmth, islandRain), null);
	}

	private static Zone zone(float warmth, float rain) {
		int temperature = level(BELTS, warmth);
		float opening = (warmth - BELTS[2]) / DESERT_OPENING;
		if (temperature == 3 && rain < DESERT_RAIN * Math.min(1.0F, opening)) {
			temperature = 4;
		}
		return ZONES[temperature][level(HUMIDITY[temperature], rain)];
	}

	/** How far a place lies from the cold end of its belt to the warm one, from 0 to 1. The deserts lie in the warm belt. */
	static float placeInBelt(float warmth) {
		int belt = level(BELTS, warmth);
		float cold = belt == 0 ? 0.0F : BELTS[belt - 1], hot = belt == BELTS.length ? 1.0F : BELTS[belt];
		return (warmth - cold) / (hot - cold);
	}

	/** How many of the rising limits the value has reached. */
	private static int level(float[] limits, float value) {
		int level = 0;
		while (level < limits.length && value >= limits[level]) {
			level++;
		}
		return level;
	}

	private static Zone[][] zones(BiomeType[][] types) {
		Zone[][] zones = new Zone[types.length][];
		for (int temperature = 0; temperature < types.length; temperature++) {
			zones[temperature] = new Zone[types[temperature].length];
			for (int humidity = 0; humidity < zones[temperature].length; humidity++) {
				zones[temperature][humidity] = new Zone(types[temperature][humidity], Temperature.values()[temperature].mid(), Humidity.values()[humidity].mid());
			}
		}
		return zones;
	}

	/** One of the climates, with the values the biomes and the rivers read. */
	private record Zone(BiomeType type, float temperature, float moisture) { }

	/** A null centre remembers a rejected terrain sample for the same heightmap. */
	private record Ground(Heightmap map, @Nullable Climate.Centre centre) {}

	/** @param territory the random number of the territory, and {@code leadingBiome} that of the area inside it, both from 0 to 1 */
	record Place(int cellX, int cellZ, float continentEdge, float territory, float leadingBiome, float warmth, float landRain, float islandRain,
			Zone land, Zone island, @Nullable Ground ground) {

		private Place withGround(Ground ground) {
			return new Place(this.cellX, this.cellZ, this.continentEdge, this.territory, this.leadingBiome, this.warmth, this.landRain,
				this.islandRain, this.land, this.island, ground);
		}

		/** Leaves the terrain alone. The sea around an island does not count as a continent's wet coast. */
		void write(Cell cell) {
			boolean island = IslandGenerationPolicy.isIslandTerrain(cell.terrain);
			Zone zone = island ? this.island : this.land;
			cell.biomeRegionId = this.leadingBiome;
			cell.macroBiomeId = this.territory;
			cell.regionTemperature = this.warmth;
			cell.regionMoisture = island ? this.islandRain : this.landRain;
			cell.biome = zone.type;
			cell.temperature = zone.temperature;
			cell.moisture = zone.moisture;
		}
	}
}
