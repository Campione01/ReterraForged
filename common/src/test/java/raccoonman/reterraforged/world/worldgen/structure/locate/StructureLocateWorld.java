package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.storage.ChunkScanAccess;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelStorageSource;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;
import raccoonman.reterraforged.world.worldgen.densityfunction.RTFDensityFunctions;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import sun.misc.Unsafe;

/** RTF's terrain with the structures, biomes and tags of the game, and as much of a level as a structure search uses. */
final class StructureLocateWorld implements AutoCloseable {
	static final long SEED = 42;
	private static final int MIN_Y = -64, HEIGHT = 384, SEA_LEVEL = 63, BLOCKS_PER_HEIGHT = 256;

	final Hydrology hydrology = new Hydrology();
	final RegistryAccess registries;
	final GeneratorContext context;
	final NoiseBasedChunkGenerator generator;
	final RandomState random;
	final StructureTemplateManager templates;
	final TestLevel level;
	/** Possible in this dimension, but nowhere on this terrain. */
	final Holder<Biome> nowhere;
	/** The chunk system: what it was asked to load, and the chunks whose starts it made. */
	final Set<ChunkPos> tickets = ConcurrentHashMap.newKeySet();
	final Queue<ChunkPos> made = new ConcurrentLinkedQueue<>();
	/** Chunks in which every start comes out invalid, chunks that fail while their starts are made, and chunks whose loading is cancelled. */
	final Set<ChunkPos> withoutStarts = ConcurrentHashMap.newKeySet(), broken = ConcurrentHashMap.newKeySet(), cancelled = ConcurrentHashMap.newKeySet();
	final Map<ChunkPos, CompoundTag> stored = new ConcurrentHashMap<>();
	/** What the chunk system waits for before it makes starts. */
	volatile CompletableFuture<Void> chunkSystemReady = CompletableFuture.completedFuture(null);
	/** How many places the game's own search has looked at. */
	final AtomicInteger searchedByTheGame = new AtomicInteger();
	/** For a test that types commands. */
	@Nullable MinecraftServer server;

	private final ExecutorService workers = Executors.newFixedThreadPool(2);
	private final MultiPackResourceManager resources;
	private final LevelStorageSource.LevelStorageAccess storage;
	private ChunkGeneratorStructureState state;

	/**
	 * @param folder an empty one
	 */
	StructureLocateWorld(Path folder) throws Exception {
		this(folder, true);
	}

	StructureLocateWorld(Path folder, boolean realistic) throws Exception {
		this(folder, realistic, preset -> {});
	}

	StructureLocateWorld(Path folder, boolean realistic, Consumer<Preset> configure) throws Exception {
		TestContexts.bootstrapMinecraft();
		var packs = ServerPacksSource.createVanillaTrustedRepository();
		packs.reload();
		packs.setSelected(List.of("vanilla"));
		this.resources = new MultiPackResourceManager(PackType.SERVER_DATA, packs.openAllSelected());
		this.storage = LevelStorageSource.createDefault(folder).createAccess("structure-locate");
		this.templates = new StructureTemplateManager(this.resources, this.storage, DataFixers.getDataFixer(), BuiltInRegistries.BLOCK.asLookup());
		var layers = RegistryLayer.createRegistryAccess();
		var worldgen = new ArrayList<Registry<?>>(List.of(new MappedRegistry<>(RTFRegistries.STRUCTURE_RULE, Lifecycle.stable()).freeze()));
		RegistryDataLoader.load(this.resources, layers.getAccessForLoading(RegistryLayer.WORLDGEN), RegistryDataLoader.WORLDGEN_REGISTRIES)
			.registries().forEach(entry -> worldgen.add(entry.value()));
		this.registries = layers.replaceFrom(RegistryLayer.WORLDGEN, new RegistryAccess.ImmutableRegistryAccess(worldgen).freeze()).compositeAccess();
		Registry<Biome> biomes = this.registries.registryOrThrow(Registries.BIOME);
		Map<TagKey<Biome>, List<Holder<Biome>>> tags = new HashMap<>();
		new TagLoader<Holder<Biome>>(biomes::getHolder, Registries.tagsDirPath(Registries.BIOME)).loadAndBuild(this.resources)
			.forEach((name, members) -> tags.put(TagKey.create(Registries.BIOME, name), List.copyOf(members)));
		biomes.bindTags(tags);

		var preset = realistic ? TestContexts.preset() : TestContexts.preset().forNewWorld();
		configure.accept(preset);
		this.context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), (int) SEED, TestContexts.TILE_SIZE,
			TestContexts.BATCH_COUNT, false, realistic ? this.hydrology : null);
		this.nowhere = biomes.getHolderOrThrow(Biomes.THE_VOID);
		var climates = new ArrayList<Pair<Climate.ParameterPoint, Holder<Biome>>>(this.registries.registryOrThrow(
			Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST).getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD).parameters().values());
		climates.add(Pair.of(Climate.parameters(2, 2, 2, 2, 2, 2, 1), this.nowhere));
		var settings = settings(this.context);
		this.generator = new NoiseBasedChunkGenerator(MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(climates)), Holder.direct(settings));
		this.random = RandomState.create(settings, this.registries.lookupOrThrow(Registries.NOISE), SEED);
		this.level = allocate(TestLevel.class);
		this.level.world = this;
		this.level.chunks = allocate(TestChunks.class);
		this.level.chunks.world = this;
		this.use();
	}

	/** Stone up to the height of the terrain, and the climate as RTF's own router has it. */
	private static NoiseGeneratorSettings settings(GeneratorContext context) {
		var dummy = NoiseGeneratorSettings.dummy();
		DensityFunction none = DensityFunctions.zero();
		DensityFunction depth = DensityFunctions.add(DensityFunctions.yClampedGradient(MIN_Y, MIN_Y + HEIGHT, 1.5, -1.5),
			DensityFunctions.add(DensityFunctions.constant(-1.00375), DensityFunctions.mul(DensityFunctions.constant(2.0),
				RTFDensityFunctions.clampToNearestUnit(read(context, Field.HEIGHT), BLOCKS_PER_HEIGHT))));
		var router = new NoiseRouter(none, none, none, none, read(context, Field.TEMPERATURE), read(context, Field.MOISTURE),
			read(context, Field.CONTINENT), read(context, Field.EROSION), depth, read(context, Field.WEIRDNESS), none,
			DensityFunctions.interpolated(depth), none, none, none);
		return new NoiseGeneratorSettings(NoiseSettings.create(MIN_Y, HEIGHT, 1, 2), dummy.defaultBlock(), dummy.defaultFluid(), router,
			dummy.surfaceRule(), dummy.spawnTarget(), SEA_LEVEL, false, false, false, false);
	}

	private static DensityFunction read(GeneratorContext context, Field field) {
		return new CellSampler(() -> context.lookup, field);
	}

	/** Gives the level these structure sets, and nothing of the last test. */
	void use(StructureSet... sets) {
		this.state = ChunkGeneratorStructureState.createForFlat(this.random, SEED, this.generator.getBiomeSource(),
			List.of(sets).stream().map(Holder::direct));
		// A level keeps a tile for a minute, and its lookup what it has read there: longer than most tests take.
		this.context.cache.close();
		this.context.cache = new TileCache(TestContexts.TILE_SIZE, false, this.context.generator);
		this.context.lookup = new WorldLookup(this.context);
		this.hydrology.decided = true;
		this.hydrology.tiles.set(0);
		this.made.clear();
		this.withoutStarts.clear();
		this.broken.clear();
		this.cancelled.clear();
		this.stored.clear();
		this.chunkSystemReady = CompletableFuture.completedFuture(null);
	}

	/** Where the mixins apply: RTF's part of the random state finds this terrain, as it does in a level. */
	void bindRandomState() throws Exception {
		var context = RandomState.class.getDeclaredField("generatorContext");
		context.setAccessible(true);
		context.set(this.random, this.context);
	}

	Holder<Structure> structure(ResourceKey<Structure> name) {
		return this.registries.registryOrThrow(Registries.STRUCTURE).getHolderOrThrow(name);
	}

	/** What the game asks before it loads a chunk for a structure, on the terrain that this thread reads now. */
	boolean gameChecks(Structure structure, ChunkPos chunk) {
		return structure.findValidGenerationPoint(new Structure.GenerationContext(this.registries, this.generator, this.generator.getBiomeSource(),
			this.random, this.templates, SEED, chunk, this.level, structure.biomes()::contains)).isPresent();
	}

	/** The game's own search, which waits for the chunks that it needs, or takes a passed check for a start where hydrology is not decided. */
	Pair<BlockPos, Holder<Structure>> findAsTheGame(HolderSet<Structure> wanted, BlockPos origin, int radius) {
		if (this.hydrology.decided) return this.generator.findNearestMapStructure(this.level, wanted, origin, radius, false);
		try (var search = HydrologySearch.openStructureLocate(this.level, this.hydrology, () -> false); var land = HydrologySearch.readLand()) {
			return this.generator.findNearestMapStructure(this.level, wanted, origin, radius, false);
		}
	}

	private ChunkAccess makeStarts(ChunkPos chunk) {
		this.made.add(chunk);
		if (this.broken.contains(chunk)) throw new IllegalStateException("The starts of this chunk cannot be made");
		var starts = new ProtoChunk(chunk, UpgradeData.EMPTY, this.level, this.registries.registryOrThrow(Registries.BIOME), null);
		this.generator.createStructures(this.registries, this.state, this.level.structureManager(), starts, this.templates);
		if (this.withoutStarts.contains(chunk)) starts.setAllStarts(Map.of());
		return starts;
	}

	@Override
	public void close() throws Exception {
		this.workers.shutdownNow();
		this.context.close();
		this.storage.close();
		this.resources.close();
	}

	static <T> T allocate(Class<T> type) throws Exception {
		var unsafe = Unsafe.class.getDeclaredField("theUnsafe");
		unsafe.setAccessible(true);
		return type.cast(((Unsafe) unsafe.get(null)).allocateInstance(type));
	}

	/** Straight rivers and round lakes on half of the land, everywhere decided or nowhere. */
	static final class Hydrology implements FluvialOverlay, FluvialOverlay.Lazy {
		private static final int REGION = 2048, SPACING = 256, RIVER_WIDTH = 24, LAKE_RADIUS = 40, LAKE_INTERIOR_RADIUS = 34;
		volatile boolean decided = true;
		/** Leases that were not given back yet. */
		final AtomicInteger leases = new AtomicInteger();
		/** It is asked once for each tile that is made. */
		final AtomicInteger tiles = new AtomicInteger();

		private void read() {
			if (this.decided) return;
			if (HydrologySearch.activeResident(this)) throw HydrologySearch.unavailable();
			throw new AssertionError("Hydrology is computed for a search");
		}

		@Override
		public boolean owns(float x, float z) {
			this.read();
			return Math.floorMod((int) x, REGION) < REGION / 2;
		}

		private static boolean river(float z) {
			return Math.floorMod((int) z, SPACING) < RIVER_WIDTH;
		}

		private static boolean lake(float x, float z, int radius) {
			int dx = Math.floorMod((int) x, SPACING) - SPACING / 2, dz = Math.floorMod((int) z, SPACING) - (SPACING + RIVER_WIDTH) / 2;
			return dx * dx + dz * dz < radius * radius;
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			if (river(z)) FluvialMarks.channel(cell, RIVER_WIDTH);
			else if (lake(x, z, LAKE_RADIUS)) FluvialMarks.lake(cell, lake(x, z, LAKE_INTERIOR_RADIUS), 0.25F);
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			if (!river(z) && !lake(x, z, LAKE_RADIUS)) return false;
			cell.height = 0.23F;
			return true;
		}

		@Override
		public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
			this.tiles.incrementAndGet();
			this.read();
			return true;
		}

		@Override
		public ReadLease retain(float minX, float minZ, float maxX, float maxZ) {
			this.leases.incrementAndGet();
			var open = new AtomicBoolean(true);
			return () -> {
				if (open.getAndSet(false)) this.leases.decrementAndGet();
			};
		}

		@Override
		public RangeStatus classifyRange(int minX, int minZ, int maxX, int maxZ) {
			return this.decided ? RangeStatus.DECISIONS_READY : RangeStatus.NEEDS_PREPARATION;
		}

		@Override
		public boolean ready(int minX, int minZ, int maxX, int maxZ) {
			return this.decided;
		}

		@Override
		public void requireSearchReady(int x, int z) {
			this.read();
		}

		@Override
		public void request(int minX, int minZ, int maxX, int maxZ, Priority priority) {
			throw new AssertionError("A search asks for hydrology");
		}
	}

	static final class TestLevel extends ServerLevel {
		StructureLocateWorld world;
		TestChunks chunks;

		private TestLevel() { super(null, null, null, null, null, null, null, false, 0L, null, false, null); }
		@Override public int getMinBuildHeight() { return MIN_Y; }
		@Override public int getHeight() { return HEIGHT; }
		@Override public long getSeed() { return SEED; }
		@Override public MinecraftServer getServer() { return this.world.server; }
		@Override public RegistryAccess registryAccess() { return this.world.registries; }
		@Override public ServerChunkCache getChunkSource() { return this.chunks; }
		@Override public StructureTemplateManager getStructureManager() { return this.world.templates; }

		@Override
		public StructureManager structureManager() {
			return new StructureManager(this, new WorldOptions(SEED, true, false), null) {
				@Override
				public StructureCheckResult checkStructurePresence(ChunkPos chunk, Structure structure, StructurePlacement placement, boolean skipKnown) {
					world.searchedByTheGame.incrementAndGet();
					if (!world.gameChecks(structure, chunk)) return StructureCheckResult.START_NOT_PRESENT;
					return world.hydrology.decided ? StructureCheckResult.CHUNK_LOAD_NEEDED : StructureCheckResult.START_PRESENT;
				}
			};
		}
	}

	static final class TestChunks extends ServerChunkCache implements LocateChunkAccess, ChunkScanAccess {
		StructureLocateWorld world;

		private TestChunks() { super(null, null, null, null, null, null, 0, 0, false, null, null, null); }
		@Override public ChunkGenerator getGenerator() { return this.world.generator; }
		@Override public ChunkGeneratorStructureState getGeneratorState() { return this.world.state; }
		@Override public RandomState randomState() { return this.world.random; }
		@Override public ChunkScanAccess chunkScanner() { return this; }
		@Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) { return this.world.makeStarts(new ChunkPos(x, z)); }
		@Override public ChunkAccess reterraforged$readyLocateStarts(ChunkPos chunk) { return null; }
		@Override public ChunkAccess reterraforged$readyPreviewBiomes(int x, int z) { throw new AssertionError(); }

		@Override
		public CompletableFuture<Void> scanChunk(ChunkPos chunk, net.minecraft.nbt.StreamTagVisitor visitor) {
			CompoundTag stored = this.world.stored.get(chunk);
			if (stored != null) stored.acceptAsRoot(visitor);
			return CompletableFuture.completedFuture(null);
		}

		@Override
		public void reterraforged$addLocateTicket(ChunkPos chunk, long id) {
			if (!this.world.tickets.add(chunk)) throw new AssertionError("Second ticket for " + chunk);
		}

		@Override
		public void reterraforged$removeLocateTicket(ChunkPos chunk, long id) {
			if (!this.world.tickets.remove(chunk)) throw new AssertionError("No ticket for " + chunk);
		}

		@Override
		public CompletableFuture<ChunkResult<ChunkAccess>> reterraforged$locateStarts(ChunkPos chunk) {
			if (!this.world.tickets.contains(chunk)) throw new AssertionError("No ticket for " + chunk);
			if (this.world.cancelled.contains(chunk)) {
				var cancelled = new CompletableFuture<ChunkResult<ChunkAccess>>();
				cancelled.cancel(false);
				return cancelled;
			}
			return this.world.chunkSystemReady.thenApplyAsync(ready -> ChunkResult.of(this.world.makeStarts(chunk)), this.world.workers);
		}
	}
}
