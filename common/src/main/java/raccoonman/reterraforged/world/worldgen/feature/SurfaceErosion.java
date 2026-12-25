package raccoonman.reterraforged.world.worldgen.feature;

import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

/**
 * The surface settings of a preset: where the ground is bare rock, coarse dirt or scree. Generation applies it to every finished surface,
 * and whoever shows a column without its chunk asks {@link #ground} for the same answer. It keeps the preset's values of the moment it was
 * made, never changes, and any thread may use it.
 */
public final class SurfaceErosion {
	/** What lies on a column's ground. */
	public enum Ground {
		/** What the surface rules have put there. */
		KEEP,
		/** The rock below, up to the top. */
		ROCK,
		/** Coarse dirt in place of grass. */
		DIRT,
		/** Gravel that slid down a slope. */
		SCREE
	}

	private static final int CHUNK = 16;
	private static final int DIRT_BLOCKS = 4;
	private static final int SCREE_BLOCKS = 2;
	/** Rock is looked for below the soil, from this many blocks under the top to {@link #SEARCH_BLOCKS}. */
	private static final int SOIL_BLOCKS = 3;
	private static final int SEARCH_BLOCKS = 32;

	private final GeneratorContext context;
	private final Levels levels;
	final ErodeFeature.Config config;
	final Noise random;
	private final boolean plainStone;
	private final boolean baresSnowyGround;
	private final int minY;
	private final int maxYExclusive;

	SurfaceErosion(GeneratorContext context) {
		var heightmap = context.generator.getHeightmap();
		var properties = context.preset.world().properties;
		this.context = context;
		this.levels = heightmap.levels();
		this.config = ErodeFeature.Config.of(context.preset.surface().erosion());
		this.random = Noises.white(heightmap.climate().randomSeed(), 1);
		this.plainStone = context.preset.miscellaneous().plainStoneErosion;
		this.baresSnowyGround = context.preset.miscellaneous().naturalSnowDecorator;
		this.minY = -properties.worldDepth;
		this.maxYExclusive = properties.worldHeight;
	}

	/** The erosion of a world, or null where there is none: no RTF terrain, or {@link #isOn} answers no for its preset. */
	@Nullable
	public static SurfaceErosion of(@Nullable GeneratorContext context) {
		return context != null && isOn(context.preset) ? new SurfaceErosion(context) : null;
	}

	/** Whether a world with this preset, never null, is eroded at all: a new one with the erosion switched on. */
	public static boolean isOn(Preset preset) {
		return preset.rulesVersion() >= WorldRules.SURFACE_SETTINGS && preset.miscellaneous().erosionDecorator;
	}

	/** Erodes the finished surface of a chunk of RTF terrain. {@code stone} is the block the world's terrain is made of. */
	public static void apply(@Nullable GeneratorContext context, ChunkAccess chunk, BiomeManager biomes, BlockState stone) {
		SurfaceErosion erosion = of(context);
		if (erosion != null) erosion.apply(chunk, biomes, stone);
	}

	/**
	 * What generation makes of a column's ground. This one question has everything in it: the terrain, the top block, the biome and whether
	 * the preset lets snowy ground be bared.
	 *
	 * @param cell the column's finished cell, as a tile gives it; not null, not kept
	 * @param top the uppermost block of the ground as the surface rules leave it, never a layer of snow on it; not null
	 * @param biome the biome at the top block; not null
	 * @param aboveGround world block position one block above the top block; not null, not kept
	 * @return never null
	 */
	public Ground ground(Cell cell, BlockState top, Holder<Biome> biome, BlockPos aboveGround) {
		return this.ground(cell, top, () -> biome, aboveGround);
	}

	/** Generation has to look the biome up, so it is asked for only where the ground would change. */
	private Ground ground(Cell cell, BlockState top, Supplier<Holder<Biome>> biomeAtTop, BlockPos aboveGround) {
		int surfaceY = aboveGround.getY() - 1;
		if (surfaceY < this.levels.waterY || !top.is(RTFBlockTags.ERODIBLE) || surfaceY > this.levels.scale(cell.height)) return Ground.KEEP;
		Ground ground = this.at(aboveGround.getX(), aboveGround.getZ(), cell);
		if (ground == Ground.KEEP) return ground;
		Holder<Biome> biome = biomeAtTop.get();
		if (spares(biome)) return Ground.KEEP;
		boolean needsMildGround = !this.baresSnowyGround || ground == Ground.DIRT;
		return needsMildGround && snowy(top, biome, aboveGround) ? Ground.KEEP : ground;
	}

	/**
	 * What the terrain alone makes of a column's ground. It is not enough to know what lies there: that also takes the top block, the biome
	 * and the preset's choice for snowy ground, see {@link #ground}.
	 *
	 * @param cell the column's finished cell, as a tile gives it
	 * @return never null
	 */
	public Ground at(int blockX, int blockZ, Cell cell) {
		if (this.shaped(cell)) return Ground.KEEP;
		if (rock(this.config, this.random, cell, blockX, blockZ)) return Ground.ROCK;
		if (scree(this.config, this.random, cell, blockX, blockZ)) return Ground.SCREE;
		return dirt(this.config, this.random, cell, blockX, blockZ) ? Ground.DIRT : Ground.KEEP;
	}

	/** What {@link Ground#DIRT} makes of a column's top block, coarse dirt of grass for one. The same block where it changes nothing. */
	public static BlockState dirtOn(BlockState top) {
		return ErodeFeature.ground(top);
	}

	/** Biomes whose ground stays as the surface rules leave it. A no does not say that the ground changes; {@link #ground} does. */
	public static boolean spares(Holder<Biome> biome) {
		return biome.is(Biomes.BADLANDS) || biome.is(Biomes.WOODED_BADLANDS) || biome.is(Biomes.DESERT);
	}

	/**
	 * Whether a column's ground is snowy. There is never coarse dirt on it; whether rock and scree show there is the preset's choice, which
	 * only {@link #ground} knows. It answers on either side and any thread, from its arguments alone, and never changes for the same ones.
	 *
	 * @param top the uppermost block of the ground, or the snow that lies on it; not null
	 * @param biome the biome at the ground; not null
	 * @param aboveGround world block position one block above the ground, where snow would lie: its height decides where the snow line runs
	 *        on a mountain; not null, not kept
	 */
	public static boolean snowy(BlockState top, Holder<Biome> biome, BlockPos aboveGround) {
		return top.is(Blocks.SNOW_BLOCK) || top.is(Blocks.POWDER_SNOW) || top.is(Blocks.SNOW) || biome.value().coldEnoughToSnow(aboveGround);
	}

	private void apply(ChunkAccess chunk, BiomeManager biomes, BlockState stone) {
		ChunkPos chunkPos = chunk.getPos();
		var terrain = this.context.cache.provideAtChunk(chunkPos.x, chunkPos.z).getChunkReader(chunkPos.x, chunkPos.z);
		var cell = new Cell();
		var pos = new BlockPos.MutableBlockPos();
		var above = new BlockPos.MutableBlockPos();
		Supplier<Holder<Biome>> biomeAtTop = () -> biomes.getBiome(pos);
		for (int x = 0; x < CHUNK; x++) {
			for (int z = 0; z < CHUNK; z++) {
				int blockX = chunkPos.getBlockX(x), blockZ = chunkPos.getBlockZ(z);
				int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
				// These two only save reading: ground(...) asks them again.
				if (surfaceY < this.levels.waterY) continue;
				BlockState top = chunk.getBlockState(pos.set(blockX, surfaceY, blockZ));
				if (!top.is(RTFBlockTags.ERODIBLE)) continue;
				terrain.read(x, z, cell);
				above.set(blockX, surfaceY + 1, blockZ);
				switch (this.ground(cell, top, biomeAtTop, above)) {
					case KEEP -> {}
					case ROCK -> exposeRock(chunk, pos, surfaceY, this.plainStone ? stone : null);
					case DIRT -> layDirt(chunk, pos, surfaceY, top);
					case SCREE -> {
						// The gravel is thinner than the dirt, which shows where somebody digs.
						if (dirt(this.config, this.random, cell, blockX, blockZ) && !snowy(top, biomeAtTop.get(), above)) layDirt(chunk, pos, surfaceY, top);
						layScree(chunk, pos, surfaceY);
					}
				}
			}
		}
	}

	/** Ground that belongs to water or already has a material of its own. */
	private boolean shaped(Cell cell) {
		if (cell.terrain.isRiver() || cell.terrain.isWetland() || cell.terrain == TerrainType.VOLCANO_PIPE) return true;
		// The walls of a gorge reach down to its water, and they are what shows the rock there.
		if (cell.fluvialLandform == FluvialLandform.BANK && !cell.fluvialGorgeWall) return true;
		return switch (cell.fluvialLandform) {
			case FluvialLandform.NONE, FluvialLandform.WALL, FluvialLandform.BANK ->
				ErodeFeature.hasDressedSurface(cell, this.levels.scale(cell.height), this.minY, this.maxYExclusive);
			default -> true;
		};
	}

	// A valley that hydrology cut into ordinary ground shows what the ground before the cut would show, so its green sides stay green.
	static boolean rock(ErodeFeature.Config config, Noise random, Cell cell, int x, int z) {
		return slope(cell) + slopeNoise(config, random, x, z) > config.rockSteepness()
			|| above(height(cell) + heightNoise(config, random, x, z), config.rockVar(), config.rockMin(), x, z);
	}

	static boolean dirt(ErodeFeature.Config config, Noise random, Cell cell, int x, int z) {
		return slope(cell) + slopeNoise(config, random, x, z) > config.dirtSteepness()
			&& above(height(cell) + heightNoise(config, random, x, z), config.dirtVar(), config.dirtMin(), x, z);
	}

	static boolean scree(ErodeFeature.Config config, Noise random, Cell cell, int x, int z) {
		return slope(cell) + slopeNoise(config, random, x, z) >= config.screeSteepness()
			&& cell.sediment * config.sedimentModifier() + random.compute(x, z, 2) * config.sedimentNoise() > config.screeValue();
	}

	private static float height(Cell cell) {
		return Float.isFinite(cell.fluvialBankBaseHeight) ? cell.fluvialBankBaseHeight : cell.height;
	}

	private static float slope(Cell cell) {
		return Float.isFinite(cell.fluvialBankBaseHeight) ? cell.fluvialBankBaseGradient : cell.gradient;
	}

	private static float heightNoise(ErodeFeature.Config config, Noise random, int x, int z) {
		return random.compute(x, z, 0) * config.heightModifier();
	}

	private static float slopeNoise(ErodeFeature.Config config, Noise random, int x, int z) {
		return random.compute(x, z, 1) * config.slopeModifier();
	}

	private static boolean above(float height, int variance, int min, int x, int z) {
		// The noise is never below 0, so most of the ground needs none.
		return height > min / 255F && height > ColumnDecorator.sampleNoise(x, z, variance, min);
	}

	/** Lifts the uppermost rock below the soil to the top, as {@code instead} unless that is null. Without rock in reach it is gravel. */
	static void exposeRock(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int surfaceY, @Nullable BlockState instead) {
		int depth = SEARCH_BLOCKS;
		BlockState material = Blocks.GRAVEL.defaultBlockState();
		for (int below = SOIL_BLOCKS; below < SEARCH_BLOCKS; below++) {
			BlockState state = chunk.getBlockState(pos.setY(surfaceY - below));
			if (state.is(RTFBlockTags.ROCK)) {
				material = instead == null ? state : instead;
				depth = below + 1;
				break;
			}
		}
		ColumnDecorator.fillDownSolid(chunk, pos, surfaceY, surfaceY - depth, material);
	}

	static void layDirt(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int surfaceY, BlockState top) {
		BlockState material = dirtOn(top);
		if (material != top) ColumnDecorator.fillDownSolid(chunk, pos, surfaceY, surfaceY - DIRT_BLOCKS, material);
	}

	static void layScree(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int surfaceY) {
		ColumnDecorator.fillDownSolid(chunk, pos, surfaceY, surfaceY - SCREE_BLOCKS, Blocks.GRAVEL.defaultBlockState());
	}
}
