package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.stream.Stream;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidStructure;
import net.minecraft.world.level.levelgen.structure.structures.IglooStructure;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.structures.JungleTempleStructure;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftStructure;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentStructure;
import net.minecraft.world.level.levelgen.structure.structures.OceanRuinStructure;
import net.minecraft.world.level.levelgen.structure.structures.RuinedPortalStructure;
import net.minecraft.world.level.levelgen.structure.structures.ShipwreckStructure;
import net.minecraft.world.level.levelgen.structure.structures.SwampHutStructure;
import net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionStructure;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.PresetStructurePlacement;

/**
 * The checks that the game makes before it loads a chunk for a structure ({@link Structure#findValidGenerationPoint}), for thousands of
 * chunks in a row. One search has its own.
 *
 * <p>Most structures ask for the height of the terrain first, which is what costs, and for the biome at that height last. In the
 * structures of the game the terrain decides only how high they start, not in which column. So the biomes of that column come first here:
 * where none of them fits at any height, the checks cannot pass. A structure of another mod may look for its place in its own way, and
 * RTF lets buried treasure start outside its biomes; for them the checks alone decide. The classes of other mods that are known to work
 * like those of the game count like them, but a search that finds nothing does not rely on that ({@link #trustNoOtherMod}).
 */
final class StartChecks {
	private static final Logger LOGGER = LogUtils.getLogger();
	private static final Set<Class<? extends Structure>> START_IN_ONE_COLUMN = Set.of(DesertPyramidStructure.class, IglooStructure.class,
		JigsawStructure.class, JungleTempleStructure.class, MineshaftStructure.class, OceanMonumentStructure.class, OceanRuinStructure.class,
		RuinedPortalStructure.class, ShipwreckStructure.class, SwampHutStructure.class, WoodlandMansionStructure.class);
	/** Classes of other mods with the same rule, by name. */
	static final Set<String> OTHER_MODS_START_IN_ONE_COLUMN = Set.of("dev.worldgen.lithostitched.worldgen.structure.AlternateJigsawStructure");

	private final ServerLevel level;
	private final ChunkGenerator generator;
	private final RandomState random;
	private final long seed;
	private final FlatLand flatLand;
	private final Structure movingRuins;
	private final ColumnBiomes biomes;
	/** The structures whose start column could not be found because a check failed on the flat land. */
	private final Set<Structure> withoutColumn = new HashSet<>();
	private Set<String> trustedClassNames;
	private boolean ruledOutForOtherMod;

	/** @param trustedClassNames {@link #OTHER_MODS_START_IN_ONE_COLUMN}, or what a test puts in its place */
	StartChecks(ServerLevel level, GeneratorContext context, ChunkGenerator generator, RandomState random, long seed,
			Set<String> trustedClassNames) {
		this.level = level;
		this.generator = generator;
		this.random = random;
		this.seed = seed;
		this.flatLand = new FlatLand(generator);
		this.movingRuins = context.preset.rulesVersion() >= WorldRules.STRUCTURE_PLACES
			? level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(BuiltinStructures.TRAIL_RUINS) : null;
		this.biomes = new ColumnBiomes(generator, random.sampler(), context);
		this.trustedClassNames = trustedClassNames;
	}

	/**
	 * From now on the checks alone decide about every structure of another mod.
	 *
	 * @return whether the biomes have ruled out a place for one of them before
	 */
	boolean trustNoOtherMod() {
		this.trustedClassNames = Set.of();
		return this.ruledOutForOtherMod;
	}

	/**
	 * Whether the checks of the structure pass in the chunk, on the terrain that the search on this thread reads now.
	 *
	 * @throws HydrologySearch.Unavailable where that is not decided
	 */
	boolean pass(Structure structure, ChunkPos chunk) {
		if (!this.biomeCanFit(structure, chunk)) return false;
		if (structure.findValidGenerationPoint(this.start(this.generator, chunk, structure.biomes()::contains)).isPresent()) return true;
		return structure == this.movingRuins && this.nearbyRuinsBiome(chunk);
	}

	/** The first jigsaw origin is the chunk corner. Check the edges and corners of its attempt square. */
	private boolean nearbyRuinsBiome(ChunkPos chunk) {
		int radius = PresetStructurePlacement.TRAIL_RADIUS;
		BiomeSource source = this.generator.getBiomeSource();
		for (int dz = -radius; dz <= radius; dz += radius) {
			for (int dx = -radius; dx <= radius; dx += radius) {
				if (dx == 0 && dz == 0) continue;
				int x = chunk.getMinBlockX() + dx, z = chunk.getMinBlockZ() + dz;
				int y = this.generator.getFirstOccupiedHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, this.level, this.random);
				if (this.movingRuins.biomes().contains(source.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y),
						QuartPos.fromBlock(z), this.random.sampler()))) return true;
			}
		}
		return false;
	}

	/** False only where no height of the column that the structure would start in has a biome that it accepts. */
	boolean biomeCanFit(Structure structure, ChunkPos chunk) {
		// A later attempt can start outside the first column and its biomes.
		if (structure == this.movingRuins) return true;
		boolean ofOtherMod = this.trustedClassNames.contains(structure.getClass().getName());
		if (!ofOtherMod && !START_IN_ONE_COLUMN.contains(structure.getClass()) || this.withoutColumn.contains(structure)) return true;
		this.flatLand.read = false;
		Optional<Structure.GenerationStub> start;
		try {
			start = structure.findValidGenerationPoint(this.start(this.flatLand, chunk, biome -> true));
		} catch (HydrologySearch.Unavailable | HydrologySearch.Limit ofTheSearch) {
			throw ofTheSearch;
		} catch (RuntimeException | LinkageError failure) {
			// Another mod can have changed the check so that it needs the generator of the level. That one it gets below.
			this.withoutColumn.add(structure);
			LOGGER.info("/locate checks {} without reading its biomes first, which has failed", structure.type(), failure);
			return true;
		}
		// Where the flat land does not do, the terrain may. And without looking at the terrain the checks cost next to nothing on the land.
		if (start.isEmpty() || !this.flatLand.read && HydrologySearch.readsLand()) return true;
		BlockPos column = start.get().position();
		boolean fits = this.biomes.at(column.getX(), column.getZ()).stream().anyMatch(structure.biomes()::contains);
		if (!fits && ofOtherMod) this.ruledOutForOtherMod = true;
		return fits;
	}

	private Structure.GenerationContext start(ChunkGenerator terrain, ChunkPos chunk, Predicate<Holder<Biome>> biomes) {
		return new Structure.GenerationContext(this.level.registryAccess(), terrain, terrain.getBiomeSource(), this.random,
			this.level.getStructureManager(), this.seed, chunk, this.level, biomes);
	}

	/**
	 * Land on which every structure of the game finds its place, and which knows whether it was asked for. Everything else is as in the
	 * level, because the lots that a structure draws, and with them its column, depend on it.
	 */
	static final class FlatLand extends ChunkGenerator {
		/** A mansion does not start below it. */
		private static final int MANSION_MIN_Y = 60;

		private final ChunkGenerator level;
		private final int height;
		private final NoiseColumn column;
		boolean read;

		FlatLand(ChunkGenerator level) {
			super(new AnyBiome(level.getBiomeSource()));
			this.level = level;
			this.height = Math.max(level.getMinY(), Math.max(level.getSeaLevel(), MANSION_MIN_Y)) + 1;
			BlockState[] ground = new BlockState[this.height - level.getMinY()];
			Arrays.fill(ground, Blocks.STONE.defaultBlockState());
			this.column = new NoiseColumn(level.getMinY(), ground);
		}

		@Override
		public int getBaseHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor bounds, RandomState random) {
			this.read = true;
			return this.height;
		}

		@Override
		public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor bounds, RandomState random) {
			this.read = true;
			return this.column;
		}

		@Override
		public int getSeaLevel() {
			return this.level.getSeaLevel();
		}

		@Override
		public int getMinY() {
			return this.level.getMinY();
		}

		@Override
		public int getGenDepth() {
			return this.level.getGenDepth();
		}

		@Override
		public void addDebugScreenInfo(List<String> lines, RandomState random, BlockPos position) { }

		@Override
		protected MapCodec<? extends ChunkGenerator> codec() {
			throw new UnsupportedOperationException();
		}

		@Override
		public CompletableFuture<ChunkAccess> fillFromNoise(Blender blender, RandomState random, StructureManager structures, ChunkAccess chunk) {
			throw new UnsupportedOperationException();
		}

		@Override
		public void applyCarvers(WorldGenRegion region, long seed, RandomState random, BiomeManager biomes, StructureManager structures,
				ChunkAccess chunk, GenerationStep.Carving step) {
			throw new UnsupportedOperationException();
		}

		@Override
		public void buildSurface(WorldGenRegion region, StructureManager structures, RandomState random, ChunkAccess chunk) {
			throw new UnsupportedOperationException();
		}

		@Override
		public void spawnOriginalMobs(WorldGenRegion region) {
			throw new UnsupportedOperationException();
		}
	}

	/** The same biome everywhere, because the column does not depend on it, and none around a place, where a monument would look for others. */
	private static final class AnyBiome extends BiomeSource {
		private final BiomeSource level;
		private final Holder<Biome> biome;

		AnyBiome(BiomeSource level) {
			this.level = level;
			this.biome = level.possibleBiomes().iterator().next();
		}

		@Override
		public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ, Climate.Sampler sampler) {
			return this.biome;
		}

		@Override
		public Set<Holder<Biome>> getBiomesWithin(int x, int y, int z, int radius, Climate.Sampler sampler) {
			return Set.of();
		}

		@Override
		protected Stream<Holder<Biome>> collectPossibleBiomes() {
			return this.level.possibleBiomes().stream();
		}

		@Override
		protected MapCodec<? extends BiomeSource> codec() {
			throw new UnsupportedOperationException();
		}
	}
}
