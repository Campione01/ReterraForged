package raccoonman.reterraforged.world.worldgen.densityfunction;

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
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainCategory;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.fakewater.FakeWaterBiomeTarget;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

public record CellSampler(Supplier<WorldLookup> deferredLookup, Field field) implements MarkerFunction.Mapped, RTFCellFunction {
	// Vanilla ranges include both endpoints. A tie lets the previous R-tree hit decide the biome.
	private static final float DEEP_OCEAN_MAX = Climate.unquantizeCoord(Climate.quantizeCoord(Continentalness.DEEP_OCEAN.max()) - 1);
	private static final float SHALLOW_OCEAN_MIN = Climate.unquantizeCoord(Climate.quantizeCoord(Continentalness.OCEAN.min()) + 1);
	private static final ThreadLocal<Cache2d> CELL = ThreadLocal.withInitial(Cache2d::new);

	/**
	 * C2ME's density-function compiler interns equivalent sampler nodes. The lookup supplier is runtime context,
	 * not part of the density function's semantic identity; samplers for the same climate field are equivalent.
	 */
	@Override
	public boolean equals(Object other) {
		return other instanceof CellSampler sampler && this.field == sampler.field;
	}

	@Override
	public int hashCode() {
		return this.field.hashCode();
	}

	@Override
	public CellSampler rtf$unwrap() {
		return this;
	}
	
	public static void clearThreadLocalCache() {
		CELL.remove();
		PointCellCache.clear();
	}
	
	@Override
	public double compute(FunctionContext ctx) {
		WorldLookup worldLookup = this.deferredLookup.get();
		if(worldLookup == null) {
			return 0.0D;
		}
		Cell cell = raccoonman.reterraforged.config.WorldgenOptions.pointCache()
			? PointCellCache.get(worldLookup, ctx.blockX(), ctx.blockZ(), true) : null;
		if (cell == null) cell = CELL.get().getAndUpdate(worldLookup, ctx.blockX(), ctx.blockZ(), true);
		return this.field.read(cell, worldLookup.getHeightmap());
	}

	@Override
	public double minValue() {
		return switch (this.field) {
			case TEMPERATURE, MOISTURE, EROSION, WEIRDNESS -> -1.0F;
			case CONTINENT -> Continentalness.MUSHROOM_FIELDS.min();
			default -> 0.0F;
		};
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
		private final Cell cell = new Cell.BiomeSample();
		
		public Cell getAndUpdate(WorldLookup lookup, int blockX, int blockZ, boolean sampleClimate) {
			blockX = QuartPos.toBlock(QuartPos.fromBlock(blockX));
			blockZ = QuartPos.toBlock(QuartPos.fromBlock(blockZ));
			
			long packedPos = PosUtil.pack(blockX, blockZ);
			Object lookupIdentity = lookup.cacheIdentity();
			if(this.lastPos != packedPos || this.lastLookupIdentity != lookupIdentity) {
				lookup.applyCell(this.cell.reset(), blockX, blockZ, this.loadsTiles(), sampleClimate);
				lookup.getHeightmap().fakeWaterBiomeResolver().apply(this.cell);
				this.lastPos = packedPos;
				this.lastLookupIdentity = lookupIdentity;
				if (this.cell.fakeWaterBiome.isRiver()) {
					this.cell.erosion = Erosion.LEVEL_6.mid();
					this.cell.weirdness = Weirdness.VALLEY.mid();
				} else if (this.cell.fakeWaterBiome.isOcean()) {
					this.cell.erosion = Erosion.LEVEL_3.mid();
					this.cell.weirdness = Weirdness.VALLEY.mid();
				}
			}
			return this.cell;
		}

		/** Whether a cell's tile is generated when it is not cached; the world's samplers read the uncached path instead. */
		protected boolean loadsTiles() {
			return false;
		}
	}
	
	public class CacheChunk implements MarkerFunction.Mapped {
		@Nullable
		private Tile.Chunk chunk;
		private Cache2d cache2d;
		private int chunkX, chunkZ;
		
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
			int chunkX = SectionPos.blockToSectionCoord(blockX);
			int chunkZ = SectionPos.blockToSectionCoord(blockZ);
			WorldLookup worldLookup = CellSampler.this.deferredLookup.get();
			if(worldLookup == null) {
				return 0.0D;
			}
			Cell cell = (this.chunk != null && this.chunkX == chunkX && this.chunkZ == chunkZ) ? 
				this.chunk.getCell(blockX, blockZ) :
				this.cache2d.getAndUpdate(worldLookup, blockX, blockZ, true);
			return CellSampler.this.field.read(cell, worldLookup.getHeightmap());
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

				// Filters can move the shoreline after terrain selection. A carved freshwater bed
				// below sea level is not open ocean, even when a narrow channel kept its land tag.
				boolean ocean = cell.terrain.isDeepOcean() || cell.terrain.isShallowOcean();
				boolean shore = cell.terrain.isCoast() || cell.terrain.getCategory() == TerrainCategory.ISLAND;
				if ((ocean || shore) && cell.height <= levels.water && !FluvialLandform.holdsWater(cell.fluvialLandform)) {
					if (cell.terrain.isDeepOcean()) {
						if (deepOcean <= 0.0F) return Continentalness.DEEP_OCEAN.mid();
						float alpha = NoiseUtil.clamp(cell.continentEdge / deepOcean, 0.0F, 1.0F);
						return Math.min(DEEP_OCEAN_MAX, NoiseUtil.lerp(Continentalness.DEEP_OCEAN.min() + 0.05F, Continentalness.DEEP_OCEAN.max(), alpha));
					}
					if (shallowOcean <= deepOcean) return Continentalness.OCEAN.mid();
					float edge = NoiseUtil.clamp(cell.continentEdge, deepOcean, shallowOcean);
					float alpha = NoiseUtil.lerp(edge, deepOcean, shallowOcean, 0.0F, 0.98F);
					return Math.max(SHALLOW_OCEAN_MIN, NoiseUtil.lerp(Continentalness.OCEAN.min(), Continentalness.OCEAN.max(), alpha));
				}
				if (cell.terrain == TerrainType.MUSHROOM_FIELDS) {
					return Continentalness.MUSHROOM_FIELDS.mid();
				}
				if (ocean || cell.terrain == TerrainType.ISLAND_BEACH) {
					return Continentalness.COAST.mid();
				}
				if (cell.terrain.getDelegate() == TerrainCategory.BEACH && cell.height + cell.beachNoise < levels.water(5)) {
					if (beach <= shallowOcean) return Continentalness.COAST.mid();
					float alpha = NoiseUtil.clamp(cell.continentEdge, shallowOcean, beach);
					alpha = NoiseUtil.lerp(alpha, shallowOcean, beach, 0.0F, 1.0F);
					return NoiseUtil.lerp(-0.185F, Continentalness.COAST.max(), alpha);
				}

				if (inland <= beach) return Continentalness.NEAR_INLAND.mid();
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
				// Use the low coast slice, leaving snowy, ordinary and hot beaches to multi-noise.
				if (cell.height > heightmap.levels().water && !cell.erosionMask && !FluvialLandform.holdsWater(cell.fluvialLandform)
						&& (cell.terrain == TerrainType.ISLAND_BEACH || cell.terrain == TerrainType.BEACH
							|| cell.terrain.isShallowOcean() || cell.terrain.isDeepOcean())) {
					return -0.15F;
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
				return cell.temperature;
			}
		},
		MOISTURE("moisture") {
			
			@Override
			public float read(Cell cell, Heightmap heightmap) {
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
