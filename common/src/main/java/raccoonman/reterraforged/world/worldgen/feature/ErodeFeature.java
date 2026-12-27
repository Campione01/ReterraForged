package raccoonman.reterraforged.world.worldgen.feature;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import raccoonman.reterraforged.data.worldgen.preset.settings.SurfaceSettings;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.feature.ErodeFeature.Config;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

public class ErodeFeature extends Feature<Config> {

	public ErodeFeature(Codec<Config> codec) {
		super(codec);
	}

	@Override
	public boolean place(FeaturePlaceContext<Config> placeContext) {
		WorldGenLevel level = placeContext.level();
		RandomState randomState = level.getLevel().getChunkSource().randomState();
		
		@Nullable
		GeneratorContext generatorContext;
		if((Object) randomState instanceof RTFRandomState rtfRandomState && (generatorContext = rtfRandomState.generatorContext()) != null) {
			ChunkPos chunkPos = new ChunkPos(placeContext.origin());
			int chunkX = chunkPos.x;
			int chunkZ = chunkPos.z;
			ChunkGenerator generator = placeContext.chunkGenerator();
			ChunkAccess chunk = level.getChunk(chunkX, chunkZ);
			Tile.Chunk tileChunk = generatorContext.cache.provideAtChunk(chunkX, chunkZ).getChunkReader(chunkX, chunkZ);
			raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap heightmap = generatorContext.generator.getHeightmap();
			Levels levels = heightmap.levels();
			Noise rand = Noises.white(heightmap.climate().randomSeed(), 1);
			Noise desertErosionVariance = makeDesertErosionVariance(levels);
			BlockPos.MutableBlockPos pos = new MutableBlockPos();
			Config config = placeContext.config();
			SurfaceErosion slope = generatorContext.preset.filters().erosion.isPhacelle()
				? new SurfaceErosion(generatorContext, config) : null;
			SurfaceErosion apron = slope;
			@Nullable
			GeneratorContext fluvial = fluvialContext(generatorContext, chunkPos);
			Cell cell = new Cell();
			for(int x = 0; x < 16; x++) {
				for(int z = 0; z < 16; z++) {
					int worldX = chunkPos.getBlockX(x);
					int worldZ = chunkPos.getBlockZ(z);
					
					tileChunk.read(x, z, cell);
					if (SurfaceErosion.ledge(cell) || (cell.fluvialFlags & Cell.BLUFF) != 0) continue;
					int scaledY = levels.scale(cell.height);
					if (fluvial != null && hasDressedSurface(cell, scaledY, chunk)) continue;
					int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
					Holder<Biome> biome = level.getBiome(pos.set(worldX, surfaceY, worldZ));
					
					pos.set(worldX, surfaceY, worldZ);
					
					boolean scree = SurfaceErosion.apron(cell);
					if (scree && (!generatorContext.preset.miscellaneous().erosionDecorator || biome.is(Biomes.DESERT))) continue;
					if ((slope != null || scree) && SurfaceErosion.snowy(chunk.getBlockState(pos), biome, pos.above())) continue;
					if(biome.is(Biomes.DESERT)) {
						erodeDesert(fluvial, desertErosionVariance, levels, chunk, cell, pos, surfaceY);
						continue;
					}
					
			        if(surfaceY <= scaledY && surfaceY >= generator.getSeaLevel() - 1 && !biome.is(Biomes.WOODED_BADLANDS) && !biome.is(Biomes.BADLANDS)) {
						if (slope != null || scree) {
							if (apron == null) apron = new SurfaceErosion(generatorContext, config);
							BlockState stone = generator instanceof NoiseBasedChunkGenerator noise
								? noise.generatorSettings().value().defaultBlock() : Blocks.STONE.defaultBlockState();
							apron.applyColumn(chunk, cell, pos, pos.above(), chunk.getBlockState(pos), () -> biome, stone);
						} else {
							erodeColumn(config, rand, generator, chunk, cell, pos, surfaceY);
						}
						//remove any foliage that may have generated above
						pos.setY(surfaceY);
						while(!level.getBlockState(pos.setY(pos.getY() + 1)).canSurvive(level, pos)) {
							level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
						}
					}
				}
			}
			return true;
		} else {
			return false;
		}
	}
	
	static boolean hasDressedSurface(Cell cell, int floorY, ChunkAccess chunk) {
		return hasDressedSurface(cell, floorY, chunk.getMinBuildHeight(), chunk.getMaxBuildHeight());
	}

	static boolean hasDressedSurface(Cell cell, int floorY, int minY, int maxYExclusive) {
		var exact = cell.fluvialBlock;
		return exact != null && exact.solidTopY() == floorY
			&& (exact.materialDepth() > 0 || exact.bareBedrock() || !exact.layers().isEmpty() || !exact.faces().isEmpty())
			&& FluvialReader.materialFits(exact, minY, maxYExclusive);
	}

	// TODO expose this to config
	@Deprecated(forRemoval = true)
	private static Noise makeDesertErosionVariance(Levels levels) {
		Noise noise = Noises.perlin(435, 8, 1);
		return Noises.mul(noise, levels.scale(16));
	}
	
	/**
	 * The context to ask for the overlay's water in this chunk, or null: REALISTIC off (no overlay, only this null check) or an
	 * overlay that does not reach the chunk.
	 */
	@Nullable
	public static GeneratorContext fluvialContext(GeneratorContext context, ChunkPos chunkPos) {
		FluvialOverlay overlay = context.fluvialOverlay();
		return overlay != null && overlay.intersects(chunkPos.getMinBlockX(), chunkPos.getMinBlockZ(), chunkPos.getMaxBlockX(), chunkPos.getMaxBlockZ()) ? context : null;
	}

	// The chunk still owns the filtered cell even if its tile has left the cache.
	static boolean desertWetted(GeneratorContext fluvial, Cell cell) {
		return WaterSurfaceResolver.surfaceY(cell, fluvial.levels) != WaterSurfaceResolver.NO_WATER;
	}

	// surfaceY is WORLD_SURFACE_WG, the water top in a wetted column: the crust would cap or plug the overlay's water, so wetted
	// columns are left alone. Check for water only once the crust would be written.
	static void erodeDesert(@Nullable GeneratorContext fluvial, Noise variance, Levels levels, ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos, int surfaceY) {
		float min = levels.ground(10);
		float threshold = levels.ground(40);

        if (cell.gradient < 0.15F) {
            return;
        }

        if (cell.height < min) {
            return;
        }

        float value = cell.height + variance.compute(pos.getX(), pos.getZ(), 0);
        if (cell.gradient > 0.3F || value > threshold) {
            if (fluvial != null && desertWetted(fluvial, cell)) {
                return;
            }
            BlockState state = Blocks.SMOOTH_SANDSTONE.defaultBlockState();

            if (value > threshold) {
                if (cell.gradient > 0.975) {
                    state = Blocks.TERRACOTTA.defaultBlockState();
                } else if (cell.gradient > 0.85) {
                    state = Blocks.BROWN_TERRACOTTA.defaultBlockState();
                } else if (cell.gradient > 0.75) {
                    state = Blocks.ORANGE_TERRACOTTA.defaultBlockState();
                } else if (cell.gradient > 0.65) {
                    state = Blocks.TERRACOTTA.defaultBlockState();
                }
            }

            for (int dy = 0; dy < 4; dy++) {
                chunk.setBlockState(pos.setY(surfaceY - dy), state, false);
            }
        }
	}
	
	private static void erodeColumn(Config config, Noise rand, ChunkGenerator generator, ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos, int surfaceY) {
        if (cell.terrain.isRiver() || cell.terrain.isWetland()) {
            return;
        }

        if (cell.terrain == TerrainType.VOLCANO_PIPE) {
            return;
        }
		
        BlockState top = chunk.getBlockState(pos);
        if(top.is(RTFBlockTags.ERODIBLE)) {
            BlockState material = getMaterial(config, rand, cell, pos, top, generator instanceof NoiseBasedChunkGenerator noiseChunkGenerator ? noiseChunkGenerator.generatorSettings().value().defaultBlock() : Blocks.STONE.defaultBlockState());
            if (material != top) {
                if (material.is(RTFBlockTags.ROCK)) {
                    SurfaceErosion.exposeRock(chunk, pos, surfaceY, null);
                    return;
                }
                SurfaceErosion.layDirt(chunk, pos, surfaceY, top);
            }
            if (SurfaceErosion.dropletScree(config, rand, cell, pos.getX(), pos.getZ())) {
                SurfaceErosion.layScree(chunk, pos, surfaceY, Blocks.GRAVEL.defaultBlockState());
            }
        }
	}

    static BlockState getMaterial(Config config, Noise rand, Cell cell, BlockPos.MutableBlockPos pos, BlockState top, BlockState middle) {
        if (SurfaceErosion.rock(config, rand, cell, pos.getX(), pos.getZ())) {
            return rock(middle);
        }
        return SurfaceErosion.dirt(config, rand, cell, pos.getX(), pos.getZ()) ? ground(top) : top;
    }
    
    private static BlockState rock(BlockState state) {
        if (state.is(RTFBlockTags.ROCK)) {
            return state;
        }
        return Blocks.STONE.defaultBlockState();
    }

    static BlockState ground(BlockState state) {
        if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.MYCELIUM)) {
        	return Blocks.COARSE_DIRT.defaultBlockState();
        }
        if (state.is(BlockTags.BASE_STONE_OVERWORLD)) {
            return Blocks.GRAVEL.defaultBlockState();
        }
        if (state.is(BlockTags.DIRT)) {
            return state;
        }
        if (state.is(Blocks.SAND)) {
        	return Blocks.SMOOTH_SANDSTONE.defaultBlockState();
        }
        if (state.is(Blocks.RED_SAND)) {
        	return Blocks.SMOOTH_RED_SANDSTONE.defaultBlockState();
        }
        return Blocks.COARSE_DIRT.defaultBlockState();
    }

    public record Config(int rockVar, int rockMin, int dirtVar, int dirtMin, float rockSteepness, float dirtSteepness, float screeSteepness, float heightModifier, float slopeModifier, float sedimentModifier, float sedimentNoise, float screeValue) implements FeatureConfiguration {
		public static final Codec<Config> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.INT.fieldOf("rock_var").forGetter(Config::rockVar),
			Codec.INT.fieldOf("rock_min").forGetter(Config::rockMin),
			Codec.INT.fieldOf("dirt_var").forGetter(Config::dirtVar),
			Codec.INT.fieldOf("dirt_min").forGetter(Config::dirtMin),
			Codec.FLOAT.fieldOf("rock_steepness").forGetter(Config::rockSteepness),
			Codec.FLOAT.fieldOf("dirt_steepness").forGetter(Config::dirtSteepness),
			Codec.FLOAT.fieldOf("scree_steepness").forGetter(Config::screeSteepness),
			Codec.FLOAT.fieldOf("height_modifier").forGetter(Config::heightModifier),
			Codec.FLOAT.fieldOf("slope_modifier").forGetter(Config::slopeModifier),
			Codec.FLOAT.fieldOf("sediment_modifier").forGetter(Config::sedimentModifier),
			Codec.FLOAT.fieldOf("sediment_noise").forGetter(Config::sedimentNoise),
			Codec.FLOAT.fieldOf("screeValue").forGetter(Config::screeValue)
		).apply(instance, Config::new));

		/** The values of a preset with the noise and the amount of sediment that TerraForged's erosion had. */
		public static Config of(SurfaceSettings.Erosion erosion) {
			return new Config(erosion.rockVariance, erosion.rockMin, erosion.dirtVariance, erosion.dirtMin, erosion.rockSteepness, erosion.dirtSteepness, erosion.screeSteepness, 6F / 255F, 3F / 255F, 256, 3F / 255F, erosion.screeValue);
		}
	}
}
