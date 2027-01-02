package raccoonman.reterraforged.world.worldgen.densityfunction;

import java.util.Arrays;
import java.util.function.Supplier;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.KeyDispatchCodec;
import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeGround;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeTrials;
import raccoonman.reterraforged.world.worldgen.biome.territory.Formation;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeTarget;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

public record CellSampler(Supplier<WorldLookup> deferredLookup, Field field) implements MarkerFunction.Mapped {
	static volatile long renderThread;

	public static void renderFrame() {
		renderThread = Thread.currentThread().threadId();
	}

	public static boolean onRenderThread() {
		return Thread.currentThread().threadId() == renderThread;
	}

	// Adjacent climate ranges include their shared endpoint. A tie depends on the search tree's last hit.
	private static final float DEEP_OCEAN_MAX = Climate.unquantizeCoord(Climate.quantizeCoord(Continentalness.DEEP_OCEAN.max()) - 1);
	private static final float SHALLOW_OCEAN_MIN = Climate.unquantizeCoord(Climate.quantizeCoord(Continentalness.OCEAN.min()) + 1);
	private static final float COAST_MAX = Climate.unquantizeCoord(Climate.quantizeCoord(Continentalness.NEAR_INLAND.min()) - 1);

	/** @deprecated Direct samples no longer keep a shared thread-local cell. */
	@Deprecated
	public static void clearThreadLocalCache() {
	}
	
	@Override
	public double compute(FunctionContext ctx) {
		WorldLookup worldLookup = this.deferredLookup.get();
		if(worldLookup == null) {
			return 0.0D;
		}
		CellSamples samples = worldLookup.samples();
		if (samples == null) {
			return this.field.read(HydrologySearch.columnCell(worldLookup, ctx.blockX(), ctx.blockZ()), worldLookup.getHeightmap());
		}
		return samples.read(this.field, worldLookup, ctx.blockX(), ctx.blockZ());
	}

	@Override
	public double minValue() {
		return this.field == Field.FORMATION ? Formation.DELTA : 0.0F;
	}

	@Override
	public double maxValue() {
		return this.field == Field.FORMATION ? Formation.MAX : 1.0F;
	}

	public BiomeGround at(int x, int z) {
		WorldLookup lookup = this.deferredLookup.get();
		if (lookup == null) return BiomeGround.UNCHANGED;
		CellSamples samples = lookup.samples();
		return samples == null ? lookup.biomeGround(HydrologySearch.columnCell(lookup, x, z), x, z) : samples.ground(lookup, x, z);
	}

	/** The cells that a function reads, also where it was mapped for a chunk; null for one that is no field of a cell. */
	@Nullable
	public static CellSampler of(DensityFunction function) {
		return function instanceof CacheChunk chunk ? chunk.cells() : function instanceof CellSampler cells ? cells : null;
	}

	/** Another number than before once a tile came or went with which a direct question can get another answer in the same place. */
	public int tileChanges() {
		WorldLookup worldLookup = this.deferredLookup.get();
		CellSamples samples = worldLookup == null ? null : worldLookup.samples();
		return samples == null ? 0 : samples.tileChanges();
	}

	private static FakeWaterBiomeTarget refreshFakeWaterBiome(Cell cell, Heightmap heightmap) {
		heightmap.fakeWaterBiomeResolver().apply(cell);
		return cell.fakeWaterBiome;
	}

	private static boolean lowCoast(Cell cell, Levels levels) {
		return levels.coastalColumns && cell.terrain.isCoast() && cell.height + cell.beachNoise < levels.water(5)
			&& !FluvialLandform.holdsWater(cell.fluvialLandform) && cell.fluvialLandform != FluvialLandform.SEA;
	}

	/** Only a shore whose relief changes the beach decision needs a separate climate sample. */
	private static final class Shore extends Cell {
		final boolean coastal;

		Shore(Cell cell, boolean coastal) {
			this.copyFrom(cell);
			this.coastal = coastal;
		}

		static Cell sample(Cell cell, Heightmap map, int x, int z) {
			boolean beach = cell.continentEdge < map.controlPoints().beach;
			// Only the first three erosion intervals can turn a beach into stony shore.
			boolean rocky = Climate.quantizeCoord(cell.erosion) <= Climate.quantizeCoord(Erosion.LEVEL_2.max());
			boolean coastal = !cell.fluvialMouthWater() && (rocky ? cliff(map, x, z) : beach);
			return coastal == beach ? cell : new Shore(cell, coastal);
		}

		// The tile's gradient includes drops into water and the search point has none. Both have
		// the same original ground. Look for a rise steeper than 1:1 within one quart on land.
		private static boolean cliff(Heightmap map, int x, int z) {
			int reach = QuartPos.toBlock(1);
			var ground = new Cell.GeometrySample();
			int foot = Math.max(map.levels().waterY, height(map, ground, x, z));
			return height(map, ground, x - reach, z) > foot + reach || height(map, ground, x + reach, z) > foot + reach
				|| height(map, ground, x, z - reach) > foot + reach || height(map, ground, x, z + reach) > foot + reach;
		}

		private static int height(Heightmap map, Cell ground, int x, int z) {
			map.applyTerrainAboveWater(ground.reset(), x, z);
			return map.levels().scale(ground.height);
		}
	}

	public static class Cache2d {
		private long lastPos = Long.MAX_VALUE;
		private Object lastLookupIdentity;
		private int lastTileChanges;
		private boolean lastLoad;
		private boolean lastClimate;
		/** Whether a tile gave the cell when it was read last. */
		boolean fromTile;
		private final Cell source = new Cell.BiomeSample();
		private Cell cell = this.source;
		@Nullable
		private ChunkValues chunkValues;
		
		public Cell getAndUpdate(WorldLookup lookup, int blockX, int blockZ, boolean sampleClimate) {
			return this.sampleQuart(lookup, blockX, blockZ, sampleClimate, this.loadsTiles());
		}

		Cell sampleQuart(WorldLookup lookup, int blockX, int blockZ, boolean sampleClimate, boolean load) {
			blockX = QuartPos.toBlock(QuartPos.fromBlock(blockX));
			blockZ = QuartPos.toBlock(QuartPos.fromBlock(blockZ));
			return this.sampleBlock(lookup, blockX, blockZ, sampleClimate, load);
		}

		private Cell sampleBlock(WorldLookup lookup, int blockX, int blockZ, boolean sampleClimate, boolean load) {
			long packedPos = PosUtil.pack(blockX, blockZ);
			// A search must recheck its deadline and lazy owner, even at the same position.
			// Never reuse or publish a search sample across the boundary with generation.
			Object lookupIdentity = lookup.inBoundedSearch() ? null : lookup.cacheIdentity();
			int tileChanges = load || lookupIdentity == null ? 0 : lookup.tileChanges();
			if(lookupIdentity == null || this.lastPos != packedPos || this.lastLookupIdentity != lookupIdentity
					|| this.lastLoad != load || this.lastClimate != sampleClimate || this.lastTileChanges != tileChanges) {
				if (lookupIdentity != null && onRenderThread()) return lookup.renderCell(blockX, blockZ);
				// A deferred search can unwind after resetting this shared cell.
				this.lastLookupIdentity = null;
				this.cell = this.source.reset();
				this.fromTile = lookup.applyCell(this.cell, blockX, blockZ, load, sampleClimate);
				Heightmap map = lookup.getHeightmap();
				if (lowCoast(this.cell, map.levels())) this.cell = Shore.sample(this.cell, map, blockX, blockZ);
				map.fakeWaterBiomeResolver().apply(this.cell);
				if (this.cell.fakeWaterBiome.isRiver()) {
					this.cell.erosion = Erosion.LEVEL_6.mid();
					this.cell.weirdness = Weirdness.VALLEY.mid();
				} else if (this.cell.fakeWaterBiome.isOcean()) {
					this.cell.erosion = Erosion.LEVEL_3.mid();
					this.cell.weirdness = Weirdness.VALLEY.mid();
				}
				if (this.cell.terrain == TerrainType.ISLAND_BEACH) {
					this.cell.erosion = Erosion.LEVEL_4.mid();
					this.cell.weirdness = Weirdness.MID_SLICE_NORMAL_DESCENDING.mid();
					if (lookup.getHeightmap().climate().fixesIslandBeaches()) {
						this.cell.temperature = Temperature.LEVEL_3.mid();
						this.cell.moisture = Humidity.LEVEL_1.mid();
					}
				}
				this.lastPos = packedPos;
				this.lastTileChanges = tileChanges;
				this.lastLoad = load;
				this.lastClimate = sampleClimate;
				this.lastLookupIdentity = lookupIdentity;
			}
			return this.cell;
		}

		private ChunkValues chunkValues(Tile.Chunk chunk) {
			ChunkValues values = this.chunkValues;
			if (values == null || values.chunk != chunk) {
				this.chunkValues = values = new ChunkValues(chunk);
			}
			return values;
		}

		/** Explicit tile-backed climate reads stay accurate even with filteredSamplers disabled. */
		protected boolean loadsTiles() {
			return false;
		}
	}
	
	/**
	 * What the samplers of a NoiseChunk have read in its own chunk so far. The tile does not change, and noise asks for the height in every
	 * block and biomes for the climate in every quart, so each column is worked out once.
	 */
	private static final class ChunkValues {
		private static final int FIELDS = Field.values().length;
		private final Tile.Chunk chunk;
		/** By field and column, NaN where nothing was read yet. */
		private final float[][] read = new float[FIELDS][];
		private final Cell cell = new Cell();

		private ChunkValues(Tile.Chunk chunk) {
			this.chunk = chunk;
		}

		private static int column(int blockX, int blockZ) {
			return (blockZ & 15) << 4 | blockX & 15;
		}

		private float[] columns(Field field) {
			float[] columns = this.read[field.ordinal()];
			if (columns == null) {
				this.read[field.ordinal()] = columns = new float[16 * 16];
				Arrays.fill(columns, Float.NaN);
			}
			return columns;
		}

		private float read(Field field, int blockX, int blockZ, Heightmap heightmap) {
			float[] columns = this.columns(field);
			int column = column(blockX, blockZ);
			float value = columns[column];
			if (Float.isNaN(value)) {
				Cell sample = this.chunk.sample(field, blockX, blockZ, this.cell);
				if (field == Field.CONTINENT && lowCoast(sample, heightmap.levels())) {
					// A packed continent sample omits erosion and the water flags.
					if (sample == this.cell) this.chunk.read(blockX, blockZ, sample);
					sample = Shore.sample(sample, heightmap, blockX, blockZ);
				}
				columns[column] = value = field.read(sample, heightmap);
			}
			return value;
		}
	}

	public class CacheChunk implements MarkerFunction.Mapped {
		@Nullable
		private Tile.Chunk chunk;
		private Cache2d cache2d;
		private int chunkX, chunkZ;
		/** This field's columns of {@link ChunkValues}, null before the first read in the own chunk. */
		@Nullable
		private float[] columns;
		/** The value of the last column beside the own chunk that a tile gave: noise and aquifers read one from bottom to top. */
		private double kept;
		private int keptX, keptZ;
		/** {@link WorldLookup#cacheIdentity} of the lookup that gave the kept value, null before the first one. */
		@Nullable
		private Object keptLookupIdentity;

		public CacheChunk(@Nullable Tile.Chunk chunk, @Nullable Cache2d cache2d, int chunkX, int chunkZ) {
			this.chunk = chunk;
			this.cache2d = cache2d != null ? cache2d : new Cache2d();
			this.chunkX = chunkX;
			this.chunkZ = chunkZ;
		}

		private CellSampler cells() {
			return CellSampler.this;
		}

		public BiomeGround at(int x, int z) {
			WorldLookup lookup = CellSampler.this.deferredLookup.get();
			if (lookup == null) return BiomeGround.UNCHANGED;
			BiomeTrials rules = lookup.getHeightmap().levels().biomeRules;
			if (!rules.active()) return BiomeGround.UNCHANGED;
			if (lookup.inBoundedSearch()) return CellSampler.this.at(x, z);
			if (this.chunk != null && this.chunkX == SectionPos.blockToSectionCoord(x) && this.chunkZ == SectionPos.blockToSectionCoord(z)) {
				int site = rules.sites() ? this.chunk.site(x, z) : -1;
				if (site >= 0 && (!rules.borders() || site != 0)) return BiomeGround.site(site);
				Cell cell = this.cache2d.chunkValues(this.chunk).cell;
				this.chunk.read(x, z, cell);
				return lookup.biomeGround(cell, x, z);
			}
			boolean load = this.cache2d.loadsTiles() || lookup.requiresSamplerTile(this.chunk != null);
			return lookup.biomeGround(this.cache2d.sampleQuart(lookup, x, z, false, load), x, z);
		}

		@Override
		public double compute(FunctionContext ctx) {
			int blockX = ctx.blockX();
			int blockZ = ctx.blockZ();
			WorldLookup worldLookup = CellSampler.this.deferredLookup.get();
			if(worldLookup == null) {
				return 0.0D;
			}
			// Also for a value that was read before: this refuses a dimension whose landscape is gone.
			Heightmap heightmap = worldLookup.getHeightmap();
			// Asked at every read: a search can begin and end between two reads of one column.
			boolean searching = worldLookup.inBoundedSearch();
			boolean chunkBound = this.chunk != null && !searching;
			if (chunkBound) {
				if (this.chunkX == SectionPos.blockToSectionCoord(blockX) && this.chunkZ == SectionPos.blockToSectionCoord(blockZ)) {
					return this.readOwn(blockX, blockZ, heightmap);
				}
				if (this.keptX == blockX && this.keptZ == blockZ && this.keptLookupIdentity == worldLookup.cacheIdentity()) {
					return this.kept;
				}
			}
			CellSamples land = searching ? HydrologySearch.landSamples() : null;
			if (land != null) {
				return land.read(CellSampler.this.field, worldLookup, blockX, blockZ);
			}
			boolean load = this.cache2d.loadsTiles() || worldLookup.requiresSamplerTile(this.chunk != null);
			boolean fromTile = chunkBound && load;
			// Aquifer centres can be off the quart grid. Both chunks must read the same block.
			Cell cell = fromTile
				? this.cache2d.sampleBlock(worldLookup, blockX, blockZ, false, true)
				: this.cache2d.sampleQuart(worldLookup, blockX, blockZ, false, load);
			double value = CellSampler.this.field.read(cell, heightmap);
			// A value read without its tile is not kept: it changes when the tile is there.
			return fromTile && cell == this.cache2d.cell ? this.keep(worldLookup, blockX, blockZ, value) : value;
		}

		private float readOwn(int blockX, int blockZ, Heightmap heightmap) {
			if (this.columns != null) {
				float value = this.columns[ChunkValues.column(blockX, blockZ)];
				if (!Float.isNaN(value)) return value;
			}
			ChunkValues values = this.cache2d.chunkValues(this.chunk);
			this.columns = values.columns(CellSampler.this.field);
			return values.read(CellSampler.this.field, blockX, blockZ, heightmap);
		}

		private double keep(WorldLookup lookup, int blockX, int blockZ, double value) {
			this.keptLookupIdentity = lookup.cacheIdentity();
			this.keptX = blockX;
			this.keptZ = blockZ;
			return this.kept = value;
		}

		@Override
		public double minValue() {
			return CellSampler.this.minValue();
		}

		@Override
		public double maxValue() {
			return CellSampler.this.maxValue();
		}
	}
	
	public record Marker(Field field) implements MarkerFunction {
		public static final MapCodec<Marker> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
			Field.CODEC.fieldOf("field").forGetter(Marker::field)
		).apply(instance, Marker::new));
		
		@Override
		public KeyDispatchDataCodec<Marker> codec() {
			return new KeyDispatchDataCodec<>(CODEC);
		}
	}
	
	public enum Field implements StringRepresentable {
		HEIGHT("height") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.height;
			}
		},
		CONTINENT("continent") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				Levels levels = heightmap.levels();
				ControlPoints controlPoints = heightmap.controlPoints();
				
				float deepOcean = controlPoints.deepOcean;
				float shallowOcean = controlPoints.shallowOcean;
				float beach = controlPoints.beach;
				float inland = controlPoints.inland;
				
				FakeWaterBiomeTarget fakeWaterBiome = refreshFakeWaterBiome(cell, heightmap);
				if (fakeWaterBiome.isRiver()) {
					return Continentalness.NEAR_INLAND.mid();
				}
				if (fakeWaterBiome.isOcean()) {
					return Continentalness.OCEAN.mid();
				}
				
				if(cell.terrain == TerrainType.MUSHROOM_FIELDS) {
					return Continentalness.MUSHROOM_FIELDS.mid();
				}
				
				if (levels.coastByWaterLine && cell.height > levels.water && (cell.terrain.isDeepOcean() || cell.terrain.isShallowOcean())
						&& !FluvialLandform.holdsWater(cell.fluvialLandform)) {
					return Continentalness.COAST.mid();
				}

				if(cell.terrain.isDeepOcean()) {
					if (deepOcean == 0.0F) return Continentalness.DEEP_OCEAN.mid();
					float alpha = NoiseUtil.clamp(cell.continentEdge, 0.0F, deepOcean);
					alpha = NoiseUtil.lerp(alpha, 0.0F, deepOcean, 0.0F, 1.0F);
					float value = NoiseUtil.lerp(Continentalness.DEEP_OCEAN.min() + 0.05F, Continentalness.DEEP_OCEAN.max(), alpha);
					return levels.coastByWaterLine ? Math.min(DEEP_OCEAN_MAX, value) : value;
				}
				
				if(cell.terrain.isShallowOcean()) {
					if (shallowOcean == deepOcean) return Continentalness.OCEAN.mid();
					float alpha = NoiseUtil.clamp(cell.continentEdge, deepOcean, shallowOcean);
					alpha = NoiseUtil.lerp(alpha, deepOcean, shallowOcean, 0.0F, 0.98F);
					float value = NoiseUtil.lerp(Continentalness.OCEAN.min(), Continentalness.OCEAN.max(), alpha);
					return levels.coastByWaterLine ? Math.max(SHALLOW_OCEAN_MIN, value) : value;
				}
				
				if(cell.terrain == TerrainType.ISLAND_BEACH) {
					if (beach == shallowOcean) return Continentalness.COAST.mid();
					float alpha = NoiseUtil.clamp(cell.continentEdge, shallowOcean, beach);
					alpha = NoiseUtil.lerp(alpha, shallowOcean, beach, 0.0F, 1.0F);
					return NoiseUtil.lerp(Continentalness.COAST.min(), Continentalness.COAST.min() + (Continentalness.COAST.max() - Continentalness.COAST.min()) * 0.3F, alpha);
				}
				
				// A point and BeachDetect can disagree on the tag. Use the beach transition in both.
				boolean shore = levels.coastalColumns
					? lowCoast(cell, levels) && (cell instanceof Shore column ? column.coastal : cell.continentEdge < beach)
					: cell.terrain.getDelegate() == TerrainCategory.BEACH && cell.height + cell.beachNoise < levels.water(5);
				if (shore) {
					if (beach == shallowOcean) return Continentalness.COAST.mid();
					float alpha = NoiseUtil.clamp(cell.continentEdge, shallowOcean, beach);
					alpha = NoiseUtil.lerp(alpha, shallowOcean, beach, 0.0F, 1.0F);
					float value = NoiseUtil.lerp(Continentalness.COAST.min(), Continentalness.COAST.max(), alpha);
					return levels.coastalColumns ? Math.min(COAST_MAX, value) : value;
				}
			
				if (inland == beach) return Continentalness.NEAR_INLAND.mid();
				float alpha = NoiseUtil.clamp(cell.continentEdge, beach, inland);
				alpha = NoiseUtil.lerp(alpha, beach, inland, 0.0F, 1.0F);
				return NoiseUtil.lerp(Continentalness.NEAR_INLAND.mid(), Continentalness.FAR_INLAND.max(), alpha);
			}
		},
		EROSION("erosion") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				FakeWaterBiomeTarget fakeWaterBiome = refreshFakeWaterBiome(cell, heightmap);
				if(fakeWaterBiome.isRiver()) {
					return Erosion.LEVEL_6.mid();
				}
				if(fakeWaterBiome.isOcean()) {
					return Erosion.LEVEL_3.mid();
				}
				if(cell.terrain == TerrainType.ISLAND_BEACH) {
					return Erosion.LEVEL_4.mid();
				}
				return cell.erosion;
			}
		},
		WEIRDNESS("weirdness") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				FakeWaterBiomeTarget fakeWaterBiome = refreshFakeWaterBiome(cell, heightmap);
				if(fakeWaterBiome.isRiver() || fakeWaterBiome.isOcean()) {
					return Weirdness.VALLEY.mid();
				}
				if(cell.terrain == TerrainType.ISLAND_BEACH) {
					return Weirdness.MID_SLICE_NORMAL_DESCENDING.mid();
				}
				return cell.weirdness;
			}
		},
		BIOME_REGION("biome_region") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.biomeRegionId;
			}
		},
		TEMPERATURE("temperature") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				if(cell.terrain == TerrainType.ISLAND_BEACH && heightmap.climate().fixesIslandBeaches()) {
					return Temperature.LEVEL_3.mid();
				}
				return cell.temperature;
			}
		},
		MOISTURE("moisture") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				if(cell.terrain == TerrainType.ISLAND_BEACH && heightmap.climate().fixesIslandBeaches()) {
					return Humidity.LEVEL_1.mid();
				}
				return cell.moisture;
			}
		},
		GRADIENT("gradient") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.gradient;
			}
		},
		HEIGHT_EROSION("height_erosion") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.heightErosion;
			}
		},
		SEDIMENT("sediment") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.sediment;
			}
		},
		/** The number of the territory, from 0 to 1. It comes first of the fields that are read only where RTF manages the biomes, see {@link CellSamples}. */
		TERRITORY("territory") {

			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.macroBiomeId;
			}
		},
		/** The height of the land: that of the ground, and where water covers the column that of its banks. */
		LAND("land") {

			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return cell.fluvialWaterLevel > 0.0F ? Math.max(cell.height, FluvialMarks.bank(cell.fluvialWaterLevel, heightmap.levels())) : cell.height;
			}
		},
		/** See {@link Formation}. */
		FORMATION("formation") {

			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return Formation.of(cell, heightmap);
			}
		},
		/** See {@link raccoonman.reterraforged.world.worldgen.cell.climate.Climate#placeInBelt}. */
		WARMTH("warmth") {

			@Override
			public float read(Cell cell, Heightmap heightmap) {
				return raccoonman.reterraforged.world.worldgen.cell.climate.Climate.placeInBelt(cell);
			}
		};

		public static final Codec<Field> CODEC = StringRepresentable.fromEnum(Field::values);
		
		private String name;
		
		private Field(String name) {
			this.name = name;
		}
		
		@Override
		public String getSerializedName() {
			return this.name;
		}
		
		public abstract float read(Cell cell, Heightmap heightmap);
	}
}
