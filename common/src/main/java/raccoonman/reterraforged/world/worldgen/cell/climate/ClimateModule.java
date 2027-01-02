package raccoonman.reterraforged.world.worldgen.cell.climate;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil.Vec2f;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.module.CensusNoiseBatch;
import raccoonman.reterraforged.world.worldgen.noise.module.NearestSites;
import raccoonman.reterraforged.world.worldgen.noise.module.LegacyMoisture;
import raccoonman.reterraforged.world.worldgen.noise.module.LegacyTemperature;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseGraph;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.util.Seed;

public class ClimateModule {
	private int seed;
	private float biomeFreq;
	private float warpStrength;
	private Noise warpX;
	private Noise warpZ;
	private Noise moisture;
	private Noise temperature;
	private Noise macroBiomeNoise;
	private Continent continent;
	private ControlPoints controlPoints;
	private Levels levels;
	/** Of a world whose biomes RTF manages; null in every other. */
	@Nullable
	private final ContinentalClimate continental;

	public ClimateModule(Seed seed, Continent continent, WorldSettings.ControlPoints controlPoints, ClimateSettings climateSettings, Levels levels) {
		this(seed, continent, controlPoints, climateSettings, levels, null);
	}

	ClimateModule(Seed seed, Continent continent, WorldSettings.ControlPoints controlPoints, ClimateSettings climateSettings, Levels levels, @Nullable ContinentalClimate continental) {
		this.continental = continental;
		int biomeSize = climateSettings.biomeShape.biomeSize;
		
		float tempScaler = (float) climateSettings.temperature.scale;
		float moistScaler = climateSettings.moisture.scale * 2.5F;
		float biomeFreq = 1.0F / biomeSize;
		float moistureSize = moistScaler * biomeSize;
		float temperatureSize = tempScaler * biomeSize;
		
		int moistScale = NoiseUtil.round(moistureSize * biomeFreq);
		int tempScale = NoiseUtil.round(temperatureSize * biomeFreq);
		int warpScale = climateSettings.biomeShape.biomeWarpScale;
		
		this.continent = continent;
		this.seed = seed.next();
		this.biomeFreq = 1.0F / biomeSize;
		this.controlPoints = controlPoints;
		this.warpStrength = (float) climateSettings.biomeShape.biomeWarpStrength;
		this.levels = levels;
		
		Noise warpX = Noises.simplex(seed.next(), warpScale, 2);
		warpX = Noises.add(warpX, -0.5F);
		this.warpX = warpX;
		
		Noise warpZ = Noises.simplex(seed.next(), warpScale, 2);
		warpZ = Noises.add(warpZ, -0.5F);
		this.warpZ = warpZ;
		
		Seed moistureSeed = seed.offset(climateSettings.moisture.seedOffset);
		
		Noise moistureSource = Noises.simplex(moistureSeed.next(), moistScale, 1);
		moistureSource = Noises.clamp(moistureSource, 0.125F, 0.875F);
		moistureSource = Noises.map(moistureSource, 0.0F, 1.0F);
		moistureSource = Noises.frequency(moistureSource, 0.5F, 1.0F);
		
		Noise moisture = new LegacyMoisture(moistureSource, climateSettings.moisture.falloff);
		moisture = climateSettings.moisture.apply(moisture);
		moisture = Noises.warpPerlin(moisture, moistureSeed.next(), Math.max(1, moistScale / 2), 1, moistScale / 4.0F);
		moisture = Noises.warpPerlin(moisture, moistureSeed.next(), Math.max(1, moistScale / 6), 2, moistScale / 12.0F);
		this.moisture = moisture;
		
		Seed tempSeed = seed.offset(climateSettings.temperature.seedOffset);
		Noise temperature = new LegacyTemperature(1.0F / tempScale, climateSettings.temperature.falloff);
		temperature = climateSettings.temperature.apply(temperature);
		temperature = Noises.warpPerlin(temperature, tempSeed.next(), tempScale * 4, 2, tempScale * 4);
		temperature = Noises.warpPerlin(temperature, tempSeed.next(), tempScale, 1, tempScale);
		this.temperature = temperature;
		
		Noise macroBiomeNoise = Noises.worley(seed.next(), climateSettings.biomeShape.macroNoiseSize);
		this.macroBiomeNoise = macroBiomeNoise;
	}

	// Called once by Climate.make. The temperature wave sees cell centres, including on mountains.
	void bindTemperature(int rules) {
		this.temperature = NoiseGraph.bind(this.temperature, rules, this.biomeFreq);
	}

	/** Whether the beach of an island has the fixed climate of RTF's own; otherwise it has that of its place, like all other land. */
	boolean fixesIslandBeaches() {
		return this.continental == null;
	}

	public void apply(Cell cell, float x, float z, float originalX, float originalZ) {
		this.apply(cell, x, z, originalX, originalZ, true);
	}

	/** The biome region of a place: its grid cell, its middle in region units, and the distances to the two nearest middles. */
	private record Region(int cellX, int cellZ, float centerX, float centerZ, float edgeDistance, float edgeDistance2) {}

	@Nullable
	public Batch batch(int capacity) {
		return getClass() == ClimateModule.class || getClass() == EnhancedIslandClimateModule.class ? new Batch(capacity) : null;
	}

	/** The first climate lookup of a tile chunk. River marks and the second, displaced lookup still run in column order. */
	public final class Batch {
		private final int[] cellX, cellZ;
		private final float[] centerX, centerZ, first, second;
		private final ContinentalClimate.Place[] places;
		private int column;

		private Batch(int capacity) {
			cellX = continental == null ? new int[capacity] : null;
			cellZ = continental == null ? new int[capacity] : null;
			places = continental == null ? null : new ContinentalClimate.Place[capacity];
			centerX = new float[capacity];
			centerZ = new float[capacity];
			first = new float[capacity];
			second = new float[capacity];
		}

		public boolean locate(CensusNoiseBatch noise, NearestSites sites, float[] x, float[] z, int n) {
			column = 0;
			noise.begin(x, z, n);
			noise.eval(warpX, x, z, 0, n, centerX);
			noise.eval(warpZ, x, z, 0, n, centerZ);
			for (int i = 0; i < n; i++) {
				centerX[i] = (x[i] + centerX[i] * warpStrength) * biomeFreq;
				centerZ[i] = (z[i] + centerZ[i] * warpStrength) * biomeFreq;
			}
			if (!sites.group(centerX, centerZ, n)) return false;
			var lanes = sites.cells();
			for (int group = 0; group < lanes.groups(); group++) {
				int gx = lanes.cellX(group), gz = lanes.cellZ(group);
				for (int site = 0; site < 9; site++) {
					int cx = gx + NearestSites.column(site), cz = gz + NearestSites.row(site);
					Vec2f vector = NoiseUtil.cell(seed, cx, cz);
					sites.place(site, cx + vector.x(), cz + vector.y());
				}
				sites.measure(group, false);
				int best = -1;
				ContinentalClimate.Place place = null;
				for (int pos = lanes.from(group); pos < lanes.to(group); pos++) {
					int nearest = sites.winner(pos, best);
					int i = lanes.lane(pos);
					if (places != null) {
						if (nearest != best) {
							place = continental.at(gx + NearestSites.column(nearest), gz + NearestSites.row(nearest),
								sites.siteX(nearest), sites.siteZ(nearest));
						}
						places[i] = place;
					} else {
						cellX[i] = gx + NearestSites.column(nearest);
						cellZ[i] = gz + NearestSites.row(nearest);
						centerX[i] = sites.siteX(nearest);
						centerZ[i] = sites.siteZ(nearest);
					}
					best = nearest;
					first[i] = sites.lowest(pos);
					second[i] = sites.second(pos);
				}
			}
			return true;
		}

		boolean usesPlaces() {
			return places != null;
		}

		int next() {
			return column++;
		}

		void apply(Cell cell, int i, float x, float z) {
			if (places != null) {
				cell.biomeRegionEdge = edgeValue(first[i], second[i]);
				modifyTerrain(cell, places[i].continentEdge());
				places[i].write(cell);
				return;
			}
			Region region = new Region(cellX[i], cellZ[i], centerX[i], centerZ[i], first[i], second[i]);
			ClimateModule.this.apply(cell, region, x, z, true);
		}
	}

	/** The land value of the region that {@link #applyCoast} asked for last. One thread owns it, for one climate. */
	public static final class LastRegion {
		private boolean known;
		private int cellX, cellZ;
		private float landValue;
	}

	private Region regionAt(float x, float z) {
		return this.regionAt(x, z, null);
	}

	/** Only a border query needs the identity of the second point. Ties keep the original scan order. */
	private static final class Second {
		int cellX, cellZ;
		float centerX, centerZ;

		void set(int cellX, int cellZ, float centerX, float centerZ) {
			this.cellX = cellX;
			this.cellZ = cellZ;
			this.centerX = centerX;
			this.centerZ = centerZ;
		}
	}

	private Region regionAt(float x, float z, @Nullable Second second) {
		float ox = this.warpX.compute(x, z, 0) * this.warpStrength;
		float oz = this.warpZ.compute(x, z, 0) * this.warpStrength;
		x += ox;
		z += oz;
		x *= this.biomeFreq;
		z *= this.biomeFreq;
		int xr = NoiseUtil.floor(x);
		int zr = NoiseUtil.floor(z);
		int cellX = xr;
		int cellZ = zr;
		float centerX = x;
		float centerZ = z;
		float edgeDistance = 999999.0F;
		float edgeDistance2 = 999999.0F;
		DistanceFunction dist = DistanceFunction.EUCLIDEAN;
		for (int dz = -1; dz <= 1; ++dz) {
			for (int dx = -1; dx <= 1; ++dx) {
				int cx = xr + dx;
				int cz = zr + dz;
				Vec2f vec = NoiseUtil.cell(this.seed, cx, cz);
				float cxf = cx + vec.x();
				float czf = cz + vec.y();
				float distance = dist.apply(cxf - x, czf - z);
				if (distance < edgeDistance) {
					if (second != null) second.set(cellX, cellZ, centerX, centerZ);
					edgeDistance2 = edgeDistance;
					edgeDistance = distance;
					centerX = cxf;
					centerZ = czf;
					cellX = cx;
					cellZ = cz;
				} else if (distance < edgeDistance2) {
					if (second != null) second.set(cx, cz, cxf, czf);
					edgeDistance2 = distance;
				}
			}
		}
		return new Region(cellX, cellZ, centerX, centerZ, edgeDistance, edgeDistance2);
	}

	@Nullable
	Climate.Centres centres(Heightmap map, float x, float z) {
		if (this.continental == null) return null;
		Second second = new Second();
		Region first = this.regionAt(x, z, second);
		if (!(first.edgeDistance2 > 0.0F)) return null;
		Climate.Centre nearest = this.continental.centre(map, first.cellX, first.cellZ, first.centerX, first.centerZ);
		if (nearest == null) return null;
		Climate.Centre other = this.continental.centre(map, second.cellX, second.cellZ, second.centerX, second.centerZ);
		if (other == null) return null;
		float edge = this.edgeValue(first.edgeDistance, first.edgeDistance2);
		boolean before = first.cellX < second.cellX || first.cellX == second.cellX && first.cellZ < second.cellZ;
		return new Climate.Centres(nearest, other, before ? edge : -edge);
	}

	private float landValue(Region region) {
		// The managed climate rounds the middle to a block in its own way, so only it knows the value that apply takes.
		if (this.continental != null) return this.continental.at(region.cellX, region.cellZ, region.centerX, region.centerZ).continentEdge();
		int posX = NoiseUtil.floor(region.centerX / this.biomeFreq);
		int posZ = NoiseUtil.floor(region.centerZ / this.biomeFreq);
		return this.continent.getLandValue(posX, posZ);
	}

	/** Turns land into coast as {@link #apply} does with its mask, and writes nothing else. */
	void applyCoast(Cell cell, float x, float z, LastRegion last) {
		if (!canBecomeCoast(cell.terrain)) return;
		Region region = this.regionAt(x, z);
		if (!last.known || last.cellX != region.cellX || last.cellZ != region.cellZ) {
			last.landValue = this.landValue(region);
			last.cellX = region.cellX;
			last.cellZ = region.cellZ;
			last.known = true;
		}
		this.modifyTerrain(cell, last.landValue);
	}

	public void apply(Cell cell, float x, float z, float originalX, float originalZ, boolean mask) {
		this.apply(cell, this.regionAt(x, z), originalX, originalZ, mask);
	}

	private void apply(Cell cell, Region region, float originalX, float originalZ, boolean mask) {
		float centerX = region.centerX;
		float centerZ = region.centerZ;
		if (this.continental != null) {
			ContinentalClimate.Place place = this.continental.at(region.cellX, region.cellZ, centerX, centerZ);
			if (mask) {
				cell.biomeRegionEdge = this.edgeValue(region.edgeDistance, region.edgeDistance2);
				this.modifyTerrain(cell, place.continentEdge());
			}
			// Its warmth is that of the place at every height. The biomes are chosen by it, and would follow the contour lines otherwise.
			place.write(cell);
			return;
		}
		cell.biomeRegionId = this.cellValue(this.seed , region.cellX, region.cellZ);
		cell.regionMoisture = this.moisture.compute(centerX, centerZ, 0);
		cell.regionTemperature = this.temperature.compute(centerX, centerZ, 0);
		cell.macroBiomeId = this.macroBiomeNoise.compute(centerX, centerZ, 0);
		float continentEdge = this.landValue(region);
		if (mask) {
			cell.biomeRegionEdge = this.edgeValue(region.edgeDistance, region.edgeDistance2);
			this.modifyTerrain(cell, continentEdge);
		}
		cell.regionMoisture = modifyMoisture(cell.regionMoisture, continentEdge);

		cell.biome = BiomeType.get(cell.regionTemperature, cell.regionMoisture);
		cell.regionTemperature = this.modifyTemp(cell.height, cell.regionTemperature, originalX, originalZ);

        cell.temperature = cell.biome.getTemperature(cell.biomeRegionId);
        cell.moisture = cell.biome.getMoisture(cell.biomeRegionId);

		if (cell.terrain != null && cell.terrain.getCategory() == TerrainCategory.HIGHLAND) {
			float mtnFreqX = cell.terrainRegionCenterX * this.biomeFreq;
			float mtnFreqZ = cell.terrainRegionCenterZ * this.biomeFreq;

			float mtnTemp = this.temperature.compute(mtnFreqX, mtnFreqZ, 0);
			float mtnMoist = this.moisture.compute(mtnFreqX, mtnFreqZ, 0);
			cell.biome = BiomeType.get(mtnTemp, mtnMoist);
			cell.temperature = cell.biome.getTemperature(cell.biomeRegionId);
			cell.moisture = cell.biome.getMoisture(cell.biomeRegionId);
		}

		if (cell.terrain == TerrainType.ISLAND_BEACH) {
			cell.biome = BiomeType.SAVANNA;
			cell.temperature = Temperature.LEVEL_3.mid();
			cell.moisture = Humidity.LEVEL_1.mid();
		} else if (cell.terrain == TerrainType.ISLAND || cell.terrain == TerrainType.ISLAND_MOUNTAINS) {
			float islTemp = this.temperature.compute(centerX, centerZ, 0);
			float islMoist = this.moisture.compute(centerX, centerZ, 0);
			cell.biome = BiomeType.get(islTemp, islMoist);
			cell.temperature = cell.biome.getTemperature(cell.biomeRegionId);
			cell.moisture = cell.biome.getMoisture(cell.biomeRegionId);
		}
	}

	private float modifyTemp(float height, float temp, float x, float z) {
		if (height > 0.75F) {
			return Math.max(0.0F, temp - 0.05F);
		}
		if (height > 0.45F) {
			float delta = (height - 0.45F) / 0.3F;
			return Math.max(0.0F, temp - delta * 0.05F);
		}
		height = Math.max(this.levels.ground, height);
		if (height >= this.levels.ground) {
			float delta = 1.0F - (height - this.levels.ground) / (0.45F - this.levels.ground);
			return Math.min(1.0F, temp + delta * 0.05F);
		}
		return temp;
	}

	static float modifyMoisture(float moisture, float continentEdge) {
		float limit = 0.75F;
		float range = 1.0F - limit;
		if (continentEdge < limit) {
			float alpha = (limit - continentEdge) / range;
			float multiplier = 1.0F + alpha * range;
			return NoiseUtil.clamp(moisture * multiplier, 0.0F, 1.0F);
		} else {
			float alpha = (continentEdge - limit) / range;
			float multiplier = 1.0F - alpha * range;
			return moisture *= multiplier;
		}
	}

	private static boolean canBecomeCoast(Terrain terrain) {
		return terrain.isOverground() && !terrain.overridesCoast()
			&& terrain != TerrainType.ISLAND && terrain != TerrainType.ISLAND_BEACH && terrain != TerrainType.ISLAND_MOUNTAINS;
	}

	private void modifyTerrain(Cell cell, float continentEdge) {
		if (canBecomeCoast(cell.terrain) && continentEdge <= this.controlPoints.coastMarker()) {
			cell.terrain = TerrainType.COAST;
		}
	}

	private float cellValue(int seed, int cellX, int cellY) {
		float value = NoiseUtil.valCoord2D(seed, cellX, cellY);
		return NoiseUtil.map(value, -1.0F, 1.0F, 2.0F);
	}

	private float edgeValue(float distance, float distance2) {
		EdgeFunction edge = EdgeFunction.DISTANCE_2_DIV;
		float value = edge.apply(distance, distance2);
		value = 1.0F - NoiseUtil.map(value, edge.min(), edge.max(), edge.range());
		return value;
	}
}
