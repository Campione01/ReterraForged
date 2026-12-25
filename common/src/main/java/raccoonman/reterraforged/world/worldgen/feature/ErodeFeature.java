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
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.data.worldgen.preset.settings.SurfaceSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.RiverBankProtection;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.feature.ErodeFeature.Config;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFeatureGuard;

public class ErodeFeature extends Feature<Config> {
    static final int SCREE_CLEARANCE = 2;

	public ErodeFeature(Codec<Config> codec) {
		super(codec);
	}

	@Override
	public boolean place(FeaturePlaceContext<Config> placeContext) {
		WorldGenLevel level = placeContext.level();
		RandomState randomState = level.getLevel().getChunkSource().randomState();
		GeneratorContext generatorContext = generatorContext(randomState);
		if(generatorContext != null && generatorContext.cache != null) {
			ChunkPos chunkPos = new ChunkPos(placeContext.origin());
			int chunkX = chunkPos.x;
			int chunkZ = chunkPos.z;
			ChunkGenerator generator = placeContext.chunkGenerator();
			ChunkAccess chunk = level.getChunk(chunkX, chunkZ);
			Tile.Chunk tileChunk = generatorContext.cache.provideAtChunk(chunkX, chunkZ).getChunkReader(chunkX, chunkZ);
			raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap heightmap = generatorContext.generator.getHeightmap();
			Levels levels = heightmap.levels();
			ScreeMaterials rand = ScreeMaterials.seeded(heightmap.climate().randomSeed());
			Noise desertErosionVariance = makeDesertErosionVariance(levels);
			BlockPos.MutableBlockPos pos = new MutableBlockPos();
			Config config = placeContext.config();
			@Nullable
			GeneratorContext fluvial = fluvialContext(generatorContext, chunkPos);
			Cell scratch = fluvial != null ? new Cell() : null;
			for(int x = 0; x < 16; x++) {
				for(int z = 0; z < 16; z++) {
					int worldX = chunkPos.getBlockX(x);
					int worldZ = chunkPos.getBlockZ(z);
					
					Cell cell = tileChunk.getCell(x, z);
					int scaledY = levels.scale(cell.height);
					int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
					Holder<Biome> biome = level.getBiome(pos.set(worldX, surfaceY, worldZ));
					
					pos.set(worldX, surfaceY, worldZ);
					
					if(biome.is(Biomes.DESERT)) {
						erodeDesert(fluvial, scratch, desertErosionVariance, levels, chunk, cell, pos, surfaceY);
						continue;
					}
					
			        if(surfaceY <= scaledY && surfaceY >= generator.getSeaLevel() - 1 && !biome.is(Biomes.WOODED_BADLANDS) && !biome.is(Biomes.BADLANDS)) {
						erodeColumn(fluvial, scratch, config, rand, generator, chunk, cell, pos, surfaceY);
						//remove any foliage that may have generated above
						pos.setY(surfaceY);
						while(!level.getBlockState(pos.setY(pos.getY() + 1)).canSurvive(level, pos)) {
							level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
						}
					}
				}
			}
			return true;
		}
		// This feature may appear in a biome shared with non-RTF generators or in a world whose
		// RTF state has not been initialized yet. It has no meaningful work without RTF terrain data.
		return true;
	}

	@Nullable
	static GeneratorContext generatorContext(@Nullable Object randomState) {
		return randomState instanceof RTFRandomState rtfRandomState ? rtfRandomState.generatorContext() : null;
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
		int minX = chunkPos.getMinBlockX() - SCREE_CLEARANCE;
		int minZ = chunkPos.getMinBlockZ() - SCREE_CLEARANCE;
		int maxX = chunkPos.getMaxBlockX() + SCREE_CLEARANCE;
		int maxZ = chunkPos.getMaxBlockZ() + SCREE_CLEARANCE;
		return overlay != null && overlay.intersects(minX, minZ, maxX, maxZ) ? context : null;
	}

	// TODO ^
	// surfaceY is WORLD_SURFACE_WG, the water top in a wetted column: the crust would cap or plug the overlay's water, so wetted
	// columns are left alone. The lookup is asked only once the crust would be written.
	static void erodeDesert(@Nullable GeneratorContext fluvial, Cell scratch, Noise variance, Levels levels, ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos, int surfaceY) {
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
            if (protectedByRealisticWater(fluvial, scratch, pos.getX(), pos.getZ())
                    || protectedNearRealisticWater(fluvial, pos.getX(), pos.getZ())) {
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
	
    static void erodeColumn(@Nullable GeneratorContext fluvial, @Nullable Cell scratch, Config config, ScreeMaterials rand, @Nullable ChunkGenerator generator, ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos, int surfaceY) {
        if (RiverBankProtection.isLegacyWaterOrValley(cell)
                || protectedByRealisticWater(fluvial, scratch, pos.getX(), pos.getZ())) {
            return;
        }
        if (cell.terrain.isDeepOcean() || cell.terrain.isShallowOcean()) {
            return;
        }

        if (cell.terrain == TerrainType.VOLCANO_PIPE) {
            return;
        }
		
        BlockState top = chunk.getBlockState(pos);
        boolean exposedRock = isExposedRock(top);
        if (exposedRock || top.is(RTFBlockTags.ERODIBLE) || top.is(BlockTags.DIRT) || top.is(Blocks.GRAVEL)) {
            boolean bankClearanceChecked = false;
            if (!exposedRock) {
                BlockState material = getMaterial(config, rand, cell, pos, top, generator instanceof NoiseBasedChunkGenerator noiseChunkGenerator ? noiseChunkGenerator.generatorSettings().value().defaultBlock() : Blocks.STONE.defaultBlockState());
                if (material != top) {
                    if (protectedNearRealisticWater(fluvial, pos.getX(), pos.getZ())) {
                        return;
                    }
                    bankClearanceChecked = fluvial != null;
                    if (material.is(RTFBlockTags.ROCK)) {
                        erodeRock(chunk, cell, pos, surfaceY);
                    } else {
                        fillSurface(chunk, pos, surfaceY, 4, material);
                    }
                }
            }
            if (bankClearanceChecked) {
                placeScree(config, rand, chunk, cell, pos, surfaceY);
            } else {
                placeScree(config, rand, chunk, cell, pos, surfaceY, fluvial);
            }
        }
	}

    private static boolean isExposedRock(BlockState state) {
        return state.is(RTFBlockTags.ROCK) || state.is(BlockTags.BASE_STONE_OVERWORLD)
            || state.is(Blocks.STONE) || state.is(Blocks.GRANITE)
            || state.is(Blocks.DIORITE) || state.is(Blocks.ANDESITE);
    }

    private static void erodeRock(ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos, int y) {
        int depth = 32;
        BlockState material = Blocks.GRAVEL.defaultBlockState();
        // find the uppermost layer of rock & record it's depth
        for (int dy = 3; dy < 32; dy++) {
            pos.setY(y - dy);
            BlockState state = chunk.getBlockState(pos);
            if (state.is(RTFBlockTags.ROCK)) {
                material = state;
                depth = dy + 1;
                break;
            }
        }

        // fill downwards to the first rock layer
        fillSurface(chunk, pos, y, depth, material);
    }
	
    static boolean protectedByRealisticWater(@Nullable GeneratorContext fluvial, @Nullable Cell scratch, int x, int z) {
        return fluvial != null && scratch != null && FluvialFeatureGuard.wetted(fluvial, scratch, x, z);
    }

    static boolean protectedNearRealisticWater(@Nullable GeneratorContext fluvial, int x, int z) {
        return fluvial != null && FluvialFeatureGuard.refusesNear(fluvial, x, z, SCREE_CLEARANCE);
    }

    static boolean screePasses(float gradient, float sediment, float slopeNoise, float depositNoise, Config config) {
        float steepness = gradient + slopeNoise * config.slopeModifier();
        if (steepness < config.screeSteepness()) {
            return false;
        }
        // Phacelle exposes a signed normalized sediment signal [-1, 1]; deposits are positive and
        // erosion is negative. Water columns carry -0.5 and therefore cannot pass a positive threshold.
        float noise = depositNoise * config.sedimentNoise();
        return sediment > 0.0F && sediment + noise > config.screeValue();
    }

    static boolean placeScree(Config config, ScreeMaterials rand, ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos, int surfaceY) {
        return placeScree(config, rand, chunk, cell, pos, surfaceY, null);
    }

    private static boolean placeScree(Config config, ScreeMaterials rand, ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos,
            int surfaceY, @Nullable GeneratorContext fluvial) {
        int x = pos.getX();
        int z = pos.getZ();
        if (!screePasses(cell.gradient, cell.sediment, rand.random().compute(x, z, 1), rand.random().compute(x, z, 2), config)) {
            return false;
        }
        if (protectedNearRealisticWater(fluvial, x, z) || RiverBankProtection.isLegacyWaterOrValley(cell)
                || cell.terrain.isDeepOcean() || cell.terrain.isShallowOcean() || cell.terrain == TerrainType.VOLCANO_PIPE) {
            return false;
        }
        return fillSurface(chunk, pos, surfaceY, 2, rand.scree(x, z));
    }

    private static boolean replaceableSurface(BlockState state) {
        return state.getFluidState().isEmpty() && !state.hasBlockEntity() && !state.is(Blocks.BEDROCK)
            && (isExposedRock(state) || state.is(RTFBlockTags.ERODIBLE) || state.is(BlockTags.DIRT)
                || state.is(Blocks.GRAVEL) || state.is(Blocks.DIRT) || state.is(Blocks.GRASS_BLOCK)
                || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.TUFF)
                || state.is(Blocks.SMOOTH_SANDSTONE) || state.is(Blocks.SMOOTH_RED_SANDSTONE));
    }

    private static boolean fillSurface(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int y, int depth, BlockState material) {
        for (int dy = 0; dy < depth; dy++) {
            if (!replaceableSurface(chunk.getBlockState(pos.setY(y - dy)))) return dy > 0;
            chunk.setBlockState(pos, material, false);
        }
        return true;
    }
	
    static BlockState getMaterial(Config config, ScreeMaterials rand, Cell cell, BlockPos.MutableBlockPos pos, BlockState top, BlockState middle) {
    	int x = pos.getX();
    	int z = pos.getZ();
        float height = cell.height
                + rand.random().compute(x, z, 0) * (2.0F * config.heightModifier());
        float steepness = cell.gradient + rand.random().compute(x, z, 1) * config.slopeModifier();
        float rockHeight = ColumnDecorator.sampleNoise(x, z, config.rockVar(), config.rockMin());
        float dirtHeight = ColumnDecorator.sampleNoise(x, z, config.dirtVar(), config.dirtMin());

        if (steepness > config.rockSteepness() || height > rockHeight) {
            return rock(middle);
        }

        if (steepness > config.dirtSteepness() && height > dirtHeight) {
            return ground(top, rand, x, z);
        }

        return top;
    }
    
    private static BlockState rock(BlockState state) {
        if (state.is(RTFBlockTags.ROCK)) {
            return state;
        }
        return Blocks.STONE.defaultBlockState();
    }

    private static BlockState ground(BlockState state, ScreeMaterials materials, int x, int z) {
        if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.MYCELIUM)) {
        	return materials.soil(x, z);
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
        return materials.soil(x, z);
    }

	public record Config(int rockVar, int rockMin, int dirtVar, int dirtMin, float rockSteepness, float dirtSteepness, float screeSteepness, float heightModifier, float slopeModifier, float sedimentNoise, float screeValue) implements FeatureConfiguration {
        private static final float HEIGHT_NOISE = 6.0F / 255.0F;
        private static final float TERRAIN_NOISE = 0.05F;

		public static Config from(SurfaceSettings.Erosion settings) {
			return new Config(settings.rockVariance, settings.rockMin, settings.dirtVariance, settings.dirtMin,
				settings.rockSteepness, settings.dirtSteepness, settings.screeSteepness, HEIGHT_NOISE, TERRAIN_NOISE,
				TERRAIN_NOISE, settings.screeValue);
		}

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
			Codec.FLOAT.fieldOf("sediment_noise").forGetter(Config::sedimentNoise),
			Codec.FLOAT.fieldOf("screeValue").forGetter(Config::screeValue)
		).apply(instance, Config::new));
	}
}
