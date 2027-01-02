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
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.GlacierBlocks;

/**
 * The snow of a finished chunk. First it leaves the debris and the cracks of glaciers, with every setting, and {@link SnowErosion} takes it off
 * steep ground. What is left gets one depth: with the preset's snow
 * layers the part of a block that the terrain height loses in blocks, with gentle waves on top, thinner on slopes and towards ground
 * without snow, so it never ends in a wall; with only the smooth layer decorator that part of a block alone, everywhere. Only snow layers
 * on natural ground change, and no snow is added. They stay snow layers, which no motion-blocking heightmap counts, so later features find
 * the same ground.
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
	 * the world height: ten times the height differences to 15 neighbours, which add up to 16 along an axis and to 17 diagonally. So
	 * {@code cell.gradient * levels.worldHeight / GRADIENT_OF_ONE} is a slope in blocks of rise a block.
	 */
	public static final float GRADIENT_OF_ONE = 165.0F;

	/** The depth of open snow in one world, from {@link #depth}. It never changes and answers on any thread, from memory alone. */
	@FunctionalInterface
	public interface Depth {
		/**
		 * Height and slope both come from a cell of a finished tile, or both from the ground the caller draws itself. A cell that no tile gave
		 * has gradient 0 and the height before the tile's filters, so a steep slope would get the snow of flat ground.
		 *
		 * @param blockX world block coordinate
		 * @param blockZ world block coordinate
		 * @param height terrain height in blocks with its fraction, {@code cell.height * levels.worldHeight}
		 * @param slope blocks of rise a block, see {@link SnowLayers#GRADIENT_OF_ONE}
		 * @return snow layers, 1 to the most the world's preset allows
		 */
		int layers(int blockX, int blockZ, float height, float slope);

		/** How far ground without snow makes this snow thinner, in blocks. 0 when it does not, as with the smooth layer alone. */
		default int reach() {
			return 0;
		}

		/**
		 * The snow of a column is the smaller of this and {@link #layers}. {@link SnowLayers#depth} says what counts as ground without snow.
		 *
		 * @param squaredDistance square of the horizontal distance to the nearest column without snow, in blocks
		 * @return the most snow layers there, at least 1; {@link SnowLayerBlock#MAX_HEIGHT} beyond the reach
		 */
		default int mostLayers(int squaredDistance) {
			return SnowLayerBlock.MAX_HEIGHT;
		}
	}

	/** The snow layers option: waves, and one layer beside bare ground, {@value #THINNING_LAYERS_PER_BLOCK} more with each block of distance. */
	private record OpenSnow(SnowLayerSettings settings, Noise waves) implements Depth {
		@Override
		public int layers(int blockX, int blockZ, float height, float slope) {
			return SnowLayers.layers(this.settings, height, slope, this.waves.compute(blockX, blockZ, 0));
		}

		@Override
		public int reach() {
			return REACH;
		}

		@Override
		public int mostLayers(int squaredDistance) {
			return squaredDistance > REACH * REACH ? SnowLayerBlock.MAX_HEIGHT
				: Math.max(1, 1 + Math.round(THINNING_LAYERS_PER_BLOCK * (Mth.sqrt(squaredDistance) - 1.0F)));
		}
	}

	private SnowLayers() {
	}

	/**
	 * The depth that generation gives the snow of this world, for whoever draws it without generating it, such as a far-view mod. Ask once
	 * for a whole tile. The settings are those of the context's preset, the waves those of its seed.
	 * <p>
	 * It answers for a column with snow in the middle of open snow. It cannot know whether snow lies there at all: that is up to the biome,
	 * the light, plants, structures and {@link SnowErosion}. Nor does it know the columns around: within {@link Depth#reach} blocks of ground
	 * without snow lie no more than {@link Depth#mostLayers}. And snow that already lies deeper stays as it is.
	 * <p>
	 * Ground without snow is water, ground under a tree's crown, ground from which {@link SnowErosion} takes the snow, and a biome without
	 * snow. A plant that stands in the snow is none. Generation looks for crowns and structures only in the chunk that it raises, for the
	 * others also in the chunks around.
	 *
	 * @param context the dimension's RTF terrain, or null in a dimension without it
	 * @return null without a context and while neither the snow layers option nor, in a new world, the smooth layer decorator is on; snow
	 *         is then a single layer, as the game lays it
	 */
	public static @Nullable Depth depth(@Nullable GeneratorContext context) {
		if (context == null) {
			return null;
		}
		var miscellaneous = context.preset.miscellaneous();
		if (!miscellaneous.snowLayers.enabled) {
			return context.preset.rulesVersion() >= WorldRules.SURFACE_SETTINGS && miscellaneous.smoothLayerDecorator
				? (blockX, blockZ, height, slope) -> Math.max(1, Math.round(lostInBlocks(height) * SnowLayerBlock.MAX_HEIGHT)) : null;
		}
		SnowLayerSettings settings = miscellaneous.snowLayers.copy();
		Noise waves = Noises.simplex(context.generator.getHeightmap().climate().randomSeed(), settings.waveWidthBlocks, WAVE_OCTAVES);
		return new OpenSnow(settings, waves);
	}

	/**
	 * Runs on the generating thread after the last feature of {@code chunk} and changes only its blocks. While no snow setting is on it touches
	 * nothing but glaciers, and in a dimension without RTF terrain nothing at all. Acts only in the game's own region. Far-view mods decorate levels of their own, which may refuse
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
		if (context == null) {
			return;
		}
		FluvialOverlay ice = SnowErosion.ice(context);
		if (ice != null) {
			clearIce(ice, chunk);
		}
		SnowErosion erosion = SnowErosion.isOn(context.preset) ? SnowErosion.of(context) : null;
		Depth depth = depth(context);
		if (erosion == null && depth == null) {
			return;
		}
		int minX = chunk.getPos().getMinBlockX();
		int minZ = chunk.getPos().getMinBlockZ();
		var terrain = context.cache.provideAtChunk(chunk.getPos().x, chunk.getPos().z).getChunkReader(chunk.getPos().x, chunk.getPos().z);
		var pos = new BlockPos.MutableBlockPos();
		Cell cell = new Cell();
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
				boolean slid = false;
				if (snowy[column] && erosion != null) {
					terrain.read(x, z, cell);
					// On a glacier clearIce has decided by the block, so what was built on it keeps its snow.
					if (cell.fluvialLandform != FluvialLandform.GLACIER && erosion.bares(minX + x, minZ + z, cell)) {
						DecorateSnowFeature.erodeSnow(chunk, pos);
						slid = true;
						snowy[column] = false;
					}
				}
				// A plant keeps its small gap in the snow, everything else that keeps snow off has an edge.
				bare[index(x, z)] = !natural || slid || above.isAir();
				any |= snowy[column];
			}
		}
		if (!any || depth == null) {
			return;
		}
		boolean thins = depth.reach() > 0;
		if (thins) {
			markBareAround(context, erosion, ice, level, minX, minZ, bare, cell);
		}
		for (int z = 0; z < CHUNK; z++) {
			for (int x = 0; x < CHUNK; x++) {
				if (!snowy[z * CHUNK + x]) {
					continue;
				}
				terrain.read(x, z, cell);
				float slope = cell.gradient * context.levels.worldHeight / GRADIENT_OF_ONE;
				int layers = depth.layers(minX + x, minZ + z, cell.height * context.levels.worldHeight, slope);
				if (thins) {
					layers = Math.min(layers, depth.mostLayers(squaredDistanceToBare(bare, x, z)));
				}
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

	/** Takes the snow off debris and cracks. Only where a layer lies on such a block is the ice asked for, and no terrain is read. */
	private static void clearIce(FluvialOverlay ice, ChunkAccess chunk) {
		int minX = chunk.getPos().getMinBlockX(), minZ = chunk.getPos().getMinBlockZ();
		var pos = new BlockPos.MutableBlockPos();
		for (int z = 0; z < CHUNK; z++) {
			for (int x = 0; x < CHUNK; x++) {
				int ground = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
				if (!chunk.getBlockState(pos.set(minX + x, ground + 1, minZ + z)).is(Blocks.SNOW)
					|| !GlacierBlocks.showsThroughSnow(chunk.getBlockState(pos.setY(ground)))) continue;
				long column = ice.glacier(minX + x, minZ + z);
				if (GlacierBlocks.showsThroughSnow(column) && GlacierIce.roof(column) == ground) {
					DecorateSnowFeature.erodeSnow(chunk, pos.setY(ground + 1));
				}
			}
		}
	}

	/** The columns beyond the chunk that will have no snow. Those chunks may still get features and freeze, but their terrain, water and biomes are final. */
	private static void markBareAround(GeneratorContext context, @Nullable SnowErosion erosion, @Nullable FluvialOverlay ice, WorldGenLevel level, int minX,
			int minZ, boolean[] bare, Cell cell) {
		var pos = new BlockPos.MutableBlockPos();
		Tile tile = null;
		for (int z = -REACH; z < CHUNK + REACH; z++) {
			for (int x = -REACH; x < CHUNK + REACH; x++) {
				if (x < 0 || x >= CHUNK || z < 0 || z >= CHUNK) {
					int blockX = minX + x, blockZ = minZ + z;
					pos.set(blockX, level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, blockX, blockZ) - 1, blockZ);
					BlockState surface = level.getBlockState(pos);
					boolean none = !surface.getFluidState().isEmpty() || surface.is(BlockTags.SNOW_LAYER_CANNOT_SURVIVE_ON) || surface.is(Blocks.POWDER_SNOW)
						|| ice != null && GlacierBlocks.showsThroughSnow(surface) && GlacierBlocks.showsThroughSnow(ice.glacier(blockX, blockZ))
						|| !level.getBiome(pos.move(Direction.UP)).value().coldEnoughToSnow(pos);
					if (!none && erosion != null) {
						int tileX = context.cache.chunkToTile(blockX >> 4), tileZ = context.cache.chunkToTile(blockZ >> 4);
						if (tile == null || tile.getX() != tileX || tile.getZ() != tileZ) {
							tile = context.cache.provide(tileX, tileZ);
						}
						tile.read(blockX, blockZ, cell);
						none = erosion.bares(blockX, blockZ, cell);
					}
					bare[index(x, z)] = none;
				}
			}
		}
	}

	/** The part of a block by which the ground lies higher than its uppermost whole block. */
	private static float lostInBlocks(float height) {
		return height - (int) height;
	}

	/**
	 * The layers of open snow, 1 to the preset's most.
	 *
	 * @param height terrain height in blocks
	 * @param slope blocks of rise a block
	 * @param noise the wave noise at the column, 0 to 1
	 */
	private static int layers(SnowLayerSettings settings, float height, float slope, float noise) {
		float fraction = lostInBlocks(height);
		float wave = Mth.clamp((noise - 0.5F) * WAVE_GAIN, -0.5F, 0.5F) * settings.waveHeightLayers / SnowLayerBlock.MAX_HEIGHT;
		float depth = fraction + wave * Math.min(1.0F, Math.min(fraction, 1.0F - fraction) / WAVE_REST);
		float degrees = (float) Math.toDegrees(Math.atan(slope));
		float cover = Mth.clamp((settings.maxSlopeDegrees - degrees) / (settings.maxSlopeDegrees * SLOPE_FADE), 0.0F, 1.0F);
		return Math.max(1, Math.round(Mth.clamp(depth, 0.0F, 1.0F) * cover * settings.maxLayers));
	}

	/** One more than the square of {@link #REACH} when no column within it is bare. */
	private static int squaredDistanceToBare(boolean[] bare, int x, int z) {
		int nearest = REACH * REACH + 1;
		for (int dz = -REACH; dz <= REACH; dz++) {
			for (int dx = -REACH; dx <= REACH; dx++) {
				if (dx * dx + dz * dz < nearest && bare[index(x + dx, z + dz)]) {
					nearest = dx * dx + dz * dz;
				}
			}
		}
		return nearest;
	}

	private static int index(int x, int z) {
		return (z + REACH) * SIDE + x + REACH;
	}
}
