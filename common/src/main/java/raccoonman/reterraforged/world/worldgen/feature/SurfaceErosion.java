package raccoonman.reterraforged.world.worldgen.feature;

import java.util.function.IntFunction;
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
import raccoonman.reterraforged.world.worldgen.surface.fluvial.GlacierBlocks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.ConeTerrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;
import raccoonman.reterraforged.world.worldgen.surface.VolcanoCaldera;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFeatureGuard;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverCover;

/**
 * The surface settings of a preset: where the ground is bare rock, coarse dirt or scree. Generation applies it to every finished surface,
 * and whoever shows a column without its chunk asks {@link #surfaceAt} for the same block. It keeps the preset's values of the moment it was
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
	private final boolean coneOnly;
	private final int slopeSeed;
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
		this.coneOnly = !isOn(context.preset) && context.preset.stratovolcanoEnabled();
		this.slopeSeed = context.seed.root() + 731;
		this.minY = -properties.worldDepth;
		this.maxYExclusive = WorldHeight.get(properties);
	}

	/** The dry surface pass. A volcanic deposit is present even where the slope decorator is off. */
	@Nullable
	public static SurfaceErosion of(@Nullable GeneratorContext context) {
		return context != null && (isOn(context.preset) || context.preset.stratovolcanoEnabled()) ? new SurfaceErosion(context) : null;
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
		if (this.coneOnly) return Ground.KEEP;
		return this.cover(cell, top, biome, aboveGround, null).ground;
	}

	/** Generation looks up the biome only where the column could change. */
	private @Nullable SlopeCover cover(Cell cell, BlockState top, @Nullable Holder<Biome> known, BlockPos aboveGround,
			@Nullable Writer writer) {
		if ((cell.fluvialFlags & Cell.BLUFF) != 0) return SlopeCover.KEEP;
		int surfaceY = aboveGround.getY() - 1;
		if (surfaceY < this.levels.waterY || surfaceY > this.levels.scale(cell.height)) return SlopeCover.KEEP;
		boolean soil = top.is(RTFBlockTags.ERODIBLE);
		boolean side = side(cell);
		boolean bare = side && exposedRock(top);
		boolean ordinary = soil || bare || this.phacelle && screeSurface(top);
		boolean hill = this.slopeCover && SlopeCover.eligible(cell, top, surfaceY, this.levels.worldHeight) && !side && !this.shaped(cell)
			&& (soil || exposedRock(top));
		if (!ordinary && !hill) return SlopeCover.KEEP;
		Ground ground;
		boolean coverRock = false;
		if (bare) {
			// A surface rule may already have left bare stone. Do not dress a cave below the planned floor.
			if (surfaceY + 1 < this.levels.scale(cell.height) || this.protectedSide(cell)) return SlopeCover.KEEP;
			ground = ValleyCover.ground(cell.fluvialClass, aboveGround.getX(), aboveGround.getZ());
			if (ground == Ground.ROCK) return SlopeCover.KEEP;
			if (ground == Ground.KEEP) ground = Ground.DIRT;
		} else {
			ground = this.at(aboveGround.getX(), aboveGround.getZ(), cell);
			// Only exposed rock can regain soil. Existing turf, dirt and scree keep their own rules.
			coverRock = hill && (soil ? ground == Ground.ROCK : !ordinary || ground != Ground.SCREE);
			if (!coverRock && (ground == Ground.KEEP || !soil && ground != Ground.SCREE)) return SlopeCover.KEEP;
		}
		Holder<Biome> biome = writer == null ? known : (writer.biome = writer.biomeAtTop.get());
		if (biome == null) return null;
		if (spares(biome) || (side || apron(cell)) && biome.is(Biomes.ERODED_BADLANDS)) return SlopeCover.KEEP;
		// A biome can supply its own bare rock. Erodible soil follows the slope in every biome.
		if ((bare || coverRock && !soil)
				&& !biome.is(key -> "minecraft".equals(key.location().getNamespace()))) return SlopeCover.KEEP;
		if (coverRock) {
			if (!biome.is(Biomes.ERODED_BADLANDS) && !snowy(top, biome, aboveGround)) {
				return SlopeCover.choose(cell, aboveGround, soil && !top.is(Blocks.COARSE_DIRT), this.slopeSeed, this.levels.worldHeight);
			}
			if (!soil) return SlopeCover.KEEP;
		}
		boolean needsMildGround = this.phacelle || !this.baresSnowyGround || ground == Ground.DIRT || side || riverBank(cell) || apron(cell);
		return needsMildGround && snowy(top, biome, aboveGround) ? SlopeCover.KEEP : SlopeCover.ordinary(ground);
	}

	/**
	 * What the terrain alone makes of a column's ground. It is not enough to know what lies there: that also takes the top block, the biome
	 * and the preset's choice for snowy ground, see {@link #ground}.
	 *
	 * @param cell the column's finished cell, as a tile gives it
	 * @return never null
	 */
	public Ground at(int blockX, int blockZ, Cell cell) {
		var bank = RiverCover.bank(cell);
		if (bank == RiverCover.Bank.FACE || apron(cell) && bank != RiverCover.Bank.APRON) return Ground.KEEP;
		if (side(cell)) return this.protectedSide(cell) ? Ground.KEEP : ValleyCover.ground(cell.fluvialClass, blockX, blockZ);
		if (ledge(cell) || this.shaped(cell)) return Ground.KEEP;
		if (bank == RiverCover.Bank.APRON) return this.levels.riverFaceCover ? ValleyCover.apron(cell, blockX, blockZ) : Ground.SCREE;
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
		var field = this.context.generator.getHeightmap().volcanoes();
		boolean cones = field != null && field.intersects(chunkPos.getMinBlockX(), chunkPos.getMinBlockZ(), chunkPos.getMaxBlockX(), chunkPos.getMaxBlockZ());
		if (this.coneOnly && !cones) return;
		var terrain = this.context.cache.provideAtChunk(chunkPos.x, chunkPos.z).getChunkReader(chunkPos.x, chunkPos.z);
		var cell = new Cell();
		var pos = new BlockPos.MutableBlockPos();
		var above = new BlockPos.MutableBlockPos();
		var writer = new Writer(chunk, pos, above, () -> biomes.getBiome(pos));
		boolean readRock = this.phacelle || this.slopeCover || this.context.fluvialOverlay() != null;
		for (int x = 0; x < CHUNK; x++) {
			for (int z = 0; z < CHUNK; z++) {
				int blockX = chunkPos.getBlockX(x), blockZ = chunkPos.getBlockZ(z);
				int surfaceY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z);
				// These two only save reading: ground(...) asks them again.
				if (surfaceY < this.levels.waterY) continue;
				BlockState top = chunk.getBlockState(pos.set(blockX, surfaceY, blockZ));
				boolean ordinary = top.is(RTFBlockTags.ERODIBLE) || readRock && exposedRock(top)
					|| this.phacelle && (top.is(BlockTags.DIRT) || top.is(Blocks.GRAVEL));
				if (!ordinary && !(cones && (top.is(Blocks.GRAVEL) || top.is(Blocks.SAND) || top.is(Blocks.TUFF)))) continue;
				terrain.read(x, z, cell);
				if (!ordinary && !(cell.terrain instanceof ConeTerrain)
						&& !(this.levels.craterFloor && cell.terrain == TerrainType.VOLCANO_PIPE)) continue;
				above.set(blockX, surfaceY + 1, blockZ);
				this.applyColumn(writer, cell, top, stone);
			}
		}
	}

	/** The reusable cursor of the writing pass. Prediction never creates or keeps one. */
	static final class Writer implements IntFunction<BlockState> {
		final ChunkAccess chunk;
		final BlockPos.MutableBlockPos pos;
		private final BlockPos above;
		final Supplier<Holder<Biome>> biomeAtTop;
		private Holder<Biome> biome;

		Writer(ChunkAccess chunk, BlockPos.MutableBlockPos pos, BlockPos above, Supplier<Holder<Biome>> biomeAtTop) {
			this.chunk = chunk;
			this.pos = pos;
			this.above = above;
			this.biomeAtTop = biomeAtTop;
		}

		@Override public BlockState apply(int depth) {
			return this.chunk.getBlockState(this.pos.setY(this.above.getY() - 1 - depth));
		}
	}

	/**
	 * The top block after surface erosion, for a caller on either side without a world or a chunk.
	 * Any number of threads may ask. No argument is changed or retained.
	 *
	 * @param finished the finished cell from the terrain tile
	 * @param aboveGround world block position one above the ground, as for {@link #ground}. This is the snow-line sample.
	 * @param rules the ground block one below aboveGround as left by surface rules, before erosion
	 * @param biome the biome at the ground block
	 * @param above the state at aboveGround, including air
	 * @param stone the world's default stone
	 * @param below original states at positive depths in blocks from the ground. A falling bank may ask for 1,
	 *              and rock without beds may ask for 3 through 31. May be null or answer null for missing data.
	 * @return the resulting state, rules itself for untouched ground, or null if a needed input is missing
	 */
	public @Nullable BlockState surfaceAt(Cell finished, BlockPos aboveGround, BlockState rules, @Nullable Holder<Biome> biome,
			@Nullable BlockState above, @Nullable BlockState stone, @Nullable IntFunction<BlockState> below) {
		if (rules == null) return null;
		// WORLD_SURFACE_WG selects the uppermost non-air block, including snow and water.
		if (above != null && !above.isAir()) return rules;
		if (finished == null || aboveGround == null) return null;
		return this.surfaceAt(finished, aboveGround, rules, biome, above, stone, below, null);
	}

	void applyColumn(ChunkAccess chunk, Cell cell, BlockPos.MutableBlockPos pos, BlockPos above, BlockState top,
			Supplier<Holder<Biome>> biomeAtTop, BlockState stone) {
		this.applyColumn(new Writer(chunk, pos, above, biomeAtTop), cell, top, stone);
	}

	private void applyColumn(Writer writer, Cell cell, BlockState top, BlockState stone) {
		this.surfaceAt(cell, writer.above, top, null, null, stone, writer, writer);
	}

	private @Nullable BlockState surfaceAt(Cell cell, BlockPos aboveGround, BlockState top, @Nullable Holder<Biome> biome,
			@Nullable BlockState above, @Nullable BlockState stone, @Nullable IntFunction<BlockState> below, @Nullable Writer writer) {
		if (cell.fluvialLandform == FluvialLandform.GLACIER) {
			var overlay = this.context.fluvialOverlay();
			if (overlay == null || writer != null) return top;
			long ice = overlay.glacier(aboveGround.getX(), aboveGround.getZ());
			return ice == 0 ? top : GlacierBlocks.top(ice);
		}
		var cone = ConeCover.deposit(this.context, cell, aboveGround.getX(), aboveGround.getZ());
		if (cone != null && ConeCover.dry(cell) && aboveGround.getY() > this.levels.waterY) {
			// Lay the flank first in the fringe. Only the floor has its own unconditional cover.
			if (cell.terrain == TerrainType.VOLCANO_PIPE
					&& VolcanoCaldera.floor(this.context, aboveGround.getX(), aboveGround.getY(), aboveGround.getZ())) return top;
			return ConeCover.surface(cone, cell, this.levels.worldHeight, this.slopeSeed, !this.coneOnly, aboveGround, top, biome, above, below, writer);
		}
		if (this.coneOnly) return top;
		SlopeCover cover = this.cover(cell, top, biome, aboveGround, writer);
		if (cover == null) return null;
		if (cover == SlopeCover.KEEP || cover == SlopeCover.OUTCROP && exposedRock(top)) return top;
		if (writer == null && above == null) return null;
		if (this.phacelle || side(cell) || apron(cell) || cover.selected()) {
			if (writer != null) above = writer.chunk.getBlockState(aboveGround);
			if (above.is(Blocks.SNOW)) return top;
		}
		if (cover.selected()) return cover.surfaceAt(aboveGround, top, this.beds, stone, writer);

		int y = aboveGround.getY() - 1;
		int x = aboveGround.getX(), z = aboveGround.getZ();
		BlockState material;
		switch (cover.ground) {
			case ROCK -> material = this.expose(writer, aboveGround, stone, below);
			case DIRT -> {
				material = dirtOn(cell, top, x, z);
				if (writer != null) {
					if (side(cell) && exposedRock(top)) {
						ColumnDecorator.replaceSolid(writer.chunk, writer.pos, material);
						for (int d = 1; d < SOIL_BLOCKS; d++) {
							if (!exposedRock(writer.apply(d))) break;
							ColumnDecorator.replaceSolid(writer.chunk, writer.pos, Blocks.DIRT.defaultBlockState());
						}
					} else if (material != top) {
						ColumnDecorator.fillDownSolid(writer.chunk, writer.pos, y, y - DIRT_BLOCKS, material);
					}
				}
			}
			case SCREE -> {
				if (writer != null) {
					biome = writer.biome;
					if (this.phacelle) {
						if (top.is(RTFBlockTags.ERODIBLE) && !exposedRock(top)) {
							if (rock(this.config, this.random, cell, x, z)) this.expose(writer, aboveGround, stone, below);
							else if (dirt(this.config, this.random, cell, x, z)) layDirt(writer.chunk, writer.pos, y, top);
						}
					} else if (dirt(this.config, this.random, cell, x, z) && !snowy(top, biome, aboveGround)) {
						layDirt(writer.chunk, writer.pos, y, top);
					}
				}
				material = this.screeAt(cell, top, biome, aboveGround);
				if (writer != null) layScree(writer.chunk, writer.pos, y, material);
			}
			default -> throw new AssertionError(cover);
		}
		boolean bank = riverBank(cell) || apron(cell);
		if ((writer == null || bank) && (top.isAir() || !top.getFluidState().isEmpty())) material = top;
		if (material == null || !bank) return material;
		return this.supportBank(writer, y, material, stone, below, cover.ground != Ground.DIRT || material != top);
	}

	// A column of gravel over a cave needs one solid block. Only a gap immediately below can change the top.
	private @Nullable BlockState supportBank(@Nullable Writer writer, int top, BlockState material, @Nullable BlockState stone,
			@Nullable IntFunction<BlockState> below, boolean coversSecond) {
		int min = writer == null ? this.minY : writer.chunk.getMinBuildHeight();
		int depth = 0;
		BlockState state = material;
		while (state.getBlock() instanceof FallingBlock && top - depth > min) {
			if (writer == null && depth > 0) return material;
			if (below == null || (state = below.apply(++depth)) == null) return null;
			// A solid second block would have received the same falling material in the writing pass.
			if (writer == null && coversSecond && !state.isAir() && state.getFluidState().isEmpty()) return material;
		}
		if (depth > 0 && FallingBlock.isFree(state)) {
			if (writer != null) writer.chunk.setBlockState(writer.pos.setY(top - depth + 1), stone, false);
			if (depth == 1) return stone;
		}
		return material;
	}

	private @Nullable BlockState expose(@Nullable Writer writer, BlockPos above, @Nullable BlockState stone,
			@Nullable IntFunction<BlockState> below) {
		int y = above.getY() - 1;
		if (this.beds != null) {
			int shift = this.beds.shift(above.getX(), above.getZ());
			if (writer != null) exposeBeds(writer.chunk, writer.pos, y, this.beds, shift);
			return this.beds.at(shift + y);
		}
		return exposeRock(writer == null ? null : writer.chunk, writer == null ? null : writer.pos, y, this.plainStone, stone, below);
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
		exposeRock(chunk, pos, surfaceY, instead != null, instead, null);
	}

	private static @Nullable BlockState exposeRock(@Nullable ChunkAccess chunk, @Nullable BlockPos.MutableBlockPos pos, int surfaceY,
			boolean plain, @Nullable BlockState stone, @Nullable IntFunction<BlockState> below) {
		int depth = SEARCH_BLOCKS;
		BlockState material = Blocks.GRAVEL.defaultBlockState();
		for (int d = SOIL_BLOCKS; d < SEARCH_BLOCKS; d++) {
			BlockState state = chunk != null ? chunk.getBlockState(pos.setY(surfaceY - d)) : below == null ? null : below.apply(d);
			if (state == null) return null;
			if (state.is(RTFBlockTags.ROCK)) {
				material = plain ? stone : state;
				depth = d + 1;
				break;
			}
		}
		if (chunk != null) ColumnDecorator.fillDownSolid(chunk, pos, surfaceY, surfaceY - depth, material);
		return material;
	}

	/** Puts the bed of each height in place of the soil, from the top down to the uppermost rock below it. */
	private static void exposeBeds(ChunkAccess chunk, BlockPos.MutableBlockPos pos, int surfaceY, RockBeds beds, int shift) {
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
