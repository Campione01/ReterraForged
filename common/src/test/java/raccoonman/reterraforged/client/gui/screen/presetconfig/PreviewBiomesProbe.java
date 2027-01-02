package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;
import com.terraformersmc.biolith.impl.biome.BiomeCoordinator;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.RegistryLayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.CheckerboardColumnBiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.Climate.Parameter;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.data.worldgen.preset.PresetLevelStems;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.gate.GateDatapackMain;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.RTFMultiNoiseBiomeSource;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeGround;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomePatches;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.LandTemperature;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialWorldBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import terrablender.api.Region;
import terrablender.api.RegionType;
import terrablender.api.Regions;
import terrablender.config.TerraBlenderConfig;
import terrablender.core.TerraBlender;
import terrablender.worldgen.DefaultOverworldRegion;
import terrablender.worldgen.IExtendedParameterList;

/**
 * A program of {@link PreviewBiomesTest}: the biomes that the previews show against those that the generator of the created world writes into
 * its chunks, with a second region of TerraBlender beside the game's own.
 */
public final class PreviewBiomesProbe {
	private static final long SEED = 42;
	private static final int SEA_LEVEL = 63, BLOCKS_PER_HEIGHT = 256;
	/** Of a frame: samples along its side, and one of them for each biome of a chunk. */
	private static final int SAMPLES = PreviewScale.MAP_SAMPLE_RESOLUTION, BLOCKS_A_SAMPLE = QuartPos.SIZE, BATCHES = 2;
	/**
	 * Of the chunks along each side of a frame those that are made in the world: some that share a tile, as every tile takes its time, across a lake
	 * and the stream beside it, and some elsewhere.
	 */
	private static final int[] CHUNKS = {3, 12, 14, 17, 19, 22, 58, 62};
	/** The middles of the frames, by column and row: all but the last lie among the lakes and streams. */
	private static final int[][] FRAMES = {{2048, 0}, {10240, 20480}, {18432, -20480}, {6144, 40960}, {14336, -40960}, {-30720, 10240}};
	private static final ResourceKey<Biome> ASH = ResourceKey.create(Registries.BIOME, ResourceLocation.parse("regions_unexplored:ashen_woodland"));
	private static final Set<ResourceKey<Biome>> OF_THE_REGION = Set.of(Biomes.CRIMSON_FOREST, Biomes.WARPED_FOREST, Biomes.SOUL_SAND_VALLEY, Biomes.BASALT_DELTAS);

	/** Those of the Create World screen. */
	private final RegistryAccess game;

	private PreviewBiomesProbe(RegistryAccess worldgen) {
		this.game = RegistryLayer.createRegistryAccess().replaceFrom(RegistryLayer.WORLDGEN, with(worldgen, new MappedRegistry<>(RTFRegistries.PRESET, Lifecycle.stable()).freeze(),
			new MappedRegistry<>(RTFRegistries.NOISE, Lifecycle.stable()).freeze(), new MappedRegistry<>(RTFRegistries.STRUCTURE_RULE, Lifecycle.stable()).freeze())).compositeAccess();
	}

	static RegistryAccess game() throws Exception {
		return setup().game;
	}

	private static PreviewBiomesProbe setup() throws Exception {
		TestContexts.bootstrapMinecraft();
		GateDatapackMain.bootstrapRtfContent();
		TerraBlender.CONFIG = new TerraBlenderConfig(Path.of("config/terrablender.toml"));
		var pack = BiomeSettingsOfModsProbe.modPack(Path.of("mods"), Map.of(ASH.location().toString(), 0.7F));
		var program = new PreviewBiomesProbe(BiomeSettingsOfModsProbe.registries(List.of(pack)));
		program.registerRegions();
		return program;
	}

	public static void main(String[] args) throws Exception {
		var program = setup();
		PreviewBiomes known = read(program.game);
		assertFalse(((IExtendedParameterList<?>) (Object) program.table()).isInitialized(), "the world starts its table of climates itself");
		program.aRegisteredVolcanicBiomeStillNeedsAPlaceInTheSource(known, true);
		program.aPreviewShowsWhatTheWorldHas(known, program.settings(true));
		program.aPreviewShowsWhatTheWorldHas(known, program.settings(false));
		program.aSourceWithOneBiomeHasItEverywhere();
		program.aSourceWithoutClimatesIsNotAsked();
		assertNull(read(new RegistryAccess.ImmutableRegistryAccess(List.of()).freeze()), "registries without the overworld");
		// Last, because it stays: a library whose answers need a server.
		BiomeCoordinator.OVERWORLD.addReplacement(Biomes.BEACH, Biomes.MUSHROOM_FIELDS, 0.5);
		program.whatNeedsAServerIsNotGuessed();
	}

	private void aRegisteredVolcanicBiomeStillNeedsAPlaceInTheSource(PreviewBiomes preview, boolean known) {
		var preset = TestContexts.preset().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		preset.miscellaneous().volcanoBiomeUsage = 1;
		var overview = BiomeOverview.read(this.game);
		assertTrue(overview.mods().stream().anyMatch(mod -> mod.biomes().contains(ASH)));
		assertTrue(overview.biomes(preset).snapshot().land().volcanic().isEmpty());
		var audit = preview.audit(preset, this.game, SEED);
		assertEquals(known, audit.known());
		var land = audit.land().snapshot().land();
		assertTrue(land.volcanic().isEmpty());
		assertTrue(land.biomes().stream().anyMatch(biome -> OF_THE_REGION.contains(biome.biome())));
		if (known) {
			var entry = BiomeAuditCatalogue.read(this.game, preset, overview).entries().stream().filter(row -> row.id().equals(ASH)).findFirst().orElseThrow();
			assertTrue(entry.routes().stream().anyMatch(route -> route.code().equals("outside_source")));
		}
	}

	/** By the way that the screen goes. */
	static PreviewBiomes read(RegistryAccess registries) {
		return new BiomeOverviewLoader(BiomeOverview::read, Runnable::run, Runnable::run).biomes(registries).join();
	}

	/** The preset of a new world, and what it makes of the registries: that is what the previews and the data pack of the world are made of. */
	record Settings(Preset preset, HolderLookup.Provider world) {
		/** With the climate of the world but no blocks, whose functions need some of the game's that only a data pack brings together with these. */
		NoiseGeneratorSettings noise() {
			NoiseGeneratorSettings noise = this.world.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
			NoiseRouter router = noise.noiseRouter();
			DensityFunction none = DensityFunctions.zero();
			return new NoiseGeneratorSettings(noise.noiseSettings(), noise.defaultBlock(), noise.defaultFluid(), new NoiseRouter(none, none, none, none, router.temperature(),
				router.vegetation(), router.continents(), router.erosion(), router.depth(), router.ridges(), none, none, none, none, none), NoiseGeneratorSettings.dummy().surfaceRule(),
				noise.spawnTarget(), noise.seaLevel(), false, false, false, false);
		}
	}

	private Settings settings(boolean managed) {
		Preset preset = TestContexts.withRules(TestContexts.preset(), WorldRules.CURRENT);
		preset.biomes().enabled = managed;
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		return new Settings(preset, preset.buildPatch(this.game));
	}

	/** On filtered ground the preview needs the same neighbouring columns as the chunk, including the finished site mask. */
	private record WorldFrame(BiomePatches.Window cells, FluvialOverlay overlay) implements BiomeGround.Frame {
		@Override public int spacing() { return 1; }
		@Override public boolean solved(int x, int z) { return this.overlay.owns(x, z); }
		@Override public Cell lookup(int x, int z) { return this.cells.lookup(x, z); }
	}

	private void aPreviewShowsWhatTheWorldHas(PreviewBiomes known, Settings settings) throws Exception {
		Map<String, Integer> seen = new TreeMap<>(), onOtherGround = new TreeMap<>();
		int columns = 0, lakes = 0;
		try (World world = new World(this.game, settings); Editor editor = new Editor()) {
			var context = world.context().generatorContext();
			var lookup = context.lookup;
			var banks = lookup.searchBanks(true);
			var cell = new Cell();
			for (int[] middle : FRAMES) {
				int left = middle[0] - SAMPLES * BLOCKS_A_SAMPLE / 2, top = middle[1] - SAMPLES * BLOCKS_A_SAMPLE / 2;
				BiomeMap map = editor.frame(known, settings, middle[0], middle[1], BLOCKS_A_SAMPLE);
				BiomeMap.Places sameGround = known.places(settings.preset(), lookup.getHeightmap(), new ReadyPreviewBase.Viewport(0, 0, 1, SAMPLES, SAMPLES));
				for (ChunkPos position : chunks(left, top)) {
					ChunkAccess chunk = world.chunkWithBiomes(position);
					var frame = new WorldFrame(banks.at(position.getMinBlockX(), position.getMinBlockZ()), context.generator.getFluvialOverlay());
					sameGround.frame(frame);
					for (int column = 0; column < 16; column++) {
						int x = position.getMinBlockX() + column % 4 * QuartPos.SIZE, z = position.getMinBlockZ() + column / 4 * QuartPos.SIZE;
						lookup.applyCell(cell.reset(), x, z, true, true);
						Holder<Biome> made = chunk.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(world.surfaceY(cell)), QuartPos.fromBlock(z));
						ResourceKey<Biome> biome = made.unwrapKey().orElseThrow();
						String where = x + ", " + z + " on " + cell.terrain.getName();
						// The chunk uses the filtered centre and finished site mask, but votes with unfiltered neighbours on owned land.
						try (var neighbours = frame.solved(x, z) ? HydrologySearch.open(frame.overlay(), false) : null) {
							assertEquals(biome, sameGround.biome(cell, x, z), where);
						}
						ResourceKey<Biome> shown = map.biome((x - left) / BLOCKS_A_SAMPLE, (z - top) / BLOCKS_A_SAMPLE);
						if (cell.fluvialLandform == FluvialLandform.LAKE) {
							assertEquals(biome, shown, "a lake at " + where);
							lakes++;
						}
						if (biome != shown) {
							onOtherGround.merge(cell.terrain.getName() + ": " + biome.location() + " shown as " + (shown == null ? "unknown" : shown.location()), 1, Integer::sum);
						}
						columns++;
						seen.merge(kind(cell, biome), 1, Integer::sum);
					}
				}
			}
		}
		// The filters of a chunk wear the ground a little, a preview leaves them out: there another height can have another biome.
		int others = onOtherGround.values().stream().mapToInt(Integer::intValue).sum();
		System.err.printf("%s: %d columns, %d of lakes; seen %s; %d on ground of another height %s%n", settings.preset().managesBiomes() ? "managed" : "not managed", columns, lakes, seen,
			others, onOtherGround);
		assertTrue(columns > 4_000 && lakes > 100, columns + " columns, " + lakes + " of lakes");
		assertTrue(others < columns / 50, others + " of " + columns + ": " + onOtherGround);
		for (String kind : List.of("land", "land of the region", "land of the region at every depth", "sea", "sea of the region", "river", "lake with the biome of a river",
			"lake with the biome of its land")) {
			assertTrue(seen.containsKey(kind), kind + " is missing in " + seen);
		}
	}

	private static List<ChunkPos> chunks(int left, int top) {
		List<ChunkPos> chunks = new ArrayList<>();
		for (int x : CHUNKS) {
			for (int z : CHUNKS) chunks.add(new ChunkPos((left >> 4) + x, (top >> 4) + z));
		}
		return chunks;
	}

	private static String kind(Cell cell, ResourceKey<Biome> biome) {
		boolean river = biome == Biomes.RIVER || biome == Biomes.FROZEN_RIVER || biome == Biomes.SOUL_SAND_VALLEY;
		if (cell.fluvialLandform == FluvialLandform.LAKE) return river ? "lake with the biome of a river" : "lake with the biome of its land";
		if (river) return "river";
		String of = !OF_THE_REGION.contains(biome) ? "" : biome == Biomes.BASALT_DELTAS ? " of the region at every depth" : " of the region";
		return (cell.terrain.isOverground() ? "land" : "sea") + of;
	}

	private void aSourceWithOneBiomeHasItEverywhere() throws Exception {
		PreviewBiomes known = read(this.withSource(new FixedBiomeSource(this.biome(Biomes.DESERT))));
		for (boolean managed : List.of(true, false)) assertEquals(Set.of(Biomes.DESERT), biomes(map(known, this.settings(managed))));
	}

	private void aSourceWithoutClimatesIsNotAsked() throws Exception {
		PreviewBiomes known = read(this.withSource(new CheckerboardColumnBiomeSource(HolderSet.direct(this.biome(Biomes.DESERT), this.biome(Biomes.JUNGLE)), 2)));
		for (boolean managed : List.of(true, false)) assertRough(known, this.settings(managed));
	}

	private void whatNeedsAServerIsNotGuessed() throws Exception {
		PreviewBiomes known = read(this.game);
		this.aRegisteredVolcanicBiomeStillNeedsAPlaceInTheSource(known, false);
		assertRough(known, this.settings(false));
		Set<ResourceKey<Biome>> shown = biomes(map(known, this.settings(true)));
		assertTrue(shown.contains(null), "the sea of a managed world");
		shown.remove(null);
		Set<ResourceKey<Biome>> possible = new HashSet<>(OF_THE_REGION);
		this.table().values().forEach(row -> possible.add(row.getSecond().unwrapKey().orElseThrow()));
		possible.add(Biomes.MUSHROOM_FIELDS);
		Set<ResourceKey<Biome>> land = new HashSet<>();
		BiomeOverview.read(this.game).mods().forEach(mod -> land.addAll(mod.biomes()));
		land.retainAll(possible);
		assertFalse(shown.contains(ASH));
		assertTrue(shown.size() > 3 && land.containsAll(shown), "its land: " + shown);

		BiomeCoordinator.OVERWORLD.addReplacement(Biomes.PLAINS, ASH, 0.5);
		var offered = BiomeOverview.read(this.game);
		assertTrue(offered.needsAServer());
		assertTrue(offered.biomes(TestContexts.preset().forNewWorld()).snapshot().land().volcanic().stream().anyMatch(biome -> biome.biome().equals(ASH)));
	}

	private static void assertRough(PreviewBiomes known, Settings settings) {
		try (Editor editor = new Editor()) {
			var context = editor.context(known, settings.preset());
			var tile = context.generator.generateZoomed(0, 0, 200, false).join();
			BiomeMap map = BiomeMap.of(tile, SAMPLES, context.levels, known.places(settings.preset(), context.lookup.getHeightmap(),
				new ReadyPreviewBase.Viewport(0, 0, 200, SAMPLES, SAMPLES)), known.colors());
			Levels levels = context.levels;
			tile.iterate((cell, x, z) -> {
				assertNull(map.biome(x, z));
				assertEquals(RenderMode.BIOME_TYPE.getColor(cell, levels), map.color(x, z));
			});
			context.close();
		}
	}

	/** A frame far enough out to have every climate, and the sea. */
	private static BiomeMap map(PreviewBiomes known, Settings settings) {
		try (Editor editor = new Editor()) {
			return editor.frame(known, settings, 0, 0, 200);
		}
	}

	private static Set<ResourceKey<Biome>> biomes(BiomeMap map) {
		Set<ResourceKey<Biome>> biomes = new HashSet<>();
		for (int i = 0; i < SAMPLES * SAMPLES; i++) biomes.add(map.biome(i % SAMPLES, i / SAMPLES));
		return biomes;
	}

	private Holder<Biome> biome(ResourceKey<Biome> key) {
		return this.game.registryOrThrow(Registries.BIOME).getHolderOrThrow(key);
	}

	/** The registries of a datapack with an overworld of its own. */
	private RegistryAccess withSource(BiomeSource source) {
		var stems = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable());
		stems.register(LevelStem.OVERWORLD, new LevelStem(type(this.game), new NoiseBasedChunkGenerator(source, Holder.direct(NoiseGeneratorSettings.dummy()))), RegistrationInfo.BUILT_IN);
		return with(this.game, stems.freeze());
	}

	private static Holder<DimensionType> type(RegistryAccess registries) {
		return registries.registryOrThrow(Registries.DIMENSION_TYPE).getHolderOrThrow(BuiltinDimensionTypes.OVERWORLD);
	}

	private static RegistryAccess.Frozen with(RegistryAccess registries, Registry<?>... others) {
		List<Registry<?>> all = new ArrayList<>(List.of(others));
		registries.registries().filter(entry -> all.stream().noneMatch(other -> other.key().equals(entry.key()))).forEach(entry -> all.add(entry.value()));
		return new RegistryAccess.ImmutableRegistryAccess(all).freeze();
	}

	private Climate.ParameterList<Holder<Biome>> table() {
		return this.game.registryOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST).getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD).parameters();
	}

	/**
	 * The game's own region with its rows, which TerraBlender only gets from the game in a mod loader, and one with few biomes: for the land, the sea, the
	 * rivers, and for warm land with the range of depths that TerraBlender calls the full one.
	 */
	private void registerRegions() {
		Regions.register(new RowsRegion(DefaultOverworldRegion.LOCATION, this.table().values().stream().map(row -> row.mapSecond(biome -> biome.unwrapKey().orElseThrow())).toList()));
		Parameter any = Parameter.span(-1, 1), surface = Parameter.point(0), inland = Parameter.span(-0.11F, 1), sea = Parameter.span(-1.2F, -0.19F);
		Regions.register(new RowsRegion(ResourceLocation.parse("region_mod:overworld"), List.of(
			Pair.of(Climate.parameters(any, any, inland, any, surface, any, 0), Biomes.CRIMSON_FOREST),
			Pair.of(Climate.parameters(Parameter.span(0.2F, 1), any, inland, any, any, any, 0), Biomes.BASALT_DELTAS),
			Pair.of(Climate.parameters(any, any, sea, any, surface, any, 0), Biomes.WARPED_FOREST),
			Pair.of(Climate.parameters(any, any, inland, Parameter.span(-0.2225F, 0.55F), surface, Parameter.span(-0.05F, 0.05F), 0), Biomes.SOUL_SAND_VALLEY))));
	}

	private static final class RowsRegion extends Region {
		private final List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> rows;

		RowsRegion(ResourceLocation name, List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> rows) {
			super(name, RegionType.OVERWORLD, 1);
			this.rows = rows;
		}

		@Override
		public void addBiomes(Registry<Biome> registry, Consumer<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> mapper) {
			this.rows.forEach(mapper);
		}
	}

	/** The previews of a screen, with a finished result of the hydrology. */
	private static final class Editor implements AutoCloseable {
		private static final String RESULT = "result";
		private final FluvialPreviewCoordinator coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L);

		Editor() {
			var draft = new FluvialDraft(SEED, "input", "settings", 0, 0);
			this.coordinator.updateDraft(true, draft);
			assertTrue(this.coordinator.start(new Finished(draft)));
			this.coordinator.frameShown(false, RESULT);
			this.coordinator.frameShown(true, RESULT);
		}

		GeneratorContext context(PreviewBiomes known, Preset preset) {
			Supplier<LandTemperature> land = () -> known.lakeLand(preset);
			return PreviewTerrain.makeContext(preset, TestContexts.noise(preset), SEED, BATCHES, Runnable::run, this.coordinator.drawnOverlay(land));
		}

		BiomeMap frame(PreviewBiomes known, Settings settings, int middleX, int middleZ, int blocksPerSample) {
			var context = this.context(known, settings.preset());
			try {
				var tile = context.generator.generateZoomed(middleX, middleZ, blocksPerSample, false).join();
				return BiomeMap.of(tile, tile.getBlockSize().size(), context.levels,
					known.places(settings.preset(), context.lookup.getHeightmap(), ReadyPreviewBase.Viewport.ofTile(middleX, middleZ, blocksPerSample, SAMPLES)), known.colors());
			} finally {
				context.close();
			}
		}

		@Override
		public void close() {
			this.coordinator.close();
		}

		private record Finished(FluvialDraft draft) implements FluvialComputation, FluvialComputation.Job, FluvialResult {
			private static final FluvialOverlay LAKES = new Lakes();

			@Override
			public Job start(FluvialDraft request, Consumer<FluvialProgressSnapshot> progress) {
				return this;
			}

			@Override
			public CompletableFuture<FluvialResult> completion() {
				return CompletableFuture.completedFuture(this);
			}

			@Override
			public void cancel() {
			}

			@Override
			public FluvialResultIdentity identity() {
				return new FluvialResultIdentity("manifest", RESULT, SEED, this.draft.inputFingerprint(), this.draft.settingsFingerprint());
			}

			@Override
			public boolean ownsAnchor(int x, int z) {
				return true;
			}

			@Override
			public FluvialOverlay overlay() {
				return LAKES;
			}

			@Override
			public FluvialBundle bundle() {
				return List::of;
			}

			@Override
			public void release() {
			}
		}
	}

	/** The overworld as a server starts it, without the server. */
	static final class World implements AutoCloseable {
		private static final StructureManager NO_STRUCTURES = new StructureManager(null, new WorldOptions(SEED, true, false), null) {
			@Override
			public List<StructureStart> startsForStructure(ChunkPos where, Predicate<Structure> wanted) {
				return List.of();
			}
		};
		private final Registry<Biome> biomes;
		private final NoiseBasedChunkGenerator generator;
		final RandomState state;

		World(RegistryAccess game, Settings settings) throws Exception {
			this(game, settings, SEED, new Lakes());
		}

		World(RegistryAccess game, Settings settings, long seed, FluvialOverlay water) throws Exception {
			this.biomes = game.registryOrThrow(Registries.BIOME);
			BiomeSource source = PresetLevelStems.overworldBiomes(game);
			this.generator = new NoiseBasedChunkGenerator(source, Holder.direct(settings.noise()));
			// As TerraBlender starts a dimension: its own method for that needs a mod loader, which opens the game's classes to it.
			((IExtendedParameterList<?>) (Object) ((RTFMultiNoiseBiomeSource) source).reterraforged$parameters()).initializeForTerraBlender(game, RegionType.OVERWORLD, seed);
			Set<Holder<Biome>> possible = new HashSet<>(source.possibleBiomes());
			OF_THE_REGION.forEach(biome -> possible.add(this.biomes.getHolderOrThrow(biome)));
			var possibleBiomes = BiomeSource.class.getDeclaredField("possibleBiomes");
			possibleBiomes.setAccessible(true);
			possibleBiomes.set(source, (com.google.common.base.Supplier<Set<Holder<Biome>>>) () -> possible);
			this.state = RandomState.create(settings.noise(), game.lookupOrThrow(Registries.NOISE), seed);
			BiFunction<Preset, Object, FluvialWorldBinding.Result> overlay = (world, noises) -> new FluvialWorldBinding.Result(water,
				FluvialOverlayRegistry.global().register(water, seed, Level.OVERWORLD.location().toString(), world, this), null);
			var initialize = Arrays.stream(RandomState.class.getDeclaredMethods()).filter(method -> method.getName().equals("initializeContext")).findFirst().orElseThrow();
			initialize.setAccessible(true);
			initialize.invoke(this.state, Level.OVERWORLD, type(game), with(game, registry(settings, RTFRegistries.PRESET), registry(settings, RTFRegistries.NOISE),
				registry(settings, Registries.DENSITY_FUNCTION)), source, source, overlay);
		}

		private static <T> Registry<T> registry(Settings settings, ResourceKey<Registry<T>> key) {
			var registry = new MappedRegistry<>(key, Lifecycle.stable());
			settings.world().lookupOrThrow(key).listElements().forEach(entry -> registry.register(entry.key(), entry.value(), RegistrationInfo.BUILT_IN));
			return registry.freeze();
		}

		RTFRandomState context() {
			return (RTFRandomState) (Object) this.state;
		}

		/** Of the highest block of ground or water. */
		int surfaceY(Cell cell) {
			return (int) (Math.max(Math.max(cell.height, cell.fluvialWaterLevel) * BLOCKS_PER_HEIGHT, SEA_LEVEL - 1));
		}

		ChunkAccess chunkWithBiomes(ChunkPos position) {
			var noise = this.generator.generatorSettings().value().noiseSettings();
			var chunk = new ProtoChunk(position, UpgradeData.EMPTY, LevelHeightAccessor.create(noise.minY(), noise.height()), this.biomes, null);
			this.generator.createBiomes(this.state, Blender.empty(), NO_STRUCTURES, chunk).join();
			chunk.setPersistedStatus(ChunkStatus.BIOMES);
			return chunk;
		}

		@Override
		public void close() {
			this.context().closeGeneratorContext();
		}
	}

	/** Round lakes high above the sea in one strip of the world, each with a stream beside it that has cut into the ground. */
	private static final class Lakes implements FluvialOverlay {
		private static final int STRIP = 20_480, SPACING = 512, RADIUS = 60, INTERIOR = 50, WATER_Y = 110, STREAM = 104, STREAM_WIDTH = 9;
		@Nullable
		private volatile LandTemperature land;

		private static float fromMiddle(float at) {
			return at - Math.floorDiv((int) at, SPACING) * SPACING - SPACING / 2;
		}

		private static boolean isIn(float x, float z, int radius) {
			return fromMiddle(x) * fromMiddle(x) + fromMiddle(z) * fromMiddle(z) < radius * radius;
		}

		private static boolean isStream(float x) {
			return Math.abs(fromMiddle(x) - STREAM) <= STREAM_WIDTH / 2;
		}

		@Override
		public boolean owns(float x, float z) {
			return x >= 0 && x < STRIP;
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			if (isIn(x, z, RADIUS)) FluvialMarks.lake(cell, isIn(x, z, INTERIOR), (WATER_Y + 0.5F) / BLOCKS_PER_HEIGHT);
			else if (isStream(x)) FluvialMarks.channel(cell, STREAM_WIDTH);
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			if (isIn(x, z, RADIUS)) {
				cell.height = (WATER_Y - 5.5F) / BLOCKS_PER_HEIGHT;
				cell.fluvialWaterLevel = (WATER_Y + 0.5F) / BLOCKS_PER_HEIGHT;
				return true;
			}
			if (!isStream(x)) return false;
			cell.fluvialWaterLevel = cell.height - 1.0F / BLOCKS_PER_HEIGHT;
			cell.height -= 3.0F / BLOCKS_PER_HEIGHT;
			return true;
		}

		@Override
		public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
			return maxX >= 0 && minX < STRIP;
		}

		@Override
		public LandTemperature landTemperature() {
			return this.land;
		}

		@Override
		public void bindLandTemperature(LandTemperature land) {
			this.land = land;
		}
	}
}
