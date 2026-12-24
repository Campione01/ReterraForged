package raccoonman.reterraforged.world.worldgen.feature;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.data.worldgen.preset.settings.SnowLayerSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

/**
 * Raises the snow of a finished chunk to layers: the part of a block that the terrain height loses in blocks, with gentle waves on top.
 * Snow thins out on slopes and towards ground without snow, so it never ends in a wall. Only snow layers on natural ground are raised;
 * no snow is added or removed. They stay snow layers, which no motion-blocking heightmap counts, so later features find the same ground.
 */
public final class SnowLayers {
	private static final int CHUNK = 16;
	/** Within this distance of ground without snow the snow is thinner, in blocks. */
	private static final int REACH = 4;
	private static final int THINNING_LAYERS_PER_BLOCK = 2;
	private static final int SIDE = CHUNK + 2 * REACH;
	/** The last part of the slope limit over which the snow gets thinner. */
	private static final float SLOPE_FADE = 1.0F / 3.0F;
	/** Waves rest over the last quarter before a step of the ground: snow that ends above or below it would show the bare side of the step. */
	private static final float WAVE_REST = 0.25F;
	private static final int WAVE_OCTAVES = 3;
	/** Makes the usual distance from trough to crest one, for {@link #WAVE_OCTAVES} octaves. */
	private static final float WAVE_GAIN = 2.0F;
	/**
	 * {@link raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.Steepness} of ground that rises one block a block, times
	 * the world height: ten times the height differences to 15 neighbours, which add up to 16 along an axis and to 17 diagonally.
	 */
	private static final float GRADIENT_OF_ONE = 165.0F;

	private SnowLayers() {
	}

	/**
	 * Runs on the generating thread after the last feature of {@code chunk} and changes only its blocks. Does nothing while the option is off
	 * and in a dimension without RTF terrain. Acts only in the game's own region. Far-view mods decorate levels of their own, which may refuse
	 * to name a server level, so no other level is asked anything.
	 */
	public static void raise(WorldGenLevel level, ChunkAccess chunk) {
		if (level instanceof WorldGenRegion && (Object) level.getLevel().getChunkSource().randomState() instanceof RTFRandomState state) {
			raise(state.generatorContext(), level, chunk);
		}
	}

	/**
	 * Reads the terrain up to {@value #REACH} blocks around the chunk. A second run changes nothing more.
	 *
	 * @param context the dimension's RTF terrain, null in a dimension without it, where nothing happens
	 */
	static void raise(@Nullable GeneratorContext context, WorldGenLevel level, ChunkAccess chunk) {
		if (context == null || !context.preset.miscellaneous().snowLayers.enabled) {
			return;
		}
		int minX = chunk.getPos().getMinBlockX();
		int minZ = chunk.getPos().getMinBlockZ();
		var terrain = context.cache.provideAtChunk(chunk.getPos().x, chunk.getPos().z).getChunkReader(chunk.getPos().x, chunk.getPos().z);
		var pos = new BlockPos.MutableBlockPos();
		int[] ground = new int[CHUNK * CHUNK];
		boolean[] snowy = new boolean[CHUNK * CHUNK];
		boolean[] bare = new boolean[SIDE * SIDE];
		boolean any = false;
		for (int z = 0; z < CHUNK; z++) {
			for (int x = 0; x < CHUNK; x++) {
				int column = z * CHUNK + x;
				ground[column] = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
				boolean natural = ground[column] == context.levels.scale(terrain.getHeight(x, z));
				BlockState above = chunk.getBlockState(pos.set(minX + x, ground[column] + 1, minZ + z));
				snowy[column] = natural && above.is(Blocks.SNOW);
				// A plant keeps its small gap in the snow, everything else that keeps snow off has an edge.
				bare[index(x, z)] = !natural || above.isAir();
				any |= snowy[column];
			}
		}
		if (!any) {
			return;
		}
		// The chunks around may still get features and freeze, but their terrain, water and biomes are final.
		for (int z = -REACH; z < CHUNK + REACH; z++) {
			for (int x = -REACH; x < CHUNK + REACH; x++) {
				if (x < 0 || x >= CHUNK || z < 0 || z >= CHUNK) {
					pos.set(minX + x, level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, minX + x, minZ + z) - 1, minZ + z);
					BlockState surface = level.getBlockState(pos);
					bare[index(x, z)] = !surface.getFluidState().isEmpty() || surface.is(BlockTags.SNOW_LAYER_CANNOT_SURVIVE_ON) || surface.is(Blocks.POWDER_SNOW)
						|| !level.getBiome(pos.move(Direction.UP)).value().coldEnoughToSnow(pos);
				}
			}
		}
		SnowLayerSettings settings = context.preset.miscellaneous().snowLayers;
		Cell cell = new Cell();
		Noise waves = Noises.simplex(context.generator.getHeightmap().climate().randomSeed(), settings.waveWidthBlocks, WAVE_OCTAVES);
		for (int z = 0; z < CHUNK; z++) {
			for (int x = 0; x < CHUNK; x++) {
				if (!snowy[z * CHUNK + x]) {
					continue;
				}
				terrain.read(x, z, cell);
				float slope = cell.gradient * context.levels.worldHeight / GRADIENT_OF_ONE;
				int layers = Math.min(layers(settings, cell.height * context.levels.worldHeight, slope, waves.compute(minX + x, minZ + z, 0)),
					thinnedLayers(bare, x, z));
				pos.set(minX + x, ground[z * CHUNK + x] + 1, minZ + z);
				BlockState snow = chunk.getBlockState(pos);
				if (layers > snow.getValue(SnowLayerBlock.LAYERS)) {
					BlockState raised = snow.setValue(SnowLayerBlock.LAYERS, layers);
					chunk.setBlockState(pos, raised, false);
					DecorateSnowFeature.fixBaseBlock(chunk, pos, raised, layers);
				}
			}
		}
	}

	/**
	 * The layers of open snow, 1 to the preset's most.
	 *
	 * @param height terrain height in blocks
	 * @param slope blocks of rise a block
	 * @param noise the wave noise at the column, 0 to 1
	 */
	static int layers(SnowLayerSettings settings, float height, float slope, float noise) {
		float fraction = height - (int) height;
		float wave = Mth.clamp((noise - 0.5F) * WAVE_GAIN, -0.5F, 0.5F) * settings.waveHeightLayers / SnowLayerBlock.MAX_HEIGHT;
		float depth = fraction + wave * Math.min(1.0F, Math.min(fraction, 1.0F - fraction) / WAVE_REST);
		float degrees = (float) Math.toDegrees(Math.atan(slope));
		float cover = Mth.clamp((settings.maxSlopeDegrees - degrees) / (settings.maxSlopeDegrees * SLOPE_FADE), 0.0F, 1.0F);
		return Math.max(1, Math.round(Mth.clamp(depth, 0.0F, 1.0F) * cover * settings.maxLayers));
	}

	/** One layer beside bare ground, {@value #THINNING_LAYERS_PER_BLOCK} more with each block of distance, no limit beyond the reach. */
	private static int thinnedLayers(boolean[] bare, int x, int z) {
		int nearest = REACH * REACH + 1;
		for (int dz = -REACH; dz <= REACH; dz++) {
			for (int dx = -REACH; dx <= REACH; dx++) {
				if (dx * dx + dz * dz < nearest && bare[index(x + dx, z + dz)]) {
					nearest = dx * dx + dz * dz;
				}
			}
		}
		return nearest > REACH * REACH ? SnowLayerBlock.MAX_HEIGHT : 1 + Math.round(THINNING_LAYERS_PER_BLOCK * (Mth.sqrt(nearest) - 1.0F));
	}

	private static int index(int x, int z) {
		return (z + REACH) * SIDE + x + REACH;
	}
}
