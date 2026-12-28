package raccoonman.reterraforged.world.worldgen.feature;

import java.util.function.Supplier;

import com.mojang.serialization.JsonOps;
import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFeatureGuard;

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
		/** The rock below, up to the top. {@link RockBeds#stoneAt} has its kind. */
		ROCK,
		/** Coarse dirt in place of grass, or thin soil on exposed rock. */
		DIRT,
		/** What slid down a slope. {@link #screeAt} has its kind. */
		SCREE
	}

	private static final int CHUNK = 16;
	private static final int DIRT_BLOCKS = 4;
	private static final int SCREE_BLOCKS = 2;
	private static final float PHACELLE_SCREE_NOISE = 0.05F;
	/** Rock is looked for below the soil, from this many blocks under the top to {@link #SEARCH_BLOCKS}. */
	private static final int SOIL_BLOCKS = 3;
	private static final int SEARCH_BLOCKS = 32;
	/**
	 * The downfall that moss needs, as a part of the biome's temperature, both in the game's own units. Of the biomes of the game and of the
	 * known biome mods, plains, chaparral, badlands and warm shrubland have up to 0.53, birch forests and taigas 0.66 and more.
	 */
	private static final float MOSS_RAIN_PER_WARMTH = 0.6F;

	private final GeneratorContext context;
	private final Levels levels;
	final ErodeFeature.Config config;
	final Noise random;
	final boolean phacelle;
	private final boolean plainStone;
	@Nullable
	private final RockBeds beds;
	/** Null where scree is gravel alone. */
	@Nullable
	private final ScreeMaterials screeMaterials;
	private final boolean baresSnowyGround;
	private final boolean slopeCover;
	private final int minY;
	private final int maxYExclusive;

	SurfaceErosion(GeneratorContext context) {
		this(context, ErodeFeature.Config.of(context.preset.surface().active(context.preset.filters()).erosion()));
	}

	SurfaceErosion(GeneratorContext context, ErodeFeature.Config config) {
		var heightmap = context.generator.getHeightmap();
		var properties = context.preset.world().properties;
		this.context = context;
		this.levels = heightmap.levels();
		this.config = config;
		this.phacelle = context.preset.filters().erosion.isPhacelle();
		this.random = Noises.white(heightmap.climate().randomSeed(), 1);
		this.plainStone = context.preset.miscellaneous().plainStoneErosion;
		this.beds = this.plainStone ? null : context.rockBeds();
		this.screeMaterials = context.screeMaterials();
		this.baresSnowyGround = context.preset.miscellaneous().naturalSnowDecorator;
		this.slopeCover = context.preset.rulesVersion() >= WorldRules.SLOPE_COVER;
		this.minY = -properties.worldDepth;
		this.maxYExclusive = WorldHeight.get(properties);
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
		return this.ground(cell, top, () -> biome, aboveGround, this.slopeColumn());
	}

	private @Nullable SlopeCover slopeColumn() {
		return this.slopeCover ? new SlopeCover(this.context.seed.root(), this.levels.worldHeight) : null;
	}

	/** Generation has to look the biome up, so it is asked for only where the ground would change. */
	private Ground ground(Cell cell, BlockState top, Supplier<Holder<Biome>> biomeAtTop, BlockPos aboveGround,
			@Nullable SlopeCover slope) {
		if ((cell.fluvialFlags & Cell.BLUFF) != 0) return Ground.KEEP;
		int surfaceY = aboveGround.getY() - 1;
		if (surfaceY < this.levels.waterY || surfaceY > this.levels.scale(cell.height)) return Ground.KEEP;
		boolean soil = top.is(RTFBlockTags.ERODIBLE);
		boolean side = side(cell);
		boolean bare = side && exposedRock(top);
		boolean ordinary = soil || bare || this.phacelle && screeSurface(top);
		boolean hill = slope != null && slope.begin(cell, top, surfaceY) && !side && !this.shaped(cell)
			&& (soil || exposedRock(top));
		if (!ordinary && !hill) return Ground.KEEP;
		Ground ground;
		boolean coverRock = false;
		if (bare) {
			// A surface rule may already have left bare stone. Do not dress a cave below the planned floor.
			if (surfaceY + 1 < this.levels.scale(cell.height) || this.protectedSide(cell)) return Ground.KEEP;
			ground = ValleyCover.ground(cell.fluvialClass, aboveGround.getX(), aboveGround.getZ());
			if (ground == Ground.ROCK) return Ground.KEEP;
			if (ground == Ground.KEEP) ground = Ground.DIRT;
		} else {
			ground = this.at(aboveGround.getX(), aboveGround.getZ(), cell);
			// Only exposed rock can regain soil. Existing turf, dirt and scree keep their own rules.
			coverRock = hill && (soil ? ground == Ground.ROCK : !ordinary || ground != Ground.SCREE);
			if (!coverRock && (ground == Ground.KEEP || !soil && ground != Ground.SCREE)) return Ground.KEEP;
		}
		Holder<Biome> biome = biomeAtTop.get();
		if (spares(biome) || (side || apron(cell)) && biome.is(Biomes.ERODED_BADLANDS)) return Ground.KEEP;
		// A biome can supply its own bare rock. Erodible soil follows the slope in every biome.
		if ((bare || coverRock && !soil)
				&& biome.unwrapKey().filter(key -> "minecraft".equals(key.location().getNamespace())).isEmpty()) return Ground.KEEP;
		if (coverRock) {
			if (!biome.is(Biomes.ERODED_BADLANDS) && !snowy(top, biome, aboveGround)) {
				return slope.choose(cell, aboveGround, soil && !top.is(Blocks.COARSE_DIRT));
			}
			if (!soil) return Ground.KEEP;
		}
		boolean needsMildGround = this.phacelle || !this.baresSnowyGround || ground == Ground.DIRT || side || riverBank(cell) || apron(cell);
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
		if ((cell.fluvialFlags & Cell.BLUFF) != 0) return Ground.KEEP;
		if (side(cell)) return this.protectedSide(cell) ? Ground.KEEP : ValleyCover.ground(cell.fluvialClass, blockX, blockZ);
		if (ledge(cell) || this.shaped(cell)) return Ground.KEEP;
		// The valley section already identified the deposit. Its stones use the same palette as a slide.
		if (apron(cell)) return Ground.SCREE;
		if (this.phacelle && this.screeOnSlope(cell, blockX, blockZ)) return Ground.SCREE;
		if (rock(this.config, this.random, cell, blockX, blockZ)) return Ground.ROCK;
		if (!this.phacelle && dropletScree(this.config, this.random, cell, blockX, blockZ)) return Ground.SCREE;
		return dirt(this.config, this.random, cell, blockX, blockZ) ? Ground.DIRT : Ground.KEEP;
	}

	/**
	 * What {@link Ground#SCREE} lays in a column, with the arguments of {@link #ground}: a mixture of stones and earth, with moss only where the
	 * climate lets it grow. Snow excludes Phacelle scree entirely. Snowy droplet scree and older worlds use gravel.
	 *
	 * @return never null
	 */
	public BlockState screeAt(Cell cell, BlockState top, Holder<Biome> biome, BlockPos aboveGround) {
		if (this.screeMaterials == null || snowy(top, biome, aboveGround)) return Blocks.GRAVEL.defaultBlockState();
		return this.screeMaterials.at(aboveGround.getX(), aboveGround.getZ(), () -> this.mossGrows(cell, biome.value()));
	}

	/**
	 * Neither the climate of the cell nor the biome may be too dry or too hot for moss. They can differ: a biome of another mod stands where
	 * its own temperature puts it, and at their borders biomes reach a few blocks into the next climate.
	 */
	private boolean mossGrows(Cell cell, Biome biome) {
		return switch (cell.biome) {
			case DESERT, SAVANNA, STEPPE, GRASSLAND -> false;
			default -> this.screeMaterials.mossGrows(biome);
		};
	}

	/**
	 * Moss needs rain, and more of it the warmer it is. A biome tells its downfall only in the form in which it goes to the clients; where the
	 * effects of a mod's biome cannot be written without the registries, none grows.
	 */
	static boolean mossGrows(Biome biome) {
		return biome.hasPrecipitation() && Biome.NETWORK_CODEC.encodeStart(JsonOps.INSTANCE, biome).result()
			.filter(written -> written.getAsJsonObject().get("downfall").getAsFloat() >= MOSS_RAIN_PER_WARMTH * biome.getBaseTemperature()).isPresent();
	}

	/** What {@link Ground#DIRT} makes of a column's top block, coarse dirt of grass for one. The same block where it changes nothing. */
	public static BlockState dirtOn(BlockState top) {
		return ErodeFeature.ground(top);
	}

	/** The soil at the top, including turf where the biome had left a dry ledge bare. */
	public static BlockState dirtOn(Cell cell, BlockState top, int x, int z) {
		if (!side(cell) || !exposedRock(top)) return dirtOn(top);
		return ValleyCover.ground(cell.fluvialClass, x, z) == Ground.KEEP
			? Blocks.GRASS_BLOCK.defaultBlockState() : Blocks.COARSE_DIRT.defaultBlockState();
	}

	/** Biomes whose ground stays as the surface rules leave it. A no does not say that the ground changes; {@link #ground} does. */
	public static boolean spares(Holder<Biome> biome) {
		return biome.is(Biomes.BADLANDS) || biome.is(Biomes.WOODED_BADLANDS) || biome.is(Biomes.DESERT);
	}

	/**
	 * Whether a column's ground is snowy. The snow decorator can expose rock and droplet scree here.
	 * The answer depends only on the arguments.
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
		SlopeCover slope = this.slopeColumn();
		boolean readRock = this.phacelle || slope != null || this.context.fluvialOverlay() != null;
		for (int x = 0; x < CHUNK; x++) {
			for (int z = 0; z < CHUNK; z++) {
				int blockX = chunkPos.getBlockX(x), blockZ = chunkPos.getBlockZ(z);
				int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
				// These two only save reading: ground(...) asks them again.
				if (surfaceY < this.levels.waterY) continue;
				BlockState top = chunk.getBlockState(pos.set(blockX, surfaceY, blockZ));
				if (!top.is(RTFBlockTags.ERODIBLE) && !(readRock && exposedRock(top))
						&& !(this.phacelle && (top.is(BlockTags.DIRT) || top.is(Blocks.GRAVEL)))) continue;
				terrain.read(x, z, cell);
				above.set(blockX, surfaceY + 1, blockZ);
				this.applyColumn(chunk, cell, pos, above, top, biomeAtTop, stone, slope);
			}
		}
	}

	// The last replacement can turn a solid seal under gravel into more gravel over a cave.
	private static void supportBank(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int top, BlockState stone) {
		int y = top;
		BlockState state = chunk.getBlockState(pos.setY(y));
		while (state.getBlock() instanceof FallingBlock && y > chunk.getMinBuildHeight()) {
			state = chunk.getBlockState(pos.setY(--y));
		}
		if (y < top && FallingBlock.isFree(state)) chunk.setBlockState(pos.setY(y + 1), stone, false);
	}

	void applyColumn(ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos, BlockPos above, BlockState top,
			Supplier<Holder<Biome>> biomeAtTop, BlockState stone) {
		this.applyColumn(chunk, cell, pos, above, top, biomeAtTop, stone, this.slopeColumn());
	}

	private void applyColumn(ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos, BlockPos above, BlockState top,
			Supplier<Holder<Biome>> biomeAtTop, BlockState stone, @Nullable SlopeCover slope) {
		int surfaceY = pos.getY();
		Ground ground = this.ground(cell, top, biomeAtTop, above, slope);
		if (ground == Ground.KEEP) return;
		boolean hill = slope != null && slope.selected();
		if ((this.phacelle || side(cell) || apron(cell) || hill) && chunk.getBlockState(above).is(Blocks.SNOW)) return;
		if (hill) {
			slope.apply(chunk, pos, top, this.beds, stone);
			return;
		}
		switch (ground) {
			case KEEP -> {}
			case ROCK -> this.expose(chunk, pos, surfaceY, stone);
			case DIRT -> {
				if (side(cell) && exposedRock(top)) {
					ColumnDecorator.replaceSolid(chunk, pos, dirtOn(cell, top, pos.getX(), pos.getZ()));
					for (int below = 1; below < SOIL_BLOCKS; below++) {
						if (!exposedRock(chunk.getBlockState(pos.setY(surfaceY - below)))) break;
						ColumnDecorator.replaceSolid(chunk, pos, Blocks.DIRT.defaultBlockState());
					}
				} else layDirt(chunk, pos, surfaceY, top);
			}
			case SCREE -> {
				Holder<Biome> biome = biomeAtTop.get();
				if (this.phacelle) {
					// Only the top two blocks of exposed beds receive the deposit.
					if (top.is(RTFBlockTags.ERODIBLE) && !exposedRock(top)) {
						if (rock(this.config, this.random, cell, pos.getX(), pos.getZ())) this.expose(chunk, pos, surfaceY, stone);
						else if (dirt(this.config, this.random, cell, pos.getX(), pos.getZ())) layDirt(chunk, pos, surfaceY, top);
					}
				} else if (dirt(this.config, this.random, cell, pos.getX(), pos.getZ()) && !snowy(top, biome, above)) {
					layDirt(chunk, pos, surfaceY, top);
				}
				layScree(chunk, pos, surfaceY, this.screeAt(cell, top, biome, above));
			}
		}
		if (riverBank(cell) || apron(cell)) supportBank(chunk, pos, surfaceY, stone);
	}

	private void expose(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int surfaceY, BlockState stone) {
		if (this.beds != null) exposeBeds(chunk, pos, surfaceY, this.beds);
		else exposeRock(chunk, pos, surfaceY, this.plainStone ? stone : null);
	}

	private static boolean screeSurface(BlockState top) {
		return exposedRock(top) || top.is(BlockTags.DIRT) || top.is(Blocks.GRAVEL);
	}

	static boolean exposedRock(BlockState top) {
		return top.is(RTFBlockTags.ROCK) || top.is(BlockTags.BASE_STONE_OVERWORLD)
			|| top.is(Blocks.STONE) || top.is(Blocks.GRANITE) || top.is(Blocks.DIORITE) || top.is(Blocks.ANDESITE);
	}

	private static boolean side(Cell cell) {
		return (cell.fluvialClass & ColumnClass.SIDE) != 0;
	}

	private boolean protectedSide(Cell cell) {
		return cell.fluvialRill != null || FluvialLandform.holdsWater(cell.fluvialLandform) || cell.fluvialLandform == FluvialLandform.SEA
			|| cell.terrain == TerrainType.VOLCANO_PIPE || cell.terrain.isRiver() || cell.terrain.isWetland()
			|| ErodeFeature.hasDressedSurface(cell, this.levels.scale(cell.height), this.minY, this.maxYExclusive);
	}

	/** Ground that belongs to water or already has a material of its own. */
	private boolean shaped(Cell cell) {
		if (cell.terrain.isRiver() || cell.terrain.isWetland() || cell.terrain == TerrainType.VOLCANO_PIPE) return true;
		if (apron(cell)) {
			return cell.fluvialRill != null || cell.fluvialGorgeWall || cell.fluvialTerraceLevel != 0
				|| FluvialLandform.holdsWater(cell.fluvialLandform) || cell.fluvialLandform == FluvialLandform.SEA
				|| ErodeFeature.hasDressedSurface(cell, this.levels.scale(cell.height), this.minY, this.maxYExclusive);
		}
		if (riverBank(cell)) return false;
		// The walls of a gorge reach down to its water, and they are what shows the rock there.
		if (cell.fluvialLandform == FluvialLandform.BANK && !cell.fluvialGorgeWall) return true;
		return switch (cell.fluvialLandform) {
			case FluvialLandform.NONE, FluvialLandform.WALL, FluvialLandform.BANK ->
				ErodeFeature.hasDressedSurface(cell, this.levels.scale(cell.height), this.minY, this.maxYExclusive);
			default -> true;
		};
	}

	static boolean ledge(Cell cell) {
		return (cell.fluvialClass & ColumnClass.LEDGE) != 0;
	}

	static boolean apron(Cell cell) {
		return ColumnClass.place(cell.fluvialClass) == ColumnClass.PLACE_SCREE;
	}

	static boolean riverBank(Cell cell) {
		return cell.fluvialSurface() && Float.isFinite(cell.fluvialBankBaseHeight) && switch (cell.fluvialLandform) {
			case FluvialLandform.NONE, FluvialLandform.WALL, FluvialLandform.BANK, FluvialLandform.SHORE -> true;
			default -> false;
		};
	}

	static boolean rock(ErodeFeature.Config config, Noise random, Cell cell, int x, int z) {
		return slope(cell) + slopeNoise(config, random, x, z) > config.rockSteepness()
			|| above(height(cell) + heightNoise(config, random, x, z), config.rockVar(), config.rockMin(), x, z);
	}

	static boolean dirt(ErodeFeature.Config config, Noise random, Cell cell, int x, int z) {
		return slope(cell) + slopeNoise(config, random, x, z) > config.dirtSteepness()
			&& above(height(cell) + heightNoise(config, random, x, z), config.dirtVar(), config.dirtMin(), x, z);
	}

	private boolean screeOnSlope(Cell cell, int x, int z) {
		if (cell.riverMask < 1.0F || cell.terrain.isLake() || cell.terrain.isDeepOcean() || cell.terrain.isShallowOcean()
				|| cell.fluvialLandform == FluvialLandform.BANK) return false;
		return cell.sediment > 0
			&& cell.gradient + this.random.compute(x, z, 1) * PHACELLE_SCREE_NOISE >= this.config.screeSteepness()
			&& cell.sediment + this.random.compute(x, z, 2) * PHACELLE_SCREE_NOISE > this.config.screeValue()
			&& !FluvialFeatureGuard.refusesRock(this.context, x, z);
	}

	static boolean dropletScree(ErodeFeature.Config config, Noise random, Cell cell, int x, int z) {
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

	/** Puts the bed of each height in place of the soil, from the top down to the uppermost rock below it. */
	private static void exposeBeds(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int surfaceY, RockBeds beds) {
		int shift = beds.shift(pos.getX(), pos.getZ());
		for (int below = 0; below < SEARCH_BLOCKS; below++) {
			pos.setY(surfaceY - below);
			if (below >= SOIL_BLOCKS && chunk.getBlockState(pos).is(RTFBlockTags.ROCK)) return;
			ColumnDecorator.replaceSolid(chunk, pos, beds.at(shift + pos.getY()));
		}
	}

	static void layDirt(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int surfaceY, BlockState top) {
		BlockState material = dirtOn(top);
		if (material != top) ColumnDecorator.fillDownSolid(chunk, pos, surfaceY, surfaceY - DIRT_BLOCKS, material);
	}

	static void layScree(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int surfaceY, BlockState material) {
		ColumnDecorator.fillDownSolid(chunk, pos, surfaceY, surfaceY - SCREE_BLOCKS, material);
	}
}
