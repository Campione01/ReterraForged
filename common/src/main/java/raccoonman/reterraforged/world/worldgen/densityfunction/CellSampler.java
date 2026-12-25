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
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Humidity;
import raccoonman.reterraforged.world.worldgen.biome.Temperature;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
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
		return 0.0F;
	}

	@Override
	public double maxValue() {
		return 1.0F;
	}

	private static FakeWaterBiomeTarget refreshFakeWaterBiome(Cell cell, Heightmap heightmap) {
		heightmap.fakeWaterBiomeResolver().apply(cell);
		return cell.fakeWaterBiome;
	}

	public static class Cache2d {
		private long lastPos = Long.MAX_VALUE;
		private Object lastLookupIdentity;
		private boolean lastLoad;
		private boolean lastClimate;
		/** Whether a tile gave the cell when it was read last. */
		boolean fromTile;
		private final Cell cell = new Cell.BiomeSample();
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
			if(lookupIdentity == null || this.lastPos != packedPos || this.lastLookupIdentity != lookupIdentity
					|| this.lastLoad != load || this.lastClimate != sampleClimate) {
				// A deferred search can unwind after resetting this shared cell.
				this.lastLookupIdentity = null;
				this.fromTile = lookup.applyCell(this.cell.reset(), blockX, blockZ, load, sampleClimate);
				lookup.getHeightmap().fakeWaterBiomeResolver().apply(this.cell);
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
					this.cell.temperature = Temperature.LEVEL_3.mid();
					this.cell.moisture = Humidity.LEVEL_1.mid();
				}
				this.lastPos = packedPos;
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
				columns[column] = value = field.read(this.chunk.sample(field, blockX, blockZ, this.cell), heightmap);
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
			return fromTile ? this.keep(worldLookup, blockX, blockZ, value) : value;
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
			
			//TODO move this somewhere else
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				Levels levels = heightmap.levels();
				ControlPoints controlPoints = heightmap.controlPoints();
				
				float deepOcean = controlPoints.deepOcean;
				float shallowOcean = controlPoints.shallowOcean;
				float beach = controlPoints.beach;
				float coast = controlPoints.coast;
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
				
				if(cell.terrain.isDeepOcean()) {
					float alpha = NoiseUtil.clamp(cell.continentEdge, 0.0F, deepOcean);
					alpha = NoiseUtil.lerp(alpha, 0.0F, deepOcean, 0.0F, 1.0F);
					return NoiseUtil.lerp(Continentalness.DEEP_OCEAN.min() + 0.05F, Continentalness.DEEP_OCEAN.max(), alpha);					
				}
				
				if(cell.terrain.isShallowOcean()) {
					float alpha = NoiseUtil.clamp(cell.continentEdge, deepOcean, shallowOcean);
					alpha = NoiseUtil.lerp(alpha, deepOcean, shallowOcean, 0.0F, 0.98F);
					return NoiseUtil.lerp(Continentalness.OCEAN.min(), Continentalness.OCEAN.max(), alpha);
				}
				
				if(cell.terrain == TerrainType.ISLAND_BEACH) {
					float alpha = NoiseUtil.clamp(cell.continentEdge, shallowOcean, beach);
					alpha = NoiseUtil.lerp(alpha, shallowOcean, beach, 0.0F, 1.0F);
					return NoiseUtil.lerp(Continentalness.COAST.min(), Continentalness.COAST.min() + (Continentalness.COAST.max() - Continentalness.COAST.min()) * 0.3F, alpha);
				}
				
				if(cell.terrain.getDelegate() == TerrainCategory.BEACH && cell.height + cell.beachNoise < levels.water(5)) {
					float alpha = NoiseUtil.clamp(cell.continentEdge, shallowOcean, beach);
					alpha = NoiseUtil.lerp(alpha, shallowOcean, beach, 0.0F, 1.0F);
					return NoiseUtil.lerp(Continentalness.COAST.min(), Continentalness.COAST.max(), alpha);
				}
			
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
				if(cell.terrain == TerrainType.ISLAND_BEACH) {
					return Temperature.LEVEL_3.mid();
				}
				return cell.temperature;
			}
		},
		MOISTURE("moisture") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
				if(cell.terrain == TerrainType.ISLAND_BEACH) {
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
